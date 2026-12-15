#!/usr/bin/env bash
# Goes back to the release that was live before the current one, with the data of that moment. Work done since is lost
# from the live copy, but a backup of it is made first; running this again goes forward to it.
# Usage (root): rollback.sh
. "$(dirname "$(readlink -f "$0")")/common.sh"
need_root
one_at_a_time
NOW="$(current_id)"
LINE="$(tail -n 1 "$HISTORY" 2>/dev/null || true)"
read -r WHEN LIVE TARGET OLD <<< "$LINE" || true
[ -n "$NOW" ] && [ "${LIVE:-}" = "$NOW" ] && [ "${TARGET:--}" != - ] && [ -d "$BASE/releases/$TARGET" ] || { bad "There is no earlier release to go back to."; exit 1; }
[ -s "$BASE/backups/$OLD/database.dump" ] || { bad "The backup $OLD is gone, so going back is not possible."; exit 1; }
say "Going back from $NOW to $TARGET, with the data of $WHEN"
systemctl stop "$SERVICE" || true
make_backup "before-rollback" || { bad "The backup failed, so nothing was changed."; systemctl start "$SERVICE"; exit 1; }
SAFE="$BACKUP"
if restore_backup "$OLD"; then
  switch_to "$TARGET"
  systemctl reset-failed "$SERVICE" 2>/dev/null || true
  systemctl start "$SERVICE" || true
  if healthy; then record "$TARGET" "$NOW" "$SAFE"; tidy; say "Healthy. $TARGET is live."; exit 0; fi
  systemctl stop "$SERVICE" || true
fi
bad "Going back failed; returning to $NOW with its data."
restore_backup "$SAFE" || { bad "THE DATA COULD NOT BE PUT BACK. The backup is $BASE/backups/$SAFE"; exit 2; }
switch_to "$NOW"; systemctl reset-failed "$SERVICE" 2>/dev/null || true; systemctl start "$SERVICE" || true
healthy && bad "$NOW is live again."
exit 1
