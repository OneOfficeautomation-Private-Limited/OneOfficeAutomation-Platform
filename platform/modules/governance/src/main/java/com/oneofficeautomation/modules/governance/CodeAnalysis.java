package com.oneofficeautomation.modules.governance;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import com.oneofficeautomation.runner.Steps;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;
import java.util.regex.Pattern;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Code analysis: checks agents against One CommandCenter's policy, a set of rules each switched on with a severity
 * (error or warning) and its own settings. Analysis runs on demand, and at every check-in; when the policy says so, a
 * check-in with errors is refused. Each analysed version's report is stored, and a report of the whole repository can
 * be downloaded. Workflows and forms are not analysed (they have no steps).
 */
public final class CodeAnalysis {
    /** The rules with their defaults: enabled, severity and settings. */
    public static final Map<String, Map<String, Object>> RULES = new LinkedHashMap<>();
    static {
        rule("hardcoded_secrets", true, "error", Map.of(), "Passwords, tokens and keys typed into steps instead of coming from the vault");
        rule("forbidden_actions", false, "error", Map.of("actions", List.of()), "Actions (or whole toolkits, e.g. ooa.shell/) agents may not use");
        rule("require_error_handling", true, "warning", Map.of("min_steps", 5), "Agents with more than a few steps should handle errors with Try/Catch");
        rule("empty_catch", true, "warning", Map.of(), "A Catch block that does nothing hides errors");
        rule("require_description", true, "warning", Map.of(), "Every agent says what it does");
        rule("variable_naming", false, "warning", Map.of("pattern", "^[a-z][a-z0-9_]*$"), "Variable names follow the naming pattern");
        rule("unused_variables", true, "warning", Map.of(), "Variables no step uses");
        rule("disabled_steps", true, "warning", Map.of(), "Steps switched off are left in the agent");
        // command review C8 (9 Nov 2026): AA keeps its Goto for migrated bots only; ours stays, with a hint
        rule("go_to", true, "warning", Map.of(), "Go to jumps make an agent hard to follow; prefer Loop, If, Exit loop or a subflow");
        rule("long_waits", true, "warning", Map.of("max_seconds", 600), "Fixed delays longer than the limit");
        rule("max_steps", true, "warning", Map.of("limit", 300), "Very long agents are hard to maintain; split them into child agents");
        rule("max_nesting", true, "warning", Map.of("limit", 6), "Blocks nested deeper than the limit");
        // G42: captured objects kept once in a shared object repository, and (as Blue Prism enforces) screen steps only in object agents
        rule("repository_objects", false, "error", Map.of(), "Web and desktop steps use elements of a shared object repository, not objects captured into the agent");
        rule("ui_in_object_agents", false, "error", Map.of("tag", "object-agent", "toolkits", List.of("ooa.browser/", "ooa.desktop_ui/", "ooa.desktop/", "ooa.window/")),
                "Only agents with the tag work on screens; process agents call them with Run agent");
        // G83: connector groups, as Power Automate's data policies: business, blocked, and neutral (data-only) toolkits;
        // every other toolkit is non-business, and one agent may not use business and non-business toolkits together
        rule("connector_groups", false, "error", Map.of("business", List.of(), "blocked", List.of(), "neutral", neutralToolkits()),
                "Toolkits are grouped as business, non-business (the rest) and blocked; an agent may not mix business and non-business ones");
        // Phase 2.12: a private variable is masked in logs, but writing it to a log on purpose is still a smell
        rule("private_to_log", true, "warning", Map.of(), "A private variable is written by a Log step");
        // Phase 4.6: AI agent steps that a run can rely on to stop (Q8): a time limit, and turns and tokens within the thresholds
        rule("ai_agent_limits", true, "warning", ordered("max_steps", 25, "max_tokens", 200_000),
                "AI agent steps have a time limit, and their model turns and tokens stay within the thresholds (no limit given as a variable)");
        // Q9: the tools listed (agent ids, paths or folders; mcp:NAME, mcp:*, a2a:NAME, a2a:*) need a person's approval
        rule("ai_agent_sensitive_tools", true, "warning", ordered("tools", List.of(), "open_mcp_servers", true, "need_approvers", true),
                "AI agents ask a person before using a sensitive tool (agent ids, paths or folders, mcp:NAME, mcp:*, a2a:NAME); "
                        + "also MCP servers with every tool offered, and approval with nobody named to ask");
        // a tool agent with no description fails at run time (AGENT.TOOL_UNDOCUMENTED): found at check-in instead
        rule("ai_agent_tool_description", true, "error", Map.of(),
                "Every agent an AI agent uses as a tool has a description (its latest version), which the model reads to choose it");
    }

