package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.controlroom.module.ModuleContext;

import java.util.List;
import java.util.Map;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Each idea's stage history (C8, W4): who moved it, from which stage to which, when, why (the reason they gave, or an
 * approver's decision) and with which action; reassignments, plan changes and test rounds are kept too (from = to). Kept in idea_history; written by every move, whether from the form, the board or an approval.
 */
public final class IdeaHistory {
    private final ModuleContext ctx;

    public IdeaHistory(ModuleContext ctx) { this.ctx = ctx; }

    public void record(String ideaId, String from, String to, String by, String reason) { record(ideaId, from, to, by, reason, null); }

    /** One entry; action is the workflow's (forward, back, reject, hold, resume, withdraw, decommission, reopen, move, reassign, plan, test). */
    public void record(String ideaId, String from, String to, String by, String reason, String action) {
        String why = reason == null || reason.isBlank() ? null : reason.length() > 1000 ? reason.substring(0, 1000) : reason;
        ctx.db().update("INSERT INTO idea_history (id, idea_id, from_stage, to_stage, reason, by_user, moved_at, action) VALUES (?,?,?,?,?,?,?,?)",
                id("ihs"), ideaId, from, to, why, by, now(), action);
    }

    public List<Map<String, Object>> list(String ideaId) {
        return ctx.db().query("SELECT from_stage, to_stage, reason, by_user, moved_at, action FROM idea_history WHERE idea_id = ? ORDER BY moved_at, id", ideaId);
    }
}
