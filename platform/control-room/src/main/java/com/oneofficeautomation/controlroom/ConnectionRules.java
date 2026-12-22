package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/**
 * Manage review 22 Dec 2026, Connections (CN1, CN2, CN6, CN7): the rules model connections and model names keep, in one
 * place so Platform and the AI gateway only call them.
 * <ul>
 * <li>CN1: the person saving a connection with a vault key must use the key's vault folder (as Test asks) when the key
 * is new or changed or the address moves to another host; a host change of a connection with a key is confirmed; the
 * optional list of model hosts (setting ai_model_hosts) holds on premises too.</li>
 * <li>CN2: seeing connections and model names needs connections.view (managers have it); viewers do not see keys or
 * addresses.</li>
 * <li>CN6: deleting a connection lists what uses it (model names, the default, agents) and is refused while any do.</li>
 * <li>CN7: a model name may be kept as unavailable instead of deleted; deleting one says where its callers go.</li>
 * </ul>
 */
public final class ConnectionRules {
    private final ControlRoom cr;

    ConnectionRules(ControlRoom cr) { this.cr = cr; }

    // ===================== CN2: who sees what =====================

    /** Refuses unless the person may see model connections and model names. */
    public void requireView(User by) {
        if (!cr.can(by, "connections.view") && !cr.can(by, "connections.manage")) throw ControlRoom.denied("see model connections");
    }

    /** A connection as a viewer (not a manager) sees it: no key, no addresses. */
    public Map<String, Object> forViewer(User by, Map<String, Object> c) {
        if (cr.can(by, "connections.manage")) return c;
        Map<String, Object> m = new LinkedHashMap<>(c);
        for (String k : List.of("key_ref", "base_url", "pii_analyzer_url")) if (m.get(k) != null) m.put(k, null);
        m.put("hidden", true);
        return m;
    }

