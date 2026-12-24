# Full product test: plan (23 December 2026)

Tested version: master `9dfc72f9`. Defects go in `full-test-defects-2026-12-23.md`, one row each, with how to see it, the
cause and the pages it touches. During a test pass nothing in the product is changed; fixes come in batches, from a
numbered list, after the owner's OK.

## 1. What we start from

| Area | There already | Missing |
| --- | --- | --- |
| Commands | 1,537 commands in 103 toolkits; 124 test agents use 1,533 of them (1,927 cases) | 4 commands: Excel **Add link**, and the 3 agent-to-agent commands (get card, get task, send message). Last full run: 19-20 December |
| Use cases | 59 real-world agents and 292 real-user agents, in 15 folders | One place per command where the unit test and its use cases sit together |
| Screens | About 1,090 automatic page tests | They run without real sizes, so they cannot see a squeezed table. Nothing measures the real screen |
| Work queues | Tests of one queue with one runner | Several machines at once, a machine lost in the middle, retries under load |

## 2. Rules

1. Outer to inner: page, section, sub-section, single option. A layer starts when the one before it is finished.
2. Test as a person does: click, type, press Tab and Enter, reload, go Back.
3. Every defect is confirmed on screen before it is listed, and its cause is looked for on **all** pages.
4. A fixed defect gets an automatic test, so it cannot come back unseen.
5. The owner's own data is only read. Anything that creates, changes or deletes runs on a separate test server.
6. No passwords in agents, files, chat or this repository. Credentials live in the vault; the owner types them.
7. Real accounts get test data only. Test mails go only to addresses the owner names.

## 3. Part A: screens (first)

### Layer 1: every page, from outside

44 menu pages and My account, at 5 widths: 1920, 1366, 1280, 1024 and 390 pixels. A script measures each page, then each finding is looked at.

| Check | Example of a defect |
| --- | --- |
| Space used | **Apps: the list is squeezed into 270 px with the rest of the page empty** (found by the owner) |
| Scrolling | A sideways scroll bar although there is room; the whole window scrolls sideways |
| Text | Cut off without a way to read it; spilling over its box; one word per line |
| Toolbars | Search and filters below each other although they fit on one line |
| Overlap | Two controls on top of each other |
| Reading | Text too pale for its background; names such as `run_failed` or `undefined` shown to people |
| Errors | Error text, failed requests, a page that stays on Loading |
| Names | A button or field without a name for a screen reader |

### Layer 2: main sections of each page

Every tab, list, side panel, chart and card. The same measurements, and also: empty, one row, many rows, very long
names; the list after a reload, after Back, and from a shared link.

### Layer 3: sub-sections

Every dialog, menu, picker, filter, column choice and details panel: opens, fits, scrolls inside, closes with Esc and
Cancel, keeps the focus, warns before losing typed text.

### Layer 4: single options

Every field, switch, choice and button, one page at a time:

| For each option | |
| --- | --- |
| Works | Does what its label and help say; the result shows without a reload |
| Refuses well | Empty, too long, wrong kind, a name that exists: a clear message next to the field |
| Stays | Kept after saving, reloading and signing in again |
| Rights | Checked as administrator, builder, runner user and auditor |
| Two people | Two people saving the same thing: nothing is lost without a word |
| Other languages | Names in other scripts, other date and number formats, another time zone |

### Page order

| Step | Pages |
| --- | --- |
| A1 | Build: Agents (Public, Private), the editor, Apps, AI building blocks (Skills, Knowledge), Ideas |
| A2 | Document Automation: overview, process, stages, review, test lab, engines |
| A3 | Run: Agent activity, Workflow runs, Start agents (4 tabs), Work queues, Task inbox, My apps, Runners (2 tabs), One Chat |
| A4 | Manage: People (3), Security (3), Connections (4), Shared data (2), Agent ToolKits, Platform (4) |
| A5 | Monitor: Overview (2), Operations (2), Business, Alerts (2), AI governance (2) |
| A6 | Top bar, search, notifications, help, My account, sign-in, sign-out |
| A7 | Studio on its own, and the assistant |

## 4. Part B: commands that need no sign-in

### Folders

One folder per toolkit, with the unit test and its use cases together. Existing agents are moved, not rebuilt.

```
Product tests/
  1 No sign-in/
    Files and folders/   File/  Folder/  CSV TXT/  XML/  JSON/  Log to file/ ...
    Office/              Excel Workbooks/  Excel Cells/  Word/  PowerPoint/  PDF/  Image/  OCR/ ...
    Data/                String/  Number/  Date and time/  List/  Dictionary/  Data Table/ ...
    Flow/                Core/  Trigger Loop/  Interrupt handlers/  Business rules/ ...
    Windows and web/     Window/  Mouse and keyboard/  Desktop objects/  Browser/  Terminal emulator/ ...
    System/              System/  Windows Services/  Scripts/  DotNet/  DLL/  Printer/  Hash and encrypt/ ...
  2 With sign-in/
    Mail and calendar/   Email/  Gmail/  Outlook mail and calendar/  Exchange/ ...
    Cloud files/         Google Drive/  Google Sheets/  OneDrive and SharePoint/  Box/ ...
    Business systems/    Salesforce/  ServiceNow/  Jira/  Slack/  Workday/  SAP/ ...
    Cloud and databases/ AWS/  Azure/  Snowflake/  Databricks/  Database/  Kafka/ ...
    AI/                  Generative AI/  Prompt Skills/  Knowledge/  Web goal agent/ ...
    Document Automation/
  3 Work queues/
  4 Item types/          Workflow/  Form/  AI agent/  API agent/  Document type/  Scripts/ ...
  5 Use cases/           Finance/  HR/  Procurement/  IT/  Customer service/
```

