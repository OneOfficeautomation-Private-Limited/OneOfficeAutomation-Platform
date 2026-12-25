# Operator's guide

**Audience:** operators: the people who run agents, keep schedules, triggers and work queues going, watch what
happens and deal with failures. Builders and administrators will find it useful too.

**You need:** an account with the **Agent operator** role (or a custom role with the permissions named below). The
built-in Agent operator may view agents, start and stop runs, see runners, schedules, triggers and shared values, and
work on work queue items. Creating schedules, triggers, work queues and Agent APIs needs the **Agent builder** role
(or `schedules.manage`, `triggers.manage`, `queues.manage`, `apitasks.manage`); runner pools need `pools.manage`.

## Contents

1. [Your working day at a glance](#1-your-working-day-at-a-glance)
2. [Agent activity: what is running and what ran](#2-agent-activity-what-is-running-and-what-ran)
3. [Running an agent: runners, pools and run-as users](#3-running-an-agent-runners-pools-and-run-as-users)
4. [Runners and runner pools from the operator's side](#4-runners-and-runner-pools-from-the-operators-side)
5. [Schedules](#5-schedules)
6. [Triggers](#6-triggers)
7. [Work queues](#7-work-queues)
8. [Workflow and the Task inbox](#8-workflow-and-the-task-inbox)
9. [Agent APIs](#9-agent-apis)
10. Tools for finding and shaping work:
    [process mining](#10a-process-mining-how-a-process-really-runs),
    [communications mining](#10b-communications-mining-what-the-inbox-is-about),
    [data store](#10c-data-store-business-records-and-files-for-agents),
    [apps](#10d-apps-pages-for-business-people) and
    [automation ideas](#10e-automation-ideas-from-suggestion-to-live)
11. [Operational Insights: Overview, Alerts and Operations](#11-operational-insights-overview-alerts-and-operations)
12. [Business: agents, value and dashboards](#12-business-agents-value-and-dashboards)
13. [Handling failures](#13-handling-failures)
14. [Related guides](#related-guides)

## 1. Your working day at a glance

1. Open **Monitor > Overview** (Status and Dashboards) for everything that needs attention in one list. Check
   failed runs, open alerts and runners online. Each figure on Status opens its list already filtered: **Failed**
   opens the runs that failed in the last 24 hours, **Waiting for a person** (shown when some run waits) the runs
   waiting for a task, and **Work items waiting** the queues that have waiting items, most first.
2. Open **Run > Agent activity**: the **In progress** tab shows what runs now and what waits.
3. Look at **Run > Work queues** for items past their service level (a red "overdue" pill).
4. Look at **Run > Triggers** for any trigger whose **Status** is **error**.
5. Deal with failures (section 13), then rerun what needs rerunning.

### Finding things in lists

Every list works the same way: Agent activity, Runner machines, Schedules, Triggers, Work queues and their items, the
Task inbox, Agents, Users, Alerts and the Audit trail.

- **Shared links.** The filters, the tab, the grouping and the page are kept in the page's address, for example
  `#/activity?tab=completed&status=failed&period=24h`. Copy the address to send someone exactly the list you see, or
  bookmark it; a reload opens the list the same way. Changing a filter does not add a step to the browser's **Back**.
  Quick filters typed in a column heading, and the filters of a queue's work items, stay on your screen only.
- **The summary line.** While a filter is set, a line above the list says what it shows, such as "Showing 25 of 340
  runners", and names each filter, such as **Status: Failed**. Click **×** beside a filter to take it off, or
  **Clear all** to take them all off. Column-heading filters show in the same line.
- **Group by.** Above the list on the right, choose what to group by. The rows go under a heading for each value,
  with its count; click a heading to fold or unfold its rows. Lists that load one page at a time (Completed runs, a
  queue's work items, Alerts and the Audit trail) group the page shown and say "on this page".
- **Pages.** Under the list: which rows you see ("1–50 of 340"), **‹** and **›** for the page before and after, and
  **Rows per page** (25, 50 or 100), remembered for each list in this browser.

| List | Group by |
| --- | --- |
| Agent activity | Status, Agent, Folder, Runner, How started, Runner kind |
| Work queues | Folder, Status |
| A queue's work items | Status, Tag, Attempts |
| Runner machines (runners) | Status, Pool, Type |
| Agents | Type, Status, Folder |
| Triggers | Event, Agent, Health |
| Schedules | Status, Agent |
| Task inbox | Kind, Assigned to, Overdue |
| Alerts | Severity, Kind, Status |
| Audit trail | Action, User, Object type |
| Users | Role, Status |

Some addresses worth keeping:

| Address | What it shows |
| --- | --- |
| `#/activity?tab=completed&status=failed&period=24h` | Runs that failed in the last 24 hours |
| `#/activity?status=running` | Runs going now (In progress is the first tab) |
| `#/devices?status=online` | Runners that are online |
| `#/schedules?state=on` | Schedules that are on |
| `#/inbox?mine=1` | Tasks you have taken |
| `#/automation?type=agent` | Agents only, without workflows and forms |

## 2. Agent activity: what is running and what ran

**Run > Agent activity** (needs `runs.view`) has four tabs: **In progress** and **Scheduled**, each with a count,
**Suspended** and **Completed**. The figures above them (**Running now**, **Waiting for a runner**, **Failed in the last 24 hours**,
**Ended in the last 24 hours** and the next scheduled run) open the runs behind them. **Scheduled** (with
`schedules.view`) lists the next run of each schedule, soonest first; tick schedules to **Run now**, **Turn on** or
**Turn off** them. Schedules are made and changed on **Schedules** (section 5).

### The In progress tab

Every queued and running run, and every run waiting for a person, one line each; the list refreshes every 5 seconds.
Columns: **Status** (**Queued**, **Running**, **Paused**, **Stopping**, **Waiting for a person**), **Agent** (with its
version), **Folder**, **Current step** (**Step n of m: action name**, or "Waiting for the runner"), **Waiting for**,
**Runner**, **Runner kind** (under **Columns**), **Started by**, **Run as user** (whose account it runs as; under
**Columns**), **Trigger** (for example **Schedule**), **Queue time** and **Start time**.

A long-running agent that waits for a task in the Task inbox (an approval or a form) cannot carry on until someone does
it, so it shows here as **Waiting for a person** as well as on the **Suspended** tab. **Waiting for** names the task;
click it to open the task in the Task inbox. The line above the list adds "· N waiting for a person", and **Status** has
a **Waiting for a person** choice. Its **⋯** menu has **Stop**, which stops the run and cancels its wait. Runs waiting for
a time, a work item, another run or a callback carry on by themselves and show only on **Suspended**.

**Runner kind** is **Attended**, **Unattended**, **Headless** or **Serverless**: Serverless for a serverless runner,
otherwise the run's mode (Unattended when none was chosen).

With `runs.stop`, tick runs and use these buttons above the list (a run's **⋯** menu also has **Stop**):

| Button | What happens |
| --- | --- |
| **Pause** | The agent pauses after the current step. Its status then shows **Paused**. |
| **Resume** | The paused run carries on. |
| **Stop** | The run stops after the current step; the runner gets the request within seconds. |

When nothing runs you see "Nothing is running or waiting."

### The Suspended tab

Long-running agents stop for a while to wait for something: a time, a task in the Task inbox, a work item, another
run, or another system calling their callback URL (the agent's builder uses the **Long-running agents** toolkit,
[reference](../reference/toolkits/ooa-longrunning.md)). While it waits the run shows as **Suspended** and its runner is
free for other work. When the wait is over (checked every 5 seconds), a **new run** carries on from the step that
waited, with the values the agent had. The run's details (and `GET /api/runs/{id}`) name the run it was resumed from
and the run that carried it on, so you can follow the chain. The work item, workflow or caller of the first run hears
only when the last run of the chain ends.

The tab lists every suspended run you may see: **Agent** (with its version; hover for the run id and step), **Waits
for** (for example "Task task_... to be done" or "A call to its callback URL"), **Since**, **Times out** (or
**Never**), **Started by** and **Runner**. Click a run to open its details.

With `runs.stop`, each line has two buttons, asked first:

| Button | What happens |
| --- | --- |
| **Resume now** | The wait ends at once: a new run carries on from the waiting step, and the step's result says it was resumed by a person. |
| **Stop** | The run is stopped and its wait is cancelled; it will not carry on. **Stop** on a suspended run elsewhere does the same. |

Both are written to the audit trail (`run.resume`, `run.wait_cancel`). A run that cannot carry on (its user was
disabled, its runner removed or disabled, no license) ends **Failed** with `LONGRUN.RESUME_FAILED` and the reason.

### The Completed tab

Runs that ended (completed, failed, stopped) in the chosen period, 25 per page (or as set in **Rows per page**), as one list with the newest first.
Columns: **Status**, **Agent**, **Runner**, **Started by**, **Trigger**, **Start time**, **End time**, **Duration**,
**Healed** and **Error message** (the error code and message, cut short to the room left; hover for the whole text).
**Columns** adds **Folder**, **Runner kind**, **Run as user** and **Steps** (they start hidden so a run fits on one line
at 1366 px). **Healed** shows how many steps found their screen element by a fallback locator instead of the captured
one, for example "2 steps": the run went on, but update the captured objects of that agent before the fallback stops
working too. Runs from runners older than this release show nothing there. Every tab shows how
many runs it holds. Tick
runs and press **Run again**, or choose **Run again** in a run's **⋯** menu.

Filters (above the table):

- a search box (**Search agent, run id, user or error**);
- **Period**: Today, Yesterday, the last 24 hours, 7, 30 or 90 days (90 is the default), this or last month, or
  **Custom…** to pick days and times;
- **Status**: Completed, Failed, Stopped;
- **Agent**;
- **More filters** opens a second row: **Runner**, **Trigger** (Run now, Schedule, Trigger, Work queue, API, Run
  again, AI assistant (MCP)), **Runner kind** (also on In progress), **Healed steps only** and **Started by**.
  The row stays open while one of them is set;
- **Group by**, **Columns**, and **Export CSV** (every run that matches the filters, with every column of the tab,
  shown or not; with runs ticked, **Export selected**).

The line above the list names each filter in use: **×** takes one off, **Clear all** takes them all off (see
[Finding things in lists](#finding-things-in-lists)).

> **Tip.** On **Schedules**, click a schedule's **Last run** to open that run here.

### Run details

Click a run in either list (or a link to a run elsewhere, such as a schedule's **Last run**, or a run id typed in the
top bar's search) to open its details beside the list:

1. The status, "Running for ...", "Finished in ..." or "Ended after ...", and a progress bar with the step running
   now.
2. When the run failed: a red box with the **error code**, the message, **At step** *id*, whether running it again may
   help, **Fix:** a suggested fix, **Why did this fail?** and **Every run that failed this way**.
3. **Agent** (with version), **Runner**, **Started by** (and how), **Queued**, **Started**, **Ended**, **Steps run**,
   **Healed** (when steps healed) and **Run id**.
4. Tabs:
   - **Steps**: a timeline of each step with its duration, retries and error. A step that found its screen element by
     a fallback locator says "healed: found by its ..." and the locator kind; the **Log** has a **Healed** line for it.
     A finished **Run AI agent** step has **Helpful** and **Not helpful** buttons, so you can say whether the AI did a
     good job; the values the step set are kept with your choice, personal data masked. The same buttons sit under the
     AI-written part of **Why did this fail?**.
   - **Log**: every event with its time from the start. Filter with **Everything**, **Errors and retries**, **Log
     messages**, **Variables set**.
   - **Variables**: the last value of each variable. Credentials always show as `****`.
   - **Inputs and outputs**: as JSON. Outputs appear when the run ends.
   - **Trace**: the run as a waterfall: each step as a bar in time, with child agents and an AI agent's tool runs
     under the step that started them and parallel branches inside their step; each line shows its time, status, AI
     tokens and AI cost, with totals above. Click a step's name to open it in **Steps**.
   - **AI calls**: shown when the run made AI model calls: each call's time, purpose, model and connection, tokens in
     and out, cost (from the connection's prices), time taken, what was masked and which tools it asked for. Prompts
     and answers are never stored.
5. Buttons: **Pause**/**Resume** and **Stop** while it runs; **Run again** once it ended; **Download log** at any time;
   **‹ Newer** and **Older ›** open the run above or below in the list.

While a run is active the panel refreshes every two seconds.

**Run again** queues the agent again with the same inputs, using the **live production version** (which may be newer
than the version that ran). A message gives the new run's id; from a run's details, the new run opens.

## 3. Running an agent: runners, pools and run-as users

Agents run from **Build > Agents** (needs `runs.start`). Only agents with a live production version offer **Run…**
in their row's **⋯** menu (or **Run** on the agent's page); a live workflow's page has **Start in Workflow** instead.

1. Choose **Run…**. The **Run <agent>** dialog opens and says which live version it runs.
2. Choose **Run on**: a runner (each shows its status), or a pool, shown as **Pool <name> (least busy runner)**. A
   run sent to a pool goes to its least busy online runner.
3. Fill in the inputs. Each input is a field with its type, and * marks a required one; an empty field uses the
   input's default. True/False inputs are a list; lists, tables and dictionaries are typed as JSON. A **Credential**
   input takes a vault reference such as `finance/erp/password`, never the secret itself.
4. Press **Run**. A message says "Started <agent> (run <id>): follow it in Agent activity."

To run it for several people, choose **Run-as users (each on their default runner)** in **Run on** and tick them: each
gets their own run on their default runner, acting as them, with their own vault values. **Run mode, run window,
priority and result callback** sets the run mode (below), the **Run window** on the runner's screen for this run
(As in Settings, Hidden, Small, Medium or Large; used when Settings let people choose, and never for headless runs), a **Priority on the runner** (Low, Normal, High, Urgent) and a
**Callback URL** that receives the result as JSON when the run ends.

**Run modes in practice:**

- **Unattended** (the default): nobody is at the runner. A message box, prompt or file picker without a timeout fails
  at once with `RUN.NEEDS_PERSON` instead of waiting for ever; one with a timeout still shows and closes by itself.
  Forms fail and AI tool approvals are refused. After the run the runner may lock its screen or sign out
  ([07 Runner guide](07-runner-guide.md)).
- **Attended**: someone sits at the runner; dialogs and forms wait for them.
- **Headless**: no desktop at all. Agents that need the screen are refused when the run starts, and browsers open
  without a window.

**Deploying an agent** therefore means: make sure the version you want is the live production version (see
[15 Publishing](15-publishing-to-command-center.md)), then point runs, schedules, triggers, work queues or Agent APIs
at a runner or a pool. You never copy agent files to runners: the runner receives the live version, the repository
files it lists under `requires.files` (up to 50 MB per run) and any custom toolkit it needs, with every run.

## 4. Runners and runner pools from the operator's side

**Run > Runner machines** (needs `devices.view`) has two tabs, **Runners** and **Runner pools**. A runner is
**online** when it checked in during the last minute; the list refreshes every 15 seconds. The columns shown at first:

| Column | Meaning |
| --- | --- |
| **Status** | Online, Busy (above a CPU or memory limit), Maintenance, Offline or Disabled |
| **Runner** | its name |
| **Runner pools** | the pools it is in |
| **Runner type** | Single-user, Multi-user, Serverless (in One CommandCenter) |
| **Default users** | whose default runner it is |
| **Running** | how many agents it runs now |
| **CPU** | its CPU use |
| **Runner version** | its OneRunner version, with "update available" when a newer program waits |
| **Last seen** | the last heartbeat |

**Columns** adds more, among them **Lifespan** (**Temporary** for runners removed by themselves), **Screen**
(**Unlocked**: usable; **Locked**: screen agents cannot start; **No desktop (service)**: a Windows service), **After a
run** (what it does after unattended runs), **Memory** and **Program** (**Up to date**, **Updating** or **Update
available**).

Click a runner to see its details by topic: **General** (name, status, **Computer**, **Platform**, pools), **Health**
(CPU and memory), **Sessions** (runner type, default users, screen, after a run, **Running now**) and **Logs and
program** (log level, version, program, toolkits). To see its runs, filter **Run > Agent activity** by **Runner**;
to run an agent on it, choose it under **Run on** (section 3).

The **Runner pools** tab lists each pool with its **Description**, **Runners** (a count; hover for their names),
**Online** "n of m", **Owners** and **Users**. With `pools.manage`, **New runner pool** asks for a **Name**,
**Description**, **Owners** (who may change and delete the pool), **Users** (the roles that may send runs to it; empty
means anyone who may start runs) and the runners in the pool; on the **Runners** tab, tick runners and press **Make a
pool** to start one with them. Click a pool (or **Open** in its **⋯** menu) to change it or **Delete pool**; **Show its
runners** lists them on the **Runners** tab. Administrators handle registering, removing and updating runners; see
[07 Runner guide](07-runner-guide.md).

Two settings of a pool decide where its runs go:

- **Share the work**: **Least busy runner first**, or **First free runner in the order below**.
- What happens when no runner is free: **The run waits for the first free runner**, or **The start fails at once**.

**Maintenance…** (in a runner's **⋯** menu, or for ticked runners) keeps a runner from taking new work until you choose
**End maintenance**. Runs going on finish, or stop after their current step. Its pools use their other runners meanwhile.

## 5. Schedules

**Run > Schedules** (needs `schedules.view`; changing needs `schedules.manage`).

### Create a schedule

1. Press **New schedule**.
2. **Name**, and **Agent (live production version)**.
3. **Runner**, **Or a runner pool**.
4. **Run as (credentials are checked against this person)**: leave "(the owner, on the runner chosen here)", or pick a
   person. Tick **Use the run-as user's default runner** to follow that person's default runner instead of the one
   chosen above.
5. **Repeat**: **Every N minutes** (with **Minutes**), **Daily** (with **Time**, such as `08:30`), **Weekly** (with
   the days, Monday to Friday ticked by default), **Monthly** or **Cron expression** (see below). **Next runs** shows
   the next five times in the schedule's time zone as you choose; a time its holiday calendar skips is struck through
   and marked "holiday, skipped", and a wrong rule shows what is wrong with an example.
6. **Time zone** (your browser's, by default) and **Skip the dates of a holiday calendar**.
7. **Inputs (JSON, optional)**, for example `{"region": "EU"}`.
8. **Times missed while One CommandCenter was down**: **Run once for them** (default) or **Skip them** (a time more
   than 15 minutes in the past is not run).
9. **When the previous run is still going**: **Start another run** (default), **Skip this time**, **Keep one run waiting,
   start it after**, or **Stop the previous run, start this one**.
10. Press **Create**. A toast shows the next run time.

**More choices for a schedule:**

- **Repeat** also has **Once, at a time**.
- **First day** and **Last day** limit the dates it runs on.
- **On a day of** a holiday calendar: **Skip the run**, **Skip the run, also on its weekend days**, or move it to the next
  or previous working day.
- **A time counts as missed after (minutes)** replaces One CommandCenter's setting for this schedule.
- **When a run cannot start, try again after (minutes)**, and **Tell the owner when a run cannot start**.
- **Priority of its runs**: above 5 needs permission to manage runner pools.

### Monthly and cron schedules

**Monthly** runs at **Time** on:

- **Days of the month**: click the days (1 to 31) and/or **Last day**; or
- **A weekday of the month**: **Which** (First, Second, Third, Fourth, Fifth or Last) and **Weekday**, such as the
  first Monday or the last Friday.

**Every (months)** repeats every N months (1 to 120), counted from the month the schedule is made. **A day the month
does not have** (31 in April, 29 to 31 in February) is **Skip that month** by default; choose **Run on the month's last day** to run on the 30th or 28th instead. A Fifth weekday is skipped in
months that have only four.

**Cron expression** takes the standard five fields `minute hour day month weekday` (0 or 7 is Sunday), or the six
or seven fields of Quartz-style cron (`second minute hour day month weekday [year]`, 1 is Sunday, with `?` in one
of the day fields). Both understand lists (`1,15`), ranges (`MON-FRI`), steps (`*/15`), names (`JAN`, `MON`), `L`
(last day), `L-3`, `15W` (nearest weekday), `LW`, `6L` / `FRIL` (last Friday) and `6#1` / `FRI#1` (first Friday), and
the shortcuts `@hourly`, `@daily`, `@weekly`, `@monthly` and `@yearly`. With five fields and both day fields given,
either matching is enough, as in Unix cron. The seconds field must be one number: schedules start at most once a
minute. Examples:

| Expression | Runs |
| --- | --- |
| `0 9 * * MON-FRI` | 09:00 on weekdays |
| `*/15 8-18 * * *` | every 15 minutes from 08:00 to 18:45 |
| `0 0 9 ? * MON#1` | 09:00 on the first Monday of the month (Quartz) |
| `0 30 18 L * ?` | 18:30 on the last day of the month (Quartz) |

**Clock changes.** Times follow the schedule's time zone. A time in the hour skipped when clocks go forward runs as
much later (02:30 becomes 03:30), as daily and weekly schedules do; a time in the hour repeated when clocks go back
runs once. Only a cron expression that runs every hour (`*` in the hour field) runs in both copies of that hour.

Holiday calendars, **Times missed while One CommandCenter was down** and **When the previous run is still going**
work for monthly and cron schedules as for the others.

### The list

Columns: **Schedule**, **Agent**, a tick box, **Runner** (a runner, "Pool: ..." or "default runner of ..."),
**When**, **Owner** (and "runs as ..."), **Next run**, **Last run**, **Enabled**. Row buttons: **Run now** (queue a
run at once), **Edit** (name, holiday calendar, owner, run-as user, missed times, previous run still going),
**Disable**/**Enable**, **Delete**. Open a schedule to change when it runs, the agent, where it runs and its inputs in
place, or to read its **History**. **When** also says "skips missed times" or "skips while the previous run is going"
when those options are set.

Several at once: tick schedules, then **Enable selected**, **Disable selected** or **Change owner**.

### Upcoming runs

**Run > Start agents > Upcoming runs** (needs `schedules.view`) lists every run your schedules will start, soonest first:
today, tomorrow, the next 7 or 30 days, or dates you choose (31 days at most).

- A mark shows a run that was **skipped** or **moved** by hand, one that falls on a **holiday**, and one that starts on the
  same runner in the same minute as another.
- **Missed** lists schedules whose time passed without a run, for example while One CommandCenter was stopped.
- **Workflow waits** adds the workflows that go on after a Wait step.
- With `schedules.manage` you can skip or move one run without changing the schedule, or pause the schedule.

**Schedules > Timeline** draws the same runs per runner, for a day or a week.

### Holiday calendars

**Holiday calendars** lists calendars with their number of dates, the next one and the **Weekend**. To add or change
one, type a **Name** and the **Dates** (YYYY-MM-DD, or `*-MM-DD` for the same day every
year; one per line or separated by commas) or use **Add dates from a file** (`.ics` or `.csv`), tick the **Weekend** days
(Saturday and Sunday unless you change them; Friday and Saturday in much of the Middle East; none for teams that work
every day; at least one day of the week must stay a working day) and press **Save calendar**. **Edit** fills the form
with a calendar so you can change it. Saving and deleting need permission to manage schedules and are written to the
Audit trail (`calendar.save` records the number of dates and the weekend, and the old weekend when it changed).

A calendar is used in two places:

- **Schedules** that name it do not start on its dates (in the schedule's time zone). The weekend does not stop a
  schedule; choose the schedule's days for that.
- **Agents** count working days with it. The Date and time toolkit's **Add working days** (a negative number goes
  back), **Count working days**, **Next working day**, **Previous working day** and **Is working day** (a step and a
  condition) take the calendar's name. A working day is one that is neither on the calendar's weekend nor one of its
  dates. The runner reads the calendar from One CommandCenter once per run, as the run's user (who needs permission
  to view schedules); each read is in the Audit trail as `agent.calendar`. A name that does not exist fails the step
  with `DATETIME.CALENDAR_NOT_FOUND`.
- In OneAgentStudio, or any run without One CommandCenter, the same steps take the **holidays** (a list of
  YYYY-MM-DD dates) and the **weekend** (such as `SAT,SUN`, `FRI,SAT` or `NONE`) on the step itself; a calendar name
  there fails with `DATETIME.NO_COMMAND_CENTER`. Holidays given with a calendar are added to its dates, and a weekend
  given with a calendar replaces the calendar's.

### Rules to remember

- Scheduled runs use the **owner's** permissions (or the run-as user's vault access).
- A schedule whose owner is disabled does not run; this is written to the Audit trail. Hand schedules to another
  owner before someone leaves.
- Schedules always run the live production version.

## 6. Triggers

**Run > Triggers** (needs `triggers.view`; changing needs `triggers.manage`) start an agent when something
happens.

### Create a trigger

1. Press **New trigger**. Fill in **Name**, **Agent (live production version)** and **Runner**.
2. Choose the **Event**. The fields change with it and a help line explains what the agent receives.

   **On the runner** (the runner checks its own machine every two seconds):

   | Event | Fields | Agent input |
   | --- | --- | --- |
   | File arrives in a folder, File changed, File deleted, Folder created, Folder deleted | Folder on the runner, File or folder name pattern, Include sub-folders | `trigger_file` |
   | Window opened, Window closed (Windows) | Window title pattern (text, `*` and `?`, or `re:` and a regular expression) | `trigger_window` |
   | Process started, Process stopped | Process name, such as `excel.exe` | `trigger_process` |
   | Service started, Service stopped (Windows) | Windows service name (from `sc query`, not the display name) | `trigger_service` |
   | Hotkey pressed (Windows, signed-in desktop) | Key combination, such as `CTRL+ALT+F9` | `trigger_hotkey` |
   | Key pressed in a window (Windows, signed-in desktop) | Key or combination, such as `F9` or `CTRL+ENTER`; optionally only while a window (title pattern) or program is in front; Ignore repeats within (default 500 ms) | `trigger_key` |
   | Mouse click on an element or window (Windows, signed-in desktop) | Window title pattern or program; Mouse button (`left`, `right`, `middle`, `any`); optionally the element's name, type and automation id; Ignore repeats within | `trigger_click` (the element's name, else the window title) |

   **On One CommandCenter** (checked every interval, 15 seconds or more):

   | Event | Fields | Agent input |
   | --- | --- | --- |
   | New email (IMAP mailbox) | IMAP server, Port, Use SSL/TLS, User name, Password (vault reference), Mailbox folder, From contains, Subject contains, Check every | `trigger_email` |
   | New email (Microsoft 365 Outlook) | Graph access token (vault reference), or tenant id, client id and client secret reference; Mailbox; Mail folder; filters; interval | `trigger_email` |
   | ServiceNow record new or updated | Instance URL, Table, Encoded query, User name and Password (vault reference) or OAuth token reference, interval | `trigger_record` |
   | Universal poller (call a web address) | URL to call (GET), Items JSON path, Id field, Bearer token (vault reference), interval | `trigger_item` |
   | Webhook (HTTP call) | none | `payload` |

   Every agent also receives `trigger_event` with all details, if it declares it.

   The hotkey trigger takes the combination for itself (other programs no longer receive it). The key-press trigger
   only listens: the key still reaches the application, so it suits keys such as `CTRL+ENTER` in one program. To
   pick the element of a click trigger, choose **Mouse click on an element or window** among the triggers of One
   AgentStudio's command list: it captures the control (Ctrl+Shift+C, as Capture does) and opens **Create trigger**
   with the window and element filled in.
3. Passwords and tokens are always vault references such as `mail/imap/password`; the trigger's owner must be a
   consumer of that vault folder.
4. Press **Create**. For a webhook you then see its **URL** and **Secret** (send it in the `X-OOA-Secret` header),
   shown only once.

### Limits on a trigger

Open a trigger to change its event's settings, where it runs and these limits in place. All are optional:

| Setting | What it does |
| --- | --- |
| **Runs at once** | At most this many runs of the trigger at a time. Empty: no limit |
| **Ignore the same event for (minutes)** | A repeat of the same event starts nothing. **Same event means the same** compares the whole event, or one field such as `payload.id` |
| **Gather events for one run (seconds)** | Events that come within this time start one run, which gets them all in its input `events` |
| **Starts runs from** ... **Until** | The hours it may start runs in, in the time zone given |

A trigger can send its runs to a runner, a pool, or the run-as person's default runner. With both a runner and a pool,
the pool takes the run when the runner is off or disabled.

Events that cannot start a run yet are not lost: they are kept under **Waiting to start** and tried again.

**Replace secret** gives a webhook a new secret. The old one stops at once, or works for 1 hour, 24 hours or 7 more days
so the sender can change over.

### Key-press and click triggers: privacy

Security teams usually ask what these triggers can see. The rules, which the runner enforces and the tests check:

- A key-press trigger names **one** key or combination, such as `F9`, `CTRL+ENTER` or `SHIFT+F2`. The runner's hook
  compares each key going down with that one key and lets everything else pass untouched. **Typed text is never
  recorded, buffered, logged or passed to the agent.** The event says only which configured key was pressed, and the
  title and program of the window in front.
- Letters, digits, space and backspace are refused unless held with `CTRL`, `ALT` or `WIN` (`SHIFT+A` is just typing a
  capital), so a trigger cannot be used to count what someone types.
- A click trigger reports the mouse button, the window title and program, and the clicked element's name, type and
  automation id. It never reads screen contents or the value of a field, and gives no name for password fields.
- The key or click still reaches the application; nothing is blocked. Input sent by programs (including agents) is
  ignored, so these triggers only react to the person at the computer.
- Both work on **Windows runners with a signed-in desktop only**. On a Linux runner the trigger shows the error "Key-press
  and click triggers work on Windows runners only" and is not watched.
- They use operating-system input hooks, not polling: no CPU is used while nothing is pressed, and the hook is removed
  when the trigger is paused, deleted or the runner stops.

### Watching triggers

Columns: **Trigger**, **Kind** ("Checked by One CommandCenter" or "Watched on the runner"), **Agent**, **Runner**
(and run-as user), **Details**, **Monitoring** (times fired, when last, the last error) and **Status** (**active**,
**paused** or **error**). Row buttons: **Check now** (server triggers: check at once instead of waiting),
**Pause**/**Resume**, **Edit** (name, owner, run-as user) and **Delete**.

### A trigger's history

Open a trigger and choose the **History** tab, or click its **Times fired** or **Last problem** in the list. Each time
the trigger fired is one line, newest first: **Time**, **Outcome** (**Started**; **Failed** when the agent could not
start; **Held** or **Duplicate** when a limit applied), **Run** (click it to open the run in Agent activity), **Run status**, **Duration** and **Problem** (why it could
not start; hover for the whole text). Above the list, **Outcome** shows only started or only failed firings, and a line
says "Started N · Failed N in the last 90 days". The list shows 50 at a time; **‹** and **›** move between pages.

Every kind of trigger is kept, mail rules and webhooks included. What the event carried (a file name, an email, a
webhook body) is not kept; the run keeps the inputs it was given. Calls refused before they reach the agent, such as a
webhook with a wrong secret, are only in the Audit trail. The history is kept 90 days unless an administrator changes
**Keep trigger history for** in Settings, and it is deleted with the trigger.

> **Tip.** The universal poller only remembers the items present at its first check; it fires for items that appear
> after that.

## 7. Work queues

**Run > Work queues** (needs `queues.view`) hold items such as invoices, tickets or orders that an agent works
one by one on a runner pool, with retries and a service level.

### Set up a queue (`queues.manage`)

1. Optional: **Work item models** > **Create model**: a **Name**, a **Description** and the fields every item has
   (**Add field**), each **Text**, **Number**, **True/false** or **Date**, **Required** or not and **Shown in the
   list**; then **Save model**. While queues using a model have items, it can gain optional fields but not lose or
   change fields.
2. Press **Create work queue**: **Name**, **Description**, **Work item model**, **Agent that works the items**,
   **Runner pool**, **Service level (minutes from added to done)**, **Attempts per item** (1 to 10), **When an item
   fails** (**Wait before trying again**, **Double the wait each time**, **Longest wait**, and **Move items that fail
   for good to** another queue) and **Encrypt item data**.
3. Press **Create work queue** in the dialog.

**Encrypt item data** keeps each item's data encrypted in the database with the credential vault's key (the same
encryption as vault values, re-encrypted when the vault key is changed). People and agents allowed to see the queue
still read the data as usual; turning the switch on or off re-writes the queue's items at once. **Search reference or
data** then finds encrypted items by their reference only.

The agent receives each item in its input `work_item` (a dictionary) and the item's id in `work_item_id`. Its outputs
are kept with the item. A failed item is retried until its attempts are used.

### Add items (`queues.work`)

Open the queue (click its row) and press **Add items**. Paste a JSON list or CSV with a header row, or choose a CSV,
JSON or Excel (`.xlsx`) file (for Excel, name the sheet or leave it empty for the first). A `reference` column names
each item; a `priority` column puts it first. Dates in Excel come as yyyy-mm-dd, with the
time when the cell has one (2027-01-31T14:30:00). Items are checked against the model: required fields, right types, no
unknown fields.

A CSV may separate its columns with commas, semicolons or tabs; the first line decides. A file that would lose data is
refused and the message names the row: more values than columns, a column named twice or not at all, a quotation mark
that is never closed. Items are worked on in the order of the file (priority and near deadlines first).

In a JSON list, an item may also have `_tags` (a list, or tags separated by commas) and `_if_exists` (`error`, `skip`
or `update`). With `_if_exists` the item's `_reference` is unique in the queue: an item with the same reference is
refused (the whole list is then not added), left as it is, or given the new data and tags. Items added without
`_if_exists` may share references, as before.

> **Tip.** Large Excel files travel inside a JSON request, which is limited by **Manage > Settings > General >
> Largest upload** (MB; 25 MB by default). Ask an administrator to raise it, or split the file.

### When a runner stops or the line is cut

- **The runner crashes or its computer restarts:** when it is back, One CommandCenter ends the run it had, and the item
  is tried again on any runner (if it has attempts left). When it does not come back, this happens after 2 minutes.
- **The line is cut:** the agent works on. A run that ends meanwhile keeps its result on the runner and sends it when
  the line is back. After 2 minutes One CommandCenter gives the item to another runner, and stops the first one when it
  is reached again.
- An agent may therefore start on the same item twice. Let it check for work already done where that matters.

### Work the queue

- **Start processing**/**Stop processing** in the row's **⋯** menu (or on the queue's page) switches processing on
  and off. The **Processing** column shows **On** or **Off**.
- The list shows **Waiting** (new items and items waiting to retry), **In progress**, **Succeeded**, **Failed** and
  **Service level**, with the number of items past it in red.
- The queue's page has three tabs: **Work items**, **Details** and **Members**. **Work items** has a chip for each
  status with its count (All, New, In progress, To validate, Waiting to retry, Succeeded, Failed, Deferred) that
  filters the list, a search box (**Search reference or data**), **Filter by tag** (several tags separated by commas
  show items that have all of them) and the items with **Reference** (and its tags), **Data**, **Status**,
  **Attempts**, **Priority**, **Added** and **Result or error**. A failed item shows the kind of its exception:
  **Business** (the item itself is wrong, for example no purchase order; it is not retried) or **System** (something
  around it failed, for example a portal was down; it is retried until its attempts are used).
- Tick items and use **Retry**, **Defer** or **Delete** (items being worked on are kept). **Defer** asks **Until (your
  time)**: after that time processing picks the items up again by itself. Left empty, they wait until someone presses
  **Retry**. The status shows "until <time>" or "until Retry".
- **Unlock** puts ticked items that are stuck in progress back to new, keeping their attempts (also **Unlock** in an
  item's **⋯** menu). An item whose run is still queued or running stays locked: stop the run first.
- **Tags…** adds or removes tags on the ticked items (**Add tags**, **Remove tags**, separated by commas).
- **Change…** sets the **Priority** or some **Data fields** of the ticked items at once (up to 1,000). Leave
  **Priority** empty to keep each item's own. With a work item model, pick a field under **Field** and give its new
  value (a number, true or false, or a date, by the field's type); without a model, type the field name and its value.
  An empty value clears the field. Before you save, the dialog says how many items change and how many in progress
  are skipped, for example "Changes 37 items. 3 in progress are skipped." If one item would break the model, nothing
  is changed and the message names that item. The reference is changed one item at a time, as it may have to be
  unique. The audit trail keeps the count, the priorities and the names of the fields, not their values.
- **Copy to…** and **Move to…** put the ticked items in another queue (**To the queue**) as new items with the same
  data, reference, priority and tags; their attempts start again. Items being worked on stay, and so do items whose
  reference the other queue has already. You need to add items to the other queue (participant or owner when it has
  members).
- **Delete finished items…** (in the queue's **⋯** menu) deletes **Succeeded and failed**, **Succeeded** or **Failed**
  items, optionally only those **Older than** some hours. Items waiting or in progress are never deleted here.
- Unlock, tags, change, copy, move and every delete are recorded in the audit trail, whether a person or an agent did them.
- Click an item (or **Open** in its **⋯** menu) to change its data, reference or priority (the form follows the model)
  and press **Save changes**; while it is in progress you can only look at it.
- **Validate** appears in the **⋯** menu of items **To validate**: the agent was unsure of some fields (marked red with
  their confidence). Correct them and **Approve** (the item goes back to the agent with `validated_fields`, `validated`
  and `validated_by`), or type a reason and **Reject** (the item fails). Both are audited.
- **Export CSV** downloads the items (filtered by status); cells a spreadsheet would read as a formula are made safe.
- **Export definition** (in the queue's **⋯** menu) saves the queue's settings, model, members and waiting items;
  **Import queue** on the list page makes a queue from such a file and lists anything it could not link.
- **Members** (**Change members**): owners manage the queue, participants add and change items, consumers process the
  items (start processing and retry). Without members, roles alone decide. People with `queues.all` see every queue.

### Which items go first, and sharing a pool

In the queue's settings:

- **Share of the pool**: queues on the same pool take turns by share. A queue with 2 starts twice as many items as one
  with 1.
- **Items due within (minutes) go first**: items added with a `_deadline` move ahead when it is near. Empty: priority
  alone decides.
- **Exception reasons** and **Defer reasons**: the lists people and agents choose from when an item fails or is put off,
  so you can filter by reason. **Other…** is always offered.

When a filter finds more items than the page shows, tick the page and use **Select all ... that match** to act on all of
them. An item's **History** shows what happened to it, and **Open run** the run that worked on it. An item that was moved
to another queue after failing has **Move back to ...** once it is corrected there.

### Agents that work a queue themselves

Besides processing (one run per item), an agent can use the **Work queues** commands (toolkit `ooa.workload`) on a
queue here: tick **central** in the command (under More options) and give the queue's name. This works for runs
started from One CommandCenter; the runner passes each command on, and it runs as the person the run belongs to, with
their permissions and queue membership. **Get next item** (with **tags** and **wait_seconds**), **Mark completed**,
**Mark failed** (with **kind** business or system), **Defer item**, **Add work item** (with **reference** and
**if_exists**), **Tag work item**, **Unlock work item**, **Delete work items**, **Copy work items** and **Move work
items** behave as for a queue in the agent's own workspace. A central queue uses its own **Attempts per item**. When
an agent started by processing marks its own item, that mark stays when its run ends.

## 8. Workflow and the Task inbox

Workflows are designed in OneAgentStudio (Build). **Run > Workflow runs** (needs `runs.view`) lists the runs with
**Status**, **Reference**, **Workflow**, **Now at** (the step), **Waiting on** (the people, runner, agent, time or
branches), **Start time** and **Due** (**Late** in red). The counts **Waiting on a person**, **Late**, **Finished
today** and **Failed** filter the list.

To start one (`runs.start`): press **Start a workflow**, choose the **Workflow (live production version)**, fill in
its start form (or **Starting data (JSON, optional)**), optionally a **Reference** such as `PO-2026-0042` to find the
request again, and press **Start**.

Click a run to monitor it: its **Steps** (done, now with who has it, failed, skipped, to come; a parallel step's
branches inside), the **Diagram** coloured the same way, the **History** of events, **People's tasks** with their due
times, and the **Data**. With `runs.stop`: **Remind** tells the people again, **Reassign…** gives the open task to
someone else, **Skip step…** goes on without it (with a reason), and **Cancel run…** stops it (with a reason); each is
recorded in the history and the audit trail.

**When a run failed**, **Retry failed step…** goes back to that step and carries on with the run's data, and **Restart
with same data…** starts a new run from the beginning. Both ask for a reason. **Stuck** counts the runs the server could
not move on.

Tick several runs to remind people, reassign their tasks or cancel them together. **Export CSV** saves the runs that
match the filters. You see the runs of workflows in folders you may see, with sensitive fields masked.

People's steps arrive in **Run > Task inbox** (tabs **To do** and **Done**). Administrators can tick
**Everyone's tasks** to see who is holding what. Each task can be taken (**Take it**), given back (**Give back**),
filled in and submitted, approved or rejected, or marked as read. See [14 Business users](14-business-users.md).

## 9. Agent APIs

**Run > Start agents > Agent APIs** (needs `apitasks.manage`, and Run on the agent's folder) put an agent behind its own
web address and token for other systems.

1. Press **Create Agent API**. Choose a name, a live agent and where it runs: a runner, a runner pool, or One
   CommandCenter itself (**serverless**), for agents that only call web services and work on data. A serverless run lasts
   at most 5 minutes unless an administrator allows longer.
2. Choose how long a caller waits for the result.
3. Create it. Copy the address, the **token** (shown once) and the example call.

Callers send `POST` with `X-OOA-Task-Token` (or `Authorization: Bearer`) and `{"inputs": {...}}`. They get 200 with
`{status, run_id, outputs, error}` when the run finished in time, or 202 and then ask `GET .../runs/<run_id>`. A caller
that does not want to wait sends `Prefer: respond-async`.

**A call that is sent twice.** With an `Idempotency-Key` header, a repeated call with the same key gets the first call's
run for 24 hours, instead of starting a second one.

**Owner.** Calls run as the API's owner, with that person's permissions. Change the owner when someone leaves: a disabled
owner stops every call.

**Limits.** A token can expire on a date. Calls can be allowed only from some addresses, such as `203.0.113.7` or
`10.1.0.0/16`, and limited to a number a minute.

**New token** makes a new token and shows it once. The old one stops at once, or keeps working for the time you choose so
the caller can change over.

**History** lists every call for 90 days: when, from which address, the run it started and how it ended, or why it was
refused. The list also counts **Calls** and **Refused**.

## 10a. Process mining: how a process really runs

Before automating a process, find out how it really runs. Most systems keep an event log: one row per thing that
happened, with the case (order, ticket, invoice), the activity and the time. Export it to CSV (or read it into a table)
and use the **Process mining** toolkit in an agent:

- **Discover process** lists the activities, the **variants** (the paths cases take, the commonest first, with their
  share and average duration), the **flows** (which activity follows which, how often and the average wait between
  them), where cases start and end, case durations (average, median, 90th percentile, longest) and a **diagram** as a
  Mermaid flowchart. Paste the diagram into a Markdown file or any Mermaid viewer.
- **Check conformance** compares every case with the flow you expect: which activity may follow which, and where a
  case may start and end. It gives the share of cases that follow it (**fitness**) and each deviation, such as
  "Create order followed by Ship" when an order shipped without approval.

Times may be ISO times or `yyyy-MM-dd HH:mm[:ss]` (also with day first); the column names are settings (`case`,
`activity` and `time` at first). Long waits between two activities and frequent rework loops are good places to start
automating.

## 10b. Communications mining: what the inbox is about

When a shared mailbox or ticket queue gets hundreds of messages a day, find out what they are about before deciding
what to automate. Read the messages into a table (E-mail: Get messages, a ticketing toolkit, or a CSV export) and use
the **Communications mining** toolkit:

- **Discover topics** groups the messages by the words they use and lists each topic with its top words, how many
  messages it has and three typical examples. Quoted replies and signatures are left out. It runs on the runner with no
  AI service, so the mail stays inside the company, and a rerun on the same messages gives the same topics.
- **Route messages** gives each message the queue whose keywords or phrases it matches best (matches in the subject
  count double, and "invoice" also matches "invoices"). Messages that match no queue go to a default queue. Discover
  topics gives a first set of rules: rename its labels to your queues and adjust the words. Then add the routed rows to
  work queues with Work queues: Add work items from table.

For messages that keywords cannot sort, use Generative AI: Classify on the default queue's messages.

## 10c. Data store: business records and files for agents

**Manage > Data store** keeps business data that agents read and write while they run, in One CommandCenter's database
and data folder, so nothing extra has to be installed.

- **Entities** are tables of records, such as suppliers, open cases or a price list. An administrator (Define data
  store entities and buckets) makes an entity and its fields: text, number, yes/no, date (yyyy-MM-dd) or a choice from a
  list, each required or not and unique or not. Records are checked against the fields every time they are saved, by an
  agent or by a person here. People with Change data store records and files add, change and delete records on the
  entity's page; everyone with See the data store can look and search.
- **Storage buckets** are named file areas. Agents upload, download, list and delete files while they run (repository
  files, by contrast, are read-only to runs). Each bucket sets its largest file (25 MB at first, up to 200 MB). Files
  can be uploaded and downloaded here too.
- **Folder**: an entity or bucket with a folder is only for agents in that folder or below it; leave it empty for every
  agent. A run that is not allowed gets CR.FORBIDDEN.

Agents use the **Data store** toolkit: Create, Update, Get, Query and Delete record (Query takes filters such as
`[{"field": "limit", "op": ">", "value": 1000}]`, a sort field and a page), and Upload, Download, List and Delete file.
In Studio without One CommandCenter, the same steps use the work folder (data-store/ and buckets/), so an agent can be
tried before it is published. Changes people make here are in the audit trail; records show who changed them last,
an agent's changes as "agent:<agent> for <person>".

## 10d. Apps: pages for business people

**Build > Apps** makes simple apps that people use in the browser without Studio (needs `apps.manage`: agent builders and
administrators). The people an app is shared with open it in **Run > My apps**.

### Make an app

1. Press **Create app** and choose what to start from: a blank app, a data store entity, an agent's inputs, a Document
   Automation process or a template.
2. The builder has three parts. On the left are the pages and the parts you can add: drag one onto the page, or click it.
   In the middle is the page as its users see it, at computer or phone width. On the right are the settings of the part
   you chose, the page and the app. **Undo** and **Redo** work throughout.
3. Press **Save draft** as you go. People keep using the published version.
4. **Preview** opens the draft as its users see it. Its buttons really run.
5. Press **Publish…**, with a note about what changed. This makes the next version.

**Versions…** compares two versions and restores an earlier one. **Discard draft…** goes back to the live version.
**Copy…** makes a new app from an existing one. **Export** and **Import app…** carry an app to another One CommandCenter,
where it arrives as a draft. **Usage…** shows how much an app is used.

### What an app is made of

- **Heading** and **Text**.
- **Field**: text, long text, number, date, yes/no, one or several choices, e-mail address, phone number, amount of money,
  a choice from a data store entity, a person, a file upload, a hidden, read-only or calculated value. Use a field's
  value elsewhere as `{name}`; a calculated value takes a formula such as `{quantity} * {price}`.
- **Checks** on a field: a default, the lowest and highest value, the shortest and longest text, or a pattern with its own
  message. **Conditions** show it, or make it required, only when another field has some value.
- **Records**: a list of a data store entity, with search, sorting, pages, CSV export and buttons in its rows.
- **Result**: the message and outputs of the last button pressed.
- **Button**: does one of these, and can ask a question first:

| Action | What it does |
| --- | --- |
| **Run an agent** | Its inputs come from the fields, such as `{"customer": "{customer}"}`. The app follows the run and shows its outputs |
| **Start a workflow** | Starts a live workflow with the fields as its data |
| **Send a document to a Document Automation process** | Sends a file uploaded in this app |
| **Add**, **change** or **delete a data store record** | Works on an entity's records |
| **Add a work item** | Puts an item in a work queue |
| **Answer a Task inbox task** | As the person who pressed the button, never as the app's owner |
| **Open a page**, **Open a link** | Goes to another page of the app, or opens an address in a new tab |

### Who may use it, and whose rights it has

**Who may use it** takes people, teams and roles; with nobody chosen, everyone signed in may. **Who may change it** does
the same for editing; with nobody chosen, every app maker may. Administrators may always change an app.

**Owner…** names the person whose rights the app uses. Without an owner it is the person who published it last.

**Rights.** An app acts with its owner's rights, checked every time a button is pressed;
publishing checks they may run its agents (with a production version), change its entities and work its queues. The
browser sends only which button was pressed and the field values; what the button does is kept in One CommandCenter.
If the owner's account is switched off, the app stops working until it has a new owner.

**Audit.** Every button press, refused ones included, is recorded as `app:<name> for <person>`,
and runs started from an app have the source `app:<id>`; only the person who started a run follows it in the app.

### Apps inside other sites (embed links)

An app can be shown inside another site, so people use it where they work: a Salesforce or ServiceNow record page, a
Teams tab, an intranet page. In **Build > Apps**, an app's menu > **Embed links…** makes a link and names the sites
that may show it (https:// addresses, `*.` for every subdomain, up to 10). The link looks like
`https://<One CommandCenter>/embed/emb_...#k=ooae_...` and is shown once; copy it then.

- **No sign-in**: whoever has the link can use that one app (nothing else), with the publisher's rights as for any use
  of the app. Make a link only for what the people of that site may do, and remove it in Embed links to stop it.
- **The key** is the part after `#`. Browsers never send it to servers or in Referer headers; the page sends it with
  each of its calls. One CommandCenter keeps only its hash.
- **Framing**: only the sites named may frame the page; the console itself still cannot be framed.
- **Fields from the site**: add them to the link's query, before the `#`, to fill the app's fields, such as
  `.../embed/emb_123?caller={!Contact.Phone}#k=...` in a Salesforce Visualforce page or Lightning web tab, or a
  ServiceNow UI page's iframe with `?ticket=${current.number}`.
- **Teams**: right after making the link, **Teams app package** downloads a zip (manifest and icons) whose personal tab
  shows the app. Upload it in Teams admin (Manage apps > Upload) or in Teams (Apps > Manage your apps > Upload).
  One CommandCenter must be reachable over https:// for Teams.
- The IP allow list (Settings) applies to embedded apps too: allow the addresses of the people who will use them.
- Each press is audited as `app:<name> for embed:<link name>`, and the link list shows when each link was last used.

## 10e. Automation ideas: from suggestion to live

**Build > Ideas** takes a suggestion through assessment, building and testing until it is live, and retires it at the end.
How to suggest, vote and comment is in [14 Business users](14-business-users.md#7-suggest-a-process-to-automate). This
section is for the people who work on ideas.

### Find what is yours

The stages are on the left, grouped **Intake**, **Delivery**, **Testing**, **Live** and **Closed**, each with its number
of ideas and how many are late. Pick a stage to see its ideas with filters that suit it, **All stages** for the board, or
**Assigned to me**. **Save as view** keeps a set of filters, and the address in the browser can be sent as a link. Tick
several ideas to move or reassign them together (200 at most). **Export CSV** saves the ideas shown.

### Move an idea

Open the idea. The buttons at the top are only those you may use now:

| Action | What it does |
| --- | --- |
| **Move to ...** | Goes to the next stage, when this stage's checks are met |
| **Send back to ...** | Returns it to an earlier stage |
| **Reject…**, **Put on hold…**, **Withdraw…** | Closes it. **Resume in ...** takes an idea off hold, to the stage it was in |
| **Reassign…** | Gives it to a person, team or role; left empty, it goes back to the stage's team |
| **Decommission…** | Retires a live automation. Its savings stop from that day; retire or delete the agent yourself if it should no longer run |
| **Reopen in ...** | Brings back a rejected or withdrawn idea |

Sending back, rejecting, holding, withdrawing, decommissioning and reopening need a reason. It is kept in the idea's
**History** and told to the people involved.

### Assess it

Mark the **Assessment** questions from 1 to 5 and choose the **Complexity to build**. The **score** (0 to 100) combines
how automatable the process is, its benefit and how easy it is to build; the card beside it shows each part and what is
still to mark. An idea must be scored before it leaves **Assessing**. **Team notes** are seen by the automation team only.

Name a **Business owner** and a **Builder** under **Delivery**. The builder gets the idea when it reaches **Building**, and
the business owner when it reaches **UAT**.

### Build it

**More actions > Start building** makes an agent from the idea and links it. You can also link an agent that exists.
An idea needs its agent linked before it leaves **Building**.

### Test and sign off

- **SIT** (system integration testing): press **Record test round…**, choose **Passed** or **Failed**, and give the number
  of tests passed and failed. A failed round needs a line on what failed. The idea can move to UAT once a round passed.
- **UAT** (user acceptance testing): the business owner presses **Sign off…** and answers whether it does what the
  business needs. The idea can go live once it is signed off.

Put screenshots and test evidence in the idea's **Files**. The person who built the agent cannot sign it off, and nobody
approves their own idea.

### Stage dates and the report

**Stage dates** shows for each stage the actual dates and the planned ones, with late stages marked in red. Planned dates
are filled in when the idea is approved, from each stage's time limit. **Change planned dates…** changes them; once dates
are planned, a change needs a reason.

**Report** shows for each stage how many ideas it has and how many are late, their hours and value a year, the average
days spent there against the limit, how often ideas were sent back and how many test rounds passed. Below it, each live
automation has its expected hours next to those saved in the last 30 days.

The stages, moves, checks, scoring and who may do what are set in
[Workflow settings](06-administrators-guide.md#automation-ideas-the-workflow-settings).

## 11. Operational Insights: Overview, Alerts and Operations

The **Operational Insights** section of the menu has four pages. **Operations** looks at how the work ran; **Business**
(section 12) looks at what the work is worth.

| Page | Tabs | What it tells you | You need |
| --- | --- | --- | --- |
| **Overview** | | How things stand now, and what needs attention | `analytics.view` |
| **Alerts** | **Alerts**, **Rules** | Alerts raised by rules that watch runs, runners, work queues and AI budgets | `analytics.view`; rules need `alerts.manage` |
| **Operations** | **Agents**, **Runners**, **Work queues**, **Audit**, **AI usage ↗** | How agents, runners and queues worked over a period, and who did what | `analytics.view`; **Work queues** also `queues.view`; **Audit** and **AI usage** `audit.view` |
| **Business** | **Agents**, **Value**, **Dashboards** | The values agents return, the work they saved, your own dashboards | `analytics.view` |

You only see the tabs your role allows. The open tab is part of the page's address (for example
`#/operations?tab=runners`), so you can bookmark a tab or send a link to it, and the browser's Back button returns to
the tab you came from. The pages that used to stand on their own are now tabs: **Runner capacity** is
**Operations > Runners**, **Work queue insights** is **Operations > Work queues**, and **Value** and **Dashboards** are
under **Business**. Old links and bookmarks still work and open the new tab.

Every page has an **i** after its title that opens help on each figure and button.

### Overview

**Overview** shows on one screen, for the last **24 hours** or **7 days**: open alerts, runs going on and waiting, the
share of finished runs that completed, failed runs, runners online, work queue items waiting and overdue, AI tokens used
this month and hours saved. **Needs attention** lists everything to look at: open alerts, why runs failed (each error
with its runs and agents), runners that are offline, out of service, over their CPU or memory limit or on an old
OneRunner, and queues with overdue items. Click any figure, error or row to open the page behind it, already filtered.
The page refreshes every 30 seconds.

### Alerts

An **alert rule** watches one thing and tells people when it happens: in the **bell** (in their **Task inbox** when an
administrator switched the bell's list off), by e-mail, in a
**Microsoft Teams** channel, or by a webhook (for example to Slack). For Teams, keep the channel's Teams Workflows (or
incoming webhook) address in the vault and give its reference, such as `ops/teams-alerts/url`; each alert arrives as a card.

| Watch for | Clears |
| --- | --- |
| A run fails | When someone acknowledges it |
| Too many runs fail (a share of finished runs over a time) | When the share drops again |
| A run takes too long | When the run ends |
| A runner stops reporting | When the runner reports again |
| Work queue items are overdue | When no item is overdue |
| An AI budget is nearly used | The next month |
| An agent raises an alert (its **Raise alert** step) | When someone acknowledges it |
| A schedule did not run (skipped, or could not start; not on holidays) | When someone acknowledges it |
| A run waits too long to start | When the run starts |
| A runner runs an older version | When the runner is updated |
| A runner pool has no free runner | When one of its runners is back |
| Trigger events could not start | When none is left waiting |
| A work queue cannot start its agent | When its agent starts |

An alert about a state, such as a silent runner, clears only after the state has been gone for three checks in a row
(administrators can change this), so a state that comes and goes stays one alert.

**Notify me** (anyone, for themselves): in **Agents**, an agent's menu has **Notify me…**: choose to be told when a run
fails, succeeds or either. In **Activity**, a running run's menu has **Notify me when it ends**: you are told once, then
that notice goes. Notices arrive in your **bell**; the agent's **Notify me…** lists yours with **Remove**.

An agent can raise an alert itself with the **Jobs and alerts** toolkit's **Raise alert** step: a message, Warning or
Critical, and what it is about. It goes to the people of the rules of kind **An agent raises an alert** (for every
agent or that one); with no such rule it is only listed under Alerts. A run raises at most 20 alerts. The same
toolkit's **Get job**, **List jobs** and **Stop job** let an agent see and stop other runs, with the permissions of the
user the agent runs as.

To make a rule (needs `alerts.manage`):

1. Press **New alert rule**. Give a **Name** and choose **Watch for**.
2. In **In**, choose the agent, runner, work queue or model connection to watch, or leave it at any.
3. Change the limit if you like (for example **Running longer than (minutes)**), and choose the **Severity**:
   **Warning** or **Critical**.
4. Fill in who to tell: **People** (`role:NAME` or `user:NAME`), **E-mail addresses**, **Microsoft Teams** and a **Webhook
   address**. People who may not see the agent are left out, and outside addresses get a notice without details.
5. Press **Preview** to see what the rule would match now, then save it. Use **Send a test** in the rule's **⋯** menu to check the people and addresses get it.

**Fewer interruptions, and nobody overlooked** (in the rule):

- **Quiet from**, **Quiet to** and **Quiet days**: alerts are still raised and listed, but nobody is told.
- **Snooze 1 hour** or **Snooze 8 hours** in a rule's **⋯** menu does the same for a while; **Wake** ends it. Alerts still
  open when the snooze ends are told then.
- **Escalate after (minutes not acknowledged)** and **Escalate to**: an alert nobody acknowledges in that time goes once
  to a second list of people.

A **webhook** is signed (`X-OOA-Signature`) with a secret shown once, so the receiver can check where it came from. Its
address is kept in the vault and is not shown again.

On the **Alerts** tab, tick open alerts and press **Acknowledge** to show that it is handled (needs `alerts.acknowledge`
or `alerts.manage`). An alert's **⋯** menu has **Acknowledge with a comment…**, **Undo acknowledge**, **I'm on it** and
**History**. Filter by status, severity or rule, and save the list with **Export CSV**. A new rule only counts what happens after it is made.

**The bell** in the top bar lists your notifications: every alert about something you may see, failed runs of the
agents you may see, and runners that stop reporting (if you manage runners; the notice clears itself when the runner is
back). The number is what you have not read. **Needs attention** shows only critical ones and errors, **Acknowledge**
acknowledges an alert in place, and **See all alerts** opens this page. The bell's **cog** chooses which events reach you,
in the app or by e-mail ([14 Business users](14-business-users.md#the-bell-and-choosing-what-you-are-told)). Read state is your own: marking a notification
read does not change it for anyone else. Administrators switch notifications on or off and set how long they are kept
(30 days at first) in **Settings**.

Alerts can also reach other systems as they happen: an administrator subscribes a receiver to `alert.raised`, run,
work-item and runner events, or run log lines in **Manage > Event subscriptions** (see the
[Administrator's guide](06-administrators-guide.md#event-subscriptions-events-and-run-logs-to-other-systems)).

### Operations > Agents: how agents ran

**Agents** summarises a period, from the last 24 hours to the last year, for **All agents** or one, **All runners**
or one, and runs **Started any way** or one way (schedule, trigger, work queue and so on):

- the figures, in this order: **Runs**, succeeded (with the success rate), in progress or waiting, failed and stopped,
  the average run time and **95% of runs finish within**, each compared with the period of the same length just before;
- how long runs take (a distribution) and runs by week, split by how they ended;
- **When runs start**: a grid of weekdays and hours in your time zone; darker means more runs, and hours with failed
  runs are outlined;
- **Why runs failed**, **Agents that fail most**, **Agents run most** and the agents that take longest, with their most
  common errors;
- **Runners** and **How runs were started**.

Click a figure or an error to see those runs in **Agent activity**. Each list has a **CSV** button; **Run history
CSV** downloads every run of the period with the filters you chose. Click an agent's name for its **Statistics**:
its errors, runners and the **variable profile** (for each output, how often it had a value, its most common values
and, for numbers, the range and the average). Only agents you may see are counted.

### Operations > Runners

**Runners** shows, for the last 24 hours to 90 days, how much of your runners' time agents use and how long runs wait
for a runner:

- runners **Online now** and **Offline now**, and the **Schedules on** with the next one to run;
- the share of runner time in use (never above 100% for a runner), busy hours (also as full-time people working 40 hours a week), runs waiting for a
  runner now, and how long runs waited to start;
- each runner with its state, pools, succeeded and failed runs, last run, most common error, busy time, average wait and
  its CPU and memory now (on a laptop screen the table shows seven columns; **Pools**, **Succeeded**, **Busy**,
  **Average wait**, **CPU** and **Memory** appear on screens wider than 1440 px);
- the most common errors on runners, a grid of when runners are busy, and busy hours per day.

When runners are busy 80% of the time or more, or runs wait 10 minutes or longer, the page suggests adding a runner or
moving schedules to quieter hours. A runner's **⋯** menu opens it on **Runner machines** or shows its runs.

### Operations > Work queues

**Work queues** (also needs `queues.view`; only the queues you may see) shows, for the last 24 hours to 30 days, items
waiting, overdue and at risk (waiting more than three quarters of the queue's target time), and per queue: the oldest
waiting item, the shares completed and done in time, items an hour, handling time and wait, and the **Runners** needed
to clear what waits in time next to the runners in its pool. Advice appears when processing is off while items wait,
when a queue needs more runners than its pool has, or when items are overdue. Click a row for items added and finished
per day and why items failed; **Open the queue** opens it in **Work queues**.

### Operations > Audit

**Audit** (needs `audit.view`) shows who did what over a period: the audit entries, the people who acted, sign-ins and
failed sign-ins, actions not done (failed or refused) and the busiest day; entries by activity, by who and by result,
and per day; and the latest 20 actions that failed or were refused. Click a bar to filter the page by it (**Who**,
**Activity**, **Result**). **Open in Audit trail** opens the Audit trail with the same filters, to read each record or
export them.

### Operations > AI usage

**AI usage ↗** opens **Monitor > AI governance**: every AI call, its tokens and cost, by model and by agent
([06 Administrator's guide](06-administrators-guide.md#15-ai-model-connections-prompt-skills-and-ai-governance)).

## 12. Business: agents, value and dashboards

### Business > Agents: each agent's own dashboard

A builder can mark an output of an agent as **Business figure (KPI)** in OneAgentStudio, but every value an agent's
runs return (its outputs) can be looked at here.

1. Open **Monitor > Business**. The **Agents** tab lists every agent whose runs returned values in the
   period, KPI-marked ones first. Choose the period, or search for an agent or a value.
2. Click an agent. Its page has three tabs:
   - **Dashboard**: made for you from its values: runs that returned values, the total of each number value, the first
     one per day, how its runs ended, and each run's values (the latest 20; click a run to open it).
   - **Data profile**: for each value, its kind (number, text, yes/no, list, record or mixed), how many runs returned
     it, the smallest, largest, average and total, how many different values there were and the ten most common.
   - **Compare**: this agent next to another agent in the same period, or next to itself in the period before.
3. To keep the dashboard and change it, press **Make my own copy** (needs `insights.design`). It is saved under
   **Business > Dashboards** as one of yours, with widgets over the agent's outputs.

**Open in Automation** opens the agent in the repository.

### Business > Value: the work your agents saved

**Value** shows the manual work the agents' successful runs saved: **hours** (each successful run times its agent's
minutes saved), **money** (hours times the cost of an hour of the manual work, set by an administrator in **Settings**
with the currency) and **full-time people** (40 hours a week), each compared with the period before. Choose the
period: the last 7, 30 or 90 days, the last year, or **This year** (from 1 January).

Below the figures, three tabs:

| Tab | One line per | Shows |
| --- | --- | --- |
| **By agent** | Agent | Runs, **Minutes a run**, **Cost of an hour**, **Estimated a month**, **Actual a month**, hours and money saved |
| **By work queue** | Work queue | **Items done**, **Minutes an item**, **Cost of an hour**, hours and money saved |
| **By folder** | Top folder | Runs, hours and money saved. Click a folder to see only its agents in **By agent** |

A run counts once. Work done through a work queue counts each item at the queue's own minutes saved and cost of an
hour when they are set, instead of the agent's, so nothing is counted twice.

**Change the savings of an agent** (needs `insights.admin` or `repo.production`):

1. On **By agent**, click the agent (or choose **Change savings…** in its **⋯** menu).
2. Fill in **Minutes of manual work one successful run saves**, **Cost of an hour of that work** and **Runs a month
   expected** (the number agreed when the agent was approved). Leave a box empty to use the default from Settings.
3. Press **Save**. **Estimated a month** is then the expected runs times the minutes saved; **Actual a month** is what
   its runs really saved, as a month, so you can see whether the agent meets its promise.

**Change the savings of a work queue** (needs `insights.admin`): on **By work queue**, choose **Change savings…** in
the queue's **⋯** menu and fill in **Minutes of manual work one item saves** and **Cost of an hour of that work**.

**This year's goal** (needs `insights.admin`): press **Set the goal…** and give the **Hours of manual work to save this
year**, the **Money to save this year**, or both. The card then shows how much of the goal is reached and where the
present pace ends by 31 December. **Change the goal…** changes it.

Hints appear under the figures while some agents count nothing (no minutes of their own and a default of 0) or no
cost of an hour is set. Only agents you may see are counted.

### Business > Dashboards

**Dashboards** shows dashboards of widgets: your own and those shared with you. Pick one in the list at the top; beside
it you see whose it is and who it is shared with. Making, changing, copying and e-mailing dashboards needs
`insights.design` (administrators have it; a custom role can be given it).

**Make a dashboard:**

1. Press **New dashboard**. In **Start from**, choose **Nothing: add widgets myself** or a ready-made dashboard
   (*Operations at a glance*, *Value*, or one over a business figure your agents record).
2. Give a **Name**, **Share with** (`role:viewer`, `team:finance`, `user:jane`, `*` for everyone who may see
   dashboards, or empty to keep it yours) and a **Description**.
3. Press **Add a widget** and fill in the form:
   - **Title** (empty: named after its figure) and **Show as**: a number, bars, a line, a table or a pie;
   - **Figure from**: **The runs** (then **Figure**: how many ran, the success rate, failed runs, the average run time
     or the hours saved), **A KPI agents record** (then the **KPI** and **Work out**: total, average, count, smallest,
     largest or latest), or **An agent's output** (any output, KPI-marked or not, of the agent you choose);
   - **Agent** (one, or all), **Split by** (day, week, month, agent or value) and **Days looked at** (1 to 365).
   Press **Done**. Use each widget's **⋯** menu to change, move or remove it. **Edit as JSON** shows every widget as
   text, to copy or change many at once.
4. Press **Save**.

Each widget has a **CSV** button for its figures. A pie shows the three largest parts and the rest as *Others*.

The **⋯** menu next to the dashboard list has:

| Entry | What it does |
| --- | --- |
| **Edit** | Change a dashboard you may change |
| **Copy as mine** | Make your own copy of any dashboard you can see |
| **Print or save as PDF** | Opens the browser's print window with only the dashboard, its name and the time. Choose **Save as PDF** there to keep or send it |
| **E-mail it on a schedule…** | Sends the dashboard's figures to people by e-mail, with a PDF of them; see below |
| **Delete…** | Deletes a dashboard you may change, after asking |

**Send a link.** The address in the browser names the dashboard you are looking at
(`#/business?tab=dashboards&dashboard=...`). Copy it and send it: anyone who may see the dashboard opens it directly.

**E-mail a dashboard on a schedule** (needs e-mail set up by an administrator):

1. Open the dashboard and choose **E-mail it on a schedule…** in the **⋯** menu.
2. In **To**, give `user:NAME`, `role:NAME` or e-mail addresses, separated by commas (50 at most).
3. Choose **How often**: **Each day**, **Each week** (with the weekday in **On**) or **Each month (the 1st)**; the time
   in **At**; and the **Time zone**.
4. Press **Add the e-mail**.

Each e-mail holds every widget's figure (or its first ten parts) and a link to the dashboard, and carries the same
figures as a PDF file, to keep or forward. Each person gets the figures they may see themselves. An address that belongs
to nobody here gets them as the person who set up the e-mail sees them, and only when an administrator allowed its domain
in Settings. The dialog lists each schedule with its next time and when it was last sent, or
what went wrong. In a schedule's **⋯** menu, **Send now** sends it at once (a good test) and **Stop** ends it.

### Figures for Power BI, Tableau or a data warehouse

The same figures can be read by other tools through the **analytics data API**: every run (with its outputs), every
business figure recorded and, with `audit.view`, the audit entries, a page at a time. A tool signs in with an API key of
a person who may see the figures, and gets only the agents that person may see. Your administrator or developer sets
it up; the calls are described in
[Operations, audit and dashboards](../functional/11-operations-audit-and-dashboards.md#the-analytics-data-api).

## 13. Handling failures

### A step-by-step routine

1. Open the failed run (Monitor > **Overview > Status > Recent failures**, or **Agent activity > Completed** filtered to **Failed**).
2. Read the red error box: the **code**, the message, the step and the **Fix**. Click **Why did this fail?** for what
   the code means and what to do, from the error catalogue. When AI is switched on and you have a model, a short
   explanation follows, marked **AI-written**: it is made from the error and the run's last log lines (personal data
   masked), so check it before acting on it.
3. Open **Steps** to see where it stopped and whether it retried; **Log** with **Errors** for the detail;
   **Variables** for the values just before the failure.
4. Decide: a passing problem (a slow system, a locked file) → **Run again**. A problem with the runner → section 4 and
   [07 Runner guide](07-runner-guide.md). A problem with the agent → send the run id and log to its builder.
5. For a work queue, retry the failed items once the cause is fixed (**Retry selected**).

### Common error codes

| Code | Meaning | What to do |
| --- | --- | --- |
| `RUN.NO_DESKTOP` | The agent uses the screen, but the runner is locked or has no desktop (a Windows service) | Sign the runner in and unlock it, or send the run to a desktop runner |
| `RUN.NEEDS_PERSON` | An unattended run reached a dialog or form without a timeout | Run it **Attended**, or ask the builder to add a timeout |
| `RUN.TOOLKIT_MISSING` | The runner lacks a toolkit or version the agent needs | Update the runner ([07](07-runner-guide.md)) or use another runner |
| `RUN.TOOLKIT_LOAD` | A custom toolkit failed its checksum or signature check on the runner | Tell an administrator |
| `AI.BUDGET_REACHED` | The model connection's monthly token budget is used up | An administrator raises the budget, or wait for next month |
| `AI.CALL_LIMIT` | The run made more AI calls than the connection allows per run | Tell the builder or the administrator |
| `AI.CONTENT_FLAGGED` | The provider's moderation flagged the answer | Check the input data |
| `CR.LICENSE_LIMIT` | Not enough license seats | An administrator assigns or frees a seat |
| `FILE.OUTSIDE_WORKSPACE` | A serverless run used a path outside its workspace | The agent must not run serverless |
| `LONGRUN.TIMEOUT` | A long-running agent waited until its timeout | Check why the task, item, run or callback did not come; the builder may catch it in a Try |
| `LONGRUN.RESUME_FAILED` | A suspended run could not carry on (its user, runner or license) | Fix the reason, then run the agent again |
| `LONGRUN.CANNOT_SUSPEND`, `LONGRUN.SESSION_OPEN` | The agent tried to wait inside a loop, Catch, Finally or subflow, or with a browser, workbook or file open | Tell the builder |

### When runs do not start at all

| Symptom | Likely cause |
| --- | --- |
| Runs stay **queued** on one runner | The runner is offline, disabled, or busy with a long run; check **Run > Runner machines** |
| A run for one runner is refused at once, saying the runner is offline | Your administrator has switched on **Refuse runs for a runner that is offline**. Start the runner, or send the run to a runner pool |
| A trigger stopped by itself: "Switched off after n failed runs in a row" | Its last runs all failed, as many times in a row as your administrator allows (and, when your administrator set a grace period, for at least that many days). Fix the agent, then **Resume** the trigger |
| A work item failed as abandoned | It stayed in progress longer than your administrator allows (an agent that took it with **Get next item** never finished it). Retry it |
| A failed step has no screenshot | Your administrator has switched off **Screenshots when a step fails**, for example where screens show private data; the run log says so |
| A runner shows "update One CommandCenter" in **Agent** | The runner is newer than One CommandCenter and gets no work until One CommandCenter is updated |
| Scheduled runs never appear | The schedule is disabled, its owner is disabled, today is in its holiday calendar, or the agent has no live version |
| A trigger shows **error** | Read **Monitoring**: often a wrong vault reference, a password change, or an unreachable server; fix it and press **Check now** |
| Every run is refused after a date | The license or evaluation expired; tell an administrator |

## Related guides

- [00 Index](00-README.md)
- [01 Getting started](01-getting-started.md)
- [06 Administrator's guide](06-administrators-guide.md)
- [07 Runner guide](07-runner-guide.md)
- [14 Business users](14-business-users.md)
- [15 Publishing to One CommandCenter](15-publishing-to-command-center.md)
