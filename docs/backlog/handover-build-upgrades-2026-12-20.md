# Handover: Build upgrades (Apps, AI building blocks, Ideas), 20 Dec 2026

For the developer taking this over. The owner approved building **every** item in
`docs/backlog/upgrade-review-2026-12-20.md` (same folder): Apps A1-A25, AI building blocks B1-B23, Ideas C1-C18 and the
shared items X1-X5. Each item there has the finding (seen on Dev) and the agreed recommendation. Once all are built,
walk through each item with the owner, one at a time, and fine-tune.

## 1. Where things stand

| Branch (pushed to origin) | Base | State |
|---|---|---|
| `feat/build-upgrades` | master b9310aaf | **Done and MERGED** into master via PR #119 (20 Dec): B5 sentence-case page names, the action catalogue, this handover and the review file. Dev gets it after master's CI. |
| `feat/apps-upgrades` | master b9310aaf, master merged in 20 Dec | **Apps finished and MERGED** into master via PR #121 (21 Dec, merge 1847eea0, all 37 checks green). |
| `feat/ai-blocks-upgrades` | master b9310aaf | **Built 20-21 Dec**: B1-B40 except the items listed as not done in `ai-blocks-report-2026-12-21.md` (same folder: what is done, what is not and why, tests run). Master (with #121) merged in. PR to master open; merge needs the owner's OK. |
| `feat/ideas-upgrades` | master b9310aaf | **WIP** (f36ea4fd): server side only, part-way. Not compiled, not tested. No UI yet. |

The three WIP branches were written by build agents that were stopped mid-task (token limit). Treat them as a head
start, not finished code: **compile, read and test every file** before building on them, and rewrite anything that
does not meet the rules in section 4. Discarding a WIP branch and starting from master is acceptable if it is easier.

Also done on 20 Dec (not part of this work): PR #118 (unit-test kit fixes) merged into `tests/command-unit-tests`.

### 1.1 `feat/build-upgrades` (B5, A23)
- B5: in the UI, server messages and current docs (not docs/research, docs/design, flow files), these page names were
  changed to sentence case: Runner machines, Prompt skills, Model connections, Audit trail, Agent activity, Agent
  repository. Command names (e.g. "Run Prompt Skill") keep title case, like all commands. Not changed (decide with the
  owner): licence names "Attended Runner" / "Unattended Runner".
- Checks: `npx tsc --noEmit` clean; `npx vitest run` 899/899 pass. `./gradlew :cli:test`: 1803 tests, 1 failed
  (ActionCatalogTest: the catalogue checksum); fixed by regenerating `docs/reference/action-catalog.jsonl` with
  `ooa catalog --out docs/reference/action-catalog.jsonl` (build the CLI with `./gradlew :cli:installDist`).
  Whenever command descriptions change, regenerate this file. PR #119 is open for this branch.
- A23 (one docs-link version): could not be reproduced. All pages give `v=<server version>` once `/api/help-links`
  has answered (shell/helpCatalogue.ts; HelpLinks uses useHelpLinks, which re-renders). The `v=latest` seen in the
  review was a page drawn before the answer. Left as is; the page-header part of A23 is B3 (AI editor header).

### 1.2 `feat/apps-upgrades` (A1-A25): files started
`platform/modules/low-code/src/main/java/.../lowcode/`:
- Registries (A8, A10, A24): `AppRegistry.java`, `AppAction.java` (one handler per action), `AppFieldType.java`,
  `FieldTypes.java`; actions `RunAgentAction`, `CreateRecordAction`, `UpdateRecordAction`, `DeleteRecordAction`,
  `AddQueueItemAction`, `GoPageAction`, `OpenLinkAction`, `UnavailableAction` (for actions another module must
  provide: start a workflow, send to a Document Automation process, answer a task, call a saved connection).
- `FieldRules.java` (A9: default, min/max, pattern, length, show/required-when), `Calc.java` (calculated fields).
- `AppVersions.java` (A6: draft, publish, versions, restore), `AppTransfer.java` (A14: export/import, duplicate),
  `AppUsage.java` (A13: used in 30 days).
- Changed: `Apps.java`, `AppEmbeds.java` (A15 expiry/act-as/allowed fields/usage), `DataStore.java`,
  `LowCodeModule.java` (routes, schema() migrations); test `AppsUpgradesTest.java`, `AppEmbedsTest.java`.
- **Done 20 Dec (UI, owner's request "make Apps very user friendly"):**
  - Main page (A4, A13 list): search by name or description with name suggestions, Status and Folder filters,
    sortable columns kept in the address, paging; columns Status, Version, For, Used (30 days), Last changed; fits
    1366 px with no sideways scroll; Actions stays in view.
  - Copy (A14, part): Copy... on each row: new name, draft copy, opens in the builder.
  - A1 lists refresh after a button; A2 app and page in the address (`#/apps?app=<id>&app_page=<page>`, the same
    `?key=` pattern as Queues, not `#/apps/<id>`); A3 no vendor names, chat package route; A5 fields cleared after a
    button works (per button: keep), button disabled while it runs. Builder: Folder field.
  - Checked: low-code UI 19/19, whole UI 903/903, tsc, contrast; on a local server at 1366 x 768.
  - A6 (done 20 Dec): the builder opens the draft; footer Cancel, Preview, Save draft, Publish... (an optional note
    "what changed", button "Publish as version N"); a line says users still see version N, with Discard draft.
    Preview opens the draft as users see it (banner: buttons really run), back to the builder; row menu "Preview
    the draft" and "Versions...": who/when/note per version, Live mark, Compare any two (or the draft) in words
    (diffDefinitions: pages and parts added, removed, changed with the settings, moved), Restore (publishes it again as
    the next version). Tests 23/23 low-code, 907/907 UI; checked in the browser (save draft, preview, publish with a
    note, compare, restore).
  - A7 (done 20 Dec, layout B picked on the canvas https://claude.ai/artifact/Lh2Z8PK24rDpPViPNsDBTf): the builder is a page of
    three panes. Left: pages, "Add a part" (drag onto the page, or click to add after the chosen part; find box) and the
    parts on this page. Middle: the page as its users see it (computer or phone width); click a part to choose it; its
    toolbar has drag, up, down, Copy, Delete; a "Drop here" line shows where a dragged part lands. Right: tabs Part
    (the chosen part's settings), Page (title, remove), App (name, description, folder, who may use it). Undo/Redo
    (typing in one box within a second is one step). The old "Place" select is gone. Tests 23/23 low-code, 907/907 UI.
  - A8 (done 20 Dec, UI; the server part was already on the branch): the builder offers the server's switched-on field
    types (GET apps/registry; the 16 built-in ones when it cannot be read) with each type's settings: choices + "Allow
    other answers", currency code, entity and its field, storage bucket, value (hidden, read-only), formula + decimals.
    The app page draws each type: Other... box, several choices with an Other box, e-mail/tel inputs, amount with its
    currency, people and entity values (GET <id>/options/<part>), file upload (PUT <id>/files/<part>?name=), read-only
    and calculated values (appCalc.ts = Calc.java, worked out while typing; the server works it out again). Fields are
    drawn afresh after a clear. Embed links do the same (EmbedApi.appOptions/appUpload). Tests: low-code 27/27, UI
    911/911; checked on a local server with every type (upload, options, Other, total 59.97 saved by the server).
  - A9 (done 20 Dec, UI; FieldRules.java already enforced it): the builder has Checks (default value; lowest/highest
    for numbers and amounts, earliest/latest for dates; fewest/most characters; a pattern with its own message) and
    Conditions ("Show only when" / "Required when" another field is, is not, is empty, is filled in). appRules.ts has
    the same rules as the server: the page opens with the defaults, hides fields whose condition fails, says under each
    field what is wrong while typing, and stops a button press with "Check <fields>." (required shows after the first
    refused press). The page in the builder says "Shown only when ..." under such fields. Tests: low-code 35/35, UI
    916/916; checked on the local server (limits, pattern, required-when, show-when).
  - A10 (done 20 Dec, UI; the actions were already on the server): the button's "Does" list comes from GET
    apps/registry (built-in list when it cannot be read) and adds Change a data store record (entity, record {field},
    new values), Delete a data store record (entity, record) and Open a link (https:// address with {field}). The four
    actions the module contract cannot reach yet (start a workflow, send to a Document Automation process, answer a
    Task inbox task, call a saved connection) are named under the list with the reason; they need a contract change
    first (owner decision). "Ask first": a question asked in place before the button runs (confirm, up to 300
    characters). A link result opens in a new tab and stays as a link in the Result part. Tests: low-code 37/37, UI
    918/918; checked on the local server (delete with its question, link with {inv} filled in).
- **Finished 20 Dec, in one batch (owner: "fix all, test and check in in one go"):**
  - A10b: three more button actions through services the kernel publishes (new
    `control-room/.../module/SharedServices.java`; a module asks `ctx.service(Type)` and gets null when the owner is
    off, so no module depends on another): **Start a workflow** (orchestration offers `WorkflowStarter`; runs as the
    publisher, start data and reference from {field}), **Send a document to a Document Automation process** (DA offers
    `DocumentIntake`, the same code as the assistant's send tool; only files uploaded to this app are sent),
    **Answer a Task inbox task** (the kernel offers `TaskAnswers`; runs as the person who pressed, never the publisher,
    so only their own tasks; embed links refused). Calling a saved connection stays with agents (said under the list).
    New route `GET apps/document-processes` for the builder's process list. Test `AppsSharedServicesTest.java`.
  - A11 records lists: search, sortable columns, pages, CSV export, filters ({field} values), rows a page, order,
    up to 10 row buttons per row ({row_id}, asked first when they have a question). Files `AppRecords.tsx`.
  - A12 access: "Who may use it" and "Who may change it" pickers (people, teams, roles).
  - A13 folders tree on the Apps list (folders saved with or without a leading / count the same); A14 Import app...,
    Export and Usage... on each row; A15 embed links with expiry, "acts as" role and allowed fields (`AppAdmin.tsx`).
  - A16 Run > My apps (`MyApps.tsx`): the live apps shared with the person.
  - A17 Create app asks what to start from: blank, a data store entity, an agent's inputs, a Document Automation
    process, or one of three templates (`AppStart.tsx`; shared pickers moved to `pickers.tsx`).
  - A18 required fields marked with *; a button that waits says "Fill in X first". A19 numbers and dates in the app's
    language. A20 outputs titled in the app's words; the field the server names in a refusal is marked until changed.
  - A21 page width (narrow, standard, wide, whole window) and two columns, with "Full width" per part.
  - A22 entity, field and value pickers in the builder. A25 app settings: accent colour (text colour worked out for
    contrast), logo address, language, and the page to open after a button works.
  - The address bug: going back and forward keeps the open app and its page.
  - Checks: UI 926/926, contrast, tsc; Java low-code, orchestration and document-automation tests; browser at
    1366x768 on the local test server (folders, two columns, accent, de-DE total 3.703,50, after-button page,
    Create app from an entity, Run > My apps).

### 1.3 `feat/ai-blocks-upgrades` (B1-B40)

**Superseded 21 Dec:** see `ai-blocks-report-2026-12-21.md` for the finished state. The notes below describe the
WIP as it was found on 20 Dec.

#### As found on 20 Dec: files started
`platform/modules/ai-services/src/main/java/.../ai/`:
- `SkillTests.java` (B7), `SkillOutputs.java` (B8), `SkillSafety.java` (B11), `SkillSharing.java` (B14),
  `SkillTemplates.java` (B18), `SkillUsage.java` (B13 used by, B21), `SkillMeta.java` (B9 inputs, B20 display name),
  `GuardrailSets.java` (B19), `KnowledgeSources.java` (B15), `KnowledgeSettings.java` (B16, B4 cut-off).
- Changed: `PromptSkills.java` (B6 try draft, B12 live version/pin), `KnowledgeBases.java`, `TryBoxes.java`,
  `AiServicesModule.java`; toolkit `platform/toolkits/ai/.../AiSkillsPackage.java`, `KnowledgePackage.java`, new
  `SkillRules.java` (enforcing safety/guardrails when an agent runs a skill: check agents still work unchanged).
- Tests: `PromptSkillsTest.java` changed, `AiBlocksUpgradesTest.java` new.
- Already on master in `feat/build-upgrades`: tab label "Prompt skills" (ui/src/modules/ai-services/module.ts).
- Not started: every UI part (`platform/ui/src/modules/ai-services`): B1, B2, B3, B10, B17, B22, B23 and the screens
  for all of the above.

### 1.4 `feat/ideas-upgrades` (C1-C18): files started
`platform/modules/coe/src/main/java/.../coe/`:
- `IdeaStages.java` (C4), `IdeaScoring.java` (C5, C17; existing ideas must keep their scores: test it),
  `IdeaConfig.java` (C3, C6 departments with Other), `IdeaValue.java` (C11, C15), `IdeaComments.java` (C7),
  `IdeaFiles.java` (C7 attachments), `IdeaHistory.java` (C8), `IdeaApprovals.java` (C14), `IdeaBuilder.java` (C10
  start building), `IdeaTransfer.java` (C13 export), `IdeaViews.java` (C18), `IdeaFeatures.java` (switches).
- Changed: `Ideas.java`, `CoeModule.java`, tests `IdeasTest.java`, and `platform/cli/src/test/.../ModulePermissionsTest.java`
  (new permission ideas.suggest for C12).
- Not started: every UI part (`platform/ui/src/modules/coe`): C1, C2 read view, C9 board, C12 suggest form, C13 report,
  C16 form sections, C18 views, and the screens for all of the above.

## 1.5 CI on 20 Dec (all runs finished)

| Run | Result | Why / next step |
|---|---|---|
| PR #119 (`feat/build-upgrades`), first push | Failed: Windows "Build and run every test", in `:cli:test` | The action catalogue checksum (see 1.1). Fixed (f12de35a); the PR's CI and Security then passed and PR #119 was merged. The branch's own push run failed once in `:agent:compileJava` (stale cache, no error text) and passed when re-run. |
| `feat/apps-upgrades`, `feat/ai-blocks-upgrades`, `feat/ideas-upgrades` | Failed (Windows build; Apps also the headless runner job) | Expected: unfinished code, never compiled. Fix while finishing each track. |
| `tests/command-unit-tests` after merging PR #118 | Failed: PostgreSQL job, `:control-room:compileTestJava` with `control-room` main taken from the build cache | The same code passed on the PR. Stale build cache: the re-run (attempt 2) passed. |

CI tips: a compile step that fails within a minute with no error text has so far always been a stale build cache; re-run the failed job. The job page hides most of the log; open the failed step to read it. Unauthenticated API calls are limited
to 60 an hour, so poll the runs list every few minutes, not every run separately.

## 2. Suggested order
1. Done: `feat/build-upgrades` merged (PR #119). Start from master.
2. One track at a time (Apps, then AI, then Ideas), each as its own PR: compile the WIP, finish the server side and
   its tests, then the screens. Defects (D) first inside each track.
3. Shared items while doing the tracks: X1 one list pattern (use `components/useListState.ts`, sticky Actions, as on
   Repository/Queues), X3 one sharing picker (`components/PrincipalPicker.tsx`), X4 one versions model, X5
   export/import. Build these once and reuse in all three tracks.
4. Design items go on the canvas first, as options for the owner (A7 two-pane app builder, C9 board, B17 overview
   strip, C16 form layout), before building them.
5. After each PR: Dev auto-deploys on green master. Check on owner.dev (Build > Apps / AI building blocks / Ideas) at
   1366 and 1920 px, then walk through each item with the owner.

## 3. How to build and test
- Java: `cd platform && ./gradlew :low-code:test` / `:ai-services:test` / `:coe:test` / `:toolkits-ai:test`, plus
  `:control-room:test` and `:cli:test` (ArchitectureTest, ModuleMapTest, ModulePermissionsTest).
- UI: `cd platform/ui && npx tsc --noEmit && npx vitest run src/modules/<low-code|ai-services|coe>`; full run before a PR.
- New tables: append migrations to the module's `schema()`; never edit an old migration; SQL must work on H2,
  PostgreSQL and SQL Server.
- CI: GitHub Actions on the PR (Linux and Windows builds, Security). A Maven 429 failure: re-run the job.
- Test data on Dev from the review (made-up): record UT-CUST-901 in entity ru_credit_watch, idea "RU Match bank
  statement lines ...". Dev has no model connection, so AI Try cannot run there (that is item B1).

## 4. Rules the owner set (all mandatory)
- **List before building**: give the owner the numbered list of changes for anything not already in the review file.
- **Extra-modular**: each capability in its own class/file, its own switch, its own tables; registries instead of
  lists fixed in code; modules talk only through ModuleContext; defaults keep today's behaviour.
- **Global and configurable**: no hard-coded currency, country or language; every pick list has "Other".
- **Never name another automation or software vendor** in UI, docs, tests or examples (use acme.example).
- **Sentence case** for page names, tabs and headings.
- **UI look**: dense and professional; white panels; text #17202b / #353e4c (never lighter than #4b5565); no grey
  behind text; controls 30-32 px, 6 px radius, border #7d8797; one filled main button per area.
- **Enterprise**: permissions checked on the server; every change audited; no secrets in code, logs or tests;
  accessible (labels, keyboard, Esc closes dialogs); docs and module README updated.
- Git: keep each file's line endings (Python `newline=''`; check `git diff --stat` for whole-file rewrites); never
  commit `.claude/launch.json`; never force-push; merges into master only with the owner's OK.
