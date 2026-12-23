package com.oneofficeautomation.modules.integration;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.packages.A2aClient;
import com.oneofficeautomation.packages.McpClient;
import com.oneofficeautomation.packages.OutsideAddress;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.net.URI;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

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
 * <p>
 * Manage review (22 Dec 2026): saving a token reference needs use of its vault folder (CN3); changing the address of an
 * entry with a token needs a confirmation, and runs wait until the entry passes a new test; an entry can be tested
 * before it is saved, and the list shows its last test and last use (CN10); renaming or deleting an entry that agents
 * or tool rules name is refused, with the list (CN8); the list pages on the server (CN9).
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

    /** A folder was renamed or moved: its outside tools go with it: the folder itself and those below it. In the rename's transaction; answers how many. */
    int folderMoved(String from, String to) {
        return ctx.db().update("UPDATE outside_tools SET folder = ? WHERE folder = ?", to, from)
                + ctx.db().update("UPDATE outside_tools SET folder = CONCAT(?, SUBSTRING(folder, ?)) WHERE folder LIKE ? ESCAPE '!'", to, from.length() + 1, Db.likeBelow(from));
    }

    /** Sort keys of the paged list ("-" first for the other way round). */
    static final List<String> SORTS = List.of("name", "kind", "folder", "url", "enabled", "last_used", "last_test");

    /**
     * CN9: the list searched, filtered, sorted and paged on the server: q (name, address, folder, description), kind
     * (mcp, a2a), enabled (on, off), sort, offset, limit (up to 500). Answers the page, the total that match, how many
     * the person may see, and can_manage.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> page(User u, Map<String, String> q) {
        Map<String, Object> all = list(u);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) all.get("tools");
        String text = q.getOrDefault("q", "").strip().toLowerCase(Locale.ROOT);
        Set<String> kinds = csvSet(q.get("kind")), enabled = csvSet(q.get("enabled"));
        List<Map<String, Object>> f = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            if (!text.isEmpty() && !(r.get("name") + " " + r.get("url") + " " + r.get("folder") + " " + r.getOrDefault("description", "")).toLowerCase(Locale.ROOT).contains(text)) continue;
            if (!kinds.isEmpty() && !kinds.contains(String.valueOf(r.get("kind")))) continue;
            if (!enabled.isEmpty() && !enabled.contains(Boolean.TRUE.equals(r.get("enabled")) ? "on" : "off")) continue;
            f.add(r);
        }
        String sort = q.getOrDefault("sort", "");
        boolean desc = sort.startsWith("-");
        String key = SORTS.contains(desc ? sort.substring(1) : sort) ? (desc ? sort.substring(1) : sort) : "name";
        Comparator<Map<String, Object>> c = Comparator.comparing(r -> r.get(key) == null ? "" : String.valueOf(r.get(key)).toLowerCase(Locale.ROOT));
        c = (desc ? c.reversed() : c).thenComparing(r -> String.valueOf(r.get("name")).toLowerCase(Locale.ROOT));
        f.sort(c);
        int offset = Math.max(0, intOf(q.get("offset"), 0)), limit = Math.max(1, Math.min(500, intOf(q.get("limit"), 50)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tools", f.subList(Math.min(offset, f.size()), Math.min(f.size(), offset + limit)));
        out.put("total", f.size());
        out.put("all", rows.size());
        out.put("can_manage", all.get("can_manage"));
        return out;
    }

    private static Set<String> csvSet(String v) {
        Set<String> out = new HashSet<>();
        if (v != null) for (String p : v.split(",")) if (!p.isBlank()) out.add(p.strip());
        return out;
    }

    private static int intOf(String v, int dflt) {
        try { return v == null || v.isBlank() ? dflt : Integer.parseInt(v.strip()); } catch (NumberFormatException e) { return dflt; }
    }

    private static Map<String, Object> shown(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String k : List.of("id", "name", "kind", "url", "token_ref", "folder", "description", "created_by", "updated_by")) m.put(k, r.get(k));
        m.put("tools", list(r.get("tools")));
        m.put("approval_tools", list(r.get("approval_tools")));
        m.put("enabled", Boolean.TRUE.equals(r.get("enabled")));
        m.put("created", r.get("created") == null ? null : String.valueOf(r.get("created")));
        m.put("updated", r.get("updated") == null ? null : String.valueOf(r.get("updated")));
        m.put("last_used", r.get("last_used") == null ? null : String.valueOf(r.get("last_used")));
        m.put("last_test", r.get("last_test") == null ? null : String.valueOf(r.get("last_test")));
        m.put("last_test_ok", r.get("last_test_ok"));
        m.put("last_test_message", r.get("last_test_message"));
        m.put("needs_test", Boolean.TRUE.equals(r.get("needs_test")));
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
        if (before == null || !folder.equals(before.get("folder"))) ctx.requireFolderExists(folder);
        // CN3: the token goes to the entry's address on every run, so whoever names it or points it elsewhere must use its vault folder
        String urlBefore = before == null ? null : (String) before.get("url"), tokenBefore = before == null ? "" : text(before.get("token_ref"));
        boolean moved = before != null && !uri.toString().equals(urlBefore);
        if (!token.isEmpty() && (before == null || !token.equals(tokenBefore) || moved)) requireVaultUse(u, token);
        if (moved && (!token.isEmpty() || !tokenBefore.isEmpty()) && !Boolean.TRUE.equals(b.get("confirm_address_change")))
            throw new OoaException("OUTSIDE.CONFIRM_ADDRESS", "The address changes from " + urlBefore + " to " + uri + ", and the entry's token will be sent there",
                    "Check the new address, then tick that you confirm the change and save again. Runs wait until the entry passes a new test.", false, Map.of("url_before", urlBefore, "url", uri.toString()));
        // CN8: agents and tool rules find the entry by its name
        if (before != null && !name.equalsIgnoreCase(String.valueOf(before.get("name")))) refuseWhileUsed(u, String.valueOf(before.get("name")), "renamed");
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
        if (moved) ctx.db().update("UPDATE outside_tools SET needs_test = ?, last_test_ok = NULL WHERE id = ?", true, id);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("name", name); details.put("kind", kind); details.put("url", uri.toString()); details.put("folder", folder);
        details.put("tools", tools.size()); details.put("enabled", enabled);
        if (before != null && !before.get("folder").equals(folder)) details.put("folder_before", before.get("folder"));
        if (moved) details.put("url_before", urlBefore);
        if (before != null && !name.equals(before.get("name"))) details.put("name_before", before.get("name"));
        if (before != null && !token.equals(tokenBefore)) details.put("token_changed", true);
        ctx.audit(u.username(), before == null ? "outside_tool.create" : "outside_tool.update", "outside_tool", id, details, "ok", ip);
        Map<String, Object> m = shown(row(id));
        m.put("can_manage", true);
        return m;
    }

    private static String text(Object v) { return v == null ? "" : String.valueOf(v).strip(); }

    /** Refuses unless the person uses the vault folder the token reference names. */
    private void requireVaultUse(User u, String ref) {
        String folder = ref.split("/")[0];
        if (!ctx.consumesVaultFolder(u.username(), u.role(), folder))
            throw new OoaException("CR.FORBIDDEN", "You do not use the vault folder " + folder + ", where the token is", "Ask the vault folder's owner to add you as a consumer, or ask someone who is to test it.");
    }

    /**
     * CN8: what names an entry: agents whose latest or production content names it (mcp:NAME, a2a:NAME, an AI agent step's
     * outside_tools, an A2A step's outside_tool) and policies whose tool rules name it, as "agent PATH" and "policy NAME";
     * agents of folders the person may not see are counted, not named.
     */
    private List<String> usedByName(User u, String name) {
        String n = Pattern.quote(name);
        Pattern inAgent = Pattern.compile("(?i)\"(?:mcp|a2a):" + n + "\"|\"outside_tool\"\\s*:\\s*\"" + n + "\"|\"outside_tools\"\\s*:\\s*\\[[^\\]]*\"" + n + "\"");
        List<String> out = new ArrayList<>();
        var seen = ctx.agentsSeen(u, ctx.agentsUsing(name.toLowerCase(Locale.ROOT), inAgent));
        for (String path : seen.agents()) out.add("agent " + path);
        if (seen.hidden() > 0) out.add(com.oneofficeautomation.controlroom.AgentRefs.hiddenWords(seen.hidden()));
        Pattern inRule = Pattern.compile("(?i)\"(?:mcp|a2a):" + n + "\"");
        for (Map<String, Object> p : ctx.db().query("SELECT name, rules FROM policies WHERE LOWER(rules) LIKE ? ORDER BY name", "%" + name.toLowerCase(Locale.ROOT) + "%"))
            if (inRule.matcher(String.valueOf(p.get("rules"))).find()) out.add("policy " + p.get("name"));
        return out;
    }

    /** The console's question before a delete: what uses the entry (View on its folder is enough to ask). */
    public List<String> usedBy(User u, String id) {
        Map<String, Object> r = row(id);
        if (!ctx.atLeast(ctx.folderAccess(u.username(), u.role(), (String) r.get("folder"), ctx.folderEntries()), "view")) throw ModuleContext.notFound("Outside tool");
        return usedByName(u, String.valueOf(r.get("name")));
    }

    private void refuseWhileUsed(User u, String name, String what) {
        List<String> users = usedByName(u, name);
        if (!users.isEmpty()) throw new OoaException("CR.IN_USE", "The outside tool " + name + " cannot be " + what + " while it is used by " + String.join(", ", users),
                "Take it out of those agents and tool rules first; they find it by its name.", false, Map.of("used_by", users));
    }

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
        refuseWhileUsed(u, String.valueOf(r.get("name")), "deleted");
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
        Map<String, Object> out = probe(u, String.valueOf(r.get("kind")), (String) r.get("url"), r.get("token_ref") instanceof String ref ? ref : null);
        boolean ok = Boolean.TRUE.equals(out.get("ok"));
        String note = ok ? null : String.valueOf(out.get("message"));
        if (note != null && note.length() > 500) note = note.substring(0, 500);
        // CN10: the result is kept for the list; a good test after an address change lets runs use the entry again
        if (ok) ctx.db().update("UPDATE outside_tools SET last_test = ?, last_test_ok = ?, last_test_message = NULL, needs_test = ? WHERE id = ?", now(), true, false, id);
        else ctx.db().update("UPDATE outside_tools SET last_test = ?, last_test_ok = ?, last_test_message = ? WHERE id = ?", now(), false, note, id);
        Map<String, Object> details = new LinkedHashMap<>(Map.of("name", r.get("name")));
        if (!ok) details.put("code", out.get("code"));
        ctx.audit(u.username(), "outside_tool.test", "outside_tool", id, details, ok ? "ok" : "failed", ip);
        return out;
    }

    /**
     * CN10: tests an entry as typed in the dialog, before it is saved: {kind, url, token_ref, folder, id (when editing)}.
     * The same rules as saving: Manage on the folder (and on the saved entry's folder), the address rules, and use of the
     * token's vault folder. Nothing is stored; the test is audited.
     */
    public Map<String, Object> testDraft(User u, Map<String, Object> b, String ip) {
        String id = b.get("id") == null || text(b.get("id")).isEmpty() ? null : text(b.get("id"));
        if (id != null) requireManage(u, (String) row(id).get("folder"));
        String folder = text(b.get("folder")).isEmpty() ? "" : ctx.normalizeFolder(text(b.get("folder")));
        requireManage(u, folder);
        String kind = text(b.get("kind"));
        if (!KINDS.contains(kind)) throw new OoaException("CR.BAD_INPUT", "The kind is mcp (an MCP server) or a2a (an A2A agent)", "Choose MCP server or A2A agent.");
        String url = text(b.get("url")), token = text(b.get("token_ref"));
        if (url.length() > 500) throw new OoaException("CR.BAD_INPUT", "The address is up to 500 characters", "Shorten the address.");
        if (!token.isEmpty() && (token.length() > 300 || token.split("/").length != 3))
            throw new OoaException("CR.BAD_INPUT", "The token is a vault reference: vault folder/credential/attribute", "Keep the token in the vault and give where it is.");
        Map<String, Object> out = probe(u, kind, url, token.isEmpty() ? null : token);
        Map<String, Object> details = new LinkedHashMap<>(Map.of("url", url, "kind", kind));
        if (!Boolean.TRUE.equals(out.get("ok"))) details.put("code", out.get("code"));
        ctx.audit(u.username(), "outside_tool.test_draft", "outside_tool", id, details, Boolean.TRUE.equals(out.get("ok")) ? "ok" : "failed", ip);
        return out;
    }

    /** One test: the vault check first (refused as an error), then the call; a failure of the call is an answer. */
    private Map<String, Object> probe(User u, String kind, String url, String tokenRef) {
        if (tokenRef != null && !tokenRef.isBlank()) requireVaultUse(u, tokenRef);
        Map<String, Object> out = new LinkedHashMap<>();
        long t0 = System.currentTimeMillis();
        try {
            URI uri = OutsideAddress.check(url, "The outside tool");
            ctx.checkHost(uri.getHost(), "An outside tool");
            String token = tokenRef == null || tokenRef.isBlank() ? null : ctx.systemCredential(tokenRef);
            if ("mcp".equals(kind)) {
                McpClient c = new McpClient(uri.toString(), token, Duration.ofSeconds(20));
                out.put("server", c.initialize());
                List<String> names = new ArrayList<>();
                for (Map<String, Object> t : c.tools()) names.add(String.valueOf(t.get("name")));
                out.put("tools", names);
            } else out.putAll(testAgent(uri.toString(), token));
            out.put("ok", true);
            out.put("ms", System.currentTimeMillis() - t0);
        } catch (OoaException e) {
            out.clear();
            out.put("ok", false);
            out.put("code", e.code());
            out.put("message", e.getMessage());
            out.put("fix", e.suggestedFix());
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
        if (Boolean.TRUE.equals(r.get("needs_test")))
            throw new OoaException("OUTSIDE.NOT_TESTED", "The outside tool " + r.get("name") + " has a new address that has not passed a test yet",
                    "Ask an administrator to test it in Manage > Outside tools; runs use it again after a good test.");
        ctx.db().update("UPDATE outside_tools SET last_used = ? WHERE id = ?", now(), r.get("id"));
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
