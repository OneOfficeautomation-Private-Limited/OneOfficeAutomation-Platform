#!/usr/bin/env bash
# Tries the cloud copy's scripts on a THROWAWAY Ubuntu 24.04 machine (CI: cloud-copy-test.yml). Never on a real server:
# it sets the machine up, breaks it on purpose and restores it.   Usage (root): test.sh <ooa-setup-*.zip>
set -euo pipefail
[ "${CI:-}" = true ] || [ "${OOA_THROWAWAY:-}" = yes ] || [ "${GITHUB_ACTIONS:-}" = true ] || [ -d /home/runner/work ] || { echo "Only on a throwaway machine (OOA_THROWAWAY=yes)." >&2; exit 1; }
ZIP="$(readlink -f "$1")"; HERE="$(cd "$(dirname "$0")" && pwd)"; BASE=/srv/ooa-product
A=$(printf 'a%.0s' {1..40}); B=$(printf 'b%.0s' {1..40}); C=$(printf 'c%.0s' {1..40})
W="$(mktemp -d)"; chmod 755 "$W"
step() { echo; echo "######## $*"; }
die() { echo "FAILED: $*" >&2; journalctl -u ooa-product -n 60 --no-pager >&2 || true; exit 1; }
same() { [ "$1" = "$2" ] || die "$3: expected '$2', got '$1'"; }
gate() { (cd / && runuser -u ooa-cloud-deploy -- env SSH_ORIGINAL_COMMAND="$1" "$BASE/bin/ssh-gate.sh"); }
send() { gate "upload $1 $(sha256sum "$2" | cut -d' ' -f1)" < "$2"; }
sql() { (cd / && runuser -u postgres -- psql -qAt -v ON_ERROR_STOP=1 -d ooa_product -c "$1"); }
web() { curl -s -m 20 -H "Host: dev.cloud.ooa.test" "$@"; }
code() { web -o /dev/null -w '%{http_code}' "$@"; }
notes() { sql "SELECT COALESCE(string_agg(t, ',' ORDER BY t), '') FROM public.trial_notes"; }

step "The package as it comes from Windows (java.exe, so the server's own Java must be used)"
mkdir "$W/p"; unzip -q "$ZIP" -d "$W/p"; TOP="$(ls "$W/p")"
rm -rf "$W/p/$TOP/runtime"; mkdir -p "$W/p/$TOP/runtime/bin"; echo stand-in > "$W/p/$TOP/runtime/bin/java.exe"
(cd "$W/p" && zip -qr "$W/good.zip" "$TOP")
# a release that changes the database and the data, then does not start
cat > "$W/p/$TOP/bin/ooa" <<'BROKEN'
#!/bin/sh
PGPASSWORD="$OOA_DB_PASSWORD" psql -q -h 127.0.0.1 -U "$OOA_DB_USER" ooa_product -c "INSERT INTO public.trial_notes VALUES ('broken release')"
echo changed > /srv/ooa-product/data/broken-release
exit 1
BROKEN
(cd "$W/p" && zip -qr "$W/broken.zip" "$TOP")
cp -r "$W/p" "$W/v"; touch "$W/v/$TOP/lib/vendor-tools-1.jar"; (cd "$W/v" && zip -qr "$W/vendor.zip" "$TOP")

step "Set up, twice"
ssh-keygen -q -t ed25519 -N "" -C trial -f "$W/key"
bash "$HERE/setup-server.sh" cloud.ooa.test dev "$(cat "$W/key.pub")" > "$W/setup.log" 2>&1 || { cat "$W/setup.log"; die "set-up"; }
FIRST="$(sha256sum "$BASE/shared/product.env")"
bash "$HERE/setup-server.sh" cloud.ooa.test dev > "$W/setup2.log" 2>&1 || { cat "$W/setup2.log"; die "set-up again"; }
same "$(sha256sum "$BASE/shared/product.env")" "$FIRST" "the secrets after running set-up again"
for v in OOA_MASTER_KEY OOA_DB_PASSWORD; do
  S="$(sed -n "s/^$v=//p" "$BASE/shared/product.env")"; [ -n "$S" ] || die "$v is empty"
  if grep -qF "$S" "$W"/setup*.log; then die "set-up printed $v"; fi
done
same "$(stat -c '%U %a' "$BASE/shared/product.env")" "root 600" "who may read the settings"

step "What GitHub's key may not do"
for c in "" "bash" "status; id" "deploy ../../etc" "deploy $A extra" "upload $A nothex" "cat /etc/shadow" "rollback now"; do
  if gate "$c" < /dev/null > /dev/null 2>&1; then die "the key could run: $c"; fi
done
same "$(gate status)" none "nothing is live yet"
if gate "upload $A $(printf '0%.0s' {1..64})" < "$W/good.zip" > /dev/null 2>&1; then die "a package with a wrong checksum was taken"; fi
if gate "rollback" > /dev/null 2>&1; then die "went back with nothing live"; fi
if runuser -u ooa-cloud-deploy -- cat "$BASE/shared/product.env" > /dev/null 2>&1; then die "the deployment account reads the secrets"; fi
if runuser -u ooa-cloud-deploy -- sudo -n id > /dev/null 2>&1; then die "the deployment account is root"; fi
# through SSH itself
systemctl start ssh; ssh-keyscan -t ed25519 127.0.0.1 > "$W/hosts" 2> /dev/null
s() { ssh -i "$W/key" -o IdentitiesOnly=yes -o BatchMode=yes -o UserKnownHostsFile="$W/hosts" ooa-cloud-deploy@127.0.0.1 "$@"; }
same "$(s status)" none "status through SSH"
if s id > /dev/null 2>&1; then die "SSH ran another command"; fi

