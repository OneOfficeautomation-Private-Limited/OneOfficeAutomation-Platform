package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.controlroom.module.SharedServices;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/**
 * A button starts a workflow (A10b) with the fields as its start data, through the workflow service the orchestration
 * module offers (SharedServices.WorkflowStarter); unavailable when that module is not running here.
 */
final class StartWorkflowAction implements AppAction {
    private final ModuleContext ctx;

    StartWorkflowAction(ModuleContext ctx) { this.ctx = ctx; }

    public String kind() { return "start_workflow"; }
    public String label() { return "Start a workflow"; }

    public String unavailable() {
        return ctx.service(SharedServices.WorkflowStarter.class) == null ? "workflows are not running on this One CommandCenter (the orchestration module is off)" : null;
    }

    public void check(ActCheck c) {
        String path = RunAgentAction.str(c.action().get("workflow"));
        if (!path.endsWith(".process.json")) throw new OoaException("CR.BAD_INPUT", "The button " + c.button() + " needs the workflow to start, such as Finance/Invoice approval.process.json");
        c.ctx().require(c.by(), "runs.start", "start workflows from apps");
        c.ctx().requirePathAccess(c.by().username(), c.by().role(), path, "run", "start workflows from apps");
        if (c.action().get("data") != null && !(c.action().get("data") instanceof Map)) throw new OoaException("CR.BAD_INPUT", "A workflow's start data is field names and values");
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> run(ActCall c) {
        SharedServices.WorkflowStarter starter = ctx.service(SharedServices.WorkflowStarter.class);
        if (starter == null) throw new OoaException("APP.UNAVAILABLE", "Workflows are not running on this One CommandCenter", "An administrator switches on the workflow module in Manage > Modules, or remove this action from the app.");
        c.require("runs.start", "start workflows from apps");
        String path = c.text("workflow");
        c.ctx().requirePathAccess(c.publisher().username(), c.publisher().role(), path, "run", "start workflows from apps");   // run review M2
        if (c.limit() != null) c.ctx().requirePathAccess(c.limit().username(), c.limit().role(), path, "run", "start workflows from apps");
        Map<String, Object> data = new LinkedHashMap<>(c.action().get("data") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of());
        data.values().removeIf(Objects::isNull);
        Map<String, Object> r = starter.start(c.publisher(), path, data, c.text("reference").isEmpty() ? null : c.text("reference"), c.ip());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("workflow_run_id", r.get("id"));
        if (r.get("reference") != null) out.put("outputs", Map.of("reference", r.get("reference")));
        return out;
    }
}
