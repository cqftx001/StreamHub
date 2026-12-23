#!/usr/bin/env bash
# Regression test for the port check in `services.sh reset` (Linux, no Docker needed).
# A listener on any local address must stop the reset with exit 1 before Compose or the seed runs.
# Docker is replaced by a stub that records the call and fails, so a missed check can never go on
# to the real seed. Real sockets cover IPv4 (127.0.0.2, 0.0.0.0); IPv6 [::1] uses a real socket
# when the machine has IPv6, and a copy of /proc/net with a LISTEN line for [::1]:8081 otherwise.
# The check itself failing (no awk, awk erroring, tcp missing, tcp6 present but unreadable) must
# also exit 1 before Compose: only a check that succeeded and found nothing may go on.
set -uo pipefail
BENCH="$(cd "$(dirname "$0")/.." && pwd)"
SHIM=$(mktemp -d); CALLS="$SHIM/calls.log"
printf '#!/bin/sh\necho "docker $*" >> %s\nexit 99\n' "$CALLS" > "$SHIM/docker"; chmod +x "$SHIM/docker"
fail=0
# A /proc/net/tcp6 with one LISTEN line for [::1]:8081 (port 0x1F91).
{ echo "  sl  local_address                         remote_address                        st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode"
  echo "   0: 00000000000000000000000001000000:1F91 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 0 1"; } > "$SHIM/tcp6.listen"
run_reset() { : > "$CALLS"
  BENCH_LOGS="$SHIM/logs" BENCH_RESET=yes PATH="$SHIM:$PATH" "$@" "$BENCH/common/services.sh" reset hybrid >/dev/null 2>&1; }
verdict() { if [ "$2" -eq 1 ] && [ ! -s "$CALLS" ]; then echo "ok   $1: exit 1, no docker or seed call"
            else echo "FAIL $1: exit $2, calls: $(cat "$CALLS")"; fail=1; fi; }
with_socket() {   # with_socket <name> <bind address> <port>
  python3 -c "import socket,sys,time
fam = socket.AF_INET6 if ':' in sys.argv[1] else socket.AF_INET
s = socket.socket(fam); s.bind((sys.argv[1], int(sys.argv[2]))); s.listen(); print('up', flush=True); time.sleep(30)" \
    "$2" "$3" > "$SHIM/holder.out" 2>/dev/null &
  local holder=$!; sleep 1
  if ! grep -q up "$SHIM/holder.out"; then kill $holder 2>/dev/null; return 2; fi
  run_reset env; local code=$?
  kill $holder 2>/dev/null; wait $holder 2>/dev/null
  verdict "$1" $code
}
must_socket() {   # an IPv4 listener that cannot be set up is a failed test, not a skipped one
  with_socket "$@"; [ $? -ne 2 ] || { echo "FAIL $1: could not start the listener"; fail=1; }
}
must_socket "listener on 127.0.0.2:8080" 127.0.0.2 8080
must_socket "listener on 0.0.0.0:8082" 0.0.0.0 8082
if ! with_socket "listener on [::1]:8081" ::1 8081; then
  FAKE="$SHIM/net"; mkdir -p "$FAKE"; cp /proc/net/tcp "$FAKE/tcp"; cp "$SHIM/tcp6.listen" "$FAKE/tcp6"
  run_reset env BENCH_PROC_NET="$FAKE"; verdict "listener on [::1]:8081 (no IPv6 here: simulated /proc/net/tcp6)" $?
fi
# The check fails: each case has a real listener on 127.0.0.2:8080 that a failed check would miss.
with_holder() {   # with_holder <name> <command...>: run the command while 127.0.0.2:8080 is held
  local name=$1; shift
  python3 -c "import socket,time
s = socket.socket(); s.bind(('127.0.0.2', 8080)); s.listen(); print('up', flush=True); time.sleep(30)" \
    > "$SHIM/holder.out" 2>/dev/null &
  local holder=$!; sleep 1
  if ! grep -q up "$SHIM/holder.out"; then kill $holder 2>/dev/null; echo "FAIL $name: could not start the listener"; fail=1; return; fi
  "$@"; local code=$?
  kill $holder 2>/dev/null; wait $holder 2>/dev/null
  verdict "$name" $code
}
# No awk on PATH: a PATH with only the commands the script needs before the check, and the stub.
NOAWK="$SHIM/noawk"; mkdir -p "$NOAWK"
for c in bash env dirname mkdir cat rm; do ln -s "$(command -v $c)" "$NOAWK/$c"; done
ln -s "$SHIM/docker" "$NOAWK/docker"
noawk() { : > "$CALLS"; BENCH_LOGS="$SHIM/logs" BENCH_RESET=yes PATH="$NOAWK" \
  "$NOAWK/bash" "$BENCH/common/services.sh" reset hybrid >/dev/null 2>&1; }
with_holder "check fails: no awk on PATH" noawk
# awk present but failing (exit 2).
AWK2="$SHIM/awk2"; mkdir -p "$AWK2"; printf '#!/bin/sh\nexit 2\n' > "$AWK2/awk"; chmod +x "$AWK2/awk"
awk2() { : > "$CALLS"; BENCH_LOGS="$SHIM/logs" BENCH_RESET=yes PATH="$AWK2:$SHIM:$PATH" \
  "$BENCH/common/services.sh" reset hybrid >/dev/null 2>&1; }
with_holder "check fails: awk exits 2" awk2
# tcp6 present but unreadable while tcp is readable; the listener is [::1]:8081, only in tcp6.
# Root can read any file, so as root this case runs the script as nobody (uid 65534).
UNREAD="$SHIM/unread"; mkdir -p "$UNREAD"; cp /proc/net/tcp "$UNREAD/tcp"; chmod 644 "$UNREAD/tcp"
cp "$SHIM/tcp6.listen" "$UNREAD/tcp6"; chmod 000 "$UNREAD/tcp6"
AS=(); if [ "$(id -u)" -eq 0 ]; then AS=(setpriv --reuid=65534 --regid=65534 --clear-groups); fi
chmod 755 "$SHIM" "$UNREAD"; mkdir -p "$SHIM/logs"; chmod 777 "$SHIM/logs"; : > "$CALLS"; chmod 666 "$CALLS"
BENCH_LOGS="$SHIM/logs" BENCH_RESET=yes BENCH_PROC_NET="$UNREAD" PATH="$SHIM:$PATH" \
  "${AS[@]}" "$BENCH/common/services.sh" reset hybrid >/dev/null 2>&1
verdict "check fails: tcp6 unreadable, [::1]:8081 listening${AS:+ (run as nobody)}" $?
# tcp missing.
NOTCP="$SHIM/notcp"; mkdir -p "$NOTCP"
run_reset env BENCH_PROC_NET="$NOTCP"; verdict "check fails: /proc/net/tcp missing" $?
# Control: with nothing listening the check must pass and reach Compose (the stub then stops it).
run_reset env; code=$?
if [ -s "$CALLS" ]; then echo "ok   no listener: check passed, reached docker compose (stub exit $code)"
else echo "FAIL no listener: never reached docker compose (exit $code)"; fail=1; fi
rm -rf "$SHIM"
exit $fail
