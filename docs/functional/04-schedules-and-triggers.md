# 04 Schedules and triggers

## What this covers

How agents are started without a person: schedules (every N minutes, daily, weekly, monthly, cron) with time zones and holiday
calendars, and triggers that react to events on a runner, on remote systems polled by One CommandCenter, or through
webhooks. It specifies who a scheduled or triggered run belongs to, which values the agent receives, how failures are
reported, and what happens with overlapping runs and with occurrences missed while One CommandCenter was down.
Triggers that live inside an agent (trigger loops, interrupt rules) are in [document 01](01-agents-and-automation-items.md).

## Contents

1. Schedules
2. Holiday calendars
3. How a schedule fires
4. Overlaps and missed runs
5. Triggers: common rules
6. Trigger kinds
7. Runner triggers
8. One CommandCenter triggers (polled)
9. Webhook triggers
10. Values the agent receives
11. Trigger monitoring and states
12. Studio's local triggers
13. Permissions and audit

## 1. Schedules

A schedule (Run > Schedules) starts the live production version of one agent at set times.

| Field | Rule |
| --- | --- |
| Name | 1-200 characters (default "Schedule") |
| Agent | Must exist and have a live production version; the creator needs folder access **run** |
| Kind | `every` (every N minutes, N ≥ 1), `daily` (at HH:mm), `weekly` (at HH:mm on chosen days `MON`…`SUN`), `monthly` (at HH:mm, on the days of `rule`) or `cron` (the expression in `rule`) |
| Rule | For `monthly` and `cron` only, up to 200 characters; see "Monthly rules" and "Cron expressions" below. A wrong rule, or one that never runs again, is refused (`CR.BAD_SCHEDULE`) with an example |
| Time zone | An IANA name such as `Asia/Kolkata`, `Europe/London` (default `UTC`); an unknown zone is refused (`CR.BAD_SCHEDULE`) |
| Where | A runner, or a runner pool, or neither when a run-as user with a default runner is given |
| Run-as user | Optional; must be enabled; without a runner or pool they need a default runner (`CR.NO_DEFAULT_RUNNER`) |
| Inputs | Fixed input values given to every run |
| Holiday calendar | Optional (section 2) |
| Owner | The person who made it; can be handed to another enabled user |
| Enabled | New schedules are enabled |

Changes after creation: rename, change the holiday calendar, hand to another owner, set or clear the run-as user (a
schedule with no runner of its own must keep a run-as user), enable or disable. Several schedules can be ticked and
enabled, disabled or handed to another owner at once. A schedule's **Run now** starts it at once as the person who
asked, with the schedule's runner, pool, inputs and run-as user (source `schedule:ID`).

The list shows each schedule's agent, where it runs ("default runner of NAME" for run-as schedules), when ("… (time
zone), not on CALENDAR"), owner and run-as user, and next and last run.

## 2. Holiday calendars

- A calendar has a name (letters, digits, spaces, `.`, `_`, `-`, up to 80) and a list of dates (`YYYY-MM-DD`); dates
  are kept sorted and unique.
- On a listed date, in the schedule's own time zone, the schedule does not start its agent. The skip is recorded in the
  audit trail (`schedule.skip_holiday`) and the next run is computed as usual.
- Managing calendars needs `schedules.manage`; seeing them needs `schedules.view`.
- Since gap G34 a calendar also has a **weekend**: the days of the week that are not working days (`MON`..`SUN`;
  `SAT,SUN` when none is stored, `NONE` for none; at least one working day must remain). `PUT /api/calendars/{name}`
  takes `dates` and optionally `weekend` (a list or comma text); a save without `weekend` keeps the calendar's.
  `calendar.save` audits the number of dates, the weekend and, when it changed, the old weekend. The weekend does not
  change when schedules run.
- Running agents read a calendar for the Date and time toolkit's working-day steps (Add working days, Count working
  days, Next / Previous working day, Is working day) through the run-request relay (`call` = `calendar`), as the run's
  user with `schedules.view`; the read is audited as `agent.calendar` and an unknown name gives `CALENDAR.NOT_FOUND`
  (`DATETIME.CALENDAR_NOT_FOUND` on the step). The runner keeps what it read for the rest of the run.

