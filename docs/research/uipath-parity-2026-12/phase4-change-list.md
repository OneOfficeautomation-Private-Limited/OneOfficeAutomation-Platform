# Phase 4: change list (5 Dec 2026)

This is the numbered list of changes for the ten Phase 4 items the owner marked **Fix now** on 5 Dec 2026, from
[upgrade-plan.md](upgrade-plan.md): 4.1, 4.2, 4.4, 4.6, 4.7, 4.8, 4.9, 4.11, 4.12 and 4.13 (4.13 without evaluation
scores, decision D1).

The rest of Phase 4 is not in this list:
- **Future:** 4.3 (agentic Studio assistant; it goes into OneChat after S5c) and 4.10 (long-term memory).

The owner was asleep when this list was written and asked for the work to be finished overnight. The decisions below
follow the answers of 5 Dec and the code as it is; each one is marked so it can be changed in review. Nothing here
goes to master without the owner's OK.

Branch `claude/phase4-coding-agents`, from the tip of `claude/followups-b1-b4`. One commit per item part.

**Paths**
- CLI = `platform/cli/src/main/java/com/oneofficeautomation/cli`
- CR = `platform/control-room/src/main/java/com/oneofficeautomation/controlroom`
- RUN = `platform/runner/src/main/java/com/oneofficeautomation/runner`
- AGT = `platform/agent/src/main/java/com/oneofficeautomation/agent`
- PKG = `platform/packages/src/main/java/com/oneofficeautomation/packages`
- AI = `platform/toolkits/ai/src/main/java/com/oneofficeautomation/packages` (AI agent step: `AiAgentPackage.java`)
- GOV = `platform/modules/governance/src/main/java/com/oneofficeautomation/modules/governance`
- INT = `platform/modules/integration/src/main/java/com/oneofficeautomation/modules/integration`
- CHAT = `platform/modules/one-chat/src/main/java/com/oneofficeautomation/modules/chat`
- CONV = `platform/conversation/src/main/java/com/oneofficeautomation/conversation`
- UI = `platform/ui/src`

**Database:** one kernel migration, schema 56 → **57** (`CR/Db.java`), the same on H2, SQL Server and PostgreSQL. It
goes in first, as its own commit, so the three build groups share it:
- `api_keys.scope VARCHAR(20)` (4.1);
- `model_connections.fallback VARCHAR(60)` (a connection name) and `model_connections.data_region VARCHAR(60)` (4.8);
- `ai_calls.step_id VARCHAR(200)`, `ai_calls.sub_run_id VARCHAR(200)` and the index `ai_calls_run (run_id, ts)` (4.11;
  `ai_calls.cost` is there since schema 54, so 4.11 fills it rather than adding it);
- table `ai_feedback` (id, ts, username, kind, rating +1 or -1, comment_text, ref, run_id, bot_path, step_id,
  connection, question, answer) with indexes on `ts` and `(bot_path, ts)`; it moves with the run history (4.13).

Module-owned tables use each module's own `schema()`: the outside tools registry (integration module, 4.9) and the AI
agent step index (governance module, 4.13).

**Flow file:** new optional inputs on the AI agent step only (4.7, 4.9); old flows run unchanged. **API v1:** new
fields and routes only.

## Decisions this list takes

