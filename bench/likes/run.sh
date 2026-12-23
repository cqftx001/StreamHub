#!/usr/bin/env bash
# Point 3: 3 minutes of likes on one video, first without faults, then with a worker crash at 1:00
# and Kafka stopped from 1:40 to 2:10. Afterwards wait for convergence:
#   first agreement: three counts equal, user sets equal, compensation table empty, consumer lag 0
#                    (an unreadable lag is null, never 0, and breaks the streak)
#   stable:          every check for the next 75 s (more than one 60 s reconciler cycle) agrees too
# Exits 1 if that does not happen within 15 minutes. The reconciler runs every minute with a
# 1-minute quiet period here (defaults: 1 hour and 5 minutes).
# Usage: BENCH_RESET=yes bench/likes/run.sh   (DESTRUCTIVE reset before each group)
set -euo pipefail
BENCH="$(cd "$(dirname "$0")/.." && pwd)"
source "$BENCH/common/run-id.sh" likes
COMPOSE=(docker compose -f "$ROOT/docker-compose.yml")
kafka_stopped=0
# Restart Kafka only if this run stopped it; stop only the services this run started.
cleanup() { kill "${sampler:-}" 2>/dev/null || true
            if [ "$kafka_stopped" = 1 ]; then "${COMPOSE[@]}" start kafka >/dev/null 2>&1 || true; fi
            "$BENCH/common/services.sh" stop; }
trap cleanup EXIT
ARGS=(--streamhub.likes.quiet-minutes=1 --streamhub.likes.audit-delay-ms=60000)
TARGET=999999
agree() { python3 -c "import json,sys;d=json.loads(sys.argv[1]);sys.exit(0 if d['redis']==d['records']==d['counter'] and d['compensationRows']==0 and d['setsEqual'] and d['lag']==0 else 1)" "$1"; }
run() {
  local group=$1 events="$BENCH_DATA/likes-$1.events.txt"; : > "$BENCH_DATA/likes-$1.checks.jsonl"
  echo "== group $group"
  "$BENCH/common/services.sh" reset hybrid "${ARGS[@]}"
  sleep 20
  local timeline="$BENCH_DATA/likes-$group.timeline.jsonl"; : > "$timeline"; : > "$events"
  ( while :; do echo "{\"t\": $(date +%s), \"counts\": $(python3 "$BENCH/likes/check.py" $TARGET)}" >> "$timeline"
      sleep 1; done ) 2>/dev/null & sampler=$!
  echo "k6 start $(date -u +%T)" >> "$events"
  "$BENCH/common/k6.sh" likes/likes.js "likes-$group" & local k6=$!
  if [ "$group" = faults ]; then
    sleep 75   # ~15 s of k6 setup, then 1:00 into the test
    echo "worker kill -9 $(date -u +%T)" >> "$events"; "$BENCH/common/services.sh" restart-worker "${ARGS[@]}"
    echo "worker up $(date -u +%T)" >> "$events"
    sleep 30
    echo "kafka stop $(date -u +%T)" >> "$events"; kafka_stopped=1; "${COMPOSE[@]}" stop kafka
    sleep 30
    echo "kafka start $(date -u +%T)" >> "$events"; "${COMPOSE[@]}" start kafka; kafka_stopped=0
  fi
  wait $k6
  local end; end=$(date +%s); echo "k6 end $(date -u +%T)" >> "$events"
  local first="" since="" c
  while :; do
    c=$(python3 "$BENCH/likes/check.py" $TARGET --full)
    echo "{\"t\": $(date +%s), \"check\": $c}" >> "$BENCH_DATA/likes-$group.checks.jsonl"
    if agree "$c"; then
      [ -n "$first" ] || first=$(( $(date +%s) - end ))
      [ -n "$since" ] || since=$(date +%s)
      if [ $(( $(date +%s) - since )) -ge 75 ]; then break; fi
    else
      since=""
    fi
    if [ $(( $(date +%s) - end )) -gt 900 ]; then
      echo "NOT converged within 900 s: $c" | tee -a "$events"; exit 1
    fi
    sleep 5
  done
  kill $sampler 2>/dev/null || true
  local stable=$(( since - end ))
  echo "{\"firstAgreementSeconds\": $first, \"stableFromSeconds\": $stable, \"final\": $c}" \
    | tee "$BENCH_DATA/likes-$group.convergence.json"
  python3 "$BENCH/common/summary.py" "$BENCH_DATA/likes-$group.json" like
  python3 - "$timeline" <<'PY'
import json, sys
rows = [json.loads(l)["counts"] for l in open(sys.argv[1]) if l.strip()]
print(f"maxCompensationRows={max(r['compensationRows'] for r in rows)} "
      f"maxGapRedisVsRecords={max(abs(r['redis'] - r['records']) for r in rows)}")
PY
}
run no-faults
run faults
