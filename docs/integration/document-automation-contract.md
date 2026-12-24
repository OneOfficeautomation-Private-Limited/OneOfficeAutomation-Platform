# Document Automation: the contract with DocFlow

Build > Document Automation is One CommandCenter's front end for **DocFlow**. DocFlow is a separate Python service kept
in the repository `OneOfficeautomation-Private-Limited/oneoffice-docauto`. This page is the platform's side of the
agreement between the two. DocFlow keeps the same agreement in its `PLATFORM-CONTRACT.md`, and its
`tests/test_platform_contract.py` fails if DocFlow stops serving something listed here.

## How the two fit together

```
browser ──> /api/docflow/<route> ──(DocFlowProxy: permission check)──> DocFlow /api/docs/v1/<route>
runner  ──> /api/agent/docflow/documents ("Send document to process") ──> DocFlow df/flows/{id}/documents
DocFlow ──> /api/docflow-callback/start-bot  ("Start a bot" deliveries)
DocFlow ──> /api/docflow-callback/events     (not built here yet: see Known gaps)
```

- **Proxy**: `DocFlowProxy.java` forwards only an allow-list of routes and adds the token, tenant and person.
  The browser never sees DocFlow's address or token.
- **Screens**: `platform/ui/src/modules/document-automation` (`docflow.html`, served at `/documents/`). The data calls are in `http.ts`.
- **Background**: Task inbox tasks from DocFlow's review queue (every 20 s) and email inboxes (every 30 s). Both run
  only on the cluster leader. Inbox state is the `docflow_mail` table, schema version 33.
- **Runner**: toolkit `ooa.documents`, action "Send document to process".
- **Menu**: `DocumentAutomationPlugin` (a `ConsolePlugin`).

## Where DocFlow is and how it is trusted

| | On premises | SaaS (each region) |
|---|---|---|
| Address | Settings `docflow_url`; when empty, `OOA_DOCFLOW_URL` (set by the containers), then `DATA\config\ooa-docflow.properties` (set by Windows setup `-DocFlow`); else `http://127.0.0.1:8085` | `OOA_DOCFLOW_URL`, set by the region's operator |
| Token | Settings `docflow_token_ref`, a vault reference `folder/credential/attribute`; when empty, `OOA_DOCFLOW_TOKEN`, then the token in that file, encrypted with the vault key | `OOA_DOCFLOW_TOKEN` |
| Tenant sent | `default` | The tenant's id |

DocFlow has the same token in `DOCAUTO_API_TOKEN`, and the Command Center's address in `DOCAUTO_PLATFORM_URL` for
its callbacks. Every request carries `Authorization: Bearer <token>`, `X-OOA-Tenant` and `X-OOA-User` (the display
name, URL-encoded). A tenant can't point Document Automation somewhere else.

## Permissions

| Permission | Allows |
|---|---|
| `docs.view` | See processes, documents, results (every GET) |
| `docs.review` | Approve, reject, reclassify documents |
| `docs.manage` | Add documents; change processes, document types, reference data; browse DocFlow's folders (`df/folders`) |
| `docs.engines` | Engines, routing, cloud opt-in, the folders processes may use (every `admin/` route, `df/folders/preview`) |

## Routes the platform uses

All are under DocFlow's `/api/docs/v1/`.

- **Screens**:
  - Processes: `df/overview`, `df/flows`, `df/flows/{id}`, `df/flows/{id}/live`, `df/flows/{id}/documents`
  - Documents: `df/documents/{id}`, `df/documents/{id}/review`, `df/documents/{id}/reclassify`, `df/review`,
    `documents/{id}/result`
  - Document types: `df/doctypes`, `df/doctypes/{id}`, `df/doctypes/suggest`, `df/library`
  - Reference data: `df/reftables`, `df/reftables/{id}`
  - Test lab: `df/test`
  - Folder picker (DocFlow 3.2.0): `df/folders` (GET, `?path=`; POST makes a folder), `df/folders/preview`; listings
    name only the processes the person may see; `?q=` finds a folder by name (3.3.0)
- **Callbacks DocFlow makes** (3.3.0, besides `start-bot`): `docflow-callback/send-mail` (e-mail deliveries and
  checks that tell people; sent through Settings > Mail as the process's author) and `docflow-callback/secret` (a
  vault entry for a cloud storage delivery, only one its author may use). Both need DocFlow's service token and are
  audited (`docflow.mail`, `vault.use`). An older DocFlow simply never calls them; the minimum stays 3.1.0.
- **DocFlow 3.4.3** (28 Nov 2026), from the Document Automation test: built-in checks reported by name and skipped
  when a value is missing; no checks of a type the document is not; a file that is one document is answered as that
  document (`batchId`, `onlyPart`); a type change gives the old copy the status `replaced`; a refused delivery's log
  keeps the receiver's reason; lookups may require a column value (`whereColumn`, `whereValue`); `admin/version` says
  `platformCallback`; a deleted process's documents leave the Overview.
