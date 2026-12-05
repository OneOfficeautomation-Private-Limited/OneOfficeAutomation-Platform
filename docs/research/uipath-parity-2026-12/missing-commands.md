# Missing and partial commands vs UiPath (3 Dec 2026)

Every UiPath activity (1,800, from docs.uipath.com activity indexes, checked against the packages installed with UiPath Studio 27.0 on this PC) compared with every OOA command (1,538 in docs/reference/toolkits). Verdicts: match, partial (OOA does part), missing, not applicable (classic duplicates and UiPath-only plumbing). Wording is our own.

| Verdict | Count |
| --- | --- |
| match | 817 |
| missing | 441 |
| partial | 290 |
| not_applicable | 252 |

Ids: **M** = missing (new command), **P** = partial (upgrade an existing command). Sizes S/M/L. Data: `data/cmp-all.json`.

## B1 Core, jobs, tasks and testing (25 missing, 76 partial)

### ooa.longrunning

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M001 | Add Task Comment | Persistence.Activities | Add a comment to a Task inbox task | S |  |
| M002 | Assign Tasks | Persistence.Activities | Assign or reassign Task inbox tasks to a user or role from an agent | S |  |
| M003 | Complete Task | Persistence.Activities | Complete a Task inbox task from an agent with an outcome and field values | S |  |
| M004 | Forward Task | Persistence.Activities | Forward a Task inbox task to another user with a note | S |  |
| M005 | Get App Tasks | Persistence.Activities | Same List tasks command with a kind filter for app-backed tasks | S |  |
| M006 | Get Form Tasks | Persistence.Activities | List Task inbox tasks with filters (status, assignee, title, dates, kind) as a table | S |  |
| M007 | Get Task Data | Persistence.Activities | Get task: read a Task inbox task's status, assignee, data and answers by id without suspending | S |  |
| M008 | Update Task Labels | Persistence.Activities | Add or remove labels on a Task inbox task, for filtering | S |  |
| M009 | Wait for Calendar Event Replied and Resume | GSuite.Activities | Wait (suspended) until an attendee replies to an event; needs attendee response status first | M |  |
| M010 | Wait for Calendar Event Replied and Resume | MicrosoftOffice365.Activities | Wait (suspended) until an attendee replies to an event; needs attendee response status first | M |  |
| M011 | Wait for Task Completed and Resume | GSuite.Activities | Wait (suspended) until a Google Tasks task is completed; needs Google Tasks commands | M |  |
| M012 | Wait for Task Created and Resume | GSuite.Activities | Wait (suspended) until a Google Tasks task is created; needs Google Tasks commands | M |  |
| P013 | Configure task timer | Persistence.Activities | Due time is set only when the task is created (due_hours); no step to set or change a task's due time or escalation later | S | ooa.longrunning/create_task |
| P014 | Create App Task | Persistence.Activities | Tasks are approvals or designer forms only; no task backed by a richer app page | M | ooa.longrunning/create_task |
| P015 | Create External Task | Persistence.Activities | A callback URL works, but it is not a Task inbox task that people can see, assign or track | S | ooa.longrunning/create_callback, ooa.longrunning/wait_for_callback |
| P016 | Wait For App Task And Resume | Persistence.Activities | Waits for any Task inbox task; app-backed tasks do not exist (see Create App Task) | S | ooa.longrunning/wait_for_task |
| P017 | Wait for Calendar Event Created and Resume | GSuite.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P018 | Wait for Calendar Event Created and Resume | MicrosoftOffice365.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P019 | Wait for Calendar Event Received and Resume | GSuite.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P020 | Wait for Calendar Event Received and Resume | MicrosoftOffice365.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P021 | Wait for Calendar Event Updated and Resume | GSuite.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P022 | Wait for Calendar Event Updated and Resume | MicrosoftOffice365.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P023 | Wait for Cell in Worksheet Updated and Resume | MicrosoftOffice365.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner; cell-level change is not detected | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P024 | Wait for Classification Validation Task and Resume | DocumentUnderstanding.Activities | No suspend-and-resume on a document review | S | ooa.documents/wait_for_document |
| P025 | Wait for Email Received and Resume | GSuite.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P026 | Wait for Email Received and Resume | MicrosoftOffice365.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P027 | Wait for Email Sent and Resume | GSuite.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P028 | Wait for Email Sent and Resume | MicrosoftOffice365.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P029 | Wait for File Created and Resume | GSuite.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P030 | Wait for File Created and Resume | MicrosoftOffice365.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P031 | Wait for File Updated and Resume | GSuite.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P032 | Wait for File Updated and Resume | MicrosoftOffice365.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P033 | Wait for Folder Created and Resume | GSuite.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P034 | Wait for List Item Added and Resume | MicrosoftOffice365.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P035 | Wait for List Item Updated and Resume | MicrosoftOffice365.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P036 | Wait for Row Added to the Bottom of a Sheet | GSuite.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P037 | Wait for Row Added to the Bottom of a Table and Resume | MicrosoftOffice365.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P038 | Wait for Sheet Cell Updated and Resume | GSuite.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner; cell-level change is not detected | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P039 | Wait for Sheet Created and Resume | GSuite.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P040 | Wait for Validation Task and Resume | DocumentUnderstanding.Activities | Polls and holds the runner (max 24 h); Suspend until has no document kind, so the run cannot be suspended until the review ends (the "Review approved" trigger can start a new agent instead) | S | ooa.documents/wait_for_document |
| P041 | Wait for Worksheet Created and Resume | MicrosoftOffice365.Activities | suspend_until has no kind for a connector event; Trigger Loop 'new_items' can wait for it but keeps the runner busy. Add a polled event kind (source command + key) to Suspend until so the run frees its runner | M | ooa.longrunning/suspend_until, ooa.triggerloop/new_items |
| P042 | Wait for an Event on Microsoft Azure Active Directory and Resume | IntegrationService.Activities | Can suspend until a callback URL is called, but cannot subscribe to a Microsoft Graph change notification and resume on that directory event | M | ooa.longrunning/wait_for_callback, ooa.longrunning/suspend_until |
| P043 | Wait for an Event on UiPath GenAI Activities and Resume | IntegrationService.Activities | Suspend until has no knowledge-base kind; indexing is synchronous instead | S | ooa.knowledge/build_index |
| P044 | Wait for an Event on {Connector} and Resume | IntegrationService.Activities | Waits for a callback URL only; no subscription to a connector's vendor event (webhook registration) that resumes the run when it fires | M | ooa.longrunning/wait_for_callback, ooa.longrunning/suspend_until |

### ooa.testing

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M045 | Attach Document | Testing.Activities | Attach a file (screenshot, export) to the current test case result in One CommandCenter | S |  |
| M046 | Generate Address | Testing.Activities | Generate a realistic random postal address for a chosen country, for test data | M |  |
| M047 | Generate Given Name | Testing.Activities | Generate a random given name (optionally by country/gender), for test data | S |  |
| M048 | Generate Last Name | Testing.Activities | Generate a random surname (optionally by country), for test data | S |  |
| M049 | Verify Expression | Testing.Activities | Verify expression: check a condition, record pass/fail with a message (and optional screenshot) in the test result, and optionally carry on | S |  |
| M050 | Verify Expression With Operator | Testing.Activities | Verify with operator: compare two values with =, <>, <, >, contains, regex and record the outcome in the test result | S |  |
| M051 | Verify Range | Testing.Activities | Verify range: check a value is inside or outside two bounds and record the outcome in the test result | S |  |
| P052 | Check False | System.Activities | Same as Check True: no one-step assert that the condition is false | S | core/if, core/throw |
| P053 | Check True | System.Activities | Two steps today; add a one-step check (assert) that fails with a clear test error and records the result for test runs | S | core/if, core/throw |
| P054 | Verify Control Attribute | Testing.Activities | Conditions exist but no verify step that checks any attribute of a captured element and records pass/fail in a test result | S | ooa.browser/element_text, ooa.desktop_ui/object_exists |

### core

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M055 | Should Stop | System.Activities | Condition "Stop was requested" so an agent can finish the current item and end cleanly when someone presses Stop in One CommandCenter (today a stop ends the run at the next step) | S |  |
| P056 | Cancellation Scope | Workflow | Finally covers errors and Stop agent, but a cancel from One CommandCenter ends the run without a guaranteed cleanup block | S | core/try |
| P057 | Flowchart | Workflow | Steps are a list with Go to/Label jumps; no flowchart canvas where steps are boxes joined by arrows | L | core/goto, core/label |
| P058 | Launch Workflow Interactive | System.Activities | No way to run a child agent in the person's own desktop session while the parent works in a separate (background) session | L | core/run_bot |
| P059 | Parallel | System.Activities | Parallel always waits for every branch; add a completion condition that ends the other branches early once it is true | S | core/parallel |
| P060 | Parallel for each | System.Activities | Parallel runs a fixed set of branches; no loop that works the items of a list or table side by side with a concurrency limit | M | core/parallel, core/loop |
| P061 | Retry Scope | System.Activities | Step retry policy works on single actions only; no block that re-runs a group of steps until a check condition is true or the attempts run out | S | core/try, core/loop |
| P062 | Timeout Scope | System.Activities | timeoutSeconds limits single leaf steps only; no time limit on a whole group of steps that stops it and raises a timeout error | S | core/step |

### ooa.jobs

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M063 | Start Job And Get Reference | Persistence.Activities | Start an agent run in One CommandCenter without waiting and return its run id, to wait on later with Wait for job | M |  |
| P064 | Orchestrator HTTP Request | System.Activities | Generic HTTP works but has no built-in sign-in as the run itself; add a step that calls the One CommandCenter API with the run's own token | S | ooa.rest/request |
| P065 | Run Job | System.Activities | Run Agent runs the child inside this run; no step that queues an agent in One CommandCenter on another runner or pool, with the choice to wait or carry on | M | core/run_bot |
| P066 | Run Job | System.Activities | Run another agent runs the child inline on the same runner; no step that starts a run on another runner or pool without waiting and returns its run id | M | core/run_bot, ooa.longrunning/wait_for_job |
| P067 | Run Parallel Process | System.Activities | No fire-and-forget start of another agent that returns its run id and lets this run carry on | M | core/parallel, core/run_bot |
| P068 | Send Email Notification | System.Activities | Sending needs SMTP settings or a saved mail account; no step that sends through One CommandCenter's own notification mail to users or roles | S | ooa.email/send |

### ooa.datetime

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P069 | Extract Date and Time from Text | System.Activities | Text to date needs the whole text and a known pattern; no step that finds a date or time anywhere in free text in common formats | S | ooa.string/extract_pattern, ooa.datetime/parse |
| P070 | Generate Random Date | Testing.Activities | No one step that returns a random date between two dates | S | ooa.number/random, ooa.datetime/add |
| P071 | Reset Timer | System.Activities | Part of the missing stopwatch (reset to zero) | S | ooa.datetime/now |
| P072 | Resume Timer | System.Activities | Part of the missing stopwatch (pause and resume without counting the pause) | S | ooa.datetime/now, ooa.datetime/difference |
| P073 | Start Timer | System.Activities | No stopwatch: elapsed time is worked out from two times; add Start/Stop/Reset/Resume timer steps with an elapsed result | S | ooa.datetime/now, ooa.datetime/difference |
| P074 | Stop Timer | System.Activities | Part of the missing stopwatch (stop and read elapsed time) | S | ooa.datetime/now, ooa.datetime/difference |

### ooa.desktop

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M075 | Hide Status Window | UIAutomation.Activities | Close the status window opened by a Show status window step | S |  |
| P076 | Copy Selected Text | UIAutomation.Activities | two steps (Ctrl+C then read clipboard); no single copy-selection step | S | ooa.desktop/press_keys, ooa.desktop/clipboard_get |
| P077 | Request Credential | Credentials.Activities | Two prompts today; no single dialog asking for user name and password together (optionally saving them to Credential Manager) | S | ooa.desktop/prompt_value, ooa.desktop/prompt_password |
| P078 | Set Clipping Region | UIAutomation.Activities | region is set on each image/OCR step; no scope that narrows the search area for the steps inside | S | ooa.image/find_on_screen, ooa.ocr/read_screen |
| P079 | Show Status Message | UIAutomation.Activities | no status window to write lines into; each notify is a separate toast | S | ooa.system/notify |
| P080 | Show Status Window | UIAutomation.Activities | only toast notifications; no small always-on-top progress window the agent keeps updating | S | ooa.system/notify |

### ooa.workload

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P081 | Add Queue Item | System.Activities | No priority or due date (deadline / postpone-until) on a new work item | S | ooa.workload/add_item |
| P082 | Add Test Data Queue Item | Testing.Activities | Work queues can hold test data, but there is no test-data queue whose items stay after use and are marked consumed, with a fixed field schema | S | ooa.workload/add_item |
| P083 | Add Transaction Item | System.Activities | No one step that adds an item and hands it straight to this run as in progress | S | ooa.workload/add_item, ooa.workload/get_next |
| P084 | Bulk Add Test Data Queue Items | Testing.Activities | Same as Add Test Data Queue Item (bulk) | S | ooa.workload/add_items |
| P085 | Get Test Data Queue Item | Testing.Activities | Taking an item locks it for processing; no read that marks a test-data item consumed while keeping it for reuse/reset | S | ooa.workload/get_next |

### ooa.insights

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P086 | Process Tracking Scope | System.Activities | Transactions record values per run; no tracked process that groups tasks across several agents and runs end to end | M | ooa.insights/open_transaction, ooa.insights/close_transaction |
| P087 | Set Task Status | System.Activities | Only an outcome per transaction; no named task statuses inside a tracked process | M | ooa.insights/close_transaction |
| P088 | Set Trace Status | System.Activities | No trace status that follows one business case across agents and runs | M | ooa.insights/close_transaction |
| P089 | Track Object | System.Activities | Values are recorded per category, not as a business object with an id linked to a tracked process | S | ooa.insights/tag_values |

