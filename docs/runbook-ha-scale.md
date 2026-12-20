# HA / 多实例 / 对象存储备份与 CDN Runbook

> 最后更新：2026-12-19（Asia/Shanghai）
> 范围（A2 选定方案）：**A1 备份恢复 + Redis Sentinel + 同宿主双实例 + MinIO 仅作备份目标/CDN 反代**；**不做应用级 S3/对象存储上传**。
> 相关：`docker-compose.redis-ha.yml`、`docker-compose.scale.yml`、`docker/redis-ha/sentinel.conf`、`docker/nginx-scale.conf`、`ops/backup/minio-sync.sh`、`docs/runbook-backup-restore.md`

## 1. 能力边界

| 能力 | 已实现 | 未做/限制 |
|---|---|---|
| Redis Sentinel | 1 主 1 从 3 哨兵（compose overlay）；`RedisConfig` 同时支持单机与 `spring.data.redis.sentinel.*`；Redisson 走 Sentinel；设置 `REDIS_PASSWORD` 时 data 节点启用 `requirepass/masterauth`，Sentinel 追加 `auth-pass`，app 用 `SPRING_DATA_REDIS_PASSWORD` | 本地默认无密码；Sentinel 自身仍无认证（仅内网）；Redisson 3.13.6 没有 Sentinel 独立密码 API，生产启用 sentinel 侧 auth 需升级 Redisson 或前置代理；TLS 未做；异步复制切换瞬间仍可能丢写 |
| 同宿主双实例 | `docker-compose.scale.yml`：`app` + `app2` + `nginx-scale`（upstream 两个实例、2s 连接超时重试） | 共享宿主目录（`nginx-1.18.0/html/xiangli/imgs`）；**跨主机**需对象存储（未做）；`nginx` 启动时要求两个实例 DNS 可解析；AI 舱壁/未来限流按实例计 |
| MinIO | 可选 `minio` profile（仅备份目标）；`docker/minio/Dockerfile` 从 GitHub Release 固定版本+sha256 自建镜像（含 `mc`）；`ops/backup/minio-sync.sh` 同步 `backups/` | 应用上传/读取不接 S3；官方 `minio/minio` 镜像已下架，社区版已归档（无安全更新）；**2026-12-20 已实测**启动/健康/同步/下载校验；CDN 仅文档约定 |
| CDN | 文档约定：CDN 反代 nginx 的 `/imgs/`，应用路径/缩略图逻辑不变 | 未接真实 CDN 供应商；未加缓存头/回源鉴权；MinIO 不对外提供图片 |
| 数据库/Redis 高可用 | MySQL 仍单机（A1 备份/PITR）；Redis Sentinel 仅本地演练级别 | 无 MySQL 主从/自动切换；无跨主机备份同步（待 B/C） |

## 2. Redis Sentinel

### 2.1 结构与配置

- `docker-compose.redis-ha.yml`：`redis-master`、`redis-replica` 使用 `docker/redis-ha/entrypoint-redis.sh` 生成配置（AOF everysec；replica 追加 `replicaof redis-master 6379`；设置 `REDIS_PASSWORD` 时追加 `requirepass/masterauth`）；`redis-sentinel-1/2/3` 使用 `docker/redis-ha/entrypoint-sentinel.sh` 复制 `sentinel.conf` 到可写 `/data`（设置 `REDIS_PASSWORD` 时追加 `sentinel auth-pass mymaster ...`）。
- `sentinel monitor mymaster redis-master 6379 2`，`down-after=5000ms`，`failover-timeout=60000ms`，`parallel-syncs=1`，`resolve-hostnames yes`。
- 应用：`app-ha` 通过 `SPRING_DATA_REDIS_SENTINEL_MASTER=mymaster`、`SPRING_DATA_REDIS_SENTINEL_NODES=redis-sentinel-1:26379,redis-sentinel-2:26379,redis-sentinel-3:26379` 连接；设置 `REDIS_PASSWORD` 时同时注入 `SPRING_DATA_REDIS_PASSWORD`（Boot 自动配置 + Redisson `setPassword` 用于 data 节点）。Sentinel 节点本身仍无认证，必须只开放在内网/本机。
- `app-ha` 只覆盖端口映射（`127.0.0.1:18082`）与 `depends_on`/`environment`，继承基础 `app` 的镜像/卷。
- 本地 `docker-compose.redis-ha.yml` 默认无密码（本地演练）；**生产必须设置强 `REDIS_PASSWORD`，并通过密钥管理注入**；生产还应升级 Redisson 以支持 sentinel 侧密码/ACL，或把 Sentinel 置于受控内网并加 TLS 终止。

### 2.2 启动

