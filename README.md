# StreamHub

A high-concurrency short-video feed backend, modeled on apps like TikTok/Douyin. It covers the following feed, the recommendation feed, like counting, video detail caching, and video upload with transcoding.

Each core feature was load-tested against a baseline with k6, and the fault-tolerance paths were tested with fault injection (killing consumers, stopping Kafka, injecting latency).

**Tech stack:** Java 21, Spring Boot 4, MyBatis-Plus, MySQL 8, Redis 7 Cluster (3 primaries + 3 replicas), Redisson, Caffeine, Kafka, S3-compatible object storage, FFmpeg, Micrometer + Prometheus + Grafana, k6, Docker Compose. A small React + TypeScript front end is included for demos.

## Architecture

```mermaid
flowchart LR
    C[Client / React demo] -->|HTTP + JWT| API[streamhub-api<br/>auth / user / video / feed / interaction]
    C -->|presigned URL upload| S3[(Object storage)]
    API --> R[(Redis Cluster)]
    API --> DB[(MySQL)]
    API -->|after commit| K{{Kafka}}
    K -->|video.uploaded| T[streamhub-transcoder<br/>FFmpeg only, CPU and memory limits]
    K -->|video.published / interaction.like / ...| W[streamhub-worker<br/>fan-out / like persistence / hot ranking]
    T --> S3
    T --> DB
    T -->|video.published| K
    W --> R
    W --> DB
```

A modular monolith (one Maven module per domain) plus two separately deployed async services. Business modules never call each other directly: they share events, Redis key builders and read-only query interfaces in `streamhub-common`.

| Module | Responsibility |
|---|---|
| `streamhub-common` | Unified response and error model, request ID tracing, event definitions, Kafka publisher, Redis key registry, cross-module query interfaces |
| `streamhub-auth` | Register / login, access + refresh token rotation, session revocation, login rate limiting |
| `streamhub-user` | Profiles, follow relations, follower stats and fan-out mode |
| `streamhub-video` | Upload (presigned multipart, MD5 instant upload), video details with two-level cache, author video list |
| `streamhub-feed` | Following feed, recommendation feed, hot ranking |
| `streamhub-interaction` | Likes, comments, favorites |
| `streamhub-api` | HTTP entry point (port 8080) |
| `streamhub-worker` | Kafka consumers: feed fan-out, creator upgrade, like persistence, hot ranking, retries and reconciliation (port 8081) |
| `streamhub-transcoder` | Isolated FFmpeg transcoding service (port 8082) |
| `streamhub-web` | React demo front end, see [streamhub-web/README.md](streamhub-web/README.md) |

## Core features

### 1. Following feed: hybrid push / pull

- Regular creators push new videos into followers' inboxes (Redis ZSET). Creators whose follower count passes a threshold switch to pull mode, and readers merge those creators' outboxes at read time.
- The switch is one way only. The pull list is written before the mode changes, so no post is lost during the switch.
- Reads merge the inbox and several outboxes with a composite cursor (`publish time : video id`) for stable paging.
- **Measured:** one post from a 5,000-follower creator took 5,001 feed writes to Redis in pure push mode (1 outbox + 5,000 inboxes) and 1 in hybrid mode (outbox only).

### 2. Recommendation feed: parallel recall with degradation

- Hot, following and new-video pools are recalled in parallel on separate thread pools, with a 6:3:1 quota.
- A pool that misses its 50 ms timeout gives its slots to the hot pool. If the hot pool also fails, a local hot-ranking snapshot is used.
- A daily Bloom filter per user removes videos already shown.
- **Measured:** with 500 ms of latency injected into the following pool, p50 rose from 15.4 ms to 43.2 ms and 99.8% of pages were still full. Without degradation, p50 was 521 ms.

### 3. Likes: sharded Redis sets with eventual consistency

- Like relations live in Redis sets sharded by user ID (16 shards per video). A Lua script updates the relation and the counter atomically; hash tags keep each shard's keys in one slot.
- Kafka persists likes to MySQL asynchronously. The count changes only when the like state really flips, so duplicate messages are harmless.
- Failed sends go to a retry table, and a scheduled job reconciles Redis with MySQL.
- **Measured:** after a `kill -9` of the consumer and a 30 s Kafka outage during the test, Redis, the like table and the counter table matched within 16 s after the test ended.

### 4. Video details: two-level cache