Inside a toolkit's folder:

| Name | What it does |
| --- | --- |
| `UT Excel Cells` | Every command, one named case each, with its expected result; ends with "47 passed, 0 failed" |
| `UT Excel Cells - wrong input` | Missing file, wrong type, empty value: the error is clear and can be caught |
| `UC Excel Cells - month-end summary` | A real job with several commands, comments and error handling |

An index lists all 1,537 commands: folder, agent, case, last result, date. A command without a passing case is red.

### Steps

1. Build the folders and move the 124 agents and the use cases that fit.
2. Add the 4 missing commands, and the wrong-input agents where there are none.
3. Run everything on the current version through One CommandCenter and a runner, not only locally.
4. Check each command in the editor too: its fields, help, defaults and what the step says in the list.
5. Screen-driving agents (13) take over mouse and keyboard: only at a time the owner agrees.

## 5. Part C: commands that need a sign-in

Two rounds: first against the local stand-in service (no real account), then against real accounts.

| Group | Needed from the owner |
| --- | --- |
| Send and read mail | A test mailbox (SMTP and IMAP) and the address that may receive test mails |
| Gmail, Google Drive, Sheets, Calendar | A test Google account, signed in through the product |
| Outlook, OneDrive, SharePoint, Teams | A Microsoft 365 test account |
| AI skills, Generative AI, Knowledge | A model connection: the local model on this PC first, a cloud key if wanted |
| Document Automation | Nothing: the local installation and the 26 sample documents |
| Databases | Nothing: the SQL Server test database; PostgreSQL in a container |
| Salesforce, ServiceNow, Jira, Slack, Box and others | Only those the owner has; the rest stay on the stand-in and are marked **stand-in only** |
| SAP | A test system, or marked **not tested** |

## 6. Part D: work queues on several machines

### Set-up

A separate server with its own database, and 5 runners that are separate machines to the product:

| Machine | What it is |
| --- | --- |
| M1 | This PC (Windows) |
| M2, M3, M4 | Linux runners in containers: own name, own network, can be stopped or cut off without warning |
| M5 | A runner on the hosted Dev server, for the slow and distant case |

A second Windows machine is needed only for screen work from a queue. It can be a virtual machine on this PC or on
another one: the owner decides when we get there.

### Scenarios

| # | Scenario | Must be true at the end |
| --- | --- | --- |
| Q1 | 1,000 items, 4 machines | Every item done once: none lost, none twice; the work is shared out |
| Q2 | Priorities mixed, urgent items added in the middle | Urgent first, then oldest first |
| Q3 | A machine is switched off during an item | The item is given to another machine or marked failed as set; the machine rejoins |
| Q4 | The network is cut for 2 minutes, then returns | The item is not done twice |
| Q5 | The server is restarted during processing | Processing goes on by itself; counts are right |
| Q6 | Items that fail: 3 attempts, waits that double, then the dead-letter queue | Attempts, times and the move are right |
| Q7 | Business error against system error | A business error is not tried again |
| Q8 | To validate: a person corrects and approves, another rejects | Approved goes on with the new values |
| Q9 | Defer until a time, stop and start processing, unlock | As the documentation says |
| Q10 | Service level passed | Shown as overdue; the alert is sent once |
| Q11 | Adding items: by hand, JSON, CSV, Excel, API, from an agent; duplicates; 10,000 rows; bad rows | Right counts; bad rows named |
| Q12 | An agent takes items itself (Work queue commands) on 4 machines at once | No item is given to two machines |
| Q13 | Owner, participant, consumer and an outsider | Each can do only what the place allows |
| Q14 | Two people change the same items; an item is deleted while it runs | A clear message, nothing broken |
| Q15 | Pool changed, machine drained, agent updated during processing | The next items use the new setting |
| Q16 | Export, import, retention, delete | The copy is the same; old items go when they should |
| Q17 | Two servers on one database | One of them hands out the work; the other takes over |

Q1, Q3, Q5 and Q12 run on SQL Server and on PostgreSQL.

## 7. Part E: the product as a whole

| Area | Questions |
| --- | --- |
| Load | 5,000 agents, 100,000 runs, 50 people signed in: which pages become slow? |
| Failure | Database away, disk full, model or mail server not answering: is it said clearly, does it recover? |
| Moving parts | Update with work in progress; backup and restore; an older runner with a newer server |
| Same everywhere | One way to do lists, filters, dialogs, dates and errors; the same rule in the screen, the API and the runner |
| Rights | Every API call as each role; nothing is hidden only by leaving out a button |
| Separate parts | Each part can be switched off without breaking another |
| Long-running | Schedules, triggers and waiting agents over a night, over a restart and over a clock change |

Security weaknesses found here are kept in the private folder, not in this public repository.

## 8. Order and end

| Step | Content | Needs the owner |
| --- | --- | --- |
| 1 | Part A, layer 1, all pages | - |
| 2 | Defect list 1, then fixes | OK to the list |
| 3 | Part A, layers 2 to 4, in page order A1 to A7; a defect list after each | OK to each list |
| 4 | Part B: folders, missing tests, full run | A time for the 13 screen agents |
| 5 | Part C: stand-in, then real accounts | The accounts of section 5 |
| 6 | Part D: queues | Docker Desktop started |
| 7 | Part E | - |

Finished means: every page, option and command has a result; every defect is fixed and tested again, or the owner has
decided to leave it.
