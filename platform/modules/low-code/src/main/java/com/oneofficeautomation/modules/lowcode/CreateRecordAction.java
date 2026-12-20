package com.oneofficeautomation.modules.lowcode;

import java.util.*;

/** A button adds a data store record from the fields (G67); Records lists of that entity on the page refresh (A1). */
final class CreateRecordAction implements AppAction {
    public String kind() { return "create_record"; }
    public String label() { return "Add a data store record"; }

    public void check(ActCheck c) {
        c.ctx().require(c.by(), "data.edit", "add data store records from apps");
        c.data().entity(RunAgentAction.str(c.action().get("entity")));
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> run(ActCall c) {
        c.require("data.edit", "add data store records from apps");
        Map<String, Object> e = c.data().entity(c.text("entity"));
        Map<String, Object> rec = c.data().create(e, c.action().get("values") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of(), c.actor());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("record_id", rec.get("id"));
        out.put("outputs", rec.get("data"));
        out.put("refresh", List.of(e.get("id"), e.get("name")));
        return out;
    }
}
