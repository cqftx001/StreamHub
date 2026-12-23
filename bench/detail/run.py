#!/usr/bin/env python3
"""Point 4: how many detail queries reach MySQL when the video detail cache is attacked.

Run right after a reset (bench/detail/run.sh): Redis is empty, the api rebuilt the Bloom filter
from MySQL at startup and its local cache (Caffeine, 15 s after write) is empty.

Readings per test:
  detailQueries  executions of the detail SQL itself (VideoDetailMapper.details: the
                 IF(v.status ...) ... LEFT JOIN video_media_file statement), from performance_schema digests
  counterQueries executions of the like-counter query each detail response makes (CounterService)
  comSelect      raw Com_select difference, and comSelectMinusIdle after subtracting the idle rate
                 measured first. Com_select also counts the like-counter query (CounterService keeps a
                 1 s local cache, so a hot video costs about one per second), the JDBC driver's
                 read-only checks and scheduled jobs.
  latency        p50 / p95 / p99 / max in ms and status codes, measured by this script
Requests use Python threads with one keep-alive connection per thread (k6 is not needed for
counting queries). Prints JSON.
"""
import http.client
import json
import random
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from redis.cluster import RedisCluster

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "common"))
from counters import digest_count, mysql_status  # noqa: E402

DETAIL_SQL = "%IF ( `v` . `status` = ? AND `f` . `md5` IS NOT NULL%"
COUNTER_SQL = "%FROM `interaction_video_counter` WHERE `video_id` IN%"  # CounterService, every response
LOCAL_TTL = 15  # VideoCache local cache, expireAfterWrite 15 s
seed = json.loads((Path(__file__).resolve().parents[1] / "out" / "seed.json").read_text())
rnd = random.Random(7)
local = threading.local()


def request(method, path, body=None, token=None):
    conn = getattr(local, "conn", None)
    if conn is None:
        conn = local.conn = http.client.HTTPConnection("localhost", 8080, timeout=30)
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    start = time.perf_counter()
    try:
        conn.request(method, path, body=json.dumps(body) if body else None, headers=headers)
        resp = conn.getresponse()
        data = resp.read()
        status = resp.status
    except (OSError, http.client.HTTPException):
        local.conn = None
        return 0, None, (time.perf_counter() - start) * 1000
    return status, data, (time.perf_counter() - start) * 1000


TOKEN = json.loads(request("POST", "/api/v1/auth/login", {"email": seed["benchAccounts"][0]["email"],
                                                          "password": seed["password"]})[1])["data"]["accessToken"]


def get(video):
    status, _, ms = request("GET", f"/api/v1/videos/{video}", token=TOKEN)
    return status, ms


def stats(results):
    codes, times = {}, sorted(ms for _, ms in results)
    for status, _ in results:
        codes[str(status)] = codes.get(str(status), 0) + 1
    pct = lambda p: round(times[min(len(times) - 1, int(p / 100 * len(times)))], 1)
    return {"requests": len(results), "statusCodes": codes,
            "latencyMs": {"p50": pct(50), "p95": pct(95), "p99": pct(99), "max": round(times[-1], 1)}}


def many(ids, threads=20):
    with ThreadPoolExecutor(threads) as pool:
        return stats(list(pool.map(get, ids)))


def stampede(video, n=100):
    barrier, results, lock = threading.Barrier(n), [], threading.Lock()

    def one():
        barrier.wait()
        r = get(video)
        with lock:
            results.append(r)
    workers = [threading.Thread(target=one) for _ in range(n)]
    for w in workers:
        w.start()
    for w in workers:
        w.join()
    return {"video": video, **stats(results)}


idle_rate = None


def measure(name, action):
    before, detail_before, counter_before = (mysql_status("Com_select"), digest_count(DETAIL_SQL),
                                             digest_count(COUNTER_SQL))
    start = time.monotonic()
    detail = action() or {}
    time.sleep(1)  # let late async refreshes land
    seconds = time.monotonic() - start
    com = mysql_status("Com_select") - before
    row = {"test": name, "seconds": round(seconds, 1), "detailQueries": digest_count(DETAIL_SQL) - detail_before,
           "counterQueries": digest_count(COUNTER_SQL) - counter_before, "comSelect": com}
    if idle_rate is not None:
        row["comSelectMinusIdle"] = round(com - idle_rate * seconds)
    row.update(detail)
    return row


rc = RedisCluster(host="127.0.0.1", port=7001, decode_responses=True)
first, last = seed["videoIds"]
ranked = [int(v) for v in rc.zrevrange("rank:hot", 0, 999)]
top = set(ranked[:200])               # the recommendation snapshot may load the very top
cold = next(v for v in range(first, last + 1) if v not in top)
hot_a, hot_b = ranked[300], ranked[301]   # in the ranking, outside the snapshot

results = [measure("idle 30 s (background)", lambda: time.sleep(29))]
idle_rate = results[0]["comSelect"] / results[0]["seconds"]
results.append(measure("single cold read", lambda: {"video": cold, **stats([get(cold)])}))
results.append(measure("5000 random non-existent ids",
                       lambda: many([rnd.randint(50_000_000, 90_000_000) for _ in range(5000)])))


def both_levels_missing(video):
    get(video)                       # cached in Redis and in the local cache
    time.sleep(LOCAL_TTL + 2)        # local entry expires; nothing else reads this id
    deleted = rc.delete(f"video:{video}")
    assert deleted == 1 and not rc.exists(f"video:{video}"), "Redis entry was not deleted"
    return video


def redis_only_missing(video):
    get(video)
    deleted = rc.delete(f"video:{video}")   # local entry is still fresh
    assert deleted == 1 and not rc.exists(f"video:{video}"), "Redis entry was not deleted"
    return video


v = both_levels_missing(hot_a)
results.append(measure("100 concurrent reads, local and Redis entries both gone", lambda: stampede(v)))
v = redis_only_missing(hot_b)
results.append(measure("100 concurrent reads, only Redis entry deleted", lambda: stampede(v)))
results.append(measure("5000 random existing ids (2000 videos, cold start)",
                       lambda: many([rnd.randint(first, last) for _ in range(5000)])))
results.append(measure("5000 random existing ids again",
                       lambda: many([rnd.randint(first, last) for _ in range(5000)])))
print(json.dumps(results, indent=1))
