#!/bin/sh
# Runs a 3-master / 3-replica Redis Cluster inside ONE container.
#
# Why one container: every node announces 127.0.0.1 and the container publishes ports 7001-7006,
# so applications running on the host (IDE, k6) follow MOVED redirects to reachable addresses.
# Nodes in separate containers would announce Docker-internal IPs that the host cannot reach.
set -e

ANNOUNCE_IP="${ANNOUNCE_IP:-127.0.0.1}"
PORTS="7001 7002 7003 7004 7005 7006"

for port in $PORTS; do
  mkdir -p "/data/$port"
  redis-server \
    --port "$port" \
    --cluster-enabled yes \
    --cluster-config-file "nodes-$port.conf" \
    --cluster-node-timeout 5000 \
    --cluster-announce-ip "$ANNOUNCE_IP" \
    --appendonly yes \
    --appendfsync everysec \
    --dir "/data/$port" \
    --protected-mode no \
    --logfile "/data/$port/redis.log" \
    --daemonize yes
done

for port in $PORTS; do
  until redis-cli -p "$port" ping >/dev/null 2>&1; do sleep 0.2; done
done

if ! redis-cli -p 7001 cluster info | grep -q "cluster_state:ok"; then
  NODES=""
  for port in $PORTS; do NODES="$NODES $ANNOUNCE_IP:$port"; done
  # shellcheck disable=SC2086
  redis-cli --cluster create $NODES --cluster-replicas 1 --cluster-yes
fi

echo "Redis Cluster is ready on ports 7001-7006"
exec tail -F /data/7001/redis.log
