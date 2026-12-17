# E2E reset helper. Safe to run repeatedly; never drops databases or containers.
# It only touches the dedicated E2E user/product/coupon templates, their orders,
# and the E2E admin accounts. Other local demo data is left alone.
param(
    [string]$MysqlContainer = 'll-mysql',
    [string]$RedisContainer = 'll-redis'
)

$ErrorActionPreference = 'Stop'
$RepoRoot = Split-Path -Parent $PSScriptRoot
$Phone = '13900000091'
$PasswordHash = '$2a$10$SdJQjhTLWCLksivFhK4wuu7DsBC6TrIa6q8MSL0Nas2G.WyzgAWLK'
$ProductTitleHex = '453245E6B58BE8AF95E5A597E9A490'
$TestAdminNames = @('e2e_operator', 'e2e_finance')
$MysqlPassword = 'll123456'

function Invoke-MySql {
    param(
        [Parameter(Mandatory = $true)][string]$Sql,
        [string]$Database = 'locallife'
    )
    $out = & docker exec --env "MYSQL_PWD=$MysqlPassword" $MysqlContainer `
        mysql --host=127.0.0.1 --user=ll --default-character-set=utf8mb4 `
        --batch --skip-column-names $Database --execute=$Sql 2>$null
    if ($LASTEXITCODE -ne 0) {
        throw "MySQL command failed (exit $LASTEXITCODE): $Sql"
    }
    return @($out)
}

function Invoke-Redis {
    param([Parameter(Mandatory = $true)][string[]]$Arguments)
    $out = & docker exec $RedisContainer redis-cli @Arguments 2>$null
    if ($LASTEXITCODE -ne 0) {
        throw "Redis command failed (exit $LASTEXITCODE): $($Arguments -join ' ')"
    }
    return @($out)
}

function To-SqlList {
    param([string[]]$Values)
    if ($null -eq $Values -or $Values.Count -eq 0) { return $null }
    return ($Values | ForEach-Object { "'" + ($_ -replace "'", "''") + "'" }) -join ','
}

function Get-ShardTables {
    return @(
        @{ Db = 'locallife_0'; Tables = @(0..31) },
        @{ Db = 'locallife_1'; Tables = @(0..31) }
    )
}

function Remove-FromShards {
    param(
        [Parameter(Mandatory = $true)][string]$TablePrefix,
        [Parameter(Mandatory = $true)][string]$Where
    )
    foreach ($shard in Get-ShardTables) {
        $statements = foreach ($n in $shard.Tables) {
            "DELETE FROM $($shard.Db).$TablePrefix$n WHERE $Where;"
        }
        Invoke-MySql -Sql ($statements -join "`n") | Out-Null
    }
}

Write-Host '[e2e-reset] checking containers'
foreach ($name in @($MysqlContainer, $RedisContainer)) {
    $status = (& docker inspect --format '{{.State.Status}}' $name 2>$null)
    if ($LASTEXITCODE -ne 0 -or $status -ne 'running') {
        throw "container $name is not running"
    }
}

# The test user's password hash is copied from the seed 13900000001 account.
Write-Host '[e2e-reset] ensuring dedicated customer'
$userIdText = Invoke-MySql -Sql @"
INSERT INTO user (phone, nickname, password_hash, status, is_admin)
VALUES ('$Phone', 'E2E', '$PasswordHash', 0, 0)
ON DUPLICATE KEY UPDATE id = LAST_INSERT_ID(id), password_hash = '$PasswordHash', status = 0, is_admin = 0;
SELECT LAST_INSERT_ID();
"@
$UserId = [long](($userIdText | Where-Object { $_ -match '^\d+$' } | Select-Object -Last 1))
if ($UserId -le 0) { throw "cannot resolve E2E user id" }

Write-Host '[e2e-reset] ensuring dedicated package'
$productExpr = "CONVERT(0x$ProductTitleHex USING utf8mb4)"
Invoke-MySql -Sql @"
INSERT INTO product (merchant_id, title, description, original_price, sale_price, stock, sold_count, status)
SELECT 1, $productExpr, 'E2E automated test product', 2.00, 1.00, 100, 0, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM product WHERE merchant_id = 1 AND title = $productExpr);
UPDATE product
SET description = 'E2E automated test product', original_price = 2.00, sale_price = 1.00,
    stock = 100, sold_count = 0, status = 1
WHERE merchant_id = 1 AND title = $productExpr;
"@ | Out-Null

