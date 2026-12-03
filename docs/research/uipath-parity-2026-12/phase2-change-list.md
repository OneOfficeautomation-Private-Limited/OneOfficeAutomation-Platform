# Phase 2: change list for OK (3 Dec 2026)

This is the numbered list of changes for the 12 Phase 2 items, all marked **Fix now**, in
[upgrade-plan.md](upgrade-plan.md). It also adds two small fixes found while checking Phase 1 in the browser (2.13).
Nothing is built yet; building starts on the user's OK.

**Paths**
- UI = `platform/ui/src`
- CLI = `platform/cli/src/main/java/com/oneofficeautomation/cli`
- RUN = `platform/runner/src/main/java/com/oneofficeautomation/runner`
- GOV = `platform/modules/governance/src/main/java/com/oneofficeautomation/modules/governance`
- Schema = `contracts/flow-schema/flow.v1.json` and its two copies (`adapters-jackson` resources and the reference
  runner copy)

**Database**: no change. The current schema stays at 55.

**Flow file**
- One schema change: an optional `private` flag on variables (2.12).
- Breakpoints are kept in the existing free-form `ui` block, which the runner ignores (2.5).
- Older runners ignore both.

## Decisions this list takes (say if you want them changed)

| # | Question | Proposed |
|---|---|---|
| P1 | Where are Studio preferences (density, zoom, watch list, debug settings) kept? | In the browser per person (`usePersistent`), as in Phase 1. Studio has no server-side preference store today. |
| P2 | Where are breakpoints kept? | In the agent file's `ui` block, so they survive closing Studio and travel with the agent. The runner and diffs ignore `ui`. |
| P3 | Code editor for scripts and inline C# (2.10) | **CodeMirror 6** (MIT licence, about 150 KB, works offline, bundled; passes the licence check). The alternative, a home-made highlighter, is smaller but weaker (no folding, brackets or search). |
| P4 | Code analysis in Studio (2.8) | When Studio is signed in to One CommandCenter, it uses the folder's policy. Otherwise it uses the built-in default policy and says so. |
| P5 | Rename callers (2.11) | Agents in this workspace are updated after a preview. Agents only in the repository are listed as a warning and are not changed. |

---

## Group A: compact editor (2.1-2.4)

**2.1 Density switch**
- a. A Comfortable / Compact switch in the editor toolbar "More" menu, in the command palette and in the Studio
  part of My settings. It is remembered per person (`usePersistent` key `editor.density`).
- b. Compact sets `--ui-step` 36 → 28 px, the section row (hard-coded 28 px, `studio.css:116`) → 22 px, indent
  22 → 16 px (inline at `Editor.tsx:794,817`, moved to a CSS variable) and the hover tools 28 → 22 px. Flow view
  boxes (`.st-fnode`) shrink by the same ratio.
- c. One new shortcut, `view.density` (Ctrl+Alt+D), added to the "Panels" area in `shortcuts.ts`.
- d. Contrast and hit areas are checked: buttons stay at least 22 px, and `npm run contrast` still passes.
- e. Tests: `App.test.tsx` (switch and remembered), `shortcuts.test.ts`.

**2.2 Compact cards** (built with 2.3; both change the step row)
- a. The step summary shows up to 3 key inputs as pills (name, then value) instead of the `key: value · …` text.
  `summarize()` (`toolkits.ts:303-323`) gets a sibling `summaryParts()` that returns parts. The text form stays for
  the Flow view, search and screen readers.
- b. **End rows**: If, Loop, Try, While and Switch blocks get a thin closing row ("End If", "End Loop" …) in
  `stepRows` (`toolkits.ts:174-204`) as a new row kind `end`. It is not a step: it cannot be selected, moved or
  given a breakpoint. Clicking it selects the block.
- c. **Empty Else hidden**: an Else with no steps is not drawn (`toolkits.ts:187`), in the List and in the Flow view
  (`AgentsTogether.tsx:154`). The block's ⋮ menu gets "Add Else" so it can still be reached. New If steps keep
  `else: []`, so files do not change.
- d. Tests: `toolkits.test.ts` (summary parts, end rows, empty Else), `App.test.tsx`.

