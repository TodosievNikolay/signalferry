#!/bin/bash
# Installs SignalFerry with scripts/setup-server.sh on a new virtual server with less than 1 GB of memory, sends messages
# to it, also during updates with scripts/update.sh, and checks that nothing is lost, that nobody waits long, that the memory
# is enough, and that everything comes back after a restart.
#
# Needs Ubuntu with KVM, Docker and Node, the whole history of the repository, and installs QEMU. CI runs this.
set -euo pipefail
cd "$(dirname "$0")/../.."
here=e2e/small-server
work=$(mktemp -d)
step() { echo; echo "== $(date +%T) $*"; }

step "Starting a server with Ubuntu 24.04, 2 cores and 900 MB"
sudo apt-get update -qq
sudo apt-get install -y -qq qemu-system-x86 qemu-utils cloud-image-utils socat > /dev/null
curl -fsS -o "$work/disk.img" https://cloud-images.ubuntu.com/releases/noble/release/ubuntu-24.04-server-cloudimg-amd64.img
qemu-img resize -q "$work/disk.img" 30G
ssh-keygen -q -t ed25519 -N '' -f "$work/key"
cat > "$work/user-data" <<END
#cloud-config
ssh_authorized_keys: ["$(cat "$work/key.pub")"]
END
cloud-localds "$work/seed.img" "$work/user-data"
# hosts keep a little of the memory for themselves: with 900 the server sees about 840, like one with "1 GB" in Azure
sudo qemu-system-x86_64 -enable-kvm -cpu host -smp 2 -m 900 -display none -daemonize -pidfile "$work/pid" \
    -monitor "unix:$work/monitor,server=on,wait=off" -serial "file:$work/console.log" \
    -drive "file=$work/disk.img,if=virtio" -drive "file=$work/seed.img,if=virtio,format=raw" \
    -nic user,model=virtio,hostfwd=tcp:127.0.0.1:2222-:22,hostfwd=tcp:127.0.0.1:8443-:443
trap 'sudo kill "$(sudo cat "$work/pid")"' EXIT
tunnel=()
server() {
    ssh -q "${tunnel[@]}" -i "$work/key" -p 2222 -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o ConnectTimeout=5 \
        -o ServerAliveInterval=15 ubuntu@127.0.0.1 "cd /opt/signalferry 2> /dev/null; $*"
}
# <bytes> <operations> per second, 0 is no limit
disk() {
    printf "%s\n" "block_set_io_throttle virtio0 $1 0 0 $2 0 0" "info block" | sudo socat -t 3 - "UNIX-CONNECT:$work/monitor"
}
for _ in $(seq 60); do server true && break; sleep 2; done
server 'cloud-init status --wait > /dev/null || true; free -m'

# like the disks of Azure, until the installation changes it
server "echo 4096 | sudo tee /sys/block/vda/queue/read_ahead_kb"

step "Installing"
# a file takes the place of GitHub
git clone -q . "$work/developer"
git -C "$work/developer" checkout -q -B main
publish() { git -C "$work/developer" bundle create -q - HEAD main | server 'cat > /tmp/github.bundle'; }
publish
server 'sudo git clone -q /tmp/github.bundle /opt/signalferry'
server 'time sudo /opt/signalferry/scripts/setup-server.sh localhost'
test "$(server 'cat /sys/block/vda/queue/read_ahead_kb')" = 128
server 'sudo grep COMPOSE_FILE .env; swapon; sudo docker compose logs signalferry | grep "Dispatcher started"'

step "Letting it send webhooks to this computer, which is not allowed on a real server"
server "sudo tee docker-compose.ci.yml > /dev/null; sudo sed -i '/^COMPOSE_FILE=/s/\$/:docker-compose.ci.yml/' .env" <<'END'
services:
  signalferry:
    environment:
      SIGNALFERRY_ALLOW_HTTP: "true"
      SIGNALFERRY_ALLOW_PRIVATE_NETWORKS: "true"
