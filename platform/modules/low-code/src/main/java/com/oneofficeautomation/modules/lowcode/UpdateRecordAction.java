package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/**
 * A button changes a data store record (A10): the record's id comes from a field or, on a Records row button, from
 * the row ({row_id}); only the values named change. Records lists of that entity refresh.
 */
final class UpdateRecordAction implements AppAction {
    public String kind() { return "update_record"; }
    public String label() { return "Change a data store record"; }

    public void check(ActCheck c) {
        c.ctx().require(c.by(), "data.edit", "change data store records from apps");
        c.data().entity(RunAgentAction.str(c.action().get("entity")));
        if (RunAgentAction.str(c.action().get("record")).isEmpty()) throw new OoaException("CR.BAD_INPUT", "The button " + c.button() + " needs the record to change, such as {row_id}");
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> run(ActCall c) {
        c.require("data.edit", "change data store records from apps");
        Map<String, Object> e = c.data().entity(c.text("entity"));
        String id = c.text("record");
        if (id.isEmpty()) throw new OoaException("APP.NO_RECORD", "Choose the record to change first", "Pick a row, or fill in the field that names the record.");
        Map<String, Object> rec = c.data().change(e, id, c.action().get("values") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of(), c.actor(), false);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("record_id", rec.get("id"));
        out.put("outputs", rec.get("data"));
        out.put("refresh", List.of(e.get("id"), e.get("name")));
        return out;
    }
}
