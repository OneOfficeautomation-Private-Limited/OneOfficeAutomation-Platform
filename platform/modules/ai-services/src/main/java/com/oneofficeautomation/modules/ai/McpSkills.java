package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/**
 * Prompt Skills as tools for AI assistants (AI building blocks upgrade B38, 21 Dec 2026), on One CommandCenter's MCP
 * server beside the agents and documents tools. A skill is offered only when its owner ticked "Offer to AI assistants"
 * (definition as_tool), to people who may see the skill and use AI; each is a tool named skill_NAME whose arguments
 * are the skill's inputs. A call runs the skill's live version as the calling person, through their own model
 * connections and the skill's Safety section, kept in AI governance as "MCP tool". Settings > mcp_skills turns them off.
 */
public final class McpSkills implements ModuleContext.McpTools {
    static final String PREFIX = "skill_";
    static final String RECORDED_AS = "MCP tool";
    private final ModuleContext ctx;
    private final PromptSkills skills;
    private final TryBoxes tries;

    McpSkills(ModuleContext ctx, PromptSkills skills, TryBoxes tries) { this.ctx = ctx; this.skills = skills; this.tries = tries; }

    /** Names change as skills are offered; the MCP server asks tools(u) for the current ones. */
    public Set<String> names() {
        Set<String> out = new HashSet<>();
        for (Map<String, Object> s : offered(null)) out.add(PREFIX + s.get("name"));
        return out;
    }

    public String instructions() {
        return "The skill_ tools are the organisation's Prompt Skills: each takes the inputs listed and answers with the skill's answer (text, or JSON fields).";
    }

    public List<Map<String, Object>> tools(User u) {
        if (!on() || !ctx.can(u, "skills.view")) return List.of();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> s : offered(u)) {
            Map<String, Object> def = skills.definitionOf(s, skills.liveVersion(s));
            Map<String, Object> props = new TreeMap<>();
            List<String> required = new ArrayList<>();
            if (def.get("inputs") instanceof List<?> ins) for (Object o : ins) if (o instanceof Map<?, ?> i && i.get("name") instanceof String n) {
                String t = String.valueOf(i.get("type"));
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("type", switch (t) { case "number" -> "number"; case "boolean" -> "boolean"; case "list" -> "array"; case "dictionary" -> "object"; default -> "string"; });
                if (i.get("description") instanceof String ds && !ds.isBlank()) p.put("description", ds);
                props.put(n, p);
                if (Boolean.TRUE.equals(i.get("required"))) required.add(n);
            }
            Map<String, Object> schema = new LinkedHashMap<>(Map.of("type", "object", "properties", props));
            if (!required.isEmpty()) schema.put("required", required);
            String desc = s.get("description") == null || String.valueOf(s.get("description")).isBlank() ? "The Prompt Skill " + s.get("name") + "." : String.valueOf(s.get("description"));
            out.add(Map.of("name", PREFIX + s.get("name"), "title", String.valueOf(s.getOrDefault("display_name", s.get("name"))), "description", desc, "inputSchema", schema));
        }
        return out;
    }

    public Map<String, Object> call(User u, String name, Map<String, Object> args, String ip) {
        if (!on()) throw new OoaException("CR.FORBIDDEN", "Prompt Skills are not offered to AI assistants here", "An administrator switches them on in Settings (mcp_skills).");
        if (name == null || !name.startsWith(PREFIX)) throw ModuleContext.notFound("The tool " + name);
        String skill = name.substring(PREFIX.length());
        Map<String, Object> s = skills.forTry(u, skill);
        Map<String, Object> def = skills.definitionOf(s, skills.liveVersion(s));
        if (!Boolean.TRUE.equals(def.get("as_tool"))) throw ModuleContext.notFound("The tool " + name);
        Map<String, Object> values = new LinkedHashMap<>();
        if (args != null) args.forEach((k, v) -> values.put(k, v == null ? "" : v));
        try {
            Map<String, Object> r = tries.call(u, skill, def, values, null, RECORDED_AS);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("answer", r.get("json") != null ? r.get("json") : r.get("text"));
            if (r.get("problems") instanceof List<?> p && !p.isEmpty()) out.put("problems", p);
            out.put("connection", r.get("connection"));
            ctx.audit(u.username(), "mcp.tool", "skill", skill, Map.of("tool", name), "ok", ip);
            return out;
        } catch (RuntimeException e) {
            ctx.audit(u.username(), "mcp.tool", "skill", skill, Map.of("tool", name), "failed", ip);
            throw e;
        }
    }

    /** The skills offered as tools, among those this person may see (null: every skill, for the names). */
    private List<Map<String, Object>> offered(User u) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> s : u == null ? skills.allForTools() : skills.list(u)) {
            if (u != null) s = skills.forTry(u, String.valueOf(s.get("name")));
            if (Boolean.TRUE.equals(skills.definitionOf(s, skills.liveVersion(s)).get("as_tool"))) out.add(s);
            if (out.size() >= 100) break;
        }
        return out;
    }

    private boolean on() {
        Object v = ctx.setting("mcp_skills");
        return !(v instanceof Number n ? n.intValue() == 0 : "0".equals(String.valueOf(v)) || "false".equals(String.valueOf(v)));
    }
}
