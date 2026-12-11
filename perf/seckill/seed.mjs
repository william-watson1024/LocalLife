// 秒杀压测造数：60k 测试用户 + 一张秒杀券 + 手签 JWT。
// 脚本入库；生成物写 target/perf/，不进仓库。
import fs from 'node:fs';
import crypto from 'node:crypto';

const BASE = Number(process.env.PERF_USER_BASE || 970000000);
const N = Number(process.env.PERF_USERS || 60000);
const TEMPLATE_ID = Number(process.env.PERF_TEMPLATE_ID || 990001);
const TOTAL = Number(process.env.PERF_TOTAL || 100);
const SECRET = process.env.JWT_SECRET
  || 'locallife-dev-secret-key-change-in-production-2026';
const OUT = process.env.PERF_OUT || 'target/perf';

fs.mkdirSync(OUT, { recursive: true });

// ---------- users ----------
const userSql = [];
userSql.push('SET NAMES utf8mb4;');
for (let b = 0; b < N; b += 1000) {
  const rows = [];
  for (let i = b; i < Math.min(N, b + 1000); i++) {
    const id = BASE + i;
    const phone = '1' + id;           // 10 位，唯一
    rows.push(`(${id},'${phone}','perf','x',0,0)`);
  }
  userSql.push(`INSERT IGNORE INTO locallife.user (id,phone,nickname,password_hash,status,is_admin) VALUES ${rows.join(',')};`);
}
fs.writeFileSync(`${OUT}/seed-users.sql`, userSql.join('\n'));

// ---------- JWT ----------
const b64 = (buf) => Buffer.from(buf).toString('base64')
  .replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const now = Math.floor(Date.now() / 1000);
const header = b64(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
const lines = [];
for (let i = 0; i < N; i++) {
  const id = BASE + i;
  const payload = b64(JSON.stringify({
    sub: String(id), phone: '1' + id, type: 'user', iat: now, exp: now + 86400,
  }));
  const sig = b64(crypto.createHmac('sha256', SECRET).update(`${header}.${payload}`).digest());
  lines.push(JSON.stringify({ userId: id, token: `${header}.${payload}.${sig}` }));
}
fs.writeFileSync(`${OUT}/tokens.jsonl`, lines.join('\n'));

// ---------- template ----------
fs.writeFileSync(`${OUT}/template.sql`, `
INSERT INTO locallife.coupon_template
  (id, merchant_id, title, threshold_amount, discount_amount, total_count, issued_count,
   per_user_limit, valid_days, status, sale_mode, start_at, end_at, created_at)
VALUES
  (${TEMPLATE_ID}, 1, 'PERF-SECKILL-${TEMPLATE_ID}', 100.00, 20.00, ${TOTAL}, 0, 1, 7, 1, 2,
   NOW() - INTERVAL 10 MINUTE, NOW() + INTERVAL 2 HOUR, NOW())
ON DUPLICATE KEY UPDATE
  title='PERF-SECKILL-${TEMPLATE_ID}', total_count=${TOTAL}, issued_count=0, per_user_limit=1,
  valid_days=7, status=1, sale_mode=2,
  start_at=NOW() - INTERVAL 10 MINUTE, end_at=NOW() + INTERVAL 2 HOUR;
`);

// ---------- cleanup ----------
const clean = ['SET NAMES utf8mb4;'];
for (const db of ['locallife_0', 'locallife_1']) {
  for (let i = 0; i < 32; i++) {
    clean.push(`DELETE FROM ${db}.user_coupon_${i} WHERE template_id=${TEMPLATE_ID};`);
    clean.push(`DELETE FROM ${db}.coupon_claim_${i} WHERE template_id=${TEMPLATE_ID};`);
  }
}
clean.push(`DELETE FROM locallife.user_notification WHERE user_id BETWEEN ${BASE} AND ${BASE + N - 1};`);
clean.push(`UPDATE locallife.coupon_template SET issued_count=0, total_count=${TOTAL} WHERE id=${TEMPLATE_ID};`);
fs.writeFileSync(`${OUT}/cleanup.sql`, clean.join('\n'));

console.log(`users=${N} base=${BASE} tokens=${lines.length} template=${TEMPLATE_ID} total=${TOTAL}`);
