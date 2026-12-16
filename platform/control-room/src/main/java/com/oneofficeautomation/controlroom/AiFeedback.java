package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.packages.AiBridge;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Instant;
import java.util.*;

/**
 * People's feedback on AI answers (Phase 4.13, Q21): thumbs up or down, with an optional comment, on One Chat's
 * answers, "Why did this fail?", the Studio assistant's suggestions and an AI agent step's outputs in the run view.
 * POST /api/ai/feedback keeps it in ai_feedback (schema 57) with a snapshot of the question and the answer, each with
 * personal data masked and cut at 2,000 characters, and audits it (ai.feedback, without the texts). The same person
 * giving feedback on the same answer again (the same kind and ref) changes it. Feedback on a run's answers needs View
 * on the run, and takes the agent from the run, never from the caller. Kept ai_feedback_retention_days (Platform).
 */
public final class AiFeedback {
    /** What the feedback is about. */
    public static final List<String> KINDS = List.of("chat", "run_explain", "studio_assistant", "agent_step");
    static final int TEXT_MAX = 2000, COMMENT_MAX = 1000;
    private final ControlRoom cr;

    public AiFeedback(ControlRoom cr) { this.cr = cr; }

    public Map<String, Object> save(User by, Map<String, Object> b, String ip) {
        String kind = text(b.get("kind"));
        if (kind == null || !KINDS.contains(kind))
            throw new OoaException("CR.BAD_INPUT", "kind is one of " + String.join(", ", KINDS), "Say which kind of AI answer the feedback is about.");
        int rating = rating(b.get("rating"));
        String runId = cut(text(b.get("run_id")), 40), stepId = cut(text(b.get("step_id")), 200), botPath = null;
        if ((kind.equals("run_explain") || kind.equals("agent_step")) && runId == null)
            throw new OoaException("CR.BAD_INPUT", "Feedback on a run's answer needs its run_id", "Give the run the answer belongs to.");
        if (kind.equals("agent_step") && stepId == null)
            throw new OoaException("CR.BAD_INPUT", "Feedback on an AI agent step needs its step_id", "Give the step the answer came from.");
        if (runId != null) {
            cr.require(by, "runs.view", "give feedback on a run's AI answers");
            Map<String, Object> run = cr.db.one("SELECT bot_path FROM runs WHERE id = ?", runId);
            if (run == null) throw ControlRoom.notFound("The run " + runId);
            botPath = String.valueOf(run.get("bot_path"));
            cr.folders.require(by, botPath, "view", "give feedback on this agent's AI answers");
        }
        String ref = cut(text(b.get("ref")), 200);
        String comment = cut(masked(b.get("comment"), COMMENT_MAX), COMMENT_MAX);
        String question = cut(masked(b.get("question"), TEXT_MAX), TEXT_MAX), answer = cut(masked(b.get("answer"), TEXT_MAX), TEXT_MAX);
        String connection = cut(text(b.get("connection")), 60);
        Instant now = Instant.now();
        Map<String, Object> had = ref == null ? null : cr.db.one("SELECT id FROM ai_feedback WHERE username = ? AND kind = ? AND ref = ?", by.username(), kind, ref);
        String id;
        if (had != null) {
            id = String.valueOf(had.get("id"));
            // a comment sent after the thumbs keeps the snapshot; a new thumbs keeps the comment
            cr.db.update("UPDATE ai_feedback SET ts = ?, rating = ?, comment_text = COALESCE(?, comment_text), question = COALESCE(?, question), answer = COALESCE(?, answer), "
                    + "connection = COALESCE(?, connection) WHERE id = ?", now, rating, comment, question, answer, connection, id);
        } else {
            id = ControlRoom.id("fb");
            cr.db.update("INSERT INTO ai_feedback (id, ts, username, kind, rating, comment_text, ref, run_id, bot_path, step_id, connection, question, answer) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    id, now, by.username(), kind, rating, comment, ref, runId, botPath, stepId, connection, question, answer);
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("kind", kind);
        details.put("rating", rating);
        if (runId != null) details.put("run_id", runId);
        if (stepId != null) details.put("step_id", stepId);
        details.put("comment", comment != null);
        cr.audit.record(by.username(), "ai.feedback", "ai", id, details, "ok", ip);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("kind", kind);
        out.put("rating", rating);
        out.put("changed", had != null);
        return out;
    }

    /** 1 (up) or -1 (down); "up" and "down" too. */
    static int rating(Object v) {
        if (v instanceof Number n && (n.intValue() == 1 || n.intValue() == -1) && n.doubleValue() == n.intValue()) return n.intValue();
        if ("up".equals(v)) return 1;
        if ("down".equals(v)) return -1;
        throw new OoaException("CR.BAD_INPUT", "rating is 1 (helpful) or -1 (not helpful)", "Send 1 or -1.");
    }

    /** A text with personal data masked (long texts are cut first, so masking stays quick). */
    private static String masked(Object v, int max) {
        String s = text(v);
        if (s == null) return null;
        if (s.length() > max * 4) s = s.substring(0, max * 4);
        return AiBridge.maskPersonalData(s);
    }

    private static String text(Object v) { if (v == null) return null; String s = String.valueOf(v).trim(); return s.isEmpty() ? null : s; }
    private static String cut(String s, int max) { return s == null || s.length() <= max ? s : s.substring(0, max); }
}
