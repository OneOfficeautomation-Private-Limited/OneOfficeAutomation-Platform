# For business users: tasks, starting agents and notifications

**Audience:** people who work alongside agents but do not build them: approvers, clerks who fill in forms, and team
members who start agents themselves from One Chat.

## Contents

1. [How you meet agents in your daily work](#1-how-you-meet-agents-in-your-daily-work)
2. [The Task inbox](#2-the-task-inbox)
3. [Fill in a form task](#3-fill-in-a-form-task)
4. [Approve or reject](#4-approve-or-reject)
5. [Take a task, or give it back](#5-take-a-task-or-give-it-back)
6. [Notices](#6-notices)
7. [Suggest a process to automate](#7-suggest-a-process-to-automate)
8. [Use an app](#8-use-an-app)
9. [One CommandCenter on your phone](#9-one-commandcenter-on-your-phone)
10. [If it goes wrong](#10-if-it-goes-wrong)
11. [Related guides](#related-guides)

---

## 1. How you meet agents in your daily work

| Situation | Where you see it |
| --- | --- |
| A workflow needs information from you | A **Fill in** task in your **Task inbox** |
| A workflow needs your decision | An **Approve** task in your Task inbox |
| A workflow tells you something | A **Notice** in your Task inbox (and, for email addresses, an email) |
| You want to start an agent yourself | **One Chat** (under **AI**): ask for it in your own words. See [One Chat](16-one-chat.md) |
| An agent you started from One Chat finishes or fails | One Chat tells you in the conversation; for a failure, **Why did it fail?** explains it |
| An AI answer helped you, or did not | **Helpful** or **Not helpful** under the answer (see below) |

You need an account in One CommandCenter (ask your administrator). You see only what your role allows.

Your administrator can also have One CommandCenter e-mail you when a run you started fails (with the agent, the
reason and a link to the run).

### Say whether an AI answer helped

Under an answer written by AI (in One Chat, or "Why did this fail?" in a run's details) there are two small buttons:
**Helpful** (thumbs up) and **Not helpful** (thumbs down). Your choice is kept at once; a box then lets you add a
comment, for example what was wrong, and **Send comment** adds it. Choosing again changes your first choice.

Your administrators see the totals and the comments per agent, which helps them improve the agents and the answers.
Your question and the answer are kept with your feedback, with personal data such as e-mail addresses, phone numbers
and card numbers masked, for a year unless your administrator chose otherwise.

## 2. The Task inbox

1. Open One CommandCenter in your browser and sign in.
2. Choose **Task inbox** in the menu (under **Run**), or click the **Tasks waiting for you** tile on **Monitor > Overview > Status**.

**What you see:**

- the page title **Task inbox** and the line "Work that workflows assign to you or your role: forms to fill in,
  approvals and notices.";
- two tabs: **To do** and **Done**;
- a table with **Task** (title and description), **Kind** (**Fill in**, **Approve** or **Notice**), **Assigned to**,
  **Due** (marked **Overdue** in red when late) and **Created** (on **Done**: **Outcome**);
- **Search tasks**, and export of the list.

Tasks reach you when they are assigned to you (`user:…`) or to one of your roles or teams. If your administrator has
switched it on, a form or an approval given to you (or to your role) also arrives as an e-mail, at the address on your
account; tasks for everyone stay in the inbox only. The page refreshes itself every few seconds. When nothing is waiting it says "Nothing waiting for you. ✨".

Administrators also see a tick **Everyone's tasks** to look at all open tasks.

## 3. Fill in a form task

1. In **To do**, click a task of kind **Fill in**.
2. A window opens with the task title, its description, the due date ("Due …") and the form's fields. Required fields
   are marked *****; some fields may already hold a suggested value.
3. Fill in the fields. The form checks required fields, numbers (minimum and maximum), choices, dates and email
   addresses.
4. Optional: open **Workflow data** to see the details the workflow has gathered so far.
5. Click the form's button (usually **Submit**). The toast says "Done" and the task moves to **Done**.

Your answers go back to the workflow, which carries on with the next stage, for example an agent that books what you
entered.

## 4. Approve or reject

A task from a workflow shows a **stage bar** at the top: the workflow's stages in order, those before this task ticked
as done, this task's stage marked as current, and the rest still to come. You see where the request stands and what
happens after your part.


1. Click a task of kind **Approve**. **Workflow data** opens straight away so you can see what you are approving (for
   example the supplier, the amount and the invoice number).
2. Optionally type a **Comment** ("Comment (optional)"). It is kept with your decision.
3. Click **Approve** or **Reject**. The toast says "Done" or "Rejected".

What happens after a rejection was decided by whoever designed the workflow: it ends, carries on anyway, or goes back to
an earlier stage (for example back to the requester to correct the form). Every decision is recorded in Audit trail
with your name.

### Approve from e-mail, Teams or your phone

When your administrator allows it, you can approve without opening One CommandCenter:

- **E-mail (Outlook or any mail program):** the e-mail about a new approval has an **Approve** link and a **Reject**
  link. They are made for you alone, so do not forward the e-mail.
- **Teams:** an approval given only to you is posted in your team's channel with **Approve** and **Reject** buttons.
  Tasks for a group show **Open the task**.
- **Your phone:** open your account menu (top right), choose **Phone notifications** and press **Turn on**. In the free
  **ntfy** app, subscribe to the server and topic shown. New tasks then appear on your phone, and approvals come with
  **Approve** and **Reject** buttons. **Send a test** checks it works. **New topic** replaces your topic if the phone
  is lost (the old topic stops working), and **Turn off** stops the notifications.

Each link or button opens a page that shows what the request is and asks you to confirm, with room for a comment.
Nothing is decided until you press **Approve** or **Reject** on that page. A link stops working after the time your
administrator set, after the task is decided, and when the task is no longer yours.

## 5. Take a task, or give it back

When a task is assigned to a role, several people see it. To avoid two people doing the same work:

1. Open the task and click **Take it**. The toast says "It's yours: others no longer see it as open". In **Assigned to**
   the task now shows your name with "(working on it)".
2. If you cannot finish it, open it again and click **Give back**. It returns to everyone in the role.

You can also complete a task without taking it first.

### Forward a task, or have someone cover for you

- **Forward…** in a task gives it to another person or role. Give a reason; it is kept in the task's history.
- **While I am away** (above the list) sends your tasks to another person or a role for the days you choose. They see
  whose task it is, and you keep seeing it too. Press **End** to stop it early.

## 6. Notices

A **Notice** tells you that something happened, for example "Order PO-1001 approved". Open it and click
**Mark as read** to move it to **Done**.

When a workflow sends a notice to an email address instead of a user or role, it arrives as an ordinary email (once
email is set up in One CommandCenter).

### The bell, and choosing what you are told

The **bell** in the top bar lists your own notifications: runs that failed, alerts, and the notices you asked for with
**Notify me**. The number is what you have not read. **Needs attention** shows only the critical ones and errors, and
**Mark all as read** clears the number. Click a notification to open what it is about. You are only told about things
you may see.

To choose how you are told, open the bell and click the **cog** (**Notification settings**). Each line is one event,
with three ticks:

| Tick | What it does |
| --- | --- |
| **In the app** | The notification appears in the bell |
| **E-mail at once** | You also get an e-mail when it happens |
| **In the summary** | It is listed in your summary e-mail |

- **Summary e-mail** sets how often the summary comes: every day, every hour or off. It comes only when there is
  something to list.
- A change is saved at once. With all three ticks off, that event no longer reaches you.
- **Set by** says where a choice comes from: the default, everyone's setting, your role's, or your own. **Back to
  default** undoes your own choice. An event marked **Your administrator (locked)** cannot be changed.
- E-mails need an address in **My account**, and a mail account chosen by an administrator. The dialog says so when one
  of them is missing.

| Event | Who can be told |
| --- | --- |
| A run failed; a run has waited long for a runner; a schedule did not start | People who may see the agent |
| A runner stopped reporting; is back; stopped and was started again | People who manage runners |
| An alert was raised | People who see alerts, or the agent the alert is about |
| A license is about to expire | People who change Settings |
| A saved credential is about to expire | People who manage vault folders |
| Queue items are overdue | People who see the queue |
| A notice you asked for (Notify me) | Only you |

## 7. Suggest a process to automate

If part of your work is repetitive, suggest it.

1. Open **Build > Ideas** and press **Suggest an idea**.
2. Say **What should be automated**. If a similar idea exists it is shown while you type: vote for that one instead.
3. Describe **How it is done today**: the steps, the systems and what goes wrong.
4. Add the **Department**, **Who runs the process**, the **Cases a month**, the **Minutes each by hand** and **What it
   needs to start** (for example: period, company code). **Other benefits** takes money saved, errors today, compliance
   risk and the effect on customers.
5. Press **Suggest**.

**Follow it.** Pick a stage on the left to see its ideas, **All stages** for the board, or **Assigned to me** for what
waits for you. Open an idea to see who has it, since when, its planned and actual dates, its score and its history.

**Vote** for the ideas you would use; vote again to take a vote back. Add a **comment**, and write `@name` to tell
someone. Add **files** such as a process map or screenshots.

An idea goes through these stages, unless your administrator changed them:

| Stage | What happens |
| --- | --- |
| **Submitted**, **Assessing** | The automation team looks at it and gives it a score from 0 to 100 |
| **Approved**, **Building** | It is planned, then someone builds the agent |
| **SIT** | Testers check that the agent works with the systems it uses |
| **UAT** | The business owner checks that it does what the business needs, and signs it off |
| **Live** | It runs. Its page shows the hours saved in the last 30 days next to the hours expected |
| **Rejected**, **On hold**, **Withdrawn**, **Decommissioned** | It is closed, with the reason in its history |

You can change the process and its value yourself while your idea is in the first stage, and withdraw it with a reason
until it is approved. If you are named as an idea's **business owner**, see
[Test and sign off](05-operators-guide.md#test-and-sign-off) in the operator's guide.

## 8. Use an app

Your automation team may give you **apps**: simple pages with fields and buttons. Open **Run > My apps** to see those
shared with you.

- **All**, **Favourites** (mark an app with the star), **Recent** and **My submissions** are the views. Search by name,
  or choose a folder.
- Open an app, fill in its fields and press its button. A field marked `*` must be filled in first, and a message
  under a field says what is wrong with it.
- If you leave a form half filled in, what you typed is kept for when you come back.
- A button may start an agent or a workflow, send a document, save a record, add a work item for an agent, or answer a
  task. When it starts an agent, the app waits and shows what the agent gave back.

**My submissions** lists what you sent and what came of it: **Still running**, **Finished**, **Failed** or **Stopped**.
You can close the app and look here later.

You do not need the right to start agents yourself: the app acts on behalf of its owner, and the audit trail records
that you pressed the button. An app marked **not working: its owner is switched off** needs a new owner; ask the
person who made it.

## 9. One CommandCenter on your phone

One CommandCenter works as an app on phones and tablets. Open its address in the phone's browser (Chrome or Edge on
Android, Safari on iPhone and iPad), sign in, then:

- **Android**: the browser offers **Install app** (or ⋮ > **Add to Home screen**);
- **iPhone and iPad**: Share > **Add to Home Screen**.

The app opens full screen at your **Task inbox**, so you can approve, reject and fill in tasks; the menu (the narrow
column of icons on the left; **Expand menu** opens it) leads to **Apps** and, if you may, to starting agents. Pressing and holding the app's icon offers Task inbox
and Apps directly. On a phone the menu folds away once you pick a page.

The app needs One CommandCenter to be reachable over **https://** from the phone (on the company network, a VPN, or a
public address your administrator sets up). Nothing from One CommandCenter is kept on the phone; without a connection
the app says so. For notices on the phone when a task arrives, turn on **Phone notifications** (see
[Approve from e-mail, Teams or your phone](#approve-from-e-mail-teams-or-your-phone)) and ask your administrator
about approval links.

## 10. If it goes wrong

| What you see | What to do |
| --- | --- |
| The Task inbox is empty but you expected a task | Check **Done**, or ask whether the task was assigned to your user, role or team. Someone else may have taken it. |
| The form will not submit | A required field is empty or a value is not allowed (a number out of range, a bad date or email address). The message says which. |
| **Take it** fails | Someone else took the task a moment before you. Refresh the inbox. |
| One Chat doesn't offer an agent you expected | It offers only agents with a live production version that you may run. Ask the agent's owner, or see [One Chat](16-one-chat.md#8-if-it-goes-wrong). |

## Related guides

- [User guide overview](00-README.md)
- [One Chat](16-one-chat.md) (starting agents in your own words)
- [Publishing to One CommandCenter](15-publishing-to-command-center.md)
- [AI in agents](13-ai-in-agents.md) (validating extracted values)
- [Getting started](01-getting-started.md)
- [Operators guide](05-operators-guide.md)
