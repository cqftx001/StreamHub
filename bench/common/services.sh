#!/usr/bin/env bash
# Run the Java services on the host for a benchmark.
#   bench/common/services.sh reset <push|pull|hybrid> [Spring args...]
#       DESTRUCTIVE: starts the Compose dependencies, creates the tables on an empty volume,
#       wipes and reseeds MySQL and Redis (bench/data/seed.py), then starts api, worker, transcoder.
#       Refuses unless BENCH_RESET=yes.
#   bench/common/services.sh start [Spring args...]   start api, worker, transcoder
#   bench/common/services.sh restart-worker [Spring args...]   kill -9 the worker and start it again
#   bench/common/services.sh stop                     stop only the processes this script started
# Logs and pid files go to $BENCH_LOGS (one directory per run, set by run-id.sh), so a run only
# ever stops what it started; called by hand they go to bench/out/manual/logs.
# Needs Linux (/proc) and Bash 4+. Credentials match the object-storage service in docker-compose.yml.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
LOGS="${BENCH_LOGS:-$ROOT/bench/out/manual/logs}"
mkdir -p "$LOGS"
export AWS_ACCESS_KEY_ID=streamhub AWS_SECRET_ACCESS_KEY=streamhub-secret AWS_REGION=us-east-1
JAVA_OPTS="-Xms512m -Xmx1g"
declare -A PORT=([api]=8080 [worker]=8081 [transcoder]=8082)

jar() { echo "$ROOT/streamhub-$1/target/streamhub-$1-0.1.0-SNAPSHOT.jar"; }

# The pid in this run's pid file, but only if that process is still java running exactly our JAR
# (full path, one argv element), i.e. the process this run started.
owned_pid() {
  local file="$LOGS/$1.pid" pid want
  [ -f "$file" ] || return 1
  pid=$(cat "$file"); want=$(jar "$1")
  if [ -r "/proc/$pid/cmdline" ] && [ "$(readlink "/proc/$pid/exe" 2>/dev/null | xargs -r basename)" = java ] \
     && tr '\0' '\n' < "/proc/$pid/cmdline" | grep -qxF -- "$want"; then
    echo "$pid"; return 0
  fi
  rm -f "$file"; return 1
}

# Is anything listening on this TCP port on any local address, IPv4 or IPv6 (127.0.0.1, 127.0.0.2,
# ::1, 0.0.0.0, ...)? Reads the LISTEN entries (state 0A) of /proc/net/tcp and /proc/net/tcp6.
# Returns 0 if the port is in use and 1 only when both checks succeeded and found nothing. If the
# answer cannot be known, the script exits 1 here, before anything is reset: tcp missing or
# unreadable, tcp6 present but unreadable, no awk, or awk failing. A missing tcp6 means the kernel
# has no IPv6, so only IPv4 is checked then.
listening() {
  local net="${BENCH_PROC_NET:-/proc/net}" hex rc=0 files=()   # BENCH_PROC_NET: test_ports.sh only
  local why="cannot check whether port $1 is free; nothing was reset"
  hex=$(printf '%04X' "$1")
  [ -f "$net/tcp" ] && [ -r "$net/tcp" ] || { echo "$net/tcp is missing or unreadable: $why" >&2; exit 1; }
  files+=("$net/tcp")
  if [ -e "$net/tcp6" ]; then
    [ -f "$net/tcp6" ] && [ -r "$net/tcp6" ] || { echo "$net/tcp6 exists but is unreadable: $why" >&2; exit 1; }
    files+=("$net/tcp6")
  fi
  command -v awk >/dev/null 2>&1 || { echo "awk not found: $why" >&2; exit 1; }
  awk -v hex="$hex" 'FNR > 1 && $4 == "0A" { split($2, a, ":"); if (toupper(a[2]) == hex) found = 1 }
                     END { exit found ? 0 : 1 }' "${files[@]}" || rc=$?
  case $rc in
    0) return 0 ;;
    1) return 1 ;;
    *) echo "awk failed (exit $rc) reading ${files[*]}: $why" >&2; exit 1 ;;
  esac
}

wait_up() {
  for _ in $(seq 1 120); do
    curl -fsS "http://localhost:$1/actuator/health" >/dev/null 2>&1 && return 0
    sleep 1
  done
  echo "service on port $1 did not become healthy" >&2; return 1
}

launch() {
  local name=$1; shift
  if listening "${PORT[$name]}"; then
    echo "port ${PORT[$name]} is already in use by a process this run did not start; stop it first" >&2
    exit 1
  fi
  nohup java $JAVA_OPTS -jar "$(jar "$name")" "$@" >> "$LOGS/$name.log" 2>&1 & echo $! > "$LOGS/$name.pid"
  wait_up "${PORT[$name]}"
}

stop_one() {
  local pid
  pid=$(owned_pid "$1") || return 0
  kill "${2:--TERM}" "$pid" 2>/dev/null || true
  for _ in $(seq 1 30); do kill -0 "$pid" 2>/dev/null || break; sleep 1; done
  rm -f "$LOGS/$1.pid"
}

start_all() {
  : > "$LOGS/api.log"; : > "$LOGS/worker.log"; : > "$LOGS/transcoder.log"
  launch api "$@"          # first: it runs Flyway and declares the Kafka topics
  launch worker "$@"
  launch transcoder        # takes no benchmark settings
  echo "api, worker and transcoder are up"
}

stop_all() { for name in transcoder worker api; do stop_one "$name"; done; }

case "${1:-}" in
  reset)
    shift; mode=${1:?mode}; shift
    if [ "${BENCH_RESET:-}" != yes ]; then
      echo "reset wipes every business table in the local streamhub MySQL and FLUSHALLs the local" >&2
      echo "Redis Cluster. Run it only against the Compose stack of this checkout: BENCH_RESET=yes $0 reset ..." >&2
      exit 2
    fi
    stop_all
    # Before touching any data: after stopping our own services, nothing may listen on 8080-8082.
    for port in 8080 8081 8082; do
      if listening "$port"; then
        echo "port $port is in use by a process this run did not start; nothing was reset" >&2; exit 1
      fi
    done
    docker compose -f "$ROOT/docker-compose.yml" up -d --wait mysql redis-cluster kafka object-storage
    if ! python3 "$ROOT/bench/data/seed.py" --check-schema; then
      echo "empty database: starting the api once so Flyway creates the tables"
      : > "$LOGS/api.log"; launch api; stop_one api
    fi
    python3 "$ROOT/bench/data/seed.py" --mode "$mode" --reset-local-stack
    start_all "$@"           # after seeding: the api builds the video Bloom filter at startup
    ;;
  start) shift; start_all "$@" ;;
  restart-worker)
    # kill -9: a crash, not a graceful shutdown, so in-flight Kafka batches are redelivered.
    shift; stop_one worker -KILL; launch worker "$@" ;;
  stop) stop_all ;;
  *) echo "usage: $0 reset <mode> [args...] | start [args...] | restart-worker [args...] | stop" >&2; exit 1 ;;
esac
