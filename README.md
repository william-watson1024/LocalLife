# LocalLife｜本地生活交易平台

> 个人独立开发的本地生活到店消费交易平台，覆盖用户端、商家端、平台管理端和 AI 导购助手。
>
> **151 个 HTTP 接口 · 39 张业务表 · 384 张分片表 · 2100+ 自动化测试用例**

![LocalLife 用户端首页](screenshots/01-user-home.png)

## 项目背景

**LocalLife** 面向本地生活到店消费场景：用户找店、买套餐、领券、下单、到店核销；商家入驻、上菜、核销、看经营数据、做结算；平台负责商家审核、内容运营、订单与资金治理。

项目重点不只是 CRUD：完整跑通「下单 → 支付 → 核销 → 结算 → 售后 → 对账」链路，并针对高并发领券、支付回调、退款一致性、分库分表、异步任务等场景做工程化处理。

- **项目角色：** 个人独立开发（需求、库表、后端、前端、AI 助手、压测与测试）
- **技术栈：** Spring Boot 3.3 / JDK 21 / MySQL 8 / Redis / RocketMQ / ShardingSphere-JDBC / Vue 3 / FastAPI
- **代码规模：** 151 个 HTTP 接口、39 张业务表、384 张分片表

## 主要功能

| 端 | 能力 |
| --- | --- |
| **用户端** | 商家/套餐浏览与搜索、购物车、下单与支付（mock 渠道）、订单与核销码、优惠券领取与限时秒杀、收藏、评价、售后、站内通知、AI 导购助手 |
| **商家端** | 商家入驻与审核、门店资料与营业状态、菜品上下架、核销台、订单与售后、经营数据、店员与权限、结算账单、Excel 定向发券 |
| **平台管理端** | 独立登录与 RBAC、运营看板、商家/用户/订单/评价/售后工单管理、退款与对账、结算导出与批量打款、平台券/活动/公告、操作审计 |
| **AI Agent** | FastAPI + DeepSeek，SSE 流式对话，可查商家、套餐、订单、优惠券，并返回可点击的商家/套餐卡片 |

## 技术栈

| 层 | 选型 |
| --- | --- |
| 后端 | Java 21、Spring Boot 3.3、MyBatis-Plus、JWT（jjwt）、BCrypt、EasyExcel |
| 数据 | MySQL 8、Redis（Redisson）、ShardingSphere-JDBC 5.5 |
| 消息与异步 | RocketMQ（异步发券、超时关单、退款/对账任务） |
| 前端 | Vue 3、Vite、Vue Router、Element Plus |
| AI | Python 3.11、FastAPI、DeepSeek、SSE |
| 工程与质量 | JUnit 5、Mockito、ArchUnit、Checkstyle、PMD、CPD、PIT、k6、sysbench |

## 项目亮点

### 1. 订单并发控制与双层幂等

- 将库存判断与扣减合并为单条条件 UPDATE，固定「商品 → 优惠券」的加锁顺序，降低死锁风险。
- 统一 `requestId` 入口规范化，采用 Redis SET NX 认领（owner 标识 + Lua CAS 释放），结合 MySQL 唯一索引实现双层幂等。
- Redis 回填失败时，通过认领过期与事务外补查恢复原订单。

### 2. 支付回调与退款一致性

- 构建重复通知、重复支付、取消后付款及关单后付款等交易状态矩阵；用 `SELECT ... FOR UPDATE` 解决 RR 隔离级别下快照读与当前读不一致导致的退款记录遗漏。
- 退款任务采用条件 UPDATE 抢占、固定 `out_refund_no`、超时只查不发及指数退避调度，解决多实例竞争与队列饥饿，并通过竞态回归测试验证交易一致性。

### 3. 秒杀券防超发与故障恢复

- 构建 Redis Lua 原子预扣库存与用户领取次数、RocketMQ 异步落库、MySQL 条件 UPDATE 兜底的多级库存控制链路。
- 通过 `claim` 唯一键仲裁看门狗与消息消费者的终态竞争，处理库存漂移、中间件宕机、迟到消息及缓存丢失重放等异常场景，保障库存与领取记录的一致性。

### 4. 高频查询缓存与缓存异常治理

