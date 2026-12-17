# Alerts and notifications: one architecture (proposal, 16 Dec 2026, item G2)

Status: approved 16 Dec 2026. N1 (core) built: platform/modules/notifications, ModuleContext.onEvent, the bell panel
(console/NotificationBell.tsx). N2 to N4 to follow, each with its own change list.

## What the two leading platforms do (read 16 Dec 2026)

| | Platform A (notifications) | Platform B (alerts) |
| --- | --- | --- |
| Unit | An **event** in a fixed catalogue, grouped in categories (automation, platform, process) | An **event** of a **component** (robots, jobs, triggers, transactions, queues, export, folders...) with a fixed **severity** |
| Severity | Attention needed vs. other | Fatal, Error, Warn, Success, Info (fixed by the vendor) |
| Who gets it | People whose permissions and folders let them see the thing; or who did the action | The same: the alerts right plus a view right on that component, only for folders they can open |
| Default | Every category on | Per-user subscriptions; administrators can set them for a person or a directory group |
| Bell | Panel with all notifications, "Attention needed" filter, settings cog | Panel with the 5 most severe, red dot when unread, settings cog |
| Full list | Notifications panel | Alerts page: filter by minimum severity, component, time, read state; Mark as read; open the source |
| E-mail | At once, or a report twice a day; per person opt-in; the administrator switches the channel on | Error summary every 10 minutes (Fatal and Error only); a daily summary |
| Admin control | Switch categories off for all; **lock** them so people cannot change them | Set people's or groups' choices (people may change them later); folder admins switch alerts per folder |
| Read / keep | Kept 2 days (4 for attention needed) | Read/unread per person; minor severities start as read |
| From an automation | Process events | A "raise alert" activity with its own severity; not subscribable |
| Thresholds | Not here (a separate analytics product) | Not here (predicted SLA breach is built in) |

Common pattern: **a fixed catalogue of events with severities -> who may see each one (permissions and folders) ->
each person's choice of what and how (with administrator defaults and control) -> channels (bell, page, e-mail
at once, e-mail summary) -> read state per person.** Custom thresholds are a separate, smaller layer.

## Proposed architecture for ONEOFFICEAUTOMATION

```
 sources (each emits a catalogued event)          catalogue                 who may see it
 ---------------------------------------          ---------                 --------------
 run engine, runners, schedules, queues,   --->   event type, source,  ---> permission + folder/agent
 licences, vault, AI budgets, workflows,          default severity          (the same check as the pages)
 an agent's Raise alert step,                          |
 alert rules (thresholds: failure rate,                v
 run too long...)                                 notifications store (one row per event, read/acknowledged per person)
                                                       |
                          preferences: workspace defaults -> role defaults -> person (unless locked)
                                                       |
             channels: bell panel | Monitor > Alerts page | e-mail at once | e-mail summary | Teams / webhook (rules)
```

1. **Event catalogue (fixed, ours, extendable by modules).** Each event: id (`run.failed`, `runner.offline`,
   `schedule.missed`, `queue.overdue`, `ai.budget`, `licence.expiring`, `credential.expiring`, `agent.alert`,
   `rule.<id>`...), source, default severity, what a person must be able to see. It extends the event types the
   product already sends to outside systems (Manage > Event subscriptions), so one stream feeds both.
2. **Severities:** Critical, Error, Warning, Info, Success. "Needs attention" = Critical and Error.
3. **Audience by visibility:** a person is told about an event only if they may see its subject (the agent, its
   folder, runners, queues...). No hand-made recipient lists for the everyday events.
4. **Preferences in three levels:** workspace defaults (every event on for the people who may see it, as both
   platforms do), role defaults, and each person's choice from the bell's cog; an administrator may **lock** an
   event (on or off) for everyone.
5. **Channels:** bell panel (most severe first, unread dot, Needs attention filter, acknowledge, See all), the
   Monitor > Alerts page (filters: severity, source, time, read state), e-mail at once (default: Critical only),
   e-mail summary (default: daily; also every hour), Teams and webhooks stay on alert rules for operations teams.
6. **State:** read/unread per person; **acknowledge** (shared, for operations) closes an event alert; a state alert
   (runner offline) clears itself when the state ends.
