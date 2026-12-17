#!/usr/bin/env bash
# CI on a throwaway Ubuntu machine (cloud-scripts.yml): Document Automation in the cloud set-up (docflow.sh).
# Never run it on a real server: it sets up the 'dev' environment in test mode with Document Automation switched on.
#   sudo scenario-docflow.sh ZIP     ZIP: a customer zip or setup package of the product
# Checks: set-up with DocFlow, the pinned version comes with the first deploy, it answers only on 127.0.0.1 and only
# with its token, the product finds it, a document read for one workspace stays apart from another, backup and
# restore bring its data back, a broken product update is undone with DocFlow still healthy, its outgoing traffic.
set -euo pipefail
[[ $EUID -eq 0 ]] || { echo "run as root on a throwaway machine" >&2; exit 1; }
zip="$(readlink -f "$1")"
cloud="$(cd "$(dirname "$(readlink -f "$0")")/.." && pwd)"
lib=/usr/local/lib/ooa-cloud
A=m-aaaaaaaaaaa1 B=m-bbbbbbbbbbb2
work="$(mktemp -d)"
checks=0
pinned="$(sed -n 's/^pinned=//p' "$cloud/../../modules/document-automation/src/main/resources/docflow-compat.properties" | tr -d '\r ')"

# a failing command shows as an annotation on the run, readable without signing in to see the log
trap 'echo "::error::scenario-docflow.sh line $LINENO failed: $BASH_COMMAND"' ERR
group() { echo "::group::$*"; }
endgroup() { echo "::endgroup::"; }
fail() { echo "::error::FAILED: $*"; exit 1; }
ok() { checks=$((checks + 1)); echo "  ok: $*"; }
same() { [[ "$1" == "$2" ]] || fail "$3: expected '$2', got '$1'"; ok "$3"; }
gate() { sudo -u ooa-deploy env SSH_ORIGINAL_COMMAND="$*" sudo -n "$lib/gate.sh"; }
current() { gate "current dev"; }
upload() { local sum; sum="$(sha256sum "$2" | cut -d' ' -f1)"; gate "upload dev $1 $sum" < "$2"; }
token() { sed -n 's/^DOCAUTO_API_TOKEN=//p' /etc/ooa-cloud/dev/docflow.env; }
# DocFlow's API as the product calls it: the service token and the workspace
api() { local tenant="$1"; shift; curl -s --max-time 300 -H "Authorization: Bearer $(token)" -H "X-OOA-Tenant: $tenant" "$@"; }
documents() { api "$1" http://127.0.0.1:8085/api/docs/v1/documents | jq 'if type == "array" then length else ((.documents // .items // []) | length) end'; }
read_one() {
    local code
    code="$(api "$1" -o "$work/read.json" -w '%{http_code}' -F "file=@$sample" "http://127.0.0.1:8085/api/docs/v1/documents?wait=true")"
    [[ "$code" == 200 || "$code" == 202 ]] || fail "DocFlow did not take a document for $1: HTTP $code $(head -c 300 "$work/read.json")"
}
[[ -n "$pinned" ]] || fail "no pinned DocFlow version in docflow-compat.properties"

group "Set-up with Document Automation"
OOA_TEST_DOCFLOW=on bash "$cloud/setup.sh" dev --test
same "$(systemctl is-enabled ooa-docflow-dev)" enabled "DocFlow's service is set up"
same "$(stat -c %a /etc/ooa-cloud/dev/docflow.env)" 600 "its secrets are root only"
grep -qx 'OOA_DOCFLOW_URL=http://127.0.0.1:8085' /etc/ooa-cloud/dev/docflow-link.env || fail "the product's link to DocFlow"
ok "the product is told where DocFlow is"
nft list table inet ooa_cloud_dev | grep -q '8085' || fail "the product may not reach DocFlow's port"
ok "the product may reach DocFlow"
OOA_TEST_DOCFLOW=on bash "$cloud/setup.sh" dev --test > /dev/null
ok "a second set-up runs through"
endgroup

group "The first deploy brings DocFlow $pinned"
upload "$A" "$zip"
gate "deploy dev $A"
same "$(current)" "$A" "the first release is live"
same "$("$lib/docflow.sh" dev wanted /srv/ooa-cloud/dev/current)" "$pinned" "the release pins DocFlow $pinned"
same "$(curl -s http://127.0.0.1:8085/ | jq -r .version)" "$pinned" "DocFlow $pinned answers"
ss -ltnH 'sport = :8085' | grep -q '127.0.0.1:8085' || fail "DocFlow does not listen on 127.0.0.1"
if ss -ltnH 'sport = :8085' | grep -qv '127.0.0.1:8085'; then fail "DocFlow listens on more than 127.0.0.1"; fi
ok "DocFlow listens only on 127.0.0.1"
same "$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8085/api/docs/v1/documents)" 401 "DocFlow refuses a call without its token"
pid="$(systemctl show -p MainPID --value ooa-cloud-dev)"
tr '\0' '\n' < "/proc/$pid/environ" | grep -qx 'OOA_DOCFLOW_URL=http://127.0.0.1:8085' || fail "the product does not know DocFlow's address"
ok "the product runs with DocFlow's address"
same "$(runuser -u ooa-dev -- curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8085/health)" 200 "the product's user reaches DocFlow"
gate "status dev" | grep -q "Document Automation (DocFlow): version $pinned" || fail "the status report does not show DocFlow"
ok "the status report shows DocFlow"
endgroup

group "A document read for one workspace stays apart from another"
"$lib/workspace.sh" dev create owner "Owner Test"
sample="/srv/ooa-cloud/dev/docflow/current/src/samples/invoice_digital.pdf"
[[ -f "$sample" ]] || fail "no sample invoice in DocFlow $pinned"
read_one owner
same "$(documents owner)" 1 "owner has its document"
same "$(documents someoneelse)" 0 "another workspace does not see it"
endgroup

group "Backup and restore bring DocFlow's data back"
saved="$("$lib/backup.sh" dev now | sed -n 's|.*backups/||p')"
[[ -n "$saved" ]] || fail "no backup name"
for f in docflow.dump docflow-data.tar.gz docflow.version; do
    [[ -s "/srv/ooa-cloud/dev/backups/$saved/$f" ]] || fail "the backup has no $f"
done
ok "the backup holds DocFlow's database, files and version"
read_one owner
same "$(documents owner)" 2 "a second document"
"$lib/backup.sh" dev restore "$saved" --yes
same "$(documents owner)" 1 "the restore brings DocFlow's data back"
same "$(curl -s http://127.0.0.1:8085/ | jq -r .version)" "$pinned" "the same DocFlow version after the restore"
endgroup

group "A broken product update is undone, DocFlow with it"
mkdir "$work/broken"
(cd "$work/broken" && unzip -q "$zip")
top="$(find "$work/broken" -mindepth 1 -maxdepth 1 -type d)"
printf '#!/bin/sh\necho "broken on purpose" >&2\nexit 1\n' > "$top/bin/ooa"
(cd "$work/broken" && zip -qr "$work/broken.zip" "$(basename "$top")")
upload "$B" "$work/broken.zip"
rc=0; gate "deploy dev $B" || rc=$?
same "$rc" 3 "the broken update reports it was undone"
same "$(current)" "$A" "the old release is live again"
"$lib/docflow.sh" dev check > /dev/null || fail "DocFlow is not healthy after the undo"
ok "DocFlow is healthy after the undo"
same "$(documents owner)" 1 "DocFlow's data is as before the update"
endgroup

group "DocFlow's outgoing traffic"
if runuser -u ooa-docflow-dev -- timeout 5 bash -c 'exec 3<>/dev/tcp/169.254.169.254/80' 2> /dev/null; then fail "DocFlow reached the cloud metadata address"; fi
ok "cloud metadata address refused"
if runuser -u ooa-docflow-dev -- timeout 5 bash -c 'exec 3<>/dev/tcp/10.10.10.10/80' 2> /dev/null; then fail "DocFlow reached a private address"; fi
ok "private address refused"
runuser -u ooa-docflow-dev -- timeout 5 bash -c 'exec 3<>/dev/tcp/127.0.0.1/5432' || fail "DocFlow cannot reach its database"
ok "its database is reachable"
endgroup

echo "All $checks Document Automation checks passed."
rm -rf "$work"
