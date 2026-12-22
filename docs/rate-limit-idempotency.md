# 全局限流与订单重试

## 入口和身份

仅 [Docker Nginx](../docker/nginx.conf) 按来源 IP 使用下表的速率和突发额度，均为 nodelay。静态资源和本地 preview 配置保持原样。

| /api 下的入口 | zone | 速率 | burst |
|---|---|---|---|
| /user/code 与 /user/login 共用 | api_auth | 5 次/分 | 3 |
| /voucher-order/seckill/ 前缀 | api_seckill | 5 次/秒 | 10 |
| /ai/ 前缀 | api_ai | 30 次/分 | 10 |
| 其余 API | api_general | 20 次/秒 | 40，另限每 IP 同时 30 个请求 |

超额返回 HTTP 429、`Retry-After: 1` 和 JSON `{"success":false,"errorMsg":"请求过于频繁，请稍后再试","data":null,"total":null}`。入口按 warn 记录。IP 限流仅覆盖单层代理，同一 NAT 出口共享额度。CDN 或多层代理需另配 real_ip 和可信来源。

应用按会话解析、登录校验、滑窗限流、订单幂等的顺序执行。匿名访问受保护接口仍返回 401，会话服务故障仍按原鉴权逻辑处理。公开接口同样匹配规则。

## 应用配置

[application.yaml](../xiangli/src/main/resources/application.yaml) 中的 `xiangli.rate-limit.rules` 按顺序匹配第一条 methods 和 path-pattern（Ant 风格）。所有默认方法均为 POST，窗口均为 60s。

| name | path-pattern | key | limit | 限额变量后缀 |
|---|---|---|---:|---|
| login-code | /user/code | ip+phone | 5 | LOGIN_CODE |
| login | /user/login | ip | 10 | LOGIN |
| seckill | /voucher-order/seckill/** | user | 10 | SECKILL |
| pay | /voucher-order/*/pay | user | 10 | PAY |
| refund | /voucher-order/*/refund | user | 5 | REFUND |
| cancel | /voucher-order/*/cancel | user | 10 | CANCEL |
| ai-chat | /ai/chat | user | 20 | AI_CHAT |

user 缺少登录身份时使用 IP。Redis 的 `rl:{name}:{identity}` 使用用户 ID 或 IP、IP 与手机号组合的 SHA-256 摘要。Lua 一次清掉窗口外记录、计数并决定是否新增成员，毫秒同分时 UUID 区分请求。拒绝时不续期，返回 429，errorMsg 为「操作过于频繁，请稍后再试」，Retry-After 为最早一条到期的剩余秒数，向上取整且至少为 1。多实例需要校时。

| 环境变量 | 默认 | 用途 |
|---|---|---|
| XIANGLI_RATE_LIMIT_ENABLED | true | 应用滑窗，test profile 默认 false |
| XIANGLI_RATE_LIMIT_TRUST_FORWARDED_HEADERS | false | 默认取 remoteAddr，开启后取 X-Forwarded-For 第一项 |
| XIANGLI_RATE_LIMIT_加上表后缀 | 见上表 | 例如 XIANGLI_RATE_LIMIT_PAY=30 |
| XIANGLI_IDEMPOTENCY_ENABLED | true | 订单重试，test profile 默认 false |
| XIANGLI_IDEMPOTENCY_HEADER_NAME | Idempotency-Key | 可选请求头 |
| XIANGLI_IDEMPOTENCY_IN_PROGRESS_TTL | 60s | 在途占位，须覆盖最长请求 |
| XIANGLI_IDEMPOTENCY_SUCCESS_TTL | 24h | 响应保留时间 |
| XIANGLI_IDEMPOTENCY_MAX_RESPONSE_BYTES | 65536 | 响应体原始字节上限 |

只有后端仅对可信代理开放、入口清除客户自行传入的转发链时才开启信任。当前 Docker 配置保留追加转发链的行为，直接开放的后端应保留 false。用 Compose override 将上述环境变量传给 app 并重建容器。隔离压测环境可提高对应限额，或设置 XIANGLI_RATE_LIMIT_ENABLED=false 并直连应用，恢复后重启。入口规则独立生效。

