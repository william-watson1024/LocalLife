# 本地生活智能消费平台

## 跑起来

```powershell
make                          # 一键：容器 + 后端 + Agent + 前端，健康检查通过后返回
make start                    # 停掉三个端口上的进程再起（容器已就绪、不构建）
make run                      # 同 start（旧名）
make status                   # 端口 / 容器 / 进程
make stop                     # 停三个服务，容器保留（make down 连容器一起停）
```

三个长驻服务各开一个窗口，`make` 自己只负责拉起和等健康检查。
全部目标见 `make help`，编排脚本是 `scripts/dev.ps1`。

开发库固定是容器里的 `ll-mysql`（3306，Docker Desktop 启动时随之拉起）。
3306 一次只能有一个 MySQL：本机若另装了原生 MySQL 服务，请让它保持停止、不要自启，
否则会和 `ll-mysql` 抢端口。容器 MySQL 用空数据卷首次初始化时，分片库和 384 张分片表随
`db/sharding/schema-shards.sql` 一起创建；已有数据卷缺分片表时跑 `make db-shards`。
健康检查会确认 `/api/health` 的 `db` 是 `UP`，不是只看进程在不在。

不想用 make 就照旧手动开：

```powershell
docker compose up -d          # MySQL / Redis / RocketMQ
.\run.ps1                     # Java 后端 :8080（自动找 JDK 21）
.\agent\run.cmd               # Python Agent :8000（首次自动建 .venv）
cd web; npm install; npm run dev   # 前端 :5173
```

`docker compose up -d` 会同时拉起 `ll-mysql`、Redis 和 RocketMQ。如果 3306 已被外部 MySQL
占用（例如本机原生服务被误启动），`ll-mysql` 会因端口冲突起不来——先停掉外部实例再重试。

- Swagger: http://127.0.0.1:8080/swagger-ui.html
- Agent 健康检查: http://127.0.0.1:8000/api/agent/health
- 前端: http://127.0.0.1:5173 （`/api/agent` 代理到 8000，其余 `/api` 代理到 8080）

## 表

`db/init/schema.sql` / `seed.sql` 只在数据卷为空时自动执行。手工执行：

```powershell
docker exec ll-mysql sh -c "mysql -uroot -proot123 locallife < /docker-entrypoint-initdb.d/schema.sql"
docker exec ll-mysql sh -c "mysql -uroot -proot123 locallife < /docker-entrypoint-initdb.d/seed.sql"
```

`schema.sql` 里全部是 `CREATE TABLE IF NOT EXISTS`，第一条命令可以重复执行；在已有数据卷上直接跑只会补缺失的表
（`agent_conversation`、`agent_message` 也走这条），不会清空商家/订单/退款数据，不需要 `docker compose down -v`。
`seed.sql` 不是幂等的，只在空数据卷初始化时执行。

已有数据卷升级（秒杀券 / 多张领取 / canonical ID / 预扣 attempt）需要跑 `db/migrate/003`、`004`、`005`、`006`。
定向发券还需要跑 `db/migrate/011-coupon-task.sql`（任务表 + `user_coupon` 任务字段/唯一键），用法见该文件头。
005 会把存量 `coupon_claim.claim_id`、`orders.request_id` 回填成小写，并把第三方
`channel_trade_no` 改成二进制 collation；执行前先看脚本里的冲突预检查询。
PowerShell 管道传中文注释可能乱码，推荐先 `docker cp` 进容器再重定向：

```powershell
docker cp db\migrate\003-coupon-seckill.sql ll-mysql:/tmp/003.sql
docker exec ll-mysql sh -c "mysql -uroot -proot123 locallife < /tmp/003.sql"
docker cp db\migrate\004-coupon-multi-claim.sql ll-mysql:/tmp/004.sql
docker exec ll-mysql sh -c "mysql -uroot -proot123 locallife < /tmp/004.sql"
docker cp db\migrate\005-canonical-ids.sql ll-mysql:/tmp/005.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/005.sql"
docker cp db\migrate\006-claim-attempt-id.sql ll-mysql:/tmp/006.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/006.sql"
```

商家演示数据（30 个店长账号、30 个下架菜品、6 个售罄套餐）在已有数据卷上同样用 `docker cp` + 重定向执行，可重复执行：

```powershell
docker cp db\migrate\014-merchant-demo-data.sql ll-mysql:/tmp/014.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/014.sql"
```

商家门店开业状态（`merchant.open_status`）需要跑 `db/migrate/015-merchant-open-status.sql`；已有数据卷**必须先执行再加新后端**，否则查询 `open_status` 会报 `Unknown column`。脚本幂等，只补列和回填，不会把已停业的店改回营业：

```powershell
docker cp db\migrate\015-merchant-open-status.sql ll-mysql:/tmp/015.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/015.sql"
```

商家侧新增能力（店员角色 / 订单售后读模型 / 结算账单 / 站内通知）对应 `016`–`019`，建议按顺序执行；016 加 `merchant_staff.role`，**必须先于新后端执行**，017–019 都是幂等建表：

