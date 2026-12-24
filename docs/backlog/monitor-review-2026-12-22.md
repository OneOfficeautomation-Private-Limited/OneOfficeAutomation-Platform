# Upgrade review: Monitor (Overview, Operations, Business, Alerts, AI governance), 22 Dec 2026

The Monitor section has 9 pages in five groups: Status and Dashboards (Overview); Runs and Runner status (Operations);
Business; Open alerts and Alert rules; AI governance and AI agents. Each finding was read in the code on branch
manage/upgrades. Items marked * were checked twice, the second time by hand. Tags: S security, L lost work or data,
D defect, U usability or scale, T tests missing. The list bar is the one Run and Manage now meet: server paging, sort
and search, filters kept in the address, CSV.

Capability gaps come from the public documentation of enterprise automation control rooms (offline copy), described in
our own words.

## 0. The ones that matter most
- OV1*, AG1*, BU1*, AL1*: figures and alerts ignore folder access. Status shows every folder's counts to anyone signed
  in; AI governance shows every folder's calls; scheduled dashboard e-mails send the setter's all-folder figures to
  roles and outside addresses; "any agent" alert rules send error text to anyone and to outside webhooks.
- AL2*: alert rule webhook addresses (secrets) are readable by the built-in viewer role.
- X1* (OV3, OP2, BU4): run figures read the oldest 200,000 runs and drop the newest, silently, before the folder filter.
- AG4*, AG5*: the "personal data masked" count is wrong for every call; AI cost currencies get mixed or relabelled.
- X2* (OP1, BU9): days and weeks are counted in UTC on some charts and in the viewer's zone on others.

## 1. Shared fixes (several pages)
| # | Tag | Finding | Fix |
|---|---|---|---|
| X1* | D/U | The analytics loader reads runs oldest first and stops at 200,000, then filters folders; the newest runs drop out, "capped" is judged after the filter and shown only on Runs. Overview, Runs, Value and dashboard widgets all read raw runs on each load and refresh (OV3, OV4, OP2, OP3, OP8, BU4, BU6). | A rollup table (agent x runner x source x status x hour/day, minutes, cost) filled at run end and back-filled once; figures from the rollup with the folder clause in SQL; raw runs only for drill-down; `runs(bot_path, created)` index; one capped flag everywhere. |
| X2* | D | Some charts group by UTC date, others by the viewer's zone (OP1, BU9). | Every day/week/month key in the viewer's zone; tests in a non-UTC zone. |
| X3* | D | Hours saved and success rate are worked out three ways (Status, Value, dashboard widgets) (BU3, OV2). | One figures service: one savings function, one success-rate rule (stopped runs left out), one created-vs-finished rule, used by every page and by the lists the figures open. |

## 2. Overview (Status, Dashboards)
| # | Tag | Finding | Fix |
|---|---|---|---|
| OV1* | S | Status figures (running, waiting, 24 h results, rate, agents, schedules, runners, hours saved, 7-day chart) have no permission or folder check; anyone signed in sees all folders. | Folder clause on every count; runs.view / devices.view / schedules.view per figure; require on the route. |
| OV2* | D | Status and Overview figures and the lists they open disagree (finished vs created, rounding, scope). | Use X3. |
| OV3* | D | See X1. | X1. |
| OV4 | U | Overview fires 9 calls every 30 s per tab, two of them reading every run of the period (and a previous period it never shows). | X1 rollup; cache per viewer scope 30-60 s; skip the unused period; pause when the tab is hidden. |
| OV5 | U | Overview period is not in the address; Status has no period, refresh or export; no CSV or e-mail of the overview. | Period in the address; CSV; e-mail like dashboards. |
| OV6 | D | Status help names sections the page no longer shows (their queries still run); "Average run time" counts successful runs only without saying so. | Show or drop them; label "Average successful run time". |
| OV7 | T | Only the two unused Status lists are scope-tested; no Overview page test. | Scope tests for every figure; figures-match-lists test; page test. |

