#!/usr/bin/env bash
# CI on a throwaway Ubuntu machine (cloud-scripts.yml): OneChat's model server in the cloud set-up (onechat.sh), with a
# stand-in model server (ci/onechat-standin) in place of OneChat's private code and model.
# Never run it on a real server: it sets up the 'dev' environment in test mode with OneChat switched on.
#   sudo scenario-onechat.sh ZIP     ZIP: a customer zip or setup package of the product
# (Output is read whole before grep -q: with pipefail, grep -q leaving early fails the writer with a broken pipe.)
# Checks: set-up without a pack, a pack refused for a wrong SHA-256 or links, a pack taken into use, local only and only
# with its token, the product's user reaches it, a pack that never becomes ready is undone, going back to an older
# pack, backup and restore of its data, a product deploy does not depend on it, no outgoing traffic.
set -euo pipefail
[[ $EUID -eq 0 ]] || { echo "run as root on a throwaway machine" >&2; exit 1; }
zip="$(readlink -f "$1")"
cloud="$(cd "$(dirname "$(readlink -f "$0")")/.." && pwd)"
repo="$(cd "$cloud/../../.." && pwd)"
lib=/usr/local/lib/ooa-cloud
A=m-aaaaaaaaaaa1
work="$(mktemp -d)"
checks=0

