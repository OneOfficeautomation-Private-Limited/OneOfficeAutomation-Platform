# Phase 3: change list for OK (5 Dec 2026)

This is the numbered list of changes for the six Phase 3 items the user marked **Fix now** on 5 Dec 2026, from
[upgrade-plan.md](upgrade-plan.md): 3.1, 3.6, 3.7, 3.9, 3.10 (without the page tour) and 3.11.

The rest of Phase 3 is not in this list:
- **Future:** 3.2, 3.3, 3.5, 3.8 and the page tour from 3.10.
- **Not needed:** 3.4.

Nothing is built yet. Building starts on the user's OK, on branch `claude/phase3-console-consistency` (from master
`adee7cf5`).

**Paths**
- UI = `platform/ui/src` (console pages in `UI/console`)
- CR = `platform/control-room/src/main/java/com/oneofficeautomation/controlroom`
- RUN = `platform/runner/src/main/java/com/oneofficeautomation/runner`
- SDK = `platform/sdk/src/main/java/com/oneofficeautomation/sdk`
- INS = `platform/modules/insights/src/main/java/com/oneofficeautomation/modules/insights`

**Database**: one migration, schema 55 → **56** (`CR/Db.java:923-929`). It works the same on H2, SQL Server and
PostgreSQL:
- `ALTER TABLE runs ADD COLUMN healed_steps INT` (3.7);
- a new table `trigger_firings` and its index (3.9).

**Flow file**: no change. **API v1**: the changes only add new fields and routes.

## Decisions this list takes (say if you want them changed)

| # | Question | Proposed |
|---|---|---|
| P1 | Where is a list's state kept? | Filters, tab, grouping and page number go **in the address**, so Back, reload, bookmarks and shared links keep them. Rows per page and column widths are kept **per person in the browser**, as column widths are today. The quick filters in column headers stay in memory, as today. |
| P2 | Group by on lists the server pages (Completed runs, Audit) | Groups **the rows of the page shown**, and the group row says "on this page". Server-side grouping would mean sorting large run and audit tables by any column, which is slow on big databases; it can come later with sorting. |
| P3 | "Succeeded / Failed in the last 24 hours" | Means **finished** in that time, which is how the Home tiles count today (`CR/ControlRoom.java:3918-3921`). The Completed tab's period filter changes from "created in" to "finished in" (`runsPage`, `:2352-2353`), so a tile and the list it opens show the same number. Without this change, the tile and the list it opens would disagree. |
| P4 | Where do runs waiting for a person show? | In the **In progress** tab as well as Suspended, with the status "Waiting for a person". Runs waiting for a time, a work item, another run or a callback resume by themselves, so they stay only in Suspended. |
| P5 | How is "healed" known? | The runner records a heal **when it happens**: a new `step.healed` event, counted in a new `runs.healed_steps` column. Old runs show nothing; their logs are not searched. |
| P6 | Runner kind values | **Attended, Unattended, Headless, Serverless**. Serverless comes from the runner's type (`devices.device_type`); the others come from the run's mode (`runs.run_mode`, empty = Unattended, `ControlRoom.java:1963`). |
| P7 | Trigger history storage | A new table `trigger_firings`, kept **90 days** (new setting `trigger_history_retention_days`, 0 = keep). Event data is **not** stored, because it can hold personal data; the run keeps its own inputs. Refused webhook calls stay in the audit only, so bad calls cannot fill the table. |
| P8 | Help menu addresses | Three new settings: `help_release_notes_url`, `help_support_url` and `help_feedback_url`. Empty = our default portal pages; `off` = the item is hidden (for offline or private installs). Each install can point them at its own pages. |
| P9 | What "Copy support details" copies | Product version, database schema, page, time (UTC), browser and the person's role. The **installation id is added only for admins** (and users.manage), the same rule as `/api/license` today (`Licensing.java:195-203`). |
| P10 | New / Preview badges | Set in code on a menu entry with the release that added it. "New" shows until the person opens the page, and only during that release. "Preview" stays until it is removed. **No page gets a badge in this phase**; the mechanism is ready for Phases 4-5. |
| P11 | Bulk change limits | At most **1000 items** per request. Items in progress are skipped and counted. If any item fails the data model check, **nothing is changed** and the error names that item. The existing bulk actions keep no limit, because changing them could break API callers; this is noted, not changed. |

---

## 3.1 One list standard

