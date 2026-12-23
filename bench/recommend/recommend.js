// Point 2: 50 VUs read the recommendation feed for 1 minute as 200 logged-in users.
// Each VU waits 1 s between pages, about 15 pages per user: without the pause each user would
// page through the whole ranking within seconds and only measure an exhausted exposure set.
// recommend_under_500ms counts 200 responses faster than the injected 500 ms delay: in the
// no-degrade group every request should wait for the slow pool, so it should stay at 0.
import http from 'k6/http';
import { sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';

const seed = JSON.parse(open('../out/seed.json'));
const API = 'http://localhost:8080/api/v1';
const latency = new Trend('recommend_latency', true);
const requests = new Counter('recommend_requests');
const non200 = new Counter('recommend_non200');
const notFull = new Counter('recommend_not_full_page');
const under500 = new Counter('recommend_under_500ms');

export const options = {
  setupTimeout: '120s',
  scenarios: { recommend: { executor: 'constant-vus', vus: 50, duration: '1m' } },
  summaryTrendStats: ['avg', 'p(50)', 'p(90)', 'p(95)', 'p(99)', 'max'],
  thresholds: { recommend_non200: ['count==0'] },
};

export function setup() {
  const logins = seed.benchAccounts.map((a) => ['POST', `${API}/auth/login`,
    JSON.stringify({ email: a.email, password: seed.password }),
    { headers: { 'Content-Type': 'application/json' } }]);
  const tokens = [];
  for (let i = 0; i < logins.length; i += 20) {
    http.batch(logins.slice(i, i + 20)).forEach((r) => tokens.push(r.json('data.accessToken')));
  }
  return { tokens };
}

export default function (data) {
  const token = data.tokens[Math.floor(Math.random() * data.tokens.length)];
  const res = http.get(`${API}/feed/recommend?size=10`, { headers: { Authorization: `Bearer ${token}` } });
  requests.add(1);
  latency.add(res.timings.duration);
  if (res.status !== 200) {
    non200.add(1);
  } else {
    if (res.json('data.items').length !== 10) notFull.add(1);
    if (res.timings.duration < 500) under500.add(1);
  }
  sleep(1);
}
