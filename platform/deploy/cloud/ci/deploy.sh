#!/usr/bin/env bash
# GitHub Actions: sends the request of deploy-cloud.yml to the server's gate. In: ACTION (deploy, back-to-master,
# rollback), ID, PACKAGE_DIR (with the ooa-setup-*.zip, for deploy), OOA_ENV. The server backs up, switches, checks
# every workspace and undoes a version that is not healthy (release.sh); a failure here fails the job.
set -euo pipefail
note() { echo "$*"; echo "$*" >> "$GITHUB_STEP_SUMMARY"; }
# ssh's own exit 255 is a failed connection, not a failed request: the upload (safe to send again) is tried three times
upload() {
    local i rc
    for i in 1 2 3; do
        rc=0; ssh -o ConnectTimeout=20 ooa-cloud "upload $OOA_ENV $ID $1" < "$2" || rc=$?
        (( rc == 255 )) || return "$rc"
        echo "ssh could not reach the server during the upload (try $i of 3)" >&2
        (( i == 3 )) || sleep $(( i * 15 ))
    done
    note "**The server could not be reached over ssh; nothing was changed on it.** Re-run this job when it answers."
    return 255
}
rc=0
case "$ACTION" in
    deploy)
        zips=("$PACKAGE_DIR"/ooa-setup-*.zip)
        [[ -f "${zips[0]}" ]] || { echo "::error::no setup package was built"; exit 1; }
        sha="$(sha256sum "${zips[0]}" | cut -d' ' -f1)"
        note "Uploading $(basename "${zips[0]}") ($(du -h "${zips[0]}" | cut -f1)) as $ID"
        upload "$sha" "${zips[0]}"
        ssh -o ConnectTimeout=20 ooa-cloud "deploy $OOA_ENV $ID" || rc=$?
        if (( rc == 3 )); then note "**$ID was not healthy and was undone: the version before it is live again.**"; fi
        # not tried again: the server may have started the switch; the status below shows where it stands
        if (( rc == 255 )); then note "**The connection to the server broke during the deploy.** Check the status below before re-running."; fi
        ;;
    back-to-master) ssh ooa-cloud "back-to-master $OOA_ENV" || rc=$? ;;
    rollback) ssh ooa-cloud "rollback $OOA_ENV" || rc=$? ;;
    *) echo "::error::unknown action '$ACTION'"; exit 1 ;;
esac
{
    echo
    echo '```'
    ssh ooa-cloud "status $OOA_ENV" || true
    echo '```'
} | tee -a "$GITHUB_STEP_SUMMARY"
exit "$rc"