```powershell
# 先确保 .env 或当前 shell 有 XIANGLI_SYNC_TOKEN（prod 必填，至少 16 位）
docker compose -f docker-compose.yml -f docker-compose.redis-ha.yml up -d mysql redis-master redis-replica redis-sentinel-1 redis-sentinel-2 redis-sentinel-3
docker compose -f docker-compose.yml -f docker-compose.redis-ha.yml up -d --no-build app-ha
# 访问 http://127.0.0.1:18082/ai/status
```

> 未使用完整 `docker compose up`：`pgvector`/`prometheus` 镜像当前被代理拒绝；`app-ha` 已用 `!override` 去掉对基础 `redis`/`pgvector` 的依赖。

### 2.3 故障切换演练（2026-12-19 实测）

| 步骤 | 命令 | 实测结果 |
|---|---|---|
| 确认拓扑 | `SENTINEL get-master-addr-by-name mymaster` / `INFO replication` | master `172.19.0.2:6379`，replica `172.19.0.4` 在线；`app-ha` 健康、`/ai/status` 返回 `mode=demo` |
| 触发切换 | `docker exec xiangli-redis-sentinel-1 redis-cli -p 26379 SENTINEL FAILOVER mymaster` | 返回 `OK`；哨兵随后 master 指向 `172.19.0.4`，旧主 `.2` 变为 slave |
| 应用自动感知 | `docker logs xiangli-app-ha` | Redisson 日志 `master /172.19.0.2:6379 has changed to /172.19.0.4:6379`；随后 `master xiangli-redis-replica.xiangli_default/...` |
| 切换后读写 | `POST /user/code?phone=13900000003`（经 app-ha） | 返回 `{"success":true}`；新 master `.4` 与旧主 `.2`（已为 slave）都看到 `login:code:13900000003`；`master_link_status:up`、`slave0 online` |
| 切换窗口写入 | `POST /user/code?phone=13900000002`（约在 FAILOVER 后 10s，旧主尚未完成降级/同步拓扑时） | 返回成功但 key 仅出现在旧主 `.2`，新主 `.4` 没有；**切换窗口写入可能丢失/落旧主**，之后旧主作为 slave 重同步，未验证该 key 是否保留 |
| 结论 | — | Redis Sentinel 可完成主从切换；应用在收敛后可读写；**failover 窗口不保证零丢失**，生产中写请求需重试/幂等，且建议使用托管 Redis 或更完善的 Sentinel/Cluster 方案 |

### 2.4 密码认证演练（2026-12-20 实测）

设置 `REDIS_PASSWORD='<local-test-only>'`（不写入仓库）后启动：

| 检查 | 实测结果 |
|---|---|
| data 节点认证 | `redis-cli PING` 无认证返回 `NOAUTH Authentication required`；带 `REDISCLI_AUTH` 返回 `PONG` |
| Sentinel 监控 | 三个 sentinel healthy；`SENTINEL get-master-addr-by-name` 正常（Sentinel 本身无认证，仅 Docker 内网可达） |
| app-ha | 健康启动；`/ai/status` 返回 `mode=demo`；`POST /user/code?phone=13900000005` 成功 |
| 带密码 failover | `SENTINEL FAILOVER mymaster` → 新主 `172.19.0.4`；Redisson 日志 master 从旧主切到新主；等待收敛后 `POST /user/code?phone=13900000006` 成功；新主上同时存在 `login:code:13900000005`、`login:code:13900000006` |
| 未做 | TLS；Sentinel 自身认证（Redisson 3.13.6 无 sentinel password API）；ACL 用户隔离；切换窗口丢写的客户端重试/幂等 |

**生产前置条件（未在本地验证）**：Redis/Sentinel 密码/ACL/TLS、Redisson 升级（3.13.6 无 sentinel password API）、监控/告警（B）、客户端重试与幂等（D）、Sentinel 奇数节点与网络隔离。

## 3. 同宿主双实例

### 3.1 结构与配置

- `docker-compose.scale.yml`：`app2`（`extends app`，覆盖端口 `127.0.0.1:18083:8082`，`depends_on` 只保留 mysql/redis，不再拉 pgvector）；`nginx-scale`（独立 nginx，`docker/nginx-scale.conf` upstream `app:8082` + `app2:8082`）。
- 共享：MySQL、Redis（登录 token/AI Redis memory）、宿主上传目录 `nginx-1.18.0/html/xiangli/imgs`；AI memory 在 Compose 中已是 `redis`。
- 已具备的多实例基础：stream 消费者名带主机名（`VoucherOrderConsumer`）、async task 用 DB 条件更新抢占（`AsyncTaskServiceImpl`）、登录 token 在 Redis；`AiBulkhead` 为实例级。
- nginx 关键配置：`proxy_connect_timeout 2s`、`proxy_next_upstream error timeout http_502 http_503 http_504`、`proxy_next_upstream_tries 2`；避免一个实例停机时等默认 60s 连接超时。  
  注意：upstream 的 `server app/app2` 在 nginx **启动时**解析，两个实例都应在 nginx 启动前存在；若实例长期下线，应先更新 upstream/重载 nginx。

