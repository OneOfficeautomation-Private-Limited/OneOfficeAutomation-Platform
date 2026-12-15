# shellcheck shell=bash
# Shared by the cloud scripts (README.md): the settings and paths of one environment, health checks and backups.
# Sourced by setup.sh, release.sh, backup.sh, workspace.sh and gate.sh; never run on its own.

OOA_LIB_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OOA_INSTALLED_LIB=/usr/local/lib/ooa-cloud

die() { echo "ERROR: $*" >&2; exit 1; }
say() { echo "[$(date -u +%H:%M:%S)] $*"; }

need_root() { [[ $EUID -eq 0 ]] || die "run this as root (sudo)"; }

# load_env ENV: env/ENV.env, then /etc/ooa-cloud/ENV/settings.env (it wins), then the paths of the environment
load_env() {
    local env="$1" file
    [[ "$env" =~ ^[a-z][a-z0-9]{1,11}$ ]] || die "an environment is a short lower-case name such as dev or test, not '$env'"
    file="$OOA_LIB_DIR/env/$env.env"
    [[ -f "$file" ]] || die "no settings for the environment '$env' ($file)"
    set -a
    # shellcheck disable=SC1090
    . "$file"
    # shellcheck disable=SC1090
    if [[ -f "/etc/ooa-cloud/$env/settings.env" ]]; then . "/etc/ooa-cloud/$env/settings.env"; fi
    set +a
    OOA_ENV="$env"
    OOA_ROOT="/srv/ooa-cloud/$env"
    OOA_ETC="/etc/ooa-cloud/$env"
    OOA_USER="ooa-$env"
    OOA_SERVICE="ooa-cloud-$env"
    OOA_DB="ooa_$env"
    OOA_DATA="$OOA_ROOT/data"
    OOA_RELEASES="$OOA_ROOT/releases"
    OOA_BACKUPS="$OOA_ROOT/backups"
    OOA_INCOMING="$OOA_ROOT/incoming"
    OOA_DEPLOY_LOG="$OOA_ROOT/deploys.log"
    OOA_NGINX_DIR="/etc/nginx/ooa-cloud-$env.d"
    OOA_LOCK_FILE="/run/ooa-cloud-$env.lock"
    OOA_TEST_MODE="${OOA_TEST_MODE:-0}"
    # Document Automation beside it (docflow.sh): off unless switched on
    OOA_DOCFLOW="${OOA_DOCFLOW:-off}"
    OOA_DOCFLOW_PORT="${OOA_DOCFLOW_PORT:-8085}"
    OOA_DOCFLOW_MEMORY_MAX="${OOA_DOCFLOW_MEMORY_MAX:-1536M}"
    OOA_DOCFLOW_CPU_QUOTA="${OOA_DOCFLOW_CPU_QUOTA:-100%}"
    # OneChat's model server beside it (onechat.sh): off unless switched on
    OOA_ONECHAT="${OOA_ONECHAT:-off}"
    OOA_ONECHAT_PORT="${OOA_ONECHAT_PORT:-8765}"
    OOA_ONECHAT_MEMORY_MAX="${OOA_ONECHAT_MEMORY_MAX:-2G}"
    OOA_ONECHAT_CPU_QUOTA="${OOA_ONECHAT_CPU_QUOTA:-100%}"
    : "${OOA_REGION:?}" "${OOA_DOMAIN:?}" "${OOA_PORT:?}" "${OOA_BACKUPS_KEEP:?}" "${OOA_RELEASES_KEEP:?}"
}

# One update, rollback, restore or nightly backup at a time
take_lock() {
    exec 9>"$OOA_LOCK_FILE"
    flock -w "${1:-900}" 9 || die "another update, rollback or backup of '$OOA_ENV' is still running"
}

# Release names: m-<12 hex> for a master commit, b-<12 hex> for a branch tried out
valid_id() { [[ "$1" =~ ^[mb]-[0-9a-f]{12}$ ]] || die "a release is m- or b- and 12 hex digits, not '$1'"; }

