#!/usr/bin/env bash
# One-time set-up of the cloud copy on an Ubuntu 24.04 server, beside whatever runs there already. Run it as root from
# this folder. It can be run again: secrets, data and the certificate stay; scripts, unit and limits are refreshed.
#   bash setup-server.sh <domain> <workspace> ["<public key for GitHub's deployments>"]
#   for example  bash setup-server.sh cloud.example.com dev "ssh-ed25519 AAAA... cloud-copy-deploy"
# It prints no secrets. It changes no firewall rule, no other nginx site and no other database.
HERE="$(cd "$(dirname "$0")" && pwd)"
. "$HERE/bin/common.sh"
need_root
DOMAIN="${1:-}"; WORKSPACE="${2:-}"; PUBKEY="${3:-}"
[[ "$DOMAIN" =~ ^[a-z0-9-]+(\.[a-z0-9-]+)+$ ]] && [[ "$WORKSPACE" =~ ^[a-z][a-z0-9-]{1,38}[a-z0-9]$ ]] || { bad 'Usage: setup-server.sh <domain> <workspace> ["<public key>"]'; exit 1; }
if [ -n "$PUBKEY" ]; then [[ "$PUBKEY" =~ ^ssh-ed25519\ [A-Za-z0-9+/=]+(\ [A-Za-z0-9._@-]+)?$ ]] || { bad "The public key is one line starting with ssh-ed25519."; exit 1; }; fi
export DEBIAN_FRONTEND=noninteractive

say "Programs: Java 21, PostgreSQL, unzip"
apt-get update -qq
apt-get install -y -qq openjdk-21-jre-headless postgresql unzip curl openssl nginx > /dev/null
# named, because another Java may be this computer's default
JAVA21="$(ls -d /usr/lib/jvm/java-21-openjdk-* | head -n 1)"; [ -x "$JAVA21/bin/java" ] || { bad "Java 21 was not installed."; exit 1; }
systemctl enable --now postgresql > /dev/null 2>&1 || true

say "Users"
id ooa-product > /dev/null 2>&1 || useradd --system --home-dir "$BASE/data" --no-create-home --shell /usr/sbin/nologin ooa-product
id ooa-cloud-deploy > /dev/null 2>&1 || useradd --system --create-home --home-dir /var/lib/ooa-cloud-deploy --shell /bin/bash ooa-cloud-deploy

say "Folders and scripts"
install -d -m 755 "$BASE" "$BASE/bin" "$BASE/releases" "$BASE/holding"
install -d -m 700 "$BASE/shared" "$BASE/backups"
install -d -m 700 -o ooa-product -g ooa-product "$BASE/data"
install -d -m 700 -o ooa-cloud-deploy -g ooa-cloud-deploy "$BASE/incoming"
install -m 755 "$HERE"/bin/*.sh "$BASE/bin/"
install -m 644 "$HERE/updating.html" "$BASE/holding/__updating.html"

say "Database"
if [ ! -f "$ENVFILE" ]; then
  umask 077
  DBPASS="$(openssl rand -hex 24)"
  TOKEN="ooaop_$(openssl rand -hex 32)"
  printf '%s' "$TOKEN" > "$BASE/shared/operator-token"
  cat > "$ENVFILE.new" <<CONF
# Settings of the cloud copy. Root only. Never commit it.
# OOA_MASTER_KEY encrypts every workspace's stored passwords: without it they are lost. Keep a copy in the password manager.
OOA_MASTER_KEY=$(openssl rand -base64 32)
OOA_REGION=cloud
OOA_DOMAIN=$DOMAIN
OOA_DB_URL=jdbc:postgresql://127.0.0.1:5432/$DBNAME
OOA_DB_USER=$DBUSER
OOA_DB_PASSWORD=$DBPASS
OOA_OPERATOR_TOKEN_SHA256=$(printf '%s' "$TOKEN" | sha256sum | cut -d' ' -f1)
OOA_INSTALL_DIR=$BASE/current
JAVA_HOME=$JAVA21
JAVA_OPTS=-Xmx1g -XX:+ExitOnOutOfMemoryError -Djava.awt.headless=true
CONF
  # the password goes in on standard input, so no process list shows it
  if [ "$(sql -c "SELECT COUNT(*) FROM pg_roles WHERE rolname = '$DBUSER'")" = 0 ]; then sql -c "CREATE ROLE $DBUSER LOGIN"; fi
  echo "ALTER ROLE $DBUSER PASSWORD '$DBPASS';" | sql
  mv "$ENVFILE.new" "$ENVFILE"
  umask 022
fi
[ "$(setting OOA_DOMAIN)" = "$DOMAIN" ] || { bad "This server is already set up for $(setting OOA_DOMAIN)."; exit 1; }
if [ "$(sql -c "SELECT COUNT(*) FROM pg_database WHERE datname = '$DBNAME'")" = 0 ]; then (cd / && runuser -u postgres -- createdb -O "$DBUSER" "$DBNAME"); fi
sql -c "REVOKE CONNECT ON DATABASE $DBNAME FROM PUBLIC"

say "Service"
install -m 644 "$HERE/ooa-product.service" /etc/systemd/system/ooa-product.service
systemctl daemon-reload
systemctl enable ooa-product > /dev/null 2>&1

say "GitHub's deployment key: the four commands of ssh-gate.sh and nothing else"
cat > /etc/sudoers.d/ooa-cloud-deploy.new <<CONF
ooa-cloud-deploy ALL=(root) NOPASSWD: $BASE/bin/deploy.sh *, $BASE/bin/rollback.sh ""
CONF
chmod 440 /etc/sudoers.d/ooa-cloud-deploy.new
visudo -cqf /etc/sudoers.d/ooa-cloud-deploy.new && mv /etc/sudoers.d/ooa-cloud-deploy.new /etc/sudoers.d/ooa-cloud-deploy
# root owns the key file, so the account cannot loosen its own rule
install -d -m 755 /var/lib/ooa-cloud-deploy/.ssh
if [ -n "$PUBKEY" ]; then
  echo "restrict,command=\"$BASE/bin/ssh-gate.sh\" $PUBKEY" > /var/lib/ooa-cloud-deploy/.ssh/authorized_keys
  chmod 644 /var/lib/ooa-cloud-deploy/.ssh/authorized_keys
fi

say "Nightly backup at 02:45 (server time)"
echo "45 2 * * * root $BASE/bin/backup.sh nightly >> $BASE/backups/cron.log 2>&1" > /etc/cron.d/ooa-product
chmod 644 /etc/cron.d/ooa-product

say "Web server"
SITE=/etc/nginx/sites-available/ooa-product
if [ ! -f "$SITE" ]; then sed "s/__NAMES__/$WORKSPACE.$DOMAIN/" "$HERE/nginx-cloud-copy.conf" > "$SITE"; fi   # kept once certbot has changed it
ln -sfn "$SITE" /etc/nginx/sites-enabled/ooa-product
nginx -t -q && systemctl reload-or-restart nginx

cat <<DONE

Ready. Next:
  1. DNS: an A record $WORKSPACE.$DOMAIN to this server; then  certbot --nginx -d $WORKSPACE.$DOMAIN
  2. Copy OOA_MASTER_KEY ($ENVFILE) and $BASE/shared/operator-token into the password manager.
  3. Run the first deployment from GitHub, then  $BASE/bin/create-workspace.sh $WORKSPACE "Company"
DONE
