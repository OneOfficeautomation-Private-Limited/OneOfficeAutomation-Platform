# UiPath Automation Cloud walk-through (Community edition, 3 Dec 2026)

A read-only walk through every UiPath cloud product the Community plan opens, done in the browser pane on
3 Dec 2026. Nothing was created, saved or changed (two side effects are noted at the end). All text is our own
summary; no UiPath text is copied.

This document covers four things: design principles, how pages are built and used, the product map with its
features, and commands and connectors. It ends by checking the earlier findings ([README.md](README.md),
[feature-gaps.md](feature-gaps.md), [missing-commands.md](missing-commands.md)) against what the cloud shows, and
lists the new findings. The upgrade plan comes later, when it is asked for.

---

## 1. Design principles

What UiPath's cloud UI consistently does, stated as rules we could adopt or reject.

| # | Principle | How UiPath does it |
|---|---|---|
| D1 | **One shell for every product** | The same 48px header (a web component) sits on every product: logo, product launcher, notifications, help, profile. Each product owns only the area below it. |
| D2 | **Address = place** | URL is `/{org}/{tenant}/{product}_/{page}`. Org-level products have no tenant part. Every list keeps its paging, sort and filters in the URL (`index`, `size`, `state`), so a link reopens the same view. |
| D3 | **Scope first, then page** | Orchestrator, Integration Service, Action Center and Data Fabric put a **folder picker** at the top of the left nav. Pages under it work on that folder. Tenant-wide pages sit in a separate lower nav section. |
| D4 | **Every page states its purpose in one line** | Product cards, Create menu items, templates, overview pages and tour steps all carry one short sentence. |
| D5 | **One list pattern everywhere** | The same toolbar, filter chips, columns, row menu, pager and empty state on more than 40 list pages (section 2.3). |
| D6 | **Tag everything** | Almost every resource list has **Labels** (free tags) and **Properties** (key/value) columns and filters. |
| D7 | **Group related things** | A *Solution* holds several projects (agent, RPA workflow, flow, app) and their resources. It is built, versioned, deployed and listed as one unit. |
| D8 | **Show state, not just data** | KPI tiles (pending, completed, unassigned, average time) link straight to the filtered list. Health counters (errors, warnings) sit in the designer top bar. |
| D9 | **Teach in place** | Guided tours (7 steps in Orchestrator), "Learn more" links, video and academy links, and a template for every new kind of item. |
| D10 | **Let users try new UI safely** | Orchestrator's **Layout** menu switches between the new and classic layout and offers the tour and feedback. Preview features carry a badge (flask icon or PREVIEW / NEW). |
| D11 | **AI as an entry point, not a page** | "Describe your project in natural language" (Studio Web templates), "Generate with Autopilot" (Apps), Autopilot side panel in the designer, AI templates in Maestro. |
| D12 | **Paid features are visible but locked** | Check access, directory SSO and company logo are shown with an upgrade tag, not hidden. |

### Design tokens (Apollo design system)

- **Themes**: light, dark, light high-contrast, dark high-contrast. A newer token set uses a zinc and cyan palette.
- **Fonts**: Noto Sans for the UI, Poppins for brand titles.
- **Type scale**: 10, 12, 14 (body), 16, 20, 24, 32, 36 and 60 px. Weights are 300, 400 and 600.
- **Spacing**: 4, 8, 12, 16, 20, 24, 32 and 40 px.
- **Radius**: 3px on buttons, 4px on inputs, 8px on cards.
- **Elevation**: Material shadow steps. A selected table row gets a 4px primary bar on its left edge.
- **Colours** (light theme):
  - primary #0067df
  - body text #526069; strong text #182027
  - borders #a4b1b8
  - muted background #f4f5f7; selected/info background #e9f1fa
  - status colours each have an icon, text and background tone: error #cc3d45, warning #ffb40e, success #038108, info #1976d2.
- **Components**:
  - Buttons are 40px tall, outlined by default, with a 3px radius and 600 weight.
  - Icon buttons are 32px.
  - Tabs are 40px.
  - Tables have a 56px header on a grey background and 63px rows.
  - The pager defaults to 24 or 25 rows.