END
server 'sudo docker compose up -d --quiet-pull 2> /dev/null; curl --retry 60 --retry-delay 2 --retry-all-errors -fsS localhost:8086/actuator/health 2> /dev/null; echo'
KEY=$(server 'curl -fsS localhost:8086/admin/tenants -H "Content-Type: application/json" -d "{\"name\": \"load\"}" \
    -H "Authorization: Bearer $(sudo grep ^SIGNALFERRY_ADMIN_TOKEN= .env | cut -d= -f2-)"' | jq -r .apiKey)
export KEY URL=https://localhost:8443 RECEIVER=10.0.2.2 NODE_TLS_REJECT_UNAUTHORIZED=0 NODE_NO_WARNINGS=1
memory() { server 'free -m; sudo docker stats --no-stream --format "{{.Name}}  {{.MemUsage}}  {{.CPUPerc}}"'; }

step "Normal messages, then the largest ones"
node $here/load.mjs normal 9001 80 500 25
node $here/load.mjs large 9002 5 250000 20
memory

step "Publishing a new version"
echo "// changed" >> "$work/developer/server/src/main/java/io/github/todosievnikolay/signalferry/SignalFerryApplication.java"
git -C "$work/developer" -c user.name=CI -c user.email=ci@example.com commit -qam "A new version"
version=$(git -C "$work/developer" rev-parse HEAD)
docker run -d -p 127.0.0.1:5000:5000 registry:3
docker build -q -t "localhost:5000/signalferry:$version" "$work/developer"
docker push -q "localhost:5000/signalferry:$version"
publish
server 'sudo tee -a docker-compose.ci.yml' <<'END'
    image: localhost:5000/signalferry
END
update() {
    # with the slow disk below the longest answer takes 11 to 13 s
    PATIENCE=30 node $here/load.mjs "$1" "$2" 5 500 &
    load=$!
    # what Azure gives a small disk. With the fast one of the CI nobody noticed that a real server needed 35 s
    disk 100000000 500 | grep -a throttling
    sleep 5
    # the server finds the registry of this computer at its own port 5000
    tunnel=(-R 127.0.0.1:5000:127.0.0.1:5000)
    server 'time sudo scripts/update.sh'
    tunnel=()
    memory
    sleep 5
    disk 0 0 > /dev/null
    kill -TERM $load
    wait $load
}

step "An update while messages keep coming"
update update 9003
test "$(server 'sudo git rev-parse HEAD')" = "$version"

step "A new PostgreSQL while messages keep coming"
# this kind of builder leaves the layers as they are, so the server has almost all of them, as with a real one
docker buildx create --name postgres --driver-opt network=host > /dev/null
printf 'FROM postgres:18\nLABEL version=new\n' | docker buildx build -q --builder postgres --push -t localhost:5000/postgres:18 -
server 'sudo tee -a docker-compose.ci.yml' <<'END'
  postgres:
    image: localhost:5000/postgres:18
END
update postgres 9005
test "$(server 'sudo docker inspect --format "{{.Config.Labels.version}}" $(sudo docker compose ps -q postgres)')" = new

step "Doing nothing"
sleep 20
server 'vmstat -w 20 2 | tail -1 | awk "{ print 100 - \$15 \"% of both cores\" }"'
memory

step "Was the memory enough?"
server 'sudo docker compose ps --format "{{.Service}} {{.Status}}"; df -h / | tail -1'
if server 'sudo journalctl -k | grep -iE "out of memory|oom-kill"'; then
    echo "The memory was not enough." >&2
    exit 1
fi
test "$(server 'sudo docker inspect --format "{{.RestartCount}}" $(sudo docker compose ps -q) | sort -u')" = 0
server 'sudo scripts/backup.sh'

step "A restart of the server"
server 'sudo reboot' || true
start=$SECONDS
sleep 5
until curl -kfs --max-time 5 -o /dev/null https://localhost:8443/login; do
    test $((SECONDS - start)) -lt 240
    sleep 1
done
echo "Somebody answers again after $((SECONDS - start)) s"
node $here/load.mjs restart 9004 5 500 5
server 'uptime -p; sudo docker compose ps --format "{{.Service}} {{.Status}}"'