**2.3 Required inputs edited on the card**
- a. When a step is selected, its required inputs that are still empty (from `inputs.required`, `api/client.ts:47`)
  show as small fields on the card under the title, at most 3. Typing saves through the same `setArg`
  (`flowEdit.ts:328`) and undo history.
- b. Only plain inputs (text, number, Yes/No, choice, variable) are inline. Pickers, tables, code and credentials
  show a "Set in Details" link that opens the field in the Details panel.
- c. The Details panel stays the full editor. Fields are not duplicated: once filled, an input leaves the card.
- d. A shared `components/InlineField.tsx`, reusing the existing field components from `StepForm.tsx` (`InputField`,
  `:398-440`).
- e. Tests: new `InlineFields.test.tsx`, `App.test.tsx`.

**2.4 Zoom and overview strip**
- a. **Zoom** 80-150 % in 10 % steps for the List and Flow views: Ctrl+= / Ctrl+- / Ctrl+0 inside the editor (not
  the browser's zoom), a zoom box in the toolbar, and "Fit" in the Flow view. Remembered per person.
- b. **Overview strip**: a 10 px bar along the right edge of the step list. It shows marks for blocks (grey),
  problems (red, from `problemSteps`, `Editor.tsx:557`), breakpoints (dark red) and the current step (blue, from
  `runningStep`). Clicking a mark scrolls to that line. It has a text alternative for screen readers.
- c. The current step is scrolled into view while debugging (today it is not; `Editor.tsx:538`).
- d. Three new shortcuts in the "Panels" area: `view.zoomIn`, `view.zoomOut`, `view.zoomReset`.
- e. Tests: `App.test.tsx` (zoom, strip marks, scroll to the current step), `shortcuts.test.ts`.

## Group B: debugging (2.5-2.8)

**2.5 Breakpoint options and a Breakpoints tab**
- a. A breakpoint becomes `{step, enabled, condition?, hitCount?, log?}`. Plain ids still work everywhere (old
  requests and files).
- b. Saved in the agent's `ui.breakpoints` (P2), using the `FlowUi.breakpoints` type that is declared but unused
  (`client.ts:112`).
- c. Debugger (`StudioDebugger.java:21-53`):
  - **condition**: evaluated with the runner's `Expressions.evaluate` against the frame's real values (a new
    `Frame.lookup`, `Runner.java:109`). An error in the condition stops at the breakpoint and says why.
  - **hit count**: stop on the Nth time.
  - **log message**: a logpoint writes the text, with `$var$` filled in and secrets masked, to the run log and does
    not stop.
  - **switched off**: kept but skipped.
  - The routes `runs` and `runs/{id}/breakpoints` (`StudioServer.java:410-417,489-499`) accept the objects.
- d. **Breakpoints tab** in the Output dock (`Editor.tsx:1038`): every breakpoint with its line, step, switch,
  condition, hit count and log text, editable. It also has "Switch all off" and "Remove all". The step ⋮ menu gets
  "Edit breakpoint…".
- e. The row shows a hollow dot when switched off, a dot with "?" for a condition, and a diamond for a logpoint.
- f. Tests: `DebuggerTest` (condition, hit count, logpoint, off), `App.test.tsx` (tab and saving), `flowEdit.test.ts`.

**2.6 Watch tab and Evaluate box**
- a. A new debugger command `evaluate {expression}`, with the route `runs/{id}/evaluate`. It is evaluated at the
  current pause with the run's values. The result goes through the same masking as Debug values:
  - a Credential, or any value in the run's secrets, shows as `****`;
  - an expression whose value is a Credential is refused.
- b. Expressions are read-only: no assignments, and no action calls. The evaluator has no side effects today; a test
  keeps it that way.
- c. A **Watch** tab: a list of expressions (remembered per agent in the browser), each re-evaluated at every pause.
  Rows can be added, removed and reordered.
- d. An **Evaluate** box at the top of the Debug values tab: type, Enter, and the result shows below it. "Add to
  Watch" saves it to the list.
- e. The Debug values tab can also change a variable at a pause, using the route that already exists
  (`runs/{id}/variable`, `StudioServer.java:497`, which refuses Credentials) but has no UI today.
- f. Tests: `DebuggerTest` (evaluate, masking, refusal), `App.test.tsx`, `RunnerTest`.

**2.7 Debug settings**
- a. A **Debug settings** menu on the Debug button: slow step (off, 0.5 s, 1 s, 2 s), highlight UI targets
  (on/off), break when a step fails (on/off). Remembered per person.
- b. **Slow step**: a new `RunOptions.stepDelayMs` (`Runner.java:131-157`), waited in `check()` before each step
  (`:695`). Allowed only in Studio debug runs, never on runners.
- c. **Highlight targets**: a run option passed to toolkits through `ActionContext` (`Runner.java:1980`):
  - the Browser toolkit outlines the element before acting, reusing its `highlight` code (`BrowserPackage.java:2178`);
  - Desktop UI does the same with `uia_bridge.ps1` highlight (`:1339-1357`);
  - other toolkits ignore it.
- d. **Break on failure**: `execStep` (`Runner.java:915-930`) tells the debugger when a step fails, before Catch or
  "continue on error" takes over. The run pauses with the reason "step failed" and the error. Continue then lets
  normal handling go on.
- e. Tests: `DebuggerTest` (break on failure, delay), browser toolkit test for highlight, `App.test.tsx` (menu).

**2.8 Code analysis in the Problems tab**
- a. "Check now" also runs code analysis (P4):
  - **Signed in**: a new Studio route `cr/analyze` → `ControlRoomLink` → `POST /api/repo/analyze` with the flow and
    its folder path. `CodeAnalysis.analyzeFlow` gets the path, so it uses `policyFor(path)` and not the default
    policy (`CodeAnalysis.java:336-340`).
  - **Not signed in**: the same `CodeAnalysis` with its default policy, run in the Studio server (the governance
    module is already on the CLI classpath). The tab says "Default rules: not signed in".
- b. The `Problem` type (`client.ts:135`) gets `rule?` and `severity?` (error, warning, info). Schema problems from
  `validate` stay `severity: error`, with no rule.
- c. The Problems tab gets:
  - rule id chips (for example `empty_catch`), each with a link to the rule's help;
  - a filter by severity and rule, and a text search;
  - a count per severity.
  The status bar counts errors and warnings separately.
- d. Problems that come from the check-in gate are the same list, so nothing new surprises a user at check-in.
- e. Tests: `CodeAnalysis` tests (path-aware policy), `StudioServerRoutesTest` (analyze route), `App.test.tsx`
  (chips, filter).

## Group C: editing (2.9-2.12)

**2.9 Step-level diff**
- a. A shared `components/StepDiff.tsx` compares two flows **by step id**. Step ids are stable by design
  (`flow.v1.json:134`). It shows:
  - steps added, removed, moved (different parent or place) and changed, each changed input with old → new;
  - variables, triggers and settings that changed;
  - the `ui` block ignored.
  It uses a step tree with colour marks and a "Changes only" switch.
- b. **Console**: the Versions tab Compare (`Repository.tsx:353-358`) opens the step diff. "Show as text" keeps the
  existing line diff for the raw JSON.
- c. **Studio**:
  - the Versions dialog (`ControlRoom.tsx:286-298`) gets the same tick-two-and-Compare;
  - it also gets "Compare with my copy" (the open, unsaved agent against a repository version);
  - a new Studio proxy route `cr/version` fetches a version's flow (`ControlRoomLink` → `GET repo/bot`).
- d. Clicking a changed step in the diff opens that step in the editor (Studio) or the version view (console).
- e. Tests: new `StepDiff.test.ts` (added, removed, moved, changed, nested, ui ignored), `ConsoleApp.test.tsx`,
  `App.test.tsx`.

**2.10 Snippets tab and code editor**
- a. **Snippets**: a tab in the Actions panel beside the toolkit list.
  - Users save selected steps as a named snippet with a description: step ⋮ or the selection's "Save as snippet".
  - Snippets are kept in the workspace (`.ooa/snippets/*.json`, so a team sharing a workspace folder shares them),
    through new routes `GET/PUT/DELETE snippets`.
  - Inserting a snippet goes through the existing `pasteSteps` (`flowEdit.ts:442-467`), so ids are renewed and
    variables that are missing are offered for creation.
  - A few built-in snippets ship with Studio: try/catch with logging, loop over Excel rows, retry with wait, and
    send a mail on failure.
- b. **Code editor** (P3): a `components/CodeEditor.tsx` on CodeMirror 6, with:
  - syntax colours for Python, PowerShell, JavaScript, VBScript, C#, VB.NET, SQL and JSON;
  - line numbers, bracket matching, folding, search, Tab to indent;
  - light and dark themes from the theme tokens.
  It is used:
  - for code inputs in `StepForm` (`ooa.script` `script`, `run_csharp` / `run_vbnet` `code`, coded agent `code`),
    which today fall through to a one-line input (`StepForm.tsx:436`), with an "Open larger" pop-out;
  - for script files in `ItemEditors.tsx` `TextEditor` (`:238-256`).
- c. CodeMirror is loaded only when a code field opens (a lazy chunk), so Studio's first load does not grow.
- d. Tests: `CodeEditor.test.tsx`, `snippets` route test in `StudioServerRoutesTest`, `ActionsPanel.test.tsx`,
  `check-licenses` passes.

**2.11 Renaming an agent input updates callers**
- a. When an input or output variable of an agent is renamed, `saveVariable` (`variables.ts:184`) asks the Studio
  server for callers: the existing `dependencies()` `usedBy` (`StudioServer.java:1072-1129`) gives path and step.
- b. A preview dialog lists each Run Agent step that maps the old name: agent, line, and old → new key in `inputs`
  or `output_map`. The user ticks which to change.
- c. A new route `refactor/rename-io` rewrites those keys in the ticked agents, one file at a time, saving each. It
  reports what changed. Agents open in tabs are updated in the tab and marked unsaved instead.
- d. Repository-only callers (P5) are listed as "in One CommandCenter only, not changed" with their folder.
- e. Tests: `variables.test.ts`, `StudioServerRoutesTest` (rename-io), `App.test.tsx` (preview).

**2.12 Private variables**
- a. Schema: `private: boolean` on a variable (`flow.v1.json:99-116`, and the two copies; TS types `client.ts:70` and
  `cr.ts:226`). It is not allowed together with `kpi`.
- b. Runner: when a private variable is set, its value (as text, if 4+ characters) is added to the run's secrets
  (`Runner.java:290`). So it is masked:
  - in step logs (`:490`);
  - in `variable.set` events (`:533` etc.), where `safeRepr` now also masks run secrets;
  - in Debug values, Watch and Evaluate;
  - in ValueTrail;
  - in `run.finished` outputs (`:567-574`), where a private output is masked in the event but still passed to a
    parent agent.
- c. One CommandCenter: a private input given at run start is stored masked in `runs.inputs` (`ControlRoom.java:1654`);
  the run itself gets the real value.
- d. Studio: a "Private: never shown in logs or run history" checkbox in the variable dialog (`VariablesPanel.tsx:266`,
  next to KPI), a lock mark in the list and table views, and a code-analysis rule `private_to_log` (a warning when a
  private variable is passed to a Log step).
- e. Docs: functional/14 (variables), user-guide/04, reference flow schema.
- f. Tests: `RunnerTest` (masking everywhere above), `DebuggerTest`, `VariablesPanel.test.tsx`, `variables.test.ts`,
  `CodeAnalysis` rule test, a schema test.

## 2.13 Two small fixes from the Phase 1 browser check
- a. The command palette gets "Open the Variables tab", "Open Properties", "Open Triggers" and "Open Dependencies".
  Today typing "variab" finds nothing.
- b. The Variables table scrolls sideways inside a narrow Details panel and keeps the Name column fixed. Today the
  last column is cut off.

---

## Order and delivery

1. Group B first, because 2.12 masking and 2.6 Evaluate share the same masking code: **2.12 → 2.6 → 2.5 → 2.7 →
   2.8**.
2. Then Group A: **2.1 → 2.2 + 2.3 together → 2.4**.
3. Then Group C: **2.9 → 2.11 → 2.10**, and 2.13.

Delivery:
- Work happens on the same branch, one commit per item.
- Each item:
  1. runs its tests;
  2. passes `npm run check` and the Gradle tests of the modules it touches;
  3. gets the usual review: architecture, UI, performance, enterprise.
- UI items are checked in the browser preview with screenshots.
- Pushing to GitHub happens only when the user says so.

Rough size: about 4-5 weeks for one builder, less with builders working in parallel on the three groups. The groups
touch different files, except `Editor.tsx` (A and B) and `App.test.tsx`, which are merged by hand.
