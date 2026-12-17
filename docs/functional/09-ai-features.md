# 09 AI features

## What this covers

The AI capabilities of ONEOFFICEAUTOMATION and the controls around them: Model Connections (providers, roles,
budgets and limits, personal-data masking, content check, connection test), AI governance, the AI calls of a run,
Prompt Skills, the generative AI, AI agent and web goal agent actions, Knowledge Q&A, document extraction with
confidence, the Studio assistant, AI assistants connecting over the Model Context Protocol (MCP), the AI agents
overview and people's feedback on AI answers.

## Contents

1. Model Connections
2. Budgets and call limits
3. Personal-data masking and the content check
4. Testing a connection
5. How connections reach a run
6. AI calls of a run and AI governance
7. Prompt Skills
8. Generative AI actions
9. AI agents
10. Web goal agent
11. Knowledge Q&A
12. Document intelligence and confidence
13. The Studio assistant
14. AI assistants over MCP
15. AI agents overview and feedback on answers
16. Retention, permissions and audit

## 1. Model Connections

Model Connections (Manage > Model Connections, `connections.manage`) are named AI model connections that agents
choose by name in the Prompt Skill, AI agent, generative AI, knowledge and web goal agent actions.

| Field | Rule |
| --- | --- |
| Name | Letters, digits, `.`, `_`, `-`, up to 60 |
| Provider | `openai`, `azure_openai`, `anthropic`, `aws_bedrock`, `aws_bedrock_sagemaker` (a model on an Amazon SageMaker endpoint), `google_vertex`, `huggingface`, `openai_compatible` (local or hosted servers with the OpenAI interface) |
| Model, endpoint | The model id and, where needed, the endpoint (empty: the provider's default) |
| Key | A vault reference (`folder/credential/attribute`), never the key itself |
| Type | `standard` or `fine_tuned` |
| Roles that may use it | Empty: every role. Otherwise runs of people with none of these roles do not receive the connection (administrators always do). Every role named must exist. |
| Description | Free text |
| Tokens a month, calls a minute, calls a run | 0 = no limit (section 2) |
| PII analyzer address | Optional Microsoft Presidio analyzer, `https://` (or `http://` on this computer only) |
| Content check | `none` or `moderation` (OpenAI, Azure OpenAI and OpenAI-compatible only) |
| Data region (`data_region`) | Where the provider keeps the data: an open list (the form suggests places and takes any other name, letters of any language, up to 60). Checked against the folder's allowed data regions (section 1.1) |
| Provider region (`region`) | The provider's own name for its region (Amazon connections sign calls with it); separate from the data region |
| Retires on (`retires_on`) | The date the provider stops the model; the list marks it Retiring ahead of the date |
| Fallback connection (`fallback`) | Another connection's name, or empty (section 1.1) |

Provider notes: Amazon Bedrock takes the model or inference profile id, the endpoint
`https://bedrock-runtime.REGION.amazonaws.com` and the key `ACCESS_KEY_ID:SECRET` in one credential. Google Vertex AI
takes the model, the endpoint `https://REGION-aiplatform.googleapis.com/v1/projects/PROJECT/locations/REGION`, and a
service-account JSON key (exchanged for an access token) or an access token.

The list shows each connection's provider, model (with a Fine-tuned tag), roles, endpoint, tokens used this month
against its budget, key reference and last change.

### 1.1 Fallback connection, retirement and data regions (Phase 4.8)

Each connection may name **one fallback**. When a model call through it cannot be completed for a reason worth trying
elsewhere, the call is made again through the fallback, and through the fallback's own fallback, at most three in a row:

| Moves to the fallback | Stays (the error is the step's) |
| --- | --- |
| `AI.TIMEOUT`, `AI.UNREACHABLE`, `AI.SERVER_ERROR` (5xx), `AI.RATE_LIMITED`, `AI.AUTH_FAILED`, `AI.FORBIDDEN`, `AI.NOT_FOUND` (an unknown model), `AI.BUDGET_REACHED`, `AI.CALL_LIMIT`, `AI.NO_KEY`, `VAULT.NOT_FOUND` | Any other: a request the provider refuses (400), a flagged answer, toxic language, prompt injection, a model not allowed |

The AI gateway uses the same list for a model alias's fallbacks. A call also starts on the fallback when the connection
is past its **Retires on** date (from that date on), over its budget, or outside the folder's allowed data regions.
A retired connection with no fallback it may use keeps working (nothing stops on the date by surprise).

A fallback must pass the same checks as the connection, or it is skipped: it must be allowed for the run's roles (a
fallback the run's user may not use is not sent to the run), allowed by the folder's AI guardrails (models allowed and
data regions), and not over its budget. A retired fallback is used only when nothing after it can be. Each move is a
warning line in the run log ("Model connection 'a' failed (AI.TIMEOUT): using its fallback 'b'"), each skipped fallback
too, and the AI call (section 6) names the connection that answered. Within one step, once the fallback has answered it
stays in use: an AI agent step does not go back to the failing connection on its next turn. The chain never goes round
(a connection already tried ends it).

Saving a connection refuses a fallback that is the connection itself, does not exist, would make a loop, would make a
chain of more than three fallbacks, or may not be used by every role that may use the connection (also when the
fallback's own roles are narrowed later). Deleting a connection that others name as their fallback is refused with
their names (`CR.CONFLICT`); the list shows who falls back to whom.

**Data regions.** An AI guardrails policy may list **allowed data regions** (`data_regions`, an open list of names,
compared without regard to case). A call through a connection whose data region is not on the list, or that has no
data region, goes to its fallback in an allowed region; without one the step stops with `AI.REGION_NOT_ALLOWED`, and
nothing is sent. A model typed on the action (no connection) has no data region, so it stops too. With no list every
region is allowed.

Embeddings (knowledge indexes) and direct endpoint calls (Amazon SageMaker endpoint, Hugging Face task) do not move to
another model, which would give other vectors or need another request body: when their connection must move they stop
with the reason (a retired one keeps working). One Chat and the Studio assistant get the fallbacks of their connection
that the person may use, and move the same way.

## 2. Budgets and call limits

| Limit | Range | When reached |
| --- | --- | --- |
| Tokens a month | 0 to 10^12 | Input plus output tokens through the connection since the first day of the month (UTC), from the AI calls runs report. When used up, the connection reaches runs as blocked and every AI step through it fails with `AI.BUDGET_REACHED` until the next month or a higher budget. |
| Calls a minute | 0 to 100,000 | A run that would pass it waits |
| Calls a run | 0 to 1,000,000 | The step that would pass it fails with `AI.CALL_LIMIT` |

## 3. Personal-data masking and the content check

- **Hide personal data** (an option of the AI actions) masks personal data in prompts before they leave the runner and
  puts the values back in the answer. With a Presidio analyzer address on the connection, what Presidio finds (names,
  places, ids, in many languages) is added to the built-in masking. The counts of what was masked appear in the AI calls
  and AI governance.
- **Content check** `moderation` sends each answer to the provider's moderation endpoint; a flagged answer fails the
  step with `AI.CONTENT_FLAGGED`, naming the categories.
- **AI guardrails policies** (Manage > Policies, given to folders) apply to every AI step of the agents in those
  folders when they run: masking always on, the model connections allowed (`AI.MODEL_NOT_ALLOWED` otherwise) and the
  content check (off, log or block). Since 2 Nov 2026 a policy chooses the **personal data to mask**: names and places
  (with a Presidio analyzer), e-mail addresses and phone numbers, card numbers and IBANs, government ids, IP addresses
  (`mask_kinds`; all by default). Each AI guardrails policy has **What it stopped**: over 7 days to a year, the steps it
  stopped (a model not allowed, an answer flagged; with links to the runs) and the personal data masked by kind
  (`GET /api/policies/{id}/stopped?days=`). Since Phase 4.7 it also counts steps stopped for toxic language
  (`AI.TOXIC_PROMPT`, `AI.TOXIC_ANSWER`), prompt injection (`AI.PROMPT_INJECTION`) and tool rules (`AI.TOOL_BLOCKED`),
  and since Phase 4.8 steps stopped for a data region not allowed (`AI.REGION_NOT_ALLOWED`, section 1.1).

### 3.1 Prompt injection, tool rules and approvers (Phase 4.7)

An AI guardrails policy has three more settings for AI agent steps (section 9):

| Setting | Values | What it does |
| --- | --- | --- |
| Prompt injection (`injection`) | off (default), log, block | Checks the goal and the instructions (with the role and the action plan) once when the step starts, the descriptions of outside MCP tools when the tool list is built, and every tool result (agents, MCP tools, knowledge passages, forms) before it goes back to the model. Log writes a warning line and a guardrail event and carries on; Block also stops the step with `AI.PROMPT_INJECTION`. |
| Tool rules (`tool_rules`) | an ordered list of {tool, action}, at most 200 | Checked before every tool call. The first rule that matches the tool decides; a tool no rule matches is allowed. Actions: allow, log (allowed, with a guardrail event), ask (a person approves first), block (the step stops with `AI.TOOL_BLOCKED`). |
| Approvers (`approvers`) | `user:NAME`, `role:NAME`, separated by commas | Asked in their Task inbox when a rule says ask, or a tool needs approval, and the step names no approvers of its own. |

A rule's **tool** is one of: an agent id; an agent path or a folder (end a folder with `/`; One CommandCenter sends the
run the ids of the agents it covers, looked up when the run starts); `mcp:NAME` (an MCP tool by its name, or every tool
of the outside MCP server NAME); `mcp:*`; `a2a:NAME` (an outside A2A agent); `a2a:*`; `knowledge` (knowledge searches);
`form` (forms shown to a person); `*` (every tool). "Ask" uses the step's approvers, else the policy's; with nobody at
the runner and no approvers, or no answer in time, the answer is no and the model is told so. When the step also marks
the tool sensitive, the person is asked once.

The **prompt-injection check** runs on the runner, without any outside service or model. It finds instruction
overrides ("ignore the previous instructions", notes addressed to the AI; in English and some other languages),
requests to reveal the system prompt or hidden instructions, role switches ("you are now an unrestricted AI", developer
mode, chat-template role markers), hidden instructions (Unicode tag characters, words broken up by invisible
characters, HTML comments and hidden elements) and instructions to send the conversation, the instructions or secrets
to an address (including markdown images whose address carries a placeholder for data). Accents, full-width letters
and look-alike letters are undone first. It is a pattern check: it lowers the risk and does not remove it, so keep
sensitive tools behind approvals.

What happened is recorded in the run as a **guardrail event**, shown as a line in the run's log: for prompt injection
`{kind: "prompt_injection", action, where (goal, instructions, tool_description, tool_result), tool, found (the
categories), policy}`, for a tool rule `{kind: "tool_rule", action, tool, rule ("number: tool"), policy}`. Events never
hold text from the content. The AI agent's trace gets a matching guardrail entry.

When the policy masks personal data, the approval tasks an AI agent creates (description and data) and the approval
dialog at the runner show the tool's inputs masked, the kinds the policy masks.

## 4. Testing a connection

**Test connection** sends one very small request ("Answer with OK") with the key read from the vault, for that request
only, and shows the answer and the time. The tester must be a consumer of the key's vault folder. The test is audited
(`connection.test`), as are saves and deletes.

## 5. How connections reach a run

When a runner claims a run, it receives the connections the run's user may use (by role), with keys as vault references
only, plus their limits, analyzer address, content check, fallback, data region and retirement date. The first allowed connection is the default. Keys are
fetched just in time as the run's user. Studio test runs use Studio's own Model Connections (Studio top bar).

## 6. AI calls of a run and AI governance

Every model call made by a run is reported with the run's result and kept:

| Recorded | Not recorded |
| --- | --- |
| Time, agent, person, purpose, provider, model, connection, input and output tokens, answer time, what was masked, the tools the AI asked for, a SHA-256 fingerprint of the prompt, the step and the sub-run (child agent or AI agent tool run) it came from, and its cost | The prompt and the answer |

- **Cost.** One CommandCenter works out each call's cost when it stores the run's calls, from the connection's prices
  per 1,000 input and output tokens, in the connection's currency. Runners never get the prices, and a figure a runner
  sends is not taken. A connection without prices gives no cost. Amounts in different currencies are shown side by
  side, never added together.
- A run's details have an **AI calls** tab listing its calls in order, with their cost, and a **Trace** tab placing each
  call under its step ([document 11](11-operations-audit-and-dashboards.md)). A run reports at most 500 calls.
- **AI governance** (Monitor > AI governance, `audit.view`) lists every AI call over a chosen period, with totals by model,
  agent and person, cost per currency (in the figures, per agent, per model and on each call), masking and tool use,
  and the latest calls with their fingerprints.

## 7. Prompt Skills

Prompt Skills (Build > Prompt Skills) are reviewed prompt templates that agents run with the Prompt Skills toolkit
(`ooa.ai_skills/run`).

| Property | Rule |
| --- | --- |
| Name | Letters, digits, `-`, `_`, up to 80 |
| Content | Instructions for the model, a prompt with `${name}` inputs (required), the inputs (name, description, default), the answer type `text` or `json`, a temperature, and optionally a connection |
| Size | At most 100,000 characters |
| Sharing | A new skill is private to its owner until **Shared** |
| Versions | Every save is a new version with a comment; earlier versions stay readable |
| Changes | Only the owner, or someone with `skills.all` |
| From a template | Starts a private skill from a built-in template (summary, request routing, invoice fields) or a template an administrator published |

Runs receive the skills their agents name (shared skills, and the run's person's own private ones). When a step names
the skill through a variable, every skill the person may use is sent. A skill in One CommandCenter wins over a skill
file of the same name in the runner's workspace. A missing skill fails the run before it starts.

Permissions: `skills.view` to see and use, `skills.manage` to create and change, `skills.all` to change anyone's.

## 8. Generative AI actions

The generative AI toolkit (`ooa.genai`) sends prompts to a connection for tasks such as summarising, classifying,
extracting, translating and analysing sentiment, entities and language. Every call goes through Model Connections,
so roles, budgets, limits, masking, content checks and the AI calls record apply.

## 9. AI agents

**Run AI agent** (`ooa.ai_agent/run`) lets a model reach a goal by calling agents as tools.

| Input | Default | Meaning |
| --- | --- | --- |
| goal | required | What to achieve |
| instructions | "You are a careful business assistant …" | Role, policy and rules |
| role, action_plan | none | Who the agent acts as; the order in which to use the tools and when to stop or ask |
| tools | required | Ids of the agents it may call (their descriptions and inputs tell the model what they do) |
| sensitive_tools | none | Agent ids (and `mcp:NAME`, `mcp:*`, `a2a:NAME`, `a2a:*`) that need a person's approval before each call: the person at the runner, or with nobody there the approvers in their Task inbox |
| outside_tools | none | Names of MCP servers and A2A agents from Manage > Outside tools (section 9.1) |
| approvers, approval_timeout_seconds | none, 600 | Who is asked when nobody is at the runner (`user:NAME`, `role:NAME`); empty: the AI guardrails policy's approvers, else the call is refused at once. No answer in time is no. |
| max_steps | 8 | Maximum model turns |
| max_tokens_total | 60,000 | Stop when this many tokens have been used |
| max_duration_seconds | 0 (none) | Stop with `limit_reached` after this time |
| allow_cancel | false | Let the agent end with `cancelled` when the goal should not be pursued (with output fields only) |
| temperature | 0 | 0 = consistent |

Outputs: `answer`, `status` (`completed`, `limit_reached`, `stopped`, `blocked` by the step's toxicity guardrail; with
output fields also `failed` or `cancelled`),
`outputs` (requested output fields), `trace` (each model turn and tool call) and `tokens`. The action's time limit is
30 minutes. Tool agents travel with the run like child agents, but only from folders the run's user may run: a tool
agent in any other folder fails the run when a runner claims it (`CR.FORBIDDEN`, naming the agent and the folder;
Phase 4.9f).

Code analysis checks AI agent steps with three rules (Phase 4.6, [document 08](08-repository-versions-and-templates.md),
section 11):

| Rule | Severity | Finds |
| --- | --- | --- |
| `ai_agent_limits` | warning | `max_duration_seconds` 0 or missing; `max_steps` above the threshold (25); `max_tokens_total` above the threshold (200,000); any of the three given as a variable or expression. Missing turns and tokens count as the step's defaults (8 and 60,000). |
| `ai_agent_sensitive_tools` | warning | A tool on the rule's `tools` list (agent id, path or folder; `mcp:NAME`, `mcp:*`, `a2a:NAME`, `a2a:*`) that the step does not name in `sensitive_tools`; with `open_mcp_servers`, an `mcp_server_url` with no `mcp_tools`; with `need_approvers`, `sensitive_tools` with no `approvers` |
| `ai_agent_tool_description` | error | A tool agent (`tools`) whose latest version has no description, which fails at run time with `AGENT.TOOL_UNDOCUMENTED`. Analysis without the repository (Studio not signed in) adds one `info` note instead; notes are not counted as warnings. |

`sensitive_tools` accepts `mcp:*` for every tool of the step's own MCP server.

Under a folder's AI guardrails policy the step also runs the prompt-injection check and the tool rules (section 3.1);
they stop the step with `AI.PROMPT_INJECTION` or `AI.TOOL_BLOCKED`, which the run shows as failed.

### 9.1 Outside tools: MCP servers and A2A agents per folder (Phase 4.9)

Administrators keep a list of systems outside OOA that AI agents may use, on **Manage > Connections > Outside tools**.
Each entry is an MCP server (Model Context Protocol over HTTP) or an A2A agent (the Agent2Agent protocol, version 1.0,
JSON-RPC binding).

| Field | Rule |
| --- | --- |
| Name | Letters, digits, `.`, `_`, `-`, up to 60, unique without regard to case. Steps, rules and approvals name it `mcp:NAME` or `a2a:NAME`. |
| Kind | `mcp` or `a2a` |
| Address | `https://` anywhere; `http://` only when every address of the host is on this computer or a private network (loopback, 10/8, 172.16/12, 192.168/16, link-local, IPv6 unique-local). No user name or password in the address (`OUTSIDE.BAD_ADDRESS`, `OUTSIDE.NOT_HTTPS`). The same rule applies to the MCP toolkit and the AI agent step's own `mcp_server_url`, and to the A2A toolkit. The host must also pass the outbound host rules of Settings. |
| Folder | The folder whose agents may use it, with its subfolders; empty means every folder |
| Token | A vault reference (vault folder/credential/attribute), never the token itself. A run reads it through the run's vault, so the run's user must use that vault folder. |
| Tools offered | MCP only: the tools agents may use; empty offers every tool (the page marks such entries) |
| Tools that need approval | MCP: tool names, or `*`; A2A: any entry means each message needs approval |
| Switched on | Off: steps that name it stop with `OUTSIDE.SWITCHED_OFF` |

Seeing an entry needs View on its folder. Adding, changing, switching off, deleting and testing need the permission
`outside_tools.manage` (administrators at first) and Manage on the entry's folder (on the old and the new folder when
it moves). **Test connection** reads the token for that test only (the tester must use its vault folder) and shows the
MCP server's name and tools, or the A2A agent's card (name, version, description, skills). Every change and test is in
the Audit Trail (`outside_tool.create`, `update`, `enable`, `disable`, `delete`, `test`).

**In an AI agent step** (`outside_tools`), the runner asks One CommandCenter for each entry by name while the step runs.
One CommandCenter answers only when the agent's folder is the entry's folder or below it and the entry is switched on
(`OUTSIDE.NOT_FOUND`, `OUTSIDE.NOT_FOR_FOLDER`, `OUTSIDE.SWITCHED_OFF`); outside One CommandCenter there is no registry
(`OUTSIDE.NOT_AVAILABLE`). An MCP server's tools become tools of the agent (only those the entry offers); an A2A agent
becomes one tool that sends it a message (with an optional conversation and task id) and waits up to 300 seconds, or
the step's remaining time, for the task to end or to need more input. Approval is needed when the entry says so or when
`sensitive_tools` names `mcp:TOOL`, `mcp:NAME`, `mcp:*`, `a2a:NAME` or `a2a:*`. Tool rules of the AI guardrails policy
name them the same way (`mcp:NAME` covers a tool of that name or every tool of the server NAME). Descriptions, agent
cards and results go through the prompt-injection check like every outside text. The trace shows each call with its
`outside_tool`.

**A2A agents toolkit** (`ooa.a2a`, Phase 4.9e): **Get agent card**, **Send message to agent** (waits up to
`wait_seconds`, default 120, for the task; returns `status`, `text`, `task_id`, `context_id`, `data` and `result`) and
**Get agent task**. Each names an A2A agent from the registry (`outside_tool`) or takes an address and token. Agents
answering in the earlier 0.3 form (method names `message/send` and `tasks/get`, lower-case states) are understood too.
Status values are the A2A task states in lower case without their prefix: `submitted`, `working`, `input_required`,
`auth_required`, `completed`, `failed`, `canceled`, `rejected`; `answered` when the agent answered with a message and
started no task.

## 10. Web goal agent

The web goal agent (`ooa.web_agent`) works a web page from a plain-language goal: **Start web agent session** opens a
browser (start page, browser, headless, proxy with a vault password, another browser program), **Reach a goal** lets
the model work the page until the goal is reached, cannot be reached, or the step limit, and **End web agent session**
closes the browser. The session can be used by ordinary Browser actions too. Vault values marked Password fields only
are typed into password fields only.

## 11. Knowledge Q&A

The Knowledge Q&A toolkit (`ooa.knowledge`) answers questions from a company's own documents.

| Action | Behaviour |
| --- | --- |
| Build index | Reads files and folders (text, Markdown, HTML, CSV, JSON, XML, Word `.docx`, and PDF on runners with the PDF toolkit) and texts an agent already has; splits them into passages (1,000 characters by default, overlapping by 150); with an embeddings connection (OpenAI, Azure OpenAI, OpenAI-compatible, Vertex AI, Bedrock Titan and Cohere) adds a vector per passage; writes one index file (`.json` or `.json.gz`) |
| Search | Returns the best passages for a question: always by words (BM25), and by meaning when the index has vectors |
| Ask | Gives the best passages to a chat model, which answers from them only, cites them like `[1]`, and says when the documents do not say; when no passage matches, the model is not called |

Keep the index as a repository file so runs that need it receive it; rebuild it when documents change.

Embedding and answer calls go through Model Connections, so their budgets, masking and the run's AI calls apply.
Build the index with a saved connection for the embeddings: the index remembers its name, so Search and Ask reach the
same embedding model by themselves. An index built with a model set up on the step needs its key given again on
Search and Ask (**API key**, or an **Embedding connection**); without it they warn and search by words only.

## 12. Document intelligence and confidence

Document intelligence items (Studio) define the fields to extract from documents with AI. Extract fields with a
*Min confidence* (for example 0.8) returns `needs_review` and `validation` with each field's confidence; returned as an
output named `validation` from a work queue agent, it sends the item to **To validate** ([document 05](05-work-queues.md)).

## 13. The Studio assistant

The **Assistant** in Studio (needs a model connection in Studio) has two tabs: **Build from a description**, which
proposes steps and variables for a description and inserts them at the insertion point when accepted (new variables
only when the name is free; inserted steps get fresh ids and stay selected for review), and **Explain this agent**.

## 14. AI assistants over MCP

| Rule | Detail |
| --- | --- |
| Address | `https://<address>/api/mcp` |
| Sign-in | A user's API key, or an OAuth access token from the company's identity provider (the single sign-on issuer) |
| OAuth checks | Signature, issuer, audience (`mcp_oauth_audience`), expiry and, when set, scope (`mcp_oauth_scope`); the token must belong to an existing, enabled account; it works for MCP only, never as a console session. Assistants find the issuer at `/.well-known/oauth-protected-resource`, and a 401 points them there. |
| What is offered | The agents an administrator lists (Settings > AI assistants, `mcp_agents`) that the user may run (Run access on the agent's folder, checked for both listing and calling since Phase 4.9f), with their inputs as the tool's input schema; Credential inputs are never offered |
| Runner, wait | The runner given in `mcp_runner`; each call waits up to `mcp_timeout_seconds` (10-3600, default 120) |
| Runs | Normal runs with source `mcp` at priority 5, as that user and with their permissions, in Agent Activity and the audit trail |

## 15. AI agents overview and feedback on answers

**Monitor > AI agents** (in the AI governance group, `audit.view`) lists each agent whose live production version has
at least one enabled **Run AI agent** step, among the agents the person may see. The figures cover 7, 30 (the default),
90 days or a year:

| Column | Meaning |
| --- | --- |
| Agent, folder, version | The live production version |
| AI steps, connections | Its AI agent steps and the model connections they use |
| Runs, success rate | Runs of the agent started in the period; the success rate counts runs that ended (succeeded out of succeeded and failed) |
| AI calls, tokens, cost | From the AI call records of those runs (section 6); cost per currency, never added across currencies |
| Feedback | Thumbs up and down given on the agent's runs (AI agent steps and "Why did this fail?" answers) |
| Last run, findings | The latest run, and the code analysis errors and warnings of the live version |

Clicking an agent opens a panel with the same figures for each AI agent step (its connection, model, number of tools with its outside tools
and limits; the runs with AI calls from that step; failed runs that stopped at that step; tokens, cost and feedback)
and the latest 20 feedback comments. The page never opens agent files: the AI agent steps of each version are indexed
at check-in, and versions made live without one are indexed once at start and then every hour by the leading node.
No evaluation scores are worked out.

**Feedback on AI answers.** People can say whether an AI answer helped with **Helpful** or **Not helpful** (thumbs up
or down) and an optional comment of up to 1,000 characters:

| Where | What it is about |
| --- | --- |
| One Chat | Each answer of the assistant, and a "Why did this fail?" answer |
| A run's details | The AI-written part of "Why did this fail?", and each finished AI agent step (Steps tab; the values the step set are kept as the answer) |
| Studio assistant | A suggestion from **Build from a description**, when Studio is signed in to One CommandCenter |

The thumbs is kept at once and a comment is added to it; giving another thumbs for the same answer changes the first
one. Beside it, One CommandCenter keeps a snapshot of the question and the answer (each cut at 2,000 characters) with
personal data masked by the same patterns as model calls. For an answer about a run, the person must be allowed to see
the run, and the agent is taken from the run. Feedback is audited as `ai.feedback` without the texts. API:
`POST /api/ai/feedback` with `kind` (`chat`, `run_explain`, `studio_assistant`, `agent_step`), `rating` (1 or -1, or
`up` / `down`), `ref`, and as needed `run_id`, `step_id`, `connection`, `question`, `answer` and `comment`.

## 16. Retention, permissions and audit

- `ai_call_retention_days` (Settings, 0 keeps them) removes older AI call records once an hour (`ai.calls_purged`).
- `ai_feedback_retention_days` (Settings, 365 at first, 0 keeps it) removes older feedback on AI answers with its
  snapshots once an hour (`ai.feedback_purged`). Feedback moves with the run history when a tenant is moved.

| Action | Permission |
| --- | --- |
| Manage and test model connections | `connections.manage` |
| See outside tools | View on the entry's folder |
| Add, change, test and delete outside tools | `outside_tools.manage` and Manage on the entry's folder |
| See AI governance and Monitor > AI agents | `audit.view` |
| Give feedback on an AI answer | Any signed-in person; for an answer about a run, `runs.view` and access to the run's folder |
| See and run Prompt Skills | `skills.view` |
| Create and change own Prompt Skills | `skills.manage` |
| Change anyone's Prompt Skills | `skills.all` |

## Related documents

- [02 Toolkits and actions](02-toolkits-and-actions.md)
- [05 Work queues](05-work-queues.md)
- [07 Vault, credentials and connections](07-vault-credentials-and-connections.md)
- [One CommandCenter and runner, section 9](../user-guide/00-README.md)