## 3. Operations (Runs, Runner status)
| # | Tag | Finding | Fix |
|---|---|---|---|
| OP1* | D | "Runs by week" and agent statistics group by UTC date while the heatmap uses the viewer's zone. | X2. |
| OP2* | D | See X1 (newest runs dropped; capped flag after the folder filter). | X1. |
| OP3* | U | Each load and 60 s refresh reads up to 200k runs twice and computes in Java. | X1. |
| OP4 | D | Runner use: run queries limited with no sort and no capped flag; the denominator is the runners switched on now, so past periods are wrong. | Sort and flag; count runner-hours actually available in the period. |
| OP5 | D | Clicking a figure opens Agent activity without the agent, runner and trigger filters in use (and "In progress" drops the period). | Carry every filter in the link. |
| OP6 | U | Runs filters, period, pool and tab, and Runner status search, are not in the address. | `useListState`. |
| OP7 | U | Runner status: no paging, sort, CSV, link to the runner, or online/offline history; menu needs analytics.view but the data needs devices.view. | Page, sort, CSV, link; heartbeat state history; align the permission. |
| OP8 | U | Queue insights runs about 7 queries per queue every minute. | Grouped queries or the X1 rollup. |
| OP9 | T | No server test for the Runs overview (folder viewer, previous period, cap, non-UTC days); no page tests. | Tests for each. |

## 4. Business (Agents, Value, Business dashboards)
| # | Tag | Finding | Fix |
|---|---|---|---|
| BU1* | S | Scheduled dashboard e-mails (with PDF) carry the setter's figures to roles, people and any outside address; widget definitions show agent paths to people who cannot see them. | Work out figures per recipient or refuse wider recipients; allowed-domain setting; hide hidden agents' widgets. |
| BU2* | S | Agent savings (minutes, hourly cost, runs a month) can be changed with no folder check; the audit keeps only the new values. | Folder edit access; was/now in the audit. |
| BU3* | D | Hours saved and success rate differ between pages. | X3. |
| BU4* | D | Value reads runs three times per load with the oldest-first cap; the year so far silently misses the latest months. | X1; capped flag shown. |
| BU5 | D | Value uses today's minutes and cost for every past run, so changing a rate rewrites history. | Store minutes and cost on each run at its end (or effective-dated rates); show "rate changed on". |
| BU6* | U | Dashboard widgets read every run of up to 365 days and check folder access per row with database reads (100k+ queries per widget per minute); KPI names scan the whole table. | Folder clause in SQL, aggregate in SQL, index, cached KPI names (X1). |
| BU7 | L | Deleting a dashboard leaves its e-mail schedules failing forever and unlistable; no undo. | Delete or block with schedules in one step; soft delete with restore. |
| BU8 | L | The dashboard editor closes on Esc or outside click and loses edits; saves have no version check. | Ask before closing with changes; refuse stale saves. |
| BU9 | D | Agent page groups runs by UTC date; Value's "runs counted" link opens Agent activity with no period. | X2; carry the period. |
| BU10 | U | Value and Business > Agents loaded whole and filtered in the browser; period, tab and agent not in the address; no Value CSV; CSV downloads not audited. | `useListState`, server paging, CSV, audited exports. |
| BU11 | T | No folder-scope tests for Value, Agents, widgets or e-mailed dashboards; no page tests. | Tests for each. |

## 5. Alerts (Open alerts, Alert rules, delivery)
| # | Tag | Finding | Fix |
|---|---|---|---|
| AL1* | S | "Any agent" rules skip the folder check: failures with error text go by mail, Teams, webhook or bell to anyone; the bell shows named recipients everything; Notify me keeps notifying after access is lost. | Check each recipient's access at delivery (drop or send without detail); folder access for "any agent" rules that send outside; re-check Notify me owners. |
| AL2* | S | The alert rules list returns webhook addresses in full to everyone with analytics.view (the viewer role has it). | Return only "has webhook", to rule managers; keep the address in the vault. |
| AL3 | S | Runner, queue, pool, budget and trigger alerts are shown to everyone with analytics.view; the open count counts what the viewer may not see. | Check queue access or runner view per subject; count only visible alerts. |
| AL4 | S/L | Anyone with view rights can acknowledge (ends it for everyone); no comment, undo or owner. | Acknowledge permission; comment, undo, "who is on it", history. |
| AL5* | D | No damping: alerts clear on the first good check and reopen the next minute, re-sending everything; nobody is told an alert cleared. | Clear after N clean checks or a minimum time; cleared event, bell update and resolved webhook message. |
| AL6 | D | With several nodes an old leader can raise and send twice (no unique key); event rules read at most 1,000 rows then move on, missing the rest. | Unique key and insert-if-absent; leadership per rule; read until caught up. |
| AL7 | D | The alerts list reads a window then filters folders: folder-limited people get short pages and miss older alerts. | Folder filter in SQL. |
| AL8 | U | No snooze, mute, maintenance windows, escalation, grouping or on-call routing. | Snooze-until and quiet windows per rule; escalate after N minutes to a second list. |
| AL9 | U | A failure-rate rule for "any agent" pools all agents, hiding one agent that always fails. | Per-agent rate with a minimum run count. |
| AL10 | U | Alert webhooks are unsigned, one thread each, and a failed send still shows "sent". | Signature header; send through the event outbox; record the real outcome. |
| AL11 | U | No preview of what a rule matches now; no alerts CSV; Notify me lacks "runs too long" and "waits too long" which the server supports. | Preview, CSV, the two choices. |
| AL12 | T | The five alert kinds added 21 Dec have no tests; nothing tests folder-limited viewers, acknowledge, flapping or failover. | Tests for each. |

