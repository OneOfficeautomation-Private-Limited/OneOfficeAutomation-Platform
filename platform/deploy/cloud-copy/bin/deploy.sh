#!/usr/bin/env bash
# Makes an uploaded release live: unpack, stop, back up, switch, start, check. When the new release is not healthy, the
# release before it AND its data are put back: a new release may have upgraded the database, which an older one refuses.
# Usage (root): deploy.sh <commit>        the package is in /srv/ooa-product/incoming/<commit>.zip
. "$(dirname "$(readlink -f "$0")")/common.sh"
need_root
ID="${1:-}"; valid_id "$ID" || { bad "Usage: deploy.sh <commit id, 40 characters>"; exit 1; }
ZIP="$BASE/incoming/$ID.zip"; REL="$BASE/releases/$ID"
one_at_a_time
[ "$(current_id)" != "$ID" ] || { say "$ID is live already."; rm -f "$ZIP"; exit 0; }
[ -f "$ZIP" ] || { bad "No package for $ID."; exit 1; }

say "Unpacking $ID"
TMP="$(mktemp -d "$BASE/releases/.new-XXXXXX")"; trap 'rm -rf "$TMP"' EXIT
unzip -q "$ZIP" -d "$TMP"
[ "$(ls -1 "$TMP" | wc -l)" = 1 ] || { bad "The package must hold one folder."; exit 1; }
TOP="$TMP/$(ls -1 "$TMP")"
for f in bin/ooa bin/ooa.bat lib Install-OOA.ps1 runtime; do [ -e "$TOP/$f" ] || { bad "The package lacks $f; it must be the setup package."; exit 1; }; done
if find "$TOP" \( -name 'vendor-tools*' -o -name private.key -o -name '*.lic' \) | grep -q .; then bad "The package holds vendor files; refused."; exit 1; fi
# the program belongs to root and is read-only for the service; links could point outside it
if find "$TOP" -type l | grep -q .; then bad "The package holds links; refused."; exit 1; fi
chown -R root:root "$TOP"; chmod -R u=rwX,go=rX "$TOP"; chmod 755 "$TOP/bin/ooa"
rm -rf "$REL"; mv "$TOP" "$REL"; touch "$REL"

PREVIOUS="$(current_id)"
say "Stopping (now live: ${PREVIOUS:-none})"
systemctl stop "$SERVICE" || true
make_backup "before-${ID:0:12}" || { bad "The backup failed, so nothing was changed."; [ -z "$PREVIOUS" ] || systemctl start "$SERVICE"; exit 1; }

switch_to "$ID"
systemctl reset-failed "$SERVICE" 2>/dev/null || true
systemctl start "$SERVICE" || true
if healthy; then
  record "$ID" "$PREVIOUS" "$BACKUP"
  rm -f "$ZIP"; tidy
  say "Healthy. $ID is live."
  exit 0
fi

bad "The new release is not healthy. Its last lines:"
journalctl -u "$SERVICE" -n 40 --no-pager >&2 || true
systemctl stop "$SERVICE" || true
rm -f "$ZIP"
restore_backup "$BACKUP" || { bad "THE DATA COULD NOT BE PUT BACK. The backup is $BASE/backups/$BACKUP"; exit 2; }
if [ -n "$PREVIOUS" ]; then
  switch_to "$PREVIOUS"
  systemctl reset-failed "$SERVICE" 2>/dev/null || true
  systemctl start "$SERVICE" || true
  if healthy; then bad "The release before it is live again, with its data: $PREVIOUS"; else bad "The release before it does not answer either. See: journalctl -u $SERVICE"; fi
else rm -f "$BASE/current"; bad "There was no release before it; the service is stopped."; fi
exit 1
