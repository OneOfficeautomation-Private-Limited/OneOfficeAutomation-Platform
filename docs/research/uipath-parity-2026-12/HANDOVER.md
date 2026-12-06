# Handover: UiPath parity work (state on 3 Dec 2026, late evening)

> **Replaced on 6 Dec 2026 by [docs/HANDOVER.md](../../HANDOVER.md).** Phases 0-4 are merged. The pending items
> below are out of date: use the new page for what is open. This page is kept for its notes on Phase 2.

This document is for the next developer. It says what is done, what is left, and how to carry on.

- Branch: `claude/uipath-vendor-upgrades-7a35b8`, pushed to GitHub. No pull request is open yet, and nothing is merged into `master`.
- Start reading here, then [upgrade-plan.md](upgrade-plan.md) (all phases) and [phase2-change-list.md](phase2-change-list.md) (the approved spec for what was just built).

---

## 1. Ground rules (from the product owner)

1. **List before building.** Every change starts as a numbered change list that the owner approves. Once a phase is
   approved, only its listed items are built.
2. **Marking.** For each plan item the owner picks **Fix now**, **Future** or **Not needed**. Do not build Future items.
3. **One commit per item**, with the message `Phase N.M: <title>`.
4. **Quality gate on every change:**
   - tests;
   - architecture, UI, performance and enterprise checks;
   - UI changes checked in a browser with screenshots;
   - the UI is dense, with no grey text on grey, one control style, and contrast checked by numbers (`npm run contrast`).
5. **Push only when the owner says so.** No merging to `master` without the owner's OK.
6. **No vendor names in the product UI.** Labels are written in our own plain English.
7. **Decisions D1-D6** (in upgrade-plan.md):
   - no test module and no AI agent evaluations (D1);
   - B8 hypervisor toolkits will be built (D2);
   - case management waits until after BPMN (D3);
   - coded apps SDK, remote debugging and multi-tenant organisation are planned as 5.13-5.15 (D4-D6).

## 2. What is done on this branch

| Phase | Items | State |
|---|---|---|
| Research | `uipath-*.md`, `missing-commands.md`, `feature-gaps.md`, `data/*.json` | Done (234 features compared: 61 have, 124 partial, 43 missing, 6 not needed) |
| Phase 0 | 0.1 audit was/now; 0.2 `requires.runtime` enforced; 0.3 trigger grace days; 0.4 run time limit setting | Built, tested, browser-checked, pushed |
| Phase 1 | 1.1-1.10: command palette, panel keys, "+" between steps, favourites and recent, status bar, run to here and Timing tab, variables table, AGENTS.md, folder README and What's new, skeleton loading | Built, tested, browser-checked, pushed |
| Phase 2 Group A | 2.1 density, 2.2 compact cards, 2.3 inline required fields, 2.4 zoom and overview strip | Built and unit-tested; **not yet browser-checked** |
| Phase 2 Group B | 2.12 private variables, 2.6 Watch and Evaluate, 2.5 breakpoint options and tab, 2.7 debug settings, 2.8 code analysis in Problems | Built and unit-tested; **not yet browser-checked** |
| Phase 2 Group C | 2.9 step-level diff, 2.11 rename updates callers, 2.10 snippets and CodeMirror editor, 2.13 two small fixes | Built and unit-tested; partly browser-checked by its builder |

The three Phase 2 groups were built in parallel on branches `phase2/group-a`, `-b` and `-c`, which stay local and are
not pushed. They were merged into this branch in this order:
- A by fast-forward;
- C in merge `190e14b6`: one CSS conflict, both sides kept;
- B in merge `cdb14d9e`: conflicts in the user guide (04), `StudioServerRoutesTest.java` and `Editor.tsx`, both sides
  kept in each.

### Test status at handover
- After merging A and C: the full UI suite passed (106 files, 727 tests) and the typecheck was clean.
- After merging B (`cdb14d9e`), all pass:
  - typecheck;
  - the **full UI suite: 110 files, 746 tests**;
  - the touched Java tests, **236 passed**: `:runner:test`, `:governance:test`, and in `:cli:test` StudioServerRoutesTest,
    StudioControlRoomTest, DebuggerTest and PrivateInputsTest.
