package com.oneofficeautomation.modules.insights;

import com.oneofficeautomation.controlroom.module.Times;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import com.oneofficeautomation.runner.Values;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Business KPIs and dashboards (K5). An agent marks output variables as KPIs ("kpi": true); each successful run records
 * their values. People build dashboards of widgets over those values or over the runs themselves, keep them to
 * themselves or share them with roles, teams or everyone. A widget:
 * <pre>
 *   {"title": "Invoices paid", "type": "number" | "bars" | "line" | "table" | "pie",
 *    "source": "kpi", "bot": "Finance/Pay.flow.json", "kpi": "amount", "agg": "sum" | "avg" | "count" | "min" | "max" | "last",
 *    "group": "none" | "day" | "week" | "month" | "value" | "agent", "by": "category", "days": 30}   (by: group by another KPI of the same run)
 *   {"source": "runs", "metric": "runs" | "success_rate" | "failed" | "avg_seconds" | "hours_saved", "bot": optional, "group": ..., "days": 30}
 * </pre>
 * Only agents the viewer may see are counted.
 */
public final class Dashboards {
    public static final Set<String> TYPES = Set.of("number", "bars", "line", "table", "pie"), AGGS = Set.of("sum", "avg", "count", "min", "max", "last"),
        GROUPS = Set.of("none", "day", "week", "month", "value", "agent"), METRICS = Set.of("runs", "success_rate", "failed", "avg_seconds", "hours_saved");
    private final ModuleContext ctx;
    private final Db db;
    /** The KPI outputs of each agent version (path@version), read once. */
    private final Map<String, Set<String>> kpiNames = new ConcurrentHashMap<>();

    public Dashboards(ModuleContext ctx) { this.ctx = ctx; this.db = ctx.db(); }

    // ---------- recording ----------

    /** Called when a run succeeds: records the values of the outputs its agent marks as KPIs. */
    @SuppressWarnings("unchecked")
    public void recordKpis(Map<String, Object> run, Object outputs) {
        if (!(outputs instanceof Map<?, ?> outs) || outs.isEmpty()) return;
        String path = (String) run.get("bot_path");
        Object version = run.get("version");
        Set<String> names = kpiNames.computeIfAbsent(path + "@" + version, k -> {
            Map<String, Object> v = db.one("SELECT content FROM bot_versions WHERE path = ? AND version = ?", path, version);
            Set<String> s = new LinkedHashSet<>();
            if (v == null) return s;
            Object flow = JsonLite.parse((String) v.get("content"));
            if (flow instanceof Map<?, ?> f && f.get("variables") instanceof List<?> vars)
                for (Object o : vars) if (o instanceof Map<?, ?> var && Boolean.TRUE.equals(var.get("kpi"))) s.add(String.valueOf(var.get("name")));
            return s;
        });
        for (String n : names) {
            if (!outs.containsKey(n)) continue;
            Object val = outs.get(n);
            BigDecimal num = null;
            if (val instanceof Number || (val instanceof String sv && sv.matches("-?\\d+(\\.\\d+)?"))) { try { num = Values.toNumber(val); } catch (RuntimeException ignored) { } }
            String text = val == null ? null : Values.text(val);
            if (text != null && text.length() > 200) text = text.substring(0, 200);
            db.update("INSERT INTO kpi_values (id, run_id, bot_path, name, num, text_value, ts) VALUES (?,?,?,?,?,?,?)", id("kpi"), run.get("id"), path, n, num, text, now());
        }
    }

    // ---------- dashboards ----------

    private boolean mayView(User by, Map<String, Object> d) {
        if (by.username().equals(d.get("owner")) || ctx.can(by, "settings.manage")) return true;
        List<String> mine = ctx.principalsOf(by.username(), by.role());
        for (String s : csv(d.get("shared_with"))) if (s.equals("*") || mine.contains(s)) return true;
        return false;
    }

    private static List<String> csv(Object v) {
        List<String> out = new ArrayList<>();
        if (v != null) for (String s : String.valueOf(v).split(",")) if (!s.isBlank()) out.add(s.trim());
        return out;
    }

    /** BU1: whether a widget is about one agent the person may not see (its definition is then hidden from them). */
    boolean hiddenFrom(User by, Object w) {
        return w instanceof Map<?, ?> m && m.get("bot") instanceof String b && !b.isBlank() && !ctx.mayView(by, b);
    }

    /** BU1: the widgets as this person may see them: one about an agent they may not see is a placeholder (ref: its place). */
    @SuppressWarnings("unchecked")
    List<Object> widgetsFor(User by, Object json) {
        List<Object> out = new ArrayList<>();
        List<Object> ws = (List<Object>) JsonLite.parse((String) json);
        for (int i = 0; i < ws.size(); i++) {
            Object w = ws.get(i);
            if (!hiddenFrom(by, w)) { out.add(w); continue; }
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("title", "Hidden widget"); h.put("type", ((Map<String, Object>) w).getOrDefault("type", "number")); h.put("hidden", true); h.put("ref", i);
            out.add(h);
        }
        return out;
    }

