# 03 Runs, runners and devices

## What this covers

What a run is, how it is started, which checks it passes, the states it moves through and what ends it; priorities,
run-as users, the three run modes, serverless Agent APIs; and everything about runners (called devices in the API):
registration, online state, pools, default runners per user, single-user and multi-user runners, temporary runners,
the screen state, what a runner does after an unattended run, runner settings, secrets and updates.

## Contents

1. Runs and their sources
2. Starting a run: the checks
3. Run states and transitions
4. What ends a run with an error before or during the run
5. Controls: pause, resume, stop, rerun
6. Priorities and the order of work on a runner
7. Run-as users and deploying to several targets
8. Run modes: attended, unattended, headless
9. Agent APIs and serverless Agent APIs
10. Runners: registration and identity
11. Online, offline and disabled runners
12. Runner pools
13. Default runners, single-user and multi-user runners
14. Temporary runners
15. The screen state and after-run actions
16. Runner settings, secrets, toolkits and updates
17. Removing a runner
18. Permissions

## 1. Runs and their sources

A run is one execution of the live production version of an agent (`.flow.json`) on one runner. Every run records
who asked for it (the requester), who it runs as (the run-as user, when different), the source, the version, the
runner, its inputs, its status and, when it ends, its duration, steps run, outputs and error.

| Source (as stored) | Started by |
| --- | --- |
| `manual` | A person, from Agent Repository > Run, or the API (`POST /api/runs`) |
| `api` | Deployment to several targets through the API with `source: "api"` |
| `schedule:ID` | A schedule, or its **Run now** |
| `trigger:ID`, `file:ID`, `webhook:ID` | A trigger |
| `queue:ID` | Work queue processing |
| `workflow:ID` | An agent task of a workflow |
| `api_task:ID` | An API task call |
| `test:ID` | An agent test run |
| `mcp` | An AI assistant over the Model Context Protocol |
| `rerun` | **Rerun** of an earlier run |

Studio runs on the designer's own computer are local test runs; they do not appear in One CommandCenter.

## 2. Starting a run: the checks

In this order; the first failing check refuses the run and nothing is queued:

| Check | Refusal |
| --- | --- |
| The requester (or, for schedules, triggers and queues, the owner) has `runs.start` through any of their roles | `CR.FORBIDDEN` |
| The path is an agent (`.flow.json`) | `CR.NOT_AN_AGENT` |
| Folder access of at least **run** on the agent's folder | `CR.FORBIDDEN` |
| The mode is `unattended`, `attended` or `headless` | `CR.BAD_INPUT` |
| A run-as user exists and is enabled; without a runner or pool, they have a default runner | `CR.NOT_FOUND`, `CR.NO_DEFAULT_RUNNER` |
| A pool has an online runner whose version meets the agent's `requires.runtime` (when it has one) | `CR.NO_RUNNER` (temporary error) |
| Only serverless Agent APIs may use One CommandCenter's virtual runner | `CR.BAD_INPUT` |
| A callback URL is `http(s)://` | `CR.BAD_INPUT` |
| The agent has a live production version and is not deleted | `CR.NO_PRODUCTION`, `CR.DELETED` |
| No switched-off toolkit is used | `CR.TOOLKIT_DISABLED` |
| A headless run is not of an agent that requires the desktop | `CR.BAD_INPUT` |
| The runner exists and is enabled | `CR.DEVICE_DISABLED` |
| The licence allows the run on that runner ([document 13](13-licensing-and-editions.md)) | `CR.LICENSE_REQUIRED`, `CR.LICENSE_EXPIRED` |
| Every input is a declared input; Credential inputs are vault references | `CR.BAD_INPUT` |

The start is recorded in the Audit Trail (`run.start`) and the runner is woken at once.

## 3. Run states and transitions

| State | Meaning | Shown in |
| --- | --- | --- |
| `queued` | Waiting on its runner | Agent Activity > In progress |
| `running` | Claimed by the runner and executing | Agent Activity > In progress, with progress |
| `running` + pause requested | Shown as **Paused**; the run halts before its next step | Live |
| `running` + stop requested | Shown as **Stopping** | Live |
| `success` | Ended normally (including Stop agent with status success) | History |
| `failed` | Ended with an error, or failed before it could start | History |
| `stopped` | Stopped by a person (or a cancelled workflow) | History |
| `suspended` | A long-running agent ended for now to wait (section 3.1); its runner is free; a new run carries on later | Agent Activity > Suspended; also In progress as **Waiting for a person** when it waits for a task (section 3.2) |

