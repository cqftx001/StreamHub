#!/usr/bin/env bash
# Point 2: the following pool is made 500 ms slow. Compare the default 50 ms pool timeouts
# (degradation on) with 5 s timeouts (degradation effectively off), plus a no-delay baseline.
# threads=64 in every group: each recall pool then has 64 workers, more than the 50 VUs, so no
# request is turned away by a full pool (a rejected pool returns an empty list at once, which
# would let the no-degrade group skip the slow pool). Only the timeout differs between groups.
# Usage: BENCH_RESET=yes bench/recommend/run.sh   (DESTRUCTIVE reset before each group)
set -euo pipefail
BENCH="$(cd "$(dirname "$0")/.." && pwd)"
source "$BENCH/common/run-id.sh" recommend
trap '"$BENCH/common/services.sh" stop' EXIT
COMMON=(--streamhub.recommend.threads=64)
SLOW=(--streamhub.recommend.following.delay=500ms)
LONG=(--streamhub.recommend.hot.timeout=5s --streamhub.recommend.following.timeout=5s
      --streamhub.recommend.fresh.timeout=5s)
run() {
  local group=$1; shift
  echo "== group $group: $*"
  "$BENCH/common/services.sh" reset hybrid "${COMMON[@]}" "$@"
  sleep 20
  "$BENCH/common/k6.sh" recommend/recommend.js "recommend-$group"
  python3 "$BENCH/common/summary.py" "$BENCH_DATA/recommend-$group.json" recommend
}
run baseline
run degrade "${SLOW[@]}"
run no-degrade "${SLOW[@]}" "${LONG[@]}"
