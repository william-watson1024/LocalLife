# 定向发券 V1/V2 性能测试

> 目录与 `docs/` 分开：这里放可复用的压测脚本、结果摘要和报告；模块设计与实现细节见
> [742 定向发券](../../docs/700-模块设计/742-定向发券.md)。
> 测试数据（用户/券 SQL、Excel、后端日志、jar）不提交，生成在 `target/perf/coupon-task/`。

## 一、结论

10,000 人名单、同一台开发机（MySQL/Redis/RocketMQ 单机 Docker）、V1/V2 各一张独立定向券
（`total_count=10000`、`per_user_limit=1`），V1 临时用 `--coupon.task.v1-max-users=10000` 放开 1,000 人上限：

| 指标 | V1 | V2 |
| --- | ---: | ---: |
| 创建接口耗时 | 330 ms | 387 ms |
| 创建后到终态（含异步解析、排队） | **413.7 s** | **4.79 s** |
| 纯执行段（`started_at`→`finished_at`） | 413 s | 3 s |
| 执行吞吐（创建→终态） | ≈24 人/s | ≈2,088 人/s |
| 结果 | 10,000 成功 / 0 失败 | 10,000 成功 / 0 失败 |
| `issued_count` / `user_coupon` | 10,000 / 10,000 | 10,000 / 10,000 |
| 批次台账 | 不使用 | 2 批 × 5,000，全部 DONE |
| 站内通知 | 10,000 条逐条插入 | 10,000 条按批插入 |

V2 端到端耗时约为 V1 的 **1/86**（86 倍差距），只看 RUNNING→终态约 **1/130**
（412.1 s vs 3.17 s）。两边都是 10,000 成功、0 失败。

### 差异原因

- V1 每人至少 6 次往返：root 幂等查询、查用户、查限领、Redis 扣库存、MySQL 扣库存、插 `user_coupon`；
  2026-12-05 起再加一条 `user_notification`。10,000 人 profile：
  `root=11.4 s`、`user=9.5 s`、`limit=11.2 s`、`redis=12.0 s`、`dbDeduct=116.2 s`、
  `insert=250.3 s`、`progress=1.2 s`，合计约 412 s。`insert` 里既有逐人写券，也有逐人通知。
- V2 按 5,000 一批：reader 读 10,000 行 404 ms；两个批次并行分发，
  dispatch 分别 2.82 s / 2.68 s，其中批量插券 2.11 s / 2.09 s、批量查用户 0.52 s / 0.42 s；
  通知按批写入，不按人插入。

与 2026-11-24 首轮相比：V1 从 293.75 s 涨到 413.7 s，主要增量是逐人站内通知；
V2 从 21.66 s 降到 4.79 s，来自并行批次 + 批量通知 + 首次批次跳过多片查询。

## 二、测试方法

1. `seed.py` 生成 10,000 个 `user`（默认 id 200001–210000，手机号 `19800000001` 起）、
   两张 `sale_mode=3` 定向券（默认 880001 / 880002）、一份 10,000 行 Excel（首列 `userId`）。
2. SQL 导入本地 `ll-mysql`，Excel 留在本地供上传。
3. 后端以 `coupon.task.engine=v1` 启动，同时放开 `v1-max-users`。
4. 商户账号登录，`POST /api/merchant/coupon-tasks?templateId=...` 上传 Excel，每 500 ms 轮询详情到终态。
5. 记录：创建接口耗时、创建→终态、`started_at`→`finished_at`、成功/失败数、批次台账。
6. 停服换成 `engine=v2`，换第二张券重跑同一份名单。

## 三、复现步骤

前置：JDK 21、Maven、Docker（`ll-mysql` / `ll-redis` / `ll-rmq` 已起）、
`target/locallife-server-0.1.0.jar` 已构建（`.\run.ps1` 会构建并启动，或 `mvn -B -DskipTests package`）。

```powershell
# 1. 造数（需要 python + openpyxl）
python perf/coupon-task/seed.py

# 2. 导入
docker cp target/perf/coupon-task/seed-users.sql ll-mysql:/tmp/seed-users.sql
docker exec ll-mysql sh -c "mysql -ull -pll123456 < /tmp/seed-users.sql"
docker cp target/perf/coupon-task/coupons.sql ll-mysql:/tmp/coupons.sql
docker exec ll-mysql sh -c "mysql -ull -pll123456 < /tmp/coupons.sql"

# 3. V1：切引擎 -> 建任务并轮询
powershell -NoProfile -ExecutionPolicy Bypass -File perf/coupon-task/restart-server.ps1 -Engine v1 -V1MaxUsers 10000
powershell -NoProfile -ExecutionPolicy Bypass -File perf/coupon-task/run-bench.ps1 `
  -Label V1 -TemplateId 880001 -Xlsx target/perf/coupon-task/bench-10000.xlsx `
  -OutFile target/perf/coupon-task/v1.json

# 4. V2：切回默认引擎 -> 换一张券重跑
powershell -NoProfile -ExecutionPolicy Bypass -File perf/coupon-task/restart-server.ps1 -Engine v2
powershell -NoProfile -ExecutionPolicy Bypass -File perf/coupon-task/run-bench.ps1 `
  -Label V2 -TemplateId 880002 -Xlsx target/perf/coupon-task/bench-10000.xlsx `
  -OutFile target/perf/coupon-task/v2.json
```

换券重跑时用 `seed.py --v1-template` / `--v2-template` 指定新 id；`coupons.sql` 是普通 `INSERT`，
主键冲突会整条失败，不会覆盖已有券的 `issued_count`。

核对 SQL（默认券 id）：

```sql
SELECT id, total_count, issued_count FROM locallife.coupon_template WHERE id IN (880001, 880002);
SELECT task_id, batch_no, user_count, success_count, status FROM locallife.coupon_task_batch;
```

## 四、结果文件

- `results/v1-10000.json`、`results/v2-10000.json`：创建/轮询/终态时间线、任务 id、成功失败数、`dbExecMs`。
- 本次运行的 Excel、服务端日志在 `target/perf/coupon-task/`（gitignore，不入库）。

## 五、边界

- 单机、单轮、无预热；MySQL/Redis/RocketMQ 与其他后台任务共用，未做隔离。
- V1 生产默认上限 1,000 人，本次为公平对比临时放开；正常配置下 V1 不会接 10,000 人任务。
- 只测了 10,000 行，未覆盖 100,000 行、并发任务、Redis/MQ 故障注入。
- 结果只说明「同一台开发机、同一份名单」下的差距，不是生产容量结论。