**a. Filters in the address**
- A shared hook `UI/components/useListState.ts` reads a list's state from the address on load (for example
  `#/activity?tab=completed&status=failed&period=24h&group=agent&page=2`).
- It writes changes back with `history.replaceState`. Text boxes wait 300 ms after typing stops. No extra history
  entry is added for each change.
- It replaces each page's own hash code: Activity (`Activity.tsx:177-179`, `:258-259`), Audit, Queues (`:104`) and
  Devices (`:121`).
- Today's keys for an open run, queue or runner (`run`, `queue`, `runner`) keep working. `pageOf()`
  (`ConsoleApp.tsx:46-52`) already ignores the part after `?`.
- Pages that keep their filters only in memory today read and write the address too: Devices (`:102`), Schedules
  (`:100-103`), Triggers, Inbox, Repository, Users and Alerts.

**b. Filter summary line**
- A shared `UI/components/FilterSummary.tsx` puts one line above the table, for example: "Showing 25 of 340 ·
  Status: Failed × · Period: last 24 hours × · Agent: Invoice × · Clear all".
- × removes one filter; "Clear all" resets the list.
- It replaces the per-page "Clear filters" buttons: Activity `:339`, Devices `:191`, Triggers `:126`, Inbox `:115`,
  Audit `:274`, Users `:207`, Repository `:261` and Alerts `:152`.
- The column-filter line from `TableTools.ts:86-103` moves into the same row, in the same style.

**c. One pager**
- A shared `UI/components/Pager.tsx`: "1-50 of 340 · ‹ › · Rows per page 25 / 50 / 100". Rows per page is kept per
  person for each list (P1).
- **Server paging** where the API already pages:
  - Completed runs (PAGE = 25 today);
  - Audit (SIZE = 100);
  - queue items: the API takes `offset` and returns `total`, but the page asks for 200 with no pager
    (`Queues.tsx:239`), so items after 200 can't be reached today;
  - Alerts: offset is already taken (`INS/Alerts.java:258-263`). The route also returns `more: true` when there is a
    next page, because folder access is checked in code and no exact total exists.
- **Browser paging** for lists loaded whole: Devices (PAGE = 50 today), Users (its 25/50/100 control moves to the
  shared pager), the Queues list, Repository, Triggers, Schedules and Inbox.

**d. Group by**
- A "Group by" choice in each list toolbar. Rows are grouped under a header row with the value and a count, and
  each group folds.
- A shared `groupRows()` helper builds the groups, and the existing table component draws them.
- On paged lists it groups the page shown (P2).
- Choices:

| List | Group by |
|---|---|
| Runs (In progress, Completed) | Status, Agent, Folder, Runner, How started, Runner kind |
| Work items | Status, Tag, Attempts |
| Queues | Folder, Status |
| Runners | Status, Pool, Type |
| Agents and files (Repository) | Type, Status, Folder |
| Triggers | Kind, Agent, Health |
| Schedules | Status, Agent |
| Alerts | Severity, Kind, Status |
| Tasks (Inbox) | Kind, Assigned to, Overdue |
| Audit | Action, User, Object type |
| Users | Role, Status |

**e. Not changed**
- Column choosers and Export CSV stay per page; they already work.
- Sorting is not added (Future, with server grouping).
- Export CSV exports what the filters show, as today.

**f. Docs and tests**
- Docs: user-guide/05 (finding things in lists: shared links, group by, the summary line), functional/11.
- Tests:
  - new `useListState.test.ts` (read, write, debounce, keys kept), `FilterSummary.test.tsx`, `Pager.test.tsx` and
    `groupRows.test.ts`;
  - `ConsoleApp.test.tsx` and `Audit.test.tsx`, where the page tests are today, updated for each list;
  - Java: queue items paging in `WorkQueueUpgradesTest`, and alerts paging in the insights module's tests.

## 3.6 Home tiles open the filtered list

**a. Tile links**
- `link()` (`Home.tsx:38`) takes a filter, and each tile opens its list already filtered, through the 3.1 address
  keys:

| Tile (`Home.tsx:43-56`) | Opens |
|---|---|
| Running now | `#/activity?tab=progress&status=running` |
| Waiting to start | `#/activity?tab=progress&status=queued` |
| Succeeded | `#/activity?tab=completed&status=success&period=24h` |
| Failed | `#/activity?tab=completed&status=failed&period=24h` |
| Success rate (gets a link) | `#/activity?tab=completed&period=24h&group=status` |
| Runners online | `#/devices?status=online` |
| Agents (Public) | `#/automation?type=agent` (the Public tab, agents only) |
| Active schedules | `#/schedules?state=on` |
| Work items waiting | `#/queues?waiting=1`: queues that have new or retry items, most waiting first |
| Tasks waiting for you | `#/inbox?mine=1` |

- Waiting-for-a-person runs (3.7) get their own tile next to Running now, opening
  `#/activity?tab=progress&status=waiting_person`. It is shown only when there are some.

**b. Same numbers**
- The Completed period counts by finish time (P3), so "Failed: 4" opens 4 runs.
- Runners online uses the same rule as the tile: switched on and seen within the online window
  (`ControlRoom.java:3914`).
- The Queues list gets a "Has waiting items" filter. The queue list already has each queue's counts.

**c. Precedent**: Insights `Overview.tsx:54,98,144-146` already builds filtered Activity links; it moves onto the same
helper.

**d. Docs and tests**
- Docs: functional/11 (dashboard), user-guide/05.
- Tests:
  - new `Home.test.tsx`: each tile's link;
  - `ControlRoomE2ETest`: the finished-in period, and a tile count that matches its list count.

## 3.7 Runs list columns

**a. Waiting for a person** (P4)
- `runsPage` (`ControlRoom.java:2323-2373`) gets a status value `waiting_person`. It means `status = 'suspended'`
  with an open task wait. The check is an `EXISTS` on `run_waits` (`status = 'waiting' AND kind = 'task'`), which
  uses the existing `run_waits_run` index (`Db.java:710`).
- The In progress tab asks for active runs plus `waiting_person` runs.
- For suspended rows on the page, one extra query fetches their open waits (kind and reference), so there is no
  query per row. The rows carry `waiting_for: {kind, ref}`.
- The Status cell shows "Waiting for a person", and a new **Waiting for** column shows the task with a link to it in
  the Inbox. It reuses `waitsFor()` (`SuspendedRuns.tsx:16-25`).
- The In progress summary line (`Activity.tsx:310`) adds "· N waiting for a person".

**b. Healed** (P5)
- `SDK/ActionContext.java` gets `healed(String by)`: it writes today's warning line and remembers the strategy that
  found the element.
- The three places that heal call it instead of `warn`:
  - Browser, extension path (`BrowserPackage.java:73`);
  - Browser, Playwright path (`SelfHealing.locate`, `BrowserPackage.java:183-186`);
  - Desktop UI (`DesktopUiPackage.java:311`), which keeps its `healed_by` output.
- After each step the runner reads it from the step's context (`Runner.java:2125`) and emits
  `step.healed {by}` (next to `step.finished`, `:1041`).
- One CommandCenter counts `step.healed` events when storing them (`appendEvents`, `ControlRoom.java:2015-2035`, which
  already skips events sent twice) into `runs.healed_steps`.
- A **Healed** column shows "2 steps" with a tooltip: "Found by a fallback locator; update the captured objects". The
  run view's step list marks healed steps. A "Healed" filter is added (`healed_steps > 0`).
- Runners from before the upgrade send no such event and show nothing; nothing breaks.

**c. Runner kind** (P6)
- The runs query already joins runners; it adds `d.device_type`.
- A **Runner kind** column (Attended / Unattended / Headless / Serverless), a filter, and a Group by choice (3.1).

**d. Columns shown by default**
- Waiting for: In progress, shown.
- Healed: Completed, shown.
- Runner kind: both tabs, hidden; it can be switched on in Columns.
- The CSV export includes all three.

**e. Docs and tests**
- Docs: functional/03 (runs), user-guide/05 (Activity), user-guide/10 (self-healing: where heals show).
- Tests:
  - `ControlRoomE2ETest` and `RunWaitsTest`: `waiting_person` filter, waits per page, `healed_steps` counted once
    when a batch is sent again;
  - `RunnerTest`: `step.healed` emitted;
  - `UiResilienceTest` (self-healing) and `DesktopObjectTest` for the heal call;
  - `ConsoleApp.test.tsx` (columns, status text, filters);
  - `SchemaUpgradeTest` for schema 56.

## 3.9 Trigger history tab