### 3.2 启动

```powershell
$env:XIANGLI_SYNC_TOKEN='<至少16位本地口令>'; $env:APP_PORT='18082'; $env:WEB_SCALE_PORT='18089'
docker compose -f docker-compose.yml -f docker-compose.scale.yml up -d mysql redis
docker compose -f docker-compose.yml -f docker-compose.scale.yml up -d --no-deps --no-build app app2
docker compose -f docker-compose.yml -f docker-compose.scale.yml up -d --no-deps --no-build nginx-scale
# 访问 http://127.0.0.1:18089/
```

> 前提：基础镜像 `xiangli-app:latest` 已构建；`mysql`/`redis` 健康后再起 app；`pgvector` 未启动时 app 以 `--no-deps` 启动（本地 embedding 关闭，不影响登录/会话验证）。

### 3.3 双实例演练（2026-12-19 实测）

| 检查 | 结果 |
|---|---|
| 实例健康 | `xiangli-app`、`xiangli-app2` 均 `healthy`；`nginx-scale` `healthy`；`/` 返回 200；`/api/ai/status` 返回 `mode=demo` |
| 登录/会话跨实例 | 经 nginx `POST /api/user/code?phone=13900000004` 返回 success；从 Redis 读到验证码；`POST /api/user/login` 返回 token；`GET /api/user/me` 连续 4 次均返回同一用户（id 101508） |
| 单实例停机 | 停止 `xiangli-app` 后，经 nginx 访问 `/api/ai/status` 与 `/api/user/me` 仍返回成功；首个请求约 **2.0s**（`proxy_connect_timeout 2s` 后切到 `app2`），后续正常 |
| 失败的现象 | 若在**停止 app 后重启 nginx-scale**，nginx 启动报 `host not found in upstream "app:8082"`；因此需保持两实例先存在，或维护时更新 upstream/重载 |
| 下单/秒杀 | **未手测**：compose 库无优惠券/秒杀数据；登录/会话与共享 Redis 已验证，订单链路依赖 DB 条件更新/Stream 消费组（单测与既有集成覆盖），多实例下单需在有种子数据的测试环境补测 |

### 3.4 限制

- 仅同宿主共享卷；**同 Docker 主机/单台服务器**可用，不限于“开发电脑”；跨主机需要对象存储/共享存储（NFS 等，应用仍写本地挂载路径）或后续应用级 S3 改造（未做）。
- 跨主机部署需要：外部 MySQL（或主从）、外部 Redis/Sentinel（不能依赖本 overlay 的容器名）、**共享图片存储/对象存储**、外部负载均衡/nginx（不能依赖 Docker 内置 DNS 的 `app`/`app2`）、统一时钟与监控；本 overlay 不覆盖跨主机编排。
- 无全局 AI 并发/限流（`AiBulkhead` 每实例 16，跨实例合计 32；全局限流在 D 阶段）。
- nginx 启动依赖两实例 DNS；无法在单实例缺失时自动启动（不采用动态 resolver）。
- 未验证双实例并发下单/库存竞争；`tb_voucher_order` 唯一索引/DB 条件更新是既有保障。

## 4. MinIO（仅备份目标）与 CDN 反代

### 4.1 MinIO（仅备份目标）

> **上游变化（2026-12-20 核实）**：`minio/minio` 官方 Docker Hub 仓库已下架，`dl.min.io` 返回 410，quay 匿名拉取关闭；官方社区版已归档、不再提供安全更新。当前 `docker/minio/Dockerfile` 从 GitHub Release 固定 `RELEASE.2025-09-07T16-13-09Z` 的 Linux 二进制（`mc` 固定 `RELEASE.2025-08-13T08-35-41Z`），**校验 sha256** 后在 Alpine 上自建 `xiangli-minio:local`；`mc` 已包含在镜像内。生产若需要持续安全更新，建议换成仍在维护的 S3 兼容实现（如 `pgsty/silo`）或托管对象存储；本镜像仅作备份目标。

