# ADR-002 One AI gateway in the kernel

Status: accepted on 1 Dec 2026 when phase 1 was merged (built in phase 1); proposed in phase 0, 29 Nov 2026. Requirements: ARC-4, TRU-6, RTE-1, RTE-3, AGT-5, GOV-3.

## Context

Three parts of the product call AI models today, each in its own way:

| Caller | How it calls | Keys | Policies, budgets, audit |
| --- | --- | --- | --- |
| OOA agents and Studio | `LlmClient` (module `packages`): one neutral message format for OpenAI, Azure OpenAI, Anthropic, any OpenAI-compatible server, Hugging Face, SageMaker, Bedrock and Vertex AI | Model connections, vault references | Masking before every call, monthly token budgets, every call recorded in `ai_calls` ([08-ai-architecture.md](../../architecture/08-ai-architecture.md)) |
| DocFlow AI engines | Its own provider code per vendor (Claude, Gemini, Bedrock, Azure OpenAI, OpenAI-compatible) | Asked from the platform (`/api/docflow-callback/credentials`) and kept in memory | DocFlow's own personal-data masking; calls are not recorded in `ai_calls`; no budgets |
| One Chat | Its own calls to Anthropic and OpenAI, plus its own small model | Its own settings | None shared |

So the same rules (allowed models, masking, budgets, region, audit) are applied three ways, or not at all, and every
new provider or model has to be added up to three times. The leading products route every AI call through one
gateway (UiPath AI Trust Layer, model connections in ABBYY and Automation Anywhere, model aliases in Azure Content
Understanding; LiteLLM as an open-source example).

## Decision

1. **One gateway, in the kernel.** The kernel serves `/api/ai/v1` and implements it with the existing `LlmClient`,
   so the eight providers, masking and `ai_calls` records are reused, not rebuilt.
2. **Callers:** DocFlow and One Chat call the gateway with their service token, the tenant and the purpose
   (`document`, `chat`); OOA agents keep calling `LlmClient` in the runner today and move to the gateway in a later
   phase, so that keys never need to reach a runner.
3. **Model aliases.** A caller asks for an alias (`extract-default`, `verify`, `vision-read`); the tenant's settings
   map each alias to a Model connection. Changing the model a process uses is then a setting, not a code change, and
   a process version records which connection and model served it (ARC-3).
4. **What the gateway does on every call:** checks the tenant's allowed models and region, masks personal data
   (unless the policy says otherwise), adds the organisation's guardrail prompt (AGT-5), enforces budgets (warn or
   stop), falls back to the next connection on a provider error, and writes one `ai_calls` record with purpose,
   connection, model, tokens or pages, cost and a prompt fingerprint, never the prompt text.
5. **Two request shapes.** A neutral chat request (the `LlmClient` message format, with images and PDF pages as
   parts) covers most calls. Provider features that have no neutral form (Claude PDF reading with citations, batch
   jobs at lower prices, prompt caching) go through a pass-through request that still gets the checks, masking where
   possible, budgets and the record.
6. **Model catalogue.** Each connection records its region, price per unit and the provider's retirement date; a
   connection whose model retires within 60 days (a setting) is flagged, and processes using it must pass their test
   set again before switching (RTE-3, TRU-5).
7. **Offline.** A local model (Ollama, vLLM or any OpenAI-compatible server) is just another connection, so the
   gateway works with no internet access.

Built (1 Dec 2026, platform branch `docauto/ai-gateway`, DocFlow branch `da-v2-split-core`): points 1 to 4, 6 and 7
for callers that a feature module registers (`ModuleContext.aiCaller`), with DocFlow as the first through its new
engine "AI through One CommandCenter" (`ooa-ai`); schema version 54 (aliases, the catalogue fields, and caller,
document, process, pages and cost on `ai_calls`). The engine counts as local when every alias it uses points at a
local model. Not built yet: streaming and the pass-through request of point 5, the console page for aliases and the
catalogue fields (canvas first), retest-before-switch for retiring models, and moving One Chat, Studio and runners.
See [08-ai-architecture.md](../../architecture/08-ai-architecture.md#14-the-ai-gateway-for-other-services).

## Consequences

- DocFlow's AI engines keep their prompts, schemas and grounding but stop calling vendors directly: their transport
  becomes the gateway. The credentials callback is kept for cloud document engines (Azure, Google, AWS) that are not
  language models.
- `ai_calls` gains the purpose `document`, the document and process ids, and pages as a unit; Insights and budgets
  then cover documents too.
- Large requests (page images, PDFs) pass through the kernel: the gateway needs request size limits and streaming,
  and on-premises it adds one local network hop.
- One Chat changes in its own repository, under its contract with the platform.

## Alternatives considered

- **LiteLLM proxy as the gateway** (MIT core; its enterprise folder is commercial): many providers and good budget
  features, but it adds a Python service with its own Postgres and Redis to every installation, and we already have
  the provider code, masking and records in `LlmClient`. Customers who already run LiteLLM can connect it as an
  OpenAI-compatible connection.
- **Keep three paths and share only the keys** (today): the gaps above remain.
