#!/usr/bin/env bash
# Workspaces (the product's tenants) of one cloud environment (README.md). As root:
#   workspace.sh ENV create NAME "Company name" [admin e-mail]   a new workspace at https://NAME.DOMAIN/ with the seats
#                                                                of OOA_SEATS, its certificate and its nginx site
#   workspace.sh ENV show-password NAME     the first administrator's one-time password, shown once, then deleted
#   workspace.sh ENV list                   every workspace with its state
#   workspace.sh ENV delete NAME --yes      suspend it and remove it for good, with its certificate and nginx site
#   workspace.sh ENV recreate NAME --yes    delete it and create it again empty (to go through the first day again)
#   workspace.sh ENV site NAME              write its nginx site again (and get its certificate when it has none)
# The one-time password is never printed by create: it is kept for the owner in /etc/ooa-cloud/ENV/first-sign-in/.
set -euo pipefail
# shellcheck source=lib.sh
. "$(dirname "$(readlink -f "$0")")/lib.sh"

need_root
[[ $# -ge 2 ]] || die "usage: workspace.sh ENV create|show-password|list|delete|recreate|site ..."
load_env "$1"
verb="$2"
shift 2

valid_name() {
    [[ "$1" =~ ^[a-z][a-z0-9-]{2,39}$ && "$1" != *- ]] || die "a workspace name is 3 to 40 lower-case letters, digits and hyphens, starting with a letter: '$1'"
}

create() {
    local name="$1" company="$2" email="${3:-}" body resp url pw
    valid_name "$name"
    [[ -n "$company" && ${#company} -le 120 ]] || die "give the company name (up to 120 characters)"
    systemctl is-active --quiet "$OOA_SERVICE" || die "$OOA_SERVICE is not running"
    body="$(jq -n --arg slug "$name" --arg n "$company" --arg e "$email" --arg s "${OOA_SEATS:-}" '
        {slug: $slug, name: $n, seats: ($s | split(",") | map(select(length > 0) | split("=") | {(.[0]): (.[1] | tonumber)}) | add // {})}
        + (if $e == "" then {} else {admin_email: $e} end)')"
    resp="$(operator_api POST /api/operator/tenants "$body")"
    url="$(jq -r '.url // empty' <<< "$resp")"
    [[ -n "$url" ]] || die "the workspace was not created: $(jq -r '.error.message // .' <<< "$resp")"
    pw="$(jq -r '.admin_password // empty' <<< "$resp")"
    install -d -m 700 "$OOA_ETC/first-sign-in"
    ( umask 077; printf '%s\n' "$pw" > "$OOA_ETC/first-sign-in/$name" )
    unset pw resp
    say "workspace $name created: $url"
    write_site "$name" || die "the workspace exists, but its site is missing; fix the cause, then: workspace.sh $OOA_ENV site $name"
    echo
    echo "First sign-in at $url as  admin  with a one-time password. The owner reads it once with:"
    echo "  sudo $OOA_INSTALLED_LIB/workspace.sh $OOA_ENV show-password $name"
}

show_password() {
    local name="$1" f
    valid_name "$name"
    f="$OOA_ETC/first-sign-in/$name"
    [[ -f "$f" ]] || die "no one-time password is kept for $name (it was already shown)"
    echo "One-time password of admin at https://$(host_of "$name")/ (it is deleted now; change it at the first sign-in):"
    cat "$f"
    shred -u "$f" 2>/dev/null || rm -f "$f"
}

delete() {
    local name="$1" status
    valid_name "$name"
    status="$(operator_api GET /api/operator/tenants | jq -r --arg s "$name" '.tenants[] | select(.slug == $s) | .status')"
    [[ -n "$status" ]] || die "no workspace $name"
    if [[ "$status" != suspended ]]; then operator_api POST "/api/operator/tenants/$name/suspend" '{}' > /dev/null; fi
    operator_api DELETE "/api/operator/tenants/$name" | jq -e '.deleted' > /dev/null || die "the workspace $name was not deleted"
    rm -f "$OOA_ETC/first-sign-in/$name"
    remove_site "$name"
    say "workspace $name deleted"
}

case "$verb" in
    create) [[ $# -ge 2 && $# -le 3 ]] || die "usage: workspace.sh ENV create NAME \"Company name\" [admin e-mail]"; create "$@" ;;
    show-password) [[ $# -eq 1 ]] || die "usage: workspace.sh ENV show-password NAME"; show_password "$1" ;;
    list)
        operator_api GET /api/operator/tenants | jq -r --arg d "$OOA_DOMAIN" \
            '.tenants[] | "\(.slug)\t\(.status)\thttps://\(.slug).\($d)/\t\(.name)"' | column -t -s $'\t'
        ;;
    delete) [[ $# -eq 2 && "$2" == "--yes" ]] || die "usage: workspace.sh ENV delete NAME --yes (all its data is removed)"; delete "$1" ;;
    recreate)
        [[ $# -eq 2 && "$2" == "--yes" ]] || die "usage: workspace.sh ENV recreate NAME --yes (all its data is removed)"
        company="$(operator_api GET /api/operator/tenants | jq -r --arg s "$1" '.tenants[] | select(.slug == $s) | .name')"
        [[ -n "$company" ]] || die "no workspace $1"
        delete "$1"
        create "$1" "$company"
        ;;
    site) [[ $# -eq 1 ]] || die "usage: workspace.sh ENV site NAME"; valid_name "$1"; write_site "$1" || exit 1 ;;
    *) die "unknown command '$verb'" ;;
esac
