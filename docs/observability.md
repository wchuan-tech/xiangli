# 可观测性与值班手册

## 访问入口

- 本地裸机默认通过 `http://127.0.0.1:8081/actuator/prometheus` 查看 Prometheus 指标。开发 profile 暴露 health、info、metrics、prometheus。
- Compose 环境中应用管理端口为容器内 `8083`，只在 Compose 网络中被 Prometheus 抓取，宿主机不发布该端口。
- Prometheus、Grafana、Alertmanager 分别绑定宿主机 loopback 的 `9090`、`3000`、`9093`，不可直接从公网访问。
- Grafana 默认本地账号为 `admin`，部署时通过 `GRAFANA_ADMIN_USER`、`GRAFANA_ADMIN_PASSWORD` 覆盖。务必更改示例密码。
- Grafana 自动加载 `ops/grafana/dashboards/xiangli-overview.json`，数据源自动指向 Prometheus。

启动完整观测栈使用 `docker compose up -d --build`。如只需验证配置，执行 `docker compose config -q`。GitHub Actions 使用固定版本 Prometheus 容器运行 `promtool check rules` 与 `promtool test rules`。

## 指标目录

| Prometheus 注册名 | 类型与标签 | 说明 |
|---|---|---|
| `xiangli_async_task_backlog` | Gauge，`type,state` | 等待执行与运行中的异步任务数，20 秒定时读取聚合 SQL |
| `xiangli_async_task_failed` | Gauge，`type` | 终态失败异步任务数 |
| `xiangli_stream_orders_length` | Gauge | `stream.orders` XLEN |
| `xiangli_stream_orders_pending` | Gauge | 消费组 `g1` 的 XPENDING 汇总数 |
| `xiangli_dlq_length` | Gauge | `stream.orders.dlq` XLEN |
| `xiangli_order_status` | Gauge，`status` | 按订单状态聚合的订单数 |
| `xiangli_ai_fallback_total` | Counter，`reason` | fallback 请求计数，reason 仅为 timeout/exception/capability/key/bulkhead/other |
| `xiangli_ai_guard_failures_total` | Counter | 护栏无效判定、重写失败或最终摘要降级事件 |
| `xiangli_ai_guard_unavailable_total` | Counter | 护栏校验不可用并放行原回答 |
| `xiangli_ai_daily_token_budget` | Gauge | `XIANGLI_AI_DAILY_TOKEN_BUDGET`，用于近 24 小时 token 告警 |
| `xiangli_ai_model_requests_total` | Counter，`operation,outcome` | 现有模型请求结果 |
| `xiangli_ai_model_duration_seconds` | Histogram，`operation,outcome` | 现有模型调用耗时 |
| `xiangli_ai_tokens_total` | Counter，`type,model` | prompt/completion/cache hit/miss/reasoning token |

业务指标默认开启。设置 `XIANGLI_BUSINESS_METRICS_ENABLED=false` 可关闭 Gauge 采集器与 AI 业务 Counter。Gauge 由定时任务刷新，数据库或 Redis 查询失败会记录 warn 并保留上次完整采样值，不在 scrape 请求中查询业务存储。标签不含用户、IP、URL、异常文本或订单 ID。

## SLO 目标与边界

建议单机观察目标为核心读接口可用性 99.5%、核心 API p99 ≤500 ms、写入/订单 p99 ≤1 s。HA 验证完成后再考虑将可用性目标收紧至 99.9%。AI 是增强能力，单独看 fallback/错误/延迟，不计入核心 API 可用性 SLO。AI token 预算默认 1,000,000 token/滚动 24 小时，可通过 `XIANGLI_AI_DAILY_TOKEN_BUDGET` 调整。

这些是目标值，不代表已经达到。单机采样不能证明长期 SLO。预算告警基于 token 数，不含模型输入/输出价格、缓存折扣或汇率，不能视为货币成本结算。

## 告警排查

| 告警 | 先看什么 | 处置建议 |
|---|---|---|
| `ApiHigh5xxRatio` | Grafana API 5xx、应用错误日志和 Hikari pending | 确认依赖是否故障，必要时回滚最近版本；AI 接口可接受既有降级，核心写入不可用时先限流 |
| `ApiP99LatencyHigh` | API p99、JVM GC、Hikari 等待、Redis 命令耗时 | 检查线程池和慢查询，按瓶颈恢复依赖或暂时降低流量 |
| `HikariPoolSaturated` | active/idle/pending/max 和数据库慢查询 | 先排查连接泄漏/慢查询，再根据 DB 上限评估扩池 |
| `MysqlConnectionsNearLimit` | mysqld exporter 连接数与 MySQL processlist | 清理异常客户端，核对连接池总量和实例数 |
| `RedisUnavailable` | Redis 容器健康、Exporter 日志和 Redis 主从状态 | 恢复 Redis；应用已有部分降级路径，检查登录、订单消费和缓存重建 |
| `RedisMemoryHigh` / `RedisEvictionsDetected` | Redis used/max、evictions、Stream 长度 | 查找无界 key/Stream 增长，先扩容或清理已确认可删除的数据；库存和订单队列不可随意淘汰 |
| `AsyncTaskBacklogHigh` / `AsyncTaskFailed` | 按 type 的 WAITING/RUNNING/FAILED Gauge 和任务 last_error | 检查 worker、DB 和处理器错误，人工修复失败任务前确认幂等条件 |
| `OrderStreamDeadLetterNotEmpty` | DLQ 长度、死信记录 `_recordId`/投递次数及消费日志 | 修复消费者或数据问题后按订单幂等规则人工重放，不直接清空 DLQ |
| `AiFallbackRatioHigh` / `AiModelErrorRatioHigh` | AI reason、model outcome、延迟、key 与模型服务状态 | 检查配置/供应商状态；核心业务保持独立，按需接受 AI 降级 |
| `AiDailyTokenBudgetExceeded` | token type/model 与业务预算配置 | 核对请求量、异常重试和模型使用；该告警只提示，不阻断请求 |

## 通知

未设置 `ALERTMANAGER_WEBHOOK_URL` 时，Alertmanager 使用本地空接收器，告警仍能在 Prometheus 的 Alerts 与 Alertmanager 页面查看，但不会通知值班人员。设置 webhook 环境变量并重启 Alertmanager 后才会发送通知。真实 webhook、邮件凭据和接收人未在本地配置，因此真实值班链路尚未验证。单人维护建议设置一个 webhook 接收器并维护升级/静默规则。

## 当前缺口

- 订单状态有低基数状态 Gauge。秒杀库存没有做逐券指标，避免 voucher ID 持续增长带来高基数；目前应使用 Redis 管理命令或业务查询排查具体库存。
- MySQL exporter 使用 Compose 中已有的 MySQL root 凭据，虽然仅在容器网络内开放，但其权限高于专用只读监控用户。生产应换成仅授予必要 global status 权限的监控账号。
- 日志已加入 request ID 与已认证 userId MDC 字段，未启用 JSON encoder 与 OTLP trace/span。
- 告警规则测试覆盖 DLQ 为空时不触发、非空时触发。其他表达式已通过 promtool 语法检查后仍需在目标环境用实际指标观察阈值。
- 单人/单机项目没有独立值班团队；没有配置真实 webhook 时不能声称告警已送达。
