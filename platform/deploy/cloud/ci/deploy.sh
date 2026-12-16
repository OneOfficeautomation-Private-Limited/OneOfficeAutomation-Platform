#!/usr/bin/env bash
# GitHub Actions: sends the request of deploy-cloud.yml to the server's gate. In: ACTION (deploy, back-to-master,
# rollback), ID, PACKAGE_DIR (with the ooa-setup-*.zip, for deploy), OOA_ENV. The server backs up, switches, checks
# every workspace and undoes a version that is not healthy (release.sh); a failure here fails the job.
set -euo pipefail
note() { echo "$*"; echo "$*" >> "$GITHUB_STEP_SUMMARY"; }
rc=0
case "$ACTION" in
    deploy)
        zips=("$PACKAGE_DIR"/ooa-setup-*.zip)
        [[ -f "${zips[0]}" ]] || { echo "::error::no setup package was built"; exit 1; }
        sha="$(sha256sum "${zips[0]}" | cut -d' ' -f1)"
        note "Uploading $(basename "${zips[0]}") ($(du -h "${zips[0]}" | cut -f1)) as $ID"
        ssh ooa-cloud "upload $OOA_ENV $ID $sha" < "${zips[0]}"
        ssh ooa-cloud "deploy $OOA_ENV $ID" || rc=$?
        if (( rc == 3 )); then note "**$ID was not healthy and was undone: the version before it is live again.**"; fi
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
