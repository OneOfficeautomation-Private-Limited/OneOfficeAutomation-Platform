#!/usr/bin/env bash
# GitHub Actions: the SSH set-up for the deployment key (deploy-cloud.yml). Afterwards `ssh ooa-cloud "<request>"`
# reaches gate.sh on the server. Needs KEY (the private key), KNOWN_HOSTS and VPS_HOST in the environment.
set -euo pipefail
: "${KEY:?the secret OOA_CLOUD_DEPLOY_KEY is missing (environment dev-cloud)}"
: "${KNOWN_HOSTS:?the secret VPS_KNOWN_HOSTS is missing}"
: "${VPS_HOST:?the secret VPS_HOST is missing}"
install -d -m 700 ~/.ssh
( umask 077
  printf '%s\n' "$KEY" > ~/.ssh/ooa_cloud_key
  printf '%s\n' "$KNOWN_HOSTS" > ~/.ssh/ooa_cloud_known_hosts
  cat > ~/.ssh/config <<CONFIG
Host ooa-cloud
    HostName $VPS_HOST
    User ${DEPLOY_USER:-ooa-deploy}
    IdentityFile ~/.ssh/ooa_cloud_key
    IdentitiesOnly yes
    UserKnownHostsFile ~/.ssh/ooa_cloud_known_hosts
    StrictHostKeyChecking yes
    BatchMode yes
    ConnectTimeout 20
    ServerAliveInterval 30
    ServerAliveCountMax 20
CONFIG
)
echo "SSH set up for the deployment key."
