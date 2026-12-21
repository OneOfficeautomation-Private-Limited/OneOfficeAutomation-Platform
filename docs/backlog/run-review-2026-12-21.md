# Upgrade review: Run (Agent activity, Schedules, Triggers, Work queues, Task inbox, Runner machines, Environment locks), 21 Dec 2026

Reviewed from the code on master 75071921 (UI pages under `platform/ui/src/console/`, server under
`platform/control-room` and `platform/modules`), compared with the offline vendor documentation and general knowledge
of other control rooms. Each defect was checked in the code; the spot-checks marked ✓ were re-read a second time.
Nothing is built until the owner approves the list. Kinds: **D** defect, **G** gap (something a person needs that is
missing), **U** upgrade (works, could be better). Each item has a recommendation.

## 0. The ones that matter most

Security and lost work come first. All are defects in what is there today:

| # | Page | In one line |
|---|---|---|
| S1 ✓, S17 | Schedules, Triggers | Anyone who manages schedules or triggers can make any enabled user (an administrator too) the run-as person or owner, and so run agents with that person's rights and vault. |
| R6, S2, S18 | Activity, Schedules, Triggers | Folder security is only checked when a run, schedule or trigger is started or made; seeing, changing, stopping and deleting them later ignores folders. |
| Q15 ✓ | Task inbox | Two people can complete the same task at the same moment; the workflow is told twice. |
| Q14 ✓ | Task inbox | The list reads the 500 oldest tasks of the whole system and then filters to the person, so with a backlog someone's own task can be missing. |
| S15 ✓, S16 | Triggers | A mail, record or item whose agent cannot start is skipped for good; "Check now" during a background check can start the same items twice. |
| Q3 | Work queues | When a run cannot start (licence, runner offline), the item is failed for good and an attempt is used up. |
| R5 | Activity, Runners, Queues | CSV exports are open to spreadsheet formula injection. |
| S3 | Schedules | Deleting a holiday calendar silently makes its schedules run on holidays. |

## 1. Agent activity

What it is today: four tabs: In progress (up to 200 runs, refresh every 5 s), Scheduled, Suspended and Completed
(server paging, last 90 days by default). Multi-select filters, group by, columns, CSV, bulk pause, resume, stop and
run again. A run opens in a side panel: Steps, Trace, Log, Variables, Inputs and outputs, AI calls, "Why did this fail?".

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| R1 ✓ | D | The row menu's Stop checks `runs.start` (Activity.tsx:359); the server needs `runs.stop`. Start-only people see Stop and get an error; stop-only people do not see it. | Check `runs.stop`, as bulk Stop and the run panel already do. Test each action against its permission. |
| R2 | D | The run view stops at 2,000 events for a finished run (server `LIMIT 2000`; the panel asks again only while the run is active), so Steps, Log, Variables and Download log are cut without warning. | Keep reading pages until the end; say "showing N of M" when capped; full log download from the server. |
| R3 ✓ | D | Run again copies only agent, runner and inputs: run-as, mode, priority, callback and pool are lost, and a pool run is pinned to its old runner. | Copy all of them (the pool, not the runner). Show what is reused; offer "Run again with changes". |
| R4 | D | In progress stops at 200 runs without saying so; the pager and the filter line show different totals. | Page In progress on the server like Completed. |
| R5 | D | CSV cells starting with `=`, `+`, `-`, `@` are not neutralised (Activity.tsx:132, Devices.tsx:75). | One shared CSV writer that neutralises formulas, used by every list. |
| R6 | G | Seeing runs (inputs, errors, logs) and stopping them is not limited by folder; starting is. | Filter list, run view, trace and controls by folder access; levels "my runs / my folders / all". Audit refusals. |
| R7 | U | Each open page makes 9 count queries every 15 s plus the list every 5 s; progress is worked out per running row. | One cached summary; progress stored on the run; push changes instead of fixed polling; index the search fields. |
| R8 | G | No column sorting; Completed is ordered by start although it filters by end. | Server-side sort on the main columns, kept in the address; Completed by end time. |
| R9 | G | Bulk Stop and the panel's Stop act without asking; bulk results give one count and one error line. | Confirm with the count and names; show a result per run. |
| R10 | G | No "run again the failed ones in this filter", no failures grouped by error, no link to the schedule, trigger or queue item that started the run. | A "Failures by error" view with bulk run again; link the source from the run. |
| R11 | G | Alerts only per run ("Notify me when it ends"). | "Alert me" from the current filter (failure, too long, waiting too long) to the bell, mail or a webhook. |
| R12 | U | Log can be filtered by kind only; Started by is an exact match queried on each key. | Log text search and next/previous error; a people picker for Started by. |
| R13 | U | Suspended: no paging (200), no filter by wait kind or "times out soon", no bulk resume or stop; Resume now cannot pass a result. | Page and filter; bulk actions; optional result value on Resume now. |
| R14 | U | The Activity list has no tests (filters, bulk, export, permissions). | Add them (permission gating, paging totals, CSV). |

