#!/bin/sh
# 生成 Sentinel 可写配置；设置 REDIS_PASSWORD 时追加 sentinel auth-pass（Sentinel 自身保持内网无认证）。
set -eu
CONF=/data/sentinel.conf
cp /etc/redis-ha/sentinel.conf "$CONF"
if [ -n "${REDIS_PASSWORD:-}" ]; then
  printf '\nsentinel auth-pass mymaster %s\n' "$REDIS_PASSWORD" >> "$CONF"
fi
exec redis-server "$CONF" --sentinel