    /**
     * CN9: the connections searched (q: name, provider, model, description), filtered (provider, a comma list; local:
     * yes or no) and sorted (name, provider, tokens; "-" first for descending), for a paged list.
     */
    static List<Map<String, Object>> filtered(List<Map<String, Object>> all, Map<String, String> q) {
        String text = q.getOrDefault("q", "").strip().toLowerCase(Locale.ROOT);
        Set<String> providers = new HashSet<>(ControlRoom.csv(q.get("provider")));
        String local = q.getOrDefault("local", "");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> c : all) {
            if (!text.isEmpty() && !(c.get("name") + " " + c.get("provider") + " " + Objects.toString(c.get("model"), "") + " " + Objects.toString(c.get("description"), "")).toLowerCase(Locale.ROOT).contains(text)) continue;
            if (!providers.isEmpty() && !providers.contains(String.valueOf(c.get("provider")))) continue;
            if (!local.isEmpty() && Boolean.TRUE.equals(c.get("local")) != local.equals("yes")) continue;
            out.add(c);
        }
        String sort = q.getOrDefault("sort", "");
        boolean desc = sort.startsWith("-");
        String key = desc ? sort.substring(1) : sort;
        Comparator<Map<String, Object>> c = key.equals("tokens") ? Comparator.comparingLong(m -> m.get("tokens_this_month") instanceof Number n ? n.longValue() : 0L)
                : key.equals("provider") ? Comparator.comparing(m -> String.valueOf(m.get("provider")))
                : Comparator.comparing(m -> String.valueOf(m.get("name")).toLowerCase(Locale.ROOT));
        out.sort((desc ? c.reversed() : c).thenComparing(m -> String.valueOf(m.get("name")).toLowerCase(Locale.ROOT)));
        return out;
    }

    // ===================== CN1: keys and hosts =====================

    /** The host part of an address in lower case ("" for none). */
    static String host(Object url) {
        if (url == null || String.valueOf(url).isBlank()) return "";
        return NetGuard.hostOf(String.valueOf(url).trim()).toLowerCase(Locale.ROOT);
    }

    /**
     * Where an address leads: its scheme, host and port ("https://api.example.com", the usual port left out), or the
     * provider's own address when none is given. Another port or http instead of https is another place for a key.
     */
    static String place(Object url, Object provider) {
        String u = url == null ? "" : String.valueOf(url).trim();
        if (u.isEmpty()) return provider + "'s own address";
        try {
            java.net.URI x = java.net.URI.create(u);
            if (x.getScheme() == null || x.getHost() == null) return u.toLowerCase(Locale.ROOT);
            String scheme = x.getScheme().toLowerCase(Locale.ROOT);
            boolean usual = x.getPort() < 0 || x.getPort() == (scheme.equals("https") ? 443 : 80);
            return scheme + "://" + x.getHost().toLowerCase(Locale.ROOT) + (usual ? "" : ":" + x.getPort());
        } catch (IllegalArgumentException e) { return u.toLowerCase(Locale.ROOT); }
    }

    /** Refuses a model address that is not a web address; blank is the provider's own. */
    static void checkWebAddress(String url) {
        if (url == null || url.isBlank()) return;
        try {
            java.net.URI x = java.net.URI.create(url.trim());
            if (x.getScheme() != null && x.getScheme().toLowerCase(Locale.ROOT).matches("https?") && x.getHost() != null && x.getUserInfo() == null) return;
        } catch (IllegalArgumentException ignored) { /* refused below */ }
        throw new OoaException("CR.BAD_INPUT", "The address of the model is a web address that starts with https:// or http://", "For example https://models.example.com/v1. Leave it empty for the provider's own address.");
    }

    /**
     * Before a model connection is saved: the key's vault folder (new or changed key, or a key going to another scheme,
     * host or port) must be one the saver uses; such a change of a connection that has a key needs
     * {@code confirm_host_change}. Returns the audit details to add (the address before, when any part of it changed).
     */
    public Map<String, Object> checkSave(User by, String name, Map<String, Object> c) {
        Map<String, Object> before = cr.db.one("SELECT provider, base_url, key_ref FROM model_connections WHERE name = ?", name);
        String keyRef = c.get("key_ref") instanceof String k && !k.isBlank() ? k.trim() : null;
        String oldKey = before == null ? null : (String) before.get("key_ref");
        String oldHost = before == null ? "" : host(before.get("base_url")), newHost = host(c.get("base_url"));
        String oldPlace = before == null ? "" : place(before.get("base_url"), before.get("provider")), newPlace = place(c.get("base_url"), c.get("provider"));
        boolean hostChanged = before != null && !oldPlace.equals(newPlace);
        if (keyRef != null && (before == null || !keyRef.equals(oldKey) || hostChanged)) requireKeyUse(by, keyRef, name);
        if (hostChanged && (keyRef != null || oldKey != null) && !Boolean.TRUE.equals(c.get("confirm_host_change")))
            throw new OoaException("CR.CONFIRM", "The connection's key would now be sent to " + newPlace + " instead of " + oldPlace,
                    "Check the new address, then confirm the change and save again.", false, Map.of("host_before", oldHost, "host", newHost));
        Map<String, Object> details = new LinkedHashMap<>();
        if (before != null && (hostChanged || !Objects.equals(Platform.blankToNull((String) before.get("base_url")), c.get("base_url") == null ? null : Platform.blankToNull(String.valueOf(c.get("base_url")))))) {
            details.put("base_url_before", before.get("base_url")); details.put("base_url", c.get("base_url"));
        }
        if (keyRef != null && !keyRef.equals(oldKey)) details.put("key_ref", keyRef);
        return details;
    }

    /** Refuses (and audits) unless the person uses the vault folder of the key reference. */
    void requireKeyUse(User by, String ref, String connection) {
        String[] p = ref.split("/");
        Map<String, Object> l = p.length == 3 ? cr.db.one("SELECT * FROM lockers WHERE name = ?", p[0]) : null;
        if (l == null || !cr.consumes(by.username(), by.role(), l)) {
            cr.audit.record(by.username(), "connection.key_refused", "connection", connection, Map.of("key_ref", ref), "denied", null);
            throw new OoaException("VAULT.DENIED", "You may not use vault folder '" + p[0] + "', where the key is",
                    "Ask the vault folder's owner to add you as a consumer, or ask someone who uses it to save the connection.");
        }
    }

    /** The hosts model connections may use (setting ai_model_hosts), lower case; empty: any. */
    Set<String> allowedHosts() {
        Object v = cr.platform.setting("ai_model_hosts");
        Set<String> out = new LinkedHashSet<>();
        if (v != null) for (String h : String.valueOf(v).split("[,;\\s]+")) if (!h.isBlank() && !"null".equals(h)) out.add(h.trim().toLowerCase(Locale.ROOT));
        return out;
    }

    /** Refuses an address whose host is not on the list of model hosts (when there is one); *.example.com covers its sub-hosts. */
    public void checkAllowedHost(String url, String what) {
        Set<String> allowed = allowedHosts();
        if (allowed.isEmpty() || url == null || url.isBlank()) return;
        String h = host(url);
        for (String a : allowed)
            if (a.equals(h) || (a.startsWith("*.") && h.endsWith(a.substring(1)))) return;
        throw new OoaException("CR.FORBIDDEN", what + " address " + (h.isEmpty() ? url : h) + " is not on the list of model hosts",
                "Use a host on the list, or ask an administrator to add it in Settings > AI (Model hosts).");
    }

    // ===================== CN6: where a connection is used =====================

    /** What uses a model connection: model names (as connection or fallback), the default, other connections' fallback, agents. */
    public Map<String, Object> usedBy(User by, String name) {
        requireView(by);
        List<String> aliases = new ArrayList<>();
        for (Map<String, Object> a : cr.db.query("SELECT alias, connection, fallbacks FROM ai_model_aliases ORDER BY alias")) {
            boolean uses = name.equals(a.get("connection"));
            if (!uses && a.get("fallbacks") instanceof String f && com.oneofficeautomation.sdk.JsonLite.parse(f) instanceof List<?> l) uses = l.contains(name);
            if (uses) aliases.add((String) a.get("alias"));
        }
        List<String> fallbackOf = new ArrayList<>();
        for (Map<String, Object> r : cr.db.query("SELECT name FROM model_connections WHERE fallback = ? ORDER BY name", name)) fallbackOf.add((String) r.get("name"));
        Object chosen = cr.platform.setting("ai_default_connection");
        boolean isDefault = chosen != null && name.equals(String.valueOf(chosen).trim());
        AgentRefs.Seen agents = AgentRefs.seen(cr, by, AgentRefs.agentsUsing(cr.db, name, AgentRefs.named("connection", name)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("model_names", aliases);
        out.put("fallback_of", fallbackOf);
        out.put("default", isDefault);
        out.putAll(agents.toMap());
        return out;
    }

    /** Refuses to delete a connection while anything uses it, listing them. */
    public void checkDelete(User by, String name) {
        Map<String, Object> u = usedBy(by, name);
        List<String> users = new ArrayList<>();
        for (Object a : (List<?>) u.get("fallback_of")) users.add("connection " + a + " (fallback)");
        for (Object a : (List<?>) u.get("model_names")) users.add("model name " + a);
        if (Boolean.TRUE.equals(u.get("default"))) users.add("the default connection (Model names)");
        for (Object a : (List<?>) u.get("agents")) users.add("agent " + a);
        if ((int) u.get("hidden") > 0) users.add(AgentRefs.hiddenWords((int) u.get("hidden")));
        if (!users.isEmpty())
            throw new OoaException("CR.IN_USE", "The model connection '" + name + "' is used by " + String.join(", ", users),
                    "Choose another connection for those first.", false, Map.of("used_by", users));
    }

    // ===================== CN7: model names =====================

    /** Where callers of a deleted model name would go: the default connection with its place and region. */
    public Map<String, Object> afterDelete(User by, String alias) {
        requireView(by);
        String d = cr.aiGateway.defaultConnection();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("alias", alias);
        out.put("defaultConnection", d);
        Map<String, Object> c = d == null ? null : cr.db.one("SELECT provider, base_url, region, data_region FROM model_connections WHERE name = ?", d);
        if (c != null) {
            out.put("provider", c.get("provider"));
            out.put("local", AiGateway.local((String) c.get("provider"), (String) c.get("base_url")));
            out.put("region", c.get("region"));
            out.put("data_region", c.get("data_region"));
        }
        return out;
    }

    /** Marks a model name unavailable (its callers get AI.UNAVAILABLE) or available again. */
    public void setUnavailable(User by, String alias, boolean unavailable, String ip) {
        cr.require(by, "connections.manage", "manage model aliases");
        if (cr.db.update("UPDATE ai_model_aliases SET unavailable = ?, updated = ?, updated_by = ? WHERE alias = ?", unavailable, ControlRoom.now(), by.username(), alias) == 0)
            throw new OoaException("CR.NOT_FOUND", "There is no alias named '" + alias + "'", "Check the alias name in the list of model aliases.");
        cr.audit.record(by.username(), unavailable ? "ai.alias.unavailable" : "ai.alias.available", "ai_alias", alias, null, "ok", ip);
    }
}