## 2. Schedules

What it is today: list with filters, group by, CSV, bulk enable, disable, owner, run now and delete. Every N minutes,
daily, weekly, monthly or cron in a time zone, a preview of the next 5 runs, overlap warning, holiday calendars, rules
for missed times and overlapping runs, skip or move one run, history. Firing runs on the cluster leader only, with a
conditional update, so two servers cannot fire the same time twice.

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| S1 ✓ | D | Run-as and owner: only "exists and is enabled" is checked (ControlRoom.java:3278); runs then use that person's identity, vault and role. | A "may run as" grant (per user, team or role); owner hand-over only to people the editor administers or who accept; check again at every firing. |
| S2 | D | Folder access is checked on create only; list, change, enable, delete, bulk and history check the global permission only. | Filter by folder view; folder access for every change; "manage schedules in my folders" besides "manage all". |
| S3 | D | Deleting a calendar in use is allowed (no confirm); its schedules then run on holidays. | Refuse while in use (list the schedules) or reassign; confirm; flag schedules whose calendar is missing. |
| S4 | D | "Last run" is set before the holiday, missed and overlap skips, so a skipped time shows next to the status of the latest real run. | Set it only when a run starts; a separate "last skipped" with the reason. |
| S5 | D | "Every N minutes" drifts later (next = tick time + N, tick every 15 s). | Compute from the due time. |
| S6 | D | The holiday check uses the time of the check, not the due time, so a late catch-up is judged by the wrong day. | Check the due time in the schedule's time zone. |
| S7 | D | Run now runs as the person who clicks, not as the schedule would (the help says otherwise); no confirm; an error names a page that does not exist ("Run > Start agents"). | Run as the schedule (after checking the clicker may), or fix the help; confirm naming the runner; fix the page name. |
| S8 | G | A refused start (no runner online, disabled owner, licence) is lost: audit row only, no retry, no alert. | Retry policy per schedule; notify the owner or a group; "start failed" status and filter. |
| S9 | G | No start or end date, no one-off run, no daily window for frequent runs. | Starts on, ends on, run once at, and a daily window; shown in the preview. |
| S10 | G | Calendars: weekends never count, only "skip", dates typed by hand, no yearly repeat or import; examples name one country. | Skip or move to the next/previous working day; working week; yearly dates; iCal/CSV import; optional packs; neutral examples. |
| S11 | G | Scheduled starts always have priority 0. | A priority, with a permission for high priority. |
| S12 | U | Overlap is only "start another" or "skip"; the missed-time grace is fixed at 15 minutes. | Add "keep one waiting" and "stop the previous run"; grace as a setting. |
| S13 | U | Agent, runner, pool and inputs change only by copy and delete (history lost); owner and run-as are text boxes when editing; time zone is free text; bulk is enable, disable and owner only. | Edit in place with an audit of old and new values; pickers; a searchable time-zone list with offsets; bulk runner, calendar and time zone. |
| S14 | U | No view across schedules; no filter by runner, owner or "last run failed"; history shows 30 rows. | A day/week timeline per runner or pool; those filters; paged history. |

## 3. Triggers

