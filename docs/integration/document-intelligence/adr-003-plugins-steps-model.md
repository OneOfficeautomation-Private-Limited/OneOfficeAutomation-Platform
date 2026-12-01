# ADR-003 Document model v2, plug-in kinds and versioned steps

Status: accepted on 1 Dec 2026 when phase 1 was merged (built in phase 1 except versioned steps (ARC-3)); proposed in phase 0, 29 Nov 2026. Requirements: ARC-1, ARC-2, ARC-3, ARC-5, ARC-7, ARC-10.

## Context

DocFlow 3.4.3 already has the right base:

- **Engines are plug-ins**: `options/<pack>/<engine>/manifest.json` plus a provider class, found at start-up
  (`docauto/registry.py`). Three engine types: `OcrProvider.recognize`, `SplitProvider.split`,
  `ExtractionProvider.extract` and `classify`, with capability flags, languages, regions, cost per page and licence
  in the manifest.
- **A document model** (`docauto/models.py`): pages with blocks, lines, words, tables, key-values and barcodes, each
  with a box; fields with value, confidence, page and box; provenance per stage.
- **Durable jobs** in Postgres (claimed with `FOR UPDATE SKIP LOCKED`) and an outbox for events and deliveries.

What stops it growing without core edits:

- The pipeline stages are fixed. Checks (9 kinds), deliveries (6 kinds) and ways in are closed lists in
  `docauto/docflow.py`, a 2,516-line module that holds intake, processes, review and delivery.
- The model has no element ids or text offsets, so a value cannot cite exactly where it came from, and there is no
  published JSON Schema.
- All engines load into one Python process: heavy engines (PaddleOCR, Docling, local vision models) cannot run on
  their own or on GPU machines, and a failing engine can stop the service.

The leading products share the same answer: a canonical document model every engine maps into, engines and steps
behind small registered contracts, and versioned definitions that pin what they ran with.

## Decision

### 1. Document model v2 (ARC-1)

- A document has `pages` and a flat list of `elements`. Each element has a stable `id`, a `kind` (word, line, block,
  table, cell, key_value, checkbox, signature, barcode, figure, web_element), `page`, a box with corners from 0 to 1,
  its `text`, a `parent` id, the engine that produced it and its confidence.
- The whole document also has a Markdown rendering; every element carries `[start, end]` offsets into it, so a value
  can cite text without boxes (Office files, e-mails, web pages) and an AI model can quote it cheaply.
- A field has `value`, `raw`, `normalized`, `type`, confidence as `raw` (the engine's) and `calibrated` (ours, TRU-3),
  `evidence` (element ids), `inferred: true` when the value is not printed on the page, `provenance` (step, engine and
  version, model connection and model, prompt fingerprint, cost) and its check results.
- Web elements carry the page address and the element path, so web robots use the same evidence model (ARC-9).
- The model is published as JSON Schema (`schemaVersion: "2.0"`). The v1 shape is produced from v2, so API v1 and
  today's screens keep working.
- Built in DocFlow 4.0 (30 Nov 2026), first step: v2 is computed from the stored v1 result when a document is read,
  so nothing is migrated; storing v2 and producing v1 from it comes with the plug-in kinds. Field confidence is
  `value` (what decisions use), `read` (before a person confirmed it) and `calibrated` (reserved for TRU-3): the
  engine's own figure before DocFlow adjusts it is not stored today. Element ids are `p1.l3` (line, the ids AI engines
  already cite), `p1.w12`, `p1.b0`, `p1.t0`, `p1.t0.r2c1`, `p1.kv0` and `p1.code0`.

### 2. Six plug-in kinds, one manifest contract (ARC-2)