## 3. How a schedule fires

The leading One CommandCenter node checks schedules on its clock. For every enabled schedule whose next run time has come:

1. The next run time is computed first and stored (only one node can claim an occurrence).
2. On a holiday the occurrence is skipped (section 2).
3. When the owner is disabled or deleted, nothing starts; the audit trail records `schedule.fire` as failed ("owner …
   is disabled or deleted").
4. Otherwise a run is started **as requested by the owner**, with the owner's role and permissions, on the schedule's
   runner or pool or the run-as user's default runner. Credentials are checked against the run-as user when there is
   one, otherwise against the owner.
5. If the start is refused (no runner of the pool online, licence, no live version, …), the occurrence is lost and the
   reason is recorded as a failed `schedule.fire`.

Next run times:

| Kind | Next run |
| --- | --- |
| every | The moment the occurrence was handled, plus N minutes (so the interval is measured from when it fired) |
| daily | The next HH:mm in the schedule's time zone after now |
| weekly | The next HH:mm on one of the chosen days, in the time zone |
| monthly | The next HH:mm on a day of the rule, in the time zone |
| cron | The next time the expression names, in the time zone |

A preview of the next times (`POST /api/schedules/preview`, needs `schedules.view`) takes a draft schedule's timing
(`kind`, `every_minutes`, `at_time`, `days`, `rule`, `time_zone`, `holiday_calendar`, optional `count` 1-20, default 5)
and returns `next_runs`, each with `time` (UTC), `local` (in the time zone, with its offset) and `holiday` (skipped by
the calendar). Nothing is stored.

Since 29 Nov 2026:

- **The timing changes in place**: `PUT /api/schedules/{id}` with `kind` (and `every_minutes`, `at_time`, `days`,
  `rule`, `time_zone` as for a new schedule) checks it the same way, works out the next run again (an enabled schedule)
  and audits the old and new timing (`schedule.timing`). The agent and where it runs still change by a copy.
- **Overlaps**: `POST /api/schedules/conflicts` takes a draft's timing with `device_id` or `pool_id`, `bot_path` and its
  own `id` (left out of the comparison) and lists up to 20 times in the next 7 days (`days_ahead` 1-14) when its runs
  would overlap another enabled schedule's on the same runner or pool; each run is taken to last as long as its
  agent's last 20 finished runs on average (10 minutes when it has none). The console warns under **Next runs**.
- **History**: `GET /api/schedules/{id}/history?limit=` (1-200, default 50) lists the runs the schedule started
  (`source` `schedule:<id>`) and, from the audit trail, the times it skipped (holiday, missed time, run still going), a
  start that failed, and timing changes, newest first. **Open** shows it.
- **One run skipped or moved** (step 4 of the pending list): the timing stays as it is; only that run changes.
  - `GET /api/schedules/{id}/upcoming?count=` (1-30, default 10) lists the next runs as they will happen. Each has
    `time`, `local` and `holiday`. A skipped run has `change: "skipped"`. A moved run is listed at its new time with
    `change: "moved"` and `moved_from`. Both carry `change_id`, `reason` and `by`.
  - `POST /api/schedules/{id}/run-changes` takes `change` (`skip` or `move`), `at` (one of the schedule's own next runs,
    within 90 days), `to` for a move (a later time, within 90 days) and an optional `reason` (up to 500 characters).
    With `check: true` nothing is stored; it returns only the other schedules a move would overlap on the same runner or
    pool. The schedule's next run is worked out again. A run can have one change at a time.
  - `DELETE /api/schedules/{id}/run-changes/{change}` undoes a change.
  - A schedule that repeats every few minutes has no single runs to change (`can_change: false`); disable it instead.
  - Changing the timing drops that schedule's run changes (they belonged to the old timing). Once both times of a change
    have passed it is removed; the history keeps it from the audit trail (`schedule.run_skip`, `schedule.run_move`,
    `schedule.run_undo`).
  - A moved run follows the schedule's other rules at its new time: a holiday calendar date still skips it, and the
    rules for missed times and overlapping runs apply.
  - In the console, **Open** a schedule: **Upcoming runs** has **Skip**, **Move…** and **Undo** per run, a **Why** field,
    and a warning when a move would overlap another schedule. The new time is entered in the viewer's own time.

### Monthly rules

Parts separated by `;`, stored the tidy way (for example `days=1,15,last;every=3;start=2026-11`):

| Part | Meaning |
| --- | --- |
| `days=1,15,last` | Days of the month, 1-31, and/or `last` |
| `weekday=first MON` | Or ordinal weekdays: `first`, `second`, `third`, `fourth`, `fifth` or `last` with `MON`…`SUN` (several with commas) |
| `every=3` | Every N months, 1-120 (default 1) |
| `start=2026-11` | The month counting starts from (default: the month the schedule is made; stored when `every` is more than 1) |
| `missing=skip` or `missing=last` | A day the month does not have (31 in April) is skipped (default), or runs on the month's last day |

Skipping a missing day is what UiPath's (Quartz) triggers and Blue Prism's Scheduler do by default; Blue Prism also
offers the last day, which is `missing=last`. A `fifth` weekday is skipped in months with only four.

### Cron expressions

Five fields (`minute hour day-of-month month day-of-week`, Sunday is 0 or 7), or Quartz's six or seven (`second` first
and an optional `year` last, Sunday is 1; one of the two day fields is `?`). Lists, ranges, steps (`*/15`, `5/10`,
`1-5/2`), month and day names, `L`, `L-n`, `nW`, `LW`, `xL` (last weekday x of the month), `x#n` (n-th weekday x) and
`@hourly`, `@daily`, `@weekly`, `@monthly`, `@yearly`. With five fields and both day fields restricted, either
matching is enough (Unix cron). The seconds field must be a single number. A cron rule whose `year` field has passed
has no next run; the schedule stays enabled but does not run again.

