#!/usr/bin/env bash
# Starts the SSH hosts the app's emulator tests use (app/src/androidTest/.../TestEnv.kt). From the emulator the
# runner is 10.0.2.2: host A on :2222, host B on :22230 through toxiproxy (API on :8474), so a test can cut B's
# connections part way. The tunnel mod turns on TCP forwarding, which ssh.forward_port needs.
set -euo pipefail
docker network create secrm >/dev/null
# Registries rate-limit shared runners now and then ("toomanyrequests"); pull with retries before running anything.
pull() {
  for i in 1 2 3 4 5; do docker pull -q "$1" >/dev/null && return 0; echo "pull $1 failed (try $i), retrying"; sleep $((i * 15)); done
  echo "::error::could not pull $1"; return 1
}
pull lscr.io/linuxserver/openssh-server:latest
pull ghcr.io/shopify/toxiproxy:2.9.0
for h in hosta hostb; do
  publish=(); [ "$h" = hosta ] && publish=(-p 2222:2222)
  docker run -d --name "$h" --network secrm "${publish[@]}" \
    -e PUID=1000 -e PGID=1000 -e PASSWORD_ACCESS=true -e USER_NAME=tester -e USER_PASSWORD=secrm-test \
    -e DOCKER_MODS=linuxserver/mods:openssh-server-ssh-tunnel \
    lscr.io/linuxserver/openssh-server:latest >/dev/null
done
docker run -d --name toxiproxy --network secrm -p 8474:8474 -p 22230:22230 ghcr.io/shopify/toxiproxy:2.9.0 >/dev/null

wait_ssh() { # host port
  for _ in $(seq 1 90); do ssh-keyscan -p "$2" -T 2 "$1" 2>/dev/null | grep -q ssh- && return 0; sleep 2; done
  echo "::error::no SSH on $1:$2"; docker logs hosta | tail -20; return 1
}
wait_ssh 127.0.0.1 2222
# Every emulator connection reaches the hosts from the same Docker gateway address, and the app's host-key scans
# disconnect before logging in. OpenSSH 9.8+ PerSourcePenalties would then refuse that address; turn it off.
for h in hosta hostb; do
  docker exec "$h" sh -c 'grep -q "^PerSourcePenalties" /config/sshd/sshd_config || echo "PerSourcePenalties no" >> /config/sshd/sshd_config'
  docker restart "$h" >/dev/null
done
wait_ssh 127.0.0.1 2222
for _ in $(seq 1 30); do curl -sf localhost:8474/version >/dev/null && break; sleep 1; done
curl -sf -X POST localhost:8474/proxies -d '{"name":"sshB","listen":"0.0.0.0:22230","upstream":"hostb:2222"}' >/dev/null
wait_ssh 127.0.0.1 22230
echo "Test hosts up: A 127.0.0.1:2222, B 127.0.0.1:22230 (via toxiproxy)"
