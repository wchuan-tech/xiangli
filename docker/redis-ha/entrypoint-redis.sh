#!/bin/sh
# 生成 Redis master/replica 配置（本地无密码默认；设置 REDIS_PASSWORD 后启用 requirepass/masterauth）。
set -eu
CONF=/data/redis.conf
{
  echo "appendonly yes"
  echo "appendfsync everysec"
  echo "maxmemory-policy noeviction"
  echo "dir /data"
} > "$CONF"
if [ -n "${REDIS_PASSWORD:-}" ]; then
  printf 'requirepass %s\nmasterauth %s\n' "$REDIS_PASSWORD" "$REDIS_PASSWORD" >> "$CONF"
fi
if [ "${REDIS_ROLE:-master}" = "replica" ]; then
  echo "replicaof redis-master 6379" >> "$CONF"
fi
exec redis-server "$CONF"
