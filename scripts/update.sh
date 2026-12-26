#!/bin/sh
# Updates an installation of scripts/setup-server.sh to the newest version. Run it as root. See docs/SERVER.md.
#
#   /opt/signalferry/scripts/update.sh
#
# The program comes finished from the CI, which has built and tested it. Building it on a small server would take all of
# its memory, and nobody would get an answer for minutes.
set -eu

if [ "$(id -u)" != 0 ]; then
    echo "Run this as root." >&2
    exit 2
fi
root=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
cd "$root"

image=$(docker compose config --images | grep '/signalferry$')
container=$(docker compose ps -aq signalferry)
running=
if [ -n "$container" ]; then
    running=$(docker container inspect --format '{{.Image}}' "$container")
fi
git fetch -q
commit=$(git rev-parse '@{upstream}')
version=$(git rev-parse --short "$commit")

echo "1/4 Fetching version $version"
if ! docker pull -q "$image:$commit" > /dev/null; then
    echo "There is no finished program of version $version. It appears about 10 minutes after a change on GitHub, if all" >&2
    echo "tests have succeeded. Nothing has been changed here." >&2
    exit 1
fi
new=$(docker image inspect --format '{{.Id}}' "$image:$commit")

echo "2/4 Backup"
scripts/backup.sh
# the settings of this version: until here everything can still go wrong without a consequence
git merge -q --ff-only "$commit"

echo "3/4 Starting it, meanwhile requests wait"
if [ -n "$running" ] && [ "$running" != "$new" ]; then
    docker tag "$running" "$image:previous"
fi
docker tag "$image:$commit" "$image:latest"
docker rmi "$image:$commit" > /dev/null
docker compose up -d --no-build --quiet-pull
# Caddy does not notice by itself that its settings are new. It needs a moment if it has just been started as well.
tries=10
until answer=$(docker compose exec -T caddy caddy reload --config - --adapter caddyfile < Caddyfile 2>&1); do
    tries=$((tries - 1))
    if [ "$tries" = 0 ]; then
        echo "$answer" >&2
        echo "Caddy does not accept its new settings and works with the old ones." >&2
        exit 1
    fi
    sleep 1
done

echo "4/4 Waiting for the first answer"
if ! curl --retry 60 --retry-delay 2 --retry-all-errors -fsS -o /dev/null http://localhost:8086/actuator/health 2> /dev/null; then
    echo "SignalFerry does not answer. The reason should be in: docker compose logs signalferry" >&2
    echo "Back to the version before: docker tag $image:previous $image:latest && docker compose up -d --no-build" >&2
    exit 1
fi
# versions that are neither this one nor the one before
docker image prune -f --filter label=org.opencontainers.image.source=https://github.com/TodosievNikolay/signalferry > /dev/null
echo "Version $version is running."
