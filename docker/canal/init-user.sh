#!/bin/sh
set -eu

: "${MYSQL_ROOT_PASSWORD:?Missing MYSQL_ROOT_PASSWORD}"
: "${CANAL_DB_PASSWORD:?Missing CANAL_DB_PASSWORD}"

# Canal 1.1.8 注册复制客户端时会发送口令，MySQL 的该协议字段最多 32 字节。
if [ "${#CANAL_DB_PASSWORD}" -gt 32 ]; then
  echo 'CANAL_DB_PASSWORD must be at most 32 ASCII characters' >&2
  exit 1
fi

# 限定为可直接放入 SQL 字面量的随机口令，拒绝引号和控制字符。
case "$CANAL_DB_PASSWORD" in
  *[!a-zA-Z0-9_-]*) echo 'CANAL_DB_PASSWORD must contain only letters, digits, _ or -' >&2; exit 1 ;;
esac

export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"
mysql --host=mysql --user=root <<SQL
CREATE USER IF NOT EXISTS 'll_canal'@'%' IDENTIFIED BY '$CANAL_DB_PASSWORD';
ALTER USER 'll_canal'@'%' IDENTIFIED BY '$CANAL_DB_PASSWORD';
GRANT REPLICATION SLAVE, REPLICATION CLIENT ON *.* TO 'll_canal'@'%';
GRANT SELECT ON locallife.orders TO 'll_canal'@'%';
SQL
