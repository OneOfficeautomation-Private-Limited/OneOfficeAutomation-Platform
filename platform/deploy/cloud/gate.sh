#!/usr/bin/env bash
# The only program the deployment key may run (README.md). The key's line in ~ooa-deploy/.ssh/authorized_keys is
#   restrict,command="sudo -n /usr/local/lib/ooa-cloud/gate.sh" ssh-ed25519 AAAA...
# and sudo keeps SSH_ORIGINAL_COMMAND (/etc/sudoers.d/ooa-cloud-deploy). Accepted, nothing else:
#   current ENV                    the live release name
#   status ENV                     what runs and the last updates
#   upload ENV ID SHA256           the setup package on standard input; unpacked as release ID when the SHA-256 matches
#   deploy ENV ID                  release.sh ENV deploy ID
#   rollback ENV                   release.sh ENV rollback
#   back-to-master ENV             release.sh ENV back-to-master
set -euo pipefail
here="$(dirname "$(readlink -f "$0")")"
# shellcheck source=lib.sh
. "$here/lib.sh"

need_root
logger -t ooa-cloud-gate -- "request: ${SSH_ORIGINAL_COMMAND:-<none>}" || true
read -r -a w <<< "${SSH_ORIGINAL_COMMAND:-}"
[[ ${#w[@]} -ge 2 ]] || die "refused: expected one of current, status, upload, deploy, rollback, back-to-master with an environment"
verb="${w[0]}"
env="${w[1]}"
load_env "$env"
[[ -d "$OOA_ROOT" ]] || die "refused: the environment '$env' is not set up on this server"

args() { [[ ${#w[@]} -eq $1 ]] || die "refused: '$verb' takes $(( $1 - 1 )) argument(s)"; }

case "$verb" in
    current) args 2; current_id ;;
    status) args 2; "$here/release.sh" "$env" status ;;
    upload)
        args 4
        id="${w[2]}"; sha="${w[3]}"
        valid_id "$id"
        [[ "$sha" =~ ^[0-9a-f]{64}$ ]] || die "refused: the SHA-256 is 64 lower-case hex digits"
        limit=$((900 * 1024 * 1024))
        file="$OOA_INCOMING/$id.zip"
        rm -f "$file"
        head -c $((limit + 1)) > "$file"
        size="$(stat -c %s "$file")"
        (( size <= limit )) || { rm -f "$file"; die "refused: the package is larger than 900 MB"; }
        [[ "$(sha256sum "$file" | cut -d' ' -f1)" == "$sha" ]] || { rm -f "$file"; die "refused: the package's SHA-256 does not match (sent incompletely?)"; }
        rc=0
        "$here/release.sh" "$env" install "$file" "$id" || rc=$?
        rm -f "$file"
        exit "$rc"
        ;;
    deploy) args 3; valid_id "${w[2]}"; exec "$here/release.sh" "$env" deploy "${w[2]}" ;;
    rollback) args 2; exec "$here/release.sh" "$env" rollback ;;
    back-to-master) args 2; exec "$here/release.sh" "$env" back-to-master ;;
    *) die "refused: '$verb' is not something the deployment key may do" ;;
esac
