# 秒杀落库依赖：把 coupon-seckill 的队列数确保为 64。
#
# 为什么必须 64：消费端按 user_id 的物理片做顺序发送（syncSendOrderly），
# 一个队列里只有落同一个片的消息，消费端才拿得到"同片的一批"；
# 队列数不足时批会变小，consumer TPS 会从 200 掉回 45 一档。
#
# 幂等：topic 不存在会创建，已存在会把读写队列数覆盖成 64。
# 在 docker compose 起 ll-rmq-broker 的机器上直接跑；CI/容器内也可调用。
#
# 用法：
#   pwsh -File scripts/ensure-seckill-topic.ps1
#   pwsh -File scripts/ensure-seckill-topic.ps1 -Topic coupon-seckill -Queues 64

param(
    [string]$Topic = 'coupon-seckill',
    [int]$Queues = 64,
    [string]$BrokerContainer = 'll-rmq-broker',
    [string]$NameServer = 'rmqnamesrv:9876',
    [string]$Cluster = 'DefaultCluster'
)

$ErrorActionPreference = 'Continue'

function Test-BrokerReady {
    param([string]$Container)
    $running = docker ps --format '{{.Names}}' 2>$null | Where-Object { $_ -eq $Container }
    return [bool]$running
}

if (-not (Test-BrokerReady -Container $BrokerContainer)) {
    Write-Host "[seckill-topic] 容器 $BrokerContainer 未运行，跳过建 topic" -ForegroundColor Yellow
    exit 1
}

Write-Host "[seckill-topic] 确保 $Topic 为 $Queues 个队列 ..." -ForegroundColor Cyan
$cmd = "sh mqadmin updateTopic -n $NameServer -c $Cluster -t $Topic -r $Queues -w $Queues"
$output = docker exec $BrokerContainer sh -c "$cmd" 2>&1
$code = $LASTEXITCODE

if ($code -ne 0) {
    Write-Host "[seckill-topic] 建 topic 失败（exit $code）：" -ForegroundColor Red
    $output | ForEach-Object { Write-Host "  $_" }
    exit $code
}

$route = docker exec $BrokerContainer sh -c "sh mqadmin topicRoute -n $NameServer -t $Topic" 2>&1
$queues = ($route | Select-String -Pattern '"readQueueNums":\s*(\d+)' | ForEach-Object { $_.Matches[0].Groups[1].Value } | Select-Object -First 1)

if (-not $queues) {
    Write-Host "[seckill-topic] topic 已创建，但读不到队列数，请手工确认" -ForegroundColor Yellow
    exit 0
}

if ([int]$queues -lt $Queues) {
    Write-Host "[seckill-topic] 警告：当前 $queues 个队列，低于期望的 $Queues；批会变小、吞吐下降" -ForegroundColor Yellow
    exit 2
}

Write-Host "[seckill-topic] 就绪：$Topic readQueueNums=$queues" -ForegroundColor Green
exit 0
