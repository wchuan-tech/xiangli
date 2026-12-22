# 巷里浏览器回归

在独立开发或 CI 环境使用。测试通过页面发送验证码，只从同一套 Redis 读取本次测试号码的验证码，完成真实登录。全流程使用模拟余额支付，保持入口与应用限流开启。不要连接生产或共用真实用户。

## 启动与运行

需要 JDK 21、Maven、Docker Compose v2、Node.js 24 和 npm。已运行本机 MySQL、Redis、后端和预览 Nginx 时，核对下表变量并跳过容器步骤。在仓库根目录的 PowerShell 中执行，数据库密码由当前进程环境传入。

```powershell
# Compose 示例。先设置 MYSQL_ROOT_PASSWORD，新测试卷可临时随机生成并在本终端复用。
if (!$env:MYSQL_ROOT_PASSWORD) { $env:MYSQL_ROOT_PASSWORD = [guid]::NewGuid().ToString('N') }
$env:XIANGLI_SYNC_TOKEN = [guid]::NewGuid().ToString('N')
$env:E2E_MYSQL_PASSWORD = $env:MYSQL_ROOT_PASSWORD
$env:E2E_MYSQL_PORT = '13306'
$env:E2E_REDIS_PORT = '16379'
$env:E2E_PHONE = '13900000001'
mvn -q -f xiangli/pom.xml -DskipTests package
docker compose build app
docker compose up -d --wait mysql redis
# 默认未开启 embedding，本测试不依赖 pgvector 或 AI Key
docker compose up -d --no-deps --wait app nginx
```

已有测试库需使用该库当前密码。Compose 固定了容器名，请避免与已有实例冲突。若本机占用 8082/8089，在启动前指定 APP_PORT、WEB_PORT，并同步 E2E_BASE。

```powershell
Set-Location tools/e2e
$env:PUPPETEER_SKIP_DOWNLOAD = 'true'
npm ci
npx playwright install chromium
npm test
npm test
```

| 变量 | 默认值与用途 |
|---|---|
| E2E_BASE | http://127.0.0.1:8089，需有 /api/ 代理 |
| E2E_PHONE | 13900000001，测试专用，若已有非测试账号则退出 |
| E2E_MYSQL_HOST / E2E_MYSQL_PORT | 127.0.0.1 / 3306，Compose 默认映射 13306 |
| E2E_MYSQL_USER / E2E_MYSQL_PASSWORD / E2E_MYSQL_DATABASE | root / 空 / xiangli，按实际测试库配置密码 |
| E2E_REDIS_HOST / E2E_REDIS_PORT / E2E_REDIS_PASSWORD | 127.0.0.1 / 6379 / 空，Compose 默认映射 16379 |
| E2E_HEADLESS / E2E_CHANNEL | 默认无头 Chromium。设 false 显示窗口，设 edge 使用已安装的 Edge |

## 准备与回收

`node e2e-data.js` 单独执行一次准备与重置。`npm test` 在前后自动执行，无须提前导入 SQL。脚本用 MySQL 会话锁串行保护同一测试券，保留标记 XL-E2E-931072 的用户、店铺 931071、券 931072 与秒杀记录。空库还会创建一个分类。固定 ID 可能提升开发库自增水位，推荐使用独立卷。

余额重置到 10000 分，券价 199 分，MySQL 和 Redis 库存均重置为 1。只回收该测试用户在专用券下的订单、相应支付流水、取消与退款任务，以及该店带测试前缀的笔记和测试用户在这些笔记下的评论。检查到其他用户订单、评论、占用的 ID 或运行中任务时停止清理。MySQL 与 Redis 无跨库事务，进程被强制中止时，先确认后台消费完成再执行重置。不得清空 Redis 或全表删除。

测试在登录后重新加载首页以清空匿名首页分页游标，再搜索并点击测试店。订单号保留为字符串，支付和退款按该订单定位；只在接口返回已退款且页面尚未更新时重新加载订单页。退款步骤总超时 30 秒，重置前还检查余额、两条反向流水和双端库存。

## 诊断

- `artifacts/playwright-report.json` 记录本次结果。失败后查看 `artifacts/business-flow/` 下对应目录的截图、错误上下文、diagnostics 附件与 `trace.zip`。用 `npx playwright show-trace <trace.zip路径>` 查看步骤和请求。下次启动会重置该结果目录。trace 可能包含测试凭据，仅在受控环境查看，禁止提交和公开分享。
- 发码失败先核对测试库与应用连接是否一致；429 按 Retry-After 等待，入口登录和发码共享额度。订单未生成检查 stream.orders 消费者，退款超时按诊断中的订单号查看 tb_async_task 的 refund:order: 任务及状态。
- [独立 CI](../../.github/workflows/e2e.yml) 在临时 runner 构建 jar，启动 MySQL、Redis、应用与 Nginx，安装 Chromium 后执行测试，失败产物保留 3 天。
- 旧分页脚本仍由 `node pagination.js <输出子目录名>` 单独执行，沿用原 Edge、分页数据及预置会话要求，不参与新测试。
