# 优惠券详情查询压测

> 目录与 `docs/` 分开：这里放可复用的压测脚本、结果摘要和报告；完整分析见
> [994 高频优惠券查询压测](../../docs/900-测试方案/994-高频优惠券查询压测.md)。
> 测试数据（券 SQL、JWT、日志）不提交，生成在 `target/perf/coupon-query/`。

## 一、结论

测对象：`GET /api/coupons/templates/{templateId}`（Redis 快照 + 布隆 + 分布式锁 + TTL 抖动）。
前提改动：券查询跳过用户状态回库校验，热路径 0 条 SQL。

| 场景 | 结果 |
| --- | --- |
| 热缓存 1,000 / 2,000 / 3,000 QPS | p95 2.1 / 2.1 / 2.6ms，0 错误，0 回源 |
| 热缓存 4,000 QPS | p95 7.5ms，0 错误，0 回源 |
| 热缓存 5,000 QPS | p95 5.9ms，93 次 TCP 建连被拒（0.04%） |
| 冷缓存击穿 200 / 500 / 1,000 QPS | 每档只回源 **1 次**，0 可重试错误 |
| 不存在券 500 / 1,000 QPS | 全部 404，详情 SQL **0** |
| accept 队列放大后 5,000 / 6,000 QPS | p95 35.8 / 62.7ms，k6 丢弃上升 |
| 基线对照 `/api/health` | 实测上限约 5,800–6,300 QPS |

单机稳定工作点：**4,000 QPS 左右（3,500–4,500 区间）**，约为同机 `/api/health` 上限（约 6,000 QPS）的 70%，**不是应用极限**。5,000 以上本轮没测准：同配置单轮 p95 波动约 ±30%，更像是压测端连接爬坡，但不足以排除应用侧排队。

## 二、脚本

```text
perf/coupon-query/
  seed.mjs            # 200 张秒杀券 + 1 个手签 JWT
  run-ladder.ps1      # 阶梯执行 + MySQL general log 计数 + Redis 计数
  k6/detail.js        # constant-arrival-rate，hot / cold / miss 三种模式
  k6/health.js        # 基线对照：同机 /api/health 的上限
  results/            # 默认配置 10 档结果
  results-tuned/      # accept-count=1000 / max-connections=16384 归因实验
```

不提交：`target/perf/coupon-query/` 下的 seed SQL、token、k6、日志。

## 三、运行

前置：Docker（`ll-mysql` / `ll-redis` / `ll-rmq`）、JDK 21、k6 v2.4.0。

```powershell
# 1. 造数
node perf/coupon-query/seed.mjs
docker cp target/perf/coupon-query/coupons.sql ll-mysql:/tmp/coupons.sql
docker exec ll-mysql sh -c "mysql -ull -pll123456 < /tmp/coupons.sql"

# 2. 启动应用（含发券前那次提交的改动）
.\run.ps1 -SkipBuild

# 3. 跑阶梯
powershell -NoProfile -ExecutionPolicy Bypass -File perf/coupon-query/run-ladder.ps1

# 单档
powershell -NoProfile -ExecutionPolicy Bypass -File perf/coupon-query/run-ladder.ps1 -Only cold-1000

# 归因实验（换端口参数重启应用后跑）
.\run.ps1 -SkipBuild   # 实际用 java -jar ... --server.tomcat.accept-count=1000 --server.tomcat.max-connections=16384
powershell -NoProfile -ExecutionPolicy Bypass -File perf/coupon-query/run-ladder.ps1 -Only hot-5000 -OutDir target/perf/coupon-query/results-tuned
```

k6 不在 PATH 时用 `-K6 "target/perf/k6/k6-v2.4.0-windows-amd64/k6.exe"`。

## 四、边界

- 单机、Windows、Docker Desktop；k6 与应用同机，5,000 以上客户端先饱和。
- 单实例、单模板热点、无 GC 调优、无网络延迟注入。
- 只测详情查询；列表分页与「我的券」不在本轮范围。