- 秒杀券详情属于读多写少场景，采用 Redis Hash 缓存展示快照：可用券 TTL 600s 叠加 0–180s 随机抖动，缺失/下架写 30s 负缓存，详情缓存与抢券库存 Hash 分离。
- 针对穿透、击穿与雪崩，分别以布隆过滤器 + 负缓存、Redisson 分布式锁 + 锁内二次检查、随机 TTL 处理；布隆按版本发布并带覆盖水位，过滤器丢失或新券未覆盖时受控回源，商家上下架在详情锁内先失效再更新，避免旧状态回填。
- 冷缓存 1,000 QPS 并发实测仅回源 1 次详情 SQL，0 可重试错误；不存在券在 1,000 QPS 下被布隆挡到 0 条详情 SQL；热缓存 4,000 QPS 下 p95 7.7ms、0 回源；同机 `/api/health` 基线上限约 6,000 QPS。

### 5. 定向发券批处理与断点续传

- 采用 Excel 流式解析、5000 行分批读写及读取/分发双消费者机制，通过批次台账与检查点实现中断续发、失败重试及运营定点续传。
- 利用根任务唯一键 `(root_task_id, user_id)` 防止跨任务重复发券。
- 失败明细采用 Keyset 游标分页与 `(task_id, row_no, id)` 复合索引，深分页耗时约为 Offset 分页的 **1/4.6**。

### 6. 分库分表与跨分片查询治理

- 基于 ShardingSphere-JDBC 实现 **2 库 × 32 表** 分片，采用订单号嵌入逻辑分片基因（`user_id % 1024`），实现支付回调、退款及关单场景的单号直接路由，避免跨分片广播查询。
- 通过展示快照冗余与商家维度读模型，将跨分片 JOIN 产生的物理 SQL 数量从 **2048 条降至 64 条，再收敛至 1 条**。

## 工程质量

- 后端累计 **2100+ 自动化测试用例**，覆盖订单、支付、退款、秒杀、分库分表、权限等核心链路。
- 使用 **ArchUnit** 约束模块依赖与分层架构，结合 **Checkstyle、PMD、CPD、PIT 变异测试** 建立代码质量与测试有效性检查。
- 用 **k6 / sysbench** 做单机容量与瓶颈归因，压测与验收记录沉淀在 `docs/`。

## 界面预览

### 用户端

| 门店与套餐 | 优惠券 |
| --- | --- |
| ![用户端门店列表](screenshots/02-user-merchants.png) | ![用户端优惠券](screenshots/03-user-coupons.png) |

### 商家端

| 经营数据 | 菜品管理 |
| --- | --- |
| ![商家端经营数据](screenshots/04-merchant-dashboard.png) | ![商家端菜品管理](screenshots/05-merchant-products.png) |

### 平台管理端

| 运营看板 | 订单管理 |
| --- | --- |
| ![管理端运营看板](screenshots/06-admin-dashboard.png) | ![管理端订单管理](screenshots/07-admin-orders.png) |

### AI 导购助手

![AI 助手对话](screenshots/08-agent-chat.png)

## 演示账号

| 端 | 入口 | 账号 | 密码 | 说明 |
| --- | --- | --- | --- | --- |
| 用户端 | `/login` | `13900000001` | `admin` | 普通用户，内置演示数据 |
| 商家端 | `/merchant/verify` | `13800000001` ~ `13800000030` | `merchant123` | 30 家门店各一个店长 |
| 管理端 | `/admin/login` | `admin` | `admin` | 超级管理员，RBAC 全权限 |

三个登录页都有「填入演示账号」按钮，可直接体验。演示账号仅用于本地，上线前请删除或改密。

## 快速开始

```powershell
# 一键：容器 + 后端 + Agent + 前端，健康检查通过后返回
make

# 或者手动
docker compose up -d
.\run.ps1
.\agent\run.cmd
cd web; npm install; npm run dev
```

| 服务 | 地址 |
| --- | --- |
| 前端 | http://127.0.0.1:5173 |
| 后端 Swagger | http://127.0.0.1:8080/swagger-ui.html |
| Agent 健康检查 | http://127.0.0.1:8000/api/agent/health |

环境要求、数据库迁移、Agent key 配置和排障见 **[start.md](start.md)**。

## 目录结构

```text
LocalLife/
├── src/main/java/com/locallife/   # Spring Boot 后端
├── web/                           # Vue 3 前端（用户端 / 商家端 / 管理端）
├── agent/                         # FastAPI AI 助手
├── db/                            # 建表、种子数据、分片表、增量迁移
├── scripts/                       # 启动编排与代码质量守卫
├── screenshots/                   # README 界面截图
├── docs/                          # 设计、压测、验收文档（本地）
└── start.md                       # 启动与排障说明
```

## 说明

- 支付渠道为 **mock 渠道**，用于在本地跑通支付、退款、对账链路；接入真实微信/支付宝需要商户号与公网回调地址。
- `docs/` 存放设计、决策、压测与验收记录，默认不纳入 Git。
