#!/usr/bin/env bash
# Sets up (or brings up to date) one environment of our hosted One CommandCenter on an Ubuntu server (README.md).
# As root, from a copy of platform/deploy/cloud:
#   setup.sh ENV [--deploy-key-file FILE] [--test]
# Safe to run again: it never replaces secrets, data or releases, only programs, settings and these scripts.
#   --deploy-key-file FILE   the public half of the deployment key (GitHub Actions); it may only run gate.sh
#   --test                   a throwaway test server (CI): workspaces at NAME.ENV.cloud.test over plain HTTP, no certificates;
#                            Document Automation only when OOA_TEST_DOCFLOW=on, OneChat when OOA_TEST_ONECHAT=on
set -euo pipefail
src="$(dirname "$(readlink -f "$0")")"
# shellcheck source=lib.sh
. "$src/lib.sh"

need_root
cd /
[[ $# -ge 1 ]] || die "usage: setup.sh ENV [--deploy-key-file FILE] [--test]"
env="$1"
shift
test_mode=0
key_file=""
while (( $# )); do
    case "$1" in
        --test) test_mode=1 ;;
        --deploy-key-file) [[ $# -ge 2 ]] || die "--deploy-key-file needs a file"; key_file="$2"; shift ;;
        *) die "unknown option $1" ;;
    esac
    shift
done
os_id="$(. /etc/os-release && echo "${ID:-}")"
[[ "$os_id" == ubuntu || "$os_id" == debian ]] || die "this set-up is written for Ubuntu (found '$os_id')"

if (( test_mode )); then
    install -d -m 700 "/etc/ooa-cloud/$env"
    printf 'OOA_TEST_MODE=1\nOOA_DOMAIN=%s.cloud.test\nOOA_DOCFLOW=%s\nOOA_ONECHAT=%s\n' "$env" "${OOA_TEST_DOCFLOW:-off}" "${OOA_TEST_ONECHAT:-off}" > "/etc/ooa-cloud/$env/settings.env"
fi
load_env "$env"
DEPLOY_USER=ooa-deploy

# ---- 1. programs ---------------------------------------------------------------------------------------------------
say "1/10 programs: Java 21, PostgreSQL, nginx, nftables"
missing=()
for p in openjdk-21-jre-headless postgresql nftables unzip jq curl; do dpkg -s "$p" > /dev/null 2>&1 || missing+=("$p"); done
command -v nginx > /dev/null || missing+=(nginx)
if (( ! test_mode )); then command -v certbot > /dev/null || missing+=(certbot); fi
if (( ${#missing[@]} )); then
    export DEBIAN_FRONTEND=noninteractive
    apt-get update -q
    apt-get install -y -q "${missing[@]}"
fi
systemctl enable --now postgresql > /dev/null
systemctl enable --now nginx > /dev/null
jdks=(/usr/lib/jvm/java-21-openjdk-*)
[[ -x "${jdks[0]}/bin/java" ]] || die "Java 21 was not found in /usr/lib/jvm"
T_JAVA_HOME="${jdks[0]}"

# ---- 2. users ------------------------------------------------------------------------------------------------------
say "2/10 users: $OOA_USER runs the program, $DEPLOY_USER may only start gate.sh"
id -u "$OOA_USER" > /dev/null 2>&1 || useradd --system --user-group --home-dir "$OOA_DATA" --no-create-home --shell /usr/sbin/nologin "$OOA_USER"
if ! id -u "$DEPLOY_USER" > /dev/null 2>&1; then
    useradd --system --user-group --create-home --home-dir "/home/$DEPLOY_USER" --shell /bin/sh "$DEPLOY_USER"
    usermod -p '*' "$DEPLOY_USER"   # no password at all, so only its key signs in
fi

# ---- 3. folders ----------------------------------------------------------------------------------------------------
say "3/10 folders under $OOA_ROOT"
install -d -m 755 -o root -g root /srv/ooa-cloud "$OOA_ROOT" "$OOA_RELEASES" "$OOA_ROOT/www" /var/www/ooa-cloud-acme "$OOA_NGINX_DIR"
install -d -m 700 -o root -g root /etc/ooa-cloud "$OOA_ETC" "$OOA_BACKUPS" "$OOA_INCOMING"
chmod 755 /etc/ooa-cloud
install -d -m 750 -o "$OOA_USER" -g "$OOA_USER" "$OOA_DATA" "$OOA_DATA/config"
install -m 644 "$src/templates/holding.html" "$OOA_ROOT/www/ooa-cloud-holding.html"
touch "$OOA_DEPLOY_LOG"

# ---- 4. these scripts ----------------------------------------------------------------------------------------------
say "4/10 scripts to $OOA_INSTALLED_LIB"
if [[ "$src" != "$OOA_INSTALLED_LIB" ]]; then
    rm -rf "$OOA_INSTALLED_LIB.new"
    install -d -m 755 "$OOA_INSTALLED_LIB.new"
    cp -r "$src/lib.sh" "$src/setup.sh" "$src/release.sh" "$src/backup.sh" "$src/workspace.sh" "$src/gate.sh" "$src/docflow.sh" "$src/onechat.sh" \
          "$src/README.md" "$src/env" "$src/templates" "$OOA_INSTALLED_LIB.new/"
    chown -R root:root "$OOA_INSTALLED_LIB.new"
    chmod -R u=rwX,go=rX "$OOA_INSTALLED_LIB.new"
    chmod 755 "$OOA_INSTALLED_LIB.new"/*.sh
    rm -rf "$OOA_INSTALLED_LIB.old"
    if [[ -d "$OOA_INSTALLED_LIB" ]]; then mv "$OOA_INSTALLED_LIB" "$OOA_INSTALLED_LIB.old"; fi
    mv "$OOA_INSTALLED_LIB.new" "$OOA_INSTALLED_LIB"
    rm -rf "$OOA_INSTALLED_LIB.old"
fi
T_LIB="$OOA_INSTALLED_LIB"

# ---- 5. secrets (made once, never shown here) ----------------------------------------------------------------------
say "5/10 secrets in $OOA_ETC (root only)"
new_master=0
umask 077
if [[ ! -f "$OOA_ETC/ooa.env" ]]; then
    printf 'OOA_MASTER_KEY=%s\nOOA_DB_PASSWORD=%s\n' "$(openssl rand -base64 32)" "$(openssl rand -hex 24)" > "$OOA_ETC/ooa.env"
    new_master=1
fi
if [[ ! -f "$OOA_ETC/operator-token" ]]; then
    printf 'ooaop_%s' "$(openssl rand -base64 32 | tr '+/' '-_' | tr -d '=\n')" > "$OOA_ETC/operator-token"
fi
umask 022
chmod 600 "$OOA_ETC/ooa.env" "$OOA_ETC/operator-token"
token_sha="$(sha256sum < "$OOA_ETC/operator-token" | cut -d' ' -f1)"
db_pw="$(sed -n 's/^OOA_DB_PASSWORD=//p' "$OOA_ETC/ooa.env")"
[[ "$db_pw" =~ ^[0-9a-f]{48}$ ]] || die "OOA_DB_PASSWORD in $OOA_ETC/ooa.env is not what setup.sh writes"

# ---- 6. database ---------------------------------------------------------------------------------------------------
say "6/10 PostgreSQL: role and database $OOA_DB"
runuser -u postgres -- psql -q -v ON_ERROR_STOP=1 <<SQL
DO \$\$ BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = '$OOA_DB') THEN CREATE ROLE $OOA_DB LOGIN; END IF;
END \$\$;
ALTER ROLE $OOA_DB WITH LOGIN PASSWORD '$db_pw';
SQL
unset db_pw
if [[ "$(runuser -u postgres -- psql -tAc "SELECT 1 FROM pg_database WHERE datname = '$OOA_DB'")" != 1 ]]; then
    runuser -u postgres -- createdb -O "$OOA_DB" "$OOA_DB"
fi

# ---- 7. region settings (no secrets: only the names of the variables that hold them) -------------------------------
say "7/10 region '$OOA_REGION', workspaces at NAME.$OOA_DOMAIN"
cat > "$OOA_DATA/config/ooa-region.properties" <<EOF
# Written by platform/deploy/cloud/setup.sh; run it again instead of changing this file.
region=$OOA_REGION
domain=$OOA_DOMAIN
db.url=jdbc:postgresql://127.0.0.1:5432/$OOA_DB
db.user=$OOA_DB
db.password_env=OOA_DB_PASSWORD
operator.token_sha256=$token_sha
serverless=false
EOF
chown root:"$OOA_USER" "$OOA_DATA/config/ooa-region.properties"
chmod 640 "$OOA_DATA/config/ooa-region.properties"

# ---- 8. service, nightly backup, outgoing-traffic rules ------------------------------------------------------------
say "8/10 systemd service $OOA_SERVICE and its nightly backup"
T_ENV="$OOA_ENV"; T_ROOT="$OOA_ROOT"; T_ETC="$OOA_ETC"; T_USER="$OOA_USER"; T_PORT="$OOA_PORT"; T_DOMAIN="$OOA_DOMAIN"
T_HEAP="$OOA_HEAP"; T_MEMORY_MAX="$OOA_MEMORY_MAX"; T_CPU_QUOTA="$OOA_CPU_QUOTA"; T_BACKUP_AT="$OOA_BACKUP_AT"
T_UID="$(id -u "$OOA_USER")"; T_NGINX_DIR="$OOA_NGINX_DIR"; T_DEPLOY_USER="$DEPLOY_USER"
# local ports the program may reach: its database, itself and, when switched on, Document Automation and OneChat
T_LOCAL_PORTS="5432, $OOA_PORT"
if docflow_on; then T_LOCAL_PORTS+=", $OOA_DOCFLOW_PORT"; fi
if onechat_on; then T_LOCAL_PORTS+=", $OOA_ONECHAT_PORT"; fi
unit="/etc/systemd/system/$OOA_SERVICE.service"
old_unit="$(cat "$unit" 2> /dev/null || true)"
render "$src/templates/ooa-cloud.service" T_ENV T_DOMAIN T_USER T_ETC T_JAVA_HOME T_HEAP T_ROOT T_PORT T_MEMORY_MAX T_CPU_QUOTA > "$unit"
render "$src/templates/ooa-cloud-backup.service" T_ENV T_LIB > "/etc/systemd/system/$OOA_SERVICE-backup.service"
render "$src/templates/ooa-cloud-backup.timer" T_ENV T_BACKUP_AT > "/etc/systemd/system/$OOA_SERVICE-backup.timer"
render "$src/templates/egress.nft" T_ENV T_USER T_UID T_LOCAL_PORTS > "$OOA_ETC/egress.nft"
chmod 600 "$OOA_ETC/egress.nft"
nft -f "$OOA_ETC/egress.nft"
systemctl daemon-reload
systemctl enable "$OOA_SERVICE" > /dev/null 2>&1
systemctl enable --now "$OOA_SERVICE-backup.timer" > /dev/null 2>&1
if [[ -n "$(current_id)" && "$old_unit" != "$(cat "$unit")" ]] && systemctl is-active --quiet "$OOA_SERVICE"; then
    say "   the service settings changed: restarting it"
    systemctl restart "$OOA_SERVICE"
    check_health 300 || say "   WARNING: not healthy after the restart; see journalctl -u $OOA_SERVICE"
fi

# ---- 9. nginx and the deployment key -------------------------------------------------------------------------------
say "9/10 nginx site and the deployment key"
sites=/etc/nginx/sites-enabled
[[ -d "$sites" ]] || sites=/etc/nginx/conf.d
render "$src/templates/nginx-snippet.conf" T_ENV T_ROOT T_PORT > "/etc/nginx/snippets/ooa-cloud-$OOA_ENV.conf"
if [[ "$sites" == /etc/nginx/sites-enabled ]]; then
    render "$src/templates/nginx-site.conf" T_ENV T_DOMAIN T_NGINX_DIR > "/etc/nginx/sites-available/ooa-cloud-$OOA_ENV.conf"
    ln -sfn "/etc/nginx/sites-available/ooa-cloud-$OOA_ENV.conf" "$sites/ooa-cloud-$OOA_ENV.conf"
else
    render "$src/templates/nginx-site.conf" T_ENV T_DOMAIN T_NGINX_DIR > "$sites/ooa-cloud-$OOA_ENV.conf"
fi
nginx -t -q || die "nginx refused the new site; nothing was reloaded"
systemctl reload nginx

sudoers_tmp="$(mktemp)"
render "$src/templates/sudoers" T_LIB T_DEPLOY_USER > "$sudoers_tmp"
visudo -cqf "$sudoers_tmp" || { rm -f "$sudoers_tmp"; die "the sudoers rule did not pass visudo"; }
install -m 440 -o root -g root "$sudoers_tmp" /etc/sudoers.d/ooa-cloud-deploy
rm -f "$sudoers_tmp"
if [[ -n "$key_file" ]]; then
    key="$(head -n 1 "$key_file")"
    [[ "$key" =~ ^ssh-ed25519\ [A-Za-z0-9+/=]+(\ .*)?$ ]] || die "$key_file is not one ssh-ed25519 public key"
    install -d -m 700 -o "$DEPLOY_USER" -g "$DEPLOY_USER" "/home/$DEPLOY_USER/.ssh"
    printf 'restrict,command="sudo -n %s/gate.sh" %s\n' "$T_LIB" "$key" > "/home/$DEPLOY_USER/.ssh/authorized_keys"
    chown "$DEPLOY_USER:$DEPLOY_USER" "/home/$DEPLOY_USER/.ssh/authorized_keys"
    chmod 600 "/home/$DEPLOY_USER/.ssh/authorized_keys"
    say "   deployment key installed for $DEPLOY_USER"
fi
if command -v sshd > /dev/null && sshd -T 2> /dev/null | grep -qiE '^(allowusers|allowgroups) '; then
    say "   NOTE: sshd limits who may sign in (AllowUsers/AllowGroups): add $DEPLOY_USER there, or deployments cannot connect"
fi

echo
say "Set-up of '$OOA_ENV' done. Live release: $(current_id || true)"
echo "  Next: GitHub Actions uploads a release (deploy-cloud.yml), or by hand: release.sh $OOA_ENV install ZIP m-<12 hex>; release.sh $OOA_ENV deploy m-<12 hex>"
echo "  Then: workspace.sh $OOA_ENV create NAME \"Company name\""
# ---- 10. Document Automation (only when switched on) --------------------------------------------------------------
if docflow_on; then
    say "10/10 Document Automation"
    "$T_LIB/docflow.sh" "$OOA_ENV" setup
else
    say "10/10 Document Automation: switched off (OOA_DOCFLOW=on switches it on)"
fi
# ---- 10b. OneChat's model (only when switched on; its pack is installed by hand) ------------------------------------
if onechat_on; then
    say "10b OneChat model"
    "$T_LIB/onechat.sh" "$OOA_ENV" setup
else
    say "10b OneChat model: switched off (OOA_ONECHAT=on switches it on)"
fi

if (( new_master )); then
    echo
    echo "  IMPORTANT: a new vault master key was made. Copy the OOA_MASTER_KEY line into the password manager now:"
    echo "    sudo grep OOA_MASTER_KEY $OOA_ETC/ooa.env"
    echo "  Without it, stored passwords in every workspace cannot be recovered after a server loss."
fi
