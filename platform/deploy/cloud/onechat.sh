#!/usr/bin/env bash
# OneChat's flow-writing model beside one cloud environment (README.md, "OneChat model").
# OneChat's model server answers Studio's assistant as an OpenAI-compatible model connection. It has its own Linux user,
# folder, token, limits and outgoing-traffic rules (none: it needs no network), and answers only on 127.0.0.1.
# It comes as a OneChat pack (tools/onechat-pack.sh): OneChat's code, the nanochat code, the model files and the flow
# schema in one .tar.gz with its SHA-256, installed by hand: the pack is built where the model is, and OneChat's
# repository is private, so the server never downloads it.
# Switched on with OOA_ONECHAT=on (env/ENV.env, or /etc/ooa-cloud/ENV/settings.env); when it is off nothing here runs.
# The product works without it: Studio's assistant falls back to its other model. As root:
#   onechat.sh ENV setup                  user, folders, token, service (setup.sh)
#   onechat.sh ENV install PACK SHA256    check and unpack a pack, build its Python environment, switch to it; when the
#                                         new pack does not become ready, the one before is put back
#   onechat.sh ENV use VERSION            switch to a pack already on the server (going back to an older one)
#   onechat.sh ENV backup DIR             its data (feedback) and version into a backup folder (lib.sh backup_create)
#   onechat.sh ENV restore DIR            put its data back (lib.sh backup_restore)
#   onechat.sh ENV check [SECONDS]        the model is loaded and answers
#   onechat.sh ENV connection             what a workspace's model connection needs (no secret printed)
#   onechat.sh ENV status
# What the other scripts know of OneChat: these commands, OOA_ONECHAT and OOA_ONECHAT_PORT. Nothing else.
set -euo pipefail
# shellcheck source=lib.sh
. "$(dirname "$(readlink -f "$0")")/lib.sh"

