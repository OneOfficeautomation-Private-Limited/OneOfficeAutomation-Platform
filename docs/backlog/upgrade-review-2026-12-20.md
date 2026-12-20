# Upgrade review: Build > Apps, AI building blocks, Ideas (20 Dec 2026)

Reviewed on Dev (owner.dev, master b9310aaf) as admin, using each screen the way a person would. Made-up test data
only. Nothing is built until the owner approves the list. Kinds: **D** defect, **G** gap (something a person needs
that is missing), **U** upgrade (works, could be better). Each item has a recommendation.

## 1. Apps

What it is today: a list of apps; a modal builder with pages of components (Heading, Text, Field, Button, Records,
Result); buttons run an agent, add a data store record, add a work item or open a page; apps for everyone or chosen
built-in roles; embed links for other sites.

### Defects

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| A1 | D | After a button adds a record, the Records list on the same page does not refresh; the new row shows only after the app is opened again. | Refresh every Records component that shows the same entity after a button adds, changes or removes a record. |
| A2 | D | An open app has no address of its own: the URL stays #/apps, so a reload goes back to the list and an app cannot be bookmarked or sent as a link. | Give each app (and page) its own address, #/apps/<id>/<page>, kept on reload. |
| A3 | D | The Embed links text names other vendors (two CRM and service desk products and a chat product), and so does the example address. | Say "another site (a CRM, a service desk, an intranet)" and use a made-up example address. |
| A4 | D | The list overflows sideways at normal widths (description column ~340 px), so the Actions column is off screen. | Cap the description column and cut it with ...; keep Actions always visible (sticky right). |
| A5 | D | The form is not cleared after a successful button, so a second click adds the same thing again (stopped here only because the entity has a unique field). | Clear the fields after success (setting per button: clear / keep), and disable the button while it runs. |

### Gaps

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| A6 | G | No draft, preview or versions: the builder only has Publish, so every change is live at once and cannot be undone. | Save draft + Preview + Publish; keep versions with who/when, compare and restore (same model as agents). |
| A7 | G | The builder is a long form with no live preview; it is hard to see the page being made. | Two panes: component list/properties on the left, live preview on the right; drag to reorder. Show options on the canvas first. |
| A8 | G | Only six field types (text, long text, number, date, yes/no, choice). | Add email, phone, currency (with the currency as a setting), choice from a data store entity or list, multi-choice, file upload, user picker, hidden, read-only/calculated. Registry so modules can add more. |
| A9 | G | Fields have no checks beyond Required: no min/max, pattern, length, default value, or "show only when". | Per field: default, min/max, pattern with message, length, and a simple condition to show/hide or make required. |
| A10 | G | Buttons do four things only. | Add: start a workflow, send a document to a Document Automation process (upload), change/delete a record, call a saved connection, answer a Task inbox task, open a link. Registry so modules add their own. |
| A11 | G | Records lists cannot be filtered by the app, sorted both ways, paged, exported, or acted on (no edit/delete/run-an-agent-on-this-row). | Records: filter (fixed or from a field), sort direction, page size, export CSV, and row buttons using the same actions as A10. |
| A12 | G | Who may use an app: only the three built-in roles. Custom roles, teams and named people cannot be chosen. | Same access picker as folders: roles (built-in and custom), teams, people; separate "may use" and "may edit". |
| A13 | G | Apps have no folders, search or status; fine for one app, not for 50. | Folders like Agents, a search box, and columns Status (draft/live), Version, Used (last 30 days). |
| A14 | G | Row menu lacks Duplicate, Export/Import (move an app between Dev and Production), Versions, Usage. | Add them; export as one file that includes the app and names the agents/entities it needs. |
| A15 | G | Embed links never expire and always act with the publisher's full rights. | Expiry date, a narrower "act as" (a chosen role or a service account), allowed fields, and a usage count; list who made each link. |
| A16 | G | People who only use apps (not builders) must find them under Build. | A "My apps" entry under Run (and on the home/start page) showing only apps shared with the person. |
| A17 | G | A new app starts from a fixed sample (heading "Request", field "customer"). | Start choices: Blank, From an agent's inputs, From a data store entity (form + list), From a Document Automation process (upload + results), From a template. |

