# 本地生活智能消费平台

> 当前只有环境。代码、表、文档均已清空。

## 启动中间件

```powershell
docker compose up -d
docker compose ps
```

| 服务 | 端口 | 账号 |
| --- | --- | --- |
| MySQL | 3306 | ll / ll123456，空库 `locallife` |
| Redis | 6379 | 无密码 |
| RocketMQ NameServer | 9876 | — |
| RocketMQ Broker | 10909 / 10911 | — |
| RocketMQ 控制台 | http://127.0.0.1:8180 | 无登录 |

## 停止

```powershell
docker compose down       # 保留数据
docker compose down -v    # 连数据一起清
```

## JDK

`run.ps1` 会自动定位 JDK 21（本机在 `C:\Users\Redamancy\.jdks\openjdk-21.0.2`）。
当前没有可执行的 jar，脚本要等代码重写后才能用。
