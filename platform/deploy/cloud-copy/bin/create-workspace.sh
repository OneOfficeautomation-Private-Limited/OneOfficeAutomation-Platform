#!/usr/bin/env bash
# Makes a workspace (a tenant) with trial-size seats. The administrator's one-time password goes into a file that only
# root can read, never on the screen: open it once, sign in, choose a new password, delete the file.
# Usage (root): create-workspace.sh <name> "<company>" [seats]
. "$(dirname "$(readlink -f "$0")")/common.sh"
need_root
NAME="${1:-}"; COMPANY="${2:-}"; SEATS="${3:-developer=2,attended_runner=2,unattended_runner=2}"
[[ "$NAME" =~ ^[a-z][a-z0-9-]{1,38}[a-z0-9]$ ]] && [ -n "$COMPANY" ] || { bad 'Usage: create-workspace.sh <name> "<company>" [seats]'; exit 1; }
umask 077
OUT="$BASE/shared/first-sign-in-$NAME.txt"
[ ! -e "$OUT" ] || { bad "$OUT is there already."; exit 1; }
JAVA_HOME="$(setting JAVA_HOME)" OOA_OP_TOKEN="$(cat "$BASE/shared/operator-token")" "$BASE/current/bin/ooa" region tenant create \
  --url http://127.0.0.1:8720 --token-env OOA_OP_TOKEN --slug "$NAME" --name "$COMPANY" --seats "$SEATS" > "$OUT" || { cat "$OUT" >&2; rm -f "$OUT"; exit 1; }
say "Workspace ready: https://$NAME.$(setting OOA_DOMAIN)"
say "The one-time password is in $OUT"
