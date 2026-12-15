#!/usr/bin/env bash
# Document Automation (DocFlow) beside one cloud environment (README.md, "Document Automation").
# One DocFlow serves every workspace of the environment and keeps each workspace's documents apart (the product sends
# the workspace in X-OOA-Tenant). It has its own Linux user, Python environment, PostgreSQL database, folder, limits
# and outgoing-traffic rules, and answers only on 127.0.0.1.
# Switched on with OOA_DOCFLOW=on (env/ENV.env, or /etc/ooa-cloud/ENV/settings.env); when it is off nothing here runs
# and the rest of the cloud scripts do not depend on it. As root:
#   docflow.sh ENV setup                user, folders, secrets, database, service, the product's link to it (setup.sh)
#   docflow.sh ENV wanted RELEASE_DIR   the DocFlow version a product release is built and tested with (empty: none)
#   docflow.sh ENV prepare VERSION      download and build that version beside the running one (no interruption)
#   docflow.sh ENV use VERSION          switch to that version, start it and check it (release.sh after a product switch)
#   docflow.sh ENV backup DIR           its database, files and version into a backup folder (lib.sh backup_create)
#   docflow.sh ENV restore DIR          put them back, with the version of that backup (lib.sh backup_restore)
#   docflow.sh ENV check                it answers, with its database, as the version it should run
#   docflow.sh ENV status
# What the other scripts know of DocFlow: these commands, OOA_DOCFLOW and OOA_DOCFLOW_PORT. Nothing else.
set -euo pipefail
# shellcheck source=lib.sh
. "$(dirname "$(readlink -f "$0")")/lib.sh"

