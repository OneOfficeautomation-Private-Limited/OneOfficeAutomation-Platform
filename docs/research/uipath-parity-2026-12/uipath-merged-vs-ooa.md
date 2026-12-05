# UiPath, all editions, compared with OOA (3 Dec 2026)

One list of UiPath features that merges three sources, each row tagged by edition and source, then compared with the
OOA platform (master 580a9772). It combines:

- [uipath-features.md](uipath-features.md): docs.uipath.com guides and 2025-2026 release notes, all editions;
- [uipath-cloud-walkthrough.md](uipath-cloud-walkthrough.md): what the Community cloud shows on screen;
- what desktop Studio 27.0 on this PC shows ([README.md](README.md)).

Commands (activities) are compared separately, one by one, in [missing-commands.md](missing-commands.md). This
document is about product features.

**Edition**
- **C**: in the Community cloud and seen there.
- **C$**: shown in Community, but locked to a paid plan.
- **E**: paid cloud (Enterprise) only; not in the Community launcher.
- **OP**: on-premises only (Automation Suite or standalone installs).
- **D**: desktop Studio or Robot (Community can install it).

**Source**
- **W**: seen in the cloud walk on 3 Dec.
- **S**: seen in desktop Studio on this PC.
- **R**: docs and release notes only (not seen on screen).

A date such as (2026-10) means first released in that month; [P] means preview.

**OOA status**
- **Have**: shipped, and in the docs or code.
- **Partial**: part of it is there; the missing part is named.
- **Missing**: no trace in the docs or the code.
- **N/N**: not needed for OOA, with the reason.

Evidence points to OOA docs and code. FG = a row in [feature-gaps.md](feature-gaps.md); G = an earlier gap id.

---

## Summary

234 UiPath features. Each one is checked against the OOA docs and code. Every verdict carries evidence, except
rows taken from feature-gaps.md, which were checked the same way on the same commit.

| Area | Have | Partial | Missing | N/N |
|---|---|---|---|---|
| 1 Shell, admin, identity | 10 | 12 | 4 | 1 |
| 2 Studio shell and compactness | 7 | 7 | 7 | 2 |
| 3 Studio authoring and debugging | 8 | 16 | 4 | 0 |
| 4 Source control, packages, coding agents | 1 | 12 | 6 | 0 |
| 5 Studio Web | 4 | 7 | 0 | 1 |
| 6 Orchestrator / One CommandCenter | 17 | 27 | 4 | 1 |
| 7 Robot and Assistant | 2 | 4 | 2 | 0 |
| 8 Action Center and Apps | 3 | 4 | 2 | 0 |
| 9 Maestro | 0 | 6 | 4 | 0 |
| 10 Agents and AI governance | 4 | 10 | 4 | 0 |
| 11 Integration, data, documents | 2 | 10 | 1 | 1 |
| 12 Testing, insights, governance, install | 3 | 9 | 5 | 0 |
| **Total** | **61** | **124** | **43** | **6** |

**By edition**
| Edition | Have | Partial | Missing | N/N |
|---|---|---|---|---|
| Community cloud (C, C$) | 40 | 78 | 19 | 4 |
| Desktop Studio and Robot (D) | 17 | 37 | 19 | 2 |
| Paid cloud only (E) | 4 | 6 | 4 | 0 |
| On-premises only (OP) | 0 | 3 | 1 | 0 |

What the numbers say:

- OOA covers most of what UiPath does, but often only partly. Half the rows are Partial. The gap is depth: options,
  columns, policies.
- The Missing rows gather in three places:
  - **Studio compactness and debugging**: command palette, density modes, inline fields on cards, zoom and overview,
    Watch and Evaluate, slow step, pause on exception;
  - **coding agents**: AGENTS.md, a skills pack, an AI diff to accept, an AI commit message;
  - **AI agent quality**: evaluations, agent review, long-term memory, fallback models.
- Missing items that are large products of their own: case management, flow canvas, Test Manager, task mining,
  coded apps SDK.

### Corrections to the earlier documents found by this check

| Item | Earlier | Now | Why |
|---|---|---|---|
| Trigger switched off after N failures (O18) | Missing (walk-through N5) | Partial | `trigger_max_failures` setting exists (Platform.java l.155); no grace period |
| Business rules (O28) | Missing (N2) | Partial | "Evaluate decision table" action, RulesPackage.java (G48); not a versioned resource |
| Mock for tests (I07) | Missing (N14) | Partial | Workflow "Test run" with typed step results (DryRun.tsx); no mock connectors |
| Inline fields on cards (S07) | To check (N10) | Missing | fields only in the side panel (StepForm.tsx) |
| Read-only while loading (S21) | To check (N9) | Missing | plain "Loading the workspace" (studio/App.tsx l.707) |
| Audit old and new values (A18) | not judged | Partial | settings changes keep only the new value (Platform.java l.673) |
| Minimum runner version (S68) | not judged | Partial | `requires.runtime` is documented but no code reads it |

---

## 1. Platform shell, admin and identity

