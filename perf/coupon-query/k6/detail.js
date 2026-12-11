// 券详情查询压测：热缓存 / 冷缓存击穿 / 不存在券穿透。
// 响应统一 HTTP 200，业务码在 body.code：0=成功，404=不存在，503=可重试。
import http from 'k6/http';
import { Counter, Trend } from 'k6/metrics';

const BASE = __ENV.BASE || 'http://127.0.0.1:8080';
const TOKEN = __ENV.TOKEN;
const MODE = __ENV.MODE || 'hot';
const RPS = Number(__ENV.RPS || 1000);
const DURATION = Number(__ENV.DURATION || 45);
const WARMUP_MS = Number(__ENV.WARMUP_MS || 0);
const TID = __ENV.TID || '910001';
const MISS_ID = __ENV.MISS_ID || '909999';
const PRE_VUS = Number(__ENV.PRE_VUS || Math.max(50, Math.ceil(RPS / 20)));
const MAX_VUS = Number(__ENV.MAX_VUS || Math.max(200, RPS));

export const options = {
  scenarios: {
    query: {
      executor: 'constant-arrival-rate',
      rate: RPS,
      timeUnit: '1s',
      duration: `${DURATION}s`,
      preAllocatedVUs: PRE_VUS,
      maxVUs: MAX_VUS,
      gracefulStop: '5s',
    },
  },
};

const ok = new Counter('biz_ok');
const notFound = new Counter('biz_not_found');
const retry = new Counter('biz_retry');
const other = new Counter('biz_other');
const measured = new Trend('measured_ms', true);

let unexpectedLogged = 0;

export function setup() {
  return { startedAt: Date.now() };
}

export default function (data) {
  const id = MODE === 'miss' ? MISS_ID : TID;
  const res = http.get(`${BASE}/api/coupons/templates/${id}`, {
    headers: { Authorization: `Bearer ${TOKEN}` },
    tags: { mode: MODE },
  });

  let body = null;
  try {
    body = res.json();
  } catch (e) {
    body = null;
  }
  const code = body ? body.code : undefined;

  if (code === 0) {
    ok.add(1);
  } else if (code === 404) {
    notFound.add(1);
  } else if (code === 503 || code === 500) {
    retry.add(1);
  } else {
    other.add(1);
    if (unexpectedLogged < 5) {
      unexpectedLogged += 1;
      console.log(`unexpected status=${res.status} body=${String(res.body).slice(0, 160)}`);
    }
  }

  if (Date.now() - data.startedAt >= WARMUP_MS) {
    measured.add(res.timings.duration);
  }
}
