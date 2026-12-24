package com.oneofficeautomation.modules.insights;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Monitor review AL4: what people do with an alert. Acknowledging is its own permission (alerts.acknowledge; rule
 * managers and administrators have it, the viewer role does not) and may carry a comment; the person who acknowledged
 * (or a rule manager) can undo it. Someone can say they are on it (taken_by) or let it go, and anyone who may act on
 * alerts can add a comment. Every step is kept in the alert's history (alert_events), with what the server did:
 * raised, sent, escalated, cleared.
 */
public final class AlertActions {
    private final ModuleContext ctx;
    private final Db db;
    private final AlertAudience audience;

    public AlertActions(ModuleContext ctx, AlertAudience audience) { this.ctx = ctx; this.db = ctx.db(); this.audience = audience; }

    /** One step in an alert's history; a step in the same millisecond as the last one is kept just after it, so the order stays. */
    static void history(Db db, String alertId, String actor, String action, String detail) {
        String d = detail == null ? null : detail.length() > 1000 ? detail.substring(0, 1000) : detail;
        java.time.Instant at = now();
        Map<String, Object> last = db.one("SELECT at FROM alert_events WHERE alert_id = ? ORDER BY at DESC LIMIT 1", alertId);
        if (last != null) {
            java.time.Instant after = java.time.Instant.parse(String.valueOf(last.get("at"))).plusMillis(1);
            if (after.isAfter(at)) at = after;
        }
        db.update("INSERT INTO alert_events (id, alert_id, at, actor, action, detail) VALUES (?,?,?,?,?,?)", id("alev"), alertId, at, actor, action, d);
    }

    private void requireAct(User by, String what) {
        if (!ctx.can(by, "alerts.acknowledge") && !ctx.can(by, "alerts.manage")) throw denied(what);
    }

    private static String comment(Object c) {
        if (c == null || String.valueOf(c).isBlank()) return null;
        String s = String.valueOf(c).strip();
        if (s.length() > 1000) throw new OoaException("CR.BAD_INPUT", "A comment has at most 1,000 characters", "Shorten the comment.");
        return s;
    }

    /** The alert, when it exists and this person may see it; else not found (so its existence is not told). */
    Map<String, Object> visibleAlert(User by, String id) {
        Map<String, Object> a = db.one("SELECT * FROM alerts WHERE id = ?", id);
        if (a == null || !audience.visible(by, a)) throw notFound("Alert");
        return a;
    }

    /** Marks open alerts as seen, with an optional comment: an event alert is then done; one on a state stays until its state ends. */
    public Map<String, Object> acknowledge(User by, List<?> ids, Object commentText, String ip) {
        ctx.require(by, "analytics.view", "acknowledge alerts");
        requireAct(by, "acknowledge alerts");
        String c = comment(commentText);
        int n = 0;
        for (Object o : ids) {
            String id = String.valueOf(o);
            Map<String, Object> a = db.one("SELECT * FROM alerts WHERE id = ? AND status = 'open'", id);
            if (a == null || !audience.visible(by, a)) continue;
            int k = db.update("UPDATE alerts SET status = 'acknowledged', acknowledged = ?, acknowledged_by = ?, ack_comment = ?, taken_by = COALESCE(taken_by, ?) WHERE id = ? AND status = 'open'",
                    now(), by.username(), c, by.username(), id);
            if (k == 0) continue;
            n += k;
            history(db, id, by.username(), "acknowledged", c);
            ctx.audit(by.username(), "alert.acknowledge", "alert", id, c == null ? null : Map.of("comment", c), "ok", ip);
        }
        return Map.of("acknowledged", n);
    }

    /** Opens an acknowledged alert again: the person who acknowledged it, or a rule manager. */
    public Map<String, Object> undo(User by, String id, String ip) {
        requireAct(by, "acknowledge alerts");
        Map<String, Object> a = visibleAlert(by, id);
        if (!"acknowledged".equals(a.get("status"))) throw new OoaException("CR.CONFLICT", "The alert is not acknowledged", "Refresh the list; it may have cleared or been opened again.");
        if (!by.username().equals(a.get("acknowledged_by")) && !ctx.can(by, "alerts.manage")) throw denied("undo someone else's acknowledgement");
        // acknowledging put the person on it; undoing takes them off again, unless they had said "I'm on it" themselves
        Map<String, Object> last = db.one("SELECT action FROM alert_events WHERE alert_id = ? AND actor = ? AND action IN ('taken', 'released') ORDER BY at DESC, id DESC LIMIT 1", id, a.get("acknowledged_by"));
        boolean byAck = a.get("taken_by") != null && a.get("taken_by").equals(a.get("acknowledged_by")) && (last == null || !"taken".equals(last.get("action")));
        db.update("UPDATE alerts SET status = 'open', acknowledged = NULL, acknowledged_by = NULL, ack_comment = NULL, taken_by = ? WHERE id = ? AND status = 'acknowledged'", byAck ? null : a.get("taken_by"), id);
        history(db, id, by.username(), "reopened", "acknowledged by " + a.get("acknowledged_by") + " before");
        ctx.audit(by.username(), "alert.reopen", "alert", id, null, "ok", ip);
        return Map.of("ok", true);
    }

    /** Says who is on it: the person themselves (take), or nobody (release). */
    public Map<String, Object> take(User by, String id, boolean release, String ip) {
        requireAct(by, "take alerts");
        Map<String, Object> a = visibleAlert(by, id);
        if ("cleared".equals(a.get("status"))) throw new OoaException("CR.CONFLICT", "The alert has cleared", "Nothing to do: what it was about has ended.");
        if (release && a.get("taken_by") != null && !by.username().equals(a.get("taken_by")) && !ctx.can(by, "alerts.manage"))
            throw denied("let go of an alert someone else is on");
        db.update("UPDATE alerts SET taken_by = ? WHERE id = ?", release ? null : by.username(), id);
        history(db, id, by.username(), release ? "released" : "taken", null);
        ctx.audit(by.username(), release ? "alert.release" : "alert.take", "alert", id, null, "ok", ip);
        return Map.of("taken_by", release ? "" : by.username());
    }

    /** Adds a comment to the alert's history. */
    public Map<String, Object> comment(User by, String id, Object text, String ip) {
        requireAct(by, "comment on alerts");
        visibleAlert(by, id);
        String c = comment(text);
        if (c == null) throw new OoaException("CR.BAD_INPUT", "The comment is empty", "Type what you found or did.");
        history(db, id, by.username(), "comment", c);
        ctx.audit(by.username(), "alert.comment", "alert", id, null, "ok", ip);
        return Map.of("ok", true);
    }

    /** The alert and its history, oldest first, for people who may see it. */
    public Map<String, Object> history(User by, String id) {
        ctx.require(by, "analytics.view", "view alerts");
        Map<String, Object> a = new LinkedHashMap<>(visibleAlert(by, id));
        a.remove("open_key");
        List<Map<String, Object>> steps = new ArrayList<>();
        steps.add(new LinkedHashMap<>(Map.of("at", String.valueOf(a.get("raised")), "actor", "system", "action", "raised", "detail", String.valueOf(a.get("message")))));
        steps.addAll(db.query("SELECT at, actor, action, detail FROM alert_events WHERE alert_id = ? ORDER BY at, id", id));
        return Map.of("alert", a, "history", steps);
    }
}
