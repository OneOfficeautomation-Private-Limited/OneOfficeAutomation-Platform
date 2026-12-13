# Handover: state and pending items (6 Dec 2026, releases and licensing updated 13 Dec)

This document is for the next person working on OneOfficeAutomation. It says what is merged, what is still open,
and how to check and continue. **Start here.** Work through section 5 from top to bottom: each item has a size and a
next action.

Older handovers are still useful for their own areas:
- [research/uipath-parity-2026-12/HANDOVER.md](research/uipath-parity-2026-12/HANDOVER.md): the parity work as it
  was on 3 Dec. Phases 0-3 are now merged, and this page replaces its "pending" sections.
- [integration/document-intelligence/handover-2026-12-02.md](integration/document-intelligence/handover-2026-12-02.md):
  the Document Automation (DocFlow) upgrade.
- [NEXT_VERSION.md](NEXT_VERSION.md): the first draft version (Oct 2026).
- [RUN_LOCALLY.md](RUN_LOCALLY.md): how to run it on one PC.

---

## 1. How to use this document

1. Read sections 2 to 4 once: they cover the state, the rules and the tools.
2. Check that section 2 is still true: `git fetch; git log origin/master --oneline -5`.
3. Take the first open item in section 5.
   - Items in section B need a decision from the product owner before any code is written.
   - Items in sections C, D and F need the owner's marking and a change list first.
4. When you finish an item, mark it done here in the same commit, with the date and commit. Then this page stays the
   one list of what is open.

## 2. State on 6 Dec 2026

### 2.1 Pull requests merged on 6 Dec, in this order

| PR | Branch | What it holds |
|---|---|---|
| #47 | `claude/followups-b1-b4` | Follow-ups B1-B4: <ul><li>every trigger kind is switched off after repeated failures;</li><li>one audit entry for a failed Document Automation trigger start;</li><li>Studio detail tabs, double-click and "Output panel";</li><li>product names out of five guide sentences.</li></ul> |
| #48 | `claude/phase4-coding-agents` | Parity Phase 4 (4.1, 4.2, 4.4, 4.6-4.9, 4.11-4.13), three gaps found while planning (G-a to G-c), and three fixes from the browser check. **Database schema 57.** |
| #49 | `claude/small-fixes-2026-12-06` | Small fixes: <ul><li>user-guide anchors;</li><li>product names out of functional docs 03, 04, 10, 11 and 14;</li><li>the triggers Details column takes the free width;</li><li>an open queue is kept in the page address;</li><li>the AI agents overview counts outside tools;</li><li>Studio lists outside tools from One CommandCenter's registry;</li><li>this handover.</li></ul> |

The parity plan is [research/uipath-parity-2026-12/upgrade-plan.md](research/uipath-parity-2026-12/upgrade-plan.md).
- Phases 0-2 were merged in PR #44 and Phase 3 in PR #46.
- Each phase has a change list in the same folder. The change list is the agreed scope.

### 2.2 What is in the product now (short)
- **The three parts:** One CommandCenter (the console, at `/next/`), OneAgentStudio (`/studio/`) and the OneRunner.
  `platform/scripts/start-ooa.bat` starts them together.
- **Feature modules** sit behind the kernel contract (`platform/modules/*`). See [architecture/README.md](architecture/README.md).
- **Databases:** H2 (local), SQL Server and PostgreSQL. Every schema change has to work on all three.
- **Document Automation** runs as the separate DocFlow service. The platform pins its version (see the DocFlow handover).
- **The assistant and chat** run as the separate OneChat service. Its contract is in
  [integration/one-chat-contract.md](integration/one-chat-contract.md) and
  [integration/onechat-api.yaml](integration/onechat-api.yaml).

### 2.3 Releases, downloads and licences (13 Dec 2026)

- **Version.** PR #57 set the version to `1.0.0`. Between releases `master` carries a development version
  (`1.0.0-dev`): the release script refuses to publish one, and the MSI uses only the `1.0.0` part. To publish, set
  `1.0.0` in `platform/build.gradle.kts`, commit, publish, then set `1.1.0-dev`. Steps:
  [infrastructure/10](infrastructure/10-upgrades-releases-and-patching.md), section 14. **1.0.0 is not published
  yet**: the owner publishes it from the vendor PC once development is done.
