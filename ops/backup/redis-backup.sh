#!/usr/bin/env bash
# Redis 备份：BGSAVE → 复制 RDB + AOF 目录 → redis-check-rdb/redis-check-aof 校验 → sha256。
# 环境变量：REDIS_HOST REDIS_PORT REDIS_PASSWORD REDIS_DATA_DIR(/data) BACKUP_DIR REDIS_KEEP(60)
# 建议 cron 每 1 分钟执行（RPO ≤1min）；默认保留最近 60 份，可按磁盘调整。
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=ops/backup/_common.sh
source "$SCRIPT_DIR/_common.sh"

: "${REDIS_HOST:=127.0.0.1}"
: "${REDIS_PORT:=6379}"
: "${REDIS_DATA_DIR:=/data}"
: "${REDIS_AOF_DIR:=$REDIS_DATA_DIR/appendonlydir}"
: "${BACKUP_DIR:=$SCRIPT_DIR/../../backups}"
: "${REDIS_KEEP:=60}"
REDIS_CLI="${REDIS_CLI:-redis-cli}"
REDIS_CHECK_RDB="${REDIS_CHECK_RDB:-redis-check-rdb}"
REDIS_CHECK_AOF="${REDIS_CHECK_AOF:-redis-check-aof}"

require_cmd "$REDIS_CLI"
require_cmd "$REDIS_CHECK_RDB"
require_cmd "$REDIS_CHECK_AOF"
require_cmd sha256sum
[ -d "$REDIS_DATA_DIR" ] || die "Redis 数据目录不存在：$REDIS_DATA_DIR"
if [ -n "${REDIS_PASSWORD:-}" ]; then
  export REDISCLI_AUTH="$REDIS_PASSWORD"
fi
RARGS=(-h "$REDIS_HOST" -p "$REDIS_PORT")
"$REDIS_CLI" "${RARGS[@]}" PING >/dev/null || die "无法连接 Redis $REDIS_HOST:$REDIS_PORT"

BEFORE="$("$REDIS_CLI" "${RARGS[@]}" LASTSAVE | tr -d '\r')"
"$REDIS_CLI" "${RARGS[@]}" BGSAVE >/dev/null || true
log "Redis BGSAVE 已触发，等待完成..."
done_flag=0
for _ in $(seq 1 120); do
  info="$("$REDIS_CLI" "${RARGS[@]}" INFO persistence | tr -d '\r')"
  in_progress="$(printf '%s\n' "$info" | awk -F: '/^rdb_bgsave_in_progress:/{print $2}')"
  status="$(printf '%s\n' "$info" | awk -F: '/^rdb_last_bgsave_status:/{print $2}')"
  last="$(printf '%s\n' "$info" | awk -F: '/^rdb_last_save_time:/{print $2}')"
  if [ "$in_progress" = "0" ] && [ "$status" = "ok" ] && [ "$last" != "$BEFORE" ]; then
    done_flag=1
    break
  fi
  sleep 1
done
[ "$done_flag" = "1" ] || die "等待 Redis BGSAVE 超时或失败"

OUT_DIR="$BACKUP_DIR/redis"
mkdir -p "$OUT_DIR"
STAMP="$(date +%Y%m%d-%H%M%S)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/backup"
[ -f "$REDIS_DATA_DIR/dump.rdb" ] && cp -p "$REDIS_DATA_DIR/dump.rdb" "$TMP/backup/"
[ -d "$REDIS_AOF_DIR" ] && cp -a "$REDIS_AOF_DIR" "$TMP/backup/"
[ -n "$(ls -A "$TMP/backup" 2>/dev/null)" ] || die "Redis 数据目录既无 dump.rdb 也无 AOF 目录"

if [ -f "$TMP/backup/dump.rdb" ]; then
  "$REDIS_CHECK_RDB" "$TMP/backup/dump.rdb" >/dev/null || die "redis-check-rdb 校验失败"
  log "redis-check-rdb OK"
fi
if [ -d "$TMP/backup/appendonlydir" ]; then
  manifest="$TMP/backup/appendonlydir/appendonly.aof.manifest"
  if [ -f "$manifest" ]; then
    if "$REDIS_CHECK_AOF" "$manifest" >/dev/null 2>&1; then
      log "redis-check-aof(manifest) OK"
    else
      checked=0
      for f in "$TMP/backup/appendonlydir"/*.aof; do
        [ -f "$f" ] || continue
        "$REDIS_CHECK_AOF" "$f" >/dev/null || die "redis-check-aof 校验失败：$(basename "$f")"
        checked=$((checked + 1))
      done
      [ "$checked" -gt 0 ] || die "AOF manifest 校验失败且未找到可单独校验的 .aof 文件"
      log "redis-check-aof 逐文件 OK（$checked 个）"
    fi
  else
    for f in "$TMP/backup/appendonlydir"/*.aof; do
      [ -f "$f" ] || continue
      "$REDIS_CHECK_AOF" "$f" >/dev/null || die "redis-check-aof 校验失败：$(basename "$f")"
    done
  fi
fi

DEST="$OUT_DIR/redis-$STAMP"
mv "$TMP/backup" "$DEST"
( cd "$DEST" && find . -type f ! -name SHA256SUMS -print0 | sort -z | xargs -0 sha256sum > SHA256SUMS )
sha="$(sha256_of "$DEST/SHA256SUMS")"
log "Redis 备份完成：$DEST sha256(SHA256SUMS)=$sha"

# 保留最近 REDIS_KEEP 份
find "$OUT_DIR" -maxdepth 1 -type d -name 'redis-*' -printf '%T@ %p\n' 2>/dev/null \
  | sort -nr | tail -n +$((REDIS_KEEP + 1)) | cut -d' ' -f2- \
  | while IFS= read -r old; do [ -n "$old" ] && rm -rf "$old"; done
