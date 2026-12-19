# 备份与恢复 Runbook（MySQL / Redis / 图片）

> 最后更新：2026-12-19（Asia/Shanghai）
> 适用：单机 Docker Compose 与裸机部署；**单机部署没有自动故障转移**，本 runbook 的目标是“可恢复”，不是“高可用”。
> 相关：`ops/backup/`、`docs/ops-checklist.md`、`docker-compose.yml`

## 1. 目标与实测（区分“实测”和“未测”）

| 数据 | 备份机制 | RPO 目标 | 实测/说明 |
|---|---|---|---|
| MySQL | 每日全量（`mysql-full.sh`）+ binlog 保留 7 天 + 每 5 分钟 binlog 同步（`mysql-binlog-sync.sh`） | 主机级 RPO ≤5min | 全量本地一致性快照 + 本机 binlog 可按位点/时间 PITR；**跨主机 RPO 取决于 binlog 同步频率** |
| Redis | AOF `everysec`（Compose 已启用）+ 每 1 分钟 `redis-backup.sh` 复制 RDB/AOF | 同机 ≈1s；备份级 ≤1min | 演练校验 `redis-check-rdb`、`redis-check-aof(manifest)` 通过 |
| 图片 | 每日 `images-backup.sh`（tar + sha256），日备 7 / 周备 4 | ≤24h | 实测 314 文件 / 64MB，打包 7s |
| 恢复 RTO | `restore.sh` + PITR + `verify-restore.sh` | ≤30min | **实测 4s**，但当前演练库 17 张表、只有 4 行标记数据（0 行业务数据）；**生产数据量下的 RTO 尚未演练** |
| 演练日期 | 2026-12-19 | — | 见 §6；Redis/图片/binlog 同步均实测通过 |

> 目标与限制：备份目录默认在仓库根 `backups/`（已 gitignore），仍是**同机备份**；生产需把 `backups/` 同步到独立主机/对象存储，否则主机磁盘损坏会同时丢失数据和备份。图片仍为本地目录，跨主机多实例需对象存储（未在本阶段实施）。

## 2. 脚本与依赖

| 脚本 | 作用 | 关键环境变量（均无默认密码） |
|---|---|---|
| `_common.sh` | 公共日志/校验/轮转函数 | — |
| `mysql-full.sh` | 全量一致性备份 + binlog 位点 + 关键表行数 + sha256 | `MYSQL_HOST` `MYSQL_PORT` `MYSQL_USER` `MYSQL_PASSWORD` `MYSQL_DATABASE` `BACKUP_DIR` `MYSQL_RETENTION_DAYS` `MYSQL_WEEKLY_KEEP` |
| `mysql-binlog-sync.sh` | 复制 `mysql-bin.*` 到备份目录并保留 7 天 | `MYSQL_BINLOG_DIR` `BACKUP_DIR` `BINLOG_RETENTION_DAYS` |
| `mysql-pitr.sh` | 用 `mysqlbinlog` 按起点/时间回放到临时库 | `MYSQL_HOST` `MYSQL_PORT` `MYSQL_USER` `MYSQL_PASSWORD` `MYSQL_DATABASE` `MYSQL_BINLOG_DIR` |
| `restore.sh` | 恢复全量到**临时库**，可选 `--pitr-to` | 同上 + `BACKUP_DIR` |
| `verify-restore.sh` | 校验关键表行数、标记行、打印 RTO | `MYSQL_*` `BACKUP_DIR` |
| `redis-backup.sh` | BGSAVE + 复制 RDB/AOF + 校验 + sha256 | `REDIS_HOST` `REDIS_PORT` `REDIS_PASSWORD` `REDIS_DATA_DIR` `BACKUP_DIR` `REDIS_KEEP` |
| `images-backup.sh` | 打包上传目录 + sha256 + 文件清单 | `UPLOAD_DIR` `BACKUP_DIR` `IMAGES_RETENTION_DAYS` `IMAGES_WEEKLY_KEEP` |