step "First release"
send "$A" "$W/good.zip"; gate "deploy $A" || die "first release"
same "$(gate status)" "$A" "live"
bash "$BASE/bin/create-workspace.sh" dev "Trial Ltd" | tee "$W/create.log"
PW="$(grep -o 'one-time password  [^ ]*' "$BASE/shared/first-sign-in-dev.txt" | awk '{print $3}')"; [ -n "$PW" ] || die "no one-time password"
if grep -qF "$PW" "$W/create.log"; then die "the one-time password was printed"; fi
same "$(stat -c '%U %a' "$BASE/shared/first-sign-in-dev.txt")" "root 600" "who may read the one-time password"

step "Through the web server"
same "$(code http://127.0.0.1/api/health/ready)" 200 "the workspace"
same "$(code http://127.0.0.1/api/operator/tenants)" 404 "the operator interface from outside"
same "$(curl -s -o /dev/null -w '%{http_code}' -H 'Host: cloud.ooa.test' -H "Authorization: Bearer $(cat $BASE/shared/operator-token)" http://127.0.0.1/api/operator/tenants)" 404 "the operator interface on the region's name"
web -D - -o /dev/null http://127.0.0.1/next/ | grep -qi '^x-robots-tag: noindex' || die "search engines are not asked to stay away"
login() { web -H 'Content-Type: application/json' -d "{\"username\":\"admin\",\"password\":\"$1\"}" http://127.0.0.1/api/auth/login | grep -o '"token":"[^"]*"' | cut -d'"' -f4; }
NEW="Trial-$(openssl rand -hex 8)-Aa1"
T="$(login "$PW")"; [ -n "$T" ] || die "sign-in with the one-time password"
web -f -o /dev/null -H "Authorization: Bearer $T" -H 'Content-Type: application/json' -d "{\"current\":\"$PW\",\"new\":\"$NEW\"}" http://127.0.0.1/api/auth/password || die "new password"
T="$(login "$NEW")"; [ -n "$T" ] || die "sign-in with the new password"
web -H "Authorization: Bearer $T" http://127.0.0.1/api/runner-package/info | tee "$W/info"; grep -q '"available":true' "$W/info" || die "no runner installer"

step "Limits"
same "$(systemctl show -p MemoryMax --value ooa-product)" 2684354560 "memory limit"
same "$(systemctl show -p CPUQuotaPerSecUSec --value ooa-product)" 1s "processor limit"
systemctl show -p IPAddressDeny --value ooa-product | grep -q 10.0.0.0/8 || die "private networks are not blocked"
echo "Memory in use: $(($(systemctl show -p MemoryCurrent --value ooa-product) / 1048576)) MB"

step "A broken release: the old one comes back with its data"
sql "CREATE TABLE public.trial_notes (t TEXT); ALTER TABLE public.trial_notes OWNER TO ooa_product; INSERT INTO public.trial_notes VALUES ('one')"
send "$B" "$W/broken.zip"
if OUT="$(OOA_HEALTH_TRIES=20 bash "$BASE/bin/deploy.sh" "$B" 2>&1)"; then echo "$OUT"; die "the broken release counted as healthy"; fi
echo "$OUT" | grep -v '^ ' | tail -8
same "$(gate status)" "$A" "live after the broken release"
same "$(notes)" "one" "the database after the broken release"
[ ! -e "$BASE/data/broken-release" ] || die "the broken release's data is still there"
[ -n "$(login "$NEW")" ] || die "sign-in after the broken release"

step "A package with vendor files"
send "$B" "$W/vendor.zip"
if gate "deploy $B" > /dev/null 2>&1; then die "vendor files were taken"; fi
same "$(code http://127.0.0.1/api/health/ready)" 200 "still running"

step "A second release, then back, then forward again"
send "$C" "$W/good.zip"; gate "deploy $C" || die "second release"
sql "INSERT INTO public.trial_notes VALUES ('two')"
gate rollback || die "going back"
same "$(gate status)" "$A" "live after going back"; same "$(notes)" "one" "the data after going back"
gate rollback || die "going forward"
same "$(gate status)" "$C" "live after going forward"; same "$(notes)" "one,two" "the data after going forward"

step "Nightly backup"
"$BASE/bin/backup.sh" nightly || die "nightly backup"
N="$(ls -1 "$BASE/backups" | grep -- '-nightly$')"; [ -s "$BASE/backups/$N/database.dump" ] && [ -s "$BASE/backups/$N/data.tgz" ] || die "the nightly backup is incomplete"
same "$(code http://127.0.0.1/api/health/ready)" 200 "running after the backup"

step "The page while it is down"
systemctl stop ooa-product
same "$(code http://127.0.0.1/)" 502 "the answer while it is down"
web http://127.0.0.1/ | grep -q "is being updated" || die "no holding page"
systemctl start ooa-product
echo; echo "Everything passed."