need_root
[[ $# -ge 2 ]] || die "usage: docflow.sh ENV setup|wanted|prepare|use|backup|restore|check|status ..."
load_env "$1"
verb="$2"
shift 2
docflow_on || die "Document Automation is switched off for '$OOA_ENV' (OOA_DOCFLOW=on switches it on)"

# DocFlow's own repository: versions come only from its tags, never from an address given from outside
DF_SOURCE=https://github.com/OneOfficeautomation-Private-Limited/oneoffice-docauto/archive/refs/tags
DF_PORT="$OOA_DOCFLOW_PORT"
DF_USER="ooa-docflow-$OOA_ENV"
DF_SERVICE="ooa-docflow-$OOA_ENV"
DF_DB="docflow_$OOA_ENV"
DF_ROOT="$OOA_ROOT/docflow"
DF_RELEASES="$DF_ROOT/releases"
DF_DATA="$DF_ROOT/data"
DF_CURRENT="$DF_ROOT/current"
DF_SECRETS="$OOA_ETC/docflow.env"
DF_LINK="$OOA_ETC/docflow-link.env"
DF_DROPIN="/etc/systemd/system/$OOA_SERVICE.service.d/docflow.conf"
DF_KEEP=3

valid_version() { [[ "$1" =~ ^[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}$ ]] || die "'$1' is not a DocFlow version such as 4.2.0"; }
current_version() { if [[ -L "$DF_CURRENT" ]]; then basename "$(readlink "$DF_CURRENT")"; fi; }
df_code() { curl -s -o /dev/null -w '%{http_code}' --max-time 10 "http://127.0.0.1:$DF_PORT$1" || true; }
df_version() { curl -s --max-time 10 "http://127.0.0.1:$DF_PORT/" | jq -r '.version // empty' 2>/dev/null || true; }
switch_version() { ln -sfn "$DF_RELEASES/$1" "$DF_CURRENT.new"; mv -T "$DF_CURRENT.new" "$DF_CURRENT"; }

# The product finds DocFlow through a drop-in, so its own unit and secrets file stay as setup.sh writes them
link_product() {
    local token old new
    token="$(sed -n 's/^DOCAUTO_API_TOKEN=//p' "$DF_SECRETS")"
    ( umask 077; printf 'OOA_DOCFLOW_URL=http://127.0.0.1:%s\nOOA_DOCFLOW_TOKEN=%s\n' "$DF_PORT" "$token" > "$DF_LINK" )
    install -d -m 755 "$(dirname "$DF_DROPIN")"
    old="$(cat "$DF_DROPIN" 2>/dev/null || true)"
    new="$(printf '# Document Automation: the product finds DocFlow here (written by docflow.sh)\n[Service]\nEnvironmentFile=%s' "$DF_LINK")"
    if [[ "$old" != "$new" ]]; then
        printf '%s\n' "$new" > "$DF_DROPIN"
        systemctl daemon-reload
        if systemctl is-active --quiet "$OOA_SERVICE"; then
            say "   the product is restarted to find DocFlow"
            systemctl restart "$OOA_SERVICE"
        fi
    fi
}

setup() {
    local pw unit old_unit p missing=()
    local T_ENV T_USER T_UID T_DF_ROOT T_DF_PORT T_SECRETS T_ETC T_MEMORY_MAX T_CPU_QUOTA T_PLATFORM_URL
    say "Document Automation: Python, Tesseract, user $DF_USER, database $DF_DB, service $DF_SERVICE"
    for p in python3 python3-venv tesseract-ocr tesseract-ocr-eng; do dpkg -s "$p" > /dev/null 2>&1 || missing+=("$p"); done
    if (( ${#missing[@]} )); then
        export DEBIAN_FRONTEND=noninteractive
        apt-get update -q
        apt-get install -y -q "${missing[@]}"
    fi
    id -u "$DF_USER" > /dev/null 2>&1 || useradd --system --user-group --home-dir "$DF_DATA" --no-create-home --shell /usr/sbin/nologin "$DF_USER"
    install -d -m 755 -o root -g root "$DF_ROOT" "$DF_RELEASES"
    install -d -m 750 -o "$DF_USER" -g "$DF_USER" "$DF_DATA"

    # secrets: made once, readable by root only (systemd hands them to the service)
    if [[ ! -f "$DF_SECRETS" ]]; then
        ( umask 077
          printf 'DOCAUTO_API_TOKEN=%s\nDOCAUTO_FILE_KEY=%s\nDOCFLOW_DB_PASSWORD=%s\n' \
              "$(openssl rand -hex 32)" "$(openssl rand -base64 32 | tr '+/' '-_')" "$(openssl rand -hex 24)" > "$DF_SECRETS" )
        say "   IMPORTANT: a new key was made that encrypts stored documents. Copy the DOCAUTO_FILE_KEY line of"
        say "   $DF_SECRETS into the password manager: without it, stored documents cannot be read after a server loss."
    fi
    chmod 600 "$DF_SECRETS"
    pw="$(sed -n 's/^DOCFLOW_DB_PASSWORD=//p' "$DF_SECRETS")"
    [[ "$pw" =~ ^[0-9a-f]{48}$ ]] || die "DOCFLOW_DB_PASSWORD in $DF_SECRETS is not what docflow.sh writes"
    if ! grep -q '^DOCAUTO_DATABASE_URL=' "$DF_SECRETS"; then
        echo "DOCAUTO_DATABASE_URL=postgresql://$DF_DB:$pw@127.0.0.1:5432/$DF_DB" >> "$DF_SECRETS"
    fi
    runuser -u postgres -- psql -q -v ON_ERROR_STOP=1 <<SQL
DO \$\$ BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = '$DF_DB') THEN CREATE ROLE $DF_DB LOGIN; END IF;
END \$\$;
ALTER ROLE $DF_DB WITH LOGIN PASSWORD '$pw';
SQL
    unset pw
    if [[ "$(runuser -u postgres -- psql -tAc "SELECT 1 FROM pg_database WHERE datname = '$DF_DB'")" != 1 ]]; then
        runuser -u postgres -- createdb -O "$DF_DB" "$DF_DB"
    fi

    T_ENV="$OOA_ENV"; T_USER="$DF_USER"; T_UID="$(id -u "$DF_USER")"; T_DF_ROOT="$DF_ROOT"; T_DF_PORT="$DF_PORT"
    T_SECRETS="$DF_SECRETS"; T_ETC="$OOA_ETC"; T_MEMORY_MAX="$OOA_DOCFLOW_MEMORY_MAX"; T_CPU_QUOTA="$OOA_DOCFLOW_CPU_QUOTA"
    T_PLATFORM_URL="$([[ "$OOA_TEST_MODE" == 1 ]] && echo http || echo https)://{tenant}.$OOA_DOMAIN"
    unit="/etc/systemd/system/$DF_SERVICE.service"
    old_unit="$(cat "$unit" 2>/dev/null || true)"
    render "$OOA_LIB_DIR/templates/docflow.service" T_ENV T_USER T_DF_ROOT T_DF_PORT T_SECRETS T_ETC T_MEMORY_MAX T_CPU_QUOTA T_PLATFORM_URL > "$unit"
    render "$OOA_LIB_DIR/templates/docflow-egress.nft" T_ENV T_USER T_UID > "$OOA_ETC/docflow-egress.nft"
    chmod 600 "$OOA_ETC/docflow-egress.nft"
    nft -f "$OOA_ETC/docflow-egress.nft"
    systemctl daemon-reload
    systemctl enable "$DF_SERVICE" > /dev/null 2>&1
    link_product

    # a product release already live: its DocFlow version comes now (otherwise with the first deploy)
    local live v
    live="$(current_id)"
    if [[ -n "$live" ]]; then
        v="$(wanted "$OOA_RELEASES/$live")"
        if [[ -n "$v" ]]; then use "$v" || die "DocFlow $v did not start; see journalctl -u $DF_SERVICE"; fi
    fi
    if [[ -n "$(current_version)" && "$old_unit" != "$(cat "$unit")" ]] && systemctl is-active --quiet "$DF_SERVICE"; then
        systemctl restart "$DF_SERVICE"
        check || die "DocFlow is not healthy after its settings changed; see journalctl -u $DF_SERVICE"
    fi
    say "Document Automation set up: DocFlow on 127.0.0.1:$DF_PORT, version $(current_version || true)"; if [[ -z "$(current_version)" ]]; then say "   its version comes with the first deploy"; fi
}

# wanted RELEASE_DIR: the version pinned in docflow-compat.properties inside the release's Document Automation module
wanted() {
    local dir="$1" jar v
    jar="$(find "$dir/lib" -maxdepth 1 -name 'document-automation*.jar' -print -quit 2>/dev/null || true)"
    [[ -n "$jar" ]] || return 0
    v="$( (unzip -p "$jar" docflow-compat.properties 2>/dev/null || true) | sed -n 's/^pinned=//p' | tr -d '\r ' | sed -n 1p)"
    if [[ -n "$v" ]]; then valid_version "$v"; echo "$v"; fi
}

# A Python environment works only where it was made, so the version is built in its own folder and marked ready last
prepare() {
    local v="$1" dir tmp tops
    valid_version "$v"
    dir="$DF_RELEASES/$v"
    if [[ -f "$dir/.ready" ]]; then return 0; fi
    say "DocFlow $v: downloading and building (the running version keeps serving)"
    [[ "$(current_version)" != "$v" ]] || systemctl stop "$DF_SERVICE" || true
    tmp="$DF_RELEASES/.download-$v"
    rm -rf "$dir" "$tmp"
    install -d -m 755 "$tmp" "$dir"
    fail_prepare() { rm -rf "$tmp" "$dir"; die "$1"; }
    curl -fsSL --max-time 300 "$DF_SOURCE/v$v.tar.gz" -o "$tmp/src.tar.gz" || fail_prepare "DocFlow v$v could not be downloaded"
    tar -xzf "$tmp/src.tar.gz" -C "$tmp" --no-same-owner
    rm -f "$tmp/src.tar.gz"
    mapfile -t tops < <(find "$tmp" -mindepth 1 -maxdepth 1 -type d)
    if [[ ${#tops[@]} -ne 1 || ! -f "${tops[0]}/requirements.txt" || ! -d "${tops[0]}/docauto" ]]; then
        fail_prepare "DocFlow v$v is not laid out as expected"
    fi
    if [[ -n "$(find "${tops[0]}" -type l -print -quit)" ]]; then fail_prepare "DocFlow v$v holds links; refused"; fi
    [[ "$(tr -d '\r\n ' < "${tops[0]}/VERSION" 2>/dev/null)" == "$v" ]] || fail_prepare "DocFlow v$v says it is another version"
    mv "${tops[0]}" "$dir/src"
    rm -rf "$tmp"
    python3 -m venv "$dir/venv"
    PIP_DISABLE_PIP_VERSION_CHECK=1 "$dir/venv/bin/pip" install -q --no-cache-dir -r "$dir/src/requirements.txt" \
        || fail_prepare "DocFlow v$v: its Python packages could not be installed"
    chown -R root:root "$dir"
    chmod -R u=rwX,go=rX "$dir"
    touch "$dir/.ready"
    say "DocFlow $v is ready to use"
}

# check [SECONDS]: DocFlow and its database answer, as the version current points to
check() {
    local limit="${1:-180}" start=$SECONDS want got
    want="$(current_version)"
    [[ -n "$want" ]] || { say "DocFlow: no version installed yet"; return 1; }
    until [[ "$(df_code /health)" == 200 ]]; do
        if (( SECONDS - start > limit )); then say "DocFlow did not answer within ${limit}s"; return 1; fi
        if ! systemctl is-active --quiet "$DF_SERVICE" && (( SECONDS - start > 30 )); then say "DocFlow stopped"; return 1; fi
        sleep 3
    done
    got="$(df_version)"
    if [[ "$got" != "$want" ]]; then say "DocFlow answers as version '$got', not $want"; return 1; fi
    say "DocFlow $got: ready"
}

# Versions kept: the newest few, the current one and every one a backup may bring back
prune() {
    local keep v d
    keep=" $(current_version) "
    for d in $(backup_dirs); do if [[ -f "$d/docflow.version" ]]; then keep+="$(tr -d '\r\n ' < "$d/docflow.version") "; fi; done
    for v in $(find "$DF_RELEASES" -mindepth 1 -maxdepth 1 -type d ! -name '.download-*' -printf '%T@ %f\n' | sort -rn | awk '{print $2}' | tail -n +"$((DF_KEEP + 1))"); do
        if [[ "$keep" != *" $v "* ]]; then rm -rf "${DF_RELEASES:?}/$v"; say "   DocFlow $v removed (no backup needs it)"; fi
    done
}

use() {
    local v="$1"
    valid_version "$v"
    prepare "$v"
    if [[ "$(current_version)" == "$v" ]] && systemctl is-active --quiet "$DF_SERVICE"; then check; return; fi
    say "DocFlow: switching to $v"
    systemctl stop "$DF_SERVICE" || true
    switch_version "$v"
    systemctl start "$DF_SERVICE"
    check || return 1
    prune
}

backup() {
    local dir="$1" v rc=0
    [[ -d "$dir" ]] || die "no backup folder $dir"
    v="$(current_version)"
    [[ -n "$v" ]] || return 0   # nothing installed yet: nothing to keep
    runuser -u postgres -- pg_dump -Fc "$DF_DB" > "$dir/docflow.dump" || die "the DocFlow database backup failed"
    tar -C "$DF_ROOT" --warning=no-file-changed -czf "$dir/docflow-data.tar.gz" data || rc=$?
    (( rc <= 1 )) || die "the DocFlow files backup failed"
    echo "$v" > "$dir/docflow.version"
}

restore() {
    local dir="$1" v
    if [[ ! -f "$dir/docflow.dump" || ! -f "$dir/docflow-data.tar.gz" || ! -f "$dir/docflow.version" ]]; then
        say "DocFlow: this backup holds none of it; left as it is"
        return 0
    fi
    v="$(tr -d '\r\n ' < "$dir/docflow.version")"
    valid_version "$v"
    prepare "$v"
    say "DocFlow: putting back its data and version $v"
    systemctl stop "$DF_SERVICE" || true
    runuser -u postgres -- dropdb --if-exists "$DF_DB"
    runuser -u postgres -- createdb -O "$DF_DB" "$DF_DB"
    runuser -u postgres -- pg_restore --no-owner --role="$DF_DB" --exit-on-error -d "$DF_DB" < "$dir/docflow.dump" \
        || die "the DocFlow database could not be restored from $dir"
    rm -rf "$DF_ROOT/data.restoring"
    mv "$DF_DATA" "$DF_ROOT/data.restoring"
    if ! tar -C "$DF_ROOT" -xzf "$dir/docflow-data.tar.gz"; then
        rm -rf "$DF_DATA"; mv "$DF_ROOT/data.restoring" "$DF_DATA"
        die "the DocFlow files could not be restored from $dir"
    fi
    rm -rf "$DF_ROOT/data.restoring"
    switch_version "$v"
    systemctl start "$DF_SERVICE"
    check
}

status() {
    echo "Document Automation (DocFlow): version $(current_version || true), service $(systemctl is-active "$DF_SERVICE" 2>/dev/null || true)"
    echo "  versions on the server: $(find "$DF_RELEASES" -mindepth 1 -maxdepth 1 -type d ! -name '.download-*' -printf '%f ' 2>/dev/null || true)"
}

case "$verb" in
    setup) setup ;;
    wanted) [[ $# -eq 1 ]] || die "usage: docflow.sh ENV wanted RELEASE_DIR"; wanted "$1" ;;
    prepare) [[ $# -eq 1 ]] || die "usage: docflow.sh ENV prepare VERSION"; prepare "$1" ;;
    use) [[ $# -eq 1 ]] || die "usage: docflow.sh ENV use VERSION"; use "$1" ;;
    backup) [[ $# -eq 1 ]] || die "usage: docflow.sh ENV backup DIR"; backup "$1" ;;
    restore) [[ $# -eq 1 ]] || die "usage: docflow.sh ENV restore DIR"; restore "$1" ;;
    check) check ;;
    status) status ;;
    *) die "unknown command '$verb'" ;;
esac
