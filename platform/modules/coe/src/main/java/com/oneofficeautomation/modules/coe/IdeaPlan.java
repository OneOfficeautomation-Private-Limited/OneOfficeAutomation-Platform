package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Stage dates (W8, 21 Dec 2026). Each stage of an idea has the dates it actually came in and went out (from the stage
 * history, never typed) and a planned start and due date. Planned dates are filled in from the stages' time limits
 * when the idea reaches its first "approved" stage (each stage after the one it is in starts the day the one before is
 * due), and the assignee or a manager may change them, with a reason kept in the history. The plan is kept on the idea
 * as JSON: {stage: {"start": "2027-01-04", "end": "2027-01-15"}}. Days are calendar days, in UTC.
 */
public final class IdeaPlan {
    private IdeaPlan() { }

    /** A time as the database gives it back (an ISO text) or as kept in memory; null when there is none or it cannot be read. */
    static Instant instant(Object o) {
        if (o instanceof Instant t) return t;
        if (o instanceof java.util.Date d) return d.toInstant();
        if (o == null || String.valueOf(o).isBlank()) return null;
        try { return Instant.parse(String.valueOf(o).trim()); }
        catch (RuntimeException e) {
            try { return java.sql.Timestamp.valueOf(String.valueOf(o).trim()).toInstant(); } catch (RuntimeException e2) { return null; }
        }
    }

    static LocalDate today() { return LocalDate.now(ZoneOffset.UTC); }

    static LocalDate day(Instant t) { return t == null ? null : t.atZone(ZoneOffset.UTC).toLocalDate(); }

