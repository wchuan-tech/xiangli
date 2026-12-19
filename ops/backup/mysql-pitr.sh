#!/usr/bin/env bash
# 按 binlog 位点/时间回放到临时库。只供 restore.sh 或演练使用，禁止指向生产库。
# 用法：
#   mysql-pitr.sh --target-db xiangli_restore --to 'YYYY-MM-DD HH:MM:SS' \
#     [--source-db xiangli] [--binlog-dir /var/lib/mysql] \
#     [--start-file mysql-bin.000003 --start-position 157] [--start-datetime '...']
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=ops/backup/_common.sh
source "$SCRIPT_DIR/_common.sh"

require_cmd mysqlbinlog
require_cmd mysql

: "${MYSQL_HOST:=127.0.0.1}"
: "${MYSQL_PORT:=3306}"
: "${MYSQL_USER:=root}"
: "${MYSQL_PASSWORD:?MYSQL_PASSWORD 必须通过环境变量提供}"
: "${MYSQL_DATABASE:=xiangli}"
: "${MYSQL_BINLOG_DIR:=/var/lib/mysql}"

SOURCE_DB="$MYSQL_DATABASE"
TARGET_DB=""
TO=""
START_FILE=""
START_POSITION=""
START_DATETIME=""

while [ "$#" -gt 0 ]; do
  case "$1" in
    --source-db) SOURCE_DB="${2:-}"; shift 2 ;;
    --target-db) TARGET_DB="${2:-}"; shift 2 ;;
    --to) TO="${2:-}"; shift 2 ;;
    --binlog-dir) BINLOG_DIR="${2:-}"; shift 2 ;;
    --start-file) START_FILE="${2:-}"; shift 2 ;;
    --start-position) START_POSITION="${2:-}"; shift 2 ;;
    --start-datetime) START_DATETIME="${2:-}"; shift 2 ;;
    -h|--help) sed -n '2,9p' "$0"; exit 0 ;;
    *) die "未知参数：$1" ;;
  esac
done
BINLOG_DIR="${BINLOG_DIR:-$MYSQL_BINLOG_DIR}"
[ -n "$TARGET_DB" ] || die "必须指定 --target-db（临时库）"
[[ "$TARGET_DB" =~ ^[A-Za-z0-9_]+$ ]] || die "目标库名只能包含字母数字下划线"
[[ "$SOURCE_DB" =~ ^[A-Za-z0-9_]+$ ]] || die "源库名非法"
[ "$TARGET_DB" != "$SOURCE_DB" ] || die "目标库不能等于源库"
[ "$TARGET_DB" != "xiangli" ] || die "禁止回放到开发/生产库 xiangli，请用临时库名"
[ -n "$TO" ] || [ -n "$START_FILE" ] || [ -n "$START_DATETIME" ] || die "必须给 --to 或 --start-file/--start-datetime"
[ -d "$BINLOG_DIR" ] || die "binlog 目录不存在：$BINLOG_DIR"

shopt -s nullglob
all=("$BINLOG_DIR"/mysql-bin.[0-9]*)
shopt -u nullglob
[ "${#all[@]}" -gt 0 ] || die "未找到 binlog 文件：$BINLOG_DIR/mysql-bin.*"
# 文件名固定 6 位数字，字典序即时间序
IFS=$'\n' sorted=($(printf '%s\n' "${all[@]}" | sort)); unset IFS
files=()
if [ -n "$START_FILE" ]; then
  for f in "${sorted[@]}"; do
    base="$(basename "$f")"
    if [[ "$base" == "$START_FILE" ]]; then
      files+=("$f")
      continue
    fi
    if [ "${#files[@]}" -gt 0 ]; then files+=("$f"); fi
  done
  [ "${#files[@]}" -gt 0 ] || die "binlog 目录里找不到起始文件 $START_FILE"
else
  files=("${sorted[@]}")
fi

export MYSQL_PWD="$MYSQL_PASSWORD"
MYSQL_ARGS=(-h "$MYSQL_HOST" -P "$MYSQL_PORT" -u "$MYSQL_USER" --protocol=TCP --default-character-set=utf8mb4)
MB_ARGS=(--rewrite-db="${SOURCE_DB}->${TARGET_DB}" --database="$TARGET_DB" --skip-gtids)
if [ -n "$START_FILE" ]; then
  MB_ARGS+=("--start-position=${START_POSITION:-4}")
fi
if [ -n "$START_DATETIME" ]; then
  MB_ARGS+=("--start-datetime=$START_DATETIME")
fi
if [ -n "$TO" ]; then
  MB_ARGS+=("--stop-datetime=$TO")
fi

log "PITR：source=$SOURCE_DB target=$TARGET_DB files=${#files[@]} from=${START_FILE:-<first>} pos=${START_POSITION:-<none>} stop=${TO:-<end>}"
mysqlbinlog "${MB_ARGS[@]}" "${files[@]}" | mysql "${MYSQL_ARGS[@]}" "$TARGET_DB"
log "PITR 回放完成：target=$TARGET_DB"
