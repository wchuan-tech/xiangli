# 巷里 · Xiangli

本地生活探店与本地服务后端工程项目，覆盖附近店铺检索、探店笔记、关注签到、高并发优惠券秒杀与完整订单生命周期，并集成带检索与治理能力的单 Agent AI 探店助手。

- **定位**：围绕真实高并发一致性、接口防护、AI 工程治理、可观测性与自动化回归打造的 Spring Boot 3 全链路示例工程。
- **核心架构**：后端采用 Spring Boot 3.5 + MyBatis-Plus + MySQL 8.4 + Redis 7.4 + Spring AI，按领域模块化分层；前端为无框架单页应用，由 Nginx 托管并反向代理 `/api`。

---

## 核心特性与技术亮点

### 1. 高并发秒杀、订单状态机与性能优化
- **秒杀异步链路**：Redis Lua 原子校验库存与一人一单并写入 `stream.orders`，后台消费组（`VoucherOrderConsumer`）加分布式锁异步落库，支持异常重试认领与死信队列（DLQ）。
- **订单状态机与一致性**：完整覆盖「待支付 → 已支付 → 已核销 / 已取消 / 退款中 → 已退款」6 种状态；余额扣减采用 `WHERE balance >= amount` 条件更新，所有状态迁移均带前置状态条件更新，配合支付流水唯一索引防止重复扣款与重复退款。
- **本地消息表延迟任务**：订单超时未支付（30 分钟）自动取消、退款申请异步回调均在同一数据库事务内入队，支持指数退避重试与超时任务回收，不额外引入 MQ 中间件。
- **缓存与百万级数据优化**：`CacheClient` 封装空值防穿透与逻辑过期防击穿；在 120 万行数据量级下完成全量游标分页与批量操作改造（深分页 `279 ms → 1.8 ms`，10 万粉丝发笔记异步推送 `65 ms` 返回）；单机压测稳态吞吐 **3,400~3,600 QPS**（100 并发为最佳工作点，详见 [QPS 实测](docs/qps-benchmark.md)）。

### 2. 全局限流与订单幂等保护
- **双层限流**：Docker Nginx 按入口分路由执行 IP 限流，应用层通过 Redis ZSET + Lua 实现按用户 / IP / IP+手机号的滑动窗口限流，超额返回 HTTP `429` 与 `Retry-After`。
- **订单幂等**：对秒杀、支付、退款、取消、核销提供可选 `Idempotency-Key` 保护，支持在途并发拦截（HTTP `409`）与非 5xx JSON 响应回放（`Idempotent-Replayed: true`）。
- **故障边界**：Redis 异常时限流与幂等按约定 fail-open 并记录告警，业务正确性仍由数据库条件更新与唯一索引兜底（详见 [限流与幂等说明](docs/rate-limit-idempotency.md)）。

### 3. AI 探店助手（单 Agent + RAG + 治理）
- **核心能力**：支持多轮探店对话（`POST /ai/chat`）、探店笔记草稿生成（`POST /ai/blog/draft`）与店铺点评摘要（`GET /ai/shop/{id}/summary`）；基于 OpenAI 兼容协议（默认对接 DeepSeek），未配置 API Key 时自动降级（`fallback=true`），不影响核心业务。
- **单 Agent 与混合检索**：统一由 Spring AI tool calling 驱动工具循环，结合「区域 + 品类」SQL 检索与向量召回（`bge-m3` / `pgvector`）预加载上下文；对话历史按 token 预算自动裁剪与压缩。
- **护栏、隔离与人工确认**：16 并发舱壁隔离防止慢模型拖垮业务线程；工具调用回答经 `OutputGuard` 事实核验，不通过时自动重写或降级为事实摘要；写工具与外部 MCP 工具默认 fail-closed，需经人工确认（HITL）接口原子领取后方可执行。

