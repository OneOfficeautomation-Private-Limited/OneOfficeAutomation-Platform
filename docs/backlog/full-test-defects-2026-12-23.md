# Full product test: defects

Plan: `full-test-plan-2026-12-23.md`. Tested version: master `9dfc72f9`, on a local installation, signed in as administrator.

## List 1: Part A, layer 1 (every page from outside)

Measured: 44 menu pages at 1920, 1366, 1280, 1024 and 390 pixels; text contrast and text size at 1366. 16 page views were
also looked at. Nothing was changed.

Not covered yet: Private agents, the editor, My account, sign-in, Help, Studio on its own (steps A1, A6, A7); other roles
than administrator; empty and very full lists (layer 2). Contrast was not measured on see-through or picture backgrounds.

### Defects

| # | Weight | Where | What a person sees | Cause |
| --- | --- | --- | --- | --- |
| L1-01 | High | Apps, every width above phone | The list and its filters are squeezed into 270 px; the rest of the page is empty | The page always keeps a column for the folder panel, but draws the panel only when an app is in a folder. The list then lands in the panel's column |
| L1-02 | High | App connections > Mail accounts | The table leaves 380 px empty on the right; at 1024 it is 366 px wide and needs a sideways scroll bar | The same mistake: room is kept for the details panel when no account is picked |
| L1-03 | High | All grouped pages, phone width | Some tabs are missing (Upcoming runs, Audit trail, Outside tools, Event subscriptions). They sit on a second row that is hidden behind a 1-row strip | The tab strip breaks into rows inside a box one row high |
| L1-04 | Medium | 11 lists at 1366: Agents, Document Automation, AI agents, AI governance, Triggers, Model connections, Task inbox, Schedules, Agent APIs, Templates, Runner machines | A sideways scroll bar; the last columns and the row menu are out of sight. Worst: AI agents (466 px), AI governance (412), Document Automation (392), Agents (306), Triggers (297) | Too many columns shown at first, and wide fixed columns |
| L1-05 | Medium | Agents and other folder trees | Long folder names push the number of agents out of sight, and there is no hint with the full name | The name does not shrink; the count is pushed over the edge |
| L1-06 | Medium | Dashboards at 1024 and below | The whole page scrolls sideways; Latest runs sticks out of its card | The table there has no scroll box of its own |
| L1-07 | Medium | Phone width: Agent activity, Schedules, Task inbox, My apps, Runner machines, Users, Audit trail, Model names, Licenses, Templates, Status, Dashboards | The page scrolls sideways | Buttons on one line that does not break; Model names has a table without a scroll box; Templates has a long address that does not break |
| L1-08 | Medium | Status and Dashboards | Labels of the figures are cut without a hint: "Average successful run time" already at 1366, nearly all on a phone ("Ope", "Com", "Faile") | Fixed number of figures per row |
| L1-09 | Low | Every list with agents | The agent's name stands about 5 px higher than its icon, so rows look crooked | The icon and the name are lined up differently |
| L1-10 | Low | Agents, Task inbox, AI governance at 1366 | One or two filters drop to a second line although there is free room beside them | The right-hand tools take their room first |
| L1-11 | Low | AI governance | Purpose shows `studio_assistant` and Model shows `openai_compatible/...`: inside names, not words | The stored value is shown as it is |
| L1-12 | Low | Whole product | Dates are written in several ways: "11/26/2026, 1:03:35 AM", "Dec 22 09:07 AM", "Nov 29, 8:1..", "25 days ago" | About 20 different ways of writing dates in the code instead of one |
| L1-13 | Low | Apps | Two lines close together under the title | The heading and the list body each draw one |
| L1-14 | Low | Document Automation | The line under the title starts with a loose dot because Help is missing there | The dot is drawn without the link before it |
| L1-15 | Low | AI governance | The path reads "AI governance > AI governance"; the figures end in a half-empty second row | Group and page have the same name; 8 figures in rows of 6 |
| L1-16 | Low | Licenses | "Licenses" in the menu, "licence" on the page; an extra empty column in the Seats table | Two spellings; an empty heading for the row menu |

### Fixed, 23 December

All 16. The new screens were measured on the same data at the same five widths with `docs/research/tools/measure-pages.js`
(it only opens pages; use it again after each round):

- No page scrolls sideways at any width, and no list is squeezed.
- At 1366 and 1920 every list fits. Below 1366 a wide table scrolls in its own box, with the row menu always in view.
- To fit 1366, minor columns show above 1440 pixels only: Triggers: Listens on, Times fired; Agent APIs: Waits
  up to; AI agents: AI steps, Tokens, Feedback; AI governance: Tools used, Fingerprint. Their
  values stay in the details or in Export CSV. Document Automation shows Today and Rejected per process above 1500 pixels.