- Still to run: `npm run check` (contrast, licences, build), the full `:cli:test` and `:control-room:test`, and the
  browser check.
- Each group's builder reported green on its own branch:
  - A: 708 UI tests;
  - B: 717 UI tests plus its Java classes;
  - C: 717 UI tests plus `StudioServerRoutesTest` and `StudioControlRoomTest`.
- Phase 0-1 full run: 1,766 Java tests. Three failed only because the machine was overloaded (printer .NET start,
  browser closed, pool callback timeout), and all three pass on rerun.

## 3. Pending items (do these next, in this order)

### 3.1 Finish the Phase 2 quality gate (required before any PR)
1. Run `npm run check` on the merged branch (the full UI suite already passed after the merge). The `peers` check may fail because node_modules in
   the worktree have drifted; that is known and unrelated.
2. Run the Java tests:
   - `:runner:test`, `:governance:test`, `:control-room:test`;
   - `:cli:test` in full (it takes about an hour; run it in the background).
   Watch especially for `RunnerTest`, `DebuggerTest`, `StudioServerRoutesTest` and `PlatformTest`.
3. Browser check with screenshots, following section 4.2. Focus on:
   - **Group A:** compact versus comfortable rows at 1280 and 1440 px widths; End rows; empty Else hidden; inline
     fields on a selected card; zoom keys; the overview strip with breakpoint, problem and current-step marks.
   - **Group B:**
     - private variable masked in Run output and Debug values;
     - Evaluate and Watch at a pause;
     - conditional, hit-count and log-only breakpoints, and the Breakpoints tab;
     - Debug ▾ settings: slow step, and break on failure;
     - Check now showing rule chips and filters.
   - **Group C:** step diff in the console (Repository > Versions > Compare) and in Studio; rename-input preview;
     Snippets tab; the code editor in a Script step; "Open larger".
   - Combined: the Group A strip should also show Group B's breakpoint kinds (switched off, condition, logpoint).
     Check that A's `StepCard` and B's `BreakpointMark` work together on the same row.
4. Fix anything found, one commit each, titled `Phase 2.N fix: …`.

### 3.2 Known gaps and limits left by the Phase 2 builders (report these to the owner; fix only if approved)
- **2.12:**
  - Private inputs given at run start are kept **encrypted in the vault**; the spec said "stored masked", which would
    have broken rerun and resume. The owner has been told.
  - Inputs saved on **schedules** are not covered yet.
- **2.8:** code analysis runs only on **Check now**. Save and the automatic checks still run only the schema check.
- **2.5:**
  - Changing a breakpoint marks the agent as changed, including on read-only clones.
  - Undo does not reverse breakpoint changes.
  - "Stop on hit" means exactly the Nth hit.
- **2.7:** the desktop red frame round a control has not been tried on a real application. Only the bridge script
  compile and protocol were tested.
- **2.1:** there is no density switch under personal settings, because Studio has no settings page. It is in the More
  menu, the command palette and Ctrl+Alt+D.
- **2.4:** zoom keys work only when focus is in the editor; elsewhere the browser keeps them. The current step is
  scrolled into view only in debug runs.
- **2.10:**
  - the CodeMirror chunk is about 192 KB gzip (the spec said about 150 KB); it is loaded lazily;
  - dark theme is not tested, because only a light theme exists.
- **2.9:** flow files have no agent-level triggers, so handler settings show as changes on their step.
- **Phase 1 notes, now fixed by 2.13:** palette commands for the Details tabs, and the Variables table scrolling in a
  narrow panel.

### 3.3 Docs to check
- `docs/user-guide/04-studio-running-and-debugging.md` and functional/14 got notes from all three groups. Read them
  once after the merge so the order and wording flow.
- Group C changed no docs. Add short notes for 2.9 (compare), 2.10 (snippets and code editor) and 2.11 (rename
  callers) to functional/14 and user-guide/04.

### 3.4 Then ask the owner
1. Whether to open a pull request from this branch to `master`, or to keep building Phase 3 on it.
2. To mark Phase 3 items (console consistency, 3.1-3.11 in upgrade-plan.md) as Fix now, Future or Not needed. Then
   write `phase3-change-list.md` in the same style as `phase2-change-list.md`, and wait for the OK.

