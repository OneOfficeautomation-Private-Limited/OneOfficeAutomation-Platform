# Phase 0 and Phase 1: change list for OK (3 Dec 2026)

This is the numbered list of changes for the 14 items marked Fix now in [upgrade-plan.md](upgrade-plan.md). Nothing is
built yet; building starts on the user's OK.

- **Database**: no schema change is needed. New settings are key/value rows in `settings`, and the current schema
  stays at 55.
- **Paths**: CR = `platform/control-room/src/main/java/com/oneofficeautomation/controlroom`; UI = `platform/ui/src`;
  CLI = `platform/cli/src/main/java/com/oneofficeautomation/cli`.

---

## Phase 0

**0.1 Audit keeps old and new values**
- a. Settings: `Platform.write()` reads the current values before updating. The audit details become
  `{setting: {was, now}}` (`Platform.java` l.664-673). This also covers `saveAiDefaultConnection` and the other
  callers.
- b. Policies:
  - `Policies.save()` reads the old row (l.60) and audits name, kind, folders, description and rules as was/now
    (l.87).
  - `delete()` audits what was deleted (l.97).
  - `CodeAnalysis.savePolicy()` audits was/now rules (l.126).
- c. Console Audit side panel (`console/Audit.tsx` l.301-351): a was → now row per changed key. The Details column
  says "N settings changed".
- d. Details over 3,900 characters keep every key and shorten long values with "…". The hash chain is unchanged.
- e. Tests and docs:
  - Tests: `RunnerSettingsTest`, `PoliciesTest`, and a new `Audit.test.tsx`.
  - Docs: functional/11 §7, user-guide/06 §14.

**0.2 Enforce the runner version an agent needs (`requires.runtime`)**
- a. `FlowValidator` checks the range syntax. It reuses `PackageRegistry.satisfies` (sdk, l.117).
- b. Pools: `Platform.pickDevice` skips runners whose `agent_version` does not satisfy the range.
- c. Named runners: `claimNext` → `requireToolkits` fails the run with a new code `RUN.RUNTIME_MISMATCH`. The message
  names the needed range and the runner's version.
- d. Console Run now: a warning before start when the chosen runner is too old.
- e. Tests and docs:
  - Tests: `ToolkitInventoryTest` (new cases), `RunnerTest` (validator).
  - Docs: architecture/03 l.73, functional/03 §2 and §4, reference/error-codes.md.

**0.3 Grace period before a failing trigger is switched off**
- a. New setting `trigger_failure_grace_days`, default 0 (off), range 0-30 (`Platform.java` DEFAULTS and RANGES).
- b. `switchOffFailingTrigger` switches the trigger off only when the run of failures started at least N days ago.
  It uses `runs.created`, so no new column is needed.
- c. Settings page row under "Runs, triggers and work queues", plus help text in `settingsHelp.ts`.
- d. Tests and docs:
  - Tests: `RunnerSettingsTest`, `TriggerG6Test`.
  - Docs: functional/04, user-guide/05 and 06.

**0.4 Run time limit as a setting**
- a. New setting `run_max_hours`, default 24, range 1-168.
- b. `claimNext` adds `max_run_seconds` to the job. `RunWorker` l.192 uses it instead of the fixed 24 h, and the
  `Agent.java` l.384 backstop uses the same value plus 10 minutes.
- c. Runners older than this release ignore the field and keep 24 h. This is noted in the docs.
- d. Settings page row and help text.
- e. Tests and docs:
  - Tests: `RunnerSettingsTest`, `RunModeWorkerTest`.
  - Docs: functional/03 l.155 and §16, user-guide/06, error-codes RUN.TIMEOUT.

## Phase 1 (Studio)

**1.1 Command palette (Ctrl+Shift+P)**
- a. New `components/CommandPalette.tsx`. Its commands come from `SHORTCUTS`, the navigation menu, the editor toolbar
  "More" menu and the selected step's ⋮ menu. Each command shows its key (`keyOf`). Search is fuzzy. The last 5 used
  commands come first (kept in the browser).
- b. Registered as shortcut `app.palette` in `shortcuts.ts`, handled in `studio/App.tsx`.
- c. Doc fix: functional/14 §6 says Quick add is Ctrl+K, but Ctrl+K goes to the search. The docs will be corrected to
  match the code.

