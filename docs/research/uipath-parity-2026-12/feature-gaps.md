# UiPath (late 2026) vs OOA: feature gaps and proposed upgrades

Compiled 3 Dec 2026. Read-only check; nothing in the repository was changed.

- UiPath side: `scratchpad/uip/features.md` (20 sections) plus what Studio 27.0 shows on the user's PC.
- OOA side: worktree `C:/OOA/OneOfficeAutomation-Platform/.claude/worktrees/uipath-vendor-upgrades-7a35b8` (branch
  `claude/uipath-vendor-upgrades-7a35b8`, master 580a9772). Paths below are relative to it unless they start with
  `C:/`. Earlier gap IDs are from `C:/OOA/vendor-comparison/GAP_TRACKER.md`.
- "Have" = shipped and documented or in code. "Partial" = part of it is there (the missing part is named). "Missing" =
  no trace in docs or `platform/ui/src` (searched by name and by synonyms).
- Size: S = days, one screen or one module; M = 1-2 weeks, several parts; L = a new subsystem; XL = a product of its own.
- OOA Studio is browser-served (`/studio/`) and its agent canvas is a vertical list of step cards, not a free 2D
  canvas. Where UiPath's feature assumes a 2D canvas (pan, fit), the proposal is adapted to the card list.

---

## 1. Studio editor and debugging