Transitions:

- `queued` → `running` when the runner claims it. At that moment the licence is checked again; required files, Prompt
  Skills and custom toolkits are gathered; the runner's toolkits are compared with what the agent and its children use.
- `queued` → `stopped` when someone stops it before it starts (error `RUN.CANCELLED`, "Stopped by NAME before it started").
- `queued` → `failed` when a check at claim time fails (licence, files, skills, toolkits, screen).
- `running` → `success` / `failed` / `stopped` when the runner reports the result. A result for a run that is no longer
  running is ignored, so a result sent twice is harmless.
- `running` → `failed` with `AGENT.LOST` when the runner has not reported for 2 minutes.

- `running` → `suspended` when the agent's long-running step registered its wait and the run ended there; `suspended` →
  `stopped` when someone stops it (its wait is cancelled); `suspended` → `failed` with `LONGRUN.RESUME_FAILED` when the
  next run cannot be queued. A suspended run never becomes running again: a new run carries on.

When a run ends: its AI calls are recorded, a work item it processed is updated, KPIs are recorded (success only), a
test case is judged, a waiting workflow continues, and the callback URL (if any) receives `{run_id, status, outputs,
error}` (3 attempts, 1 s and 2 s apart; each delivery is audited).

### 3.1 Long-running agents: suspend and carry on (gap G36)

An agent can wait for hours or days without holding a runner, as UiPath's long-running workflows do (OOA's own design;
AA and Blue Prism builders split such work into separate runs by hand). The **Long-running agents** toolkit
(`ooa.longrunning`) has:

| Step | What it does |
| --- | --- |
| Create callback URL | A one-time address `https://.../api/callbacks/TOKEN` for another system to POST a JSON body to. The token is shown to the agent once and kept only as a hash. |
| Create task | An approval or a form in the Task inbox, for `user:NAME` or `role:NAME`; e-mailed when e-mail is set up |
| Suspend until | Waits for `time` (seconds, or a date and time), `task`, `queue_item`, `job` (another run) or `callback`, with an optional timeout and runner pool |
| Resume after delay, Wait for callback, Wait for task, Wait for work item, Wait for job | The same, one kind each |

What happens:

1. At the wait the run saves the agent's variable values and the step, and ends with status `suspended`. Credential
   inputs are read from the vault again later; Credential, Window, UI element, Image and Binary variables are not saved
   (a warning names them). Open browsers, workbooks, files and other sessions cannot be carried: the step fails with
   `LONGRUN.SESSION_OPEN` (close them before the wait and open them again after it). Environment locks are given back.
2. The wait must be in the agent's main steps, outside loops, Parallel blocks, Catch and Finally, subflows and child
   agents (`LONGRUN.CANNOT_SUSPEND`). It may be inside If, Switch, Step group, State machine and the Try part of a Try:
   neither Catch nor Finally runs at the wait, and both are in force after it.
3. When the task is completed or cancelled, the work item ends as success or failed, the other run ends, the time comes
   or the callback URL is called, One CommandCenter starts a new run of the **same version** with the same inputs (an
   input changed before the wait keeps its new value), source, run-as user, mode, priority, work item and callback
   address, on the same runner or on the least busy online runner of the pool the step names. It starts at the waiting
   step, which returns `resumed_by`, `timed_out` and `result` (the callback's body, the task's outcome and answers, the
   item's or run's status and result) and the agent carries on.
4. A timeout fails the step with `LONGRUN.TIMEOUT` (catch it in a Try around the wait), or, with **On timeout:
   continue**, returns `timed_out` true.
5. The work item, workflow, test case and callback address of the first run are told only when the last run of the
   chain ends. A work item stays in progress meanwhile, so Settings > abandon work items after N hours also counts the
   wait; set it longer than the longest wait, or leave it off.

Checks are made as the run's user: a task the user may act on (or one this chain of runs made), a work queue the user
may see, a run the user may see. The callback route is public but needs the token, is rate limited (120 a minute per
address), takes at most 64 KB and works once; with an IP allow list (Settings), the calling system must be on it. The steps only work in runs from One CommandCenter
(`LONGRUN.NOT_AVAILABLE` in Studio and on the command line). Limits: waits and timeouts up to 365 days, saved values up
to 1,000,000 characters, 20 callback URLs per run. Every suspend, callback, resume and cancel is audited.