- L1-12: lists write times one way ("Dec 22, 9:07 AM", the year only when it is another one), in the person's own language
  and clock, from one place in the code. Audit records keep the seconds.
- L1-16: "license" is the one spelling on screens and in the user and functional guides. Stored names keep theirs.

### For the owner to decide

| # | Where | What | Choice |
| --- | --- | --- | --- |
| L1-D1 | Templates | "The store's template catalogue cannot be reached (HTTP 401)": the store has asked for a sign-in since 11 December, so no installation can read its catalogue | Make only the catalogue file public, or leave the store closed and hide the message until it opens |

### In order

No failed request on any page. No page stuck on Loading. No `undefined` or `NaN`. No button or field without a name.
No text paler than the accessibility rule allows. All 44 pages fit at 1920 except Apps and long folder names.

## List 2: layers 2 and 3 (every tab, window and menu)

`deepPages()` of `docs/research/tools/measure-pages.js` opened, at 1366 pixels and as administrator, every tab and in it
the buttons, the menu of the first rows and the first row, on the 44 pages: about 45 tabs, 560 windows and 40 menus. The
server in front refused every change, so nothing was saved. My account and Notifications were looked at by hand.

Not covered: the editor and Studio on its own (they save when they open a file: test server), phone width, windows that
first need a filled form, what a window does after Save (layer 4), other roles, empty and very full lists.

| # | Weight | Where | What a person saw | Fixed by |
| --- | --- | --- | --- | --- |
| L2-01 | High | A trigger's window | No tabs: an empty strip, so History and Waiting to start could not be opened | A tab strip never folds below one row, in any window |
| L2-02 | Medium | Agent activity > Completed, Business > Value | Sideways scroll; the error message or the money out of sight | Activity: End time and Healed start hidden on a laptop (Columns shows them). Value: minor columns above 1440 pixels |
| L2-03 | Low | Business, AI governance, Operations | Cards stood 20 pixels further in than the figures above them; "11-26" as a date; a gap before a full stop | One edge, dates as everywhere, sentences as sentences |
| L2-04 | Low | Agents > Public | Type column pushed others out of sight | Starts hidden on a laptop (the icon says it; Columns shows it) |
| L2-05 | Medium | Agents > Private | "New" as a wide white box without a border | The editor's status bar used the same style name |
| L3-01 | Medium | 22 details panels (user, role, credential, run, audit record...) | With the keyboard, one started again at the top of the page after opening a row | The panel takes the keyboard when it opens |
| L3-02 | Medium | Edit windows whose name is locked (model connection, shared value) | No field had the cursor, so typing did nothing | The first field that can change gets it |
| L3-03 | Medium | Filter windows | Period, Due and others did not close with Esc; a long one stuck out below the window | They take the keyboard, and stay inside the window |
| L3-04 | Medium | Create role, a role | Tick boxes torn from their names; long names cut | Names break beside their tick box |
| L3-05 | Low | AI governance > an AI agent | Ten columns in a panel for five | A wider panel |
| L3-06 | Low | Create policy | What a rule checks was cut off without a hint | The text breaks |
| L3-07 | Low | Toolkit connections, Task inbox, policy settings | `timeout_seconds`, `document_id`, `min steps` as labels | Written as words |

## List 3: layer 4 (the editor, single options, other roles, phone width)

Made on a separate test server with about 230 users, 130 shared values, long names and names in other scripts. Every tab,
window, menu and step kind of the editor; the forms for new things with right, wrong, too long and empty input; saving,
reading back, eight people creating the same name at once; and what an administrator, a builder, a runner user and a
viewer may see and do.