    /** Settings in the order they are shown. */
    private static Map<String, Object> ordered(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** The action of the AI agent step. */
    public static final String AI_AGENT = "ooa.ai_agent/run";
    private static String label(Map<String, Object> step) {
        return step.get("args") instanceof Map<?, ?> a && a.get("label") != null ? "'" + a.get("label") + "'" : "a label";
    }

    /** Toolkits that only work on the agent's own values (text, numbers, dates, lists): in no group, so they mix with both. */
    public static List<String> neutralToolkits() { return List.of("core", "ooa.string", "ooa.number", "ooa.datetime", "ooa.boolean", "ooa.convert", "ooa.list", "ooa.dictionary",
            "ooa.datatable", "ooa.log", "ooa.json", "ooa.xml", "ooa.csv", "ooa.locks", "ooa.jobs"); }

    /** True when the action belongs to one of the toolkits listed (a toolkit id, or a prefix ending in * such as ooa.aws*). */
    public static boolean inGroup(String action, List<String> group) {
        String pid = action.contains("/") ? action.substring(0, action.indexOf('/')) : action;
        for (String g : group) {
            String t = g.trim();
            if (t.endsWith("/")) t = t.substring(0, t.length() - 1);
            if (t.isEmpty()) continue;
            if (t.endsWith("*") ? pid.startsWith(t.substring(0, t.length() - 1)) : pid.equals(t)) return true;
        }
        return false;
    }

    private static void rule(String id, boolean on, String severity, Map<String, Object> params, String description) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("enabled", on); r.put("severity", severity); r.put("params", params); r.put("description", description);
        RULES.put(id, r);
    }

    public static final Pattern SECRET_NAME = Pattern.compile("(?i).*(password|passwd|pwd|secret|token|api_?key|apikey|client_secret|private_key).*");

    private final ModuleContext ctx;
    private final Db db;

    public CodeAnalysis(ModuleContext ctx) { this.ctx = ctx; this.db = ctx.db(); }

    /** The folders' code analysis policies (set once the module has made both). */
    Policies policies;

    /** The default policy (for folders without their own, Manage > Policies): the defaults with the saved changes, plus enforce_at_checkin. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> policy() {
        Map<String, Object> saved = Map.of();
        Map<String, Object> row = db.one("SELECT json_value FROM code_policy WHERE id = 1");
        if (row != null) saved = (Map<String, Object>) JsonLite.parse((String) row.get("json_value"));
        return effective(saved);
    }

    /** The policy for an agent: its folder's code analysis policy (or the nearest folder's above it), else the default, with its name. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> policyFor(String path) {
        Map<String, Object> own = policies.find("code", ModuleContext.folderOf(path == null ? "" : path));
        Map<String, Object> p = new LinkedHashMap<>(own == null ? policy() : effective((Map<String, Object>) own.get("rules")));
        p.put("name", own == null ? Policies.DEFAULT_NAME : own.get("name"));
        return p;
    }

    /** A saved policy (only what differs from the rules' defaults) as the full set of rules in force. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> effective(Map<String, Object> saved) {
        Map<String, Object> rules = new LinkedHashMap<>();
        Map<String, Object> changed = saved.get("rules") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        for (var e : RULES.entrySet()) {
            Map<String, Object> r = new LinkedHashMap<>(e.getValue());
            if (changed.get(e.getKey()) instanceof Map<?, ?> c) {
                if (c.get("enabled") instanceof Boolean b) r.put("enabled", b);
                if (c.get("severity") instanceof String sv) r.put("severity", sv);
                if (c.get("params") instanceof Map<?, ?> pm) {
                    Map<String, Object> p = new LinkedHashMap<>((Map<String, Object>) r.get("params"));
                    p.putAll(yesNo(p, (Map<String, Object>) pm));
                    r.put("params", p);
                }
            }
            rules.put(e.getKey(), r);
        }
        return Map.of("enforce_at_checkin", Boolean.TRUE.equals(saved.get("enforce_at_checkin")), "rules", rules);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> savePolicy(User by, Map<String, Object> p, String ip) {
        ctx.require(by, "settings.manage", "change the code analysis policy");
        Map<String, Object> clean = clean(p);
        Map<String, Object> before = db.one("SELECT json_value FROM code_policy WHERE id = 1");
        Map<String, Object> was = before == null ? Map.of() : (Map<String, Object>) JsonLite.parse((String) before.get("json_value"));
        String json = JsonLite.write(clean);
        if (db.update("UPDATE code_policy SET json_value = ?, updated = ?, updated_by = ? WHERE id = 1", json, now(), by.username()) == 0)
            db.update("INSERT INTO code_policy (id, json_value, updated, updated_by) VALUES (1,?,?,?)", json, now(), by.username());
        // the Audit Trail keeps the rules as they were and as they are now
        Map<String, Object> changes = new LinkedHashMap<>();
        Policies.wasNow(changes, "enforce_at_checkin", Boolean.TRUE.equals(was.get("enforce_at_checkin")), clean.get("enforce_at_checkin"));
        Policies.wasNow(changes, "rules", was.get("rules") == null ? Map.of() : was.get("rules"), clean.get("rules"));
        ctx.audit(by.username(), "analysis.policy", "policy", null, changes, "ok", ip);
        return policy();
    }

    /** A policy as it is saved: enforce_at_checkin and each rule's changes, checked (known rules, error or warning, a valid pattern). */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> clean(Map<String, Object> p) {
        Map<String, Object> clean = new LinkedHashMap<>();
        clean.put("enforce_at_checkin", Boolean.TRUE.equals(p.get("enforce_at_checkin")));
        Map<String, Object> rules = new LinkedHashMap<>();
        if (p.get("rules") instanceof Map<?, ?> rm) for (var e : ((Map<String, Object>) rm).entrySet()) {
            if (!RULES.containsKey(e.getKey())) throw new OoaException("CR.BAD_INPUT", "Unknown rule '" + e.getKey() + "'", "Rules: " + RULES.keySet());
            if (!(e.getValue() instanceof Map<?, ?> r)) continue;
            Map<String, Object> c = new LinkedHashMap<>();
            if (r.get("enabled") instanceof Boolean b) c.put("enabled", b);
            if (r.get("severity") != null) {
                String sv = String.valueOf(r.get("severity"));
                if (!Set.of("error", "warning").contains(sv)) throw new OoaException("CR.BAD_INPUT", "Severity is error or warning");
                c.put("severity", sv);
            }
            if (r.get("params") instanceof Map<?, ?> pm) {
                if (pm.get("pattern") instanceof String pat) try { Pattern.compile(pat); } catch (RuntimeException x) { throw new OoaException("CR.BAD_INPUT", "The naming pattern is not a valid regular expression"); }
                c.put("params", yesNo((Map<String, Object>) RULES.get(e.getKey()).get("params"), (Map<String, Object>) pm));
            }
            rules.put(e.getKey(), c);
        }
        clean.put("rules", rules);
        return clean;
    }