    public List<Map<String, Object>> list(User by) {
        ctx.require(by, "analytics.view", "view dashboards");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> d : db.query("SELECT * FROM dashboards WHERE deleted IS NULL ORDER BY name")) {
            if (!mayView(by, d)) continue;
            Map<String, Object> m = new LinkedHashMap<>(d);
            m.remove("deleted"); m.remove("deleted_by");
            m.put("widgets", widgetsFor(by, d.get("widgets")));
            m.put("shared_with", csv(d.get("shared_with")));
            m.put("can_edit", by.username().equals(d.get("owner")) || ctx.can(by, "settings.manage"));
            out.add(m);
        }
        return out;
    }

    /** The KPI names recorded so far per agent (for the widget editor). */
    private volatile Map.Entry<Instant, List<Map<String, Object>>> kpiCounts;

    public List<Map<String, Object>> kpis(User by) {
        ctx.require(by, "analytics.view", "view dashboards");
        List<Map<String, Object>> out = new ArrayList<>();
        // monitor review BU6: the names are counted once a minute for everyone, then filtered by the person's folders
        Map.Entry<Instant, List<Map<String, Object>>> k = kpiCounts;
        if (k == null || k.getKey().isBefore(Instant.now().minusSeconds(60)))
            kpiCounts = k = Map.entry(Instant.now(), db.query("SELECT bot_path, name, COUNT(*) AS n FROM kpi_values GROUP BY bot_path, name ORDER BY bot_path, name"));
        for (Map<String, Object> r : k.getValue())
            if (ctx.mayView(by, (String) r.get("bot_path"))) out.add(r);
        return out;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> save(User by, String id, Map<String, Object> b, String ip) {
        ctx.require(by, "insights.design", "make and share dashboards");
        String name = b.get("name") instanceof String given ? given.trim() : "";
        if (name.isEmpty() || name.length() > 120) throw new OoaException("CR.BAD_INPUT", "Dashboard names have 1 to 120 characters");
        if (!(b.get("widgets") instanceof List<?> given) || given.isEmpty() || given.size() > 40) throw new OoaException("CR.BAD_INPUT", "A dashboard has 1 to 40 widgets");
        Map<String, Object> before = id == null || id.isBlank() ? null : db.one("SELECT * FROM dashboards WHERE id = ? AND deleted IS NULL", id);
        if (id != null && !id.isBlank() && before == null) throw notFound("Dashboard");
        // BU1: a hidden widget comes back as its placeholder ({hidden, ref}) and keeps what it was
        List<Object> ws = new ArrayList<>();
        @SuppressWarnings("unchecked") List<Object> stored = before == null ? List.of() : (List<Object>) JsonLite.parse((String) before.get("widgets"));
        for (Object o : given) {
            if (o instanceof Map<?, ?> w && Boolean.TRUE.equals(w.get("hidden"))) {
                int ref = w.get("ref") instanceof Number n ? n.intValue() : -1;
                if (ref < 0 || ref >= stored.size()) throw new OoaException("CR.BAD_INPUT", "A hidden widget is kept as it was; it cannot be made here",
                        "Remove the placeholder, or ask someone who may see its agent to change it.");
                ws.add(stored.get(ref));
            } else {
                check(o);
                if (hiddenFrom(by, o)) throw new OoaException("CR.FORBIDDEN", "You may not use an agent you cannot see in a widget", "Choose an agent you may see.");
                ws.add(o);
            }
        }
        List<String> shared = new ArrayList<>();
        if (b.get("shared_with") instanceof List<?> l) for (Object o : l) {
            String s = String.valueOf(o).trim();
            if (s.isEmpty()) continue;
            if (!s.equals("*") && !s.matches("(role|team|user):[A-Za-z0-9_.@-]{1,80}")) throw new OoaException("CR.BAD_INPUT", "Share with role:NAME, team:NAME, user:NAME or * (everyone)");
            if (!shared.contains(s)) shared.add(s);
        }
        // people and roles added now must exist (one removed since stays until someone takes it off)
        List<String> had = before == null ? List.of() : csv(before.get("shared_with"));
        for (String s : shared) if (!had.contains(s) && !ctx.principalExists(s))
            throw new OoaException("CR.BAD_INPUT", "There is no " + s, "Choose people, roles and teams from the list.");
        String json = JsonLite.write(ws);
        if (id == null || id.isBlank()) {
            id = id("dash");
            db.update("INSERT INTO dashboards (id, name, description, owner, shared_with, widgets, updated) VALUES (?,?,?,?,?,?,?)",
                id, name, b.get("description"), by.username(), String.join(",", shared), json, now());
        } else {
            if (!by.username().equals(before.get("owner")) && !ctx.can(by, "settings.manage")) throw denied("change this dashboard");
            // BU8: a save names the version it changes (updated); someone else's save in between is not overwritten
            Object seen = b.get("updated");
            boolean stale = seen != null && !String.valueOf(seen).isBlank() && !sameTime(String.valueOf(seen), before.get("updated"));
            if (stale || db.update("UPDATE dashboards SET name = ?, description = ?, shared_with = ?, widgets = ?, updated = ? WHERE id = ? AND updated = ?",
                    name, b.get("description"), String.join(",", shared), json, now(), id, toInstant(before.get("updated"))) == 0)
                throw new OoaException("DASHBOARD.CHANGED", "Someone changed this dashboard after you opened it", "Copy your changes, close the editor, open the dashboard again and make them there.");
        }
        ctx.audit(by.username(), "dashboard.save", "dashboard", id, Map.of("name", name, "widgets", ws.size(), "shared_with", shared), "ok", ip);
        Map<String, Object> saved = db.one("SELECT updated FROM dashboards WHERE id = ?", id);
        return Map.of("id", id, "updated", String.valueOf(saved.get("updated")));
    }

    public static void check(Object o) {
        if (!(o instanceof Map<?, ?> w)) throw new OoaException("CR.BAD_INPUT", "Each widget is a dictionary");
        String t = String.valueOf(w.get("type") == null ? "number" : w.get("type"));
        if (!TYPES.contains(t)) throw new OoaException("CR.BAD_INPUT", "Widget types: " + TYPES);
        String src = String.valueOf(w.get("source") == null ? "kpi" : w.get("source"));
        if (src.equals("kpi")) {
            if (!(w.get("kpi") instanceof String k) || k.isBlank()) throw new OoaException("CR.BAD_INPUT", "A KPI widget names its KPI");
            if (w.get("agg") != null && !AGGS.contains(String.valueOf(w.get("agg")))) throw new OoaException("CR.BAD_INPUT", "Aggregations: " + AGGS);
        } else if (src.equals("runs")) {
            if (w.get("metric") != null && !METRICS.contains(String.valueOf(w.get("metric")))) throw new OoaException("CR.BAD_INPUT", "Run figures: " + METRICS);
        } else if (src.equals("output")) {
            // a value one agent returns, KPI or not (Business: an agent's own dashboard)
            if (!(w.get("bot") instanceof String b) || b.isBlank()) throw new OoaException("CR.BAD_INPUT", "A widget over an output names its agent");
            if (!(w.get("kpi") instanceof String k) || k.isBlank()) throw new OoaException("CR.BAD_INPUT", "A widget over an output names the output");
            if (w.get("agg") != null && !AGGS.contains(String.valueOf(w.get("agg")))) throw new OoaException("CR.BAD_INPUT", "Aggregations: " + AGGS);
        } else throw new OoaException("CR.BAD_INPUT", "A widget's source is kpi, output or runs");
        if (w.get("group") != null && !GROUPS.contains(String.valueOf(w.get("group")))) throw new OoaException("CR.BAD_INPUT", "Groups: " + GROUPS);
        if (w.get("days") != null && !(w.get("days") instanceof Number n && n.intValue() >= 1 && n.intValue() <= 365)) throw new OoaException("CR.BAD_INPUT", "days is 1 to 365");
    }

    static boolean sameTime(String a, Object b) {
        try { return toInstant(a).equals(toInstant(b)); } catch (RuntimeException e) { return false; }
    }

    /** An agent or folder moved: the widgets that name it follow (deleted dashboards too: they can be restored). */
    @SuppressWarnings("unchecked")
    void pathMoved(String from, String to) {
        for (Map<String, Object> d : db.query("SELECT id, widgets FROM dashboards")) {
            List<Object> ws;
            try { ws = (List<Object>) JsonLite.parse(String.valueOf(d.get("widgets"))); } catch (RuntimeException e) { continue; }
            boolean changed = false;
            for (Object o : ws) if (o instanceof Map<?, ?> w && w.get("bot") instanceof String bot) {
                String moved = ModuleContext.movedPath(bot, from, to);
                if (moved != null) { ((Map<String, Object>) w).put("bot", moved); changed = true; }
            }
            if (changed) db.update("UPDATE dashboards SET widgets = ? WHERE id = ?", JsonLite.write(ws), d.get("id"));
        }
    }

    /** Days a deleted dashboard is kept before it and its e-mail schedules go for good. */
    public static final int KEEP_DELETED_DAYS = 30;

    /**
     * BU7: deletes a dashboard and stops its e-mail schedules in one step; both are kept for KEEP_DELETED_DAYS and can
     * be restored together.
     */
    public void delete(User by, String id, String ip) {
        Map<String, Object> d = db.one("SELECT owner FROM dashboards WHERE id = ? AND deleted IS NULL", id);
        if (d == null) throw notFound("Dashboard");
        if (!by.username().equals(d.get("owner")) && !ctx.can(by, "settings.manage")) throw denied("delete this dashboard");
        Instant now = now();
        int stopped = db.tx(() -> {
            db.update("UPDATE dashboards SET deleted = ?, deleted_by = ? WHERE id = ?", now, by.username(), id);
            return db.update("UPDATE dashboard_mail SET deleted = ? WHERE dashboard_id = ? AND deleted IS NULL", now, id);
        });
        ctx.audit(by.username(), "dashboard.delete", "dashboard", id, Map.of("schedules_stopped", stopped), "ok", ip);
    }

    /** BU7: the deleted dashboards this person may restore (their own; all for administrators). */
    public List<Map<String, Object>> deleted(User by) {
        ctx.require(by, "insights.design", "restore dashboards");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> d : db.query("SELECT id, name, owner, deleted, deleted_by FROM dashboards WHERE deleted IS NOT NULL ORDER BY deleted DESC"))
            if (by.username().equals(d.get("owner")) || ctx.can(by, "settings.manage")) {
                Map<String, Object> m = new LinkedHashMap<>(d);
                m.put("schedules", ctx.count("SELECT COUNT(*) AS n FROM dashboard_mail WHERE dashboard_id = ? AND deleted IS NOT NULL", d.get("id")));
                out.add(m);
            }
        return out;
    }

    /** BU7: brings a deleted dashboard back with the e-mail schedules deleted with it; their next time is worked out again. */
    public Map<String, Object> restore(User by, String id, String ip) {
        ctx.require(by, "insights.design", "restore dashboards");
        Map<String, Object> d = db.one("SELECT owner, deleted FROM dashboards WHERE id = ? AND deleted IS NOT NULL", id);
        if (d == null) throw notFound("Deleted dashboard");
        if (!by.username().equals(d.get("owner")) && !ctx.can(by, "settings.manage")) throw denied("restore this dashboard");
        int n = db.tx(() -> {
            int k = 0;
            for (Map<String, Object> s : db.query("SELECT * FROM dashboard_mail WHERE dashboard_id = ? AND deleted IS NOT NULL", id))
                k += db.update("UPDATE dashboard_mail SET deleted = NULL, next_send = ? WHERE id = ?", nextSend(s, now()), s.get("id"));
            db.update("UPDATE dashboards SET deleted = NULL, deleted_by = NULL WHERE id = ?", id);
            return k;
        });
        ctx.audit(by.username(), "dashboard.restore", "dashboard", id, Map.of("schedules", n), "ok", ip);
        return Map.of("id", id, "schedules", n);
    }

    // ---------- figures ----------

    // ---------- e-mailed on a schedule (Operational Insights step 3) ----------

    public static final Map<String, DayOfWeek> WEEKDAYS = Map.of("MON", DayOfWeek.MONDAY, "TUE", DayOfWeek.TUESDAY, "WED", DayOfWeek.WEDNESDAY, "THU", DayOfWeek.THURSDAY,
        "FRI", DayOfWeek.FRIDAY, "SAT", DayOfWeek.SATURDAY, "SUN", DayOfWeek.SUNDAY);

    /** The next time after a moment: each day at the time, each week on the weekday, or each month on its first day. */
    public static Instant nextSend(Map<String, Object> s, Instant after) {
        ZoneId zone = ZoneId.of(String.valueOf(s.get("time_zone")));
        ZonedDateTime base = after.atZone(zone);
        ZonedDateTime c = base.toLocalDate().atTime(LocalTime.parse(String.valueOf(s.get("at_time")))).atZone(zone);
        switch (String.valueOf(s.get("every"))) {
            case "week" -> { c = c.with(TemporalAdjusters.nextOrSame(WEEKDAYS.get(String.valueOf(s.get("weekday"))))); if (!c.isAfter(base)) c = c.plusWeeks(1); }
            case "month" -> { c = c.withDayOfMonth(1); if (!c.isAfter(base)) c = c.plusMonths(1).withDayOfMonth(1); }
            default -> { if (!c.isAfter(base)) c = c.plusDays(1); }
        }
        return c.toInstant();
    }

    /** A dashboard's e-mail schedules, for people who may see the dashboard. */
    public List<Map<String, Object>> mailList(User by, String dashboardId) {
        ctx.require(by, "analytics.view", "view dashboards");
        Map<String, Object> d = db.one("SELECT * FROM dashboards WHERE id = ? AND deleted IS NULL", dashboardId);
        if (d == null) throw notFound("Dashboard");
        if (!mayView(by, d)) throw denied("view this dashboard");
        return db.query("SELECT id, recipients, every, at_time, weekday, time_zone, created_by, created, next_send, last_sent, last_error FROM dashboard_mail WHERE dashboard_id = ? AND deleted IS NULL ORDER BY created", dashboardId);
    }

    /**
     * E-mails a dashboard on a schedule: recipients are user:NAME, role:NAME or e-mail addresses (at most 50); every is
     * day, week (with weekday MON..SUN) or month (its first day); at_time HH:MM in time_zone. The figures are those the
     * person setting it up sees. Needs insights.design.
     */
    public Map<String, Object> mailSave(User by, String dashboardId, Map<String, Object> b, String ip) {
        ctx.require(by, "insights.design", "e-mail dashboards");
        Map<String, Object> d = db.one("SELECT * FROM dashboards WHERE id = ? AND deleted IS NULL", dashboardId);
        if (d == null) throw notFound("Dashboard");
        if (!mayView(by, d)) throw denied("view this dashboard");
        List<String> to = new ArrayList<>();
        for (String r : String.valueOf(b.getOrDefault("recipients", "")).split("[,;\\s]+")) {
            if (r.isBlank()) continue;
            if (r.startsWith("user:") || r.startsWith("role:")) { if (!r.matches("(user|role):[A-Za-z0-9_.@-]{1,80}") || r.equals("role:*") || !ctx.principalExists(r)) throw new OoaException("CR.BAD_INPUT", "Not a person or role: " + r, "Choose people and roles from the list."); }
            else {
                ModuleContext.mailAddress(r);
                // BU1: an address that is no person's gets the figures as the setter sees them, so only to the allowed domains
                if (personOfAddress(r) == null && !domainAllowed(r))
                    throw new OoaException("DASHBOARD.MAIL_DOMAIN", "E-mail to " + r + " is not allowed: its domain is not one dashboards may be sent to",
                            "Send it to the person's account (user:NAME), or ask an administrator to add the domain to Settings > Dashboards e-mail domains.");
            }
            if (!to.contains(r)) to.add(r);
        }
        if (to.isEmpty() || to.size() > 50) throw new OoaException("CR.BAD_INPUT", "Send it to 1 to 50 people, roles or addresses");
        String every = String.valueOf(b.getOrDefault("every", "week"));
        if (!List.of("day", "week", "month").contains(every)) throw new OoaException("CR.BAD_INPUT", "Send it each day, week or month");
        String at = String.valueOf(b.getOrDefault("at_time", "08:00"));
        if (!at.matches("^([01]\\d|2[0-3]):[0-5]\\d$")) throw new OoaException("CR.BAD_INPUT", "The time looks like 08:30");
        String weekday = every.equals("week") ? String.valueOf(b.getOrDefault("weekday", "MON")) : null;
        if (weekday != null && !WEEKDAYS.containsKey(weekday)) throw new OoaException("CR.BAD_INPUT", "The weekday is MON to SUN");
        String tz = b.get("time_zone") instanceof String z && !z.isBlank() ? z.trim() : ctx.defaultTimeZone();
        try { ZoneId.of(tz); } catch (DateTimeException e) { throw new OoaException("CR.BAD_INPUT", "Unknown time zone " + tz); }
        Map<String, Object> s = new HashMap<>(Map.of("every", every, "at_time", at, "time_zone", tz));
        if (weekday != null) s.put("weekday", weekday);
        String id = id("dmail");
        db.update("INSERT INTO dashboard_mail (id, dashboard_id, recipients, every, at_time, weekday, time_zone, created_by, created, next_send) VALUES (?,?,?,?,?,?,?,?,?,?)",
            id, dashboardId, String.join(",", to), every, at, weekday, tz, by.username(), now(), nextSend(s, now()));
        ctx.audit(by.username(), "dashboard.mail_schedule", "dashboard", dashboardId, Map.of("to", to, "every", every, "at", at), "ok", ip);
        return Map.of("id", id);
    }

    /** Stops an e-mail schedule: the person who set it up, or an administrator. */
    public void mailDelete(User by, String id, String ip) {
        Map<String, Object> s = db.one("SELECT dashboard_id, created_by FROM dashboard_mail WHERE id = ? AND deleted IS NULL", id);
        if (s == null) throw notFound("E-mail schedule");
        if (!by.username().equals(s.get("created_by")) && !ctx.can(by, "settings.manage")) throw denied("stop this e-mail");
        db.update("DELETE FROM dashboard_mail WHERE id = ?", id);
        ctx.audit(by.username(), "dashboard.mail_stop", "dashboard", (String) s.get("dashboard_id"), Map.of("schedule", id), "ok", ip);
    }

    /** Sends one schedule's e-mail now (to check it); the schedule keeps its next time. */
    public Map<String, Object> mailNow(User by, String id, String ip) {
        Map<String, Object> s = db.one("SELECT * FROM dashboard_mail WHERE id = ? AND deleted IS NULL", id);
        if (s == null) throw notFound("E-mail schedule");
        if (!by.username().equals(s.get("created_by")) && !ctx.can(by, "settings.manage")) throw denied("send this e-mail");
        Sent r = send(s);
        db.update("UPDATE dashboard_mail SET last_sent = ?, last_error = ? WHERE id = ?", now(), r.note(), id);
        ctx.audit(by.username(), "dashboard.mailed", "dashboard", (String) s.get("dashboard_id"), Map.of("schedule", id, "to", r.sent(), "left_out", r.leftOut()), "ok", ip);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sent_to", r.sent());
        if (!r.leftOut().isEmpty()) out.put("left_out", r.leftOut());
        return out;
    }

    /** Once a minute (the leader): sends the schedules that are due, and moves each to its next time. */
    public void mailIfDue() {
        cleanUp();
        if (!ctx.mailConfigured()) return;
        for (Map<String, Object> s : db.query("SELECT m.* FROM dashboard_mail m JOIN dashboards d ON d.id = m.dashboard_id WHERE m.next_send <= ? AND m.deleted IS NULL AND d.deleted IS NULL ORDER BY m.next_send", now())) {
            String error = null;
            Sent r = null;
            try { r = send(s); } catch (RuntimeException e) { error = String.valueOf(e.getMessage()); }
            String note = error != null ? error : r.note();
            db.update("UPDATE dashboard_mail SET next_send = ?, last_sent = ?, last_error = ? WHERE id = ?", nextSend(s, now()), error == null ? now() : Times.of(s.get("last_sent")),
                note == null ? null : note.substring(0, Math.min(1000, note.length())), s.get("id"));
            ctx.audit("system", "dashboard.mailed", "dashboard", (String) s.get("dashboard_id"), error == null ? Map.of("schedule", s.get("id"), "to", r.sent(), "left_out", r.leftOut()) : error,
                error == null ? "ok" : "failed", null);
        }
    }

    /**
     * BU7: e-mail schedules whose dashboard is gone (deleted before schedules went with it) are removed, and dashboards
     * deleted more than KEEP_DELETED_DAYS ago go for good with their schedules.
     */
    void cleanUp() {
        for (Map<String, Object> s : db.query("SELECT m.id, m.dashboard_id FROM dashboard_mail m LEFT JOIN dashboards d ON d.id = m.dashboard_id WHERE d.id IS NULL")) {
            db.update("DELETE FROM dashboard_mail WHERE id = ?", s.get("id"));
            ctx.audit("system", "dashboard.mail_stop", "dashboard", (String) s.get("dashboard_id"), Map.of("schedule", s.get("id"), "why", "the dashboard was deleted"), "ok", null);
        }
        Instant before = now().minus(Duration.ofDays(KEEP_DELETED_DAYS));
        for (Map<String, Object> d : db.query("SELECT id FROM dashboards WHERE deleted IS NOT NULL AND deleted < ?", before))
            db.tx(() -> { db.update("DELETE FROM dashboard_mail WHERE dashboard_id = ?", d.get("id")); return db.update("DELETE FROM dashboards WHERE id = ?", d.get("id")); });
    }

    /** BU1: the setting naming the domains outside addresses may have. */
    public static final String MAIL_DOMAINS = "dashboard_mail_domains";

    public static void checkDomains(String v) {
        for (String d : v.split(",")) if (!d.isBlank() && !d.trim().matches("(?i)[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+"))
            throw new OoaException("CR.BAD_INPUT", "Dashboards e-mail domains are domain names such as example.com, separated by commas: " + d.trim(),
                "Write the domains only, without @ or addresses; a domain also allows its subdomains.");
    }

    boolean domainAllowed(String address) {
        String domain = address.substring(address.lastIndexOf('@') + 1).trim().toLowerCase(Locale.ROOT);
        Object v = ctx.setting(MAIL_DOMAINS);
        if (v == null) return false;
        for (String d : String.valueOf(v).split(",")) {
            String x = d.trim().toLowerCase(Locale.ROOT);
            if (!x.isEmpty() && (domain.equals(x) || domain.endsWith("." + x))) return true;
        }
        return false;
    }

    /** The enabled person with this e-mail address, or null. */
    Map<String, Object> personOfAddress(String address) {
        return db.one("SELECT * FROM users WHERE LOWER(email) = ? AND enabled = TRUE", address.trim().toLowerCase(Locale.ROOT));
    }

    /** What one sending did: how many e-mails went, who was left out and why, and a note for the schedule (null: all went). */
    record Sent(int sent, List<String> leftOut) {
        String note() { return leftOut.isEmpty() ? null : "Left out: " + String.join("; ", leftOut); }
    }

    /**
     * BU1: the e-mail, worked out for each recipient: a person (named, through a role, or by their address) gets the
     * figures they may see themselves (their folder access, widgets about agents they may not see left out), so people
     * never get more than their own view. An address that is no person's gets the figures as the person who set it up
     * sees them, and only when its domain is one of dashboard_mail_domains. People without Monitor access, inactive
     * people and other domains are left out and listed.
     */
    private Sent send(Map<String, Object> s) {
        Map<String, Object> setterRow = db.one("SELECT * FROM users WHERE username = ? AND enabled = TRUE", s.get("created_by"));
        if (setterRow == null) throw new OoaException("CR.MAIL_OWNER_GONE", "The person who set up this e-mail is no longer active", "Set it up again as someone active.");
        String dashboardId = (String) s.get("dashboard_id");
        Map<String, Object> d = db.one("SELECT * FROM dashboards WHERE id = ? AND deleted IS NULL", dashboardId);
        if (d == null) throw notFound("Dashboard");
        ZoneId zone = ZoneId.of(String.valueOf(s.get("time_zone")));
        Map<String, Map<String, Object>> people = new LinkedHashMap<>();   // address -> person
        List<String> outside = new ArrayList<>(), leftOut = new ArrayList<>();
        for (String r : String.valueOf(s.get("recipients")).split(",")) {
            r = r.trim();
            if (r.isEmpty()) continue;
            List<Map<String, Object>> rows;
            if (r.startsWith("user:")) rows = db.query("SELECT * FROM users WHERE username = ? AND enabled = TRUE", r.substring(5));
            else if (r.startsWith("role:")) rows = db.query("SELECT * FROM users WHERE enabled = TRUE AND (role = ? OR username IN (SELECT username FROM user_roles WHERE role = ?))", r.substring(5), r.substring(5));
            else {
                Map<String, Object> p = personOfAddress(r);
                if (p != null) rows = List.of(p);
                else { if (domainAllowed(r)) outside.add(r); else leftOut.add(r + " (domain not allowed)"); continue; }
            }
            if (rows.isEmpty()) leftOut.add(r + " (no active person)");
            for (Map<String, Object> p : rows) {
                if (!(p.get("email") instanceof String e) || e.isBlank()) { leftOut.add("user:" + p.get("username") + " (no e-mail address)"); continue; }
                people.putIfAbsent(e.trim(), p);
            }
        }
        int sent = 0;
        String link = String.valueOf(ctx.setting("public_url")).trim().replaceAll("/+$", "");
        for (var e : people.entrySet()) {
            if (sent >= 50) { leftOut.add(e.getKey() + " (more than 50)"); continue; }
            User u = ModuleContext.userOf(e.getValue());
            if (!ctx.can(u, "analytics.view")) { leftOut.add("user:" + u.username() + " (may not see Monitor)"); continue; }
            mail(List.of(e.getKey()), render(u, d, zone), dashboardId, zone, link);
            sent++;
        }
        if (!outside.isEmpty()) {
            mail(outside, render(ModuleContext.userOf(setterRow), d, zone), dashboardId, zone, link);
            sent += outside.size();
        }
        if (sent == 0) throw new OoaException("MAIL.NO_RECIPIENT", "Nobody could be sent the dashboard" + (leftOut.isEmpty() ? "" : ": " + String.join("; ", leftOut)),
                "Add an e-mail address to the people (Manage > Users), give them Monitor access, or send to addresses of an allowed domain.");
        return new Sent(sent, leftOut);
    }

    /** Sends one rendering of the dashboard (each widget's figure, or its first ten parts, a link, the same as a PDF). */
    @SuppressWarnings("unchecked")
    private void mail(List<String> to, Map<String, Object> d, String dashboardId, ZoneId zone, String link) {
        String dated = String.valueOf(d.get("name")) + ", " + LocalDate.now(zone).format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH));
        StringBuilder body = new StringBuilder(dated).append("\n\n");
        for (Object o : (List<Object>) d.get("widgets")) {
            Map<String, Object> w = (Map<String, Object>) o;
            if (Boolean.TRUE.equals(w.get("hidden"))) continue;   // about an agent this person may not see
            String title = String.valueOf(w.getOrDefault("title", w.getOrDefault("kpi", w.getOrDefault("metric", "Figure"))));
            if (w.get("error") != null) body.append(title).append(": ").append(w.get("error")).append("\n");
            else if (w.containsKey("value")) body.append(title).append(": ").append(figure(w.get("value"))).append("\n");
            else {
                body.append(title).append(":\n");
                List<Map<String, Object>> pts = (List<Map<String, Object>>) w.getOrDefault("points", List.of());
                for (Map<String, Object> p : pts.subList(0, Math.min(10, pts.size()))) body.append("  ").append(p.get("label")).append(": ").append(figure(p.get("value"))).append("\n");
                if (pts.size() > 10) body.append("  and ").append(pts.size() - 10).append(" more\n");
            }
        }
        body.append("\n").append(link.isEmpty() || link.equals("null") ? "Open it in One CommandCenter: Monitor > Business > Dashboards."
            : "Open it: " + link + "/next/#/business?tab=dashboards&dashboard=" + dashboardId).append("\n");
        // the same figures as a PDF too, to keep or forward
        byte[] pdf = ModuleContext.textPdf(dated, Arrays.asList(body.substring(dated.length() + 2).split("\n", -1)));
        String file = String.valueOf(d.get("name")).replaceAll("[^A-Za-z0-9 ._-]", "_").trim();
        ctx.sendMail(to, "Dashboard: " + d.get("name"), body.toString(), List.of(new ModuleContext.MailAttachment((file.isEmpty() ? "dashboard" : file) + ".pdf", "application/pdf", pdf)));
    }

    private static String figure(Object v) { return v instanceof BigDecimal b ? b.stripTrailingZeros().toPlainString() : v == null ? "-" : String.valueOf(v); }

    /** Each widget's figures: {value} for number, {points: [{label, value}]} for bars, line, table and pie. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> data(User by, String id, String timeZone) {
        ctx.require(by, "analytics.view", "view dashboards");
        Map<String, Object> d = db.one("SELECT * FROM dashboards WHERE id = ? AND deleted IS NULL", id);
        if (d == null) throw notFound("Dashboard");
        if (!mayView(by, d)) throw denied("view this dashboard");
        ZoneId zone;
        try { zone = timeZone == null || timeZone.isBlank() ? ZoneOffset.UTC : ZoneId.of(timeZone); } catch (DateTimeException e) { zone = ZoneOffset.UTC; }
        return render(by, d, zone);
    }

    /** Each widget's figures as this person may see them; a widget about an agent they may not see is a placeholder (BU1). */
    @SuppressWarnings("unchecked")
    Map<String, Object> render(User by, Map<String, Object> d, ZoneId zone) {
        List<Object> out = new ArrayList<>();
        for (Object o : widgetsFor(by, d.get("widgets"))) {
            Map<String, Object> w = (Map<String, Object>) o;
            Map<String, Object> r = new LinkedHashMap<>(w);
            if (Boolean.TRUE.equals(w.get("hidden"))) { r.put("error", "This widget is about an agent you may not see"); out.add(r); continue; }
            try { r.putAll(figures(by, w, zone)); } catch (OoaException e) { r.put("error", e.getMessage()); }
            out.add(r);
        }
        return Map.of("id", d.get("id"), "name", d.get("name"), "widgets", out);
    }

    public Map<String, Object> figures(User by, Map<String, Object> w, ZoneId zone) {
        int days = w.get("days") instanceof Number n ? n.intValue() : 30;
        Instant since = Instant.now().minus(Duration.ofDays(days));
        String bot = w.get("bot") instanceof String b && !b.isBlank() ? b : null;
        String group = String.valueOf(w.getOrDefault("group", "none"));
        String type = String.valueOf(w.getOrDefault("type", "number"));
        if (type.equals("number")) group = "none";
        // rows of (group key, number) for the chosen figure
        List<Object[]> rows = new ArrayList<>();
        String agg;
        if ("runs".equals(w.get("source"))) {
            // monitor review BU6/X3: summed in SQL from the run figures, folders checked in SQL, the pages' own rules
            return WidgetRunFigures.figures(ctx, by, String.valueOf(w.getOrDefault("metric", "runs")), group, type, since, bot, zone);
        } else if ("output".equals(w.get("source"))) {
            // the agent's run outputs (its successful and failed runs), grouped like a KPI
            agg = String.valueOf(w.getOrDefault("agg", "sum"));
            String out = String.valueOf(w.get("kpi"));
            if (bot != null && ctx.mayView(by, bot))
                for (Map<String, Object> r : db.query("SELECT created, outputs FROM runs WHERE bot_path = ? AND created >= ? AND outputs IS NOT NULL ORDER BY created LIMIT 20000", bot, since)) {
                    Object o;
                    try { o = JsonLite.parse(String.valueOf(r.get("outputs"))); } catch (IllegalArgumentException e) { continue; }
                    if (!(o instanceof Map<?, ?> m) || !m.containsKey(out) || m.get(out) == null) continue;
                    Object val = m.get(out);
                    BigDecimal num = val instanceof Number n ? new BigDecimal(String.valueOf(n)) : null;
                    if (num == null && !group.equals("value") && (!agg.equals("count") || Values.text(val) == null || Values.text(val).isBlank())) continue;   // an empty value is no value
                    rows.add(new Object[]{ key(group, toInstant(r.get("created")), zone, bot, Values.text(val)), num == null ? BigDecimal.ONE : num });
                }
        } else {
            agg = String.valueOf(w.getOrDefault("agg", "sum"));
            String kpi = String.valueOf(w.get("kpi"));
            List<Map<String, Object>> vals = bot == null
                ? db.query("SELECT run_id, bot_path, num, text_value, ts FROM kpi_values WHERE name = ? AND ts >= ? ORDER BY ts", kpi, since)
                : db.query("SELECT run_id, bot_path, num, text_value, ts FROM kpi_values WHERE name = ? AND ts >= ? AND bot_path = ? ORDER BY ts", kpi, since, bot);
            // group by the value of another KPI of the same run (amount by category), or by this KPI's own value
            Map<Object, String> byRun = new HashMap<>();
            if (group.equals("value") && w.get("by") instanceof String byKpi && !byKpi.isBlank())
                for (Map<String, Object> o : db.query("SELECT run_id, text_value FROM kpi_values WHERE name = ? AND ts >= ?", byKpi, since)) byRun.put(o.get("run_id"), (String) o.get("text_value"));
            for (Map<String, Object> v0 : vals) {
                Map<String, Object> v = v0;
                if (!byRun.isEmpty()) { v = new HashMap<>(v0); v.put("text_value", byRun.getOrDefault(v0.get("run_id"), "(none)")); }
                if (!ctx.mayView(by, (String) v.get("bot_path"))) continue;
                BigDecimal num = v.get("num") == null ? null : new BigDecimal(String.valueOf(v.get("num")));
                if (num == null && !group.equals("value") && (!agg.equals("count") || v0.get("text_value") == null || String.valueOf(v0.get("text_value")).isBlank())) continue;
                rows.add(new Object[]{ key(group, toInstant(v.get("ts")), zone, v.get("bot_path"), v.get("text_value")), num == null ? BigDecimal.ONE : num });
            }
            if (group.equals("value")) agg = agg.equals("count") ? "count" : agg;
        }
        Map<String, List<BigDecimal>> grouped = new TreeMap<>();
        for (Object[] r : rows) grouped.computeIfAbsent((String) r[0], k -> new ArrayList<>()).add((BigDecimal) r[1]);
        String how = agg;
        if (type.equals("number")) {
            List<BigDecimal> all = grouped.getOrDefault("", List.of());
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("value", aggregate(how, all));   // null when there is nothing to average
            one.put("count", all.size());
            return one;
        }
        List<Map<String, Object>> points = new ArrayList<>();
        grouped.forEach((k, v) -> { Map<String, Object> p = new LinkedHashMap<>(); p.put("label", k); p.put("value", aggregate(how, v)); points.add(p); });
        if (group.equals("value") || group.equals("agent"))
            points.sort((x, y) -> x.get("value") == null ? 1 : y.get("value") == null ? -1 : ((BigDecimal) y.get("value")).compareTo((BigDecimal) x.get("value")));
        return Map.of("points", points.size() > 100 ? points.subList(0, 100) : points);
    }

    private static Instant toInstant(Object ts) { return ts instanceof Instant i ? i : Instant.parse(String.valueOf(ts)); }

    public static String key(String group, Instant ts, ZoneId zone, Object bot, Object text) {
        LocalDate d = ts.atZone(zone).toLocalDate();
        return switch (group) {
            case "day" -> d.toString();
            case "week" -> d.get(IsoFields.WEEK_BASED_YEAR) + "-W" + String.format("%02d", d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
            case "month" -> d.withDayOfMonth(1).toString().substring(0, 7);
            case "value" -> text == null ? "(empty)" : String.valueOf(text);
            case "agent" -> String.valueOf(bot).replaceAll("\\.flow\\.json$", "");
            default -> "";
        };
    }

    public static BigDecimal aggregate(String agg, List<BigDecimal> v) {
        if (v.isEmpty()) return agg.equals("count") || agg.equals("sum") ? BigDecimal.ZERO : null;
        return switch (agg) {
            case "count" -> BigDecimal.valueOf(v.size());
            case "avg" -> v.stream().reduce(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal.valueOf(v.size()), 2, RoundingMode.HALF_UP);
            case "rate" -> v.stream().reduce(BigDecimal.ZERO, BigDecimal::add).multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(v.size()), 1, RoundingMode.HALF_UP);
            case "min" -> v.stream().min(BigDecimal::compareTo).orElse(null);
            case "max" -> v.stream().max(BigDecimal::compareTo).orElse(null);
            case "last" -> v.get(v.size() - 1);
            default -> v.stream().reduce(BigDecimal.ZERO, BigDecimal::add).setScale(Math.min(2, Math.max(0, v.stream().mapToInt(BigDecimal::scale).max().orElse(0))), RoundingMode.HALF_UP);
        };
    }
}
