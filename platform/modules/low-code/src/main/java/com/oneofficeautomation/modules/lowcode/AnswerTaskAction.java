package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.controlroom.module.SharedServices;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/**
 * A button answers a Task inbox task (A10b): approves or rejects an approval, or submits a form's answers, through the
 * kernel's task service (SharedServices.TaskAnswers). Unlike every other action it acts as the person who pressed the
 * button, never as the app's publisher, so nobody answers a task that is not theirs; an embed link (nobody signed in)
 * cannot answer tasks.
 */
final class AnswerTaskAction implements AppAction {
    static final Set<String> OUTCOMES = Set.of("approved", "rejected", "submitted", "done");
    private final ModuleContext ctx;

    AnswerTaskAction(ModuleContext ctx) { this.ctx = ctx; }

    public String kind() { return "answer_task"; }
    public String label() { return "Answer a Task inbox task"; }

    public String unavailable() { return ctx.service(SharedServices.TaskAnswers.class) == null ? "the Task inbox is not offered to apps here" : null; }

    public void check(ActCheck c) {
        if (RunAgentAction.str(c.action().get("task")).isEmpty()) throw new OoaException("CR.BAD_INPUT", "The button " + c.button() + " needs the task to answer, such as {task_id} or {row_task}");
        String outcome = RunAgentAction.str(c.action().get("outcome"));
        if (!outcome.contains("{") && !OUTCOMES.contains(outcome))
            throw new OoaException("CR.BAD_INPUT", "The button " + c.button() + " answers approved, rejected or submitted (a form), or a {field} that holds one of them");
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> run(ActCall c) {
        SharedServices.TaskAnswers tasks = ctx.service(SharedServices.TaskAnswers.class);
        if (tasks == null) throw new OoaException("APP.UNAVAILABLE", "The Task inbox is not offered to apps here", "An administrator switches on the Task inbox module in Manage > Modules.");
        if (c.owner() == null || c.owner().startsWith("embed:")) throw new OoaException("CR.FORBIDDEN", "Tasks are answered by a signed-in person", "Open the app in One CommandCenter to answer tasks.");
        User u = ctx.activeUser(c.owner());
        if (u == null) throw new OoaException("CR.FORBIDDEN", "Your account is not active", "Ask an administrator to make your account active again.");
        String outcome = c.text("outcome").toLowerCase(Locale.ROOT);
        if (!OUTCOMES.contains(outcome)) throw new OoaException("CR.BAD_INPUT", "Choose approved or rejected");
        Map<String, Object> answers = c.action().get("answers") instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m) : Map.of();
        tasks.answer(u, c.text("task"), outcome.equals("done") ? "submitted" : outcome, answers, c.text("comment").isEmpty() ? null : c.text("comment"), c.ip());
        return new LinkedHashMap<>(Map.of("outputs", Map.of("task", c.text("task"), "answer", outcome)));
    }
}
