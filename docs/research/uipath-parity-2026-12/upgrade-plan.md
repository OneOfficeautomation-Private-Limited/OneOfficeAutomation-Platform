# OOA upgrade plan from the UiPath comparison (draft, 3 Dec 2026)

This plan is built from [uipath-merged-vs-ooa.md](uipath-merged-vs-ooa.md), which lists 234 features: 61 have,
124 partial, 43 missing, 6 not needed. Commands are covered by [missing-commands.md](missing-commands.md), batches
B1-B8. Ids in brackets are rows of the merged document.

**Nothing here is approved.**
- Each phase starts only after the user marks every item **Fix now**, **Future** or **Not needed**.
- Before any building starts, the chosen items get a numbered change list that the user OKs.
- Every item then passes the usual quality gate: tests; architecture, UI, performance and enterprise checks; a check
  of the AA docs and latest releases.

Sizes:
- S: a few days, one screen or module.
- M: 1-2 weeks, several parts.
- L: a new subsystem.
- XL: a product of its own.

---

**Status (3 Dec 2026), see [HANDOVER.md](HANDOVER.md) for where to carry on:** the user marked all of Phase 0 (0.1-0.4) and Phase 1 (1.1-1.10) **Fix now**. The
numbered change list ([phase0-1-change-list.md](phase0-1-change-list.md)) was approved and all 14 items
were built and pushed to the branch on 3 Dec. The user then marked all of Phase 2 (2.1-2.12) **Fix now**; its change
list ([phase2-change-list.md](phase2-change-list.md)) was approved the same day.

## Phase 0: fixes the comparison found (S, about 3 days)

Small correctness gaps in what OOA already has. They were found while checking evidence.

| # | Item | Rows | Size |
|---|---|---|---|
| 0.1 | Audit log keeps the old value as well as the new one for settings and policy changes | A18 | S |
| 0.2 | Runner refuses, or the console warns about, an agent whose `requires.runtime` the runner does not meet (documented but not enforced) | S68 | S |
| 0.3 | A grace period in days before a failing trigger is switched off | O18 | S |
| 0.4 | Run time limit as a setting (today fixed at 24 h) | O43 | S |

## Phase 1: Studio quick wins (S each, about 2 weeks together)

| # | Item | Rows | Size |
|---|---|---|---|
| 1.1 | Command palette (Ctrl+Shift+P) built from shortcuts.ts and the menus | S04 | S |
| 1.2 | Keys to hide the left, bottom and right panels | S03 | S |
| 1.3 | "+" between step cards that opens Quick add at that point | S11 | S |
| 1.4 | Favourites and Recent at the top of the Actions panel | S12 | S |
| 1.5 | Status bar (CommandCenter and user, workspace, unsaved, runner) with error and warning counters | S13, S22 | S |
| 1.6 | Run to here; Profile tab of step times after a run | S47, S51 | S |
| 1.7 | Variables table view (name, type, default, in/out, uses) | S33 | S |
| 1.8 | AGENTS.md written into the workspace for coding agents (a policy can switch it off) | S75 | S |
| 1.9 | Show an agent folder's README on open; What's new page | S15 | S |
| 1.10 | Skeleton loading, and open read-only while the workspace loads | S21 | S |

## Phase 2: Studio compactness and debugging (M each)

| # | Item | Rows | Size |
|---|---|---|---|
| 2.1 | Density switch Comfortable / Compact, remembered per person | S05 | M |
| 2.2 | Compact cards: 1-3 key inputs as pills, End rows closing blocks, empty Else hidden | S06 | M |
| 2.3 | Required fields edited inline on the card, the rest in the side panel | S07 | M |
| 2.4 | Zoom and an overview strip (blocks, problems, breakpoints, current step) | S08 | M |
| 2.5 | Breakpoint condition, hit count, log-only, switched off; Breakpoints tab | S44 | M |
| 2.6 | Watch tab and Evaluate box at a pause (secrets masked) | S46 | M |
| 2.7 | Debug settings: slow step, highlight UI targets, break when a step fails | S49, S50 | M |
| 2.8 | Run the folder's code-analysis policy in the Problems tab, with rule ids and a filter | S55, S56 | M |
| 2.9 | Step-level diff of two versions, in Studio and the console | S62 | M |
| 2.10 | Snippets tab; syntax-coloured editor for scripts and inline C# | S41, S18, S37 | M |
| 2.11 | Renaming an agent input updates every Run Agent step that maps it, with a preview | S38 | M |
| 2.12 | "Private" flag on variables so their values never reach logs | S36 | S |