Write-Host '[e2e-reset] collecting test rows'
$orderRows = @()
$claimRows = @()
foreach ($shard in Get-ShardTables) {
    $selects = foreach ($n in $shard.Tables) {
        "SELECT order_no FROM $($shard.Db).orders_$n WHERE user_id = $UserId"
    }
    $orderRows += Invoke-MySql -Sql ($selects -join ' UNION ALL ')
    $claimSelects = foreach ($n in $shard.Tables) {
        "SELECT claim_id, COALESCE(attempt_id, '') FROM $($shard.Db).coupon_claim_$n WHERE user_id = $UserId"
    }
    $claimRows += Invoke-MySql -Sql ($claimSelects -join ' UNION ALL ')
}
$orderNos = @($orderRows | ForEach-Object { "$_".Trim() } | Where-Object { $_ } | Sort-Object -Unique)
$templateIds = @(Invoke-MySql -Sql @"
SELECT id FROM coupon_template WHERE title LIKE 'E2E%';
"@ | ForEach-Object { "$_".Trim() } | Where-Object { $_ } | Sort-Object -Unique)
$adminIds = @(Invoke-MySql -Sql @"
SELECT id FROM admin_user WHERE username IN ('e2e_operator', 'e2e_finance');
"@ | ForEach-Object { "$_".Trim() } | Where-Object { $_ } | Sort-Object -Unique)

$orderList = To-SqlList $orderNos
$templateList = To-SqlList $templateIds
$adminList = To-SqlList $adminIds

Write-Host "[e2e-reset] test user=$UserId orders=$($orderNos.Count) couponTemplates=$($templateIds.Count) admins=$($adminIds.Count)"

Write-Host '[e2e-reset] removing order side tables'
if ($orderList) {
    Invoke-MySql -Sql @"
DELETE FROM locallife.order_voucher_route WHERE order_no IN ($orderList);
DELETE FROM locallife.verification_outbox WHERE order_no IN ($orderList);
DELETE FROM locallife_0.verification_outbox WHERE order_no IN ($orderList);
DELETE FROM locallife_1.verification_outbox WHERE order_no IN ($orderList);
DELETE FROM locallife.order_verification WHERE order_no IN ($orderList);
DELETE FROM locallife.merchant_verification WHERE order_no IN ($orderList);
DELETE FROM locallife.merchant_order WHERE order_no IN ($orderList);
DELETE FROM locallife.admin_order_index WHERE order_no IN ($orderList);
DELETE FROM locallife.order_after_sale WHERE order_no IN ($orderList);
DELETE FROM locallife.after_sale_ticket WHERE order_no IN ($orderList);
DELETE FROM locallife.review WHERE order_no IN ($orderList);
DELETE FROM locallife.payment_record WHERE order_no IN ($orderList);
DELETE FROM locallife.payment_refund WHERE order_no IN ($orderList);
DELETE FROM locallife.merchant_notification WHERE ref_id IN ($orderList);
"@ | Out-Null
    Remove-FromShards -TablePrefix 'payment_record_' -Where "order_no IN ($orderList)"
    Remove-FromShards -TablePrefix 'payment_refund_' -Where "order_no IN ($orderList)"
    Remove-FromShards -TablePrefix 'order_verification_' -Where "order_no IN ($orderList)"
}
Remove-FromShards -TablePrefix 'orders_' -Where "user_id = $UserId"

Write-Host '[e2e-reset] removing coupons and claims'
if ($templateList) {
    Remove-FromShards -TablePrefix 'user_coupon_' -Where "user_id = $UserId OR template_id IN ($templateList)"
    Remove-FromShards -TablePrefix 'coupon_claim_' -Where "user_id = $UserId OR template_id IN ($templateList)"
    Invoke-MySql -Sql @"
DELETE FROM locallife.user_coupon WHERE user_id = $UserId OR template_id IN ($templateList);
DELETE FROM locallife.coupon_claim WHERE user_id = $UserId OR template_id IN ($templateList);
DELETE FROM locallife.coupon_template WHERE id IN ($templateList);
"@ | Out-Null
} else {
    Remove-FromShards -TablePrefix 'user_coupon_' -Where "user_id = $UserId"
    Remove-FromShards -TablePrefix 'coupon_claim_' -Where "user_id = $UserId"
    Invoke-MySql -Sql @"
DELETE FROM locallife.user_coupon WHERE user_id = $UserId;
DELETE FROM locallife.coupon_claim WHERE user_id = $UserId;
"@ | Out-Null
}

Write-Host '[e2e-reset] removing notifications and test admins'
Invoke-MySql -Sql "DELETE FROM locallife.user_notification WHERE user_id = $UserId;" | Out-Null
Invoke-MySql -Sql "DELETE FROM locallife.admin_user WHERE username IN ('e2e_operator', 'e2e_finance');" | Out-Null
if ($adminList) {
    Invoke-MySql -Sql "DELETE FROM locallife.admin_operation_log WHERE admin_id IN ($adminList);" | Out-Null
}

Write-Host '[e2e-reset] clearing Redis keys'
$redisKeys = @()
foreach ($id in $templateIds) {
    $redisKeys += "seckill:coupon:$id"
    $redisKeys += "seckill:coupon:$id`:users"
    $redisKeys += "seckill:coupon:$id`:pending"
    $redisKeys += "coupon:detail:$id"
    $redisKeys += "coupon:detail:lock:$id"
}
foreach ($row in $claimRows) {
    $parts = ("$row" -split "`t")
    if ($parts.Count -ge 1 -and $parts[0]) {
        $redisKeys += "seckill:claim:$($parts[0])"
    }
    if ($parts.Count -ge 2 -and $parts[1]) {
        $redisKeys += "seckill:attempt:$($parts[1])"
    }
}
# Claim hashes left by an interrupted run are not reliably in MySQL yet. They
# still carry userId/templateId, so remove only hashes that belong to this run.
$claimKeys = @(Invoke-Redis -Arguments @('--scan', '--pattern', 'seckill:claim:*'))
foreach ($key in $claimKeys) {
    if (-not $key) { continue }
    $meta = @(Invoke-Redis -Arguments @('HMGET', $key, 'userId', 'templateId', 'attemptId'))
    $metaUserId = if ($meta.Count -ge 1) { "$($meta[0])" } else { '' }
    $metaTemplateId = if ($meta.Count -ge 2) { "$($meta[1])" } else { '' }
    $metaAttemptId = if ($meta.Count -ge 3) { "$($meta[2])" } else { '' }
    if ($metaUserId -eq "$UserId" -or ($metaTemplateId -and $templateIds -contains $metaTemplateId)) {
        $redisKeys += $key
        if ($metaAttemptId) { $redisKeys += "seckill:attempt:$metaAttemptId" }
    }
}
$redisKeys = @($redisKeys | Sort-Object -Unique)
if ($redisKeys.Count -gt 0) {
    $delArgs = @('DEL') + $redisKeys
    Invoke-Redis -Arguments $delArgs | Out-Null
}

Write-Host '[e2e-reset] done'
