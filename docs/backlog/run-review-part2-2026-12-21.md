# Upgrade review: Run, part 2 (Workflow runs, Agent APIs, Upcoming runs, My apps, One Chat), 21 Dec 2026

Part 1 (docs/backlog/run-review-2026-12-21.md) covered the seven main Run pages. This part covers the other five, plus the
two items part 1 left open. Tags: S security, L lost work or data, D defect, U usability or scale, T tests missing.
Every finding was read in the code (file and line in the working notes); the two S items marked * were checked twice.

## 0. The ones that matter most
- W1*, A1: Workflow runs and Agent APIs check only the global permission, never the folder (the gap fixed for runs,
  schedules and triggers in part 1, X1).
- M1*: anyone who may make apps can use every live app, and its buttons run with the publisher's rights.
- C1*, C2, C3: One Chat approvals start runs for disabled people, never expire, and a plain "yes" confirms whatever is
  pending rather than the card shown.

## 1. Workflow runs
| # | Tag | Finding | Fix |
|---|---|---|---|
| W1 | S | No folder check on list, detail, start, cancel, remind, reassign, skip. | Folder scope on list/detail; folder access on every action; audit refusals. |
| W2 | S | Run data shown unmasked to anyone who may view runs. | Use the task-data labels and masking from Task inbox (Q23). |
| W3 | U | List capped at 300; counts, filter options and "Finished today" worked out from those 300 in the browser. | Server paging, sort, search, filters and SQL counts, kept in the address. |
| W4 | U | Every list call loads every open human task. | Only the tasks of the runs on the page. |
| W5 | L | Cancel takes no reason; Reassign accepts a person or team that does not exist. | Required reason (audit and history); check the target exists. |
| W6 | D | The workflow clock swallows errors: a run that cannot advance stays "running" silently. | Record the error on the run, audit it, raise an alert. |
| W7 | D | Skip and Cancel can race the clock (unguarded update). | Conditional update or the same lock. |
| W8 | U | A failed run cannot be retried. | Retry the failed step / restart with the same data, with a reason. |
| W9 | U | No bulk actions, no CSV; filters not in the address. | As on the part 1 pages. |
| W10 | U | Cancel offered to everyone; the server allows only the starter or operators. | Show it only to them. |
| W11 | T | One happy-path screen test, no server tests. | Permission, paging and race tests. |

## 2. Agent APIs
| # | Tag | Finding | Fix |
|---|---|---|---|
| A1 | S | List, new token, on/off and delete ignore the folder (only create checks it). | Folder scope and folder access on each action. |
| A2 | L | Delete and New token act at once; a new token breaks the caller immediately. | Confirm with a reason; optional overlap where both tokens work. |
| A3 | S | Tokens never expire; no caller address allow-list; no per-API rate limit. | Optional expiry, allow-list and limit. |
| A4 | D | A client retrying after a timeout starts a second run. | Idempotency key returns the first run. |
| A5 | U | Nothing can be changed after creation (a retired runner means a new URL and token). | Change name, runner/pool, wait limit and owner in place. |
| A6 | U | No call history; failures and refused calls are not counted. | History tab (runs, status, duration, caller), link to Agent activity. |
| A7 | D | Calls run as the creator forever; a disabled creator breaks every call. | A changeable owner/run-as; warn before disabling them. |
| A8 | U | Each waiting call polls the database every 250 ms and holds a server thread up to 5 minutes. | Wake on run end; an async-only mode. |
| A9 | U | Audit of delete/toggle holds only the id; no bulk, no CSV, filters not in the address. | Name in the audit; the usual list features. |
| A10 | T | No server test for tokens, switched-off APIs or folder refusals. | Add them. |

