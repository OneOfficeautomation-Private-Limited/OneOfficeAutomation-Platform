# AI building blocks: what was built overnight (20-21 Dec 2026)

Branch `feat/ai-blocks-upgrades` (pushed; master merged in; **not merged into master**: waits for the owner's OK).
Items B1-B23 are in `upgrade-review-2026-12-20.md`; B24-B40 were the new items added on 20 Dec (open items, other
vendors, future-ready). Every change follows the extra-modular rule: the AI building blocks stay in the `ai-services`
module; data from other modules comes only through kernel contracts (`RecordSource`, `modelAliases`, MCP tools).

## Done (built and tested)

| Item | What it does now | Where |
|---|---|---|
| B1 | No usable model connection: the page says so, with a link to Model connections for people who may add one | TryParts.tsx `NoConnection` |
| B2 | Skills and knowledge bases lists: search, filter, pages, same layout | Skills.tsx, KnowledgeBases.tsx |
| B3 | Skill page header: Help, Docs, Video as on the list | Skills.tsx |
| B4 | Real similarity, weak passages marked, "no good match" cut-off per base (no model call under it) | KnowledgeSettings, TryBoxes |
| B6 | Try the text being edited (draft), without saving a version | TryBoxes `trySkill("draft")` |
| B7 | Tests per skill (inputs, check, expected), run before saving, results kept with the version; compare two connections | SkillTests, SkillTabs.tsx |
| B8 | Answer fields (name, type, required) checked on every answer | SkillOutputs |
| B9 | Inputs table (name, type, required, example, description) | SkillParts.tsx |
| B10 | Pickers for model and knowledge base | SkillParts.tsx |
| B11 | Safety: longest answer, time limit, masking, allowed connections, monthly cost cap | SkillSafety |
| B12 | Versions: open beside the newest, make live, restore; agents can pin a version | PromptSkills, SkillTabs.tsx |
| B13 | Duplicate, Export/Import, Used by | PromptSkills, Skills.tsx |
| B14 | Share with everyone, roles, teams or people | SkillSharing |
| B15 | Knowledge base page: Sources (files, web pages, records), refresh now or on a schedule, last refresh | KnowledgeSources, KnowledgeBases.tsx |
| B16 | Settings per base: passage size, overlap, embedding connection, file types, cut-off, refresh, re-ranking | KnowledgeSettings |
| B17 | Overview strip over the skills list: connections ready, skills, knowledge bases, this month's calls/tokens/cost, links to AI agents and AI governance; Details | AiOverview, AiExtras.tsx |
| B18 | Template gallery with categories and search (other modules can add templates) | SkillTemplates |
| B19 | Guardrails: named rule sets (blocked topics and words, masking, required sources, answer rules), list/edit/delete, used-by | GuardrailSets, AiExtras.tsx |
| B20 | Display name and description; the code name kept for agents | SkillMeta |
| B21 | List columns: model, shared with, version, runs (30 days), last test | Skills.tsx |
| B22 | Knowledge bases column "Used by agents in" / "All folders" | KnowledgeBases.tsx |
| B23 | Answers with numbered sources [n] that mark the passage; copy the answer with its sources | TryParts.tsx `CitedAnswer` |
| B24 | Data store records as a knowledge source (one document per entity, a section per record), through the kernel's `RecordSource` contract | KnowledgeSources, RecordSource |
| B25 | One document limited to a folder: people who may not see the folder, and agents outside it, get the base without it | KnowledgeSources, KnowledgeBases `fetch` |
| B26 | Re-ranking: the model picks the best passages before answering (setting per base, falls back if it fails) | KnowledgePackage |
| B27 | Model names (Connections > Model names) chosen by skills; switching the model behind a name needs no skill change | PromptSkills `effective` |
| B28 | Model capability catalogue kept as data (model-capabilities.json + Settings `ai_model_catalogue`): reads pictures, JSON, tools, context size, shown under the model picker | ModelCatalogue |
| B29 | Picture inputs ("image" type): a skill step on a runner sends the picture with the prompt; the server never reads its own files for a Try or MCP call | AiSkillsPackage `withPictures` |
| B30 | Connections on the own network (local or private address) marked "prompts stay inside" | ModelCatalogue `onOwnNetwork` |
| B31 | Test check "AI check": a model judges the answer against the expected meaning | TryBoxes `aiCheck` |
| B32 | A skill's calls (last 30 days): agent, run, model, tokens, time, cost | SkillUsage `calls` |
| B34 (part) | Budget warnings: each connection's monthly token budget and % used, warning from 80%, in the overview | AiOverview |
| B35 (part) | Data rules shown: how long AI calls are kept (existing setting `ai_call_retention_days`), skills that mask | AiOverview |
| B36 | Draft with AI / Improve with AI: a model drafts or improves a skill; nothing is saved until the person saves | SkillAssistant |
| B37 | SKILL.md: export, and import (files made here come back whole; files from other tools become a skill with their instructions) | SkillFiles |
| B38 | Skills offered to AI assistants as MCP tools (tick "Offer to AI assistants"; setting `mcp_skills` turns all off) | McpSkills |
| B40 | Use by person and by agent folder this month (everyone's for Audit Trail readers, own otherwise) | AiOverview |

B5 was done earlier (PR #119).

## Not done, and why

| Item | Why not | Suggested next step |
|---|---|---|
| B24 (outside search services) | Connecting outside search indexes and document libraries needs real accounts to build and test against; none here | Add later as a source kind through the same `KnowledgeSources` pattern, once a test account exists |
| B28 (providers as plug-ins) | Providers live in the kernel's gateway and the toolkit's client; making them plug-ins is a kernel refactor that touches every AI command. The capability catalogue (data) is done | Plan as its own change with the kernel contract first |
| B29 (PDF and audio inputs) | PDFs are read by Document Automation; audio needs a transcription model choice | Decide with the owner: send PDF text via Document Automation; audio via a transcription connection |
| B33 (human check to the Task inbox) | A skill step runs inside the agent on a runner; pausing it for a person needs the runner's suspend/resume for that step. Today an agent can follow the skill step with an approval step | Design with the owner: per-skill "send answers for review" that suspends the run |
| B34 (answer cache) | A cache would sit in the runner's model client (shared across many commands); needs a rule for which answers may be reused (temperature 0, same version and values) | Own change in the toolkit, with the owner's rule |
| B35 ("no training" per connection) | This is a provider-side agreement, not something the product can switch | Document per provider in the docs; optional note field on the connection |
| B39 (publish to the Store) | The store integration ("Get from Store", branch `store/get-from-store`) is not on master, and the store accepts agent templates only | After that branch is merged: add skill templates to the store's catalogue |

## Tests run

- Server: `./gradlew :ai-services:test` (AiBlocksUpgradesTest 8/8 and the module's other tests), `:toolkits-ai:test`
  (SkillPicturesTest new), `:cli:test --tests *CommandFixesTest*` 4/4 (every new error has a suggested fix; error
  catalogue regenerated). Full `./gradlew test`: see the last section of the morning message.
- Screens: `npx tsc --noEmit` clean; `npx vitest run src/modules/ai-services` 25/25 (SkillsUpgrades, KnowledgeUpgrades,
  AiExtras, TryParts tests).
- Browser (local test server, fresh data, 1366 px): overview strip fits; Guardrails create and list; knowledge base
  create, add file, refresh, Sources / Documents / Settings tabs; SKILL.md export and import; assistant and Try without
  a model connection give the right message. Nothing spills out of the page.

## How to try it

Build: `npm run build` in `platform/ui`, then `./gradlew :cli:installDist -x :cli:uiInstall -x :cli:uiBuild` in
`platform`, and start the server. A model connection is needed for Try, tests, Ask answers, re-ranking and the
assistant.
