#!/usr/bin/env bash
# Program versions of one cloud environment (README.md). As root:
#   release.sh ENV install ZIP ID     unpack a setup package (or customer zip) as release ID (m-<12 hex> or b-<12 hex>)
#   release.sh ENV deploy ID          back up, start ID, check every workspace; when it is not healthy, put the
#                                     old version and its data back. A master release ends a branch try-out first.
#   release.sh ENV rollback           go back to the version before the current one, with the data from before it
#   release.sh ENV back-to-master     end a branch try-out: the master version and data from before it come back
#   release.sh ENV status | current   what runs, what is kept, the last updates
set -euo pipefail
# shellcheck source=lib.sh
. "$(dirname "$(readlink -f "$0")")/lib.sh"

need_root
[[ $# -ge 2 ]] || die "usage: release.sh ENV install|deploy|rollback|back-to-master|status|current ..."
load_env "$1"
verb="$2"
shift 2

install_release() {
    local zip="$1" id="$2" tmp top tops
    valid_id "$id"
    if [[ -d "$OOA_RELEASES/$id" ]]; then say "release $id is already on the server"; return 0; fi
    [[ -f "$zip" ]] || die "no file $zip"
    find "$OOA_RELEASES" -mindepth 1 -maxdepth 1 -name '.unpack-*' -exec rm -rf {} +
    tmp="$(mktemp -d "$OOA_RELEASES/.unpack-XXXXXX")"
    unzip -q "$zip" -d "$tmp" || { rm -rf "$tmp"; die "$zip could not be unpacked"; }
    mapfile -t tops < <(find "$tmp" -mindepth 1 -maxdepth 1)
    [[ ${#tops[@]} -eq 1 && -d "${tops[0]}" ]] || { rm -rf "$tmp"; die "the package must hold exactly one folder"; }
    top="${tops[0]}"
    [[ -f "$top/bin/ooa" && -d "$top/lib" ]] || { rm -rf "$tmp"; die "the package has no bin/ooa and lib/"; }
    if [[ -n "$(find "$top" -type l -print -quit)" ]]; then rm -rf "$tmp"; die "the package holds links; refused"; fi
    if [[ -n "$(find "$top" \( -name 'vendor-tools*' -o -name 'private.key' -o -name '*.lic' \) -print -quit)" ]]; then
        rm -rf "$tmp"; die "the package holds vendor files; refused"
    fi
    chown -R root:root "$top"
    chmod -R u=rwX,go=rX "$top"
    chmod 755 "$top/bin/ooa"
    mv "$top" "$OOA_RELEASES/$id"
    rm -rf "$tmp"
    {
        echo "id=$id"
        echo "package=$(basename "$top")"
        echo "sha256=$(sha256sum "$zip" | cut -d' ' -f1)"
        echo "installed=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    } > "$OOA_RELEASES/$id.info"
    say "release $id unpacked ($(basename "$top"))"
}

start_and_check() {
    systemctl start "$OOA_SERVICE"
    check_health 300
}

# restore_to DIR: the service is stopped; the backup's data and release come back and start
restore_to() {
    local dir="$1" release
    release="$(meta_get "$dir" release)"
    [[ -d "$OOA_RELEASES/$release" ]] || die "release $release of backup $(basename "$dir") is no longer on the server"
    backup_restore "$dir"
    switch_to "$release"
    start_and_check || return 1
    sync_sites
}

unpin_backups() { find "$OOA_BACKUPS" -mindepth 2 -maxdepth 2 -name keep -delete; }

# The data and master version from before the first branch try-out come back. Lock held, service may run.
back_to_master() {
    local cur dir
    cur="$(current_id)"
    if [[ "$cur" != b-* ]]; then say "no branch is being tried out (live: ${cur:-nothing})"; return 0; fi
    # the backup taken when a master release made way for a branch one is marked keep
    local d
    dir=""
    for d in $(backup_dirs); do
        if [[ -f "$d/keep" ]]; then dir="$d"; break; fi
    done
    [[ -n "$dir" ]] || die "no backup from before the branch try-out was found; use backup.sh $OOA_ENV restore"
    say "ending the try-out of $cur: data and version $(meta_get "$dir" release) from $(meta_get "$dir" created) come back"
    systemctl stop "$OOA_SERVICE"
    backup_create before-back-to-master >/dev/null
    if restore_to "$dir"; then
        log_deploy "back-to-master $cur -> $(current_id)"
        unpin_backups
        say "back on $(current_id)"
    else
        log_deploy "back-to-master-unhealthy $cur -> $(current_id)"
        die "the master version is back but not healthy; see journalctl -u $OOA_SERVICE"
    fi
}

deploy() {
    local id="$1" cur dir
    valid_id "$id"
    [[ -d "$OOA_RELEASES/$id" ]] || die "release $id is not on the server; upload it first"
    take_lock
    cur="$(current_id)"
    if [[ "$id" == m-* && "$cur" == b-* ]]; then back_to_master; cur="$(current_id)"; fi
    if [[ "$cur" == "$id" ]]; then
        say "$id is already live"
        systemctl is-active --quiet "$OOA_SERVICE" || systemctl start "$OOA_SERVICE"
        check_health 300 || die "$id is live but not healthy"
        return 0
    fi
    # the Document Automation version this release is tested with, built while the old one still serves
    local df=""
    if docflow_on; then
        df="$(docflow wanted "$OOA_RELEASES/$id")"
        if [[ -n "$df" ]]; then docflow prepare "$df"; fi
    fi
    say "updating '$OOA_ENV' from ${cur:-nothing} to $id"
    systemctl stop "$OOA_SERVICE" || true
    dir=""
    if [[ -n "$cur" ]]; then
        dir="$(backup_create before-update "$id")"
        say "backup taken: $(basename "$dir")"
        if [[ "$cur" == m-* && "$id" == b-* ]]; then unpin_backups; touch "$dir/keep"; fi
    fi
    switch_to "$id"
    if [[ -n "$df" ]] && ! docflow use "$df"; then
        say "Document Automation $df did not start"
    elif start_and_check; then
        log_deploy "ok ${cur:-none} -> $id"
        prune_backups
        prune_releases
        say "live: $id"
        return 0
    fi
    say "$id is not healthy. The last lines of its log:"
    journalctl -u "$OOA_SERVICE" -n 40 --no-pager || true
    systemctl stop "$OOA_SERVICE" || true
    if [[ -z "$dir" ]]; then
        log_deploy "failed none -> $id"
        die "the first version did not start; nothing to go back to"
    fi
    say "putting back $cur and its data from before the update"
    if restore_to "$dir"; then
        if [[ -f "$dir/keep" ]]; then rm -f "$dir/keep"; fi
        log_deploy "rolled-back $cur -> $id -> $cur"
        say "back on $cur: the update to $id was undone"
    else
        log_deploy "rolled-back-unhealthy $cur -> $id -> $cur"
        say "WARNING: $cur is back but not healthy either; see journalctl -u $OOA_SERVICE"
    fi
    exit 3
}

rollback() {
    local cur dir
    take_lock
    cur="$(current_id)"
    [[ -n "$cur" ]] || die "nothing is live"
    dir="$(find_backup label before-update next "$cur")" || die "there is no backup from before $cur, so there is nothing to go back to"
    say "going back from $cur to $(meta_get "$dir" release); work done since $(meta_get "$dir" created) is lost (a backup of it is kept)"
    systemctl stop "$OOA_SERVICE" || true
    backup_create before-rollback >/dev/null
    if restore_to "$dir"; then
        if [[ -f "$dir/keep" ]]; then rm -f "$dir/keep"; fi
        log_deploy "rollback $cur -> $(current_id)"
        say "back on $(current_id)"
    else
        log_deploy "rollback-unhealthy $cur -> $(current_id)"
        die "the older version is back but not healthy; see journalctl -u $OOA_SERVICE"
    fi
}

status() {
    local cur prev
    cur="$(current_id)"; prev="$(previous_id)"
    echo "Environment: $OOA_ENV (workspaces at NAME.$OOA_DOMAIN)"
    echo "Live:        ${cur:-nothing}$( [[ -n "$cur" ]] && sed -n 's/^package=/  /p' "$OOA_RELEASES/$cur.info" 2>/dev/null)"
    echo "Before it:   ${prev:-none}"
    echo "Service:     $(systemctl is-active "$OOA_SERVICE" || true)"
    echo "Releases:    $(find "$OOA_RELEASES" -mindepth 1 -maxdepth 1 -type d -name '[mb]-*' -printf '%f ' 2>/dev/null)"
    echo "Backups:"
    backup_dirs | sed -n '1,5p' | while read -r d; do
        echo "  $(basename "$d")  release $(meta_get "$d" release)$( [[ -f "$d/keep" ]] && echo '  (kept for back-to-master)')"
    done
    echo "Last updates:"
    tail -n 5 "$OOA_DEPLOY_LOG" 2>/dev/null | sed 's/^/  /' || true
    if docflow_on; then docflow status || true; fi
    if onechat_on; then onechat status || true; fi
    if systemctl is-active --quiet "$OOA_SERVICE"; then check_health 20 || true; fi
}

case "$verb" in
    install) [[ $# -eq 2 ]] || die "usage: release.sh ENV install ZIP ID"; take_lock; install_release "$1" "$2" ;;
    deploy) [[ $# -eq 1 ]] || die "usage: release.sh ENV deploy ID"; deploy "$1" ;;
    rollback) rollback ;;
    back-to-master) take_lock; back_to_master ;;
    status) status ;;
    current) current_id ;;
    *) die "unknown command '$verb'" ;;
esac
