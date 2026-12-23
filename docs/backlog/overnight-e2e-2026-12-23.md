# Overnight end-to-end test, 23 Dec 2026

What was asked: test everything built in the Run, Manage and Monitor reviews end to end, fix the defects found in
batches, check the four pull requests. No merges.

- Pull requests, in order: #126 (run/upgrades), #127 (run/upgrades-2), #128 (manage/upgrades), #129 (monitor/upgrades).
- Test app: a fresh install of monitor/upgrades on port 8798 (H2 database), made-up data only.
- Lists tested against: run-review-2026-12-21.md, run-review-part2-2026-12-21.md, manage-review-2026-12-22.md,
  monitor-review-2026-12-22.md.

## Morning summary
All defects found are fixed with tests; the three left to decide that morning (N-6, G9, G16) are settled below.

- Server tests: 4,058 on H2, none failed (full run on the final code, 03:35). Page tests: 1,059, none failed.
- PostgreSQL 18: the main server and seven add-on modules (Monitor, AI governance, notifications, low-code,
  integration, orchestration, One Chat) pass. SQL Server is tested by GitHub, main server only.
- Browser, final build, 1366 px: all 37 Run, Manage and Monitor pages open with nothing cut off and no error message.

### Decided after the merges (23 Dec 2026)
#126 to #129 were merged on 23 Dec. The other points are settled in branch fix/open-items-2026-12-23:
1. CodeQL alert 1416 (G9): the work queue filter is built from fixed texts only.
2. N-6: the reset right unlocks everyone except administrators and people with a right to run the platform or its
   people that the helper lacks. Resetting a password still needs every permission the person has.
3. G16: GitHub also runs the add-on modules' tests on PostgreSQL and SQL Server.
4. The macOS test has its own workflow, so a missing macOS machine at GitHub no longer stops the deploy to Dev.

### What people will notice after the merge
- Handing a schedule, trigger or Agent API to someone needs the right to run as them; a run priority above 5 needs the
  right to manage pools.
- A dashboard e-mail to an address outside the company stops until its domain is added in Settings.
- An alert clears after three good checks; acknowledging one needs its own permission; an alert rule changed by someone
  else meanwhile is not overwritten. After a snooze or quiet hours only what is still wrong is told.
- A rule for "any agent" that sends outside needs access to every folder.
- Success rates leave out stopped runs; failed and blocked AI calls are counted.
- A new savings rate does not change past runs.
- New names that differ only in capitals are refused; turning off people's own values asks first, with the number.
- Entities, buckets and outside tools can only be put in a folder that exists.

## Progress
- 00:30 Full local run clean (4,014 server tests, 1,054 page tests); #129 opened.
- 00:40 GitHub checks of #126-#128 read: failures below (G items).
- 00:50 Three testers (Run, Manage, Monitor) work on the new build. Their first tries were thrown away: the sign-in was
  lost at first, then the installed app turned out to be the build of 21 Dec.
