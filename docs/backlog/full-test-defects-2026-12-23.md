# Full product test: defects

Plan: `full-test-plan-2026-12-23.md`. Tested version: master `9dfc72f9`, on a local installation, signed in as administrator.

## List 1: Part A, layer 1 (every page from outside)

Measured: 44 menu pages at 1920, 1366, 1280, 1024 and 390 pixels; text contrast and text size at 1366. 16 page views were
also looked at. Nothing was changed.

Not covered yet: Private agents, the editor, My account, sign-in, Help, Studio on its own (steps A1, A6, A7); other roles
than administrator; empty and very full lists (layer 2). Contrast was not measured on see-through or picture backgrounds.

### Defects

| # | Weight | Where | What a person sees | Cause |
| --- | --- | --- | --- | --- |
| L1-01 | High | Apps, every width above phone | The list and its filters are squeezed into 270 px; the rest of the page is empty | The page always keeps a column for the folder panel, but draws the panel only when an app is in a folder. The list then lands in the panel's column |
| L1-02 | High | App connections > Mail accounts | The table leaves 380 px empty on the right; at 1024 it is 366 px wide and needs a sideways scroll bar | The same mistake: room is kept for the details panel when no account is picked |
| L1-03 | High | All grouped pages, phone width | Some tabs are missing (Upcoming runs, Audit trail, Outside tools, Event subscriptions). They sit on a second row that is hidden behind a 1-row strip | The tab strip breaks into rows inside a box one row high |
| L1-04 | Medium | 11 lists at 1366: Agents, Document Automation, AI agents, AI governance, Triggers, Model connections, Task inbox, Schedules, Agent APIs, Templates, Runner machines | A sideways scroll bar; the last columns and the row menu are out of sight. Worst: AI agents (466 px), AI governance (412), Document Automation (392), Agents (306), Triggers (297) | Too many columns shown at first, and wide fixed columns |
| L1-05 | Medium | Agents and other folder trees | Long folder names push the number of agents out of sight, and there is no hint with the full name | The name does not shrink; the count is pushed over the edge |
| L1-06 | Medium | Dashboards at 1024 and below | The whole page scrolls sideways; Latest runs sticks out of its card | The table there has no scroll box of its own |
| L1-07 | Medium | Phone width: Agent activity, Schedules, Task inbox, My apps, Runner machines, Users, Audit trail, Model names, Licenses, Templates, Status, Dashboards | The page scrolls sideways | Buttons on one line that does not break; Model names has a table without a scroll box; Templates has a long address that does not break |
| L1-08 | Medium | Status and Dashboards | Labels of the figures are cut without a hint: "Average successful run time" already at 1366, nearly all on a phone ("Ope", "Com", "Faile") | Fixed number of figures per row |
| L1-09 | Low | Every list with agents | The agent's name stands about 5 px higher than its icon, so rows look crooked | The icon and the name are lined up differently |
| L1-10 | Low | Agents, Task inbox, AI governance at 1366 | One or two filters drop to a second line although there is free room beside them | The right-hand tools take their room first |
| L1-11 | Low | AI governance | Purpose shows `studio_assistant` and Model shows `openai_compatible/...`: inside names, not words | The stored value is shown as it is |
| L1-12 | Low | Whole product | Dates are written in several ways: "11/26/2026, 1:03:35 AM", "Dec 22 09:07 AM", "Nov 29, 8:1..", "25 days ago" | About 20 different ways of writing dates in the code instead of one |
| L1-13 | Low | Apps | Two lines close together under the title | The heading and the list body each draw one |
| L1-14 | Low | Document Automation | The line under the title starts with a loose dot because Help is missing there | The dot is drawn without the link before it |
| L1-15 | Low | AI governance | The path reads "AI governance > AI governance"; the figures end in a half-empty second row | Group and page have the same name; 8 figures in rows of 6 |
| L1-16 | Low | Licenses | "Licenses" in the menu, "licence" on the page; an extra empty column in the Seats table | Two spellings; an empty heading for the row menu |

### Fixed, 23 December

All 16. The new screens were measured on the same data at the same five widths with `docs/research/tools/measure-pages.js`
(it only opens pages; use it again after each round):

- No page scrolls sideways at any width, and no list is squeezed.
- At 1366 and 1920 every list fits. Below 1366 a wide table scrolls in its own box, with the row menu always in view.
- To fit 1366, minor columns show above 1440 pixels only: Triggers: Listens on, Times fired; Agent APIs: Waits
  up to; AI agents: AI steps, Tokens, Feedback; AI governance: Tools used, Fingerprint. Their
  values stay in the details or in Export CSV. Document Automation shows Today and Rejected per process above 1500 pixels.
- L1-12: lists write times one way ("Dec 22, 9:07 AM", the year only when it is another one), in the person's own language
  and clock, from one place in the code. Audit records keep the seconds.
- L1-16: "license" is the one spelling on screens and in the user and functional guides. Stored names keep theirs.

### For the owner to decide

| # | Where | What | Choice |
| --- | --- | --- | --- |
| L1-D1 | Templates | "The store's template catalogue cannot be reached (HTTP 401)": the store has asked for a sign-in since 11 December, so no installation can read its catalogue | Make only the catalogue file public, or leave the store closed and hide the message until it opens |

### In order