### Upgrades

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| A18 | U | Field labels say "(required)" in words; the button is greyed with no reason. | Use the standard required mark and a hint under a disabled button ("Fill in Customer name"). |
| A19 | U | Numbers show raw (275000, 125000.5); dates unformatted. | Format by the person's language/region setting, with the number of decimals and currency as field settings. |
| A20 | U | The success panel lists raw field names (customer, exposure, source); the duplicate message shows an internal record id. | Show only the "Message when done" (fields shown with their labels if wanted); errors without internal ids, and mark the field at fault. |
| A21 | U | The app page is a fixed narrow card (~630 px) with half the screen empty. | Width setting per page (narrow / wide / full) and a two-column layout option. |
| A22 | U | Builder inputs that name things are free text: entity, columns, sort by, "needs fields". | Pickers that list the entities, their fields and the page's fields; warn about names that do not exist. |
| A23 | U | The page header differs from Agents (Help/Docs/Video style; Docs links carry v=1.0.0-dev here and v=latest on Agents). | One page-header component everywhere; one version rule for docs links. |
| A24 | U | Component, field-type and action lists are fixed in code (Apps.java KINDS / INPUT_TYPES / ACTIONS). | Make them registries that modules add to (extra-modular rule), each with its own switch. |
| A25 | U | No app-level settings: theme colour/logo, language, "after submit go to page", confirmation before a button runs. | Add these as app settings; confirmation text per button. |

Test data left on Dev: record UT-CUST-901 in entity ru_credit_watch (made-up).

## 2. AI building blocks

What it is today: two tabs. **Prompt Skills**: list (search, Every/Mine/Shared/Templates filter, paging); an editor
with Prompt / Try / Versions; three templates. **Knowledge bases**: list; edit name, folder, description; Ask
(passages, optionally a model answer). Model connections and model names sit under Manage > Connections; AI agents and
AI usage under Monitor > AI governance.

### Defects

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| B1 | D | Try cannot run on Dev ("None available to you") and the page does not say how to fix it. | When no model connection is usable, say so and link to Manage > Model connections (for people who may add one). |
| B2 | D | The two tabs use different list styles: Prompt Skills has search, a filter and paging; Knowledge bases has none. Apps has a third style. | One list pattern for all three: search, filter, paging, same column order (name, description, owner/shared, version, last modified, actions). |
| B3 | D | The skill page's Help is a round "? Help" button with no Docs/Video; the list page uses "Help · Docs · Video". | Same page header on the editor as on the list. |
| B4 | D | Knowledge-base Ask shows relative scores: an unrelated passage scored 1.00 for a question about returns. | Show the real similarity, mark weak matches, and a "no good match" cut-off (setting per base). |
| B5 | D | Names mix styles: "Prompt Skills" vs "Knowledge bases"; menu "Model Connections", "Runner Machines", "Audit Trail" vs "Task inbox". | One naming rule (sentence case) across menu, tabs and headings. |

### Gaps

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| B6 | G | Try only runs the saved version, so each experiment means a new version (v2, v3...). | Try the text being edited (unsaved draft); save a version only when wanted. |
| B7 | G | No test cases: a skill cannot keep sample inputs with expected answers and be checked after a change or a model switch. | Test set per skill (inputs + expected value or rule), "Run tests" before Save, results kept with the version. |
| B8 | G | A JSON answer has no shape: outputs are not declared, so agents guess the field names. | Output fields (name, type, required) or a JSON schema; the answer is checked against it and the agent's Run Prompt Skill step lists the outputs. |
| B9 | G | Inputs are typed as "name - description" lines. | An inputs table: name, type, required, example, description (as agent inputs are edited). |
| B10 | G | Model connection and knowledge index are free text. | Pickers listing the connections/model names and knowledge bases the person may use. |
| B11 | G | No per-skill limits or safety: max answer length, timeout, PII masking, blocked words, cost cap. | A Safety section: max tokens, timeout, mask personal data on/off, allowed models, monthly cost cap (from AI governance). |
| B12 | G | Versions can only be listed: no open, compare or restore; agents always get the newest. | Open/compare/restore; a Live version that agents use (as agents have production versions), with "agents may pin a version". |
| B13 | G | Skill row menu: only Open, Copy the name, Delete. No Duplicate, Export/Import, Used by. | Add Duplicate, Export/Import (Dev to Production), and Used by (agents that call it, last 30 days runs). |
| B14 | G | Sharing is everyone-or-no-one. | Share with roles, teams, people, or a folder's agents (same picker as A12). |
| B15 | G | Knowledge bases: documents cannot be seen, added or removed in the console; filling needs an indexing agent. | Sources tab: upload files, add folders/web pages, see documents and passages, remove one, refresh now and on a schedule, last refresh result. |
| B16 | G | Knowledge base settings are fixed (passage size, overlap, embedding model, file types). | Settings per base, with sensible defaults. |
| B17 | G | AI pieces are spread over three sections (skills/knowledge under Build, model connections under Manage, AI agents and usage under Monitor). | Keep the sections, but give AI building blocks an overview strip: model connections ready (n), AI agents (n), this month's AI use and cost, each linking to its page. |
| B18 | G | Only three skill templates; no categories and no link to the Store. | Template gallery with categories and search, the Store's AI templates included. |
| B19 | G | No place for reusable tools/guardrails AI agents share (tool lists, blocked topics, answer rules). | A third tab "Guardrails": named rule sets (blocked topics, PII, required citations) that skills and AI agents choose. |