- Caffeine (local) + Redis.
- Penetration: Bloom filter plus cached null values. Breakdown: per-key mutex rebuild and logical expiry for hot keys. Avalanche: randomized TTLs.
- Updates write the database first, then delete the cache, with a delayed second delete. Redis Pub/Sub tells every instance to drop its local copy.
- **Measured:** 5,000 requests for missing IDs ran the detail query 0 times. With both cache levels empty, 100 concurrent requests ran it once.

### 5. Upload and transcoding isolation

- Clients upload straight to object storage with presigned URLs (multipart). Identical files are detected by MD5 and reuse the existing media ("instant upload").
- FFmpeg runs in its own service with its own consumer group. A semaphore limits concurrent jobs, each FFmpeg process has a timeout, and the container has CPU and memory limits. Consumption pauses while a job runs so long jobs don't trigger a rebalance.
- A video state machine, a periodic rescan of stuck jobs and a dead-letter topic make failures traceable and retryable.

## Benchmarks

All numbers come from one 4-vCPU cloud machine, with k6 and all services sharing the same cores. They are only meant for before/after comparison within the same experiment, not as absolute capacity figures.

Data set (fixed seed): 10,000 users, one creator with 5,000 followers, 200 regular creators, about 20,000 follow relations, 2,001 published videos.

| Feature | Experiment | Result |
|---|---|---|
| Following feed | One post from the 5,000-follower creator | Feed writes to Redis: 5,001 (push) vs 1 (hybrid)¹ |
| Recommendation | +500 ms latency on one pool, 1 min | p50 43.2 ms with degradation vs 521.3 ms without |
| Likes | Consumer `kill -9` + 30 s Kafka outage | All stores consistent 16 s after the test ended |
| Video details | 5,000 missing IDs / 100 concurrent cold reads | 0 / 1 detail queries |

¹ The raw files record 5,002 and 2 because they count every `ZADD` on the cluster. The extra one in each mode is the recommendation feed's new-video pool, which also stores the video.

Known limits found by these tests:

- While Kafka is down, like requests block on the Kafka send (the slowest took 34.9 s).
- The detail query is protected against breakdown, but the like-counter query is not: in the cold-read test it ran 46 times.
- The recommendation feed logs no metric when it degrades, so it can't tell which fallback served a page.
- Hybrid mode saves writes; for readers who follow a pull-mode creator, read cost is close to pure pull.

Raw results are in [`bench/results/`](bench/results/).

## Run locally

Requires JDK 21, Maven 3.9+ and Docker.

```bash
# Start MySQL, Redis Cluster (ports 7001-7006), Kafka, object storage, Prometheus, Grafana
docker compose up -d

# Build and run all tests
mvn verify

# Start the three services
java -jar streamhub-api/target/streamhub-api-0.1.0-SNAPSHOT.jar
java -jar streamhub-worker/target/streamhub-worker-0.1.0-SNAPSHOT.jar
java -jar streamhub-transcoder/target/streamhub-transcoder-0.1.0-SNAPSHOT.jar
```

| URL | What |
|---|---|
| http://localhost:8080/api/v1/system/ping | Response format example |
| http://localhost:8080/actuator/health | Health check (MySQL, Redis Cluster) |
| http://localhost:9090 | Prometheus |
| http://localhost:3000 | Grafana (admin / admin) |
| http://localhost:9001 | Object storage console (streamhub / streamhub-secret) |

Notes:

- All six Redis nodes run in one container and announce `127.0.0.1`, so apps and load tools on the host can follow `MOVED` redirects.
- Object storage is RustFS, which speaks the S3 protocol. The code only depends on S3, so AWS S3 or another S3-compatible store works too.
- Tables are created by each module's Flyway migrations.

## Reproduce the benchmarks

Linux and Bash 4+ only. **Each run wipes the local `streamhub` database and flushes the local Redis Cluster**, so the scripts refuse to start unless `BENCH_RESET=yes` is set.

```bash
mvn -B -q -DskipTests package
pip3 install pymysql redis bcrypt
BENCH_RESET=yes bench/feed/run.sh        # following feed, ~6 min
BENCH_RESET=yes bench/recommend/run.sh   # recommendation feed, ~6 min
BENCH_RESET=yes bench/likes/run.sh       # likes with fault injection, ~11 min
BENCH_RESET=yes bench/detail/run.sh      # video details, ~2 min
```
