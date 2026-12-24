#!/bin/sh
# Copies the new backups of a server to this computer, because a backup on the same server is lost together with it.
#
#   scripts/fetch-backups.sh root@hooks.example.com ~/signalferry-backups
#
# Run it every day. It also fails if the server has made no backup for 3 days, so you notice that too. Copies are deleted
# after 30 days, but only while new ones arrive. BACKUP_MAX_AGE_DAYS and BACKUP_KEEP_DAYS change these numbers, and
# BACKUP_COMMAND the place of send-backups.sh on the server. SSH has to work without a password.
set -eu
# a backup contains the payloads of your customers
umask 077

if [ $# -ne 2 ]; then
    echo "usage: $0 <user@server> <folder>" >&2
    exit 2
fi
server=$1
dir=$2
max_age=${BACKUP_MAX_AGE_DAYS:-3}
command=${BACKUP_COMMAND:-/opt/signalferry/scripts/send-backups.sh}

# without a window Windows has no place for the output, and that must not stop the script
say() {
    echo "$1" 2> /dev/null || true
}

copies() {
    find "$dir" -maxdepth 1 -name 'signalferry-*.dump' -type f "$@"
}

newest() {
    copies | sed 's|.*/||' | sort | tail -n 1
}

# fail <what is wrong>: nobody sees the output of a task on Windows, so there it also shows a notification
fail() {
    say "$1" >&2 || true
    if [ ! -t 2 ] && [ "${BACKUP_NOTIFY:-yes}" = yes ] && command -v powershell.exe > /dev/null; then
        MESSAGE=$1 powershell.exe -NoProfile -NonInteractive -Command '
            $manager = [Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = WindowsRuntime]
            $toast = $manager::GetTemplateContent([Windows.UI.Notifications.ToastTemplateType]::ToastText02)
            $text = $toast.GetElementsByTagName("text")
            $text.Item(0).AppendChild($toast.CreateTextNode("SignalFerry backups")) | Out-Null
            $text.Item(1).AppendChild($toast.CreateTextNode($env:MESSAGE)) | Out-Null
            $app = "{1AC14E77-02E7-4E5D-B744-2EB1AE5198B7}\WindowsPowerShell\v1.0\powershell.exe"
            $manager::CreateToastNotifier($app).Show([Windows.UI.Notifications.ToastNotification]::new($toast))' \
            > /dev/null 2>&1 < /dev/null || true
    fi
    exit 1
}

mkdir -p "$dir"
# tar would read the backslashes of a path from Windows as escape characters
dir=$(CDPATH='' cd -- "$dir" && pwd)
# what an interrupted run has left
find "$dir" -maxdepth 1 -name '.incoming.*' -type d -mtime +0 -exec rm -rf {} +
part=$(mktemp -d "$dir/.incoming.XXXXXX")
trap 'rm -rf "$part"' EXIT

# If the connection breaks, the sums at the end of the archive are missing.
copies | sed 's|.*/||' \
    | ssh -o BatchMode=yes -o ConnectTimeout=20 -o ServerAliveInterval=15 "$server" "$command" \
    | tar -xf - -C "$part" || true
if [ ! -f "$part/SHA256SUMS" ]; then
    # A computer without a network is normal. That is worth a message only when the copies get old.
    if copies -mtime -"$max_age" | grep -q .; then
        BACKUP_NOTIFY=no
    fi
    last=$(newest)
    fail "The backups of $server did not arrive. The newest copy here is ${last:-missing}."
fi

new=0
while read -r sum name; do
    case $name in
        signalferry-*[!0-9A-Za-z.-]* | *..*) fail "The server has sent a file with a strange name." ;;
        signalferry-*.dump) ;;
        *) fail "The server has sent a file with a strange name." ;;
    esac
    if [ -L "$part/$name" ] || [ ! -f "$part/$name" ] \
            || [ "$(sha256sum < "$part/$name" | cut -d ' ' -f 1)" != "$sum" ]; then
        fail "$name is damaged. It is fetched again next time."
    fi
    # never replaces a copy that is already here
    [ -e "$dir/$name" ] || mv "$part/$name" "$dir/$name"
    new=$((new + 1))
done < "$part/SHA256SUMS"

last=$(newest)
if ! copies -mtime -"$max_age" | grep -q .; then
    fail "$server has made no backup for $max_age days. The newest one is ${last:-missing}."
fi
copies -mtime +"${BACKUP_KEEP_DAYS:-30}" -exec rm -f {} +
say "$new new, $(copies | wc -l | tr -d ' ') here, the newest is $last"
