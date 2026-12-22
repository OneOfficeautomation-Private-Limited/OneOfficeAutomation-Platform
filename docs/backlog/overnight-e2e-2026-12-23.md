# Overnight end-to-end test, 23 Dec 2026

What was asked: test everything built in the Run, Manage and Monitor reviews end to end, fix the defects found in
batches, check the four pull requests. No merges.

- Pull requests, in order: #126 (run/upgrades), #127 (run/upgrades-2), #128 (manage/upgrades), #129 (monitor/upgrades).
- Test app: a fresh install of monitor/upgrades on port 8798 (H2 database), made-up data only.
- Lists tested against: run-review-2026-12-21.md, run-review-part2-2026-12-21.md, manage-review-2026-12-22.md,
  monitor-review-2026-12-22.md.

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
| G2 | #128 PostgreSQL | Deleting or restoring a credential fails: a time is written as text | Fixed, in test |
| G3 | #128 | Shared value history out of order for changes in the same millisecond | Fixed, in test |
| G4 | #126 | Lists by time compared text: a whole second sorted after its milliseconds (task timeline, schedule history, queue items, upcoming runs, skill use) | Fixed, pushed |
| G5 | #126 | RunReviewBatch4Test compares two times that can be equal | Fixed, pushed |
| G6 | all, also master | A model call can lose its model connection when Java cleans up an equal, older call: no cost recorded, and the connection's limits and content check skipped | Fixed, in test |
| G7 | #128 | OutsideTools.test.tsx looks for a row before it is drawn | Fixed, in test |
| G8 | #127 page tests | GitHub could not download a library that time | No code fault |
| G9 | #126 CodeQL | Alert 1416, a query built by joining text (Db.java:190) | For the owner to decide |
| G10 | #126 SQL Server | Task inbox sorted by date made: a column named twice in the sort | Fixed, pushed |
| G11 | #129 SQL Server | AI calls sorted by time: the same | Fixed, in test |
| G12 | #129 PostgreSQL | Moving an agent onto a path used before fails (output names); the date of the last sent dashboard mail | Fixed, in test |
| G13 | also master, PostgreSQL | Changing the timing of a paused schedule; first versions of older policies | Fixed (#126, #128) |