    @SuppressWarnings("unchecked")
    static Map<String, Map<String, Object>> parse(Object raw) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        if (raw == null || String.valueOf(raw).isBlank()) return out;
        try {
            if (JsonLite.parse(String.valueOf(raw)) instanceof Map<?, ?> m)
                for (Map.Entry<?, ?> e : m.entrySet()) if (e.getValue() instanceof Map<?, ?> d) out.put(String.valueOf(e.getKey()), new LinkedHashMap<>((Map<String, Object>) d));
        } catch (RuntimeException ignored) { /* an unreadable plan counts as none */ }
        return out;
    }

    static LocalDate date(Object o) {
        if (o == null || String.valueOf(o).isBlank()) return null;
        try { return LocalDate.parse(String.valueOf(o).trim()); } catch (RuntimeException e) { return null; }
    }

    /**
     * Fills the planned dates the plan does not have, for every stage from the current one on (closed stages left out):
     * each starts when the one before is due and lasts its time limit (a stage with no limit: one day).
     */
    static Map<String, Map<String, Object>> fill(Map<String, Map<String, Object>> plan, List<Map<String, Object>> stages, String current, LocalDate from) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>(plan);
        boolean on = false;
        LocalDate start = from;
        for (Map<String, Object> s : stages) {
            String key = String.valueOf(s.get("key"));
            if (key.equals(current)) on = true;
            if (!on || "closed".equals(s.get("kind"))) continue;
            Map<String, Object> have = out.get(key);
            LocalDate hs = have == null ? null : date(have.get("start")), he = have == null ? null : date(have.get("end"));
            int days = s.get("limit_days") instanceof Number n ? n.intValue() : 1;
            LocalDate st = hs != null ? hs : start, en = he != null ? he : st.plusDays(days);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("start", st.toString());
            d.put("end", en.toString());
            out.put(key, d);
            start = en;
        }
        return out;
    }

    /** A checked plan from the console ({stage: {start, end}}), merged over the one the idea has. */
    @SuppressWarnings("unchecked")
    static Map<String, Map<String, Object>> merge(Map<String, Map<String, Object>> have, Object raw, Set<String> stageKeys) {
        if (!(raw instanceof Map<?, ?> in)) throw new OoaException("CR.BAD_INPUT", "The planned dates are not in the right form", "Give each stage a start and a due date.");
        Map<String, Map<String, Object>> out = new LinkedHashMap<>(have);
        for (Map.Entry<?, ?> e : in.entrySet()) {
            String k = String.valueOf(e.getKey());
            if (!stageKeys.contains(k)) throw new OoaException("CR.BAD_INPUT", "There is no stage " + k, "Plan only the stages in the workflow.");
            if (e.getValue() == null) { out.remove(k); continue; }
            if (!(e.getValue() instanceof Map<?, ?> d)) throw new OoaException("CR.BAD_INPUT", "The dates of " + k + " are not in the right form", "Give a start and a due date.");
            Map<String, Object> dm = (Map<String, Object>) d;
            LocalDate st = date(dm.get("start")), en = date(dm.get("end"));
            if ((dm.get("start") != null && !String.valueOf(dm.get("start")).isBlank() && st == null) || (dm.get("end") != null && !String.valueOf(dm.get("end")).isBlank() && en == null))
                throw new OoaException("CR.BAD_INPUT", "A planned date is a date such as 2027-03-31", "Pick the dates from the calendar.");
            if (st != null && en != null && en.isBefore(st)) throw new OoaException("CR.BAD_INPUT", "The due date of " + k + " is before its start", "Pick a due date on or after the start.");
            Map<String, Object> keep = new LinkedHashMap<>();
            if (st != null) keep.put("start", st.toString());
            if (en != null) keep.put("end", en.toString());
            if (keep.isEmpty()) out.remove(k); else out.put(k, keep);
        }
        return out;
    }

    /** When the stage the idea is in is due: its planned due date, else the day it came in plus the stage's limit. */
    static LocalDate due(Map<String, Map<String, Object>> plan, Map<String, Object> stage, Instant entered) {
        if (stage == null || "closed".equals(stage.get("kind")) || "live".equals(stage.get("kind"))) return null;
        Map<String, Object> p = plan.get(String.valueOf(stage.get("key")));
        LocalDate planned = p == null ? null : date(p.get("end"));
        if (planned != null) return planned;
        if (entered != null && stage.get("limit_days") instanceof Number n) return day(entered).plusDays(n.intValue());
        return null;
    }

    static long daysSince(Instant t) { return t == null ? 0 : Math.max(0, ChronoUnit.DAYS.between(day(t), today())); }

    /**
     * The idea's stages with their dates, in the workflow's order (closed stages only when the idea is in one):
     * [{key, name, kind, colour, actual_in, actual_out, planned_start, planned_end, current, late, days}].
     */
    static List<Map<String, Object>> timeline(List<Map<String, Object>> stages, List<Map<String, Object>> history, Map<String, Map<String, Object>> plan,
                                             String current, Instant enteredCurrent) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> s : stages) {
            String key = String.valueOf(s.get("key"));
            boolean isCurrent = key.equals(current);
            if ("closed".equals(s.get("kind")) && !isCurrent) continue;
            // the latest time it came in, and the next move after that
            Instant in = null, outAt = null;
            for (int i = 0; i < history.size(); i++) {
                Map<String, Object> h = history.get(i);
                Instant t = instant(h.get("moved_at"));
                if (key.equals(h.get("to_stage")) && !key.equals(h.get("from_stage")) && t != null) {
                    in = t;
                    outAt = null;
                    for (int j = i + 1; j < history.size(); j++) {
                        Map<String, Object> n = history.get(j);
                        Instant o = instant(n.get("moved_at"));
                        if (key.equals(n.get("from_stage")) && !key.equals(n.get("to_stage")) && o != null) { outAt = o; break; }
                    }
                }
            }
            if (isCurrent && enteredCurrent != null) { in = enteredCurrent; outAt = null; }
            Map<String, Object> p = plan.get(key);
            LocalDate ps = p == null ? null : date(p.get("start")), pe = p == null ? null : date(p.get("end"));
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("key", key); r.put("name", s.get("name")); r.put("kind", s.get("kind")); r.put("colour", s.get("colour"));
            r.put("actual_in", in == null ? null : day(in).toString());
            r.put("actual_out", outAt == null ? null : day(outAt).toString());
            r.put("planned_start", ps == null ? null : ps.toString());
            r.put("planned_end", pe == null ? null : pe.toString());
            r.put("current", isCurrent);
            LocalDate end = outAt != null ? day(outAt) : isCurrent ? today() : null;
            r.put("late", pe != null && end != null && end.isAfter(pe) ? ChronoUnit.DAYS.between(pe, end) : 0);
            r.put("days", in == null ? null : ChronoUnit.DAYS.between(day(in), outAt != null ? day(outAt) : today()));
            out.add(r);
        }
        return out;
    }

    static String write(Map<String, Map<String, Object>> plan) { return plan.isEmpty() ? null : JsonLite.write(plan); }
}
