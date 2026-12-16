# Install and set up checklist

**Audience:** whoever installs ONEOFFICEAUTOMATION (OOA) for an organisation, and the administrator who prepares it
for its first users.

Until 16 Dec 2026 this checklist was a page in One CommandCenter (Setup > Install and set up). It now lives here, so
that after the first install everyone works only in **Build**, **Run**, **Manage** and **Monitor**. Work through the
four phases in order; each step says what to do and how to tell it is done.

On a cloud workspace run by ONEOFFICEAUTOMATION, phase 1 is already done for you: start at
[phase 2](#phase-2-people-and-runners).

## Contents

1. [Phase 1: the server](#phase-1-the-server)
2. [Phase 2: people and runners](#phase-2-people-and-runners)
3. [Phase 3: developers and AI](#phase-3-developers-and-ai)
4. [Phase 4: a first run](#phase-4-a-first-run)
5. [On a cloud workspace](#on-a-cloud-workspace)
6. [Related guides](#related-guides)

---

## Phase 1: the server

### 1.1 Install One CommandCenter

Install it on the server with the Windows setup package or the MSI, as a service on Linux, or from the container
image. See [Installation on Windows](../infrastructure/02-installation-windows.md).

**Done when:** the console opens at the server's address and you can sign in as the first administrator.
`ooa check` on the server lists what is ready and what is missing.

### 1.2 Connect the database

The built-in database is for trying OOA only. For real use, create an empty database in SQL Server or PostgreSQL,
then on the server run:

```
ooa db configure --engine sqlserver --host <server> --database <name> --user <app account> --setup-user <setup account>
```

and restart One CommandCenter. After every update: stop One CommandCenter, back up the database, run `ooa db migrate`,
then start it again.

**Done when:** `ooa db test` connects to your SQL Server or PostgreSQL database, and `ooa check` says the schema is up to date.

### 1.3 Turn on HTTPS and set the public address

Use your company's certificate with `ooa tls configure` (a .pfx or .p12 with its private key). For a test server only,
`ooa tls self-signed` makes one (browsers warn, and runners then need `--ca`). Restart One CommandCenter, then set
**Public address** in **Manage > Platform** (General) to the address people and runners use, such as
`https://ooa.example.com`.

**Done when:** the console opens over `https://` without a warning, and the public address is set.

### 1.4 Install the licence

Open **Manage > Licenses** and upload the licence file you received. Without one, the server runs as an evaluation.

**Done when:** Manage > Licenses shows your company as the licensee and the seats it bought.

## Phase 2: people and runners

### 2.1 Add people and choose how they sign in

Add people and give them roles in **Manage > People**, or connect your identity provider (OpenID Connect or SAML) in
**Manage > Platform** so people sign in with their company account. See the
[Administrator's guide](06-administrators-guide.md).

**Done when:** at least one other person can sign in, or single sign-on is on.

### 2.2 Install runners on the worker machines

Each computer that runs agents needs a runner. The quickest way: in the console, open **your name > My devices >
Connect to my computer** (or **Run > Runners > Create runner** for another machine) and download the ready runner
installer; the address and a one-time key are already in it. Unzip it on the machine and double-click `Install.cmd`.

With OOA already installed on the machine, register it by hand with a registration key:

```
ooa agent register --url https://<your One CommandCenter> --key <registration key>
ooa agent install-task
```

See the [Runner guide](07-runner-guide.md) for unattended runners, services and pools.

**Done when:** **Run > Runners** shows the runner online.

## Phase 3: developers and AI

### 3.1 Set up OneAgentStudio and the browser extension

Developers install OOA on their own computer (the runner installer brings OneAgentStudio with it), start
OneAgentStudio from the Start menu or with `ooa studio`, and sign in to One CommandCenter. For browser steps, add the
browser extension for Edge, Chrome or Firefox from the installation folder (`browser-extension`); see the
[Browser connector guide](08-browser-connector-guide.md).

**Done when:** a developer has checked in an agent, and it is listed in **Build > Agents**.

### 3.2 Connect an AI model (optional)

Add a model connection in **Manage > Connections** (OpenAI, Azure OpenAI, Anthropic, an OpenAI-compatible server, and
others), with its key kept in the vault. AI steps, the Studio assistant and One Chat use it. See
[AI in agents](13-ai-in-agents.md).

**Done when:** the connection's **Test** answers.

### 3.3 Document Automation (optional)

Only if you read documents with OOA. The Windows setup package installs the DocFlow service with `-DocFlow`; with
containers, use `docker/compose.docflow.yaml`. Then set DocFlow's address and token in **Manage > Platform**
(Document Automation).

**Done when:** **Build > Document Automation** shows the DocFlow version and "Compatible".

### 3.4 The OneChat assistant (optional)

Without it, Studio's assistant and One Chat use the built-in engine. To use the OneChat model, start its model server,
add a model connection from the preset "OneChat flow assistant", and choose it in **Manage > Platform** (AI
assistants, Studio assistant). See [One Chat](16-one-chat.md).

**Done when:** the model connection's **Test** answers and the Studio assistant uses it.

## Phase 4: a first run

### 4.1 Build and run a first agent

In OneAgentStudio, make an agent with one step, **Log to file**, that writes a line such as
"Hello from OOA" to a file on the runner. Check it in, ticking **Make this the live version**, then run it on your
runner from **Build > Agents** (or say "run <agent name>" in **Run > One Chat**). See
[Getting started](01-getting-started.md).

**Done when:** the run is **Success** in **Run > Agent Activity** and the line is in the file.

## On a cloud workspace

When ONEOFFICEAUTOMATION runs your workspace, phase 1 is done by the service:

| Step | On a cloud workspace |
| --- | --- |
| 1.1 Install | Your workspace is ready at its own address, kept running and up to date by the service. |
| 1.2 Database | Your data is stored and backed up every night and before every update. |
| 1.3 HTTPS | Your address has its certificate already. |
| 1.4 Licence | Your seats come with the subscription; Manage > Licenses shows them. For more, ask ONEOFFICEAUTOMATION. |

Phases 2 to 4 are the same: the runner installer from **Connect to my computer** already carries your workspace's
address.

## Related guides

- [Getting started](01-getting-started.md)
- [Administrator's guide](06-administrators-guide.md)
- [Runner guide](07-runner-guide.md)
- [Installation on Windows](../infrastructure/02-installation-windows.md)
