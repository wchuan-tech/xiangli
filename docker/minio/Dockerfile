# MinIO 社区版最后一版二进制（2025-09-07）自建镜像：
# 官方 minio/minio Docker Hub 仓库已于 2026-09 删除，dl.min.io 返回 410，quay 匿名拉取关闭；
# 因此固定 GitHub Release 资产 + 校验 sha256 构建，避免依赖已下架镜像。
# 注意：社区版已归档、不再有安全更新；生产建议使用仍在维护的 S3 兼容实现（如 pgsty/silo）或托管对象存储。
# 本镜像仅作为备份目标（profile=minio），不承载应用上传/下载流量。
FROM alpine:3.20

ARG MINIO_RELEASE=RELEASE.2025-09-07T16-13-09Z
ARG MC_RELEASE=RELEASE.2025-08-13T08-35-41Z

RUN apk add --no-cache ca-certificates bash

RUN set -eux; \
    cd /usr/local/bin; \
    wget -q -O "minio.${MINIO_RELEASE}" \
      "https://github.com/minio/minio/releases/download/${MINIO_RELEASE}/minio.linux-amd64.${MINIO_RELEASE}"; \
    wget -q -O minio.sha256 \
      "https://github.com/minio/minio/releases/download/${MINIO_RELEASE}/minio.linux-amd64.${MINIO_RELEASE}.sha256sum"; \
    sha256sum -c minio.sha256; \
    mv "minio.${MINIO_RELEASE}" minio; \
    rm -f minio.sha256; \
    chmod +x minio; \
    wget -q -O "mc.${MC_RELEASE}" \
      "https://github.com/minio/mc/releases/download/${MC_RELEASE}/mc.linux-amd64.${MC_RELEASE}"; \
    wget -q -O mc.sha256 \
      "https://github.com/minio/mc/releases/download/${MC_RELEASE}/mc.linux-amd64.${MC_RELEASE}.sha256sum"; \
    sha256sum -c mc.sha256; \
    mv "mc.${MC_RELEASE}" mc; \
    rm -f mc.sha256; \
    chmod +x mc; \
    minio --version; \
    mc --version

EXPOSE 9000 9001

ENTRYPOINT ["minio"]
CMD ["server", "/data", "--console-address", ":9001"]
