# AI in agents

**Audience:** agent builders who want agents to read, write, classify and decide with large language models, safely and
within budget.

## Contents

1. [What you can do with AI](#1-what-you-can-do-with-ai)
2. [Set up a model connection](#2-set-up-a-model-connection)
3. [Generative AI steps](#3-generative-ai-steps)
4. [Prompt skills](#4-prompt-skills)
5. [AI agents that use your agents as tools](#5-ai-agents-that-use-your-agents-as-tools)
6. [The web goal agent](#6-the-web-goal-agent)
7. [Knowledge Q&A](#7-knowledge-qa)
8. [Document extraction with validation](#8-document-extraction-with-validation)
9. [The Studio assistant](#9-the-studio-assistant)
10. [Good practice: masking, budgets, testing](#10-good-practice-masking-budgets-testing)
11. [If it goes wrong](#11-if-it-goes-wrong)
12. [Related guides](#related-guides)

---

## 1. What you can do with AI

The **AI** section of the Actions panel has four groups:

| Group | Use it to |
| --- | --- |
| **Generative AI** | Prompt a model; chat; work with pictures; summarise, classify, translate, extract fields, sentiment, language, key phrases, named entities, personal data; generate pictures |
| **Prompt skills** | Run a reviewed, reusable prompt by name |
| **Knowledge Q&A** | Answer questions from your own documents, with citations |
| **AI agents** | Let a model reach a goal by calling your agents as tools |

The **Web goal agent** (under **More toolkits**) works a web page towards a goal you describe.

Supported providers: OpenAI, Azure OpenAI, Anthropic, an OpenAI-compatible server (local or hosted, for example
Ollama), Hugging Face, Amazon Bedrock, a model on an Amazon SageMaker endpoint, and Google Vertex AI.

## 2. Set up a model connection

Instead of repeating the provider, model and key on every step, name the settings once as a **model connection**.

**In Studio (for your local runs):**

1. Open the **Theme and density** menu (sun icon) in the top bar and choose **Model connections…**.
2. Click **+ Connection**. For each connection set:
   - a **name** (for example `gpt`), and **Default** for the one used when a step names none;
   - **Provider** and **Model** (for example `gpt-4o-mini`);
   - **API key from**: *Environment variable* (its name, such as `OPENAI_API_KEY`), *Credential vault credential*
     (`vault folder/credential/attribute`) or *No key (local model)*;
   - **Endpoint (optional)**: for Azure or a local server.
3. Click **Save**. The settings go to `model-connections.json` in your workspace; keys are never stored there, only where
   to find them.

**In One CommandCenter (for runs on runners):** Manage > **Model connections**. Administrators also set which roles may
use each connection, monthly token budgets, call limits, personal-data detection and content checks. Runs receive the
connections they are allowed to use.

**In a step:** AI steps have a choice **Model to use**: *A saved connection* (type its name in **Connection**) or *Set up
here* (**Provider**, **Model**, **API key**, **Endpoint address**, and for Bedrock **AWS access key id** and
**AWS region**).

## 3. Generative AI steps

| Action | Main fields | Gives |
| --- | --- | --- |
| **Prompt** | **Prompt**, **System** (instructions) | The answer text (or JSON with **Response format**) |
| **Chat** | **Message**, **Chat session**, **System**, **Images** | The reply; the session remembers earlier turns until **End chat** |
| **Prompt with pictures** | **Prompt**, **Images** | The answer about the pictures |
| **Summarise** | **Text**, **Sentences** | A summary |
| **Classify** | **Text**, **Labels** (a list such as `["urgent","normal","spam"]`) | The chosen label |
| **Extract fields** | **Text**, **Fields** (name to description) | A Dictionary of values (see section 8) |
| **Translate** | **Text**, **Target language** | The translation |
| **Sentiment**, **Detect language**, **Key phrases**, **Named entities** | **Text** | The result |
| **Detect personal data** | **Text**, **Kinds**, **Mask style**, **Use AI** | Each email, phone, card, IBAN, IP address, SSN, PAN or Aadhaar number found (checked by its check digit where it has one) and a masked copy of the text; needs no model unless **Use AI** also looks for names and addresses |
| **Generate picture** | **Prompt**, **Output folder**, **Number of images** | Picture files |

More options include **Temperature** (0 is the most predictable), **Max tokens**, **Hide personal data** and
**Timeout seconds**.

**Example: sort support emails.**

1. **Find emails** and loop over them; **Read email** into `$email`.
2. **Classify** with **Text** `${email.subject}\n${email.text}` and **Labels** `["billing","technical","sales"]`; save
   the label in `$category`.
3. **If** `$category` **equals** `billing` → **Move email** to the Billing folder; and so on.

The sample agent `O5-ai-ticket-triage` in `examples/use-cases` (and the *Sorting support tickets with AI* template) is a
complete version.

## 4. Prompt skills

A Prompt Skill is a prompt that someone has written and reviewed once, kept as a named item, and run by many agents.

**Create one in Studio:**

1. **+ Create > Prompt Skill**, give a name (for example `invoice_summary`). It goes into the `ai-skills` folder.
2. In the designer:
   - **Description**: what the skill does; shown in the Prompt skills list.
   - **Instructions (system)**: the role and rules for the model.
   - **Prompt template**: the prompt, with `${name}` where values go. The placeholders found are shown as chips.
   - **Model**: **Provider**, **Model**, **Temperature**, **Base URL (optional)**.
   - **Answer format**: **Text** or **JSON (Dictionary)**.
   - **Mask personal data (emails, phone numbers, card numbers) before sending** (on by default).
3. Save (Ctrl+S).
4. Click **Copy as an agent step**, open an agent and press Ctrl+V: you get a **Run Prompt Skill** step with **Skill**
   set and one **Values** entry per placeholder. Fill them in, for example `{"text": "$invoice_text"}`.

API keys never go into skill files: give the step a **Connection**, or an **API key** credential.

In One CommandCenter (Build > **Prompt skills**), skills are shared, versioned and can start from templates. A skill kept
there wins over a file of the same name in a runner's workspace.

### Prompt skills in One CommandCenter

Make one with **Create skill**, start **From a template**, use **Draft with AI…** (nothing is saved until you check it and
create it), or **Import** a skill file or a `SKILL.md`. On the skill's page:

- **Display name** is what people read. **Code name** is what agents call, and cannot change once made.
- **Model**: a model name (an administrator decides which connection is behind it), a connection, or the run's default.
- **Prompt**: write `$name$` for each value the agent passes in. **Inputs** gives each value a type, whether it is
  required, and an example.
- **Answer**: text, or JSON with a list of fields. Every try, test and run checks that the answer has the fields.
- **Knowledge base**: grounds the answers in that base's documents.
- **Safety and guardrails**: the longest answer, a time limit, masking, the connections it may use, a monthly cost cap and
  the guardrails it follows.
- **Share with**: everyone, or chosen roles, teams and people. With nobody chosen the skill stays yours.

**Try** runs the skill once as it is on the page, saved or not.

**Tests** are sample inputs with what the answer must contain, equal or match; an **AI check** lets a model mark it. Run
them before you save, or on two connections to compare. The list shows each skill's **Last test**.

**Versions**: every save is a new version. Compare and restore versions, and choose the live one that agents get. **Use**
lists the agents that run the skill and every model call with its tokens and cost.

The line above the list shows the connections ready for you and this month's calls and cost. **Details** shows budgets and
use by person and folder.

## 5. AI agents that use your agents as tools

**Run AI agent** (group **AI agents**) gives a model a goal and a set of your agents as **tools**. The model decides
which tools to call, in which order, with which inputs, until the goal is reached.

1. Build small, well-described agents to act as tools, for example `lookup_order` and `check_refund_policy`. The model
   reads each agent's **Description** and its input and output descriptions, so write them carefully.
2. Add **Run AI agent**:
   - **Goal**: what to achieve, for example "Handle this customer email: ${email.text}".
   - **Instructions**: rules ("You are a careful business assistant. Use the tools to act; never invent results." by
     default).
   - **Tools**: the agent ids, `["lookup_order", "check_refund_policy"]`.
   - **Model to use**: a saved connection or set up here.
   - More options: **Sensitive tools** (agents that need a person's approval before each call, such as `issue_refund`),
     **Role**, **Action plan** (the order to use the tools and when to stop, in plain words), **Output fields** (values
     it must return, name to description), **Allow cancel**, **Max steps** (8), **Max tokens total** (60000),
     **Max duration seconds**, **Temperature**, **Hide personal data**.
3. Outputs: **answer**, **status** (`completed`, `limit_reached`, `stopped`, or `blocked` by the step's toxicity
   guardrail; with output fields also `failed` or `cancelled`), **outputs**, **trace** (each model turn and tool call,
   for review) and **tokens**.

Check the tool agents in to One CommandCenter too.

**Approvals when nobody is at the runner.** In an unattended run, a sensitive tool is refused at once, unless you name
**approvers** (`user:NAME` or `role:NAME`, separated by commas) or the folder's AI guardrails policy names them (see
below). Then the request goes to their Task inbox: the AI agent
names the tool and its arguments, and waits up to **approval_timeout_seconds** (at most 1700). Approved, the tool runs.
Rejected or unanswered, the agent is told no and does not try again. A comment the approver writes is kept in the
run's log. When approval links are on (Administrator's guide), approvers can also answer from e-mail, Teams or their
phone.

**Knowledge the agent looks up itself.** Give **knowledge_indexes** (indexes made with Knowledge Q&A > Build index,
section 7). The agent gets a `search_knowledge` tool: it searches them when it needs a fact or a rule, and the passages
it finds go back to it with their sources.

**Tools of other systems (MCP).** Give an **mcp_server_url** (a server that speaks the Model Context Protocol over HTTP)
and its **mcp_token** when it needs one. The server's tools are offered to the agent as `mcp_NAME`. **mcp_tools**
limits which ones (empty: all), and naming a tool as `mcp:NAME` in **sensitive_tools** makes it need approval like a
sensitive agent. The **MCP tools** toolkit lists a server's tools (**List MCP tools**) and calls one directly (**Call
MCP tool**), outside an AI agent. One CommandCenter also offers your agents to outside assistants as an MCP server, the
other direction. The server's address must start with `https://`, unless it is on this computer or on your private
network.

**Outside tools your administrator has set up.** In One CommandCenter an administrator can keep MCP servers and A2A
agents (agents of other systems that speak the Agent2Agent protocol) for a folder, on **Manage > Connections > Outside
tools**, with their addresses and tokens. Name them in **outside_tools**, for example `["crm", "quotes"]`; while Studio
is signed in to One CommandCenter, the field lists the ones you may see (with their kind and folder) to tick, and
**Other name** adds one that is not listed. Switch the field to **Variable** to take the names from a list
variable instead. You do not
need their addresses or tokens; the step gets them while it runs, and only when your agent is in that folder or below
it. An MCP server gives the agent the tools the administrator allowed; an A2A agent becomes one tool the agent can send
messages to and get answers from. To have a person approve their use, name them in **sensitive_tools** as `mcp:NAME` or
`a2a:NAME` (`mcp:*` and `a2a:*` for all of them); the administrator may also have marked tools that always need
approval.

**Talking to an A2A agent directly.** The **A2A agents** toolkit has **Get agent card** (what the agent does and its
skills), **Send message to agent** (sends a text and waits for the answer, or for the task it starts to finish or to need
more input) and **Get agent task** (reads a task later by its id). Name the agent from **Manage > Outside tools** in
**outside_tool**, or give its address and token. To go on in the same conversation, pass the `context_id` the last
answer gave; to answer a task that needs more input, pass its `task_id` too.

**What the folder's AI guardrails policy adds.** An administrator can give your folder an AI guardrails policy (Manage >
Policies) that the AI agent follows when it runs in One CommandCenter:

- **Prompt injection**: the goal and instructions, the descriptions of outside tools and every tool result are checked
  for text that tries to take the agent over, such as "ignore the previous instructions", a request for its
  instructions, or hidden text. *Log only* notes it in the run's log and the agent carries on; *Block* stops the step
  with `AI.PROMPT_INJECTION`. The check runs on the runner, without any outside service.
- **Tool rules**: for each tool (an agent, a folder of agents, `mcp:NAME`, `a2a:NAME`, `knowledge`, `form` or `*`),
  allow it, allow and log it, ask a person first, or block it (the step stops with `AI.TOOL_BLOCKED`). The first rule
  that matches decides; a tool no rule matches is allowed.
- **Approvers**: asked when a rule says to ask a person, or a sensitive tool needs approval, and your step names nobody.
  When the policy masks personal data, the approval task shows the tool's inputs masked.

Each time a rule acts or the check finds something, the run's log gets an "AI guardrail" line saying what and where,
never the text itself. Policies decide this per folder, so the same agent can be stricter in Finance than elsewhere.

## 6. The web goal agent

The **Web goal agent** works a web page for you: it looks at the page and clicks, types, selects, scrolls and goes to
addresses until the goal is reached.

1. **Start web agent session**: **Address (URL)**, **Browser**, **Headless**.
2. **Reach a goal**:
   - **Start url** and **Goal** in plain words, for example "Search for invoice ${invoice} and tell me its total and due
     date.";
   - **Secrets**: name to Credential, for example `{"password": "$portal_password"}`. The model types them as
     `{{secret:password}}` and never sees the values. Vault attributes marked **Password fields only** are typed into
     password fields only;
   - tick **Return the findings in a fixed shape** for structured results;
   - More options: **Allowed sites** (host names it may visit; any site when empty), **Instructions** (for example
     "Never press Delete or Pay."), **Max steps**, **Hide personal data**, **Save trajectory to**.
3. **End web agent session**.

Outputs: **success**, **answer**, **data**, **steps** (each step in words), **url**, and the tokens used.

> **Tip:** Always set **Allowed sites** and clear rules in **Instructions** for goal agents that can change data.

## 6a. Decision tables (business rules)

Keep rules that change, such as approval limits or discounts, in a **decision table** instead of If steps. The
**Business rules** toolkit's **Evaluate decision table** reads it from a CSV file, which you can keep and edit in
Excel (Save As > CSV), or from a table value. The header row names the columns:

- `in:NAME`: a condition on the input NAME;
- `out:NAME`: what a matching rule gives;
- `rule` (optional): the rule's name, returned as **rule**.

A condition cell is empty or `-` for any value; a value for equal (numbers as numbers, text without regard to case);
`<1000`, `<=1000`, `>1000`, `>=1000` or `!=EU`; a range `1000..5000` (both ends included; `[1000..5000)` leaves the
upper end out); a list `EU, UK`; or `not EU, UK`. For example:

| rule | in:amount | in:region | out:approver |
| --- | --- | --- | --- |
| small | <1000 | - | team lead |
| eu large | 1000..50000 | EU, UK | finance manager |
| large | 1000..50000 | - | controller |
| huge | >50000 | - | CFO |

**Hit policy** says what happens when several rules match: **first** (the first in order, the default), **unique**
(exactly one must match, else the step fails with `RULES.NOT_UNIQUE`) or **collect** (all of them, in **all**). With no
match the step gives **default_outputs**, or fails when **fail_when_none** is ticked.

## 6b. Finding controls by sight (AI screen)

For screens without usable selectors, such as remote desktops, Citrix and VDI sessions, or applications that draw their
own controls, the **AI screen (vision)** toolkit finds a control from a plain description with a model that reads
pictures:

| Action | What it does |
| --- | --- |
| **Find on screen (AI)** | Takes a screenshot, asks the model where "the Submit button below the address" is, and returns **found**, the middle (**x**, **y**), the **box**, the model's **confidence** and the **text** it reads there |
| **Click described control (AI)** | The same, then a single, double or right click. Below **min_confidence** (0.7 at first) it fails with `VISION.NOT_FOUND` instead of clicking |
| **Type into described control (AI)** | Clicks into the described field and types the text (pasted, so any language works) |
| **Read described control (AI)** | Returns the text of the described control |

Describe the control by its text, kind, colour or place. When several match, the model is asked to answer "not found"
rather than guess. The screenshot is made at most 1600 pixels wide before it goes to the model, and the model's answer
is checked to lie inside the picture before anything is clicked. Personal-data masking does not apply to pictures, so
use a model connection your company allows for screen content. Keep captured objects for screens that have them: they
are faster, cost nothing per step and need no model.

## 7. Knowledge Q&A

Answer questions from your company's documents:

1. **Build index**: **Files** (files and folders: text, Markdown, HTML, CSV, JSON, XML, Word .docx and PDF) and/or
   **Texts** you already have; **Index file** (for example `knowledge/policies.json`). Choose **Search by meaning too**
   (a connection with an embedding model) to find passages by meaning, not only by words. Rebuild when documents change.
2. **Search**: **Index file**, **Query**, **Top k**: returns the best passages.
3. **Ask**: **Index file**, **Question**, **Model to answer with**: the model answers from the passages only, cites them
   like `[1]`, and says when the documents do not cover the question. When nothing matches, the model is not called.

Keep the index file in One CommandCenter's repository files so runners get it with the run.

## 8. Document extraction with validation

### 8.1 Extract fields

**Extract fields** takes **Text** and **Fields**, a Dictionary of name to description:

```json
{"invoice_number": "the invoice id", "total": "amount due as a number", "due_date": "due date as yyyy-mm-dd"}
```

and returns **fields**, a Dictionary of values. Read them as `$fields.total`.

Get the text first: **PDF > Extract text** for digital PDFs, **OCR** for scans, **Word > Extract text from a file**,
or the body of an email.

### 8.2 A document intelligence item

1. **+ Create > Document intelligence**, name it (for example *Supplier invoice*).
2. Under **Document type**: **Name**, **Description**, **AI provider**, **Model** and **Accepted files** (PDF, TXT,
   CSV, XML, JSON, MD, HTML).
3. Under **Fields to extract**, click **+ Field** for each value: **Field**, **What to extract** (described for the AI),
   **Type** (String, Number, DateTime, Boolean, List) and **Required**.
4. Under **Use it**, click **Create extraction agent**. Studio creates *<name> extraction*, an agent with inputs
   `document` (File) and `api_key` (Credential) and the output `fields`. It reads PDFs with Extract text and other files
   as text, then calls Extract fields.

### 8.3 Let a person check unsure values

Set **Min confidence** (More options of Extract fields), for example `0.8`:

- **confidence** gives, per field, how sure the model is (0 to 1);
- **needs_review** is true when any field is below the threshold;
- **validation** holds the values, the confidence and the threshold.

When the agent runs from a work queue and returns `validation` as an output named `validation`, the item waits as
**To validate** in One CommandCenter. A person opens **Validate**, sees the unsure fields in red, corrects them and
**Approve**s (the item goes back to the agent with `validated_fields`) or **Reject**s it.

### 8.3a Route, extract by rules, and learn from corrections

The **Document processing** toolkit works on a document's text (read it first with the PDF, OCR or Word toolkits):

| Action | What it does |
| --- | --- |
| **Classify document** | Decides the document type from a list such as `[{"name": "invoice", "keywords": ["invoice", "VAT", "amount due"], "description": "a supplier invoice"}]`. **keywords** counts each type's words; **ai** asks the model with the descriptions; **keywords_then_ai** (the default) uses the keywords when the best type reaches **min_score** and leads, and asks the model otherwise. A type the model names that is not in the list counts as `unknown` |
| **Extract by rules** | Per field, a **regex** (its first match, or its first group) or **after** a label (the rest of the line, up to **until**). No AI: nothing leaves the runner. Fields not found are in **missing** |
| **Save validated example** | After a person checked the values (for example in **To validate**), keeps them with the start of the document's text in an example file per type (the newest 50) |
| **Extract with examples** | Extracts with AI and sends the newest **max_examples** examples of the same type with the request, so the model follows how your documents are read and gets better as people correct it |

### 8.4 Ready-made cloud AI services (AWS, Azure, Google)

If your company already pays for a cloud provider's AI services, three toolkits call them directly, with no REST
set-up. Each starts with **Connect** (keys come from the vault, never typed into the step); the other steps use that
session.

| Toolkit | Connect with | Steps |
| --- | --- | --- |
| **AWS AI services** (`ooa.aws_ai`) | Region, access key id and secret key (and a session token for temporary keys). **Check now** confirms the keys with a free identity check. | Comprehend: sentiment, entities, language, personal data (with a masked copy). Textract: text of a scan; forms and tables, each table as a Data Table. Rekognition: labels and text in a picture. |
| **Azure AI services** (`ooa.azure_ai`) | The resource's endpoint and key (or a Microsoft Entra access token). | Language: sentiment, entities, personal data. Document Intelligence: read any document; analyse invoices, receipts or layout into fields, key and value pairs and Data Tables. Vision: caption, tags, objects and text of a picture. |
| **Google Cloud AI** (`ooa.google_ai`) | An API key, or an OAuth access token; the project and location (us or eu) for Document AI. | Natural Language: sentiment, entities. Vision: labels, text (OCR). Document AI: send a file to any processor and get its text, entities, form fields and tables. |

Good to know:

- Files are read from the run's workspace. Each step names its size limit (for example 5 MB for Rekognition, 10 MB
  for Textract, 50 MB for Document Intelligence) and fails with a clear error when a file is too large or missing.
- Azure Document Intelligence works in the background: the step waits for the result, up to `timeout_seconds`
  (120 by default), and then fails with `AZURE_AI.ANALYSIS_TIMEOUT`, which a retry can repeat.
- Document AI does not take API keys; connect with an access token of a service account.
- Errors start with `AWS_AI.`, `AZURE_AI.` or `GOOGLE_AI.`. `AUTH_FAILED` and `FORBIDDEN` say how to fix the sign-in;
  `RATE_LIMITED`, `THROTTLED` and `SERVER_ERROR` are marked retryable, so a step's retry policy can try again.
- The text and files go to the provider's cloud: check that this is allowed for the data before you use these steps,
  and prefer **Detect personal data** / **Find personal data** to mask text before sending it elsewhere.

## 9. The Studio assistant

The **Assistant** button in the top bar opens **Agent assistant** with two tabs:

- **Build from a description**: describe the job ("Read invoices.csv, and for every row with amount above 1000 send an
  email to approvals@company.com with the invoice number"), choose a **Model Connection** and click
  **Generate steps**. Review the proposed steps and click **Insert into the agent**. They go where the canvas hint says;
  new variables come with them. Problems to fix are listed. Always review before running. When Studio is signed in to
  One CommandCenter, **Helpful** and **Not helpful** under the suggestion tell your administrators whether it was
  useful (with an optional comment; the description and the suggestion are kept with it, personal data masked).
- **Explain this agent**: the agent in plain words (what it needs, what it returns, each step). **Copy** puts it on the
  clipboard, handy for documentation or a hand-over. **Word (.docx)** downloads a design document for the agent:
  its purpose, inputs, outputs and variables, the toolkits it uses, its steps in plain words (main steps, each subflow,
  the error handler) and a table of every step's settings. Credential defaults are never written into it.
  **Print or PDF** opens the same document for printing; choose **Save as PDF** as the printer to get a PDF. Explain
  this agent works without a model connection, and so do both exports.

The assistant needs a model connection; without one it offers **Set up a Model Connection**.

**While Studio is signed in to One CommandCenter**, the company's settings answer instead: the dialog says "Uses One
CommandCenter's settings for the Studio assistant", and no connection of Studio's own is needed. An administrator sets
them in **Settings › AI assistants › Studio assistant**:

| Setting | What it does |
| --- | --- |
| **Model** | The One Model Connection used by default. Empty: the person's first allowed connection |
| **Models people may choose** | Others a builder may pick in **My account › AI assistants** |
| **Creativity** | 0 to 1. 0 (the default) gives the same steps for the same request |
| **Longest answer** | 100 to 8,000 tokens; 4,000 by default |
| **Answer language** | The language of step names and notes; command names, variables and values stay as they are |
| **Company instructions** | Rules the model gets before every request, such as naming rules or preferred commands (up to 2,000 characters) |
| **Prompt skills it may use** | Shared Prompt skills whose text the model also gets |
| **People may add their own instructions** | Builders add theirs in My account; they come after the company's and never replace them |
| **Tokens per person** | The most tokens one builder may use with the assistant each month, in thousands; 0 (the default) leaves only the Model Connection's budget |
| **Wait for an answer** | 30 to 600 seconds; 300 by default |
| **Mask personal data before the model** | Off by default, as before; on hides personal data in the request from the model |

The company's Model Connection then applies its masking, budget and the record of each call (the call shows in AI
governance as "Studio assistant"). Studio still checks every suggested step before it shows it, and the assistant
only suggests: it never saves, checks in or runs anything. Studio on its own (not signed in) keeps using its own
Model connections, as before.

When an administrator has chosen the **OneChat service** as One Chat's engine (Settings › AI assistants › One Chat ›
Engine), the service answers Studio's assistant too, with the agent open in Studio as context. It works for
development only: it may read Studio's commands, check steps and see the agents you may call, and it calls models with
the settings above. Studio still checks what it suggests. When the service can't answer, the Studio assistant's own
Model Connection answers instead, and the notes start with a sentence saying so.

A **OneChat model** can also be one of your Model connections: an OpenAI-compatible connection whose model is
`ooa-flow-assistant` (Auto), `ooa-flow-assistant-fast`, `-smart` or `-ultra`. Settings › AI assistants › Studio
assistant shows whether that model was built for this release's actions. With **Send results to the OneChat model for
training** on (off by default), Studio tells it whether the builder inserted or discarded each suggestion.

## 10. Good practice: masking, budgets, testing

- **Mask personal data.** Keep **Hide personal data** on (it is on by default for AI agents and Prompt skills): email
  addresses, phone numbers and card numbers are replaced before the text leaves, and put back in the answer.
  Administrators can add a Presidio analyzer for names, places and IDs.
- **Send only what is needed.** Extract the relevant part of a document before prompting; never send whole mailboxes.
- **Keep keys in the vault.** Use connections or Credential variables, never keys in steps or skill files.
- **Mind the budget.** Connections in One CommandCenter have monthly token budgets and call limits; past them, steps
  fail with `AI.BUDGET_REACHED` or `AI.CALL_LIMIT`. Set **Max tokens**, **Max steps** and **Max tokens total**.
- **Make answers predictable.** Use temperature 0, **Classify** with fixed labels, **Extract fields** with clear
  descriptions, or JSON answers, rather than free text that later steps must parse.
- **Check before acting.** Use Min confidence and work-queue validation, approvals for sensitive tools, and **If**
  steps that check a value is sensible before it is used.
- **Test with variety.** Run the agent on several kinds of input and compare the answers; check outputs with `contains`
  or a range rather than an exact text, since AI answers are worded differently each time.
- **Audit.** Every AI call of a run is listed in its **AI calls** tab and in **AI governance**; prompts and answers are
  never stored, only fingerprints.

## 11. If it goes wrong

| What you see | Cause and fix |
| --- | --- |
| The assistant says it needs a language model | Set up a connection in **Model connections…**. |
| "API keys are never stored in connections" when saving | Point to an environment variable or a vault credential instead of typing the key. |
| An authorisation error from the provider | The key is wrong or expired, or the environment variable is not set for ONEOFFICEAUTOMATION. |
| `AI.BUDGET_REACHED` / `AI.CALL_LIMIT` | The connection's monthly budget or per-run limit is used up. Ask your administrator. |
| `AI.CONTENT_FLAGGED` | The provider's content check flagged the answer. Review the input. |
| Extract fields returns empty values | The text is empty (a scanned PDF needs OCR) or the field descriptions are vague. |
| The AI agent stops with `limit_reached` | Raise **Max steps** or **Max tokens total**, or give a clearer **Action plan**. |
| `AI.PROMPT_INJECTION` | A goal, instruction, tool description or tool result looked like an attempt to take the agent over; the run's log says where. Check where the text came from; if it is safe, ask your administrator to set the check to Log only. |
| `AI.TOOL_BLOCKED` | A tool rule of the folder's AI guardrails policy blocks a tool the agent tried to use. Take the tool out of the step, or ask your administrator about the rule. |
| `OUTSIDE.NOT_FOR_FOLDER` / `OUTSIDE.NOT_FOUND` / `OUTSIDE.SWITCHED_OFF` | The outside tool is kept for another folder, has another name, or is switched off. Check the name on **Manage > Outside tools**, or ask your administrator to add it for your agent's folder or switch it on. |
| `OUTSIDE.NOT_AVAILABLE` | Outside tools from the registry work only in runs from One CommandCenter. In Studio, give the MCP server's address on the step, or the A2A agent's address on the A2A step. |
| `OUTSIDE.NOT_HTTPS` | The address starts with `http://` and the host is not on this computer or a private network. Use its `https://` address. |
| `CR.FORBIDDEN` "a tool agent of an AI agent step" | The run's user may not run one of the step's tool agents (its folder). Ask for Run access on that folder, or take the agent out of the step's tools. |
| The web goal agent wanders to other sites | Set **Allowed sites**. |

## Knowledge bases kept in One CommandCenter

Instead of each agent carrying its own index file, keep shared documents in a **knowledge base**: make it in
**Build > Knowledge bases** (a name, the folder whose agents may use it, what it holds), then:

- **Fill and refresh it** with an indexing agent: Knowledge Q&A > **Build index** with **Knowledge base** set to its
  name. It reads files and folders (a share, a synced SharePoint library), **web pages** (intranet or public pages:
  HTML, text or PDF) and texts. Schedule that agent (for example every night) so the base stays current; the list
  shows when it was last refreshed and by which agent.
- **Ask it** from any agent in its folder: **Search** or **Ask** with **Knowledge base** set. A runner fetches the base
  once and again only when it has changed.
- In Studio without One CommandCenter, the same steps keep the base in the work folder (knowledge-bases/), so agents
  can be tried before they are published.

**Without an indexing agent**, a base can fill itself. Open it and use its tabs:

- **Sources**: upload **Files**, add **Web pages** (when an administrator allows them) or data store **Records**. Refresh
  them by hand, every day or every week.
- **Documents**: what the base holds. Open a document's passages, remove it, or limit it to the people and agents of one
  folder.
- **Settings**: passage size and overlap, the **Embedding connection** (search by meaning; empty: by words only), the file
  types allowed, and the **No good match cut-off**, under which the model is not asked at all.

**Ask…** tries a question: you see the passages found and how well each matches, from 0 to 1. With a model connection you
also get the answer, with numbered sources.

## Related guides

- [Building agents](03-studio-building-agents.md)
- [Office files, email and documents](11-working-with-office-files-email-and-documents.md)
- [Cloud and business apps](12-cloud-and-business-apps.md)
- [Child agents](09-child-agents.md)
- [Business users: tasks and notifications](14-business-users.md)
- [Publishing to One CommandCenter](15-publishing-to-command-center.md)