**客户端要求**：
- 需要 `mysqldump`、`mysql`、`mysqlbinlog`（MySQL 8.x client 工具）、`redis-cli`、`redis-check-rdb`、`redis-check-aof`、`bash`、`sha256sum`、`tar`、`gzip`。
- **注意**：官方 `mysql:8.4` 镜像只带 `mysql`/`mysqldump` 等，**不含 `mysqlbinlog`**。Linux/Git Bash 环境请安装 MySQL 客户端工具；或使用自建的工具镜像。2026-12-19 本地演练中，因本机无客户端，临时使用从 MySQL 8.0.46 官方 RPM 提取的 `mysqlbinlog` 读取 8.4 binlog 完成 PITR；该做法仅作本地演练，**不建议作为生产方案**。
- 本脚本只从环境变量读密码；不要把密码写入脚本、`.env` 提交文件或日志。建议 `chmod 600` 保存环境文件并 `set -a; source /etc/xiangli/backup.env; set +a`。

## 3. 定时任务

Linux cron 示例（环境文件不入库，权限 600）：

```cron
# 每日 02:00 全量；每 5 分钟同步 binlog；每分钟备份 Redis；每日 03:00 备份图片
0 2 * * *   set -a; . /etc/xiangli/backup.env; set +a; cd /opt/xiangli && bash ops/backup/mysql-full.sh >> /var/log/xiangli-backup.log 2>&1
*/5 * * * * set -a; . /etc/xiangli/backup.env; set +a; cd /opt/xiangli && bash ops/backup/mysql-binlog-sync.sh >> /var/log/xiangli-backup.log 2>&1
* * * * *   set -a; . /etc/xiangli/backup.env; set +a; cd /opt/xiangli && bash ops/backup/redis-backup.sh >> /var/log/xiangli-backup.log 2>&1
0 3 * * *   set -a; . /etc/xiangli/backup.env; set +a; cd /opt/xiangli && bash ops/backup/images-backup.sh >> /var/log/xiangli-backup.log 2>&1
```

Windows 计划任务示例（用 PowerShell 包装 `bash.exe`，凭据放用户环境变量/受保护文件）：

```powershell
# 以管理员身份执行；按实际 Git Bash 路径和环境文件调整
schtasks /Create /SC DAILY /ST 02:00 /TN "Xiangli-MySQL-Full" /TR "`"C:\Program Files\Git\bin\bash.exe`" -lc `"set -a; . /c/xiangli/backup.env; set +a; cd /c/develop/Git/Reposity/xiangli && bash ops/backup/mysql-full.sh`""
schtasks /Create /SC MINUTE /MO 5 /TN "Xiangli-Binlog-Sync" /TR "`"C:\Program Files\Git\bin\bash.exe`" -lc `"set -a; . /c/xiangli/backup.env; set +a; cd /c/develop/Git/Reposity/xiangli && bash ops/backup/mysql-binlog-sync.sh`""
schtasks /Create /SC MINUTE /MO 1 /TN "Xiangli-Redis-Backup" /TR "`"C:\Program Files\Git\bin\bash.exe`" -lc `"set -a; . /c/xiangli/backup.env; set +a; cd /c/develop/Git/Reposity/xiangli && bash ops/backup/redis-backup.sh`""
```

> 生产安全建议：备份环境文件只给运行账户读；Redis/MySQL 使用专用备份账号；`backups/` 同步到独立主机/对象存储，并定期在**隔离环境**做恢复演练。

## 4. MySQL 全量备份与恢复

```bash
# 宿主机连 compose MySQL（端口 13306）；密码从环境变量读，不写命令
export MYSQL_HOST=127.0.0.1 MYSQL_PORT=13306 MYSQL_USER=root MYSQL_DATABASE=xiangli
# 密码只从受保护文件/密钥管理读取，不写进命令、脚本或仓库
export MYSQL_PASSWORD="$(cat /etc/xiangli/mysql-backup.pass)"
export BACKUP_DIR=/opt/xiangli/backups
bash ops/backup/mysql-full.sh
```

产物：`backups/mysql/mysql-full-<UTC时间>.sql.gz`、`.sha256`、`.meta`（含 `BINLOG_FILE`/`BINLOG_POSITION` 与 4 张关键表基线计数）；周日额外复制到 `weekly/`，日备保留 7 天、周备保留 4 份。  
> 关键表计数在**备份开始前**采集，作为“恢复后至少应有”的基线；备份期间有写入时快照会 >= 基线。若期间有大量删除，计数可能小于基线导致误报，需结合 `--marker-sql` 和业务校验（或先在低写入窗口做精确演练）。

恢复（**必须指定临时库**，拒绝 `xiangli` 与源库同名）：

```bash
# 先确认要在临时库恢复；--recreate-target 才会删除同名临时库
bash ops/backup/restore.sh /opt/xiangli/backups/mysql/mysql-full-YYYYMMDD-HHMMSS.sql.gz \
  --target-db xiangli_restore_YYYYMMDD \
  --pitr-to '2026-12-19 13:15:30'