### Clock changes

Monthly and cron times are wall-clock times in the schedule's time zone. A time in the hour skipped when clocks go
forward runs as many minutes later as the clocks moved (02:30 becomes 03:30), as for daily and weekly schedules. A
time in the hour repeated when clocks go back runs once, the first time; a cron expression with `*` in the hour field
runs in both copies of that hour. No time runs twice.

Daily and weekly times follow the time zone's clock changes (summer time). Enabling a schedule computes its next run
from that moment; disabling clears it.

## 4. Overlaps and missed runs

| Situation | Behaviour |
| --- | --- |
| The previous run of the same schedule is still queued or running | By default (**When the previous run is still going: Start another run**, `overlap` empty or `allow`) a new run is queued anyway. On a single runner it waits its turn (a runner does one run at a time, by priority then age). With a pool it may start on another idle runner and run alongside. With **Skip this time** (`overlap` = `skip`) no run is started and `schedule.skip_overlap` is recorded; the next time is computed as usual. |
| The runner is offline at the scheduled time | The run is queued on that runner and starts when the runner comes back. |
| A pool has no online runner | The start is refused (`CR.NO_RUNNER`), recorded as a failed `schedule.fire`, and not retried. |
| One CommandCenter was stopped over one or more scheduled times | On restart, a schedule whose time has passed fires **once**; the occurrences in between are not caught up, and the next time is computed from the restart. With **Times missed while One CommandCenter was down: Skip them** (`missed_runs` = `skip`) a time more than 15 minutes in the past is not run at all (`schedule.skip_missed`); the default is **Run once for them** (`missed_runs` empty or `once`). |
| Several One CommandCenter nodes | Only the leading node fires schedules; another node takes over within about 30 seconds if it stops. |

## 5. Triggers: common rules

A trigger (Run > Triggers) starts the live production version of an agent when an event happens.

| Field | Rule |
| --- | --- |
| Name | 1-200 characters |
| Kind | One of the kinds in section 6 |
| Agent | Must exist with a live production version; the creator needs folder access **run** |
| Runner | Required for every kind. Runner kinds watch that machine; for every kind, the runs go to that runner. |
| Run-as user | Optional, enabled user |
| Owner | The creator; the trigger fires with the owner's permissions. Can be handed to another enabled user. |
| Settings | Per kind (sections 7-9). Secrets are always vault references, never values. |