No failed request on any page. No page stuck on Loading. No `undefined` or `NaN`. No button or field without a name.
No text paler than the accessibility rule allows. All 44 pages fit at 1920 except Apps and long folder names.

## List 2: layers 2 and 3 (every tab, window and menu)

`deepPages()` of `docs/research/tools/measure-pages.js` opened, at 1366 pixels and as administrator, every tab and in it
the buttons, the menu of the first rows and the first row, on the 44 pages: about 45 tabs, 560 windows and 40 menus. The
server in front refused every change, so nothing was saved. My account and Notifications were looked at by hand.

Not covered: the editor and Studio on its own (they save when they open a file: test server), phone width, windows that
first need a filled form, what a window does after Save (layer 4), other roles, empty and very full lists.

| # | Weight | Where | What a person saw | Fixed by |
| --- | --- | --- | --- | --- |
| L2-01 | High | A trigger's window | No tabs: an empty strip, so History and Waiting to start could not be opened | A tab strip never folds below one row, in any window |
| L2-02 | Medium | Agent activity > Completed, Business > Value | Sideways scroll; the error message or the money out of sight | Activity: End time and Healed start hidden on a laptop (Columns shows them). Value: minor columns above 1440 pixels |
| L2-03 | Low | Business, AI governance, Operations | Cards stood 20 pixels further in than the figures above them; "11-26" as a date; a gap before a full stop | One edge, dates as everywhere, sentences as sentences |
| L2-04 | Low | Agents > Public | Type column pushed others out of sight | Starts hidden on a laptop (the icon says it; Columns shows it) |
| L2-05 | Medium | Agents > Private | "New" as a wide white box without a border | The editor's status bar used the same style name |
| L3-01 | Medium | 22 details panels (user, role, credential, run, audit record...) | With the keyboard, one started again at the top of the page after opening a row | The panel takes the keyboard when it opens |
| L3-02 | Medium | Edit windows whose name is locked (model connection, shared value) | No field had the cursor, so typing did nothing | The first field that can change gets it |
| L3-03 | Medium | Filter windows | Period, Due and others did not close with Esc; a long one stuck out below the window | They take the keyboard, and stay inside the window |
| L3-04 | Medium | Create role, a role | Tick boxes torn from their names; long names cut | Names break beside their tick box |
| L3-05 | Low | AI governance > an AI agent | Ten columns in a panel for five | A wider panel |
| L3-06 | Low | Create policy | What a rule checks was cut off without a hint | The text breaks |
| L3-07 | Low | Toolkit connections, Task inbox, policy settings | `timeout_seconds`, `document_id`, `min steps` as labels | Written as words |

## List 3: layer 4 (the editor, single options, other roles, phone width)

Made on a separate test server with about 230 users, 130 shared values, long names and names in other scripts. Every tab,
window, menu and step kind of the editor; the forms for new things with right, wrong, too long and empty input; saving,
reading back, eight people creating the same name at once; and what an administrator, a builder, a runner user and a
viewer may see and do.

| # | Weight | Where | What a person saw | Fixed by |
| --- | --- | --- | --- | --- |
| L4-01 | High | Agents, folders, shared values, calendars, connections, downloads | A name in German, Japanese, Arabic or any script but English was refused | Letters of every language are allowed; the file gets a safe inner id |
| L4-02 | Medium | Editor | The bar above the steps lost buttons in a narrow window | It breaks to a second line |
| L4-03 | Low | Editor | Line numbers above 99 ran into the step icon | The column grows with the number |
| L4-04 | Medium | Editor > choose a variable | The list did not take the keyboard, Esc did nothing; types shown as `String` | It takes the keyboard; types in words |
| L4-05 | Low | Editor | The step count left out steps in folded blocks | It counts all |
| L4-06 | Medium | New agent, new folder | Names Windows cannot store (`CON`, a dot at the end) or very long ones were accepted | Refused with the reason |
| L4-07 | Medium | Every form | A text that is too long answered with a database error | The message names the text and its limit |
| L4-08 | Medium | Every form | Wrong kinds of values answered "Server error", or were saved as "null" | A plain refusal; the detail goes to the server log |
| L4-09 | High | Form editor, Task inbox | A password field was shown as Text, its Type box was empty, and in the Task inbox the password was readable while typed | "Password (hidden while typed)" is a kind of field; the inbox hides it and shows help texts |
| L4-10 | Low | Form, object and workflow editor | Settings stood without room between them; "Add a field" broke over two lines | Room between them, one line |
| L4-11 | Low | Workflow > Who does what | The table used half the page | The full width |
| L4-12 | Medium | Agents > Private on a phone | The folders took the width; the list was unreadable | Folders start folded on a phone |
| L4-13 | Low | Sign-in | No cursor in the first box, another blue than the product, the button's word at the left edge | All three |
| L4-14 | Medium | `ooa manifest`, `ooa run` and others written to a file or read by another program | Written in Windows' own characters: broken JSON for every reader that expects UTF-8 | UTF-8 when the output is not a console window |
| L4-15 | Low | Steps, runners and settings that cannot reach an address | "Cannot reach ...: null" or a Java class name | One place in the code says why: refused, unknown name, no answer in time |
| L4-16 | Low | Steps given wrong data | "Cannot convert ... to Number" did not say which field; Round with a huge number of decimals and Group and summarize with an empty entry showed inner words | The field is named; both answer in words |

Also: names of rules in Problems and the message after a capture that times out are written in words, once.