- **Customer repository.** `OneOfficeAutomation-Customer-Build` has no releases now (v0.1.0 and v0.1.1 were removed
  on 13 Dec). Its Pages address forwards to the downloads site until the first publish replaces that page.
- **Release files.** PRs #54 to #56: the release notes get their sections from the script, each file in the signed
  manifest carries who may download it, and the installers go to the downloads server's private folder
  (`-Installers server`), not to GitHub. The downloads site (`https://downloads.oneofficeautomation.com`) checks
  each download against the person's licences.
- **Licences.** Customers, partners and staff ask for licences in the licenses portal with **Create a licence**
  (six steps, then approval, signing on the vendor PC with `ooa license sync`, and download from the portal):
  [functional/13](functional/13-licensing-and-editions.md), section 11.
- **Owner-side switches still to do** and support notes for licence-checked downloads: the Docs repository,
  `docs/LICENCE-DOWNLOADS.md`.

## 3. Working rules (from the product owner)

1. **List before building.** Every change starts as a numbered change list. Wait for the owner's OK, even for a rename.
2. **Marking.** For each plan item the owner picks **Fix now**, **Future** or **Not needed**. Build only Fix now items.
3. **One commit per item.** Push each finished item to its branch. Merging to `master` needs the owner's OK.
4. **Quality gate on every change:**
   - tests;
   - architecture, UI, performance and enterprise checks;
   - UI changes are checked in a browser.
5. **UI style:**
   - dense, with one control style;
   - no grey text on grey;
   - contrast checked by numbers (`npm run contrast`);
   - nothing cut off or spilling at 1366 px.
6. **No product names of other vendors** in the UI or in user docs. Labels are written in our own plain words.
7. **Global first.** No hard-coded country values. Every list has an "Other" choice. Country rules are optional packs.
8. **Public repository.** No secrets, customer data, research data or benchmark data in commits. Test passwords stay
   out of the repo and out of chat.
9. **Line endings.** Keep each file's line endings: some docs and Java files are CRLF, and `.bat` files are CRLF.
   - Do not use `sed -i` on CRLF files: it rewrites them as LF.
   - Edit them with a script that keeps `\r\n`.
10. **`.claude/launch.json` is tracked.** Never commit temporary entries in it.
11. **Commit messages** end with the co-author line used in the history (see `git log -1`).

## 4. Building, testing and checking

### 4.1 Builds and tests
- **UI** (`platform/ui`):
  - Set up with `npm ci`. Never link `node_modules` from another checkout.
  - Run the tests with `npx vitest run --maxWorkers=2`, because the default runs out of memory. There are over 820 tests.
  - Check types with `npx tsc --noEmit`.
  - `npm run check` runs typecheck, tests, contrast, licences, peers and build.
- **Java** (`platform`):
  - Gradle projects are named by folder, for example `:governance`, `:runner`, `:control-room` and `:cli`. The
    architecture test is in `:cli`.
  - For targeted tests, add `-x :cli:uiInstall -x :cli:uiBuild`, because uiInstall runs `npm ci`:
    `.\gradlew.bat :governance:test --tests "*AiAgentsTest" -x :cli:uiInstall -x :cli:uiBuild`
  - The full build with every test takes about 40 minutes: `.\gradlew.bat build`.
- **Generated docs.** Regenerate them after changing error codes or CLI commands:
  - `python docs/research/tools/make-error-catalogue.py`
  - `python docs/research/tools/make-cli-reference.py` (writes `docs/reference/cli.md`)

### 4.2 Browser check on a throw-away server
1. Build:
   - run `npm run build` in `platform/ui`;
   - then run `.\gradlew.bat :cli:installDist -q` in `platform`.
2. Start it:
   ```
   platform\cli\build\install\ooa\bin\ooa.bat server --port 8796 --workspace <tmp>\ws --data <tmp>\data --no-agent --no-browser
   ```
3. The first start prints a one-time admin password. Change it at first sign-in, and keep the new one in a file
   outside the repo.