| Id | UiPath feature | Ed. | Src | OOA | OOA evidence / what is missing |
|---|---|---|---|---|---|
| A01 | One header on every product: product launcher, notifications, help, profile | C | W | Have | platform/ui/src/shell/TopBrand.tsx l.6-11: one top bar for console, Studio and DA; console/TopBar.tsx: search, alerts bell, help, account |
| A02 | Notification centre: unread only, filter by service and severity, mark all read, clear all, settings, full page | C | W | Partial | console/TopBar.tsx l.62: bell shows open-alert count and opens Alerts; no unread list, mark-all-read, filters or notification settings |
| A03 | Help menu: docs, forum, academy, videos, release notes, support ID | C | W | Partial | console/TopBar.tsx l.64-69: Help menu has User guide and Keyboard shortcuts; pages have Docs/Video (user-guide/01 §5); no forum, release notes, support ID |
| A04 | Favourite products in the launcher | C | W | Missing | shell/CommandMenu.tsx l.11: Favourites taken out of the menu on 1 Nov 2026; one product menu, no launcher favourites |
| A05 | Home page: product cards, templates, licence widget, draft projects with Run, job history, my pending tasks, what's new | C | W | Partial | console/Home.tsx (Monitor > Overview > Status): figures, failures, recent agents/runs; no templates, licence widget or what's new on it |
| A06 | Organisation with several tenants; tenant list, create tenant | C | W+R | Partial | docs/architecture/09-multi-tenant-saas-and-regions.md §5: operator creates tenants via API/CLI; one tenant per customer, no self-service tenant list |
| A07 | Accounts: users, robot accounts, local groups; built-in groups by role | C | W | Have | docs/functional/10-users-roles-teams-and-security-features.md §1, §2, §5: users, teams, built-in roles; runners registered as their own identities |
| A08 | Invite users by e-mail | C | W | Partial | 10-users-roles §1: New user gives a one-time password; SSO/SCIM create accounts (§10); no e-mail invitation (grep invite: none) |
| A09 | Role assignments export (CSV) | C | W | Have | platform/ui/src/console/Roles.tsx l.170: Export CSV of roles with permissions and holders; Users.tsx l.146 Export CSV |
| A10 | Check effective access of a user, group, robot or app | C$ | W | Missing | No 'check access' view for a user, team or runner in console/Users.tsx, Roles.tsx; searched effective/check access/who can |
| A11 | Licences per user and per robot; group allocation rules with inheritance | C | W | Partial | docs/functional/13-licensing-and-editions.md §5, §7: seats per person and per runner; no group allocation rules or inheritance |
| A12 | Login methods per org (all, Google only, Microsoft only) | C | W | Partial | 10-users-roles §7, §10: password, OIDC, SAML, LDAP; local password accounts always allowed, cannot limit to one method |
| A13 | Directory SSO (SAML 2.0, Entra ID) | C$ | W+R | Have | 10-users-roles §10: OpenID Connect and SAML 2.0 with groups to roles; user-guide/06 §5 names Entra ID |
| A14 | IP restriction | C$ | W | Have | 10-users-roles §12: ip_allow_list (addresses and CIDR); user-guide/06-administrators-guide.md §5 Network |
| A15 | Session policy (idle timeout, sessions) | C | W | Have | user-guide/06-administrators-guide.md §5 Sessions: session length, sign-ins per person, sign out after no activity |
| A16 | Customer-managed encryption key | C$ | W+R | Have | docs/architecture/01-system-overview.md l.58: vault master key from customer key file or Azure KV, AWS SM, Google SM; 07 vault key page |
| A17 | Access restriction (who may reach the org) | C | W | Have | 10-users-roles §10: with no default role only existing accounts may sign in; IP allow list (§12); sign-in notice to accept (06 §5) |
| A18 | Audit log: category, user, action, time, old and new values, download | C | W+R | Partial | 11-operations-audit §7: actor, action, object type, time, details, CSV export; Platform.java l.673 records new values only, no old value |
| A19 | OAuth apps, personal access tokens, app registrations | C | W | Partial | 10-users-roles §11: personal API keys and tokens; MCP accepts company sign-in tokens (06 §12); no OAuth app registrations for outside apps |
| A20 | Custom SMTP mail server for platform e-mails | C | W | Have | docs/functional/11-operations-audit-and-dashboards.md §9: own SMTP server, port, security, sender, test e-mail |
| A21 | Data export of platform data to external stores | C | W | Partial | 11-operations-audit §7 event subscriptions (events, run logs out) and §6 analytics data API; no bulk export to data stores |
| A22 | Org name, URL, language of e-mails and UI, company logo (light and dark) | C / C$ | W | Partial | 06-admin §12 General: environment name and colour; UI language per person (§16); logo fixed (TopBrand.tsx logo-bar.png), no upload |
| A23 | Unified user and group profiles, Tenant Admin role, custom roles, group licence quotas (2025-11) | OP | R | Partial | 10-users-roles §4, §5: custom roles, further roles, teams; no tenant-admin role or group licence quotas |
| A24 | Data residency regions (UAE, UK, Switzerland, Singapore and others) | E | R | Have | docs/architecture/09-multi-tenant-saas-and-regions.md §1, §6: regions (in, us, eu...) configured by operator; tenant data never leaves its region |
| A25 | Guided tour per product; New / Classic layout switch; Give feedback | C | W | Missing | No tour/coach/feedback/layout-switch code in ui/src; only Setup.tsx phase guide (Server..First run) and shell/PageIntro.tsx one-line page intros. |
| A26 | Preview badges on features (flask, PREVIEW, NEW) | C | W | Missing | No preview/new badge in shell/menu.ts or UI components; searched preview, beta, isNew, badge |
| A27 | Paid features shown but locked with an upgrade tag | C | W | N/N | docs/functional/13-licensing-and-editions.md §1, §6: edition is only a name; licences gate seats, not features, so nothing to lock |

## 2. Studio desktop: shell, layout and compactness

