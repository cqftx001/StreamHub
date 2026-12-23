#!/usr/bin/env python3
"""Seed the local Compose stack with a repeatable StreamHub data set for the benchmarks.

Normally called by `bench/common/services.sh reset <mode>`, which stops the JARs first (the api
builds the video Bloom filter at startup, the worker caches fan-out modes) and creates the tables
on an empty volume.

    python3 bench/data/seed.py --mode hybrid --reset-local-stack
    python3 bench/data/seed.py --check-schema      # exit 1 if Flyway has not created the tables

DESTRUCTIVE: it TRUNCATEs every table of the streamhub database except flyway_schema_history and
runs FLUSHALL on every Redis primary. It refuses without --reset-local-stack and refuses any MySQL
or Redis node that is not on this machine. Same seed and mode -> same data.
"""
import argparse
import datetime as dt
import json
import random
import uuid
from pathlib import Path

import bcrypt
import pymysql
from redis.cluster import RedisCluster

PASSWORD = "Bench-pass-123"
USERS = 10_000
BIG_V = 1
BIG_V_FANS = 5_000
AUTHORS = range(2, 202)            # 200 normal authors
VIDEOS = 2_000
BIG_V_VIDEOS = 20
FIRST_VIDEO_ID = 1_000_001
LIKE_TARGET = 999_999              # an extra published video with no likes, for point 3
INBOX_SIZE = 1_000                 # streamhub.feed.inbox-size default
OUTBOX_SIZE = 1_000
HYBRID_PULL_FROM = 2_000           # hybrid = authors with >= 2000 fans pull, i.e. threshold 2000
SAMPLE_MD5 = "0123456789abcdef0123456789abcdef"
SAMPLE_SIZE = 1_048_576
OUT = Path(__file__).resolve().parents[1] / "out"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--mode", choices=["push", "pull", "hybrid"], default="hybrid")
    parser.add_argument("--seed", type=int, default=20261221)
    parser.add_argument("--mysql-host", default="127.0.0.1")
    parser.add_argument("--redis-port", type=int, default=7001)
    parser.add_argument("--check-schema", action="store_true")
    parser.add_argument("--reset-local-stack", action="store_true",
                        help="confirm that the local Compose MySQL and Redis may be wiped")
    args = parser.parse_args()
    if args.check_schema:
        raise SystemExit(0 if schema_ready(args) else 1)
    if not args.reset_local_stack:
        raise SystemExit("refusing to wipe data without --reset-local-stack")
    if args.mysql_host not in ("127.0.0.1", "localhost"):
        raise SystemExit(f"refusing to wipe non-local MySQL {args.mysql_host}")
    if not schema_ready(args):
        raise SystemExit("tables missing: start the api once so Flyway creates them "
                         "(bench/common/services.sh reset does this)")
    hosts = {node.host for node in RedisCluster(host="127.0.0.1", port=args.redis_port).get_nodes()}
    if not hosts <= {"127.0.0.1", "localhost"}:
        raise SystemExit(f"refusing to FLUSHALL a Redis Cluster with non-local nodes {sorted(hosts)}")
    rnd = random.Random(args.seed)
    now = dt.datetime.now(dt.timezone.utc).replace(tzinfo=None, microsecond=0)

    # ---- follow graph: one big V, 200 authors with power-law fans, fans among users 202..10000
    fans_pool = list(range(202, USERS + 1))
    follows = {}  # author -> sorted fan list
    follows[BIG_V] = sorted(rnd.sample(fans_pool, BIG_V_FANS))
    for rank, author in enumerate(AUTHORS, start=1):
        follows[author] = sorted(rnd.sample(fans_pool, max(5, int(1500 / rank ** 0.8))))

    def mode_of(author):
        if args.mode == "push":
            return "PUSH"
        if args.mode == "pull":
            return "PULL"
        return "PULL" if len(follows[author]) >= HYBRID_PULL_FROM else "PUSH"

    # ---- videos: 20 for the big V, the rest spread over the normal authors, last 72 hours
    videos = []  # (id, author, published_at)
    authors_cycle = [BIG_V] * BIG_V_VIDEOS
    authors_cycle += [rnd.choice(list(AUTHORS)) for _ in range(VIDEOS - BIG_V_VIDEOS)]
    for i, author in enumerate(authors_cycle):
        published = now - dt.timedelta(seconds=rnd.randint(600, 72 * 3600))
        videos.append((FIRST_VIDEO_ID + i, author, published))
    videos.append((LIKE_TARGET, 2, now - dt.timedelta(hours=1)))
    by_author = {}
    for vid, author, published in videos:
        by_author.setdefault(author, []).append((vid, published))

    seed_mysql(args, rnd, now, follows, mode_of, videos)
    seed_redis(args, rnd, follows, mode_of, videos, by_author, now)

    accounts = pick_accounts(rnd, follows)
    OUT.mkdir(exist_ok=True)
    (OUT / "seed.json").write_text(json.dumps({
        "mode": args.mode, "seed": args.seed, "password": PASSWORD,
        "bigV": BIG_V, "bigVEmail": email(BIG_V), "bigVFans": len(follows[BIG_V]),
        "sampleMd5": SAMPLE_MD5, "sampleSize": SAMPLE_SIZE, "likeTarget": LIKE_TARGET,
        "videoIds": [FIRST_VIDEO_ID, FIRST_VIDEO_ID + VIDEOS - 1],
        "benchAccounts": accounts,
    }, indent=1))
    edges = sum(len(f) for f in follows.values())
    pull_authors = sum(1 for a in follows if mode_of(a) == "PULL")
    print(f"mode={args.mode} users={USERS} follows={edges} videos={len(videos)} pull_authors={pull_authors}")