4. Add test data through the API with a short script: sign in, then add runners, agents, connections and runs.
   - A pretend runner registers with `devices/registration-key` and `agent/register`.
   - It then posts `agent/runs/{id}/events` and `agent/runs/{id}/finish`.
   - Use example domains only (`*.example.com`).
5. Check at 1366 x 768. The page's security policy blocks injected style sheets, so try CSS changes with
   `element.style`.

### 4.3 CI and pull requests
- CI (`.github/workflows/ci.yml`) takes about 40 minutes.
- **Dependency review is always red**, because the repository's Dependency graph setting is off.
  - The check is optional.
  - Turning the setting on is the owner's decision (item B5).
- A Maven Central "429 Too Many Requests" error is a rate limit, not a code fault: use "Re-run failed jobs".
- **No `gh` CLI.** The machine used so far didn't have it, so pull requests were opened and merged on the GitHub web
  page, with a merge commit.
- When one PR is built on another, merge the base PR first.

## 5. Pending items

Size: **S** is under a day, **M** is a few days, **L** is a week or more.

### A. Checks to do first (no owner decision needed)

| # | Item | Size | Next action |
|---|---|---|---|
| A1 | Browser check of the three UI changes in #49 | S | **Done 8 Dec** on a test server at 1366 x 768 (branch `claude/hanover-doc-pending-69d68c`). <ol><li>**Queues:** pass. Opening a queue puts `?queue=<id>` in the address, a reload opens it again, and Close removes the key.</li><li>**Studio, Outside tools:** pass (registry ticks, "not in the registry", Other with Add, a variable). Two fixes: the field now has the List / Variable switch of the other list fields (`fa6ac928`), and the Details panel's fourth tab (Dependencies) no longer lies over the fields (`3cef1e53`).</li><li>**Manage > Triggers: not solved, see B7.** Details takes the free width and clips with "…" only when the menu is folded. With the menu open the list is about 1,260 px wide in 1,100 px, so it still scrolls sideways.</li></ol> |
| A2 | Look at Studio's "Suggest" button for the check-in note (4.4) on screen | S | Needs a model connection that answers. Open the check-in dialog, press Suggest, and check two things: the note it writes, and the error text when no model is allowed. |
| A3 | Delete remote branches that are already in master | S | <ul><li>`feature/notify-me`, `feature/queue-retry-policy` and `feature/schedule-alerts-teams`: `git cherry` shows every change already in master.</li><li>`platform/remove-desktop-assistant` is in master as `4a364746`.</li><li>After #47-#49 merge, their three branches can go too.</li></ul>Ask the owner before deleting. |

### B. Decisions for the owner (built one way; confirm or change)

| # | Question | As built |
|---|---|---|
| B1 | Should child agents called by a plain "Run agent" step get a folder access check when they are bundled into the package? | Bundled without a check. AI agent tools do check folder access. |
| B2 | Keep the Phase 4 defaults? <ul><li>AI feedback is kept 365 days (`ai_feedback_retention_days`).</li><li>The AI agents list refreshes every hour.</li><li>A "Repository only" API key cannot start a session.</li><li>Embeddings never use the fallback connection.</li></ul> | As listed. |
| B3 | The CLI catalogue still names other products in `ooa migrate`, the import commands. Keep the names there, since they say what is imported? | Names kept in the migration section only. |
| B4 | Menu label: "Model Connections" or "Model connections"? Labels elsewhere use sentence case. | Unchanged. |
| B5 | Turn on the repository's Dependency graph, so the Dependency review check can pass? | Off, so the check is red. |
| B6 | The run view's AI calls tab (8 columns) scrolls sideways at 1366 px. | **Decided 6 Dec: leave it scrolling.** No action. |
| B7 | The Triggers list (10 columns) still scrolls sideways at 1366 px while the menu is open (found in A1). Even with short names the nine fixed columns need about 1,120 px of the 1,100 px there. Choices: leave it scrolling (as B6); cut Trigger and Agent to a short width with the whole name on hover; or drop a column (for example Last problem, which the Status pill already shows on hover). | Scrolls with the menu open; fits with it folded. |

