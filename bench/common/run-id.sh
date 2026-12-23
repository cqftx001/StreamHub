# Sourced by every run.sh before it does anything else.
# 1. Refuses unless BENCH_RESET=yes: every run wipes the local Compose MySQL and Redis.
# 2. Takes an exclusive lock (bench/out/.lock) so two runs never share services or data.
# 3. Gives the run an id so a rerun never overwrites earlier evidence:
#      BENCH_RUN   e.g. 20261221T210000Z-feed
#      BENCH_DATA  bench/results/<BENCH_RUN>   (committed: reduced k6 summaries, counter readings)
#      BENCH_LOGS  bench/out/<BENCH_RUN>/logs       (service logs and the pid files of this run only)
if [ "${BENCH_RESET:-}" != yes ]; then
  echo "this benchmark wipes the local streamhub MySQL tables and FLUSHALLs the local Redis Cluster;" >&2
  echo "run it only against this checkout's Compose stack, with BENCH_RESET=yes" >&2
  exit 2
fi
ROOT="$(cd "$BENCH/.." && pwd)"
mkdir -p "$BENCH/out"
exec 9>"$BENCH/out/.lock"
if ! flock -n 9; then echo "another benchmark run holds bench/out/.lock" >&2; exit 3; fi
export BENCH_RUN="${BENCH_RUN:-$(date -u +%Y%m%dT%H%M%SZ)-$1}"
export BENCH_DATA="$BENCH/results/$BENCH_RUN"
export BENCH_LOGS="$BENCH/out/$BENCH_RUN/logs"
mkdir -p "$BENCH_DATA" "$BENCH_LOGS"
echo "run $BENCH_RUN -> bench/results/$BENCH_RUN"
