#!/usr/bin/env bash
# 恢复 MySQL 全量备份到临时库；可选 PITR 到指定时刻。
# 用法：restore.sh <dump.sql.gz> --target-db <临时库> [--pitr-to 'YYYY-MM-DD HH:MM:SS'] [--recreate-target] [--meta <file>]
# 安全：--target-db 必填；拒绝 xiangli 与源库同名；默认不删除已存在的目标库。
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=ops/backup/_common.sh
source "$SCRIPT_DIR/_common.sh"

require_cmd mysql
require_cmd gzip

: "${MYSQL_HOST:=127.0.0.1}"
: "${MYSQL_PORT:=3306}"
: "${MYSQL_USER:=root}"
: "${MYSQL_PASSWORD:?MYSQL_PASSWORD 必须通过环境变量提供}"
: "${MYSQL_DATABASE:=xiangli}"
: "${BACKUP_DIR:=$SCRIPT_DIR/../../backups}"
: "${MYSQL_BINLOG_DIR:=/var/lib/mysql}"

DUMP=""
TARGET_DB=""
PITR_TO=""
META=""
RECREATE=0

while [ "$#" -gt 0 ]; do
  case "$1" in
    --target-db) TARGET_DB="${2:-}"; shift 2 ;;
    --pitr-to) PITR_TO="${2:-}"; shift 2 ;;
    --meta) META="${2:-}"; shift 2 ;;
    --recreate-target) RECREATE=1; shift ;;
    -h|--help) sed -n '2,5p' "$0"; exit 0 ;;
    -*) die "未知参数：$1" ;;
    *) [ -z "$DUMP" ] || die "只能指定一个 dump 文件"; DUMP="$1"; shift ;;
  esac
done

[ -n "$DUMP" ] || die "缺少 dump 文件路径"
[ -f "$DUMP" ] || die "dump 文件不存在：$DUMP"
[ -n "$TARGET_DB" ] || die "必须指定 --target-db（临时库），禁止默认覆盖开发库"
[[ "$TARGET_DB" =~ ^[A-Za-z0-9_]+$ ]] || die "目标库名只能包含字母数字下划线"
[ "$TARGET_DB" != "$MYSQL_DATABASE" ] || die "目标库不能等于源库 $MYSQL_DATABASE"
[ "$TARGET_DB" != "xiangli" ] || die "禁止恢复到 xiangli，请用临时库名"
[ -n "$META" ] || META="${DUMP}.meta"

export MYSQL_PWD="$MYSQL_PASSWORD"
MYSQL_ARGS=(-h "$MYSQL_HOST" -P "$MYSQL_PORT" -u "$MYSQL_USER" --protocol=TCP --default-character-set=utf8mb4)
START_EPOCH="$(date +%s)"
START_AT="$(date '+%Y-%m-%d %H:%M:%S')"

exists="$(mysql "${MYSQL_ARGS[@]}" -N -B -e "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='${TARGET_DB}'")"
if [ "$exists" != "0" ]; then
  [ "$RECREATE" = "1" ] || die "目标库 $TARGET_DB 已存在；如确认重建请加 --recreate-target"
  log "重建临时库：$TARGET_DB"
  mysql "${MYSQL_ARGS[@]}" -e "DROP DATABASE \`${TARGET_DB}\`"
fi
mysql "${MYSQL_ARGS[@]}" -e "CREATE DATABASE \`${TARGET_DB}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci"

log "恢复到临时库 $TARGET_DB：$(basename "$DUMP")"
gzip -dc "$DUMP" | mysql "${MYSQL_ARGS[@]}" "$TARGET_DB"

if [ -n "$PITR_TO" ]; then
  [ -f "$META" ] || die "PITR 需要 meta 文件记录 binlog 位点：$META"
  BINLOG_FILE="$(grep '^BINLOG_FILE=' "$META" | head -n 1 | cut -d= -f2- || true)"
  BINLOG_POSITION="$(grep '^BINLOG_POSITION=' "$META" | head -n 1 | cut -d= -f2- || true)"
  [ -n "$BINLOG_FILE" ] || die "meta 中缺少 BINLOG_FILE，无法精确定位 PITR 起点"
  bash "$SCRIPT_DIR/mysql-pitr.sh" \
    --source-db "$MYSQL_DATABASE" --target-db "$TARGET_DB" \
    --binlog-dir "$MYSQL_BINLOG_DIR" \
    --start-file "$BINLOG_FILE" --start-position "${BINLOG_POSITION:-4}" \
    --to "$PITR_TO"
fi

END_EPOCH="$(date +%s)"
RTO=$(( END_EPOCH - START_EPOCH ))
RESTORE_META="$BACKUP_DIR/restore-${TARGET_DB}.meta"
mkdir -p "$BACKUP_DIR"
{
  echo "TARGET_DATABASE=$TARGET_DB"
  echo "DUMP_FILE=$(basename "$DUMP")"
  echo "PITR_TO=$PITR_TO"
  echo "STARTED_AT=$START_AT"
  echo "FINISHED_AT=$(date '+%Y-%m-%d %H:%M:%S')"
  echo "RTO_SECONDS=$RTO"
} > "$RESTORE_META"
log "恢复完成：target=$TARGET_DB RTO=${RTO}s restore_meta=$RESTORE_META"
