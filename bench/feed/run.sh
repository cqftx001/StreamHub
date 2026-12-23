#!/usr/bin/env bash
# Point 1: for each fan-out mode, reset (DESTRUCTIVE, see bench/common/services.sh), publish one
# big-V video, then read the feed. Usage: BENCH_RESET=yes bench/feed/run.sh [push pull hybrid]
set -euo pipefail
BENCH="$(cd "$(dirname "$0")/.." && pwd)"
source "$BENCH/common/run-id.sh" feed
trap '"$BENCH/common/services.sh" stop' EXIT
for mode in ${@:-push pull hybrid}; do
  echo "== mode $mode"
  "$BENCH/common/services.sh" reset "$mode"
  sleep 20   # startup jobs (Bloom filter, schedulers) settle before measuring
  python3 "$BENCH/feed/publish.py" | tee "$BENCH_DATA/feed-$mode.publish.json"
  "$BENCH/common/k6.sh" feed/following.js "feed-$mode"
  python3 "$BENCH/common/summary.py" "$BENCH_DATA/feed-$mode.json" feed
done
