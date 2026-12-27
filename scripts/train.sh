#!/bin/bash
# Starts the program with an empty database, uses it a little and stops it. Java writes down which classes it has loaded and
# linked, and with that file the next start takes half the time. The Dockerfile runs this in an image with PostgreSQL.
#
#   train.sh <file>
set -euo pipefail

mkdir /database && chown postgres /database
gosu postgres initdb -D /database -A trust > /dev/null
gosu postgres pg_ctl -D /database -w start > /dev/null

export DB_URL=jdbc:postgresql://localhost/postgres DB_USER=postgres DB_PASSWORD=none
export SIGNALFERRY_ADMIN_TOKEN=only-for-the-training-with-an-empty-database SIGNALFERRY_DEMO=true
SIGNALFERRY_MASTER_KEY=$(head -c 32 /dev/urandom | base64)
export SIGNALFERRY_MASTER_KEY
cd /app
/opt/java/openjdk/bin/java -Xmx192m -XX:+UseSerialGC -XX:+UseCompactObjectHeaders -XX:AOTCacheOutput="$1" -jar app.jar > /tmp/log &
program=$!

# <method> <path> [key] [body]
ask() {
    exec 3<> /dev/tcp/localhost/8086
    printf '%s %s HTTP/1.0\r\nHost: localhost\r\nAuthorization: Bearer %s\r\nContent-Type: application/json\r\nContent-Length: %s\r\n\r\n%s' \
        "$1" "$2" "${3:-}" "$(printf %s "${4:-}" | wc -c)" "${4:-}" >&3
    cat <&3
    exec 3>&-
}
for _ in $(seq 120); do
    if ask GET /actuator/health 2> /dev/null | grep -q '"UP"'; then break; fi
    kill -0 $program || { cat /tmp/log; exit 1; }
    sleep 1
done
key=$(ask POST /admin/tenants "$SIGNALFERRY_ADMIN_TOKEN" '{"name": "training"}' | grep -o '"apiKey" *: *"[^"]*' | cut -d'"' -f4)
ask PUT /v1/consumers/training "$key" '{"name": "training"}' | grep -q ' 200 \| 201 '
for _ in 1 2 3; do
    ask POST /v1/consumers/training/messages "$key" '{"eventType": "training.done", "payload": {"number": 1}}' | grep -q ' 20. '
    ask GET /login | grep -q ' 200 '
done

kill $program
wait $program || test $? = 143
ls -l "$1"
