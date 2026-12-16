package com.oneofficeautomation.modules.integration;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.packages.A2aClient;
import com.oneofficeautomation.packages.McpClient;
import com.oneofficeautomation.packages.OutsideAddress;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.net.URI;
import java.time.Duration;
import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.id;
import static com.oneofficeautomation.controlroom.module.ModuleContext.now;

/**
 * Outside tools (Phase 4.9, Q15): MCP servers and A2A agents outside One CommandCenter that AI agents may use, kept in a
 * registry, each entry in a folder. Agents in that folder and below use an entry by name (mcp:NAME, a2a:NAME): the
 * runner asks for it during the run (run request "outside_tool"), as it does for knowledge bases, and gets the token as
 * a vault reference that it reads as the run's user. Seeing an entry needs View on its folder; adding, changing,
 * testing, switching off and deleting need outside_tools.manage and Manage on the folder. Addresses follow the
 * outside-tools rule (https://, or http:// only on this computer or a private network) and the outbound network
 * policy. Every change is audited.
 */
public final class OutsideTools {
    static final List<String> KINDS = List.of("mcp", "a2a");
    static final String NAME = "^[A-Za-z0-9][A-Za-z0-9_.-]{0,59}$";
    static final String TOOL = "^[A-Za-z0-9_.*-]{1,128}$";
    static final int MAX_TOOLS = 200;

    private final ModuleContext ctx;

    public OutsideTools(ModuleContext ctx) { this.ctx = ctx; }