**1.2 Keys to show and hide panels**
- a. Three new shortcuts, handled in `studio/Editor.tsx`:
  - `panel.actions`: Ctrl+B, the Actions panel;
  - `panel.output`: Ctrl+`, the Run dock;
  - `panel.details`: Ctrl+Alt+B, the Details panel (Space keeps working).
- b. A new "Panels" area in the shortcuts list. The order test in `shortcuts.test.ts` is updated.
- c. Doc fix: the functional/14 §1 layout table describes top-bar toggles that are not in the code. It will be
  corrected.

**1.3 "+" between step cards**
- a. A thin "+" appears between two step cards on hover or keyboard focus. Clicking it sets the insertion point
  (`spotFor` / `insertAt` in `flowEdit.ts`). It then opens the Actions search through `ADD_STEP_EVENT`, carrying the
  target and place.
- b. Key Ctrl+Alt+A adds a step after the selected step (Ctrl+Shift+T is kept by the browser).
- c. Tests: `flowEdit.test.ts`, `ActionsPanel.test.tsx`.

**1.4 Favourites and Recent in the Actions panel**
- a. A star on each action row. Two new groups sit at the top, above Triggers: "Favourites" and "Recent" (the last
  10 actions added).
- b. Kept per person in the browser (`usePersistent`, like the other Studio preferences). There is no server store,
  because Studio has no server-side preferences today.
- c. Doc fix: functional/14 §6 says the panel is "grouped by technology", but the code groups by toolkit. It will be
  corrected.
- d. Tests: `ActionsPanel.test.tsx`.

**1.5 Status bar**
- a. A thin bar along the bottom of Studio. It shows:
  - One CommandCenter, connected or not, and the user;
  - the workspace path (the server already sends it);
  - unsaved agents (count);
  - errors and warnings of the open agent (clicking opens the Problems tab);
  - "Runs on: this computer" (Studio runs are always local).
- b. Hidden when Studio is embedded in the console, because the console has its own top bar.
- c. Doc fix: functional/14 §3 says the workspace path is at the bottom of the Explorer. Now it will be true, in the
  status bar.
- d. Tests: `App.test.tsx`.

**1.6 Run to here, and step timings**
- a. "Run to here" on the step ⋮ menu. It is a one-time breakpoint (`StudioDebugger`) plus Debug, and the breakpoint
  is removed when hit or when the run ends.
- b. A new Run dock tab, "Timing", built from the run's `step.finished` events. It lists the slowest steps first, with
  count, total and average per step. Clicking a row jumps to the step.
- c. Tests and docs:
  - Tests: `DebuggerTest`, `App.test.tsx`.
  - Docs: user-guide/04 §3 and §9, functional/14 §12-13.

**1.7 Variables table view**
- a. A List / Table switch in `VariablesPanel` (remembered). The table has one row per variable: name, type, in/out,
  required, default, last-run value and uses. Every column sorts.
- b. Clicking a row opens the existing editor dialog; there is no inline editing in this step.
- c. Tests: `VariablesPanel.test.tsx`.

**1.8 AGENTS.md for coding agents**
- a. When Studio starts on a workspace that has no AGENTS.md, it writes one. A user's own file is never overwritten.
  It covers:
  - where agents live (`*.flow.json`);
  - the flow schema (`contracts/flow-schema/flow.v1.json`);
  - how to list actions (`ooa catalog`);
  - `ooa validate` and `ooa run`;
  - rules: no secrets in steps, use the Vault.
  
  A short CLAUDE.md points to AGENTS.md.
- b. Switched off by the One CommandCenter setting `studio_agents_md` (read when Studio is signed in), or by
  `ooa studio --no-agents-md`.
- c. Tests and docs:
  - Tests: `StudioFilesTest`.
  - Docs: functional/14 §3, reference/cli.md, user-guide/06 (setting).

**1.9 Folder README and What's new**
- a. An agent is one file, not a folder. So when a workspace folder holding a README.md is opened in the Explorer,
  the README shows above its list. It can be folded, and a switch turns it off.
- b. What's new:
  - a new `whats-new.json` bundled with Studio (date, title, one line, doc link);
  - a "What's new" page under the Help menu;
  - a dot on Help when there are entries the person has not seen.
  
  The first entries describe this release.
- c. Tests: `App.test.tsx`, `StudioServerRoutesTest`.

**1.10 Loading without a blank screen**
- a. While the workspace loads, the tree and main area show skeleton rows instead of "Loading the workspace…".
- b. A load that fails shows the error and a Retry button. Today the loading text just stays.
- c. Tabs reopened at start are read-only until toolkits and checks have loaded, with a thin "Loading…" bar. Editing
  is enabled once they are ready.
- d. Tests: `App.test.tsx`.

---

## Delivery

- Work happens on this branch (`claude/uipath-vendor-upgrades-7a35b8`), one commit per item. The research documents
  are committed first.
- Each item:
  1. runs its tests;
  2. passes `npm run check` (UI) or the Gradle module tests (Java);
  3. gets the usual review: architecture, UI, performance, enterprise.
- UI items are checked in the browser preview with screenshots.
- Pushing to GitHub happens only when the user says so.
