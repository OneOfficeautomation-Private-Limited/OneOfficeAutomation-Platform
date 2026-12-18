package com.oneofficeautomation.packages;

import com.oneofficeautomation.runner.*;
import com.oneofficeautomation.sdk.*;

import javax.swing.JOptionPane;
import java.awt.GraphicsEnvironment;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.*;

/**
 * AI agents that reason toward a goal and call your published bots as tools. Guardrails: only the listed bots,
 * arguments checked against each bot's input variables, sensitive bots need a person's approval, step and token
 * limits, Credential inputs never exposed to the model, and every model call in the AI governance log.
 */
@OoaPackage(id = "ooa.ai_agent", name = "AI Agents", version = "1.0.0", description = "Run an AI agent that works toward a goal using your agents as tools, with approvals and limits.")
public final class AiAgentPackage {

    /**
     * One agent the AI agent may run. credentialInputs: its Credential inputs, filled from the step's credentials and
     * never shown to the model; takesWorkspace: it has a workspace_folder input, filled with the step's folder;
     * fileInputs: its File inputs, which must stay inside that folder (G6).
     */
    record Tool(String name, String botId, Map<String, Object> flow, Map<String, Object> schema, boolean sensitive,
                Set<String> credentialInputs, boolean takesWorkspace, Set<String> fileInputs) {
        Tool(String name, String botId, Map<String, Object> flow, Map<String, Object> schema, boolean sensitive) {
            this(name, botId, flow, schema, sensitive, Set.of(), false, Set.of());
        }
    }

    /** The input through which an agent run as a tool receives the folder it may work in (G6). */
    static final String WORKSPACE_INPUT = "workspace_folder";

    /** A form the agent may show to the person at the runner to ask for information or a decision. */
    record FormTool(String name, Path path, String title, String description, Map<String, Object> schema) {}

    /** Shows a form and waits for the person; returns the display result (values, button, submitted). Replaceable in tests. */
    interface FormAsker { Map<String, Object> ask(ActionContext ctx, FormTool form, Map<String, Object> values, double timeoutSeconds); }

    static volatile FormAsker formAsker = (ctx, form, values, timeout) ->
            new FormsPackage().display(ctx, form.path().toString(), "agent-" + form.name(), form.title(), values, "until_done", timeout, true, 560, 640, true);

    /** Turns a form from the form designer into a tool: its input fields become optional arguments (values to fill in first). */
    @SuppressWarnings("unchecked")
    static FormTool formTool(ActionContext ctx, String formPath) {
        Path p = ctx.resolvePath(formPath);
        if (!java.nio.file.Files.isRegularFile(p)) throw new ActionException("AGENT.FORM_NOT_FOUND", "Form not found: " + p, "Choose a .form.json file made in the form designer.");
        Map<String, Object> form;
        try { form = (Map<String, Object>) JsonLite.parse(java.nio.file.Files.readString(p)); }
        catch (Exception e) { throw new ActionException("AGENT.BAD_FORM", "Not a form from the form designer: " + p.getFileName(), "Open it in the form designer and save it again."); }
        Map<String, Object> props = new LinkedHashMap<>();
        for (Map<String, Object> fld : FormsPackage.inputs(form)) {
            Map<String, Object> s = new LinkedHashMap<>();
            String type = String.valueOf(fld.get("type"));
            s.put("type", switch (type) { case "number" -> "number"; case "checkbox" -> "boolean"; default -> "string"; });
            Object label = fld.get("label") != null ? fld.get("label") : fld.get("id");
            s.put("description", "Value to fill in first for '" + label + "'");
            if (fld.get("options") instanceof List<?> opts && !opts.isEmpty() && (type.equals("dropdown") || type.equals("radio"))) s.put("enum", opts.stream().map(String::valueOf).toList());
            props.put(String.valueOf(fld.get("id")), s);
        }
        String id = String.valueOf(form.getOrDefault("id", p.getFileName().toString().replace(".form.json", "")));
        String title = String.valueOf(form.getOrDefault("name", id));
        String name = ("ask_" + id).replaceAll("[^A-Za-z0-9_-]", "_");
        String desc = (form.get("description") instanceof String d && !d.isBlank() ? d.strip() + " " : "")
                + "Shows the form '" + title + "' to the person at the computer and returns what they enter (values) and how they finished (submitted, or the button pressed). "
                + "Use it to ask for missing information or a decision; pass values you already know to fill in first.";
        return new FormTool(name.length() > 64 ? name.substring(0, 64) : name, p, title, desc, Map.of("type", "object", "properties", props, "required", List.of()));
    }

    static Tool tool(AutomationRepository repo, String botId, boolean sensitive) {
        return tool(repo, botId, sensitive, Set.of(), false);
    }

    /**
     * An agent as a tool. Its Credential inputs are never part of what the model sees: those named in credentials are
     * filled by reference when it runs; a required one that is not named stops the step. With a workspace folder, its
     * workspace_folder input is filled with the folder rather than asked of the model (G6).
     */
    @SuppressWarnings("unchecked")
    static Tool tool(AutomationRepository repo, String botId, boolean sensitive, Set<String> credentialNames, boolean workspaceSet) {
        Map<String, Object> flow = repo.get(botId, "production");
        Object desc = flow.get("description");
        if (!(desc instanceof String d) || d.isBlank())
            throw new ActionException("AGENT.TOOL_UNDOCUMENTED", "Agent '" + botId + "' has no description", "Add a description under Properties in OneAgentStudio (with no step selected); the AI agent reads it to decide when to call this agent.");
        Map<String, Object> props = new LinkedHashMap<>();
        List<Object> required = new ArrayList<>();
        Set<String> credentialInputs = new LinkedHashSet<>(), fileInputs = new LinkedHashSet<>();
        boolean takesWorkspace = false;
        for (Object o : (List<Object>) flow.getOrDefault("variables", List.of())) {
            Map<String, Object> v = (Map<String, Object>) o;
            if (!java.util.Arrays.asList("input", "in_out").contains(v.get("direction"))) continue;
            String vn = String.valueOf(v.get("name"));
            if ("Credential".equals(v.get("type"))) {
                if (Boolean.TRUE.equals(v.get("required")) && !credentialNames.contains(vn) && !v.containsKey("default"))
                    throw new ActionException("AGENT.TOOL_NEEDS_SECRET", "Agent '" + botId + "' needs the Credential input '" + vn + "', which a model must never supply",
                        "Hand it over in the step's credentials under the name " + vn + ", or read the credential inside the agent instead of taking it as an input.");
                credentialInputs.add(vn);
                continue;
            }
            if (workspaceSet && vn.equals(WORKSPACE_INPUT)) { takesWorkspace = true; continue; }
            if ("File".equals(v.get("type"))) fileInputs.add(vn);
            Map<String, Object> s = new LinkedHashMap<>(SchemaTypes.forType(OoaType.fromFlowName(String.valueOf(v.get("type")))));
            if (v.get("description") != null) s.put("description", v.get("description"));
            if (v.get("enum") != null) s.put("enum", v.get("enum"));
            props.put((String) v.get("name"), s);
            if (Boolean.TRUE.equals(v.get("required")) && !v.containsKey("default")) required.add(v.get("name"));
        }
        Map<String, Object> schema = new LinkedHashMap<>(Map.of("type", "object", "properties", props, "required", required));
        String name = botId.replaceAll("[^A-Za-z0-9_-]", "_");
        return new Tool(name.length() > 64 ? name.substring(0, 64) : name, botId, flow, schema, sensitive, credentialInputs, takesWorkspace, fileInputs);
    }

