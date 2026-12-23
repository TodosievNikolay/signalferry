#!/bin/sh
# Writes a backup of the database into ./backups while SignalFerry keeps working, and deletes backups after 14 days.
#
#   scripts/backup.sh
#
# It uses the database of docker-compose.yml. For another one set PGHOST, PGPORT, PGUSER, PGPASSWORD and PGDATABASE;
# then the programs of PostgreSQL 18 have to be installed. BACKUP_DIR and BACKUP_KEEP_DAYS change the rest.
set -eu
# a backup contains the payloads of your customers
umask 077

root=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
dir=${BACKUP_DIR:-$root/backups}
user=${PGUSER:-signalferry}
database=${PGDATABASE:-signalferry}

pg() {
    if [ -n "${PGHOST:-}" ]; then
        "$@"
    else
        docker compose -f "$root/docker-compose.yml" exec -T postgres "$@"
    fi
}

mkdir -p "$dir"
file=$dir/signalferry-$(date -u +%Y-%m-%dT%H-%M-%SZ).dump
# ending before the last line is always an error, so cron notices it
trap 'rm -f "$file.part"; exit 1' EXIT

# Not in the backup, because it must not come back to life: sessions that have ended, links that have been used, and
# emails that have been sent since then. The tables themselves are created again, only empty.
pg pg_dump -U "$user" -d "$database" --format=custom --no-owner --no-privileges --no-unlogged-table-data \
    --exclude-table-data=dashboard_session --exclude-table-data=dashboard_session_attributes \
    --exclude-table-data=member_link --exclude-table-data=portal_access \
    --exclude-table-data=mail --exclude-table-data=throttle < /dev/null > "$file.part"

# reads the whole file once, so a damaged one is noticed today and not on the day when it is needed
pg pg_restore --file=/dev/null < "$file.part"
mv "$file.part" "$file"

# only after a new one has succeeded
find "$dir" -name 'signalferry-*.dump' -mtime +"${BACKUP_KEEP_DAYS:-14}" -exec rm -f {} +
trap - EXIT
echo "$file"
