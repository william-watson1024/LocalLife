import http from 'k6/http';
import exec from 'k6/execution';
import { Counter } from 'k6/metrics';
import { SharedArray } from 'k6/data';

const tokens = new SharedArray('tokens', () => {
  return open(__ENV.TOKENS).trim().split('\n').map((line) => JSON.parse(line));
});

const queued = new Counter('seckill_queued');
const success = new Counter('seckill_success');
const rejected = new Counter('seckill_rejected');
const rateLimited = new Counter('seckill_rate_limited');
const other = new Counter('seckill_other');
const serverError = new Counter('seckill_server_error');

export const options = {
  scenarios: {
    rate: {
      executor: 'constant-arrival-rate',
      rate: Number(__ENV.RPS),
      timeUnit: '1s',
      duration: `${__ENV.DURATION}s`,
      preAllocatedVUs: Number(__ENV.PRE_VUS || 200),
      maxVUs: Number(__ENV.MAX_VUS || 1200),
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.02'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export default function () {
  const idx = Number(__ENV.OFFSET) + exec.scenario.iterationInTest;
  const t = tokens[idx % tokens.length];
  const res = http.post(
    `${__ENV.BASE}/api/coupons/${__ENV.TID}/seckill`,
    JSON.stringify({ requestId: `perf-${__ENV.RUN}-${t.userId}-${idx}` }),
    {
      headers: {
        Authorization: `Bearer ${t.token}`,
        'Content-Type': 'application/json',
      },
      timeout: '30s',
      tags: { name: 'seckill' },
    },
  );
  if (res.status === 200) {
    const body = JSON.parse(res.body);
    if (body.code === 0) {
      if (body.data && body.data.status === 'QUEUED') queued.add(1);
      else success.add(1);
    } else if (body.code === 1000) {
      rejected.add(1);
    } else {
      other.add(1);
    }
  } else if (res.status === 429) {
    rateLimited.add(1);
  } else {
    serverError.add(1);
  }
}
