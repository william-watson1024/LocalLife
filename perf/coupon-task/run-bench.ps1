# Create one directional-coupon task through the merchant API, poll it to a
# terminal status, print metrics as JSON.
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File perf/coupon-task/run-bench.ps1 `
#     -Label V1 -TemplateId 880001 -Xlsx target/perf/coupon-task/bench-10000.xlsx `
#     -OutFile target/perf/coupon-task/v1.json
param(
    [Parameter(Mandatory = $true)][string]$Label,
    [Parameter(Mandatory = $true)][long]$TemplateId,
    [Parameter(Mandatory = $true)][string]$Xlsx,
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [string]$Phone = '13800000001',
    [string]$Password = 'merchant123',
    [string]$OutFile = '',
    [int]$TimeoutSeconds = 1200
)
$ErrorActionPreference = 'Stop'

if (-not (Test-Path $Xlsx)) { throw "xlsx not found: $Xlsx" }
if (-not (Get-Command curl.exe -ErrorAction SilentlyContinue)) {
    throw 'curl.exe not found (required for multipart upload)'
}

$login = Invoke-RestMethod -Uri "$BaseUrl/api/merchant/auth/login" -Method Post `
    -ContentType 'application/json; charset=utf-8' `
    -Body (@{ phone = $Phone; password = $Password } | ConvertTo-Json) -TimeoutSec 30
if ($login.code -ne 0) { throw "login failed: $($login | ConvertTo-Json -Depth 5)" }
$token = $login.data.token
$headers = @{ Authorization = "Bearer $token" }

$sw = [System.Diagnostics.Stopwatch]::StartNew()
$createRaw = & curl.exe -sS --max-time 180 -X POST `
    "$BaseUrl/api/merchant/coupon-tasks?templateId=$TemplateId" `
    -H "Authorization: Bearer $token" -F "file=@$Xlsx"
$curlExit = $LASTEXITCODE
$sw.Stop()
$createMs = [Math]::Round($sw.Elapsed.TotalMilliseconds, 1)
if ($curlExit -ne 0) { throw "create request failed, curl exit=$curlExit" }
$create = $createRaw | ConvertFrom-Json
if ($create.code -ne 0) { throw "create failed: $createRaw" }
$taskId = [string]$create.data.id
Write-Host "[$Label] taskId=$taskId createMs=$createMs status=$($create.data.status)"

$timeline = New-Object System.Collections.ArrayList
[void]$timeline.Add([pscustomobject]@{ t = 0; status = [int]$create.data.status })
$last = $create.data
$prev = [int]$create.data.status
$terminal = @(2, 3, 4, 5, 6)
$poll = [System.Diagnostics.Stopwatch]::StartNew()
while ($terminal -notcontains [int]$last.status) {
    if ($poll.Elapsed.TotalSeconds -gt $TimeoutSeconds) {
        throw "timeout waiting task $taskId status=$($last.status)"
    }
    Start-Sleep -Milliseconds 500
    $last = (Invoke-RestMethod -Uri "$BaseUrl/api/merchant/coupon-tasks/$taskId" `
            -Headers $headers -TimeoutSec 30).data
    $cur = [int]$last.status
    if ($cur -ne $prev) {
        [void]$timeline.Add([pscustomobject]@{
                t = [Math]::Round($poll.Elapsed.TotalMilliseconds, 0); status = $cur
            })
        Write-Host "[$Label] status -> $cur at $([Math]::Round($poll.Elapsed.TotalSeconds, 1))s"
        $prev = $cur
    }
}
$poll.Stop()

$startedAt = $null
$finishedAt = $null
if ($last.startedAt) { $startedAt = [datetime]$last.startedAt }
if ($last.finishedAt) { $finishedAt = [datetime]$last.finishedAt }
$dbExecMs = $null
if ($startedAt -and $finishedAt) {
    $dbExecMs = [Math]::Round(($finishedAt - $startedAt).TotalMilliseconds, 0)
}

$result = [pscustomobject]@{
    label         = $Label
    templateId    = $TemplateId
    taskId        = $taskId
    createMs      = $createMs
    execMs        = [Math]::Round($poll.Elapsed.TotalMilliseconds, 1)
    totalMs       = [Math]::Round($createMs + $poll.Elapsed.TotalMilliseconds, 1)
    dbExecMs      = $dbExecMs
    status        = [int]$last.status
    successCount  = $last.successCount
    failedCount   = $last.failedCount
    totalCount    = $last.totalCount
    duplicateRows = $last.duplicateRows
    invalidRows   = $last.invalidRows
    readRow       = $last.readRow
    startedAt     = $last.startedAt
    finishedAt    = $last.finishedAt
    timeline      = $timeline
}
$json = $result | ConvertTo-Json -Depth 6
if ($OutFile) { $json | Set-Content -Encoding utf8 $OutFile }
Write-Host ("[$Label] done status=$($last.status) success=$($last.successCount) " +
    "failed=$($last.failedCount) execMs=$($result.execMs)")
$json
