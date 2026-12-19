#!/usr/bin/env bash
# 恢复后校验：关键表行数（对比备份 meta，PITR 场景只要求 >= 基线）、可选标记行、打印 RTO。
# 用法：verify-restore.sh --target-db <临时库> [--meta <dump.meta>] [--marker-sql "SELECT COUNT(*) ..."]
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=ops/backup/_common.sh
source "$SCRIPT_DIR/_common.sh"

require_cmd mysql

: "${MYSQL_HOST:=127.0.0.1}"
: "${MYSQL_PORT:=3306}"
: "${MYSQL_USER:=root}"
: "${MYSQL_PASSWORD:?MYSQL_PASSWORD 必须通过环境变量提供}"
: "${BACKUP_DIR:=$SCRIPT_DIR/../../backups}"
: "${MYSQL_TABLES:=tb_shop tb_voucher_order tb_async_task tb_pay_record}"

TARGET_DB=""
META=""
MARKER_SQL=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    --target-db) TARGET_DB="${2:-}"; shift 2 ;;
    --meta) META="${2:-}"; shift 2 ;;
    --marker-sql) MARKER_SQL="${2:-}"; shift 2 ;;
    -h|--help) sed -n '2,4p' "$0"; exit 0 ;;
    *) die "未知参数：$1" ;;
  esac
done
[ -n "$TARGET_DB" ] || die "必须指定 --target-db"
[[ "$TARGET_DB" =~ ^[A-Za-z0-9_]+$ ]] || die "目标库名非法"
[ "$TARGET_DB" != "xiangli" ] || die "禁止校验 xiangli，请用临时库名"

export MYSQL_PWD="$MYSQL_PASSWORD"
MYSQL_ARGS=(-h "$MYSQL_HOST" -P "$MYSQL_PORT" -u "$MYSQL_USER" --protocol=TCP --default-character-set=utf8mb4)
FAILED=0

log "校验临时库：$TARGET_DB"
for t in $MYSQL_TABLES; do
  count="$(mysql "${MYSQL_ARGS[@]}" -N -B -e "SELECT COUNT(*) FROM \`${TARGET_DB}\`.\`${t}\`")"
  expected=""
  if [ -n "$META" ] && [ -f "$META" ]; then
    expected="$(grep "^TABLE_COUNT_${t}=" "$META" | head -n 1 | cut -d= -f2- || true)"
  fi
  if [ -n "$expected" ]; then
    if [ "$count" -lt "$expected" ]; then
      log "FAIL $t: restored=$count baseline=$expected"
      FAILED=1
    else
      echo "  $t: restored=$count baseline=$expected OK"
    fi
  else
    echo "  $t: restored=$count (no baseline in meta)"
  fi
done

if [ -n "$MARKER_SQL" ]; then
  marker="$(mysql "${MYSQL_ARGS[@]}" "$TARGET_DB" -N -B -e "$MARKER_SQL")"
  if [ "${marker:-0}" -ge 1 ] 2>/dev/null; then
    echo "  marker: count=$marker OK"
  else
    log "FAIL marker 未命中：SQL=$MARKER_SQL result=${marker:-<empty>}"
    FAILED=1
  fi
fi

RESTORE_META="$BACKUP_DIR/restore-${TARGET_DB}.meta"
if [ -f "$RESTORE_META" ]; then
  RTO="$(grep '^RTO_SECONDS=' "$RESTORE_META" | head -n 1 | cut -d= -f2- || true)"
  echo "  RTO: ${RTO:-unknown}s (from $RESTORE_META)"
else
  echo "  RTO: 未找到 $RESTORE_META（缺少 restore 记录）"
fi

[ "$FAILED" = "0" ] || die "恢复校验失败"
log "恢复校验通过：$TARGET_DB"