current_id() { if [[ -L "$OOA_ROOT/current" ]]; then basename "$(readlink "$OOA_ROOT/current")"; fi; }
previous_id() { if [[ -L "$OOA_ROOT/previous" ]]; then basename "$(readlink "$OOA_ROOT/previous")"; fi; }

# switch_to ID: current points at the release, previous at the one before it
switch_to() {
    local id="$1" cur
    cur="$(current_id)"
    [[ -d "$OOA_RELEASES/$id" ]] || die "release $id is not on the server"
    if [[ -n "$cur" && "$cur" != "$id" ]]; then ln -sfn "releases/$cur" "$OOA_ROOT/previous"; fi
    ln -sfn "releases/$id" "$OOA_ROOT/current.new"
    mv -T "$OOA_ROOT/current.new" "$OOA_ROOT/current"
}

# The region's operator API, on this computer only (nginx refuses /api/operator/ from outside)
operator_api() {
    local method="$1" path="$2" body="${3:-}" token
    token="$(cat "$OOA_ETC/operator-token")"
    local args=(-sS --max-time 240 -X "$method" -H "Authorization: Bearer $token" -H "Content-Type: application/json")
    if [[ -n "$body" ]]; then args+=(--data-binary "$body"); fi
    curl "${args[@]}" "http://127.0.0.1:$OOA_PORT$path"
}

# The active workspaces' address names, one per line
workspaces() { operator_api GET /api/operator/tenants | jq -r '.tenants[] | select(.status == "active") | .slug'; }

# Document Automation is switched on for this environment (docflow.sh does the rest)
docflow_on() { [[ "$OOA_DOCFLOW" == on ]]; }
docflow() { "$OOA_LIB_DIR/docflow.sh" "$OOA_ENV" "$@"; }

# OneChat's model is switched on for this environment (onechat.sh does the rest). Deploys never wait for it: the
# product works without it (Studio's assistant falls back to its other model)
onechat_on() { [[ "$OOA_ONECHAT" == on ]]; }
onechat() { "$OOA_LIB_DIR/onechat.sh" "$OOA_ENV" "$@"; }

http_code() { curl -s -o /dev/null -w '%{http_code}' --max-time 10 "$@" || true; }