What it is today: list with health (listening, paused, error), event, where it listens, agent, times and last fired,
last problem; refresh every 30 s. 17 runner events, 6 server-side (mail, IMAP, Outlook, a service-desk connector, HTTP
poll, webhook) and 8 Document Automation events. Rename, owner, run-as, pause, resume, delete, paged history. Polling
runs on the leader only.

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| S15 ✓ | D | If the agent cannot start, the read position still moves past the item (TriggerPollers.java:111-114): that mail, record or item is never tried again. | Move only past items that started; a retry list, then a dead-letter list to view, resubmit or discard, with an alert. |
| S16 | D | "Check now" skips the once-at-a-time guard and runs on any server, so with a background check it can start the same items twice (the functional doc says this cannot happen). | A per-trigger lock in the database (or send Check now to the leader); save the read position with a conditional update. |
| S17 | D | Same as S1 for triggers (owner and run-as; vault reads go through the owner). | Same checks as S1. |
| S18 | D | Every trigger is listed to anyone with `triggers.view`; change, pause, delete and Check now need no folder access; history does, so people see triggers whose history they are refused. | Filter by folder; folder access for every change and Check now. |
| S19 | G | A trigger can only run on one named runner; if it is down every event fails (and S15 loses it). | Target a pool or the run-as person's default runner, with failover. |
| S20 | G | Create has no run-as field although the server takes one. | Add a run-as picker (checked as S17). |
| S21 | G | One check can start 50 runs at once; no "at most N at once", dedupe, batching, active hours or calendar. | Per trigger: maximum concurrent runs (extra events wait), dedupe key and window, batching, active hours and calendar. |
| S22 | G | A webhook secret cannot be replaced; a leaked secret means deleting the trigger (new URL, history gone). | "Replace secret" with an optional overlap period; audited. |
| S23 | U | Event settings cannot be edited (recreate loses history and URL); Details shows raw setting keys. | Edit in place with an audit; show the form's labels. |
| S24 | U | No bulk actions, Event filter or CSV (Schedules has them). | Tick boxes with bulk pause, resume, delete, owner; Event filter; CSV. |

## 4. Work queues

What it is today: list of queues with agent, pool, counts by status, service level and number past it, processing on
or off. A queue opens with status chips, search, tag filter, paging (500), bulk retry, defer, unlock, tags, change,
copy, move and delete; validation of unsure items, item models, members (owner, participant, consumer), retry wait
and backoff, dead-letter queue, encrypted item data, definition export/import, CSV.

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| Q1 | D | Bulk retry, defer and delete report the rows ticked, not the rows changed; the server changes only items in allowed states and returns no count. | Return changed and skipped; "Retried 12 of 20; 8 were not failed or deferred". |
| Q2 | D | "To validate" and Deferred items never count as past the service level, though the help says the clock runs from added to done. | Count every unfinished status; let each queue choose the statuses the clock runs in ("pause while deferred" as an option). |
| Q3 | D | A run that cannot start (licence, runner offline, no live version) fails the item for good: attempt used, no retry, no dead-letter. | Treat it as a system exception: back to new without using an attempt, pause dispatch for that queue with a visible reason. |
| Q4 | D | No link from an item to its run or runner (`run_id` is in the API type, never shown); the docs promise one. | "Open run" on the row and in the item dialog, plus the runner. |
| Q5 | D | The dead-letter hint says an item shows where it came from; the server stores it, the page never shows it. | Show "Came from"; bulk "Move back to where it came from". |
| Q6 | D | CSV stops at 100,000 rows silently, leaves out tags, exception kind, error, result and run, ignores the filters, and writes decrypted data of encrypted queues with no audit. | Stream it, say when cut, add the columns, use the filters, audit (and optionally a separate permission) for encrypted queues. |
| Q7 | G | Bulk actions cover the ticked rows of one page only (500); 20,000 failed items mean 40 rounds. | "Select all N that match" and run the action on the server as one job with progress and audit. |
| Q8 | G | Items always newest first; filters are status, text and tag only. | Sortable columns; filters for exception kind, service level, dates and model fields; model fields as columns. |
| Q9 | G | No item history (attempts with runner, run and error; who retried, deferred or changed it). | A History tab from the run and audit records; Last updated and Updated by columns. |
| Q10 | G | Every idle runner in the pool takes items: no cap per queue, no sharing between queues, no time window, no per-item deadline. | Per queue: maximum runners, share weight, optional calendar or window, optional item deadline raising priority. |
| Q11 | U | Delete needs only the participant place, while retry, unlock and validate need consumer; the page shows Validate to people who are then refused. | Delete and purge as their own member right (owners by default); show only the actions the person's place allows. |
| Q12 | U | The queue list runs 2-4 queries per queue every 10 s; item search is `LIKE` over all data text, unescaped. | One grouped count query; search the reference and indexed fields; escape `%` and `_`. |
| Q13 | U | Exceptions are only Business or System with free text; Defer has no reason. | A configurable list of exception and defer reasons (with Other) used in filters, group by and insights. |

## 5. Task inbox