- A private PostgreSQL (scratchpad, port 5499) runs the server tests; SQL Server is checked by GitHub.
- Order of fixes: made on the lowest branch they belong to, then merged up (#126 -> #127 -> #128 -> #129).

## Defects
| # | Where | What | State |
|---|---|---|---|
| G1 | #126 | Error catalogue misses a code; waiting trigger events left out of the vault key change and the tenant move | Fixed, pushed (7e363fe2) |
| G2 | #128 PostgreSQL | Deleting or restoring a credential fails: a time is written as text | Fixed |
| G3 | #128 | Shared value history out of order for changes in the same millisecond | Fixed |
| G4 | #126 | Lists by time compared text: a whole second sorted after its milliseconds (task timeline, schedule history, queue items, upcoming runs, skill use) | Fixed, pushed |
| G5 | #126 | RunReviewBatch4Test compares two times that can be equal | Fixed, pushed |
| G6 | all, also master | A model call can lose its model connection when Java cleans up an equal, older call: no cost recorded, and the connection's limits and content check skipped | Fixed |
| G7 | #128 | OutsideTools.test.tsx looks for a row before it is drawn | Fixed |
| G8 | #127 page tests | GitHub could not download a library that time | No code fault |
| G9 | #126 CodeQL | Alert 1416, a query built by joining text (Db.java:190) | Fixed (fix/open-items-2026-12-23) |
| G10 | #126 SQL Server | Task inbox sorted by date made: a column named twice in the sort | Fixed, pushed |
| G11 | #129 SQL Server | AI calls sorted by time: the same | Fixed |
| G12 | #129 PostgreSQL | Moving an agent onto a path used before fails (output names); the date of the last sent dashboard mail | Fixed |
| G13 | also master, PostgreSQL | Changing the timing of a paused schedule; first versions of older policies | Fixed (#126, #128) |
| G14 | Build > AI overview | Adds costs in different currencies; the audit reader sees use of agents in folders they may not open | Fixed |
| G15 | #129 PostgreSQL | Alerts to a role, for an agent in a folder with limits, reach nobody (a zero character in a name) | Fixed |
| G16 | GitHub checks | The PostgreSQL and SQL Server jobs run only the main server's tests, never the add-on modules' (that is how G15 stayed hidden) | Fixed (fix/open-items-2026-12-23) |
| G17 | #128 | A Studio test put an outside tool in a folder that does not exist, which is now refused | Test fixed |
| G18 | #129 | An alert's webhook could be sent before the alert's own record was stored, and then stay on "waiting to be sent" | Fixed |
| G19 | #128 | The vault's Where used named agents and triggers in folders the person cannot see | Fixed |
| G20 | #126 | Agent activity showed raw ids for runs started by a workflow or app; the last button of Failures by error was cut off | Fixed |

### Run pages (tester report, 01:25), batch R
| # | Severity | What | State |
|---|---|---|---|
| R-1 | High | Owner of a schedule, trigger or Agent API can be set to someone the person may not run as: work then runs with that person's rights | Fixed (#126, #127) |
| R-2 | High | Stopping a queued run leaves its work item and workflow waiting | Fixed (#126, #127) |
| R-3 | High | A refused create or edit (schedule, trigger, queue, pool) is still saved, a schedule even goes live | Fixed (#126, #127) |
| R-4 | High | Schedules > Timeline always fails in the console | Fixed (#126, #127) |
| R-5 | Medium | Start run takes any priority from anyone | Fixed (#126, #127) |
| R-6 | Medium | Wrong input answers 500 in nine places | Fixed (#126, #127) |
| R-7 | Medium | Raw database text shown (duplicate name, text too long) | Fixed (#126, #127) |
| R-8 | Medium | Refused start or stop of a hidden agent leaves no audit record | Fixed (#126, #127) |
| R-9 | Medium | Workflow run panel: Cancel run is off the screen at 1366 px | Fixed (#126, #127) |
| R-10..R-18 | Low | Bad values accepted, search wildcards, "null" texts, tasks for nobody, raw codes, small layout faults | Fixed (#126, #127) |

### Monitor pages (tester report, 01:30), batch M
The figures themselves were worked out by hand from the runs and matched.

| # | Severity | What | State |
|---|---|---|---|
| M-1 | Blocker | Alert rules page goes blank once anyone uses Notify me for a success or a run's end | Fixed (#129) |
| M-2 | High | A rule manager limited to some folders can change, switch off, test or delete rules hidden from them, by id | Fixed (#129) |
| M-3 | High | After a folder rename or move, alert rules, Notify me and dashboard widgets keep the old path (they stop working, silently) | Fixed (#129) |
| M-4 | High | After a rename or move, an AI agent disappears from Monitor > AI agents until the hourly refill | Fixed (#129) |
| M-5 | High | AI overview adds currencies together and shows hidden folders (same as G14) | Fixed (#129) |
| M-6 | High | Run history CSV answers 500 when a run has no runner | Fixed (#129) |
| M-7 | Medium | Money saved is hidden when agents have their own cost but Settings has none | Fixed (#129) |
| M-8 | Medium | Cleared messages wrong around a snooze | Fixed (#129) |
| M-9 | Medium | Bell notices keep the old folder after a rename, so they stay readable after access is removed | Fixed (#129) |
| M-10 | Medium | Dashboard KPI widget counts an empty value as 1 | Fixed (#129) |
| M-11 | Medium | AI governance: figures in several currencies overlap at 1366 px | Fixed (#129) |
| M-12 | Medium | Alert rules: a second save silently overwrites the first | Fixed (#129) |
| M-13 | Medium | A rule's Test shows in the bell of everyone who sees Monitor | Fixed (#129) |
| M-14 | Medium | Agent activity counts stopped runs in its success rate, Status does not | Fixed (#129) |
| M-15 | Medium | Personal Notify me notices count in everyone's open alerts | Fixed (#129) |
| M-16..M-24 | Low | Blank lines in the Alerts CSV, week labels a day early, filters lost between Operations tabs, wrong input accepted, wording, missing history entry | Fixed (#129) |

### Manage pages (tester report, 01:40), batch N
No answer or audit record read in the test held a stored secret.

| # | Severity | What | State |
|---|---|---|---|
| N-1 | High | A refused credential save still deletes the stored password, with no audit record | Fixed (#128) |
| N-2 | High | Someone without the key's vault folder can send a stored model key to another port, or over http | Fixed (#128) |
| N-3 | Medium | Used by (shared values, entities) names agents in folders the person cannot see | Fixed (#128) |
| N-4 | Medium | Names that differ only in upper or lower case are taken as separate people, teams, vault folders and connections | Fixed (#128) |
| N-5 | Medium | Raw database text on a duplicate name (same as R-7) | Fixed (#128) |
| N-6 | Medium | A role with only the reset right cannot unlock even a Viewer: the intended rule is the owner's decision | Fixed (fix/open-items-2026-12-23) |
| N-7 | Medium | A data store search of only punctuation, or of a field name, finds every record | Fixed (#128) |
| N-8 | Medium | A wrong value for enabled switches the account off | Fixed (#128) |
| N-9 | Medium | People import reports and audits a refused duplicate line as created | Fixed (#128) |
| N-10..N-21 | Low | Personal values removed without a count, import previews, CSV blank lines, missing folders accepted, wrong value types answer 500, messages and layout | Fixed (#128) |