need_root
[[ $# -ge 2 ]] || die "usage: onechat.sh ENV setup|install|use|backup|restore|check|connection|status ..."
load_env "$1"
verb="$2"
shift 2
onechat_on || die "OneChat is switched off for '$OOA_ENV' (OOA_ONECHAT=on switches it on)"

OC_PORT="$OOA_ONECHAT_PORT"
OC_USER="ooa-onechat-$OOA_ENV"
OC_SERVICE="ooa-onechat-$OOA_ENV"
OC_ROOT="$OOA_ROOT/onechat"
OC_PACKS="$OC_ROOT/packs"
OC_DATA="$OC_ROOT/data"
OC_CURRENT="$OC_ROOT/current"
OC_SECRETS="$OOA_ETC/onechat.env"
OC_RUN="$OOA_ETC/onechat-run.env"
OC_KEEP=3
OC_MODEL=ooa-flow-assistant
# how long the model may take to load (a CPU needs a while); the test makes it short
OC_READY="${OOA_ONECHAT_READY_SECONDS:-600}"

valid_version() { [[ "$1" =~ ^[0-9A-Za-z][0-9A-Za-z._-]{0,47}$ ]] || die "'$1' is not a OneChat pack version (letters, digits, . _ -)"; }
current_version() { if [[ -L "$OC_CURRENT" ]]; then basename "$(readlink "$OC_CURRENT")"; fi; }
oc_code() { curl -s -o /dev/null -w '%{http_code}' --max-time 10 "http://127.0.0.1:$OC_PORT$1" || true; }
switch_version() { ln -sfn "$OC_PACKS/$1" "$OC_CURRENT.new"; mv -T "$OC_CURRENT.new" "$OC_CURRENT"; }

setup() {
    local unit old_unit p missing=()
    local T_ENV T_USER T_UID T_OC_ROOT T_OC_PORT T_SECRETS T_RUN T_ETC T_MEMORY_MAX T_CPU_QUOTA
    say "OneChat model: Python, user $OC_USER, service $OC_SERVICE"
    for p in python3 python3-venv; do dpkg -s "$p" > /dev/null 2>&1 || missing+=("$p"); done
    if (( ${#missing[@]} )); then
        export DEBIAN_FRONTEND=noninteractive
        apt-get update -q
        apt-get install -y -q "${missing[@]}"
    fi
    id -u "$OC_USER" > /dev/null 2>&1 || useradd --system --user-group --home-dir "$OC_DATA" --no-create-home --shell /usr/sbin/nologin "$OC_USER"
    install -d -m 755 -o root -g root "$OC_ROOT" "$OC_PACKS"
    install -d -m 750 -o "$OC_USER" -g "$OC_USER" "$OC_DATA"

    # the token every call must carry: made once, readable by root only (systemd hands it to the service)
    if [[ ! -f "$OC_SECRETS" ]]; then
        ( umask 077; printf 'OOA_ASSISTANT_TOKEN=%s\n' "$(openssl rand -hex 32)" > "$OC_SECRETS" )
    fi
    chmod 600 "$OC_SECRETS"
    [[ -f "$OC_RUN" ]] || printf 'OC_EXTRA=\n' > "$OC_RUN"
    chmod 644 "$OC_RUN"

    T_ENV="$OOA_ENV"; T_USER="$OC_USER"; T_UID="$(id -u "$OC_USER")"; T_OC_ROOT="$OC_ROOT"; T_OC_PORT="$OC_PORT"
    T_SECRETS="$OC_SECRETS"; T_RUN="$OC_RUN"; T_ETC="$OOA_ETC"
    T_MEMORY_MAX="$OOA_ONECHAT_MEMORY_MAX"; T_CPU_QUOTA="$OOA_ONECHAT_CPU_QUOTA"
    unit="/etc/systemd/system/$OC_SERVICE.service"
    old_unit="$(cat "$unit" 2>/dev/null || true)"
    render "$OOA_LIB_DIR/templates/onechat.service" T_ENV T_USER T_OC_ROOT T_OC_PORT T_SECRETS T_RUN T_ETC T_MEMORY_MAX T_CPU_QUOTA > "$unit"
    render "$OOA_LIB_DIR/templates/onechat-egress.nft" T_ENV T_USER T_UID > "$OOA_ETC/onechat-egress.nft"
    chmod 600 "$OOA_ETC/onechat-egress.nft"
    nft -f "$OOA_ETC/onechat-egress.nft"
    systemctl daemon-reload
    systemctl enable "$OC_SERVICE" > /dev/null 2>&1
    if [[ -n "$(current_version)" && "$old_unit" != "$(cat "$unit")" ]] && systemctl is-active --quiet "$OC_SERVICE"; then
        systemctl restart "$OC_SERVICE"
        check || die "OneChat is not ready after its settings changed; see journalctl -u $OC_SERVICE"
    fi
    say "OneChat model set up: 127.0.0.1:$OC_PORT, pack $(current_version || true)"
    if [[ -z "$(current_version)" ]]; then say "   no pack yet: onechat.sh $OOA_ENV install PACK SHA256 (README.md, OneChat model)"; fi
}

# The weights must be real numbers: a training run that went wrong leaves NaN everywhere and still loads
check_weights() {
    local dir="$1"
    "$dir/venv/bin/python" -I - "$dir/model" <<'PY'
import pathlib, sys
import torch
files = sorted(pathlib.Path(sys.argv[1]).rglob("model_*.pt"))
if not files:
    sys.exit("no model_*.pt in the pack")
for f in files:
    sd = torch.load(f, map_location="cpu", weights_only=True)
    bad = sum(int((~torch.isfinite(v.float())).sum()) for v in sd.values() if torch.is_tensor(v))
    if bad:
        sys.exit(f"{f.name}: {bad} weights are not numbers (NaN or infinite)")
    print(f"   {f.name}: weights checked")
PY
}

# unpack FILE: checked, unpacked and built into packs/VERSION (printed); marked ready last
unpack() {
    local pack="$1" sum="$2" tmp v dir
    [[ -f "$pack" ]] || die "no pack $pack"
    [[ "$sum" =~ ^[0-9a-f]{64}$ ]] || die "the SHA-256 is 64 hex digits"
    [[ "$(sha256sum "$pack" | cut -d' ' -f1)" == "$sum" ]] || die "the pack's SHA-256 is not $sum; refused"
    tmp="$OC_PACKS/.unpack"
    rm -rf "$tmp"
    install -d -m 700 "$tmp"
    fail_unpack() { rm -rf "$tmp" "${dir:-$tmp}"; die "$1"; }
    tar -xzf "$pack" -C "$tmp" --no-same-owner --no-same-permissions || fail_unpack "the pack could not be unpacked"
    if [[ -n "$(find "$tmp" -type l -print -quit)" ]]; then fail_unpack "the pack holds links; refused"; fi
    v="$(tr -d '\r\n ' < "$tmp/VERSION" 2>/dev/null || true)"
    valid_version "$v"
    for p in onechat/assistant/app.py onechat/requirements.txt platform/contracts/flow-schema/flow.v1.json; do
        [[ -f "$tmp/$p" ]] || fail_unpack "the pack has no $p (build it with tools/onechat-pack.sh)"
    done
    if [[ ! -f "$tmp/model/FAKE" ]]; then
        for p in nanochat model/nanochat_base/tokenizer model/nanochat_base/chatsft_checkpoints; do
            [[ -d "$tmp/$p" ]] || fail_unpack "the pack has no $p/"
        done
    fi
    dir="$OC_PACKS/$v"
    if [[ -f "$dir/.ready" ]]; then rm -rf "$tmp"; say "OneChat pack $v is already on the server" >&2; echo "$v"; return 0; fi
    [[ "$(current_version)" != "$v" ]] || fail_unpack "pack $v is in use but not complete; install it under a new version"
    rm -rf "$dir"
    mv "$tmp" "$dir"
    say "OneChat pack $v: building its Python environment (the running pack keeps serving)" >&2
    python3 -m venv "$dir/venv"
    PIP_DISABLE_PIP_VERSION_CHECK=1 "$dir/venv/bin/pip" install -q --no-cache-dir \
        --extra-index-url https://download.pytorch.org/whl/cpu -r "$dir/onechat/requirements.txt" >&2 \
        || fail_unpack "pack $v: its Python packages could not be installed"
    if [[ ! -f "$dir/model/FAKE" ]]; then check_weights "$dir" >&2 || fail_unpack "pack $v: its model is broken; refused"; fi
    chown -R root:root "$dir"
    chmod -R u=rwX,go=rX "$dir"
    touch "$dir/.ready"
    echo "$v"
}

# check [SECONDS]: the model is loaded (it takes a while on a CPU) and the model routes need the token
check() {
    local limit="${1:-$OC_READY}" start=$SECONDS
    [[ -n "$(current_version)" ]] || { say "OneChat: no pack installed yet"; return 1; }
    until [[ "$(oc_code /ready)" == 200 ]]; do
        if (( SECONDS - start > limit )); then say "OneChat's model was not ready within ${limit}s"; return 1; fi
        if ! systemctl is-active --quiet "$OC_SERVICE" && (( SECONDS - start > 20 )); then say "OneChat stopped"; return 1; fi
        sleep 3
    done
    [[ "$(oc_code /v1/models)" == 401 ]] || { say "OneChat answers model calls without its token"; return 1; }
    say "OneChat pack $(current_version): ready"
}

# start the pack current points to; false when it does not become ready
start_current() {
    if [[ -f "$OC_CURRENT/model/FAKE" ]]; then printf 'OC_EXTRA=--fake-model\n' > "$OC_RUN"; else printf 'OC_EXTRA=\n' > "$OC_RUN"; fi
    systemctl restart "$OC_SERVICE"
    check
}

prune() {
    local keep v d
    keep=" $(current_version) "
    for d in $(backup_dirs); do if [[ -f "$d/onechat.version" ]]; then keep+="$(tr -d '\r\n ' < "$d/onechat.version") "; fi; done
    for v in $(find "$OC_PACKS" -mindepth 1 -maxdepth 1 -type d ! -name '.unpack' -printf '%T@ %f\n' | sort -rn | awk '{print $2}' | tail -n +"$((OC_KEEP + 1))"); do
        if [[ "$keep" != *" $v "* ]]; then rm -rf "${OC_PACKS:?}/$v"; say "   OneChat pack $v removed (no backup needs it)"; fi
    done
}

# use VERSION: switch to a pack on the server; when it does not become ready, the one before comes back
use() {
    local v="$1" before
    valid_version "$v"
    [[ -f "$OC_PACKS/$v/.ready" ]] || die "OneChat pack $v is not on the server"
    before="$(current_version)"
    if [[ "$before" == "$v" ]] && systemctl is-active --quiet "$OC_SERVICE"; then check; return; fi
    say "OneChat: switching to pack $v"
    switch_version "$v"
    if start_current; then prune; return 0; fi
    if [[ -n "$before" && "$before" != "$v" ]]; then
        say "OneChat pack $v did not become ready; putting $before back"
        switch_version "$before"
        start_current || say "OneChat pack $before did not become ready either; see journalctl -u $OC_SERVICE"
    else
        systemctl stop "$OC_SERVICE" || true
    fi
    return 1
}

install_pack() {
    local v
    v="$(unpack "$1" "$2")"
    use "$v" || die "OneChat pack $v was not taken into use; see journalctl -u $OC_SERVICE"
}

backup() {
    local dir="$1" rc=0
    [[ -d "$dir" ]] || die "no backup folder $dir"
    [[ -n "$(current_version)" ]] || return 0
    tar -C "$OC_ROOT" --warning=no-file-changed -czf "$dir/onechat-data.tar.gz" data || rc=$?
    (( rc <= 1 )) || die "the OneChat data backup failed"
    current_version > "$dir/onechat.version"
}

# restore DIR: its data comes back; the pack stays as it is unless the backup's pack is still on the server and differs
restore() {
    local dir="$1" v
    [[ -f "$dir/onechat-data.tar.gz" ]] || { say "OneChat: this backup holds none of its data; left as it is"; return 0; }
    systemctl stop "$OC_SERVICE" || true
    rm -rf "$OC_ROOT/data.restoring"
    mv "$OC_DATA" "$OC_ROOT/data.restoring"
    if ! tar -C "$OC_ROOT" -xzf "$dir/onechat-data.tar.gz"; then
        rm -rf "$OC_DATA"; mv "$OC_ROOT/data.restoring" "$OC_DATA"
        die "the OneChat data could not be restored from $dir"
    fi
    rm -rf "$OC_ROOT/data.restoring"
    v="$(tr -d '\r\n ' < "$dir/onechat.version" 2>/dev/null || true)"
    if [[ -n "$v" && "$v" != "$(current_version)" && -f "$OC_PACKS/$v/.ready" ]]; then switch_version "$v"; fi
    if [[ -n "$(current_version)" ]]; then start_current; fi
}

connection() {
    cat <<EOF
A workspace's model connection for Studio's assistant (Settings > Model connections, then Settings > AI assistants >
Studio assistant > Model):
  Name:      onechat-flow
  Provider:  OpenAI-compatible
  Base URL:  http://127.0.0.1:$OC_PORT/v1
  Model:     $OC_MODEL   (or $OC_MODEL-fast, -smart, -ultra)
  Key:       the OOA_ASSISTANT_TOKEN value in $OC_SECRETS (root only; not printed here)
EOF
}

status() {
    echo "OneChat model: pack $(current_version || true), service $(systemctl is-active "$OC_SERVICE" 2>/dev/null || true)"
    echo "  packs on the server: $(find "$OC_PACKS" -mindepth 1 -maxdepth 1 -type d ! -name '.unpack' -printf '%f ' 2>/dev/null || true)"
}

case "$verb" in
    setup) setup ;;
    install) [[ $# -eq 2 ]] || die "usage: onechat.sh ENV install PACK SHA256"; install_pack "$1" "$2" ;;
    use) [[ $# -eq 1 ]] || die "usage: onechat.sh ENV use VERSION"; use "$1" ;;
    backup) [[ $# -eq 1 ]] || die "usage: onechat.sh ENV backup DIR"; backup "$1" ;;
    restore) [[ $# -eq 1 ]] || die "usage: onechat.sh ENV restore DIR"; restore "$1" ;;
    check) check "${1:-$OC_READY}" ;;
    connection) connection ;;
    status) status ;;
    *) die "unknown command '$verb'" ;;
esac