| Id | UiPath feature | Ed. | Src | OOA | OOA evidence / what is missing |
|---|---|---|---|---|---|
| S01 | Start page (Backstage): new project, templates, tools, settings, help | D | S+R | Have | docs/user-guide/02-studio-basics.md §3, §5: Agents home page, Create menu, start from template/blueprint |
| S02 | Icon rail of side panels, one at a time | D, C | S+W | Have | FG 2 "Icon rail" |
| S03 | Hide left / bottom / right panels with keys | D | S | Partial | FG 2: toggles exist, no keys |
| S04 | Command palette | D | S | Missing | FG 2 |
| S05 | Ribbon density modes Compact / Minimal / Expanded (2026-10) and a Standard / compact view | D | S+R | Missing | FG 2 |
| S06 | Compact cards: key properties as pills, named End rows, empty Else hidden (2026-10) | D | R | Partial | FG 2 |
| S07 | Required properties edited inline on the card, the rest behind "show more" | C | W | Missing | studio/Editor.tsx step rows have no field inputs; values are edited in the side StepForm.tsx panel only. |
| S08 | Zoom, fit, pan, overview map | D, C | S+W | Missing | FG 2 |
| S09 | Classic / Modern view of the same workflow | C | W | Have | docs/user-guide/02-studio-basics.md l.146, l.170: List and Flow tabs show the same agent as cards or as a diagram |
| S10 | Breadcrumbs, Expand all / Collapse all | D | S | Have | FG 2 |
| S11 | "+" between steps and an add-activity key (Ctrl+Shift+T) | D, C | S+W | Partial | FG 2 |
| S12 | Activities panel: favourites, recent, installed by category, available packages | D | S | Missing (favourites, recent) | FG 2 |
| S13 | Status bar: control-room connection, workspace, source control, language | D | S | Partial | FG 2 |
| S14 | Several files in tabs; keep up to 3 projects loaded (2026-10) | D | R | Have | FG 2 |
| S15 | README shown on open; What's new page (2026-10) | D | R | Missing | FG 2 |
| S16 | Terminal panel with tabs (2026-03) | D | S+R | N/N | FG 2: shell in a browser-served Studio is a security risk |
| S17 | Extensions panel (Open VSX), governed by policy (2026-10) | D | S+R | N/N | Studio is not VS Code-based; add-ons come as signed toolkits governed by policy (user-guide/06-administrators-guide.md §9, §10) |
| S18 | Built-in text editor with syntax colouring (2026-10) | D | R | Partial | FG 1 |
| S19 | Explorer: icons per kind, Open with, Copy path, inline rename (2026-10) | D | R | Partial | 14-studio-features.md §3: Rename, Copy path, Move, Download; Type column (02 §3); no Open with, rename is a dialog |
| S20 | Empty-state guidance in panels (2026-10) | D | R | Have | studio/Automation.tsx l.419 'Nothing here yet. Press Create...'; AiAgentEditor.tsx l.111; console lists guide too |
| S21 | Skeleton loading, faster start (2026-10); project opens read-only while it loads | D, C | R+W | Missing | studio/App.tsx:707 shows plain 'Loading the workspace…'; read-only mode only for clones, not while loading; no skeleton. |
| S22 | Error and warning counters in the top bar | C | W | Partial | 14-studio-features.md §1, §5: Problems tab count in the Run dock and flags on cards; no counters in the top bar |
| S23 | Keyboard shortcut list | D | S | Have | FG 2 |

## 3. Studio desktop: authoring, properties, debugging, analysis

| Id | UiPath feature | Ed. | Src | OOA | OOA evidence / what is missing |
|---|---|---|---|---|---|
| S30 | Sequence, flowchart, state machine, global exception handler | D | S+R | Partial | user-guide/03 l.324 State machine, l.416 agent-wide On error; Flow view is a diagram, but no flowchart authoring of agents |
| S31 | Long-running workflow (human and robot steps, BPMN style) (2025-10) | D | R | Partial | FG 7 (workflows, not BPMN) |
| S32 | Data mapping editor (2025-10) | D | R | Partial | FG 1 |
| S33 | Data Manager table of variables, arguments and imports (2025-10) | D, C | S+W | Partial | FG 1 |
| S34 | Expression editor with IntelliSense; create a variable from a field | D | S | Have | user-guide/03-studio-building-agents.md l.111: {x}/F2/Ctrl+Space/$ lists variables; New variable / Create and use from a field |
| S35 | Undo and redo inside Properties (2026-10) | D | R | Have | user-guide/03-studio-building-agents.md §13: Undo/Redo cover the last 100 changes to the open agent, settings included |
| S36 | Mark a value private, so it never reaches logs (2026-10) | D | R | Partial | 14-studio-features.md §12, §13: credential values masked and never kept; no 'private' flag for other variables |
| S37 | Invoke code editor with colouring and completion for C#, VB, Python (2026-10) | D | R | Partial | FG 1, G41 |
| S38 | Renaming an argument updates every caller (2026-10) | D | R | Partial | FG 1 |
| S39 | Double-click opens the invoked workflow; multi-select menu (disable, surround with Try Catch, delete) | D | R | Partial | 14-studio-features.md §5, §14: Open the agent it runs (step menu), selection disable/delete; no double-click open, no surround with Try |
| S40 | Object Repository (apps, versions, screens, elements; shared UI libraries) | D | S+R | Have | FG 1, G42 |
| S41 | Snippets | D | S | Partial | FG 1 |
| S42 | Debug and Run, file or project | D, C | S+W | Have | FG 1 |
| S43 | Step into / over / out, continue, pause, stop, restart; call stack | D | S+R | Have | FG 1 |
| S44 | Breakpoints with condition, hit count, log message, enable / disable; Breakpoints panel | D | R | Partial | FG 1 |
| S45 | Locals: see and change values at a pause | D | R | Have | FG 1 |
| S46 | Watch panel and Immediate (evaluate) panel | D, C | R+W | Missing | FG 1 (Studio Web has Watches) |
| S47 | Run to here, run from here | D | R | Partial | FG 1 |
| S48 | Test one activity with chosen inputs | D | R | Have | FG 12 "Run this step only" |
| S49 | Slow step, highlight elements, log every activity | D | R | Missing | FG 1 |
| S50 | Pause on exception / continue on exception | D | R | Missing | FG 1 |
| S51 | Profile execution heat map, own panel (2026-10) | D | R | Partial | FG 1 |
| S52 | Debug configuration and debug environment (cloud or local) | C | W | Partial | 14-studio-features.md §10: Run tab inputs for a run; debug runs only on this computer, no choice of environment |
| S53 | Remote debugging on another robot; live authoring on an unattended machine (2026-10) | D | R | Missing | FG 1, G54 |
| S54 | Debug a solution: run a sibling project as a job in a debug folder (2026-10) | D | R | Partial | 14-studio-features.md §12: child agents debug in the same run with breakpoints; not run as a job in a debug folder |
| S55 | Workflow Analyzer: rule sets, custom rules, enforce before run or publish, CLI | D | S+R | Partial | FG 1 |
| S56 | Health analyzer panel (issues per file, filter) | C | W | Partial | FG 1 (Problems tab) |
| S57 | Build check without running (2026-10) | D | R | Have | 14-studio-features.md §9: automatic and on-demand Validate with Problems tab, without running |

