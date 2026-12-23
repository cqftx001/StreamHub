#!/usr/bin/env bash
# bench/common/k6.sh <script relative to bench/> <name>
# Runs k6 in Docker. The raw summary contains setup() data (the 200 access tokens), so it is
# reduced to metrics and checks in $BENCH_DATA/<name>.json and then deleted. Text output goes to
# bench/out/<run>/<name>.txt. Exits non-zero if k6 fails a threshold.
set -euo pipefail
BENCH="$(cd "$(dirname "$0")/.." && pwd)"
: "${BENCH_RUN:?set BENCH_RUN (the run scripts do this)}"
OUT="$BENCH/out/$BENCH_RUN"; DATA="${BENCH_DATA:?set BENCH_DATA}"
mkdir -p "$OUT" "$DATA"
status=0
docker run --rm --user "$(id -u):$(id -g)" --network host -v "$BENCH:/bench" -w "/bench/$(dirname "$1")" \
  grafana/k6:1.4.2 run --quiet --summary-export "/bench/out/$BENCH_RUN/raw-$2.json" "$(basename "$1")" \
  > "$OUT/$2.txt" 2>&1 || status=$?
python3 - "$OUT/raw-$2.json" "$DATA/$2.json" <<'PY'
import json, sys
raw = json.load(open(sys.argv[1]))
checks = {name: {"passes": c["passes"], "fails": c["fails"]} for name, c in raw["root_group"]["checks"].items()}
json.dump({"metrics": raw["metrics"], "checks": checks}, open(sys.argv[2], "w"), indent=1, sort_keys=True)
PY
rm -f "$OUT/raw-$2.json"
exit $status
