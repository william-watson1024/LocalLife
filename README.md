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

注册登录、商家、套餐、领券列表/我的券、订单查询、取消订单、Vue 单页。

## 留给你的三块（TODO 在代码里标了）

| 位置 | 任务 |
| --- | --- |
| `CouponTemplateMapper.deductIssuedCount` | 现在是**故意写错**的版本，并发下会超发。改 SQL，跑 `CouponConcurrencyTest` |
| `OrderService.create` | 未实现。锁顺序、金额计算、事务边界 |
| 支付回调 / 超时关单 | 未实现 |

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
| 来源 | db/init/seed.sql 内置 |

phone 列存的是字符串 dmin，不满足手机号正则，**只能登录、不能注册**，也不会收到短信。

> 上线前请从 seed.sql 删除，或直接把这条记录从库里删掉。
