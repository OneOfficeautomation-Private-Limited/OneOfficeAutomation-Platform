package com.oneofficeautomation.modules.search;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.CommandCenterModule;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/**
 * The top bar's search (G5, 17 Dec 2026), as its own module. Each source is a setting an administrator switches on or
 * off: the console's own sources (pages, settings, actions, error codes, docs) and the server's (agents, runs,
 * schedules, work queues, users, runners, saved credentials by name only, commands). The server's sources are read
 * through {@link ModuleContext#visible}, the same lists the console's pages show, so search never shows a person
 * anything their page would not; a list the person may not open is left out.
 *
 * <p>Also: recent items per person (on the server, so they follow the person; an administrator can switch them off and
 * set how many days they are kept), and "other words" per page (an editable table, so "bots" finds Agents).
 *
 * <p>What it adds: tables search_recent and search_words; settings search_source_*, search_recent,
 * search_recent_days; routes /api/search (GET ?q=), /api/search/config, /api/search/recent (GET, POST, DELETE),
 * /api/search/words (GET; PUT with settings.manage). It calls no other module.
 */
public final class SearchModule implements CommandCenterModule {
    public static final String VERSION = "1.0.0";

    /** Every source, in the order results are shown, with its name in the results. */
    public static final Map<String, String> SOURCES = new LinkedHashMap<>();
    /** The sources this module searches on the server; the others the console searches itself. */
    static final Set<String> SERVER = Set.of("agents", "runs", "schedules", "queues", "users", "runners", "credentials", "commands");
    static {
        SOURCES.put("pages", "Pages");
        SOURCES.put("actions", "Actions");
        SOURCES.put("agents", "Agents");
        SOURCES.put("runs", "Runs");
        SOURCES.put("schedules", "Schedules");
        SOURCES.put("queues", "Work queues");
        SOURCES.put("users", "Users");
        SOURCES.put("runners", "Runners");
        SOURCES.put("credentials", "Saved credentials");
        SOURCES.put("settings", "Settings");
        SOURCES.put("commands", "Commands");
        SOURCES.put("error_codes", "Error codes");
        SOURCES.put("docs", "Docs");
    }

    /** Other words for pages, until an administrator changes them (Manage > Settings > Search). */
    public static final Map<String, String> DEFAULT_WORDS = new LinkedHashMap<>();
    static {
        DEFAULT_WORDS.put("automation", "bots, flows, processes, repository, folders");
        DEFAULT_WORDS.put("activity", "runs, history, jobs, executions, logs");
        DEFAULT_WORDS.put("schedules", "timers, cron, calendar, recurring");
        DEFAULT_WORDS.put("triggers", "events, watchers, file triggers, e-mail triggers");
        DEFAULT_WORDS.put("queues", "work items, transactions, backlog");
        DEFAULT_WORDS.put("inbox", "tasks, approvals, human in the loop");
        DEFAULT_WORDS.put("devices", "runners, machines, bots, computers, agents host");
        DEFAULT_WORDS.put("users", "people, accounts, members");
        DEFAULT_WORDS.put("roles", "permissions, access, rights");
        DEFAULT_WORDS.put("credentials", "vault, passwords, secrets, lockers");
        DEFAULT_WORDS.put("audit", "log, who changed, trail, history");
        DEFAULT_WORDS.put("settings", "configuration, options, preferences, admin");
        DEFAULT_WORDS.put("licenses", "licence, seats, subscription");
        DEFAULT_WORDS.put("status", "dashboard, overview, health");
    }

    static final Pattern PAGE = Pattern.compile("[a-z][a-z0-9-]{0,59}");
    static final int PER_SOURCE = 5;

    private ModuleContext ctx;

    public String id() { return "search"; }
    public String name() { return "Search"; }
    public String version() { return VERSION; }

    public List<List<String>> schema() {
        return List.of(List.of(
            "CREATE TABLE search_recent (username VARCHAR(80) NOT NULL, kind VARCHAR(30) NOT NULL, ref VARCHAR(400) NOT NULL, label VARCHAR(200) NOT NULL, "
                + "detail VARCHAR(200), target VARCHAR(600) NOT NULL, opened TIMESTAMP NOT NULL, PRIMARY KEY (username, kind, ref))",
            "CREATE INDEX search_recent_opened ON search_recent (opened)",
            "CREATE TABLE search_words (page VARCHAR(60) PRIMARY KEY, words VARCHAR(1000) NOT NULL, updated TIMESTAMP NOT NULL, updated_by VARCHAR(80))"));
    }

