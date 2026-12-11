// 券查询压测造数：200 张秒杀券 + 一个签好的测试 JWT。
// 脚本入库；生成物写 target/perf/coupon-query/，不进仓库。
import fs from 'node:fs';
import crypto from 'node:crypto';

const COUNT = Number(process.env.PERF_COUPONS || 200);
const ID_START = Number(process.env.PERF_ID_START || 910001);
const USER_ID = Number(process.env.PERF_USER_ID || 960000001);
const SECRET = process.env.JWT_SECRET
  || 'locallife-dev-secret-key-change-in-production-2026';
const OUT = process.env.PERF_OUT || 'target/perf/coupon-query';

fs.mkdirSync(OUT, { recursive: true });

// ---------- 券：sale_mode=2 秒杀券，上架、已开始、未结束 ----------
const rows = [];
for (let i = 0; i < COUNT; i++) {
  const id = ID_START + i;
  rows.push(`(${id}, 1, 'PERF-QUERY-${id}', 100.00, 20.00, 1000, 0, 1, 7, 1, 2,`
    + ` NOW() - INTERVAL 10 MINUTE, NOW() + INTERVAL 2 HOUR, NOW())`);
}
const coupons = [
  'SET NAMES utf8mb4;',
  'INSERT INTO locallife.coupon_template',
  '  (id, merchant_id, title, threshold_amount, discount_amount, total_count, issued_count,',
  '   per_user_limit, valid_days, status, sale_mode, start_at, end_at, created_at)',
  'VALUES',
  rows.join(',\n'),
  'ON DUPLICATE KEY UPDATE',
  "  title=VALUES(title), total_count=1000, issued_count=0, per_user_limit=1, valid_days=7,",
  '  status=1, sale_mode=2, start_at=NOW() - INTERVAL 10 MINUTE, end_at=NOW() + INTERVAL 2 HOUR;',
  '',
];
fs.writeFileSync(`${OUT}/coupons.sql`, coupons.join('\n'));

// ---------- 测试 JWT（压测只需要一个：验签无状态） ----------
const b64 = (buf) => Buffer.from(buf).toString('base64')
  .replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const now = Math.floor(Date.now() / 1000);
const header = b64(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
const payload = b64(JSON.stringify({
  sub: String(USER_ID), phone: '19600000001', type: 'user', iat: now, exp: now + 86400,
}));
const sig = b64(crypto.createHmac('sha256', SECRET).update(`${header}.${payload}`).digest());
fs.writeFileSync(`${OUT}/token.txt`, `${header}.${payload}.${sig}`);

// ---------- 清理 ----------
fs.writeFileSync(`${OUT}/cleanup.sql`, [
  'SET NAMES utf8mb4;',
  `DELETE FROM locallife.coupon_template WHERE id BETWEEN ${ID_START} AND ${ID_START + COUNT - 1};`,
  '',
].join('\n'));

console.log(`coupons=${COUNT} ids=${ID_START}..${ID_START + COUNT - 1} userId=${USER_ID}`);
