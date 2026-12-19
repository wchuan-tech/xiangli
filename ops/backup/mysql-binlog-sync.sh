#!/usr/bin/env bash
# 把 MySQL binlog 增量复制到备份目录，满足主机级灾难恢复的 RPO。
# 环境变量：MYSQL_BINLOG_DIR（默认 /var/lib/mysql）、BACKUP_DIR、BINLOG_RETENTION_DAYS（默认 7）。
# 可在 MySQL 容器内执行（挂载数据卷只读），无需数据库密码。
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=ops/backup/_common.sh
source "$SCRIPT_DIR/_common.sh"

: "${MYSQL_BINLOG_DIR:=/var/lib/mysql}"
: "${BACKUP_DIR:=$SCRIPT_DIR/../../backups}"
: "${BINLOG_RETENTION_DAYS:=7}"

[ -d "$MYSQL_BINLOG_DIR" ] || die "binlog 目录不存在：$MYSQL_BINLOG_DIR"
DEST="$BACKUP_DIR/mysql/binlog"
mkdir -p "$DEST"

shopt -s nullglob
files=("$MYSQL_BINLOG_DIR"/mysql-bin.[0-9]*)
shopt -u nullglob
[ "${#files[@]}" -gt 0 ] || die "未找到 mysql-bin.*（确认已启用 log-bin 且 MYSQL_BINLOG_DIR 正确）"

copied=0
for f in "${files[@]}"; do
  [ -f "$f" ] || continue
  target="$DEST/$(basename "$f")"
  if [ ! -f "$target" ] || [ "$f" -nt "$target" ]; then
    cp -p "$f" "$target"
    copied=$((copied + 1))
  fi
done
find "$DEST" -maxdepth 1 -type f -name 'mysql-bin.[0-9]*' -mtime +"$BINLOG_RETENTION_DAYS" -delete
log "binlog 同步完成：目录=$DEST 新增/更新=$copied 保留天数=$BINLOG_RETENTION_DAYS"