---

## 2. How the pages are built and used

### 2.1 Shell and navigation

- **Header** (every product):
  - The **product launcher** is a grid: Home, Admin, Orchestrator, Studio, Maestro, Agents, Action Center, Apps, Automation Ops, Assistant, Data Fabric, Integration Service, Marketplace. Favourites can be starred.
  - **Notifications**: unread-only switch; filter by service and severity; mark all read; clear all; settings; a full page opens in a new tab.
  - **Help**: documentation, forum, academy, videos, release notes, support, downloads. A Support ID is shown for tickets.
  - **Profile**: Preferences, Sign out.
- **Left nav (Orchestrator, new layout)**:
  - Folder picker on top.
  - Folder sections: Overview; Monitoring; Executions (Jobs, Logs); Deployments; Processes; Resources (All plus 11 kinds); Packages.
  - Then a **Tenant** block: Access, Infrastructure (Machines, Robots, Credentials, License), Feeds, Settings (7 pages).
  - Sections fold. A breadcrumb (Tenant > Infrastructure > Machines) repeats the place on the page.
- **Left icon rail (Studio Web designer)**: one panel open at a time, the same idea as a code editor's activity bar (section 2.6).
- **Section tabs inside a product**:
  - Automation Ops: Governance, Feeds, Source Control, Pipelines, Manage Access.
  - Apps: Manage access, Build, Run.
  - Studio Web: Cloud workspace, Local workspace, Templates.

### 2.2 Page types seen

| Page type | Where | Shape |
|---|---|---|
| Card hub | Home, Admin home | Grid of cards: title, one line, open button. Admin home has 11 cards. |
| Folder overview | Orchestrator Overview | Actions (Add split button, Start job, Deploy); quick-access tiles; counts by process kind; latest jobs table; job-state counters; job history and transactions charts. |
| KPI dashboard | Action Center Overview, License | 4 KPI tiles that link to the filtered list; 2 charts; filters for catalog and time. |
| List | 40+ pages | See 2.3. |
| Split tree + list | Orchestrator Folders, Action Center catalogs, Integration Service | Folder tree on the left; tabs on the right (Manage access / Machines / Credential stores). |
| Master-detail inbox | Action Center Inbox | List on the left (Pending / Unassigned / Completed), the open task on the right, with the empty state "select a task". |
| Tabbed settings form | Orchestrator Settings, Admin Security / Settings | Tabs; label-value rows; one Save per tab. |
| Catalogue of tiles | Integration Service (179 connectors), Templates, Marketplace | Searchable tiles with category chips, badges and usage counts. |
| Designer | Studio Web | See 2.6. |
| Empty / first-use | Pipelines, Maestro, Apps | Hero sentence, "Get started", a tutorial link and templates. |

### 2.3 The standard list page (used on more than 40 pages)

Read from left to right and top to bottom:

1. A breadcrumb, then the page title.
2. The toolbar:
   - **search**;
   - **column chooser** (shows the count, for example "Columns (7)", and has Reset);
   - **filter chips**, one per filterable column ("Type: All", "Labels: All");
   - a line summarising the filters in force ("Filters applied: Creation time: Last 24 hours");
   - **Group by**;
   - **Jump to** (the same page in another folder);
   - **Export**;
   - the **primary Add button**, a split button whose arrow holds the other ways to add.
3. The table:
   - **refresh** sits in the header row;
   - columns can be **resized** by dragging or with the arrow keys;
   - each column sorts and has its own menu;
   - rows have **checkbox selection** ("Select all") and a **row Actions menu** at the end.
4. The pager: "1 - 25 / N, Page 1 / 1, Items 25".
5. The empty state: an eye-off icon with "No data to display yet." When filters hide everything, the text changes to "No results with current filters".

### 2.4 Columns UiPath shows on its main lists