bash ops/backup/verify-restore.sh --target-db xiangli_restore_YYYYMMDD \
  --meta /opt/xiangli/backups/mysql/mysql-full-YYYYMMDD-HHMMSS.sql.gz.meta \
  --marker-sql "SELECT COUNT(*) FROM tb_shop WHERE name='PITR_DRILL_MARKER'"
```

PITR 说明：
- `mysql-full.sh` 使用 `mysqldump --single-transaction --source-data=2`，不写 `CREATE DATABASE/USE`，因此可恢复到任意临时库；`.meta` 记录 binlog 起点。
- `mysql-pitr.sh` 使用 `mysqlbinlog --rewrite-db='xiangli->临时库' --database=临时库 --skip-gtids --start-position=<位点> --stop-datetime=<时间>` 回放（MySQL 8.4 支持 `--rewrite-db`，见官方 [mysqlbinlog 文档](https://dev.mysql.com/doc/refman/8.4/en/mysqlbinlog.html)）。
- **恢复前务必停写或确认 binlog 截止点**；本脚本只写临时库，不提供“一键覆盖生产”；生产恢复应走变更审批与只读/维护窗口。
- `verify-restore.sh` 的 `--meta` 用于基线比对；PITR 后计数只要求 `>=` 基线，并用 `--marker-sql` 断言标记行。
- RTO 由 `restore.sh` 写入 `backups/restore-<target>.meta`，`verify-restore.sh` 读取并打印。

## 5. Redis / 图片 / binlog 同步

```bash
# Redis（compose 下用容器内客户端；REDIS_DATA_DIR=/data；密码用环境变量）
docker run --rm --network xiangli_default \
  -v "$PWD/ops/backup:/ops/backup:ro" -v "$PWD/backups:/backups" -v "xiangli_redis-data:/data:ro" \
  -e REDIS_HOST=redis -e REDIS_PORT=6379 -e REDIS_DATA_DIR=/data -e BACKUP_DIR=/backups \
  redis:7 bash /ops/backup/redis-backup.sh
# 产物 backups/redis/redis-<时间>/{dump.rdb,appendonlydir,SHA256SUMS}，保留最近 REDIS_KEEP 份

# 图片（本机 Git Bash/WSL 可直接跑）
bash ops/backup/images-backup.sh
# 产物 backups/images/images-<时间>.tar.gz + .sha256 + .meta

# binlog 增量同步（无密码，读数据卷）
docker run --rm -v "$PWD/ops/backup:/ops/backup:ro" -v "$PWD/backups:/backups" \
  -v "xiangli_mysql-data:/var/lib/mysql:ro" \
  -e MYSQL_BINLOG_DIR=/var/lib/mysql -e BACKUP_DIR=/backups \
  mysql:8.4 bash /ops/backup/mysql-binlog-sync.sh