### 3.2 What the runs list shows (Phase 3.7)

**Waiting for a person.** A suspended run whose open wait is a task (approval or form in the Task inbox) needs a person
to carry on, so the runs list shows it as **Waiting for a person** in Agent Activity > In progress as well as in
Suspended. Runs waiting for a time, a work item, another run or a callback carry on by themselves and stay only in
Suspended. A resumed run keeps the status `suspended` but has no open wait, so it is not counted.

- `GET /api/runs` takes `filter=progress` (queued and running runs plus runs waiting for a person; `filter=active` keeps
  its old meaning) and the status value `waiting_person`, alone or in the status list.
- With `filter=history` (runs that ended), `from` and `to` apply to when the run ended, as the Home figures count
  (Phase 3.6); with the other filters they apply to when it was asked for.
- Each row whose run has an open wait carries `waiting_for: {kind, ref}`, read for the whole page in one query. For a
  task, `ref` is the task id; the **Waiting for** column links to it in the Task inbox (`#/inbox?task=ID`).
- The In progress summary line adds "· N waiting for a person".

**Healed steps.** When a captured object is found by a fallback locator instead of its first one (self-healing), the
step's context records the heal (`ActionContext.healed(by)`) and the runner sends a `step.healed` event with `by` (the
locator kind that found it) before the step's finished or failed event. One CommandCenter counts these events into
`runs.healed_steps` when it stores them; a batch of events sent twice is counted once.

