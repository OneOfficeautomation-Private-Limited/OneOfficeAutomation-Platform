package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.ControlRoom.User;

import java.io.IOException;
import java.util.*;

/**
 * Manage review AU3/AU4: exporting the audit trail and the Who filter's list of people.
 * <p>An export is fixed at the newest record when it starts (its top) and pages by sequence number below it, so
 * records written while it runs never give duplicates or gaps. It stops at {@link #MAX} records and says so: the
 * plan tells how many records match, and the server sends that in the reply's headers before the rows. Exporting
 * needs its own permission (audit.export), and the export is itself recorded.
 */
public final class AuditExport {
    private AuditExport() { }

    /** The most records one export holds. */
    public static final int MAX = 50_000;
    /** Records read at a time. */
    static final int PAGE = 1000;
    static final List<String> COLUMNS = List.of("seq", "ts", "actor", "action", "object_type", "object_id", "result", "ip", "details");

    /** Where an export starts (the newest record then), how many records match below it, and whether it is cut at MAX. */
    public record Plan(long top, long matching, int max) {
        public boolean cut() { return matching > max; }
        public long records() { return Math.min(matching, max); }
    }

    public static Plan plan(ControlRoom cr, User by, Map<String, String> f) { return plan(cr, by, f, MAX); }

    /** The plan with another limit (tests). */
    static Plan plan(ControlRoom cr, User by, Map<String, String> f, int max) {
        cr.require(by, "audit.export", "export the audit trail");
        Map<String, Object> last = cr.db.one("SELECT seq FROM audit ORDER BY seq DESC LIMIT 1");
        long top = last == null ? 0 : ((Number) last.get("seq")).longValue();
        Map<String, String> q = new HashMap<>(f);
        q.put("top_seq", String.valueOf(top)); q.put("limit", "1"); q.put("offset", "0");
        q.remove("before_seq"); q.remove("after_seq"); q.remove("total");
        long matching = ((Number) cr.auditSearch(by, q).get("total")).longValue();
        return new Plan(top, matching, max);
    }

    /** Writes the CSV (header row, then the records newest or oldest first) and records the export. Returns how many records it wrote. */
    @SuppressWarnings("unchecked")
    public static int write(ControlRoom cr, User by, Map<String, String> f, Plan plan, Appendable out, String ip) throws IOException {
        out.append(Platform.Csv.row(List.of("seq", "time", "actor", "action", "object_type", "object_id", "result", "ip", "details")));
        boolean oldest = "oldest".equals(f.get("sort"));
        long cursor = oldest ? 0 : plan.top() + 1;
        int got = 0;
        while (got < plan.max() && plan.top() > 0) {
            int want = Math.min(PAGE, plan.max() - got);
            Map<String, String> q = new HashMap<>(f);
            q.remove("before_seq"); q.remove("after_seq");
            q.put("top_seq", String.valueOf(plan.top()));
            q.put(oldest ? "after_seq" : "before_seq", String.valueOf(cursor));
            q.put("limit", String.valueOf(want)); q.put("offset", "0"); q.put("total", "no");
            List<Map<String, Object>> rows = (List<Map<String, Object>>) cr.auditSearch(by, q).get("records");
            for (Map<String, Object> r : rows) {
                List<String> cells = new ArrayList<>();
                for (String k : COLUMNS) cells.add(r.get(k) == null ? "" : String.valueOf(r.get(k)));
                out.append(Platform.Csv.row(cells));
            }
            got += rows.size();
            if (rows.isEmpty()) break;
            cursor = ((Number) rows.get(rows.size() - 1).get("seq")).longValue();
            if (rows.size() < want) break;
        }
        Map<String, Object> det = new LinkedHashMap<>();
        det.put("records", got); det.put("filters", new TreeMap<>(f)); det.put("up_to_seq", plan.top());
        if (plan.cut()) { det.put("cut_at", plan.max()); det.put("matching", plan.matching()); }
        cr.audit.record(by.username(), "audit.export", "audit", null, det, "ok", ip);
        return got;
    }

    /** The people (and System, runners) in the audit trail whose name holds q, for the Who filter: at most limit (200). */
    public static List<String> actors(ControlRoom cr, User by, String q, int limit) {
        cr.require(by, "audit.view", "view the audit trail");
        String like = "%" + (q == null ? "" : q.trim().toLowerCase(Locale.ROOT)) + "%";
        List<String> out = new ArrayList<>();
        for (Map<String, Object> r : cr.db.query("SELECT DISTINCT actor FROM audit WHERE LOWER(actor) LIKE ? ORDER BY actor LIMIT " + Math.max(1, Math.min(200, limit)), like))
            out.add(String.valueOf(r.get("actor")));
        return out;
    }
}
