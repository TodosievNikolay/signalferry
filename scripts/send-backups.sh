#!/bin/sh
# Runs on the server, started by scripts/fetch-backups.sh on another computer. Reads the names of the backups that the other
# computer has already, and writes an archive with the others.
#
# It takes no arguments and changes nothing. So a key for SSH can be limited to this script, see docs/SERVER.md.
set -eu

root=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
dir=${BACKUP_DIR:-$root/backups}
# the backups usually belong to root
[ -r "$dir" ] || [ "$(id -u)" = 0 ] || exec sudo -n "$0"

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
tr -d '\r' > "$tmp/known"
cd "$dir"
find . -name 'signalferry-*.dump' -type f | sed 's|^\./||' | sort > "$tmp/all"
grep -vxF -f "$tmp/known" "$tmp/all" > "$tmp/new" || [ $? = 1 ]

: > "$tmp/SHA256SUMS"
while read -r name; do
    sum=$(sha256sum < "$name")
    echo "${sum%% *}  $name" >> "$tmp/SHA256SUMS"
done < "$tmp/new"
# the sums come last: if they arrive, everything has
tar -cf - -T "$tmp/new" -C "$tmp" SHA256SUMS