What it is today: To do and Done tabs with forms, approvals and notices from workflows, Document Automation and other
modules; filters for kind, overdue and "taken by me"; group by; administrators can see everyone's tasks. A side panel
with the data, the form, a comment, Take it / Give back, and Approve/Reject, Submit or Mark as read. Escalation
(remind or reassign once when late) and mail/chat approval links exist.

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| Q14 ✓ | D | The SQL limit (500 to do, 300 done) is applied to the whole system before filtering to the person; the top-bar count has no limit, so the two disagree. | Filter by assignee, role and claimer in SQL; page on the server; one query for list and count. |
| Q15 ✓ | D | `complete()` checks the status, then updates by id only, so two people can complete the same task and the workflow is told twice. | Update only while open or taken; refuse when nothing changed ("Someone else finished this task"). |
| Q16 | D | The comment on a form is dropped (saved for approvals only). | Store it for every kind, in the result and the audit; show it on Done and in history. |
| Q17 | D | Cancelled tasks never show (Done asks for completed only); Expired is a label nothing sets. | Show cancelled tasks in Done with who or what cancelled them; drop Expired or implement it. |
| Q18 | G | No reassign, forward or out-of-office delegation from the inbox. | Reassign and Forward (right + reason, audited); delegation with dates to a person or role, marked "delegated from". |
| Q19 | G | No bulk actions. | Tick rows to take, give back, mark read, and approve or reject with one comment where the step allows it. |
| Q20 | G | No priority or "due soon"; fixed sort; search in the browser over a few fields. | Optional priority from the workflow, sortable columns, an "at risk" state, server search over data and references. |
| Q21 | G | The task shows no history (escalated, reminded, reassigned, earlier approvers, comments). | A short timeline in the panel from the audit records. |
| Q22 | U | Anyone with `users.manage` can act on anyone's task; the record does not say it was on someone's behalf. | Its own permission, a reason, "done on behalf of", and steps that forbid it. |
| Q23 | U | Data shows as raw keys and JSON, internal fields included, nothing masked. | Use the form's labels and types; hide internal keys; mask fields marked sensitive. |
| Q24 | U | Taking a shared task is optional; opening it does not reserve it. | Per step "take on open" (default on for shared tasks); show who is looking at it. |

## 6. Runner machines

What it is today: Runners (search, status and pool filters, group by, columns, CSV, refresh 15 s, bulk settings,
update program, maintenance, disable/enable, delete; details with health, sessions, logs, a screen picture) and Runner
pools (owners, users, "least busy online runner", optional auto-scaling module).

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| R15 | D | Delete pool acts at once, no confirm. | Confirm, naming what uses the pool (schedules, triggers, queues); audit with its members. |
| R16 | D | "Online" counts include runners in maintenance or over their limits (the rows say Maintenance or Busy). | Count by the row state; show available / busy / maintenance / offline per pool and in the header. |
| R17 | G | No link from a runner to its runs; no queued count, failures or uptime. | "Runs on this runner", queued count and oldest wait, a 24 h success/failure strip. |
| R18 | G | No health alerts (offline too long, over limit, old version, pool with no free runner). | Health rules with configurable thresholds to the bell, mail or webhook; a "needs attention" filter. |
| R19 | G | A pool routes to its least busy runner at start; if none is online the start fails; a chosen runner is waited for even if it goes offline. | Queue on the pool and bind when a runner is free; distribution choice per pool (least busy, priority order, time-sliced). |
| R20 | U | Pool owners and users are free-text lists; the member list is a flat checkbox list of every runner. | People and role pickers; a searchable runner picker. |
| R21 | U | Health figures freeze while the details dialog is open. | Keep refreshing the open runner. |
| R22 | U | The whole list is loaded and filtered in the browser every 15 s; no sorting. | Page, filter and sort on the server. |
| R23 | U | Disable, enable and update program act without confirm or per-runner results; update program calls once per runner. | One call for all; confirm disable when runs are queued; results per runner. |
| R24 | U | No tests for the page. | Permission gating, status counts, pool dialog. |

## 7. Environment locks

What it is today: a read-only list of the locks held now (name, holder run, runner, since, lease, "passed"), text
search; administrators can release one lock after confirming (audited). Agents take locks through the toolkit;
locks are given back at run end and by a sweep.

