# Our own hosted One CommandCenter (cloud environments)

These scripts run the product as a hosted service on our own Ubuntu server, the way customers will use it later:
one **region** (the product's multi-tenant mode, `ooa region start`) serves many **workspaces**, each at its own address
`NAME.<environment domain>`, with its own database schema and key. People sign in with a browser; their runners
connect out to the workspace address. See also `docs/infrastructure/09-saas-and-multi-region-operations.md`.

Today there is one environment, **dev** (`env/dev.env`): every green merge to `master` goes live there by itself.
A Test or Prod environment later is another `env/NAME.env` and a run of `setup.sh NAME`.

## What runs where

| On the server | What |
|---|---|
| `/srv/ooa-cloud/ENV/releases/<id>/` | Program versions: the setup package unpacked. `m-<12 hex>` is a master commit, `b-<12 hex>` a branch tried out |
| `/srv/ooa-cloud/ENV/current`, `previous` | Links to the live version and the one before it |
| `/srv/ooa-cloud/ENV/data/` | The region's data folder (workspace files, settings `config/ooa-region.properties`) |
| `/srv/ooa-cloud/ENV/backups/` | Database dump and data folder, nightly and before every update; 14 kept |
| `/etc/ooa-cloud/ENV/` (root only) | `ooa.env` (vault master key, database password), `operator-token`, `egress.nft`, one-time passwords |
| `/usr/local/lib/ooa-cloud/` | These scripts, copied by `setup.sh` |
| systemd `ooa-cloud-ENV` | The region, as user `ooa-ENV`, on `127.0.0.1:PORT` only; 2.5 GB memory and one processor at most |
| systemd `ooa-cloud-ENV-backup.timer` | The nightly backup |
| nginx `ooa-cloud-ENV.conf` + `/etc/nginx/ooa-cloud-ENV.d/NAME.conf` | One HTTPS site per workspace with its own Let's Encrypt certificate; `/api/operator/` refused; a holding page while the program restarts; search engines asked not to list it |
| PostgreSQL database `ooa_ENV` | All workspaces, one schema each |
| user `ooa-deploy` | The deployment key's user: it may only run `gate.sh` |

The program runs as a normal systemd service, not in Docker, under its own user, which cannot read the other sites'
files. Its outgoing connections to private, internal and cloud-metadata addresses are refused (`templates/egress.nft`),
as the cloud guide asks.

## How a change goes live

`.github/workflows/deploy-cloud.yml`, after CI passes on a push to `master`:

1. **plan**: asks the server what is live; stops when only documents changed, a newer commit is already on master, or a
   macOS test of the commit failed (`macos.yml`; a run that got no macOS machine at GitHub does not count).
2. **build** (Windows): `gradlew :cli:setupDistZip`, the package with its own Java, so the console's
   **Connect to my computer** offers a working runner installer and runners update from the same files.
3. **deploy**: uploads the package with its SHA-256 and asks the server to deploy it. `release.sh`:
   stops the program, **backs up the database and data folder**, switches `current`, starts, and checks that every
   workspace answers `/api/health/ready`. When one does not, **the old version and its data come back** and the job fails.

Each update means a short interruption: nginx shows the holding page, runners reconnect by themselves, and an agent
running at that moment may need to be run again.

By hand, in GitHub: **Actions > Deploy to the cloud (Dev) > Run workflow**:

| Action | What happens |
|---|---|
| `deploy-master` | The newest master commit |
| `try-branch` + branch | A branch goes live after a backup. `back-to-master`, or the next deploy from master, ends the try-out and **puts back the data from before it** |
| `back-to-master` | Ends a branch try-out |
| `rollback` | The version before the live one, with the data from before it. Work done since is lost (a backup of it is kept) |

## Commands on the server (as root)

```
release.sh ENV status                       what runs, the last backups and updates, each workspace's health
workspace.sh ENV create NAME "Company"      a new workspace; its one-time admin password is kept, not printed
workspace.sh ENV show-password NAME         shows that password once, then deletes it
workspace.sh ENV list
workspace.sh ENV recreate NAME --yes        delete it and create it empty again (to go through the first day again)
workspace.sh ENV delete NAME --yes
backup.sh ENV now | list
backup.sh ENV restore NAME --yes            a backup back, after a backup of the present state
release.sh ENV rollback | back-to-master
```

All of them are in `/usr/local/lib/ooa-cloud/`. Only one update, restore or backup runs at a time.

## First set-up of a server

1. DNS: an `A` record `*.dev.cloud` pointing at the server (one record for every workspace).
2. On the server, as root, with a copy of this folder from the commit to install:
   ```
   curl -fsSL https://github.com/OneOfficeautomation-Private-Limited/OneOfficeAutomation-Platform/archive/COMMIT.tar.gz | tar -xz
   bash OneOfficeAutomation-Platform-COMMIT/platform/deploy/cloud/setup.sh dev --deploy-key-file /root/ooa-cloud-deploy.pub
   ```
   It installs Java 21, PostgreSQL and nftables when missing, and makes the users, folders, secrets, database,
   service, nightly backup, nginx site and the deployment key's limits. It is safe to run again, and must be run again
   after these scripts change: the deployment key cannot change them.
3. Copy the `OOA_MASTER_KEY` line of `/etc/ooa-cloud/dev/ooa.env` into the password manager. **Without it, stored
   passwords cannot be recovered after a server loss.** Backups do not hold it.
4. GitHub: environment **dev-cloud** (Settings > Environments), deployment branches limited to `master`, secret
   `OOA_CLOUD_DEPLOY_KEY` = the private half of the deployment key. `VPS_HOST` and `VPS_KNOWN_HOSTS` are organisation secrets.
5. **Actions > Deploy to the cloud (Dev) > Run workflow > deploy-master**, then `workspace.sh dev create NAME "Company"`.
6. Switch on the automatic deploy: repository variable `OOA_CLOUD_DEV_DEPLOY` = `on` (Settings > Secrets and variables >
   Actions > Variables). Until then a merge to master deploys nothing; any other value switches it off again.

## Document Automation

Switched on with `OOA_DOCFLOW=on` (on in `env/dev.env`; off when unset). `docflow.sh` runs one DocFlow beside the
environment for all its workspaces; DocFlow keeps each workspace's documents, processes and routing apart, and a
workspace cannot point Document Automation anywhere else.

- **Its own parts**: Linux user `ooa-docflow-ENV`, service `ooa-docflow-ENV` on `127.0.0.1:8085`, PostgreSQL database
  `docflow_ENV`, folder `/srv/ooa-cloud/ENV/docflow/` (one Python environment per version, `current`, `data`), memory
  and CPU limits, and its own outgoing-traffic rules (`templates/docflow-egress.nft`: no private or metadata addresses).
- **Secrets** in `/etc/ooa-cloud/ENV/docflow.env` (root only): the service token, the database password and
  `DOCAUTO_FILE_KEY`, which encrypts stored documents. **Copy `DOCAUTO_FILE_KEY` into the password manager**: backups
  do not hold it.
- **The product finds it** through a systemd drop-in (`ooa-cloud-ENV.service.d/docflow.conf`) that sets
  `OOA_DOCFLOW_URL` and `OOA_DOCFLOW_TOKEN`; the product's own unit is unchanged. Browsers never see DocFlow or its token.
- **Version**: each deploy reads `pinned` from `docflow-compat.properties` inside the release and, when it differs,
  downloads that tag of DocFlow's repository and builds it while the old one still serves; the switch happens with
  the product's. DocFlow runs in managed mode, so it never updates itself.
- **Backups, undo, rollback and restore** include its database, files and version: an undone update brings the
  previous DocFlow back with its data.
- **Checks**: after each switch DocFlow must answer `/health` (its database included) as the expected version, or the
  update is undone like any other.

To switch it off again: `OOA_DOCFLOW=off` in `/etc/ooa-cloud/ENV/settings.env`, run `setup.sh ENV`, then
`systemctl disable --now ooa-docflow-ENV` and remove the drop-in. Its data stays until removed by hand.

## OneChat model

Studio's assistant can write agents with OneChat's own flow-writing model. `onechat.sh` runs OneChat's model server
beside an environment when `OOA_ONECHAT=on` (Dev: on); the product never depends on it, and a workspace whose model
connection fails falls back to its other model (Settings > AI assistants > Studio assistant).

- **Parts**: Linux user `ooa-onechat-ENV`, service `ooa-onechat-ENV` on 127.0.0.1:8765 (`OOA_ONECHAT_PORT`), folder
  `/srv/ooa-cloud/ENV/onechat/` (`packs/`, `current`, `data/`), memory and CPU limits (`OOA_ONECHAT_MEMORY_MAX`,
  `OOA_ONECHAT_CPU_QUOTA`: one CPU). **No outgoing traffic at all** (`templates/onechat-egress.nft`): the model needs
  no network, and it cannot pass a request to an outside AI service around the platform's AI controls.
- **Token**: every model call needs `OOA_ASSISTANT_TOKEN` from `/etc/ooa-cloud/ENV/onechat.env` (root only, made once).
  It can be made again at any time (delete the line, run setup, update the workspaces' connections): nothing is
  encrypted with it.
- **Packs**: OneChat's repository is private and its model lives on Google Drive, so the server never downloads them.
  A pack is built on the computer where the model is, with `tools/onechat-pack.sh` (OneChat's tracked code at a commit,
  the nanochat code, the model's tokenizer and checkpoints, the flow schema), copied to `/srv/ooa-cloud/ENV/incoming/`
  and installed: `onechat.sh ENV install PACK SHA256`. Before use it is checked: SHA-256, layout, no links, and every
  weight a real number (a training run that went wrong leaves NaN everywhere and still loads). A pack that does not
  become ready is undone: the one before keeps serving. `onechat.sh ENV use VERSION` goes back to an older pack; the
  last 3 and any a backup names are kept.
- **A workspace uses it** through a model connection: `onechat.sh ENV connection` prints what to enter (Settings >
  Model connections: OpenAI-compatible, `http://127.0.0.1:8765/v1`, model `ooa-flow-assistant`, the token as its key;
  then Settings > AI assistants > Studio assistant > Model). Every workspace of the environment shares the one token:
  right for Dev, where the owner is the only user; before customers each workspace needs its own (open item).
- **Backups** hold its data (`data/`: feedback for training) and the pack's name; the pack itself is not backed up
  (it is rebuilt from its sources).
- **Switch off**: `OOA_ONECHAT=off` in `/etc/ooa-cloud/ENV/settings.env`, run `setup.sh ENV`, then
  `systemctl disable --now ooa-onechat-ENV`.

## Tests

`.github/workflows/cloud-scripts.yml` runs ShellCheck and `ci/scenario.sh` whenever these files change: a throwaway
Ubuntu machine set up in test mode (plain HTTP, `NAME.dev.cloud.test`), the gate and what it refuses, a first deploy,
workspaces through nginx, a broken update that is undone, a good update, backup and restore, a rollback, a branch
try-out and back, the nightly backup, the holding page and the outgoing-traffic rules. `ci/scenario-docflow.sh`
does the same with Document Automation switched on, and `ci/scenario-onechat.sh` with OneChat and a stand-in model
server (`ci/onechat-standin/`) in place of OneChat's private code and model. Never run `scenario.sh` on a
real server.

## Limits

- One server: a failure of the server stops every workspace until it is restored. Prod will run on its own servers.
- Workspaces cannot upload their own toolkits, and the server does not connect to private addresses; a runner does that.
- Restoring one workspace alone is not possible: a restore puts back every workspace of the environment.