| List | Columns |
|---|---|
| Jobs | Process, Job type, State, Started, Ended, Duration, Runtime type, Source, Priority, **Healing Agent**, **Requires interaction**, Hostname |
| Logs | Time, Level, Process, Hostname, Host identity, Message (filters: level, machine, process, host identity) |
| Processes | Name, Type, Version, Job priority, Entry point, Description. Kind tabs: Maestro, Agents, RPA workflows, API workflows, Functions, +3 |
| Triggers | Name, Type, Description, Labels, Properties. Tabs: Time, Queue, Event, API |
| Queues | Name, Description, In progress, Remaining, Average time, Successful, App exceptions, Business exceptions, Process, Labels, Properties. Filters include retention action |
| Assets | Name, Description, Type, Value, Labels, Properties |
| Connections | Name, Connector, Account, Status, **Check for events every**, Created on, Default |
| Machines | Name, Description, Type, Installed version, **Version status (auto-update policy)**, Labels, Properties, **EDR protection** |
| Robots | Name, Account type, Robot type, License type, Domain\Username |
| Deployments (solutions) | Name, Activation status, Version, Author, Last operation, **Business owner**, **Business area**, Labels, Properties, Location |
| Folder access | Name, Username, Type, Robot type, Roles |
| Credential stores | Name, Host, Type, Access, Robots default store, Assets default store, Restricted to folders |
| Audit (Admin) | Category, User, Action, Operation, Time (old and new values in the detail) |
| Governance policies | Policy name, Product, Priority, Deployed to tenants / groups / users |

### 2.5 Guidance, previews and switching layout

- A first visit opens a **7-step guided tour** with step counter, Next, close.
- **Layout** menu on every Orchestrator page: New layout / Classic layout / Take the tour / Give feedback.
- Preview items are marked in the nav (flask icon) and on tiles (PREVIEW, NEW).
- Long-running setup is shown as a page ("setting things up, this page refreshes when ready").

### 2.6 Studio Web designer (how a compact designer is laid out)

- **Top bar**:
  - breadcrumb (Solution > Project > File), then the **Build | Manage** switch;
  - Undo and Redo;
  - **Debug environment** (Cloud);
  - a Debug split button: Debug F5, Debug step by step Shift+F5, Debug configuration;
  - a Deploy split button;
  - Submit as template, Share;
  - **error and warning counters**, and an Autopilot toggle.
- **Left rail**, one panel open at a time:
  - Project explorer: the solution tree, collapse all, add to solution, search, and a "Defined resources" tree (Apps, Assets, Connections, Indexes, IXP models, Processes);
  - Data manager;
  - Issues ("Health analyzer": problems listed per file, with a filter);
  - Version control;
  - Deployment configuration.
- **Right rail**: Properties, Logs, Watches.
- **Canvas**:
  - A **trigger card** sits at the top of every workflow.
  - Steps are cards. **Required fields are edited inline on the card**: a connection picker, a folder picker, a name. Other fields hide behind "Show additional properties". An error badge on the card lists what is missing.
  - A "+" sits between cards.
  - Pan, zoom in and out, 100%, preset zoom levels.
  - **View: Classic / Modern**.
- **Loading**: a project opens **read-only while it loads** (the "+" buttons say "cannot add activities in read-only mode").
- **Manage**: package and deployment details, with an empty state that offers Deploy.
- **Agent project**: Definition, **Evaluation sets**, **Evaluators**, and an Autopilot chat that can read, edit, run and deploy coded agents.
- **New-item menu**, grouped:
  - Maestro Orchestrate: Case, Flow, BPMN;
  - Maestro Automate: Flow;
  - RPA: RPA Workflow;
  - Building blocks: Agent, API Workflow, App.
  
  Each item has one line saying what it is for.

---

## 3. Product map and features (cloud)