## 6. AI governance (AI governance, AI agents)
| # | Tag | Finding | Fix |
|---|---|---|---|
| AG1* | S | AI governance ignores folders: anyone with audit.view sees every folder's calls (agent, user, purpose, model, masked kinds, tools, cost); the AI agents page does filter. | Folder check on totals, lists and recent calls; callers with no folder (gateway, chat) only for all-folder viewers. |
| AG2 | S | Export CSV is built in the browser and needs only audit.view (the audit trail needs audit.export). | Server export with audit.export, whole period, audited. |
| AG3 | S | With full logging on, prompt and answer files are kept forever by default and readable by everyone with audit.view; the page never says logging is on. | "See prompt content" permission; own retention with a default; removed with the run; show the logging state. |
| AG4* | D | "Calls with personal data masked" counts nearly every call (an empty map is stored as "{}"); the column shows raw JSON; the test uses a format the server never writes. | Count non-empty maps (or store null); show "Email 2, Name 1"; fix the fixture. |
| AG5* | D | Cost currency is looked up from the connection's current setting: a deleted connection puts costs under "" where currencies are added together; changing a currency relabels history. | Store the currency on each call; group by it; "unknown currency" kept apart. |
| AG6* | D | Recent calls cut at 200; search, agent filter and CSV work only on those; By agent stops at 20 with no "others" row. | Server-paged calls list; "Other agents" row or paging. |
| AG7 | D | Calls have no outcome: failures and fallbacks are mixed with successes; no error rate. | Outcome, error code, attempt on each call; success/failed/blocked and error rate per model. |
| AG8 | U | Only the period is kept and not in the address; no model, connection, user, purpose or folder filters; figures do not open the calls; By person is computed but not shown; AI agents has no search, sort or CSV. | `useListState`, server paging, filters, drill-down, By person tab, CSV. |
| AG9 | U | No budget view, forecast or retirement warning; budgets in tokens only, month in UTC while periods are local. | Budget panel (used %, forecast, money per currency, retiring models); say the budget month's zone. |
| AG10 | U | No guardrail statistics (steps stopped, answers flagged, masking by kind, approvals asked or refused). | A guardrails figure row linking to policies and calls. |
| AG11 | D | AI agents detail: comments ignore the period; step success counts unfinished runs; older versions counted against the live step. | Period filter; finished runs only; group by version or say so. |
| AG12 | D | Slow on large AI call tables: only time indexes; 6 range scans per load up to 365 days; 2 extra queries per agent. | Indexes on (bot_path, ts), (connection, ts), (requested_by, ts); daily totals (X1 style). |
| AG13 | T | No Governance page test; no server tests for AG1, AG4-AG6. | Tests for each. |

## 7. Already in place (checked, not raised)
Runs figures and queue insights filter by folder; agent statistics check access; CSV for every Runs list and full run
history; alerts are checked on the leader only and catch up after a restart; flood limits on alerts; webhook hosts
checked on save and send; Teams addresses in the vault; alert rule deletes confirmed and audited; alerts list paged on
the server with filters in the address; runner maintenance silences offline alerts; per-agent and per-queue savings
inputs, yearly goal and pace; dashboard sharing, owner-only editing, audited saves, per-widget CSV, PDF e-mails;
AI cost worked out on the server at record time; prompts stored only as a fingerprint by default; AI agents page
folder-scoped; sub-runs not double counted.

## 8. Suggested order
1. Security: OV1, AG1-AG3, BU1, BU2, AL1-AL4 (with tests).
2. Shared figures: X1 rollup, X2 time zones, X3 one figures service; then the defects they fix (OV2, OV3, OP1-OP4,
   BU3-BU6, BU9) and AG4-AG7, AG11, AL5-AL7.
3. Usability and scale: OV4-OV6, OP5-OP8, BU7, BU8, BU10, AL8-AL11, AG8-AG10, AG12.
4. Tests alongside each step: OV7, OP9, BU11, AL12, AG13.