    /** The entries the person may see (View on the folder), each with can_manage. */
    public Map<String, Object> list(User u) {
        Map<String, Map<String, String>> entries = ctx.folderEntries();
        boolean manager = ctx.can(u, "outside_tools.manage");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : ctx.db().query("SELECT * FROM outside_tools ORDER BY name")) {
            String access = ctx.folderAccess(u.username(), u.role(), (String) r.get("folder"), entries);
            if (!ctx.atLeast(access, "view")) continue;
            Map<String, Object> m = shown(r);
            m.put("can_manage", manager && ctx.atLeast(access, "manage"));
            out.add(m);
        }
        return Map.of("tools", out, "can_manage", manager);
    }

    private static Map<String, Object> shown(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String k : List.of("id", "name", "kind", "url", "token_ref", "folder", "description", "created_by", "updated_by")) m.put(k, r.get(k));
        m.put("tools", list(r.get("tools")));
        m.put("approval_tools", list(r.get("approval_tools")));
        m.put("enabled", Boolean.TRUE.equals(r.get("enabled")));
        m.put("created", r.get("created") == null ? null : String.valueOf(r.get("created")));
        m.put("updated", r.get("updated") == null ? null : String.valueOf(r.get("updated")));
        return m;
    }

    private static List<String> list(Object json) {
        List<String> out = new ArrayList<>();
        if (json instanceof String s && !s.isBlank() && JsonLite.parse(s) instanceof List<?> l) for (Object o : l) out.add(String.valueOf(o));
        return out;
    }

    private Map<String, Object> row(String id) {
        Map<String, Object> r = ctx.db().one("SELECT * FROM outside_tools WHERE id = ?", id);
        if (r == null) throw ModuleContext.notFound("Outside tool");
        return r;
    }

    /** Refuses unless the person may manage outside tools in the folder. */
    private void requireManage(User u, String folder) {
        ctx.require(u, "outside_tools.manage", "manage outside tools");
        String access = ctx.folderAccess(u.username(), u.role(), folder, ctx.folderEntries());
        if (!ctx.atLeast(access, "manage"))
            throw new OoaException("CR.FORBIDDEN", "You need Manage access to the folder " + (folder.isEmpty() ? "(every folder)" : folder) + " to manage its outside tools",
                    "Ask an administrator for Manage access to the folder, or choose a folder you manage.");
    }

    /** Adds (id null) or changes an entry. */
    public synchronized Map<String, Object> save(User u, String id, Map<String, Object> b, String ip) {
        Map<String, Object> before = id == null ? null : row(id);
        if (before != null) requireManage(u, (String) before.get("folder"));
        String name = text(b.get("name"));
        if (!name.matches(NAME)) throw new OoaException("CR.BAD_INPUT", "The name has letters, digits, _ . - (up to 60, starting with a letter or digit)", "Agents and tool rules use it as mcp:NAME or a2a:NAME.");
        Map<String, Object> same = ctx.db().one("SELECT id FROM outside_tools WHERE LOWER(name) = ?", name.toLowerCase(Locale.ROOT));
        if (same != null && !same.get("id").equals(id)) throw new OoaException("CR.CONFLICT", "An outside tool is already called '" + name + "'", "Choose another name.");
        String kind = text(b.get("kind"));
        if (!KINDS.contains(kind)) throw new OoaException("CR.BAD_INPUT", "The kind is mcp (an MCP server) or a2a (an A2A agent)");
        String url = text(b.get("url"));
        if (url.length() > 500) throw new OoaException("CR.BAD_INPUT", "The address is up to 500 characters");
        URI uri = OutsideAddress.check(url, kind.equals("mcp") ? "The MCP server" : "The A2A agent");
        ctx.checkHost(uri.getHost(), "An outside tool");
        String token = text(b.get("token_ref"));
        if (!token.isEmpty() && (token.length() > 300 || token.split("/").length != 3))
            throw new OoaException("CR.BAD_INPUT", "The token is a vault reference: vault folder/credential/attribute", "Keep the token in the vault and give where it is.");
        String folder = text(b.get("folder")).isEmpty() ? "" : ctx.normalizeFolder(text(b.get("folder")));
        requireManage(u, folder);
        List<String> tools = tools(b.get("tools"), "tools"), approval = tools(b.get("approval_tools"), "tools that need approval");
        String desc = text(b.get("description"));
        if (desc.length() > 2000) throw new OoaException("CR.BAD_INPUT", "The description is up to 2,000 characters");
        boolean enabled = !Boolean.FALSE.equals(b.get("enabled"));
        if (before == null) {
            id = id("otl");
            ctx.db().update("INSERT INTO outside_tools (id, name, kind, url, token_ref, folder, tools, approval_tools, description, enabled, created_by, created) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    id, name, kind, uri.toString(), token.isEmpty() ? null : token, folder, JsonLite.write(tools), JsonLite.write(approval), desc, enabled, u.username(), now());
        } else ctx.db().update("UPDATE outside_tools SET name = ?, kind = ?, url = ?, token_ref = ?, folder = ?, tools = ?, approval_tools = ?, description = ?, enabled = ?, updated_by = ?, updated = ? WHERE id = ?",
                name, kind, uri.toString(), token.isEmpty() ? null : token, folder, JsonLite.write(tools), JsonLite.write(approval), desc, enabled, u.username(), now(), id);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("name", name); details.put("kind", kind); details.put("url", uri.toString()); details.put("folder", folder);
        details.put("tools", tools.size()); details.put("enabled", enabled);
        if (before != null && !before.get("folder").equals(folder)) details.put("folder_before", before.get("folder"));
        ctx.audit(u.username(), before == null ? "outside_tool.create" : "outside_tool.update", "outside_tool", id, details, "ok", ip);
        Map<String, Object> m = shown(row(id));
        m.put("can_manage", true);
        return m;
    }

    private static String text(Object v) { return v == null ? "" : String.valueOf(v).strip(); }

    private static List<String> tools(Object in, String what) {
        List<String> out = new ArrayList<>();
        if (in instanceof List<?> l) for (Object o : l) {
            String t = text(o);
            if (t.isEmpty()) continue;
            if (!t.matches(TOOL)) throw new OoaException("CR.BAD_INPUT", "'" + (t.length() > 60 ? t.substring(0, 60) : t) + "' is not a tool name", "Write the tool's name as the server gives it (letters, digits, _ . -), or * for all.");
            if (!out.contains(t)) out.add(t);
        }
        if (out.size() > MAX_TOOLS) throw new OoaException("CR.BAD_INPUT", "At most " + MAX_TOOLS + " " + what);
        return out;
    }

    /** Switches an entry on or off. */
    public void setEnabled(User u, String id, boolean on, String ip) {
        Map<String, Object> r = row(id);
        requireManage(u, (String) r.get("folder"));
        ctx.db().update("UPDATE outside_tools SET enabled = ?, updated_by = ?, updated = ? WHERE id = ?", on, u.username(), now(), id);
        ctx.audit(u.username(), on ? "outside_tool.enable" : "outside_tool.disable", "outside_tool", id, Map.of("name", r.get("name")), "ok", ip);
    }

    public void delete(User u, String id, String ip) {
        Map<String, Object> r = row(id);
        requireManage(u, (String) r.get("folder"));
        ctx.db().update("DELETE FROM outside_tools WHERE id = ?", id);
        ctx.audit(u.username(), "outside_tool.delete", "outside_tool", id, Map.of("name", r.get("name"), "folder", r.get("folder")), "ok", ip);
    }

    /**
     * Test connection: an MCP server's name and tools, or an A2A agent's card. The token is read from the vault for the
     * test only; the tester must use the token's vault folder. Answers {ok, ms, server or agent, tools} or {ok: false,
     * code, message, fix}; audited either way.
     */
    public Map<String, Object> test(User u, String id, String ip) {
        Map<String, Object> r = row(id);
        requireManage(u, (String) r.get("folder"));
        String url = (String) r.get("url");
        Map<String, Object> out = new LinkedHashMap<>();
        long t0 = System.currentTimeMillis();
        try {
            URI uri = OutsideAddress.check(url, "The outside tool");
            ctx.checkHost(uri.getHost(), "An outside tool");
            String token = null;
            if (r.get("token_ref") instanceof String ref && !ref.isBlank()) {
                if (!ctx.consumesVaultFolder(u.username(), u.role(), ref.split("/")[0]))
                    throw new OoaException("CR.FORBIDDEN", "You do not use the vault folder " + ref.split("/")[0] + ", where the token is", "Ask the vault folder's owner to add you as a consumer, or ask someone who is to test it.");
                token = ctx.systemCredential(ref);
            }
            if ("mcp".equals(r.get("kind"))) {
                McpClient c = new McpClient(url, token, Duration.ofSeconds(20));
                out.put("server", c.initialize());
                List<String> names = new ArrayList<>();
                for (Map<String, Object> t : c.tools()) names.add(String.valueOf(t.get("name")));
                out.put("tools", names);
            } else out.putAll(testAgent(url, token));
            out.put("ok", true);
            out.put("ms", System.currentTimeMillis() - t0);
            ctx.audit(u.username(), "outside_tool.test", "outside_tool", id, Map.of("name", r.get("name")), "ok", ip);
        } catch (OoaException e) {
            if ("CR.FORBIDDEN".equals(e.code()) && e.getMessage().startsWith("You do not use the vault folder")) throw e;
            out.clear();
            out.put("ok", false);
            out.put("code", e.code());
            out.put("message", e.getMessage());
            out.put("fix", e.suggestedFix());
            ctx.audit(u.username(), "outside_tool.test", "outside_tool", id, Map.of("name", r.get("name"), "code", e.code()), "failed", ip);
        }
        return out;
    }

    /** An A2A agent's card (A2A 1.0, Phase 4.9e): its name, version and description, and the names of its skills. */
    Map<String, Object> testAgent(String url, String token) {
        Map<String, Object> card = new A2aClient(url, token, Duration.ofSeconds(20)).card();
        Map<String, Object> agent = new LinkedHashMap<>();
        for (String k : List.of("name", "version", "description")) if (card.get(k) != null) agent.put(k, String.valueOf(card.get(k)));
        List<String> skills = new ArrayList<>();
        if (card.get("skills") instanceof List<?> l) for (Object o : l)
            if (o instanceof Map<?, ?> m) skills.add(String.valueOf(m.get("name") != null ? m.get("name") : m.get("id")));
        return Map.of("agent", agent, "skills", skills);
    }

    /**
     * A running agent asks for an entry by name (run request "outside_tool"): it gets it only when the agent's folder is
     * the entry's folder or below it, and the entry is switched on. The token comes as a vault reference.
     */
    public Map<String, Object> forRun(Map<String, Object> run, String name) {
        Map<String, Object> r = ctx.db().one("SELECT * FROM outside_tools WHERE LOWER(name) = ?", text(name).toLowerCase(Locale.ROOT));
        if (r == null) throw new OoaException("OUTSIDE.NOT_FOUND", "There is no outside tool named '" + text(name) + "'", "Add it in Manage > Outside tools, or correct the name in the AI agent step.");
        String folder = (String) r.get("folder");
        String path = String.valueOf(run.get("bot_path"));
        if (!folder.isEmpty() && !path.startsWith(folder + "/"))
            throw new OoaException("OUTSIDE.NOT_FOR_FOLDER", "The outside tool " + r.get("name") + " is only for agents in " + folder,
                    "Run the agent from that folder, or ask an administrator to add the tool for this agent's folder (Manage > Outside tools).");
        if (!Boolean.TRUE.equals(r.get("enabled")))
            throw new OoaException("OUTSIDE.SWITCHED_OFF", "The outside tool " + r.get("name") + " is switched off", "Ask an administrator to switch it on in Manage > Outside tools, or take it out of the step.");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", r.get("name"));
        m.put("kind", r.get("kind"));
        m.put("url", r.get("url"));
        if (r.get("token_ref") instanceof String ref && !ref.isBlank()) m.put("token", Map.of("$credential", ref));
        m.put("tools", list(r.get("tools")));
        m.put("approval_tools", list(r.get("approval_tools")));
        m.put("description", r.get("description") == null ? "" : r.get("description"));
        return m;
    }
}