| # | Weight | Where | What a person saw | Fixed by |
| --- | --- | --- | --- | --- |
| L4-01 | High | Agents, folders, shared values, calendars, connections, downloads | A name in German, Japanese, Arabic or any script but English was refused | Letters of every language are allowed; the file gets a safe inner id |
| L4-02 | Medium | Editor | The bar above the steps lost buttons in a narrow window | It breaks to a second line |
| L4-03 | Low | Editor | Line numbers above 99 ran into the step icon | The column grows with the number |
| L4-04 | Medium | Editor > choose a variable | The list did not take the keyboard, Esc did nothing; types shown as `String` | It takes the keyboard; types in words |
| L4-05 | Low | Editor | The step count left out steps in folded blocks | It counts all |
| L4-06 | Medium | New agent, new folder | Names Windows cannot store (`CON`, a dot at the end) or very long ones were accepted | Refused with the reason |
| L4-07 | Medium | Every form | A text that is too long answered with a database error | The message names the text and its limit |
| L4-08 | Medium | Every form | Wrong kinds of values answered "Server error", or were saved as "null" | A plain refusal; the detail goes to the server log |
| L4-09 | High | Form editor, Task inbox | A password field was shown as Text, its Type box was empty, and in the Task inbox the password was readable while typed | "Password (hidden while typed)" is a kind of field; the inbox hides it and shows help texts |
| L4-10 | Low | Form, object and workflow editor | Settings stood without room between them; "Add a field" broke over two lines | Room between them, one line |
| L4-11 | Low | Workflow > Who does what | The table used half the page | The full width |
| L4-12 | Medium | Agents > Private on a phone | The folders took the width; the list was unreadable | Folders start folded on a phone |
| L4-13 | Low | Sign-in | No cursor in the first box, another blue than the product, the button's word at the left edge | All three |
| L4-14 | Medium | `ooa manifest`, `ooa run` and others written to a file or read by another program | Written in Windows' own characters: broken JSON for every reader that expects UTF-8 | UTF-8 when the output is not a console window |
| L4-15 | Low | Steps, runners and settings that cannot reach an address | "Cannot reach ...: null" or a Java class name | One place in the code says why: refused, unknown name, no answer in time |
| L4-16 | Low | Steps given wrong data | "Cannot convert ... to Number" did not say which field; Round with a huge number of decimals and Group and summarize with an empty entry showed inner words | The field is named; both answer in words |

Also: names of rules in Problems and the message after a capture that times out are written in words, once.

## List 4: Part D, work queues on several machines

Made on the separate test server with four runners, each its own registration, program and network line, so that one can
be killed or cut off in the middle of an item. A recorder outside the product noted when each item began and ended.

| # | Weight | Where | What a person saw | Fixed by |
| --- | --- | --- | --- | --- |
| L5-01 | High | Every run, on every runner | 12 to 13 seconds for an agent whose steps take 0.1 second: the result was sent only after the small run window had closed (3 seconds, 8 after a failure), and each run loaded the program and all toolkits from nothing | The result goes at once; toolkits are described once; while runs keep coming the next one's worker is already loaded (it ends after 5 idle minutes, before an update and when memory is short) |
| L5-02 | High | A runner that stops and starts again within 2 minutes | Its run stayed "running" for good, the item was stuck and the runner got no more work | The runner says what it runs and how long it is up; a run from before the start is ended and its item tried again (seen: 9 seconds) |
| L5-03 | High | The line is cut for more than half a minute as an item ends | The finished result was thrown away after 6 tries; its last log lines were lost | The result is kept on disk and sent when One CommandCenter answers, also after a restart of the runner |
| L5-04 | High | The line is cut for more than 2 minutes | The item went to another machine, but the first one kept working on it too | The first one is stopped as soon as its line is back |
| L5-05 | High | Agents that take items themselves (Get next item) | When such an agent failed or its machine died, the item stayed "in progress" for up to 24 hours | It is tried again, or fails, as soon as the run ends (index in schema 59) |
| L5-06 | Medium | A run lost with its runner | No failure mail, callback or workflow follow-up, unlike any other failed run | All ends of a run follow the same path |
| L5-07 | High | Items added together | Not worked on in the order of the file: many shared one time stamp | Every item is later than the one before it |
| L5-08 | High | CSV with semicolons or tabs (what spreadsheet programs write in many countries); also People and Shared values | One broken column | The separator is read from the first line |
| L5-09 | High | CSV and text files not saved as UTF-8 | Letters outside English became "�" and were saved that way | The file is read in the code page of the person's language |
| L5-10 | Medium | CSV with more values than columns, a column twice, a column without a name, a quotation mark never closed | Data was dropped or swallowed without a word | Refused, naming the row or column |
| L5-11 | Medium | Excel file with times | "2027-01-31 14:30" lost its time; "08:05" became 1899-12-31 | Dates keep their time; a time alone stays a time |
| L5-12 | Medium | Two people change the same item | The second overwrote the first without a word | "... has changed this item since you opened it" |
| L5-13 | Low | Changing an item through the API with a wrong field; 1.5 attempts | Answered "ok" and ignored, or cut to 1 | Refused with the reason |
| L5-14 | Low | Runner's log; Salesforce steps | A time ending in :00 lost its seconds; Salesforce refuses such a value | Always written with seconds |
| L5-15 | Low | Network messages | "the connection to was refused", "header parser received no bytes" | Whole sentences in plain words |

### Scenarios

