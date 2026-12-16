#!/usr/bin/env bash
# Tries every cloud script end to end on a THROWAWAY Ubuntu machine (CI: .github/workflows/cloud-scripts.yml).
# Never run it on a real server: it sets up the 'dev' environment in test mode and removes workspaces.
#   sudo scenario.sh ZIP     ZIP: a customer zip or setup package of the product
# Checks: set-up twice, the deployment key's gate (and what it refuses), a first deploy, two workspaces through nginx,
# the one-time password kept for the owner, a broken update that is undone, a good update, a backup and restore,
# a rollback, a branch try-out and back, a master release ending a try-out, the nightly backup, the holding page,
# the outgoing-traffic rules and the status report.
set -euo pipefail
[[ $EUID -eq 0 ]] || { echo "run as root on a throwaway machine" >&2; exit 1; }
zip="$(readlink -f "$1")"
cloud="$(cd "$(dirname "$(readlink -f "$0")")/.." && pwd)"
lib=/usr/local/lib/ooa-cloud
domain=dev.cloud.test
A=m-aaaaaaaaaaa1 B=m-bbbbbbbbbbb2 C=m-ccccccccccc3 D=b-ddddddddddd4
work="$(mktemp -d)"
checks=0

# a failing command shows as an annotation on the run, readable without signing in to see the log
trap 'echo "::error::scenario.sh line $LINENO failed: $BASH_COMMAND"' ERR
group() { echo "::group::$*"; }
endgroup() { echo "::endgroup::"; }
fail() { echo "::error::FAILED: $*"; exit 1; }
ok() { checks=$((checks + 1)); echo "  ok: $*"; }
same() { [[ "$1" == "$2" ]] || fail "$3: expected '$2', got '$1'"; ok "$3"; }
# what the deployment key sends, run the way sshd runs its forced command
gate() { sudo -u ooa-deploy env SSH_ORIGINAL_COMMAND="$*" sudo -n "$lib/gate.sh"; }
current() { gate "current dev"; }
upload() { local sum; sum="$(sha256sum "$2" | cut -d' ' -f1)"; gate "upload dev $1 $sum" < "$2"; }
names() { "$lib/workspace.sh" dev list | awk '{print $1}' | sort | tr '\n' ' '; }
via_nginx() { curl -s -o /dev/null -w '%{http_code}' -H "Host: $1.$domain" "http://127.0.0.1$2"; }
# a site just written takes effect once nginx has reloaded: tries for up to 10 s, and says what nginx serves when it fails
site_ready() {
    local code i
    for i in $(seq 1 20); do
        code="$(via_nginx "$1" /api/health/ready)"
        if [[ "$code" == 200 ]]; then ok "$1 is ready through nginx after a restore (try $i)"; return; fi
        sleep 0.5
    done
    fail "$1 is not ready through nginx after a restore: got $code; location $(curl -s -o /dev/null -w '%{redirect_url}' -H "Host: $1.$domain" http://127.0.0.1/api/health/ready);" \
        "sites $(find /etc/nginx/ooa-cloud-dev.d -name '*.conf' -printf '%f ');" \
        "nginx serves $(nginx -T 2>/dev/null | grep -E '^\s*server_name' | tr -s ' ' | tr '\n' ' ');" \
        "direct $(curl -s -o /dev/null -w '%{http_code}' -H "Host: $1.$domain" http://127.0.0.1:8720/api/health/ready)"
}

group "Set-up, twice (the second run changes nothing it should keep)"
ssh-keygen -q -t ed25519 -N '' -C ci-deploy -f "$work/deploy"
bash "$cloud/setup.sh" dev --test --deploy-key-file "$work/deploy.pub"
master_before="$(grep OOA_MASTER_KEY /etc/ooa-cloud/dev/ooa.env)"
bash "$cloud/setup.sh" dev --test
same "$(grep OOA_MASTER_KEY /etc/ooa-cloud/dev/ooa.env)" "$master_before" "the master key survives a second set-up"
grep -q '^restrict,command="sudo -n /usr/local/lib/ooa-cloud/gate.sh" ssh-ed25519 ' /home/ooa-deploy/.ssh/authorized_keys \
    || fail "the deployment key is not limited to the gate"
ok "the deployment key may only run the gate"
same "$(stat -c %a /etc/ooa-cloud/dev)" 700 "secrets folder is root only"
same "$(stat -c %a /etc/ooa-cloud/dev/ooa.env)" 600 "secrets file is root only"
if sudo -u ooa-deploy cat /etc/ooa-cloud/dev/ooa.env > /dev/null 2>&1; then fail "the deployment user can read the secrets"; fi
ok "the deployment user cannot read the secrets"
endgroup

group "The gate refuses everything else"
for bad in "bash -c id" "deploy dev ../../etc" "deploy dev m-zzzzzzzzzzzz" "upload dev $A 1234" "status prod" "rollback dev now" ""; do
    if gate "$bad" > /dev/null 2>&1; then fail "the gate accepted '$bad'"; fi
done
ok "7 wrong requests refused"
if gate "upload dev $A $(printf '0%.0s' {1..64})" < "$zip" > /dev/null 2>&1; then fail "a package with the wrong SHA-256 was accepted"; fi
ok "a package with the wrong SHA-256 is refused"
endgroup

group "First deploy ($A)"
upload "$A" "$zip"
gate "deploy dev $A"
same "$(current)" "$A" "the first release is live"
endgroup

