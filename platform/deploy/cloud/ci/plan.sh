#!/usr/bin/env bash
# GitHub Actions: decides what deploy-cloud.yml does. In: ACTION (deploy-master, try-branch, back-to-master, rollback),
# BRANCH, RUN_SHA (the commit CI passed, empty when started by hand), OOA_ENV. Out ($GITHUB_OUTPUT): action
# (deploy, back-to-master, rollback or none), sha and id (m-<12 hex> or b-<12 hex>).
set -euo pipefail
out() { echo "$1=$2" >> "$GITHUB_OUTPUT"; }
note() { echo "$*"; echo "$*" >> "$GITHUB_STEP_SUMMARY"; }
stop() { note "$*"; out action none; exit 0; }
die() { echo "::error::$*"; exit 1; }
# gate CMD: one request to the server's gate. ssh's own exit 255 means the connection failed (refused, timed out,
# broken), not the request: that is tried twice more, then 255 is returned for the caller to stop on.
gate() {
    local i rc
    for i in 1 2 3; do
        rc=0; ssh -o ConnectTimeout=20 ooa-cloud "$1" || rc=$?
        (( rc == 255 )) || return "$rc"
        echo "ssh could not reach the server (try $i of 3)" >&2
        (( i == 3 )) || sleep $(( i * 15 ))
    done
    return 255
}

git fetch -q origin master
master="$(git rev-parse origin/master)"
case "$ACTION" in
    deploy-master)
        sha="${RUN_SHA:-$master}"
        [[ "$sha" == "$master" ]] || stop "A newer commit is on master ($master); its own CI run deploys it."
        id="m-${sha:0:12}"
        rc=0; live="$(gate "current $OOA_ENV")" || rc=$?
        (( rc != 255 )) || die "the server cannot be reached over ssh (refused or timed out three times); nothing was built or deployed. Check the server and its firewall, then re-run this job."
        [[ "$live" != "$id" ]] || stop "$id is already live."
        if [[ "$live" =~ ^m-[0-9a-f]{12}$ ]] && git cat-file -e "${live#m-}^{commit}" 2> /dev/null \
            && git merge-base --is-ancestor "${live#m-}" "$sha"; then
            changed="$(git diff --name-only "${live#m-}" "$sha")"
            if [[ -n "$changed" ]] && ! grep -qvE '^docs/|\.md$' <<< "$changed"; then
                stop "Only documents changed since $live; nothing to deploy."
            fi
        fi
        ;;
    try-branch)
        if ! [[ "$BRANCH" =~ ^[A-Za-z0-9._/-]{1,200}$ ]] || ! git check-ref-format --branch "$BRANCH" > /dev/null; then
            die "'$BRANCH' is not a branch name"
        fi
        [[ "$BRANCH" != master ]] || die "use deploy-master for master"
        git fetch -q origin "refs/heads/$BRANCH" || die "there is no branch '$BRANCH'"
        sha="$(git rev-parse FETCH_HEAD)"
        id="b-${sha:0:12}"
        ;;
    back-to-master | rollback)
        out action "$ACTION"; out sha ""; out id ""
        note "Requested: $ACTION on $OOA_ENV."
        exit 0
        ;;
    *) die "unknown action '$ACTION'" ;;
esac
out action deploy
out sha "$sha"
out id "$id"
note "Deploying $id (commit $sha) to $OOA_ENV."
