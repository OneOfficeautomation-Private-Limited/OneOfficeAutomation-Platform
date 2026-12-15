#!/usr/bin/env bash
# GitHub Actions: decides what deploy-cloud.yml does. In: ACTION (deploy-master, try-branch, back-to-master, rollback),
# BRANCH, RUN_SHA (the commit CI passed, empty when started by hand), OOA_ENV. Out ($GITHUB_OUTPUT): action
# (deploy, back-to-master, rollback or none), sha and id (m-<12 hex> or b-<12 hex>).
set -euo pipefail
out() { echo "$1=$2" >> "$GITHUB_OUTPUT"; }
note() { echo "$*"; echo "$*" >> "$GITHUB_STEP_SUMMARY"; }
stop() { note "$*"; out action none; exit 0; }
die() { echo "::error::$*"; exit 1; }

git fetch -q origin master
master="$(git rev-parse origin/master)"
case "$ACTION" in
    deploy-master)
        sha="${RUN_SHA:-$master}"
        [[ "$sha" == "$master" ]] || stop "A newer commit is on master ($master); its own CI run deploys it."
        id="m-${sha:0:12}"
        live="$(ssh ooa-cloud "current $OOA_ENV" || true)"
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
