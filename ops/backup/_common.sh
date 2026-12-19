#!/usr/bin/env bash
# 备份脚本公共函数。只使用环境变量，不内嵌任何密码/Key。
set -euo pipefail

log() {
  printf '[%s] %s\n' "$(date -u '+%Y-%m-%dT%H:%M:%SZ')" "$*" >&2
}

die() {
  log "ERROR: $*"
  exit 1
}

require_cmd() {
  command -v "$1" >/dev/null 2>&1 || die "缺少命令 $1（请安装客户端或使用 Docker 容器执行）"
}

sha256_of() {
  local file=$1
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$file" | awk '{print $1}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$file" | awk '{print $1}'
  else
    die "缺少 sha256sum/shasum"
  fi
}

# 备份文件轮转：每日保留 daily_days 天；每周日额外复制到 weekly/，保留 weekly_keep 份。
# 参数：主文件路径、主文件名通配符（如 mysql-full-*.sql.gz）、weekly 保留数、daily 保留天数。
# sidecar 约定为 "<主文件>.sha256" 和 "<主文件>.meta"。
rotate_backup() {
  local file=$1 main_glob=$2 weekly_keep=${3:-4} daily_days=${4:-7}
  local dir weekly base
  dir=$(dirname "$file")
  base=$(basename "$file")
  weekly="$dir/weekly"
  mkdir -p "$weekly"

  if [ "$(date +%u)" = "7" ]; then
    for f in "$file" "$file.sha256" "$file.meta"; do
      [ -f "$f" ] && cp -p "$f" "$weekly/"
    done
  fi

  # 清理过期的日备份及其 sidecar；用主文件通配符统一清理（sidecar 前缀一致）
  find "$dir" -maxdepth 1 -type f -name "${main_glob%%.sql.gz}*" -mtime +"$daily_days" -delete 2>/dev/null || true
  find "$dir" -maxdepth 1 -type f -name "${main_glob%%.tar.gz}*" -mtime +"$daily_days" -delete 2>/dev/null || true

  # 清理 weekly 中超过保留份数的最旧主文件及其 sidecar
  if [ -d "$weekly" ]; then
    find "$weekly" -maxdepth 1 -type f -name "$main_glob" -printf '%T@ %p\n' 2>/dev/null \
      | sort -nr | tail -n +$((weekly_keep + 1)) | cut -d' ' -f2- \
      | while IFS= read -r old; do
          [ -n "$old" ] || continue
          rm -f "$old" "$old.sha256" "$old.meta"
        done
  fi
}

write_sha256_file() {
  local file=$1
  local sha
  sha=$(sha256_of "$file")
  printf '%s  %s\n' "$sha" "$(basename "$file")" > "${file}.sha256"
  printf '%s\n' "$sha"
}
