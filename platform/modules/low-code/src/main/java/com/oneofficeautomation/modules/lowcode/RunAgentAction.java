package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.now;

/** A button runs an agent's production version with the fields as its inputs; the page follows the run (G67). */
final class RunAgentAction implements AppAction {
    public String kind() { return "run_agent"; }
    public String label() { return "Run an agent"; }

    public void check(ActCheck c) {
        String path = str(c.action().get("agent"));
        c.ctx().require(c.by(), "runs.start", "run agents from apps");
        c.ctx().requirePathAccess(c.by().username(), c.by().role(), path, "run", "run agents from apps");
        if (c.ctx().db().one("SELECT path FROM bots WHERE path = ? AND production_version IS NOT NULL", path) == null)
            throw new OoaException("CR.BAD_INPUT", "The agent " + path + " has no production version", "Put a version in production first.");
        if (str(c.action().get("runner")).isEmpty() && str(c.action().get("pool")).isEmpty())
            throw new OoaException("CR.BAD_INPUT", "The button " + c.button() + " needs a runner or a runner pool");
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> run(ActCall c) {
        c.require("runs.start", "run agents from apps");
        String agent = c.text("agent");
        // run review M2: the folder right of the person whose rights the app uses is checked at every press, not only at save
        c.ctx().requirePathAccess(c.publisher().username(), c.publisher().role(), agent, "run", "run agents from apps");
        if (c.limit() != null) c.ctx().requirePathAccess(c.limit().username(), c.limit().role(), agent, "run", "run agents from apps");
        Map<String, Object> inputs = new LinkedHashMap<>(c.action().get("inputs") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of());
        inputs.values().removeIf(Objects::isNull);
        Map<String, Object> r = c.ctx().startRun(c.publisher().username(), c.publisher().role(), agent, c.text("runner").isEmpty() ? null : c.text("runner"),
            c.text("pool").isEmpty() ? null : c.text("pool"), inputs, "app:" + c.appId(), c.ip(), 0, null, null, null);
        c.ctx().db().update("INSERT INTO app_runs (run_id, app_id, username, created) VALUES (?,?,?,?)", r.get("run_id"), c.appId(), c.owner(), now());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("run_id", r.get("run_id"));
        out.put("status", "queued");
        return out;
    }

    static String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
}