### C. Parity plan: next phases (each needs marking, then a change list)

| # | Item | Size | Next action |
|---|---|---|---|
| C1 | **Phase 5, platform (5.1-5.15).** <ul><li>Solutions; per-folder values; a promotion pipeline.</li><li>Folder-scoped connections; connector-event triggers; a queue that starts a workflow.</li><li>Recordings of failed runs; decision tables; data store relations.</li><li>Workflow BPMN; user invitations; runner security state.</li><li>Coded apps (5.13); remote debugging (5.14); several tenants (5.15).</li></ul> | L | Ask the owner to mark each item. Then write `phase5-change-list.md` in the style of `phase4-change-list.md`, with a question for each open point, and wait for the OK. |
| C2 | **Phase 6, command batches B1-B8** from `missing-commands.md`. B8 is hypervisors (decision D2). | L | Same steps: marking, a change list, the OK. Build one batch at a time. |
| C3 | Items marked **Future** in Phases 3-4: <ul><li>3.2 tags and properties;</li><li>3.3 "All resources" view;</li><li>3.5 notification centre;</li><li>3.8 logs across runs;</li><li>3.10 page tour;</li><li>4.10 long-term memory for AI agents.</li></ul> | M each | Don't build until the owner moves them to Fix now. |
| C4 | 4.3 agentic Studio assistant | L | Goes into the OneChat service after D1. |

### D. OneChat service

| # | Item | Size | Next action |
|---|---|---|---|
| D1 | **S5c:** <ul><li>a server-sent event stream for answers;</li><li>a person's OneChat data is deleted when the person is deleted here;</li><li>a CI job for the service.</li></ul> | M | Write the change list. The S5a/S5b platform side is on `assistants/s5-onechat` (see E1). |
| D2 | OneChat should use the platform's "Why did this fail?" explain callback (built in 4.12). | S | Part of the OneChat repo's next change. After that, Studio Suggest (A2) can be checked through OneChat too. |

### E. Branches pushed but never merged (check each before deciding)

These branches are on GitHub with work that is **not** in master. For each one:
1. read its commits;
2. rebase it on master in a new branch;
3. run the tests;
4. ask the owner whether to open a PR or close it.

| # | Branch | Commits not in master | What it is |
|---|---|---|---|
| E1 | `assistants/s2-settings`, `s3-tools`, `s4-memory-limits`, `s5-onechat` | 2, 3, 4 and 6 (each contains the one before) | AI assistants S2-S5b: settings, tool rules, memory and limits, confirmed runs. Only `s5-onechat` needs a PR. |
| E2 | `store/get-from-store` | 1 | Store templates and toolkits inside the product. The store website is live. |
| E3 | `tests/command-unit-tests` | 36 | A unit-test agent per command group, plus Document Automation test fixes. Check what is already in master in another form. |
| E4 | `tests/real-world-agents` | 11 | The real-world test agents (RW01-RW08). Their findings were merged in PR #20; the agents themselves were not. |
| E5 | `insights/dashboard-mail-rules` | 1 | Only the owner or an administrator may set up dashboard e-mails. Master has a later dashboard e-mail change, so compare before deciding. |
| E6 | `fix/dependabot-actions-group` | 1 | The Dependabot group for Actions takes only minor and patch updates. |
| E7 | `dependabot/*` (11 branches) | 1 each | Version bumps. <ul><li>Merge minor and patch bumps when CI is green.</li><li>The major bumps need a test run and the owner's OK: JUnit 6, POI 6, Temurin 25, @types/node 26 and jsdom 31.</li></ul> |

### F. Older lists still open

