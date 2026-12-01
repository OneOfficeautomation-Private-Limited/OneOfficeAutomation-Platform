# Document and Data Intelligence: phase 0

**Latest state and next steps: [handover-2026-12-02.md](handover-2026-12-02.md)** (phase 1 and batch 1 released as DocFlow 4.1.0 and merged; batch 2 built on branches).

Document Automation becomes **Document and Data Intelligence** (working name): one product that runs as a module
inside One CommandCenter, as a Documents edition on its own, and as a headless API and MCP service. The product owner
approved the requirements on 29 Nov 2026 (59 product requirements and 10 architecture requirements, ARC-1 to ARC-10,
in six phases). This folder holds the phase 0 work: the decisions and contracts that phase 1 builds on.

It replaces phases DA-3 to DA-7 of [document-layer-plan.md](../document-layer-plan.md); DA-1 and DA-2 items 1-2 stay
done.

## Decisions taken (29 Nov and 1 Dec 2026)

| Decision | Answer |
| --- | --- |
| Packaging | One product in editions (inside OOA, Documents edition) plus a headless API and MCP service |
| Lead use case for the MVP | Supplier invoices with purchase-order and delivery-note matching |
| Web extraction | Phase 4; only sites the customer may use; no CAPTCHA solving or block-evasion proxies |
| Embedded open source | Docling (MIT) as the Office and HTML parser; models whose licence forbids commercial use stay out |
| Pricing unit (1 Dec) | Credits per page; skipped pages and failed runs are free; a free tier for the Documents edition. A page read by local engines costs a flat credit; cloud engines and AI models cost what the call cost (the AI gateway records it). The price of a credit and the free tier's size are set when the usage ledger (RTE-1) is built; offline installs count credits in the signed licence file |
| Default offline AI model (1 Dec) | The rules first, then qwen3:8b with reasoning off (5.2 GB, Apache-2.0) for what the rules miss, on every server; gpt-oss:20b (13 GB, Apache-2.0) as the larger option on servers with a GPU. Both are checked again on the real invoices ([benchmark.md](benchmark.md)) |
| Certification (1 Dec) | SOC 2 readiness (policies, evidence, a compliance tool) starts at the MVP gate; a Type 1 report when the hosted service takes its first paying customer, Type 2 after a 3 to 6 month observation window; on-premises customers get a security pack (architecture, penetration test) |

## Phase 0 work

| Item | File | Status |
| --- | --- | --- |
| Editions and licence switches | [adr-001-editions.md](adr-001-editions.md) | Accepted (1 Dec 2026); not built yet |
| One AI gateway in the kernel | [adr-002-ai-gateway.md](adr-002-ai-gateway.md) | Accepted and built (1 Dec 2026) |
| Document model v2, plug-in kinds, versioned steps | [adr-003-plugins-steps-model.md](adr-003-plugins-steps-model.md) | Accepted (1 Dec 2026); built except versioned steps |
| Public API v2 (draft) | [api-v2.yaml](api-v2.yaml) | Draft |
| Accuracy and cost baseline | [benchmark.md](benchmark.md) | Synthetic baseline done (50 invoices, 3 engine combinations); real invoices needed |

## Phase 1 work (DocFlow 4.0, on DocFlow branch `da-v2-split-core`, not merged or released)

| Item | Requirement | Status |
| --- | --- | --- |
| Process layer split into one module per area, with import rules | ARC-7 | Built, CI green (DocFlow `05bc700`) |
| AI-answer parser that tolerates odd model output (one field empty and reviewed instead of a failed document) | benchmark finding 7 | Built, CI green (`5a030e7`) |
| Document model v2 computed on read, JSON Schemas, read-only API v2 routes (`/documents/{id}`, `/schemas/document`, `/types/{id}/schema`) | ARC-1, TRU-1, PAR-1 | Built, CI green (`29e52b2`) |
| Local AI: page images, time limit, reasoning effort, context size, one call at a time; stopping a test run | benchmark findings 7, 8 | Built, CI green (`837de0c`) |
| Re-run of local models with these settings | GOV-1 | Done: qwen3:8b with reasoning off read every field in about 4 minutes per invoice ([benchmark.md](benchmark.md), findings 10-14) |
| No retry of a local engine's time-out; test runs saved after each document | benchmark finding 14 | Built, CI green (`74381ac`) |
| Plug-in contract 2.0: six kinds, 15 manifests moved, readers as a service over HTTP, `/api/docs/v2/plugins`, a contract test per kind | ARC-2, ARC-10 (part of ARC-5) | Built, CI green (`8bb7548`) |
| Files read as files: text, CSV, JSON, Markdown, e-mail (built in); Word, Excel, PowerPoint, HTML, Outlook (the Docling reader, a separate service with Docling's slim install, MIT, no AI models); text-only pages | ING-1 | Built, CI green (`f4bbe59`); checked with the real Docling reader on Word, Excel and HTML invoices |
| One AI gateway in the platform (`/api/ai/v1`): service callers, model aliases with fallbacks, guardrail prompt, masking, budgets, model catalogue, calls recorded with document and cost; DocFlow's engine "AI through One CommandCenter" | ARC-4, AGT-5, RTE-3 (part) | Built on platform branch `docauto/ai-gateway` (schema 54) and the DocFlow branch |
| Console screens, options A picked on the design canvas (1 Dec 2026): the model catalogue on Model Connections and a Model names page (default connection; calls per name, schema 55); evidence in review (the line quoted, the words marked); files without pages shown as a document; Test lab progress and Stop (who started a run); a Plug-ins section on Engines | ARC-4, RTE-3, TRU-1, ING-1, ARC-2 (console side) | Built on platform branch `docauto/console-screens` and DocFlow `39b8e40` (CI green) |

Rules for every item: additive only (API v1 keeps working), nothing merged or released without the product owner's
OK, and every feature also works on premises and offline.