A trigger can be renamed, handed over, given a run-as user, paused, resumed and deleted. Resuming clears the last
error and polls One CommandCenter trigger again soon. Over the API: `POST /api/triggers/{id}/pause` and `/resume`;
`GET /api/triggers` lists triggers with their fire count, last fired time and last error.

## 6. Trigger kinds

| Kind (stored id) | Label | Evaluated by | Windows only |
| --- | --- | --- | --- |
| `file` | File arrives | Runner | No |
| `file_changed` | File changed | Runner | No |
| `file_deleted` | File deleted | Runner | No |
| `folder_created` | Folder created | Runner | No |
| `folder_deleted` | Folder deleted | Runner | No |
| `window_opened` | Window opened | Runner | Yes |
| `window_closed` | Window closed | Runner | Yes |
| `process_started` | Process started | Runner | No |
| `process_stopped` | Process stopped | Runner | No |
| `service_started` | Service started | Runner | Yes |
| `service_stopped` | Service stopped | Runner | Yes |
| `hotkey` | Hotkey pressed | Runner | Yes (needs the Window toolkit) |
| `key_pressed` | Key pressed in a window | Runner | Yes (needs the Window toolkit) |
| `mouse_clicked` | Mouse click on an element or window | Runner | Yes (needs the Window toolkit) |
| `email` | New email (IMAP) | One CommandCenter | No |
| `mail` | New email (any mail account) | One CommandCenter | No |
| `outlook` | New email (Microsoft 365 Outlook) | One CommandCenter | No |
| `servicenow` | ServiceNow record | One CommandCenter | No |
| `http_poll` | Universal poller (HTTP) | One CommandCenter | No |
| `webhook` | Webhook | One CommandCenter, on call | No |

## 7. Runner triggers

The runner receives its triggers with each heartbeat and looks at its machine every 2 seconds. The **first look only
records what is there**; later looks fire for differences, so files present when a trigger starts do not fire.

| Kind | Settings | Fires when |
| --- | --- | --- |
| File arrives | Folder (required), file pattern (default `*`), sub-folders (up to 10 levels) | A new matching file has stopped changing over one more look (an empty file after three looks); a file that disappears before it settles does not fire |
| File changed | As above | A matching file's size or modification time changed and then settled |
| File deleted, Folder deleted | As above | A matching file or folder that was there is gone |
| Folder created | As above | A new matching folder appears |
| Window opened, closed | Title pattern (wildcards, or `re:` and a regular expression) | A matching window appears or disappears |
| Process started, stopped | Process name only, such as `notepad.exe` (no path) | A process of that name starts or stops |
| Service started, stopped | Windows service name as `sc query` shows it | The service reaches running or stopped |
| Hotkey | Up to five keys joined with `+`, such as `CTRL+ALT+F9` | The global hotkey is pressed |
| Key pressed in a window | `key`: one key with any of `CTRL`, `ALT`, `SHIFT`, `WIN`, such as `F9` or `CTRL+ENTER` (letters, digits, space and backspace need `CTRL`, `ALT` or `WIN`); optional `window` (title pattern) and `process`; `debounce_ms` (default 500, 0 to 60,000) | The key goes down with exactly those modifiers while a matching window is in front; held-key repeats and presses within `debounce_ms` of the last firing do not fire. Event: `key`, `window`, `process` |
| Mouse click | `window` (title pattern) and/or `process` (one is required); `button` (`left` default, `right`, `middle`, `any`); optional `element_name` (pattern), `element_type` (such as `Button`), `automation_id`; `debounce_ms` | The button goes down in a matching window (on a matching element, read with UI Automation at the click point). Event: `button`, `window`, `process`, `element_name`, `element_type`, `automation_id` |

Key-press and click triggers use Windows low-level input hooks (no polling). The hook callback only compares the key
code with the configured key (or notes which button went down) and hands off to a worker thread; typed text is never
recorded, buffered, logged or sent, and input injected by programs is ignored. The keys and clicks still reach the
application. On a runner that is not Windows the trigger reports "Key-press and click triggers work on Windows runners
only". The same events are available inside an attended agent through the Trigger Loop iterators
`ooa.triggerloop/key_pressed` and `ooa.triggerloop/mouse_clicked`.

