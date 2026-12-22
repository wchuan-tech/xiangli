const { test, expect } = require('@playwright/test');
const { openFixture } = require('../e2e-data');

async function postFromUi(page, selector, path) {
  const response = page.waitForResponse(r => r.request().method() === 'POST' &&
    new URL(r.url()).pathname === '/api' + path, { timeout: 15000 });
  const [res] = await Promise.all([response, page.locator(selector).click()]);
  expect(res.status(), path).toBe(200);
  const result = await res.json();
  expect(result.success, path + ' ' + (result.errorMsg || '')).toBe(true);
  return result.data;
}

// 使用页面登录后持有的会话，订单号全程按字符串处理。
async function api(page, path, method = 'GET') {
  return page.evaluate(async ({ path, method }) => {
    const res = await fetch('/api' + path, {
      method, headers: { authorization: localStorage.getItem('xl_token') || '' },
      signal: AbortSignal.timeout(5000),
    });
    if (!res.ok) throw Error(path + ' HTTP ' + res.status);
    return res.json();
  }, { path, method });
}

test('登录 → 逛店 → 发笔记 → 秒杀下单 → 支付 → 退款', async ({ page }, testInfo) => {
  const errors = [];
  const network = [];
  const log = value => String(value).replace(/1\d{10}|[a-z0-9_-]{24,}|\b\d{6}\b/gi, '[redacted]').slice(0, 400);
  page.on('pageerror', e => errors.push('pageerror ' + log(e.message)));
  page.on('console', msg => {
    if (msg.type() === 'error' && !/Failed to load resource.*status of 4\d\d/.test(msg.text()))
      errors.push('console ' + log(msg.text()));
  });
  page.on('requestfailed', r => {
    const reason = r.failure()?.errorText;
    const message = r.method() + ' ' + new URL(r.url()).pathname + ' ' + reason;
    network.push(message);
    if (reason !== 'net::ERR_ABORTED') errors.push(message);
  });
  page.on('response', r => {
    const path = new URL(r.url()).pathname;
    if (r.status() >= 400) network.push(r.status() + ' ' + path);
    if (r.status() >= 500 || (r.status() >= 400 && path.startsWith('/api/')))
      errors.push(r.status() + ' ' + path);
  });

  let orderId, lastStatus, loggedIn = false;
  const fixture = await test.step('重置专用测试数据', () => openFixture());
  const { phone, shop, voucher, marker } = fixture;
  const row = () => page.locator('#orderList .comment').filter({ hasText: '订单号 ' + orderId });
  const button = action => `[data-order-id="${orderId}"][data-order-action="${action}"]`;
  const status = async () => {
    const result = await api(page, '/voucher-order/' + orderId);
    if (!result.success && result.errorMsg === '订单不存在') return null;
    expect(result.success).toBe(true);
    expect(result.data.id).toBe(orderId);
    expect(result.data.voucherId).toBe(voucher);
    lastStatus = result.data.status;
    return lastStatus;
  };
  try {
    await test.step('新会话加载首页', async () => {
      await page.goto('/#/home');
      await expect(page.locator('#shopList .shop').first()).toBeVisible();
      expect((await api(page, '/shop/' + shop)).data?.name, '请核对页面和测试数据库是否指向同一环境').toBe(marker);
    });
    await test.step('界面发码、登录并核对测试用户', async () => {
      await page.goto('/#/orders');
      await page.locator('#goLogin').click();
      await page.locator('#loginPhone').fill(phone);
      await postFromUi(page, '#sendCodeBtn', '/user/code');
      const code = await fixture.code();
      if (!/^\d{6}$/.test(code || '')) throw Error('专用 Redis 未返回有效验证码，请核对端口');
      await page.locator('#loginCode').fill(code);
      await postFromUi(page, '#doLoginBtn', '/user/login');
      await expect(page.locator('#loginModal')).toBeHidden();
      await expect.poll(() => page.evaluate(() => Boolean(localStorage.getItem('xl_token')))).toBe(true);
      loggedIn = true;
      await expect(page.locator('#orderBalance')).toContainText('100.00');
      expect(String((await api(page, '/user/me')).data.id)).toBe(fixture.id);
    });
    await test.step('首页搜索测试店并进入详情', async () => {
      // 只变更 hash 会复用匿名首页的 lastId。用完整导航加载登录后的首页。
      await page.goto('/?visit=logged-in#/home');
      await expect(page.locator('#shopList .shop').first()).toBeVisible();
      await page.locator('#searchInput').fill(marker);
      await Promise.all([
        page.waitForResponse(r => new URL(r.url()).pathname === '/api/shop/of/name'),
        page.locator('#searchBtn').click(),
      ]);
      await page.locator(`#shopList a[href="#/shop/${shop}"]`).click();
      await expect(page.locator('#app .card .h2').first()).toHaveText(marker);
      await expect(page.locator('#voucherBox')).toContainText(marker);
    });
    await test.step('发布笔记，核对我的笔记接口', async () => {
      const title = marker + '-' + Date.now();
      await page.getByRole('link', { name: '写该店笔记' }).click();
      await page.locator('#newBlogTitle').fill(title);
      await page.locator('#newBlogContent').fill('自动化探店记录 ' + title);
      const id = await postFromUi(page, '#saveBlogBtn', '/blog');
      await expect(page).toHaveURL(new RegExp('#/shop/' + shop + '$'));
      const blogs = await api(page, '/blog/of/me');
      expect(blogs.data).toContainEqual(expect.objectContaining({ id, title, shopId: shop }));
    });
    await test.step('秒杀，等待本轮订单落库和待支付状态', async () => {
      orderId = await postFromUi(page, `#voucherBox button[data-seckill="${voucher}"]`, '/voucher-order/seckill/' + voucher);
      expect(orderId).toMatch(/^\d+$/);
      await expect.poll(status, { timeout: 20000 }).toBe(1);
      await page.goto('/#/orders');
      await expect(row()).toContainText('待支付');
      await expect(row()).toContainText(marker);
    });
    await test.step('支付并检查订单与余额', async () => {
      await postFromUi(page, button('pay'), '/voucher-order/' + orderId + '/pay');
      await expect(row()).toContainText('已支付');
      expect(await status()).toBe(2);
      expect((await api(page, '/user/balance')).data).toBe(9801);
    });
    await test.step('退款中 → 已退款，核对余额恢复', async () => {
      await postFromUi(page, button('refund'), '/voucher-order/' + orderId + '/refund');
      await expect(row()).toContainText('退款中');
      expect(await status()).toBe(5);
      await expect.poll(status, { intervals: [500, 1000, 2000], timeout: 30000 }).toBe(6);
      // 页面仅在第 12 秒自动刷新一次，晚于该时刻到账时重新加载详情。
      if (!(await row().innerText()).includes('已退款')) await page.reload();
      await expect(row()).toContainText('已退款');
      expect((await api(page, '/user/balance')).data).toBe(10000);
      await fixture.verifyRefund(orderId);
    }, { timeout: 30000 });
    expect(errors).toEqual([]);
  } finally {
    try {
      await testInfo.attach('diagnostics', {
        body: JSON.stringify({ orderId, lastStatus, errors, network }, null, 2), contentType: 'application/json',
      });
      if (loggedIn) expect((await api(page, '/user/logout', 'POST')).success).toBe(true);
    } finally {
      try {
        await test.step('清理本轮数据并核对库存与流水', async () => { await fixture.reset(); });
      } finally {
        await fixture.close();
      }
    }
  }
});