| # | Kind | Finding | Recommendation |
|---|---|---|---|
| R25 | D | The list never refreshes by itself. | Refresh every 10-15 s and show when it was read. |
| R26 | G | Runs waiting for a lock are invisible (the runner polls). | Record waiters on the server; show count and list per lock. |
| R27 | G | The holder run is plain text; its state is returned but not shown. | Link the run; show agent and state; flag likely orphaned locks. |
| R28 | G | Only held locks; no free locks, history, filters or bulk release. | A lock catalogue with last holder and comment, filters, time range, multi-select release with a reason. |
| R29 | G | Every lock has one holder; no counted locks or set-up definitions. | Optional definitions with capacity, default lease and wait limit; locks without one work as now. |
| R30 | U | Release asks for no reason; the comment is a tooltip only. | Reason on release (audited); comment as a column. |
| R31 | U | Seeing locks needs `devices.view`. | A `locks.view` permission, given with `devices.view` by default. |

## 8. Across all seven pages (common work, built once)

| # | Finding | Recommendation |
|---|---|---|
| X1 | Folder security after creation is missing in three places (R6, S2, S18). | One folder-scope check for runs, schedules and triggers, with "mine / my folders / all" levels. |
| X2 | Run-as and owner can borrow another person's rights (S1, S17). | One "may run as" grant and owner hand-over rule, checked on save and on every start. |
| X3 | CSV writers differ and are unsafe (R5, Q6). | One shared CSV writer (formula-safe, streamed, filters respected, audited for sensitive data). |
| X4 | Bulk actions report what was asked, not what happened (Q1, R9, R23, S24). | One bulk-result pattern: changed / skipped / refused per item, confirm on destructive actions. |
| X5 | Lists capped or filtered in the browser (R4, R8, R13, R22, Q8, Q14). | Server paging, sorting and filtering on every Run list, kept in the address. |
| X6 | Failures nobody hears about (R11, R18, S8, S15, Q3). | One alert-rule module (failures, waits, runner health, lost starts) to the bell, mail or webhook; its own switch. |
| X7 | Missing links between things (R10, Q4, R17, R27). | Every run links its source (schedule, trigger, queue item, caller) and runner; every item, lock and runner links its runs. |
| X8 | Thin tests on Activity, Runners and Locks (R14, R24). | Permission-gating and list tests for each page. |

## 9. Suggested order

1. **Batch 1, security and lost work** (section 0): X2 (S1, S17), X1 (R6, S2, S18), Q15, Q14, S15, S16, Q3, X3 (R5),
   S3. Server-side mostly; each with tests.
2. **Batch 2, the other defects**: R1-R4, S4-S7, Q1, Q2, Q4-Q6, Q16, Q17, R15, R16, R25, with X4 and X5.
3. **Batch 3, gaps by page**, with X6 (alerts) and X7 (links) built once and used by all.
4. **Batch 4, upgrades.**
Design items (cross-schedule timeline S14, failures by error R10, lock catalogue R28, inbox timeline Q21) go on the
canvas first as options.

## Vendor notes (internal only; never named in the product)

- Automation Anywhere 360: In progress shows the current action and % done; seeing and managing others' runs is scoped by folder (cloud-activity-in-progress); Historical has OR/AND column filters, sorting and CSV (cloud-historical-activity-page); device pools have roles, are refused deletion while in use, and a pool queue runs round-robin or by priority (cloud-my-device-pools, cloud-delete-device-pool, orderof-the-automation-queue); schedules need access to the run-as users and pools, checked on save and at every firing, with "my folders" and "all" levels (cloud-rbac-on-bot-schedules); start and end dates, run once, priority and retries (cloud-schedule-a-bot); queues with multi-column sort, bulk re-process and item fields as columns (cloud-view-queue-actions); approval tasks with requester, assignee and contributor roles (assign-approval-task). All at https://docs.automationanywhere.com/r/automation-360/<topic>.
- Blue Prism 7.5: environment locking panel with held/free filters, multi-select release and "view logs" of the holder (helpSystemManagerLocking); a schedule never overlaps itself, has start and expiry dates and "only on calendar days" (helpSchedulesUI); missed schedules caught up within a set window and starts retried (helpSystemManagerScheduler); calendars = working week + holidays (helpCalendar); queue overview filters and saved views (control-room-work-queues).
- General knowledge: the other main control room has sortable job lists, stop/kill with confirm, links from a job to its schedule or queue item, robot-disconnect alerts, item deadlines and postpone dates, risk levels on queue SLAs, and an action centre with reassign, forward, bulk and priority. A low-code suite has trigger concurrency control and retry policies, resubmit of failed runs, machine groups that bind a machine only when free, and approvals with "delegate while away".
