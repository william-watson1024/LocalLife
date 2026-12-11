// 基线对照：/api/health 无鉴权、无 Redis、固定响应，用来量压测机与 Web 容器的上限。
import http from 'k6/http';
import { Counter, Trend } from 'k6/metrics';

const BASE = __ENV.BASE || 'http://127.0.0.1:8080';
const RPS = Number(__ENV.RPS || 4000);
const DURATION = Number(__ENV.DURATION || 45);
const WARMUP_MS = Number(__ENV.WARMUP_MS || 10000);
const PRE_VUS = Number(__ENV.PRE_VUS || Math.max(50, Math.ceil(RPS / 20)));
const MAX_VUS = Number(__ENV.MAX_VUS || Math.max(200, RPS));

export const options = {
  scenarios: {
    health: {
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
const measured = new Trend('measured_ms', true);

export function setup() {
  return { startedAt: Date.now() };
}

export default function (data) {
  const res = http.get(`${BASE}/api/health`);
  if (res.status === 200) ok.add(1);
  if (Date.now() - data.startedAt >= WARMUP_MS) measured.add(res.timings.duration);
}
