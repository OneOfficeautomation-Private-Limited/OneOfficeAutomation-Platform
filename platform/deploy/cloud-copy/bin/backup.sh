#!/usr/bin/env bash
# The nightly backup (/etc/cron.d/ooa-product): database and data folder, the service stopped for that moment so they
# belong together.  Usage (root): backup.sh [label]
. "$(dirname "$(readlink -f "$0")")/common.sh"
need_root
LABEL="${1:-nightly}"; [[ "$LABEL" =~ ^[a-z0-9-]{1,30}$ ]] || { bad "The label is lower-case letters, digits and hyphens."; exit 1; }
one_at_a_time
RUNNING=0; systemctl is-active --quiet "$SERVICE" && RUNNING=1
systemctl stop "$SERVICE" || true
OK=1; make_backup "$LABEL" || OK=0
if [ "$RUNNING" = 1 ]; then systemctl start "$SERVICE"; healthy || OK=0; fi
[ "$OK" = 1 ] || { bad "The backup or the restart after it failed."; exit 1; }
tidy