NEEDED_TABLES = {"auth_account", "user_profile", "user_stat", "user_follow", "video_info",
                 "video_media_file", "interaction_video_counter", "interaction_like_record"}


def schema_ready(args):
    conn = pymysql.connect(host=args.mysql_host, port=3306, user="streamhub", password="streamhub",
                           database="streamhub")
    with conn.cursor() as cur:
        cur.execute("SELECT table_name FROM information_schema.tables WHERE table_schema='streamhub'")
        tables = {row[0] for row in cur.fetchall()}
    conn.close()
    return NEEDED_TABLES <= tables


def email(user):
    return f"bench{user}@streamhub.test"


def pick_accounts(rnd, follows):
    """200 big-V fans who also follow at least 3 normal authors (they read the following feed)."""
    following = {}
    for author, fans in follows.items():
        for fan in fans:
            following.setdefault(fan, set()).add(author)
    big_v_fans = [f for f in follows[BIG_V] if len(following[f]) >= 4]
    chosen = sorted(rnd.sample(big_v_fans, 200))
    return [{"id": f, "email": email(f)} for f in chosen]


def seed_mysql(args, rnd, now, follows, mode_of, videos):
    conn = pymysql.connect(host=args.mysql_host, port=3306, user="streamhub", password="streamhub",
                           database="streamhub", autocommit=False)
    cur = conn.cursor()
    cur.execute("SET FOREIGN_KEY_CHECKS=0")
    cur.execute("SELECT table_name FROM information_schema.tables WHERE table_schema='streamhub' "
                "AND table_type='BASE TABLE' AND table_name <> 'flyway_schema_history'")
    for (table,) in cur.fetchall():
        cur.execute(f"TRUNCATE TABLE `{table}`")

    pw_hash = bcrypt.hashpw(PASSWORD.encode(), bcrypt.gensalt(10)).decode()
    users = range(1, USERS + 1)
    batch(cur, "INSERT INTO auth_account (id,email,password_hash,status,created_at,updated_at) "
               "VALUES (%s,%s,%s,'ACTIVE',%s,%s)", [(u, email(u), pw_hash, now, now) for u in users])
    batch(cur, "INSERT INTO user_profile (user_id,nickname,bio) VALUES (%s,%s,'')",
          [(u, f"bench{u}") for u in users])

    follower_count = {a: len(f) for a, f in follows.items()}
    following_count = {}
    rows = []
    for author, fans in follows.items():
        for fan in fans:
            following_count[fan] = following_count.get(fan, 0) + 1
            rows.append((fan, author, now - dt.timedelta(days=rnd.randint(1, 30))))
    batch(cur, "INSERT INTO user_follow (follower_id,followee_id,created_at) VALUES (%s,%s,%s)", rows)
    batch(cur, "INSERT INTO user_stat (user_id,follower_count,following_count,fanout_mode) "
               "VALUES (%s,%s,%s,%s)",
          [(u, follower_count.get(u, 0), following_count.get(u, 0),
            mode_of(u) if u in follows else "PUSH") for u in users])

    cur.execute("INSERT INTO video_media_file (md5,size_bytes,object_key,playback_key,cover_key,"
                "duration_seconds) VALUES (%s,%s,'bench/sample.mp4','bench/sample/playback.mp4',"
                "'bench/sample/cover.jpg',15)", (SAMPLE_MD5, SAMPLE_SIZE))
    batch(cur, "INSERT INTO video_info (id,author_id,title,md5,size_bytes,object_key,status,published_at,"
               "created_at,event_id) VALUES (%s,%s,%s,%s,%s,'bench/sample.mp4','PUBLISHED',%s,%s,%s)",
          [(vid, author, f"bench video {vid}", SAMPLE_MD5, SAMPLE_SIZE, pub, pub, str(uuid.UUID(int=vid)))
           for vid, author, pub in videos])
    # Heat comes from favorites and plays, not likes: the like reconciler owns like_count.
    batch(cur, "INSERT INTO interaction_video_counter (video_id,favorite_count,play_count,like_updated_at) "
               "VALUES (%s,%s,%s,%s)",
          [(vid, int(rnd.paretovariate(1.2) * 3), int(rnd.paretovariate(1.2) * 50),
            now - dt.timedelta(days=60)) for vid, _, _ in videos if vid != LIKE_TARGET])
    cur.execute("SET FOREIGN_KEY_CHECKS=1")
    conn.commit()
    conn.close()


