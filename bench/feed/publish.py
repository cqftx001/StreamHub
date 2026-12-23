#!/usr/bin/env python3
"""Point 1: the big V publishes one video by instant upload; count Redis ZADDs and time the fan-out.

Clock starts when POST /upload/init returns (bench/README.md). Each time is read after the check
that confirmed it, polling about every 100 ms:
  publishedSeconds      GET /status first returned PUBLISHED
  outboxVisibleSeconds  the video is in the big V's outbox (what pull readers merge)
  fanoutDoneSeconds     PUSH only: the video is in all 5000 fans' inboxes; null in PULL mode
Prints one JSON line; exits 1 if any step times out or an inbox is still missing after 120 s.
"""
import json
import sys
import time
import urllib.request
from pathlib import Path

import pymysql
from redis.cluster import RedisCluster

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "common"))
from counters import redis_calls  # noqa: E402

API = "http://localhost:8080/api/v1"
seed = json.loads((Path(__file__).resolve().parents[1] / "out" / "seed.json").read_text())


def call(method, path, body=None, token=None):
    req = urllib.request.Request(API + path, method=method,
                                 data=json.dumps(body).encode() if body is not None else None)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(req) as resp:
        return json.load(resp)["data"]


token = call("POST", "/auth/login", {"email": seed["bigVEmail"], "password": seed["password"]})["accessToken"]
conn = pymysql.connect(host="127.0.0.1", user="streamhub", password="streamhub", database="streamhub",
                       autocommit=True)
with conn.cursor() as cur:
    cur.execute("SELECT fanout_mode FROM user_stat WHERE user_id=%s", (seed["bigV"],))
    mode = cur.fetchone()[0]
    cur.execute("SELECT follower_id FROM user_follow WHERE followee_id=%s", (seed["bigV"],))
    fans = [row[0] for row in cur.fetchall()]
rc = RedisCluster(host="127.0.0.1", port=7001, decode_responses=True)

time.sleep(3)  # let background jobs settle before the first reading
zadd_before = redis_calls("zadd")
plan = call("POST", "/videos/upload/init",
            {"md5": seed["sampleMd5"], "size": seed["sampleSize"], "title": "bench publish"}, token)
start = time.monotonic()
video = plan["videoId"]
published = outbox = fanned_out = None
pending = list(fans) if mode == "PUSH" else []
while time.monotonic() - start < 120:
    if published is None and call("GET", f"/videos/{video}/status", token=token)["status"] == "PUBLISHED":
        published = time.monotonic() - start
    if published is not None and outbox is None and rc.zscore(f"outbox:{seed['bigV']}", video) is not None:
        outbox = time.monotonic() - start
    if outbox is not None and pending:
        pipe = rc.pipeline()
        for fan in pending:
            pipe.zscore(f"inbox:{fan}", video)
        pending = [fan for fan, score in zip(pending, pipe.execute()) if score is None]
        if not pending:
            fanned_out = time.monotonic() - start
    if outbox is not None and not pending:
        break
    time.sleep(0.1)
time.sleep(5)  # count late writes too (inbox trims, heat updates)
zadd_after = redis_calls("zadd")
ok = published is not None and outbox is not None and not pending
r = lambda x: round(x, 2) if x is not None else None
print(json.dumps({"ok": ok, "seedMode": seed["mode"], "bigVMode": mode, "fans": len(fans), "videoId": video,
                  "publishedSeconds": r(published), "outboxVisibleSeconds": r(outbox),
                  "fanoutDoneSeconds": r(fanned_out), "inboxesMissing": len(pending),
                  "zaddCalls": zadd_after - zadd_before}))
sys.exit(0 if ok else 1)
