# The cloud copy

One CommandCenter on our own server, for use during development: people open it in the browser and install only the
runner package on their PC. It runs the product's cloud mode (`ooa region start`, see
[infrastructure/09](../../../docs/infrastructure/09-saas-and-multi-region-operations.md)) with one workspace.

Every merge to `master` that passes CI goes live by itself. An update that does not start well is undone, **together with
its data**: a newer release may have upgraded the database, and an older one refuses a newer database.

| File | What it does |
| --- | --- |
| `setup-server.sh` | One-time set-up on Ubuntu 24.04, beside other sites. Can be run again |
| `ooa-product.service` | The service: own user, 2.5 GB memory, one processor, no private networks, no sight of the other sites' files |
| `nginx-cloud-copy.conf`, `updating.html` | The web address, and the page shown while an update restarts the service |
| `bin/deploy.sh`, `bin/rollback.sh`, `bin/backup.sh` | Update, go back one release, nightly backup |
| `bin/create-workspace.sh` | Makes a workspace with trial-size seats; the one-time password goes into a root-only file |
| `bin/ssh-gate.sh` | All that GitHub's key can do: `status`, `upload`, `deploy`, `rollback` |
| `test.sh` | Tries all of it on a throwaway machine (`cloud-copy-test.yml`). Never run it on a real server |
| `.github/workflows/deploy-cloud.yml` | The automatic update and the rollback button |

## Set up

1. On your own computer, make a key only for this: `ssh-keygen -t ed25519 -f cloud-copy-deploy -C cloud-copy-deploy -N ""`.
2. On the server, as root, from a copy of this folder: `bash setup-server.sh cloud.example.com dev "<the public key>"`.
3. DNS: an A record for `dev.cloud.example.com`. Then `certbot --nginx -d dev.cloud.example.com`.
4. Copy the master key and the operator token into the password manager. **Without the master key, the passwords stored in
   the workspaces are lost**, backups or not.
5. In GitHub: an environment `cloud-copy`, limited to the branch `master`, with the secrets `CLOUD_COPY_HOST`,
   `CLOUD_COPY_SSH_KEY` and `CLOUD_COPY_KNOWN_HOSTS` (from `ssh-keyscan -t ed25519 <server>`, checked against the
   server's own key). Then the repository variable `CLOUD_COPY` = `on`. Until then the workflow does nothing.
6. Actions > **Deploy the cloud copy** > Run workflow > `deploy`.
7. On the server: `/srv/ooa-product/bin/create-workspace.sh dev "Company"`, and sign in with the password from the file it names.

## Day to day

| You want to | Do |
| --- | --- |
| Go back one release | Actions > Deploy the cloud copy > `rollback`. The data of that moment comes back too. Work done since is kept in a backup, and a second `rollback` returns to it |
| Stop automatic updates | Set the variable `CLOUD_COPY` to anything but `on` |
| See what is wrong | `journalctl -u ooa-product -n 100` |
| Change these scripts | Merge, then run `setup-server.sh` again on the server. An update never replaces them |

Going back reaches one release only. The last 14 backups made before a change and the last 14 nightly ones are kept in
`/srv/ooa-product/backups`; copy them off the server as well.