| Product | What it is for | Features seen |
|---|---|---|
| Home | Start page | Product cards; template tiles; licence widget; draft projects with Run buttons; job history; my pending actions; what's new; favourites; search. |
| Admin (org) | Org setup | Tenants; accounts (users, robot accounts, local groups; built-in groups); role assignments (CSV); licences (users / robots and services / consumables; group allocation rules); security (login methods, SSO, IP restriction, session policy, customer-managed key, access restriction); AI Trust Layer (model hub, context grounding, bring-your-own LLM, guardrails); audit log with old/new values; OAuth apps, personal access tokens, app registrations; SMTP; data export to external stores; org name, URL, language, logo. |
| Orchestrator | Run and manage | Folders and personal workspaces; processes of 8+ kinds; jobs with healing-agent and interaction flags; logs; triggers (time, queue, event, API); queues; assets; connections; **business rules (versioned)**; storage buckets; **Agent Gateway: MCP servers and A2A agents**; **memory spaces for agents**; apps; business-value monitoring; solution deployments and packages; machines with auto-update policy and EDR status; robots; credential stores and proxies; licence usage; settings (trigger failure auto-disable, queue abandon timeout, job terminate timeout, non-working-day calendars, scalability, cloud robot images). |
| Studio Web | Build in the browser | Solutions with several projects; templates; build from a description (Autopilot); designer (section 2.6); local workspace; install desktop Studio. |
| Maestro | Orchestrate agents, robots and people | BPMN 2.0 process modelling, case management (stages, tasks, SLAs), flows; solution templates (invoice processing, email triage, medical billing, document compare). |
| Agents | Agent registry and observability | Deployed agents, aggregated metrics, shared resources. |
| Action Center | Human tasks | KPI overview; inbox with Pending / Unassigned / Completed; task catalogs per folder with labels. |
| Apps | Low-code apps | Build / Run / Manage access; generate an app from a description or an entity; attach a file as input. |
| Automation Ops | Governance and DevOps | Policies per product (10 products), priority, deployed to tenant / group / user; runtime governance switch; feeds; source control (cloud and external repos); CI/CD pipelines; access. |
| Integration Service | Connectors | 179 connectors in 17+ categories; connections; event triggers; build your own connector; mock connector for tests. |
| Data Fabric | Data store | Entities, choice sets, cross-folder views, import/export, access. |
| Assistant (web) | Run automations as a user | Automation list, favourites, preferences, desktop install. |
| Marketplace | Reuse | Products, accelerators, agent catalogue, partner solutions, services, collections; listings by kind with downloads and price. |

---

## 4. Commands and connectors

- The command (activity) inventory is unchanged from the earlier check: 1,800 UiPath activities compared with 1,538 OOA commands. The results are 817 match, 290 partial, 441 missing and 252 not applicable. Details are in [missing-commands.md](missing-commands.md).
- The cloud adds one new view: the **Integration Service catalogue**, with 179 connectors. Connectors that matter for the open batches:
  - **B4**: Microsoft 365 family, Google Workspace family.
  - **B5**: Amazon Web Services, Microsoft Azure, Google Cloud Platform.
  - **B6**: Jira, Slack, Box, Salesforce, DocuSign, ServiceNow, Workday, SAP (BAPI, OData, C4C, Concur), Okta, Active Directory.
  - **B7**: Anthropic Claude, OpenAI, OpenAI-compatible LLM, DeepSeek, Perplexity, Nvidia NIM, watsonx.ai, Vertex, Azure AI Foundry, Pinecone, Jina, Snowflake Cortex, Agent 2 Agent, MCP, CrewAI, Databricks Agent.
  - **B8**: VMware ESXi vSphere, Citrix Hypervisor, Hyper-V, System Center.
- The catalogue confirms that UiPath sells hypervisor control as connectors, so B8 stays a real gap if the user wants it.
- Generic connectors: HTTP, HTTP Webhook, Database Hub and Mock. OOA has HTTP and database commands. A **mock connector** for tests has no OOA twin.
- **Kinds of runnable item** in UiPath:
  - Case, Flow and BPMN process (Maestro);
  - RPA workflow;
  - API workflow;
  - Agent (autonomous, conversational or coded);
  - Function;
  - MCP server;
  - App;
  - Test.
  
  OOA has one kind, the agent, plus forms and DocFlow.

---

## 5. Checking the earlier findings

### Confirmed by the cloud walk