# check_health [SECONDS]: the region answers, then every active workspace says it is ready (database, schema, vault,
# disk). The region alone is not enough: it answers while a workspace that failed to open stays closed.
check_health() {
    local limit="${1:-300}" start code slug failed=0 list
    start=$SECONDS
    until [[ "$(http_code "http://127.0.0.1:$OOA_PORT/healthz")" == 200 ]]; do
        if (( SECONDS - start > limit )); then say "the region did not answer within ${limit}s"; return 1; fi
        if ! systemctl is-active --quiet "$OOA_SERVICE" && (( SECONDS - start > 20 )); then say "the service stopped"; return 1; fi
        sleep 3
    done
    say "region '$OOA_REGION' answers after $((SECONDS - start))s"
    if ! list="$(workspaces)"; then say "the operator API did not answer"; return 1; fi
    for slug in $list; do
        local tries=0
        while :; do
            code="$(http_code -H "Host: $slug.$OOA_DOMAIN" "http://127.0.0.1:$OOA_PORT/api/health/ready")"
            [[ "$code" == 200 ]] && break
            if (( ++tries >= 20 )); then break; fi
            sleep 3
        done
        if [[ "$code" == 200 ]]; then say "  workspace $slug: ready"; else say "  workspace $slug: NOT READY (HTTP $code)"; failed=1; fi
    done
    if docflow_on && ! docflow check; then failed=1; fi
    return "$failed"
}

log_deploy() { echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) $*" >> "$OOA_DEPLOY_LOG"; }

meta_get() { sed -n "s/^$2=//p" "$1/meta" 2>/dev/null | head -n 1; }

# backup_create LABEL [NEXT]: database and data folder in a new folder under backups/, printed at the end.
# Taken with the service stopped before an update (consistent); the nightly one runs while it serves.
backup_create() {
    local label="$1" next="${2:-}" ts dir n=0
    ts="$(date -u +%Y%m%d-%H%M%S)"
    dir="$OOA_BACKUPS/$ts-$label"
    while [[ -e "$dir" ]]; do dir="$OOA_BACKUPS/$ts-$label-$((++n))"; done
    mkdir -m 700 "$dir"
    runuser -u postgres -- pg_dump -Fc "$OOA_DB" > "$dir/db.dump" || { rm -rf "$dir"; die "the database backup failed"; }
    local rc=0
    tar -C "$OOA_ROOT" --exclude=data/logs --warning=no-file-changed -czf "$dir/data.tar.gz" data || rc=$?
    if (( rc > 1 )); then rm -rf "$dir"; die "the data folder backup failed"; fi
    if docflow_on && ! docflow backup "$dir" >&2; then rm -rf "$dir"; die "the Document Automation backup failed"; fi
    if onechat_on && ! onechat backup "$dir" >&2; then rm -rf "$dir"; die "the OneChat data backup failed"; fi
    {
        echo "release=$(current_id)"
        echo "label=$label"
        echo "next=$next"
        echo "created=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    } > "$dir/meta"
    echo "$dir"
}

# backup_restore DIR: puts the database and the data folder back. The service must be stopped.
backup_restore() {
    local dir="$1"
    [[ -f "$dir/db.dump" && -f "$dir/data.tar.gz" ]] || die "$dir is not a complete backup"
    ! systemctl is-active --quiet "$OOA_SERVICE" || die "stop $OOA_SERVICE before a restore"
    runuser -u postgres -- dropdb --if-exists "$OOA_DB"
    runuser -u postgres -- createdb -O "$OOA_DB" "$OOA_DB"
    runuser -u postgres -- pg_restore --clean --if-exists --exit-on-error -d "$OOA_DB" < "$dir/db.dump" \
        || die "the database could not be restored from $dir"
    rm -rf "$OOA_ROOT/data.restoring"
    mv "$OOA_DATA" "$OOA_ROOT/data.restoring"
    if ! tar -C "$OOA_ROOT" -xzf "$dir/data.tar.gz"; then
        rm -rf "$OOA_DATA"; mv "$OOA_ROOT/data.restoring" "$OOA_DATA"
        die "the data folder could not be restored from $dir"
    fi
    rm -rf "$OOA_ROOT/data.restoring"
    if docflow_on; then docflow restore "$dir" || die "Document Automation could not be restored from $dir"; fi
    if onechat_on; then onechat restore "$dir" || say "OneChat's data came back, but its model is not ready; see onechat.sh $OOA_ENV status"; fi
}

# Newest first
backup_dirs() { find "$OOA_BACKUPS" -mindepth 1 -maxdepth 1 -type d -printf '%f\n' | sort -r | sed "s|^|$OOA_BACKUPS/|"; }

# The newest backup whose meta has KEY=VALUE (and, optionally, KEY2 matching a pattern)
find_backup() {
    local key="$1" value="$2" key2="${3:-}" pattern="${4:-}" d
    for d in $(backup_dirs); do
        [[ "$(meta_get "$d" "$key")" == "$value" ]] || continue
        # shellcheck disable=SC2053  # the pattern is a glob on purpose (m-*, b-*)
        if [[ -n "$key2" ]]; then [[ "$(meta_get "$d" "$key2")" == $pattern ]] || continue; fi
        echo "$d"; return 0
    done
    return 1
}

# Keeps the newest OOA_BACKUPS_KEEP, and every backup marked "keep" (the one to go back to after a branch try-out)
prune_backups() {
    local n=0 d
    for d in $(backup_dirs); do
        if [[ -f "$d/keep" ]]; then continue; fi
        if (( ++n > OOA_BACKUPS_KEEP )); then rm -rf "$d"; fi
    done
}

# Keeps current, previous, the release of every kept backup, and the newest OOA_RELEASES_KEEP
prune_releases() {
    local keep=() n=0 r d
    keep+=("$(current_id)" "$(previous_id)")
    for d in $(backup_dirs); do if [[ -f "$d/keep" ]]; then keep+=("$(meta_get "$d" release)"); fi; done
    for r in $(find "$OOA_RELEASES" -mindepth 1 -maxdepth 1 -type d -name '[mb]-*' -printf '%T@ %f\n' | sort -rn | cut -d' ' -f2); do
        if (( ++n <= OOA_RELEASES_KEEP )); then continue; fi
        if printf '%s\n' "${keep[@]}" | grep -qx "$r"; then continue; fi
        rm -rf "${OOA_RELEASES:?}/$r" "$OOA_RELEASES/$r.info"
    done
}

# ---- nginx sites of the workspaces ----

host_of() { echo "$1.$OOA_DOMAIN"; }

# The nginx server block of one workspace: HTTPS with its own certificate (plain HTTP in a test set-up).
# Returns 1, with the reason, when it cannot be written.
write_site() {
    local name="$1" T_HOST T_SNIPPET file template=nginx-workspace-https.conf
    T_HOST="$(host_of "$name")"
    T_SNIPPET="/etc/nginx/snippets/ooa-cloud-$OOA_ENV.conf"
    file="$OOA_NGINX_DIR/$name.conf"
    if [[ "$OOA_TEST_MODE" == 1 ]]; then
        template=nginx-workspace-http.conf
    elif [[ ! -f "/etc/letsencrypt/live/$T_HOST/fullchain.pem" ]]; then
        say "getting a certificate for $T_HOST"
        if ! certbot certonly --webroot -w /var/www/ooa-cloud-acme -d "$T_HOST" --non-interactive --keep-until-expiring \
                --deploy-hook "systemctl reload nginx"; then
            say "no certificate for $T_HOST: is the DNS record *.$OOA_DOMAIN in place? Then run: workspace.sh $OOA_ENV site $name"
            return 1
        fi
    fi
    render "$OOA_LIB_DIR/templates/$template" T_HOST T_SNIPPET > "$file"
    if ! nginx -t -q; then rm -f "$file"; say "nginx refused the site of $name"; return 1; fi
    systemctl reload nginx
    say "site ready: $([[ "$OOA_TEST_MODE" == 1 ]] && echo http || echo https)://$T_HOST/"
}

remove_site() {
    local name="$1"
    rm -f "$OOA_NGINX_DIR/$name.conf"
    nginx -t -q && systemctl reload nginx
    if [[ "$OOA_TEST_MODE" != 1 && -d "/etc/letsencrypt/live/$(host_of "$name")" ]]; then
        certbot delete --cert-name "$(host_of "$name")" --non-interactive || true
    fi
}

# After a restore or rollback the workspaces may differ from the nginx sites: a site for each workspace (its
# certificate is fetched again when it was removed), none for a workspace that no longer exists
sync_sites() {
    local list f name
    list="$(workspaces)" || { say "the operator API did not answer; nginx sites not checked"; return 0; }
    for f in "$OOA_NGINX_DIR"/*.conf; do
        [[ -e "$f" ]] || continue
        name="$(basename "$f" .conf)"
        if ! grep -qx "$name" <<< "$list"; then rm -f "$f"; say "  site of $name removed (no such workspace now)"; fi
    done
    for name in $list; do
        if [[ ! -f "$OOA_NGINX_DIR/$name.conf" ]]; then write_site "$name" || say "  WARNING: no site for $name"; fi
    done
    if nginx -t -q; then systemctl reload nginx; fi
}

# render TEMPLATE: replaces @NAME@ with the value of the variable NAME (only names given after the template)
render() {
    local file="$1" text name value
    shift
    text="$(cat "$file")"
    for name in "$@"; do
        value="${!name}"
        text="${text//"@$name@"/"$value"}"
    done
    printf '%s\n' "$text"
}
