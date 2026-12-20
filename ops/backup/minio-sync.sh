#!/usr/bin/env bash
# 把 backups/ 同步到 MinIO（仅备份目标；应用上传/读取仍走本地或共享卷，不接 S3 SDK）。
# 依赖 mc（MinIO Client）：可在宿主机安装，或用 minio/mc 容器执行（见 docs/runbook-ha-scale.md）。
# 环境变量：MINIO_ENDPOINT MINIO_ACCESS_KEY MINIO_SECRET_KEY MINIO_BUCKET BACKUP_DIR
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=ops/backup/_common.sh
source "$SCRIPT_DIR/_common.sh"

: "${MINIO_ENDPOINT:=http://127.0.0.1:9000}"
: "${MINIO_ACCESS_KEY:?MINIO_ACCESS_KEY 必须通过环境变量提供}"
: "${MINIO_SECRET_KEY:?MINIO_SECRET_KEY 必须通过环境变量提供}"
: "${MINIO_BUCKET:=xiangli-backups}"
# MC_HOST_<alias> 的 alias 必须是合法 shell 变量后缀（不能含 -）
: "${MINIO_ALIAS:=xiangli}"
: "${BACKUP_DIR:=$SCRIPT_DIR/../../backups}"
require_cmd mc
[ -d "$BACKUP_DIR" ] || die "备份目录不存在：$BACKUP_DIR"
[[ "$MINIO_ALIAS" =~ ^[A-Za-z_][A-Za-z0-9_]*$ ]] || die "MINIO_ALIAS 只能包含字母数字下划线且不能以数字开头"

endpoint_host="${MINIO_ENDPOINT#http://}"
endpoint_host="${endpoint_host#https://}"
if [[ "$MINIO_ENDPOINT" == https://* ]]; then
  scheme="https"
else
  scheme="http"
fi
# 用环境变量注入 alias，避免把密钥放进命令行参数/日志
export "MC_HOST_${MINIO_ALIAS}=${scheme}://${MINIO_ACCESS_KEY}:${MINIO_SECRET_KEY}@${endpoint_host}"

mc mb --ignore-existing "${MINIO_ALIAS}/${MINIO_BUCKET}" >/dev/null
mc mirror --overwrite --remove "$BACKUP_DIR" "${MINIO_ALIAS}/${MINIO_BUCKET}/backups"
log "MinIO 同步完成：endpoint=$MINIO_ENDPOINT bucket=$MINIO_BUCKET prefix=backups/ source=$BACKUP_DIR"
mc ls "${MINIO_ALIAS}/${MINIO_BUCKET}/backups" >/dev/null
