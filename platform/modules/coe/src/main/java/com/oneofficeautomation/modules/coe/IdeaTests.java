package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Test rounds kept with an idea (W6): in each testing stage (SIT, UAT), the person testing records a round: how many
 * tests passed and failed, whether the round passed, notes (the defects found) and who and when. Evidence goes in the
 * idea's files. The exit checks read the latest round of the stage: test_passed needs it passed; signed_off needs it
 * passed and recorded by the idea's business owner (or, with no owner named, someone who may manage ideas), and never by
 * its builder (W5, R4). Who may record is decided by the workflow (Ideas.recordTest).
 */
public final class IdeaTests {
    private final ModuleContext ctx;

    public IdeaTests(ModuleContext ctx) { this.ctx = ctx; }

    public List<Map<String, Object>> list(String ideaId) {
        return ctx.db().query("SELECT id, stage, round_no, passed, failed, result, notes, tester, tested_at FROM idea_tests WHERE idea_id = ? ORDER BY tested_at, id", ideaId);
    }

    /** The latest round recorded in a stage since the idea last came into it, or null. */
    public Map<String, Object> latest(String ideaId, String stage, java.time.Instant since) {
        List<Map<String, Object>> l = since == null
                ? ctx.db().query("SELECT stage, round_no, result, tester, tested_at FROM idea_tests WHERE idea_id = ? AND stage = ? ORDER BY tested_at DESC, id DESC", ideaId, stage)
                : ctx.db().query("SELECT stage, round_no, result, tester, tested_at FROM idea_tests WHERE idea_id = ? AND stage = ? AND tested_at >= ? ORDER BY tested_at DESC, id DESC", ideaId, stage, since);
        return l.isEmpty() ? null : l.get(0);
    }

    static Integer count(Object o, String what) {
        if (o == null || String.valueOf(o).isBlank()) return null;
        long v;
        try { v = o instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(o).trim()); }
        catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", "The " + what + " is a whole number", "Give the number of tests, such as 18."); }
        if (v < 0 || v > 1_000_000) throw new OoaException("CR.BAD_INPUT", "The " + what + " is from 0 to 1,000,000", "Give the number of tests, such as 18.");
        return (int) v;
    }

    /** Records a round; returns it. */
    public Map<String, Object> add(String ideaId, String stage, String tester, Map<String, Object> b) {
        String result = b.get("result") == null ? "" : String.valueOf(b.get("result")).trim();
        if (!result.equals("passed") && !result.equals("failed"))
            throw new OoaException("CR.BAD_INPUT", "A test round passed or failed", "Choose Passed or Failed.");
        Integer passed = count(b.get("passed"), "number of tests passed"), failed = count(b.get("failed"), "number of tests failed");
        String notes = b.get("notes") == null ? null : String.valueOf(b.get("notes")).trim();
        if (notes != null && notes.length() > 2000) throw new OoaException("CR.BAD_INPUT", "The notes are up to 2000 characters", "Put longer notes in a file on the idea.");
        if (result.equals("failed") && (notes == null || notes.isEmpty()))
            throw new OoaException("CR.BAD_INPUT", "Say what failed", "Write the defects found in the notes; they go with the idea when it is sent back.");
        long round = ctx.count("SELECT COUNT(*) AS n FROM idea_tests WHERE idea_id = ? AND stage = ?", ideaId, stage) + 1;
        String id = id("itr");
        ctx.db().update("INSERT INTO idea_tests (id, idea_id, stage, round_no, passed, failed, result, notes, tester, tested_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
                id, ideaId, stage, (int) round, passed, failed, result, notes == null || notes.isEmpty() ? null : notes, tester, now());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id); out.put("stage", stage); out.put("round_no", round); out.put("result", result);
        return out;
    }

    public void deleteAll(String ideaId) { ctx.db().update("DELETE FROM idea_tests WHERE idea_id = ?", ideaId); }
}
