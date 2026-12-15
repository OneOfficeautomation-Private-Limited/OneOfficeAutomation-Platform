#!/usr/bin/env bash
# The only thing GitHub's deployment key may do (authorized_keys: command="..."). It accepts these four commands and nothing else:
#   status                         the commit that is live ("none" when there is none)
#   upload <commit> <sha256>       the package on standard input, kept only when its checksum matches
#   deploy <commit>                make an uploaded package live
#   rollback                       the release before the current one, with its data
. "$(dirname "$(readlink -f "$0")")/common.sh"
read -r -a A <<< "${SSH_ORIGINAL_COMMAND:-}"
case "${A[0]:-} ${#A[@]}" in
  "status 1") ID="$(current_id)"; echo "${ID:-none}" ;;
  "upload 3")
    valid_id "${A[1]}" && [[ "${A[2]}" =~ ^[0-9a-f]{64}$ ]] || { bad "upload <commit> <sha256>"; exit 1; }
    umask 077
    PART="$(mktemp "$BASE/incoming/.part-XXXXXX")"; trap 'rm -f "$PART"' EXIT
    head -c 1500000000 > "$PART"
    echo "${A[2]}  $PART" | sha256sum -c --status - || { bad "The checksum does not match; the upload was dropped."; exit 1; }
    mv "$PART" "$BASE/incoming/${A[1]}.zip"; say "Received ${A[1]}" ;;
  "deploy 2") valid_id "${A[1]}" || { bad "deploy <commit>"; exit 1; }; exec sudo -n "$BASE/bin/deploy.sh" "${A[1]}" ;;
  "rollback 1") exec sudo -n "$BASE/bin/rollback.sh" ;;
  *) bad "Not allowed."; exit 1 ;;
esac