| # | Item | Size | Next action |
|---|---|---|---|
| F1 | OpenAPI description of the CommandCenter API, with a try-it page. The routes are hand-written in `ControlRoomServer`. | M | Change list. |
| F2 | Developer docs website built from `docs/`, so that the help links have pages to open | M | The docs portal repo exists and deploys on push. Decide what is generated from here. |
| F3 | Starter template catalogue in the store, with tests | M | Depends on E2. |
| F4 | One test across modules: OneChat → Document Automation → runner | M | Change list. |
| F5 | Usability round 3 (from `research/usability-review-2026-11-14.md`) | M | Needs the owner's OK for the round. |
| F6 | Usage review proposals (8 Nov list, items 21-27): <ul><li>copy and clone rules in Public;</li><li>a clear Close on tasks opened from Public;</li><li>tidy tables in agent tabs;</li><li>a short written explanation at the top of each command panel;</li><li>"Disable" wording on the step menu;</li><li>one Open command for files and programs;</li><li>notices that close by themselves, except errors.</li></ul> | M | Check which are already done in master, since later rounds built several. List the rest for the owner. |
| F7 | 8 Nov item 10: how global values appear in the variable list | S | Research first. |
| F8 | Document Automation upgrade: next phases | L | Follow the DocFlow handover (`integration/document-intelligence/handover-2026-12-02.md`). Release DocFlow first, then pin it here. |

### H. Portals: owner-only sign-in and "Coming soon" (ON for all four portals since 8 Dec)

The owner asked (6 Dec) for one sign-in in front of docs, downloads, support and store, used only by them, with a
public "Coming soon" front page. The plan, the owner's answers, what is built and the exact steps left are in
**`docs/SIGN-IN-GATE.md` on branch `gate/owner-sign-in`**, in each of OneOfficeAutomation-Docs, -Downloads, -Support and -Store (merged into `main` on 8 Dec; the CI test is green in all four).
The credential is on the owner's PC in `C:\Users\virup\OOA Portal Keys\` (never in a repo).

| # | Item | Size | Next action |
|---|---|---|---|
| H1 | Finish the gate in the downloads repo | S | **Done 8 Dec** (Downloads `gate/owner-sign-in`, up to `764bc07`): the deploy step, the push paths, the compare over SSH, the CI job `sign-in-gate` (green: every check passes on nginx 1.24) and a README section. |
| H2 | Copy it to Docs, Support and Store | S | **Copied 8 Dec**, branch `gate/owner-sign-in` in each (Docs `a0170cc`, Support `0aa8252`, Store `a6eb1c3`); `deploy/vps/gate/` is identical, CI green in all three. **Merged 8 Dec** with the owner's OK: `main` fast-forwarded to the gate branch in all four repos (Docs `a0170cc`, Downloads `764bc07`, Support `0aa8252`, Store `a6eb1c3`). The deploys and CI passed; the Coming soon page is on the server; the sites are still open (sign-in off). Next: H3. |
| H3 | Owner steps | S | **Done 8 Dec.** The org secret `PORTAL_GATE_HTPASSWD` was added (Actions, Public repositories), the four deploys copied the sign-in file (`Sign-in file: 1 user line(s).`), and the owner ran `gate.sh on` for docs, downloads, support and store as root: `gate.sh status` shows all four ON. |
| H4 | Check each site in a browser | S | **Signed-out check done 8 Dec:** all four show Coming soon at `/`, `/signin` and content pages answer 401 with the sign-in box, and robots.txt says `Disallow: /`. Left: the owner signs in once on each (`ooa-owner`, password in `C:\Users\virup\OOA Portal Keys\portal-sign-in.txt`). Undo per site: `gate.sh off <app>`. |

### G. Local housekeeping (only on the machine used so far)

- About 70 git worktrees under `.claude/worktrees/` and in temp folders, mostly from builder agents. Before you remove
  one, check that its branch is in master: `git merge-base --is-ancestor <branch> origin/master` or `git cherry`.

## 6. Limits left as built (known, not bugs)

- **Studio's outside-tools field** lists the registry only when Studio is linked to One CommandCenter. Without the link,
  you type the names with Other and Add.
- **Trace export** to an OpenTelemetry collector is off until `otlp_enabled` and `otlp_url` are set.
- **"Why did this fail?"** sends the AI only the masked last 20 log lines. When no model is allowed, only the
  catalogue's answer shows.

## 7. First commands

```powershell
git fetch
git switch master; git pull
cd platform/ui; npm ci; npx vitest run --maxWorkers=2
cd ..; .\gradlew.bat :governance:test :control-room:test -x :cli:uiInstall -x :cli:uiBuild
```

Then do A1-A3 and take section B to the owner.
