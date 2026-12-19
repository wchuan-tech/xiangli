#!/usr/bin/env bash
# 图片目录备份：打包上传目录 + sha256 + 文件清单；日备保留 7 天，周日额外归档周备保留 4 份。
# 环境变量：UPLOAD_DIR（默认 nginx-1.18.0/html/xiangli/imgs）、BACKUP_DIR
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=ops/backup/_common.sh
source "$SCRIPT_DIR/_common.sh"

require_cmd tar
require_cmd sha256sum

: "${UPLOAD_DIR:=${SCRIPT_DIR}/../../nginx-1.18.0/html/xiangli/imgs}"
: "${BACKUP_DIR:=$SCRIPT_DIR/../../backups}"
: "${IMAGES_RETENTION_DAYS:=7}"
: "${IMAGES_WEEKLY_KEEP:=4}"
UPLOAD_DIR="${UPLOAD_DIR%/}"
[ -d "$UPLOAD_DIR" ] || die "图片目录不存在：$UPLOAD_DIR"

OUT_DIR="$BACKUP_DIR/images"
mkdir -p "$OUT_DIR"
STAMP="$(date +%Y%m%d-%H%M%S)"
OUT="$OUT_DIR/images-${STAMP}.tar.gz"
PARENT="$(dirname "$UPLOAD_DIR")"
BASE="$(basename "$UPLOAD_DIR")"
START_EPOCH="$(date +%s)"
log "备份图片目录：$UPLOAD_DIR"
tar -czf "$OUT" -C "$PARENT" "$BASE"
sha="$(write_sha256_file "$OUT")"
FILES="$(find "$UPLOAD_DIR" -type f | wc -l | tr -d ' ')"
{
  echo "BACKUP_FILE=$(basename "$OUT")"
  echo "CREATED_AT=$(date '+%Y-%m-%d %H:%M:%S')"
  echo "SOURCE_DIR=$UPLOAD_DIR"
  echo "FILE_COUNT=$FILES"
  echo "SIZE_BYTES=$(wc -c < "$OUT" | tr -d ' ')"
  echo "SHA256=$sha"
} > "${OUT}.meta"
rotate_backup "$OUT" "images-*.tar.gz" "$IMAGES_WEEKLY_KEEP" "$IMAGES_RETENTION_DAYS"
ELAPSED=$(( $(date +%s) - START_EPOCH ))
log "图片备份完成：$(basename "$OUT") files=$FILES size=$(du -h "$OUT" | awk '{print $1}') sha256=$sha elapsed=${ELAPSED}s"
