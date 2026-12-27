#!/bin/sh
# Turns a new server with Ubuntu 24.04 or newer into a SignalFerry installation. See docs/SERVER.md.
#
#   git clone https://github.com/TodosievNikolay/signalferry.git /opt/signalferry
#   /opt/signalferry/scripts/setup-server.sh hooks.example.com
#
# It can run again: secrets that exist are kept.
set -eu

domain=${1:-}
case $domain in
    '' | *[!A-Za-z0-9.-]*)
        echo "usage: $0 <domain, for example hooks.example.com>" >&2
        exit 2
        ;;
esac
if [ "$(id -u)" != 0 ]; then
    echo "Run this as root." >&2
    exit 2
fi
root=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
cd "$root"

compose_files=docker-compose.yml:docker-compose.server.yml
if [ "$(awk '/^MemTotal:/ { print int($2 / 1024) }' /proc/meminfo)" -lt 3000 ]; then
    compose_files=$compose_files:docker-compose.small.yml
    # for what is rarely needed, and for the case that the program has to be built here
    if [ -z "$(swapon --noheadings)" ] && [ ! -e /swapfile ]; then
        echo "Little memory: adding 2 GB of swap space in /swapfile"
        (umask 077 && fallocate -l 2G /swapfile)
        mkswap /swapfile > /dev/null
        swapon /swapfile
        echo "/swapfile none swap sw 0 0" >> /etc/fstab
    fi
    # Whoever needs a page of a file gets its neighbours as well. From a disk that seems to turn, like all of Azure, Linux
    # takes 4 MB at once, and here they push out what others need. 128 KB are the usual value for all other disks.
    # A program that is running already keeps the old value for its files until it starts again.
    echo 'ACTION=="add|change", SUBSYSTEM=="block", ATTR{queue/read_ahead_kb}=="?*", ATTR{queue/read_ahead_kb}="128"' \
        > /etc/udev/rules.d/90-signalferry.rules
    udevadm control --reload
    udevadm trigger --action=change --subsystem-match=block --settle
fi

echo "1/4 Programs"
export DEBIAN_FRONTEND=noninteractive
# a new server often installs its own updates in the first minutes
install="apt-get install -y -qq -o DPkg::Lock::Timeout=600"
apt-get update -qq
$install cron curl openssl unattended-upgrades > /dev/null
if ! docker compose version > /dev/null 2>&1; then
    $install docker.io docker-buildx docker-compose-v2 > /dev/null
fi
# security updates every day
cat > /etc/apt/apt.conf.d/20auto-upgrades <<'END'
APT::Periodic::Update-Package-Lists "1";
APT::Periodic::Unattended-Upgrade "1";
END

echo "2/4 Settings"
if [ -e .env ]; then
    if ! grep -qx "SIGNALFERRY_DOMAIN=$domain" .env; then
        echo "There is already a file $root/.env for another domain. Change SIGNALFERRY_DOMAIN in it." >&2
        exit 1
    fi
else
    # nobody else on this computer may read the secrets
    (
        umask 077
        {
            echo "COMPOSE_FILE=$compose_files"
            echo "SIGNALFERRY_DOMAIN=$domain"
            echo "DB_PASSWORD=$(openssl rand -hex 24)"
            echo "SIGNALFERRY_ADMIN_TOKEN=$(openssl rand -hex 32)"
            echo "SIGNALFERRY_MASTER_KEY=$(openssl rand -base64 32)"
        } > .env.new
    )
    mv .env.new .env
fi
# cron sends an email or writes to its log if a backup fails, because only errors are left as output
cat > /etc/cron.d/signalferry <<END
PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
0 3 * * * root "$root/scripts/backup.sh" > /dev/null
END

echo "3/4 Fetching the program and starting"
image=$(docker compose config --images | grep '/signalferry$')
commit=$(git rev-parse HEAD 2> /dev/null || true)
if [ -n "$commit" ] && docker pull -q "$image:$commit" > /dev/null 2>&1; then
    docker tag "$image:$commit" "$image:latest"
    docker rmi "$image:$commit" > /dev/null
    build=--no-build
else
    echo "There is no finished program of this version, so it is built here. This takes some minutes."
    build=--build
fi
if ! docker compose up -d "$build" --quiet-pull; then
    echo "This did not work, see the message above. If it is about a port: these programs use 80 and 443 now." >&2
    ss -ltnp 'sport = :80 or sport = :443' >&2
    exit 1
fi

echo "4/4 Waiting for the first answer"
if ! curl --retry 60 --retry-delay 2 --retry-all-errors -fsS -o /dev/null http://localhost:8086/actuator/health 2> /dev/null; then
    echo "SignalFerry does not answer. The reason should be in: docker compose logs signalferry" >&2
    exit 1
fi
echo
echo "SignalFerry is running. As soon as $domain leads to this server, it is at https://$domain"
echo "Copy $root/.env to a safe place now: without the master key in it, no backup is of any use."