**Depends on**: 2.2 and 2.3 change the same card component, so build them together. 2.8 uses the existing policy
engine.

## Phase 3: console consistency (S-M)

| # | Item | Rows | Size |
|---|---|---|---|
| 3.1 | One list standard: group by, filters and paging kept in the URL, filter summary line | O06 | M |
| 3.2 | Tags and key/value properties on agents, workflows, triggers, global values, connections and runners, with filters | O05 | M |
| 3.3 | "All resources" view of a folder (every kind in one list) | O04 | S |
| 3.4 | "Jump to" the same page in another folder | O02 | S |
| 3.5 | Notification centre: unread list, mark all read, filter by area and severity, per-person settings | A02 | M |
| 3.6 | Dashboard tiles open the filtered list (task inbox, runs, queues) | H02 | S |
| 3.7 | Runs list columns: waiting for a person, healed, source, runner kind | O12 | S |
| 3.8 | Cross-run Logs page with level, runner and agent filters, and export | O16 | M |
| 3.9 | Trigger history tab: each firing with outcome and run link | O20 | S |
| 3.10 | Help menu (docs, release notes, support id), Preview / New badges, page tour and feedback link | A03, A26, A25 | M |
| 3.11 | Bulk change of priority and data on work items | O21 | S |

## Phase 4: coding agents and AI quality (M-L)

| # | Item | Rows | Size |
|---|---|---|---|
| 4.1 | `ooa repo` CLI (checkout, checkin, versions, analyze, promote) with an API key | S76 | M |
| 4.2 | OOA skills pack for Claude Code and Codex, installed by `ooa skills install` | S74 | M |
| 4.3 | Agentic Studio assistant: validate, run, read problems and run log, propose a step diff to accept or reject (G73) | S72, S73 | L |
| 4.4 | AI suggestion of "What changed" at check-in | S64 | S |
| 4.6 | Code-analysis rules for AI agents (no limits, sensitive tools not marked, no description) | G08 | S |
| 4.7 | Prompt-injection check and tool-call rules (block / log / ask a person) in the AI guardrails policy | G09 | M |
| 4.8 | Fallback model connection when the main one fails or is retired; region routing | G17, G16 | S |
| 4.9 | Registry of outside MCP servers and A2A agents per folder, usable as AI agent tools; A2A client toolkit | O30, I06 | M |
| 4.10 | Long-term memory for AI agents (per agent, per folder, with retention) | G13, O31 | M |
| 4.11 | Run trace with spans, AI tokens and cost; OTLP export | O45, G12 | M |
| 4.12 | "Why did this fail?" on a failed run in the console and One Chat | O47 | M |
| 4.13 | AI agent overview: deployed AI agents, scores, user feedback on answers | G11 | M |

## Phase 5: platform (M-L)