```powershell
docker cp db\migrate\016-merchant-staff-role.sql ll-mysql:/tmp/016.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/016.sql"
docker cp db\migrate\017-merchant-order-read-model.sql ll-mysql:/tmp/017.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/017.sql"
docker cp db\migrate\018-merchant-settlement.sql ll-mysql:/tmp/018.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/018.sql"
docker cp db\migrate\019-merchant-notification.sql ll-mysql:/tmp/019.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/019.sql"
```

用户侧新增能力（个人中心/收藏/售后/评价/通知/购物车多菜品）对应 `020`–`024`，建议按顺序执行；**020–024 必须先于新后端执行**：

```powershell
docker cp db\migrate\020-user-favorite.sql ll-mysql:/tmp/020.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/020.sql"
docker cp db\migrate\021-user-after-sale.sql ll-mysql:/tmp/021.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/021.sql"
docker cp db\migrate\022-user-review.sql ll-mysql:/tmp/022.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/022.sql"
docker cp db\migrate\023-user-notification.sql ll-mysql:/tmp/023.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/023.sql"
```

购物车/多菜品迁移 `024` 会跨 `locallife / locallife_0 / locallife_1` 三个库，并给 64 张物理订单表补 `items_json`；**不要带默认库参数**，必须用 mysql 客户端执行（文件内用了 `DELIMITER`）：

```powershell
docker cp db\migrate\024-user-cart.sql ll-mysql:/tmp/024.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 < /tmp/024.sql"
```

执行后最后一行应输出 `orders.items_json coverage = 64/64`。

评价隐藏（管理端）需要 `025-review-status.sql`，**必须先于新后端执行**（否则评价查询/插入会报未知列 `status`）：

```powershell
docker cp db\migrate\025-review-status.sql ll-mysql:/tmp/025.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/025.sql"
```

管理端操作审计与单店佣金率需要 `026`、`027`；两者都是默认库幂等变更，**必须先于新后端执行**：

```powershell
docker cp db\migrate\026-admin-audit-log.sql ll-mysql:/tmp/026.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/026.sql"
docker cp db\migrate\027-merchant-commission.sql ll-mysql:/tmp/027.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/027.sql"
```

独立管理员账号/RBAC 需要 `028`（默认库幂等建表 + 从旧 `user.phone='admin'` 复制初始超管），**必须先于新后端执行**：

```powershell
docker cp db\migrate\028-admin-user.sql ll-mysql:/tmp/028.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/028.sql"
```

执行后管理端登录改为用户名 `admin`（密码沿用旧管理员密码）。

平台活动/公告需要 `029`（默认库幂等建表，平台券无需 DDL）：

```powershell
docker cp db\migrate\029-platform-activity-announcement.sql ll-mysql:/tmp/029.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/029.sql"
```

全状态订单索引/售后工单/结算异步导出需要 `030`–`033`：

```powershell
docker cp db\migrate\030-admin-order-index.sql ll-mysql:/tmp/030.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/030.sql"
docker cp db\migrate\031-after-sale-ticket.sql ll-mysql:/tmp/031.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/031.sql"
docker cp db\migrate\032-dashboard-indexes.sql ll-mysql:/tmp/032.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 < /tmp/032.sql"
docker cp db\migrate\033-settlement-export-task.sql ll-mysql:/tmp/033.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 < /tmp/033.sql"
```

ID 规则见 `docs/300-系统架构/310-外部ID与幂等键规范.md`；存量 Redis 里旧大小写 key
需要等 TTL 或按该文档清理。

## Agent（Python）

Agent 单独放在 `agent/`，是 FastAPI 服务，直连 MySQL/Redis 并校验与 Java 后端相同的 JWT。
第一次运行会创建 `agent/.venv` 并安装依赖；DeepSeek key 填在 `agent/.env`：

```powershell
# agent\.env
DS_API_KEY=sk-...
```

```powershell
.\agent\run.cmd
```

`run.cmd` 只是带 `-ExecutionPolicy Bypass` 调 `run.ps1`；如果本机 PowerShell 已允许本地脚本，
也可以直接运行 `.\agent\run.ps1`。

没有 key 时服务仍能启动，聊天返回 HTTP 200 + body `code=1000`（「Agent 未配置模型密钥」）。
关键约定：

- 上下文只带最近 19 条历史 + 本轮 user，共 20 条；再按 `AGENT_HISTORY_MAX_CHARS` 从最旧开始裁剪，至少保留最近一组 user/assistant。
- 同一会话并发时，第二个请求在开流前返回 HTTP 409 + code 409；锁在 MySQL 锁表里，不依赖 Redis。
- token 预算和推荐引用只存 Redis，不落库；引用版本是本轮 assistant 消息 id。
- 整次 DeepSeek 调用有硬截止时间（默认 30 秒），不依赖读取间隔超时。
- 限流从用户首条有效请求起 3600 秒内 20 条；`enabled` / 缺 key 检查在扣额度之前。
- 先保存本轮 user 消息再调模型；`meta.messageId` 是本轮 user 消息 id，上游失败时保留该消息。
- Python 默认接受 Java 可能签发的 `HS256/HS384/HS512`，可用 `JWT_ALGORITHMS` 收紧。

