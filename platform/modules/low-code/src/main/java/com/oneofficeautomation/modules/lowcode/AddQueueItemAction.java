package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/** A button adds a work item to a work queue (G67), as the publisher, the queue's own rules applying. */
final class AddQueueItemAction implements AppAction {
    public String kind() { return "add_queue_item"; }
    public String label() { return "Add a work item"; }

    public void check(ActCheck c) {
        c.ctx().require(c.by(), "queues.work", "add work items from apps");
        queue(c.ctx().db(), c.action().get("queue"));
    }

    static Map<String, Object> queue(com.oneofficeautomation.controlroom.Db db, Object name) {
        Map<String, Object> q = db.one("SELECT id FROM queues WHERE name = ?", RunAgentAction.str(name));
        if (q == null) throw new OoaException("CR.NOT_FOUND", "No work queue '" + RunAgentAction.str(name) + "'", "Check the work queue's name in Run > Work queues.");
        return q;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> run(ActCall c) {
        c.require("queues.work", "add work items from apps");
        Map<String, Object> q = queue(c.ctx().db(), c.action().get("queue"));
        if (c.limit() != null && !c.ctx().queueAllows(c.limit(), (String) q.get("id"), "work")) throw com.oneofficeautomation.controlroom.module.ModuleContext.denied("add work items from apps");
        Map<String, Object> added = c.ctx().addWorkItems(c.publisher(), c.actor(), (String) q.get("id"), List.of(c.action().getOrDefault("data", Map.of())), c.ip());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("item_id", ((List<Object>) added.get("ids")).get(0));
        return out;
    }
}