## 4. How to work in this repo

### 4.1 Builds and tests
- **UI** (`platform/ui`):
  - set up with `npm ci`; never link `node_modules` to another checkout;
  - test with `npx vitest run --maxWorkers=2`, because the default runs out of memory;
  - `npm run check` runs typecheck, test, contrast, licences, peers and build.
- **Java** (`platform`):
  - always add `-x :cli:uiInstall -x :cli:uiBuild` (uiInstall runs `npm ci` and can wipe node_modules);
  - for example `.\gradlew.bat :runner:test :cli:test --tests "*StudioServerRoutesTest" -x :cli:uiInstall -x :cli:uiBuild`.
- **Local install for a browser check:** `.\gradlew.bat :cli:installDist -x :cli:uiInstall -x :cli:uiBuild`, after
  `npm run build` in `platform/ui`. It writes into `cli/build/generated/ui/studio-next`, which goes into the jar.
- Keep each file's line endings; some docs are CRLF.

### 4.2 Browser check
1. Start a throw-away server:
   `platform/cli/build/install/ooa/bin/ooa.bat server --port 8781 --workspace <tmp>/ws --data <tmp>/data --no-agent --no-browser`.
2. The first start prints a one-time admin password; you choose a new one at first sign-in.
3. Studio is at `/studio/`, the console at `/next/`.
4. For full-size screenshots, use the headless Edge script pattern in `C:\OOA\OneOfficeAutomation-Docs\tools\screenshots\capture.mjs`
   (login through the API, set the cookie, drive with the DevTools protocol, use real mouse events for clicks).

### 4.3 Where things are
- Studio editor: `platform/ui/src/studio/Editor.tsx`, plus the new Phase 2 files:
  - `EditorView.tsx`, `StepCard.tsx`, `InlineFields.tsx` (A);
  - `BreakpointMark`, the Watch and Breakpoints tabs (B, see its commits);
  - `components/StepDiff.tsx`, `components/CodeEditor.tsx`, `components/codemirror.ts` (C).
- Shortcuts: `platform/ui/src/components/shortcuts.ts`. Its test enforces handlers and forbids some browser keys.
- Studio server: `platform/cli/.../StudioServer.java`, `StudioDebugger.java`, `RenameIo.java`, `Snippets.java`,
  `AgentsMd.java`.
- Runner: `platform/runner/.../Runner.java`; masking in `Values.java` and `SecureString`.
- Code analysis: `platform/modules/governance/.../CodeAnalysis.java`, which includes the new rule `private_to_log`.
- Flow schema: `contracts/flow-schema/flow.v1.json` and its two copies (keep the three in sync; `private` was added).

## 5. First commands for the next developer

```powershell
cd <repo>; git fetch; git checkout claude/uipath-vendor-upgrades-7a35b8
cd platform/ui; npm ci; npx vitest run --maxWorkers=2; npm run check
cd ..; .\gradlew.bat :runner:test :governance:test :control-room:test :cli:test -x :cli:uiInstall -x :cli:uiBuild --continue
```

Then do the browser check (3.1), record any fixes, and ask the owner about the pull request and Phase 3 (3.4).

## 6. Later phases (not started; each needs marking and a change list first)

- **Phase 3, console consistency (3.1-3.11):** list standard, tags, all-resources view, jump to folder, notification
  centre, dashboard tiles, run columns, cross-run logs, trigger history, help menu, bulk work-item changes.
- **Phase 4, coding agents and AI quality (4.1-4.13):** `ooa repo` CLI, skills pack, agentic Studio assistant,
  guardrails, traces and cost, "why did this fail".
- **Phase 5, platform (5.1-5.15):** solutions, per-folder values, promotion pipeline, connector triggers, recordings,
  BPMN, the coded apps SDK (5.13), remote debugging (5.14), multi-tenant organisation (5.15).
- **Phase 6, command batches B1-B8** from missing-commands.md, in the order given in upgrade-plan.md. B8 is the
  hypervisors.