### ooa.forms

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M090 | Run Form Script | Form.Activities | Run a script inside the open form (show/hide, compute fields in the page) and return its result | S |  |
| P091 | Change Form Properties | Form.Activities | Title can change and the window can be moved as any window; no form step for size, position, top-most or theme | S | ooa.forms/change_title, ooa.window/move_resize |
| P092 | Custom Input | System.Activities | Forms come from the form designer; no step that shows a custom HTML page and returns what the person entered | M | ooa.forms/display |

### ooa.string

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M093 | Create Comparison Rule | Testing.Activities | Comparison rules: define regex or wildcard parts (dates, ids) to ignore when comparing texts or PDFs | S |  |
| P094 | Compare Text | Testing.Activities | Compare says equal or not; no line/word difference report with ignore rules | M | ooa.string/compare |
| P095 | Modify Text | System.Activities | Each edit is its own step; no single step that applies a list of edits (trim, replace, case, remove) in order | S | ooa.string/replace, ooa.string/trim, ooa.string/change_case |

### ooa.vault

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P096 | Get Credential / Get Orchestrator Credential | System.Activities | A vault credential is read through a {"$credential": ...} input fixed at design time; no step that reads a credential whose name is worked out during the run | S | core/set |
| P097 | Get Secret | System.Activities | Same as Get Credential: secrets come in only as design-time vault references; no step to read a secret by a name computed at run time | S | core/set |

### ooa.datatable

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P098 | Generate Data Table from Text | System.Activities | Only one-character delimiters; no fixed-width columns, several-character separators or a separate row separator | S | ooa.datatable/from_csv_text |

### ooa.folder

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M099 | Get Folder Info | System.Activities | Get folder info: return a folder's name, parent, created and changed dates, total size and file/subfolder counts | S |  |

### ooa.log

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P100 | Report Status | System.Activities | A Windows notification pops up and goes; no lasting progress line shown in the runner's tray or One CommandCenter run view | S | ooa.system/notify |

### ooa.list

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P101 | Generate Random Value | Testing.Activities | No one step that picks a random item from a list | S | ooa.list/shuffle, ooa.list/get_item |

## B2 Office files and mail (31 missing, 24 partial)

### ooa.excel

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M102 | Change Pivot Data Source | Excel.Activities | Point an existing pivot table at a new source range or table | M |  |
| M103 | Filter Pivot Table | Excel.Activities | Filter a pivot table by the values of one field, or clear that filter | M |  |
| M104 | Insert Image Workbook | Excel.Activities | Place an image file on a sheet at a cell, optionally sized | S |  |
| M105 | Update Chart Workbook | Excel.Activities | Change an existing chart: its data range, title, axis titles, legend and type | M |  |
| M106 | Update Excel Chart | Excel.Activities | Change an existing chart: its data range, title, axis titles, legend and type | M |  |
| P107 | Append Range | Excel.Activities | No append mode: the agent must find the last used row first, then write; add an Append option to Write from Data Table | S | ooa.excel/write_table, ooa.excel/row_count |
| P108 | Append Range Workbook | Excel.Activities | No append mode: the agent must find the last used row first, then write; add an Append option to Write from Data Table | S | ooa.excel/write_table, ooa.excel/row_count |
| P109 | Auto Fill | Excel.Activities | Copies the first row/column only; does not extend a series (1,2,3 / dates / months) the way Excel AutoFill does | S | ooa.excel/fill_range |
| P110 | Auto Fit Workbook | Excel.Activities | Only columns are auto-fitted; add rows (auto row height) to the same step | S | ooa.excel/autofit_columns |
| P111 | Autofit Range | Excel.Activities | Only columns are auto-fitted; add rows (auto row height) to the same step | S | ooa.excel/autofit_columns |
| P112 | Delete Rows | Excel.Activities | Cannot delete only the visible (filtered) or only the hidden rows of a range | S | ooa.excel/delete_rows, ooa.excel/remove_duplicates, ooa.excel/remove_blank_rows |
| P113 | Delete Rows Workbook | Excel.Activities | Cannot delete only the visible (filtered) or only the hidden rows of a range | S | ooa.excel/delete_rows, ooa.excel/remove_duplicates, ooa.excel/remove_blank_rows |
| P114 | Fill Range | Excel.Activities | No single step puts one value or formula into every cell of a range; Fill only copies the first row/column | S | ooa.excel/fill_range, ooa.excel/set_cell |
| P115 | Fill Range Workbook | Excel.Activities | No single step puts one value or formula into every cell of a range; Fill only copies the first row/column | S | ooa.excel/fill_range, ooa.excel/set_cell |
| P116 | Find First or Last Data Row Workbook | Excel.Activities | Gives the last used row only; add the first data row (and per-column start/end) | S | ooa.excel/row_count |
| P117 | Find First/Last Data Row | Excel.Activities | Gives the last used row only; add the first data row (and per-column start/end) | S | ooa.excel/row_count |
| P118 | Insert Chart | Excel.Activities | Only column, bar, line and pie charts; no scatter, area, doughnut, combo etc. | S | ooa.excel/create_chart |
| P119 | Insert Chart Workbook | Excel.Activities | Only column, bar, line and pie charts; no scatter, area, doughnut, combo etc. | S | ooa.excel/create_chart |

### ooa.word

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M120 | Add Comment (Cross-platform) | Word.Activities | Add a review comment anchored to a found text or bookmark, with author name (works on the file, no Word needed) | M |  |
| M121 | Add Comment (Desktop) | Word.Activities | Add a review comment anchored to a found text or bookmark, with author name (works on the file, no Word needed) | M |  |
| M122 | Add or Update Word Sensitivity Label | Word.Activities | Write a sensitivity label into a Word document (as Excel Set sensitivity label does) | S |  |
| M123 | Disable Track Changes | Word.Activities | Turn revision tracking off in a document (and optionally accept or reject all tracked changes) | S |  |
| M124 | Enable Track Changes | Word.Activities | Turn revision tracking on in a document so later edits are recorded as tracked changes | S |  |
| M125 | Get Word Sensitivity Label | Word.Activities | Read the sensitivity label stored in a Word document | S |  |
| M126 | Set Content Property | Word.Activities | Set built-in document properties (title, author, subject, keywords) and custom properties of a Word file; also read them | S |  |
| P127 | Set Bookmark Content | Word.Activities | Can insert after a bookmark or replace found text inside it, but cannot replace the whole content of a bookmark with new text | S | ooa.word/insert_text, ooa.word/replace_text |

### ooa.pdf

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M128 | Compare PDF Documents | Testing.Activities | Compare PDF documents: compare text (and optionally layout) of two PDFs, return differences and a marked-up copy, with ignore rules | M |  |
| M129 | Convert Email to PDF | PDF.Activities | Render an email (.eml/.msg or an email from a mail step) with its headers and body to a PDF, optionally appending PDF attachments | M |  |
| M130 | Convert HTML to PDF | PDF.Activities | Render HTML text, an HTML file or a web address to a PDF file (page size, margins, header/footer) | M |  |
| M131 | Convert Text to PDF | PDF.Activities | Write plain text into a new PDF file (font, size, page size) | S |  |
| M132 | Extract Attachments from PDF | PDF.Activities | Save the files embedded in a PDF (PDF attachments / portfolio items) to a folder | S |  |
| M133 | Redact Document | IntelligentOCR.Activities | Redact a PDF: black out and remove the text of given words, patterns or extracted fields, and save a new PDF | M |  |
| P134 | Read XPS With OCR | PDF.Activities | Reads the text layer only; no OCR for XPS pages that are pictures | S | ooa.pdf/read_xps_text |

### ooa.exchange

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M135 | Create Mailbox | ExchangeServer.Activities | Create (enable) a mailbox for an existing AD user, with database and alias, through an Exchange admin session | M |  |
| M136 | Delete Mailbox | ExchangeServer.Activities | Remove or disable a user mailbox through an Exchange admin session | S |  |
| M137 | Disable Mailbox Archive | ExchangeServer.Activities | Turn off the online archive of a mailbox | S |  |
| M138 | Enable Mailbox Archive | ExchangeServer.Activities | Turn on the online archive of a mailbox | S |  |
| P139 | Create Exchange Draft | Mail.Activities | Exchange Send has no keep-as-draft option (Outlook desktop Send has one) | S | ooa.exchange/send |
| P140 | Exchange Server Scope | ExchangeServer.Activities | Connect reaches a mailbox through EWS only; no admin (Exchange Management Shell / remote PowerShell) session for mailbox administration | M | ooa.exchange/connect |

### ooa.powerpoint

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M141 | Add or Update Powerpoint Sensitivity Label | Presentations.Activities | Write a sensitivity label into a presentation (as Excel Set sensitivity label does for workbooks) | S |  |
| M142 | Get Powerpoint Sensitivity Label | Presentations.Activities | Read the sensitivity label stored in a presentation | S |  |
| P143 | Add Image or Video to Slide OpenXML | Presentations.Activities | Pictures work without PowerPoint, but adding a video needs PowerPoint installed; add a file-level video insert | S | ooa.powerpoint/insert_picture, ooa.powerpoint_desktop/insert_video |
| P144 | Format Slide Content | Presentations.Activities | Formats text only; cannot move, resize, rename or change the stacking order (bring forward/back) of a shape on a slide | M | ooa.powerpoint/format_text |
| P145 | Format Slide Content OpenXML | Presentations.Activities | Formats text only; cannot move, resize, rename or change the stacking order of a shape | M | ooa.powerpoint/format_text |

### ooa.notes (new)

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M146 | Delete IBM Notes Mail Message | Mail.Activities | HCL (IBM) Notes mail toolkit: delete a message | M |  |
| M147 | Get IBM Notes Mail Messages | Mail.Activities | HCL (IBM) Notes mail toolkit: connect to a Notes database and list/read messages of a folder | L |  |
| M148 | Move IBM Notes Mail Message | Mail.Activities | HCL (IBM) Notes mail toolkit: move a message to another folder | M |  |
| M149 | Send IBM Notes Mail Message | Mail.Activities | HCL (IBM) Notes mail toolkit: send a message with attachments | M |  |

### ooa.excel_desktop

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M150 | Get Excel Chart | Excel.Activities | Export an existing chart as an image file (PNG) or copy it to the clipboard, for mails, Word or PowerPoint | M |  |
| P151 | Invoke VBA | Excel.Activities | Runs only macros already in the workbook; cannot inject VBA code from a .bas/.txt file and run it | M | ooa.excel_desktop/run_macro |
| P152 | Refresh Pivot Table | Excel.Activities | Refreshes every pivot and connection at once; cannot refresh one named pivot table | S | ooa.excel_desktop/refresh_all |

### ooa.office_attach

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M153 | Paste Chart/Picture Into Document | Word.Activities | Paste the clipboard (a chart or picture copied from Excel) into a Word document at a marker or bookmark, using installed Word | M |  |
| P154 | Get Selected Range | Excel.Activities | No step returns the address of the whole range a person has selected in the running Excel; only the active cell | S | ooa.excel/cell_address, ooa.excel/select_range |

### ooa.email

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M155 | Get Mail Message from File | Mail.Activities | Load a saved .eml or .msg file into the same email dictionary the mail steps give (sender, recipients, subject, text, HTML, attachments), with an option to save its attachments | M |  |

### ooa.outlook_desktop

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P156 | Set Outlook Mail Categories | Mail.Activities | Adds one category only; cannot set several at once, replace or clear the categories | S | ooa.outlook_desktop/mark |

## B3 UI automation (14 missing, 48 partial)

### ooa.triggerloop

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M157 | Click Image Trigger | UIAutomation.Activities | Trigger loop that runs nested steps when the person clicks inside a region where a given picture is shown | M |  |
| M158 | Element Attribute Change Trigger | UIAutomation.Activities | Trigger loop that runs nested steps when an attribute of a captured web or desktop element changes value | M |  |
| M159 | Global Variable Changed Trigger | System.Activities | Trigger loop event that fires when a shared (global) value changes, giving old and new values | S |  |
| M160 | Notify Global Variable Changed | System.Activities | Raise a change event for a shared value inside the run so a trigger loop handler can react to it (pairs with a "shared value changed" trigger) | S |  |
| M161 | Replay User Event | UIAutomation.Activities | Let a trigger loop hold back the user event it caught and pass it on to the application after the nested steps | M |  |
| P162 | Application Event Trigger | UIAutomation.Activities | only window open/close and process start/stop; no other native app events (focus change, menu open, value change) | M | ooa.triggerloop/window_changes, ooa.triggerloop/process_starts |
| P163 | Disable Local Trigger | System.Activities | Handlers are fixed once the trigger loop starts; no step to switch one handler off during the loop | S | core/loop |
| P164 | Element State Change Trigger | UIAutomation.Activities | element appear handled by interrupt rules and windows by trigger loop; no loop for element appear/vanish/state change | M | ooa.interrupts/add_rule, ooa.triggerloop/window_changes |
| P165 | Enable Local Trigger | System.Activities | Handlers are fixed once the trigger loop starts; no step to switch one handler on during the loop | S | core/loop |
| P166 | Manual Trigger | System.Activities | A hot key or form button can start the handler; no "Run now" entry the person picks from the runner tray or assistant | S | ooa.triggerloop/key_pressed, ooa.triggerloop/form_events |
| P167 | Record Deleted | IntegrationService.Activities | Trigger loop sees new or changed items only; no event when a record is deleted | S | ooa.triggerloop/new_items |
| P168 | System Trigger | UIAutomation.Activities | key and mouse are separate loops; no single loop for any mouse or keyboard event | S | ooa.triggerloop/key_pressed, ooa.triggerloop/mouse_clicked |
| P169 | Time Trigger | System.Activities | Trigger loop has fixed intervals only; add an event that fires at a set clock time or on a schedule (daily at 09:00, cron) | S | ooa.triggerloop/timer_tick |
| P170 | User Removed from the Group | IntegrationService.Activities | Trigger loop sees new or changed items only; no event for items that disappear (member removed) | S | ooa.triggerloop/new_items |

