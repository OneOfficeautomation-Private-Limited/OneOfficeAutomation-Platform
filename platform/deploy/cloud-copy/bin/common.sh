# shellcheck shell=bash
# Shared by the cloud copy's scripts (sourced, not run). See ../README.md.
set -euo pipefail

BASE="${OOA_CLOUD_BASE:-/srv/ooa-product}"
SERVICE=ooa-product
DBNAME=ooa_product
DBUSER=ooa_product
ENVFILE="$BASE/shared/product.env"
HISTORY="$BASE/shared/history.log"     # one line per change: time, release now live, release before, backup made just before
KEEP_RELEASES=5
KEEP_BACKUPS=14
HEALTH_TRIES="${OOA_HEALTH_TRIES:-90}" # 2 seconds each: a first start makes every table

say() { echo "==> $*"; }
bad() { echo "!! $*" >&2; }
need_root() { [ "$(id -u)" = 0 ] || { bad "Run as root."; exit 1; }; }
one_at_a_time() { exec 9>"$BASE/shared/lock"; flock -w 1800 9 || { bad "Another update, rollback or backup is still running."; exit 1; }; }

# one value of the settings file, without running the file
setting() { sed -n "s/^$1=//p" "$ENVFILE" | tail -n 1; }

valid_id() { [[ "$1" =~ ^[0-9a-f]{40}$ ]]; }
current_id() { local t; t="$(readlink "$BASE/current" 2>/dev/null || true)"; [ -n "$t" ] && basename "$t" || true; }

sql() { (cd / && runuser -u postgres -- psql -v ON_ERROR_STOP=1 -qAt "$@"); }

# The workspaces that must answer: read from the database, because the server itself says "ok" even when one failed to open.
workspaces() {
  [ "$(sql -d "$DBNAME" -c "SELECT to_regclass('ooa_catalog.tenants') IS NOT NULL")" = t ] || return 0
  sql -d "$DBNAME" -c "SELECT slug FROM ooa_catalog.tenants WHERE status = 'active' ORDER BY slug"
}

answers() { [ "$(curl -s -o /dev/null -m 10 -w '%{http_code}' -H "Host: $1" "http://127.0.0.1:8720$2" || true)" = 200 ]; }

healthy() {
  local domain slug ok; domain="$(setting OOA_DOMAIN)"
  for _ in $(seq 1 "$HEALTH_TRIES"); do
    ok=1
    if answers "$domain" /healthz; then
      for slug in $(workspaces); do answers "$slug.$domain" /api/health/ready || { ok=0; WAITING="workspace $slug"; }; done
    else ok=0; WAITING="the server"; fi
    [ "$ok" = 1 ] && return 0
    sleep 2
  done
  bad "Not ready: $WAITING"
  return 1
}

switch_to() { ln -sfn "$BASE/releases/$1" "$BASE/current.new"; mv -Tf "$BASE/current.new" "$BASE/current"; }

# Database and data folder in one folder backups/<time>-<label>. The service must be stopped, so both belong together.
make_backup() {
  local dir; dir="$BASE/backups/$(date -u +%Y%m%dT%H%M%SZ)-$1"
  install -d -m 700 "$dir.part"
  (cd / && runuser -u postgres -- pg_dump -Fc "$DBNAME") > "$dir.part/database.dump"
  tar -C "$BASE" -czf "$dir.part/data.tgz" data
  mv "$dir.part" "$dir"
  BACKUP="$(basename "$dir")"
  say "Backup made: $BACKUP"
}

# Puts a backup back. The service must be stopped. The data folder in use is kept beside until the new one is complete.
restore_backup() {
  local dir="$BASE/backups/$1"
  [ -s "$dir/database.dump" ] && [ -s "$dir/data.tgz" ] || { bad "Backup $1 is missing or incomplete."; return 1; }
  say "Putting back the data of $1"
  rm -rf "$BASE/restore"; install -d -m 700 "$BASE/restore"
  tar -C "$BASE/restore" -xzpf "$dir/data.tgz" || return 1
  (cd / && runuser -u postgres -- dropdb --if-exists --force "$DBNAME") || return 1
  (cd / && runuser -u postgres -- createdb -O "$DBUSER" "$DBNAME") || return 1
  (cd / && runuser -u postgres -- pg_restore --exit-on-error -d "$DBNAME") < "$dir/database.dump" || return 1
  rm -rf "$BASE/data"; mv "$BASE/restore/data" "$BASE/data"; rmdir "$BASE/restore"
}

record() { echo "$(date -u +%FT%TZ) $1 ${2:--} $3" >> "$HISTORY"; }

tidy() {
  local live before n=0 r b
  live="$(current_id)"; before="$(tail -n 1 "$HISTORY" 2>/dev/null | awk '{print $3}')"
  for r in $(ls -1t "$BASE/releases"); do
    n=$((n + 1))
    if [ "$n" -gt "$KEEP_RELEASES" ] && [ "$r" != "$live" ] && [ "$r" != "$before" ]; then rm -rf "${BASE:?}/releases/$r"; fi
  done
  # nightly backups and the ones made before a change are counted apart, so many updates in a day push no nightly out
  for b in $(ls -1 "$BASE/backups" | grep -E '^20[0-9]{6}T.*-nightly$' | sort -r | tail -n +$((KEEP_BACKUPS + 1))) \
           $(ls -1 "$BASE/backups" | grep -E '^20[0-9]{6}T' | grep -v -- '-nightly$' | sort -r | tail -n +$((KEEP_BACKUPS + 1))); do rm -rf "${BASE:?}/backups/$b"; done
}
