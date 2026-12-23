#!/bin/sh
# Restores a backup of scripts/backup.sh. The database that is there now is not deleted, it gets another name.
#
#   docker compose stop signalferry
#   scripts/restore.sh backups/signalferry-2026-12-24T03-00-00Z.dump
#   docker compose up -d
#
# On a new computer start with: docker compose up -d --wait postgres
# For a database outside of docker-compose.yml set PGHOST and the other variables, see scripts/backup.sh.
set -eu

if [ $# -ne 1 ] || [ ! -r "$1" ]; then
    echo "usage: $0 <backup file>" >&2
    exit 2
fi
file=$1
root=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
user=${PGUSER:-signalferry}
database=${PGDATABASE:-signalferry}
now=$(date -u +%Y%m%d%H%M%S)
restored=${database}_restored_$now
before=${database}_before_$now

pg() {
    if [ -n "${PGHOST:-}" ]; then
        "$@"
    else
        docker compose -f "$root/docker-compose.yml" exec -T postgres "$@"
    fi
}

# sql <database> <statement>
sql() {
    answer=$(pg psql -U "$user" -d "$1" -v ON_ERROR_STOP=1 -qAt -c "$2" < /dev/null) || return 1
    printf '%s' "$answer" | tr -d '\r'
}

users=$(sql postgres "select count(*) from pg_stat_activity
    where datname = '$database' and backend_type = 'client backend'")
if [ "$users" != 0 ]; then
    echo "Something still uses the database $database. Stop all SignalFerry servers first." >&2
    exit 1
fi

# into a new database first: if the file is damaged, nothing has happened yet
sql postgres "create database \"$restored\""
# ending before the names are changed is always an error
trap 'sql postgres "drop database if exists \"$restored\"" || true; exit 1' EXIT
pg pg_restore -U "$user" -d "$restored" --exit-on-error --no-owner --no-privileges < "$file"
sql "$restored" analyze

kept=
exists=$(sql postgres "select count(*) from pg_database where datname = '$database'")
if [ "$exists" = 0 ]; then
    tables=0
else
    tables=$(sql "$database" "select count(*) from pg_tables where schemaname = 'public'")
fi
if [ "$exists" = 0 ]; then
    sql postgres "alter database \"$restored\" rename to \"$database\""
elif [ "$tables" = 0 ]; then
    # a new installation in which SignalFerry has never run
    sql postgres "drop database \"$database\""
    sql postgres "alter database \"$restored\" rename to \"$database\""
else
    # both in one transaction
    sql postgres "alter database \"$database\" rename to \"$before\"; alter database \"$restored\" rename to \"$database\""
    kept=$before
fi
trap - EXIT

newest=$(sql "$database" "select created_at at time zone 'UTC' || ' UTC' from message order by id desc limit 1")
waiting=$(sql "$database" "select count(*) from delivery where status = 'PENDING'")
echo "Restored. The newest message is from ${newest:-(there is none)}."
echo "$waiting deliveries are waiting. They are sent when SignalFerry starts, and some of them may have arrived before."
if [ -n "$kept" ]; then
    echo "The database from before is still there, its name is $kept."
fi