## 订单幂等

`xiangli.idempotency.rules` 默认覆盖秒杀、支付、退款、取消和核销的 POST。客户端为每次操作生成独立键，仅重试时复用。缺头跳过，空值、多值或不匹配 `^[A-Za-z0-9_-]{8,64}$` 则返回 400 和「幂等键格式错误」。

1. Filter 仅包装匹配的带头请求。MVC 在鉴权和限流后，用 Lua 的 SET NX PX 占用 `idem:{userId}:{method}:{path}:{key}`。同一用户更换有效登录会话仍共享结果，查询参数和请求体不参与区分。
2. IN_PROGRESS 附带本次请求唯一标识。重复请求收到 409、`Retry-After: 1` 和 `{"success":false,"errorMsg":"请求正在处理中，请勿重复提交"}`。
3. 非 5xx 的 JSON 响应（含业务失败）转为 DONE。重试回放状态码、Content-Type 和原始字节，带 `Idempotent-Replayed: true`。重试仍占用限流额度。
4. 未捕获异常、5xx、超大或非 JSON 响应释放占位。完成和释放均原子校验归属，旧请求不能改写新占位。既有异常处理器已经转换成 HTTP 200 的业务失败仍会缓存。

Redis 出错时两个模块 warn 并放行，写回失败仍返回原响应，占位等短 TTL 到期。Redis 不可用、在途时间超过 TTL、提交后进程退出或客户端换键时仍可能重复执行。保留数据库条件更新和唯一约束。仅用于同步小 JSON，不用于文件或流式响应。

## 本地复核

宿主 8082、8089 已有服务，验收用独立 Compose 项目将容器内 8082、80 分别映射到 18082、18089。以下无效手机号只用于测试入口和应用计数，不会发送验证码。替换为本地端口后可复测。

```bash
docker run --rm --add-host app:127.0.0.1 -v "$PWD/docker/nginx.conf:/etc/nginx/conf.d/default.conf:ro" nginx:1.27-alpine nginx -t
for i in {1..6}; do curl -siX POST 'http://127.0.0.1:18089/api/user/code?phone=invalid-edge'; done
for i in {1..6}; do curl -siX POST 'http://127.0.0.1:18082/user/code?phone=repeat-direct'; done
# 仅对隔离环境的测试账号及待支付测试订单使用，令牌从正常登录取得
for i in 1 2; do
  curl -siX POST "http://127.0.0.1:18082/voucher-order/$ORDER_ID/pay" \
    -H "authorization: $TEST_TOKEN" -H 'Idempotency-Key: paycheck_v1'
done
```

实测 nginx -t 成功。入口空闲后连续请求返回 200 × 4、429 × 2，Retry-After 为 1。直连返回 200 × 5、429，Retry-After 为 58。两个 429 均为上述 JSON。用 Node HTTP 客户端执行同等支付请求，并在请求前后执行下列查询。

```sql
SELECT balance, (SELECT COUNT(*) FROM tb_pay_record WHERE order_id=920001 AND direction=1) AS payments
FROM tb_user WHERE id=920002;
```

| 订单 | 实测 HTTP 与响应 | 余额（分） | 该单支付流水数 |
|---|---|---|---|
| 920001 | 两次 200，均为 `{"success":true,"data":"已支付"}`，第二次 Idempotent-Replayed 为 true | 10000 → 9801 | 0 → 1 |
| 920002 | 首次 200，重叠请求 409、Retry-After 为 1，正文为上述处理中 JSON | 9801 → 9602 | 0 → 1 |

并发验收在独立连接中用事务锁住测试用户行，首请求占位后发第二个请求，再释放行锁。退出登录后用同键重试实测 401。可用 `mvn -q "-Dredis.test.port=6379" -Dtest=RequestProtectionLiveTest test` 复测 Redis 竞态。
