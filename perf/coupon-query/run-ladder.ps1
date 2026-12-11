param(
    [string]$Base = 'http://127.0.0.1:8080',
    [string]$K6 = 'target/perf/k6/k6-v2.4.0-windows-amd64/k6.exe',
    [string]$TokenFile = 'target/perf/coupon-query/token.txt',
    [string]$OutDir = 'target/perf/coupon-query/results',
    [string]$Only = ''
)

# Coupon detail load ladder. Each step:
#   1. prepare cache (hot: DEL + warm; cold: DEL; miss: DEL negative key)
#   2. turn on MySQL general log with a per-step file
#   3. run k6 constant-arrival-rate
#   4. stop log, count real detail SQL, collect Redis HMGET delta
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$k6Path = (Resolve-Path (Join-Path $root $K6)).Path
$tokenPath = (Resolve-Path (Join-Path $root $TokenFile)).Path
$out = Join-Path $root $OutDir
New-Item -ItemType Directory -Force $out | Out-Null
$k6Script = Join-Path $PSScriptRoot 'k6/detail.js'
$token = (Get-Content $tokenPath -Raw).Trim()
$headers = @{ Authorization = "Bearer $token" }

$TID = '910001'
$MISS_ID = '909999'

function Mysql([string]$Sql) {
    & docker exec -e MYSQL_PWD=root123 ll-mysql mysql -uroot -N -e $Sql 2>$null
}

function RedisHmgetCalls {
    $info = & docker exec ll-redis redis-cli INFO commandstats 2>$null
    $line = $info | Where-Object { $_ -like 'cmdstat_hmget:*' } | Select-Object -First 1
    if ($line -and $line -match 'calls=(\d+)') { return [long]$Matches[1] }
    return 0
}

function CountLogLines([string]$File, [string]$Pattern) {
    $cmd = "grep -c '$Pattern' $File || true"
    $value = (& docker exec ll-mysql sh -c $cmd 2>$null | Select-Object -First 1)
    if (-not $value) { return 0 }
    return [int]$value
}

function WarmCache([string]$Id) {
    & docker exec ll-redis redis-cli DEL "coupon:detail:$Id" 2>$null | Out-Null
    $url = "$Base/api/coupons/templates/$Id"
    Invoke-WebRequest $url -Headers $headers -UseBasicParsing -TimeoutSec 15 | Out-Null
}

$steps = @(
    @{ Mode = 'hot';  Rps = 1000; Duration = 45; Warmup = 10 },
    @{ Mode = 'hot';  Rps = 2000; Duration = 45; Warmup = 10 },
    @{ Mode = 'hot';  Rps = 3000; Duration = 45; Warmup = 10 },
    @{ Mode = 'hot';  Rps = 4000; Duration = 45; Warmup = 10 },
    @{ Mode = 'hot';  Rps = 5000; Duration = 45; Warmup = 10 },
    @{ Mode = 'hot';  Rps = 6000; Duration = 45; Warmup = 10 },
    @{ Mode = 'cold'; Rps = 200;  Duration = 20; Warmup = 0 },
    @{ Mode = 'cold'; Rps = 500;  Duration = 20; Warmup = 0 },
    @{ Mode = 'cold'; Rps = 1000; Duration = 20; Warmup = 0 },
    @{ Mode = 'miss'; Rps = 500;  Duration = 30; Warmup = 5 },
    @{ Mode = 'miss'; Rps = 1000; Duration = 30; Warmup = 5 }
)

function Get-Value($metric, $name) {
    if (-not $metric) { return $null }
    $p = $metric.PSObject.Properties[$name]
    if ($p) { return $p.Value }
    return $null
}