### ooa.desktop_ui

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M171 | Inject .NET Code | UIAutomation.Activities | Run .NET code inside the target application process (to reach controls not exposed to UI Automation) | L |  |
| P172 | Anchor Base | UIAutomation.Activities | anchors exist as web self-healing fallbacks and OCR label search; no anchor targeting for desktop controls | M | ooa.browser/click, ooa.ocr/act_near_label |
| P173 | Check Element | UIAutomation.Activities | conditions exist, but no verify step that records a pass/fail test result in the run report | S | ooa.browser/element_text, ooa.browser/element_visible, ooa.desktop_ui/object_exists |
| P174 | Context Aware Anchor | UIAutomation.Activities | no context-based anchoring of desktop or web targets beyond OCR labels | M | ooa.ocr/act_near_label |
| P175 | Drag and Drop | UIAutomation.Activities | drag_to exists for web elements only; no drag and drop between desktop controls or screen points | S | ooa.browser/element_action |
| P176 | Export UI Tree | UIAutomation.Activities | no one-step dump of a whole desktop application element tree to a file | S | ooa.desktop_ui/find_objects, ooa.sap/get_children, ooa.browser/get_page_source |
| P177 | Find Relative Element | UIAutomation.Activities | offsets exist for clicks only; no step that returns the element found at an offset from another element | S | ooa.desktop_ui/get_text_at_point |
| P178 | Find Text Position | UIAutomation.Activities | no step that returns the screen position of scraped text in a desktop app | S | ooa.browser/element_action, ooa.ocr/find_text_in_image |
| P179 | Highlight | UIAutomation.Activities | web elements can be outlined; no run-time highlight of a desktop or Java control | S | ooa.browser/element_action, ooa.browser/test_object |
| P180 | Hover Text | UIAutomation.Activities | web hover by text works; no hover on scraped desktop text | S | ooa.browser/element_action, ooa.desktop/mouse_move |
| P181 | Indicate On Screen | UIAutomation.Activities | browser pick works at run time; desktop control pick is design-time only | S | ooa.browser/pick_element, ooa.window/pick_point |
| P182 | Invoke ActiveX Method | UIAutomation.Activities | creates a new COM object by ProgID; cannot call a method of an ActiveX control hosted in an application window | M | ooa.dotnet/call_com_method |

### ooa.ai_screen

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M183 | CV Highlight | UIAutomation.Activities | Outline a control found by the vision model on screen for a few seconds | S |  |
| P184 | CV Check | UIAutomation.Activities | clicks the box but does not read or set a wanted checked state | S | ooa.ai_screen/click_described |
| P185 | CV Dropdown Select | UIAutomation.Activities | needs two clicks; no AI dropdown select by option text | S | ooa.ai_screen/click_described |
| P186 | CV Extract Table | UIAutomation.Activities | no AI step that reads a table seen on screen into a Data Table | M | ooa.genai/prompt_with_images |
| P187 | CV Hover | UIAutomation.Activities | no hover option; needs Find on screen (AI) + Mouse move | S | ooa.ai_screen/find_on_screen, ooa.desktop/mouse_move |
| P188 | Extract Form Data | UIAutomation.Activities | no one-step read of all labels and values of an on-screen form; needs screenshot + vision prompt | M | ooa.genai/prompt_with_images, ooa.ai_screen/read_described |
| P189 | Extract UI Data | UIAutomation.Activities | no schema-driven extraction of structured data straight from the live screen | M | ooa.genai/prompt_with_images, ooa.genai/extract |
| P190 | Fill Form | UIAutomation.Activities | one field per step; no AI mapping of a whole data record onto an on-screen form | M | ooa.ai_screen/type_described |
| P191 | ScreenPlay | UIAutomation.Activities | goal agent works in a browser only; no AI agent that drives desktop applications from a plain-language task | L | ooa.web_agent/run |
| P192 | Update UI Element (former Set Value) | UIAutomation.Activities | text and clicks only; no AI-found setting of dropdowns, checkboxes or dates | S | ooa.ai_screen/type_described, ooa.ai_screen/click_described |

### ooa.browser

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M193 | Accessibility Check | UIAutomation.Activities | Scan the current page for accessibility problems (missing labels, contrast, roles) and return a findings table | M |  |
| M194 | Browser Dialog Scope | UIAutomation.Activities | Handle JavaScript alert/confirm/prompt dialogs in a browser session: accept or dismiss, type a prompt answer, return the dialog text | S |  |
| P195 | For Each UI Element | UIAutomation.Activities | no loop type that walks every matching element (with paging) and hands each one to the nested steps; needs Find objects + Loop | M | ooa.desktop_ui/find_objects, ooa.browser/pages, core/loop |
| P196 | Get Browser Data | UIAutomation.Activities | no step to read cookies (incl. HttpOnly) and local/session storage of the session; only via page script | S | ooa.browser/run_javascript |
| P197 | Select Multiple Items | UIAutomation.Activities | one option per step; no selection of several options of a multi-select list at once | S | ooa.browser/select_option, ooa.desktop_ui/object_action |
| P198 | Set Browser Data | UIAutomation.Activities | no step to write cookies and storage into the session (e.g. restore a sign-in); only via page script | S | ooa.browser/run_javascript |
| P199 | Set Web Attribute | UIAutomation.Activities | no dedicated step to set an attribute of a web element; only via page script | S | ooa.browser/run_javascript |
| P200 | Wait Attribute | UIAutomation.Activities | no wait-for-attribute-value setting; needs Wait until with a read | S | core/wait_until, ooa.browser/get_attribute |

### ooa.sap

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M201 | SAP Session Attributes Change Trigger | UIAutomation.Activities | Trigger loop that runs nested steps when an SAP session attribute (transaction, screen, user) changes | M |  |
| M202 | Select Dates in Calendar | UIAutomation.Activities | Select a date or date range in an SAP calendar control (GuiCalendar) | S |  |
| P203 | Click Picture on Screen | UIAutomation.Activities | no click at a point inside an SAP picture (GuiPicture) control | S | ooa.sap/click |
| P204 | Expand ALV Hierarchical Table | UIAutomation.Activities | expand works on tree controls; no expand of rows in an ALV hierarchical-sequential list | S | ooa.sap/expand_node |
| P205 | Table Cell Scope | UIAutomation.Activities | cells can be read, set and double-clicked; no ticking a checkbox or picking a dropdown inside a table cell | S | ooa.sap/set_table_cell, ooa.sap/get_table_cell, ooa.sap/double_click |

### ooa.dotnet

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M206 | Get Field | Java.Activities | Read a static or instance field of a Java class or kept Java object | S |  |
| P207 | Create Java Object | Java.Activities | object can be created only inside one call; it is not kept for later steps | M | ooa.dotnet/call_java_method |
| P208 | Java Scope | Java.Activities | each call runs in its own Java process; no Java session kept open across steps | M | ooa.dotnet/call_java_method |
| P209 | Load Jar | Java.Activities | JARs are given per call; no load-once into a kept session | S | ooa.dotnet/call_java_method |

### ooa.image

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M210 | Get Color | MicrosoftVision.Activities | Return the dominant and accent colours of a picture (can be done locally without a cloud call) | S |  |
| P211 | Find Image Matches | UIAutomation.Activities | returns one (n-th) match; no list of every place the picture appears | S | ooa.image/find_on_screen |
| P212 | Hover Image | UIAutomation.Activities | no hover option on image steps; needs Find picture + Mouse move | S | ooa.image/find_on_screen, ooa.desktop/mouse_move |

### ooa.terminal

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M213 | Get Color at Position | Terminal.Activities | Read the colour (and highlight attribute) of the character at a row and column | S |  |
| P214 | Move Cursor to Text | Terminal.Activities | two steps; no move-cursor-to-text option | S | ooa.terminal/search_field, ooa.terminal/set_cursor |
| P215 | Wait Field Text | Terminal.Activities | waits for text at a position; no wait on a field found by its label | S | ooa.terminal/wait_for_text |

### ooa.ocr

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P216 | Find OCR Text Position | UIAutomation.Activities | locate-only on the live screen needs capture + find in image; click_text clicks rather than just locating | S | ooa.desktop/capture_screen, ooa.ocr/find_text_in_image |
| P217 | Hover OCR Text | UIAutomation.Activities | no hover option on OCR text; needs capture + find + Mouse move | S | ooa.ocr/find_text_in_image, ooa.desktop/mouse_move |

### ooa.interrupts

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P218 | Close Popup | UIAutomation.Activities | rules must name the pop-up; no AI detection of unknown pop-ups | M | ooa.interrupts/add_rule, ooa.interrupts/check_now |

## B4 Microsoft 365 and Google Workspace (81 missing, 55 partial)