| Kind | Input, output | Examples |
| --- | --- | --- |
| `source` | Pulls or receives files and records | e-mail, watched folder, SharePoint, Google Drive, S3, web robot results |
| `reader` | File to model v2 elements | text layer, Tesseract, PaddleOCR, Docling, Azure, Google, AWS, a local vision model |
| `classifier` | Document or file to type, or to parts | recognise by description, Google splitter, Azure Content Understanding |
| `extractor` | Document and type to fields | rules, AI through the gateway (ADR-002), Bedrock Data Automation, prebuilt cloud models |
| `check` | Document and fields to findings | today's 9 rule kinds, country packs, checks written in words, a second-model verifier |
| `destination` | Result to a delivery receipt | webhook, folder, Excel, OOA agent, e-invoice file, ERP through an agent |

Manifest v2 adds to today's fields: `contractVersion`, `kind`, `runtime` (`inprocess` or `http`), `offline`
(true when it needs no internet), `inputs` and `outputs` (media types), `configSchema` as JSON Schema, and
`costUnit` with `costPerUnit`. Today's manifests stay valid: a missing `kind` is read from `kind: ocr|extraction`.
Plug-ins from outside our repository stay off until an administrator allows them.

Built in DocFlow 4.0 (30 Nov 2026), first step: the 15 engine manifests are in contract 2.0 (`contractVersion` "2.0"
marks it, so `kind` holds the plug-in kind and the pipeline's engine kind follows from it); contract 1.0 manifests
still load; readers can run as a service (`runtime: http`, `GET /health` and `POST /read`, answering model v2 or
1.0); `GET /api/docs/v2/plugins` lists them; and a contract test runs every reader, classifier and extractor on a
sample. Not built yet: source, check and destination plug-ins (with the versioned steps), http for kinds other than
readers, and the administrator's allow-list for plug-ins from outside our repository.

### 3. Engine hosts (ARC-5)

A plug-in with `runtime: http` runs in its own container and is called over HTTP with the same contract
(`POST /read`, `/classify`, `/extract`, `/check`, `/health`). Docling runs this way from the start (docling-serve
behind a small adapter); PaddleOCR and local vision models follow. Each host scales on its own and may use a GPU; a
host that fails marks only its plug-in unavailable.

### 4. A process is a versioned list of typed steps (ARC-3)

- Step kinds: `intake`, `read`, `classify`, `split`, `extract`, `check`, `verify` (automatic), `review` (a person),
  `route` (conditions), `transform`, `deliver`; later `code` (sandboxed) and `agent`.
- Each step names a plug-in by id and version and its settings; steps and document types are referred to by id, so a
  rename breaks nothing.
- Versions are `draft`, `published` or `pinned`. A published version records the plug-in versions, the model
  connection and model behind each alias, and prompt fingerprints, so any run can be replayed; it can go live only
  after its test set passes (TRU-5).
- Today's processes (`Flow`) become version 1 of a default step list, converted on upgrade.

### 5. Split the core (ARC-7) and test the contracts (ARC-10)

- `docauto/docflow.py` splits into `intake`, `processes`, `review` and `delivery` packages behind interfaces, with an
  import-rule test like the platform's `ArchitectureTest`.
- One contract test suite per plug-in kind runs in CI against every plug-in, with sample documents and
  vendor-shaped responses.

## Consequences

- DocFlow's next major version (4.x) carries these changes; API v1 is kept and API v2 is added
  ([api-v2.yaml](api-v2.yaml)).
- The runner's `ooa.idp` toolkit (classify and extract inside an agent) overlaps with DocFlow. It stays for light
  use inside agents; when a DocFlow is reachable its actions should call DocFlow, so there is one document engine.
- Work order in phase 1: model v2 and its JSON Schema, then the plug-in kinds with contract tests, then steps and
  versions, then the core split, each additive and released as DocFlow 4.0 pre-releases for testing.

## Alternatives considered

- **Adopt Docling's document model as ours.** It is rich and MIT licensed, but it is a tree tied to one parser; our
  model must also hold cloud engines' output, fields, evidence and web elements. Docling's output maps into ours.
- **A general workflow engine for steps** (Temporal and similar): strong, but another service to run on premises.
  The durable job queue and outbox already give retries and recovery; revisit if steps need long waits beyond review.