    /**
     * The inputs an agent run as a tool receives: the model's arguments, with its File arguments resolved inside the
     * workspace folder (one outside it gives an error text for the model instead), the folder itself, and the
     * credentials it takes by name (G6). Returns null and puts the error in {@code error[0]} when a path is refused.
     */
    static Map<String, Object> toolInputs(Tool t, Map<String, Object> args, Path workspace, Map<String, SecureString> credentials, String[] error) {
        Map<String, Object> in = new LinkedHashMap<>(args);
        if (workspace != null) {
            for (String f : t.fileInputs()) {
                if (!(in.get(f) instanceof String s) || s.isBlank()) continue;
                Path p;
                try { p = workspace.resolve(s.strip()).toAbsolutePath().normalize(); }
                catch (java.nio.file.InvalidPathException e) { error[0] = "'" + s + "' is not a valid path."; return null; }
                if (!p.startsWith(workspace)) { error[0] = "The path '" + s + "' is outside the folder this agent may work in. Use a path inside it."; return null; }
                in.put(f, p.toString());
            }
            if (t.takesWorkspace()) in.put(WORKSPACE_INPUT, workspace.toString());
        }
        if (credentials != null) for (String c : t.credentialInputs()) if (credentials.containsKey(c)) in.put(c, credentials.get(c));
        return in;
    }

    /** True when the path is the workspace folder or inside it; always true without a workspace folder. */
    static boolean inWorkspace(Path workspace, Path p) {
        return workspace == null || p.toAbsolutePath().normalize().startsWith(workspace);
    }

    /** Credentials handed to tools, name to secret; each value a Credential or a vault reference {"$credential": "..."} (G6). */
    static Map<String, SecureString> credentials(ActionContext ctx, Map<String, Object> given) {
        Map<String, SecureString> out = new LinkedHashMap<>();
        if (given == null) return out;
        for (var e : given.entrySet()) {
            String n = String.valueOf(e.getKey()).strip();
            if (!n.matches("^[A-Za-z_][A-Za-z0-9_]{0,63}$")) throw new ActionException("AGENT.BAD_OPTION", "'" + n + "' is not a usable credential name", "Name each credential as the input of the agent that takes it: letters, digits and _.");
            Object v = e.getValue();
            if (v instanceof SecureString s) out.put(n, s);
            else if (v instanceof Map<?, ?> m && m.get("$credential") instanceof String ref) {
                CredentialVault vault = ctx.service("vault", CredentialVault.class);
                if (vault == null) throw new ActionException("AGENT.NO_VAULT", "No vault is available for the credential '" + n + "'", "Run the agent where a vault is available (in One CommandCenter, or with the Private workspace's vault set up).");
                out.put(n, vault.getSecret(ref, null));
            } else throw new ActionException("AGENT.BAD_OPTION", "The credential '" + n + "' is not a vault credential", "Choose a Credential from the vault for each name; plain text is not accepted here.");
        }
        return out;
    }

    /** Whether a tool of the step's MCP server needs a person's approval: named as mcp:NAME, or every tool with mcp:* (4.6). */
    static boolean sensitiveMcp(Set<String> sensitive, String tool) { return sensitive.contains("mcp:" + tool) || sensitive.contains("mcp:*"); }

    /** Checks required arguments and rejects unknown ones; returns an error text for the model, or null when valid. */
    @SuppressWarnings("unchecked")
    static String checkArgs(Tool t, Map<String, Object> args) {
        Map<String, Object> props = (Map<String, Object>) t.schema().get("properties");
        for (Object r : (List<Object>) t.schema().get("required")) if (!args.containsKey(String.valueOf(r))) return "Missing required argument '" + r + "'.";
        for (String k : args.keySet()) if (!props.containsKey(k)) return "Unknown argument '" + k + "'. Allowed: " + props.keySet() + ".";
        return null;
    }

