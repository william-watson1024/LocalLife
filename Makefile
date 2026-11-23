# 本地开发一键入口
#   make          一键启动（容器 + 后端 + Agent + 前端）
#   make help     全部目标
#
# 真实逻辑都在 scripts/dev.ps1，这里只做转发。
# 每个 recipe 只有一行 powershell -File：Windows 上 make 拿 cmd.exe 当 shell，
# 换台机器可能是 sh.exe；只要不写 cd、&&、引号，两种 shell 都不会踩坑。
# 用 powershell（5.1）而不是 pwsh：本机 PATH 里只有 5.1。

PS := powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev.ps1

.DEFAULT_GOAL := up
.PHONY: up up-fast start run infra build backend agent web status logs stop down clean db-schema db-seed db-shards help

up:
	@$(PS) up

up-fast:
	@$(PS) up-fast

start:
	@$(PS) start

run:
	@$(PS) run

infra:
	@$(PS) infra

build:
	@$(PS) build

backend:
	@$(PS) backend

agent:
	@$(PS) agent

web:
	@$(PS) web

status:
	@$(PS) status

logs:
	@$(PS) logs

stop:
	@$(PS) stop

down:
	@$(PS) down

clean:
	@$(PS) clean

db-schema:
	@$(PS) db-schema

db-seed:
	@$(PS) db-seed

db-shards:
	@$(PS) db-shards

help:
	@$(PS) help
