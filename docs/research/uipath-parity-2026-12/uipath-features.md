# UiPath platform feature inventory (as of early Dec 2026)

Compiled 2026-12-03 from docs.uipath.com release notes and user guides and uipath.com pages. All wording is our own summary.
Legend: **(new YYYY-MM)** = first released (preview or GA) in 2025-2026, by release-note date. **[P]** = preview at time of writing. Items without a tag are long-standing baseline features.
Caveat: some UiPath release-note pages carry inconsistent dates (noted by UiPath corrections). Where the month is approximate it is marked "~".

---

## 1. Studio (desktop, 2026.10 LTS)

Sources: https://docs.uipath.com/studio/standalone/2026.10/release-notes/2026-10-0 ; https://docs.uipath.com/release-notes/other/latest/release-notes/desktop-2025-10 ; https://docs.uipath.com/studio/standalone/2026.10/user-guide/debugging-actions ; https://docs.uipath.com/studio/standalone/2026.10/user-guide/test-activities ; https://docs.uipath.com/studio/standalone/2025.10/release-notes/2025-10-18 ; https://docs.uipath.com/autopilot/other/latest/release-notes/august-2026

### Shell, panels and layout
- Backstage view (Start, Templates, Tools, Settings, Help) with project/solution creation.
- Docked panels: Project/Explorer, Activities, Snippets, Designer, Properties, Outline, Output, Error List, Data Manager, Object Repository, Resources, Find References.
- UX refresh: new visual identity, better docking, breadcrumbs, collapsible logic blocks (new 2025-10).
- Data Manager: table layout for variables, arguments, imports, with inline type and default editing (new 2025-10 layout).
- Ribbon display modes Compact / Minimal (default) / Expanded (new 2026-10).
- Side panels opened by icon rail; Profiling moved to its own side panel (new 2026-10).
- Empty-state guidance in Properties, Outline and Profiling panels (new 2026-10).
- Terminal panel with tabs, Working/Needs-attention badges, find, clickable links (new 2026-03 STS; in 2026-10 LTS).
- Extensions panel (Recommended, Open VSX, Installed, local .vsix), manual updates with a configurable release delay (default 72 h), governed by Automation Ops (new 2026-10).
- Built-in text editor for files under 10 MB with syntax colouring for Python, SQL, PowerShell, JS, Java, C#, VB, XML, JSON (new 2026-10).
- Explorer: file-type icons per workflow kind, Open with, Copy Path, inline rename, "Other" filter (new 2026-10).
- Opens project/solution README on load (toggle) (new 2026-10).
- "What's new" page per content revision (new 2026-10).
- Fast project switching keeps up to three projects loaded (new 2026-10).
- Faster startup and workflow open, skeleton loading, lower memory on large JIT compiles (new 2026-10).

### Designer (compact design experience)
- Sequence, Flowchart, State Machine, Global Exception Handler and Long Running Workflow (BPMN-style, human + robot steps) authoring (Long Running Workflow new 2025-10).
- Compact cards: key properties shown as pills; Switch cases, Catch exception types and Else If conditions shown as pills; wider cards (new 2026-10).
- Containers close with a named End row (e.g., End If); Try Catch / Switch branches as single containers; Sequence headers hidden inside containers (new 2026-10).
- Else branch collapsed by default; Hide Else for empty Else (new 2026-10).
- Double-click Invoke Workflow File opens the target; multi-select context menu (Disable, Surround with Try Catch, Delete) (new 2026-10).
- Stand-in card with guidance for very deeply nested activities (new 2026-10).
- Data Mapping editor for mapping complex structures between systems (new 2025-10).
- Activity search, favourites, recent, snippets; drag-and-drop; Ctrl+Space quick add.