**a. Table** (P7)
- `trigger_firings`:

  | Column | Type |
  |---|---|
  | id | VARCHAR(40) PK |
  | trigger_id | VARCHAR(40) NOT NULL |
  | fired | TIMESTAMP NOT NULL |
  | outcome | VARCHAR(20) NOT NULL: `started` / `failed` |
  | run_id | VARCHAR(40) |
  | source | VARCHAR(60) |
  | detail | VARCHAR(2000) |

- Index `trigger_firings_trigger (trigger_id, fired)`.

**b. Recording**
- `fireTrigger` (`ControlRoom.java:3214-3230`) writes one row each time:
  - when the run starts: outcome `started` and the run id;
  - when the start fails: outcome `failed` and the error text, where today only `last_error` is kept (`:3227`).
- Every trigger kind passes through it: webhooks, file and local triggers, pollers, mail rules (`MailRouter.java:372`)
  and module triggers (`DocFlowProxy.java:1298`). So one change covers them all, mail rules included, even though
  their run source names the mail rule and not the trigger.
- The failed start is also audited as `trigger.fire` with outcome `failed`, which isn't audited today.

**c. Upkeep**
- The table is purged by age with the other history (`Platform.java:1519-1535`). The new setting is
  `trigger_history_retention_days`, default 90, range 0-36500 (`Platform.java:114`, `:240`).
- The table is added to the tenant move history list (`TenantMove.java:56-58`), so it moves with `--with-history`.
- Deleting a trigger deletes its history.

**d. Route**: `GET /api/triggers/{id}/history?limit&offset` returns the firings, newest first, with the run's status
and end time joined. It needs `triggers.view` and the folder check that the trigger itself needs.

**e. History tab**
- The trigger dialog (`EditTrigger`, `Triggers.tsx:263-299`) gets two tabs: **Details** (today's content) and
  **History**.
- History lists: time, outcome, run (link to the run), run status, duration and problem. It has the 3.1 pager, an
  outcome filter, and the summary line "Started 120 · Failed 3 in the last 90 days".
- The list's "Times fired" and "Last problem" cells link to the tab.

**f. Not changed, noted**
- The automatic switch-off for failing triggers (`switchOffFailingTrigger`, `ControlRoom.java:2139-2158`) only looks
  at runs whose source is `trigger:`. Webhook, file and mail-rule triggers are never switched off. The history makes
  this visible. Fixing it is a separate item for the user to mark.

**g. Docs and tests**
- Docs: functional/04 (triggers), user-guide/05, user-guide/06 (retention setting).
- Tests:
  - `TriggerApiTest` and `MailRouterTest`: started and failed rows, the mail-rule source, purge, delete, and the route's
    permission and folder checks;
  - `TenantMoveTest` table list;
  - new `Triggers.test.tsx` (tab, pager, links).

## 3.10 Help menu (without the page tour)

**a. Help menu** (`TopBar.tsx:64-69`), in this order:
1. **User guide** (as today);
2. **What's new**, with a dot on the Help icon when something new hasn't been seen;
3. **Release notes**;
4. **Keyboard shortcuts** (as today);
5. **Get support**;
6. **Send feedback**;
7. **Copy support details**.

Links open in a new tab.

**b. Addresses** (P8)
- The three new settings are added to `Platform.java` DEFAULTS (next to `help_docs_base`, `:149`) and checked as
  http(s) addresses or `off` (`:394`).
- `GET /api/help-links` (`ControlRoomServer.java:1228-1251`) returns them with the built-in defaults filled in.
- The defaults:
  - release notes: the downloads portal's release page for this version;
  - support: the support portal;
  - feedback: the support portal's request form.
- Settings > General > Help links gets the three fields. `docs/architecture/help-links.md` is updated.

**c. What's new in the console**
- A console list `CR` resources `whats-new.json`, in the same format as Studio's
  (`cli/src/main/resources/studio/whats-new.json`), served by a new `GET /api/whats-new`.
- The dialog is the existing portable `studio/WhatsNew.tsx`.
- Which entries a person has seen is kept per person in the browser, as in Studio.
- Entries are written for this release: the list standard, trigger history, the new run columns and bulk change.

**d. Support details** (P9)
- "Copy support details" copies a short text block, shows "Copied", and has a "Show" link to read it first.
- Settings > About (`Settings.tsx:525-550`) shows the product version, and the installation id for admins, each with
  Copy. Today it shows the database, schema and modules but not the product version.

**e. New / Preview badges** (P10)
- `MenuPage` (`shell/menu.ts:11`) gets `badge?: "new" | "preview"` and `since?: string`. `components/Menu.tsx` items
  get `badge?`.
- The left menu and menus draw a small labelled pill. Its contrast is checked with `npm run contrast`.
- Which pages a person has opened is kept per person in the browser.

**f. Not in this item**: the page tour (Future). Studio's Help is not changed; it already has What's new.

**g. Docs and tests**
- Docs: user-guide/01 (getting help), user-guide/06 (the three settings), `docs/architecture/help-links.md`.
- Tests:
  - new `TopBar.test.tsx` (items, `off` hides, unseen dot);
  - `helpCatalogue.test.ts`;
  - `SettingsAbout.test.tsx` (version, installation id for admins only);
  - new `menu.test.ts` (badge rule);
  - `HelpLinksTest` (the new settings, defaults, `off`, and `whats-new`).

## 3.11 Bulk change of priority and data on work items

**a. UI**
- The selection toolbar (`Queues.tsx:303-314`) gets **Change…**, shown with `queues.work`. It opens a dialog with:
  - **Priority**: leave as is, or a whole number;
  - **Data fields**:
    - with a data model: pick fields and set a value, using the model's field kinds (as `ItemDialog`,
      `:500-541`);
    - without a model: field name and value rows.
