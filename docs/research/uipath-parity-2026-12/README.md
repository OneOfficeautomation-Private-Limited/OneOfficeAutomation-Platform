# UiPath parity check and upgrade plan (3 Dec 2026)

What UiPath offers today, how OOA compares, and what to build. Nothing here is built yet: each batch waits for an OK.

## Sources

- **UiPath Studio 27.0.207 (Community, cloud build) on this PC**, read through Windows UI Automation (no clicks):
  ribbon, docked panels, title-bar panel toggles, Activities panel, status bar; the project it created
  (`project.json`, `AGENTS.md`, `CLAUDE.md`); bundled templates; activity classes in the installed System,
  Web API and Microsoft 365 packages.
- **docs.uipath.com**: every package's activity index (1,800 activities in `data/core-ui.json`,
  `data/productivity.json`, `data/integration-ai.json`), product guides and 2025-2026 release notes
  (`uipath-features.md`, 20 products).
- **OOA**: all 1,538 commands from `docs/reference/toolkits` (`data/ooa.json`), the functional and architecture
  docs, the Studio source, and `C:\OOA\vendor-comparison\GAP_TRACKER.md` (G01-G83).

## Results

| Check | Match / have | Partial | Missing | Not applicable |
| --- | --- | --- | --- | --- |
| Commands (1,800 UiPath activities) | 817 | 290 | 441 | 252 |
| Product features (135) | 49 | 55 | 31 | - |

- [missing-commands.md](missing-commands.md): every missing (M) and partial (P) command, grouped into build batches B1-B8.
- [feature-gaps.md](feature-gaps.md): feature tables in 15 areas, with evidence, sizes and earlier gap ids.
- [uipath-cloud-walkthrough.md](uipath-cloud-walkthrough.md): read-only walk of UiPath Automation Cloud (3 Dec):
  design principles and tokens, page patterns, product map, 179 connectors, a check of the findings here and
  16 new findings (N1-N16).
- [uipath-merged-vs-ooa.md](uipath-merged-vs-ooa.md): the three sources merged into 234 UiPath features, tagged by
  edition (Community, paid cloud, on-prem, desktop) and source (seen or docs only), each compared with OOA with
  evidence: 61 have, 124 partial, 43 missing, 6 not needed.
- [upgrade-plan.md](upgrade-plan.md): draft dev plan (3 Dec): phases 0-6 and decisions D1-D6, built from the
  merged comparison; it replaces the "Upgrade plan" section below once agreed.

Of the 441 missing commands, 195 are in four areas OOA hardly covers: AWS and Azure services (128 in B5) and
VMware vSphere / Citrix Hypervisor VM management (67 in B8).

## What we saw in UiPath Studio (compactness)

- One ribbon (Design, Debug) with small groups; a **Standard/compact view** switch.
- Title bar: **command palette**, Panels menu, **hide left / bottom / right panels** (Ctrl+B, Ctrl+`, Ctrl+Alt+B).
- Docked tabs: Explorer, Source Control, Activities (Favorites, Recent, Installed by category, Available
  packages and connectors), Object Repository, Snippets, Test Explorer, Extensions; Properties and Autopilot on the
  right; Data Manager, Output, Errors, Markers and Terminal at the bottom.
- Canvas: breadcrumb, Expand all / Collapse all, pan, zoom, fit to screen, overview map, Add activity (Ctrl+Shift+T).
- Status bar: control room connection and workspace, source control, project language.
- New projects carry `AGENTS.md` / `CLAUDE.md` so coding agents (Claude Code, Codex, Autopilot) can validate,
  build and run them through the `uip` CLI.

## Upgrade plan

**Phase 1: Studio quick wins (S)**: command palette; panel keys; Favourites and Recent in the Actions panel;
status bar; Run to here and a step-timing tab; variables table view; AGENTS.md in the workspace.

**Phase 2: Studio compactness and debugging (M)**: Comfortable/Compact switch; breakpoint conditions, hit counts,
log-only breakpoints and a Breakpoints tab; Watch tab and Evaluate box; slow step and highlight targets; zoom and an
overview strip; code-analysis rules inside Studio; step-level visual diff; Snippets tab.

**Phase 3: Coding agents and AI**: `ooa repo` CLI (checkout, check-in, analyze, promote) and a skills pack;
Studio assistant that validates, runs and proposes a diff (G73); AI agent evaluations; prompt-injection and
tool-call guardrails; run traces with AI cost.

**Phase 4: Platform**: solutions (deploy related items as one unit); per-folder value overrides and a promotion
pipeline; recordings of failed unattended runs; One Chat in Teams; data-store relations; BPMN import/export.

**Platform changes that close many command rows at once**
- One CommandCenter triggers for calendar, Drive/OneDrive files, SharePoint list items and sheet changes (~25 rows).
- A connector-event kind for *Suspend until*, so a run frees its runner while it waits (~24 rows).
- Start an agent in One CommandCenter without waiting, returning its run id (Run Job, parallel runs).

**Command batches** (details in missing-commands.md)

| Batch | Missing | Partial |
| --- | --- | --- |
| B1 Core, jobs, Task inbox, testing | 25 | 76 |
| B2 Office files and mail | 31 | 24 |
| B3 UI automation | 14 | 48 |
| B4 Microsoft 365 and Google Workspace | 81 | 55 |
| B5 Cloud storage, identity and VMs (S3, Blob, Key Vault, IAM, Entra, EC2/Azure VM) | 128 | 19 |
| B6 Business apps (Jira, Slack, Box, Salesforce, DocuSign, ServiceNow, AD) | 54 | 25 |
| B7 AI, documents and data (A2A and other agents, redaction, Textract async, moderation) | 41 | 43 |
| B8 Hypervisors (vSphere, Citrix Hypervisor) - decision needed | 67 | 0 |

**Decisions needed**: agent testing (removed on purpose 26 Nov; UiPath has a Testing package), hypervisor
toolkits (B8), IBM/HCL Notes, a Studio terminal panel (not recommended: a shell in a browser-served Studio).
