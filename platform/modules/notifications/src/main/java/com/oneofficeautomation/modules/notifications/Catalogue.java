package com.oneofficeautomation.modules.notifications;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The events that become notifications (docs/design/notifications-architecture.md): each with its default severity and
 * who may be told. The kernel's event types are the source (ModuleContext.onEvent); a type not listed here is ignored.
 * New events are added here (and, for a new source, emitted by the kernel or a module as an event type).
 */
public final class Catalogue {
    private Catalogue() { }

    /** Severities, most severe first. Needs attention = critical and error. */
    public static final List<String> SEVERITIES = List.of("critical", "error", "warning", "info", "success");
    public static final List<String> ATTENTION = List.of("critical", "error");

    /**
     * Who may be told: agent (may see the agent, and runs), runners (manages runner machines), monitor (sees Monitor's
     * alerts), admins (changes Settings), vault (manages vault folders), queues (sees queues), people (only the people
     * and roles a notification names, as a Notify me notice; any notification may also name people, N4). The person's permissions and folders decide, when the list is read, so a change of role applies at once.
     */
    public static final List<String> AUDIENCES = List.of("agent", "runners", "monitor", "admins", "vault", "queues", "people");

    /** One catalogued event. */
    public record Event(String type, String label, String severity, String audience) { }

    /** Every event, in the order the console lists them. */
    public static final Map<String, Event> EVENTS = new LinkedHashMap<>();
    static {
        add("run.failed", "A run failed", "error", "agent");
        add("runner.offline", "A runner stopped reporting", "critical", "runners");
        add("runner.online", "A runner is back", "success", "runners");
        // RU-057: its supervisor started it again after it stopped unexpectedly; the notice says why it stopped
        add("runner.restarted", "A runner stopped and was started again", "warning", "runners");
        // an alert rule (Monitor > Alerts) or an agent's Raise alert step; the severity is the rule's, the audience
        // the agent's viewers when it is about an agent, else the people who see Monitor's alerts
        add("alert.raised", "An alert was raised", "warning", "monitor");
        // N3: found by looking (Checks), each with its own setting for how early or late
        add("licence.expiring", "A license is about to expire", "warning", "admins");
        add("credential.expiring", "A saved credential is about to expire", "warning", "vault");
        add("run.waiting", "A run has waited long for a runner", "warning", "agent");
        add("schedule.missed", "A schedule did not start", "error", "agent");
        add("queue.overdue", "Queue items are overdue", "warning", "queues");
        // N4: what a person asked to be told with Notify me (heard as alert.raised from a personal rule)
        add("notice.mine", "A notice you asked for (Notify me)", "warning", "people");
    }

    private static void add(String type, String label, String severity, String audience) {
        EVENTS.put(type, new Event(type, label, severity, audience));
    }

    public static boolean has(String type) { return EVENTS.containsKey(type); }
}
