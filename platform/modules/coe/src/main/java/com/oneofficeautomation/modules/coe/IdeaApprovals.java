package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * The optional approval step before a stage (C14): a stage in Settings may ask for approval; moving an idea into it then
 * opens an approval task in the Task inbox for the stage's approvers (default: administrators) instead of moving it. The
 * idea shows "waiting for approval" until an approver decides; approved, it moves (and the history says who approved
 * and why); rejected, it stays where it was. The decision (who, when, the comment) is kept on the idea. Nobody approves
 * their own request. Tasks are of the stage idea_approval, which this module registers with the Task inbox.
 */
public final class IdeaApprovals {
    public static final String STAGE = "idea_approval";

    /** What happens once an approver decides: the idea moves (approved) or stays (rejected). */
    interface Decided { void apply(String ideaId, String toStage, boolean approved, User approver, String comment, String ip); }

    private final ModuleContext ctx;

    public IdeaApprovals(ModuleContext ctx, Decided decided) {
        this.ctx = ctx;
        ctx.taskStage(STAGE, new ModuleContext.TaskStage() {
            public void checkComplete(User u, Map<String, Object> task) {
                if (u.username().equals(data(task).get("requested_by")))
                    throw new OoaException("CR.FORBIDDEN", "You cannot approve your own request", "Someone else among the approvers decides it.");
            }
            public String decided(Map<String, Object> task, User u, String outcome, String comment, String ip) {
                Map<String, Object> d = data(task);
                decided.apply(String.valueOf(d.get("idea_id")), String.valueOf(d.get("to_stage")), "approved".equals(outcome), u, comment, ip);
                return null;
            }
        });
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> data(Map<String, Object> task) {
        try { return task.get("data") instanceof String s && JsonLite.parse(s) instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of(); }
        catch (RuntimeException e) { return Map.of(); }
    }

    /** Opens the approval task; returns its id. */
    public String request(User by, Map<String, Object> idea, Map<String, Object> stage, String reason) {
        String taskId = id("task"), ideaId = String.valueOf(idea.get("id"));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("idea_id", ideaId);
        data.put("to_stage", stage.get("key"));
        data.put("requested_by", by.username());
        data.put("link", "#/ideas?idea=" + ideaId);
        String title = "Approve the idea " + idea.get("title") + " for " + stage.get("name");
        String description = by.username() + " asks to move the automation idea " + idea.get("title") + " to " + stage.get("name") + "."
                + (reason == null || reason.isBlank() ? "" : " Why: " + reason);
        String assignee = String.valueOf(stage.get("approvers"));
        if (assignee.isBlank()) assignee = "role:admin";
        ctx.db().update("INSERT INTO human_tasks (id, workflow_run_id, stage, kind, title, description, data, assignee, status, created) VALUES (?,?,?,?,?,?,?,?,?,?)",
                taskId, null, STAGE, "approval", cut(title, 300), cut(description, 4000), JsonLite.write(data), cut(assignee, 300), "open", now());
        try { ctx.notifyTaskCreated(taskId, "approval", title, assignee, null, data); }
        catch (RuntimeException ignored) { /* the task is in the inbox; a failed e-mail does not stop the request */ }
        return taskId;
    }

    /** Takes back an open request (the idea was moved elsewhere or deleted). */
    public void cancel(String taskId) {
        if (taskId == null) return;
        ctx.db().update("UPDATE human_tasks SET status = 'cancelled', outcome = 'cancelled', completed = ?, completed_by = 'ideas', task_comment = ? WHERE id = ? AND status IN ('open', 'claimed')",
                now(), "the idea was moved elsewhere or deleted", taskId);
    }

    private static String cut(String s, int max) { return s.length() > max ? s.substring(0, max) : s; }
}