    public void start(ModuleContext ctx) {
        this.ctx = ctx;
        ctx.provide(SearchModule.class, this);
        for (String s : SOURCES.keySet()) ctx.defineSetting("search_source_" + s, 1, onOff("search_source_" + s));
        ctx.defineSetting("search_recent", 1, onOff("search_recent"));
        ctx.defineSetting("search_recent_days", 30, (v, saas) -> {
            if (!v.matches("\\d{1,3}") || Integer.parseInt(v) < 1 || Integer.parseInt(v) > 365)
                throw new OoaException("CR.BAD_INPUT", "Keep recent items for: 1 to 365 days");
        });
        // recent items older than the days set are removed (and all of them while recent items are off)
        ctx.every(Duration.ofMinutes(10), Duration.ofHours(6), this::forgetOld);
        ctx.route("search", (ex, u, m, route, ip) -> {
            Object out;
            if (m.equals("GET") && route.isEmpty()) out = search(u, ctx.query(ex).getOrDefault("q", ""));
            else if (m.equals("GET") && route.equals("config")) out = config();
            else if (m.equals("GET") && route.equals("recent")) out = recent(u);
            else if (m.equals("POST") && route.equals("recent")) out = remember(u, ctx.jsonBody(ex));
            else if (m.equals("DELETE") && route.equals("recent")) out = forget(u);
            else if (m.equals("GET") && route.equals("words")) out = words();
            else if (m.equals("PUT") && route.equals("words")) out = setWords(u, ctx.jsonBody(ex), ip);
            else throw ModuleContext.notFound("The route /api/search/" + route);
            ctx.sendJson(ex, 200, out);
        });
    }

    private static ModuleContext.SettingCheck onOff(String key) {
        return (v, saas) -> { if (!v.equals("0") && !v.equals("1")) throw new OoaException("CR.BAD_INPUT", "Setting '" + key + "' must be 0 or 1"); };
    }

    boolean on(String source) { return !"0".equals(String.valueOf(ctx.setting("search_source_" + source))); }
    boolean recentOn() { return !"0".equals(String.valueOf(ctx.setting("search_recent"))); }

    /** What the console needs: which sources are on, whether recent items are kept, and the other words per page. */
    public Map<String, Object> config() {
        Map<String, Object> sources = new LinkedHashMap<>();
        for (Map.Entry<String, String> s : SOURCES.entrySet()) sources.put(s.getKey(), Map.of("label", s.getValue(), "on", on(s.getKey()), "server", SERVER.contains(s.getKey())));
        Map<String, Object> words = new LinkedHashMap<>();
        for (Map<String, Object> w : wordRows()) words.put((String) w.get("page"), w.get("words"));
        return Map.of("sources", sources, "recent", recentOn(), "words", words);
    }

    // ---------------- searching the server's sources ----------------

    /** The server's sources that are on, each with up to five matches the person may see. */
    public Map<String, Object> search(User u, String q) {
        String t = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        List<Object> groups = new ArrayList<>();
        if (t.length() < 2 || t.length() > 100) return Map.of("groups", groups);
        for (String s : SOURCES.keySet()) {
            if (!SERVER.contains(s) || !on(s)) continue;
            List<Map<String, Object>> items;
            try { items = find(u, s, t); }
            catch (OoaException e) {
                if ("CR.FORBIDDEN".equals(e.code()) || "CR.FEATURE_OFF".equals(e.code()) || "CR.NOT_FOUND".equals(e.code())) continue;   // not this person's page
                throw e;
            }
            if (!items.isEmpty()) groups.add(Map.of("source", s, "label", SOURCES.get(s), "items", items));
        }
        return Map.of("groups", groups);
    }