### ooa.microsoft365

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M219 | Add Group to Lifecycle Policy | AzureActiveDirectory.Activities | Add a group to the Microsoft 365 group expiry policy | S |  |
| M220 | Add Member To Role | AzureActiveDirectory.Activities | Add a user or service principal to an Entra ID directory role | S |  |
| M221 | Add Owner To Group | AzureActiveDirectory.Activities | Add an owner to an Entra ID group | S |  |
| M222 | Assign License | AzureActiveDirectory.Activities | Assign a Microsoft 365 licence (SKU, optional disabled plans) to a user | S |  |
| M223 | Assign Sensitivity Label | MicrosoftOffice365.Activities | Apply a Purview sensitivity label to a file in OneDrive/SharePoint (Graph assignSensitivityLabel), with justification | M |  |
| M224 | Assign Sensitivity Label To Email | MicrosoftOffice365.Activities | Apply a sensitivity label to an email (Outlook/Purview) | S |  |
| M225 | Calendar Event Replied | MicrosoftOffice365.Activities | Fire when an attendee accepts/declines: event results need attendee response status, then a watch on it | M |  |
| M226 | Create Assigned Group | AzureActiveDirectory.Activities | Create an Entra ID security or Microsoft 365 group with assigned membership, owners and members | S |  |
| M227 | Create Bucket | MicrosoftOffice365.Activities | Create a bucket in a Planner plan | S |  |
| M228 | Create Group | MicrosoftOffice365.Activities | Create a Microsoft 365 group (unified/security, owners, members, visibility) | S |  |
| M229 | Create Lifecycle Policy | AzureActiveDirectory.Activities | Create a Microsoft 365 group expiry policy (lifetime, notification email) | S |  |
| M230 | Create Plan | MicrosoftOffice365.Activities | Create a Planner plan for a Microsoft 365 group | S |  |
| M231 | Delete Bucket | MicrosoftOffice365.Activities | Delete a Planner bucket | S |  |
| M232 | Delete Group | MicrosoftOffice365.Activities | Delete a Microsoft 365 group | S |  |
| M233 | Delete Group | AzureActiveDirectory.Activities | Delete an Entra ID group (restorable for 30 days) | S |  |
| M234 | Delete Lifecycle Policy | AzureActiveDirectory.Activities | Delete a group expiry policy | S |  |
| M235 | Delete Task | MicrosoftOffice365.Activities | Delete a Planner task | S |  |
| M236 | File Check-in/Check-out | MicrosoftOffice365.Activities | Check a SharePoint file out, check it in with a comment, or discard the check-out | S |  |
| M237 | Forward Event | MicrosoftOffice365.Activities | Forward a meeting invitation to more people with a note (Graph event forward) | S |  |
| M238 | Get Calendars | MicrosoftOffice365.Activities | List the calendars of a mailbox (id, name, owner, can edit, default) | S |  |
| M239 | Get Group By Id | AzureActiveDirectory.Activities | Read one Entra ID group by id (name, type, mail, membership rule) | S |  |
| M240 | Get Sensitivity Labels | MicrosoftOffice365.Activities | List the sensitivity labels available to the user/tenant | S |  |
| M241 | Get User Roles | IntegrationService.Activities | List the directory roles of an Entra ID user | S |  |
| M242 | Is Group in Lifecycle Policy | AzureActiveDirectory.Activities | Condition: group is under the expiry policy | S |  |
| M243 | Is Member In Role | AzureActiveDirectory.Activities | Condition: user is a member of an Entra ID directory role | S |  |
| M244 | Is Owner Of Group | AzureActiveDirectory.Activities | Condition: user is an owner of an Entra ID group | S |  |
| M245 | List Buckets | MicrosoftOffice365.Activities | List the buckets of a Planner plan | S |  |
| M246 | List Direct Reports | IntegrationService.Activities | List the direct reports of an Entra ID user | S |  |
| M247 | List Directory Roles | IntegrationService.Activities | List the active directory roles of the Entra ID tenant | S |  |
| M248 | List Owners of a Group | IntegrationService.Activities | List the owners of an Entra ID group | S |  |
| M249 | List Users in Role | IntegrationService.Activities | List the members of an Entra ID directory role | S |  |
| M250 | Lists Lifecycle Policy | IntegrationService.Activities | List Microsoft 365 group expiry (lifecycle) policies | S |  |
| M251 | Remove Group From Lifecycle Policy | AzureActiveDirectory.Activities | Take a group off the expiry policy | S |  |
| M252 | Remove License | AzureActiveDirectory.Activities | Remove a Microsoft 365 licence from a user | S |  |
| M253 | Remove Member from Role | AzureActiveDirectory.Activities | Remove a member from an Entra ID directory role | S |  |
| M254 | Remove Owner From Group | AzureActiveDirectory.Activities | Remove an owner from an Entra ID group | S |  |
| M255 | Reset Password | AzureActiveDirectory.Activities | Reset an Entra ID user password to a new one from the vault, optionally forcing a change at next sign-in | S |  |
| M256 | Send Draft Email | MicrosoftOffice365.Activities | Send an existing draft email by id | S |  |
| M257 | Set Email Categories | MicrosoftOffice365.Activities | Set or clear Outlook categories on an email (categories are only read today) | S |  |
| M258 | Set Manager | AzureActiveDirectory.Activities | Set or clear the manager of an Entra ID user | S |  |
| M259 | Turn Off Automatic Replies | MicrosoftOffice365.Activities | Turn off Outlook automatic replies | S |  |
| M260 | Turn On Automatic Replies | MicrosoftOffice365.Activities | Turn on Outlook automatic replies: internal/external text, audience, scheduled start and end | S |  |
| M261 | Update Group | AzureActiveDirectory.Activities | Change Entra ID group properties (name, description, mail nickname, visibility) | S |  |
| M262 | Update Lifecycle Policy | AzureActiveDirectory.Activities | Change a group expiry policy | S |  |
| P263 | Append Range | MicrosoftOffice365.Activities | append is only to an Excel table; on a plain sheet the next empty row must be found first | S | ooa.microsoft365/excel_add_table_rows, ooa.microsoft365/excel_find_next_empty_cell |
| P264 | Bulk Add List Items | MicrosoftOffice365.Activities | one item per step; no add of many rows from a data table in one batch | S | ooa.microsoft365/create_list_item |
| P265 | Calendar Event Created | MicrosoftOffice365.Activities | in-run Trigger Loop over a fixed time window only; no One CommandCenter trigger for Outlook calendar events | M | ooa.triggerloop/new_items, ooa.microsoft365/list_events |
| P266 | Calendar Event Received | MicrosoftOffice365.Activities | in-run Trigger Loop only, and no filter for invitations from others (filter on organizer in steps); no server trigger | M | ooa.triggerloop/new_items, ooa.microsoft365/list_events |
| P267 | Calendar Event Updated | MicrosoftOffice365.Activities | event results have no last-modified time, so only changes in listed fields are seen; no server trigger | M | ooa.triggerloop/new_items, ooa.microsoft365/list_events |
| P268 | Cell in Worksheet Updated | MicrosoftOffice365.Activities | a watch over rows sees changed rows, not which cell, and only inside a run; no server trigger | M | ooa.triggerloop/new_items, ooa.microsoft365/excel_read_range |
| P269 | Copy Sheet | MicrosoftOffice365.Activities | copies within the same workbook only; not to another workbook | S | ooa.microsoft365/excel_copy_worksheet |
| P270 | Delete List Items | MicrosoftOffice365.Activities | one item per step; no delete of many items or of items matching a filter | S | ooa.microsoft365/delete_list_item |
| P271 | Email Sent | MicrosoftOffice365.Activities | in-run Trigger Loop over Sent Items only; no One CommandCenter trigger for sent mail | M | ooa.triggerloop/new_items, ooa.microsoft365/list_mail |
| P272 | File Created | MicrosoftOffice365.Activities | in-run Trigger Loop over a drive folder only; no One CommandCenter trigger for new OneDrive/SharePoint files | M | ooa.triggerloop/new_items, ooa.microsoft365/list_files |
| P273 | File Updated | MicrosoftOffice365.Activities | in-run Trigger Loop with changed field 'modified'; no One CommandCenter trigger | M | ooa.triggerloop/new_items, ooa.microsoft365/list_files |
| P274 | File or Folder Exists | MicrosoftOffice365.Activities | no yes/no exists result or condition; check a find result or catch the info step's error | S | ooa.microsoft365/get_item_info, ooa.microsoft365/find_items |
| P275 | For Each Parent Group | AzureActiveDirectory.Activities | Works for a user; no step for the parent groups of a group or device | S | ooa.microsoft365/entra_user_groups |
| P276 | Get Email Folders List | MicrosoftOffice365.Activities | no list of all mail folders (the Email and Exchange toolkits have Get folders) | S | ooa.microsoft365/mail_folder_exists |
| P277 | Get Email Thread | MicrosoftOffice365.Activities | conversation_id is returned but Find emails cannot filter by it, so a whole thread cannot be read | S | ooa.microsoft365/list_mail, ooa.microsoft365/get_mail |
| P278 | Get Event by ID | MicrosoftOffice365.Activities | no read of one event by its id (body, attendees and responses); only a list over a time window | S | ooa.microsoft365/list_events |
| P279 | Get File or Folder Metadata | MicrosoftOffice365.Activities | library columns can be read as list items, but not from a file path or id; add 'Get file properties' returning the SharePoint column values | S | ooa.microsoft365/get_list_items |
| P280 | Get Group | MicrosoftOffice365.Activities | groups are found by name prefix; no read of one group by id with owners and settings | S | ooa.microsoft365/entra_find_groups |
| P281 | Get List Info | MicrosoftOffice365.Activities | no read of a list's columns (names, types, required) and settings | S | ooa.microsoft365/list_lists |
| P282 | Get Plan | MicrosoftOffice365.Activities | no read of one plan by id (owner, buckets, categories) | S | ooa.microsoft365/list_plans |
| P283 | Get Table Range | MicrosoftOffice365.Activities | List tables gives no address; no step returns the range a table covers | S | ooa.microsoft365/excel_list_tables, ooa.microsoft365/excel_used_range |
| P284 | Get Task | MicrosoftOffice365.Activities | no read of one task by id with its details (description, checklist) | S | ooa.microsoft365/list_tasks |
| P285 | GetGroupMembersDelta | IntegrationService.Activities | New members can be found by watching the members list; no Graph delta query that also returns removed members | S | ooa.triggerloop/new_items, ooa.microsoft365/entra_group_members |
| P286 | Group Exists | AzureActiveDirectory.Activities | No yes/no condition "Entra ID group exists" | S | ooa.microsoft365/entra_find_groups |
| P287 | Is Member of Group | AzureActiveDirectory.Activities | No yes/no condition "Is member of Entra ID group" | S | ooa.microsoft365/entra_user_groups, ooa.microsoft365/entra_group_members |
| P288 | List All Records | MicrosoftOffice365.Activities | no automatic paging through a Graph list (@odata.nextLink) into one table | S | ooa.rest/request |
| P289 | List All Records | IntegrationService.Activities | No generic "list any directory object with filter and paging" step; Graph paging must be done by hand with Send request | S | ooa.rest/request, ooa.microsoft365/entra_find_users, ooa.microsoft365/entra_find_groups |
| P290 | List Item Added | MicrosoftOffice365.Activities | in-run Trigger Loop only; no One CommandCenter trigger for SharePoint list items | M | ooa.triggerloop/new_items, ooa.microsoft365/get_list_items |
| P291 | List Item Updated | MicrosoftOffice365.Activities | in-run Trigger Loop with a changed field (Modified); no server trigger | M | ooa.triggerloop/new_items, ooa.microsoft365/get_list_items |
| P292 | Microsoft 365 HTTP Request | MicrosoftOffice365.Activities | REST request can call Graph with its own OAuth settings, but no step reuses the open Microsoft 365 sign-in; add 'Call Graph API' in the Microsoft 365 toolkit | S | ooa.rest/request |
| P293 | Row Added to the Bottom of a Table | MicrosoftOffice365.Activities | rows are told apart by content, so edited rows also fire; no server trigger | M | ooa.triggerloop/new_items, ooa.microsoft365/excel_get_table_rows |
| P294 | Send Email | MicrosoftOffice365.Activities | no option to save the message as a draft instead of sending | S | ooa.microsoft365/send_mail |
| P295 | Update File or Folder Metadata | MicrosoftOffice365.Activities | library columns can be set only through the list item id; add 'Set file properties' by file path or id | S | ooa.microsoft365/update_list_item |
| P296 | User Exists | AzureActiveDirectory.Activities | No yes/no condition "Entra ID user exists" | S | ooa.microsoft365/entra_get_user |
| P297 | Worksheet Created | MicrosoftOffice365.Activities | in-run Trigger Loop only; no One CommandCenter trigger | M | ooa.triggerloop/new_items, ooa.microsoft365/excel_get_worksheets |

### ooa.google

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M298 | Apply File Labels | GSuite.Activities | Apply Drive labels (with field values) to a file | S |  |
| M299 | Auto Fill Range | GSuite.Activities | Fill a target range from the pattern of a source range (Sheets autoFill), like dragging the fill handle | S |  |
| M300 | Calendar Event Replied | GSuite.Activities | Fire when an attendee accepts/declines: event results need per-attendee response status, then a watch on it | M |  |
| M301 | Clear File Label Fields | GSuite.Activities | Clear the field values of a Drive label on a file | S |  |
| M302 | Complete Task | GSuite.Activities | Mark a Google Tasks task completed | S |  |
| M303 | Copy Sheet | GSuite.Activities | Copy a sheet (tab) within the spreadsheet or to another spreadsheet | S |  |
| M304 | Create Deployment | GSuite.Activities | Create a deployment of an Apps Script project version | S |  |
| M305 | Create Script Project | GSuite.Activities | Create an Apps Script project (bound or standalone) | S |  |
| M306 | Create Task | GSuite.Activities | Create a Google Tasks task (title, notes, due, parent, list) | S |  |
| M307 | Create Task List | GSuite.Activities | Create a Google Tasks list | S |  |
| M308 | Delete Task | GSuite.Activities | Delete a Google Tasks task | S |  |
| M309 | Delete Task List | GSuite.Activities | Delete a Google Tasks list | S |  |
| M310 | Form Response Created | GSuite.Activities | Trigger/loop when a Google Form gets a new response (needs the Forms responses command first, then Trigger Loop new_items or a server trigger) | M |  |
| M311 | Form Response Updated | GSuite.Activities | Trigger/loop when a Google Form response is edited (Forms responses command with lastSubmittedTime as the changed field) | M |  |
| M312 | Forward Event | GSuite.Activities | Forward an event invitation to more people without changing the organiser's attendee list semantics (or add attendees and notify only them) | S |  |
| M313 | Get Calendars | GSuite.Activities | List the calendars the account can see (id, name, access role, primary) | S |  |
| M314 | Get Drive Labels | GSuite.Activities | List the Drive label definitions available to the user | S |  |
| M315 | Get File Labels | GSuite.Activities | Read the Drive labels and field values applied to a file | S |  |
| M316 | Get Form Info | GSuite.Activities | Read a Google Form's questions and settings | S |  |
| M317 | Get Form Response List | GSuite.Activities | List the responses of a Google Form (since a time) as a table keyed by question | S |  |
| M318 | Get Project Content | GSuite.Activities | Read the files of an Apps Script project | S |  |
| M319 | Get Task | GSuite.Activities | Read one Google Tasks task by id | S |  |
| M320 | Get Task List | GSuite.Activities | Read one Google Tasks list by id | S |  |
| M321 | Get Task Lists | GSuite.Activities | List all Google Tasks lists | S |  |
| M322 | Get Tasks or Subtasks | GSuite.Activities | List the tasks or subtasks of a Google Tasks list, with status and due filters | S |  |
| M323 | Get Text Index | GSuite.Activities | Return the character index of a text in a Google Doc (for index-based edits) | S |  |
| M324 | Insert Image | GSuite.Activities | Insert an image (from a URL or Drive file) into a Google Doc at a position or placeholder, with size | S |  |
| M325 | Remove File Labels | GSuite.Activities | Remove Drive labels from a file | S |  |
| M326 | Rename Task List | GSuite.Activities | Rename a Google Tasks list | S |  |
| M327 | Respond to Event Invitation | GSuite.Activities | Accept, decline or tentatively accept an invitation on the signed-in user's calendar, with a note | S |  |
| M328 | Run Script | GSuite.Activities | Run a function of an Apps Script project (script id, function, parameters) and return its result | M |  |
| M329 | Task Completed | GSuite.Activities | Fire when a Google Tasks task is completed (needs Google Tasks commands first) | M |  |
| M330 | Task Created | GSuite.Activities | Fire when a Google Tasks task is created (needs Google Tasks commands first) | M |  |
| M331 | Turn Off Automatic Replies | GSuite.Activities | Turn off the Gmail vacation responder | S |  |
| M332 | Turn On Automatic Replies | GSuite.Activities | Turn on the Gmail vacation responder: subject, text/HTML, start and end, contacts/domain only | S |  |
| M333 | Update Task | GSuite.Activities | Change a Google Tasks task (title, notes, due, status) | S |  |
| M334 | Upload Script File | GSuite.Activities | Upload/replace a script file in an Apps Script project | S |  |
| P335 | Batch Document Updates | GSuite.Activities | no step that sends a raw Docs batchUpdate with the Google sign-in; possible only through REST request with its own OAuth | S | ooa.rest/request |
| P336 | Batch Spreadsheet Updates | GSuite.Activities | no step that sends a raw Sheets batchUpdate with the Google sign-in; possible only through REST request with its own OAuth | S | ooa.rest/request |
| P337 | Calendar Event Created | GSuite.Activities | works only as an in-run Trigger Loop over a fixed time window; no One CommandCenter trigger that starts an agent for Google Calendar events | M | ooa.triggerloop/new_items, ooa.google/calendar_list_events |
| P338 | Calendar Event Received | GSuite.Activities | in-run Trigger Loop only, and no filter for invitations from others (filter on organizer in steps); no server trigger | M | ooa.triggerloop/new_items, ooa.google/calendar_list_events |
| P339 | Calendar Event Updated | GSuite.Activities | event results carry no last-updated time, so only changes in listed fields are seen; no server trigger | M | ooa.triggerloop/new_items, ooa.google/calendar_list_events |
| P340 | Cell in Sheet Updated | GSuite.Activities | a watch over rows can see changed rows but not which cell changed, and only inside a run; no server trigger | M | ooa.triggerloop/new_items, ooa.google/sheets_read |
| P341 | Delete Text | GSuite.Activities | text can be removed only by matching it (replace with empty); no delete by index range | S | ooa.google/docs_replace_text |
| P342 | Email Sent | GSuite.Activities | in-run Trigger Loop over label SENT only; no One CommandCenter trigger for sent mail | M | ooa.triggerloop/new_items, ooa.google/gmail_list_messages |
| P343 | File Created | GSuite.Activities | in-run Trigger Loop over a Drive folder only; no One CommandCenter trigger for new Drive files | M | ooa.triggerloop/new_items, ooa.google/drive_list |
| P344 | File Updated | GSuite.Activities | in-run Trigger Loop with changed field 'modified'; no One CommandCenter trigger | M | ooa.triggerloop/new_items, ooa.google/drive_list |
| P345 | File or Folder Exists | GSuite.Activities | no yes/no exists result or condition; check the find result count or catch the info step's error | S | ooa.google/drive_find_items, ooa.google/drive_get_file_info |
| P346 | Folder Created | GSuite.Activities | in-run Trigger Loop only; no One CommandCenter trigger for new Drive folders | M | ooa.triggerloop/new_items, ooa.google/drive_find_items |
| P347 | Get Document Data | GSuite.Activities | only plain text; no document structure (title, revision, headings, tables, inline objects) | S | ooa.google/docs_read_text |
| P348 | Get Email Thread | GSuite.Activities | thread_id is returned but no step reads every message of one thread | S | ooa.google/gmail_list_messages |
| P349 | Get Event by ID | GSuite.Activities | no read of one event by its id; only a list over a time window | S | ooa.google/calendar_list_events |
| P350 | Get Gmail Labels List | GSuite.Activities | no list of all labels (name, id, type, counts); only a check of one label | S | ooa.google/gmail_label_exists |
| P351 | Google Workspace HTTP Request | GSuite.Activities | REST request can call Google APIs with its own OAuth settings, but no step reuses the open Google Workspace sign-in; add 'Call Google API' in the Google toolkit | S | ooa.rest/request |
| P352 | Row Added to the Bottom of a Sheet | GSuite.Activities | rows are told apart by content, so edited rows also fire; no server trigger | M | ooa.triggerloop/new_items, ooa.google/sheets_read |
| P353 | Sheet Created | GSuite.Activities | in-run Trigger Loop only; no One CommandCenter trigger | M | ooa.triggerloop/new_items, ooa.google/sheets_list_sheets |
| P354 | Write Text | GSuite.Activities | text can only be added at the end; no insert at an index, after a match or at the start | S | ooa.google/docs_append_text |

