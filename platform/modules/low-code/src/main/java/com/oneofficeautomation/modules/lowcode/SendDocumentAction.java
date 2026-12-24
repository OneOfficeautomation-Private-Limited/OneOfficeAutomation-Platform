package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.controlroom.module.SharedServices;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/**
 * A button sends the file of a file field to a Document Automation process (A10b), through the document service the
 * document automation module offers (SharedServices.DocumentIntake). The file is read from the app's own uploads in
 * the field's bucket (apps/&lt;app id&gt;/...), never from any other path a page might send.
 */
final class SendDocumentAction implements AppAction {
    private final ModuleContext ctx;

    SendDocumentAction(ModuleContext ctx) { this.ctx = ctx; }

    public String kind() { return "send_document"; }
    public String label() { return "Send a document to a Document Automation process"; }

    public String unavailable() {
        return ctx.service(SharedServices.DocumentIntake.class) == null ? "Document Automation is not running on this One CommandCenter" : null;
    }

    public void check(ActCheck c) {
        if (RunAgentAction.str(c.action().get("process")).isEmpty()) throw new OoaException("CR.BAD_INPUT", "The button " + c.button() + " needs the process to send the document to");
        if (RunAgentAction.str(c.action().get("file")).isEmpty()) throw new OoaException("CR.BAD_INPUT", "The button " + c.button() + " needs the file field whose file it sends, such as {invoice}");
        c.data().bucket(RunAgentAction.str(c.action().get("bucket")));
        c.ctx().require(c.by(), "docs.manage", "send documents to Document Automation from apps");
    }

    public Map<String, Object> run(ActCall c) {
        SharedServices.DocumentIntake intake = ctx.service(SharedServices.DocumentIntake.class);
        if (intake == null) throw new OoaException("APP.UNAVAILABLE", "Document Automation is not running on this One CommandCenter", "An administrator sets up Document Automation in Manage > Settings, or remove this action from the app.");
        c.require("docs.manage", "send documents to Document Automation from apps");
        String path = c.text("file");
        if (path.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Choose the file to send first");
        if (!path.startsWith("apps/" + c.appId() + "/") || path.contains("..")) throw new OoaException("CR.BAD_INPUT", "The file is not one uploaded to this app", "Upload the file again.");
        byte[] content = c.data().get(c.data().bucket(c.text("bucket")), path);
        String name = path.substring(path.lastIndexOf('/') + 1).replaceFirst("^[A-Za-z0-9]+-", "");
        Map<String, Object> r = intake.submit(c.publisher(), c.text("process"), name, content, "app:" + c.app().get("name"), c.ip());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("document_id", r.get("document_id"));
        out.put("outputs", new LinkedHashMap<>(Map.of("document", String.valueOf(r.get("document_id")), "process", String.valueOf(r.get("process")))));
        return out;
    }
}