### 4. 数据库演进、可观测性与高可用运维
- **数据库迁移**：由 Flyway 管理 schema 演进（`V1__baseline.sql`、`V2__allow_voucher_repurchase.sql`），启动自动建表并校验 checksum。
- **监控告警**：集成 Spring Boot Actuator 与 Prometheus / Grafana / Alertmanager，采集业务指标、订单积压、DLQ 长度与 AI token 消耗，告警规则经 `promtool` 自动校验。
- **备份与高可用方案**：提供 MySQL 全量 + binlog PITR、Redis 与图片备份恢复脚本，以及 Redis Sentinel 主从切换与同宿主双实例 Compose 扩展配置。

---

## 技术栈与目录结构

| 类别 | 技术选型 |
|---|---|
| 后端 | Java 21、Spring Boot 3.5.16、MyBatis-Plus 3.5.8、Spring AI 1.1.8、Flyway |
| 存储与中间件 | MySQL 8.4、Redis 7.4、Redisson 3.13.6、pgvector（可选向量库） |
| 前端与网关 | 原生 HTML/CSS/JS 单页应用、Nginx 1.27 |
| 运维与测试 | Docker Compose、Prometheus / Grafana / Alertmanager、JUnit 5、Testcontainers、Playwright |

```text
<repo-root>/
├── xiangli/                     # Spring Boot 后端模块（artifactId: xiangli，包名 com.xiangli）
│   └── src/main/java/com/xiangli/
│       ├── common/              # 缓存、限流、幂等、拦截器、统一返回等通用能力
│       ├── config/              # Web/MVC、Redis、安全与全局配置
│       ├── infrastructure/      # Redis Stream 消费者、本地消息表异步任务调度
│       └── modules/             # 领域模块：user / shop / content / social / order / ai
├── nginx-1.18.0/html/xiangli/   # 前端单页应用静态资源
├── docker/                      # Nginx、Prometheus、Redis Sentinel、MinIO 等容器配置
├── ops/                         # Prometheus 告警规则、Grafana 面板与备份恢复脚本
├── tools/e2e/                   # Playwright 端到端业务流测试与分页回归脚本
├── docs/                        # 架构流程、压测报告、测试报告与运维手册
├── .github/workflows/           # ci.yml / integration.yml / e2e.yml
└── docker-compose*.yml          # 单机完整栈、Redis Sentinel 与双实例编排
```

---

## 快速启动与运行

### 方式一：Docker Compose 一键启动（推荐）

需要 Docker Compose v2、JDK 21 与 Maven。环境变量模板见 [.env.example](.env.example)（`prod` profile 要求 `XIANGLI_SYNC_TOKEN` 不少于 16 位；`DEEPSEEK_API_KEY` 与 `XIANGLI_AMAP_KEY` 均为可选，未配置时自动降级）。

在仓库根目录执行：

```powershell
# 设置必需的本地同步口令（至少 16 位）
$env:XIANGLI_SYNC_TOKEN = [guid]::NewGuid().ToString('N')

# 构建 jar、构建镜像并启动 MySQL + Redis + 应用 + Nginx
mvn -q -f xiangli/pom.xml -DskipTests package
docker compose build app
docker compose up -d --wait mysql redis
docker compose up -d --no-deps --wait app nginx
```

| 服务 | 默认宿主端口 | 说明 |
|---|---:|---|
| `nginx` | `8089` | 前端页面与 `/api` 反向代理（`http://127.0.0.1:8089/`） |
| `app` | `8082` | Spring Boot 后端（健康检查 `http://127.0.0.1:8082/actuator/health`） |
| `mysql` | `13306` | MySQL 8.4（避开本机 `3306`） |
| `redis` | `16379` | Redis 7.4（避开本机 `6379`） |

停止并清理容器：`docker compose down`（加 `-v` 同时清理测试卷）。

### 方式二：本地开发环境运行

1. 启动本机 MySQL 8.4（`127.0.0.1:3306`，创建库 `xiangli`，启动应用后由 Flyway 自动建表）与 Redis 7.4（`127.0.0.1:6379`）。
2. 从仓库根目录启动后端：

