#!/usr/bin/env bash
# OOA test environment - Stage 1: READ-ONLY inventory.
# Run it as root on the VPS. It installs, edits, restarts and reloads nothing,
# and it prints NAMES ONLY: no values from any settings file, key or password.
set +e
export LC_ALL=C
EXCL=( -path '*/node_modules' -prune -o -path '*/.git' -prune -o )
h()  { printf '\n## %s\n\n' "$1"; }
run(){ printf '```\n'; "$@" 2>&1; printf '```\n'; }

echo "# OOA VPS inventory (stage 1, read-only)"
echo; echo "Host: $(hostname)  -  collected: $(date -u '+%Y-%m-%d %H:%M UTC')"

h "1. System"
run bash -c 'lsb_release -a 2>/dev/null; echo "CPUs: $(nproc)"; echo; free -h; echo; df -h -x tmpfs -x devtmpfs -x squashfs'

h "2. nginx"
run bash -c '
nginx -v 2>&1
echo; echo "sites-available:"; ls -1 /etc/nginx/sites-available
echo; echo "sites-enabled:";   ls -l /etc/nginx/sites-enabled | awk "NR>1{print \$9, \$10, \$11}"
echo; echo "server_name per site:"
for f in /etc/nginx/sites-available/*; do
  echo "- $(basename "$f"): $(grep -hoE "^\s*server_name[^;]*" "$f" | sed -E "s/^\s*server_name\s+//" | sort -u | tr "\n" " ")"
done
echo; echo "snippets:"; ls -1 /etc/nginx/snippets
echo; echo "sites including ooa-portal-gate.conf:"
grep -l "ooa-portal-gate.conf" /etc/nginx/sites-available/* 2>/dev/null | xargs -r -n1 basename'

h "3. Certificates (names, domains, expiry)"
run bash -c 'certbot certificates 2>/dev/null | grep -E "Certificate Name|Domains|Expiry Date"'

h "4. Processes (pm2, node)"
PM2LINE=$(ps -eo user:32,cmd | grep -m1 "[P]M2.*God Daemon")
printf '```\n'
ps -eo user:32,cmd | grep -m3 "[P]M2"
if [ -n "$PM2LINE" ]; then
  PU=$(awk '{print $1}' <<<"$PM2LINE")
  PH=$(grep -oE '\(([^)]+)\)' <<<"$PM2LINE" | tr -d '()')
  echo; echo "pm2 runs as: $PU   (PM2_HOME: $PH)"
  # Only talk to the EXISTING daemon; never let pm2 start a new one.
  if [ -S "$PH/rpc.sock" ]; then
    echo; sudo -u "$PU" -i env PM2_HOME="$PH" pm2 ls --no-color 2>&1
    echo; echo "node: $(sudo -u "$PU" -i node -v 2>&1)"
  else
    echo "pm2 socket not found at $PH - skipped pm2 ls so no new daemon is started"
  fi
else
  echo "No PM2 daemon found."
fi
echo "node (root PATH): $(node -v 2>&1)"
echo; echo "listening node processes:"; ss -tlnp 2>/dev/null | grep -E '"node' | awk '{print $4, $6}'
printf '```\n'

h "5. Portal folders"
run bash -c 'for d in /srv /srv/portals /srv/ooa /srv/portals-test; do echo "== $d"; ls -la "$d" 2>&1 | awk "NR>1{print \$1, \$3, \$4, \$9}"; done
for d in /srv/portals/*/; do echo "== $d"; ls -1 "$d"; done'

h "6. Databases"
run bash -c '
for s in mysql mariadb postgresql; do echo "$s: $(systemctl is-active $s 2>&1)"; done
echo; echo "MySQL/MariaDB database names (only if root socket login works without a password):"
mysql --connect-timeout=5 -N -e "SHOW DATABASES" </dev/null 2>&1 | sed "s/^/  /"
echo; echo "SQLite files under /srv (path, size):"
find /srv -path "*/node_modules" -prune -o -path "*/.git" -prune -o -type f \( -name "*.db" -o -name "*.sqlite" -o -name "*.sqlite3" \) -printf "  %p  %s bytes\n"'

h "7. Settings files under /srv (variable NAMES only)"
mapfile -t ENVS < <(find /srv "${EXCL[@]}" -type f \( -name '*.env' -o -name '.env' -o -name '.env.*' \) -print 2>/dev/null | sort)
printf '```\n'
for f in "${ENVS[@]}"; do
  echo "== $f  (owner $(stat -c '%U:%G %a' "$f"), sha256 $(sha256sum "$f" | cut -c1-16)...)"
  # Keep only lines that look like NAME=..., then cut everything from '=' on.
  grep -E '^[[:space:]]*(export[[:space:]]+)?[A-Za-z_][A-Za-z0-9_]*=' "$f" \
    | sed -E 's/^[[:space:]]*(export[[:space:]]+)?//; s/=.*//' | sed 's/^/  /'
done
printf '```\n'

h "8. Firewall and listening ports"
run bash -c 'ufw status verbose 2>&1; echo; ss -tlnp 2>/dev/null | awk "NR==1{print \"Local  Program\"; next}{p=\$6; sub(/,pid=.*/, \"\", p); print \$4, p}" | sort -u'

h "9. Users"
run bash -c 'getent passwd | awk -F: "\$3>=1000 && \$3<65534{print \$1, \$6, \$7}"; echo; if id ooatest >/dev/null 2>&1; then echo "ooatest: EXISTS ($(id ooatest))"; else echo "ooatest: does not exist"; fi'

h "10. Mail-related setting names (names only)"
printf '```\n'
for f in "${ENVS[@]}"; do
  n=$(grep -E '^[[:space:]]*(export[[:space:]]+)?[A-Za-z_][A-Za-z0-9_]*=' "$f" \
      | sed -E 's/^[[:space:]]*(export[[:space:]]+)?//; s/=.*//' \
      | grep -iE 'smtp|imap|pop3|mail|postmark|sendgrid|ses_|mailgun' | tr '\n' ' ')
  [ -n "$n" ] && echo "$f: $n"
done
printf '```\n'
echo; echo "_End of inventory. Nothing on the server was changed._"