| UiPath feature (own words) | OOA today | Proposed upgrade | Size | Gap ID |
|---|---|---|---|---|
| Step into / over / out, continue, stop, call stack | **Have**: F5, F10/F6, F11, Shift+F11, Shift+F5, call stack (docs/functional/14-studio-features.md §12; platform/ui/src/components/shortcuts.ts `run.*`) | None | - | - |
| Locals: see and change values while paused | **Have**: Run dock Variables tab, edit and Set while stopped, credentials read-only (14-studio-features.md §12) | None | - | - |
| Breakpoints with condition, hit count, log-only, enable/disable, Breakpoints panel | **Partial**: toggle F9, clear all Shift+F9, kept in the agent file, work in child agents (14-studio-features.md §12; shortcuts.ts `run.breakpoint`, `run.clearBreakpoints`). No condition, hit count, log-only or disabled state, no list (no match in platform/ui/src) | Breakpoint properties (condition expression, stop after N hits, "log a message and go on", switched off) and a Breakpoints tab in the Run dock listing all of them with jump-to-step | M | - |
| Watch expressions and an Immediate/evaluate box at a pause | **Missing** (no Watch/Immediate in platform/ui/src; StudioDebugger in platform/cli/.../StudioDebugger.java offers variables only) | Watch tab (pinned expressions re-evaluated at every stop) and an Evaluate box, both using the runner's own expression engine through the debugger; secrets masked | M | - |
| Run to this step, Run from this step, test one activity | **Partial**: Run from here (last run's values or defaults) and Run this step only exist (14-studio-features.md §13). No "Run to here" | Run to here = a one-off breakpoint plus Debug; add to the step menu | S | - |
| Slow step, highlight UI targets, log every activity | **Missing** (no slow-step or highlight option in the debugger; highlight exists only in capture, platform/ui/src/studio/CaptureEditor.tsx l.48) | Debug settings menu: slow step (4 speeds), highlight each UI target on the screen before acting, verbose step log; toggles kept apart from one-off actions | M | - |
| Pause on exception / continue on exception | **Missing** (no such option; failures go to Catch / On error, G28) | "Break when a step fails" in Debug: stop on the failing step before Catch/On error, with Retry step, Ignore and go on, or Continue to the handler | M | G28 (related) |
| Profile execution: time per activity as a heat map | **Partial**: step durations are in the run events ("done in N ms", platform/ui/src/studio/RunPanel.tsx l.36); no summary or colouring | Profile tab after a run: slowest steps, total/average per step, optional colour band on the cards | S | - |
| Remote debugging on another robot, live authoring on an unattended machine | **Missing**: Studio runs and debugs only on its own computer (14-studio-features.md §10) | Debug a draft run on a chosen runner (needs G54's "draft run" design), screen shown with the existing screen-picture call | L | G54 |
| Workflow Analyzer (rules, Analyze File, enforce before publish, custom rules) | **Partial**: Studio Validate + Problems tab (14-studio-features.md §9); Code analysis policy with 11 rules, refuse check-ins with errors (docs/functional/08-repository-versions-and-templates.md §11). Policy rules are not run inside Studio before check-in; no custom rules | Analyze in Studio: run the folder's code-analysis policy in the Problems tab (with rule ids), plus custom rules as small JSON/JS rule packs signed like toolkits | M | - |
| Data Manager: table of variables/arguments with inline type and default editing | **Partial**: Variables panel with types, input/output, defaults, uses count, rename everywhere (14-studio-features.md §7; platform/ui/src/studio/VariablesPanel.tsx l.298-311). It is a list plus editor, not a table | "Table view" switch in the Variables panel: one row per variable, inline name/type/default/in-out, sort by uses | S | - |
| Snippets library | **Partial**: shared clipboard between agents (platform/ui/src/studio/App.test.tsx l.626, 1293), blueprints (studio/CreateDialog.tsx). No saved snippet list | Snippets tab: save selected steps as a named snippet (workspace or shared from One CommandCenter), drag in | M | G39 (templates) |
| Object Repository | **Have**: studio/ObjectRepository.tsx (G42) | None | - | G42 |
| Open the invoked workflow; renaming an argument updates callers | **Partial**: "Open the agent it runs", "Run by" (14-studio-features.md §14); variable rename inside one agent (§7). Renaming an input does not update other agents' Run Agent mappings | Rename an agent input/output and update every Run Agent step in the workspace that maps it (with a preview) | M | - |
| Visual workflow diff, multi-file source control, three-way merge | **Partial**: version compare is a JSON line diff in the console (platform/ui/src/console/Repository.tsx l.335-356); check-out/check-in/versions in Studio (14-studio-features.md §19); server-side Git mirror (08 §12). No step-level diff, no Git in Studio | Step-level diff of two versions (cards added/removed/changed, changed fields listed) in Studio and the console; later, a Git panel only if G70 (Git as source of truth) grows | M | G70 |
| Built-in text editor with syntax colouring; code editors with completion | **Partial**: scripts and text open in a plain editor (platform/ui/src/studio/ItemEditors.tsx l.239 `TextEditor`) | Syntax colouring and bracket matching for Python, PowerShell, JS, VBScript, SQL, JSON, C# (also in the Run C# step, G41) | M | G41 |
| Data mapping editor | **Partial**: Quick map for Run Agent inputs (14-studio-features.md §7) | Leave as is; extend Quick map to JSON/table field mapping later | S | - |

## 2. Studio compact UI and layout

| UiPath feature (own words) | OOA today | Proposed upgrade | Size | Gap ID |
|---|---|---|---|---|
| Command palette (every command by name) | **Missing**: Ctrl+K goes to search, Quick add finds actions only (shortcuts.ts `app.search`; 14-studio-features.md §6); no palette in platform/ui/src | Command palette (Ctrl+Shift+P) built from shortcuts.ts and the menus: every command with its key, recent commands first | S | - |
| Hide left / bottom / right panels with keys (Ctrl+B, Ctrl+`, Ctrl+Alt+B) | **Partial**: top-bar toggles for left panel, Run dock and Action settings, and canvas full screen (14-studio-features.md §1, §21; studio/Editor.tsx l.312). No keys | Add the three keys to shortcuts.ts (the test there forces handlers) | S | - |
| Ribbon density modes and a "Standard view / compact layout" switch | **Missing** (no density setting in Studio) | Density switch Comfortable/Compact, remembered per person: icon-only top bar, tighter card and panel rows, smaller dock tabs | M | - |
| Compact cards: key properties as pills, named End rows, empty Else hidden | **Partial**: cards show a summary sentence or the note, folding with a "N steps folded" pill (14-studio-features.md §5; studio/Editor.tsx l.703) | Show 1-3 key inputs as pills on each card, an "End If / End Loop" row closing blocks, empty Else hidden by default | M | - |
| Zoom, fit, pan, overview minimap of the designer | **Missing** in the agent editor (zoom exists only in the workflow diagram, modules/orchestration/WorkflowEditor.tsx, and the DA page view) | Zoom (80-120 %) and an overview strip beside the step list (blocks, problems, breakpoints, current step; click to jump) | M | - |
| Icon rail of side panels | **Have**: left rail Explorer, Actions, Variables, Triggers (14-studio-features.md §1) | None | - | - |
| Bottom panels Output, Errors, Data, Terminal | **Partial**: Run dock tabs Run, Problems, Run log, Variables (14-studio-features.md §1). No terminal | No terminal (a shell in a browser-served Studio is a security risk, see G54); keep script runs | - | G54 |
| Breadcrumbs, Expand all / Collapse all | **Have** (14-studio-features.md §1, §5, §14; shortcuts.ts `steps.foldAll`, `steps.unfoldAll`) | None | - | - |
| Add activity inside the canvas (Ctrl+Shift+T) | **Partial**: Quick add Ctrl+K or `/` with an insertion hint (14-studio-features.md §5-6) | "+" between cards that opens Quick add at that point | S | - |
| Activities panel Favourites and Recent | **Missing** in Studio's Actions panel (favourites exist only in the menu, studio/studio.css l.548) | Favourites (star an action) and Recent groups at the top of the Actions panel | S | - |
| Status bar: connection, workspace, project language | **Partial**: One CommandCenter section and workspace path at the bottom of the Explorer (14-studio-features.md §3, §19) | Thin status bar: connected CommandCenter and user, workspace, unsaved count, problems count, target runner | S | - |
| Several files open in tabs; fast switching | **Have**: agents in tabs, up to 10 (studio/App.tsx l.49, l.83) | None | - | - |
| README on open, What's new page | **Missing** | Show an agent folder's README on open (toggle); What's new from release notes | S | - |
| Keyboard shortcut list | **Have**: components/ShortcutsDialog.tsx, shortcuts.ts | None | - | - |

## 3. Coding agents and CLI

| UiPath feature (own words) | OOA today | Proposed upgrade | Size | Gap ID |
|---|---|---|---|---|
| CLI to validate, build, run, publish | **Partial**: `ooa validate`, `ooa run`, `ooa conformance`, `ooa manifest` (platform/cli/.../CoreCommands.java); check-in only through Studio's server (cli/.../StudioServer.java l.352); no repository commands in the CLI (FullCommands.java list) | `ooa repo checkout / checkin / versions / analyze / promote` with an API key, so pipelines and coding agents can publish | M | G70 |
| New projects get AGENTS.md / CLAUDE.md for coding agents | **Missing** (no AGENTS.md or CLAUDE.md written by Studio) | Workspace gets AGENTS.md: flow JSON schema, where the action catalog is, `ooa validate/run`, rules (no secrets in steps); policy switch to turn it off | S | - |
| Install platform skills into third-party coding agents | **Missing** | "OOA skills" pack for Claude Code / Codex (build an agent JSON, validate, run, read problems) installed by `ooa skills install` | M | - |
| Machine-readable catalogue of activities | **Have**: `ooa catalog` writes docs/reference/action-catalog.jsonl (CoreCommands.java) | None | - | - |
| Coding agent inside Studio (plan, build, run, fix, explain, MCP tools, proposed changes shown as diff) | **Partial**: Assistant "Build from a description" and "Explain this agent" (14-studio-features.md §17; 09-ai-features.md §13); no tool loop, no run-and-fix | Agentic assistant with tools (validate, run, read Problems and run log, edit steps), changes shown as a step diff to accept or reject | L | G73 |
| AI commit message | **Missing** | Suggest "What changed" at check-in from the step diff | S | - |
| Coded workflows beside low-code | **Partial**: Python coded agents and Pull from Git (G70), inline C#/VB (G41) | Keep; Java coded agents and IDE plug-in stay Future | - | G70, G41 |
| Platform reachable by outside AI agents (MCP) | **Have** for running agents: `/api/mcp` with API key or OAuth (09-ai-features.md §14) | Add build-time MCP tools (validate, analyze, check in a draft) behind a separate permission | M | - |

## 4. Orchestrator / One CommandCenter

| UiPath feature (own words) | OOA today | Proposed upgrade | Size | Gap ID |
|---|---|---|---|---|
| Folders, subfolders, folder roles, personal workspaces | **Have**: 08-repository-versions-and-templates.md §2; Private workspace (14-studio-features.md §21) | None | - | - |
| Task-based layout, collapsible menu, overview landing page | **Have**: five-section menu (platform/ui/src/shell/menu.ts), Monitor > Overview (modules/insights/Overview.tsx) | None | - | - |
| Robot types and seats, maintenance mode, CPU/memory thresholds | **Have**: docs/functional/03-runs-runners-and-devices.md §11-13; G45 seats | None | - | G45 |
| Serverless and vendor cloud robots, elastic pools | **Partial**: serverless Agent APIs (03 §9, G55), pool scaling in the customer's cloud (G52); vendor-hosted runners Future | Keep as Future (hosting business decision) | XL | G52 |
| Jobs: start, stop, kill, resume, restart, state history | **Have**: 03 §3, §5 (pause, resume, stop, rerun), suspend/resume (G36) | None | - | G36 |
| Job video recordings | **Missing**: only a screen picture on request (03 §16) | Optional recording of unattended runs that fail (last minutes, or a screenshot per UI step as the cheap first step), kept with the run, off by default | M | - |
| Environment variables for processes | **Partial**: Shared Global values with per-person values (docs/functional/07-vault-credentials-and-connections.md §12); no per-folder or per-environment value | Per-folder overrides of shared values (dev/test/prod folders see their own) | S | - |
| JSON assets, credential assets | **Have**: Global values hold any JSON (07 §12); vault credentials (07 §4) | None | - | - |
| External credential stores | **Partial**: HashiCorp, Azure Key Vault, AWS Secrets Manager, CyberArk CCP (07 §9). No Google Secret Manager, Delinea, BeyondTrust | Add Google Secret Manager first, then Delinea and BeyondTrust | M | - |
| Storage buckets | **Have**: Data store and storage buckets (G66; modules/low-code/DataStore.tsx) | None | - | G66 |
| Queues: SLA, priority, unique reference, retries, encryption, bulk upload | **Have**: docs/functional/05-work-queues.md; G31 | None | - | G31 |
| Triggers: time (cron), queue, app event, HTTP | **Have**: docs/functional/04-schedules-and-triggers.md; G35 | None | - | G35 |
| Webhooks (signed), alerts with subscriptions | **Have**: event subscriptions (11-operations-audit-and-dashboards.md §7, G38), modules/insights/Alerts.tsx | None | - | G38 |
| Retention policies | **Have**: 11-operations-audit-and-dashboards.md §8 | None | - | - |
| Trace view with spans and cost per job | **Partial**: run timeline and AI calls tab with tokens (09-ai-features.md §6) | Run trace view: steps and child agents as spans with times, AI tokens and estimated cost per call | M | - |
| Chat assistant in the console that investigates failed jobs | **Partial**: One Chat runs agents and some administration (docs/user-guide/16-one-chat.md §3) | "Why did this fail?" on a failed run: summary from the run log, error and last screenshot, with a suggested fix | M | G73 |
| Solutions: deploy a group of resources as one unit, topology view | **Partial**: export / import / promote of agents with the agents they call (08 §13) | Named Solutions holding agents, workflows, forms, queues, triggers, shared values and connections; deploy and roll back together | L | - |
| MCP servers and context indexes managed per folder | **Partial**: one MCP endpoint per CommandCenter (09 §14), knowledge bases (G71) | Folder-scoped MCP tool lists | S | G71 |

## 5. Runner (Robot and Assistant)

| UiPath feature (own words) | OOA today | Proposed upgrade | Size | Gap ID |
|---|---|---|---|---|
| Service mode, unattended sessions, several sessions per server | **Have**: `ooa agent install-task`, `agent sessions` (FullCommands.java), G50 | None | - | G50 |
| Sign in / unlock before unattended runs | **Partial**: auto sign-in (G49); unlocking needs a credential provider | Keep Future | L | G49 |
| Picture-in-picture attended runs | **Missing** (Future: needs a native child-session host) | Small native PiP host shipped with the runner | L | G51 |
| Keep or disconnect sessions after a job | **Have**: after-run nothing / lock / sign out (03 §15) | None | - | - |
| Separate log levels | **Partial**: runner log level (03 §16) | Separate level for the local file and for One CommandCenter | S | - |
| Self-update, logs and screen on request | **Have**: 03 §16 | None | - | - |
| Assistant: launcher of attended automations, favourites, widgets | **Partial**: One Chat page, phone web app opening at the Task inbox (G69); the tray was removed | "My agents" launcher in the web app / One Chat: favourites, start with inputs, see own runs | M | G69 |
| Healing at run time with heal data reviewed in Studio | **Partial**: self-healing alternatives under More options (14-studio-features.md §8), AI screen targeting (G57) | Record each heal at run time, list them in Studio, apply the suggested selector fix | L | G57 |
| Citrix / VDI native selectors | **Missing** (Future) | Keep Future | XL | G56 |

## 6. Action Center and Apps

| UiPath feature (own words) | OOA today | Proposed upgrade | Size | Gap ID |
|---|---|---|---|---|
| Task inbox with forms, assignment, due times, escalation | **Have**: docs/functional/06-workflows-and-human-tasks.md §8-12; console/Inbox.tsx | None | - | - |
| Approvals from Teams / e-mail / phone | **Have**: G43 | None | - | G43 |
| Document validation tasks | **Have**: DocFlow review in the Task inbox (docs/DOCUMENT_AUTOMATION.md §4) | None | - | - |
| Low-code apps | **Partial**: pages, fields, buttons, record tables (G67; modules/low-code/Apps.tsx); no canvas designer or app expressions | Keep G67 Future items | L | G67 |
| Coded apps with a TypeScript SDK, coded task forms | **Missing** | Let an app page or a task form be a signed HTML/JS bundle using a small SDK (start agent, read/write data store, complete task) | L | - |
| Embedding in other apps | **Partial**: embed links, Teams package (G68) | Keep | - | G68 |

## 7. Maestro (agentic orchestration)

| UiPath feature (own words) | OOA today | Proposed upgrade | Size | Gap ID |
|---|---|---|---|---|
| Process modelling with robot, agent, human and API tasks, gateways, sub-processes, monitoring | **Partial**: workflows with agent tasks, human tasks, approvals, decisions, parallel branches, waits, sub-workflows and a timeline (06 §2, §6); diagram editor (modules/orchestration/WorkflowEditor.tsx). Not BPMN | BPMN 2.0 import/export mapped onto existing stage kinds; export the diagram as an image | M | G62 |
| Error handling per node, boundary events | **Partial**: branch failure stops or finishes others, then the workflow fails (06 §6) | Per-stage "on error go to" path and retry count | M | G62 |
| Instance management: pause, resume, go to, migrate | **Partial**: cancel (06 §13) | Pause, resume, retry a stage, skip a stage on a workflow run (audited) | M | - |
| Case management (case plans, rules + AI fallback, case app) | **Missing** | Keep Future; build only after the token-based engine | XL | G62 |
| Business flow canvas with inline chat/voice agents | **Missing** | Not now | XL | - |
| Process repository, patterns library | **Partial**: Ideas (G65), templates | Covered by section 13 | - | G65 |

## 8. Agents and AI governance

| UiPath feature (own words) | OOA today | Proposed upgrade | Size | Gap ID |
|---|---|---|---|---|
| Low-code AI agent (instructions, tools, output schema, model choice) | **Have**: `ooa.ai_agent/run` (09-ai-features.md §9), studio/AiAgentEditor.tsx | None | - | - |
| Coded agents (Python SDK) | **Partial**: `ooa.coded` (G70) | Keep | - | G70 |
| Tools: automations, MCP servers, knowledge, other agents | **Have**: G44 (MCP client, knowledge, approvals), G71 | None | - | G44, G71 |
| Escalations to people | **Have**: sensitive tools need approval; Task inbox approvers (09 §9; G44) | Assignment rules (round robin, workload) for escalations | S | G44 |
| Evaluations: eval sets, LLM-as-judge, trajectory, health score, scheduled runtime evals | **Missing**: agent test sets were removed on 26 Nov 2026 (commit 2c1eb2ed) | AI agent evaluations: inputs + expected outputs, exact-match and LLM-judge scorers, score per version, run in Studio and on a schedule | L | G61 |
| Guardrails: PII, harmful content, prompt injection, tool-level rules, LLM judge | **Partial**: masking with kinds, models allowed, content check (moderation), What it stopped (09 §3); limits on steps and tokens (docs/architecture/08-ai-architecture.md "Guardrails"). No prompt-injection or tool-level rules | Prompt-injection check on tool results and inputs; tool-call rules (block / log / ask a person) in the AI guardrails policy | M | - |
| AI Trust Layer: gateway, audit, usage, budgets | **Have**: AI calls per run, AI governance page, budgets and limits (09 §2, §6) | None | - | - |
| Bring your own model, model hub, per-model enablement | **Have**: Model Connections with 8 providers, roles, policy allow-list (09 §1, §3), console/ModelNames.tsx | None | - | - |
| Central model retirement with automatic fallback, region routing | **Missing** | A fallback connection per Model Connection, used when the main one fails or is retired | S | - |
| OpenTelemetry traces of agents | **Partial**: Prometheus/OTel metrics and log streaming (G38, 11 §7); no trace spans | Export run and AI-agent spans over OTLP | M | G38 |
| Conversational agents in Teams, Slack, websites | **Partial**: One Chat page in the console (docs/user-guide/16-one-chat.md) | One Chat as a Teams app and an embeddable web widget | M | G73 |
| Agent review / design policies | **Missing** | Code-analysis rules for AI agents (no limits set, sensitive tools not marked, no description) | S | - |

## 9. Integration Service / connectors

| UiPath feature (own words) | OOA today | Proposed upgrade | Size | Gap ID |
|---|---|---|---|---|
| Large connector catalogue | **Partial**: about 90 toolkits incl. Microsoft 365, Google, cloud AI (G14, G19); ready SaaS connectors still Pending | Keep G46: next connectors by customer demand | L | G46 |
| Connections with OAuth / keys, shared | **Have**: saved connections (07 §11; console/Connections.tsx), OAuth/NTLM (G23) | None | - | G23 |
| Connector builder (activities) | **Have**: import OpenAPI / Swagger / Postman (14-studio-features.md §16) | None | - | - |
| Connector builder for triggers; app event triggers | **Partial**: e-mail, Outlook, ServiceNow, universal poller, webhook triggers (14-studio-features.md §18) | Trigger designer on imported connectors (poll an operation, compare a cursor) | M | G46 |
| Relay to on-prem systems | **Partial (by design)**: runners inside the network reach local systems; serverless runs cannot | Not needed while runners are on-prem; revisit with vendor-hosted runners | - | G52 |
| MCP connector | **Have**: `ooa.mcp` (G44) | None | - | G44 |
| Agent-to-agent (A2A) connector | **Missing** (G44 notes A2A not added) | A2A client toolkit, then expose AI agents as A2A servers | M | G44 |
| LLM connectors (OpenAI-compatible, NIM etc.) | **Have**: `openai_compatible` provider (09 §1) | None | - | - |

## 10. Data Fabric

| UiPath feature (own words) | OOA today | Proposed upgrade | Size | Gap ID |
|---|---|---|---|---|
| Entities, fields, files, role-based access, activities | **Have**: Manage > Data store, folder-scoped, `ooa.data` (G66) | None | - | G66 |
| Relationships and choice sets | **Missing** (G66: relations Future) | Lookup fields between entities and choice lists | M | G66 |
| Federated entities read from external systems | **Missing** | Read-only entities backed by a database connection | L | - |
| Entities as AI agent context | **Missing** | Data store entity as a tool/context of `ooa.ai_agent` (read with filters, as the run's user) | S | - |

## 11. Document Understanding / IXP (DocFlow)

| UiPath feature (own words) | OOA today | Proposed upgrade | Size | Gap ID |
|---|---|---|---|---|
| Document types, classification, extraction, validation | **Have**: DocFlow 4.2 (docs/DOCUMENT_AUTOMATION.md; modules/document-automation/DocTypes.tsx, Review.tsx) | None | - | G59 |
| Splitting batches | **Have**: Recognise and split (DOCUMENT_AUTOMATION.md §8c; splitDialog.tsx) | None | - | - |
| OCR and LLM engines, handwriting, self-hosted model | **Have**: engines per cloud and model (§8c; Engines.tsx); handwriting via Azure read (G58) | None | - | G58 |
| Retraining from validated documents, trainable models | **Partial**: examples-based learning (G59; §8 "what its document types learned"); no trained models | Keep G59 Future | XL | G59 |
| Measure / compare model versions | **Have**: Test lab and test sets with accuracy (TestLab.tsx, testsets/, accuracy.tsx) | None | - | - |
| Compact validation screen (collapsible field groups, frozen columns) | **Partial**: review screen exists (review/); these two options not confirmed in code | Collapsible field groups and frozen first columns in table fields | S | - |
| Communications (e-mail, tickets) extraction | **Partial**: mail intake (§3), `ooa.comms` (G64) | Covered by section 13 | - | G64 |

## 12. Testing

| UiPath feature (own words) | OOA today | Proposed upgrade | Size | Gap ID |
|---|---|---|---|---|
| Test cases, test sets, mocks, data-driven tests | **Missing**: the testing module, mocks and CI plug-ins were removed on 26 Nov 2026 by decision (commit 2c1eb2ed, schema 50) | Decision for the user: reintroduce a lighter "agent checks" module (expected outputs per input set, mocks of steps), or leave to customers' CI with `ooa run` | L | G61 |
| Test Manager (requirements, defects, ALM links, heatmaps) | **Missing** | Not needed now | XL | G61 |
| CI/CD test plug-ins | **Partial**: `ooa validate` / `ooa run` usable in any pipeline (CoreCommands.java); plug-ins removed | Document a pipeline recipe; plug-ins only with a test module | S | G61 |
| Application, mobile, SAP, accessibility, Playwright tests | **Missing** | Not needed now | XL | G61 |
| Run one activity in isolation | **Have**: Run this step only (14-studio-features.md §13) | None | - | - |

## 13. Mining, Automation Hub, Insights

| UiPath feature (own words) | OOA today | Proposed upgrade | Size | Gap ID |
|---|---|---|---|---|
| Dashboards for jobs, queues, robots, ROI | **Have**: Insights Overview, Operations, Capacity, Value (11 §5; modules/insights/) | None | - | - |
| Custom dashboards, business KPIs, data API | **Have**: business figures and dashboards, analytics data API (11 §6) | None | - | - |
| Idea pipeline and assessments | **Partial**: Build > Ideas (G65; modules/coe/Ideas.tsx); CoE report kit Future | Keep | M | G65 |
| Process repository / BPMN process documents | **Missing** | Process documents attached to ideas (BPMN upload once BPMN import exists) | M | G62, G65 |
| Process mining | **Partial**: `ooa.mining` discover and conformance (G63); no mining console | Keep G63 Future | XL | G63 |
| Task mining / task capture | **Missing** | Keep Future | XL | G63 |
| Communications mining | **Partial**: `ooa.comms` (G64) | Keep | XL | G64 |

## 14. Automation Ops / governance

| UiPath feature (own words) | OOA today | Proposed upgrade | Size | Gap ID |
|---|---|---|---|---|
| Governance policies given to groups/folders | **Have**: Code analysis and AI guardrails policies to folders (modules/governance/Policies.tsx l.98-99), connector groups (G83) | None | - | G83 |
| Studio / designer policies (allowed activities per profile) | **Partial**: Forbidden actions rule (08 §11), Citizen Developer blocked toolkits (G45), Simple mode (G47) | Studio policy: hide forbidden toolkits in the Actions panel, not only refuse at check-in | S | G45 |
| Template governance | **Partial**: admin-managed template library (08 §14) | Which templates each role may start from | S | - |
| CI/CD pipelines (build, analyse, test, deploy) | **Partial**: approval before production (08 §7), promote between CommandCenters (08 §13), Git mirror (08 §12) | Promotion pipeline dev > test > prod with gates (analysis clean, approval) and history | M | - |
| Package feeds and trusted publishers | **Have**: signed toolkits (`ooa toolkit sign`), trusted publishers (G75 notes) | None | - | G75 |
| Human-in-the-loop policy, iteration caps | **Partial**: per-step limits and sensitive tools (09 §9) | Folder policy maximum for steps/tokens and "sensitive tools must ask" | S | - |
| Audit | **Have**: 11 §7 | None | - | - |

## 15. Install, on-prem and cloud

| UiPath feature (own words) | OOA today | Proposed upgrade | Size | Gap ID |
|---|---|---|---|---|
| Windows and Linux installs, containers | **Have**: docs/infrastructure/02, 03 | None | - | - |
| Kubernetes bundle (EKS/AKS/OpenShift) | **Partial**: Helm chart (G53, not on a real cluster); AKS notes (infrastructure/03 l.244); no OpenShift guide | Install once on a real cluster (AKS or EKS) and write the OpenShift notes | M | G53 |
| HA, backup/restore, DR | **Have**: infrastructure/06, 07; `ooa backup`, `ooa dr` | None | - | - |
| Offline install | **Have**: infrastructure/02 l.130 (offline package) | None | - | - |
| Multi-tenant SaaS, regions | **Have**: architecture/09; `ooa region`, `ooa tenant` | None | - | - |
| IPv6 / dual stack | **Missing** (no install guidance; only an IPv6 address range note, infrastructure/09 l.208) | Test and document dual-stack | S | - |
| Single installer with LTS channel | **Partial**: signed release manifests, `ooa release verify`, releases page | Name an LTS line and its support period | S | G80 |
| Consumption units | Not needed (G82) | - | - | G82 |

---

## Counts per area

| Area | Have | Partial | Missing |
|---|---|---|---|
| 1 Studio editor and debugging | 3 | 10 | 4 |
| 2 Studio compact UI and layout | 4 | 5 | 5 |
| 3 Coding agents and CLI | 2 | 3 | 3 |
| 4 Orchestrator / CommandCenter | 10 | 7 | 1 |
| 5 Runner | 3 | 4 | 2 |
| 6 Action Center and Apps | 3 | 2 | 1 |
| 7 Maestro | 0 | 4 | 2 |
| 8 Agents and AI governance | 5 | 4 | 3 |
| 9 Integration Service | 4 | 3 | 1 |
| 10 Data Fabric | 1 | 0 | 3 |
| 11 Document Understanding | 4 | 3 | 0 |
| 12 Testing | 1 | 1 | 3 |
| 13 Mining, Hub, Insights | 2 | 3 | 2 |
| 14 Automation Ops | 3 | 4 | 0 |
| 15 Install | 4 | 2 | 1 |
| **Total** | **49** | **55** | **31** |

(Rows marked "Not needed" are left out of the counts.)

## Recommended order

**Phase 1: Studio quick wins (S, about 1-2 weeks together)**
1. Command palette (Ctrl+Shift+P) built from shortcuts.ts and the menus.
2. Panel keys Ctrl+B / Ctrl+` / Ctrl+Alt+B, plus a "+" between cards that opens Quick add.
3. Favourites and Recent at the top of the Actions panel.
4. Status bar (CommandCenter and user, workspace, unsaved, problems, runner).
5. Run to here, and a Profile tab of step times after a run.
6. Variables "Table view" (Data Manager style).
7. AGENTS.md written into the workspace for coding agents.

**Phase 2: Studio compactness and debugging (M)**
8. Density switch Comfortable/Compact, with key inputs as pills, End rows and empty Else hidden.
9. Breakpoint conditions, hit counts, log-only and a Breakpoints tab.
10. Watch tab and Evaluate box at a pause.
11. Debug settings: slow step, highlight targets, break when a step fails.
12. Zoom and an overview strip for long agents.
13. Run the folder's code-analysis policy inside Studio's Problems tab.
14. Step-level visual diff of two versions (Studio and console).
15. Snippets tab and syntax-coloured script editor.

**Phase 3: Coding agents and AI**
16. `ooa repo` CLI commands (checkout, checkin, analyze, promote) and an OOA skills pack for Claude Code / Codex.
17. Agentic Studio assistant (validate, run, read problems, propose a diff to accept) (L, G73).
18. AI agent evaluations with exact and LLM-judge scorers (L).
19. Prompt-injection check and tool-call rules in the AI guardrails policy; fallback model connection.
20. Run trace view with spans and AI cost; OTLP export.

**Phase 4: Platform (M-L)**
21. Solutions: deploy agents, workflows, queues, triggers and values as one unit.
22. Per-folder overrides of shared values and a dev > test > prod promotion pipeline with gates.
23. Recording of failed unattended runs (screenshots per UI step first).
24. One Chat in Teams and as a web widget; "Why did this fail?" on runs.
25. Data store relations and entities as AI agent context; BPMN import/export for workflows.

**Later or decisions needed**: remote debugging on a runner (G54), testing module reintroduction (G61, removed 26 Nov),
case management (G62), PiP (G51), coded apps SDK, federated entities, A2A.
