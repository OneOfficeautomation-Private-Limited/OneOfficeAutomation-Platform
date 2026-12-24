package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/** A button deletes a data store record (A10), such as a row's Delete button; Records lists of that entity refresh. */
final class DeleteRecordAction implements AppAction {
    public String kind() { return "delete_record"; }
    public String label() { return "Delete a data store record"; }

    public void check(ActCheck c) {
        c.ctx().require(c.by(), "data.edit", "delete data store records from apps");
        c.data().entity(RunAgentAction.str(c.action().get("entity")));
        if (RunAgentAction.str(c.action().get("record")).isEmpty()) throw new OoaException("CR.BAD_INPUT", "The button " + c.button() + " needs the record to delete, such as {row_id}");
    }

    public Map<String, Object> run(ActCall c) {
        c.require("data.edit", "delete data store records from apps");
        Map<String, Object> e = c.data().entity(c.text("entity"));
        String id = c.text("record");
        if (id.isEmpty() || !c.data().remove(e, id, c.actor())) throw new OoaException("APP.NO_RECORD", "That record is no longer there", "Refresh the list; someone may have deleted it already.");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("refresh", List.of(e.get("id"), e.get("name")));
        return out;
    }
}
