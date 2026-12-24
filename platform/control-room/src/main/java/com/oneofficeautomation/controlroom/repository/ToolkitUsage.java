package com.oneofficeautomation.controlroom.repository;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.sdk.OoaException;
import com.oneofficeautomation.sdk.PackageRegistry;

import java.util.*;

/**
 * Which toolkits agents use (Manage review K3, K4, K7, K8, 22 Dec 2026). Each agent's latest and live (production) version
 * is read once and what it uses is kept in toolkit_usage by path, version and content hash, so the toolkit lists no longer
 * read every agent on every load; a version not seen before (a check-in, a new live version) is read on the next look.
 * <p>
 * The lists people see are cut to the folders they may see (K3); the checks before deleting a toolkit version count every
 * agent, and name only those the person may see (K4).
 */
public final class ToolkitUsage {
    /** A row kept for an agent version that uses no toolkit, so it is not read again. */
    static final String NONE = "#";

    /** One agent version's use of a toolkit: kind is latest or production; range is the version range it requires (null: any). */
    public record Use(String path, String kind, int version, String toolkit, String range) { }

    private final ControlRoom cr;
    private final Db db;

    public ToolkitUsage(ControlRoom cr) { this.cr = cr; this.db = cr.db; }

    /** Every use by the latest and live version of every agent (deleted agents left out), bringing the table up to date. */
    public List<Use> all() { synchronized (LOCK) { return refresh(); } }

    private static final Object LOCK = new Object();

    @SuppressWarnings("unchecked")
    private List<Use> refresh() {
        Map<String, List<Map<String, Object>>> kept = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT path, version, sha256, toolkit_id, range_text FROM toolkit_usage"))
            kept.computeIfAbsent(r.get("path") + "#" + r.get("version"), k -> new ArrayList<>()).add(r);
        Set<String> current = new HashSet<>();
        List<Use> out = new ArrayList<>();
        for (Map<String, Object> b : db.query("SELECT b.path, b.latest_version, b.production_version, v.sha256 AS lsha, p.sha256 AS psha FROM bots b "
                + "JOIN bot_versions v ON v.path = b.path AND v.version = b.latest_version "
                + "LEFT JOIN bot_versions p ON p.path = b.path AND p.version = b.production_version WHERE b.deleted_at IS NULL")) {
            String path = (String) b.get("path");
            for (String kind : List.of("latest", "production")) {
                Object vo = b.get(kind + "_version");
                Object sha = b.get(kind.equals("latest") ? "lsha" : "psha");
                if (vo == null || sha == null) continue;
                int version = ((Number) vo).intValue();
                String key = path + "#" + version;
                current.add(key);
                List<Map<String, Object>> rows = kept.get(key);
                if (rows == null || rows.stream().anyMatch(r -> !sha.equals(r.get("sha256")))) {
                    rows = read(path, version, (String) sha);
                    kept.put(key, rows);
                }
                for (Map<String, Object> r : rows) {
                    String tk = (String) r.get("toolkit_id");
                    if (!NONE.equals(tk)) out.add(new Use(path, kind, version, tk, (String) r.get("range_text")));
                }
            }
        }
        for (String key : kept.keySet()) {
            if (current.contains(key)) continue;
            int at = key.lastIndexOf('#');
            db.update("DELETE FROM toolkit_usage WHERE path = ? AND version = ?", key.substring(0, at), Integer.parseInt(key.substring(at + 1)));
        }
        return out;
    }

    /** Reads one agent version and keeps what it uses. */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> read(String path, int version, String sha) {
        db.update("DELETE FROM toolkit_usage WHERE path = ? AND version = ?", path, version);
        Map<String, String> uses = new TreeMap<>();
        try {
            Map<String, Object> flow = (Map<String, Object>) cr.content(path, version).get("flow");
            Map<String, Object> req = flow.get("requires") instanceof Map<?, ?> r && r.get("packages") instanceof Map<?, ?> pk ? (Map<String, Object>) pk : Map.of();
            for (Map<String, Object> s : com.oneofficeautomation.runner.Steps.walkFlow(flow)) {
                String a = String.valueOf(s.get("action"));
                String pid = a.contains("/") ? a.substring(0, a.indexOf('/')) : a;
                if (!pid.isBlank() && !"null".equals(pid)) uses.putIfAbsent(pid, null);
            }
            for (Map.Entry<String, Object> e : req.entrySet()) uses.put(e.getKey(), e.getValue() == null ? null : String.valueOf(e.getValue()));
        } catch (OoaException | ClassCastException e) { /* an agent that cannot be read uses nothing we can tell */ }
        if (uses.isEmpty()) uses.put(NONE, null);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<String, String> e : uses.entrySet()) {
            String range = e.getValue() == null ? null : e.getValue().length() > 100 ? e.getValue().substring(0, 100) : e.getValue();
            String tk = e.getKey().length() > 120 ? e.getKey().substring(0, 120) : e.getKey();
            db.update("INSERT INTO toolkit_usage (path, version, sha256, toolkit_id, range_text) VALUES (?,?,?,?,?)", path, version, sha, tk, range);
            Map<String, Object> r = new HashMap<>();
            r.put("path", path); r.put("version", version); r.put("sha256", sha); r.put("toolkit_id", tk); r.put("range_text", range);
            rows.add(r);
        }
        return rows;
    }

    /** The uses of one toolkit. */
    public List<Use> of(String pid) { return all().stream().filter(u -> u.toolkit().equals(pid)).toList(); }

    /** How many agents (by path) use each toolkit, in their latest or live version. */
    public Map<String, Integer> agentCounts(List<Use> uses) {
        Map<String, Set<String>> paths = new HashMap<>();
        for (Use u : uses) paths.computeIfAbsent(u.toolkit(), k -> new HashSet<>()).add(u.path());
        Map<String, Integer> out = new HashMap<>();
        paths.forEach((k, v) -> out.put(k, v.size()));
        return out;
    }

    /** The agent paths a person may see (folder access, K3). */
    public Set<String> visible(User by, Collection<String> paths) {
        Map<String, Map<String, String>> perms = cr.folders.entries();
        List<String> mine = cr.teams.principalsOf(by.username(), by.role());
        Set<String> out = new LinkedHashSet<>();
        for (String p : paths) if (!"none".equals(cr.folders.accessToFolder(mine, by.role(), Folders.folderOf(p), perms))) out.add(p);
        return out;
    }

    /**
     * The uses that resolve to a version of a toolkit now, and those that would find no version if it were gone (K4): each
     * agent's range resolved as runs resolve it, among the versions installed and the default.
     */
    public Map<String, List<Use>> servedBy(String pid, String version, Collection<String> installed, String def) {
        List<Use> served = new ArrayList<>(), broken = new ArrayList<>();
        List<String> rest = installed.stream().filter(v -> !v.equals(version)).toList();
        String restDefault = version.equals(def) ? rest.stream().max(PackageRegistry::compare).orElse(null) : def;
        for (Use u : of(pid)) {
            String now;
            try { now = PackageRegistry.resolveAmong(installed, def, u.range()); } catch (OoaException e) { continue; }
            if (!version.equals(now)) continue;
            served.add(u);
            String after;
            try { after = PackageRegistry.resolveAmong(rest, restDefault, u.range()); } catch (OoaException e) { after = null; }
            if (after == null) broken.add(u);
        }
        return Map.of("served", served, "broken", broken);
    }
}