- The reference can't be changed in bulk, because it may have to be unique.
- The dialog says before saving: "Changes 37 items. 3 in progress are skipped."

**b. Route**
- `POST /api/queues/{id}/items/change` with `{ids, priority?, set?}`, next to the other bulk routes
  (`ControlRoomServer.java:883-922`).
- It returns `{changed, skipped}`.

**c. Server rules**
- A new `Platform.changeItems` follows `updateItem` (`Platform.java:1220-1243`) for each item:
  - permission `queues.work` and the folder check;
  - in-progress items are skipped;
  - `set` is merged into the item's data;
  - the result is checked against the model (`checkItem`, `:1096`);
  - the data is sealed and encrypted again.
- It runs in one transaction, and all-or-nothing on a failed check (P11).
- Priority must be a whole number that fits the column (INT). The same check is added to the single-item update,
  which takes any number today.
- At most 1000 ids (P11).
- One audit record, `queue.items_change`, with the count, the priority (old values as a count per value) and the
  **names** of the changed fields. Data values are left out, as for the single update, because they can be secret.

**d. Docs**
- functional/05 §9 (`:147-154`) lists every bulk action: retry, defer, unlock, tags, copy, move, delete, purge and
  change. Today it lists only some of them.
- user-guide/05 (`:429-443`) adds Change.

**e. Tests**
- `PlatformTest`: priority, data with and without a model, in-progress skipped, a failed check changes nothing,
  sealed data stays sealed, limit, audit.
- `WorkQueueUpgradesTest`: the route's permission and folder checks.
- `queueRetry.test.tsx`, where the selection toolbar is tested: dialog, preview text, result notice.

---

## Order and delivery

1. **3.1** first. 3.6, 3.7 and 3.9 use its address keys, pager and summary line.
2. **3.7** (schema 56: `healed_steps`), then **3.9** (schema 56: `trigger_firings`). They share one migration,
   written with 3.7 and extended in 3.9 before anything is pushed.
3. **3.6**, which needs the 3.7 status value and the 3.1 address keys.
4. **3.11** and **3.10**, which stand alone.

Delivery:
- Work happens on `claude/phase3-console-consistency`, one commit per item. 3.1 may take two commits: shared parts,
  then the pages.
- Each item:
  1. runs its tests;
  2. passes `npm run check` and the Gradle tests of the modules it touches (`control-room`, `runner`, `sdk`,
     `packages-browser`, `packages-windows`, `modules/insights`);
  3. gets the usual review: architecture, UI, performance, enterprise.
- The migration is run on H2 and on the local SQL Server copy before it is pushed. CI covers PostgreSQL.
- UI items are checked in the browser preview with screenshots: every list for 3.1, each tile for 3.6.
- Pushing to GitHub happens only when the user says so. Nothing goes to master without the user's OK.

Rough size: about 2-3 weeks for one builder.
- 3.1 is about half of it, because it touches ten lists.
- 3.10 is about 3 days.
- 3.6, 3.7, 3.9 and 3.11 are 1-2 days each.
