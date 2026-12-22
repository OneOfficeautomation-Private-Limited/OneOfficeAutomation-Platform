package com.oneofficeautomation.controlroom.vault;

import com.oneofficeautomation.controlroom.AgentRefs;
import com.oneofficeautomation.controlroom.Db;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Manage review V6: where a credential is used, asked before it is deleted. The kernel looks in agents (their latest
 * and production versions name a value as "folder/credential/attribute"), triggers (their settings name vault
 * references), mail accounts, model connections and the Git token setting; modules that keep vault references of their
 * own (outside tools) register a source by name. Each use is {kind, id, name, field}.
 */
public final class VaultUsage {
    private VaultUsage() { }

    /** A module's own uses of a credential. */
    @FunctionalInterface
    public interface Source { List<Map<String, Object>> uses(Db db, String folder, String credential); }

    private static final Map<String, Source> SOURCES = new LinkedHashMap<>();

    public static synchronized void register(String name, Source s) { SOURCES.put(name, s); }

    private static synchronized List<Source> sources() { return new ArrayList<>(SOURCES.values()); }

    /** A use, as the where-used list shows it. */
    public static Map<String, Object> use(String kind, Object id, Object name, String field) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", kind); m.put("id", String.valueOf(id)); m.put("name", name == null ? String.valueOf(id) : String.valueOf(name)); m.put("field", field);
        return m;
    }

    /** Whether a stored reference (folder/credential/attribute, any case for the folder and credential) names the credential. */
    public static boolean names(Object ref, String folder, String credential) {
        if (!(ref instanceof String s)) return false;
        String[] p = s.trim().split("/");
        return p.length == 3 && p[0].equalsIgnoreCase(folder) && p[1].equalsIgnoreCase(credential);
    }

    /** The LIKE pattern that narrows rows to those whose text names folder/credential/ (any case). */
    static String like(String folder, String credential) {
        return "%" + (folder + "/" + credential + "/").toLowerCase(Locale.ROOT).replaceAll("[%_\\\\\\[\\]]", "%") + "%";
    }

    public static List<Map<String, Object>> whereUsed(Db db, String folder, String credential) {
        List<Map<String, Object>> out = new ArrayList<>();
        Pattern inText = Pattern.compile("\"(?i:" + Pattern.quote(folder + "/" + credential) + ")/[A-Za-z0-9_.-]+\"");
        for (String path : AgentRefs.agentsUsing(db, folder + "/" + credential + "/", inText)) out.add(use("agent", path, path, "steps"));
        String like = like(folder, credential);
        for (Map<String, Object> t : db.query("SELECT id, name, bot_path, config FROM triggers WHERE LOWER(config) LIKE ?", like))
            if (inText.matcher(String.valueOf(t.get("config"))).find()) {
                Map<String, Object> u = use("trigger", t.get("id"), t.get("name"), "settings");
                u.put("bot_path", t.get("bot_path"));
                out.add(u);
            }
        for (Map<String, Object> m : db.query("SELECT id, name, secret_ref FROM mail_accounts WHERE secret_ref IS NOT NULL"))
            if (names(m.get("secret_ref"), folder, credential)) out.add(use("mail_account", m.get("id"), m.get("name"), "secret_ref"));
        for (Map<String, Object> m : db.query("SELECT name, key_ref FROM model_connections WHERE key_ref IS NOT NULL"))
            if (names(m.get("key_ref"), folder, credential)) out.add(use("model_connection", m.get("name"), m.get("name"), "key_ref"));
        Map<String, Object> git = db.one("SELECT json_value FROM settings WHERE name = ?", "git_token_ref");
        if (git != null && names(String.valueOf(com.oneofficeautomation.sdk.JsonLite.parse((String) git.get("json_value"))), folder, credential))
            out.add(use("setting", "git_token_ref", "Git token (Settings)", "git_token_ref"));
        for (Source s : sources()) {
            try { out.addAll(s.uses(db, folder, credential)); } catch (RuntimeException ignored) { /* a module's list never stops the answer */ }
        }
        return out;
    }

    /** The list as a person may see it: agents, and triggers of agents, in folders they cannot see are counted, not named. */
    static List<Map<String, Object>> seen(com.oneofficeautomation.controlroom.ControlRoom cr, com.oneofficeautomation.controlroom.ControlRoom.User by, List<Map<String, Object>> uses) {
        List<Map<String, Object>> out = new ArrayList<>();
        int agents = 0, triggers = 0;
        for (Map<String, Object> u : uses) {
            Object bot = "agent".equals(u.get("kind")) ? u.get("id") : u.get("bot_path");
            boolean hidden = bot != null && AgentRefs.seen(cr, by, List.of(String.valueOf(bot))).hidden() > 0;
            if (!hidden) { u.remove("bot_path"); out.add(u); }
            else if ("trigger".equals(u.get("kind"))) triggers++;
            else agents++;
        }
        if (agents > 0) out.add(use("agent", "hidden", AgentRefs.hiddenWords(agents), ""));
        if (triggers > 0) out.add(use("trigger", "hidden", triggers + (triggers == 1 ? " trigger" : " triggers") + " of agents in folders you cannot see", ""));
        return out;
    }
}