- `docker-compose.yml` 的 `minio` 服务使用 `profiles: ["minio"]`，默认不启动；必须设置 `MINIO_ROOT_USER`/`MINIO_ROOT_PASSWORD`（`.env.example` 仅占位符）。**MinIO 只接收 `backups/`，应用不会读写 MinIO**。
- 构建/启动：`docker compose --profile minio build minio && docker compose --profile minio up -d minio`（本机 9000/9001 仅绑定 127.0.0.1；healthcheck 用 busybox `wget` 访问 `/minio/health/live`）。
- 备份同步：`ops/backup/minio-sync.sh`（`mc` 已在 `xiangli-minio:local` 镜像内；也可在宿主安装 `mc`）：

```bash
export MINIO_ENDPOINT=http://127.0.0.1:9000
export MINIO_ACCESS_KEY="$(cat /etc/xiangli/minio-access.key)"
export MINIO_SECRET_KEY="$(cat /etc/xiangli/minio-secret.key)"
export MINIO_BUCKET=xiangli-backups
bash ops/backup/minio-sync.sh

# 或直接用自建镜像执行（需与 minio 在同一 Docker 网络）
docker run --rm --network xiangli_default \
  -v "$PWD/ops/backup:/ops/backup:ro" -v "$PWD/backups:/backups" \
  -e MINIO_ENDPOINT=http://minio:9000 -e MINIO_ACCESS_KEY -e MINIO_SECRET_KEY \
  -e MINIO_BUCKET=xiangli-backups -e BACKUP_DIR=/backups \
  --entrypoint bash xiangli-minio:local /ops/backup/minio-sync.sh
```

- **2026-12-20 实测**：
  - `docker compose --profile minio build minio` 成功；`xiangli-minio:local` 启动后 `/minio/health/live` 返回 200，`docker inspect` health=`healthy`、`mem=512MiB`、`restart=unless-stopped`。
  - 生成真实 MySQL 全量备份 `mysql-full-20261220-102033.sql.gz`（5,108 bytes，sha256 `1458a3a4…`）；经 `minio-sync.sh` 同步：**10.91 KiB / 10 个对象（含 `.sha256`/`.meta` 与 weekly 副本）**，同步耗时 <1s；`mc ls --recursive` 可见 `backups/mysql/...`。
  - 用 `mc cp` 从桶下载 `.sql.gz` 与 `.sha256`，`sha256sum -c` 通过（`mysql-full-...sql.gz: OK`）。
  - 当前本机代理仍无法拉取 `minio/minio`/`pgsty/silo` 等非 library 镜像（轩辕镜像提示“免费节点当前繁忙”）；自建镜像绕开了该问题（GitHub Release 可访问）。
- 生产建议：MinIO 仅内网/私有网络；备份桶启用版本/保留策略；访问密钥用密钥管理；不要把 MinIO 暴露为图片公网源；自建社区版无安全更新，需评估替换/隔离。

### 4.2 CDN 反代（只反代 nginx 的 `/imgs/`）

- 应用仍返回 `/blogs/u{id}/{uuid}.jpg|png`，nginx 通过 `/imgs/` 提供静态文件，数据库已有 `/imgs/...` 路径；**不需要改应用字段/路径**。
- CDN 配置约定：
  - 源站：`http://<nginx-host>:8089`（或生产 nginx 地址）；
  - 缓存路径：`/imgs/*`；`/api/*`、`/`、`/uploads` 不缓存或绕过；
  - 缓存键含完整路径/文件名；上传文件名是 UUID，内容不可变，可设长 `max-age`/immutable；
  - 保留 nginx 对 `/imgs/blogs/` 的安全头（`X-Content-Type-Options`、`CSP sandbox`）；CDN 回源应透传或自行补同样头；
  - 回源失败/缓存未命中不应把 `/imgs/` 回退到 `/index.html`；确保 CDN 只按静态 404 处理；
  - 不接受用户可控的源站 Host/回源地址；MinIO **不是**图片公网源。
- 本阶段未接入真实 CDN 供应商、未加缓存头/回源鉴权；以上为接入约定与注意事项。

## 5. 未做/已知限制

- Sentinel：data 节点密码已支持并实测；Sentinel 自身无 auth/ACL/TLS；Redisson 3.13.6 不支持 sentinel 独立密码；failover 窗口写入可能丢失；未验证 Sentinel + 双实例组合（两者分别验证）。
- 双实例：只验证登录/会话和单实例停机；未验证下单/秒杀并发；同宿主共享卷；nginx 启动要求两实例可解析；AI bulkhead 实例级。
- MinIO：只做备份目标；官方镜像已下架，当前自建社区版已归档、无安全更新；已实测启动/健康/同步/下载校验；未做异地保留策略与桶版本策略。
- CDN：仅文档约定，未接供应商。
- MySQL 仍是单机主库；A1 备份/PITR 已覆盖；无 MySQL 高可用。