## 4. Studio: source control, packages, templates, coding agents

| Id | UiPath feature | Ed. | Src | OOA | OOA evidence / what is missing |
|---|---|---|---|---|---|
| S60 | Git, SVN, TFS; Source control panel with diffs, commit, push | D, C | S+W+R | Partial | FG 1 (versions; Git mirror G70) |
| S61 | History graph with checkout, revert, reset, stash (2026-10) | D | R | Partial | 08-repository-versions-and-templates.md §4-6: versions, labels, set an earlier version live; no history graph, reset or stash |
| S62 | Visual workflow diff; three-way merge (2026-10) | D | R | Partial | FG 1 |
| S63 | Reload files changed on disk by agents, editors or Git | D | R | Missing | No watch/reload of workspace files changed on disk in studio/App.tsx or cli; WatchService only in cli TriggerService.java for triggers |
| S64 | AI commit message (2026-10) | D | R | Missing | FG 3 |
| S65 | Project kinds: process, library, test automation, template; REFramework | D | S | Partial | user-guide/02 l.220-240: agent, AI agent, API agent, workflow, form, templates, Transactional framework blueprint; no library or test project |
| S66 | Template governance (2025-10); template cards with versions | D | R | Partial | FG 14 |
| S67 | Package feeds; signed packages and assemblies (2026-10) | D | R | Have | FG 14, G75 |
| S68 | Minimum runner version per project (2026-10) | D | R | Partial | docs/architecture/03-agent-model-and-runner.md l.73: requires.runtime runner range documented; no code found reading it |
| S69 | Spreadsheet-style test data at design time (2025-10) | D | R | Missing | No design-time test data; testing module removed 26 Nov 2026 (feature-gaps.md §12); searched 'test data' |
| S70 | Solutions in desktop Studio; publish a solution to a feed or personal workspace (2026-10) | D | R | Partial | FG 4 (export with called agents) |
| S71 | Coded workflows (C#) beside low-code; low-code viewer of coded classes [P] | D | R | Partial | FG 3, G41, G70 |
| S72 | Autopilot coding agent in Studio: plan, build, run, fix, MCP tools, skills, memory (2026-08) | D, C | S+W+R | Partial | FG 3, G73 |
| S73 | Proposed AI changes shown as a compare tab (2026-10) | D | R | Missing | FG 3 |
| S74 | Third-party coding agents (Claude Code, Codex); Coding Agents tab installs CLI and skills (2026-08) | D | S+R | Missing | FG 3 |
| S75 | AGENTS.md / CLAUDE.md in every new project (2026-10) | D | S | Missing | FG 3 |
| S76 | `uip` CLI: validate, build, run, publish | D | S+R | Partial | FG 3 |
| S77 | Healing Agent: recover from UI changes at run time; Observability panel to review and apply fixes (2026-10) | D | R | Partial | FG 5, G57 |
| S78 | Citizen-developer profile (StudioX inside Studio); Excel add-in; notebook | D | R | Partial | user-guide/02-studio-basics.md l.132-137: Simple mode for business users, Citizen Developer seat; no Excel add-in or notebook |

## 5. Studio Web

| Id | UiPath feature | Ed. | Src | OOA | OOA evidence / what is missing |
|---|---|---|---|---|---|
| W01 | Browser IDE for RPA, API workflows, agents, apps, Maestro | C | W+R | Have | Studio is browser-served (14-studio-features.md §1); creates agents, AI agents, API agents, workflows, forms (user-guide/02 l.220) |
| W02 | Solutions hold several projects and defined resources (apps, assets, connections, indexes, models, processes) | C | W+R | Partial | FG 4 "Solutions" |
| W03 | Create menu grouped by purpose, one line per kind | C | W | Partial | studio/Automation.tsx l.333: Create lists one line per kind with icon and description; not grouped by purpose |
| W04 | Templates with usage counts; start a project from a description (Autopilot) | C | W+R | Partial | 08-repository §14 template catalogue; 14-studio-features §17 Build from a description; no usage counts on templates |
| W05 | Cloud and local workspace; move solutions between them; automatic snapshots (2026-03) | C | W+R | Partial | user-guide/02 §3: Private (local) and Public (server) tabs, moved by check-out/in; no automatic snapshots |
| W06 | Build / Manage sections; guided deployment panel; version history (2026-06) | C | W+R | Have | user-guide/01 §5 menu Build/Manage; 14-studio-features §19 check-in dialog, Versions; Setup page guides the install |
| W07 | Submit as template; share a solution read-only with notifications (2026-09) | C | W+R | Partial | 08-repository §14: Share as template (SaaS, operator approval); no read-only sharing with notifications |
| W08 | API workflows (serverless HTTP and JSON), charged per execution (2026-09) | C | W+R | Have | user-guide/02 l.229 API agent runs on the server with no desktop; serverless Agent APIs (functional/03 §9) |
| W09 | Trigger card at the top of each workflow | C | W | Partial | 14-studio-features.md §18: triggers in the Triggers panel and Details > Triggers, not a card at the top of the agent |
| W10 | Local runs without publishing; only changed files uploaded (2026-06/09) | C | R | Have | 14-studio-features.md §10: Studio runs the saved or open agent locally without check-in |
| W11 | Link projects to Automation Hub ideas and Test Manager (2026-04/06) | E | R | Partial | modules/coe/Ideas.tsx l.170: idea links the agent built; no Test Manager (test module removed) |
| W12 | Branch switching keeps uncommitted work (2026-10) | C | R | N/N | No branches in Studio: lock-based check-out/in; private workspace keeps edits (08-repository §3; user-guide/02 §3) |

## 6. Orchestrator (One CommandCenter)

| Id | UiPath feature | Ed. | Src | OOA | OOA evidence / what is missing |
|---|---|---|---|---|---|
| O01 | Folders, subfolders, personal workspaces, folder roles | C | W+R | Have | FG 4 |
| O02 | Folder picker on top, then tenant pages lower down; Jump to the same page in another folder | C | W | Missing | No 'jump to' other folder in console/shell; folder only a column/filter (Activity.tsx 'folder') and Move… in Repository.tsx. |
| O03 | Task-based layout, overview landing page with quick actions (2026-02/05/10) | C | W+R | Have | FG 4 |
| O04 | Unified Resources page listing every kind | C | W+R | Partial | platform/ui/src/console/Repository.tsx l.23 KINDS: folder lists agents, workflows, forms, files only; queues, globals, vault, connections on own pages |
| O05 | Labels and key/value Properties on every resource | C | W | Partial | Db.java: bot_labels (version labels) and queue_items.tags (Queues.tsx Tags…). No tags/properties on triggers, globals, connections, runners. |
| O06 | Standard list: column chooser, filter chips, group by, export, split Add, resizable columns, URL keeps view | C | W | Partial | console/TableTools.ts l.5-18 resize+column filters; ColumnsDialog; Export CSV on lists. No group-by found; filters not kept in URL (last while page open) |
| O07 | Deleting a folder warns about dependent items (2026-01) | C | R | Have | repository/Folders.java l.147-154 refuses deleting a non-empty folder (CR.CONFLICT, move items first); docs/functional/08 §8 'Delete folder' |
| O08 | Folder access reviews and role export (2025-10) | OP | R | Partial | console/Roles.tsx l.125 role export CSV with permissions+holders; Teams.tsx l.12 shows where teams are used. No per-folder access review report |
| O09 | Default execution identity per tenant; "inherit parent job identity" (2026-06) | C | R | Partial | docs/functional/03 §7 run-as per run, schedule, trigger; child agents run inside parent run. No tenant-wide default run identity setting found |
| O10 | Processes of many kinds (RPA, agent, API workflow, function, Maestro, MCP server, app, test) with kind tabs | C | W | N/N | OOA has one runnable kind (agent) plus workflows and forms; the tab pattern can be reused |
| O11 | Jobs: start, stop, kill, resume, restart, duplicate, state history, side panel | C | W+R | Have | FG 4 |
| O12 | Jobs columns: needs a person, fixed by healing agent, runtime type, source | C | W | Partial | Activity.tsx columns lack needs-a-person/healed; Suspended tab lists task waits; capture.ts has self_heal option but no run-list column. |
| O13 | Job recordings (video) | E | R | Missing | FG 4 |
| O14 | File-type job arguments; arguments over 10,000 characters | C | R | Partial | components/AgentInputs.tsx l.44-57 File input picks a repository file sent to the runner (08 §9). No ad-hoc upload argument; no stated large-argument limit |
| O15 | Environment variables for processes (2026-09) | C | R | Partial | FG 4 |
| O16 | Logs page with level, machine, process, host filters; export | C | W | Partial | docs/functional/11 §4: per-run log with filter and Download log; Devices.tsx l.500 collect runner logs. No cross-run Logs page with level/machine/host filters |
| O17 | Triggers: time, queue, event, API (HTTP) | C | W+R | Have | FG 4 |
| O18 | Auto-disable a trigger after N failures, with a grace period in days | C | W | Partial | Settings 'Switch a trigger off after N failed runs in a row' (Platform.java l.155 trigger_max_failures, ControlRoom.java l.2103); no grace period in days |
| O19 | Non-working-day calendars for time triggers | C | W | Have | Db.java schedules.holiday_calendar; ControlRoom.java Holiday calendars preview; BusinessCalendarsTest.java; console BusinessCalendars tests. |
| O20 | Event trigger traces tab (2026-01) | C | R | Partial | console/Triggers.tsx l.136 fire count, last fired, last problem; 04 §11. No per-event traces tab |
| O21 | Queues: SLA, risk SLA, retries, unique reference, schema, encryption, bulk upload, bulk edit (2026-07) | C | W+R | Partial | console/Queues.tsx l.303-312 bulk retry/defer/unlock/tags/copy/move/delete on selected items; priority and data edited one item at a time (05 §9) |
| O22 | Queue retention actions for completed and uncompleted items | C | W+R | Have | FG 4 "Retention" |
| O23 | Queue item events and webhooks (retried, correlation) | C | R | Have | docs/functional/11 §7 l.328 events queue.item_added/started/finished/abandoned with run_id, sent via event subscriptions |
| O24 | Queues start Maestro processes (2026-07) | C | R | Missing | docs/functional/05 §1: a queue's processor is an agent only; no queue that starts a workflow found (searched 05, 06, 04 for workflow/queue start) |
| O25 | Assets: text, bool, integer, credential, secret, JSON (2026-10); per-robot / per-user values; access scope | C | W+R | Have | FG 4 |
| O26 | Credential stores: CyberArk, Azure Key Vault, HashiCorp, BeyondTrust, Delinea, AWS, Google; credential proxies | C | W+R | Partial | FG 4 |
| O27 | Storage buckets (own, Azure, S3, MinIO), previews, encrypted buckets | C | W+R | Have | FG 4, G66 |
| O28 | Business rules as a versioned resource [P] | C | W | Partial | packages RulesPackage.java (G48) evaluate_decision_table from CSV/table with hit policies; not a versioned server resource. |
| O29 | Connections managed inside folders, with event polling interval and a default connection | C | W+R | Partial | docs/functional/02 §5, console/Connections.tsx: tenant-wide saved connections; no folder scope, no default connection; polling interval is per trigger |
| O30 | Agent Gateway: register MCP servers and A2A agents; expose items as MCP tools | C | W+R | Partial | McpPackage/McpClient.java call outside MCP tools; AI agent mcp_server_url; server /api/mcp exposes agents. No MCP/A2A registry, no A2A. |
| O31 | Memory spaces for agents [P] | C | W | Missing | Only per-run chat sessions (GenAiPackage.java chat_session, history_limit); no long-term agent memory store in code. |
| O32 | Context grounding indexes per folder | C | R | Partial | FG 4, G71 |
| O33 | Apps deployed per folder | C | W | Partial | modules/low-code/.../Apps.java l.16-28 apps with access by roles (everyone or some roles); not scoped or deployed per folder |
| O34 | Business value (ROI) monitoring per folder [P] | C | W | Have | FG 13 (Insights Value) |
| O35 | Monitoring: processes, resources, machines; enhanced monitoring | C | W+R | Have | docs/functional/11 §5 Operational Insights: runners needing attention (l.89), runner capacity with CPU/memory (l.134-164), work queue insights |
| O36 | Solution deployments: activation, business owner, business area, topology view | C | W+R | Partial | Db.java ideas has department/process_owner (CoE); bots table only has minutes_saved/hourly_cost, no business owner/area. |
| O37 | Solution packages and feeds; upload | C | W | Partial | docs/functional/08 §13 export bundle, import upload, promote to another CommandCenter; templates §14. No package feeds |
| O38 | Machines: templates, versions, auto-update policy status, endpoint protection (EDR) status | C | W | Partial | Platform.java runner_auto_update + RunnerUpdates.java (Settings 'Update runners automatically'); no EDR/antivirus status anywhere. |
| O39 | Machine maintenance mode (2026-02) | C | R | Have | FG 4 |
| O40 | Robots: attended, unattended, non-production, testing; robot accounts | C | W+R | Have | FG 4 |
| O41 | Serverless cloud robots, VM pools, custom images, static IPs | C | W+R | Partial | FG 4 |
| O42 | Licence page: runtime slots, usage chart | C | W | Have | console/Licenses.tsx l.1-10, l.71: seats used of purchased per type, Usage tab with 90-day chart of seats in use |
| O43 | Settings: queue abandon timeout, job terminate timeout, pending-job strategies | C | W | Partial | console/settingsHelp.ts l.86 queue_abandon_hours, runs_refuse_offline_runner; run max is fixed 24 h (03 §4 RUN.TIMEOUT), not a setting |
| O44 | Webhooks with HMAC signing; alerts with subscriptions and digests | C | R | Have | FG 4 |
| O45 | Trace view with spans and cost (2026-03); OpenTelemetry export | C | R | Partial | FG 4, FG 8 |
| O46 | Retention policies for jobs and queue items | C | R | Have | FG 4 |
| O47 | Autopilot chat in Orchestrator: manage resources, investigate failed jobs (2026-10) | C | R | Partial | FG 4 |
| O48 | Hosted MCP servers with OAuth [P] | C | W+R | Partial | FG 4 |
| O49 | Audit of personal workspace changes; log purge after 6 months | C | R | Partial | docs/functional/11 §8 audit_retention_days (min 90, archived). Private workspace is on the designer's PC (08 §1); its edits are not audited centrally |

## 7. Robot and Assistant

| Id | UiPath feature | Ed. | Src | OOA | OOA evidence / what is missing |
|---|---|---|---|---|---|
| R01 | Service or user mode, high-density sessions, RDP, console login | D | R | Have | FG 5, G50 |
| R02 | Sign in and unlock before unattended runs; smart card, Windows Hello | D | R | Partial | FG 5, G49 |
| R03 | Separate log levels for local file and Orchestrator | D | R | Partial | FG 5 |
| R04 | Keep or disconnect session after a job | D | R | Have | FG 5 |
| R05 | Elevation per invoke; machine-level proxy file | D | R | Partial | docs/user-guide/07-runner-guide.md l.191-201 runner-wide proxy (ooa agent network, -Proxy at install). No per-step elevation (searched elevat/runas/UAC) |
| R06 | Picture-in-picture attended runs | D | R | Missing | FG 5, G51 |
| R07 | Assistant (desktop and web): launcher, favourites, widgets, schedules | D, C | W+R | Partial | FG 5, G69 |
| R08 | Citrix / VDI native automation | D | R | Missing | FG 5, G56 |

## 8. Action Center and Apps

| Id | UiPath feature | Ed. | Src | OOA | OOA evidence / what is missing |
|---|---|---|---|---|---|
| H01 | Task inbox: Pending / Unassigned / Completed, master-detail, search by ID, sort and filter | C | W+R | Have | FG 6 |
| H02 | Overview KPIs that open the filtered inbox; charts by priority and type | C | W | Partial | Home.tsx tile 'Tasks waiting for you' links to unfiltered inbox; Inbox.tsx has Overdue/kind filters but no tiles opening them. |
| H03 | Task catalogs per folder | C | W | Partial | console/Inbox.tsx l.10 filter by kind; TaskInbox.java l.82-88 module tasks (DA reviews) visible by folder. No named task catalogs per folder |
| H04 | Form, external, document validation and app tasks | C | R | Have | FG 6 |
| H05 | Teams as a notification channel | E | R | Have | FG 6, G43 |
| H06 | Coded action apps; HITL tasks added by a coding agent | C | R | Missing | FG 6 |
| H07 | Validation screen compact view: collapsible groups, frozen columns | C | R | Partial | FG 11 |
| H08 | Low-code apps: build, run, manage access; generate an app from a description or an entity | C | W+R | Partial | FG 6, G67 |
| H09 | Coded apps with a TypeScript SDK; public Apps API | C | R | Missing | FG 6 |

## 9. Maestro

| Id | UiPath feature | Ed. | Src | OOA | OOA evidence / what is missing |
|---|---|---|---|---|---|
| M01 | BPMN 2.0 processes with agent, robot, API, human and connector tasks | C | W+R | Partial | FG 7, G62 |
| M02 | Per-node error handling, boundary events | C | R | Partial | FG 7 |
| M03 | Instance management: pause, resume, go to, migrate | C | R | Partial | FG 7 |
| M04 | Export the diagram as an image | C | R | Missing | FG 7 |
| M05 | Process repository and patterns library | C, E | R | Partial | FG 7, FG 13 |
| M06 | Case management (case plans, stages, SLAs, case app) | C | W+R | Missing | FG 7, G62 |
| M07 | Flow canvas with inline agents, chat and voice | C | W+R | Missing | FG 7 |
| M08 | Solution templates (invoice processing, e-mail triage, medical billing, document compare) | C | W | Partial | templates/ (invoice-emails, ai-ticket-triage...); docs/functional/08 §14; DOCUMENT_AUTOMATION.md §8 adds DocFlow processes. Agent-level, no end-to-end workflow solutions |
| M09 | Python functions as tasks [P] | C | R | Partial | docs/functional/06 §2: no Python stage type; Python only via an Agent task using ooa.script (02 l.57) or a Python script item (14 §2) |
| M10 | BPMN evaluations [P] | C | R | Missing | 'evaluation' in code is only the 60-day licence (Licensing.java, EvaluationTest.java); no workflow/agent evaluation sets. |

## 10. Agents and AI governance

| Id | UiPath feature | Ed. | Src | OOA | OOA evidence / what is missing |
|---|---|---|---|---|---|
| G01 | Low-code agents: prompts, schemas, model choice | C | W+R | Have | FG 8 |
| G02 | Coded agents (Python); clone a low-code agent as coded | C | R | Partial | FG 8, G70 |
| G03 | Visual canvas view of an agent; prompt editor with references | C | R | Partial | platform/ui/src/studio/AiAgentEditor.tsx: tabbed form editor, draft-from-brief, $request$ in goal (l.94); no visual agent canvas or reference picker |
| G04 | Tools: automations, API workflows, connectors, other agents, MCP servers, file analysis | C | R | Have | FG 8, G44 |
| G05 | Context: grounding indexes, data entities | C | R | Partial | FG 8, FG 10 |
| G06 | Escalations to people with assignment rules (round robin, workload, LLM-inferred) | C | R | Partial | FG 8 |
| G07 | Evaluation sets, evaluators, health score, runtime evaluations, prompt optimiser | C | W+R | Missing | FG 8, G61 |
| G08 | Agent review grading A to F [P] | C | R | Missing | FG 8 |
| G09 | Guardrails: PII, prompt injection, harmful content, tool rules, LLM judge, outside vendors | C, E | R | Partial | FG 8 |
| G10 | Conversational agents in websites, Teams, Slack | C | R | Partial | FG 8 |
| G11 | Agent registry and observability: traces, feedback, guardrail tab | C | W+R | Partial | 09-ai-features §6 AI calls tab + AI governance, §9 trace output, §3 What it stopped; no agent registry page or user feedback on agent answers |
| G12 | OpenTelemetry export, trace TTL | C | R | Partial | FG 8 |
| G13 | Agent memory | C | W | Missing | Only chat memory within one run (GenAiPackage chat_session, history_limit); no long-term agent memory (same as O31) |
| G14 | Sub-agents, file workspaces, programmatic tool calls [P] | C | R | Partial | 09-ai-features §9: an AI agent calls other agents (incl. AI agents) as tools; no file workspaces or programmatic (code) tool calling found |
| G15 | AI gateway: prompt audit, usage, PII masking with placeholders | C | W+R | Have | FG 8 |
| G16 | Bring your own model, model hub, per-model enablement, region routing | C | W+R | Have (routing missing) | FG 8 |
| G17 | Central model retirement with automatic fallback | C | R | Missing | FG 8 |
| G18 | Autopilot for everyone: chat that runs automations and answers from documents | C | R | Partial | One Chat (FG 4) |

## 11. Integration Service, Data Fabric, documents

| Id | UiPath feature | Ed. | Src | OOA | OOA evidence / what is missing |
|---|---|---|---|---|---|
| I01 | Catalogue of 179 connectors in 17+ categories | C | W | Partial | FG 9, G46; commands in missing-commands.md |
| I02 | Connections with OAuth, keys, shared, default | C | W+R | Have | FG 9 |
| I03 | Connector builder (activities and triggers) | C | W+R | Partial | FG 9 |
| I04 | Event triggers by polling or webhook; wait for an event and resume | C | W+R | Partial | FG 9; README platform changes |
| I05 | Relay to on-prem systems | C | R | N/N | FG 9 (runners are on-prem) |
| I06 | MCP, A2A, LLM connectors | C | W+R | Partial (A2A missing) | FG 9 |
| I07 | Mock connector for tests | C | W | Partial | orchestration/DryRun.tsx: workflow Test run where you supply each step's result (no agent runs). No mock connectors or agent-step mocks. |
| I08 | Data Fabric entities, choice sets, relations, file fields, access | C | W+R | Partial | FG 10 |
| I09 | Federated entities | C | R | Missing | FG 10 |
| I10 | Entities as agent context; query filter builder; schema import / export | C | W+R | Partial | FG 10 |
| I11 | Document Understanding: types, OCR, classify, extract, validate, split | E | R | Have | FG 11 (DocFlow) |
| I12 | Retraining, trainable splitter, model comparison | E | R | Partial | FG 11 |
| I13 | IXP models as folder and solution resources; BYO model | E | R | Partial | DOCUMENT_AUTOMATION.md §2 l.72 processes live in folders, §8 travel in templates, §8c self-hosted/own model; doc types are tenant-wide, not folder resources |
| I14 | Communications mining | E | R | Partial | FG 11, FG 13 |

## 12. Testing, insights, discovery, governance, install

| Id | UiPath feature | Ed. | Src | OOA | OOA evidence / what is missing |
|---|---|---|---|---|---|
| T01 | Test cases, test sets, mocks, data-driven tests | D, E | S+R | Missing | FG 12 (removed 26 Nov) |
| T02 | Test Manager: requirements, defects, ALM links, SAP heatmap | E | R | Missing | FG 12 |
| T03 | Autonomous test execution, Playwright, accessibility tests | E | R | Missing | FG 12 |
| T04 | Insights dashboards, custom dashboards, alerts, export | E | R | Have | FG 13 |
| T05 | Automation Hub: ideas, assessment, pipeline, process repository | E | R | Partial | FG 13 |
| T06 | Process mining | E | R | Partial | FG 13 |
| T07 | Task mining and task capture | E | R | Missing | FG 13 |
| T08 | Governance policies per product, priority, deployed to tenant / group / user | C | W+R | Have | FG 14 |
| T09 | Runtime governance switch | C | W | Partial | modules/governance GovernanceModule.java l.49-50: folder AI guardrails applied at run dispatch; code-analysis rules only at check-in, no on/off runtime switch |
| T10 | Pipelines (CI/CD) with templates | C | W+R | Partial | FG 14 |
| T11 | Source control view of cloud and external repositories | C | W | Partial | docs/functional/08 §12 Git sync: one-way mirror of the repository to a Git branch; no view to browse or pull from external repos |
| T12 | AI Trust Layer policy: models allowed, HITL, iteration caps, BYO only, audit off by default | C | R | Partial | FG 14 |
| T13 | Studio extension governance (2026-10) | C | R | Have | docs/functional/02 l.217-222: toolkits (OOA's extensions) need signing by a trusted publisher; toolkits.manage switches them on/off (10 l.103) |
| T14 | Automation Suite: Linux, EKS / AKS, OpenShift, offline, HA, DR | OP | R | Partial | FG 15 |
| T15 | IPv6 / dual stack | OP | R | Missing | FG 15 |
| T16 | LTS release line; single platform installer | D, OP | R | Partial | FG 15 |
| T17 | Marketplace: listings, agent catalogue, collections, download counts | C | W | Partial | platform/ui/src/console/Templates.tsx l.12-35 catalogue + regional shared templates; Get from Store only on branch 8e51f818; no download counts |