```

恢复 Redis/图片：把备份的 `dump.rdb`/`appendonlydir` 放回 Redis 数据目录并重启（需确认 AOF 与 RDB 一致性）；图片按原目录结构解包到 `XIANGLI_UPLOAD_DIR`（数据库存 `/imgs/...`，不要改名）。**本阶段未做自动恢复脚本**，按上步骤人工执行并验证。

## 6. 2026-12-19 演练记录（实测）

### 6.1 基线

- `docker compose config --quiet`：exit 0；服务：mysql、redis、pgvector、app、nginx、prometheus。
- Docker Desktop 启动后，Docker VM 内存 15.48GiB；本机 31.7GiB，空闲约 14GB。
- 容器 idle（当前 compose 未加限制时）：`mysql` **452.2MiB**、`redis` **6.281MiB**；加限制后：`mysql` **423.2MiB/1.5GiB**、`redis` **5.551MiB/512MiB**。
- 本机应用 Java（非容器）约 **507MB**；IntelliJ 进程不计入。
- 加限制后 `docker inspect` 验证：mysql `restart=unless-stopped`、`mem=1610612736`、`nanoCpus=1000000000`、健康 `healthy`；redis `restart=unless-stopped`、`mem=536870912`、`nanoCpus=500000000`、健康 `healthy`。
- app/nginx 在镜像可用时用 `docker compose up -d --no-deps --no-build app nginx` 单独启动验证：app `restart=unless-stopped`、`mem=1610612736`、`nanoCpus=2000000000`、健康 `healthy`，idle 约 **349.6MiB/1.5GiB**；nginx `restart=unless-stopped`、`mem=134217728`、`nanoCpus=250000000`、健康 `healthy`，idle 约 **13.16MiB/128MiB**；`/ai/status` 返回 `mode=demo`（该容器未注入 AI Key，符合预期），`/` 返回 200。
- **未验证**：pgvector/prometheus 未启动——完整 `docker compose up -d` 时 `pgvector/pgvector:pg16` 与 `prom/prometheus:v3.2.1` 镜像拉取被当前镜像代理拒绝（“免费节点当前繁忙”）；mysql/redis/app/nginx 已实测，pgvector/prometheus 的 healthcheck/资源限制待镜像可用时验证。演练后 compose 服务已停止，本地 8082/8089 开发实例不受影响。

### 6.2 MySQL 全量 → 标记行 → 恢复 → PITR

| 时间（Asia/Shanghai） | 动作 | 结果 |
|---|---|---|
| 13:14:46 | 在 compose MySQL 上执行 `mysql-full.sh`（`mysql:8.4` 容器内） | `mysql-full-20261219-051446.sql.gz` 5,108 bytes；sha256 `7a8092c4…a069c`；`binlog=mysql-bin.000001`、`position=158`；17 张表但业务数据为空，4 张关键表基线均为 0 |
| 13:15:23 | 向 `tb_shop`、`tb_voucher_order`、`tb_async_task`、`tb_pay_record` 各插入 1 行标记数据 | 4 表计数均 1；`SHOW BINARY LOG STATUS` = `mysql-bin.000001` pos 1621 |
| 13:49:22–13:49:26 | `restore.sh` 全量恢复到临时库 `xiangli_restore_drill_20261219` 并 PITR 到 `2026-12-19 13:15:30` | 恢复 + PITR 完成；**RTO=4s**（`backups/restore-...meta` 记录） |
| 13:49:31 | `verify-restore.sh` + 标记查询 | `tb_shop=1`、`tb_voucher_order=1`、`tb_async_task=1`、`tb_pay_record=1`（基线 0，全部 `>=`）；marker count=1；校验通过 |

> 说明：本次演练库只有 17 张空表和 4 行标记数据，**4s 不代表生产数据量 RTO**；生产量级（120 万行）必须在目标环境重新演练，当前标“容量型 RTO 未测”。
> 本次演练后已清理临时库与 4 行标记；备份文件保留在 `backups/`（已 gitignore）。

### 6.3 其他脚本

| 时间 | 脚本 | 实测结果 |
|---|---|---|
| 13:49:48–49 | `redis-backup.sh`（`redis:7` 容器内） | `redis-check-rdb OK`；`redis-check-aof(manifest) OK`；产物 `redis-20261219-054949`；`SHA256SUMS` sha256 `65bc6d11…0a0b` |
| 13:50:00–07 | `images-backup.sh`（WSL/Git Bash） | `images-20261219-135000.tar.gz` 约 64MB，314 文件，7s；sha256 `fe5f1f86…d15f5` |
| 13:50:08 | `mysql-binlog-sync.sh` | 同步 `mysql-bin.000001` 到 `backups/mysql/binlog/`，新增/更新 1 个 |

### 6.4 脚本静态校验

`bash -n` 对 `ops/backup/*.sh` 全部通过；`docker compose config --quiet` 通过。

## 7. 已知限制与后续

- 单机无自动故障转移；Redis 只有 AOF 本地持久化，不含 Sentinel（A2 范围，未实施）；MySQL 无主从/自动切换。
- 备份默认同机 `backups/`；**尚未实现异地/对象存储同步**（MinIO 备份目标在 A2 另议）。
- 图片仍为本地目录；多主机部署需对象存储或共享存储。
- `mysqlbinlog` 不在 `mysql:8.4` 镜像内；生产需安装客户端工具或专用工具镜像。
- 仅验证了空库 + 标记行的恢复；大数据量 RTO、并发写入下 PITR 边界、备份期间业务性能影响未测。
- 未实现自动恢复/自动清理临时库；恢复是人工流程。
- 未接入告警（备份失败/超时不在 B 的指标内，后续 B/E 可补）。