### Upgrades

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| B20 | U | Skill names must be code-like (ru_route_support_emails) and the list shows no description. | Show a display name and the description; keep the code name for agents (copyable). |
| B21 | U | The list shows no model or use. | Columns: Model, Used by (agents), Runs (30 days), Last test result. |
| B22 | U | Knowledge bases list "Folder: Every folder" reads oddly. | Column "Used by agents in" with "All folders" or the folder name. |
| B23 | U | Ask shows passages only as a table. | Show the model's answer with numbered citations to the passages when a model is chosen; copy button. |

## 3. Ideas

What it is today: a list (search, status filter, sort by newest/score/votes, vote button) and one form per idea: what
to automate, how it is done today, department, who runs it, cases a month, minutes each, status, complexity, three
1-5 marks (rule-based, structured inputs, stable), cost of an hour, the agent built, team notes. Score 0-100 and
"Saved (30 days)" from the linked agent's runs.

### Defects

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| C1 | D | The list overflows sideways at normal widths (nine columns), so Votes, Created and Actions are off screen. | Same fix as A4: cap the idea column, keep Actions visible, let people hide columns. |
| C2 | D | Opening an idea opens Edit straight away, even for people who may only read or vote. | Open a read view (with Vote, Comment); Edit only for the submitter (while Submitted) and idea managers. |
| C3 | D | "Cost of an hour" has no currency and no default, so most ideas show no money saved. | A default cost of an hour and currency in Settings (per department optional); the idea shows money saved a year. |

### Gaps

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| C4 | G | Statuses are fixed in code (Submitted ... On hold). | Configurable pipeline stages (name, order, colour, who may move ideas into it); defaults as today. |
| C5 | G | The score formula is fixed in code (three 1-5 marks and complexity). | Configurable scoring: questions, weights and thresholds per organisation, with the formula shown on the idea ("why 75"). |
| C6 | G | Department is free text. | A managed list (Settings) with Other, so reports group correctly. |
| C7 | G | No discussion or files: only "Team notes". | Comments with mentions, and attachments (process document, screenshots, a recording), kept with the idea. |
| C8 | G | No owner, assignee or dates. | Owner (business), builder, target date, and a history of status changes (who, when, why). |
| C9 | G | No board view to manage the pipeline. | A Board view (columns = stages, drag to move) next to the list; counts and hours per stage. |
| C10 | G | Turning an idea into work is manual: "Agent built" is linked by hand afterwards. | "Start building" creates a folder and an agent (name, description, inputs from the idea) and links it; for Document Automation ideas, a process. |
| C11 | G | Benefits are hours only. | Optional benefit fields: money a year, error rate today, compliance/risk, customer impact; the score can use them (C5). |
| C12 | G | Only people with the console can submit. | A simple "Suggest an idea" form for every signed-in person (and an embeddable/app version), with duplicate warning (similar titles). |
| C13 | G | No export or report. | Export CSV, and a Monitor > Business view: ideas by stage, expected vs actual hours saved for live ideas. |
| C14 | G | Approval is just a status change. | Optional approval step (Task inbox task to an approver role) before Approved; the answer is recorded on the idea. |

### Upgrades

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| C15 | U | "Saved (30 days)" shows 0.1 h (2 runs) without the expected figure beside it. | Show expected vs actual (e.g. 40 h expected, 0.1 h actual) and flag live ideas far below expectation. |
| C16 | U | The form is one long modal. | Sections: The process / Value / Assessment / Delivery, with the score panel fixed at the side. |
| C17 | U | Status and score marks are plain selects with no guidance beyond one hint line. | Short help for each mark (what a 1 and a 5 look like), and the score updating as you change marks. |
| C18 | U | Sort offers three orders; filters are per column only. | Saved views (My ideas, To assess, Approved not started) and sort by any column. |

## Across all three (common work)

| # | Finding | Recommendation |
|---|---|---|
| X1 | Three list styles on three pages (A4/B2/C1). | One list component for Build pages: search, filters, paging, column chooser, sticky Actions, folders where items are many. |
| X2 | Fixed lists in code (A24, C4, C5) break the "configurable, no hard-coded lists" rule. | Registries and settings, each in its own module with its own switch. |
| X3 | Sharing differs per item (roles for apps, everyone/no-one for skills, folder for knowledge). | One sharing picker (roles, teams, people, folders) used everywhere. |
| X4 | Versions: agents have production versions; skills have versions without restore; apps have none. | One versioning model (draft, versions, live version, compare, restore) for apps and skills. |
| X5 | Export/import between environments exists for agents only. | Export/import for apps, skills, knowledge-base settings and ideas (Dev to Production). |
