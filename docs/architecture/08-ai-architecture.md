# 08 AI architecture

## What this covers / who it is for

This document describes how ONEOFFICEAUTOMATION uses language models: the provider-neutral model client, model
connections and where they come from, governance (allowed roles, budgets and limits, masking of personal data, content
checks, records of every call), the AI toolkits (Generative AI, Prompt skills, AI agents, the web goal agent, Knowledge
Q&A), Studio's AI assistant, and the MCP server through which outside AI assistants run agents. It is for architects,
risk and compliance reviewers, and developers adding providers or AI features.

## Contents

1. [Overview](#1-overview)
2. [The model client](#2-the-model-client)
3. [Model connections](#3-model-connections)
4. [Governance](#4-governance)
5. [Generative AI actions](#5-generative-ai-actions)
6. [Prompt skills](#6-prompt-skills)
7. [AI agents](#7-ai-agents)
8. [Web goal agent](#8-web-goal-agent)
9. [Knowledge Q&A](#9-knowledge-qa)
10. [Studio AI assistant](#10-studio-ai-assistant)
11. [MCP server](#11-mcp-server)
12. [Human review of AI output](#12-human-review-of-ai-output)
13. [Adding a provider](#13-adding-a-provider)
14. [The AI gateway for other services](#14-the-ai-gateway-for-other-services)
15. [Related documents](#related-documents)

---

## 1. Overview

```mermaid
flowchart LR
    subgraph runner["Runner (RunWorker)"]
      A[AI actions: ooa.genai, ooa.ai_skills, ooa.ai_agent, ooa.knowledge, ooa.web_agent] --> MC[ModelConnections]
      MC --> L[LlmClient: mask, call, unmask, record]
    end
    CC[(One CommandCenter)] -- job: model_connections allowed for the run's role --> MC
    L -- HTTPS --> P[Providers]
    L -- optional --> PA[Presidio analyzer inside the company]
    L -- ai_calls with the run result --> CC
    MCPC[Outside AI assistant] -- JSON-RPC /api/mcp --> CC
```

Model calls happen **on the runner** (or in Studio, or in a serverless run), not in One CommandCenter. The Command
Center decides which connections a run may use, sends their settings with the job, and stores the governance records
the run sends back.

## 2. The model client

`LlmClient` (module `packages`) speaks one neutral message format and translates it per provider:

| Provider value | Service |
| --- | --- |
| `openai` | OpenAI |
| `azure_openai` | Azure OpenAI |
| `anthropic` | Anthropic |
| `openai_compatible` | Any OpenAI-compatible endpoint (LiteLLM, vLLM, Ollama and others) |
| `huggingface` | Hugging Face Inference Providers router (`https://router.huggingface.co/v1`) or a self-hosted TGI server |
| `aws_bedrock_sagemaker` | A model on an Amazon SageMaker real-time endpoint, signed with AWS Signature V4 |
| `aws_bedrock` | Amazon Bedrock Converse API, signed with AWS Signature V4 |
| `google_vertex` | Google Vertex AI (Gemini), with a service-account key or an access token |

- Messages: `[{role: system|user|assistant|tool, content, tool_calls?, tool_call_id?, name?}]`; content is text or
  parts (`{"type": "text"}`, `{"type": "image", "media_type", "data"}`).
- Tools: `[{name, description, input_schema}]`.
- Options (temperature, top-p, top-k for Anthropic, penalties, seed and others) are sent only when set, so each provider
  keeps its defaults.
- JSON answers are parsed tolerantly (code fences allowed).
- `AiBridge` gives toolkits in other modules (the web goal agent) the same client, masking and records.
- `ModelProbe` tests a connection with one tiny request ("Answer with OK"); the key is used for that request only.

## 3. Model connections

A **model connection** is a named set of provider, model, endpoint and key reference that AI actions, Prompt skills
and AI agents use by name (`ModelConnections`).

| Source | Where | Notes |
| --- | --- | --- |
| One CommandCenter | `model_connections` table; Manage > Model connections; `GET/PUT/DELETE /api/connections`, `POST /api/connections/test` | Key as a vault reference (`key_ref`); `allowed_roles`; `model_type`; budgets and limits; PII analyzer; content check |
| Workspace (Studio, local runs) | `model-connections.json` | `{"default": "gpt", "connections": [{name, provider, model, api_key_env}]}` or `api_key: {"$credential": ...}`; keys are never stored in the file |

When a run is claimed, One CommandCenter sends only the connections that the run user's roles may use
(`platform.connectionsForJob`). A connection whose monthly token budget is used up is sent as **blocked**, so calls
through it fail with the reason. Values set directly on an action win over the named connection.

## 4. Governance

| Control | Where enforced | Detail |
| --- | --- | --- |
| Who may use a connection | One CommandCenter, at job time | `allowed_roles` per connection |
| Monthly token budget | One CommandCenter | `monthly_tokens`; counted from `ai_calls`; an exhausted connection goes to the runner as blocked |
| Calls per run | Runner (`ModelConnections.beforeCall`) | `calls_per_run`; beyond it `AI.CALL_LIMIT` |
| Calls per minute | Runner | `calls_per_minute`, counted per run and connection; the call waits (up to a minute) instead of failing |
| Personal data masking | Runner (`LlmClient`) | Before every call (unless switched off on the action): built-in patterns for e-mail addresses, IBANs, credit card numbers, US social security numbers, IP addresses and phone numbers are replaced by typed tokens and restored in the answer. With `pii_analyzer_url` set, a Microsoft Presidio analyzer inside the company also finds names, places and IDs in many languages |
| Content check | Runner | `content_check: moderation` runs the provider's moderation check on answers (OpenAI and OpenAI-compatible endpoints); a flagged answer fails the step |
| Records of every call | Runner → One CommandCenter | Who, which run and agent, purpose, provider, model, connection, input and output tokens, latency, what was masked, which tools were called, and a SHA-256 fingerprint of the prompt. **Never the prompt or answer text.** Studio writes the same records to `ai-governance.jsonl` in the workspace; runners send them with the run result and One CommandCenter stores them in `ai_calls` before marking the run finished |
| Review | One CommandCenter | AI governance page (`GET /api/governance?days=30`: figures, outcomes, guardrails, budget in UTC months, logging state; `GET /api/governance/calls` paged with filters and sort; `GET /api/governance/export` CSV with `audit.export`; `GET /api/governance/calls/{id}/content` with `ai_prompts.view`), all limited to the person's folders (calls outside runs only for all-folder viewers), and per-run AI calls (`GET /api/runs/{id}/ai-calls`); each call keeps its cost currency, outcome, error code and attempt; retention `ai_call_retention_days`, logged prompts `ai_content_retention_days` (30) and with their run |
| AI agents overview | One CommandCenter (governance module) | Monitor > AI agents (`GET /api/ai-agents?days=30` with `q`, `sort`, `limit`, `offset`; CSV at `/api/ai-agents/export`; one agent with `&path=`, step figures for the live version's ended runs): figures per live agent and per AI agent step, from the module's `ai_agent_steps` index (written at check-in; live versions without one are filled at start and hourly on the leader), `runs`, `ai_calls`, `ai_feedback` and `code_analysis`; agent files are never read |
| Feedback on answers | One CommandCenter | `POST /api/ai/feedback` (Studio through its own `ai/feedback`): thumbs and comment in `ai_feedback` with a masked snapshot of the question and answer, one per person and answer; retention `ai_feedback_retention_days` (365 days) |
| Approval of sensitive tools | Runner | See AI agents |

## 5. Generative AI actions

`ooa.genai` (version 1.1.0) offers single-purpose actions, all with `capabilities` network and ai:

`prompt`, `chat` and `end_chat` (multi-turn sessions), `prompt_with_images`, `generate_image`, `summarize`, `classify`,
`extract` (fields to JSON), `translate`, `sentiment`, `detect_language`, `key_phrases`, `entities`.

Each takes a connection name (or provider settings), optional sampling options and a masking switch, and returns text
or structured values plus token counts.

## 6. Prompt skills

A Prompt Skill is a reviewed, reusable prompt template: `{system, prompt, connection, output, temperature, inputs}`.

- In One CommandCenter (`PromptSkills`, tables `prompt_skills` and `prompt_skill_versions`): every save is a new
  version; a skill is private to its owner until shared; templates are starting points people copy
  (`skills/templates`, `skills/from-template`).
- In a workspace: `ai-skills/*.json`.
- `ooa.ai_skills/run` runs a skill by name with inputs; `ooa.ai_skills/list` lists them.
- A job carries the skills its agents name (shared ones and the owner's private ones); these win over a workspace file
  of the same name.

## 7. AI agents

`ooa.ai_agent/run` (timeout 1,800 s) lets a model reason toward a goal and call **published agents as tools**:

| Input | Meaning |
| --- | --- |
| `goal`, `instructions` | What to achieve and how to behave |
| `tools` | The agents the model may call (only these) |
| `sensitive_tools` | Agents that need a person's approval before each call |
| `provider` / `connection` | The model to use |

Outputs: `answer`, `status`, `outputs`, `trace` (the steps taken) and `tokens`.

Guardrails in `AiAgentPackage`:

- Tool arguments are checked against each agent's declared input variables; unknown or missing arguments are returned
  to the model as an error to correct.
- Credential inputs are never exposed to the model.
- Step and token limits stop runaway loops: `max_steps` (default 8 model turns), `max_tokens_total` (default 60,000)
  and `max_duration_seconds`; reaching a limit returns status `limit_reached`.
- A sensitive tool asks the person at the desktop; no answer within `ooa.approval.timeoutSeconds` (default 300) counts
  as no, and headless or unattended runs are denied at once.
- Tool calls run as child agents through the `bot_invoker` service, so they appear in the run's events and every model
  call is in the governance records.

The Python reference also has an `Agent` flow kind with its own runtime, approvals and MCP server
(`reference/ooa/agents`); in the Java platform AI agents are expressed with this action.

## 8. Web goal agent

`ooa.web_agent` (module `packages-browser`) works a web page toward a goal given in plain words:

- `start_session` / `end_session` open and close the browser session; `run` ("Reach a goal") works for up to 1,800 s.
- Each turn the model sees the page's address, title, visible text and numbered controls, never password values or
  vault secrets, and answers with one tool: click, type, select, scroll, go to an address, go back, wait or finish.
- Secrets are typed through `{{secret:name}}` placeholders; the model never sees their values.
- An allow list of sites keeps the agent on the sites named.
- Model access goes through `AiBridge`, so masking and governance records apply.

## 9. Knowledge Q&A

`ooa.knowledge` answers questions from a company's own documents:

| Action | Behaviour |
| --- | --- |
| `build_index` | Splits text, Markdown, HTML, CSV, JSON, XML, Word (.docx, .doc, .rtf), PowerPoint and PDF files into passages and writes one index file, with embeddings when a model is given. Old Office formats and PDF use the Office and PDF toolkits when the runner has them |
| `search` | Finds the best passages: by words (BM25) always, and by meaning too when the index has embeddings |
| `ask` | Answers from those passages only, citing them, and says so when they do not hold the answer |

The index is a plain file, so it can be stored as a repository file and sent with the runs that need it
(`requires.files`).

## 10. Studio AI assistant

`POST /studio/api/assistant/build` drafts or extends an agent from a description. Studio builds a compact catalogue of
every action from the manifests (`toolkit/action | name | inputs (required marked) | outputs`), adds the current agent,
and asks the chosen model connection for one JSON object `{variables, steps, notes}` in the Flow format. The result is
validated like any agent before it is shown, and the person decides what to keep. Because the catalogue comes from the
manifests, new toolkits are known to the assistant without code changes.

## 11. MCP server

`McpServer` implements the Model Context Protocol (protocol version `2025-06-18`) over HTTP: JSON-RPC 2.0 on
`POST /api/mcp`.

| Method | Behaviour |
| --- | --- |
| `initialize` | Server info "ONEOFFICEAUTOMATION One CommandCenter" |
| `ping` | Empty result |
| `tools/list` | The agents an administrator exposed (setting `mcp_agents`) that the caller may run; tool names from paths (`Finance/Invoice worker.flow.json` → `Finance_Invoice_worker`); input schemas from the agents' input variables (Number → number, Boolean → boolean, List/Table → array, Dictionary/Record → object, others → string) |
| `tools/call` | Starts a normal run (source `mcp`) as the calling user on the runner or pool in `mcp_runner` (or any online runner), waits up to `mcp_timeout_seconds` (default 120) and returns the outputs |

- Authentication: an API key (`ooak_`), a session token, or an **OAuth access token** (JWT) from the configured
  identity provider. For OAuth One CommandCenter publishes `/.well-known/oauth-protected-resource` (RFC 9728) with
  `mcp_oauth_audience` and `mcp_oauth_scope`, and a 401 on `/api/mcp` carries a `WWW-Authenticate` header pointing
  there.
- Every call uses the user's role, folder permissions and vault access, appears in Agent activity and is audited.
- MCP calls share the "calls" rate-limit group (1,200 per minute per address).

## 12. Human review of AI output

- **Document automations** (`*.doc.json` in Studio) describe the fields to extract and generate an AI extraction agent.
- When an agent run from a work queue returns `validation.fields`, the item waits in status `review`; a person checks
  and corrects the fields (`validateItem`), and the item returns to the queue with the validated values.

## 13. Adding a provider

1. Add a branch in `LlmClient` for the request format and response parsing (and signing, if needed).
2. Add the provider value to the enumerations of the AI toolkits (`GenAiPackage`, `AiAgentPackage`, `AiSkillsPackage`),
   to `Platform.PROVIDERS`, to Studio's provider list (`StudioServer` and `AI_PROVIDERS` in `studio.js`).
3. Make sure masking, content checks and governance records work through the shared path.
4. Test against a local fake server.

## 14. The AI gateway for other services

Since 4.0 (1 Dec 2026, ADR-002 in `docs/integration/document-intelligence/`), other services call language models
through One CommandCenter instead of keeping their own keys and vendor code. The first caller is DocFlow's AI engine
"AI through One CommandCenter" (`ooa-ai`); One Chat, Studio and runners can move to it later.

| Route | Who | What |
| --- | --- | --- |
| `POST /api/ai/v1/chat` | a registered service, with its token (`Authorization: Bearer`) and tenant (`X-OOA-Tenant`) | `{alias or connection, purpose, messages (text and base64 image parts), json, temperature, maxTokens, timeoutSeconds, providerOptions, documentId, processId, pages}` → `{text, alias, connection, provider, model, input_tokens, output_tokens, masked, latency_ms, fallbackFrom}` |
| `GET /api/ai/v1/health` | the same | whether AI is on, every alias with its connection, model, whether it is local and whether its model retires soon, and the default connection |
| `GET /api/ai/v1/aliases`, `PUT` and `DELETE /api/ai/v1/aliases/{alias}` | signed-in people (`connections.manage` to change) | aliases: `{connection, fallbacks (up to 5), description}`; the list adds each alias's use this month (`thisMonth`: calls, tokens, cost per currency, calls per connection, the services that asked) and the default connection |
| `GET` and `PUT /api/ai/v1/default` | signed-in people (`connections.manage` to change) | the default connection: `{chosen, defaultConnection}`; `{connection: ""}` goes back to the first by name |

- **Callers.** A feature module registers its service with `ModuleContext.aiCaller(name, purpose, recordedAs,
  token)`; the kernel (`AiGateway`) never names the module. Document Automation registers DocFlow (purpose
  `document`, recorded as "Document Automation", DocFlow's service token, read at most once a minute). Refusals
  (no or unknown token, another tenant) are audited as `ai.gateway.refused`.
- **Aliases.** Callers ask for a name (`document-extract`, `document-classify`, `vision-read`...); table
  `ai_model_aliases` maps it to a connection and fallbacks. An alias not set uses the default connection: the one
  chosen on Model names (setting `ai_default_connection`) while it exists, else the first by name. Changing a
  process's model is then a setting, not a code change. Each call records the alias asked for (`ai_calls.alias`,
  schema 55).
- **On every call** (`AiGateway.chat`, on `AiBridge.chat`, so `LlmClient` does the provider work): AI switched off is
  refused (`AI.DISABLED`); a request over `ai_gateway_max_mb` is refused (`AI.TOO_LARGE`); the organisation's
  guardrail prompt (`ai_guardrail_prompt`) is added as the first system message (AGT-5); personal data is masked
  (`ai_gateway_mask_pii`) and the answer unmasked; a connection's calls a run become calls a document; a connection
  over its monthly budget, or failing (time-out, unreachable, refused key, busy, server error), gives way to the next
  in the alias; the call is recorded in `ai_calls` with `caller`, `document_id`, `process_id`, `pages` and `cost`.
- **Model catalogue (RTE-3).** A model connection also holds its `region`, `price_in_per_1k`, `price_out_per_1k`,
  `currency` and the provider's `retires_on` date; costs come from the prices, and a model retiring within
  `ai_model_retire_warn_days` (60) is flagged in the connection and alias lists. A connection is "local" when it is
  OpenAI-compatible at an address on this server or a private network.
- **Errors** map to HTTP: 401 and 403 (caller refused, AI off), 413 (too large), 429 (budget, call limit, provider
  busy), 502 (the provider failing).
- **Console** (1 Dec 2026, boards "DDI · Model connections A" and "Model names A"): Manage > Connections >
  Model connections shows Runs (Local or Cloud, with the region), prices per million tokens (stored per 1,000), the
  retirement date and a strip naming the models retiring soon and the model names that use them; Roles, Key and Last
  modified are under Columns; the form has a section "Where it runs and what it costs". Manage > Connections >
  Model names (`#/aliases`, `connections.manage`) lists each name with its first choice and fallbacks, where they
  run, the services that asked and this month's calls; a name opens beside the list to change its chain (up to 5
  fallbacks, in order) and see its use; the default connection is chosen there.
- Not yet: streaming, pass-through requests for provider-only features (PDF reading with citations, batch prices,
  prompt caching), and moving One Chat, Studio and runners.

## Related documents

- [README.md](README.md)
- [01-system-overview.md](01-system-overview.md)
- [02-components-and-modules.md](02-components-and-modules.md)
- [03-agent-model-and-runner.md](03-agent-model-and-runner.md)
- [04-command-center-internals.md](04-command-center-internals.md)
- [05-data-model.md](05-data-model.md) – `model_connections`, `ai_calls`, `prompt_skills`
- [06-security-architecture.md](06-security-architecture.md)
- [07-toolkit-architecture.md](07-toolkit-architecture.md)
- [09-multi-tenant-saas-and-regions.md](09-multi-tenant-saas-and-regions.md)
- [10-extensibility-and-integration.md](10-extensibility-and-integration.md) – MCP and REST integration
