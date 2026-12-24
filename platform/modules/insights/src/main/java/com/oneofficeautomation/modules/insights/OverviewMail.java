package com.oneofficeautomation.modules.insights;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/**
 * Monitor review OV5 (22 Dec 2026): the Overview e-mailed like a dashboard. The Overview's run figures for a period are
 * kept as the person's own dashboard ("Overview, last N days"), made the first time and reused after, so its e-mail
 * schedules are the dashboards' own (Dashboards.mailSave/mailNow/mailIfDue): each recipient gets the figures they may
 * see, addresses only of allowed domains, every sending recorded. Making it needs insights.design, as dashboards do.
 */
public final class OverviewMail {
    private OverviewMail() { }

    static String nameFor(int days) { return "Overview, last " + (days == 1 ? "24 hours" : days + " days"); }

    /** The run figures of the Overview, as dashboard widgets over the period. */
    static List<Object> widgets(int days) {
        List<Object> w = new ArrayList<>();
        for (String[] m : new String[][] { {"Runs", "runs"}, {"Failed", "failed"}, {"Success rate (%)", "success_rate"}, {"Average run time (s)", "avg_seconds"}, {"Hours saved", "hours_saved"} })
            w.add(Map.of("title", m[0], "type", "number", "source", "runs", "metric", m[1], "days", days));
        w.add(Map.of("title", "Agents that failed", "type", "table", "source", "runs", "metric", "failed", "group", "agent", "days", days));
        w.add(Map.of("title", "Runs per day", "type", "bars", "source", "runs", "metric", "runs", "group", "day", "days", days));
        return w;
    }

    /** The person's Overview dashboard for the period (made now if they have none), as the dashboards list gives it. */
    public static Map<String, Object> dashboard(Dashboards dashboards, User by, Map<String, Object> b, String ip) {
        int days = b.get("days") instanceof Number n ? n.intValue() : 1;
        if (days < 1 || days > 365) throw new OoaException("CR.BAD_INPUT", "days is 1 to 365", "Choose a period of 1 to 365 days.");
        String name = nameFor(days);
        for (Map<String, Object> d : dashboards.list(by))
            if (name.equals(d.get("name")) && by.username().equals(d.get("owner"))) return d;
        String id = (String) dashboards.save(by, null, Map.of("name", name, "description", "The Overview's run figures, to e-mail on a schedule",
                "shared_with", List.of(), "widgets", widgets(days)), ip).get("id");
        for (Map<String, Object> d : dashboards.list(by)) if (id.equals(d.get("id"))) return d;
        throw new IllegalStateException("The Overview dashboard was not saved");
    }
}