| # | Question | Taken |
|---|---|---|
| Q1 | May an API key be limited? | Yes. A key gets a **scope**: *Everything you may do* (today's behaviour, the default) or *Repository only* (`/api/repo/*`, `/api/auth/me` and code analysis). A pipeline should use a Repository-only key. |
| Q2 | Checking in from a pipeline needs a check-out first | `ooa repo checkin` checks the agent out and in again in one go when nobody else has it checked out. It refuses when someone else does. No server change. |
| Q3 | What does `ooa repo promote` do? | It **makes a version live** (`repo/production`), which becomes a go-live request when approval is on. Moving agents to another server stays in Manage > Lifecycle. |
| Q4 | Where do CLI keys come from? | From an environment variable (`OOA_API_KEY`, or `--key-env NAME`), never a file or the command line. The address comes from `--url` or `OOA_URL`. `--ca` and `--proxy` work as in `ooa region`. |
| Q5 | The name "skills" is taken (Prompt Skills) | The command is `ooa coding-skills install`, so it is not confused with Prompt Skills in the product. |
| Q6 | Which coding agents? | Claude Code: one folder per skill under `.claude/skills/`. Codex and other tools: the same text in a marked block of `AGENTS.md`, which is refreshed while the owner's own text around it is kept. |
| Q7 | "What changed" suggestion | Only on the person's click. It fills the box for the person to edit, never checks in by itself, and is hidden with a reason when no model is allowed. One suggestion per check-in, from the first agent's step diff. |
| Q8 | What counts as an AI agent "with no limits"? | Time limit 0 or missing, or more steps or tokens than the rule's thresholds (25 steps, 200,000 tokens to start), or a limit given as a variable. |
| Q9 | What is a "sensitive tool"? | The rule lists them: agent paths, folders, or `mcp:NAME` and `mcp:*`. An AI agent that uses one without marking it "Needs a person's approval" gets a finding. |
| Q10 | Prompt injection: what does Block do? | The step **stops** with `AI.PROMPT_INJECTION`, as the toxicity check's Block does. Log writes a guardrail line in the run and carries on. The check is offline (patterns), with no outside service. |
| Q11 | Tool-call rules | A list in the folder's AI guardrails policy: which tool (agent path or folder, `mcp:NAME`, `a2a:NAME`, `knowledge`, `form`) and what to do (allow, log, block, ask a person). The first rule that matches decides; no match means allow. "Ask" uses the step's approvers, else the policy's approvers. |
| Q12 | Fallback model connection | Each connection may name **one** fallback. Chains are followed up to 3 steps, with no loops. The fallback is used when a call fails for a reason worth retrying elsewhere (timeouts, provider errors, rate limits, refused key, unknown model, budget or call limit), and after the connection's retirement date. It must pass the same role and folder-policy checks, or it is skipped. Within one AI agent step, once the fallback is in use it stays in use for the rest of the step. |
| Q13 | A retired connection with no fallback | It keeps working, and the warning strip stays. Nothing stops on the date by surprise. |
| Q14 | Region routing | A new field **Data region** (where the provider keeps the data), separate from today's provider region (which AWS connections use to sign calls). A folder's AI policy may list the allowed data regions. A call to a connection outside them goes to its fallback in an allowed region, or fails with `AI.REGION_NOT_ALLOWED`. The region list is open (suggestions plus Other). |
| Q15 | Outside MCP servers and A2A agents | A registry kept by One CommandCenter, each entry in a folder. Agents in that folder and below may use it. The token is a vault reference. Only `https://` is accepted, except to this computer or a private network. |
| Q16 | A2A version | The A2A JSON-RPC binding in its current published version (checked against the specification before coding). The agent card is read from `/.well-known/agent-card.json`. |
| Q17 | Run trace storage | Spans are **built from the run's events** when the trace is opened; no spans table. Events get the enclosing step and the sub-run, so nesting is exact. |
| Q18 | AI cost | Worked out by One CommandCenter when a run's AI calls are stored, from the connection's prices. Runners never get prices. |
| Q19 | OTLP export | Off by default. One trace per finished run is sent over OTLP/HTTP JSON (no new library) with OpenTelemetry's GenAI attribute names. No variable values, prompts or answers are sent: only action names, step ids, times, statuses, model, tokens and cost. |
| Q20 | "Why did this fail?" without a model | Everyone gets the plain answer from the error catalogue (what the code means, the fix, the step). People with an allowed model also get a short AI explanation, marked as AI-written. Log lines sent to the model are masked. |
| Q21 | Feedback on AI answers | A thumbs up or down with an optional comment on: One Chat answers, "Why did this fail?" answers, Studio assistant answers and an AI agent step's outputs in a run. Stored with a masked snapshot of question and answer (2,000 characters each), kept `ai_feedback_retention_days` (default 365). |
| Q22 | New pages without canvas designs | The new screens (Trace tab, AI agents overview, Outside tools) reuse the existing patterns: the Phase 3.1 list standard, the run view's tabs and the Connections page. They are not new designs, so no canvas round. Shown to the owner in screenshots for review. |

---

## Shared groundwork

**G-a. Schema 57** (kernel), as listed above.

**G-b. Run events from child agents and AI tool runs are kept (bug found while mapping 4.11).**
Each child run and each AI agent tool run numbers its events from 1, while the runner sends them all under the parent
run's id (`RUN/Runner.java:343`, `:537`, `:1902`; `AGT/Agent.java:531`). One CommandCenter keeps one event per run and
number (`CR/ControlRoom.java:2026`), so child events whose number is taken are dropped. So are the parent's later events
that came after a child used their number, including `run.finished`.
- The runner gives every event leaving a job one numbering (`AGT/RunWorker.java:165`; serverless
  `CR/runs/ServerlessRuns.java:140-145`). The event keeps its own run id, so the sub-run is known.
- An event longer than the column is stored with its long values shortened, so it stays valid JSON
  (`CR/ControlRoom.java:2028`). Reading events skips one that cannot be read instead of failing the whole run view
  (`:2516`).
- The console Steps tab tells the same step id in two sub-runs apart (`UI/console/Activity.tsx:593-602`).
- Tests: a parent with a child agent and an AI agent tool run keeps every event, in order, in One CommandCenter.

**G-c. One Chat and the Studio assistant honour "AI switched off"** (bug found while mapping 4.12):
`CHAT/ChatModel.java:71-76` gives the model client no `ai_guardrails` service, so `ai_enabled = 0` is not seen.

---

## 4.1 `ooa repo` CLI with an API key

- a. API key scope (Q1): the My account dialog gets a Scope choice; the key list shows it; `CR/Platform.java:551-586`
  stores and checks it; `CR/ControlRoomServer.java:392` refuses a Repository-only key outside its routes with
  `CR.FORBIDDEN` "This API key may only use the repository". The audit entry for creating a key records the scope. The
  stale hint "Manage > Settings > API access" (`CR/ControlRoom.java:466`) points to My account > Your API keys.
- b. New command group in `CLI/FullCommands.java`, `ooa repo`, on an HTTP helper copied from `ooa region`'s `call()`
  (Bearer, error map to `OoaException`, `--ca`, `--proxy`):
  - `ooa repo list [--folder F] [--search Q]`
  - `ooa repo versions PATH`
  - `ooa repo get PATH [--version latest|production|N|label] [--out FILE]`
  - `ooa repo checkout PATH [--out FILE]` (locks it for you and writes the file)
  - `ooa repo checkin FILE --path PATH --comment TEXT [--live]` (Q2; an agent with no live version goes live, as in
    Studio)
  - `ooa repo undo-checkout PATH`
  - `ooa repo analyze FILE|PATH [--version V]` (the folder's code-analysis rules; exits 1 on errors)
  - `ooa repo promote PATH --version N --comment TEXT` (Q3)
  - every command takes `--json` for scripts; exit codes 0 done, 1 problems found or wrong use, 2 refused or failed.
- c. `ooa validate FILE --json` prints the problems as JSON (for 4.2).
- d. Docs: `docs/reference/cli.md` regenerated; user-guide/15 (publishing) gets "From a pipeline"; architecture/06
  (security) notes key scopes. Tests: a CLI test against a test server (list, checkout, checkin, analyze, promote; a
  Repository-only key refused elsewhere).

## 4.2 Skills pack for coding agents

- a. `ooa coding-skills install [--dir WORKSPACE] [--for claude,codex]` (Q5, Q6), in `CLI/FullCommands.java`. It
  writes:
  - `.claude/skills/ooa-build-agent/SKILL.md`: how agent files are made (flow schema, where agents live, the action
    catalogue from `ooa catalog`, stable step ids, credentials through the vault);
  - `.claude/skills/ooa-check-agent/SKILL.md`: `ooa validate --json` and `ooa repo analyze --json`, reading problems
    and fixing them;
  - `.claude/skills/ooa-run-agent/SKILL.md`: `ooa run -i`, secrets from `OOA_SECRET_*`;
  - `.claude/skills/ooa-check-in/SKILL.md`: `ooa repo checkin` with a key from the environment;
  - `.ooa/flow.v1.json` copied from the installed product, for offline schema checks;
  - a marked block in `AGENTS.md` with the same guidance (created when missing; the text outside the block is kept).
- b. Each run replaces only the files and the block it wrote, and says what it changed. The text has no product
  comparisons and no secrets.
- c. Studio's AGENTS.md (Phase 1.8) gets one line pointing to `ooa coding-skills install`.
- d. Docs: user-guide/02 "Working with a coding agent"; cli.md. Tests: install into an empty folder and into one with
  its own AGENTS.md text; running it twice changes nothing.

## 4.4 AI suggestion of "What changed" at check-in

- a. Studio's check-in dialog (`UI/studio/ControlRoom.tsx:333-369`) gets **Suggest** next to "What changed" (Q7). It
  works out the step diff of the first agent against its latest checked-in version with `diffFlows` and
  `diffSummary` (`UI/components/StepDiff.tsx`, now exported), and sends the changed steps' names and fields, not
  values, to Studio.
- b. Studio route `POST /api/assistant/describe-change` → One CommandCenter `POST /api/assistants/studio/describe`
  (one-chat module, the person's allowed model and allowance, purpose `studio_change_note`), with Studio's own model
  connections as the fallback when One CommandCenter answers 404, as "Build from a description" does.
- c. The answer is one or two plain sentences of at most 300 characters. A new agent gets "First version: …" from
  its steps.
- d. Tests: the dialog fills the box and leaves it editable; no model, no button (with the reason as a tooltip); the
  diff text carries no values.

## 4.6 Code-analysis rules for AI agents

New rules in `GOV/CodeAnalysis.java`, shown in Manage > Policies > Code analysis like the others:
- a. `ai_agent_limits` (warning, on): Q8, with the thresholds as rule settings.
- b. `ai_agent_sensitive_tools` (warning, on): Q9. It also flags an outside MCP server with no tool list (every tool
  offered) and sensitive tools with no approvers ("in an unattended run they are refused").
- c. `ai_agent_tool_description` (error, on): a tool agent with no description fails at run time today
  (`AGENT.TOOL_UNDOCUMENTED`). The rule finds this at check-in and in on-demand analysis, by reading each tool agent's
  latest version. Studio's offline analysis has no repository, so it skips this rule and says so.
- d. Boolean rule settings are saved as booleans in the rules editor (`UI/console/RepoTools.tsx:231-235`).
- e. Docs: user-guide/06 (code analysis), functional/09. Tests per rule, including an agent with two AI agent steps.

## 4.7 Prompt-injection check and tool-call rules

- a. AI guardrails policy (`GOV/Policies.java:130-164`, `UI/modules/governance/Policies.tsx`) gets:
  - **Prompt injection**: Off, Log, Block (Q10);
  - **Tool rules** (Q11), with **Approvers** for "ask a person" (`user:` or `role:`).
- b. An offline injection rater in `PKG/` beside `Toxicity.java`: instruction overrides, requests to reveal the
  system prompt, role switches, hidden instructions in markup or invisible characters, and instructions to send data
  to an address. It rates text and names what it found.
- c. The AI agent step (`AI/AiAgentPackage.java`) checks:
  - every tool result (agents, outside MCP and A2A tools, knowledge passages, forms) before it goes back to the model;
  - outside tool descriptions when the tool list is built;
  - the goal and instructions once at the start.
  The tool rules are checked before every tool call, for every kind of tool.
- d. What happened is recorded in the run as a `guardrail` event (kind, action, tool, rule), with no text from the
  content. Stops fail the step with `AI.PROMPT_INJECTION` or `AI.TOOL_BLOCKED`.
- e. **What it stopped** counts them, and now also toxicity stops (`AI.TOXIC_PROMPT`, `AI.TOXIC_ANSWER`), which it
  missed (`GOV/Policies.java:28`).
- f. Approval tasks show the tool's inputs masked when the policy masks (`AI/AiAgentPackage.java:186-190`).
- g. Docs: functional/09 (guardrails; the out-of-date lines on unattended approvals and the `blocked` status), user-guide/13.
  Tests: the rater; each action; tool rules first-match; ask with the policy's approvers.

## 4.8 Fallback model connection and region routing

- a. Model connection form (`UI/console/ModelConnections.tsx`): **Fallback connection** (a list of the others) and
  **Data region** (Q14). Saving refuses a loop or a fallback the connection's roles could not use
  (`CR/Platform.java:1941-1986`). Deleting a connection that others name as their fallback is refused with their names.
- b. `connectionsForJob` (`CR/Platform.java:2040-2063`) sends each connection's fallback and data region, and the
  retirement date.
- c. The runner's model calls (`PKG/ModelConnections.java`, `PKG/LlmClient.java`) try the fallback on the reasons in
  Q12 (the gateway's list, `CR/AiGateway.java:44-45`), and after the retirement date. Each switch is a `log` line and
  the AI call records the connection that answered.
- d. The folder AI policy gets **Allowed data regions** (Q14).
- e. One Chat and the Studio assistant use the same fallback (they call the same client).
- f. Docs: functional/09 (§ model connections), user-guide/06. Tests: fallback on a timeout and on a 5xx; no loop;
  retired date; region not allowed, with and without an in-region fallback; an AI agent step stays on the fallback.

## 4.9 Outside MCP servers and A2A agents per folder

- a. Integration module table `outside_tools` (id, name, kind `mcp` or `a2a`, url, token vault reference, folder,
  tools offered, tools that need approval, description, enabled, created by, created).
- b. Page **Manage > Outside tools** (list standard; add, edit, test connection, switch off). Managing needs the new
  permission `outside_tools.manage` (admins at first) and Manage access to the entry's folder; seeing needs View on
  it.
- c. Address rules (Q15), also in `PKG/McpClient.java`, which today accepts `http://` to any host.
- d. The AI agent step gets **Outside tools** (names from the registry, Q15). The runner asks One CommandCenter for an
  entry by name during the run, as knowledge bases do (`modules/ai-services/.../KnowledgeBases.java:93-101`), and gets
  it only if the agent's folder is the entry's folder or below it. Tool names are `mcp:NAME` and `a2a:NAME` and they
  are not confused with tool agents (`CR/ControlRoom.java:1259-1260`).
- e. A2A client toolkit `ooa.a2a` (Q16): Get agent card, Send message (waits for the answer up to a time limit), Get
  task. Each takes a registry name, or an address and a credential. An A2A agent in the registry is also an AI agent
  tool (`a2a:NAME`).
- f. Security fixes found while mapping:
  - One CommandCenter's own MCP endpoint lists agents in `tools/list` without checking that the user may see them
    (`INT/McpServer.java:90-106`); it now does.
  - Tool agents are bundled into a run without checking the run user's folder access (`CR/ControlRoom.java:1993-2006`).
    Checked with a test first; if confirmed, a tool agent the user may not run is refused with the reason.
- g. Docs: functional/09, user-guide/13, architecture/06, the generated toolkit pages and action catalogue. Tests:
  folder scoping, address rules, A2A against a stub server, the MCP list check.

## 4.11 Run trace with spans, AI tokens and cost; OTLP export

- a. Events carry where they sit: `step.started` gets the enclosing step and the sub-run (`RUN/Runner.java:1034`),
  so parallel branches nest correctly (with G-b).
- b. `GET /api/runs/{id}/trace` (Q17): spans with name (action), step, sub-run, start, end, status and error code, and
  the AI calls of each step (tokens, cost, model, connection). It needs `runs.view` and View on the agent's folder.
- c. AI calls keep their step and sub-run, and get a cost (Q18) in `CR/Platform.java:790-815`.
  `aiCallsOfRun` and AI governance show cost (the help text already promises it).
- d. Console run view gets a **Trace** tab (Q22): a waterfall of nested spans with times, AI tokens and cost per span
  and totals. A click on a span opens that step in the Steps tab. The AI calls tab gets Cost.
- e. **Trace export (OTLP)** on Manage > Event subscriptions (Q19): address, headers as vault references, on or off,
  and a test send. A queue sends each finished run's trace and retries for up to an hour (`CR/` beside
  `EventSubscriptions.java`).
- f. Docs: functional/11 (trace, OTLP; the line "no OTLP exporter" goes), architecture/03 (the event table gains
  `step.healed`, `interrupt.handled` and the new fields), infrastructure/11. Tests: trace of a run with a child agent,
  parallel branches and an AI agent; OTLP against a stub collector; cost.

## 4.12 "Why did this fail?"

- a. `POST /api/runs/{id}/explain` (one-chat module, the person's allowed model, purpose `run_explain`; Q20). It
  sends the error, the failing step and its action, a child agent's error, the last 20 log lines (masked) and the
  catalogue's fix. It answers with the catalogue part always and the AI part when a model is allowed. It needs
  `runs.view` and View on the agent's folder.
- b. Console: **Why did this fail?** in the failed run's error box (`UI/console/Activity.tsx:663-670`), with the
  answer below it and the feedback buttons (4.13).
- c. One Chat (built-in engine): a "Why did it fail?" button on run-failed messages, and a read tool for the
  person's own failed runs (`CONV/Conversation.java`). The messages are added in all five languages.
- d. OneChat service: the callback `POST runs/{id}/explain` is added to the contract (`docs/integration/one-chat-contract.md`)
  for the service to use after S5c.
- e. Docs: user-guide/05, user-guide/16, functional/11. Tests: catalogue-only answer; masked log lines; folder check;
  the button in the console and in One Chat.

## 4.13 AI agent overview and feedback on answers (no evaluation scores)

- a. Governance module index `ai_agent_steps` (path, version, step, connection, number of tools, limits), kept at
  check-in and filled once at start for live versions, so the page never reads agent files.
- b. Page **Monitor > AI agents**: each live agent with AI agent steps, with its folder, steps, model connection,
  runs and success rate over 30 days, AI calls, tokens, cost, feedback (up and down), the last run and code-analysis
  findings. A click opens a panel with the same figures per step and the latest feedback comments.
- c. Feedback (Q21): table `ai_feedback` (schema 57), `POST /api/ai/feedback`, and thumbs on One Chat answers, "Why
  did this fail?", Studio assistant answers and an AI agent step's outputs in the run view.
- d. Retention: setting `ai_feedback_retention_days`, purged with the other history, and included in tenant moves.
- e. Docs: functional/09, user-guide/06 and /14. Tests: the index after check-in and at start; the page's figures
  against the runs; feedback saved, masked and purged.

---

## Order and delivery

1. G-a schema 57, G-b event numbering, G-c AI switch in One Chat (on the branch, before the groups start).
2. Three groups in parallel, each in its own worktree, merged in this order:
   - **A (CLI and Studio):** 4.1, 4.2, 4.4;
   - **B (AI safety):** 4.6, 4.7, 4.8, 4.9;
   - **C (trace and operations):** 4.11, 4.12, 4.13.
3. Full build with every test, a browser check of the new screens with screenshots, and the error catalogue and
   generated docs regenerated.
4. Push the branch. No pull request is merged to master without the owner's OK.
