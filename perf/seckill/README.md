# 秒杀性能测试

> 目录与 `docs/` 分开：这里放可复用的压测脚本、结果摘要和报告。
> 测试数据（tokens、seed-users.sql、日志、k6.exe）不提交，生成在 `target/perf/`。

## 一、结论

5000 张券、1000 QPS × 10s，Redis Streams + 批量落库：

| 指标 | 结果 |
| --- | ---: |
| 请求数 | 8,260（k6 冷启动丢弃 1,741） |
| 实际 QPS | 688.3 |
| QUEUED / 售罄 | 5,000 / 3,091 |
| 错误 | 0 |
| p95 | 2,617.6ms |
| 排空 | **5.16s** |
| issued | **5,000 / 5,000** |
| 用户券 | **5,000** |
| 成功 claim | **5,000** |
| stock / pending | 0 / 0 |
| **consumer TPS** | **约 970/s（约 25x）** |
| 端到端 TPS | 约 330（含 10s 压测） |

没有超卖：issued=5000、券=5000、stock=0。  
另有 169 条 `SEND_FAILED` claim，是同步发送超时留下的失败终态，不影响 5000 张成功券。

## 二、拒绝路径 QPS

| 目标 QPS | 实际 QPS | p95 | k6 丢弃 |
| ---: | ---: | ---: | ---: |
| 1000 | 998.8 | 12.1ms | 0 |
| **1500** | **1499.3** | **26.4ms** | **0** |
| 2000 | 1852.8 | 823.1ms | 1,014 |
| 2500 | 1964.5 | 1168.8ms | 3,482 |

结论：拒绝路径 1500 QPS 稳定；2000 开始拐弯，主要是同机 k6/loopback 限制。

## 三、防超卖数据

| 场景 | 请求 | issued | 用户券 | 成功 claim | 失败 claim | stock | pending |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1000 VU 抢 100 张 | 1,000 | 100 | 100 | 100 | 0 | 0 | 0 |
| 10s 1 万抢 500 张 | 10,001 | 500 | 500 | 500 | 0 | 0 | 0 |
| **Streams 抢 5000 张** | 8,260 | **5,000** | **5,000** | **5,000** | 169 | **0** | **0** |

## 四、成功购买 / 落库 QPS

| 方案 | consumer TPS |
| --- | ---: |
| 单条 consumer | 约 39 |
| List outbox + 轮询 | 约 432 |
| **Streams + 每 shard worker** | **约 970** |

Streams 5000 张的最终落库：

```text
5000 张成功券 / 5.16s ≈ 970 张/s
```

- `coupon_template.issued_count = 5000`
- `user_coupon = 5000`
- `coupon_claim` 成功 = 5000
- 失败 claim = 169（SEND_FAILED）
- Redis stock = 0
- pending = 0

## 五、脚本

```text
perf/seckill/
  README.md
  seed.mjs                 # 60k 用户 + 模板 + JWT
  run-k6.ps1               # k6 启动封装
  k6/rate.js               # constant-arrival-rate
  k6/burst-ramp.js         # ramping-vus 突发
  results/
    results-k6.jsonl       # 关键轮次
    streams-5000-summary.json
```

不提交：

- `k6.exe`（约 68MB，自行安装 k6 2.4.0）；
- `tokens.jsonl`、`seed-users.sql`、日志、应用输出。

## 六、运行

### 1. 造数

```powershell
$env:PERF_TEMPLATE_ID="990001"
$env:PERF_TOTAL="5000"
node perf/seckill/seed.mjs
```

生成到 `target/perf/`：

```text
seed-users.sql
tokens.jsonl
template.sql
cleanup.sql
```

### 2. 导入并初始化

```powershell
docker cp target/perf/seed-users.sql ll-mysql:/tmp/seed-users.sql
docker exec ll-mysql sh -c "mysql -ull -pll123456 < /tmp/seed-users.sql"

docker cp target/perf/template.sql ll-mysql:/tmp/template.sql
docker exec ll-mysql sh -c "mysql -ull -pll123456 < /tmp/template.sql"

$now = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
docker exec ll-redis redis-cli DEL "seckill:coupon:990001" "seckill:coupon:990001:users" "seckill:coupon:990001:pending"
docker exec ll-redis redis-cli HSET "seckill:coupon:990001" `
  stock 5000 stockRevision perf start ($now-600000) end ($now+7200000) `
  total 5000 perUserLimit 1 merchantId 1 thresholdAmount 100.00 discountAmount 20.00 validDays 7
```

### 3. 压测

```powershell
pwsh -File perf/seckill/run-k6.ps1 `
  -Mode rate -Tid 990001 -Rps 1000 -Duration 10 `
  -PreVus 1000 -MaxVus 6000
```

如果 k6 不在 PATH：

```powershell
pwsh -File perf/seckill/run-k6.ps1 `
  -K6 "target/perf/k6/k6-v2.4.0-windows-amd64/k6.exe" ...
```

### 4. 清理

```powershell
docker cp target/perf/cleanup.sql ll-mysql:/tmp/cleanup.sql
docker exec ll-mysql sh -c "mysql -ull -pll123456 < /tmp/cleanup.sql"
```

## 七、边界

- 单机、同机 k6、Windows + Docker Desktop、单模板、单实例；
- 970 TPS 是 5000 张排空阶段的平均，不是无限持续吞吐；
- 入口 p95 仍受 syncSend 影响；
- Redis Streams outbox 先 ACK 后落库，生产要考虑 DB outbox、XAUTOCLAIM、多实例锁和监控；
- 详细决策见 `docs/1300-决策记录/1334-秒杀Outbox批量落库.md`。

## 八、结果文件

- `results/results-k6.jsonl`
- `results/streams-5000-summary.json`
