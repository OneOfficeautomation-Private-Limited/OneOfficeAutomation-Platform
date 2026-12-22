package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;

/**
 * How much an app is used (upgrade A13/A14, 20 Dec 2026), read from the audit trail, where every button press is
 * app.act for the app: the list's Used column (presses in the last 30 days) and the Usage view (presses per day,
 * the people who pressed most, the last presses).
 */
public final class AppUsage {
    private final Db db;
    private final Apps apps;

    public AppUsage(ModuleContext ctx, Apps apps) { this.db = ctx.db(); this.apps = apps; }

    /** Presses per app in the last days. */
    static Map<String, Long> usedCounts(Db db, int days) {
        Map<String, Long> out = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT object_id, COUNT(*) AS n FROM audit WHERE action = 'app.act' AND object_type = 'app' AND result = 'ok' AND ts >= ? GROUP BY object_id",
            Instant.now().minus(Duration.ofDays(days)))) out.put(String.valueOf(r.get("object_id")), ((Number) r.get("n")).longValue());
        return out;
    }

    /** The app's use in the last 30 days. */
    public Map<String, Object> usage(User by, String appId) {
        Map<String, Object> app = apps.app(appId);
        apps.requireEdit(by, app);
        Instant from = Instant.now().minus(Duration.ofDays(30));
        Map<String, Long> perDay = new TreeMap<>(), perPerson = new HashMap<>(), perButton = new HashMap<>();
        List<Map<String, Object>> last = new ArrayList<>();
        String prefix = "app:" + app.get("name") + " for ";
        long total = 0;
        for (Map<String, Object> r : db.query("SELECT ts, actor, details FROM audit WHERE action = 'app.act' AND object_type = 'app' AND object_id = ? AND result = 'ok' AND ts >= ? ORDER BY ts DESC", appId, from)) {
            total++;
            Instant ts = Instant.parse(String.valueOf(r.get("ts")));
            perDay.merge(ts.atZone(ZoneOffset.UTC).toLocalDate().toString(), 1L, Long::sum);
            String actor = String.valueOf(r.get("actor"));
            String who = actor.startsWith(prefix) ? actor.substring(prefix.length()) : actor.replaceFirst("^app:.* for ", "");
            perPerson.merge(who, 1L, Long::sum);
            String button = String.valueOf(r.get("details")).replaceAll("(?s).*\"button\"\\s*:\\s*\"([^\"]*)\".*", "$1");
            if (!button.equals(String.valueOf(r.get("details")))) perButton.merge(button, 1L, Long::sum);
            if (last.size() < 20) last.add(Map.of("at", ts.toString(), "who", who, "button", button.equals(String.valueOf(r.get("details"))) ? "" : button));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("days", perDay.entrySet().stream().map(e -> Map.of("day", e.getKey(), "presses", e.getValue())).toList());
        out.put("people", top(perPerson));
        out.put("buttons", top(perButton));
        out.put("last", last);
        out.put("embeds", db.query("SELECT name, uses, last_used FROM app_embeds WHERE app_id = ? ORDER BY name", appId));
        return out;
    }

    private static List<Map<String, Object>> top(Map<String, Long> m) {
        return m.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue(), a.getValue())).limit(10)
            .map(e -> Map.<String, Object>of("name", e.getKey(), "presses", e.getValue())).toList();
    }
}