7. **Retention:** a setting (default 30 days), then removed.
8. **Alert rules stay** for thresholds and team channels (failure rate, run too long, Teams, webhook); each rule
   becomes one more catalogue event (`rule.<id>`), so its alerts reach the bell and preferences like any other.
   "Notify me" becomes a personal subscription to one agent's events.
9. **Module:** a new `notifications` module with its own switch, tables (`notifications`, `notification_reads`,
   `notification_prefs`) and contract (`ctx.notify(event)` in the kernel); the other modules only emit events and
   never call it directly. Switched off, the product behaves as today.

## How today's pieces map

| Today | In the new design |
| --- | --- |
| Alert rules (8 kinds) and the alerts table | Thresholds and team channels; each rule an event source |
| Built-in conditions inside rules (a run fails, runner offline, schedule missed, queue overdue, AI budget) | Catalogue events, on by default, no rule needed |
| Notify me (personal rules) | A personal subscription |
| Alerts in the Task inbox | The bell panel (the inbox keeps tasks that need work) |
| The bell's count of every open alert | Unread events this person may see |

## Build in steps (each with its own change list for an OK)

1. **N1 Core (built 16 Dec 2026):** module, catalogue, store, audience by visibility, bell panel, read state,
   retention, switch. Events in N1: run failed, runner stopped reporting / back, and every alert (rules and an agent's
   Raise alert step). Schedule missed, queue overdue and AI budget arrive through alert rules until they get events of
   their own (N3).
2. **N2 Preferences:** the cog (per event: in the app, e-mail at once, summary), role defaults, administrator lock.
   Built 16 Dec 2026 (module version 1.1.0, its schema version 2): table `notification_prefs` (scope workspace, role
   or person; three channels; a lock on workspace and role rows). Levels: the catalogue's default (in the app always,
   e-mail at once for critical, the summary for errors and warnings) -> everyone's -> the person's roles (a channel is
   on when any role turns it on) -> the person, unless a lock stops it. API: GET/PUT `/api/notifications/preferences`,
   and for `settings.manage` GET/PUT `/api/notifications/preferences/defaults` (audited). The bell leaves out the
   events a person turned off in the app; the e-mail channels are used from N3.
   N3 built 16 Dec 2026 (module 1.2.0, its schema version 3: table `notification_mail`, each person's summary choice).
   E-mail goes through one of the workspace's mail accounts, picked in Settings > General > Notification e-mails
   (`notification_mail_account`); none picked, nothing is sent. Mail accounts send: a password or app password account
   through its vendor's outgoing (SMTP) server from the catalogue (`providers.json` smtp, per region too) or its own;
   a Microsoft app through Graph sendMail (needs Mail.Send); a person's Microsoft sign-in sends through Graph /me/sendMail when the mail account allows sending (its sign-in then asks for Mail.Send; 17 Dec 2026). Kernel contract:
   `ModuleContext.mailSenders()` and `sendMailFrom(...)`. "E-mail at once" goes on its own thread, one e-mail per
   person; summaries every hour or daily at `notification_summary_hour` (default for people who have not chosen:
   `notification_summary_default`). Five events found by looking every 15 minutes (Checks), each said once per subject
   and each with a setting (0 = off): licence expiring (admins), saved credential expiring (vault managers), run
   waiting for a runner, schedule did not start (both: the agent's viewers), queue items overdue (queue viewers, once a
   day per queue).
3. **N3 E-mail summary** (daily or hourly) and new events: licence and saved-credential expiry, job stuck pending,
   trigger switched off by failures.
4. **N4 Move Notify me** into subscriptions and alerts out of the Task inbox (with a one-time move of existing ones).
   Built 16 Dec 2026 (module 1.3.0, its schema version 4: `notifications.recipients`). While the bell's list is on, an
   alert rule's `user:` and `role:` recipients and every Notify me notice reach the bell instead of a Task inbox task
   (the insights module reads `notifications_on`; it never calls this module). A rule's alert names its people, who see
   it besides the people who may see its agent or Monitor; a Notify me notice is event `notice.mine`, for its owner
   only. Alert tasks already in Task inboxes move to the bell for the same people (the tasks are completed with outcome
   `moved_to_bell`); workflow and chat notification tasks stay. With the list off, the Task inbox is used as before.