```bash
cd xiangli
mvn spring-boot:run
```

3. 可选环境变量：
   - `DEEPSEEK_API_KEY`：开启真实 AI 对话/摘要/草稿（未配置时自动返回演示降级文案）
   - `XIANGLI_AMAP_KEY`：开启高德 POI 店铺同步（`POST /shop/sync`）
   - `XIANGLI_UPLOAD_DIR`：指定图片上传目录（生产环境必须显式配置并与 Nginx `/imgs/` 挂载一致）

主要前端页面路由：`#/home`（首页探店与搜索）、`#/shop/{id}`（店铺详情/评价/优惠券）、`#/blog/new/{shopId}`（发笔记）、`#/blog/{id}`（笔记详情与评论）、`#/orders`（订单支付/核销/取消/退款）、`#/me`（个人中心/签到/关注）。

---

## 测试与验证

项目按「单元测试 + 本地集成 → Testcontainers 容器集成 → Playwright 端到端回归」分层验证，并已全部接入 GitHub Actions：

```bash
# 1. 单元测试与本地集成测试（需本机 MySQL 与 Redis 6379，共 222 项；未启 Ollama 时 1 项评估冒烟自动跳过）
cd xiangli
mvn -B "-Dredis.test.port=6379" test

# 2. Testcontainers 容器集成测试（需 Docker；13 项，覆盖 200 并发防超卖、一人一单、越权、缓存穿透、竞态与 DLQ）
mvn -B test -Pintegration

# 3. 限流与订单幂等专项测试
mvn -B "-Dredis.test.port=6379" "-Dtest=RateLimitInterceptorTest,IdempotencyFilterTest,RequestProtectionLiveTest" test
```

Playwright 端到端回归覆盖「验证码登录 → 搜索逛店 → 发布笔记 → 秒杀下单 → 余额支付 → 异步退款与双端库存校验」，环境准备与清理说明见 [tools/e2e/README.md](tools/e2e/README.md)：

```bash
cd tools/e2e
npm ci
npx playwright install chromium
npm test
```

- **CI 流水线**：
  - [ci.yml](.github/workflows/ci.yml)：`mvn -B test` + Prometheus 告警规则 `promtool` 校验
  - [integration.yml](.github/workflows/integration.yml)：独立运行 `mvn -B test -Pintegration`（`main` push、PR、每周定时与手动触发）
  - [e2e.yml](.github/workflows/e2e.yml)：独立 Compose 环境运行 Playwright 全业务流回归

---

## 文档索引

| 主题 | 文档 |
|---|---|
| 业务与技术链路流程图 | [docs/flows.md](docs/flows.md) |
| 测试报告与实测数据（单元 / 集成 / E2E / CI） | [docs/testing.md](docs/testing.md) |
| 全局限流与订单幂等设计 | [docs/rate-limit-idempotency.md](docs/rate-limit-idempotency.md) |
| 订单状态机与本地消息表异步任务 | [docs/order-and-async-task.md](docs/order-and-async-task.md) |
| AI 能力设计与 DeepSeek 适配/治理 | [docs/ai-features.md](docs/ai-features.md) / [docs/ai-deepseek.md](docs/ai-deepseek.md) |
| AI 离线评估基线 | [docs/results.md](docs/results.md) |
| 百万级数据优化与 QPS 压测报告 | [docs/data-scale-up.md](docs/data-scale-up.md) / [docs/qps-benchmark.md](docs/qps-benchmark.md) |
| Docker 部署、可观测性与生产部署清单 | [docs/docker.md](docs/docker.md) / [docs/observability.md](docs/observability.md) / [docs/ops-checklist.md](docs/ops-checklist.md) |
| 备份恢复与高可用（Sentinel / 双实例）手册 | [docs/runbook-backup-restore.md](docs/runbook-backup-restore.md) / [docs/runbook-ha-scale.md](docs/runbook-ha-scale.md) |