| # | Result |
| --- | --- |
| Q1 sharing | Each item once, 13 to 14 of 50 a machine. Run with 200, 60 and 45 items instead of 1,000. From 17.6 to 29 items a minute for four runners on one PC, where the processor is the limit |
| Q2 order, priority, deadline; Q6 retries with doubling waits and dead letter; Q9 defer, hours, limit, stop | As set |
| Q3 machine killed; Q4 line cut 70 and 135 seconds; Q5 server restarted | Nothing lost, nothing finished twice |
| Q7 business error, Q8 validation | Covered by the automatic tests, not repeated on the four machines |
| Q10 overdue alert | Raised once for two late items; closed by itself some checks after they were gone |
| Q11 ways to add | JSON, CSV (10,000 rows in about 1 second), Excel, API, agents |
| Q12 agents take items on 4 machines | 61 items, each once; also with a machine killed while it held one |
| Q13 members | Owner, participant, consumer, remover and outsider can do only what they should |
| Q14 edits and deleting during a run; Q15 pool changed, maintenance; Q16 export, import, encrypted queue | As they should; retention was not tried |
| Q17 two servers on one database | Automatic test: 80 items from both at once, each once |

Not done: machines that are really separate (containers or virtual machines) and an update of the runner while a queue
works. SQL Server and PostgreSQL: the automatic tests run on both in the checks of each change, the four runners used
the built-in database.

## List 5: Part B, the commands run through One CommandCenter

Until now most command agents had only run on their own (`ooa run`). Here all of them except the screen agents and SAP ran
from One CommandCenter on four runners, with credentials from its vault, its saved connections, shared values, data store
and work queues; Email for the first time against a mail server (a stand-in on this computer), Document Automation against
a DocFlow of its own. The outside services were stand-ins; real accounts are Part C.

| # | Weight | Where | What a person saw | Fixed by |
| --- | --- | --- | --- | --- |
| L6-01 | High | Data store commands, agents in a long folder | "The changed by is too long to save: at most 80 characters fit": such an agent could not add or change any record | A long agent name loses its beginning in "changed by"; the same for long runner names in the audit trail and the item history |
| L6-02 | Medium | OCR commands, a file that is no picture | The text of the file came back as the error message | "Not a readable image", with the formats it takes |
| L6-03 | Low | PowerPoint, Word and Excel: open | Inner words of a library for a wrong or damaged file | "it is an Excel workbook, not a PowerPoint presentation", "it is empty", "another program has it open" and so on |
| L6-04 | Low | Checking in a script, prompt skill or object repository through Studio's API | "ClassCastException" or "Invalid JSON" | Says what can be checked in, and where shared files go |
| L6-05 | Medium | Checking in a workflow or form | In a folder path over about 90 characters: "The bot id is too long". A new one made where another had been moved away was refused as a duplicate | Long paths get a short id; a moved workflow keeps its own id, and the new one gets another |
| L6-06 | High | Studio: Files from One CommandCenter | A file listed there never went to the runner: the step ended with "not found". Only `requires.files`, written by hand, worked | Both lists go to the runner, and so do the files of the agents an agent calls |
| L6-07 | Low | Script commands, a script only on the maker's computer | "Check the path." | Says how to keep the script in One CommandCenter and send it along with the agent |

Three tests were corrected as well: Email cases now begin with an empty mailbox, the workflow test gives a reason when it
cancels (now required), and the holiday calendar case accepts the answer of a connected runner.

Result after the fixes: 141 of 141 agents pass, 1,750 cases, plus 1,377 tries with wrong input. Open: SAP (needs an SAP
system), and the real accounts of Part C.

The 13 agents that move the mouse and keyboard ran one by one in the night of 23 December: 12 pass. In the 13th, 22 of 23
cases pass; blocking the mouse and keyboard needs administrator rights on the runner.

### Real use cases through One CommandCenter

- **59 business processes:** all 8 main processes pass. Two steps (RW05-B6, RW07-B6) only pass inside their process,
  because they check or undo the step before. The part of RW04-B1 that signs in to a public demo shop was not read: it needs
  its password.
- **292 agents that use every command in real jobs:** 280 were run, and 249 end as designed (192 succeed, 57
  stop with the business error they are built to show). The other 31:

  | Reason | Agents |
  | --- | --- |
  | Tools and flows that only run when another agent or a person gives the input | 5: Answer order questions, Check invoice, Classify incoming e-mail, Get order status, tool Look up order |
  | Real account or service needed (Part C) | 9: 03.11, 05.01, 05.02, 05.03, 07.11, 09.14, 09.21, 10.29, 13.09 |
  | Another program, folder or browser extension must be there first | 9: 04.19, 04.20, 05.08, 05.09, 06.03, 07.09, 09.16, 13.06, 13.23 |
  | A person at the computer | 2: 06.05, 14.04 |
  | Administrator rights or another screen | 3: 03.03, 07.10, 13.04 |
  | The test itself: the scripted AI model gives a fixed answer (09.27), Notepad was already open (09.10), files the agent never makes (13.26) | 3 |

- **Not run:** 12 other agents that need a person at the computer or an SAP system.

