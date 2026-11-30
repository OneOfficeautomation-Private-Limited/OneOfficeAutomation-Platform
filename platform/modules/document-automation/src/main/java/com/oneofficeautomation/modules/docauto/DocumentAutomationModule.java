package com.oneofficeautomation.modules.docauto;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.CommandCenterModule;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Duration;
import java.util.Map;

/**
 * Document Automation, the first feature module moved out of One CommandCenter's kernel (docs/architecture/13-modules.md).
 * It is the platform's side of Document Automation; the DocFlow service itself is the separate oneoffice-docauto
 * repository, reached through its versioned interface (/api/docs/v1, docs/integration/document-automation-contract.md).
 *
 * <p>What it adds, all through its {@link ModuleContext}:
 * <ul>
 *   <li>/api/docflow/... for the Document Automation screens (DocFlowProxy.forward), checked per person and folder;</li>
 *   <li>/api/agent/docflow/documents, an agent's "Send document to process";</li>
 *   <li>/api/docflow-callback/start-bot and /events, DocFlow calling back with the service token;</li>
 *   <li>clock jobs: review tasks in the Task inbox (every 20 s) and the processes' email inboxes (every 30 s);</li>
 *   <li>the settings docflow_url, docflow_token_ref, docflow_autostart and mcp_documents;</li>
 *   <li>/api/docflow/ms-signin: "Sign in with Microsoft" for email inboxes (the kernel's MicrosoftSignIn);</li>
 *   <li>the task kind document_review, the "On Document Automation" trigger kinds, the documents_ tools for AI
 *       assistants, and processes in templates.</li>
 * </ul>
 * Its table docflow_mail is in the kernel's frozen baseline (version 33); new tables go in {@link #schema()}.
 */
public final class DocumentAutomationModule implements CommandCenterModule {
    /** The module's own version: it changes when the module changes. */
    public static final String VERSION = "1.2.0";

    public String id() { return "document-automation"; }
    public String name() { return "Document Automation"; }
    public String version() { return VERSION; }

    /**
     * The module's own tables. Version 1 (command review D1, 12 Nov 2026): docflow_collected, the documents an agent
     * marked collected, per collector name (agents sharing a name share the marks), with the process, run and person.
     * ("Sign in with Microsoft" keeps its sign-ins in the kernel's ms_signins, version 47, shared with Outlook triggers.)
     */
    public java.util.List<java.util.List<String>> schema() {
        return java.util.List.of(java.util.List.of(
                "CREATE TABLE docflow_collected (document_id VARCHAR(80) NOT NULL, collector VARCHAR(120) NOT NULL, process_id VARCHAR(120), run_id VARCHAR(40), "
                        + "collected_by VARCHAR(80), collected TIMESTAMP NOT NULL, PRIMARY KEY (document_id, collector))",
                "CREATE INDEX docflow_collected_process ON docflow_collected (process_id, collector)"));
    }

