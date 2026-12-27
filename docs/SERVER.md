# A server on the internet

You need

- a server with Ubuntu 24.04 or newer, 2 cores, 4 GB of memory and 40 GB of disk, x86 or ARM. 1 GB of memory and 30 GB of
  disk are enough to show it to people: the script then adds swap space and makes
  [everything smaller](../docker-compose.small.yml)
- a domain, for example `hooks.example.com`, whose A record is the address of the server. If the server has an IPv6 address
  too, add it as AAAA

Some hosts, for example Azure and Oracle, also close ports in their own panel. Open 80 and 443 there for everybody.

Then, as root on the server (`sudo -i` if you sign in as somebody else):

```bash
git clone https://github.com/TodosievNikolay/signalferry.git /opt/signalferry
/opt/signalferry/scripts/setup-server.sh hooks.example.com
```

[The script](../scripts/setup-server.sh) installs Docker, creates the secrets, fetches the program, starts everything, and adds
a backup every night and security updates every day. [Caddy](https://caddyserver.com) gets a certificate as soon as the domain leads to the
server.

**Copy `/opt/signalferry/.env` to a safe place outside of the server.** It contains the master key. Without it, no backup is
of any use.

If you sign in to the server with a key, switch off passwords for SSH. Keep the open connection until you have tried a new one:

```bash
echo 'PasswordAuthentication no' > /etc/ssh/sshd_config.d/00-keys-only.conf && systemctl reload ssh
```

## The first people

`/admin` is closed from outside, even for those who have the token. It works on the server itself:

```bash
cd /opt/signalferry
TOKEN=$(grep '^SIGNALFERRY_ADMIN_TOKEN=' .env | cut -d= -f2-)
curl -s localhost:8086/admin/tenants -H "Authorization: Bearer $TOKEN" \
     -H 'Content-Type: application/json' -d '{"name": "Fjord Commerce"}'
# with the id from the answer; it returns a link with which the first owner chooses a password
curl -s localhost:8086/admin/tenants/$TENANT_ID/invitations -H "Authorization: Bearer $TOKEN" \
     -H 'Content-Type: application/json' -d '{"email": "you@example.com"}'
```

Settings such as the mail server and `SPRING_PROFILES_ACTIVE=hosted` for [plans](../README.md#plans-for-paying-customers) are
described in [.env.example](../.env.example). Add them to `.env`, then run `docker compose up -d`.

## Mail

SignalFerry sends invitations, links for a new password and warnings about endpoints through any mail service with SMTP. The
service shows records (SPF and DKIM) for the DNS of your domain. Without them the emails end up in spam. Then add this to
`.env` and run `docker compose up -d`:

```
SIGNALFERRY_SMTP_HOST=smtp.example.net
SIGNALFERRY_SMTP_USER=...
SIGNALFERRY_SMTP_PASSWORD=...
SIGNALFERRY_MAIL_FROM=SignalFerry <hooks@example.com>
```

To try it, ask for a new password on the login page.

## Moving to another domain

First let the new domain lead to the server. Then change `.env` and run `docker compose up -d`:

```
SIGNALFERRY_DOMAIN=hooks.example.com
SIGNALFERRY_OLD_DOMAINS=old.example.com
```

Links to the old name lead to the same page under the new one, and the API answers under both, as long as the old name leads to
the server. Several old names are separated by a comma and a space.

## A start page to show it to people

With `SIGNALFERRY_DEMO=true` the address of your server no longer leads to the login. It opens a page that explains
SignalFerry and lets everybody send a webhook, take the receiver down and watch the event arrive after its repair. The
requests leave the server and come in again through the public address, so it has to be reachable with https. Visitors can
only send to this one receiver, and what they have sent is deleted after an hour.

## Before strangers may sign up

`SIGNALFERRY_SIGNUP` is off, and everybody needs an invitation. Before you change that, think of these:

- Somebody could send many webhooks to a server that is not theirs. SignalFerry does not check who owns an address, and one
  message can go to all endpoints of a customer at once. Keep the limits low.
- You store email addresses of people and payloads of their customers, so you need terms and a privacy policy.
- A mail server is necessary. Otherwise nobody can confirm an address or get a new password.

## Backups on another computer

A backup on the same server is lost together with it. [scripts/fetch-backups.sh](../scripts/fetch-backups.sh) copies the new ones to
the computer on which it runs: your own one, or a second server.

```bash
scripts/fetch-backups.sh root@hooks.example.com ~/signalferry-backups
```

- It compares the checksum of every file, and a broken connection leaves no half backup.
- **It fails if the server has made no backup for 3 days,** so you notice that as well.
- The server cannot change or delete copies that are already there, even if somebody has broken into it.
- Copies are deleted after 30 days, but only while new ones arrive. They contain the payloads of your customers, so use an
  encrypted disk.

Run it every day. On Linux and macOS cron does that, and it sends an email if there is an error:

```
0 12 * * * /home/me/signalferry/scripts/fetch-backups.sh root@hooks.example.com /home/me/signalferry-backups > /dev/null
```

On Windows you need [Git](https://git-scm.com/download/win). This PowerShell command creates a task without a window. If the computer
was off at noon, the task runs later, and if something is wrong, Windows shows a notification:

```powershell
Register-ScheduledTask -TaskName 'SignalFerry backups' `
    -Action (New-ScheduledTaskAction -Execute "$env:ProgramFiles\Git\git-bash.exe" -Argument ('--hide --no-needs-console --no-cd ' +
        '--command=usr\bin\sh.exe C:/signalferry/scripts/fetch-backups.sh root@hooks.example.com C:/signalferry-backups')) `
    -Trigger (New-ScheduledTaskTrigger -Daily -At 12:00) `
    -Settings (New-ScheduledTaskSettingsSet -StartWhenAvailable -RunOnlyIfNetworkAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries)
```

The script needs a key for SSH without a password. On a computer that should not be able to do anything else on the server,
create a new key for this and limit it with this line in `~/.ssh/authorized_keys` on the server:

```
restrict,command="/opt/signalferry/scripts/send-backups.sh" ssh-ed25519 AAAA... backups
```

## Every day

| | |
|---|---|
| Update | `/opt/signalferry/scripts/update.sh`, see [below](#updates) |
| Restore a backup | See [Backups](../README.md#backups) |
| Logs | `docker compose logs --since 1h signalferry` |
| No certificate | `docker compose logs caddy`. Usually the domain does not lead to the server yet, or a firewall closes port 80 or 443 |
| Use `/admin` from your own computer | `ssh -L 8086:localhost:8086 root@hooks.example.com`, then it is at `localhost:8086` there as well |

## Updates

```bash
/opt/signalferry/scripts/update.sh
```

The [script](../scripts/update.sh) fetches the newest version, makes a backup and starts it. The program comes finished from
`ghcr.io/todosievnikolay/signalferry`, for x86 and ARM. GitHub publishes it there after every change on `main` for which all
tests have succeeded. If it is not there yet, the script says so and changes nothing.

It also fetches repairs for PostgreSQL and Caddy, which nobody else does: Ubuntu's own updates do not reach into containers.
So run it once a month as well, even if you do not need anything new from SignalFerry. The main versions stay the same.

While the new version starts, requests wait: usually for some seconds, on a server with 1 GB of memory for about 10, rarely up to 20.
Very rarely, one that could happen twice gets a `502` instead, for example a message without an `Idempotency-Key`. If there is
a new Caddy, which is the case about once a month, nobody gets in for about a second while it starts.

Some updates of Ubuntu, for example of its kernel, only count after a restart of the computer. The script says so at the end.
Then run `reboot` when it suits you: everything starts by itself again, but for about a minute nobody gets an answer.

The version before stays on the server. The script shows how to go back to it if the new one does not start. What the new one
has changed in the database stays as it is; the backup is from before.

If you have changed the source yourself, build it with `docker compose up -d --build`. Do not do that on a small server that
people use: it can take all of the memory, and then nobody gets an answer until it has ended.

Open to the internet are the ports 80 and 443 and whatever the server had open before, usually 22 for SSH.
