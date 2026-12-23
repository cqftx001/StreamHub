#!/usr/bin/env bash
# Point 4: reset (DESTRUCTIVE: empty caches, Bloom filter rebuilt), then count detail queries per test.
# Usage: BENCH_RESET=yes bench/detail/run.sh
set -euo pipefail
BENCH="$(cd "$(dirname "$0")/.." && pwd)"
source "$BENCH/common/run-id.sh" detail
trap '"$BENCH/common/services.sh" stop' EXIT
"$BENCH/common/services.sh" reset hybrid
sleep 20
python3 "$BENCH/detail/run.py" | tee "$BENCH_DATA/detail.json"
