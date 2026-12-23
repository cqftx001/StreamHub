// Point 3: 50 VUs like or unlike one video for 3 minutes as 200 logged-in users.
// Each iteration sleeps 0.2 s so no user passes the 120 likes/minute limit.
import http from 'k6/http';
import { sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';

const seed = JSON.parse(open('../out/seed.json'));
const API = 'http://localhost:8080/api/v1';
const latency = new Trend('like_latency', true);
const requests = new Counter('like_requests');
const non200 = new Counter('like_non200');

export const options = {
  setupTimeout: '120s',
  scenarios: { likes: { executor: 'constant-vus', vus: 50, duration: '3m' } },
  summaryTrendStats: ['avg', 'p(50)', 'p(90)', 'p(95)', 'p(99)', 'max'],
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
  const method = Math.random() < 0.6 ? 'POST' : 'DELETE';
  const res = http.request(method, `${API}/videos/${seed.likeTarget}/like`, null,
    { headers: { Authorization: `Bearer ${token}` }, timeout: '120s' });
  requests.add(1);
  latency.add(res.timings.duration);
  if (res.status !== 200) non200.add(1);
  sleep(0.2);
}