    private static boolean has(Object v, String t) { return v != null && String.valueOf(v).toLowerCase(Locale.ROOT).contains(t); }
    private static String nameOf(String path) { String n = path.substring(path.lastIndexOf('/') + 1); return n.replaceFirst("\\.flow\\.json$", ""); }
    private static String folderOf(String path) { int i = path.lastIndexOf('/'); return i < 0 ? "" : path.substring(0, i); }
    private static String enc(String s) { return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20"); }
    private static Map<String, Object> item(String ref, String label, String detail, String open) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ref", ref); m.put("label", label); m.put("detail", detail == null ? "" : detail); m.put("open", open);
        return m;
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> find(User u, String source, String t) {
        List<Map<String, Object>> out = new ArrayList<>();
        switch (source) {
            case "agents" -> {
                for (Map<String, Object> a : ctx.listAgents(u)) {
                    String path = String.valueOf(a.get("path"));
                    if (!path.endsWith(".flow.json") || !has(nameOf(path), t) && !has(path, t)) continue;
                    out.add(item(path, nameOf(path), folderOf(path), "#/automation?q=" + enc(nameOf(path))));
                    if (out.size() == PER_SOURCE) break;
                }
            }
            case "runs" -> {
                for (Map<String, Object> r : ctx.visible(u, "runs")) {
                    String id = String.valueOf(r.get("id")), path = String.valueOf(r.get("bot_path"));
                    if (!id.toLowerCase(Locale.ROOT).startsWith(t) && !has(nameOf(path), t)) continue;
                    if (!ctx.mayView(u, path)) continue;   // runs of agents in folders the person cannot see stay hidden
                    out.add(item(id, nameOf(path), r.get("status") + " · " + r.get("created"), "#/activity?run=" + enc(id)));
                    if (out.size() == PER_SOURCE) break;
                }
            }
            case "schedules" -> {
                for (Map<String, Object> s : ctx.visible(u, "schedules")) {
                    String path = String.valueOf(s.get("bot_path"));
                    if (!has(s.get("name"), t) && !has(nameOf(path), t)) continue;
                    if (!ctx.mayView(u, path)) continue;
                    out.add(item(String.valueOf(s.get("id")), String.valueOf(s.get("name")), nameOf(path), "#/schedules?q=" + enc(String.valueOf(s.get("name")))));
                    if (out.size() == PER_SOURCE) break;
                }
            }
            case "queues" -> {
                for (Map<String, Object> q : ctx.visible(u, "queues")) {
                    if (!has(q.get("name"), t) && !has(q.get("description"), t)) continue;
                    out.add(item(String.valueOf(q.get("id")), String.valueOf(q.get("name")), q.get("description") == null ? "" : String.valueOf(q.get("description")),
                        "#/queues?q=" + enc(String.valueOf(q.get("name")))));
                    if (out.size() == PER_SOURCE) break;
                }
            }
            case "users" -> {
                for (Map<String, Object> p : ctx.visible(u, "users")) {
                    if (!has(p.get("username"), t) && !has(p.get("display_name"), t) && !has(p.get("email"), t)) continue;
                    String name = String.valueOf(p.get("username"));
                    out.add(item(name, p.get("display_name") == null ? name : String.valueOf(p.get("display_name")), name, "#/users?q=" + enc(name)));
                    if (out.size() == PER_SOURCE) break;
                }
            }
            case "runners" -> {
                for (Map<String, Object> d : ctx.visible(u, "runners")) {
                    if (!has(d.get("name"), t) && !has(d.get("hostname"), t)) continue;
                    out.add(item(String.valueOf(d.get("id")), String.valueOf(d.get("name")), d.get("hostname") == null ? "" : String.valueOf(d.get("hostname")),
                        "#/devices?q=" + enc(String.valueOf(d.get("name")))));
                    if (out.size() == PER_SOURCE) break;
                }
            }
            case "credentials" -> {
                // names only: never an attribute's value
                Set<String> seen = new HashSet<>();
                outer:
                for (Map<String, Object> l : ctx.visible(u, "lockers"))
                    for (Object c : (List<Object>) l.getOrDefault("credentials", List.of())) {
                        String name = String.valueOf(((Map<String, Object>) c).get("name")), locker = String.valueOf(l.get("name"));
                        if (!has(name, t) || !seen.add(locker + "/" + name)) continue;
                        out.add(item(locker + "/" + name, name, "in " + locker, "#/credentials?q=" + enc(name)));
                        if (out.size() == PER_SOURCE) break outer;
                    }
            }
            case "commands" -> {
                outer:
                for (Map<String, Object> m : ctx.visible(u, "commands"))
                    for (Object a : (List<Object>) m.getOrDefault("actions", List.of())) {
                        Map<String, Object> am = (Map<String, Object>) a;
                        String name = String.valueOf(am.getOrDefault("name", am.get("id"))), toolkit = String.valueOf(m.getOrDefault("name", m.get("id")));
                        if (!has(name, t) && !has(toolkit + " " + name, t)) continue;
                        // a command opens its page in the docs (the console makes the link from the key)
                        out.add(item(m.get("id") + "/" + am.get("id"), name, toolkit, "doc:command:" + m.get("id") + "." + am.get("id")));
                        if (out.size() == PER_SOURCE) break outer;
                    }
            }
            default -> throw ModuleContext.notFound("The search source " + source);
        }
        return out;
    }

    // ---------------- recent items ----------------

    static final Pattern KIND = Pattern.compile("[a-z_]{1,30}");

    /** The person's last 8 items opened from search, newest first (none while recent items are off). */
    public Map<String, Object> recent(User u) {
        if (!recentOn()) return Map.of("on", false, "items", List.of());
        List<Map<String, Object>> rows = ctx.db().query("SELECT kind, ref, label, detail, target, opened FROM search_recent WHERE username = ? ORDER BY opened DESC LIMIT 8", u.username());
        List<Object> items = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = item((String) r.get("ref"), (String) r.get("label"), (String) r.get("detail"), (String) r.get("target"));
            m.put("source", r.get("kind"));
            items.add(m);
        }
        return Map.of("on", true, "items", items);
    }