group "Workspaces"
"$lib/workspace.sh" dev create owner "Owner Test"
"$lib/workspace.sh" dev create marker "Marker Ltd" it@marker.example
same "$(names)" "marker owner " "two workspaces"
same "$(via_nginx owner /api/health/ready)" 200 "owner answers through nginx"
same "$(via_nginx owner /api/operator/tenants)" 404 "the operator API is refused through nginx"
curl -s -H "Host: owner.$domain" http://127.0.0.1/robots.txt | grep -q 'Disallow: /' || fail "robots.txt"
curl -sI -H "Host: owner.$domain" http://127.0.0.1/api/health/ready | grep -qi 'x-robots-tag: noindex' || fail "X-Robots-Tag"
ok "search engines are asked not to list it"
same "$(via_nginx nobody /api/health/ready)" 301 "an unknown name is only redirected, never served"
"$lib/workspace.sh" dev show-password owner | tail -n 1 | grep -qE '^.{8,}$' || fail "the one-time password was not kept"
if "$lib/workspace.sh" dev show-password owner > /dev/null 2>&1; then fail "the one-time password was shown twice"; fi
ok "the one-time password is shown once"
endgroup

group "A broken update ($B) is undone"
mkdir "$work/broken"
(cd "$work/broken" && unzip -q "$zip")
top="$(find "$work/broken" -mindepth 1 -maxdepth 1 -type d)"
printf '#!/bin/sh\necho "broken on purpose" >&2\nexit 1\n' > "$top/bin/ooa"
(cd "$work/broken" && zip -qr "$work/broken.zip" "$(basename "$top")")
upload "$B" "$work/broken.zip"
rc=0; gate "deploy dev $B" || rc=$?
same "$rc" 3 "a broken update reports it was undone"
same "$(current)" "$A" "the old release is live again"
same "$(names)" "marker owner " "the workspaces are still there"
same "$(via_nginx marker /api/health/ready)" 200 "marker is ready after the undo"
endgroup

group "A good update ($C)"
upload "$C" "$zip"
gate "deploy dev $C"
same "$(current)" "$C" "the new release is live"
same "$(basename "$(readlink /srv/ooa-cloud/dev/previous)")" "$A" "the one before it is kept"
same "$(names)" "marker owner " "the data came along"
endgroup

group "Backup and restore"
saved="$("$lib/backup.sh" dev now | sed -n 's|.*backups/||p')"
[[ -n "$saved" ]] || fail "no backup name"
"$lib/workspace.sh" dev delete marker --yes
same "$(names)" "owner " "marker deleted"
"$lib/backup.sh" dev restore "$saved" --yes
same "$(names)" "marker owner " "the restore brings marker back"
same "$("$lib/workspace.sh" dev list | awk '$1 == "marker" {print $2}')" active "marker is active after the restore"
[[ -f /etc/nginx/ooa-cloud-dev.d/marker.conf ]] || fail "marker's nginx site is not back after the restore: $(find /etc/nginx/ooa-cloud-dev.d -name '*.conf' -printf '%f ')"
ok "marker's nginx site is back"
site_ready marker
endgroup

group "Rollback by hand"
gate "rollback dev"
same "$(current)" "$A" "rollback goes back to the release before"
same "$(via_nginx owner /api/health/ready)" 200 "owner is ready after the rollback"
endgroup

group "A branch try-out and back to master"
upload "$D" "$zip"
gate "deploy dev $D"
same "$(current)" "$D" "the branch release is live"
"$lib/workspace.sh" dev create branchonly "Only On The Branch"
gate "back-to-master dev"
same "$(current)" "$A" "back to the master release"
same "$(names)" "marker owner " "work done on the branch is gone, as warned"
gate "deploy dev $D"
gate "deploy dev $C"
same "$(current)" "$C" "a master release ends a try-out and goes live"
same "$(names)" "marker owner " "with the data from before the try-out"
endgroup

group "Nightly backup and how many are kept"
systemctl start ooa-cloud-dev-backup.service
same "$(systemctl show -p Result --value ooa-cloud-dev-backup.service)" success "the nightly backup runs"
n="$(find /srv/ooa-cloud/dev/backups -mindepth 1 -maxdepth 1 -type d | wc -l)"
(( n <= 15 )) || fail "too many backups kept: $n"
ok "$n backups kept"
same "$(systemctl is-enabled ooa-cloud-dev-backup.timer)" enabled "the nightly timer is on"
endgroup

group "Holding page while the program restarts"
systemctl stop ooa-cloud-dev
same "$(via_nginx owner /)" 502 "a restart answers 502"
curl -s -H "Host: owner.$domain" http://127.0.0.1/ | grep -q 'is restarting' || fail "the holding page is not shown"
ok "the holding page is shown"
systemctl start ooa-cloud-dev
gate "status dev"
endgroup

group "Outgoing traffic"
if runuser -u ooa-dev -- timeout 5 bash -c 'exec 3<>/dev/tcp/169.254.169.254/80' 2> /dev/null; then fail "the service user reached the cloud metadata address"; fi
ok "cloud metadata address refused"
if runuser -u ooa-dev -- timeout 5 bash -c 'exec 3<>/dev/tcp/10.10.10.10/80' 2> /dev/null; then fail "the service user reached a private address"; fi
ok "private address refused"
runuser -u ooa-dev -- timeout 5 bash -c 'exec 3<>/dev/tcp/127.0.0.1/5432' || fail "the service user cannot reach its database"
ok "its own database is reachable"
endgroup

echo "All $checks checks passed."
rm -rf "$work"
