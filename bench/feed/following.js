// Point 1: 50 VUs read the following feed for 1 minute as 200 logged-in fans of the big V.
// Only the feed requests are counted (feed_*); http_reqs also includes the 200 logins in setup().
import http from 'k6/http';
import { Counter, Trend } from 'k6/metrics';

const seed = JSON.parse(open('../out/seed.json'));
const API = 'http://localhost:8080/api/v1';
const latency = new Trend('feed_latency', true);
const requests = new Counter('feed_requests');
const non200 = new Counter('feed_non200');
const notFull = new Counter('feed_not_full_page');

export const options = {
  setupTimeout: '120s',
  scenarios: { feed: { executor: 'constant-vus', vus: 50, duration: '1m' } },
  summaryTrendStats: ['avg', 'p(50)', 'p(90)', 'p(95)', 'p(99)', 'max'],
  thresholds: { feed_non200: ['count==0'] },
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
  const res = http.get(`${API}/feed/following?size=10`, { headers: { Authorization: `Bearer ${token}` } });
  requests.add(1);
  latency.add(res.timings.duration);
  if (res.status !== 200) {
    non200.add(1);
  } else if (res.json('data.items').length !== 10) {
    notFull.add(1);
  }
}
