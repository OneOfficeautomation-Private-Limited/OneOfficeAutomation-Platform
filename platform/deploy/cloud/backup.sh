#!/usr/bin/env bash
# Backups of one cloud environment (README.md): its PostgreSQL database and data folder. As root:
#   backup.sh ENV nightly             the nightly backup (systemd timer ooa-cloud-ENV-backup), then old ones are removed
#   backup.sh ENV now                 a backup by hand
#   backup.sh ENV list                the backups, newest first
#   backup.sh ENV restore NAME --yes  put a backup back: the service stops, a backup of the present state is taken
#                                     first, then the data and the program version of NAME come back
# The vault master key is not in the backups: it stays in /etc/ooa-cloud/ENV/ooa.env and the owner's password manager.
set -euo pipefail
# shellcheck source=lib.sh
. "$(dirname "$(readlink -f "$0")")/lib.sh"

need_root
[[ $# -ge 2 ]] || die "usage: backup.sh ENV nightly|now|list|restore NAME --yes"
load_env "$1"
verb="$2"
shift 2

case "$verb" in
    nightly)
        take_lock 3600
        if [[ -z "$(current_id)" ]]; then say "nothing is installed yet"; exit 0; fi
        dir="$(backup_create nightly)"
        prune_backups
        say "backup taken: $(basename "$dir") ($(du -sh "$dir" | cut -f1))"
        ;;
    now)
        take_lock
        dir="$(backup_create manual)"
        say "backup taken: $dir"
        ;;
    list)
        for d in $(backup_dirs); do
            printf '%-40s %-16s %-8s %s\n' "$(basename "$d")" "$(meta_get "$d" release)" "$(du -sh "$d" | cut -f1)" \
                "$( [[ -f "$d/keep" ]] && echo 'kept for back-to-master')"
        done
        ;;
    restore)
        [[ $# -eq 2 && "$2" == "--yes" ]] || die "usage: backup.sh ENV restore NAME --yes (everything done since that backup is replaced)"
        [[ "$1" =~ ^[0-9]{8}-[0-9]{6}-[a-z-]+(-[0-9]+)?$ ]] || die "no backup named '$1' (backup.sh $OOA_ENV list)"
        dir="$OOA_BACKUPS/$1"
        [[ -d "$dir" ]] || die "no backup named '$1' (backup.sh $OOA_ENV list)"
        take_lock
        release="$(meta_get "$dir" release)"
        [[ -d "$OOA_RELEASES/$release" ]] || die "the program version $release of that backup is no longer on the server"
        systemctl stop "$OOA_SERVICE" || true
        safety="$(backup_create before-restore)"
        say "the present state is kept as $(basename "$safety")"
        backup_restore "$dir"
        switch_to "$release"
        systemctl start "$OOA_SERVICE"
        if check_health 300; then
            sync_sites
            log_deploy "restore $(basename "$dir") -> $release"
            say "restored $(basename "$dir"); live: $release"
        else
            log_deploy "restore-unhealthy $(basename "$dir") -> $release"
            die "restored, but not healthy; see journalctl -u $OOA_SERVICE"
        fi
        ;;
    *) die "unknown command '$verb'" ;;
esac
