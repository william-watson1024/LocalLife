# 本地生活智能消费平台

## 跑起来

```powershell
docker compose up -d          # MySQL / Redis / RocketMQ
.\run.ps1                     # 后端 :8080（自动找 JDK 21）
cd web; npm install; npm run dev   # 前端 :5173
```

- Swagger: http://127.0.0.1:8080/swagger-ui.html
- 前端: http://127.0.0.1:5173 （已配 /api 代理到 8080）

## 表

`db/init/schema.sql` / `seed.sql` 只在数据卷为空时自动执行。手工执行：

```powershell
docker exec ll-mysql sh -c "mysql -uroot -proot123 locallife < /docker-entrypoint-initdb.d/schema.sql"
docker exec ll-mysql sh -c "mysql -uroot -proot123 locallife < /docker-entrypoint-initdb.d/seed.sql"
```

## 已完成

注册登录、商家、套餐、领券列表/我的券、订单查询、取消订单、**下单**、**超时关单**、**支付回调（mock 渠道）**、**退款任务**、**对账**、Vue 单页。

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
| 后端 | 8080 |
| 前端 | 5173 |
| MySQL | 3306 |
| Redis | 6379 |
| RocketMQ NameServer | 9876 |
| RocketMQ 控制台 | 8180 |
## 调试账号

| 项 | 值 |
| --- | --- |
| 账号 | dmin |
| 密码 | dmin |
| 角色 | 管理员（`is_admin = 1`，退款/对账这类运维接口只对管理员开放） |
| 来源 | db/init/seed.sql 内置 |

phone 列存的是字符串 dmin，不满足手机号正则，**只能登录、不能注册**，也不会收到短信。

> 上线前请从 seed.sql 删除，或直接把这条记录从库里删掉。
