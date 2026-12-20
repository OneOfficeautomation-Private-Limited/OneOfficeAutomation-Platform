package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/** A button opens another page of the app (G67). */
final class GoPageAction implements AppAction {
    public String kind() { return "go_page"; }
    public String label() { return "Open a page"; }

    public void check(ActCheck c) {
        if (!c.pages().contains(RunAgentAction.str(c.action().get("page")))) throw new OoaException("CR.BAD_INPUT", "The button " + c.button() + " opens a page the app does not have");
    }

    public Map<String, Object> run(ActCall c) { return new LinkedHashMap<>(Map.of("page", c.text("page"))); }
}