- **DocFlow 4.2.1** (19 Dec 2026), from the real-user test (F12): the rules read a value after a numbered heading
  and a "Total due:" line (RU-070), and taking a process live no longer makes a new version of it (RU-071). API v1 is
  unchanged; the minimum stays 3.1.0.
- **DocFlow 4.2.0** (2 Dec 2026, Document and Data Intelligence batch 2): the admin setting `DOCAUTO_SECOND_READ`
  names an AI engine that reads again the fields the rules left to a person; its value is taken only when it is found
  on the page, and the value history shows the first read and the re-read (Engines > How pages are routed, step 6
  "Read again what is left", board "DDI · Read again A"; the Overview's "Read again when unsure" names it). The
  local AI engine runs qwen3 with reasoning off and gpt-oss and qwen3 with an 8192-token context unless set; its card
  names its model. Tables go to AI engines as Markdown rows with row ids. Claude and Gemini may be sent the PDF
  itself; a value read only from the page image has `groundedBy: "image"`, confidence at most 0.6, and the review
  screen says "Read from the page image". A finished document shows its values as approved (or rejected) and asks
  nothing. With a DocFlow before 4.2.0 none of this shows. API v1 is unchanged; the minimum stays 3.1.0.
- **DocFlow 4.1.0** (2 Dec 2026, Document and Data Intelligence batch 1): a document with text addressed to an AI goes to
  review with the reason `prompt_injection` (shown with the document's reasons on the review screen), and AI engines
  get document text marked as data; `GET /api/docs/v2/documents/{id}/history`, every value as read, filled, corrected
  and approved, with the document's engine calls, forwarded by the Command Center as a read with the document's
  process folder checked. The rules extractor reads values next to other labels and right-aligned amounts better.
  Safe intake: programs, files that are not what their name says, Office macros, archive bombs, PDFs with a password
  or JavaScript and antivirus hits are held in quarantine (`df/quarantine`: list, release, delete); the Command Center
  lists held files of processes the person may see (those without a process only with `docs.manage`), and checks the
  item's process folder (view to see, run to release, edit to delete; `docs.manage` for both). The same file twice in
  a process goes to review (flag `duplicate_file`). The screens (boards "DDI · Value history A" and "DDI · Held files
  A"): on the review screen each field has a History link (its steps under it) and the fields pane a "History of every
  value" view with the engines that read the document; the Inbox's Needs you list has "Held at intake (n)" with
  Release (after "I know who sent this file") and Delete, and the files released or deleted with who did it; an upload
  of several files names the ones held. With a DocFlow before 4.1.0 none of this shows. API v1 is unchanged; the minimum stays 3.1.0.
- **DocFlow 4.0.0** (1 Dec 2026, Document and Data Intelligence phase 1): read-only API v2 beside v1
  (`/api/docs/v2/documents/{id}` in document model v2 with evidence, the JSON Schemas, `/api/docs/v2/plugins`); the
  Command Center forwards `v2/documents/{id}` (review evidence, files without pages) and `v2/plugins` (Engines >
  Plug-ins) as reads, and the screens look as before on an older DocFlow. Files read as files (text built in, Office
  through the Docling reader service); test runs saved after each document, with Stop and `startedBy`; local AI
  settings; the engine `ooa-ai` calls the Command Center's AI gateway (`/api/ai/v1`). API v1 is unchanged; the minimum
  stays 3.1.0.
- **DocFlow 3.4.2** (28 Nov 2026): failed documents carry their `error` in the documents list (`fields=true`), `POST
  df/reftables/preview` shows what a table upload gives without saving, and `POST df/test` takes `compare=fields` to
  compare field-reading engines. The screens use each only when the DocFlow in use has it.
- **DocFlow 3.4.1** (28 Nov 2026): `review.mode` (unsure, all, none) for how much goes to a person; a webhook header
  value `vault:folder/credential/attribute` read at delivery time (the Command Center checks the vault entry and stamps
  `requestedBy` on save); `POST df/flows/{id}/try`, a dry run that keeps and sends nothing; and a draft process holds its
  deliveries (logged as `Held: this process is a draft`). The screens offer the review choice and the try only when the
  DocFlow in use has them.
- **AI engine keys from Model connections** (DocFlow 3.4.0, I-4): an administrator (`connections.manage`) chooses the
  Model connection each AI engine takes its key from at `/api/docflow/engine-connections` (GET: choices,
  connections that fit, providers per engine; PUT `{engine, connection}`, empty clears). Kept in setting
  `docflow_engine_connections`; audited `docflow.engine_connection`; DocFlow is then told `POST admin/reload`.
  DocFlow asks `docflow-callback/credentials` (`{"engines": [...]}`, service token) when it loads its engines and
  gets each chosen, fitting connection's provider, model, address and key (`vault.use` audited); it keeps them in
  memory only. Engines and providers: claude-anthropic, gemini-google_vertex (an API key), bedrock-aws_bedrock
  (`ACCESS_KEY_ID:SECRET`, region from the address), azure-openai-azure_openai, llm-cloud-openai or
  openai_compatible, llm-local-openai_compatible. An engine with no connection keeps its typed key.
  - Engines and settings: `providers`, `costs`, `usage`, `admin/settings`, `admin/providers/{id}/test`
- **Also allowed by the proxy**: `documents/{id}/page/{n}.png`, `documents/{id}/file` and any other `df/...` route.
- **Never forwarded**: DocFlow's self-update (`admin/update`, `admin/installer.bat`).

DocFlow's `PLATFORM-CONTRACT.md` lists the methods, inputs and response fields for each route.

## How versions work

1. **Each side has its own version number.** DocFlow's is in its `VERSION` file (4.2.1 now). It reports it at
   `GET /api/docs/v1/admin/version`, which needs no token.
2. **`/api/docs/v1` only grows.** DocFlow may add routes, inputs and fields. Removing or changing something the
   platform uses means a new `/api/docs/v2`, and v1 stays for at least one platform release.
3. **Each platform release pins one tested DocFlow version** and states the range it works with. A newer DocFlow in
   that range can be installed on its own, for example to fix a bug.
4. **Upgrade DocFlow first, then the Command Center.** Back up both first. Each side upgrades only its own database:
   the platform its numbered schema versions, DocFlow its own PostgreSQL database.
5. **Release approval.** Each DocFlow release and each change to the pinned version is approved before it is merged
   or published.

### What the console shows

The Build > Document Automation page has a **Service** card. It shows the DocFlow version in use and whether it fits
this release. The card is a warning only and never blocks anything. The Command Center asks DocFlow's
`admin/version` at most once a minute. The page reads the answer from `GET /api/docflow/version`, which needs
`docs.view`.

| Status | Means |
|---|---|
| Compatible | Between `minimum` and `pinned`, an older major version included (API v1 only grows; since 1 Dec 2026, when 4.0.0 was pinned) |
| Newer than tested | Same major version, newer than `pinned`. It should work |
| Needs an update | Older than `minimum` |
| Not compatible | A newer major version than `pinned`, which may be another contract |
| Not reachable, Not set up, Version unknown | DocFlow does not answer, is not configured, or does not say its version |

### Where the pin lives

`platform/modules/document-automation/src/main/resources/docflow-compat.properties` holds the pin:
- `contract`: the API version the Command Center calls (`v1`);
- `pinned`: the DocFlow version this release is tested with (4.2.1);
- `minimum`: the oldest DocFlow version that works (3.1.0);
- `ref`: the oneoffice-docauto release tag that CI checks out (`v4.2.1`; v3.1.0 was the first release, 7 Nov 2026).

CI's job **"Document Automation with the real DocFlow (Linux)"** checks out DocFlow at `ref`, starts it with
PostgreSQL and Tesseract, and runs `DocFlowLiveTest` against it. The test covers:
- that DocFlow reports the pinned version;
- the screens' routes through the proxy;
- a live process with a "Start a bot" delivery;
- an invoice uploaded and read;
- DocFlow calling back to start the agent;
- the review queue turning into Task inbox tasks;
- a wrong token reported plainly.

To move to a newer DocFlow, change `ref`, and `pinned` if the version changed, on a branch of its own. Then let this
job pass before asking for the merge. To run the test on a PC that has a DocFlow running:
`gradlew :document-automation:test --tests "*DocFlowLiveTest*" -Pooa.test.docflow=http://127.0.0.1:8085 -Pooa.test.docflow.token=<token> -Pooa.test.docflow.port=18766 -Pooa.test.docflow.samples=<oneoffice-docauto>/samples`.
DocFlow's `DOCAUTO_PLATFORM_URL` must then be `http://127.0.0.1:18766`.

## Known gaps (2026-11-07)

1. **Events.** DocFlow posts document events to `/api/docflow-callback/events`. The Command Center has no such route
   and answers 404, which DocFlow does not retry. Nothing breaks, because the Command Center reads the review queue
   every 20 s instead. Adding the route is a later phase.
2. **Packaging.** DocFlow is in the containers through the add-on files `docker/compose.docflow.yaml` and
   `docker/compose.saas.docflow.yaml`, which CI tests in the "Container image" job. On Windows, setup's `-DocFlow`
   option installs it online, and CI's "Document Automation installed on Windows" job tests that option. There is
   no Helm chart yet (phase 6), and no offline Windows pack. DocFlow's installer still makes its own desktop
   shortcuts and runs its tests during a managed install; asking DocFlow to skip those is a follow-up.