| Earlier finding | Seen in the cloud |
|---|---|
| Solutions deploy related items as one unit (Phase 4) | Central to the product: Studio Web projects live in solutions; Orchestrator has Deployments and solution Packages / Feeds. Higher priority than Phase 4 suggested. |
| AI agent evaluations (Phase 3) | Agent projects have Evaluation sets and Evaluators. |
| Code analysis inside Studio (Phase 2) | "Health analyzer" issues panel and error/warning counters in the designer top bar. |
| Connector-event triggers in One CommandCenter (platform change) | Integration Service Triggers tab; Connections list shows "check for events every". |
| Watch tab (Phase 2) | Studio Web right rail has Watches. |
| Debug step by step, debug configuration | Debug split menu (F5, Shift+F5, configuration). |
| Governance policies (G-items) | Automation Ops policies per product, deployed to tenant, group or user, with priority. |
| CI/CD pipelines | Automation Ops Pipelines. |
| BPMN import/export (Phase 4) | Maestro models BPMN 2.0 natively; BPMN is a project kind. |
| Templates from a description | Studio Web and Apps both start from a natural-language prompt. |

### Corrections

- The README calls UiPath's compactness a desktop-Studio trait. The cloud designer is compact as well, but for different reasons:
  - only one side panel is open at a time;
  - required fields are edited inline on the step card;
  - Build and Manage are split into two sections.
  
  These suit OOA's browser Studio better than the desktop ribbon does.
- Feature-gaps treats "MCP" as covered because OOA runs an MCP server for outside assistants. UiPath goes further in two ways:
  - **Agent Gateway** registers outside MCP servers and A2A agents, so agents can use them as tools;
  - any UiPath item can be **exposed as an MCP tool**.
  
  This should be marked partial, not have.

### New findings (not in the earlier lists)

| # | Finding | OOA today (from docs) |
|---|---|---|
| N1 | Labels and key/value Properties columns and filters on every resource list | Partial: labels exist on agents and work queues; not on every list, no key/value properties |
| N2 | Business rules as a versioned resource | Partial: decision-table action exists, not a versioned resource |
| N3 | Agent memory spaces | Missing |
| N4 | A2A agents and outside MCP servers registered as agent tools (Agent Gateway) | Missing (OOA is an MCP server, not a client registry) |
| N5 | Auto-disable a trigger after N failed job starts, with a grace period in days | Partial: switch-off after N failures exists; no grace period |
| N6 | Machine list shows endpoint protection (EDR) status and auto-update policy status | Missing |
| N7 | Jobs list flags "needs a person" and "fixed by healing agent" | Partial (healing exists in Studio; not a jobs column) |
| N8 | New / Classic layout switch and guided tour on each product | Missing |
| N9 | Designer opens read-only while the project loads | Missing |
| N10 | Required fields edited inline on the step card, the rest behind "show more" | Missing (side panel only) |
| N11 | KPI tiles that open the filtered list (Action Center) | Partial (dashboards exist; check click-through) |
| N12 | Business owner and business area on deployed solutions | Missing |
| N13 | "Jump to" the same page in another folder | Missing |
| N14 | Mock connector for testing connector-based agents | Partial: workflow test run with typed step results |
| N15 | Several runnable kinds (API workflow, function, case) under one Processes list with kind tabs | Not applicable as kinds; the tab pattern is reusable |
| N16 | Data export of platform data to external stores (Admin) | To check |

---

Verdicts here were re-checked in code in [uipath-merged-vs-ooa.md](uipath-merged-vs-ooa.md); that file wins where they differ.

## 6. Notes on the walk

- **Visited**:
  - Admin: all cards except Access policies, which was not reached.
  - Orchestrator: all 34 nav pages.
  - Studio Web: projects, templates, and the designer of an existing RPA workflow and agent, read-only.
  - The other products: Maestro, Agents, Action Center, Apps, Automation Ops, Integration Service, Data Fabric, Assistant, Marketplace.
- **Not seen**:
  - Pages behind a paid plan, and pages that need data to exist, such as a job's detail or a queue item.
  - Studio Web's add-activity picker, because the project stayed read-only while loading.
- **Side effects on UiPath's side**:
  - Opening Automation Ops "Manage Feeds" started UiPath's one-time setup of that service.
  - Pressing Escape on a menu also closed Orchestrator's guided tour.
  
  Nothing else was changed.
- Raw page notes are in the session scratchpad (`uip/cloud-notes.md`). Every point in them is folded into this document.