## 3. Upcoming runs
| # | Tag | Finding | Fix |
|---|---|---|---|
| U1 | D | One row per schedule (its next run only): "every 5 minutes" shows once in 7 days. | Server lists every run in the range, with skipped, moved and holiday marks. |
| U2 | D* | The menu asks for the analytics permission, the data for the schedules one: people see an error. | Gate the page on viewing schedules. |
| U3 | U | No actions; the link opens the Schedules list, not the schedule. | Skip / move one run with a reason, pause, open the schedule. |
| U4 | U | No runner/pool, priority or run-as columns; no clash view. | Add them, and a link to the Schedules timeline (S14). |
| U5 | U | Trigger-free, but workflow Wait steps are not shown either. | Optionally add workflow waits, marked by source. |
| U6 | U | One query per schedule; no paging, CSV or refresh; filters not in the address. | One joined query, paging, address. |
| U7 | D | Overdue times in the past are listed as upcoming. | Show them apart as missed. |
| U8 | T | No page or server test. | Add them. |

## 4. My apps
| # | Tag | Finding | Fix |
|---|---|---|---|
| M1 | S* | Anyone who may make apps can use every live app; its buttons run with the publisher's rights. | Use = shared with them, or may change the app. |
| M2 | S | The publisher's folder access is checked when saving only, not when a button runs the agent. | Check it at every press. |
| M3 | L | A person's submissions are listed nowhere (runs start as the publisher). | "My submissions" per app (status, outputs), the presser recorded on the run. |
| M4 | L | The result is followed only in the open page; leaving loses it, and after 30 minutes it stays "Working…". | Submissions list and a notice when the run ends. |
| M5 | L | A half-filled form is lost on leaving or reload, without a warning. | Keep a draft per app, or warn. |
| M6 | D | Pressing twice (retry, two tabs) makes two records or runs. | Request id refused when repeated. |
| M7 | D | A disabled publisher breaks the app for everyone. | A named owner that can be changed; warn before disabling. |
| M8 | S | Refused or failed presses are not audited. | Audit them with the reason. |
| M9 | U | Every load reads every app and counts the whole audit table for use counts it does not show. | Server query with search/folder/paging; favourites and recent. |
| M10 | L | App runs are kept forever. | Retention with run retention. |
| M11 | T | Only the list filter is tested. | Tests for M1, M2, M6, M7. |

## 5. One Chat
| # | Tag | Finding | Fix |
|---|---|---|---|
| C1 | S* | Approving a request starts the run even if the requester was disabled since. | Refuse, with the reason. |
| C2 | S | Approval tasks never expire; old inputs run whenever someone approves. | Expiry; check the inputs have not changed. |
| C3 | S | "Yes" (or "ok") confirms whatever is pending, not the card shown (stale tab). | The card sends its own id; a mismatch is refused. |
| C4 | L | When the chat service is down each message starts a new chat; the pending request is lost. | One fallback chat per session; say what was dropped. |
| C5 | L | Chat history grows without limit and fails to save past the column size; the reply is lost. | Roll or cap history; handle the size error. |
| C6 | S | No permission for who may chat. | A chat permission per role and a module switch. |
| C7 | S | Chats kept 8 hours then hard-deleted; what was asked is not in the audit; people cannot delete their own chat. | Retention as a policy; audit action requests; Delete this chat. |
| C8 | U | Every message re-reads every live agent. | Cache the catalogue per person, cleared on deploy or rights change. |
| C9 | U | "Your chats" shows 20, no paging or search. | Server paging and search. |
| C10 | D | Message limits differ (2,000 / 4,000 / none); no per-person limit on runs and approvals started. | One limit; a per-person rate. |
| C11 | T | No tests for C1-C5. | Add them. |

## 6. Left open from part 1
| # | Tag | Finding | Fix |
|---|---|---|---|
| R7b | U | Agent activity still refreshes on timers; running-step progress is worked out per row. | Push changes to open pages (server events), progress stored on the run. |
| X5b | U | Schedules and Triggers lists are filtered and paged in the browser. | Server paging, sort and filters, kept in the address. |

## 7. Suggested order
1. Security: W1, A1, M1, M2, C1, C2, C3, C6, W2, A3, M8.
2. Lost work and defects: W5-W7, A2, A4, A7, M3-M7, C4, C5, U1, U2, U7, C10.
3. Usability and scale: X5b, W3, W4, W8-W10, A5, A6, A8, A9, U3-U6, M9, M10, C7-C9, R7b.
4. Tests with each batch (W11, A10, U8, M11, C11).