    public void start(ModuleContext ctx) {
        // its permissions (administrators have them all; the built-in roles named here too)
        ctx.permission("docs.view", "viewer", "bot_runner", "bot_creator");
        ctx.permission("docs.review", "bot_runner", "bot_creator");
        ctx.permission("docs.manage", "bot_creator");
        ctx.permission("docs.engines");
        ctx.defineSetting("docflow_url", "", (v, saas) -> {
            // in the SaaS service the region's operator says where DocFlow is (OOA_DOCFLOW_URL), not the tenant
            if (saas && !v.isEmpty()) throw notInSaas();
            // a host, or a host and a path (DocFlow behind a reverse proxy: https://apps.example.com/docflow)
            if (!v.isEmpty() && !v.matches("(?i)https?://[^\\s/?#]+(?:/[^\\s?#]*)?"))
                throw new OoaException("CR.BAD_INPUT", "The Document Automation service is a web address such as http://127.0.0.1:8085 or https://apps.example.com/docflow");
        });
        ctx.defineSetting("docflow_token_ref", "", (v, saas) -> {
            if (saas && !v.isEmpty()) throw notInSaas();
            if (!v.isEmpty() && v.split("/").length != 3) throw new OoaException("CR.BAD_INPUT", "The Document Automation token is a vault reference: vault folder/credential/attribute");
        });
        // Settings > Document Automation > Start with One CommandCenter: 1 starts this computer's DocFlow with the platform
        ctx.defineSetting("docflow_autostart", 1, (v, saas) -> {
            if (!v.equals("0") && !v.equals("1")) throw new OoaException("CR.BAD_INPUT", "Setting 'docflow_autostart' must be 0 or 1");
        });
        // how often reviews and the process email inboxes are looked at (seconds; read when One CommandCenter starts)
        ctx.defineSetting("docflow_review_sync_seconds", 20, (v, saas) -> {
            if (!v.matches("\\d{1,5}") || Integer.parseInt(v) < 5) throw new OoaException("CR.BAD_INPUT", "Look at reviews every: 5 seconds or more");
        });
        ctx.defineSetting("docflow_mail_poll_seconds", 30, (v, saas) -> {
            if (!v.matches("\\d{1,5}") || Integer.parseInt(v) < 10) throw new OoaException("CR.BAD_INPUT", "Look at email inboxes every: 10 seconds or more");
        });
        // Settings > AI assistants (MCP) > Document Automation tools: 1 offers the documents_ tools, 0 does not
        ctx.defineSetting("mcp_documents", 1, (v, saas) -> {
            if (!v.equals("0") && !v.equals("1")) throw new OoaException("CR.BAD_INPUT", "Setting 'mcp_documents' must be from 0 to 1");
        });

        // I-4: which Model connection each AI engine takes its key from (JSON: engine id to connection name)
        ctx.defineSetting(EngineConnections.SETTING, "", (v, saas) -> EngineConnections.check(ctx, v));
        DocFlowProxy docflow = new DocFlowProxy(ctx);
        // Mail accounts (MA-2): a mail rule can send emails to a process; its readable attachments become documents there
        ctx.mailTarget("process", new ModuleContext.MailTarget() {
            public String check(com.oneofficeautomation.controlroom.ControlRoom.User u, String target) { return docflow.checkMailTarget(u, target); }
            public void deliver(ModuleContext.MailDelivery d) { docflow.deliverMail(d); }
        });
        ctx.route("docflow", (ex, u, method, route, ip) -> docflow.forward(ex, u, method, route, ip));
        // Setup > Install and set up (26 Nov 2026): DocFlow's own step of the install guide, checked live
        ctx.setupStep(u -> {
            Map<String, Object> v = docflow.version();
            boolean ok = Boolean.TRUE.equals(v.get("compatible"));
            Map<String, Object> s = new java.util.LinkedHashMap<>();
            s.put("id", "docflow");
            s.put("phase", "developers");
            s.put("order", 30);
            s.put("title", "Document Automation (DocFlow)");
            s.put("optional", true);
            s.put("status", ok ? "done" : "todo");
            s.put("detail", String.valueOf(v.get("message")));
            s.put("help", "Only if you read documents with OOA. Windows setup installs DocFlow with -DocFlow; containers use docker/compose.docflow.yaml. "
                    + "Then set its address and token in Settings > Document Automation.");
            s.put("page", "settings");
            return s;
        });
        ctx.agentRoute("docflow/documents", docflow::fromBot);
        ctx.agentRoute("docflow/results", docflow::resultsForBot);
        // the AI gateway (ADR-002, 4.0): DocFlow's AI engine "AI through One CommandCenter" calls models through it with
        // its service token; the calls are recorded as Document Automation, purpose document
        ctx.aiCaller("docflow", "document", "Document Automation", docflow::gatewayToken);
        ctx.callbackRoute("docflow-callback/start-bot", docflow::startBot);
        ctx.callbackRoute("docflow-callback/events", docflow::event);
        ctx.callbackRoute("docflow-callback/send-mail", docflow::sendMail);
        ctx.callbackRoute("docflow-callback/secret", docflow::deliverySecret);
        ctx.callbackRoute("docflow-callback/credentials", docflow::credentials);
        int rs = ctx.intSetting("docflow_review_sync_seconds"), rm = ctx.intSetting("docflow_mail_poll_seconds");
        ctx.every(Duration.ofSeconds(10), Duration.ofSeconds(rs <= 0 ? 20 : Math.max(5, rs)), docflow::syncReviews);
        ctx.every(Duration.ofSeconds(15), Duration.ofSeconds(rm <= 0 ? 30 : Math.max(10, rm)), docflow::pollMail);

        // a document review task shows only to people who may see its process's folder, and closes on the review screen
        ctx.taskKind(DocFlowProxy.TASK_KIND, new ModuleContext.TaskKind() {
            public boolean visible(User u, Map<String, Object> data, Map<String, Map<String, String>> folders) {
                String folder = DocFlowProxy.folderKey(data.get("folder"));
                return folder.isEmpty() || ctx.atLeast(ctx.folderAccess(u.username(), u.role(), folder, folders), "view");
            }
            public String completeElsewhere() { return "Open the document to review it: approve or reject it on the review screen"; }
        });
        for (Map.Entry<String, String> e : DocFlowProxy.EVENT_LABELS.entrySet()) ctx.triggerKind(e.getKey(), e.getValue(), DocFlowProxy::triggerConfig);
        ctx.mcpTools(new McpDocuments(ctx, docflow));
        ctx.templatePart(new DocTemplates(ctx, docflow));
        startDocFlow(ctx);
    }

    /**
     * Improvement list 13 Nov 2026, item 9: on premises, this computer's DocFlow is set up and started with the
     * platform (DocFlowLauncher), in the background so One CommandCenter never waits for it.
     */
    private static void startDocFlow(ModuleContext ctx) {
        if (ctx.tenant() != null || ctx.dataDir() == null) return;   // the SaaS region runs DocFlow itself
        if (!"server".equals(System.getProperty("ooa.process"))) return;   // only a real server (ooa server / control-room), never tests or tools
        if ("false".equalsIgnoreCase(String.valueOf(System.getenv("OOA_DOCFLOW_AUTOSTART")))) return;
        if ("0".equals(String.valueOf(ctx.setting("docflow_autostart")))) return;
        Thread t = new Thread(() -> {
            try {
                java.nio.file.Path program = null;
                try { program = java.nio.file.Path.of(DocumentAutomationModule.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent(); }
                catch (Exception ignored) { /* run from classes: no program folder */ }
                java.nio.file.Path home = DocFlowLauncher.findHome(ctx.dataDir(), System::getenv, program == null ? null : program.getParent());
                if (home == null) return;
                String url = DocFlowLauncher.configure(ctx.dataDir(), ctx.vault(), home, String.valueOf(ctx.setting("docflow_url")), System::getenv);
                if (url != null && !DocFlowLauncher.answers(url)) DocFlowLauncher.start(home, ctx.dataDir());
            } catch (RuntimeException e) {
                System.out.println("  Document Automation: DocFlow was not started: " + e.getMessage());
            }
        }, "start-docflow");
        t.setDaemon(true);
        t.start();
    }

    private static OoaException notInSaas() {
        return new OoaException("SAAS.NOT_AVAILABLE", "Choosing the Document Automation service is not available in the SaaS service", "Use a runner in your own network for it.");
    }
}
