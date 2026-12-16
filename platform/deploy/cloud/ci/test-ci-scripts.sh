#!/usr/bin/env bash
# Tests plan.sh and deploy.sh with a stand-in ssh (B4): a connection that fails (ssh's exit 255) is tried three times
# and then stops the job with a clear message; a request that fails is not retried; a working server deploys.
# Run from the repository root: bash platform/deploy/cloud/ci/test-ci-scripts.sh
# The checks are written in single quotes on purpose: check() evaluates them after each run.
# shellcheck disable=SC2016
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
t="$(mktemp -d)"; trap 'rm -rf "$t"' EXIT
mkdir -p "$t/bin" "$t/pkg"; echo x > "$t/pkg/ooa-setup-1.zip"
printf '#!/usr/bin/env bash\necho "ssh $*" >> "$SSH_LOG"; cat > /dev/null; exit "${SSH_RC:-255}"\n' > "$t/bin/ssh"
printf '#!/usr/bin/env bash\nexit 0\n' > "$t/bin/sleep"
chmod +x "$t/bin/ssh" "$t/bin/sleep"
export PATH="$t/bin:$PATH" SSH_LOG="$t/log" GITHUB_OUTPUT="$t/out" GITHUB_STEP_SUMMARY="$t/sum" OOA_ENV=dev RUN_SHA=
fail=0
check() { if eval "$2"; then echo "ok   $1"; else echo "FAIL $1"; fail=1; fi; }
run() { : > "$t/log"; : > "$t/out"; : > "$t/sum"; rc=0; "$@" < /dev/null > "$t/o" 2>&1 || rc=$?; calls=$(wc -l < "$t/log"); }

run env ACTION=deploy-master bash "$here/plan.sh"
check "plan: refused connection is tried 3 times, then stops" '(( rc == 1 && calls == 3 )) && grep -q "cannot be reached" "$t/o" && ! grep -q "action=deploy" "$t/out"'
run env ACTION=deploy-master SSH_RC=1 bash "$here/plan.sh"
check "plan: a server that answers with an error is asked once" '(( rc == 0 && calls == 1 )) && grep -q "action=deploy" "$t/out"'
run env ACTION=deploy-master SSH_RC=0 bash "$here/plan.sh"
check "plan: a server that answers deploys" '(( rc == 0 && calls == 1 )) && grep -q "action=deploy" "$t/out"'
run env ACTION=deploy ID=m-x PACKAGE_DIR="$t/pkg" bash "$here/deploy.sh"
check "deploy: refused upload is tried 3 times, nothing deployed" '(( rc == 255 && calls == 3 )) && grep -q "nothing was changed" "$t/sum" && ! grep -q "ooa-cloud deploy" "$t/log"'
run env ACTION=deploy ID=m-x PACKAGE_DIR="$t/pkg" SSH_RC=0 bash "$here/deploy.sh"
check "deploy: upload, deploy and status once each" '(( rc == 0 && calls == 3 ))'
exit "$fail"