- Rows carry `healed_steps`; `GET /api/runs` takes `healed=1` (runs with at least one healed step).
- Completed runs show a **Healed** column ("2 steps", with the tip "Found by a fallback locator; update the captured
  objects"). The run's step list marks each healed step and names the locator that found it.
- Runners from before this change send no such event; their runs show nothing. Old runs are not searched.

**Runner kind.** Rows carry the runner's `device_type`. The kind is **Serverless** for a serverless runner, otherwise it
comes from the run mode (section 8): **Attended**, **Headless**, or **Unattended** when no mode is set. `GET /api/runs`
takes `kind=` with a comma list of `attended`, `unattended`, `headless` and `serverless`. The **Runner kind** column is
on both tabs, hidden at first (Columns shows it); the CSV export includes it.

## 4. What ends a run with an error before or during the run

| Code | Cause |
| --- | --- |
| `CR.LICENSE_REQUIRED`, `CR.LICENSE_EXPIRED` | No seat for the runner, or the licence ended, when the run was claimed |
| `RUN.TOOLKIT_MISSING` | The runner lacks a toolkit the agent or a child uses (listed) |
| `RUN.RUNTIME_MISMATCH` | The runner's version does not meet the agent's `requires.runtime` (the message names both). **Run** in the console warns before the start when the chosen runner is too old |
| `RUN.TOOLKIT_LOAD` | A custom toolkit's checksum or signature did not verify on the runner |
| `RUN.NO_DESKTOP` | The agent uses the screen but the runner is locked or has no desktop |
| `RUN.NEEDS_PERSON` | An unattended run reached a message box, prompt or file picker with no timeout, or a form |
| `RUN.TIMEOUT` | The run passed its maximum duration: on a runner, the setting `run_max_hours` (1-168, default 24; runners older than this release ignore it and keep 24 hours); serverless 5 minutes at first, up to 60 in Settings |
| `STEP.TIMEOUT` | One action passed its time limit |
| `AGENT.LOST` | The runner stopped reporting for 2 minutes |
| `AGENT.STOPPED` | The agent ran Stop agent with status failed |
| `VAULT.DENIED`, `VAULT.NOT_FOUND` | A credential the run's user may not use, or that does not exist |
| a missing or forbidden repository file or Prompt Skill | Fails at claim time with the reason |

## 5. Controls: pause, resume, stop, rerun

| Control | Who | Behaviour |
| --- | --- | --- |
| Pause | `runs.stop` | The runner is woken and halts the run before its next step; children pause too |
| Resume | `runs.stop` | The run continues |
| Stop | `runs.stop` | A queued run becomes `stopped` at once; a running one is asked to stop and ends `stopped` after its current action; Finally blocks still run |
| Rerun | `runs.start` | Starts the current live production version again on the same runner with the same inputs (source `rerun`) |

Controls reach the runner within seconds: a runner waiting for work keeps one request open, which One CommandCenter
answers as soon as a run of that runner is queued, paused, resumed or stopped.

## 6. Priorities and the order of work on a runner

- A runner works on **one run at a time**; each run executes in its own process, so a crashing agent never stops the runner.
- Queued runs of a runner are taken in order of priority (higher first), then age.
- Priorities set by the product: manual and scheduled runs 0 (a manual run may set another value), workflow agent tasks
  3, API task calls and AI assistant runs 5. Work queue items have their own priority within the queue (document 05).
- A runner whose version is newer than One CommandCenter's gets no work until One CommandCenter is updated; the
  Runners list shows it.

## 7. Run-as users and deploying to several targets

- A run can be started **as** another enabled user. It then goes to that user's default runner unless a runner or pool
  is given, and the agent's vault credentials, people's own vault values, shared values and repository files are
  checked against that user. The Agent Activity lists show "requester as run-as user".
- Schedules and triggers can carry a run-as user; work queues run as the person who started processing.
- **Deploy** (`POST /api/runs` with `run_as_users` and/or `device_ids`) starts one run per target. A target that cannot
  run is reported with its error while the others start; the answer gives the number started and failed.
- The list of possible run-as users shows each enabled user with their default runner and its state (online, offline,
  disabled). It needs `devices.view`.

## 8. Run modes: attended, unattended, headless

| Mode | Meaning | Dialogs and forms | Desktop |
| --- | --- | --- | --- |
| Unattended (default) | Nobody is at the runner | A message box, prompt or file picker without a timeout fails at once with `RUN.NEEDS_PERSON`; one with a timeout shows and closes by itself. Forms fail. AI tool approvals are refused. | Required for agents that use the screen; after the run the runner may lock or sign out |
| Attended | Someone is at the runner | Wait for the person as usual | Required for screen agents |
| Headless | No desktop at all | As unattended | None: agents that require the desktop are refused at start; browsers open without a window |

## 9. Agent APIs and serverless Agent APIs

An API task (Run > Start agents > Agent APIs, `apitasks.manage`) puts an agent behind its own address and token.

| Property | Rule |
| --- | --- |
| Name | 1-120 characters |
| Agent | A `.flow.json` agent; its live production version runs |
| Where | A runner or a runner pool (required), or One CommandCenter (serverless) |
| Runs as | The person who made the task; refused if that person is disabled |
| Time limit | 1-300 seconds (default 60): the call waits that long for the result |
| Token | Shown once, stored as a hash, works only for its task, replaceable (the old one stops at once) |
| Switch | A task can be switched off |
| Call | `POST /api/apitasks/{id}/run` with header `X-OOA-Task-Token` and `{"inputs": {...}}` |
| Answer | 200 with `{status, run_id, outputs, error}` when the run finished in time; 202 with the run id otherwise (also at once when 8 calls are already waiting on that One CommandCenter node); then `GET /api/apitasks/{id}/runs/{run_id}` with the same token |

**Serverless Agent APIs** (tick **Run on One CommandCenter**) run inside One CommandCenter on the virtual runner
"One CommandCenter (serverless)", made with the first such task and usable only by serverless Agent APIs.

| Rule | Detail |
| --- | --- |
| Allowed toolkits | core, text, numbers, booleans, dates, lists, dictionaries, tables, JSON, CSV, XML, log, crypto, fuzzy, currency, shared values, PGP, REST, SOAP, generative AI, Prompt Skills, Knowledge Q&A, work queues, PDF, Excel, Word, PowerPoint, e-mail, Microsoft 365, Google, Salesforce, ServiceNow, Jira, Slack, Workday, GitHub, Azure DevOps, Asana, Zendesk, Okta, Box, DocuSign, Snowflake, Databricks, Kafka, custom connectors |
| Refused | Any other toolkit (desktop, browser, programs, scripts, databases, server files, custom toolkits) in the agent or any agent it calls: `CR.NOT_SERVERLESS` |
| Files | Every path stays inside the run's own temporary workspace (`FILE.OUTSIDE_WORKSPACE`), removed afterwards |
| Concurrency | At most 4 serverless runs at once per One CommandCenter node; more wait queued |
| Duration | At most 5 minutes at first; **Longest serverless Agent API run** in Settings (1 to 60 minutes) |
| Licence | The virtual runner needs an Unattended Runner seat while a licence is installed |
| Node stops | A run cut off by a stopped node is failed once it is past the longest time a run may take |

Serverless runs leave the desktop and the file system alone, but through REST, SOAP and the cloud apps they can still
reach any address One CommandCenter itself can reach, from inside its network. Make serverless tasks only for agents
whose addresses you trust.

## 10. Runners: registration and identity

- **Register a runner** (Runners, `devices.manage`) makes a one-time key `ooareg_…`, valid 1 to 168 hours (24 by
  default in the console). A wrong, expired or used key is refused with `CR.BAD_REGISTRATION_KEY`.
- Tick **Temporary runner** to make a key for temporary runners (section 14).
- Registering stores the runner's name, host name, operating system and version, and gives it its own secret. The key
  then shows which runner used it.
- `ooa server` registers a runner for its own computer by itself, with a one-hour key nobody sees.
- A runner can be pointed at One CommandCenter that moved (`ooa agent move`) and keeps its registration, provided the
  new address accepts its credentials.

## 11. Online, offline and disabled runners

| State | Rule |
| --- | --- |
| Online | Enabled and heard from within the last 60 seconds (runners send a heartbeat every 10 seconds) |
| Offline | Enabled but not heard from for 60 seconds |
| Disabled | Switched off by an administrator; runs cannot be started on it (`CR.DEVICE_DISABLED`) |
| Maintenance | Connected, but takes no new work (Runners > Maintenance, `devices.manage`); see below |
| Busy | Online, but above its CPU or memory limit, so it takes no new work until its use falls |

**Maintenance** (as UiPath's maintenance mode; AA and Blue Prism have only disabling and retiring): choose whether the
runs going on now **finish** (`drain`) or are **stopped** after their current step (`stop`). Runs already queued for
the runner wait until maintenance ends; pools send new runs to their other runners. Unlike a disabled runner, it stays
connected, so its logs and screen can still be asked for. Starting and ending it are audited
(`device.maintenance`, `device.maintenance_end`).

**CPU and memory limits** (as AA's threshold settings): each runner reports its CPU and memory use (an average of about
the last 30 seconds) with its heartbeat. Above its limit it takes no new work and pools pass it by. The limits are
Settings `runner_cpu_max` and `runner_mem_max` (%, 0: none, the default), or the runner's own (Update runners).

Runs already queued on an offline runner wait for it. A running run whose runner is silent for 2 minutes fails
(`AGENT.LOST`).

## 12. Runner pools

- A pool (Runners > Runner pools, `pools.manage`) is a named group of runners. **Make a pool** creates one from the
  ticked runners.
- **Owners** (people, chosen by someone with `pools.manage`) may change and delete their pool without `pools.manage`.
- **Users** (roles) limit who may send runs to the pool, including by schedule, trigger or API (`CR.FORBIDDEN`
  otherwise); with none, anyone who may start runs. Owners and holders of `pools.manage` always may.
- A run, schedule, test, API task or workflow stage sent to a pool goes to its **least busy online, enabled runner**
  (fewest queued and running runs) at the moment it starts. With none online the start fails with `CR.NO_RUNNER`.
- When the agent sets `requires.runtime` (the runner versions it needs), only runners whose version meets it are
  picked; a runner with no known version is not.
- Work queues process items only on **idle** pool runners (nothing queued or running).
- A pool still used by a work queue cannot be deleted.

## 13. Default runners, single-user and multi-user runners

- Each user can have one **default runner** (Users > Default runner, `users.manage`). Runs as that user and schedules with a
  run-as user and no runner use it.
- A runner is **single-user** (the default runner of at most one person) or **multi-user** (of several; the default for
  runners nobody set). Making a runner single-user while several people use it as default is refused, and so is giving
  a single-user runner to a second person (`CR.CONFLICT`).
- A licence holder with an Attended Runner, Developer or Citizen Developer seat may run agents by hand on their own
  default runner without an Unattended Runner seat on it ([document 13](13-licensing-and-editions.md)).

## 14. Temporary runners

Runners registered with a temporary key (pooled virtual desktops, short-lived machines) are removed by the Command
Center once they have been offline for `temporary_runner_hours` (Manage > Settings, 1-720, default 8). Removal
takes them off pools and default runners and frees their licence seat; it is recorded as `device.expired`. A temporary
runner with queued or running work, or used by a schedule or trigger, stays and is checked again later.

## 15. The screen state and after-run actions

Each heartbeat reports the runner's screen:

| Screen | Meaning |
| --- | --- |
| Unlocked | Someone is signed in and the desktop takes input |
| Locked | The lock screen (or a system prompt) has the desktop |
| No desktop | A Windows service, or a machine without a display |

A run of an agent that uses the screen (keyboard, mouse, windows, images, desktop dialogs) does not start on a locked
runner or one without a desktop: it fails at once with `RUN.NO_DESKTOP` and the reason. Headless runs and agents that
need no screen run anywhere. Signing a user in on a locked runner is not done by the product.

**After unattended runs** (Runners > Update runners): `nothing` (default), `lock` (lock the screen) or `sign_out` (sign
the user out). The runner picks the setting up with its next heartbeat and applies it after each unattended run.

## 16. Runner settings, secrets, toolkits and updates

**Update runners** (`devices.manage`) changes ticked runners at once:

| Setting | Values | Takes effect |
| --- | --- | --- |
| Log level | error, warning, info (default), debug | Next heartbeat |
| After unattended runs | nothing, lock, sign out | Next heartbeat |
| Runner type | single-user, multi-user | At once |
| CPU and memory limits | 50-95 %, or One CommandCenter's setting | At once |

Each runner also has a **nickname** and **description** (its details).

**Logs and screen on request** (`devices.manage`): in a runner's details, **Collect logs** asks the runner, with its
next heartbeat, for its recent log lines (the last 2,000) and the end of its 3 newest run logs; **Take a screen
picture** asks for a JPEG picture of its screens, when someone is signed in and the screen is unlocked. Pictures are off
until Settings `runner_screen_pictures` allows them. The latest of each is kept; every request and answer is audited
(`device.logs_request`, `device.screen_request`, `device.logs`, `device.screen`). A runner that does not answer within
2 minutes is shown as not answering.

- **Runner secrets** are replaced automatically every `runner_secret_days` (0-365, default 30; 0 turns it off). The old
  secret keeps working for a short while in case saving the new one is interrupted.
- **Run time limit**: One CommandCenter sends `run_max_hours` (Settings > Runner Machines > Runs, triggers and work
  queues, 1-168 hours, default 24) with each job as `max_run_seconds`. A run that lasts longer fails with
  `RUN.TIMEOUT`; if the run's worker does not end, the runner ends it 10 minutes after the limit. Runners older than
  this release ignore the field and keep 24 hours.
- **Toolkits on the runner**: each runner reports its toolkit ids and versions; runs needing one it lacks fail with
  `RUN.TOOLKIT_MISSING`.
- **Updates**: the Runners list shows whether each runner has One CommandCenter's program files ("Up to date" or
  "Update available"). **Update** on a runner, or the setting `runner_auto_update`, tells an idle runner to download
  the files it lacks, check every SHA-256, swap its program folder and restart. The bundled Java is not updated this
  way; a development build offers nothing.

## 17. Removing a runner

A runner can be removed when nothing is queued or running on it (`CR.CONFLICT` otherwise) and no schedule or trigger
uses it (`CR.IN_USE`, listing them). Removal takes it off pools and default runners and frees its licence seat.

## 18. Permissions

| Action | Permission |
| --- | --- |
| See runs, run details and logs | `runs.view` |
| Start runs, rerun, deploy | `runs.start` (plus folder access run) |
| Pause, resume, stop; resume a suspended run now, stop it | `runs.stop` |
| See runners and run-as users | `devices.view` |
| Register, enable, disable, update, remove runners | `devices.manage` |
| Manage pools | `pools.manage` |
| Set default runners | `users.manage` |
| Manage Agent APIs | `apitasks.manage` |

## Related documents

- [04 Schedules and triggers](04-schedules-and-triggers.md)
- [05 Work queues](05-work-queues.md)
- [11 Operations, audit and dashboards](11-operations-audit-and-dashboards.md)
- [13 Licensing and editions](13-licensing-and-editions.md)
- [One CommandCenter and runner, sections 3 and 5](../user-guide/00-README.md)