    /**
     * Asks the person at the desktop to allow a sensitive agent. Nobody answering counts as "no": the question closes
     * after ooa.approval.timeoutSeconds (default 300), so an unattended runner never waits forever. Headless or
     * unattended runs: denied at once, as nobody is there to answer.
     */
    /**
     * A sensitive tool's approval: the person at the desktop when there is one; otherwise, with approvers named and One
     * CommandCenter there, a task in their Task inbox that the agent waits for (approval_timeout_seconds; no answer is no).
     */
    @SuppressWarnings("unchecked")
    static boolean approve(ActionContext ctx, String what, Map<String, Object> args, Extras extras, List<Object> trace) {
        boolean nobody = GraphicsEnvironment.isHeadless() || "unattended".equals(System.getProperty("ooa.runMode"));
        if (!nobody) return approve(ctx, new Tool(what, what, Map.of(), Map.of(), true), args);
        if (extras.approvers() == null || extras.approvers().isBlank()) return false;
        java.util.function.Function<Map<String, Object>, Map<String, Object>> cc;
        try { cc = ctx.service("command_center", java.util.function.Function.class); }
        catch (OoaException e) { cc = null; }
        if (cc == null) { ctx.warn("No One CommandCenter to ask for approval of " + what); return false; }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tool", what);
        // 4.7f: the inputs as the approvers see them, with personal data masked when the AI guardrails policy masks it
        for (var e : args.entrySet()) if (!(e.getValue() instanceof Map) && !(e.getValue() instanceof List))
            data.put(e.getKey(), e.getValue() instanceof String s ? AiAgentGuard.forPeople(ctx, s) : e.getValue());
        Map<String, Object> created = cc.apply(Map.of("call", "create_task", "args", Map.of("kind", "approval", "title", "AI agent: allow " + what + "?",
                "description", "An AI agent wants to use " + what + " with: " + AiAgentGuard.forPeople(ctx, JsonLite.write(args)), "assignee", extras.approvers().strip(), "data", data)));
        String task = String.valueOf(created.get("task_id"));
        trace.add(Out.of("type", "approval", "tool", what, "status", "asked", "task_id", task));
        long until = System.nanoTime() + Math.max(30, extras.approvalTimeout()) * 1_000_000_000L;
        long pause = Long.getLong("ooa.approval.pollMillis", 5000);
        while (System.nanoTime() < until) {
            ctx.checkCancelled();
            Map<String, Object> st = cc.apply(Map.of("call", "task_status", "args", Map.of("task_id", task)));
            if ("completed".equals(st.get("status"))) {
                boolean yes = "approved".equals(st.get("outcome"));
                if (!yes) ctx.warn("The approver rejected " + what + (st.get("comment") == null ? "" : ": " + st.get("comment")));
                return yes;
            }
            if (!Set.of("open", "claimed").contains(String.valueOf(st.get("status")))) return false;
            try { Thread.sleep(pause); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        }
        ctx.warn("No answer in the Task inbox about " + what + " in time");
        return false;
    }

    /** The search_knowledge tool: the best passages from each index, numbered, with their sources. */
    @SuppressWarnings("unchecked")
    static String searchKnowledge(ActionContext ctx, List<Path> indexes, Map<String, Object> args, List<Object> trace) {
        String q = args.get("query") instanceof String s ? s.strip() : "";
        if (q.isEmpty()) return JsonLite.write(Map.of("status", "rejected", "error", "Give a query."));
        List<Object> found = new ArrayList<>();
        KnowledgePackage kp = new KnowledgePackage();
        for (Path ix : indexes) {
            try { found.addAll((List<Object>) kp.search(ctx, ix.toString(), q, 4, null, null, null).get("results")); }
            catch (ActionException e) { found.add(Map.of("source", ix.getFileName().toString(), "error", e.getMessage())); }
        }
        trace.add(Out.of("type", "knowledge", "query", q, "passages", found.size()));
        return JsonLite.write(Map.of("status", "success", "passages", found));
    }

    static boolean approve(ActionContext ctx, Tool t, Map<String, Object> args) {
        if (GraphicsEnvironment.isHeadless() || "unattended".equals(System.getProperty("ooa.runMode"))) return false;
        int timeout = Integer.getInteger("ooa.approval.timeoutSeconds", 300);
        if (timeout <= 0) return false;
        final boolean[] ok = {false};
        try {
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                JOptionPane pane = new JOptionPane("The AI agent wants to run the sensitive agent '" + t.botId() + "' with:\n" + AiAgentGuard.forPeople(ctx, JsonLite.write(args))
                        + "\n\nAllow it? (No answer within " + timeout + " seconds means no.)", JOptionPane.WARNING_MESSAGE, JOptionPane.YES_NO_OPTION);
                javax.swing.JDialog dialog = pane.createDialog("ONEOFFICEAUTOMATION: approval needed");
                dialog.setAlwaysOnTop(true);
                javax.swing.Timer timer = new javax.swing.Timer(timeout * 1000, e -> dialog.dispose());
                timer.setRepeats(false);
                timer.start();
                dialog.setVisible(true);
                timer.stop();
                ok[0] = Integer.valueOf(JOptionPane.YES_OPTION).equals(pane.getValue());
            });
        } catch (Exception e) { return false; }
        if (!ok[0]) ctx.warn("No approval for " + t.botId() + " (refused or no answer in time)");
        return ok[0];
    }

    @SuppressWarnings("unchecked")
    @Action(id = "run", name = "Run AI agent", category = "AI Agents", timeoutSeconds = 1800, capabilities = {"network", "ai"},
            description = "Give an agent a goal and a set of agents it may use; it plans, calls the agents and returns its final answer and a trace.",
            panel = "(Goal: Typed here = goal / From a file = goal_file), instructions, tools, [Let the agent ask a person with forms: forms, form_timeout_seconds], (Model to use: A saved connection = connection / Set up here = provider, model, api_key, base_url, aws_access_key_id, aws_region) | sensitive_tools, role, action_plan, output_fields, allow_cancel, workspace_folder, credentials, [Toxicity guardrail: toxicity_guardrail, toxicity_level, blocked_terms], max_steps, max_tokens_total, max_duration_seconds, temperature, mask_pii, [Ask approvers in the Task inbox when nobody is at the runner: approvers, approval_timeout_seconds], knowledge_indexes, outside_tools, [Use an MCP server's tools: mcp_server_url, mcp_token, mcp_tools]")
    @Output(name = "answer", type = OoaType.STRING, description = "The agent's final answer.")
    @Output(name = "status", type = OoaType.STRING, description = "completed, limit_reached, stopped or blocked (by the toxicity guardrail); with output fields also failed or cancelled, as the agent decided.")
    @Output(name = "outputs", type = OoaType.DICTIONARY, description = "The output fields asked for (empty when none were).")
    @Output(name = "trace", type = OoaType.LIST, description = "Each model turn and tool call, for review and audit.")
    @Output(name = "tokens", type = OoaType.NUMBER, description = "Total tokens used.")
    public Map<String, Object> run(ActionContext ctx,
            @Input(name = "goal", type = OoaType.STRING, required = false, visibleWhen = "goal_file=", description = "What the agent should achieve, e.g. the customer email to handle.") String goal,
            @Input(name = "instructions", type = OoaType.STRING, required = false, defaultValue = "\"You are a careful business assistant. Use the tools to act; never invent results.\"", description = "Role, policy and rules for the agent.") String instructions,
            @Input(name = "tools", type = OoaType.LIST, required = false, description = "Ids of the agents it may call, e.g. [\"lookup_order\", \"check_refund_policy\"].") List<Object> toolIds,
            @Input(name = "sensitive_tools", type = OoaType.LIST, required = false, description = "Agent ids that need a person's approval before each call (e.g. issue_refund).") List<Object> sensitiveIds,
            @Input(name = "provider", type = OoaType.STRING, required = false, defaultValue = "\"openai\"", enumValues = {"openai", "azure_openai", "anthropic", "openai_compatible", "huggingface", "aws_bedrock_sagemaker", "aws_bedrock", "google_vertex"}, description = GenAiPackage.D_PROVIDER) String provider,
            @Input(name = "connection", type = OoaType.STRING, required = false, description = ModelConnections.D_CONNECTION) String connection,
            @Input(name = "model", type = OoaType.STRING, required = false, description = GenAiPackage.D_MODEL) String model,
            @Input(name = "api_key", type = OoaType.CREDENTIAL, required = false, description = GenAiPackage.D_KEY) Object key,
            @Input(name = "base_url", type = OoaType.STRING, required = false, description = GenAiPackage.D_BASE) String base,
            @Input(name = "max_steps", type = OoaType.NUMBER, required = false, defaultValue = "8", newStepDefault = "25",
                    description = "Maximum model turns. New steps start at 25, room for longer tasks; steps saved before keep their own value (8 when they never set one).") int maxSteps,
            @Input(name = "max_tokens_total", type = OoaType.NUMBER, required = false, defaultValue = "60000", description = "Stop when this many tokens have been used.") int maxTotal,
            @Input(name = "mask_pii", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = GenAiPackage.D_MASK) boolean mask,
            @Input(name = "aws_access_key_id", type = OoaType.CREDENTIAL, required = false, description = GenAiPackage.D_AWS_KEY_ID) Object awsKeyId,
            @Input(name = "aws_region", type = OoaType.STRING, required = false, description = GenAiPackage.D_AWS_REGION) String awsRegion,
            @Input(name = "role", type = OoaType.STRING, required = false, example = "Accounts payable clerk", description = "Who the agent acts as; added in front of the instructions.") String role,
            @Input(name = "action_plan", type = OoaType.STRING, required = false, description = "The order in which to use the tools and when to stop or ask a person, in plain words.") String plan,
            @Input(name = "output_fields", type = OoaType.DICTIONARY, required = false, example = "{\"refund_amount\": \"amount refunded as a number\"}",
                    description = "Values the agent must return, name to description; they come back in outputs. Plain text answer when empty.") Map<String, Object> outputFields,
            @Input(name = "allow_cancel", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Let the agent end with status cancelled when the goal should not be pursued (with output fields only).") boolean allowCancel,
            @Input(name = "max_duration_seconds", type = OoaType.NUMBER, required = false, defaultValue = "0", description = "Stop with limit_reached after this many seconds; no time limit when 0.") int maxSeconds,
            @Input(name = "temperature", type = OoaType.NUMBER, required = false, defaultValue = "0", description = "0 = consistent, higher = more creative.") double temperature,
            @Input(name = "forms", type = OoaType.LIST, required = false, example = "[\"Forms/Approve refund.form.json\"]",
                    description = "Forms from the form designer the agent may show to the person at the runner, as tools, to ask for information or a decision (attended runners).") List<Object> forms,
            @Input(name = "form_timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "600", min = 10, max = 86400,
                    description = "How long a form waits for the person; no answer is reported to the agent as not answered.") double formTimeout,
            @Input(name = "toxicity_guardrail", type = OoaType.STRING, required = false, defaultValue = "\"off\"", enumValues = {"off", "log", "block"},
                    description = "Check the goal, the model's answers and the arguments it gives tools for toxic language (threats, self-harm, hate, insults, swearing): "
                            + "log records it in the trace; block stops the agent with status blocked.") String toxicityAction,
            @Input(name = "toxicity_level", type = OoaType.STRING, required = false, defaultValue = "\"medium\"", enumValues = {"low", "medium", "high"},
                    description = "From which level the guardrail acts: high only threats, self-harm and hate; medium also insults and explicit content; low also swearing.") String toxicityLevel,
            @Input(name = "blocked_terms", type = OoaType.LIST, required = false, description = "Your own words or phrases the guardrail treats as high, e.g. competitor names or internal code names.") List<Object> blockedTerms,
            @Input(name = "approvers", type = OoaType.STRING, required = false, example = "role:supervisor",
                    description = "When nobody is at the runner, a sensitive tool's approval goes to the Task inbox of these people (user:NAME or role:NAME, separated by commas). "
                            + "Empty: the approvers of the folder's AI guardrails policy, else denied at once.") String approvers,
            @Input(name = "approval_timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "600", min = 30, max = 1700,
                    description = "How long to wait for an answer in the Task inbox; no answer means no.") int approvalTimeout,
            @Input(name = "knowledge_indexes", type = OoaType.LIST, required = false, example = "[\"Knowledge/policies.kidx\"]",
                    description = "Knowledge indexes (Knowledge Q&A > Build index) the agent searches itself for facts, with a search_knowledge tool.") List<Object> knowledge,
            @Input(name = "mcp_server_url", type = OoaType.STRING, required = false, example = "https://mcp.example.com/mcp", description = "An MCP server whose tools the agent may use (Streamable HTTP).") String mcpUrl,
            @Input(name = "mcp_token", type = OoaType.CREDENTIAL, required = false, description = "The MCP server's bearer token, when it needs one.") Object mcpToken,
            @Input(name = "mcp_tools", type = OoaType.LIST, required = false, description = "Which of the server's tools it may use (names); empty: all. Name them in sensitive_tools as mcp:NAME (or mcp:* for all of them) to need approval.") List<Object> mcpTools,
            @Input(name = "goal_file", type = OoaType.FILE, required = false, visibleWhen = "goal=", example = "Inbox/request.txt",
                    description = "A text file holding the goal, read as UTF-8 when the step runs (at most 1 MB).") String goalFile,
            @Input(name = "workspace_folder", type = OoaType.FILE, required = false, example = "Work/claims",
                    description = "The folder the agent's tools may work in: file paths the model gives agents are kept inside it (one outside is refused), agents with a workspace_folder input "
                            + "receive it, and forms and knowledge indexes must be inside it. Any folder when empty.") String workspaceFolder,
            @Input(name = "credentials", type = OoaType.DICTIONARY, required = false, example = "{\"erp_password\": \"$erpPassword$\"}",
                    description = "Credentials from the vault the agents it runs may use, by the name of their Credential input. They are handed over directly and never shown to the model.") Map<String, Object> credentials,
            @Input(name = "outside_tools", type = OoaType.LIST, required = false, example = "[\"crm\", \"quotes\"]",
                    description = "MCP servers and A2A agents from Manage > Outside tools the agent may use, by name (only those kept for this agent's folder; One CommandCenter keeps their addresses and tokens). "
                            + "Rules and sensitive_tools name them mcp:NAME and a2a:NAME.") List<Object> outsideTools) {
        String g = goalText(ctx, goal, goalFile);
        return runAgent(ctx, g, instructions, toolIds, sensitiveIds, provider, connection, model, key, base, maxSteps, maxTotal, mask, awsKeyId, awsRegion,
                role, plan, outputFields, allowCancel, maxSeconds, temperature, forms, formTimeout, Toxicity.setting(toxicityAction, toxicityLevel, blockedTerms, "AGENT"),
                new Extras(approvers, approvalTimeout, knowledge, mcpUrl, McpPackage.secret(mcpToken), mcpTools, workspace(ctx, workspaceFolder), credentials(ctx, credentials), outsideTools));
    }

    /** Before outside tools (Phase 4.9d): the same agent without them. */
    public Map<String, Object> run(ActionContext ctx, String goal, String instructions, List<Object> toolIds, List<Object> sensitiveIds, String provider, String connection,
                                   String model, Object key, String base, int maxSteps, int maxTotal, boolean mask, Object awsKeyId, String awsRegion,
                                   String role, String plan, Map<String, Object> outputFields, boolean allowCancel, int maxSeconds, double temperature,
                                   List<Object> forms, double formTimeout, String toxicityAction, String toxicityLevel, List<Object> blockedTerms,
                                   String approvers, int approvalTimeout, List<Object> knowledge, String mcpUrl, Object mcpToken, List<Object> mcpTools,
                                   String goalFile, String workspaceFolder, Map<String, Object> credentials) {
        return run(ctx, goal, instructions, toolIds, sensitiveIds, provider, connection, model, key, base, maxSteps, maxTotal, mask, awsKeyId, awsRegion,
                role, plan, outputFields, allowCancel, maxSeconds, temperature, forms, formTimeout, toxicityAction, toxicityLevel, blockedTerms,
                approvers, approvalTimeout, knowledge, mcpUrl, mcpToken, mcpTools, goalFile, workspaceFolder, credentials, null);
    }

    /** Before the goal file, workspace folder and credentials (G6): the same agent without them. */
    public Map<String, Object> run(ActionContext ctx, String goal, String instructions, List<Object> toolIds, List<Object> sensitiveIds, String provider, String connection,
                                   String model, Object key, String base, int maxSteps, int maxTotal, boolean mask, Object awsKeyId, String awsRegion,
                                   String role, String plan, Map<String, Object> outputFields, boolean allowCancel, int maxSeconds, double temperature,
                                   List<Object> forms, double formTimeout, String toxicityAction, String toxicityLevel, List<Object> blockedTerms,
                                   String approvers, int approvalTimeout, List<Object> knowledge, String mcpUrl, Object mcpToken, List<Object> mcpTools) {
        return run(ctx, goal, instructions, toolIds, sensitiveIds, provider, connection, model, key, base, maxSteps, maxTotal, mask, awsKeyId, awsRegion,
                role, plan, outputFields, allowCancel, maxSeconds, temperature, forms, formTimeout, toxicityAction, toxicityLevel, blockedTerms,
                approvers, approvalTimeout, knowledge, mcpUrl, mcpToken, mcpTools, null, null, null, null);
    }

    /** The goal typed on the step, or read from its file as UTF-8 (G6). */
    static String goalText(ActionContext ctx, String goal, String goalFile) {
        boolean typed = goal != null && !goal.isBlank(), fromFile = goalFile != null && !goalFile.isBlank();
        if (typed && fromFile) throw new ActionException("AGENT.BAD_OPTION", "Give the goal as text or as a file, not both", "Clear goal or goal_file.");
        if (!fromFile) {
            if (!typed) throw new ActionException("AGENT.NO_GOAL", "The agent has no goal", "Type the goal, or choose a file holding it.");
            return goal;
        }
        Path p = ctx.resolvePath(goalFile);
        try {
            if (!java.nio.file.Files.isRegularFile(p)) throw new ActionException("AGENT.GOAL_NOT_FOUND", "Goal file not found: " + p, "Check the path; the file may have been moved or renamed.");
            if (java.nio.file.Files.size(p) > 1024 * 1024) throw new ActionException("AGENT.BAD_OPTION", "The goal file is larger than 1 MB", "Shorten the goal; give long documents to the agent through a knowledge index or a tool.");
            String s = new String(java.nio.file.Files.readAllBytes(p), java.nio.charset.StandardCharsets.UTF_8);
            if (s.startsWith("﻿")) s = s.substring(1);
            if (s.isBlank()) throw new ActionException("AGENT.NO_GOAL", "The goal file is empty: " + p.getFileName(), "Write the goal into the file, or type it on the step.");
            return s;
        } catch (java.io.IOException e) {
            throw new ActionException("FILE.IO_ERROR", e.getMessage(), "Check that the file exists, is not open in another program, and that the runner's account may read it.", true);
        }
    }

    /** The workspace folder as an absolute path, or null when none was given; it must exist (G6). */
    static Path workspace(ActionContext ctx, String folder) {
        if (folder == null || folder.isBlank()) return null;
        Path p = ctx.resolvePath(folder).toAbsolutePath().normalize();
        if (!java.nio.file.Files.isDirectory(p)) throw new ActionException("AGENT.WORKSPACE_NOT_FOUND", "The workspace folder does not exist: " + p, "Create the folder first, or choose another one.");
        return p;
    }

    /** Before approvers, knowledge and MCP (G44): the same agent without them. */
    public Map<String, Object> run(ActionContext ctx, String goal, String instructions, List<Object> toolIds, List<Object> sensitiveIds, String provider, String connection,
                                   String model, Object key, String base, int maxSteps, int maxTotal, boolean mask, Object awsKeyId, String awsRegion,
                                   String role, String plan, Map<String, Object> outputFields, boolean allowCancel, int maxSeconds, double temperature,
                                   List<Object> forms, double formTimeout, String toxicityAction, String toxicityLevel, List<Object> blockedTerms) {
        return runAgent(ctx, goal, instructions, toolIds, sensitiveIds, provider, connection, model, key, base, maxSteps, maxTotal, mask, awsKeyId, awsRegion,
                role, plan, outputFields, allowCancel, maxSeconds, temperature, forms, formTimeout, Toxicity.setting(toxicityAction, toxicityLevel, blockedTerms, "AGENT"), Extras.NONE);
    }

    /** G44: approvals through the Task inbox, knowledge indexes the agent searches, and an MCP server's tools; 4.9d: outside tools by name. */
    record Extras(String approvers, int approvalTimeout, List<Object> knowledge, String mcpUrl, String mcpToken, List<Object> mcpTools,
                  Path workspace, Map<String, SecureString> credentials, List<Object> outside) {
        static final Extras NONE = new Extras(null, 600, null, null, null, null);
        Extras(String approvers, int approvalTimeout, List<Object> knowledge, String mcpUrl, String mcpToken, List<Object> mcpTools) {
            this(approvers, approvalTimeout, knowledge, mcpUrl, mcpToken, mcpTools, null, Map.of(), null);
        }
        Extras(String approvers, int approvalTimeout, List<Object> knowledge, String mcpUrl, String mcpToken, List<Object> mcpTools, Path workspace, Map<String, SecureString> credentials) {
            this(approvers, approvalTimeout, knowledge, mcpUrl, mcpToken, mcpTools, workspace, credentials, null);
        }

        /** 4.7: the AI guardrails policy's approvers when the step names none (Q11). */
        Extras orApprovers(String policyApprovers) {
            if ((approvers != null && !approvers.isBlank()) || policyApprovers == null || policyApprovers.isBlank()) return this;
            return new Extras(policyApprovers, approvalTimeout, knowledge, mcpUrl, mcpToken, mcpTools, workspace, credentials, outside);
        }
    }
    static final String KNOWLEDGE_TOOL = "search_knowledge";

    /** RU-017: a service the agent's agent tools need; without it, a message that says what is missing and what to do. */
    static <T> T agentService(ActionContext ctx, String name, Class<T> kind, List<String> agentIds) {
        try { return ctx.service(name, kind); }
        catch (OoaException e) {
            if (!"SERVICE.UNAVAILABLE".equals(e.code())) throw e;
            throw new ActionException("SERVICE.UNAVAILABLE", "The agent may run other agents (" + String.join(", ", agentIds) + "), and this run cannot start agents",
                    "Run it from OneAgentStudio or One CommandCenter, which start agents for it; or take the agents out of the step's tools (an agent with no tools works from its instructions alone).");
        }
    }

    public Map<String, Object> run(ActionContext ctx, String goal, String instructions, List<Object> toolIds, List<Object> sensitiveIds, String provider, String connection,
                                   String model, Object key, String base, int maxSteps, int maxTotal, boolean mask, Object awsKeyId, String awsRegion,
                                   String role, String plan, Map<String, Object> outputFields, boolean allowCancel, int maxSeconds, double temperature) {
        return run(ctx, goal, instructions, toolIds, sensitiveIds, provider, connection, model, key, base, maxSteps, maxTotal, mask, awsKeyId, awsRegion,
                role, plan, outputFields, allowCancel, maxSeconds, temperature, null, 600, "off", "medium", null);
    }

    /** Earlier signature, kept for callers written before role, plan, outputs and limits. */
    public Map<String, Object> run(ActionContext ctx, String goal, String instructions, List<Object> toolIds, List<Object> sensitiveIds, String provider, String connection,
                                   String model, Object key, String base, int maxSteps, int maxTotal, boolean mask, Object awsKeyId, String awsRegion) {
        return run(ctx, goal, instructions, toolIds, sensitiveIds, provider, connection, model, key, base, maxSteps, maxTotal, mask, awsKeyId, awsRegion, null, null, null, false, 0, 0);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> runAgent(ActionContext ctx, String goal, String instructions, List<Object> toolIds, List<Object> sensitiveIds, String provider, String connection,
                                         String model, Object key, String base, int maxSteps, int maxTotal, boolean mask, Object awsKeyId, String awsRegion,
                                         String role, String plan, Map<String, Object> outputFields, boolean allowCancel, int maxSeconds, double temperature,
                                         List<Object> formPaths, double formTimeout, Toxicity.Setting toxic, Extras extras) {
        if (maxSeconds < 0) throw new ActionException("AGENT.BAD_OPTION", "max_duration_seconds cannot be negative", "Set max_duration_seconds to 0 (no limit) or a positive number of seconds.");
        long deadline = maxSeconds > 0 ? System.nanoTime() + maxSeconds * 1_000_000_000L : Long.MAX_VALUE;
        boolean structured = outputFields != null && !outputFields.isEmpty();
        StringBuilder extra = new StringBuilder();
        if (role != null && !role.isBlank()) extra.append("Your role: ").append(role.strip()).append("\n");
        if (plan != null && !plan.isBlank()) extra.append("Action plan: ").append(plan.strip()).append("\n");
        if (extras.workspace() != null) extra.append("Give file paths relative to the work folder; paths outside it are refused.\n");
        if (structured) {
            List<String> states = new ArrayList<>(List.of("completed", "failed"));
            if (allowCancel) states.add("cancelled");
            extra.append("When finished, reply with one JSON object and no tool calls, with keys \"status\" (one of ").append(String.join(", ", states))
                 .append("), \"answer\" (a short summary), and \"outputs\" holding exactly these keys: ").append(JsonLite.write(outputFields)).append(". Use null for values you could not find.\n");
        }
        // 4.7: the folder's AI guardrails policy: the prompt-injection check, tool rules and its approvers
        AiAgentGuard guard = AiAgentGuard.of(ctx);
        extras = extras.orApprovers(guard.approvers());
        List<Object> trace0 = new ArrayList<>();
        guard.checkStart(ctx, goal, (role == null ? "" : role + "\n") + (instructions == null ? "" : instructions) + (plan == null ? "" : "\n" + plan), trace0);
        // RU-017: the repository and the starting of agents are only needed when the agent may run other agents
        List<String> agentIds = new ArrayList<>();
        if (toolIds != null) for (Object o : toolIds) if (!Values.text(o).isBlank()) agentIds.add(Values.text(o));
        AutomationRepository repo = agentIds.isEmpty() ? null : agentService(ctx, "repository", AutomationRepository.class, agentIds);
        BotInvoker invoker = agentIds.isEmpty() ? null : agentService(ctx, "bot_invoker", BotInvoker.class, agentIds);
        Set<String> sensitive = new HashSet<>();
        if (sensitiveIds != null) for (Object o : sensitiveIds) sensitive.add(Values.text(o));
        Path workspace = extras.workspace();
        Map<String, SecureString> credentials = extras.credentials() == null ? Map.of() : extras.credentials();
        Map<String, Tool> tools = new LinkedHashMap<>();
        for (String id : agentIds) { Tool t = tool(repo, id, sensitive.contains(id), credentials.keySet(), workspace != null); tools.put(t.name(), t); }
        Map<String, FormTool> forms = new LinkedHashMap<>();
        if (formPaths != null) for (Object o : formPaths) {
            if (!inWorkspace(workspace, ctx.resolvePath(Values.text(o))))
                throw new ActionException("AGENT.OUTSIDE_WORKSPACE", "The form " + Values.text(o) + " is outside the workspace folder " + workspace, "Move the form into the workspace folder, or choose another folder.");
            FormTool ft = formTool(ctx, Values.text(o)); if (tools.containsKey(ft.name())) throw new ActionException("AGENT.BAD_OPTION", "A tool and a form are both named " + ft.name(), "Give the tool or the form another name; the agent tells them apart by name."); forms.put(ft.name(), ft);
        }
        List<Path> indexes = new ArrayList<>();
        if (extras.knowledge() != null) for (Object o : extras.knowledge()) {
            Path ip = ctx.resolvePath(Values.text(o));
            if (!inWorkspace(workspace, ip))
                throw new ActionException("AGENT.OUTSIDE_WORKSPACE", "The knowledge index " + Values.text(o) + " is outside the workspace folder " + workspace, "Move the index into the workspace folder, or choose another folder.");
            if (!java.nio.file.Files.isRegularFile(ip)) throw new ActionException("AGENT.KNOWLEDGE_NOT_FOUND", "Knowledge index not found: " + ip, "Build it with Knowledge Q&A > Build index.");
            indexes.add(ip);
        }
        McpClient mcp = null;
        Map<String, Map<String, Object>> mcpTools = new LinkedHashMap<>();   // tool name for the model -> the server's tool
        if (extras.mcpUrl() != null && !extras.mcpUrl().isBlank()) {
            mcp = new McpClient(extras.mcpUrl(), extras.mcpToken(), java.time.Duration.ofSeconds(120));
            mcp.initialize();
            Set<String> allowed = new HashSet<>();
            if (extras.mcpTools() != null) for (Object o : extras.mcpTools()) allowed.add(Values.text(o).strip());
            for (Map<String, Object> mt : mcp.tools()) {
                String n = String.valueOf(mt.get("name"));
                if (!allowed.isEmpty() && !allowed.contains(n)) continue;
                String local = ("mcp_" + n.replaceAll("[^A-Za-z0-9_-]", "_"));
                if (local.length() > 64) local = local.substring(0, 64);
                if (tools.containsKey(local) || forms.containsKey(local)) throw new ActionException("AGENT.BAD_OPTION", "Two tools are both named " + local, "Give one of the two tools another name; the agent tells them apart by name.");
                guard.checkDescription(ctx, AiAgentGuard.ToolRef.mcp(n, null), mt.getOrDefault("description", "") + "\n" + JsonLite.write(mt.getOrDefault("inputSchema", Map.of())), trace0);
                mcpTools.put(local, mt);
            }
            if (!allowed.isEmpty() && mcpTools.size() < allowed.size()) ctx.warn("The MCP server does not offer every tool named in mcp_tools");
        }
        AiAgentOutside outside = outsideTools(ctx, extras, sensitive, tools, forms, mcpTools, guard, trace0);
        // RU-062: an agent with no tools (classify an e-mail, draft a reply) is one model call with its instructions; only
        // an agent given nothing at all to work from is refused
        boolean noTools = tools.isEmpty() && forms.isEmpty() && indexes.isEmpty() && mcpTools.isEmpty() && outside.isEmpty();
        if (noTools && (goal == null || goal.isBlank()) && (instructions == null || instructions.isBlank()))
            throw new ActionException("AGENT.NOTHING_TO_DO", "The agent has no goal, no instructions and no tools",
                    "Give the agent a goal or instructions (and tools when it must act: an agent it may run, a form, a knowledge index, an MCP server or an outside tool).");
        List<Map<String, Object>> toolSpecs = new ArrayList<>();
        for (Tool t : tools.values())
            toolSpecs.add(Map.of("name", t.name(), "description", t.flow().get("description") + (t.sensitive() ? " (Needs human approval; may be denied.)" : ""), "input_schema", t.schema()));
        for (FormTool ft : forms.values()) toolSpecs.add(Map.of("name", ft.name(), "description", ft.description(), "input_schema", ft.schema()));
        if (!indexes.isEmpty()) toolSpecs.add(Map.of("name", KNOWLEDGE_TOOL, "description", "Search the company's documents for passages that answer a question. Use it for facts and rules; cite what you use.",
                "input_schema", Map.of("type", "object", "properties", Map.of("query", Map.of("type", "string", "description", "The question or words to look for.")), "required", List.of("query"))));
        for (var e : mcpTools.entrySet()) {
            boolean sens = sensitiveMcp(sensitive, String.valueOf(e.getValue().get("name")));
            toolSpecs.add(Map.of("name", e.getKey(), "description", String.valueOf(e.getValue().getOrDefault("description", "")) + (sens ? " (Needs human approval; may be denied.)" : ""),
                    "input_schema", e.getValue().get("inputSchema") instanceof Map<?, ?> sch ? sch : Map.of("type", "object")));
        }
        toolSpecs.addAll(outside.specs());
        if (toxic != null && toxic.on()) {
            Toxicity.Rating g = Toxicity.check(ctx, toxic, goal, "goal", "AGENT.TOXIC", true);
            if (g != null && g.atLeast(toxic.level())) {
                trace0.add(Out.of("type", "guardrail", "message", "toxicity in the goal: " + g.level(), "categories", g.categories()));
                if (toxic.action().equals("block")) return result("blocked", "The goal was not acted on: the toxicity guardrail rated it " + g.level() + " (" + String.join(", ", g.categories()) + ").", trace0, 0);
            }
        }
        LlmClient.Config cfg = ModelConnections.config(ctx, connection, provider, model, key, base, temperature, 2048, mask, awsKeyId, awsRegion);
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", (instructions == null ? "" : instructions) + "\n" + extra + (noTools
                ? "Rules: you have no tools; use only facts from the goal and these instructions; reply with the final answer."
                : "Rules: act only through the tools; use only facts from the goal and tool results; "
                + "if a tool is denied, do not retry it; when finished, reply with the final answer and no tool calls.")));
        messages.add(Map.of("role", "user", "content", goal));
        List<Object> trace = new ArrayList<>(trace0);
        String[] refused = new String[1];
        int tokens = 0;
        for (int step = 1; step <= maxSteps; step++) {
            ctx.checkCancelled();
            if (tokens >= maxTotal) return result("limit_reached", "Stopped: token limit of " + maxTotal + " reached.", trace, tokens);
            if (System.nanoTime() > deadline) return result("limit_reached", "Stopped: time limit of " + maxSeconds + " s reached.", trace, tokens);
            LlmClient.Reply r = LlmClient.chat(ctx, cfg, messages, toolSpecs, false, "agent");
            tokens += r.inTokens() + r.outTokens();
            List<Object> calls = new ArrayList<>();
            for (LlmClient.ToolCall tc : r.toolCalls()) calls.add(Map.of("id", tc.id(), "name", tc.name(), "args", tc.args()));
            Map<String, Object> asst = new LinkedHashMap<>();
            asst.put("role", "assistant");
            asst.put("content", r.text());
            asst.put("tool_calls", calls);
            messages.add(asst);
            trace.add(Out.of("type", "model", "step", step, "text", r.text(), "tool_calls", r.toolCalls().stream().map(LlmClient.ToolCall::name).toList()));
            if (toxic != null && toxic.on()) {  // the answer and the arguments the model wants to pass on
                StringBuilder said = new StringBuilder(r.text() == null ? "" : r.text());
                for (LlmClient.ToolCall tc : r.toolCalls()) said.append('\n').append(JsonLite.write(tc.args()));
                Toxicity.Rating a = Toxicity.check(ctx, toxic, said.toString(), "model's answer", "AGENT.TOXIC", true);
                if (a != null && a.atLeast(toxic.level())) {
                    trace.add(Out.of("type", "guardrail", "message", "toxicity in the model's answer: " + a.level(), "categories", a.categories()));
                    if (toxic.action().equals("block"))
                        return result("blocked", "Stopped by the toxicity guardrail: the model's answer rated " + a.level() + " (" + String.join(", ", a.categories()) + ").", trace, tokens);
                }
            }
            if (r.toolCalls().isEmpty()) {
                if (!structured) return result("completed", r.text() == null ? "" : r.text(), trace, tokens);
                return structuredResult(r.text(), outputFields, allowCancel, trace, tokens);
            }
            for (LlmClient.ToolCall tc : r.toolCalls()) {
                Tool t = tools.get(tc.name());
                FormTool ft = forms.get(tc.name());
                String content;
                // 4.7: the tool rules before every call: block stops the step, ask waits for a person's answer
                AiAgentGuard.ToolRef ref = t == null && ft == null && outside.has(tc.name()) ? outside.ref(tc.name()) : toolRef(tc.name(), t, ft, mcpTools.get(tc.name()), !indexes.isEmpty());
                boolean ask = ref != null && guard.beforeCall(ctx, ref, trace);
                boolean approved = ask && approve(ctx, ref.label(), tc.args(), extras, trace);
                if (ask) trace.add(Map.of("type", "approval", "tool", ref.label(), "status", approved ? "approved" : "denied"));
                if (ask && !approved) content = JsonLite.write(Map.of("status", "denied", "error", "A person did not approve this action. Do not retry; explain the outcome."));
                else if (t == null && ft == null && tc.name().equals(KNOWLEDGE_TOOL) && !indexes.isEmpty()) content = searchKnowledge(ctx, indexes, tc.args(), trace);
                else if (t == null && ft == null && outside.has(tc.name())) content = outside.call(ctx, tc.name(), tc.args(), ask, extras, deadline, trace);
                else if (t == null && ft == null && mcpTools.containsKey(tc.name())) {
                    Map<String, Object> mt = mcpTools.get(tc.name());
                    String server = String.valueOf(mt.get("name"));
                    if (!ask && sensitiveMcp(sensitive, server) && !approve(ctx, "mcp:" + server, tc.args(), extras, trace)) {
                        content = JsonLite.write(Map.of("status", "denied", "error", "A person did not approve this action. Do not retry; explain the outcome."));
                        trace.add(Map.of("type", "approval", "tool", "mcp:" + server, "status", "denied"));
                    } else {
                        Map<String, Object> res;
                        try { res = mcp.call(server, tc.args()); }
                        catch (ActionException e) { res = Map.of("is_error", true, "text", e.getMessage()); }
                        content = JsonLite.write(Out.of("status", Boolean.TRUE.equals(res.get("is_error")) ? "error" : "success", "text", res.get("text"), "result", res.get("structured")));
                        trace.add(Out.of("type", "tool", "tool", "mcp:" + server, "arguments", tc.args(), "status", Boolean.TRUE.equals(res.get("is_error")) ? "error" : "success"));
                    }
                }
                else if (t == null && ft != null) content = askForm(ctx, ft, tc.args(), formTimeout, trace);
                else if (t == null) {
                    content = JsonLite.write(Map.of("status", "rejected", "error", "Tool '" + tc.name() + "' is not available. Use one of " + tools.keySet() + "."));
                    trace.add(Map.of("type", "guardrail", "message", "rejected unknown tool " + tc.name()));
                } else if (checkArgs(t, tc.args()) != null) {
                    content = JsonLite.write(Map.of("status", "rejected", "error", checkArgs(t, tc.args())));
                    trace.add(Map.of("type", "guardrail", "message", "invalid arguments for " + t.botId()));
                } else if (toolInputs(t, tc.args(), workspace, credentials, refused) == null) {
                    content = JsonLite.write(Map.of("status", "rejected", "error", refused[0]));
                    trace.add(Map.of("type", "guardrail", "message", "path outside the workspace folder for " + t.botId()));
                } else if (!ask && t.sensitive() && !approve(ctx, t.botId(), tc.args(), extras, trace)) {
                    content = JsonLite.write(Map.of("status", "denied", "error", "A person did not approve this action. Do not retry; explain the outcome."));
                    trace.add(Map.of("type", "approval", "tool", t.botId(), "status", "denied"));
                    ctx.warn("Sensitive agent " + t.botId() + " was not approved");
                } else {
                    if (!ask && t.sensitive()) trace.add(Map.of("type", "approval", "tool", t.botId(), "status", "approved"));
                    RunResult res = invoker.invoke(t.botId(), toolInputs(t, tc.args(), workspace, credentials, refused));
                    Map<String, Object> payload = res.ok() ? Out.of("status", "success", "outputs", Values.toJsonable(res.outputs()))
                            : Out.of("status", res.status(), "error", Values.toJsonable(res.error()));
                    content = JsonLite.write(payload);
                    trace.add(Out.of("type", "tool", "tool", t.botId(), "arguments", tc.args(), "status", res.status(), "run_id", res.runId()));
                }
                if (content.length() > 8000) content = content.substring(0, 8000) + "...(truncated)";
                if (ref != null && (approved || !ask)) guard.checkResult(ctx, ref, content, trace);   // 4.7: what goes back to the model
                messages.add(Map.of("role", "tool", "tool_call_id", tc.id(), "name", tc.name(), "content", content));
            }
        }
        return result("limit_reached", "Stopped after " + maxSteps + " steps without a final answer.", trace, tokens);
    }

    /** 4.9d: the step's outside tools (registry names), with the names its other tools use kept apart. */
    static AiAgentOutside outsideTools(ActionContext ctx, Extras extras, Set<String> sensitive, Map<String, Tool> tools, Map<String, FormTool> forms,
                                       Map<String, Map<String, Object>> mcpTools, AiAgentGuard guard, List<Object> trace) {
        if (extras.outside() == null || extras.outside().isEmpty()) return AiAgentOutside.NONE;
        Set<String> taken = new HashSet<>(tools.keySet());
        taken.addAll(forms.keySet());
        taken.addAll(mcpTools.keySet());
        taken.add(KNOWLEDGE_TOOL);
        return AiAgentOutside.of(ctx, extras.outside(), sensitive, taken, guard, trace);
    }

    /** 4.7: the tool a call is for, as the tool rules see it; null for a tool the step does not have. */
    static AiAgentGuard.ToolRef toolRef(String name, Tool t, FormTool ft, Map<String, Object> mcpTool, boolean knowledge) {
        if (t != null) return AiAgentGuard.ToolRef.agent(t.botId());
        if (ft != null) return AiAgentGuard.ToolRef.FORM;
        if (knowledge && name.equals(KNOWLEDGE_TOOL)) return AiAgentGuard.ToolRef.KNOWLEDGE;
        if (mcpTool != null) return AiAgentGuard.ToolRef.mcp(String.valueOf(mcpTool.get("name")), null);
        return null;
    }

    /** Shows a form to the person and reports what happened to the model; unattended runners have nobody to ask. */
    @SuppressWarnings("unchecked")
    static String askForm(ActionContext ctx, FormTool ft, Map<String, Object> args, double timeout, List<Object> trace) {
        Map<String, Object> props = (Map<String, Object>) ft.schema().get("properties");
        Map<String, Object> values = new LinkedHashMap<>();
        for (var e : args.entrySet()) if (props.containsKey(e.getKey())) values.put(e.getKey(), e.getValue());
        if (formAsker == null || ((GraphicsEnvironment.isHeadless() || "unattended".equals(System.getProperty("ooa.runMode"))) && formAsker == DEFAULT_ASKER)) {
            trace.add(Out.of("type", "form", "form", ft.title(), "status", "unavailable"));
            return JsonLite.write(Map.of("status", "unavailable", "error", "Nobody is at this runner to fill in the form. Do not retry; finish without this information."));
        }
        Map<String, Object> r;
        try { r = formAsker.ask(ctx, ft, values, timeout); }
        catch (ActionException e) {
            trace.add(Out.of("type", "form", "form", ft.title(), "status", "failed", "error", e.code()));
            return JsonLite.write(Map.of("status", "failed", "error", e.getMessage()));
        }
        String button = String.valueOf(r.getOrDefault("button", ""));
        boolean submitted = Boolean.TRUE.equals(r.get("submitted"));
        String status = submitted ? "submitted" : button.equals("timeout") ? "not_answered" : button.equals("closed") ? "closed" : "button";
        trace.add(Out.of("type", "form", "form", ft.title(), "status", status, "button", button));
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("status", status);
        if (!button.isEmpty()) reply.put("button", button);
        if (submitted || status.equals("button")) reply.put("values", Values.toJsonable(r.get("values")));
        if (status.equals("not_answered")) reply.put("note", "The person did not answer in time. Do not retry the form.");
        if (status.equals("closed")) reply.put("note", "The person closed the form without submitting it.");
        return JsonLite.write(reply);
    }

    static final FormAsker DEFAULT_ASKER = formAsker;

    private static Map<String, Object> result(String status, String answer, List<Object> trace, int tokens) {
        return Out.of("answer", answer, "status", status, "trace", trace, "tokens", BigDecimal.valueOf(tokens), "outputs", new LinkedHashMap<>());
    }

    /** Reads the final JSON answer: status (an allowed end state), answer, and exactly the requested output fields. */
    static Map<String, Object> structuredResult(String text, Map<String, Object> fields, boolean allowCancel, List<Object> trace, int tokens) {
        Map<String, Object> outputs = new LinkedHashMap<>();
        for (String f : fields.keySet()) outputs.put(f, null);
        Object j;
        try { j = LlmClient.parseJson(text); }
        catch (ActionException e) {
            trace.add(Map.of("type", "guardrail", "message", "final answer was not the requested JSON"));
            return Out.of("answer", text == null ? "" : text, "status", "failed", "trace", trace, "tokens", BigDecimal.valueOf(tokens), "outputs", outputs);
        }
        Map<?, ?> m = j instanceof Map<?, ?> mm ? mm : Map.of();
        String status = String.valueOf(m.get("status")).toLowerCase(Locale.ROOT);
        if (!(status.equals("completed") || status.equals("failed") || (allowCancel && status.equals("cancelled")))) status = "failed";
        if (m.get("outputs") instanceof Map<?, ?> o) for (String f : fields.keySet()) outputs.put(f, o.get(f));
        Object answer = m.get("answer");
        return Out.of("answer", answer == null ? "" : Values.text(answer), "status", status, "trace", trace, "tokens", BigDecimal.valueOf(tokens), "outputs", outputs);
    }
}