def batch(cur, sql, rows, size=2000):
    for i in range(0, len(rows), size):
        cur.executemany(sql, rows[i:i + size])


def seed_redis(args, rnd, follows, mode_of, videos, by_author, now):
    rc = RedisCluster(host="127.0.0.1", port=args.redis_port, decode_responses=True)
    for node in rc.get_primaries():
        rc.flushall(target_nodes=node)
    ms = lambda t: int(t.replace(tzinfo=dt.timezone.utc).timestamp() * 1000)
    pipe = rc.pipeline()
    n = 0

    def flush(force=False):
        nonlocal pipe, n
        if n >= 2000 or (force and n):
            pipe.execute()
            pipe = rc.pipeline()
            n = 0

    for author, items in by_author.items():
        newest = sorted(items, key=lambda x: x[1], reverse=True)[:OUTBOX_SIZE]
        pipe.zadd(f"outbox:{author}", {str(v): ms(p) for v, p in newest}); n += 1
    flush(True)
    # Each fan: inbox holds PUSH authors' videos (newest 1000), pull_follow lists PULL authors.
    inbox, pulls = {}, {}
    for author, fans in follows.items():
        mode = mode_of(author)
        for fan in fans:
            if mode == "PUSH":
                inbox.setdefault(fan, []).extend(by_author.get(author, []))
            else:
                pulls.setdefault(fan, []).append(author)
    for fan, items in inbox.items():
        newest = sorted(items, key=lambda x: x[1], reverse=True)[:INBOX_SIZE]
        if newest:
            pipe.zadd(f"inbox:{fan}", {str(v): ms(p) for v, p in newest}); n += 1
            flush()
    for fan, authors in pulls.items():
        pipe.sadd(f"pull_follow:{fan}", *[str(a) for a in authors]); n += 1
        flush()
    flush(True)
    # Recommendation pools: new pool = last 48 hours, hot ranking = top 1000 by the seeded heat.
    cutoff = now - dt.timedelta(hours=48)
    rc.zadd("pool:new", {str(v): ms(p) for v, _, p in videos if p >= cutoff and v != LIKE_TARGET})
    hot = sorted(((v, rnd.random() * 100) for v, _, _ in videos if v != LIKE_TARGET),
                 key=lambda x: x[1], reverse=True)[:1000]
    rc.zadd("rank:hot", {str(v): s for v, s in hot})


if __name__ == "__main__":
    main()