$jsonl = Join-Path $out 'results.jsonl'
foreach ($step in $steps) {
    $tag = "$($step.Mode)-$($step.Rps)"
    if ($Only -and $Only -ne $tag) { continue }

    Write-Host "=== $tag ===" -ForegroundColor Cyan

    # 1. cache preparation
    if ($step.Mode -eq 'hot') {
        WarmCache $TID
    } elseif ($step.Mode -eq 'cold') {
        & docker exec ll-redis redis-cli DEL "coupon:detail:$TID" 2>$null | Out-Null
    } else {
        & docker exec ll-redis redis-cli DEL "coupon:detail:$MISS_ID" 2>$null | Out-Null
    }

    # 2. general log per step
    $stamp = Get-Date -Format 'HHmmss'
    $logFile = "/var/lib/mysql/general-$tag-$stamp.log"
    Mysql "SET GLOBAL general_log=OFF; SET GLOBAL general_log_file='$logFile'; SET GLOBAL general_log=ON;" | Out-Null

    $hmgetBefore = RedisHmgetCalls
    $summaryPath = Join-Path $out "summary-$tag.json"

    # 3. k6
    & $k6Path run --quiet --summary-export $summaryPath `
        --summary-trend-stats "avg,min,med,p(90),p(95),p(99),max" `
        -e "BASE=$Base" -e "TOKEN=$token" -e "MODE=$($step.Mode)" `
        -e "RPS=$($step.Rps)" -e "DURATION=$($step.Duration)" `
        -e "WARMUP_MS=$([int]$step.Warmup * 1000)" -e "TID=$TID" -e "MISS_ID=$MISS_ID" `
        $k6Script
    $k6Exit = $LASTEXITCODE

    # 4. stop log and collect counters
    Mysql 'SET GLOBAL general_log=OFF;' | Out-Null
    $sqlDetail = CountLogLines $logFile 'coupon_template WHERE id='
    $hmgetCalls = (RedisHmgetCalls) - $hmgetBefore

    if ($k6Exit -ne 0) { Write-Warning "k6 exit $k6Exit for $tag" }
    if (-not (Test-Path $summaryPath)) { Write-Warning "missing summary for $tag"; continue }

    $m = (Get-Content $summaryPath -Raw | ConvertFrom-Json).metrics

    $result = [ordered]@{
        tag          = $tag
        mode         = $step.Mode
        targetRps    = $step.Rps
        durationSec  = $step.Duration
        warmupSec    = $step.Warmup
        requests     = [long](Get-Value $m.http_reqs 'count')
        actualRps    = [math]::Round([double](Get-Value $m.http_reqs 'rate'), 1)
        dropped      = [long](Get-Value $m.dropped_iterations 'count')
        ok           = [long](Get-Value $m.biz_ok 'count')
        notFound     = [long](Get-Value $m.biz_not_found 'count')
        retry        = [long](Get-Value $m.biz_retry 'count')
        other        = [long](Get-Value $m.biz_other 'count')
        avgMs        = [math]::Round([double](Get-Value $m.measured_ms 'avg'), 2)
        p50Ms        = [math]::Round([double](Get-Value $m.measured_ms 'med'), 2)
        p95Ms        = [math]::Round([double](Get-Value $m.measured_ms 'p(95)'), 2)
        p99Ms        = [math]::Round([double](Get-Value $m.measured_ms 'p(99)'), 2)
        maxMs        = [math]::Round([double](Get-Value $m.measured_ms 'max'), 2)
        sqlDetail    = $sqlDetail
        redisHmget   = $hmgetCalls
        generalLog   = $logFile
        summaryFile  = $summaryPath
    }

    $result | ConvertTo-Json -Depth 4 | Set-Content (Join-Path $out "result-$tag.json") -Encoding UTF8
    ($result | ConvertTo-Json -Depth 4 -Compress) | Add-Content $jsonl -Encoding UTF8
    Write-Host ("  rps={0} p95={1}ms p99={2}ms ok={3} retry={4} sql={5}" -f `
        $result.actualRps, $result.p95Ms, $result.p99Ms, $result.ok, $result.retry, $sqlDetail) -ForegroundColor Green
}

Write-Host "results: $jsonl" -ForegroundColor Cyan