### Properties panel
- Property grid with expression editor (VB/C#), IntelliSense, variable/argument creation from fields.
- Undo/redo inside the Properties panel; read-only fields can be scrolled and copied (new 2026-10).
- Catch block exception type editable in Properties (new 2026-10).
- Mark as Private / Mark as Public to control whether values reach logs (new 2026-10).
- Invoke Code editor with syntax colouring and IntelliSense for C#/VB.NET on the card, also for Python script inputs (new 2026-10).
- Invoke Workflow File: argument search box, all mismatches reported in one validation (new 2026-10).
- Renaming a workflow argument updates all Invoke Workflow File callers and keeps values (new 2026-10).

### Object Repository
- Reusable UI descriptors organised as Applications > Versions > Screens > Elements; UI libraries shared via packages.
- Capture elements, edit descriptors, link activities to repository elements, highlight, update in bulk.
- Warning before renaming a variable/argument used by an Object Repository activity; Open File Location to reach the stored selector/descriptor (new 2026-10).

### Debugging
- Debug File / Debug Project, Run File / Run Project; Debug and Run modes.
- Breakpoints (toggle, conditional, hit count, log message, enable/disable) and Breakpoints panel.
- Step Into, Step Over, Step Out, Continue, Break (pause), Stop, Restart; Focus on current activity.
- Slow Step with four speeds; Highlight Elements; Log Activities; Continue on Exception / Pause on Exceptions.
- Locals panel (view and change variable, argument, property values while paused).
- Watch panel (custom expressions), Immediate panel (evaluate expressions at a pause), Call Stack panel.
- Run to this Activity, Run from this Activity (enters paused state; not inside Try Catch, Switch, Parallel, Pick, Trigger Scope, Retry Scope).
- Test Activity: run one activity in isolation with chosen inputs; results in Output (not available while debugging).
- Profile Execution: per-activity timing heat map; now its own Profiling side panel (panel new 2026-10).
- Debug Settings menu separates toggles from one-off actions (new 2026-10).
- Remote debugging on an unattended robot or another machine; renamed Configure Remote Session; targets remembered per tenant/folder; configurable agent-ready timeout (rename new 2026-10).
- Live authoring for unattended robots: Session Mode keeps one remote session so you can indicate/record UI remotely, with a Remote View panel streaming the screen (new 2026-10).
- Solution debugging: Run Job into a sibling project deploys it to a debug folder in Personal Workspace and runs it as an Orchestrator job (new 2026-10).
- Run and debug Maestro `.flow` files from the ribbon (new 2026-10).

### Workflow Analyzer
- Built-in rule sets (naming ST-NMG, design best practice ST-DBP, usage ST-USG, maintainability ST-MRD, security ST-SEC, UI automation UI-*, etc.), custom rules via SDK, severity levels, per-project and governance-enforced rule configuration.
- Analyze File / Analyze Project, enforcement before Run/Publish, CLI/pipeline execution.
- Build Project check catches compile errors (e.g., invoking a deleted file) without running or publishing (new 2026-10).
- ST-USG-014 rule accepts longer text and < / <= (new 2026-10).

### Source control
- Git (clone, commit, push, pull, branches), SVN and TFS integration.
- Source Control panel: Changes section with per-file diffs, commit and push; Autopilot "Generate commit message" (new 2026-10).
- Graph section: multi-lane history with checkout, revert, reset, stash (new 2026-10).
- Visual workflow diff for sequences, flowcharts and state machines, with property diffs (new 2026-10).
- Three-way merge view for text conflicts in .cs/.json/.txt (new 2026-10).
- Stable AssemblyReferences ordering so opening a project does not dirty files (new 2026-10).
- Detects disk changes from agents, editors, Git, Terminal and reloads open files with keep/load choice (new 2025-10.18 / 2026-10).

### Templates, libraries, packages, publishing
- Process, Library, Test Automation, Template project types; REFramework and other templates; library publishing with UI libraries.
- Template governance controls (which templates teams may use) (new 2025-10).
- Template cards with version drop-down and hover details; package search tolerant of word order and typos (new 2026-10).
- Runtime-only package warning in Explorer with auto-fix to design-time equivalents (new 2026-10).
- Official package feed moved to pkgs.uipath.com (new 2026-10).
- Assembly signing of generated DLLs at publish and design time (new 2026-10).
- Minimum Robot version per project: 22.4 / 24.10 / 26.10 (new 2026-10).
- UiPath Platform Installer replaces the Studio MSI; LTS and offline installer options (new 2026-10).
- Spreadsheet-style test data editing at design time (new 2025-10).

### Solutions (Studio Web parity)
- Open, edit and save Studio Web solutions in Studio (new 2025-10).
- Create solutions in Studio; Add to Solution grouped as Maestro Orchestrate / Maestro Automate / RPA; browse all project kinds (apps, agents, API workflows, agentic processes) (new 2026-10).
- Publish Solution to tenant feed, Personal Workspace (deploy + activate) or local folder (new 2026-10).

### Coded workflows
- C# coded workflows and coded test cases alongside low-code; coded automation services (system, UI automation, etc.).
- Automatic XML documentation for coded automations (new 2025-10).
- Low-Code Viewer renders CodedWorkflow classes as a visual canvas [P] (new 2026-10).
- UiPath.Coded.Workflow package updates (2026-10).

### Autopilot and coding agents
- Autopilot coding agent in Studio: plan from specs, build/edit, extract UI data, run, troubleshoot, debug, explain; 30+ built-in tools, auto-loaded skills catalogue, subagents, memory, MCP servers from Orchestrator, follows AGENTS.md; Ctrl+Alt+I focus (GA new 2026-08 STS; in 2026-10 LTS).
- Autopilot licensing: included with Studio, monthly per-user quota (new 2026-08).
- Autopilot Agent chat became default; legacy card panel opt-in, removed in 2026.10 (new 2025-~10/2026).
- Proposed agent changes open in a read-only Compare Files tab (new 2026-10).
- Third-party coding agents (Claude Code, OpenAI Codex) supported in the IDE; UiPath CLI needs .NET 10 (new 2025-10.18 patch, ~2026-10).
- Coding Agents tab (Backstage > Tools): detects agent CLIs, manages UiPath CLI, installs UiPath skills and Studio extension per agent (new 2026-08).
- New projects get AGENTS.md (and CLAUDE.md); policy can disable; activity docs copied into project on restore (new 2026-10).
- Generate workflows/expressions with Autopilot (earlier feature, 2024-2025).

### Observability / Healing Agent
- Healing Agent: at run time recovers from UI changes and records heal data (2025).
- Observability panel replaces Healing Agent data in the Autopilot panel; analyse Orchestrator heal data or a debug file, review suggested target fixes and apply them (new 2026-10).
- Healing Agent failure reasons shown in Orchestrator robot logs (new 2026-06).

---

## 2. Studio Web

Sources: https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-september-2026 ; https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-july-2026 ; https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-june-2026 ; https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-april-2026 ; https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-march-2026

- Browser IDE for RPA (cross-platform), API workflows, agents, apps, Maestro, solutions; Solution Explorer.
- API workflows (serverless HTTP/JSON orchestration); flat fee per execution (new 2026-09).
- Multiple open files, grouped Issues panel (new 2026-03); Issues renamed Health Analyzer with filters (new 2026-04).
- Move solutions between local machine and cloud; automatic snapshots; add/exclude projects (new 2026-03).
- Duplicate projects, publish from Solution Explorer, link to Automation Hub business processes (new 2026-04).
- Save cloud projects locally; linked Automation Hub ideas (new 2026-05).
- Guided deployment panel, version history, Log Message in API workflow, Test Manager links, `main` default branch (new 2026-06).
- Project type renames, categorised project creation, local RPA runs without publishing, debugger changes (new 2026-06).
- Maestro Case and Maestro Flow project types; remove unused packages (new 2026-07).
- Local setup for Enterprise; Base64/File conversion activities; safer branch switching; solution templates in Local Workspace (new 2026-07).
- Nested project folders; local debug uploads only changed files (new 2026-09).
- Read-only solution sharing with notifications; Deploy as default toolbar button (new 2026-09, Dedicated).
- Build API workflows with a coding agent (GA new 2026-09).
- Autopilot coding agent in Studio Web for many project types [P] (new 2026-09).
- Choose tenant or folder feed when publishing/deploying; branch switching keeps uncommitted work; paste multiple key-value pairs into dictionaries (new 2026-10).
- Autopilot for generating workflows, apps, VB expressions, API workflows (Dedicated new 2026-05).

---

## 3. StudioX

Sources: https://docs.uipath.com/release-notes/other/latest/release-notes/desktop-2025-10 ; https://docs.uipath.com/studio/standalone/2026.10/release-notes/2026-10-0

- Citizen-developer authoring profile: Excel, Outlook/Gmail, Word, PowerPoint, files, browser/app cards; Notebook (Excel scratchpad); Project Notebook; templates.
- StudioX capabilities folded into Studio as "Studio for Citizen Developers" profile (new 2025-10).
- StudioX Excel Add-in as optional installer component (2026-10).
- Publishing with Automation Express licences fixes; no new StudioX-specific features listed in 2026.10.

---

## 4. Orchestrator

Sources: https://docs.uipath.com/orchestrator/automation-cloud/latest/release-notes/january-2026 ; .../february-2026 ; .../march-2026 ; .../june-2026 ; .../october-2026 ; https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-may-2026 ; https://docs.uipath.com/release-notes/other/latest/release-notes/on-premises-platform-2-2510-0

### Folders, identity, access
- Modern folders, subfolders, Personal Workspaces, folder-level roles; classic folders removed (Robots OData endpoints deprecated 2026-06/07).
- Folder Delete warns about dependent automations (new 2026-01).
- Folder-level access reviews, role export (new 2025-10 on-prem).
- Personal Workspace subfolders (new 2026-05); PW changes recorded in audit (new 2026-10).
- Tenant default execution identity applied to new folders; "Run as Myself" renamed Inherit parent job identity, works for foreground jobs (new 2026-06).
- Foreground jobs default to the Any execution account (new 2026-06).
- New task-based layout: folder tree, unified Resources page, Create new menu, quick actions, collapsible sidebar (new 2026-10).
- Automation Registry for cross-folder deployment and resource management (new 2026-04).
- Tenant Overview as default landing page (new 2026-05); refreshed overview pages with quick actions (new 2026-02).

### Robots, machines, execution
- Unattended, attended, NonProduction, Testing robots; machine templates, standard machines; runtime licences; robot accounts.
- Serverless (Cloud Robots - Serverless) and Cloud Robots - VM / Elastic Robot Orchestration pools.
- Serverless static IPs in more regions (new 2026-04); default Serverless template auto-attached on solution deploy (new 2026-05).
- Serverless coded processes can reach on-prem APIs via Relay (new 2026-07).
- User-managed robot version updates for VM/ERO pools with custom images (new 2026-03).
- Windows 10/Server 2019 standard images deprecated (new 2026-10).
- Machine maintenance mode with option to stop running jobs first (new 2026-02).
- Environment variables for RPA processes (Robot 25.10+) (new 2026-09).

### Processes, jobs, solutions
- Processes, packages (single All packages view new 2026-02), entry points, input/output arguments, job priorities, SLA.
- Jobs: start, stop, kill, resume, restart, duplicate (new 2026-04), job state history timeline (new 2026-02), redesigned Jobs side panel (new 2026-01), Go to folder from cross-folder grid (new 2026-06).
- Job recordings (video) with delete action (new 2026-03).
- Attachment/file-type job arguments (Robot 2025.10+ enforced 2026-10).
- Solutions deployment, topology view (new 2026-10), Jobs tab in deployment panel (new 2026-06).
- Coded agents publishable and schedulable; agent job tracing (new 2025-10).
- Autopilot Chat in Orchestrator: manage resources, investigate failed jobs (new 2026-10).
- Retention policies for jobs and queue items (new 2025-10).

### Queues
- Queues with SLA, risk SLA, auto-retry, unique reference, schema validation, encrypted queues; bulk upload; queue item bulk edit (new 2026-07).
- QueueItem events with retry/correlation fields (new 2026-01); `QueueItem.retried` webhook (new 2026-03).
- Created columns for transaction items (new 2026-03); record failed jobs with failed transactions (new 2026-10).
- Encrypted queues also encrypt processing exceptions (new 2026-07).
- Queues can start Maestro processes (new 2026-07).

### Triggers
- Time triggers, queue triggers, event (Integration Service) triggers, API/HTTP triggers (API triggers new 2025-10 on-prem).
- Traces tab for event triggers (new 2026-01); clearer trigger-disabled messages (new 2026-01).
- Queue-trigger recheck under load (new 2026-01).
- Faster HTTP trigger long polling with completion signals (new 2026-02).

### Assets, credentials, storage
- Text, bool, integer, credential, secret assets; global or per-robot/per-user values.
- JSON assets and redesigned asset form (new 2026-10).
- Asset Access Scope setting; asset lookup by name via API (new 2026-05).
- Credential stores: CyberArk, Azure Key Vault, HashiCorp Vault, BeyondTrust, Thycotic/Delinea, AWS Secrets Manager, Google Secret Manager (new 2025-10), Delinea Secret Server read-only (new 2026-05); credential store search in folder rules (new 2026-03); trace IDs for failures (new 2026-10).
- Storage buckets (Orchestrator, Azure, AWS S3, MinIO); previews, direct download (new 2026-02); encrypted buckets (new 2026-05); OR.Buckets scope (new 2026-03).

### Webhooks, alerts, logs, monitoring
- Webhooks on job/robot/queue/trigger events with HMAC signing.
- Alerts with subscriptions and email digests.
- Robot logs, audit logs (old entries purged after 6 months from 2026-03), log export to Insights/external.
- Monitoring: machines, sessions, processes, queues, jobs views.
- Redesigned Trace view with spans and cost details (new 2026-03).
- MCP Servers hosted in Orchestrator (GA new 2025-11); MCP OAuth flow [P] (new 2026-07).
- Indexes (context grounding) managed per folder (new 2025-10/11).
- Enforced tenant encryption on request (new 2026-10).
- Integration Service connections managed inside Orchestrator folders (new 2026-03).

---

## 5. Robot and Assistant

Sources: https://docs.uipath.com/release-notes/other/latest/release-notes/desktop-2025-10 ; https://docs.uipath.com/robot/standalone/2025.10/release-notes/2025-10-12 ; https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-october-2026

- Robot service (service or user mode), Executor, unattended session handling, high-density robots, RDP sessions, login to console.
- Dual logging: separate level for local file vs Orchestrator (new 2025-10).
- Arguments over 10,000 characters and file-type arguments (new 2025-10).
- Keep or disconnect sessions after a job; executor start-up delay variable (new 2025-10).
- Smart card UPN domain support; proxy settings migration; Windows Server 2025 support; .NET Framework 4.7.2 minimum (new 2025-10).
- Windows Hello for Business / smartcard for robot console sessions (new ~2026-06).
- Per-invocation Medium+ integrity elevation for isolated invokes and Invoke Process (new ~2026-04).
- Machine-level proxy.json for robot processes (new 2026 patch).
- Assistant: process launcher, widgets, favourites, schedules, Apps launcher, Autopilot for Everyone chat entry point.
- Assistant Web (browser-based assistant).
- No new Assistant features listed in Sept-Oct 2026 release notes.

---

## 6. Action Center and Apps

Sources: https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-october-2026 ; .../cloud-platform-september-2026 ; .../cloud-platform-june-2026 ; .../cloud-platform-may-2026 ; .../on-premises-platform-2-2510-0

### Action Center
- Form, external, document validation/classification, app tasks; task catalogues, assignment, SLA, inbox.
- Search by task ID/keywords, Sort & Filter panel (new 2025-10 on-prem).
- Teams as notification channel for Maestro/Agents (new 2026-03, Public Sector).
- Coded Action App as the task interface (new 2026-06).
- Human-in-the-loop tasks added by a coding agent (GA new 2026-09).
- Validation Station compact view: collapsible field groups (new 2026-09), frozen leading columns (new 2026-10).

### Apps
- Low-code Apps (VB), web app projects in Studio Web with inline automation (new 2025-10).
- Coded Apps with TypeScript SDK (new 2026-05); Coded Action Apps (new 2026-06).
- Public Apps API (new 2026-07), PAT auth (new 2026-07), delete deployed apps via API (new 2026-09).
- Build coded web apps and Action apps with a coding agent (GA new 2026-09).
- Publish/deploy coded apps from Orchestrator; VB expressions on .NET 10 (new 2026-10).
- "Apps processes" renamed Code-behind (new 2026-10).

---

## 7. Maestro (agentic orchestration)

Sources: https://docs.uipath.com/maestro/automation-cloud/latest/release-notes/may-2026 ; .../june-2026 ; .../july-2026 ; .../september-2026 ; https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-march-2026

### Maestro BPMN (agentic processes)
- BPMN 2.0 modelling in Studio Web: tasks (agent, RPA, API workflow, human/Action, Integration Service send/receive), gateways, events, subprocesses, multi-instance; process variables; instance management, monitoring, migration (GA 2025).
- Per-node error handling, subprocess error start events, loop output combining, agent debug jobs (new 2026-03).
- Error output variables on boundary events, progressive loading (new 2026-03).
- Export BPMN diagrams as images (new 2026-03).
- Data Fabric queries returning arrays, instance throttling indicator (new 2026-04).
- Notification Service task; hitlTask output; IXP extraction from job attachments (new 2026-05).
- Process Repository GA (capability map, BPMN modelling, versioning, comments) (new 2026-05).
- Functions (Python) service task [P] (new 2026-06).
- Canvas toolbar, quick-add menu, categorised implementations (new 2026-06).
- Subprocess signal propagation (cancel/pause/resume), GoTo in running subprocess, migration with subprocess variables (new 2026-07).
- Queue start event and queue tasks (new 2026-07).
- BPMN evaluations [P] (new 2026-09); Patterns library for BPMN (new 2026-09).
- Labels renamed: Maestro BPMN / Maestro Case / Maestro Flow (new 2026-06).

### Maestro Case (agentic case management)
- Case project type with Case Plan Designer, Case Manager (rules plus AI agent fallback), Case App workspace, Case Instance Management (controlled GA 2026-03; new 2026-06).
- Case Manager decision traceability (new 2026-07).
- CaseApp API: start ad-hoc tasks, attach payload, close cases (new 2026-09).
- Case Manager Agent [P]; build a Case with a coding agent [P] (new 2026-09).

### Maestro Flow
- Flow canvas for business orchestration in Studio Web and VS Code [P 2026-07], GA (new 2026-09).
- Inline low-code agents, chat and voice conversational agents in Flow [P] (new 2026-07/09).
- MCP tool configuration in Flow (new 2026-09).
- Inline Data Fabric entity modelling, coded functions as nodes, native document processing nodes [P] (new 2026-09).
- Build a Flow with a coding agent (GA new 2026-09); create Flow projects in Studio desktop (new 2026-09).
- Maestro Automate (GA new 2026-09).
- Autopilot coding agent for Flow/BPMN/Case [P] (new 2026-09).
- Cartographer design output feeds the Model stage (new 2026-09).

---

## 8. Agent Builder and Agents

Sources: https://docs.uipath.com/agents/automation-cloud/latest/release-notes/november-2025 ; .../january-2026 ; .../march-2026 ; .../may-2026 ; .../september-2026 ; .../october-2026 ; https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-july-2026 ; .../cloud-platform-june-2026 ; .../cloud-platform-april-2026

### Building
- Low-code agents in Studio Web Agent Builder: system/user prompts, input/output schema, model choice (GA 2025).
- Coded agents (Python SDK, LangGraph etc.) publishable to Orchestrator (new 2025).
- Canvas: visual node-based design view (GA new 2026-01).
- Prompt editor with inline references (new 2026-06).
- Clone a low-code agent as a coded Python agent (new 2026-04).
- Autopilot chat for Agent Builder [P] (new 2026-03); Autopilot Agent default [P] (new 2026-09).
- Agent review grading A to F with fixes [P] (new 2026-10).
- Build agents with Coding Agents / `uipath-agents` skill (P 2026-07, GA new 2026-09).
- Advanced agents: file workspaces, sub-agents, programmatic tool calls [P] (new 2026-09).
- Unified Python runtime for low-code and coded agents (new 2026-03).
- Models: GPT, Claude, Gemini (Gemini preview 2025-11); premium model tier [P] (new 2026-06); BYO LLM for coded agents (new 2026-03).

### Tools and contexts
- Tools: RPA processes, API workflows, Integration Service activities, other agents, MCP servers (GA new 2025-11), Analyze Files (GA new 2026-07).
- Contexts: Context Grounding indexes (folder permissions, Index Health 2025-11), Data Fabric entities (GA new 2026-09).
- File support across runs, traces, tools, escalations (new 2026-01).

### Escalations
- Escalations to humans via Action Center apps with outcomes and memory.
- Assignment criteria: workload, all users in group, round robin, LLM-inferred (new 2026-07).

### Evaluations
- Evaluation sets, evaluators (exact match, LLM-as-judge, trajectory), agent health score.
- Optimize: suggests prompt improvements from evaluation results (new 2026-01).
- Prompt coverage indicator (new 2026-07).
- Runtime evaluations on deployed agents, on demand or scheduled [P] (new 2026-10).

### Guardrails
- Tool-level and agent-level guardrails (block, log, escalate) with custom rules.
- Built-in PII and prompt-injection guardrails [P] (new 2025-11).
- Harmful content, IP protection, user prompt attack guardrails [P] (new 2026-05).
- LLM-as-judge guardrail [P] (new 2026-09).
- BYO guardrail subscriptions (Azure AI Language, Azure Content Safety, Noma) [P] (new 2026-10).
- Guardrails apply to coded agents from 2026-12-02 (new 2026-10 notice).

### Deployment and operations
- Conversational agents (GA new 2025-11), embed in websites via iFrame (new 2026-01).
- Teams and Slack channels (GA new 2026-04); Teams channel mentions (new 2026-10).
- Agents in Maestro Flow (GA new 2026-09); chat and voice agents in Flow (new 2026-09).
- Agent instance management: traces, Feedback tab (new 2026-01), Guardrails tab (new 2026-03).
- OpenTelemetry trace export; custom trace TTL (new 2026-03).
- Agent design policies in Studio Web (GA new 2026-09).
- Data residency in UAE (new 2026-03); available in Dedicated (new 2026-05).

---

## 9. Integration Service

Sources: https://docs.uipath.com/integration-service/automation-cloud/latest/release-notes/august-2026 ; https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-july-2026 ; .../cloud-platform-may-2026 ; .../cloud-platform-april-2026 ; .../on-premises-platform-2-2510-0

- Connector catalogue (hundreds of SaaS, LLM, database, ERP connectors), connections with OAuth/API key/basic, shared connections.
- Connector Builder with Activity Designer and Trigger Designer (new 2025-10).
- Event triggers (polling and webhook), "Wait for an Event and Resume" for long-running workflows (new 2025-10).
- HTTP Webhook connector with header auth (new 2026-07).
- New connectors 2025-2026: GenAI Activities, DeepSeek, OpenAI-V1-compatible LLM, SAP BAPI/OData, Workday REST (2025-10); Azure Defender/Sentinel (2026-03); A2A (agent-to-agent) connector controlled GA (new 2026-04); Nvidia NIM (GA new 2026-05); Test Manager connector (new 2026-07); Snowflake Cortex run-agent (new 2026-07).
- Database Hub connector: GA in RPA workflows with triggers (new 2026-07).
- Relay: private connections to on-prem systems without VPN (new 2026-05); container form, client 26.4.x, support status (new 2026-06/07); AWS assume-role via Relay (new 2026-07).
- MCP connector [P 2026-07], GA (new 2026-08).
- Connections moved into Orchestrator folders (new 2026-03).
- OAuth PKCE for Outlook 365 / Microsoft 365 (new 2026-11).

---

## 10. Data Fabric / Data Service

Sources: https://docs.uipath.com/data-service/automation-cloud/latest/release-notes/september-2026 ; https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-may-2026

- Entities, fields, relationships, choice sets, file fields, role-based access, Data Service activities, OpenAPI.
- Query Entity Records filter builder (new 2026-02).
- Solutions onboarding, folder-level entities (new 2026-04; GA 2026-09).
- Data Fabric connector GA (new 2026-05).
- Data Fabric GA; Native vs Federated entity types; federated reads from external systems with limits (new 2026-09).
- Entities as agent context (new 2026-09); Maestro Flow entity nodes (new 2026-09).
- Query Multiple Entity Records GA, schema export/import across scopes, schema refresh in Studio Web (new 2026-09).
- Inline entity modelling in VS Code [P] (new 2026-09).

---

## 11. Document Understanding and IXP

Sources: https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-july-2026 ; .../cloud-platform-march-2026 ; .../cloud-platform-october-2026 ; https://docs.uipath.com/ixp/automation-cloud/latest/release-notes/ucd-july-2026 ; https://docs.uipath.com/ixp/automation-cloud/latest/release-notes/ucd-september-2026 ; .../on-premises-platform-2-2510-0

- Document Understanding: taxonomy, digitisation (OCR), classification, extraction (generative and specialised ML), Validation Station, Document Type Manager, retraining, pre-built models.
- Compare model versions; retraining from validated documents; custom roles (new 2025-10).
- DU API v2 [P] and runtime permission checks GA (new 2026-03).
- Trainable splitter [P] (new 2026-03); splitter F1 metrics (new 2026-07).
- Helix model family; Helix Extractor 2.0 (P 2026-05, GA new 2026-07).
- Per-operation consumption (new 2026-07).
- Artifacts API for decoupled validation with App Tasks [P] (new 2026-07).
- Document OCR handwriting improvements and real confidence scores (new 2026-09/10).
- IXP (Intelligent Xtraction and Processing): unified extraction for structured, unstructured and complex documents and communications.
- Unstructured and Complex Documents with Gemini/GPT models; Gemini 2.5 Pro [P] (new 2026-03); Gemini 3.1 Pro, GPT 5.1/5.4 [P] (new 2026-04).
- Measure page updates [P] (new 2026-03).
- IXP models deployable to folders and as solution resources [P] (new 2026-07).
- AI Trust Layer audit of IXP LLM calls (new 2026-07).
- BYO subscription for IXP models [P] (new 2026-09).
- Regions: UK (2026-01), Switzerland (2026-03), Singapore (2026-07).

---

## 12. Communications Mining

Sources: https://docs.uipath.com/ixp/automation-cloud/latest/release-notes/2026 ; https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-june-2026 ; .../cloud-platform-october-2026

- Now delivered within IXP: ingest email/chat/tickets, taxonomies of labels and general fields, model training (labelling), validation, streams for downstream automation, dashboards and analytics.
- UK region GA (new 2026-01).
- Email transform tags (new 2026-06).
- Helix Extractor 1.0 (IXP-Comms) retired, replaced by 2.0 (new 2026-10).
- Detailed 2026 Communications Mining feature notes were thin in the fetched pages.

---

## 13. Test Suite / Test Manager / Test Cloud

Sources: https://docs.uipath.com/test-manager/automation-cloud/latest/release-notes/september-2026 ; https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-july-2026 ; .../cloud-platform-june-2026 ; .../cloud-platform-april-2026 ; .../cloud-platform-march-2026 ; .../on-premises-platform-2-2510-0

- Requirements, test cases, test sets, executions, defects, ALM integrations (Jira, Azure DevOps, SAP Solution Manager / Cloud ALM), Heatmap and Change Impact Analysis for SAP, data-driven tests, mobile testing, Test Data Queues.
- Autopilot for requirement evaluation, test generation, reporting (new 2025); Autopilot Chat [P 2026-03], GA with MCP server (new 2026-06).
- Parameterised test cases, collaborative runs, live streaming/remote control, Excel import (new 2025-10).
- Accessibility testing (new 2026-03); last-15-minutes execution recording (new 2026-03).
- Live test logs, PDF log export, PII masking for Autopilot (new 2026-04).
- Project configuration export/import, performance testing improvements (new 2026-06).
- Test with Coding Agents (`uip tm`) [P] (new 2026-07).
- Autonomous Test Execution and Autonomous Exploration [P] (new 2026-07).
- Orchestrator test module retired 2026-07-31.
- Playwright test execution (controlled availability) (new 2026-09).
- Requirements page redesign, full log messages with search/filter, MCP tools for test steps (new 2026-09).
- Healing Agent for app tests; ScreenPlay add-on (new 2026-04).

---

## 14. Insights

Sources: https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-september-2026 ; .../cloud-platform-october-2026 ; .../on-premises-platform-2-2510-0

- Looker-based dashboards (jobs, queues, robots, ROI/business value), custom dashboards, alerts, data export, real-time monitoring.
- Looker 25.12 and Process Mining AI Units consumption dashboard (new 2025-10 on-prem).
- Query job metrics, failure trends, performance from a coding agent [P] (new 2026-09).
- EU delayed region (new 2026-10).

---

## 15. Automation Hub

Sources: https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-april-2026 ; .../cloud-platform-july-2026 ; .../cloud-platform-september-2026 ; .../cloud-platform-october-2026

- Idea intake (employee, CoE, Task Capture, Process Mining), assessment, pipeline, cost-benefit, Automation Store, application inventory, roles, OpenAPI.
- Process Repository (controlled GA 2026-03; GA 2026-05).
- "Submit New" (Idea, Change request, Business process), agentic AI idea flow, CSV import with AI help, BPMN upload/view (new 2026-04).
- Automation Program toggle, workspace filters (new 2026-05).
- Sub-process hierarchies to four levels; archive/restore categories; shared option sets (new 2026-07).
- Markdown process documents; Cartographer design docs create ideas; automations linked to BPM steps with roll-up benefits (new 2026-09).
- Optional Applications section; create apps via idea-from-schema API (new 2026-10).

---

## 16. Process Mining and Task Mining

Sources: https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-october-2026 ; .../cloud-platform-september-2026 ; .../cloud-platform-march-2026 ; https://docs.uipath.com/task-mining/automation-cloud/latest/release-notes/2026

### Process Mining
- Process apps from templates (P2P, O2C, SAP, etc.), data ingestion/transforms (dbt), dashboards, conformance checking, root cause analysis, KPIs, multi-process apps (multi-process new 2025-10).
- Standardised authorisation; BPMN import detects rejoining paths (new 2026-03).
- Build and query process apps from a coding agent [P] (new 2026-09).
- Process Insights GA; CSV exports with raw ms durations (new 2026-10).

### Task Mining / discovery
- Recorder client on user desktops, AI-based task discovery, task variants, automation candidates; Task Capture for documenting processes.
- Recorder client 2025.12 update (2026-01); Switzerland residency (new 2026-02).
- Retired in Public Sector from 2026-09-01 in favour of Cartographer (Delegate) process discovery (new 2026-08).

---

## 17. Automation Ops (governance, pipelines)

Sources: https://docs.uipath.com/automation-ops/automation-cloud/latest/release-notes/july-2026 ; https://docs.uipath.com/automation-ops/automation-cloud/latest/release-notes/may-2026 ; https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-june-2026 ; https://docs.uipath.com/automation-ops/automation-cloud/latest/user-guide/settings-for-ai-trust-layer-policies

- Governance policies per product (Studio, StudioX, Studio Web, Robot, Assistant, Agents, AI Trust Layer) deployed to tenants/groups/users; feed management; solution management.
- Pipelines (CI/CD): build, test, analyse, publish, deploy with templates; source control repos.
- AI Trust Layer governance policy (new 2025-10).
- Agent execution governance via AI Trust Layer policies (new 2026-02).
- Human-in-the-loop enforcement policy; centralised guardrails [P] (new 2026-05).
- MCP Dynamic Client Registration, LLM region routing, configurable PII masking scope (new 2026-06).
- Per-model enablement in AI Trust Layer policy; agent iteration cap policy (new 2026-06).
- "Use Bring Your Own Model only" toggle (new 2026-07).
- Context grounding and LLM-as-judge toggles in AI Trust Layer policy (new 2026-09).
- Studio extension governance (allowed extensions, trusted publishers) (new 2026-10).
- Prompt input/output audit saving off by default for new policies (new 2026-10).

---

## 18. AI Trust Layer

Sources: https://docs.uipath.com/automation-cloud/automation-cloud/latest/admin-guide/about-ai-trust-layer ; https://docs.uipath.com/test-cloud/automation-cloud/latest/admin-guide/configuring-guardrails ; https://docs.uipath.com/release-notes/other/latest/release-notes/cloud-platform-september-2026 ; .../cloud-platform-october-2026 ; https://www.uipath.com/blog/product-and-updates/agentic-enterprise-governance-and-security-2025-10-release

- LLM gateway for all UiPath AI features: audit log of prompts/responses, usage summary, PII masking (placeholders restored in response), data not used for training.
- Bring your own LLM / subscription (2025-10); for Context Grounding (new 2026-04); for Autopilot (new 2026-03).
- Agent design policies, unified audit, ISO/IEC 42001 certification (new 2025-10).
- Centralised org-wide guardrails: harmful content, IP protection, PII, prompt injection [P] (new 2026-05).
- Nordic ID masking (new 2026-06); LLM region routing (new 2026-06).
- Model Hub: central view of providers, models, lifecycle, tenant routing, swap UiPath models for own [P 2026-07], GA (new 2026-09); DU models in Model Hub and Model impact tab [P] (new 2026-09).
- LLM-as-judge guardrail toggle (new 2026-09).
- BYO guardrail vendors (Azure AI Language, Azure Content Safety, Noma) [P] (new 2026-10).
- Model retirements/replacements managed centrally (e.g., moves to gpt-5.1, Claude Sonnet 4.6) (2026-10).
- Trace data TTL settings (new 2026-03).
- "Compliance packs" as a named feature: not found in official docs; closest are guardrail sets, PII masking regional packs (e.g., Nordic IDs), and certifications.

---

## 19. Automation Suite (on-prem: Linux, EKS/AKS, OpenShift)

Sources: https://docs.uipath.com/release-notes/other/latest/release-notes/on-premises-platform-2-2510-0 ; https://docs.uipath.com/automation-suite/automation-suite/2.2510/release-notes/automation-suite-2-2510-0

- Kubernetes-based self-hosted platform (Linux single/multi-node, EKS/AKS, OpenShift), offline install, HA, backup/restore, monitoring stack.
- Version scheme [Major].[YYMM].[Patch] (new 2025-11, 2.2510).
- Adds AI Trust Layer, Autopilot for Everyone, coded agents, Context Grounding, Integration Service, Solutions, Studio Web on-prem (new 2025-11).
- Platform Units consolidated consumption metric (new 2025-11).
- Redesigned admin: unified user/group profiles, Tenant Admin role, custom roles, group licence quotas (new 2025-11).
- IPv6/dual-stack (new 2025-11).
- Linux: single-node production, L7 load balancer, external object storage, local disk backup (new 2025-11); RHEL 9.7 (2.2510.x).
- EKS/AKS and OpenShift: active/passive DR, Secretstore; OpenShift multi-instance via ArgoCD (new 2025-11).
- Private Test Cloud on the same infrastructure (new 2025-11).
- Patches 2.2510.2 (2026-04), .3 (2026-07), .4 (later 2026); cgroup v2 required for upgrade.
- 2.2610 release notes not located (only a Process Mining 2.2610 page).

---

## 20. Autopilot (for everyone and product Autopilots)

Sources: https://docs.uipath.com/autopilot/other/latest/release-notes/autopilot-for-everyone-in-automation-cloud-release-notes ; https://docs.uipath.com/autopilot/other/latest/release-notes/august-2026 ; https://docs.uipath.com/autopilot/other/latest/release-notes/september-2026

- Autopilot for Everyone: chat assistant in Assistant/web; runs automations as tools, answers from documents and context grounding, file analysis, custom prompts, admin-curated tool sets, Action Center integration.
- Main model upgraded to Claude Sonnet 4.5 and GPT-4.1 mini fast model; transient-failure retries (new 2026-04, v2026.3.1).
- BYO LLM for Autopilot (new 2026-03).
- Autopilot coding agent in Studio desktop (GA new 2026-08), VS Code extension [P] (new 2026-08), Studio Web [P] (new 2026-09).
- Autopilot Chat in Orchestrator for resource management and failure investigation (new 2026-10).
- Autopilot in Test Manager (GA 2026-06), Agent Builder (P 2026-03), Maestro (P 2026-09).
- Central model deprecations with automatic fallback to replacements (new 2026-08).
