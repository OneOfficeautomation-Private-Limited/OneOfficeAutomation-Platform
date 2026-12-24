# Ideas as a workflow: plan (21 Dec 2026)

The owner picked Board A (C9) and asked for SIT and UAT stages, a real workflow (reject, send back, reroute,
reassign) and proper role-based access. This plan comes before any building. Designs:
the "Ideas board and form options (C9, C16)" canvas, board "A + workflow". Branch: `ideas/finish`.

What exists on the branch (tested, 11 tests pass): stages in Settings (name, colour, kind, who may move in, optional
approval through the Task inbox), stage history, comments with mentions, files, scoring in Settings, money values,
Start building, CSV export, Dev-to-Production bundle, saved views. Everything below builds on it, inside the Ideas
module, each part behind its own switch.

## 1. Workflow

| # | Item | What it does |
|---|---|---|
| W1 | Stages | Default list: Submitted, Assessing, Approved, Building, **SIT**, **UAT**, Live; closed: Rejected, On hold, Withdrawn, **Decommissioned** (a live automation retired: from Live only, with a reason; the agent is marked retired, and its savings stop counting from that date). New stage kind "testing" for SIT and UAT. All editable in Workflow settings; existing ideas keep their stage. |
| W2 | Allowed moves | Each stage lists the stages it may go to, each with its action: forward, send back, reject, hold. Default: Submitted → Assessing; Assessing → Approved or back to Submitted (more information); Approved → Building; Building → SIT; SIT → UAT (passed) or back to Building (failed); UAT → Live (signed off) or back to Building or SIT; On hold → resume to the stage it came from; Live → Decommissioned or back to Building (a change); Rejected → reopen (managers only). The board only accepts a drop on an allowed stage. |
| W3 | Assignee | Every idea has a current assignee: a person, team or role. Each stage has a default: Submitted and Assessing → the CoE triage team, Building → the idea's builder, SIT → the QA team, UAT → the business owner, an approval → its approvers. Entering a stage sets it; Reassign changes it. |
| W4 | Actions | Approve or move forward, Send back (reason required), Reject (reason required), Put on hold and Resume, Reassign (reason optional), Withdraw (the submitter, before Approved), Reopen. Each goes in the idea's history and the audit trail, and tells the people involved through the bell (submitter, new assignee, business owner). |
| W5 | Exit checks | Before an idea leaves a stage, as set per stage: Assessing needs a score; Building needs the agent linked; SIT needs a test result recorded; UAT needs the business owner's sign-off. Each check can be switched off. |
| W6 | SIT and UAT records | Test rounds on the idea: who, when, tests passed and failed, notes, evidence files. A failed round sends the idea back with the defects as the reason. UAT sign-off is an approval task to the business owner. |
| W8 | Stage dates | Every stage of an idea has dates: actual in and out (from the history, never typed) and a planned start and due date. Planned dates come from the stage time limits when the idea is approved, and the assignee or a manager can change them with a reason (kept in the history). Shown as a stage timeline on the idea (planned grey, actual dark, late marked), as "In stage since" / "Due by" / "Days" columns in each stage list, and as date filters (in stage since, due by, closed on). The report adds planned against actual days per stage. |
| W7 | Time limits (optional) | Days allowed per stage; an idea past its limit shows "overdue" on the board and in lists, and its assignee hears of it. Off by default. |

## 2. Access (RBAC)

| # | Item | What it does |
|---|---|---|
| R1 | Permissions | `ideas.view` (see ideas), `ideas.suggest`, `ideas.assess` (score, early stages), `ideas.build` (Building), `ideas.test` (SIT), `ideas.manage` (any action, reassign anything, delete), `ideas.configure` (workflow and settings). Shown on the Roles page; administrators have all. |
| R2 | Who may act in a stage | The permission for the stage **and** being the assignee or one of the stage's named roles, teams or people. `ideas.manage` may always act. |
| R3 | Who may change which part | Submitter: The process and Value, in Submitted or when sent back. Assessors: Assessment. Builder: Delivery. Testers: SIT results. Business owner: UAT sign-off. Team notes only for assessors and up. |
| R4 | Separation of duties | Nobody approves their own request; the builder cannot sign off UAT; the submitter cannot approve their own idea. On by default. |
| R5 | Who sees which ideas | Default: everyone with `ideas.view` sees all ideas. Option: people see only ideas of their own teams plus their own. |
| R6 | Checked on the server | Every action is checked by the server and audited; the screens hide what a person may not do. |

## 3. Screens

| # | Item |
|---|---|
| U1 | Layout to be picked from the canvas row "New ways in": **E** (suggested) a stage rail on the left (grouped Intake, Delivery, Testing, Live, Closed, with counts and late counts) and, for the stage picked, its own filters, columns and bulk actions; "All stages (board)" opens Board A + workflow. **D** phase tabs, each a small board of two to four stages with filters per column. |
| U1b | Filters per stage, each a search-as-you-type pick list with counts: everywhere search, department, assignee (Me, my teams), business owner, overdue; Submitted: suggested by, votes; Assessing: score range, complexity; Approved: approval state, approver; Building: builder, target date; SIT: tester, result, round; UAT: sign-off due, result; Live: below expected, agent; Closed: reason, closed by, date. Filters stay in the address, so a filtered stage can be saved as a view or shared as a link. |
| U2 | List (C1 fix) and views: Assigned to me, My ideas, To assess, In testing, Overdue. |
| U3 | The idea's page (C16): layout A or B from the canvas, with an action bar showing only the person's allowed actions, and a History tab. |
| U4 | Workflow settings: a stages table (name, colour, kind, default assignee, who may act, time limit, exit checks) and an allowed-moves table. |
| U5 | Report: ideas and hours per stage, average days per stage, how often ideas are sent back, SIT and UAT pass rates. |

The earlier list (C1-C18: cost of an hour, departments, comments, files, Start building, benefits, Suggest form,
export, saved views) stays as planned and is built inside this.

## 4. Decisions for the owner

1. Ideas page layout: E (stage rail, suggested) or D (phase tabs); Board A + workflow stays as the "All stages" view.
2. Idea page layout: A (sections left, score right) or B (tabs, score right).
3. Who sees which ideas (R5): everyone sees all by default, with the team limit as an option.
4. How assignees hear of work: the bell and an "Assigned to me" view, or also a Task inbox task at every stage.
5. Built-in roles: viewer = view + suggest; bot_runner = + test; bot_creator = + build; admin = all.
