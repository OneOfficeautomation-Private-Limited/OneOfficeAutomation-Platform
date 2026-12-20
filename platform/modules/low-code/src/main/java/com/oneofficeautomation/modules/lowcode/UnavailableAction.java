package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/**
 * An action the builder lists but that cannot run yet (A10): it needs another module's service that the module
 * contract (ModuleContext) does not offer, and modules may not call each other directly. It is shown with its reason
 * and refused at save, so no app depends on it.
 */
final class UnavailableAction implements AppAction {
    private final String kind, label, why;

    UnavailableAction(String kind, String label, String why) { this.kind = kind; this.label = label; this.why = why; }

    public String kind() { return kind; }
    public String label() { return label; }
    public String unavailable() { return why; }

    public void check(ActCheck c) { throw new OoaException("CR.BAD_INPUT", "The button " + c.button() + " cannot " + label.toLowerCase(Locale.ROOT) + ": " + why); }

    public Map<String, Object> run(ActCall c) { throw new OoaException("APP.UNAVAILABLE", label + " is not available: " + why); }

    /** The actions of other modules that apps cannot reach through the module contract yet. */
    static List<AppAction> all() {
        String noContract = "the module contract offers no way to do this from an app yet";
        return List.of(
            new UnavailableAction("start_workflow", "Start a workflow", noContract + " (workflows belong to the orchestration module)"),
            new UnavailableAction("send_document", "Send a document to a Document Automation process", noContract + " (processes belong to the document automation module)"),
            new UnavailableAction("answer_task", "Answer a Task inbox task", noContract + " (the Task inbox is not open to modules)"),
            new UnavailableAction("call_connection", "Call a saved connection", noContract + " (saved connections are used by runners, not by the server)"));
    }
}