## B5 Cloud storage, identity and VMs (AWS, Azure) (128 missing, 19 partial)

### ooa.aws_iam

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M355 | Add Role to Instance Profile | AmazonWebServices.Activities | Add an IAM role to an instance profile (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M356 | Add User To Group | AmazonWebServices.Activities | Add an IAM user to an IAM group (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M357 | Add/Remove Inline Policy | AmazonWebServices.Activities | Put, change or delete an inline policy on an IAM user, group or role (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M358 | Attach/Detach Managed Policy | AmazonWebServices.Activities | Attach or detach a managed policy on an IAM user, group or role (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M359 | Change User Password | AmazonWebServices.Activities | Set a new console password for an IAM user from the vault (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M360 | Create Group | AmazonWebServices.Activities | Create an IAM group (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M361 | Create Managed Policy | AmazonWebServices.Activities | Create a customer-managed IAM policy from a JSON document (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M362 | Create Role | AmazonWebServices.Activities | Create an IAM role with a trust policy (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M363 | Create User | AmazonWebServices.Activities | Create an IAM user (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M364 | Delete Group | AmazonWebServices.Activities | Delete an IAM group (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M365 | Delete Managed Policy | AmazonWebServices.Activities | Delete a managed IAM policy with its versions (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M366 | Delete Role | AmazonWebServices.Activities | Delete an IAM role (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M367 | Delete User | AmazonWebServices.Activities | Delete an IAM user (after removing keys, groups and policies) (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M368 | For Each Group | AmazonWebServices.Activities | Loop over IAM groups matching a name/path filter (loop type) (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M369 | For Each Managed Policy | AmazonWebServices.Activities | Loop over managed IAM policies matching a filter (loop type) (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M370 | For Each Role | AmazonWebServices.Activities | Loop over IAM roles matching a filter (loop type) (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M371 | For Each User | AmazonWebServices.Activities | Loop over IAM users matching a filter (loop type) (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M372 | For Each User Group | AmazonWebServices.Activities | Loop over the groups of an IAM user (loop type) (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M373 | For Each User in Group | AmazonWebServices.Activities | Loop over the users of an IAM group (loop type) (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M374 | Get Group | AmazonWebServices.Activities | Read an IAM group with its users (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M375 | Get IAM Identity Inline Policies | AmazonWebServices.Activities | List the inline policies of an IAM user, group or role (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M376 | Get IAM Identity Managed Polices | AmazonWebServices.Activities | List the managed policies attached to an IAM user, group or role (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M377 | Get Managed Policy | AmazonWebServices.Activities | Read a managed IAM policy and its current document (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M378 | Get Managed Policy IAM Identities | AmazonWebServices.Activities | List the users, groups and roles a managed policy is attached to (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M379 | Get Role | AmazonWebServices.Activities | Read an IAM role (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M380 | Get User | AmazonWebServices.Activities | Read an IAM user (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M381 | Remove Role from Instance Profile | AmazonWebServices.Activities | Remove an IAM role from an instance profile (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M382 | Remove User From Group | AmazonWebServices.Activities | Remove an IAM user from an IAM group (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M383 | Update Group | AmazonWebServices.Activities | Rename an IAM group or change its path (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M384 | Update Managed Policy | AmazonWebServices.Activities | Publish a new default version of a managed IAM policy (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M385 | Update Role | AmazonWebServices.Activities | Change an IAM role (description, session duration, trust policy) (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |
| M386 | Update User | AmazonWebServices.Activities | Rename an IAM user or change its path (new AWS IAM toolkit, SigV4 like ooa.aws_ec2) | S |  |

### ooa.azure_storage

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M387 | Append to Blob | Azure.Activities | Append a block to an Azure append blob (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M388 | Copy Blob | Azure.Activities | Copy a blob to another container or account (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M389 | Create Blob Container | Azure.Activities | Create an Azure blob container (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M390 | Create Storage Account | Azure.Activities | Create or update an Azure storage account (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M391 | Create Tables | Azure.Activities | Create an Azure Table storage table (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M392 | Delete Blob | Azure.Activities | Delete a blob (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M393 | Delete Blob Container | Azure.Activities | Delete a blob container (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M394 | Delete Rows | Azure.Activities | Delete rows of an Azure table by partition and row key (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M395 | Delete Storage Account | Azure.Activities | Delete an Azure storage account (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M396 | Delete Table | Azure.Activities | Delete an Azure table (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M397 | Download Blob To File | Azure.Activities | Download a blob to a local file (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M398 | For Each Blob Container | Azure.Activities | Loop over the blob containers of a storage account (loop type) (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M399 | For Each Blob in Container | Azure.Activities | Loop over the blobs of a container with a prefix (loop type) (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M400 | For Each Row In Table | Azure.Activities | Loop over Azure table rows matching an OData filter (loop type) (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M401 | Get Blob | Azure.Activities | Read a blob's properties and metadata (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M402 | Get Blob Container | Azure.Activities | Read a container's properties (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M403 | Get Blob Containers List | Azure.Activities | List the containers of a storage account (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M404 | Get Blob List | Azure.Activities | List the blobs of a container (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M405 | Get Row | Azure.Activities | Read one Azure table row (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M406 | Get Rows By Filter | Azure.Activities | Read Azure table rows matching a filter as a table (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M407 | Get Storage Account | Azure.Activities | Read an Azure storage account (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M408 | Get Storage Account Key | Azure.Activities | Read one access key of a storage account into a Credential (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M409 | Get Storage Account List | Azure.Activities | List storage accounts (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M410 | Get Table | Azure.Activities | Read an Azure table's details (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M411 | Get Table List | Azure.Activities | List the tables of a storage account (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M412 | Insert Rows | Azure.Activities | Insert or replace rows in an Azure table from a Data Table (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M413 | Regenerate Storage Account Key | Azure.Activities | Regenerate (rotate) a storage account key (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M414 | Set Blob Tier | Azure.Activities | Set the access tier (hot, cool, cold, archive) of a blob (new Azure Storage toolkit; key, SAS or Entra sign-in) | S |  |
| M415 | Upload Blob From File | Azure.Activities | Upload a local file as a blob (block upload for big files) (new Azure Storage toolkit; key, SAS or Entra sign-in) | M |  |

### ooa.aws_s3

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M416 | Configure Logging for Bucket | AmazonWebServices.Activities | Turn on or change server access logging of an S3 bucket (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M417 | Configure Public Access to Bucket | AmazonWebServices.Activities | Set the public-access block of an S3 bucket (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M418 | Copy Object | AmazonWebServices.Activities | Copy an S3 object to another key or bucket (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M419 | Create Bucket | AmazonWebServices.Activities | Create an S3 bucket with public access blocked (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M420 | Delete Bucket | AmazonWebServices.Activities | Delete an empty S3 bucket (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M421 | Delete Bucket Policy | AmazonWebServices.Activities | Delete the policy of an S3 bucket (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M422 | Delete Multiple Objects | AmazonWebServices.Activities | Delete many S3 objects in one call (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M423 | Delete Single Object | AmazonWebServices.Activities | Delete one S3 object (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M424 | Download Object to File | AmazonWebServices.Activities | Download an S3 object to a local file (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M425 | Empty Bucket | AmazonWebServices.Activities | Delete every object (and version) in an S3 bucket (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M426 | For Each Object in Bucket | AmazonWebServices.Activities | Loop over the objects of an S3 bucket with a prefix (loop type) (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | M |  |
| M427 | Get Bucket | AmazonWebServices.Activities | Read an S3 bucket's region, versioning, encryption and tags (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M428 | Get Bucket List | AmazonWebServices.Activities | List S3 buckets (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M429 | Get Bucket Policy | AmazonWebServices.Activities | Read the policy of an S3 bucket (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M430 | Get Object | AmazonWebServices.Activities | Read an S3 object's size, type, dates and metadata (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M431 | Get Object ACL | AmazonWebServices.Activities | Read the access list of an S3 object (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M432 | Set Bucket Policy | AmazonWebServices.Activities | Write the policy of an S3 bucket from JSON (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M433 | Set Object ACL | AmazonWebServices.Activities | Write the access list of an S3 object (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M434 | Update Bucket Properties | AmazonWebServices.Activities | Change S3 bucket settings (versioning, encryption, tags) (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | S |  |
| M435 | Upload Object From File | AmazonWebServices.Activities | Upload a local file as an S3 object (multipart for big files) (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | M |  |
| M436 | Upload Objects From Folder | AmazonWebServices.Activities | Upload a whole local folder to an S3 prefix (new Amazon S3 toolkit, SigV4; also S3-compatible stores) | M |  |

### ooa.azure_network

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M437 | Create IP Configuration | Azure.Activities | Create or update an IP configuration of a network interface (new Azure networking toolkit) | S |  |
| M438 | Create NSG | Azure.Activities | Create or update a network security group (new Azure networking toolkit) | S |  |
| M439 | Create Network Interface | Azure.Activities | Create or update an Azure network interface (new Azure networking toolkit) | S |  |
| M440 | Create Security Rule | Azure.Activities | Create or update a rule in a network security group (port, source, priority) (new Azure networking toolkit) | S |  |
| M441 | Delete IP Configuration | Azure.Activities | Delete an IP configuration of a network interface (new Azure networking toolkit) | S |  |
| M442 | Delete NSG | Azure.Activities | Delete a network security group (new Azure networking toolkit) | S |  |
| M443 | Delete Network Interface | Azure.Activities | Delete an Azure network interface (new Azure networking toolkit) | S |  |
| M444 | Delete Security Rule | Azure.Activities | Delete a network security rule (new Azure networking toolkit) | S |  |
| M445 | For Each NSG | Azure.Activities | Loop over network security groups (loop type) (new Azure networking toolkit) | S |  |
| M446 | For Each Network Interface | Azure.Activities | Loop over network interfaces (loop type) (new Azure networking toolkit) | S |  |
| M447 | Get NSG | Azure.Activities | Read a network security group (new Azure networking toolkit) | S |  |
| M448 | Get NSG Network Interface List | Azure.Activities | List the network interfaces bound to a network security group (new Azure networking toolkit) | S |  |
| M449 | Get Network Interface | Azure.Activities | Read an Azure network interface (new Azure networking toolkit) | S |  |
| M450 | Get Security Rule | Azure.Activities | Read a network security rule (new Azure networking toolkit) | S |  |
| M451 | Get Security Rule List | Azure.Activities | List the rules of a network security group (new Azure networking toolkit) | S |  |
| M452 | Get VM NSG List | Azure.Activities | List the network security groups that apply to a VM (new Azure networking toolkit) | S |  |
| M453 | Get VM Network Interface List | Azure.Activities | List the network interfaces of a VM (new Azure networking toolkit) | S |  |

### ooa.active_directory

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M454 | Join Computer to Domain | ActiveDirectoryDomainServices.Activities | Join this (or a named) Windows machine to a domain with a vault credential, into a chosen OU, with optional restart | M |  |
| M455 | Unjoin Computer From Domain | ActiveDirectoryDomainServices.Activities | Remove a Windows machine from its domain (to a workgroup) with a vault credential, optional restart | M |  |
| P456 | Add Computer To Group | ActiveDirectoryDomainServices.Activities | Member field is worded for users; works for a computer only by its distinguished name, not by computer name | S | ooa.active_directory/add_to_group |
| P457 | Add Group To Group | ActiveDirectoryDomainServices.Activities | Nesting a group works only by passing the group distinguished name in the user field; no explicit group-member option | S | ooa.active_directory/add_to_group |
| P458 | Computer Exists | ActiveDirectoryDomainServices.Activities | No yes/no condition "Computer exists" | S | ooa.active_directory/get_computer_property |
| P459 | Get Computer Status | ActiveDirectoryDomainServices.Activities | Enabled state only as the raw userAccountControl flag; no plain enabled/disabled output | S | ooa.active_directory/get_computer_property |
| P460 | Get Password Expiration Date | ActiveDirectoryDomainServices.Activities | Can read pwdLastSet but no output that works out the password expiry date from the domain/fine-grained policy | S | ooa.active_directory/get_user |
| P461 | Get User Expiration Date | ActiveDirectoryDomainServices.Activities | accountExpires comes back raw; no readable expiry date output | S | ooa.active_directory/get_user |
| P462 | Get User Groups | ActiveDirectoryDomainServices.Activities | memberOf gives direct groups only as raw DNs; no step listing all groups including nested ones | S | ooa.active_directory/get_user |
| P463 | Group Exists | ActiveDirectoryDomainServices.Activities | No yes/no condition "Group exists" | S | ooa.active_directory/get_group_property |
| P464 | Is Object Member of Group | ActiveDirectoryDomainServices.Activities | No yes/no condition "Is member of group" (with nested option); today list members and compare | S | ooa.active_directory/get_group_members, ooa.active_directory/run_query |
| P465 | Remove Computer From Group | ActiveDirectoryDomainServices.Activities | Member field is worded for users; a computer works only by distinguished name | S | ooa.active_directory/remove_from_group |
| P466 | Remove Group From Group | ActiveDirectoryDomainServices.Activities | Un-nesting a group works only by distinguished name in the user field | S | ooa.active_directory/remove_from_group |
| P467 | Set Computer Status | ActiveDirectoryDomainServices.Activities | No enable/disable computer step; today change userAccountControl by hand | S | ooa.active_directory/set_computer_property |
| P468 | User Exists | ActiveDirectoryDomainServices.Activities | No yes/no condition "User exists" | S | ooa.active_directory/get_user |
| P469 | Validate User Credentials | ActiveDirectoryDomainServices.Activities | Only by opening a session as that user (fails as an error); no check that returns true/false without keeping a session | S | ooa.active_directory/connect |

### ooa.azure_vm

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M470 | Attach VM Data Disk | Azure.Activities | Attach a managed data disk to an Azure VM | S |  |
| M471 | Configure Robot | Azure.Activities | Install and register an OOA runner on an Azure VM (through Run Command) so it joins One CommandCenter | M |  |
| M472 | Create VM | Azure.Activities | Create an Azure VM from a marketplace or custom image, with size, network and admin credential from the vault | L |  |
| M473 | Delete VM | Azure.Activities | Delete an Azure VM, optionally with its disks and network interfaces (needs confirm) | S |  |
| M474 | Detach VM Data Disk | Azure.Activities | Detach a data disk from an Azure VM | S |  |
| M475 | Get Disk | Azure.Activities | Read one Azure managed disk | S |  |
| M476 | Get Disk List | Azure.Activities | List Azure managed disks of a subscription or resource group | S |  |
| M477 | Get RDP Files | Azure.Activities | Save an .rdp file for an Azure VM (address and port) to connect to it | S |  |
| M478 | Get VM Custom Image | Azure.Activities | Read one custom (gallery or managed) VM image | S |  |
| M479 | Get VM Custom Image List | Azure.Activities | List custom VM images | S |  |
| M480 | Get VM Disk List | Azure.Activities | List the OS and data disks attached to an Azure VM | S |  |
| M481 | Get VM Image By Publisher | Azure.Activities | Find marketplace VM images by publisher, offer and SKU | S |  |
| M482 | Run Script In VM | Azure.Activities | Run a PowerShell or shell script inside an Azure VM through Run Command and return its output | M |  |
| P483 | Azure Scope | Azure.Activities | Azure session is used by the VM steps only; no storage, Key Vault, resource-group or network steps use it | S | ooa.azure_vm/connect, ooa.azure_vm/disconnect |

### ooa.aws_ec2

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M484 | Configure Robot | AmazonWebServices.Activities | Install and register an OOA runner on an EC2 instance (through Systems Manager) so it joins One CommandCenter | M |  |
| M485 | Delete Volume | AmazonWebServices.Activities | Delete an EBS volume | S |  |
| M486 | Get Volume | AmazonWebServices.Activities | Read one EBS volume by id (size, type, state, attachments) | S |  |
| M487 | Get Volume List | AmazonWebServices.Activities | List EBS volumes, optionally in one availability zone or by filter | S |  |
| M488 | Run Power Shell Command | AmazonWebServices.Activities | Run a PowerShell or shell command on instances through Systems Manager Run Command and return the output | M |  |
| P489 | Amazon Web Services Scope | AmazonWebServices.Activities | Sessions exist per service (EC2, AWS AI) only; nothing for S3 or IAM, and no assume-role option | M | ooa.aws_ec2/connect, ooa.aws_ec2/disconnect |
| P490 | Create Instance Snapshots | AmazonWebServices.Activities | Snapshots one volume at a time; no "all volumes of an instance" option | S | ooa.aws_ec2/create_snapshot |
| P491 | Create Instance from Launch Template | AmazonWebServices.Activities | Launches from a machine image only; no launch-template option | S | ooa.aws_ec2/launch_instances |
| P492 | Get Instance Volumes | AmazonWebServices.Activities | Instance details include block devices, but no step lists the instance volumes with size, type and state | S | ooa.aws_ec2/describe_instances |

### ooa.azure_resources

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M493 | Create Resource Group | Azure.Activities | Create or update an Azure resource group with location and tags | S |  |
| M494 | Delete Resource Group | Azure.Activities | Delete an Azure resource group and everything in it (needs confirm) | S |  |
| M495 | Get Resource Group | Azure.Activities | Read one Azure resource group | S |  |
| M496 | Get Resource Group List | Azure.Activities | List the resource groups of a subscription | S |  |

### ooa.azure_security

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M497 | For Each Security Alert | Azure.Activities | Loop over Microsoft Defender for Cloud security alerts (loop type) (new Azure security toolkit) | S |  |
| M498 | Get Security Alert | Azure.Activities | Read one Defender for Cloud security alert (new Azure security toolkit) | S |  |
| M499 | Set Security Alert State | Azure.Activities | Dismiss, resolve or reactivate a Defender for Cloud security alert (new Azure security toolkit) | S |  |

### ooa.azure_keyvault

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M500 | Delete Secret | Azure.Activities | Delete (and optionally purge) an Azure Key Vault secret | S |  |
| M501 | Get Secrets | Azure.Activities | List the secrets of an Azure Key Vault (names, enabled, expiry; values only into Credential outputs) | M |  |

## B6 Business apps (Jira, Slack, Box, Salesforce, DocuSign, ServiceNow) (54 missing, 25 partial)

### ooa.jira

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M502 | Add Watcher | Jira.Activities | Add a watcher to a Jira issue | S |  |
| M503 | Clone Issue | Jira.Activities | Clone a Jira issue (fields, optionally sub-tasks, links, attachments) with a new summary | M |  |
| M504 | Create Component | Jira.Activities | Create a component in a Jira project | S |  |
| M505 | Create Filter | Jira.Activities | Save a JQL query as a Jira filter | S |  |
| M506 | Create Issue Link | Jira.Activities | Link two Jira issues with a link type (blocks, relates to...) | S |  |
| M507 | Create User | Jira.Activities | Create a Jira user (Data Center) or invite one (Cloud) | S |  |
| M508 | Delete Attachment | Jira.Activities | Delete an attachment from a Jira issue | S |  |
| M509 | Delete Component | Jira.Activities | Delete a component of a Jira project | S |  |
| M510 | Delete Issue Link | Jira.Activities | Remove a link between two Jira issues | S |  |
| M511 | Delete User | Jira.Activities | Remove a Jira user | S |  |
| M512 | Download Attachment | Jira.Activities | Download one or all attachments of a Jira issue to a folder | S |  |
| M513 | Find Users | Jira.Activities | Find Jira users by name or email text and return their account ids | S |  |
| M514 | Get Components | Jira.Activities | List the components of a Jira project | S |  |
| M515 | Get Filters | Jira.Activities | List Jira filters (mine, favourite, by name) | S |  |
| M516 | Get Issue Link Types | Jira.Activities | List the issue link types of the Jira site | S |  |
| M517 | Get Project Types | Jira.Activities | List the Jira project types (software, business, service management) | S |  |
| M518 | Get Watchers | Jira.Activities | List the watchers of a Jira issue | S |  |
| M519 | Remove Watcher | Jira.Activities | Remove a watcher from a Jira issue | S |  |
| M520 | Search Dashboards | Jira.Activities | Search Jira dashboards by name or owner | S |  |
| P521 | Get Attachments | Jira.Activities | Attachment field can be read raw through Get issue extra fields; no step listing attachments as a table | S | ooa.jira/get_issue |
| P522 | Get Issue Links | Jira.Activities | issuelinks can be read raw as an extra field; no table of links | S | ooa.jira/get_issue |
| P523 | Get Transitions | Jira.Activities | Transition works by name, but no step lists the transitions an issue can take now | S | ooa.jira/transition |

### ooa.box

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M524 | Copy Folder | Box.Activities | Copy a Box folder with its content under another parent folder | S |  |
| M525 | Delete Old Version | Box.Activities | Delete an earlier version of a Box file | S |  |
| M526 | Get File Comments | Box.Activities | List (and add) comments on a Box file | S |  |
| M527 | Get File Lock Info | Box.Activities | Read whether a Box file is locked, by whom and until when | S |  |
| M528 | Get Versions | Box.Activities | List the earlier versions of a Box file with dates and who changed them | S |  |
| M529 | Lock File | Box.Activities | Lock a Box file, with optional expiry and download block | S |  |
| M530 | Promote Version | Box.Activities | Make an earlier version of a Box file the current one | S |  |
| M531 | Rename Folder | Box.Activities | Rename a Box folder (and optionally move it) | S |  |
| M532 | Unlock File | Box.Activities | Unlock a Box file | S |  |
| P533 | Commit Session | Box.Activities | upload_file has no chunked upload path for large files (Box needs upload sessions above about 50 MB); add automatic chunked upload for new files and new versions | M | ooa.box/upload_file |
| P534 | Create File Version Session | Box.Activities | upload_file has no chunked upload path for large files (Box needs upload sessions above about 50 MB); add automatic chunked upload for new files and new versions | M | ooa.box/upload_file |
| P535 | Create Upload Session | Box.Activities | upload_file has no chunked upload path for large files (Box needs upload sessions above about 50 MB); add automatic chunked upload for new files and new versions | M | ooa.box/upload_file |
| P536 | Get File Info Details | Box.Activities | Basic fields only; no extended metadata (lock, shared link, version count, metadata templates) | S | ooa.box/get_file_info |
| P537 | Upload Part | Box.Activities | upload_file has no chunked upload path for large files (Box needs upload sessions above about 50 MB); add automatic chunked upload for new files and new versions | M | ooa.box/upload_file |

### ooa.salesforce

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M538 | Composite Request | Salesforce.Activities | Send several Salesforce REST calls in one composite request, with references between sub-requests and an all-or-none option | M |  |
| M539 | End Session | IntegrationService.Activities | Close an Agentforce conversation session | S |  |
| M540 | Execute Autolaunch Flow | IntegrationService.Activities | Run a Salesforce autolaunched flow with input variables and return its outputs | S |  |
| M541 | Execute Report | Salesforce.Activities | Run a Salesforce report (with optional filters) and return its rows as a table | M |  |
| M542 | Execute Salesforce Agent | IntegrationService.Activities | Send a prompt to a Salesforce Agentforce agent within a session and return its answer | M |  |
| M543 | Get Bulk API Job | Salesforce.Activities | Read the state and row counts of a Bulk API 2.0 job | S |  |
| M544 | Get Bulk API Job Results | Salesforce.Activities | Return the successful, failed and unprocessed rows of a Bulk API 2.0 job as tables | M |  |
| M545 | Get List View Records | Salesforce.Activities | Read the records of a Salesforce list view into a table | S |  |
| M546 | Start or Abort Bulk API Job | Salesforce.Activities | Close (start processing) or abort a Bulk API 2.0 job | S |  |
| P547 | Assign File | Salesforce.Activities | Links a file only when uploading; no step to share an existing file with another record and set its sharing/visibility | S | ooa.salesforce/upload_attachment |
| P548 | Create Bulk API Job | Salesforce.Activities | No Bulk API 2.0 jobs (asynchronous loads of very large row counts); Save many records uses 200-record calls; add Create bulk job from a table or CSV | L | ooa.salesforce/save_records |
| P549 | Format Labels And Values | Salesforce.Activities | Describe object lists picklist labels and values, but no step converts labels to API values in text or a table | S | ooa.salesforce/describe_object |
| P550 | Search | Salesforce.Activities | Finds by exact field values in one object only; no SOSL text search across several objects | S | ooa.salesforce/find_records |

### ooa.slack

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M551 | Create Channel | Slack.Activities | Create a public or private Slack channel | S |  |
| M552 | Download File | Slack.Activities | Download a file shared in Slack to a local folder | S |  |
| M553 | Invite to Channel | Slack.Activities | Invite people to a Slack channel | S |  |
| M554 | Join Channel | Slack.Activities | Make the agent app join a public Slack channel | S |  |
| M555 | Leave Channel | Slack.Activities | Make the agent app leave a Slack channel | S |  |
| M556 | Remove From Channel | Slack.Activities | Remove a person from a Slack channel | S |  |
| M557 | Search | Slack.Activities | Search Slack messages and files with a query (needs a user token) | S |  |
| M558 | Update Status | Slack.Activities | Set the status text, emoji and expiry of the agent (or a user) in Slack | S |  |

### ooa.docusign

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M559 | Create Bulk Send List | DocuSign.Activities | Create a DocuSign bulk-send list of recipients from a table | M |  |
| M560 | Create Bulk Send Request | DocuSign.Activities | Start a DocuSign bulk send of an envelope or template to a bulk-send list and return the batch id | M |  |
| M561 | Create Template Custom Fields | DocuSign.Activities | Add custom fields to a DocuSign template | S |  |
| M562 | Create Template Recipients | DocuSign.Activities | Add recipients/roles to a DocuSign template | S |  |
| M563 | Get Bulk Send List | DocuSign.Activities | Read one DocuSign bulk-send list | S |  |
| M564 | Get Bulk Send Lists | DocuSign.Activities | List DocuSign bulk-send lists | S |  |
| M565 | List Attachments | DocuSign.Activities | List the attachments of a DocuSign envelope | S |  |
| P566 | Update Envelope | DocuSign.Activities | No general update of an envelope (subject, message, expiry, reminders, documents) | S | ooa.docusign/set_custom_fields, ooa.docusign/void_envelope, ooa.docusign/update_recipient |

### ooa.servicenow

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M567 | Insert ImportSet Records | ServiceNow.Activities | Load many rows through the Import Set API from a Data Table and return the transform results | M |  |
| M568 | Upsert Records | ServiceNow.Activities | Insert or update many records of a table in one step, matched on a key field, from a Data Table | M |  |
| P569 | Insert ServiceNow ImportSet | ServiceNow.Activities | Can write a row to an import set table, but does not use the Import Set API or return the transform result | S | ooa.servicenow/create_record |

### ooa.database

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P570 | Bulk Update | Database.Activities | No step that updates many rows from a Data Table by key columns in one batch; today a loop of Insert/update/delete steps | M | ooa.database/execute |
| P571 | Run Query | Database.Activities | Returns one result set; no option to return several result sets of one batch as a set of tables | S | ooa.database/query, ooa.database/call_procedure |

### ooa.file_transfer

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P572 | Directory Exists | FTP.Activities | No yes/no condition "Remote folder exists" | S | ooa.file_transfer/list |
| P573 | File Exists | FTP.Activities | No yes/no condition "Remote file exists"; today List files and check the result | S | ooa.file_transfer/list |

### ooa.pgp

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P574 | PGP ClearSign File | Cryptography.Activities | Only detached signatures; add a clear-text (readable, inline) signature mode | S | ooa.pgp/sign |
| P575 | PGP Verify | Cryptography.Activities | Verifies detached signatures only; no check of a clear-signed file or a stand-alone public-key validity check | S | ooa.pgp/verify, ooa.pgp/import_key |

### ooa.connector

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P576 | List All Records | IntegrationService.Activities | Calls the list operation once; no record layer with where filter, sort, max records and automatic paging across connectors | M | ooa.connector/call_operation |
| P577 | Upsert Record | IntegrationService.Activities | Works only if the imported API has an upsert operation; no generic create-or-update by key | S | ooa.connector/call_operation |

### ooa.crypto

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P578 | Hash File | Cryptography.Activities | Plain hash only; no keyed (HMAC) hash of a file | S | ooa.crypto/hash_file |

### ooa.workday

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P579 | Invoke Workday Operation | Workday.Activities | Workday toolkit has REST GET only; a SOAP operation needs a hand-built envelope with WS-Security in Send SOAP request; add a Workday SOAP operation step that uses the Workday session | M | ooa.soap/send, ooa.workday/get |

### ooa.rest

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P580 | Web Reader | IntegrationService.Activities | No step that fetches a URL and returns only its readable article text | S | ooa.browser/get_text, ooa.rest/request, ooa.knowledge/build_index |

## B7 AI, documents and data (41 missing, 43 partial)

### ooa.aws_ai

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M581 | Add Face | AmazonRekognition.Activities | Rekognition face collections: detect faces in a picture and index them into a collection | M |  |
| M582 | Analyze Face | AmazonRekognition.Activities | Rekognition face analysis: return each face box with attributes (age range, emotion, glasses, pose) | S |  |
| M583 | Compare Faces | AmazonRekognition.Activities | Rekognition face comparison: score how alike the main face of one picture is to faces in another (ID checks) | S |  |
| M584 | Create Collection | AmazonRekognition.Activities | Create (and delete/list) a Rekognition face collection | S |  |
| M585 | Get Document Analysis | AmazonTextract.Activities | Fetch all pages of results of a finished Textract job as text, fields and tables | S |  |
| M586 | Get Document Analysis Status | AmazonTextract.Activities | Read the state of an asynchronous Textract job (in progress, succeeded, failed) | S |  |
| M587 | Identify Face | AmazonRekognition.Activities | Search a Rekognition face collection for the face in a picture, with match scores | S |  |
| M588 | Infer ICD10CM | AmazonComprehend.Activities | Comprehend Medical: find ICD-10-CM diagnosis codes in clinical text with scores | S |  |
| M589 | Infer RxNorm | AmazonComprehend.Activities | Comprehend Medical: find RxNorm medication codes (drug, dose, frequency) in clinical text | S |  |
| M590 | Medical Entities Analysis | AmazonComprehend.Activities | Comprehend Medical: extract medical entities (conditions, medications, tests, anatomy) with relations | S |  |
| M591 | Safe Search | AmazonRekognition.Activities | Image moderation: flag unsafe content with categories and confidence (Rekognition moderation labels) | S |  |
| M592 | Start Document Analysis | AmazonTextract.Activities | Start an asynchronous Textract analysis job on an S3 document and return its job id | M |  |
| P593 | Analyze Multipage Document | AmazonTextract.Activities | Textract steps read a picture or one-page PDF only; no multipage analysis of an S3 document | M | ooa.aws_ai/textract_analyze_document |
| P594 | Invoke Method | AmazonComprehend.Activities | No generic signed call to any Comprehend API operation; ooa.rest/request has no AWS SigV4 signing | S | ooa.rest/request |
| P595 | PHI Analysis | AmazonComprehend.Activities | PII steps find general personal data but not health-specific PHI kinds (Comprehend Medical PHI) | S | ooa.aws_ai/comprehend_detect_pii, ooa.genai/detect_pii |

### ooa.genai

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M596 | StanfordNLP Get Components | Cognitive.Activities | Tag each word of a sentence with its part of speech (noun, verb...), offline with a local NLP library | M |  |
| M597 | Web Search | IntegrationService.Activities | Search the public web from a question and return results with titles, links and snippets (through a search API or a model's web search tool) | S |  |
| P598 | Detect Object | IntegrationService.Activities | No step that finds objects described in plain words in an image file and returns their boxes | S | ooa.azure_ai/vision_analyze, ooa.aws_ai/rekognition_detect_labels, ooa.genai/prompt_with_images |
| P599 | Generate Email | IntegrationService.Activities | No ready step that drafts an email from points with a chosen tone and length; done by a prompt or a saved Prompt Skill | S | ooa.genai/prompt, ooa.ai_skills/run |
| P600 | IBM Watson NLU Text Analysis | Cognitive.Activities | No IBM Watson NLU connector; the same analysis is done with a model through the Generative AI steps (Watson only via ooa.rest/request) | S | ooa.genai/classify, ooa.genai/entities, ooa.genai/key_phrases, ooa.genai/sentiment |
| P601 | IBM Watson Text Analysis | Cognitive.Activities | No IBM Watson connector; analysis comes from a model, not Watson | S | ooa.genai/detect_language, ooa.genai/entities, ooa.genai/prompt |
| P602 | Image Classification | IntegrationService.Activities | No step that puts a picture into one of given categories with a reason (Classify takes text only) | S | ooa.genai/prompt_with_images |
| P603 | Reformat | IntegrationService.Activities | No step that detects a text's format and converts it (e.g. to a table, JSON or bullet list) | S | ooa.genai/prompt |
| P604 | Rewrite | IntegrationService.Activities | No ready rewrite step (tone, length, audience); done by a prompt | S | ooa.genai/prompt, ooa.ai_skills/run |
| P605 | Semantic Similarity | IntegrationService.Activities | Similarity is by characters only; no meaning-based (embedding) score of a text against another or a list | S | ooa.fuzzy/similarity, ooa.fuzzy/best_match |
| P606 | StanfordNLP Get OpenIE Relations | Cognitive.Activities | No step that returns subject-relation-object triples; only by asking a model for JSON | S | ooa.genai/extract, ooa.genai/prompt |
| P607 | StanfordNLP Text Analysis | Cognitive.Activities | No local NLP pipeline that splits sentences and tokens with sentiment offline, without a model | M | ooa.genai/sentiment, ooa.string/split |
| P608 | Web Summary | IntegrationService.Activities | No web search; pages must be named first, then read and asked | S | ooa.knowledge/build_index, ooa.knowledge/ask |

### ooa.data

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M609 | Query Multiple Entity Records | IntegrationService.Activities | Relations between entities (a field that points to another entity's record) and a query that returns related records expanded | M |  |
| P610 | Create Multiple Entity Records | DataService.Activities | One record per call; no bulk create of many records in one call with a result per row | S | ooa.data/create_record |
| P611 | Delete File from Record Field | IntegrationService.Activities | No file field on a record; only bucket files | S | ooa.data/delete_file, ooa.data/update_record |
| P612 | Delete Multiple Entity Records | DataService.Activities | One record per call; no bulk delete by ids or filter | S | ooa.data/delete_record, ooa.data/query_records |
| P613 | Download File from Record Field | IntegrationService.Activities | No file field on a record; only bucket files | S | ooa.data/download_file, ooa.data/get_record |
| P614 | Read Storage Text | System.Activities | No direct read of a bucket file into a text variable without a local copy | S | ooa.data/download_file, ooa.file/read_text |
| P615 | Record Updated | IntegrationService.Activities | Only by polling inside a running agent with a changed field; no One CommandCenter trigger that starts an agent when a data store record is created or changed | M | ooa.triggerloop/new_items, ooa.data/query_records |
| P616 | Update Multiple Entity Records | DataService.Activities | One record per call; no bulk update | S | ooa.data/update_record |
| P617 | Upload File | MLServices.Activities | A bucket can hold the file, but there is no dataset tied to a model that is retrained from it | M | ooa.data/upload_file |
| P618 | Upload File to Record Field | IntegrationService.Activities | Entities have no file field kind; a bucket path can be stored in a text field by hand | M | ooa.data/upload_file, ooa.data/update_record |
| P619 | Write Storage Text | System.Activities | No direct write of text into a bucket file without a local file first | S | ooa.data/upload_file, ooa.file/write_text |

### ooa.idp

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M620 | Create Labeling Task | MLServices.Activities | Send texts or documents to a labelling queue in the Task inbox where people tag them; the labels become examples or training data | M |  |
| M621 | Keyword Based Classifier Trainer | IntelligentOCR.Activities | Learn keywords per document type from confirmed documents and update the keyword list Classify document uses | S |  |
| M622 | Machine Learning Classifier Trainer | DocumentUnderstanding.ML.Activities | Collect confirmed document types as labelled data to retrain a classifier model (cloud custom classifier) | M |  |
| M623 | Signature Similarity | IntegrationService.Activities | Compare two signature images (e.g. from a cheque and a specimen) and give a similarity score | M |  |
| P624 | Digitize Document | IntelligentOCR.Activities | Returns text only; no document object with words, boxes and pages that later classify/extract steps reuse | M | ooa.ocr/read_image, ooa.pdf/extract_text, ooa.pdf/read_text_ocr, ooa.ocr/read_with_cloud |
| P625 | Form Extractor | IntelligentOCR.Activities | Fixed areas work on text PDFs or fixed regions; no form templates that align scanned pages by anchors before reading | M | ooa.pdf/extract_fields, ooa.pdf/extract_area_text, ooa.ocr/read_image |
| P626 | Machine Learning Extractor Trainer | DocumentUnderstanding.ML.Activities | Few-shot examples only; no export of validated data to retrain a trainable model (e.g. an Azure or Google custom extractor) | M | ooa.idp/save_example |
| P627 | Train Classifiers Scope | IntelligentOCR.Activities | Examples feed extraction only; no step that teaches classification from confirmed documents | S | ooa.idp/save_example |

### ooa.documents

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M628 | Intelligent Keyword Classifier Trainer | IntelligentOCR.Activities | Update the recognise-and-split words of a type from confirmed (and split) documents, from an agent | S |  |
| P629 | Create Classification Validation Task | DocumentUnderstanding.Activities | No classification-only review task an agent can create; the type is fixed in the full review screen or on the process page | S | ooa.documents/send |
| P630 | Create Classification Validation Task and Wait | DocumentUnderstanding.Activities | No classification-only review; the wait holds the runner | S | ooa.documents/send, ooa.documents/wait_for_document |
| P631 | Create Validation Task | DocumentUnderstanding.Activities | Review tasks come only from a process's rules; an agent cannot put its own extraction results into a document review task on demand | M | ooa.documents/send, ooa.longrunning/create_task |
| P632 | Create Validation Task and Wait | DocumentUnderstanding.Activities | Waits until reviewed only when the process decides a review is needed; no forced review; the wait holds the runner (max 24 h) | S | ooa.documents/send, ooa.documents/wait_for_document |
| P633 | Document Understanding Project Extractor Trainer | IntelligentOCR.Activities | Corrections are kept as a review, but teaching the type from an approved document is only on the review screen, not a step | S | ooa.documents/update_result |
| P634 | Present Classification Station | IntelligentOCR.Activities | No attended window on the runner showing the pages to fix type and split; DocFlow fixes splits on its process page and reviews in the Task inbox | M | ooa.forms/display |
| P635 | Present Validation Station | IntelligentOCR.Activities | No attended validation window on the runner with the document beside its fields; review is in the browser Task inbox | M | ooa.forms/display |

### ooa.comms

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M636 | Advance Stream | CommunicationsMining.Activities | Move a stream's position past the messages processed | S |  |
| M637 | Get Attachment | CommunicationsMining.Activities | Download an attachment of a stored message from a communications dataset | S |  |
| M638 | Get Record | CommunicationsMining.Activities | Read a stored message back from a communications dataset by id | S |  |
| M639 | Get Stream Results | CommunicationsMining.Activities | Read the next batch of labelled messages from a communications stream (with predicted labels and fields) | M |  |
| M640 | Reset Stream | CommunicationsMining.Activities | Rewind a stream to an earlier time or position | S |  |
| M641 | Upload Record(s) | CommunicationsMining.Activities | Store messages (e-mails, tickets, chats) in a communications dataset kept in One CommandCenter, for topics, labels and streams | M |  |
| P642 | Create Communications Mining Validation Action | CommunicationsMining.Activities | A form task can be made, but there is no review screen for a message's predicted labels and fields | M | ooa.longrunning/create_task |
| P643 | Predict Record(s) | CommunicationsMining.Activities | Routing is by keywords; no model trained on labelled messages that predicts labels and fields | L | ooa.comms/route_messages, ooa.genai/classify, ooa.genai/extract |

### ooa.azure_ai

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M644 | Detect Faces | MicrosoftVision.Activities | Detect faces in a picture with boxes and attributes (Azure Face, gated service) | S |  |
| M645 | Get Thumbnail | MicrosoftVision.Activities | Make a smart-cropped thumbnail of a picture around its subject | S |  |
| M646 | Invoke Agent | IntegrationService.Activities | Call an Azure AI Foundry agent (thread or Responses API) with a message and return its reply | M |  |
| M647 | Safe Search | MicrosoftVision.Activities | Picture moderation with Azure AI Content Safety: severity of sexual, violent, hate and self-harm content | S |  |
| M648 | Transliterate | MicrosoftTranslator.Activities | Transliterate text from one script to another (e.g. Devanagari to Latin) with Azure Translator or a model | S |  |
| P649 | Microsoft Text Analysis | Cognitive.Activities | Azure AI Language toolkit lacks key phrase and language detection steps (only via the model steps) | S | ooa.azure_ai/language_sentiment, ooa.azure_ai/language_entities, ooa.genai/key_phrases, ooa.genai/detect_language |
| P650 | Microsoft Translator Scope | MicrosoftTranslator.Activities | Azure AI session has no Translator service (translation goes through a model) | S | ooa.azure_ai/connect |

### ooa.google_ai

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M651 | Execute Google Vertex Agent | IntegrationService.Activities | Run a Google Vertex AI agent (Agent Engine) with a message and return its answer | M |  |
| M652 | Face Detection | GoogleVision.Activities | Cloud Vision face detection: face boxes, landmarks and likelihood of emotions | S |  |
| M653 | Logo Detection | GoogleVision.Activities | Cloud Vision logo detection: name brand logos in a picture with boxes | S |  |
| M654 | Safe Search | GoogleVision.Activities | Cloud Vision safe search: likelihood of adult, violent, racy or medical content | S |  |
| M655 | Web Detection | GoogleVision.Activities | Cloud Vision web detection: matching and similar pictures on the web and best-guess labels | S |  |
| P656 | Annotate Image | GoogleVision.Activities | Only labels and text; no single call asking several features (faces, logos, safe search, web, objects, colours) | S | ooa.google_ai/vision_labels, ooa.google_ai/vision_ocr |

### ooa.knowledge

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| P657 | Get DeepRAG Analysis by ID | IntegrationService.Activities | No deep multi-step research over an index that runs as a job with its own id to fetch later | M | ooa.knowledge/ask |
| P658 | Index Completed | IntegrationService.Activities | Build index finishes inside the step; no event when a One CommandCenter knowledge base finishes re-indexing to start an agent | S | ooa.knowledge/build_index |

### ooa.snowflake

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M659 | Interact Agent | IntegrationService.Activities | Talk to a Snowflake Cortex agent object and return its answer | M |  |
| M660 | Run agent without an agent object | IntegrationService.Activities | Run a Cortex agent defined inline (model, tools, instructions) without an agent object | S |  |

### ooa.databricks

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M661 | Query serving endpoint | IntegrationService.Activities | Query a Databricks model or agent serving endpoint with a chat or record payload and return its answer | S |  |
| P662 | Query a Serving Endpoint (Manual) | IntegrationService.Activities | Possible only by hand with a REST call and a token; no Databricks step that sends a raw payload to a serving endpoint | S | ooa.rest/request, ooa.databricks/connect |

### ooa.mcp

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M663 | Invoke an Agent | IntegrationService.Activities | Send a message to a remote agent over the Agent2Agent protocol (agent card, task, streamed reply) and return its answer | M |  |

### ooa.ai_agent

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M664 | Start CrewAI Agent | IntegrationService.Activities | Start a CrewAI crew run with inputs, and read its status and result | M |  |

## B8 Hypervisors (decision needed) (67 missing, 0 partial)

### ooa.vsphere

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M665 | Assign Tag to Folder | VMware.Activities | Assign a vSphere tag to a folder (no vSphere toolkit) | S |  |
| M666 | Assign Tag to VM | VMware.Activities | Assign a vSphere tag to a VM (no vSphere toolkit) | S |  |
| M667 | Clone VM | VMware.Activities | Clone an existing VM (no vSphere toolkit) | M |  |
| M668 | Configure Robot | VMware.Activities | Install and register an OOA runner inside a VM guest so it joins One CommandCenter (no vSphere toolkit) | M |  |
| M669 | Convert Template to VM | VMware.Activities | Turn a template into a VM (no vSphere toolkit) | S |  |
| M670 | Convert VM to Template | VMware.Activities | Turn a VM into a template (no vSphere toolkit) | S |  |
| M671 | Create Folder | VMware.Activities | Create a VM folder (no vSphere toolkit) | S |  |
| M672 | Create VM | VMware.Activities | Create a new VM with CPU, memory, disk and network settings (no vSphere toolkit) | M |  |
| M673 | Create VM From Template | VMware.Activities | Create a VM from a template (no vSphere toolkit) | M |  |
| M674 | Customize VM | VMware.Activities | Apply a guest customisation spec (host name, network, domain) to a VM (no vSphere toolkit) | M |  |
| M675 | Delete All VM Snapshots | VMware.Activities | Delete every snapshot of a VM (no vSphere toolkit) | S |  |
| M676 | Delete Folder | VMware.Activities | Delete a VM folder (no vSphere toolkit) | S |  |
| M677 | Delete VM | VMware.Activities | Delete a VM (no vSphere toolkit) | S |  |
| M678 | Delete VM Snapshot | VMware.Activities | Delete one VM snapshot (no vSphere toolkit) | S |  |
| M679 | Deploy OVF Template | VMware.Activities | Deploy a VM from an OVF package (no vSphere toolkit) | M |  |
| M680 | Export OVF Template | VMware.Activities | Export a VM as an OVF package to a folder (no vSphere toolkit) | M |  |
| M681 | Get Datastore | VMware.Activities | Find one datastore (no vSphere toolkit) | S |  |
| M682 | Get Datastore List | VMware.Activities | List datastores with capacity and free space (no vSphere toolkit) | S |  |
| M683 | Get Folder | VMware.Activities | Find a VM folder (no vSphere toolkit) | S |  |
| M684 | Get Host | VMware.Activities | Find one ESXi host (no vSphere toolkit) | S |  |
| M685 | Get Host List | VMware.Activities | List ESXi hosts (no vSphere toolkit) | S |  |
| M686 | Get Template List | VMware.Activities | List VM templates (no vSphere toolkit) | S |  |
| M687 | Get VM | VMware.Activities | Find one VM by name or id (no vSphere toolkit) | S |  |
| M688 | Get VM List | VMware.Activities | List VMs with power state, host and folder (no vSphere toolkit) | S |  |
| M689 | Get VM Snapshot List | VMware.Activities | List the snapshots of a VM (no vSphere toolkit) | S |  |
| M690 | Migrate VM | VMware.Activities | Migrate a VM to another host or datastore (no vSphere toolkit) | M |  |
| M691 | Mount Tools Installer | VMware.Activities | Mount the VMware Tools installer in a VM (no vSphere toolkit) | S |  |
| M692 | Move Folder | VMware.Activities | Move a VM folder (no vSphere toolkit) | S |  |
| M693 | Move VM To Folder | VMware.Activities | Move a VM into a folder (no vSphere toolkit) | S |  |
| M694 | Power Off VM | VMware.Activities | Power off or shut down the guest of a VM (no vSphere toolkit) | S |  |
| M695 | Power On VM | VMware.Activities | Power on a VM, optionally waiting until running (no vSphere toolkit) | S |  |
| M696 | Remove Tag From Folder | VMware.Activities | Remove a vSphere tag from a folder (no vSphere toolkit) | S |  |
| M697 | Remove Tag From VM | VMware.Activities | Remove a vSphere tag from a VM (no vSphere toolkit) | S |  |
| M698 | Rename Folder | VMware.Activities | Rename a VM folder (no vSphere toolkit) | S |  |
| M699 | Rename VM | VMware.Activities | Rename a VM (no vSphere toolkit) | S |  |
| M700 | Restart VM | VMware.Activities | Restart a VM (guest restart or reset) (no vSphere toolkit) | S |  |
| M701 | Revert VM to Snapshot | VMware.Activities | Revert a VM to a snapshot (no vSphere toolkit) | S |  |
| M702 | Run Program in VM | VMware.Activities | Run a program inside the guest OS through VMware Tools with guest credentials from the Vault (no vSphere toolkit) | M |  |
| M703 | Suspend VM | VMware.Activities | Suspend a VM (no vSphere toolkit) | S |  |
| M704 | Take VM Snapshot | VMware.Activities | Take a VM snapshot, optionally with memory (no vSphere toolkit) | S |  |
| M705 | Unmount Tools Installer | VMware.Activities | Unmount the VMware Tools installer (no vSphere toolkit) | S |  |
| M706 | Update VM | VMware.Activities | Change VM settings (CPU, memory, name, notes) (no vSphere toolkit) | M |  |
| M707 | Upgrade Tools | VMware.Activities | Upgrade VMware Tools in a guest (no vSphere toolkit) | S |  |
| M708 | VMware Scope | VMware.Activities | Connect to vCenter or ESXi with a Vault credential as a session for later steps (no vSphere toolkit) | M |  |

### ooa.citrix_hypervisor

| Id | UiPath activity | Package | What to build | Size | OOA today |
| --- | --- | --- | --- | --- | --- |
| M709 | Add Tag to VM | Citrix.Activities | Add a tag to a VM (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M710 | Add VM to Folder | Citrix.Activities | Put a VM into a folder (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M711 | Citrix Scope | Citrix.Activities | Connect to a Citrix Hypervisor (XenServer) pool with a Vault credential as a session for later steps (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M712 | Create VM From Template | Citrix.Activities | Create a VM from a template (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | M |  |
| M713 | Delete All VM Snapshots | Citrix.Activities | Delete every snapshot of a VM (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M714 | Delete VM | Citrix.Activities | Delete a VM and optionally its disks (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M715 | Delete VM Snapshot | Citrix.Activities | Delete one VM snapshot (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M716 | Get Server List | Citrix.Activities | List hypervisor hosts of the pool with state and resources (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M717 | Get Storage Repositories | Citrix.Activities | List storage repositories with size and free space (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M718 | Get Template List | Citrix.Activities | List VM templates (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M719 | Get VM List | Citrix.Activities | List virtual machines with power state (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M720 | Get VM Snapshot List | Citrix.Activities | List the snapshots of a VM (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M721 | Get VM by UUID | Citrix.Activities | Get one VM by its UUID (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M722 | Power Off VM | Citrix.Activities | Shut down a VM (clean or forced) (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M723 | Power On VM | Citrix.Activities | Power on a VM, optionally waiting until running (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M724 | Remove Tag From VM | Citrix.Activities | Remove a tag from a VM (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M725 | Remove VM From Folder | Citrix.Activities | Take a VM out of its folder (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M726 | Rename VM | Citrix.Activities | Rename a VM (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M727 | Restart VM | Citrix.Activities | Restart a VM (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M728 | Resume VM | Citrix.Activities | Resume a suspended VM (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M729 | Revert VM to Snapshot | Citrix.Activities | Revert a VM to a snapshot (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M730 | Suspend VM | Citrix.Activities | Suspend a VM (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
| M731 | Take VM Snapshot | Citrix.Activities | Take a VM snapshot (no Citrix Hypervisor toolkit; AWS EC2 and Azure VMs toolkits show the pattern) | S |  |
