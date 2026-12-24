# 14 OneAgentStudio

## What this covers

The feature specification of OneAgentStudio, the browser-based designer served at `/studio/`: the layout and the
Automation home, the Explorer and the private workspace, the editor views of an agent, the canvas and its editing
commands, the Actions and Variables panels, the step settings panel (choices, tick boxes, More options, error
handling), validation and the Problems tab, running and the Run window, debugging with breakpoints, Run from here (with
the last run's values or with default values) and Run this step only, opening child agents with breadcrumbs and the
"Run by" note, recording and capture, the assistant, local triggers, and the link to One CommandCenter (connect,
check-out, check-in).

## Contents

1. Layout
2. Automation home and the Create menu
3. Explorer and the workspace
4. Editor views of an agent
5. The canvas
6. Actions panel and Quick add
7. Variables panel
8. Step settings panel
9. Validation and the Problems tab
10. Running an agent
11. The Run window and the Output panel
12. Debugging and breakpoints
13. Run from here and Run this step only
14. Child agents: opening, breadcrumbs and "Run by"
15. Recorder, Capture and Selectors to objects
16. Connectors and connections
17. The assistant
18. Local triggers
19. One CommandCenter link
20. Other item editors
21. Preferences and keyboard

## 1. Layout

| Area | Contents |
| --- | --- |
| Top bar | One CommandCenter name (OneAgentStudio while an item is open), breadcrumbs of the open item (rename, repository state, "Run by", "Unsaved"), the workspace search (Ctrl+K), Keyboard shortcuts, **Help** (User guide, What's new, Keyboard shortcuts; a dot while What's new has entries not seen yet), and for an open item Save, Run (with the Run window choice), Debug, Check in and Close |
| Left | One CommandCenter menu (narrow while an item is open); the Actions panel while an agent is open, with its own fold button |
| Centre | The Agents page, the agent editor (steps toolbar: undo, redo, step tools, More, List or Flow, Assistant, Record, Capture, full screen), or another item's editor |
| Right | Details: Properties, Variables, Triggers and Dependencies of the open agent, with its own fold button |
| Bottom | Output panel (the run dock): Problems (with a count), Run output, Debug values, Watch, Breakpoints and Timing; placed at the bottom, on the right or floating, and minimised to a bar |
| Status bar | A thin line along the bottom (since 3 Dec 2026): One CommandCenter connected or not, and the user; the workspace folder; how many open items are unsaved (their names on hover); the open agent's problems at the last check ("Not checked", "No problems" or a count; a click opens the Problems tab); and "Runs on: this computer" |

There are no panel toggles in the top bar: each panel folds from its own button, and since 3 Dec 2026 by key from
anywhere in the editor: **Ctrl+B** the Actions panel, **Ctrl+Alt+B** Details (Space too, in the steps) and **Ctrl+`**
the Output panel. Studio remembers each panel's state in the browser (`panel.actions.hidden`, `panel.details.hidden`,
`output.min`). Debug and Check in show only while an agent is open; Check the agent is in the steps toolbar's More menu.
Studio inside the console has no status bar: the console's own top bar names the user and the page.

**Loading** (since 3 Dec 2026). While the workspace loads, the Agents page shows its shape as skeleton rows (a folder
tree and list rows, `aria-busy`, with a hidden "Loading the workspace" label) instead of a blank page. If the workspace
cannot be read, the page says why and offers **Retry**, which loads everything again. Studio on its own remembers the
items open when it was left (`tabs.open`, `tabs.active` in the browser) and reopens them at the next start; items no
longer in the workspace are skipped. A reopened item is read-only, with a thin "Loading…" bar, until the toolkits are
loaded and (for an agent) its check is back; edits are refused the same way as on a read-only clone, and Save is off.
Studio inside the console does not reopen items: its Agents page starts on its list.

## 2. Automation home and the Create menu

The home lists the workspace's items. **+ Create** offers: Agent, Agent from a blueprint, Headless API agent, Form,
Workflow, Document intelligence, Prompt Skill, Python script, PowerShell script, VBScript, JavaScript, and Folder.
New items go into the selected folder (or the folder of the selected file). Close asks to save unsaved changes first
(Save or Don't save).

## 3. Explorer and the workspace

- The workspace is a folder on the designer's computer (shown in the status bar at the bottom of Studio); it is private.
- Selection: a click selects and opens; Ctrl+click adds or removes; Shift+click selects the visible range.
- Item menu (right-click or ⋮), acting on the selection: Rename, Move to… (a folder dialog), Cut, Copy, Paste (copy, or
  move after Cut; an open agent follows a move), Copy path, Upload file(s)… (a taken name gets " (2)"), Download (files
  as they are, folders as .zip), Delete (to the workspace trash, after confirmation).
- **Search** finds agents by name, description or action.
- **Drafts and earlier saves** (since 23 Dec 2026): `Drafts.java` keeps unsaved changes in `.ooa/drafts` and the last 20
  saves of each item in `.ooa/history` (at most 40 MB for one item; those of files that are gone go after 30 days).
  Routes: `GET drafts`, `GET|PUT|DELETE drafts/item`, `POST drafts/set-aside`, `GET history`. The page writes a draft
  `studio_draft_seconds` after a change (One CommandCenter setting, 5; 0 is off) and removes it after a save; the server
  never removes a draft on a save, so one still being offered survives. Renames and moves take both along. The console
  asks before every way out of a page with unsaved work (`shell/leaveGuard.ts`); an idle sign-out or an ended session
  keeps drafts first.
- **No unseen overwrites** (since 23 Dec 2026): reading an item returns its file's `hash`; `PUT bot|item` with `base` is
  refused with `STUDIO.CHANGED_ELSEWHERE` when the file is another one by now (`SaveGuard.java`). A file with the same
  content in another form is saved without a question. On return to the window, `POST files/hashes` finds changed files
  (`studio/useFileChanges.ts`). Private copies record the repository version they were made from in `.ooa/bases.json`
  (`BaseVersions.java`): a check-in over a newer version is refused with `STUDIO.CR_NEWER_VERSION` until the person
  replaces that version (`replaces` in `POST cr/checkin`), and Revert edits fetches the recorded version. Dialogs:
  `studio/Conflicts.tsx`.
- **AGENTS.md for coding assistants** (since 3 Dec 2026): when Studio starts on a workspace without `AGENTS.md`, it
  writes one, and a short `CLAUDE.md` that points to it (`cli/AgentsMd.java`). It says where agents live
  (`*.flow.json`), describes the flow schema (`contracts/flow-schema/flow.v1.json`) in brief, because a customer's
  workspace has no copy of the repository, and gives `ooa catalog`, `ooa validate` and `ooa run -i NAME=VALUE`, with
  the rule: no secrets in steps, use the Vault. A file already there is never overwritten, and nothing is removed.
  Off with `ooa studio --no-agents-md`, or with One CommandCenter's setting `studio_agents_md` (Settings > Agents and
  repository > Studio). `ooa server` reads the setting at start (same process). Studio on its own starts before it
  signs in: it reads the setting at each sign-in (`GET auth/me` returns `studio_agents_md`), writes the files then when
  it is on, and keeps the answer in `.ooa/agents-md.json` for its next start.
- **Folder README** (since 3 Dec 2026): an agent is one `*.flow.json` file, not a folder, so a folder's `README.md`
  (any case) is where a team writes what its agents are for. When the open folder has one, it shows above the list as
  simple Markdown (headings, lists, quotes, code, bold, italic; only http, https and mailto links; no HTML). Its header
  folds it, and the **README** switch in the list tools (or the × on the README) turns READMEs off. Both are remembered
  in the browser (`folder.readme.folded`, `folder.readme`). A search hides it.
- **Help > What's new** (since 3 Dec 2026): what changed in this release, newest first, each with a **Read more**
  link to its docs page. Studio carries the list (`cli/src/main/resources/studio/whats-new.json`, served at
  `GET /api/whats-new`; each entry is `{date, title, text, doc}`, `doc` a path under the docs address). The newest
  date seen is remembered in the browser (`whatsnew.seen`); newer entries put a dot on **Help** and say **New**.
- Agents checked out from One CommandCenter are copied under `Control Room/<repository path>`; the mapping is
  remembered so check-in sends the copy back to the right path.

## 4. Editor views of an agent

| Tab | Contents |
| --- | --- |
| Canvas | The steps as cards (section 5) |
| Properties, no step selected | The agent's own **Agent id** (unique in the repository: `CR.DUPLICATE_ID` otherwise; Run agent steps find the agent by it) and **Description** (read by AI agents); since 2 Nov 2026 |
| Dependencies | The agents it calls and the toolkits it uses |
| JSON | The agent document; **Apply JSON** replaces the agent with edited JSON (it must be a JSON object), **Format** tidies it |

## 5. The canvas

- Steps are numbered from the top, counting steps inside blocks, in the order shown; errors and Catch "Line number to"
  use the same numbers. Block steps (If, Loop, Try, Step group, Parallel) show their sections: Then / Else if / Else,
  Try / each Catch / Finally, Repeat. An empty Finally is not shown.
- Cards show a summary in words (conditions as sentences, loops as "for each …", selectors by their telling end), or
  the step's note instead when it has one. Steps with problems carry a flag with the count.
- Start and End markers: selecting one makes clicked actions go first or last; the insertion hint says where actions
  will go.
- Selection: click, Ctrl+click, Shift+click (range within a list), Up and Down, Shift+Up/Down, Ctrl+A (every step).
- Commands (toolbar, step menu and keys) act on the whole selection: Undo (Ctrl+Z), Redo (Ctrl+Y), Cut (Ctrl+X), Copy
  (Ctrl+C), Paste after (Ctrl+V), Duplicate (Ctrl+D; copies get new ids), Delete (Del), Disable/Enable (Ctrl+/), Move up
  and down (Alt+Up/Down; selected neighbours move together), Copy to shared clipboard and Paste from shared clipboard
  (between agents), Expand all, Collapse all, Add note….
- **"+" between step cards** (since 3 Dec 2026): a small "+" on the line between two cards shows on hover or keyboard
  focus (one more above END adds at the end). It sets the place the next action goes (before the card below it, at that
  card's depth; `insertOrAdd` in `flowEdit.ts`) and opens the Actions search through `ADD_STEP_EVENT`, which carries
  the place; the panel says where the action will go, with a Cancel. The place is used once; if it is gone (the step
  was deleted, another agent is open), the action goes after the selection. **Ctrl+Alt+A** does the same after the
  selected step (after a block, not inside it; Ctrl+Shift+T is kept by the browser).
- **Step list: Comfortable or Compact** (Phase 2.1, Dec 2026): More (⋯) > Step list, the command palette or
  **Ctrl+Alt+D** (`view.density`). Compact rows are 28 px instead of 36 px (`--ui-step`), part headings 22 px instead of
  28 px, the indent 16 px instead of 22 px (`--st-indent`) and the step's own tools 22 px instead of 28 px; Flow view
  boxes shrink by the same ratio. Only sizes change. Kept per person in this browser (`editor.density`).
- **Compact cards** (Phase 2.2, Dec 2026): a step's first three inputs show as pills (name, then value; `summaryParts` in
  `toolkits.ts`), then where its outputs are kept; a condition, a loop or the step's note stays a sentence. The text
  form (`summarize`) stays for the tooltip, screen readers, search and the Flow view. If, Loop, While, Try and Switch
  end with a thin **End If** / **End Loop** … row (row kind `end`, drawn only in Studio's List view): not a step, no
  line number, not selectable, movable or a breakpoint; a click selects the block. An **empty Else is not drawn** (List
  and Flow view); the If's ⋮ menu has **Add Else**, which shows it selected so the next actions go in it. New If steps
  still keep `else: []`, so files do not change.
- **Required inputs on the card** (Phase 2.3, Dec 2026): when one step is selected, its required inputs that are still
  empty (`inputs.required`, no default, shown now) appear under its title, at most three (`InlineFields.tsx`). Plain
  inputs (text, number, Yes/No, a choice, a variable) are fields there, the Details panel's own `InputField`; typing
  saves through `setArg` with undo. Pickers, tables, files, code, credentials and the other special editors show
  **Set in Details**, which opens that field in the Details panel. A filled input leaves the card; Details stays the
  full editor.
- **Zoom and overview strip** (Phase 2.4, Dec 2026): the List and Flow views zoom 80-150 % in 10 % steps with the
  zoom box in the steps toolbar or **Ctrl+=**, **Ctrl+-** and **Ctrl+0** (`view.zoomIn`, `view.zoomOut`,
  `view.zoomReset`) while the focus is in the editor or on nothing (the browser's own zoom is not used there); the
  Flow view also has **Fit** (the widest zoom step at which the diagram fits the width, 80 % at the least). Kept per
  person in this browser (`editor.zoom`). A 10 px **overview strip** along the right of the List marks blocks (grey),
  problems (red), breakpoints (dark red) and the step a run is at (blue) by line; a mark scrolls to its line, each is
  a named button (22 px to click) and the strip has a text summary. A breakpoint's mark looks like its line mark
  (`lookOf`): hollow when off, a white dot for a condition or hit count, a diamond for a logpoint; its name says which
  ("Breakpoint on line 2, switched off") and the summary counts the switched-off ones. While debugging, the step the run stops at is
  scrolled into view in the List and the Flow view.
- Drag and drop: library actions are inserted and steps moved; a card takes drops on its top half (before) and bottom
  half (after, or into an open block); the canvas scrolls near its edges.
- The step menu (⋮, right-click, Shift+F10) also has Run from here, Run from here with default values, Run this step
  only, Toggle breakpoint (F9), and, on a Run Agent step, **Open the agent it runs**.

## 6. Actions panel and Quick add

The Actions panel lists every action grouped by toolkit (one group per installed toolkit, by name, with its mark and
count; big toolkits such as Microsoft 365 list their actions under small category headings), with a search, Expand all
and Collapse all. Above the toolkits sit, in this order: **Favourites** (the actions a person starred with the star on
an action's row), **Recent** (the last 10 actions added, by click, Enter or drag) and **Triggers**. Favourites and Recent
show only when they hold something and while nothing is searched; each row names its toolkit. They are kept per person
in the browser (`actions.favourites`, `actions.recent`), as the other Studio preferences; Studio has no server-side
preferences. An action no longer installed is left out of both. **Search actions** at the top of the panel is the Quick add: type, Down and Up move through the results, and
Enter adds the highlighted one (or the best match) after the selected step. It has no key of its own: Ctrl+K goes to the
workspace search in the top bar, as in the console.

**Snippets** (Phase 2.10): a tab of the Actions panel beside the toolkits (`ui/src/studio/Snippets.tsx`). **Save as
snippet…** in the step menu keeps the selected steps, with the variables they use, under a name (up to 60 letters,
digits, spaces, `_` or `-`) and a description. Snippets are files in the workspace (`.ooa/snippets/*.json`, so a team
sharing the workspace folder shares them; at most 1 MB each), through `GET`, `PUT` and `DELETE snippets`
(`STUDIO.SNIPPET_EXISTS` unless replacing). Four ship with Studio (`studio/snippets.json`): Try and log the error, Loop
over Excel rows, Try again with a wait, and Send a mail on failure. A click inserts one after the selected step as a
paste: new step ids, and missing variables are added. The tab has a search, groups **In this workspace** and **Built
in**, and deletes a workspace snippet after asking.

**Command palette** (Ctrl+Shift+P, since 3 Dec 2026): one search over every command, in
`ui/src/components/CommandPalette.tsx`. It lists the shortcuts that work where the person is (from
`ui/src/components/shortcuts.ts`), the One CommandCenter menu's pages, and, while an agent is open, the steps toolbar's
**More** menu and the selected step's **⋮** menu as they are at that moment. Each row shows its key; the search is fuzzy
(the letters in order); the last 5 commands used come first (kept in the browser as `palette.recent`). A command that
is a key runs by pressing that key where the focus was, so it does exactly what the key does. Firefox keeps
Ctrl+Shift+P for a private window, so there the palette does not open by key.

## 7. Variables panel

- Create or edit a variable: name, type, use as input and/or output, default value (with an editor for the type: text,
  number, true/false, date and time, list, keys and values, table grid, file path with suggestions, or JSON; "Edit as
  JSON" switch), description, required, and **Business figure (KPI)** on outputs.
- **Private** (Phase 2.12, flow flag `private`; not with KPI, not offered for Credentials): the value is masked as `****`
  in step logs, `variable.set` events, Debug values, Watch and Evaluate, the value trail and `run.finished` outputs; text
  values of 4+ characters join the run's secrets, so they are masked wherever they appear. A private output still goes
  to a parent agent; run history keeps it masked. One CommandCenter keeps a private input encrypted in `runs.inputs`
  (shown as `****`) and gives the runner the real value. The list and table mark it with a lock. Code analysis rule
  `private_to_log` warns when a Log step writes one.
- **List** or **Table** view (since 3 Dec 2026, kept in the browser as `variables.view`): the list groups variables by use;
  the table has one row per variable (name, type, in/out, required, default, last-run value, uses), sorts by any column
  (`variables.sort`), and a click on a row opens the same editor dialog. There is no editing in the table itself.
- Renaming a variable updates every `$name`, `${name}`, output and loop or catch name that uses it.
- Renaming an input or output (Phase 2.11) also looks for the agents in the workspace whose **Run agent** steps give or
  take the old name (`POST refactor/rename-io` without `apply`). The dialog **Update the agents that use $old?** lists
  each agent with the line and the key (`inputs` or `output_map`, old → new); a key the step already has under the new
  name is left alone. **Change n agents** rewrites the ticked ones (`apply` and `only`), one file at a time; an agent open
  in a tab is changed in the tab and left unsaved. Agents only in One CommandCenter are listed as "not changed" with
  their folder.
- System variables (`$sys`) and shared values (`$global`) are listed for insertion.
- A {x} button on text fields opens Insert a value (a preview, your variables of fitting types first, system values with what each holds, shared values); F2, Ctrl+Space or typing `$` does the same. Variables are written `$name$`; the runner also reads the earlier `$name` and `${name}`, and saving an agent rewrites them as `$name$`.
- A click on a step opens its Properties in Details; a second click on the same step folds Details. Each step has its command's Docs and Video beside its menu and in it.
- Run Agent: This agent, Agent in the workspace (Find an agent: Browse by folder or Search) or Variable; inputs ticked when given; Quick map shows what it maps (Ready to map, New variable needed, Already set, Same name and another type) before Apply.

## 8. Step settings panel

For the selected step, in this order:

1. **Inputs** — required inputs and the key choice for the action in view; inputs hidden when they do not apply to the
   current choices; tick boxes that reveal further fields and choices that show only the chosen option's fields (as
   the toolkit lays them out); **More options** (collapsed, with a count) for rarely used inputs and advanced ones
   (self-healing alternatives, session names). Each field has help on hover (ⓘ). An empty required field says so at once.
2. Special editors replace JSON where it helps: the If builder (rows joined with AND or OR, groups, or an expression,
   shown as a sentence, with **Test**), the Loop panel (kind of loop first: N times, For each, While; then only its
   fields), Assign variable (Text or value, or Calculation), list and table editors, command lines, window choice
   (browser, application or variable; title match wildcard, contains, equals or regex; picked from open windows).
   Code inputs (Phase 2.10, `studio/codeFields.ts`: the Scripts actions' `script`, Run C# and Run VB.NET `code`, Run
   Python agent `code`) open in a code editor (`components/CodeEditor.tsx`, CodeMirror 6 loaded only when one opens):
   colours for the language, line numbers, bracket matching, folding, search (Ctrl+F), Tab to indent and Esc to leave,
   and **Open larger** for a big editor over the page.
3. **Connection** — on connector steps, a saved connection replaces the address and sign-in inputs.
4. **Outputs** — the variables that receive the results, listing only variables of a fitting type (a suggested new
   variable for actions that return something).
5. **Catch blocks** and **Finally** on Try steps — codes (with suggestions such as `BROWSER.*`, `FILE.NOT_FOUND`,
   `BUSINESS.*` and the cross-toolkit kinds), screenshot, variables for the error, message and line, rethrow.
6. **Error handling** — Disabled (skip this step), Continue the agent if this step fails, Retries on temporary errors
   (0-10, exponential from 500 ms), Timeout (seconds) with the action's default shown.
7. **General** — the step note.
8. Move up, Move down, Duplicate, Delete.

Text with a bare `$name` inside other text gets a note that it is sent literally and `${name}` inserts the value.

## 9. Validation and the Problems tab

- The open agent is validated automatically shortly after each change and when opened; **Validate** checks at once and
  reports the count.
- **Problems** lists each problem with its step id (a link that selects the step) and the suggested fix. Save keeps an
  agent with problems and reports their count; check-in and runs refuse it.
- **Code analysis in Problems** (Phase 2.8): **Check now** also runs code analysis (`POST cr/analyze` in Studio).
  Signed in, Studio sends the flow and the path it checks in at to One CommandCenter (`POST /api/repo/analyze` with
  `{flow, path}`), which uses that folder's code analysis policy (`CodeAnalysis.policyFor`), the same rules as the
  check-in gate. Not signed in, Studio runs the built-in rules itself (`CodeAnalysis.analyzeWithDefaults`) and the tab
  says "Default rules: not signed in". Each problem has a severity (schema problems are errors) and, for analysis
  findings, a rule chip (**Empty catch**, …) linking to the rule's help (help key `rule:<id>`). The tab counts errors,
  warnings and notes, and filters by severity, by rule and by text. The status bar counts errors and warnings apart.
  Automatic checks and Save still run only the schema check.

## 10. Running an agent

- **Run** shows the agent's inputs in the Run tab (with defaults as placeholders; Credential inputs take a vault
  reference) and **Run agent** starts a local test run on this computer with the saved or open agent.
- Studio runs use the workspace (files, `global-values.json`, Studio's model and saved connections) and last at most
  one hour (24 hours when debugging). They do not appear in One CommandCenter.
- While running: steps are highlighted as they run, finish or fail, and the canvas keeps the running step in view. When
  the run ends, the result, the Run log and the final Variables are shown, and a toast gives the status and duration.
- A run that cannot start (for example validation problems) shows the error and opens the Problems tab.
- Scripts run with the Scripts toolkit as an agent would, showing output, error output and exit code.

## 11. The Run window and the Output panel

The floating **Run window** shows the agent name, the current step (number, action and note), elapsed time, progress
and the controls: Pause/Resume and Stop; Continue and Step while debugging. It can be dragged and minimised, its place
is remembered, and it stays after the run with the result until closed or the next run. On the desktop it stays on top
of the applications the agent brings forward. The Output panel can be minimised; its Run log tab shows every event.

## 12. Debugging and breakpoints

- **Breakpoint** (or **Remove breakpoint**): F9, the step menu, or a click on the step number. Breakpoints are kept in the agent file
  (`ui.breakpoints`, designer data the runner ignores; Phase 2.5) and can be changed while a run is going. Undo and Redo
  leave them as they are.
- **Breakpoint options** (Phase 2.5): a breakpoint is a step id or `{step, enabled, condition, hitCount, log}` (one
  without options is still saved as its plain id). **Condition**: worked out by `StudioDebugger` with the run's real
  values (`Frame.lookup`); it stops only when true, and an error in it stops with the reason "breakpoint condition
  failed: …". **Stop on hit**: stops only the Nth time, counting hits where the condition held. **Log message**: a
  logpoint writes the text to the run log with `$name$` filled in and secrets masked, and does not stop. **Off**: kept
  but skipped. `POST runs` and `runs/{id}/breakpoints` take ids or objects.
- **Breakpoints** tab of the Output panel: every breakpoint with its step (a click goes to it), On switch, condition,
  hit and log message, changed in place; **Switch all off** and **Remove all**. The step menu has **Edit breakpoint…**.
  The line mark is a dot, hollow when off, with "?" for a condition or hit, and a diamond for a logpoint.
- **Debug** runs with the debugger: it stops at breakpoints, or before the first step when there are none.
- **Debug settings** (Phase 2.7), the ▾ joined to Debug, kept per person in the browser (`debug.settings`) and sent with
  debug runs only (`POST runs` fields `step_delay_ms`, `highlight_targets`, `break_on_failure`, read only when `debug`
  is true; runners never get them). **Slow step** (off, 0.5 s, 1 s, 2 s): `RunOptions.stepDelayMs` waits before each
  step, in child agents too, in 50 ms slices so Pause and Stop still answer. **Highlight UI targets**:
  `ActionContext.highlightTargets()`; the Browser toolkit outlines the element (the Highlight command's outline) and
  waits 0.3 s before acting, giving up after a second when the element is not there; Desktop UI draws a red frame round
  the control for 0.6 s (`uia_bridge.ps1` `highlight`). Other toolkits ignore it. **Break when a step fails**:
  `Runner.Debugger.stepFailed` is called after `step.failed` and before Catch or continue on error; the run stops with
  the reason "step failed: CODE message" and the masked error in the debug state. Continue or a step command lets the
  normal handling go on. It is called once per error, on the step whose id the error carries: not again on the blocks
  the error leaves, nor on a Run agent step whose child agent (sharing the debugger) already stopped on its own failing
  step (the error's `childRunId` detail).
- When stopped ("At breakpoint" or "Paused"): **Continue** (F5), **Step over** (F10), **Step into** (F11, into blocks
  and child agents), **Step out** (Shift+F11), **Stop**. The **Call stack** shows the agents running, outermost first.
- **Debug values** tab: the current agent's variables at the pause. **Change** on a row edits the value (text as typed
  for String, JSON for other types; `POST runs/{id}/variable`, converted to the variable's type). Credentials and values
  shown as `****` have no Change (`DEBUG.READ_ONLY` for credentials).
- **Evaluate** box at the top of Debug values (Phase 2.6): an expression (`$total * 2`, `$rows[0].name`) worked out at
  the pause with the run's values (`POST runs/{id}/evaluate`). Read-only: expressions cannot assign or call actions. The
  result is masked as Debug values are: a private variable, or a value holding one of the run's secrets, shows as
  `****`; an expression whose value is a credential is refused (`DEBUG.SECRET`). **Add to Watch** keeps it.
- **Watch** tab (Phase 2.6): a list of expressions, kept per agent in the browser (`debug.watch.<agent path>`), worked
  out again at every pause in one call; rows can be added, moved up or down and removed.
- Breakpoints also apply inside child agents.
- **Run to here** (step menu, since 3 Dec 2026): Debug with a one-time breakpoint on that step of the agent being run
  (`run_to` on `POST /api/runs`, held by `StudioDebugger`). It is not added to the agent's breakpoints, it does not stop
  in child agents, and it is removed when the run stops there (reason "run to here") or when the run ends. Debug does not
  stop at the first step when Run to here is used. Not offered for a disabled step.
- **Timing** tab of the Output panel: built from the run's `step.finished` events (`durationMs`); one row per step with
  the times it finished, its total and its average, the slowest total first. A click on a row selects the step.

## 13. Run from here and Run this step only

From the step menu (not while a run is going):

| Command | Behaviour |
| --- | --- |
| Run from here | Steps before the chosen step (in document order) are skipped: they do not run and emit no events. The skipped steps' variables start with the values **this agent's last run in Studio** had when it first reached this step; if that run never reached it, the values it ended with. A toast says which. |
| Run from here with default values | As above, but variables keep their defaults and the run's inputs |
| Run this step only | Runs the chosen step (and, for a block, everything inside it), then ends successfully |
| Run to here | A debug run of the whole agent that stops once before the chosen step (see section 12) |

Rules for Run from here and Run this step only:

- Blocks that contain the chosen step are entered without being evaluated: an If's condition is not checked, a Loop
  runs one pass without setting its item or index variable, a Parallel runs only the branch holding the step, and a
  Try keeps its Catch and Finally when the step is in its Try part. After the enclosing blocks end, the run carries on
  normally (Run from here).
- Inputs given in the Run tab win over carried-over values; credentials, undeclared names and values of the wrong type
  are never carried over; secret values are never kept between runs.
- They apply to the agent being run, not inside its child agents. Progress counts only the steps from the chosen one.

## 14. Child agents: opening, breadcrumbs and "Run by"

- **Open the agent it runs** on a Run Agent step opens the child agent from the workspace (a message says when it is not
  in the workspace, or when the step has no agent yet).
- The breadcrumbs then show the way back instead of the folder path: "Automation / Parent › line N / Child". Each parent
  link reopens that agent at its Run Agent step (and drops the deeper part of the trail).
- An agent that other workspace agents call shows **Run by** after its name, listing those agents; each link opens the
  caller at its first Run Agent step for this agent.

## 15. Recorder, Capture and Selectors to objects

| Tool | Behaviour |
| --- | --- |
| Record | Records actions in a browser window (an open window through the ONEOFFICEAUTOMATION Browser Connector, or a new page) or in a desktop application, until Stop recording; a dialog counts recorded actions and can cancel (nothing added). Typed values become input variables `Text_1`, `Text_2` … with the recorded text as default, selected options `Choice_1` …; windows become `Window_1` … variables. Older recordings with long names are offered shorter names (nothing changes unasked). |
| Capture | Captures one element of a web page (in the window the step names, an open browser window, or a new page) and adds or fills an element action; the step's window becomes the captured page when none is set |
| Capture desktop | Captures one control of a Windows application (hover it and press Ctrl+Shift+C) and adds a Desktop objects step |
| Captured object editor | Preview, main and anchor element, property table (tick the properties used to find it), search options, page or window, time-out options |
| Use a selector instead / Capture the element instead | Switches an element field between a captured object and a selector |
| Selectors to objects | Runs the agent once (with the Run tab's inputs), captures every element its web steps find by selector, and replaces those selectors with captured objects. A selector stays when it contains a variable, picks the n-th match, lists alternatives, was not reached, or met several different elements. Save to keep the change. |
| Window variable | Moves a desktop window choice into a variable used by every step with the same window |

## 16. Connectors and connections

- **Connectors…** imports an OpenAPI, Swagger or Postman file as a custom connector, lists its operations (with a
  filter) and inserts a call step with its parameters filled from defaults.
- Saved connections of the workspace can be listed, created, edited and deleted (secrets as vault references).
- **Model connections…** keeps Studio's own named model settings used by AI actions, Prompt skills and the assistant.

## 17. The assistant

**Assistant** (an agent must be open; needs a model connection) has **Build from a description**, which proposes steps
and variables and, on Insert, adds them at the insertion point (variables only when the name is free; steps with fresh
ids, selected for review), and **Explain this agent**.

## 18. Local triggers

Since 2 Nov 2026 the editor's command list (the Actions panel) has a **Triggers** group
beside the actions: the workspace's own triggers (schedule, file, webhook) open Details > Triggers with that kind chosen;
One CommandCenter's triggers (on the runner: files, folders, windows, processes, services, hotkey; checked by One
CommandCenter: e-mail, Outlook, ServiceNow, universal poller, webhook) open its **Create trigger** for this agent in a
new tab (`next/#/triggers?new=<event>&bot=<agent>`), for the agent once it is checked in. Both lists come from one list
of trigger kinds (`ui/src/shell/triggerKinds.ts`).

The Triggers panel keeps Studio's own triggers: file arrives in a folder (pattern), schedule (every N minutes or daily
at HH:mm), local webhook (secret shown once). Each can be switched on or off, test-run and deleted; recent activity is
listed. They work only while Studio runs ([document 04](04-schedules-and-triggers.md)).

Since 23 Dec 2026 triggers are handled one by one (`TriggerList.java`): `PUT|DELETE triggers/{id}` changes one entry of
`triggers.json` as it is on disk then. `GET triggers` returns every entry; one that cannot work has a `problem` (code,
message, suggested fix), is not started, and is checked again every 20 seconds. Renames and moves update the agent paths
and watched workspace folders; watching pauses while a folder with a watched folder inside is renamed, moved or deleted.
`PUT triggers` (the whole list) stays for older pages.

## 19. One CommandCenter link

- **Connect** at the bottom of the Explorer (One CommandCenter section) with the address, user name, password and, for
  two-step accounts, a code; or by using the console's own sign-in when Studio is served by the same server. The session
  token stays in the Studio process, never in the browser.
- The section lists the repository (searchable) with each agent's state; **Check out** copies the latest version into the
  workspace and opens it ("Checked out vN into My Workspace"); **Versions** lists versions with author, time, comment
  and which is live, and compares them (Phase 2.9): tick two and **Compare**, or, with a private copy, **Compare with my
  copy** (the ticked version or the latest against the copy as open in the editor, unsaved changes included). Versions
  are read through `GET cr/version`. The comparison (`components/StepDiff.tsx`, shared with the console's Versions tab,
  which keeps **Show as text** for the file's lines) matches steps by id: added, removed, moved and changed, each changed
  input old → new, then the variables (added, removed, changed) and agent settings; the `ui` block is left out. **Changes
  only** hides unchanged steps; with a private copy a changed step opens in it; **Undo check-out** (for the person who has it) releases the lock and keeps the private copy.
- **Agent check-in** saves the open agent and opens a dialog with **What changed** (shown in the version history) and
  the tick **Make this the live version**, off by default. Off: a new version only; the live version is unchanged.
  On: the new version becomes the live production version (or, with approval before production, a request: "sent for
  approval before it goes live"). An agent with no live version yet gets its first one live even with the tick off. One CommandCenter validates it first; problems open the Problems tab. Check-in
  needs `repo.checkin`, edit access on the folder (manage access too when the tick is on), and a Developer or Citizen
  Developer seat. A new agent checked in with the tick off has no live version until one is set.
- The tick is greyed out, with the reason, for someone without `repo.production` while approval is off: their version is
  added, and someone with that right makes it live under Versions.
- Workflows and forms are checked in the same way.

## 20. Other item editors

Forms (fields and their types), workflows (a diagram editor since 26 Nov 2026: step list, diagram, settings, Start and
data, Who does what, Problems, Test run; see [06](06-workflows-and-human-tasks.md)), document
intelligence (fields to extract), Prompt skills (instructions, prompt, inputs, answer type, temperature), scripts and
text files open in their own editors in the centre area, with Save and, for scripts, Run. Script and text files use the
code editor of section 8 (colours for Python, PowerShell, JavaScript, VBScript, C#, VB.NET, SQL and JSON by file type).

## 21. Preferences and keyboard

Theme, light or dark only (top bar); a full-screen button at the top right of the canvas (Esc leaves it); language (view menu: English, Deutsch, Français, Español, 日本語), panel and dock
visibility, and the Run window position are remembered in the browser. Keys: every shortcut is in one list
(`ui/src/components/shortcuts.ts`) that feeds the key handlers, menus, tooltips, the **Keyboard shortcuts** window (`?`,
or the keyboard button in the top bar) and the command palette (Ctrl+Shift+P, section 6), and a test fails if a key is
shown without a handler. Run and debug use the usual keys (F5, Ctrl+F5,
Shift+F5, F10 or F6, F11, Shift+F11); the step list uses the usual editor keys (Enter, Space, `[` `]`, Ctrl+`[` `]`, Shift+F9,
Ctrl+Shift+F, Ctrl+Shift+R). Single-character keys can be switched off per person (WCAG 2.1.4); no key the browser keeps
for itself is used. See the user guide, Studio basics, section 10.

Also since 2 Nov 2026: **Ctrl+H** Find and replace changes text in the steps' settings, outputs and names (the whole agent
or the selected steps and those inside them; Match case; the count shows before Replace all; Ctrl+Z undoes it), never ids
or actions. **F2** renames the selected step (its *Shown on the step*). **Create**'s dialog picks the folder itself
(Change lists every folder of the workspace; it used to close the dialog). The **Automation** page has **Public** (left)
and **Private** (right) tabs in both apps, on one page: in One CommandCenter, Private opens the
builder's workspace for people who build agents (`repo.checkin`) and is shown switched off for others; Studio's menu is
the console's, so administrators and developers see one layout and differ only in what they may open.

Since 2 Nov 2026 there is one One CommandCenter: the menu has no OneAgentStudio page, and
the Private workspace's pages say **One CommandCenter** in the top bar and the browser tab. Only the editor (the dev
canvas, an agent or other item open) says **OneAgentStudio**, with the item's name in the tab. One CommandCenter's
Automation offers **Create > New agent** (`../studio/#private/new`, which opens Create > Agent on the Private tab) and,
on an agent's page, **Edit** (the Public tab, to check it out), both only for people who may check in.

Also since 2 Nov 2026: both apps' **Public** tabs show one list with the same columns (Type, Latest, Live, Checked out, Last
modified; Platform, Label, Code analysis, Size and Modified by under **Columns**, one choice for both, kept in this
browser as `automation.public.columns.hidden`). **Copy** gives a copied agent its own id, as **Duplicate** does (from
its new name, or the old id with `_copy` when the name stayed the same in another folder).

## Related documents

- [01 Agents and automation items](01-agents-and-automation-items.md)
- [02 Toolkits and actions](02-toolkits-and-actions.md)
- [08 Repository, versions and templates](08-repository-versions-and-templates.md)
- [04 Schedules and triggers](04-schedules-and-triggers.md)
- [One CommandCenter and runner, section 4](../user-guide/00-README.md)
- [Browser Connector](../user-guide/08-browser-connector-guide.md)
