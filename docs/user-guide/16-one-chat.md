# One Chat: running agents in plain words

**Audience:** business users who start agents from chat, builders who make agents easy to reach in chat, and
administrators who set chat up.

## Contents

1. [What One Chat does](#1-what-one-chat-does)
2. [Use One Chat](#2-use-one-chat)
3. [What waits for your yes, and what needs approval](#3-what-waits-for-your-yes-and-what-needs-approval)
4. [Languages](#4-languages)
5. [For builders: make an agent easy to reach](#5-for-builders-make-an-agent-easy-to-reach)
6. [For administrators: set One Chat up](#6-for-administrators-set-one-chat-up)
7. [How chat understands requests: the three modes](#7-how-chat-understands-requests-the-three-modes)
8. [If it goes wrong](#8-if-it-goes-wrong)
9. [Related guides](#related-guides)

---

## 1. What One Chat does

One Chat is a page of One Command Center where you ask for an agent run in your own words, for example "post today's
invoices for Acme", or ask "what are my runs?".

- The run starts **as you**, with your permissions. You only reach agents your role may run.
- Anything that changes data shows you a summary first and waits for your **yes**.
- The chat tells you when the run finishes, with its results, or why it failed. A failed run's message has a **Why
  did it fail?** button (section 2).
- Every run started from chat shows in **Agent Runs** (source **chat**) and in the **One Audit trail**, like any
  other run.

## 2. Use One Chat

1. Open One Command Center and sign in.
2. Choose **One Chat** in the menu (under **AI**).
3. Type your request in the box ("For example: post today's invoices for Acme, or: what are my runs?") and press
   **Send**.

**What can happen next:**

| You see | What it means | What you do |
| --- | --- | --- |
| A question, for example "Which vendor should I process? (Acme, Globex)" | The agent needs a value you did not give | Answer it; you are asked for each missing value in turn |
| A summary ending in a yes/no question | Everything is known; nothing has run yet | Answer **yes** to start it, **no** to cancel |
| "Started … I'll tell you here when it finishes." | The run is on its way to a runner | Wait; the chat tells you when it ends |
| "I've asked for approval (task …)" | The agent is high-impact (R3) | Wait; someone else approves it in their Task inbox |
| "Sorry, I didn't understand that …", sometimes with an example | No agent you may run matched | Rephrase, or use the example shown |

Dates can be written as "today", "yesterday", "tomorrow" (or the same word in your console language, such as
"heute", "hier", "mañana"), "3 Nov", "Nov 3", "03/11/2026" (day first) or "2026-11-03". Amounts can use Indian
groupings and words ("1,12,000", "5 lakh", "2 crore", "10k"). "cancel" (or "stop") drops the current request while
you are being asked for values. A yes counts once: answering yes again does not start a second run, and a summary that waits more than
10 minutes expires.

**Why did it fail?** When a run you started from chat fails, its message has this button. Ask "why did my run fail?"
(or "my failed runs") for your five latest failed runs, each with its error code and its own button. The answer
opens under the message: what the error code means and what to do, from the error catalogue, and, when AI is switched
on and you have a model, a short explanation marked **AI-written**, made from the error and the run's last log lines
with personal data masked. The same answer is in the run's details in Agent activity. "My failed runs" belongs to
**Read runs and tasks**, like "what are my runs?".

**Helpful or not.** Under each answer of the assistant and under a "Why did it fail?" answer, **Helpful** (thumbs up)
and **Not helpful** (thumbs down) tell your administrators whether it helped; a box then takes an optional comment.
Your question and the answer are kept with it, personal data masked. Administrators see the figures under **Monitor >
AI agents** ([Administrator's guide, section 15](06-administrators-guide.md#15-ai-model-connections-prompt-skills-and-ai-governance)).

**New chat** starts a fresh conversation. Your chats are kept when the Command Center restarts, for as long as your
administrator set (8 hours unused, unless changed). **Your chats** lists the ones still kept, newest first; click one
to carry on with it.

**Remember.** When the administrator sets memory to **Across chats**, say "remember that my vendor is Acme" (or "merk
dir, dass ...", "souviens-toi que ...", "recuerda que ...", "... を覚えて") and One Chat keeps the note for you; the
AI modes then use it in every chat. You see and forget your notes in **My account › AI assistants**. Nobody else sees
them, and they go when your account is deleted.

## 3. What waits for your yes, and what needs approval

Each agent has a risk class, set by its builder:

| Risk | Meaning | What happens |
| --- | --- | --- |
| **R0** | Reads only (reports, look-ups) | Starts at once |
| **R1**, **R2** | Changes data | A summary waits for your yes. Agents without a risk class are treated as R2 |
| **R3** | High impact (payments, deletions) | After your yes, an **Approve** task goes to the approvers. The run starts, as you, only when someone **else** approves. You are told in the chat either way, with the approver's comment |

Nobody can approve their own request, administrators included.

**The question as a card.** A request that waits for your yes shows as a card: what will be done, whether it can be
undone, when the question ends (10 minutes), and **Yes** / **No**. When the card asks only because of a setting, it
says so, for example "Asked first: Run agents is set to Ask first". A request waiting for someone else's approval shows
as a **Waiting for approval** card.

### Administration from One Chat

When an administrator switches them on (section 6), people can also look things up and make changes in plain words,
as far as their own role allows in the console:

| You say, for example | What it does | Risk | Needs |
| --- | --- | --- | --- |
| "who is disabled?", "list the admins" | **People**: role, enabled, last sign-in | R0 | Manage users |
| "which runners are offline?" | **Runners**: online, offline or switched off, and what they run | R0 | View runners |
| "what failed today?" | **Failed runs** in the last 24 hours, with the reason | R0 | View runs |
| "which schedules are paused?" | **Schedules**: on or paused, next run | R0 | View schedules |
| "how many items are waiting?" | **Work queues**: waiting, being worked on, failed | R0 | View work queues |
| "disable jsmith", "enable jsmith" | **Disable** or **enable a person** | R2 | Manage users |
| "pause Month end", "resume Month end" | **Pause** or **resume a schedule** | R2 | Manage schedules |
| "stop run run_42" | **Stop a run** | R2 | Stop runs |
| "switch off runner PC-8", "switch on runner PC-8" | **Switch a runner off** or **on** | R2 | Manage runners |
| "delete jsmith" | **Delete a person** | R3 | Manage users |

A look-up answers at once with a short sentence and a table (the first 20 rows) and **Open the page** for the rest. A
change waits for your yes; deleting a person also needs someone else's approval. Each change is made by One
CommandCenter itself, with the same checks and the same Audit trail entry as the console page, plus a `chat.tool`
entry. People, schedules, runners and runs are offered by name, so "disable jsmith" works even in rules-only mode.
Nobody can disable or delete themselves from chat.

## 4. Languages

One Chat answers in the language of your console (English, German, French, Spanish or Japanese; change it at the
top of the console). Yes and no work in every one of them ("ja", "oui", "sí", "はい", "nein", "non", "いいえ" …).
Agent names, codes and values are never translated.

## 5. For builders: make an agent easy to reach

Without anything extra, One Chat knows an agent's name, description and input variables. Add a `chat` block to the
flow (OOA Flow v1) to make it easier to reach and to set its risk class:

```json
"chat": {
  "risk": "R2",
  "examples": ["post today's invoices for Acme", "process vendor invoices"],
  "aliases": ["AP run"],
  "not_for": ["issue a credit note"],
  "prompts": {"vendor": "Which vendor should I process?"}
}
```

| Field | What it does |
| --- | --- |
| `risk` | R0, R1, R2 or R3 (see [section 3](#3-what-waits-for-your-yes-and-what-needs-approval)). Default R2 |
| `examples` | Things people say to ask for it. The rules mode matches requests against these, so give a few real ones |
| `aliases` | Short names that always mean this agent |
| `not_for` | Requests that sound similar but belong elsewhere; they keep the agent from being picked |
| `prompts` | The question to ask for a missing input, by input variable name |

Good practice:

- Write a clear **description**: the AI modes read it to choose the agent.
- Give each input a **description** and, where the values are fixed, a list of allowed values: chat shows them as
  choices and refuses anything else. Inputs with a default are not asked for.
- Credential inputs are never asked for in chat.
- `ooa validate FILE` checks the block. Agents written before this field may keep it under `ui.chat`; it still works.

## 6. For administrators: set One Chat up

Open **Settings › AI assistants**, tab **One Chat**. The tab has its own **Save One Chat**; the other tabs are
**Studio assistant** (see [AI in agents](13-ai-in-agents.md#9-the-studio-assistant)) and **Outside assistants (MCP)**.

**Engine**

| Setting | What it does |
| --- | --- |
| **Chat engine** | **Built in** (the default) or **OneChat service**, a separate service installed beside One CommandCenter. With the service, messages, chats and remembered notes go to it, and it acts only through One CommandCenter, as the person, under every setting on this tab |
| **OneChat address** | Empty: `OOA_ONECHAT_URL`, then `http://127.0.0.1:8086` |
| **Service token** | A vault reference to the token OneChat and One CommandCenter share. Empty: `OOA_ONECHAT_TOKEN` |
| **When OneChat is not available** | **Built-in engine answers** (the default): the built-in engine answers, and the answer carries a note saying so. **Show the error**: One Chat says what is wrong and nothing answers |
| **Pause OneChat after 3 failures** | After three failures in a row, OneChat isn't asked for this long (300 seconds by default) |

The line under the tab's note shows the engine in use and the service's state: **Works with this release**, **Newer,
same contract**, **Too old**, **Other contract**, **Not answering** or **Not set up**. **Check again** asks the
service at once, and ends a pause. When the service is chosen but not working, the built-in engine answers, and each
answer carries a note saying so. The line shows **answering now: built in**, and a pause if there is one. With
**Show the error**, One Chat says what is wrong and runs nothing instead.

Whichever engine answers, One CommandCenter decides what waits for a yes or an approval (section 3), checks each yes
itself (the same person and chat, the same inputs, within 10 minutes, once), and records every run and change in the
Audit trail. The service hears when a run it started ends and when an approval is decided. It may put notices in a
person's own Task inbox, at most 30 an hour.

**Model and behaviour**

| Setting | What it does |
| --- | --- |
| **How chat understands requests** | **Rules only (no AI model)**, **Rules first, the AI model when unsure** or **AI model**. See [section 7](#7-how-chat-understands-requests-the-three-modes) |
| **A different mode for some roles** | One `role=mode` per line, for example `bot_runner=deterministic` and `admin=hybrid`. A person's main role decides; anyone not listed gets the mode above. Unknown roles and modes are refused when you save |
| **Model** | The One Model Connection the AI modes use. Empty = the person's first allowed connection. Its masking and budget apply |
| **Models people may choose** | Other connections people may pick for themselves (below). None ticked: everyone uses the model above |
| **Creativity** | 0 to 1; 0.2 by default. Low values suit business work |
| **Longest answer** | 100 to 8,000 tokens; 2,048 by default |
| **Answer language** | Empty: the person's console language (or the one they chose). A language here is used for everyone |

**Instructions and skills**

| Setting | What it does |
| --- | --- |
| **Company instructions** | Rules the model gets before every request in the AI modes, like a project's instructions (up to 2,000 characters) |
| **Prompt skills it may use** | Shared Prompt skills whose text the model also gets |
| **People may add their own instructions** | On: people add theirs in My account; they come after the company's and never replace them |

**Tools and permissions** (each **Always**, **Ask first** or **Never**)

| Tool group | Default | What it covers |
| --- | --- | --- |
| **Read runs and tasks** | Always | "What are my runs?", "Why did my run fail?" |
| **Run agents** | Always | Agents the person may run, with each agent's risk rules |
| **Administration: look up** | Never | People, runners, failed runs, schedules, work queues |
| **Administration: changes** | Never | Disable or enable a person, pause or resume a schedule, stop a run, switch a runner off or on |
| **Administration: high impact** | Never | Delete a person |

**Always** means allowed, with the tool's own rules (an R2 change still waits for a yes). **Ask first** makes even an R0
tool wait for a yes. **Never** takes the group out of One Chat: it is not offered, and refused if asked for anyway.
Settings only ever make a tool stricter.

**Memory, limits and privacy**

| Setting | What it does |
| --- | --- |
| **Memory** | **This chat only** (the default): the AI model sees the current chat. **Off**: only the current message. **Across chats**: also the notes each person asked it to remember (up to 50 each) |
| **Keep chats for** | How long an unused chat is kept, from 1 hour to 90 days; 8 hours by default |
| **Tokens per person** | The most tokens one person may use in the AI modes each month, in thousands; 0 (the default) leaves only the Model Connection's own budget. Past it, the chat says so instead of calling the model |
| **Wait for an answer** | 10 to 300 seconds; 90 by default |
| **Mask personal data before the model** | On by default: names, e-mail addresses, phone and card numbers are hidden from the model and put back in the answer |

**Runs and approvals**

| Setting | What it does |
| --- | --- |
| **Runner or runner pool id** | Where chat runs go. Empty = any online runner |
| **Who approves high-impact (R3) requests** | `user:name` and `role:name` entries. Default `role:admin`. Never the person who asked |

People need the **chat.use** permission to see **One Chat**, and permission to run an agent to start it from chat.

### Each person's own choices

In **My account › AI assistants** (the account icon, then **My account**), each person chooses, for One Chat and for
Studio's assistant, within what the administrator allows:

- **My model**: one of the **Models people may choose**, or the company's default;
- **Answer language**: unless the administrator has set one;
- **My own instructions**: shown under the company instructions, and added after them, while the administrator allows
  them;
- **Always ask me before an agent runs or something changes** (One Chat): even agents that would start at once wait
  for your yes. It only makes things stricter; a group set to **Never** stays off;
- **Memory** (One Chat): the notes One Chat remembers for you, each with **Forget**, and **Forget everything**.

Saving is recorded in the Audit trail (that the instructions changed, not their text). When someone's account is
deleted, their choices go too.

## 7. How chat understands requests: the three modes

| Mode | How it decides | Cost and data | Good for |
| --- | --- | --- | --- |
| Rules only | Matches the request against each agent's examples, aliases and name; reads values (enumerations, dates, numbers) from the words | No model, nothing leaves the Command Center | Most teams; clear, repeatable requests |
| Rules first, the AI model when unsure | Rules mode first; only requests it cannot place go to the model | Model calls only for the unclear requests | Mixed wording, keeping cost down |
| AI model | The model chooses the agent and its inputs from the descriptions | Every request is a model call; only the person's words and agent descriptions are sent | Free wording, many agents |

In every mode the model only **proposes**. The same rules decide what runs: your permissions, the yes for R1 to R3,
the approval for R3, and the check of every input. An agent the model names that you may not run is refused, and
inputs the agent does not declare are dropped.

## 8. If it goes wrong

| Message | Cause | What to do |
| --- | --- | --- |
| "No runner is online to run … right now" | The chat runner or pool is offline | An operator checks the runners, or the **Runner or runner pool id** setting |
| "Sorry, I didn't understand that …" | No agent you may run matched | Use the example shown; builders can add `examples` and `aliases` |
| "I couldn't get an answer from the AI model …" | The model connection failed or is not set | An administrator checks the connection, or sets the role to rules mode |
| "That confirmation expired …" | The yes came more than 10 minutes after the summary | Ask again |
| An R3 request never starts | Nobody has approved it yet | Ask an approver to look at their **Task inbox** |
| "The OneChat service is not available just now, so the built-in assistant answered" | OneChat is stopped, unreachable, failing, paused or the wrong version | Nothing for people to do. An operator checks OneChat; the status line in Settings says why |
| "The OneChat service at … is not answering" | As above, with **When OneChat is not available** set to **Show the error** | An operator starts OneChat or checks **OneChat address**; an administrator can choose **Built in** meanwhile |
| "OneChat … is older than …" | The OneChat installed is older than this release needs | Upgrade OneChat first, then the platform |

## Related guides

- [14 Business users](14-business-users.md): the Task inbox, where R3 approvals arrive
- [06 Administrator's guide](06-administrators-guide.md): roles, settings and AI governance
- [13 AI in agents](13-ai-in-agents.md): One Model connections
- [15 Publishing to the Command Center](15-publishing-to-command-center.md): check-in and the live version
