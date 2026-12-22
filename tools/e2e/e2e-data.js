const mysql = require('mysql2/promise');
const Redis = require('ioredis');
const assert = require('node:assert/strict');

const env = process.env;
const phone = env.E2E_PHONE || '13900000001';
const shop = 931071;
const voucher = 931072;
const marker = 'XL-E2E-931072';
const stock = 'seckill:stock:' + voucher;
const buyers = 'seckill:order:' + voucher;

// 专用数据。MySQL 会话锁跨越整次测试，避免两个进程同时重置同一张券。
async function openFixture() {
  if (!/^1([38]\d|4[579]|5[0-35-9]|66|7[0135678]|9[89])\d{8}$/.test(phone))
    throw Error('E2E_PHONE 不符合项目手机号规则');
  const db = await mysql.createConnection({
    host: env.E2E_MYSQL_HOST || '127.0.0.1', port: Number(env.E2E_MYSQL_PORT || 3306),
    user: env.E2E_MYSQL_USER || 'root', password: env.E2E_MYSQL_PASSWORD || '',
    database: env.E2E_MYSQL_DATABASE || 'xiangli', supportBigNumbers: true, bigNumberStrings: true,
    connectTimeout: 5000,
  });
  const redis = new Redis({
    host: env.E2E_REDIS_HOST || '127.0.0.1', port: Number(env.E2E_REDIS_PORT || 6379),
    password: env.E2E_REDIS_PASSWORD || undefined, lazyConnect: true, retryStrategy: () => null,
    connectTimeout: 5000, maxRetriesPerRequest: 1,
  });
  const sql = async (query, params = []) => (await db.execute(query, params))[0];
  async function close() {
    redis.disconnect();
    await db.end();
  }
  async function seed() {
    const [user] = await sql('SELECT id,nick_name FROM tb_user WHERE phone=? FOR UPDATE', [phone]);
    if (user && user.nick_name !== marker) throw Error('E2E_PHONE 已被非测试用户占用');
    if (!user) await sql('INSERT INTO tb_user(phone,nick_name,balance) VALUES(?,?,10000)', [phone, marker]);
    const [store] = await sql('SELECT name FROM tb_shop WHERE id=? FOR UPDATE', [shop]);
    if (store && store.name !== marker) throw Error('测试店铺 ID 冲突');
    if (!store) {
      let [category] = await sql('SELECT id FROM tb_shop_type ORDER BY sort,id LIMIT 1');
      if (!category) category = { id: (await sql('INSERT INTO tb_shop_type(name,sort) VALUES(?,1)', [marker])).insertId };
      // 测试店铺不依赖本地图片。
      await sql(`INSERT INTO tb_shop(id,name,type_id,address,images,sold,comments,score)
                 VALUES(?,?,?,?,?,0,0,45)`, [shop, marker, category.id, marker, '']);
    }
    const [coupon] = await sql('SELECT title,shop_id FROM tb_voucher WHERE id=? FOR UPDATE', [voucher]);
    if (coupon && (coupon.title !== marker || Number(coupon.shop_id) !== shop)) throw Error('测试券 ID 冲突');
    if (!coupon) {
      if ((await sql('SELECT voucher_id FROM tb_seckill_voucher WHERE voucher_id=?', [voucher])).length ||
          await redis.exists(stock, buyers)) throw Error('券 ID 存在未归属的秒杀数据');
      await sql('INSERT INTO tb_voucher(id,shop_id,title,pay_value,actual_value,type,status) VALUES(?,?,?,199,500,1,1)',
        [voucher, shop, marker]);
    }
  }

  async function reset() {
    await db.beginTransaction();
    try {
      await seed();
      const [{ id }] = await sql('SELECT id FROM tb_user WHERE phone=? AND nick_name=?', [phone, marker]);
      const orders = await sql('SELECT id,user_id FROM tb_voucher_order WHERE voucher_id=? FOR UPDATE', [voucher]);
      if (orders.some(o => o.user_id !== id) || (await redis.smembers(buyers)).some(u => u !== id))
        throw Error('测试券存在其他用户的订单，停止重置');
      const [before] = await sql(`SELECT balance,
          (SELECT COUNT(*) FROM tb_blog WHERE user_id=? AND shop_id=? AND title LIKE ?) blogs,
          (SELECT COUNT(*) FROM tb_pay_record WHERE user_id=? AND order_id IN
            (SELECT id FROM tb_voucher_order WHERE voucher_id=?)) payments
          FROM tb_user WHERE id=?`, [id, shop, marker + '-%', id, voucher, id]);
      console.log('清理前', { orders: orders.length, ...before });
      for (const order of orders) {
        const keys = ['cancel:order:' + order.id, 'refund:order:' + order.id];
        await sql('DELETE FROM tb_async_task WHERE biz_key IN (?,?) AND status<>3', keys);
        assert.equal((await sql('SELECT id FROM tb_async_task WHERE biz_key IN (?,?)', keys)).length, 0,
          '异步任务仍在运行，请稍后重试');
        await sql('DELETE FROM tb_pay_record WHERE user_id=? AND order_id=?', [id, order.id]);
        assert.equal((await sql('SELECT id FROM tb_pay_record WHERE order_id=?', [order.id])).length, 0);
      }
      await sql('DELETE FROM tb_voucher_order WHERE user_id=? AND voucher_id=?', [id, voucher]);
      const blogs = await sql('SELECT id FROM tb_blog WHERE user_id=? AND shop_id=? AND title LIKE ?',
        [id, shop, marker + '-%']);
      for (const blog of blogs) {
        await sql('DELETE FROM tb_blog_comments WHERE user_id=? AND blog_id=?', [id, blog.id]);
        assert.equal((await sql('SELECT id FROM tb_blog_comments WHERE blog_id=? LIMIT 1', [blog.id])).length, 0,
          '其他用户评论仍在，停止清理');
        await sql('DELETE FROM tb_blog WHERE user_id=? AND id=?', [id, blog.id]);
      }
      await sql('UPDATE tb_user SET balance=10000 WHERE id=? AND nick_name=?', [id, marker]);
      await sql('UPDATE tb_voucher SET type=1,status=1,pay_value=199,actual_value=500 WHERE id=? AND title=?', [voucher, marker]);
      await sql(`INSERT INTO tb_seckill_voucher(voucher_id,stock,begin_time,end_time)
        VALUES(?,1,NOW()-INTERVAL 1 DAY,NOW()+INTERVAL 1 DAY)
        ON DUPLICATE KEY UPDATE stock=1,begin_time=NOW()-INTERVAL 1 DAY,end_time=NOW()+INTERVAL 1 DAY`, [voucher]);
      const [after] = await sql(`SELECT balance,
        (SELECT stock FROM tb_seckill_voucher WHERE voucher_id=?) stock,
        (SELECT COUNT(*) FROM tb_voucher_order WHERE user_id=? AND voucher_id=?) orders,
        (SELECT COUNT(*) FROM tb_blog WHERE user_id=? AND shop_id=? AND title LIKE ?) blogs
        FROM tb_user WHERE id=?`, [voucher, id, voucher, id, shop, marker + '-%', id]);
      assert.deepEqual(Object.values(after).map(Number), [10000, 1, 0, 0]);
      await db.commit();
      await redis.srem(buyers, id);
      await redis.set(stock, '1');
      await redis.del('login:code:' + phone, 'cache:shop:' + shop);
      assert.equal(await redis.get(stock), '1');
      assert.equal(await redis.sismember(buyers, id), 0);
      console.log('清理后', after);
      return id;
    } catch (error) {
      await db.rollback();
      throw error;
    }
  }

  try {
    const [lock] = await sql('SELECT GET_LOCK(?,0) AS acquired', [marker]);
    assert.equal(Number(lock.acquired), 1, '已有 E2E 运行');
    await redis.connect();
    const id = await reset();
    async function verifyRefund(orderId) {
      const entries = await sql('SELECT direction,amount FROM tb_pay_record WHERE user_id=? AND order_id=? ORDER BY direction',
        [id, orderId]);
      assert.deepEqual(entries.map(r => [r.direction, Number(r.amount)]), [[1, 199], [2, 199]]);
      const [coupon] = await sql('SELECT stock FROM tb_seckill_voucher WHERE voucher_id=?', [voucher]);
      assert.equal(coupon.stock, 1);
      assert.equal(await redis.get(stock), '1');
      assert.equal(await redis.sismember(buyers, id), 0);
    }
    return { id, phone, shop, voucher, marker, reset, close, verifyRefund,
      code: () => redis.get('login:code:' + phone) };
  } catch (error) {
    await close();
    throw error;
  }
}

module.exports = { openFixture };
if (require.main === module) {
  openFixture().then(f => f.close()).catch(error => {
    console.error(error.code || error.message);
    process.exitCode = 1;
  });
}