| # | Item | Rows | Size |
|---|---|---|---|
| 5.1 | **Solutions**: one unit holding agents, workflows, forms, queues, triggers, global values and connections; deploy, activate and roll back together; business owner and business area | W02, S70, O36, O37 | L |
| 5.2 | Per-folder values (dev / test / prod) for global values | O15 | S |
| 5.3 | Promotion pipeline dev > test > prod with gates (analysis clean, approval) and history | T10 | M |
| 5.4 | Connections scoped to folders, with a default per connector | O29 | M |
| 5.5 | One CommandCenter triggers on connector events (calendar, Drive / OneDrive, SharePoint lists, sheets) and a connector-event kind for "Suspend until" | I04 | M |
| 5.6 | A work queue can start a workflow | O24 | S |
| 5.7 | Recording of failed unattended runs (a screenshot per UI step first, video later) | O13 | M |
| 5.8 | Decision tables as a versioned resource that the Evaluate decision table action can use | O28 | M |
| 5.9 | Data store relations and choice lists; entities as AI agent context | I08, I10 | M |
| 5.10 | Workflows: BPMN import/export, diagram as an image, per-stage error path, pause / resume / retry / skip a stage | M01-M04 | M |
| 5.11 | Users: invitation by e-mail, OAuth app registration, restricting login methods | A08, A19, A12 | M |
| 5.12 | Runner list shows the endpoint security (antivirus / EDR) state reported by the runner | O38 | S |
| 5.13 | **Coded apps and task forms** (D4): an app page or task form can be a signed HTML/JS bundle using a small SDK (start an agent, read and write the data store, complete a task), deployed like other items | H06, H09 | L |
| 5.14 | **Remote debugging on a runner** (D5): a "draft run" on a chosen runner (G54 design first), the same breakpoints, step and variables as local debug, and the runner's screen shown live; then capturing UI targets on that machine | S53 | L |
| 5.15 | **Organisation with several tenants** (D6): tenant list, create and suspend tenants in the console, a tenant administrator role, licence seats split across tenants and groups (the signed licence file must cover this) | A06, A23, A11 | L |

**Depends on**:
- 5.2 and 5.3 build on 5.1.
- 5.13 deploys through 5.1.
- 5.14 needs the G54 draft-run design and must keep runner security: no shell, signed sessions, audited.
- 5.15 touches licensing; check it against the seat rules first.
- 5.5 closes about 50 command rows in B4 (see the README).

## Phase 6: command batches (from missing-commands.md)

Proposed order, one batch at a time, each with its own list and OK:

1. **B1**: core, jobs, Task inbox (25 missing, 76 partial).
2. **B2**: Office files and mail (31 / 24).
3. **B3**: UI automation (14 / 48).
4. **B4**: Microsoft 365 and Google (81 / 55); its trigger rows wait for 5.5.
5. **B6**: business apps (54 / 25).
6. **B7**: AI, documents, data (41 / 43); A2A rows wait for 4.9.
7. **B5**: cloud storage, identity and VMs (128 / 19).
8. **B8**: hypervisors, 67 commands (D2: build): VMware vSphere, Citrix Hypervisor, then Hyper-V.

---

## Decisions taken (3 Dec 2026)

| # | Question | Decision | Effect on the plan |
|---|---|---|---|
| D1 | Bring back testing, with AI agent evaluations? | **Leave out** | No test module and no AI evaluations (G07, T01, I07, S69 not needed). Customers use `ooa run` in their own CI. |
| D2 | Hypervisor toolkits? | **Build B8** | B8 is in Phase 6, last. |
| D3 | Case management and flow canvas? | **Future, after BPMN** | Revisit after 5.10. |
| D4 | Coded apps and task forms with an SDK? | **Plan now** | Item 5.13 |
| D5 | Remote debugging on a runner? | **Plan now** | Item 5.14 |
| D6 | Organisation with several tenants? | **Plan now** | Item 5.15 |

## Left for later (not proposed now)

| Item | Rows | Why |
|---|---|---|
| Case management, business flow canvas | M06, M07 | D3: after BPMN (5.10) |
| AI agent evaluations, test cases, mocks, design-time test data | G07, T01, I07, S69 | D1: not needed |
| Test Manager, autonomous testing, Playwright tests | T02, T03 | D1: not needed |
| Task mining | T07 | XL (G63) |
| Picture-in-picture runs; Citrix / VDI native automation | R06, R08 | native hosts (G51, G56) |
| Federated data entities | I09 | L, no demand yet |
| IPv6 / dual-stack install | T15 | test and document when a customer asks |
| Check a person's effective access | A10 | M; after 3.2, 5.1 and 5.15 |
| Studio terminal | S16 | not needed: security risk in a browser-served Studio |

## Suggested start

Phase 0 and Phase 1 together, about 2.5 weeks. They are small, independent and visible. Phases 2-5 follow in
order, but items inside a phase can be picked one by one.
