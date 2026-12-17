# LocalLife 启动说明

README 介绍项目，本文件负责「怎么在本地跑起来」。默认环境是 Windows + PowerShell。

## 1. 环境要求

| 依赖 | 要求 | 用途 |
| --- | --- | --- |
| Docker Desktop | 运行中 | MySQL / Redis / RocketMQ |
| JDK 21 | `JAVA_HOME` 指向 21，或 `~\.jdks` 下有 21 | 后端构建与运行 |
| Maven | `mvn` 在 PATH | 构建后端 jar |
| Node.js / npm | 18+，`npm` 在 PATH | 前端 |
| Python | 3.11+，`python` 在 PATH | Agent，首次运行自动建 `.venv` |
| GNU make | 可选，建议装 | 一键启动 |

端口占用：`8080` 后端、`8000` Agent、`5173` 前端、`3306` MySQL、`6379` Redis、`9876` / `8180` RocketMQ。

## 2. 一键启动

```powershell
make
```

`make` 会依次完成：`docker compose up -d` → 等待 MySQL / Redis / RocketMQ healthy → 构建后端 → 分别拉起后端、Agent、前端 → 轮询健康检查（后端要求 `/api/health` 的 `db` 为 `UP`）。

常用命令：

| 命令 | 作用 |
| --- | --- |
| `make` | 首次启动、容器没起、改了 Java 代码要重新构建 |
| `make start` | 容器已在跑，只重启三个服务，不构建 |
| `make status` | 查看端口、容器和进程 |
| `make stop` | 停三个服务，容器保留 |
| `make down` | 连容器一起停，数据卷保留 |
| `make clean` | 清空数据卷（要输 `yes`，慎用） |
| `make db-shards` | 补分片库和 384 张分片表（幂等） |
| `make help` | 查看全部目标 |

完整编排细节见 `docs/1200-运行与部署/1210-本地一键启动.md`。

## 3. 手动启动

```powershell
docker compose up -d

.\run.ps1                     # Java 后端 :8080，自动找 JDK 21
.\agent\run.cmd               # Python Agent :8000，首次自动建 .venv

cd web
npm install
npm run dev                   # 前端 :5173
```

三个长驻服务各开一个窗口；关掉窗口服务就停。

## 4. 访问地址

| 服务 | 地址 |
| --- | --- |
| 前端 | http://127.0.0.1:5173 |
| 后端 Swagger | http://127.0.0.1:8080/swagger-ui.html |
| Agent 健康检查 | http://127.0.0.1:8000/api/agent/health |

前端开发服务器把 `/api/agent` 代理到 `8000`，其余 `/api` 代理到 `8080`。

## 5. 演示账号

| 端 | 入口 | 账号 | 密码 |
| --- | --- | --- | --- |
| 用户端 | `/login` | `13900000001` | `admin` |
| 商家端 | `/merchant/verify` | `13800000001` ~ `13800000030` | `merchant123` |
| 管理端 | `/admin/login` | `admin` | `admin` |

三个登录页都有「填入演示账号」按钮。账号仅用于本地演示，上线前删除或改密。

## 6. 数据库

开发库固定是容器里的 `ll-mysql`（`3306`，随 Docker Desktop 拉起）。

- **空数据卷首次启动**：自动执行 `db/init/schema.sql` 和 `db/init/seed.sql`。
- `schema.sql` 全是 `CREATE TABLE IF NOT EXISTS`，可重复执行；`seed.sql` 不是幂等的，只在空卷初始化时跑。
- **已有数据卷升级**：按 `db/migrate/` 下的编号顺序执行（当前到 `035`）。

通用执行方式：

```powershell
docker cp db\migrate\035-verification-outbox.sql ll-mysql:/tmp/035.sql
docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/035.sql"
```

迁移分组：

| 脚本 | 内容 |
| --- | --- |
| `001`–`002` | 订单 `request_id`、Agent 消息 UI |
| `003`–`006` | 秒杀券、多张领取、ID 大小写规范化、claim attempt |
| `007`–`010` | 券码路由、券详情索引、核销快照、商家核销 |
| `011`–`013` | 定向发券任务、已发时间、失败游标 |
| `014` | 商家演示数据（30 个店长、下架菜品、售罄套餐） |
| `015` | 门店营业状态 |
| `016`–`019` | 店员角色、商家订单读模型、结算、站内通知 |
| `020`–`024` | 收藏、售后、评价、通知、购物车（`024` 跨库） |
| `025`–`027` | 评价状态、操作审计、单店佣金 |
| `028`–`029` | 管理端独立账号 / RBAC、平台活动 / 公告 |
| `030`–`033` | 全状态订单索引、售后工单、看板索引、结算异步导出 |
| `034` | 商家入驻审核状态 |
| `035` | 核销同步待办。先初始化两个分片库，再执行本迁移，最后启动新版后端 |

几个注意点：

- `005` 会把存量 `coupon_claim.claim_id`、`orders.request_id` 回填成小写。
- `016`、`020`–`024`、`025`、`026`–`028`、`034`、`035` 必须先于新后端执行，否则会报未知列 / 表；`030`–`033` 涉及新页面与索引，建议一起执行。
- `024`、`032`、`033` 跨库或不带默认库；`024`、`032`、`034` 用了 `DELIMITER`，必须用 mysql 客户端执行，不要用 `mysql -e`。
- 分片库 / 分片表缺失时跑 `make db-shards`（只对容器 MySQL 生效）。
- 想彻底重来：`make clean` 输 `yes` 删数据卷，再 `make`。

## 7. Agent 配置

Agent 的 DeepSeek key 填在 `agent\.env`：

```powershell
# agent\.env
DS_API_KEY=sk-...
```

没有 key 服务也能启动，聊天接口返回 HTTP 200 + body `code=1000`（「Agent 未配置模型密钥」）。

## 8. 常见问题

| 症状 | 处理 |
| --- | --- |
| `Docker 不可用` | 先启动 Docker Desktop，`docker info` 能通再执行 `make` |
| 3306 被占用 / 两个 MySQL 抢端口 | 开发库是容器 `ll-mysql`；停掉本机原生 MySQL 服务并设为手动 |
| 后端 `db: DOWN` 或 `Access denied ... locallife_0` | 分片库 / 分片表缺失，先 `make db-shards`；确认 3306 连的是 `ll-mysql` |
| 端口被 IDEA 或旧进程占用 | `make start` 会先停掉 8080 / 8000 / 5173 上的进程再起 |
| `jar 正被运行中的后端打开` | 先停掉 8080 上的进程，再 `make build` |
| RocketMQ broker 起不来 | Docker Desktop 内存给到 4G 以上 |
| 前端第一次启动很慢 | 首次要 `npm install` |
| 想看 MyBatis 的 SQL | 默认不打；本地建 `application-local.yml` 覆盖 `log-impl`，详见 `docs/1200-运行与部署/1210-本地一键启动.md` |

## 9. 端口一览

| 服务 | 端口 |
| --- | --- |
| Java 后端 | 8080 |
| Python Agent | 8000 |
| 前端 | 5173 |
| MySQL | 3306 |
| Redis | 6379 |
| RocketMQ NameServer | 9876 |
| RocketMQ 控制台 | 8180 |
