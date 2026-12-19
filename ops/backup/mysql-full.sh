#!/usr/bin/env bash
# MySQL 全量备份：一致性快照 + binlog 位点 + 关键表行数 + sha256。
# 环境变量：MYSQL_HOST MYSQL_PORT MYSQL_USER MYSQL_PASSWORD MYSQL_DATABASE BACKUP_DIR
# 默认端口 3306；宿主机连 compose 时通常设为 13306。密码只从环境变量读，不写入命令行/文件。
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=ops/backup/_common.sh
source "$SCRIPT_DIR/_common.sh"

require_cmd mysqldump
require_cmd mysql
require_cmd gzip
require_cmd sha256sum

: "${MYSQL_HOST:=127.0.0.1}"
: "${MYSQL_PORT:=3306}"
: "${MYSQL_USER:=root}"
: "${MYSQL_DATABASE:=xiangli}"
: "${MYSQL_PASSWORD:?MYSQL_PASSWORD 必须通过环境变量提供}"
: "${BACKUP_DIR:=$SCRIPT_DIR/../../backups}"
: "${MYSQL_RETENTION_DAYS:=7}"
: "${MYSQL_WEEKLY_KEEP:=4}"
: "${MYSQL_TABLES:=tb_shop tb_voucher_order tb_async_task tb_pay_record}"

export MYSQL_PWD="$MYSQL_PASSWORD"
MYSQL_ARGS=(-h "$MYSQL_HOST" -P "$MYSQL_PORT" -u "$MYSQL_USER" --protocol=TCP --default-character-set=utf8mb4)
OUT_DIR="$BACKUP_DIR/mysql"
mkdir -p "$OUT_DIR"
STAMP="$(date +%Y%m%d-%H%M%S)"
OUT="$OUT_DIR/mysql-full-${STAMP}.sql.gz"
STARTED_AT="$(date '+%Y-%m-%d %H:%M:%S')"
START_EPOCH="$(date +%s)"
cleanup() { [ -f "$OUT" ] && [ ! -s "$OUT" ] && rm -f "$OUT"; }
trap cleanup EXIT

# 关键表行数在备份前采集：作为恢复校验的“至少应有”基线。
# 备份期间若有写入，快照行数会 >= 该基线；删除较多时需结合 --marker-sql/业务校验。
COUNTS=""
for t in $MYSQL_TABLES; do
  count="$(mysql "${MYSQL_ARGS[@]}" -N -B -e "SELECT COUNT(*) FROM \`${MYSQL_DATABASE}\`.\`${t}\`" 2>/dev/null || echo 0)"
  COUNTS="${COUNTS}TABLE_COUNT_${t}=${count}
"
done

log "开始 MySQL 全量备份：database=$MYSQL_DATABASE host=$MYSQL_HOST:$MYSQL_PORT"
# 不使用 --databases，便于 restore.sh 恢复到任意临时库；--source-data=2 记录 binlog 位点。
mysqldump "${MYSQL_ARGS[@]}" \
  --single-transaction --routines --triggers --source-data=2 \
  --no-tablespaces --set-gtid-purged=OFF \
  "$MYSQL_DATABASE" | gzip -c > "$OUT"

BINLOG_FILE="$(gzip -dc "$OUT" | sed -n "s/^-- CHANGE REPLICATION SOURCE TO SOURCE_LOG_FILE='\([^']*\)', SOURCE_LOG_POS=\([0-9]*\).*/\1/p" | head -n 1 || true)"
BINLOG_POSITION="$(gzip -dc "$OUT" | sed -n "s/^-- CHANGE REPLICATION SOURCE TO SOURCE_LOG_FILE='\([^']*\)', SOURCE_LOG_POS=\([0-9]*\).*/\2/p" | head -n 1 || true)"

sha="$(write_sha256_file "$OUT")"
{
  echo "BACKUP_FILE=$(basename "$OUT")"
  echo "CREATED_AT=$(date '+%Y-%m-%d %H:%M:%S')"
  echo "STARTED_AT=$STARTED_AT"
  echo "SOURCE_DATABASE=$MYSQL_DATABASE"
  echo "BINLOG_FILE=$BINLOG_FILE"
  echo "BINLOG_POSITION=$BINLOG_POSITION"
  printf '%s' "$COUNTS"
  echo "SHA256=$sha"
  echo "SIZE_BYTES=$(wc -c < "$OUT" | tr -d ' ')"
} > "${OUT}.meta"

rotate_backup "$OUT" "mysql-full-*.sql.gz" "$MYSQL_WEEKLY_KEEP" "$MYSQL_RETENTION_DAYS"
ELAPSED=$(( $(date +%s) - START_EPOCH ))
log "MySQL 全量备份完成：$(basename "$OUT") size=$(du -h "$OUT" | awk '{print $1}') sha256=$sha elapsed=${ELAPSED}s"
log "binlog=${BINLOG_FILE:-<empty>} position=${BINLOG_POSITION:-<empty>} meta=${OUT}.meta"
