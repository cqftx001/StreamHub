#!/usr/bin/env python3
"""Server-side counters used as readings in every benchmark.

    python3 bench/common/counters.py redis zadd      # calls of one command, summed over the 3 primaries
    python3 bench/common/counters.py mysql Com_select  # a global status counter
    python3 bench/common/counters.py digest '%video_media_file%'  # executions of matching SELECTs

Com_select also counts the JDBC driver's "SELECT @@session.transaction_read_only" checks, so a
reading about one query uses performance_schema's per-statement digest counts instead.
"""
import sys

import pymysql
from redis.cluster import RedisCluster


def redis_calls(command):
    rc = RedisCluster(host="127.0.0.1", port=7001, decode_responses=True)
    total = 0
    for node in rc.get_primaries():
        stats = rc.info("commandstats", target_nodes=node)
        entry = stats.get(f"cmdstat_{command.lower()}")
        if entry:
            total += int(entry["calls"])
    return total


def mysql_status(name):
    conn = pymysql.connect(host="127.0.0.1", user="root", password="root")
    with conn.cursor() as cur:
        cur.execute("SHOW GLOBAL STATUS LIKE %s", (name,))
        value = int(cur.fetchone()[1])
    conn.close()
    return value


def digest_count(pattern):
    conn = pymysql.connect(host="127.0.0.1", user="root", password="root")
    with conn.cursor() as cur:
        cur.execute("SELECT COALESCE(SUM(COUNT_STAR), 0) FROM performance_schema.events_statements_summary_by_digest "
                    "WHERE SCHEMA_NAME = 'streamhub' AND DIGEST_TEXT LIKE 'SELECT%%' AND DIGEST_TEXT LIKE %s",
                    (pattern,))
        value = int(cur.fetchone()[0])
    conn.close()
    return value


if __name__ == "__main__":
    kind, name = sys.argv[1], sys.argv[2]
    print({"redis": redis_calls, "mysql": mysql_status, "digest": digest_count}[kind](name))
