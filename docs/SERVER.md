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

[The script](../scripts/setup-server.sh) installs Docker, creates the secrets, starts everything, and adds a backup every
night and security updates every day. [Caddy](https://caddyserver.com) gets a certificate as soon as the domain leads to the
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

## Every day

| | |
|---|---|
| Update | `cd /opt/signalferry && scripts/backup.sh && git pull && docker compose up -d --build`. Requests wait for some seconds meanwhile |
| Fetch the backups, on your own computer | `scp -r root@hooks.example.com:/opt/signalferry/backups .` A backup on the same server does not help if the server is lost |
| Restore one | See [Backups](../README.md#backups) |
| Logs | `docker compose logs --since 1h signalferry` |
| No certificate | `docker compose logs caddy`. Usually the domain does not lead to the server yet, or a firewall closes port 80 or 443 |
| Use `/admin` from your own computer | `ssh -L 8086:localhost:8086 root@hooks.example.com`, then it is at `localhost:8086` there as well |

Open to the internet are the ports 80 and 443 and whatever the server had open before, usually 22 for SSH.
