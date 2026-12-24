# Running and debugging agents in OneAgentStudio

**Audience:** agent builders who want to test their agents in Studio, follow a run step by step, find out why a step
fails, and fix it quickly.

## Contents

1. [Before you run: Validate and Problems](#1-before-you-run-validate-and-problems)
2. [Run an agent with inputs](#2-run-an-agent-with-inputs)
3. [Follow the run: Output panel and Run window](#3-follow-the-run-output-panel-and-run-window)
4. [Pause, resume and stop](#4-pause-resume-and-stop)
5. [Read the result, the log and the variables](#5-read-the-result-the-log-and-the-variables)
6. [Debug with breakpoints](#6-debug-with-breakpoints)
7. [Step into, over and out](#7-step-into-over-and-out)
8. [Change variables, Evaluate and Watch while stopped](#8-change-variables-evaluate-and-watch-while-stopped)
9. [Run from here, Run this step only and Run to here](#9-run-from-here-run-this-step-only-and-run-to-here)
10. [Local triggers](#10-local-triggers)
11. [If it goes wrong](#11-if-it-goes-wrong)
12. [Fix what you found: compare, code, snippets and renamed inputs](#12-fix-what-you-found-compare-code-snippets-and-renamed-inputs)
13. [Related guides](#related-guides)

---

## 1. Before you run: Validate and Problems

Studio checks the agent in the background half a second after each change. You see the result in three places:

- the canvas toolbar: "12 steps · 2 problems";
- a red **!n** badge on each step with problems;
- the **Problems** tab of the Output panel, with a count.

To check on demand, click **Validate** in the top bar. The Output panel opens on **Problems** and the toast says
"No problems found" or "n problem(s) found".

Each problem shows the step id in brackets (click it to jump to the step), the message, and often a **Fix:** line with a
suggestion. Problems that are not about one step show `[bot]` or a path.

> **Tip:** An agent with problems can be saved, but it cannot be run. Run refuses it with "n problem(s): fix them before
> running" and opens the Problems tab.

> **Tip:** A selected step shows its required settings that are still empty right on the step, under its name. Type
> the value and press Enter; for a file, a table or a password, **Set in Details** opens the field in the Details panel.

**Code analysis**: **Check now** in the Problems tab also checks the agent against your company's code rules, for
example "a Catch block that does nothing" or "the agent has no description".

- Signed in to One CommandCenter, it uses the code analysis policy of the folder the agent is checked in to, so you see
  now what check-in would report. The tab says "Rules:" and the policy's name.
- Not signed in, it uses the built-in rules and says "Default rules: not signed in".

Each problem is marked **ERROR**, **WARNING** or **NOTE**. Problems found by a rule show the rule's name (for example
**Empty catch**); click it to read what the rule checks. Above the list are the counts per severity, a **severity** list,
a **rule** list and a search box to narrow the list. The status bar counts errors and warnings apart, for example
"1 error, 2 warnings".

## 2. Run an agent with inputs

1. Open the agent.
2. In the Output panel, open the **Run** tab. On the left, under **Inputs**, there is one field per input variable, with its
   type and description. Required inputs are marked *****.
   - Leave a field empty to use the variable's default (shown as "default: …").
   - A variable with allowed values shows a drop-down.
   - A **Credential** input takes a vault reference, `folder/credential/attribute`, never the secret itself.
   - Lists, dictionaries and tables have their own editors.
   - A **File** input has **Browse…** on its right to choose the file on this computer. In One CommandCenter (Run and
     schedules), **Browse…** lists the files the agent takes with it, since the agent runs on a runner; any other
     path is typed as the runner sees it.
3. Click **Run agent** in the dock, or **Run** in the top bar.

**What you see:**

- **Run** and **Debug** are greyed out while the run lasts, and a thin progress bar runs under the dock heading.
- The step that is running is highlighted on the canvas, and the canvas scrolls to keep it in view. Finished steps are
  marked done; a failed step is marked as failed.
- The **Run window** appears (section 3).
- At the end, a toast: "Run success in 1234 ms" (red when it did not succeed).

> **Tip:** Studio can run up to four runs at once. A run started in Studio may last up to an hour (a debug run, a day).

> **Tip:** To see more steps while you follow a run, choose **More (⋯) > Step list > Compact** in the steps toolbar, or
> press **Ctrl+Alt+D**. The rows get smaller; nothing else changes. Studio remembers your choice in this browser.
> Each step shows its main settings as small labels (name, then value), and each If, Loop or Try ends with an
> **End If**, **End Loop** or **End Try** line, so you can see where a block stops while the run moves through it.

## 3. Follow the run: Output panel and Run window

### 3.1 The Output panel

While the run lasts, the right side of the **Run** tab shows:

- the state (**Starting**, **Running**, **Paused**), the seconds so far and "n of m steps";
- a progress bar;
- **Now:** the action that is running, with its step id (click it to select the step);
- **Pause** / **Resume** and **Stop**;
- **Live log**: the last eight events.

With the dock set to **Mini bar**, the bar shows the same in one line, with **Pause**, **Stop** and **Expand**.

The dock's **Timing** tab shows how long each step took in the run, the slowest first:

| Column | Shows |
| --- | --- |
| **Step** | The step's line and name. Click it to go to the step. |
| **Runs** | How many times the step finished (a step in a loop runs many times). |
| **Total** | All its runs together. The table is sorted by this column. |
| **Average** | Total divided by runs. |

A step that failed has no time. Use the tab to find the slow part of an agent before you change it.

### 3.2 The Run window

The floating **Run window** stays on top of the canvas:

- a coloured dot, the agent name, the state and "finished/total";
- the elapsed time and a progress bar;
- **Line n** and the name of the current step (click it to show the step), its note, and the window it works in;
- buttons: **Pause** / **Resume** and **Stop**; when the debugger has stopped: **Continue**, **Step**, **Step into** and
  **Stop**;
- **–** minimises it to its title bar; drag the title bar to move it. Studio remembers where you put it.

After the run it stays with the result (**Finished**, **Failed** or **Stopped**, and the error) until you click **Close**
(✕) or start the next run.

On Windows, a small **run window** also appears on the desktop, at the bottom right, on top of the applications your
agent brings to the front, so you can watch the agent while it works in other programs. It never takes the keyboard
from them. It is not shown for debug runs.

- Choose it with the small arrow (▾) on the right of **Run**: **Hidden**, **Small** (the agent and a progress bar),
  **Medium** (also the line being run and the time) or **Large** (also the last lines of the run). Your choice is kept
  for the next runs.
- **Pause**/**Resume** and **Stop** work as in the Output panel. **–** minimises it to a small tab at the screen edge
  (the agent, its state and the lines done); click the tab to open it again.
- When the run ends it says **Finished**, **Failed** or **Stopped**. A failed run gets a red edge, shows the error, and
  opens again if it was minimised. The window closes a few seconds later.

Runs that One CommandCenter starts on a runner show the same window on the runner's screen, as its administrator sets
it (see the Administrators guide, Settings > Runners > Run window).

## 4. Pause, resume and stop

- **Pause** waits for the current step to finish, then holds the run ("Pausing after the current step").
- **Resume** carries on.
- **Stop** ends the run ("Stopping the run"). **Finally** sections still run. The result is **stopped**.

An agent can also pause itself with the **Pause agent** action, for example to let you check something; resume it from
Studio (or One CommandCenter) or let its timeout expire.

## 5. Read the result, the log and the variables

When the run ends:

- **Run** tab, right side: the status (**success**, **failed** or **stopped**), the time and the number of steps run.
  When it failed, a red box shows the **error code** and message, "At step s7" (click to go there) and a **Fix:** line.
  Below, **Outputs** shows the output variables as JSON.
- **Run log** tab: every event with the time since the start ("+250ms"): run started, each step done with its duration,
  **FAILED** lines with code and message, **retry** lines, variables set (`name = value`), **log** lines from
  *Log message* steps, and run finished. Click a step id to jump to it.
- **Variables** tab: a table of each variable's **Last value**, plus **Outputs**. Credentials and private variables
  always show as `****` (a private value is also hidden inside other text, such as a log line).
- The step that failed stays marked on the canvas.
- When the agent has **On error** steps (guide 03, section 9.4), the output shows **On error started** after the
  failed step, the On error steps as they run, then **On error finished**. With **Fail the run** the result still shows
  the original error; with **Succeed with a warning** the run finishes and the log names the error that was handled.
  Breakpoints on On error steps stop there as on any step.

> **Tip:** Use **Log message** steps (with `${…}` text) to write what the agent is doing; they appear in the Run log here
> and in One CommandCenter's run details. **Add log fields** (Log toolkit) attaches values such as the invoice number or
> customer to every following log line, shown as `[invoice=INV-7, customer=Acme]` and searchable in Agent activity,
> until **Remove log fields**.

## 6. Debug with breakpoints

A **breakpoint** stops the run just before a step, so you can look at the variables.

**Set breakpoints:**

- click a step's **line number** (it gets a breakpoint mark), or
- select the step and press **F9**, or
- choose **Breakpoint** in the step menu (**Remove breakpoint** when it has one).

The mark appears on the line number at once. Breakpoints are saved with the agent.

**Breakpoint options**: choose **Edit breakpoint…** in the step menu, or open the **Breakpoints** tab of the Output
panel, which lists every breakpoint:

- **On**: untick to keep the breakpoint but skip it. Its mark becomes a hollow circle.
- **Condition**: stop only when it is true, for example `$total > 1000`. If the condition has an error, the run stops
  there and says why. The mark shows "?".
- **Stop on hit**: stop only the Nth time the step is reached (for example the 3rd time round a loop).
- **Log message**: write a line to the run log instead of stopping, with values filled in (`Row $n$ of $count$`).
  Passwords and private values show as `****`. The mark is a diamond.

**Switch all off** and **Remove all** are at the top of the Breakpoints tab. Click a step's name there to go to it.

**Start debugging:**

1. Fill in the inputs in the Run tab, if any.
2. Click **Debug** in the top bar.
   - With breakpoints: "Debugging: the run stops at n breakpoint(s)."
   - Without breakpoints: "Debugging: the run stops before the first step."
3. When the run stops, the step is highlighted as paused, the canvas scrolls to it, and the Output panel shows the
   **debugger panel**:
   - **At breakpoint** or **Paused**, and "Before <action> [step id]";
   - when the stop is inside a child agent: "in child agent <id>";
   - the buttons **Continue**, **Step over**, **Step into**, **Step out** and **Stop**;
   - **Call stack**: the agent at the top, then the agents that called it;
   - **Variables (edit and press Set)**.

You can add or clear breakpoints while debugging; the run picks up the change.

**Find your way in a long agent:** the thin strip at the right of the step list marks each breakpoint (dark red),
each problem (red), each block (grey) and the step the run is at (blue). A breakpoint looks like its mark on the line:
hollow when switched off, with a white dot when it has a condition or a hit count, a diamond for a log message. Point
at a mark to read what it is; click it to go to that line. To zoom the
steps, use the zoom box in the steps toolbar or press **Ctrl+=**, **Ctrl+-** and **Ctrl+0** while you work in the
steps; in the Flow view, **Fit** makes the diagram fit the width.

**Debug settings**: click **▾** beside **Debug**. They are kept for your next debug runs; Run ignores them.

- **Slow step**: Off, 0.5 s, 1 s or 2 s. The run waits that long before each step, so you can follow it on screen.
- **Highlight UI targets**: before a step clicks or types in a web page or a desktop application, the element is
  outlined for a moment, so you can see which one the step found.
- **Break when a step fails**: the run stops at the step that failed, before Catch or "continue on error" deals with
  it. The debugger panel says "step failed" with the error code and message. Look at the values, then press
  **Continue**: the error is handled as usual. The run stops once for each error, at the step where it happened: not
  again at the If, Loop or Try around it, and, for an error inside a child agent, at the child's step only.

The ▾ button's name lists the settings that are on.

## 7. Step into, over and out

| Button | Key | What it does |
| --- | --- | --- |
| **Continue** | F5 | Runs on to the next breakpoint, or to the end. |
| **Step over** (Run window: **Step**) | F10 | Runs the current step (a whole block, or a whole child agent) and stops before the next one. |
| **Step into** | F11 | Goes into the block or child agent and stops at its first step. |
| **Step out** | Shift+F11 | Finishes the current block or child agent and stops after it. The Run window has no button for it; use the dock or the key. |
| **Stop** | | Ends the run. |

## 8. Change variables, Evaluate and Watch while stopped

In the Output panel's **Debug values** tab:

1. Click **Change** on a variable's row.
2. Type the new value. Text is taken as typed for String variables; other types take JSON (`42`, `true`, `["a"]`).
3. Press **Set** (or Enter). Continue or step; the agent goes on with the new value.

Credential variables, and values shown as `****`, cannot be changed.

**Evaluate**: type an expression in the box at the top of **Debug values**, such as `$total * 2` or `$rows[0].name`,
and press Enter. The result shows below the box. Evaluating changes nothing: expressions cannot assign values or run
commands. Private variables, and values that hold a password or another secret, show as `****`; an expression that
gives a credential is refused. **Add to Watch** keeps the expression.

**Watch** tab: the expressions you watch, worked out again each time the run stops. Add one in the box at the top;
use the arrows to move a row and the cross to remove it. The list is kept in this browser, for each agent.

## 9. Run from here, Run this step only and Run to here

These entries of the step menu save time when you work on one part of a long agent.

| Menu entry | What runs |
| --- | --- |
| **Run from here** | This step and everything after it. The steps before it are skipped. |
| **Run from here with default values** | The same, but variables start from their defaults instead of earlier values. |
| **Run this step only** | Just this step (for a block: everything inside it), then the run ends successfully. |
| **Run to here** | The whole agent as **Debug** does, from the first step; it stops once, just before this step. |

**Where the variables come from.** Skipped steps never set their variables. So that the step has realistic values to work
with, Studio remembers each agent's last run in Studio:

- If that run reached this step, variables start with **the values they had at this step**. Toast: "Variables start with
  the values the last run had at this step".
- If it ended before reaching the step, they start with **the values it ended with**. Toast: "Variables start with the
  values the last run ended with (it did not reach this step)".
- If there was no earlier run (or you chose **…with default values**), they keep their inputs and defaults.

Credentials and secret values are never remembered.

**How blocks behave.** When the start step is inside a block, the block is entered without being judged: an If's
condition is not checked, a Loop does one pass without setting its item or counter, and a Try keeps its Catch and
Finally. Then the run carries on normally.

> **Tip:** A typical loop for fixing a failing step: run the whole agent once, change the step, then **Run this step
> only** on it. It starts with the values the last run had there, so you see the effect at once.

**Run to here** is a breakpoint for one run only. It is not added to the agent's breakpoints: it goes as soon as the run
stops there, or when the run ends without reaching the step. Breakpoints you set (F9) still stop the run on the way.
When stopped, use **Continue**, **Step over** and the other debug buttons as usual (see [Step into, over and
out](#7-step-into-over-and-out)). It is not offered for a disabled step, which never runs.

The entries are greyed out while a run is going on ("A run is already in progress.").

## 10. Local triggers

Workspace triggers start the open agent automatically while Studio is running, for testing. They are on the
**Triggers** tab of the **Details** panel on the right:

1. Open the agent, then open **Details > Triggers**.
2. Under **New trigger**, choose **Start it**:
   - **On a schedule**: **Every (minutes)**, or **Or daily at** a time such as `08:30`;
   - **When a file arrives in a folder**: **Folder** and **Files** (for example `*.pdf`);
   - **When a web address is called (webhook)**: Studio shows the secret once. Callers POST to `/api/hooks/<id>` with
     the secret in the header `X-OOA-Secret`.
3. Click **Add trigger**.
4. Each trigger's **⋯** menu has **Run now** (test it), **Switch off** / **Switch on** and **Delete…** (asks first).

**When a trigger cannot work.** If its agent or folder is gone, the trigger stays in the list, does not start anything,
and says why. The other triggers go on. It works again by itself, within about 20 seconds, when the agent or folder is
back.

- Rename or move an agent or folder in Studio, and its triggers follow.
- Before you delete an agent or folder, Studio lists the triggers that start it.
- If the agent of a trigger is gone, open any other agent: under **Triggers of other agents that do not work**, its **⋯**
  menu has **Start this agent instead** and **Delete…**.

The triggers are kept in `triggers.json` in the workspace. If someone edits that file by hand and it cannot be read,
Studio keeps a copy named `triggers-unreadable-….json` before it writes a new one.

### Triggers in the Actions panel

The triggers that can start an agent are listed beside its actions: the **Actions** panel on the left has a
**Triggers** group (search for `trigger` to find it). It has three parts:

| Part | What a click does |
| --- | --- |
| **In this workspace** (On a schedule, When a file arrives in a folder, When a web address is called) | Opens **Details > Triggers** with that kind already chosen, to add a workspace trigger as above |
| **One CommandCenter: on the runner (after check-in)** (file and folder events, windows, processes, services, hotkeys) | Opens One CommandCenter's **Create trigger** in a new tab, with this agent and that event filled in |
| **One CommandCenter: on One CommandCenter (after check-in)** (new e-mail, ServiceNow records, the universal poller, webhooks) | The same |

One CommandCenter's triggers start the agent's checked-in live version on a runner, so check the agent in first (see
[Publishing to One CommandCenter](15-publishing-to-command-center.md)). Studio must be connected to One CommandCenter;
if it is not, the toast says so. Triggers for production belong in One CommandCenter
([05 Operator's guide](05-operators-guide.md#6-triggers)).

## 11. If it goes wrong

| What you see | Cause and fix |
| --- | --- |
| The run does not start; "FLOW.INVALID: n problem(s): fix them before running" | Open **Problems**, fix each one. |
| "Four runs are already in progress" | Wait for a run to finish or stop one. |
| "A run is already in progress." | Run from here and Run this step only wait until the current run ends. |
| "VAULT.NOT_FOUND: Credential '…' not found" | For local runs set the environment variable named in the fix (`OOA_SECRET_…`) before starting ONEOFFICEAUTOMATION, or run from One CommandCenter. |
| The run window shows **Failed** with a code | Read the code, message and **Fix:** line; click the step id. Check the Run log for the lines before the failure. |
| A step waits and then fails with a timeout | The element, window or file did not appear in time. Raise **Timeout (seconds)** or the action's wait, or add a **Wait for …** step. |
| "Unknown or expired run" | Studio forgets finished runs after ten minutes, or the server was restarted. Run again. |
| Run from here gives unexpected values | They come from the last run; use **Run from here with default values**, or run the whole agent once. |
| The debugger does not stop at a breakpoint | The step is disabled, or not reached (inside an If branch that is not taken). Check the line number has the breakpoint mark. |

## 12. Fix what you found: compare, code, snippets and renamed inputs

These tools help once a run has shown you what is wrong.

**Compare versions.** When an agent that used to work now fails, look at what changed. In the **Public** tab, open
the agent's **⋮** menu and choose **Versions**:

- tick two versions and click **Compare**, or
- with a private copy, tick one version (or none, for the latest) and click **Compare with my copy**: your copy as it
  is in the editor, unsaved changes included.

The comparison goes step by step: steps **added**, **removed**, **moved** and **changed**, each changed setting with its
old and new value, then the variables and agent settings that changed. **Changes only** hides the steps that stayed the
same. With a private copy, click a changed step to open it in your copy. One CommandCenter's **Versions** tab has the
same **Compare**; **Show as text** there shows the file's lines instead.

**Code fields.** The code of the **Scripts** actions (Python, PowerShell, JavaScript, VBScript), **Run C# code**,
**Run VB.NET code** and **Run Python agent** is typed in a code editor, with colours for its language, line numbers,
bracket matching and folding. **Ctrl+F** searches, **Tab** indents and **Esc** leaves the editor. **Open larger** opens
a big editor over the page. Script files you open from the workspace use the same editor, which also colours SQL and
JSON.

**Snippets.** Steps you use again and again, such as a tested Try with logging, can be kept as a snippet:

1. Select the steps, then choose **Save as snippet…** in the step menu.
2. Give it a **Name** (letters, digits, spaces, `_` and `-`) and a **Description**, shown when you point at it.
3. Insert it from the **Snippets** tab of the **Actions** panel: a click adds its steps after the selected step. They
   get new ids, and variables they use that the agent does not have yet are added.

The tab lists **In this workspace** (kept in the workspace folder, `.ooa/snippets`, so people who share the folder
share them; **×** deletes one, after asking) and **Built in**: Try and log the error, Loop over Excel rows, Try again with a wait,
and Send a mail on failure.

**Renamed inputs and outputs.** When you rename an input or output variable of an agent that other agents run with
**Run agent**, Studio asks **Update the agents that use $old?** It lists each agent in the workspace that gives or
takes the old name, with the line and the change. Tick the ones to change and click **Change n agents**, or **Leave
them**. An agent open in a tab is changed there and not saved. Agents found only in One CommandCenter are listed but
not changed: check them out and change their Run agent steps, or they keep giving the old name.

## Related guides

- [Studio basics](02-studio-basics.md)
- [Building agents](03-studio-building-agents.md)
- [Child agents](09-child-agents.md)
- [Web and desktop automation](10-web-and-desktop-automation.md)
- [Publishing to One CommandCenter](15-publishing-to-command-center.md)