When the runner cannot watch a trigger (folder missing, hotkey taken, kind not supported on that system) it reports the
reason, which shows as the trigger's last error; when it can again, the error clears.

## 8. One CommandCenter triggers (polled)

| Setting | Rule |
| --- | --- |
| Interval | `interval_seconds`, at least 15, default 60, at most 86,400 |
| One at a time | A trigger is never polled twice at once |
| Per poll | At most 50 events fire per poll; the rest fire at the next poll |
| First poll | Only records where things stand (the newest message, record or item), unless the setting `fire_existing` is on, in which case existing items fire too |
| Secrets | Read from the vault as the trigger's owner, who must be a consumer of the vault folder (`VAULT.DENIED` otherwise); every read is audited |
| Network | ServiceNow and universal poller addresses must pass One CommandCenter's outbound address check |
| Poll now | `POST /api/triggers/{id}/poll` checks the trigger at once |

| Kind | Settings |
| --- | --- |
| New email (IMAP) | Host, SSL (default on), port (default 993 with SSL, 143 without), user name, password (vault reference), mail folder (default `INBOX`), optional "from contains" and "subject contains" filters |
| New email (Microsoft 365 Outlook) | **Sign in with Microsoft** (the person creating the trigger signs in at Microsoft with a short code; only they can use that sign-in, and the trigger stops with a clear error if they are no longer an active user), with the mailbox to read (blank: the signed-in account's own); or, under Show advanced settings, your own app (tenant id, client id and client secret vault reference, plus the mailbox) or a Microsoft Graph token (vault reference); mail folder (default `inbox`); optional Graph and sign-in addresses; the same filters. The Microsoft app is One CommandCenter's own, or Settings > E-mail, proxy and SIEM > Microsoft app ID |
| ServiceNow record | Instance URL, table (such as `incident`), optional encoded query; user name and password reference, or a token reference. Fires for new or updated records |
| Universal poller | URL to call, JSON path to the items (default `$`), the id field of each item, optional authorisation (vault reference) and headers (the `Authorization` header is not allowed as a plain header). Fires once per new id; up to 300 recent ids are remembered |

## 9. Webhook triggers

- Creating a webhook trigger returns its address `/api/hooks/{id}` and a secret, shown once and stored as a hash.
- A call with the right secret starts the agent with the request body as `payload`. A wrong secret or unknown trigger is
  refused (`CR.FORBIDDEN`, the attempt is audited as denied); a paused webhook is refused with `CR.TRIGGER_DISABLED`.

## 10. Values the agent receives

The agent receives only the values it declares as inputs:

| Input | Contents |
| --- | --- |
| `trigger_event` | Everything about the event, plus `kind`, `trigger_id`, `trigger_name` and `time` |
| `trigger_file` | The file or folder path (file and folder kinds) |
| `trigger_window` | The window title |
| `trigger_process` | The process name |
| `trigger_service` | The service name |
| `trigger_hotkey` | The key combination |
| `trigger_key` | The configured key combination that was pressed (never typed text) |
| `trigger_click` | The clicked element's name, or the window title when the element has none |
| `trigger_email` | The message (email and Outlook kinds) |
| `trigger_record` | The ServiceNow record |
| `trigger_item` | The polled item |
| `payload` | The webhook request body |

## 11. Trigger monitoring and states

| State | Meaning |
| --- | --- |
| active | Enabled, no error |
| error | Enabled, but the last poll, watch or start failed; the last error is shown |
| paused | Switched off |

The list also shows where each kind is evaluated, whether it is Windows only, the fire count and the time it last
fired. A successful start increases the count and clears the error; a refused start (no live version, licence,
disabled runner …) keeps the error ("Could not start the agent: …").

**Failing triggers are switched off.** With the setting `trigger_max_failures` (0 = never, the default), a trigger
whose last runs all failed that many times in a row is paused, with the reason as its last error ("Switched off after
n failed runs in a row"). The setting `trigger_failure_grace_days` (0-30, default 0) adds a grace period: the trigger
is paused only when the first of those failed runs started at least that many days ago. A trigger that fails often but
only for a short time, for example while a system it reads is down for a day, keeps running. The time is the
`created` time of the first failed run after the last run that did not fail. Both settings are under Settings > Runner
Machines > Runs, triggers and work queues. The pause is in the Audit Trail (`trigger.switched_off`). Every kind of
trigger counts (follow-up B1): a run belongs to a trigger by its source (`trigger:`, `webhook:` and `file:` carry the
trigger's id, so runs from before the trigger history count too) or by the trigger's History (below), which also holds
the runs a mail rule started for it. Runs started by hand or on a schedule for the same agent never count. A firing
whose run could not start is not a failed run; History shows it.

### 11.1 Trigger history (Phase 3.9)

Every time a trigger fires, One CommandCenter keeps one row in `trigger_firings`: the time, the outcome (`started`
with the run id, or `failed` with the error text), and the source (for example `webhook:ID`, `file:ID`, `trigger:ID`
or `mail-rule:RULE-ID`). Every kind passes through the same start, so webhooks, runner triggers, polled triggers,
mail rules and module triggers (Document Automation) are all kept. The event's own data is not kept, as it can hold
personal data; the run keeps its inputs. Calls refused before the start (an unknown webhook or a wrong secret) are in
the Audit Trail only, so bad calls cannot fill the table. A failed start is also audited as `trigger.fire` with result
`failed`.

- `GET /api/triggers/{id}/history?limit&offset&outcome` returns `firings` (newest first, at most 200 a page, 50 by
  default) with the run's status, end time and duration joined, `total` for the filter, and `started`, `failed` and
  `days` for the summary. It needs `triggers.view` and view access to the agent's folder.
- The trigger dialog has two tabs, **Details** and **History**. History lists time, outcome, run (a link to it in Agent
  Activity), run status, duration and problem, with an outcome filter, pages of 50 and the line "Started N · Failed N in
  the last 90 days". In the list, **Times fired** and **Last problem** open the History tab.
- Rows are removed after `trigger_history_retention_days` (default 90, 0-36500, 0 = kept always) with the other
  history, once an hour; deleting a trigger deletes its history; a tenant move carries it with `--with-history`. A run
  removed by its own retention leaves its row with an empty run status.

## 12. Studio's local triggers

OneAgentStudio has its own Triggers panel for development, separate from One CommandCenter's: file arrives in a
folder (with a pattern), schedule (every N minutes or daily at HH:mm), and local webhook (a secret shown once). They
start agents of the workspace only while Studio is running, can be switched on and off, test-run, and show their
recent activity.

## 13. Permissions and audit

| Action | Permission |
| --- | --- |
| See schedules and calendars | `schedules.view` |
| Create, change, enable, disable, delete schedules and calendars; hand over | `schedules.manage` |
| See triggers | `triggers.view` |
| See a trigger's history | `triggers.view` and view access to its agent's folder |
| Create, change, pause, resume, delete triggers | `triggers.manage` |

Audited actions include `schedule.create`, `schedule.update`, `schedule.enable`, `schedule.disable`,
`schedule.bulk_*`, `schedule.delete`, `schedule.fire`, `schedule.skip_holiday`, `schedule.timing`,
`schedule.run_skip`, `schedule.run_move`, `schedule.run_undo`, `calendar.save`, `calendar.delete`,
`trigger.create`, `trigger.update`, `trigger.enable`, `trigger.disable`, `trigger.delete`, `trigger.fire` (denied
webhooks, and starts that failed), and every credential read by a trigger. A runner used by a schedule or trigger cannot be removed, and an
agent used by one cannot be deleted.

## Related documents

- [03 Runs, runners and devices](03-runs-runners-and-devices.md)
- [01 Agents and automation items, section 9](01-agents-and-automation-items.md)
- [07 Vault, credentials and connections](07-vault-credentials-and-connections.md)
- [One CommandCenter and runner, section 5](../user-guide/00-README.md)