trap 'echo "::error::scenario-onechat.sh line $LINENO failed: $BASH_COMMAND"' ERR
group() { echo "::group::$*"; }
endgroup() { echo "::endgroup::"; }
fail() { echo "::error::FAILED: $*"; exit 1; }
ok() { checks=$((checks + 1)); echo "  ok: $*"; }
same() { [[ "$1" == "$2" ]] || fail "$3: expected '$2', got '$1'"; ok "$3"; }
gate() { sudo -u ooa-deploy env SSH_ORIGINAL_COMMAND="$*" sudo -n "$lib/gate.sh"; }
oc() { "$lib/onechat.sh" dev "$@"; }
token() { sed -n 's/^OOA_ASSISTANT_TOKEN=//p' /etc/ooa-cloud/dev/onechat.env; }
code() { curl -s -o /dev/null -w '%{http_code}' --max-time 10 "$@" || true; }
pack_version() { curl -s --max-time 10 http://127.0.0.1:8765/ready | jq -r '.version // empty'; }
ask() { curl -s --max-time 30 -H "Authorization: Bearer $(token)" -H 'Content-Type: application/json' \
    -d '{"model":"ooa-flow-assistant","messages":[{"role":"user","content":"Write a comment"}]}' http://127.0.0.1:8765/v1/chat/completions; }
feedback_lines() { wc -l < /srv/ooa-cloud/dev/onechat/data/feedback.jsonl 2> /dev/null || echo 0; }

# make_pack VERSION [broken]: a stand-in pack laid out as tools/onechat-pack.sh lays out a real one
make_pack() {
    local v="$1" p="$work/pack-$1"
    mkdir -p "$p/onechat/assistant" "$p/model" "$p/platform/contracts"
    cp "$cloud/ci/onechat-standin/app.py" "$p/onechat/assistant/app.py"
    : > "$p/onechat/requirements.txt"
    touch "$p/model/FAKE"
    cp -r "$repo/contracts/flow-schema" "$p/platform/contracts/"
    echo "$v" > "$p/VERSION"
    if [[ "${2:-}" == broken ]]; then touch "$p/onechat/assistant/STANDIN_BROKEN"; fi
    tar -C "$p" -czf "$work/ooa-onechat-$v.tar.gz" .
    echo "$work/ooa-onechat-$v.tar.gz"
}
sum() { sha256sum "$1" | cut -d' ' -f1; }

group "Set-up with OneChat, no pack yet"
OOA_TEST_ONECHAT=on bash "$cloud/setup.sh" dev --test
same "$(systemctl is-enabled ooa-onechat-dev)" enabled "OneChat's service is set up"
same "$(stat -c %a /etc/ooa-cloud/dev/onechat.env)" 600 "its token is root only"
[[ "$(token)" =~ ^[0-9a-f]{64}$ ]] || fail "no token was made"
ok "a token was made"
out="$(nft list table inet ooa_cloud_dev)"
grep -q '8765' <<< "$out" || fail "the product may not reach OneChat's port"
ok "the product may reach OneChat"
out="$(oc status)"
grep -q "OneChat model: pack , service" <<< "$out" || fail "status without a pack: $out"
ok "status says no pack"
if oc check 5 > /dev/null; then fail "check passed with no pack"; fi
ok "check fails with no pack"
OOA_TEST_ONECHAT=on bash "$cloud/setup.sh" dev --test > /dev/null
ok "a second set-up runs through"
endgroup

group "A product deploy does not wait for OneChat"
sum_a="$(sum "$zip")"
gate "upload dev $A $sum_a" < "$zip"
gate "deploy dev $A"
same "$(gate "current dev")" "$A" "the first release is live without a OneChat pack"
endgroup

group "Packs are checked before they are unpacked"
p1="$(make_pack 2026-12-01-s1)"
if oc install "$p1" "$(printf '0%.0s' {1..64})" 2> /dev/null; then fail "a wrong SHA-256 was taken"; fi
ok "a wrong SHA-256 is refused"
mkdir -p "$work/linked/onechat/assistant"
ln -s /etc/shadow "$work/linked/onechat/assistant/app.py"
echo bad > "$work/linked/VERSION"
tar -C "$work/linked" -czf "$work/linked.tar.gz" .
if oc install "$work/linked.tar.gz" "$(sum "$work/linked.tar.gz")" 2> /dev/null; then fail "a pack with a link was taken"; fi
ok "a pack holding a link is refused"
endgroup

group "The first pack is taken into use"
oc install "$p1" "$(sum "$p1")"
same "$(pack_version)" 2026-12-01-s1 "pack 2026-12-01-s1 answers"
ss -ltnH 'sport = :8765' | grep -q '127.0.0.1:8765' || fail "OneChat does not listen on 127.0.0.1"
if ss -ltnH 'sport = :8765' | grep -qv '127.0.0.1:8765'; then fail "OneChat listens on more than 127.0.0.1"; fi
ok "OneChat listens only on 127.0.0.1"
same "$(code http://127.0.0.1:8765/v1/models)" 401 "model calls without the token are refused"
same "$(code -H "Authorization: Bearer $(token)" http://127.0.0.1:8765/v1/models)" 200 "model calls with the token are answered"
ask | jq -e '.choices[0].message.content | fromjson | .steps | length > 0' > /dev/null || fail "no flow came back"
ok "a flow comes back"
same "$(runuser -u ooa-dev -- curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8765/health)" 200 "the product's user reaches OneChat"
out="$(gate "status dev")"
grep -q "OneChat model: pack 2026-12-01-s1" <<< "$out" || fail "the status report does not show OneChat"
ok "the status report shows OneChat"
out="$(oc connection)"
grep -q 'Base URL:  http://127.0.0.1:8765/v1' <<< "$out" || fail "the connection details"
if grep -q "$(token)" <<< "$out"; then fail "the connection details print the token"; fi
ok "the connection details name the token's place, not the token"
endgroup

group "A pack that never becomes ready is undone"
p2="$(make_pack 2026-12-02-broken broken)"
rc=0; OOA_ONECHAT_READY_SECONDS=20 oc install "$p2" "$(sum "$p2")" > /dev/null 2>&1 || rc=$?
[[ "$rc" != 0 ]] || fail "the broken pack was reported as taken"
ok "the broken pack is reported as not taken"
same "$(pack_version)" 2026-12-01-s1 "the pack before it answers again"
endgroup

group "A newer pack, and back to the older one"
p3="$(make_pack 2026-12-03-s2)"
oc install "$p3" "$(sum "$p3")"
same "$(pack_version)" 2026-12-03-s2 "pack 2026-12-03-s2 answers"
oc use 2026-12-01-s1
same "$(pack_version)" 2026-12-01-s1 "back on pack 2026-12-01-s1"
oc use 2026-12-03-s2
endgroup

group "Backup and restore bring OneChat's data back"
ask > /dev/null
same "$(feedback_lines)" 2 "two calls recorded"
saved="$("$lib/backup.sh" dev now | sed -n 's|.*backups/||p')"
[[ -s "/srv/ooa-cloud/dev/backups/$saved/onechat-data.tar.gz" ]] || fail "the backup has no OneChat data"
same "$(cat "/srv/ooa-cloud/dev/backups/$saved/onechat.version")" 2026-12-03-s2 "the backup names the pack"
ask > /dev/null
same "$(feedback_lines)" 3 "a third call"
"$lib/backup.sh" dev restore "$saved" --yes
same "$(feedback_lines)" 2 "the restore brings OneChat's data back"
same "$(pack_version)" 2026-12-03-s2 "the same pack after the restore"
endgroup

group "OneChat's outgoing traffic: none"
if runuser -u ooa-onechat-dev -- timeout 5 bash -c 'exec 3<>/dev/tcp/1.1.1.1/443' 2> /dev/null; then fail "OneChat reached the internet"; fi
ok "the internet is refused"
if runuser -u ooa-onechat-dev -- timeout 5 bash -c 'exec 3<>/dev/tcp/169.254.169.254/80' 2> /dev/null; then fail "OneChat reached the cloud metadata address"; fi
ok "cloud metadata address refused"
if runuser -u ooa-onechat-dev -- timeout 5 bash -c 'exec 3<>/dev/tcp/127.0.0.1/5432' 2> /dev/null; then fail "OneChat reached the database"; fi
ok "the database is refused"
endgroup

echo "All $checks OneChat checks passed."
rm -rf "$work"