    /** Keeps an item the person opened from search (only console places and doc keys; nothing that runs). */
    public Map<String, Object> remember(User u, Map<String, Object> body) {
        if (!recentOn()) return Map.of("ok", false);
        String kind = str(body.get("source"), 30), ref = str(body.get("ref"), 400), label = str(body.get("label"), 200),
            detail = str(body.get("detail"), 200), open = str(body.get("open"), 600);
        if (!SOURCES.containsKey(kind) || !KIND.matcher(kind).matches()) throw new OoaException("CR.BAD_INPUT", "Unknown search source", "Sources: " + String.join(", ", SOURCES.keySet()));
        if (ref.isEmpty() || label.isEmpty()) throw new OoaException("CR.BAD_INPUT", "A recent item needs its reference and its name", "Send ref and label.");
        if (!(open.startsWith("#/") || open.startsWith("doc:")) || open.contains("javascript:"))
            throw new OoaException("CR.BAD_INPUT", "A recent item opens a console page or a docs key", "Send open as #/<page>... or doc:<key>.");
        ctx.db().update("DELETE FROM search_recent WHERE username = ? AND kind = ? AND ref = ?", u.username(), kind, ref);
        ctx.db().update("INSERT INTO search_recent (username, kind, ref, label, detail, target, opened) VALUES (?,?,?,?,?,?,?)",
            u.username(), kind, ref, label, detail, open, ControlRoom.now());
        // at most 50 kept per person
        List<Map<String, Object>> old = ctx.db().query("SELECT kind, ref FROM search_recent WHERE username = ? ORDER BY opened DESC LIMIT 1000 OFFSET 50", u.username());
        for (Map<String, Object> r : old) ctx.db().update("DELETE FROM search_recent WHERE username = ? AND kind = ? AND ref = ?", u.username(), r.get("kind"), r.get("ref"));
        return Map.of("ok", true);
    }

    /** Clears the person's recent items. */
    public Map<String, Object> forget(User u) {
        int n = ctx.db().update("DELETE FROM search_recent WHERE username = ?", u.username());
        return Map.of("removed", n);
    }

    void forgetOld() {
        if (!recentOn()) { ctx.db().update("DELETE FROM search_recent"); return; }
        int days = Math.max(1, Math.min(365, ctx.intSetting("search_recent_days") == 0 ? 30 : ctx.intSetting("search_recent_days")));
        ctx.db().update("DELETE FROM search_recent WHERE opened < ?", Instant.now().minus(Duration.ofDays(days)));
    }

    private static String str(Object v, int max) {
        String s = v == null ? "" : String.valueOf(v).trim();
        return s.length() > max ? s.substring(0, max) : s;
    }

    // ---------------- other words per page ----------------

    List<Map<String, Object>> wordRows() {
        Map<String, Map<String, Object>> out = new TreeMap<>();
        for (Map.Entry<String, String> e : DEFAULT_WORDS.entrySet()) out.put(e.getKey(), new LinkedHashMap<>(Map.of("page", e.getKey(), "words", e.getValue(), "changed", false)));
        for (Map<String, Object> r : ctx.db().query("SELECT page, words FROM search_words"))
            out.put((String) r.get("page"), new LinkedHashMap<>(Map.of("page", r.get("page"), "words", r.get("words"), "changed", true)));
        return new ArrayList<>(out.values());
    }

    /** The other words per page: the defaults with what administrators changed. */
    public Map<String, Object> words() { return Map.of("words", wordRows(), "defaults", DEFAULT_WORDS); }

    /** Sets a page's other words (comma-separated); empty puts back the default. Administrators of settings only. */
    public Map<String, Object> setWords(User u, Map<String, Object> body, String ip) {
        ctx.require(u, "settings.manage", "change search words");
        String page = str(body.get("page"), 60);
        if (!PAGE.matcher(page).matches()) throw new OoaException("CR.BAD_INPUT", "Name the page by its id, for example activity", "Page ids are the last part of a page's address: #/<id>.");
        String raw = body.get("words") == null ? "" : String.valueOf(body.get("words"));
        List<String> list = new ArrayList<>();
        for (String w : raw.split(",")) { String x = w.trim().replaceAll("\\s+", " "); if (!x.isEmpty() && x.length() <= 40 && !list.contains(x)) list.add(x); }
        String words = String.join(", ", list);
        if (words.length() > 1000) throw new OoaException("CR.BAD_INPUT", "Too many words for one page", "Keep them under 1,000 characters.");
        ctx.db().update("DELETE FROM search_words WHERE page = ?", page);
        if (!words.isEmpty()) ctx.db().update("INSERT INTO search_words (page, words, updated, updated_by) VALUES (?,?,?,?)", page, words, ControlRoom.now(), u.username());
        ctx.audit(u.username(), "search.words", "search_words", page, Map.of("words", words), "ok", ip);
        return words();
    }
}
