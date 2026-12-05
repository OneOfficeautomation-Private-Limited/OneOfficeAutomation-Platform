# Follow-ups B1-B4: change list (5 Dec 2026)

Four small follow-ups the owner chose on 5 Dec 2026, to build after Phase 3 and before Phase 4. The owner was away
when this list was written. Its decisions follow the answers given that day; say if you want any changed.

Branch `claude/followups-b1-b4`, from master after the Phase 3 merge. One commit per item.

**Paths**
- UI = `platform/ui/src`
- CR = `platform/control-room/src/main/java/com/oneofficeautomation/controlroom`
- DA = `platform/modules/document-automation/src/main/java/com/oneofficeautomation/modules/docauto`

**Database:** no change. **Flow file:** no change. **API v1:** no change.

## Decisions this list takes

| # | Question | Taken |
|---|---|---|
| F1 | Which runs count towards switching off a failing trigger? | The runs the trigger **started**, of every kind: by the run's source (`trigger:`, `webhook:`, `file:` carry the trigger id) **or** by the trigger's history (`trigger_firings`, Phase 3.9), which also holds the runs a mail rule started for it. A firing whose run could not start is not a failed run and does not count, as today. |
| F2 | Runs started before this release | Trigger, webhook and file runs count by their source, so older runs count too. Older mail-rule runs have no history rows, so for a mail-rule trigger counting starts with the first run after the upgrade. |
| F3 | History kept for less time than the grace period | Counting uses only the history that is kept. Settings says so next to `trigger_failure_grace_days`. |
| F4 | Which audit entry stays for a failed Document Automation trigger start? | The platform's own `trigger.fire` entry, which every trigger kind writes. The trigger's History tab shows the document event too. The module's "denied" entry (owner not allowed) stays, because the platform does not write one. |

## B1 Failing webhook, file and mail-rule triggers are switched off too

Today only triggers whose runs have the source `trigger:<id>` are switched off after `trigger_max_failures`
failed runs (`CR/ControlRoom.java:2079`, `:2143-2165`). Webhook (`webhook:<id>`), file (`file:<id>`) and mail-rule
(`mail-rule:<rule id>`) triggers never are.

- a. When a run ends as failed, find its trigger from the source: `trigger:`, `webhook:` and `file:` carry the
  trigger id; for `mail-rule:` the trigger is the rule's target (`mail_rules`, kind `trigger`).
- b. `switchOffFailingTrigger` counts the trigger's last N ended runs: runs whose source names the trigger, or whose id
  is in the trigger's history (`trigger_firings`, index `trigger_firings_trigger`), so every kind counts the same way.
  The grace-period dates (`trigger_failure_grace_days`) come from the same rows.
- c. The switch-off message, audit entry (`trigger.switched_off`) and settings stay as they are.
- d. Settings help for `trigger_max_failures`: "every kind of trigger"; F3 note for the grace period.
- e. Tests: a webhook, a file and a mail-rule trigger are each switched off after N failed runs; one success in
  between keeps it on; runs started by hand for the same agent do not count.
- f. Docs: user-guide/05 (triggers), functional/04 (trigger settings).

## B2 One audit entry for a failed Document Automation trigger start

- a. `DA/DocFlowProxy.java:1299-1302`: the `catch` keeps counting the trigger as skipped but no longer writes its own
  `trigger.fire` "failed" entry; `fireTrigger` (`CR/ControlRoom.java:3276`) already writes one.
- b. Test: a document event whose trigger cannot start leaves exactly one `trigger.fire` failed entry.

## B3 Three Studio and console issues left from Phase 2

- a. The tab row on the agent, queue, role and team detail pages keeps its height: `.cc-agent-tabs { flex: none; }`
  (`UI/console/console.css:685`). Test: a check that the rule is there.
- b. A double-click on an action in the Actions panel adds **one** step: the action's click handler ignores the second
  click of a double-click (`event.detail > 1`) (`UI/studio/Editor.tsx`, `actionRow`). Enter and single clicks work as
  before. Test in `ActionsPanel.test.tsx`.
- c. The docs call the bottom panel "Run dock"; the screen calls it **Output**. "Run dock" becomes "Output panel" in
  user-guide/02 (3 places), user-guide/04 (8, with the contents link), functional/14 (3) and the Studio run window
  choice "No window: follow the run in the Output panel" (`UI/studio/App.tsx:978`). The research notes keep their
  wording, as they record what was found at the time.

## B4 Product names out of five comparisons in the guides

The sentences keep their meaning without the comparison. The migration section ("Moving bots from…") keeps its names.

| Where | Today | After |
|---|---|---|
| user-guide/05 (monthly schedules) | "…by default, as UiPath's and Blue Prism's schedules do;" | "…by default;" |
| user-guide/05 (cron) | "…or Quartz's six or seven as UiPath's advanced triggers use" | "…or the six or seven fields of Quartz-style cron" |
| user-guide/06 (connector_groups) | "groups toolkits the way Power Automate's data policies group connectors:" | "sorts toolkits into groups that one agent may not mix:" |
| user-guide/07 (environment lock) | "give it an **environment lock** (as Blue Prism calls it): a name…" | "give it an **environment lock**: a name…" |
| functional/03 §3.1 | "…without holding a runner, as UiPath's long-running workflows do (OOA's own design; AA and Blue Prism builders split such work into separate runs by hand)." | "…without holding a runner." |

## Order

B3, B4, B2, B1, then the affected tests (`TriggersTest`-area server tests, `ActionsPanel.test.tsx`, the console
CSS test) and a full build before pushing the branch.