    /** Phase 4.6d: saved settings with yes/no settings as true or false (the rules editor saved "true" and "false" as text before). */
    static Map<String, Object> yesNo(Map<String, Object> defaults, Map<String, Object> saved) {
        Map<String, Object> out = new LinkedHashMap<>(saved);
        for (var e : saved.entrySet())
            if (defaults.get(e.getKey()) instanceof Boolean && e.getValue() instanceof String s) out.put(e.getKey(), s.strip().equalsIgnoreCase("true"));
        return out;
    }

    record Violation(String rule, String severity, String stepId, String message) {
        Map<String, Object> map() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rule", rule); m.put("severity", severity); m.put("step", stepId); m.put("message", message);
            return m;
        }
    }

    /** Checks a flow against the default policy. */
    public List<Map<String, Object>> check(Map<String, Object> flow) { return check(flow, policy()); }

    /**
     * Phase 2.8: a flow checked against the built-in rules as they come (no saved policy), as Studio does when it is
     * not signed in to One CommandCenter.
     */
    public static Map<String, Object> analyzeWithDefaults(Map<String, Object> flow) {
        Map<String, Object> rep = report(null, null, check(flow, effective(Map.of()), null));
        rep.put("policy", Policies.DEFAULT_NAME);
        rep.put("defaults", true);
        return rep;
    }

    /**
     * Phase 4.6: what some rules need from the repository: an agent id's path and its latest checked-in content (null
     * when there is no such agent). Studio's offline analysis has no repository, so it passes none.
     */
    public interface Repo {
        String pathOf(String agentId);
        Map<String, Object> latest(String agentId);
    }

    /** The repository as the rules see it, for one check (each agent looked up once). */
    @SuppressWarnings("unchecked")
    Repo repo() {
        Map<String, Optional<String>> paths = new HashMap<>();
        Map<String, Optional<Map<String, Object>>> flows = new HashMap<>();
        return new Repo() {
            public String pathOf(String agentId) {
                return paths.computeIfAbsent(agentId, k -> {
                    Map<String, Object> r = db.one("SELECT path FROM bots WHERE bot_id = ? AND deleted_at IS NULL", k);
                    return Optional.ofNullable(r == null ? null : (String) r.get("path"));
                }).orElse(null);
            }
            public Map<String, Object> latest(String agentId) {
                return flows.computeIfAbsent(agentId, k -> {
                    String path = pathOf(k);
                    if (path == null) return Optional.empty();
                    try { return Optional.ofNullable((Map<String, Object>) ctx.agentContent(path, "latest").get("flow")); }
                    catch (OoaException e) { return Optional.empty(); }
                }).orElse(null);
            }
        };
    }

    /** Checks a flow against a policy (the agent's folder's, from policyFor), with the repository for the rules that need it. */
    public List<Map<String, Object>> check(Map<String, Object> flow, Map<String, Object> policy) { return check(flow, policy, repo()); }

    /** Checks a flow against a policy; without a repository (null) the rules that need one skip what they cannot know. */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> check(Map<String, Object> flow, Map<String, Object> policy, Repo repo) {
        Map<String, Object> rules = (Map<String, Object>) policy.get("rules");
        List<Violation> out = new ArrayList<>();
        List<Object> top = (List<Object>) flow.getOrDefault("steps", List.of());
        List<Map<String, Object>> all = Steps.walkFlow(flow);   // the subflows' and the error handler's steps too
        String json = JsonLite.write(flow.getOrDefault("steps", List.of())) + (flow.containsKey("subflows") ? JsonLite.write(flow.get("subflows")) : "")
                + (flow.containsKey("onError") ? JsonLite.write(flow.get("onError")) : "");
        for (var e : rules.entrySet()) {
            Map<String, Object> r = (Map<String, Object>) e.getValue();
            if (!Boolean.TRUE.equals(r.get("enabled"))) continue;
            String sev = String.valueOf(r.get("severity"));
            Map<String, Object> p = (Map<String, Object>) r.get("params");
            switch (e.getKey()) {
                case "hardcoded_secrets" -> {
                    for (Map<String, Object> s : all) secrets(s.get("args"), "", s, sev, out);
                    for (Object v : (List<Object>) flow.getOrDefault("variables", List.of()))
                        if (v instanceof Map<?, ?> vm && vm.get("default") instanceof String d && !d.isEmpty() && SECRET_NAME.matcher(String.valueOf(vm.get("name"))).matches())
                            out.add(new Violation("hardcoded_secrets", sev, null, "Variable $" + vm.get("name") + " has a secret-looking default value; make it a Credential from the vault"));
                }
                case "forbidden_actions" -> {
                    List<String> bad = csv(p.get("actions"));
                    for (Map<String, Object> s : all) {
                        String a = String.valueOf(s.get("action"));
                        for (String b : bad) if (!b.isBlank() && (a.equals(b) || (b.endsWith("/") && a.startsWith(b)) || (b.endsWith("*") && a.startsWith(b.substring(0, b.length() - 1)))))
                            { out.add(new Violation("forbidden_actions", sev, id(s), "The action " + a + " is not allowed by the policy")); break; }
                    }
                }
                case "require_error_handling" -> {
                    int min = num(p.get("min_steps"), 5);
                    if (all.size() > min && Steps.onError(flow) == null && all.stream().noneMatch(s -> "core/try".equals(s.get("action"))))
                        out.add(new Violation("require_error_handling", sev, null, "The agent has " + all.size() + " steps and no Try/Catch"));
                }
                case "empty_catch" -> {
                    for (Map<String, Object> s : all) if ("core/try".equals(s.get("action")))
                        for (Object c : (List<Object>) s.getOrDefault("catch", List.of()))
                            if (c instanceof Map<?, ?> cm && (!(cm.get("children") instanceof List<?> l) || l.isEmpty()) && !Boolean.TRUE.equals(cm.get("rethrow")))
                                out.add(new Violation("empty_catch", sev, id(s), "A Catch block does nothing: log the error, store it, or raise it again"));
                }
                case "require_description" -> {
                    if (!(flow.get("description") instanceof String d) || d.isBlank()) out.add(new Violation("require_description", sev, null, "The agent has no description"));
                }
                case "variable_naming" -> {
                    Pattern pat = Pattern.compile(String.valueOf(p.getOrDefault("pattern", "^[a-z][a-z0-9_]*$")));
                    for (Object v : (List<Object>) flow.getOrDefault("variables", List.of()))
                        if (v instanceof Map<?, ?> vm && !pat.matcher(String.valueOf(vm.get("name"))).matches())
                            out.add(new Violation("variable_naming", sev, null, "Variable $" + vm.get("name") + " does not follow the naming pattern " + pat.pattern()));
                }
                case "unused_variables" -> {
                    for (Object v : (List<Object>) flow.getOrDefault("variables", List.of())) {
                        if (!(v instanceof Map<?, ?> vm)) continue;
                        String n = String.valueOf(vm.get("name")), dir = String.valueOf(vm.get("direction"));
                        if (Set.of("input", "output", "in_out").contains(dir)) continue;
                        if (!Pattern.compile("\\$\\{?" + Pattern.quote(n) + "(?![A-Za-z0-9_])").matcher(json).find() && !json.contains("\"" + n + "\""))
                            out.add(new Violation("unused_variables", sev, null, "Variable $" + n + " is not used"));
                    }
                }
                case "disabled_steps" -> {
                    for (Map<String, Object> s : all) if (Boolean.TRUE.equals(s.get("disabled"))) out.add(new Violation("disabled_steps", sev, id(s), "A switched-off step is left in the agent"));
                }
                case "go_to" -> {
                    for (Map<String, Object> s : all) if ("core/goto".equals(s.get("action")))
                        out.add(new Violation("go_to", sev, id(s), "Go to " + label(s) + ": a Loop, If, Exit loop or subflow is easier to follow"));
                }
                case "long_waits" -> {
                    int max = num(p.get("max_seconds"), 600);
                    for (Map<String, Object> s : all) {
                        if (!"core/delay".equals(s.get("action")) || !(s.get("args") instanceof Map<?, ?> a)) continue;
                        if (a.get("seconds") instanceof Number n) {
                            double secs = "milliseconds".equals(a.get("unit")) ? n.doubleValue() / 1000 : n.doubleValue();
                            if (secs > max) out.add(new Violation("long_waits", sev, id(s), "A fixed delay of " + Math.round(secs) + " s; wait for what the agent needs instead (limit " + max + " s)"));
                        }
                    }
                }
                case "max_steps" -> {
                    int limit = num(p.get("limit"), 300);
                    if (all.size() > limit) out.add(new Violation("max_steps", sev, null, "The agent has " + all.size() + " steps (limit " + limit + "); split it into child agents"));
                }
                case "max_nesting" -> {
                    int limit = num(p.get("limit"), 6);
                    int depth = Math.max(depth(top, 0), depth(Steps.onErrorSteps(flow), 0));
                    for (List<Object> sub : Steps.subflows(flow).values()) depth = Math.max(depth, depth(sub, 0));
                    if (depth > limit) out.add(new Violation("max_nesting", sev, null, "Blocks are nested " + depth + " deep (limit " + limit + ")"));
                }
                case "repository_objects" -> {
                    for (Map<String, Object> s : all)
                        if (s.get("args") instanceof Map<?, ?> a && a.get("object") instanceof Map<?, ?> o && !com.oneofficeautomation.runner.ObjectRepositories.isReference(o))
                            out.add(new Violation("repository_objects", sev, id(s), "The step has its own captured object; save it to an object repository and use it from there"));
                }
                case "ui_in_object_agents" -> {
                    String tag = String.valueOf(p.getOrDefault("tag", "object-agent"));
                    boolean objectAgent = flow.get("tags") instanceof List<?> tags && tags.stream().anyMatch(t -> tag.equalsIgnoreCase(String.valueOf(t)));
                    if (objectAgent) break;
                    List<String> ui = csv(p.get("toolkits"));
                    for (Map<String, Object> s : all) {
                        String a = String.valueOf(s.get("action"));
                        if (ui.stream().anyMatch(t -> !t.isBlank() && (t.endsWith("/") ? a.startsWith(t) : a.equals(t))))
                            out.add(new Violation("ui_in_object_agents", sev, id(s), "The screen step " + a + " belongs in an object agent (tag " + tag + "); call that agent with Run agent"));
                    }
                }
                case "connector_groups" -> {
                    List<String> business = csv(p.get("business")), blocked = csv(p.get("blocked")), neutral = csv(p.get("neutral"));
                    String firstBusiness = null, firstOther = null, businessStep = null, otherStep = null;
                    for (Map<String, Object> s : all) {
                        String a = String.valueOf(s.get("action"));
                        if (inGroup(a, blocked)) { out.add(new Violation("connector_groups", sev, id(s), "The toolkit of " + a + " is blocked by the policy")); continue; }
                        if (inGroup(a, neutral)) continue;
                        String pid = a.contains("/") ? a.substring(0, a.indexOf('/')) : a;
                        if (inGroup(a, business)) { if (firstBusiness == null) { firstBusiness = pid; businessStep = id(s); } }
                        else if (firstOther == null) { firstOther = pid; otherStep = id(s); }
                    }
                    if (firstBusiness != null && firstOther != null)
                        out.add(new Violation("connector_groups", sev, otherStep, "The agent uses " + firstBusiness + " (business, step " + businessStep + ") and "
                                + firstOther + " (non-business) together; data could pass between them. Move one to another agent, or ask for the toolkit to be grouped"));
                }
                case "private_to_log" -> {
                    List<String> priv = new ArrayList<>();
                    for (Object v : (List<Object>) flow.getOrDefault("variables", List.of()))
                        if (v instanceof Map<?, ?> vm && Boolean.TRUE.equals(vm.get("private"))) priv.add(String.valueOf(vm.get("name")));
                    if (priv.isEmpty()) break;
                    for (Map<String, Object> s : all) {
                        String a = String.valueOf(s.get("action"));
                        if (!a.equals("core/log") && !a.startsWith("ooa.log/")) continue;
                        String args = JsonLite.write(s.getOrDefault("args", Map.of()));
                        for (String n : priv)
                            if (Pattern.compile("\\$\\{?" + Pattern.quote(n) + "(?![A-Za-z0-9_])").matcher(args).find()) {
                                out.add(new Violation("private_to_log", sev, id(s), "The Log step writes private variable $" + n + "; it shows as **** in the log"));
                                break;
                            }
                    }
                }
                case "ai_agent_limits" -> {
                    for (Map<String, Object> s : all) {
                        if (!AI_AGENT.equals(s.get("action"))) continue;
                        String why = limits(args(s), num(p.get("max_steps"), 25), num(p.get("max_tokens"), 200_000));
                        if (why != null) out.add(new Violation("ai_agent_limits", sev, id(s), "The AI agent " + why + ". Give it limits a run cannot pass"));
                    }
                }
                case "ai_agent_sensitive_tools" -> {
                    List<String> listed = csv(p.get("tools"));
                    for (Map<String, Object> s : all) {
                        if (!AI_AGENT.equals(s.get("action"))) continue;
                        Map<String, Object> a = args(s);
                        List<String> missing = unmarkedSensitive(a, listed, repo);
                        if (!missing.isEmpty()) out.add(new Violation("ai_agent_sensitive_tools", sev, id(s), "The AI agent may use sensitive tools without asking a person: "
                                + String.join(", ", missing) + ". Tick Needs a person's approval for them"));
                        boolean mcp = a.get("mcp_server_url") instanceof String u && !u.isBlank();
                        if (flag(p.get("open_mcp_servers")) && mcp && csv(a.get("mcp_tools")).isEmpty())
                            out.add(new Violation("ai_agent_sensitive_tools", sev, id(s), "The AI agent may use every tool the MCP server offers; list the tools it needs (mcp_tools)"));
                        if (flag(p.get("need_approvers")) && !csv(a.get("sensitive_tools")).isEmpty() && (!(a.get("approvers") instanceof String ap) || ap.isBlank()))
                            out.add(new Violation("ai_agent_sensitive_tools", sev, id(s), "Tools that need a person's approval have no approvers: in an unattended run they are refused, "
                                    + "unless the folder's AI guardrails name approvers. Name approvers (user:NAME or role:NAME)"));
                    }
                }
                case "ai_agent_tool_description" -> {
                    boolean noted = false;
                    for (Map<String, Object> s : all) {
                        if (!AI_AGENT.equals(s.get("action"))) continue;
                        List<String> tools = csv(args(s).get("tools"));
                        if (tools.isEmpty()) continue;
                        if (repo == null) {   // Studio's offline check: say so once, as a note
                            if (!noted) out.add(new Violation("ai_agent_tool_description", "info", null, "Not checked here: whether each tool agent has a description needs "
                                    + "One CommandCenter's repository. Sign in to check it now; check-in checks it too"));
                            noted = true;
                            continue;
                        }
                        for (String tool : tools) {
                            Map<String, Object> f = repo.latest(tool);
                            if (f != null && (!(f.get("description") instanceof String d) || d.isBlank()))
                                out.add(new Violation("ai_agent_tool_description", sev, id(s), "The tool agent " + String.valueOf(repo.pathOf(tool)).replaceAll("\\.flow\\.json$", "")
                                        + " has no description, so the AI agent cannot use it (AGENT.TOOL_UNDOCUMENTED). Add one under Properties in OneAgentStudio and check it in"));
                        }
                    }
                }
                default -> { }
            }
        }
        return out.stream().map(Violation::map).toList();
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> args(Map<String, Object> s) { return s.get("args") instanceof Map<?, ?> a ? (Map<String, Object>) a : Map.of(); }

    /** A yes/no setting: true unless it is false (a value saved as text before 4.6d counts too). */
    static boolean flag(Object v) { return !(Boolean.FALSE.equals(v) || "false".equalsIgnoreCase(String.valueOf(v).strip())); }

    /**
     * Q9: the tools an AI agent step may use that the rule lists as sensitive but the step does not mark as needing a
     * person's approval (sensitive_tools): its tool agents (by id, path or folder; paths need the repository), the tools
     * of its own MCP server (mcp:NAME, or mcp:* for all of them) and its outside tools (mcp:NAME, a2a:NAME, or kind:*).
     */
    static List<String> unmarkedSensitive(Map<String, Object> a, List<String> listed, Repo repo) {
        List<String> missing = new ArrayList<>();
        if (listed.isEmpty()) return missing;
        Set<String> marked = new HashSet<>(csv(a.get("sensitive_tools")));
        for (String tool : csv(a.get("tools"))) {
            if (tool.isBlank() || marked.contains(tool)) continue;
            String path = repo == null ? null : repo.pathOf(tool);
            if (agentListed(listed, tool, path)) missing.add(path == null ? tool : path.replaceAll("\\.flow\\.json$", ""));
        }
        if (a.get("mcp_server_url") instanceof String u && !u.isBlank() && !marked.contains("mcp:*")) {
            List<String> named = csv(a.get("mcp_tools"));
            if (named.isEmpty()) { if (listed.stream().anyMatch(e -> e.startsWith("mcp:"))) missing.add("every tool of the MCP server (mcp:*)"); }
            else for (String n : named) if (!marked.contains("mcp:" + n) && (listed.contains("mcp:" + n) || listed.contains("mcp:*"))) missing.add("mcp:" + n);
        }
        for (String o : csv(a.get("outside_tools"))) {
            List<String> names = o.startsWith("mcp:") || o.startsWith("a2a:") ? List.of(o) : List.of("mcp:" + o, "a2a:" + o);
            boolean isMarked = marked.contains(o) || names.stream().anyMatch(n -> marked.contains(n) || marked.contains(n.substring(0, 4) + "*"));
            boolean isListed = names.stream().anyMatch(n -> listed.contains(n) || listed.contains(n.substring(0, 4) + "*"));
            if (!isMarked && isListed) missing.add(names.size() == 1 ? o : o + " (outside tool)");
        }
        return missing;
    }

    /** Whether an agent tool is in the list: its id, its path (with or without .flow.json), or a folder it is in. */
    static boolean agentListed(List<String> listed, String id, String path) {
        for (String e : listed) {
            if (e.isBlank() || e.startsWith("mcp:") || e.startsWith("a2a:")) continue;
            if (e.equals(id)) return true;
            if (path == null) continue;
            String folder = e.replaceAll("/+$", "");
            if (e.equals(path) || (e + ".flow.json").equals(path) || (!folder.isEmpty() && path.startsWith(folder + "/"))) return true;
        }
        return false;
    }

    /** A setting given as a variable or an expression ($x$, ${x}, {"expr": ...}): its value is only known when the agent runs. */
    static boolean variable(Object v) {
        if (v instanceof Map<?, ?>) return true;
        return v instanceof String s && !s.isBlank() && !s.strip().matches("-?\\d+(\\.\\d+)?");
    }

    /** A number setting, or d when it is not given. */
    static double number(Object v, double d) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s && s.strip().matches("-?\\d+(\\.\\d+)?")) return Double.parseDouble(s.strip());
        return d;
    }

    /**
     * Q8: what makes an AI agent step's limits unsafe, or null: no time limit (0 or missing), more model turns or tokens
     * than the thresholds, or a limit given as a variable. The step's own defaults apply when a limit is missing (8 turns,
     * 60,000 tokens), as at run time.
     */
    static String limits(Map<String, Object> a, int maxSteps, int maxTokens) {
        List<String> why = new ArrayList<>();
        Object t = a.get("max_duration_seconds"), st = a.get("max_steps"), tk = a.get("max_tokens_total");
        if (variable(t)) why.add("takes its time limit from a variable");
        else if (number(t, 0) <= 0) why.add("has no time limit (max_duration_seconds is 0)");
        if (variable(st)) why.add("takes its number of model turns from a variable");
        else if (number(st, 8) > maxSteps) why.add("may take " + (long) number(st, 8) + " model turns (threshold " + maxSteps + ")");
        if (variable(tk)) why.add("takes its token limit from a variable");
        else if (number(tk, 60_000) > maxTokens) why.add(String.format(Locale.ROOT, "may use %,d tokens (threshold %,d)", (long) number(tk, 60_000), maxTokens));
        return why.isEmpty() ? null : String.join("; ", why);
    }

    public static String id(Map<String, Object> s) { return s.get("id") == null ? null : String.valueOf(s.get("id")); }
    public static int num(Object v, int d) { return v instanceof Number n ? n.intValue() : d; }

    @SuppressWarnings("unchecked")
    public static void secrets(Object args, String path, Map<String, Object> step, String sev, List<Violation> out) {
        if (!(args instanceof Map<?, ?> m)) return;
        for (var e : ((Map<String, Object>) m).entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (v instanceof Map<?, ?> inner) { if (!inner.containsKey("$credential")) secrets(inner, path + k + ".", step, sev, out); continue; }
            if (v instanceof String s && !s.isBlank() && !s.startsWith("$") && SECRET_NAME.matcher(k).matches())
                out.add(new Violation("hardcoded_secrets", sev, id(step), "'" + path + k + "' is typed into the step; use a Credential from the vault"));
        }
    }

    @SuppressWarnings("unchecked")
    public static int depth(List<Object> steps, int d) {
        int max = d;
        for (Object o : steps == null ? List.of() : steps) {
            if (!(o instanceof Map<?, ?> m)) continue;
            Map<String, Object> s = (Map<String, Object>) m;
            List<List<Object>> inner = new ArrayList<>();
            for (String k : List.of("children", "else", "finally", "default")) if (s.get(k) instanceof List<?> l) inner.add((List<Object>) l);
            for (String k : List.of("elseIf", "catch", "cases")) if (s.get(k) instanceof List<?> l) for (Object b : l) if (b instanceof Map<?, ?> bm && bm.get("children") instanceof List<?> c) inner.add((List<Object>) c);
            inner.addAll(Steps.stateLists(s));
            for (List<Object> l : inner) if (!l.isEmpty()) max = Math.max(max, depth(l, d + 1));
        }
        return max;
    }

    public static boolean analysable(String path) { return path != null && path.endsWith(".flow.json"); }

    /** Analyses a stored version and keeps the report. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> analyze(User by, String path, Object version) {
        Map<String, Object> c = ctx.getAgent(by, path, version == null ? "latest" : version);
        if (!analysable(path)) throw new OoaException("CR.BAD_INPUT", "Only agents are analysed (not workflows or forms)");
        return store(path, ((Number) c.get("version")).intValue(), check((Map<String, Object>) c.get("flow"), policyFor(path)), by.username());
    }

    /** Analyses a flow that is not stored (for example from Studio before check-in), against the default policy. */
    public Map<String, Object> analyzeFlow(User by, Map<String, Object> flow) { return analyzeFlow(by, flow, null); }

    /**
     * As above; with the path the agent is (or will be) checked in at, against its folder's policy (policyFor), as the
     * check-in gate does (Phase 2.8). The report names the policy used.
     */
    public Map<String, Object> analyzeFlow(User by, Map<String, Object> flow, String path) {
        ctx.require(by, "repo.view", "analyse agents");
        Map<String, Object> policy = path == null || path.isBlank() ? policy() : policyFor(path);
        Map<String, Object> rep = report(path == null || path.isBlank() ? null : path, null, check(flow, policy));
        rep.put("policy", policy.getOrDefault("name", Policies.DEFAULT_NAME));
        return rep;
    }

    public Map<String, Object> store(String path, int version, List<Map<String, Object>> violations, String by) {
        Map<String, Object> rep = report(path, version, violations);
        db.tx(() -> {
            db.update("DELETE FROM code_analysis WHERE path = ? AND version = ?", path, version);
            db.update("INSERT INTO code_analysis (path, version, errors, warnings, violations, analyzed, analyzed_by) VALUES (?,?,?,?,?,?,?)",
                    path, version, rep.get("errors"), rep.get("warnings"), JsonLite.write(violations), now(), by);
            return null;
        });
        return rep;
    }

    public static Map<String, Object> report(String path, Integer version, List<Map<String, Object>> v) {
        long errors = v.stream().filter(x -> "error".equals(x.get("severity"))).count();
        long notes = v.stream().filter(x -> "info".equals(x.get("severity"))).count();   // what an offline check could not look at (4.6)
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", path); m.put("version", version);
        m.put("errors", (int) errors); m.put("warnings", v.size() - (int) errors - (int) notes);
        m.put("passed", errors == 0);
        m.put("violations", v);
        return m;
    }

    /** The stored report of a version (analysed now when there is none yet). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> stored(User by, String path, Object version) {
        Map<String, Object> c = ctx.getAgent(by, path, version == null ? "latest" : version);
        int v = ((Number) c.get("version")).intValue();
        Map<String, Object> r = db.one("SELECT * FROM code_analysis WHERE path = ? AND version = ?", path, v);
        if (r == null) return analyze(by, path, v);
        Map<String, Object> rep = report(path, v, (List<Map<String, Object>>) JsonLite.parse((String) r.get("violations")));
        rep.put("analyzed", r.get("analyzed")); rep.put("analyzed_by", r.get("analyzed_by"));
        return rep;
    }

    /** Every agent the caller may see, analysed at its latest version against today's policy, as CSV. */
    public String repositoryCsv(User by) {
        StringBuilder sb = new StringBuilder(ModuleContext.csvRow(List.of("agent", "version", "rule", "severity", "step", "message")));
        for (Map<String, Object> b : ctx.listAgents(by)) {
            String path = (String) b.get("path");
            if (!analysable(path)) continue;
            Map<String, Object> rep = analyze(by, path, "latest");
            @SuppressWarnings("unchecked") List<Map<String, Object>> v = (List<Map<String, Object>>) rep.get("violations");
            if (v.isEmpty()) sb.append(ModuleContext.csvRow(List.of(path, String.valueOf(rep.get("version")), "", "passed", "", "")));
            for (Map<String, Object> x : v) sb.append(ModuleContext.csvRow(Arrays.asList(path, String.valueOf(rep.get("version")), String.valueOf(x.get("rule")), String.valueOf(x.get("severity")),
                    x.get("step") == null ? "" : String.valueOf(x.get("step")), String.valueOf(x.get("message")))));
        }
        return sb.toString();
    }

    /** At check-in: the violations, and whether the policy refuses the check-in for them. */
    public void atCheckin(String path, Map<String, Object> flow) {
        if (!analysable(path)) return;
        Map<String, Object> policy = policyFor(path);
        if (!Boolean.TRUE.equals(policy.get("enforce_at_checkin"))) return;
        List<Map<String, Object>> v = check(flow, policy);
        List<Map<String, Object>> errors = v.stream().filter(x -> "error".equals(x.get("severity"))).toList();
        if (!errors.isEmpty()) throw new OoaException("CR.POLICY_VIOLATION", errors.size() + " code analysis error(s): " + errors.get(0).get("message"),
                "Fix them, or ask an administrator about the code analysis policy '" + policy.get("name") + "'.", false, Map.of("violations", v));
    }

    /** A comma list or a JSON list as trimmed texts (as the kernel reads them). */
    public static List<String> csv(Object v) {
        List<String> out = new ArrayList<>();
        if (v instanceof List<?> l) for (Object o : l) out.add(String.valueOf(o).trim());
        else if (v != null) for (String s : String.valueOf(v).split(",")) if (!s.isBlank()) out.add(s.trim());
        return out;
    }
}