接口：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `POST` | `/api/agent/chat` | 发消息，成功返回 SSE：`meta → message → done` |
| `GET` | `/api/agent/conversations` | 本人最近 20 个会话 |
| `GET` | `/api/agent/conversations/{id}` | 本人会话消息，按 id 升序；别人的会话 404 |

Agent 路由按真实 HTTP 状态码返回（401/400/404/409/429/502）；其余旧接口仍是 HTTP 200 + body code。

## 已完成

注册登录、商家、套餐、领券列表/我的券、**商家建券**、**商家自助注册**、**商家菜品上下架（含新增/编辑）**、**商家门店资料与开业状态**、**商家经营数据（核销流水/营收，核销口径）**、**店员角色与权限（店长/店员）**、**商家订单/售后读模型**、**商家结算账单与打款记录**、**商户站内通知（铃铛/未读/已读）**、**用户个人中心/改密/短信找回**、**用户收藏（商家/套餐）**、**用户售后原因与进度**、**用户评价评分**、**用户站内通知**、**购物车与同商家多菜品订单**、**管理端独立登录/看板/订单/用户/评价**、**管理端商家详情/单店佣金/操作审计**、**独立管理员账号/RBAC/管理端改密**、**平台券/活动/公告管理**、**全状态管理端订单/售后工单**、**人工退款终态与结算异步导出/批量打款**、**限时秒杀券（Redis 预扣 + RocketMQ 异步 + DB 兜底）**、多张领取、**商家定向发券（Excel + V1/V2 批量分发 + 失败重试/继续发放）**、订单查询、取消订单、**下单**、**超时关单**、**支付回调（mock 渠道）**、**退款任务**、**退款人工处理**、**对账与差异处理**、**平台商家管理**、**商户登录限流/改密**、**Agent 对话（Python/FastAPI + DeepSeek Flash + SSE）**、Vue 单页。

## 剩下的（TODO 在代码里标了）

| 位置 | 任务 |
| --- | --- |
| ~~`CouponTemplateMapper.deductIssuedCount`~~ | ✅ 已改成条件更新，`CouponConcurrencyTest` 覆盖（100 线程抢 10 张） |
| ~~`OrderService.create`~~ | ✅ 已实现：先扣库存后锁券、金额服务端算、`OrderCreateService` 做幂等 |
| ~~支付回调 / 超时关单~~ | ✅ 超时用 RocketMQ 定时消息 + 兜底扫描；支付回调走 mock 渠道 |
| ~~退款只落库不执行~~ | ✅ `RefundJob` 扫待退款单，抢占后调渠道，超时转查询而不是重发起 |
| ~~对账~~ | ✅ `ReconJob` 每天拉账单和 `payment_record` 比对，差异落 `recon_diff`（只报告不自动修） |
| 真实渠道 | 微信/支付宝接入，需要商户号 + 公网回调地址 |

## 端口

| 服务 | 端口 |
| --- | --- |
| Java 后端 | 8080 |
| Python Agent | 8000 |
| 前端 | 5173 |
| MySQL | 3306 |
| Redis | 6379 |
| RocketMQ NameServer | 9876 |
| RocketMQ 控制台 | 8180 |
## 调试账号

| 项 | 值 |
| --- | --- |
| 账号 | admin |
| 密码 | admin |
| 角色 | 管理员（`is_admin = 1`，退款/对账这类运维接口只对管理员开放） |
| 来源 | db/init/seed.sql 内置 |

phone 列存的是字符串 admin，不满足手机号正则，**只能登录、不能注册**，也不会收到短信。

> 上线前请从 seed.sql 删除，或直接把这条记录从库里删掉。

### 商家演示账号

| 项 | 值 |
| --- | --- |
| 手机号 | 13800000001 - 13800000030 |
| 密码 | merchant123 |
| 覆盖 | 30 家商家各一个店长，手机号后缀与 `merchant.id` 一致（13800000001 是商家 1 蜀九香店长） |
| 来源 | `db/init/seed.sql` 内置；已有数据卷执行 `db/migrate/014-merchant-demo-data.sql` 补齐（此前只有 13800000001） |
| 状态 | `merchant_staff.status = 0`（正常） |

仅用于本地演示，上线前必须删除这些账号或改掉统一密码。

### 用户演示账号

| 项 | 值 |
| --- | --- |
| 手机号 | 13900000001 |
| 密码 | admin |
| 角色 | 普通用户（`is_admin = 0`），C 端登录页的「填入演示账号」按钮填的就是它 |
| 来源 | `db/init/seed.sql` 内置；seed 只在空数据卷初始化时执行，已有数据卷手工执行 seed 末尾那段 `INSERT INTO user ...` 即可（可重复执行，冲突时只把密码改回演示密码） |

