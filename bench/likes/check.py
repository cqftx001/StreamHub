#!/usr/bin/env python3
"""Point 3: like state of one video. Prints one JSON line.

  python3 check.py <videoId>          the three counts and pending compensation rows (cheap, every second)
  python3 check.py <videoId> --full   also compares the user sets and reads the Kafka consumer lag

redis   = sum over the 16 shard sets of (SCARD - 1); each loaded shard holds the placeholder member '0'
records = interaction_like_record rows with status 1
counter = interaction_video_counter.like_count
setsEqual = the Redis members (minus '0') are exactly the user ids of those records
lag     = total lag of consumer group streamhub-like-write-behind over the 6 partitions of interaction.like
          (kafka-consumer-groups.sh). A partition whose LAG is "-" counts as 0 only if its log-end
          offset is 0 (empty partition); any other "-", a missing partition, a non-zero exit code or
          unparsable output makes lag null (unknown), which never counts as agreement.
The Redis and SQL reads are not atomic, so one equal reading during writes proves nothing by itself.
"""
import json
import subprocess
import sys
from pathlib import Path

import pymysql
from redis.cluster import RedisCluster

ROOT = Path(__file__).resolve().parents[2]
PARTITIONS = 6  # interaction.like, docker-compose.yml KAFKA_NUM_PARTITIONS


def consumer_lag():
    try:
        proc = subprocess.run(["docker", "compose", "-f", str(ROOT / "docker-compose.yml"), "exec", "-T", "kafka",
                               "/opt/kafka/bin/kafka-consumer-groups.sh", "--bootstrap-server", "localhost:9092",
                               "--describe", "--group", "streamhub-like-write-behind"],
                              capture_output=True, text=True, timeout=30)
    except (OSError, subprocess.TimeoutExpired):
        return None
    if proc.returncode != 0:
        return None
    lines = [l.split() for l in proc.stdout.splitlines() if l.strip()]
    header = next((l for l in lines if "LAG" in l and "LOG-END-OFFSET" in l), None)
    if header is None:
        return None
    col = {name: header.index(name) for name in ("TOPIC", "PARTITION", "LOG-END-OFFSET", "LAG")}
    total, seen = 0, set()
    for row in lines:
        if row is header or len(row) <= max(col.values()) or row[col["TOPIC"]] != "interaction.like":
            continue
        seen.add(row[col["PARTITION"]])
        lag, end = row[col["LAG"]], row[col["LOG-END-OFFSET"]]
        if lag.isdigit():
            total += int(lag)
        elif lag == "-" and end == "0":
            continue  # empty partition: nothing to consume
        else:
            return None
    return total if len(seen) == PARTITIONS else None
video = int(sys.argv[1])
full = "--full" in sys.argv
rc = RedisCluster(host="127.0.0.1", port=7001, decode_responses=True)
keys = [f"like:{{{video}:{shard}}}" for shard in range(16)]
pipe = rc.pipeline()
for key in keys:
    pipe.scard(key)
redis_count = sum(n - 1 for n in pipe.execute() if n > 0)
conn = pymysql.connect(host="127.0.0.1", user="streamhub", password="streamhub", database="streamhub")
with conn.cursor() as cur:
    cur.execute("SELECT COUNT(*) FROM interaction_like_record WHERE video_id=%s AND status=1", (video,))
    records = cur.fetchone()[0]
    cur.execute("SELECT like_count FROM interaction_video_counter WHERE video_id=%s", (video,))
    row = cur.fetchone()
    cur.execute("SELECT COUNT(*) FROM interaction_like_compensation")
    pending = cur.fetchone()[0]
    result = {"redis": redis_count, "records": records, "counter": row[0] if row else 0,
              "compensationRows": pending}
    if full:
        cur.execute("SELECT user_id FROM interaction_like_record WHERE video_id=%s AND status=1", (video,))
        sql_users = {str(r[0]) for r in cur.fetchall()}
        pipe = rc.pipeline()
        for key in keys:
            pipe.smembers(key)
        redis_users = set().union(*pipe.execute()) - {"0"}
        result["setsEqual"] = redis_users == sql_users
        result["setDifference"] = len(redis_users ^ sql_users)
        result["lag"] = consumer_lag()
conn.close()
print(json.dumps(result))
