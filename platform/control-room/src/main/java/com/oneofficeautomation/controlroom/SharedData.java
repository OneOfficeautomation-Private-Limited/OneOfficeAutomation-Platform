package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Manage review 22 Dec 2026: app connections (CN4, CN5, CN9, CN10, SD4, SD5) and shared values (SD2-SD5, SD7, SD9).
 * <ul>
 * <li>App connections: headers as name and value, a header's value may come from the vault ("headers.Name" among the
 * connection's vault references), header values hidden from people who may not change connections; a test before
 * or after saving (vault references readable by the tester, the address answers) and its last result; when a run last
 * used it; where agents use it before a delete; earlier versions with restore; a paged list.</li>
 * <li>Shared values: create and update kept apart (a name is unique in any case); a type change that drops team or
 * personal values says how many and needs a confirmation; a description; the same size limit as team and personal
 * values; where agents use one before a delete (and not found when missing); earlier versions with restore; a paged
 * list with team values on demand; CSV export and import with a preview.</li>
 * </ul>
 */
public final class SharedData {
    /** The largest shared value (characters of JSON), as for team and personal values. */
    static final int MAX_VALUE = 100_000;
    static final Pattern HEADER = Pattern.compile("^[A-Za-z0-9!#$%&'*+.^_`|~-]{1,100}$");
    static final String HIDDEN = "••••••";
    static final List<String> ADDRESS_INPUTS = List.of("base_url", "instance_url", "url", "server_url", "endpoint");

    private final ControlRoom cr;
    private final Db db;
    private final ItemVersions versions;

    SharedData(ControlRoom cr) { this.cr = cr; this.db = cr.db; this.versions = new ItemVersions(cr.db); }

    // ======================================================================== app connections

    /** Every connection the person may see; header values only for those who may change connections (CN5). */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> connections(User by) {
        cr.require(by, "globals.view", "view saved connections");
        boolean manage = cr.can(by, "globals.manage");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> c : db.query("SELECT * FROM connections ORDER BY name")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", c.get("name")); m.put("package", c.get("package")); m.put("description", c.get("description"));
            Map<String, Object> values = JsonLite.parse((String) c.get("json_values")) instanceof Map<?, ?> v ? new LinkedHashMap<>((Map<String, Object>) v) : new LinkedHashMap<>();
            if (!manage && values.get("headers") instanceof Map<?, ?> h) {
                Map<String, Object> hidden = new LinkedHashMap<>();
                for (Object k : h.keySet()) hidden.put(String.valueOf(k), HIDDEN);
                values.put("headers", hidden);
                m.put("headers_hidden", true);
            }
            m.put("values", values);
            m.put("credentials", JsonLite.parse((String) c.get("json_credentials")));
            m.put("updated", c.get("updated")); m.put("updated_by", c.get("updated_by"));
            m.put("last_used", c.get("last_used"));
            m.put("last_test", c.get("last_test"));
            m.put("last_test_ok", c.get("last_test_ok"));
            m.put("last_test_message", c.get("last_test_message"));
            out.add(m);
        }
        return out;
    }

    private static final Map<String, java.util.function.Function<Map<String, Object>, String>> CONNECTION_SORT = Map.of(
            "name", c -> String.valueOf(c.get("name")).toLowerCase(Locale.ROOT),
            "package", c -> String.valueOf(c.get("package")),
            "updated", c -> c.get("updated") == null ? "" : String.valueOf(c.get("updated")),
            "used", c -> c.get("last_used") == null ? "" : String.valueOf(c.get("last_used")));

    /** CN9: the list searched (q), filtered by toolkit (package, a comma list), sorted (name, package, updated, used; "-" first for descending) and paged. */
    public Map<String, Object> connectionsPage(User by, Map<String, String> q) {
        List<Map<String, Object>> all = connections(by);
        String text = q.getOrDefault("q", "").strip().toLowerCase(Locale.ROOT);
        Set<String> pkg = new HashSet<>(ControlRoom.csv(q.get("package")));
        List<Map<String, Object>> f = new ArrayList<>();
        for (Map<String, Object> c : all) {
            if (!text.isEmpty() && !(c.get("name") + " " + Objects.toString(c.get("description"), "") + " " + c.get("package")).toLowerCase(Locale.ROOT).contains(text)) continue;
            if (!pkg.isEmpty() && !pkg.contains(String.valueOf(c.get("package")))) continue;
            f.add(c);
        }
        sort(f, q.getOrDefault("sort", ""), CONNECTION_SORT);
        Map<String, Object> out = new LinkedHashMap<>(ControlRoom.page("connections", f, q));
        out.put("all", all.size());
        out.put("facets", Map.of("packages", all.stream().map(c -> String.valueOf(c.get("package"))).distinct().sorted().toList()));
        return out;
    }

    private static void sort(List<Map<String, Object>> rows, String sort, Map<String, java.util.function.Function<Map<String, Object>, String>> keys) {
        boolean desc = sort.startsWith("-");
        var key = keys.getOrDefault(desc ? sort.substring(1) : sort, keys.get("name"));
        Comparator<Map<String, Object>> c = Comparator.comparing(key);
        rows.sort((desc ? c.reversed() : c).thenComparing(r -> String.valueOf(r.get("name")).toLowerCase(Locale.ROOT)));
    }

    /** A connection's state as its versions keep it. */
    private Map<String, Object> connectionSnapshot(String name) {
        Map<String, Object> c = db.one("SELECT package, description, json_values, json_credentials FROM connections WHERE name = ?", name);
        if (c == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("package", c.get("package")); m.put("description", c.get("description"));
        m.put("values", JsonLite.parse((String) c.get("json_values"))); m.put("credentials", JsonLite.parse((String) c.get("json_credentials")));
        return m;
    }

    /**
     * Creates (body create: true refuses a name that is taken, in any case) or replaces a saved connection. Settings are
     * text, numbers or true/false; a web connection's headers are name to text (CN4); secrets, and secret header values
     * ("headers.Name"), are vault references (CN5).
     */
    @SuppressWarnings("unchecked")
    public void saveConnection(User by, String name, Map<String, Object> body, String ip) {
        cr.require(by, "globals.manage", "manage saved connections");
        if (name == null || !name.matches("^[" + com.oneofficeautomation.controlroom.repository.RepoNames.LETTERS + "][" + com.oneofficeautomation.controlroom.repository.RepoNames.LETTERS + " _.-]{0,79}$"))
            throw new OoaException("CR.BAD_INPUT", "Connection names use letters, digits, spaces, _ . and - (up to 80)", "Example: ServiceNow production.");
        String pkg = body.get("package") instanceof String s ? s.strip() : "";
        if (!pkg.matches("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$")) throw new OoaException("CR.BAD_INPUT", "Choose the toolkit the connection is for", "Example: ooa.servicenow.");
        Map<String, Object> values = body.get("values") instanceof Map<?, ?> v ? new LinkedHashMap<>((Map<String, Object>) v) : new LinkedHashMap<>();
        Map<String, Object> creds = body.get("credentials") instanceof Map<?, ?> v ? (Map<String, Object>) v : Map.of();
        Map<String, Object> before = connectionSnapshot(name);
        for (var e : new ArrayList<>(values.entrySet())) {
            if (e.getKey().equals("headers")) { values.put("headers", headers(e.getValue(), before)); continue; }
            if (e.getValue() instanceof Map || e.getValue() instanceof List) throw new OoaException("CR.BAD_INPUT", "Setting '" + e.getKey() + "' must be text, a number or true/false", "Give the setting as one value.");
        }
        for (var e : creds.entrySet()) {
            if (!(e.getValue() instanceof String ref) || !ref.matches("^[^/]{1,120}/[^/]{1,120}/[^/]{1,120}$"))
                throw new OoaException("CR.BAD_INPUT", "Credential '" + e.getKey() + "' must be a vault reference folder/credential/attribute", "Pick it from Credential vault.");
            if (e.getKey().startsWith("headers.") && !HEADER.matcher(e.getKey().substring(8)).matches())
                throw new OoaException("CR.BAD_INPUT", "'" + e.getKey().substring(8) + "' is not a header name", "Use letters, digits and - (for example X-Api-Key).");
        }
        boolean create = Boolean.TRUE.equals(body.get("create"));
        for (Map<String, Object> o : db.query("SELECT name FROM connections"))
            if (String.valueOf(o.get("name")).equalsIgnoreCase(name) && (create || !o.get("name").equals(name)))
                throw new OoaException("CR.CONFLICT", "A connection is already called '" + o.get("name") + "'", "Choose another name, or open the one that has it.");
        String desc = body.get("description") instanceof String d ? d.strip() : null;
        if (desc != null && desc.length() > 500) throw new OoaException("CR.BAD_INPUT", "The description is up to 500 characters", "Shorten the description.");
        // as for model connections and outside tools: who names a secret, or sends it to another address, must use its vault folder
        Map<?, ?> oldCreds = before != null && before.get("credentials") instanceof Map<?, ?> m ? m : Map.of(), oldValues = before != null && before.get("values") instanceof Map<?, ?> m ? m : Map.of();
        boolean moved = ADDRESS_INPUTS.stream().anyMatch(k -> !Objects.equals(oldValues.get(k), values.get(k)));
        for (var e : creds.entrySet())
            if (moved || !Objects.equals(oldCreds.get(e.getKey()), e.getValue())) cr.connectionRules.requireKeyUse(by, (String) e.getValue(), name);
        String jv = JsonLite.write(values), jc = JsonLite.write(creds);
        if (jv.length() > MAX_VALUE || jc.length() > MAX_VALUE) throw new OoaException("CR.TOO_LARGE", "A connection's settings are at most 100000 characters", "Keep fewer or shorter settings.");
        db.tx(() -> {
            if (db.update("UPDATE connections SET package = ?, description = ?, json_values = ?, json_credentials = ?, updated = ?, updated_by = ? WHERE name = ?",
                    pkg, desc, jv, jc, ControlRoom.now(), by.username(), name) == 0)
                db.update("INSERT INTO connections (name, package, description, json_values, json_credentials, updated, updated_by) VALUES (?,?,?,?,?,?,?)",
                        name, pkg, desc, jv, jc, ControlRoom.now(), by.username());
            versions.keep("connection", name, before, connectionSnapshot(name), before == null ? "create" : "update", by.username());
            return null;
        });
        cr.audit.record(by.username(), "connection.save", "connection", name, Map.of("package", pkg), "ok", ip);
    }

    /** CN4: headers as name to text; a value sent back hidden keeps the stored one. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> headers(Object raw, Map<String, Object> before) {
        if (raw == null) return new LinkedHashMap<>();
        if (!(raw instanceof Map<?, ?> h)) throw new OoaException("CR.BAD_INPUT", "Headers are a list of names and values", "Give each header a name and a value.");
        Map<String, Object> old = before != null && before.get("values") instanceof Map<?, ?> v && v.get("headers") instanceof Map<?, ?> oh ? (Map<String, Object>) oh : Map.of();
        Map<String, Object> out = new LinkedHashMap<>();
        for (var e : h.entrySet()) {
            String n = String.valueOf(e.getKey()).strip();
            Object v = e.getValue();
            if (!HEADER.matcher(n).matches()) throw new OoaException("CR.BAD_INPUT", "'" + n + "' is not a header name", "Use letters, digits and - (for example X-Team).");
            if (v instanceof Map || v instanceof List || v == null) throw new OoaException("CR.BAD_INPUT", "The header " + n + " needs a text value", "Give the header's value as text, or take it from the vault.");
            if (HIDDEN.equals(v) && old.containsKey(n)) v = old.get(n);
            if (String.valueOf(v).contains("[object Object]")) throw new OoaException("CR.BAD_INPUT", "The header " + n + " has no real value", "Type the header's value again.");
            out.put(n, v);
        }
        return out;
    }

    /** SD4: deleting refuses a missing connection and one agents use (listed). */
    public void deleteConnection(User by, String name, String ip) {
        cr.require(by, "globals.manage", "manage saved connections");
        Map<String, Object> before = connectionSnapshot(name);
        if (before == null) throw new OoaException("CR.NOT_FOUND", "No saved connection '" + name + "'", "Check the connection's name in Manage > Connections.");
        List<String> agents = connectionUsers(name);
        if (!agents.isEmpty())
            throw inUse("The connection " + name + " is used", AgentRefs.seen(cr, by, agents), "Choose another connection on those agents' steps first.");
        db.tx(() -> {
            db.update("DELETE FROM connections WHERE name = ?", name);
            versions.keep("connection", name, before, before, "delete", by.username());
            return null;
        });
        cr.audit.record(by.username(), "connection.delete", "connection", name, null, "ok", ip);
    }

    /** The refusal to delete a thing agents use: those the person may see by name, the others counted. */
    private static OoaException inUse(String what, AgentRefs.Seen s, String fix) {
        return new OoaException("CR.IN_USE", what + " by " + s.total() + " agent" + (s.total() == 1 ? "" : "s") + ": " + s.words(AgentRefs.MAX), fix, false, Map.of("used_by", s.agents(), "hidden", s.hidden()));
    }

    List<String> connectionUsers(String name) { return AgentRefs.agentsUsing(db, name, AgentRefs.named("connection", name)); }

    /** SD4: the agents that use a connection, for the delete prompt. */
    public Map<String, Object> connectionUsedBy(User by, String name) {
        cr.require(by, "globals.view", "view saved connections");
        return AgentRefs.seen(cr, by, connectionUsers(name)).toMap();
    }

    /**
     * CN10: tries a connection, saved (name) or as typed in the dialog (body): each vault reference must be one the
     * tester may use and must exist, and an address setting must answer. The saved connection keeps the result.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> testConnection(User by, String name, Map<String, Object> body, String ip) {
        cr.require(by, "globals.manage", "test saved connections");
        Map<String, Object> c = body != null && body.get("package") != null ? body : connectionSnapshot(name);
        if (c == null) throw new OoaException("CR.NOT_FOUND", "No saved connection '" + name + "'", "Check the connection's name in Manage > Connections.");
        List<Map<String, Object>> checks = new ArrayList<>();
        Map<String, Object> creds = c.get("credentials") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        for (var e : creds.entrySet()) checks.add(checkReference(by, e.getKey(), String.valueOf(e.getValue())));
        Map<String, Object> values = c.get("values") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        for (String k : ADDRESS_INPUTS)
            if (values.get(k) instanceof String u && u.matches("(?i)https?://\\S+")) checks.add(checkAddress(k, u));
        boolean ok = checks.stream().allMatch(x -> Boolean.TRUE.equals(x.get("ok")));
        String summary = checks.isEmpty() ? "Nothing to try: the connection has no vault references and no address"
                : checks.stream().filter(x -> !Boolean.TRUE.equals(x.get("ok"))).map(x -> String.valueOf(x.get("message"))).findFirst().orElse("Every check passed");
        if (name != null && db.one("SELECT name FROM connections WHERE name = ?", name) != null)
            db.update("UPDATE connections SET last_test = ?, last_test_ok = ?, last_test_message = ? WHERE name = ?", ControlRoom.now(), ok, summary.length() > 500 ? summary.substring(0, 500) : summary, name);
        cr.audit.record(by.username(), "connection.test", "saved_connection", name == null ? String.valueOf(body == null ? "" : body.getOrDefault("name", "")) : name,
                Map.of("ok", ok), ok ? "ok" : "failed", ip);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", ok);
        out.put("message", summary);
        out.put("checks", checks);
        return out;
    }

    private Map<String, Object> checkReference(User by, String input, String ref) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("what", input);
        String[] p = ref.split("/");
        Map<String, Object> l = p.length == 3 ? db.one("SELECT * FROM lockers WHERE name = ?", p[0]) : null;
        if (l == null) return fail(out, "There is no vault folder '" + (p.length > 0 ? p[0] : ref) + "' (" + input + ")");
        if (!cr.consumes(by.username(), by.role(), l)) return fail(out, "You do not use the vault folder " + p[0] + " (" + input + ")");
        if (l.get("external") == null && db.one("SELECT name FROM credentials WHERE locker = ? AND name = ? AND attribute = ?", p[0], p[1], p[2]) == null
                && db.one("SELECT name FROM credential_meta WHERE locker = ? AND name = ?", p[0], p[1]) == null)
            return fail(out, "The vault has no " + ref + " (" + input + ")");
        out.put("ok", true);
        out.put("message", input + ": " + ref + " found");
        return out;
    }

    private Map<String, Object> checkAddress(String input, String url) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("what", input);
        try {
            NetGuard.check(cr, url, "The connection's address");
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NEVER).build();
            HttpResponse<Void> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).method("HEAD", HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.discarding());
            out.put("ok", true);
            out.put("status", r.statusCode());
            out.put("message", input + " answers (HTTP " + r.statusCode() + ")");
        } catch (OoaException e) {
            return fail(out, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return fail(out, input + " did not answer");
        } catch (Exception e) {
            return fail(out, input + " did not answer: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
        return out;
    }

    private static Map<String, Object> fail(Map<String, Object> out, String message) { out.put("ok", false); out.put("message", message); return out; }

    /** CN10: runs given a job that names connections on its steps mark them used. */
    static final Pattern CONNECTION_REF = Pattern.compile("\"connection\"\\s*:\\s*\"([^\"]{1,80})\"");

    void markUsed(Object... flows) {
        Set<String> names = new TreeSet<>();
        for (Object f : flows) {
            if (f == null) continue;
            Matcher m = CONNECTION_REF.matcher(JsonLite.write(f));
            while (m.find() && names.size() < 50) names.add(m.group(1));
        }
        for (String n : names)
            try { db.update("UPDATE connections SET last_used = ? WHERE name = ?", ControlRoom.now(), n); } catch (RuntimeException ignored) { /* never fails the run */ }
    }

    // ======================================================================== versions (SD5)

    /** The kinds with versions here: connection (app connections) and global (shared values). */
    public List<Map<String, Object>> history(User by, String kind, String name) {
        cr.require(by, "globals.manage", "see earlier versions");
        return versions.list(checkKind(kind), name);
    }

    @SuppressWarnings("unchecked")
    public void restore(User by, String kind, String name, String versionId, boolean confirmDrop, String ip) {
        cr.require(by, "globals.manage", "restore earlier versions");
        Map<String, Object> v = versions.get(checkKind(kind), name, versionId);
        Map<String, Object> value = v.get("value") instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m) : null;
        if (value == null) throw new OoaException("CR.BAD_INPUT", "That version has no value to restore", "Choose another version.");
        if (kind.equals("connection")) saveConnection(by, name, value, ip);
        else setGlobal(by, name, value.get("value"), (Boolean) value.get("changeable"), (String) value.get("type"),
                value.get("description") == null ? "" : String.valueOf(value.get("description")), confirmDrop, "upsert", ip);
        cr.audit.record(by.username(), kind + ".restore", kind, name, Map.of("version", versionId, "from", String.valueOf(v.get("changed"))), "ok", ip);
    }

    private static String checkKind(String kind) {
        if (!"connection".equals(kind) && !"global".equals(kind)) throw new OoaException("CR.BAD_INPUT", "Versions are kept for connections and shared values", "Ask for connection or global.");
        return kind;
    }

    // ======================================================================== shared values

    private Map<String, Object> globalSnapshot(String name) {
        Map<String, Object> g = db.one("SELECT json_value, value_type, changeable, description FROM global_values WHERE name = ?", name);
        if (g == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("value", JsonLite.parse((String) g.get("json_value")));
        m.put("type", g.get("value_type") == null ? "any" : g.get("value_type"));
        m.put("changeable", Boolean.TRUE.equals(g.get("changeable")));
        m.put("description", g.get("description"));
        return m;
    }

    /**
     * SD3: the team and personal values a change would remove ({personal or team, json}): those that do not fit a new
     * type, and every personal value once people may not set their own. Refused with their number unless confirmed.
     */
    private List<String[]> checkDrop(String name, Map<String, Object> before, String type, Boolean changeable, boolean confirmed) {
        List<String[]> drop = new ArrayList<>();
        if (before == null) return drop;
        boolean retyped = type != null && !type.equals(before.get("type")), closed = Boolean.FALSE.equals(changeable);
        if (retyped || closed)
            for (String[] sql : new String[][]{
                    {"SELECT json_value FROM user_global_values WHERE name = ?", "personal"},
                    {"SELECT json_value FROM team_global_values WHERE name = ?", "team"}})
                for (Map<String, Object> v : db.query(sql[0], name)) {
                    String json = (String) v.get("json_value");
                    if (closed && sql[1].equals("personal")) { drop.add(new String[]{sql[1], json}); continue; }
                    if (retyped) try { ControlRoom.typedGlobal(name, type, JsonLite.parse(json)); }
                    catch (OoaException misfit) { drop.add(new String[]{sql[1], json}); }
                }
        if (drop.isEmpty() || confirmed) return drop;
        long personal = drop.stream().filter(d -> d[0].equals("personal")).count(), team = drop.size() - personal;
        String counts = (team > 0 ? team + " team value" + (team == 1 ? "" : "s") : "") + (team > 0 && personal > 0 ? " and " : "") + (personal > 0 ? personal + " personal value" + (personal == 1 ? "" : "s") : "");
        throw new OoaException("CR.CONFIRM", closed && personal > 0 ? (retyped ? "Changing " + name + " to " + type + " and not" : "Not") + " letting people set their own value of " + name + " removes " + counts
                : "Changing " + name + " to " + type + " removes " + counts + " that do not fit",
                "Confirm to remove them, or keep the value as it was.", false, Map.of("team_values", team, "personal_values", personal));
    }

    /** A shared value is created or changed with a value: leaving it out would store nothing over it. */
    static void requireValue(Map<String, Object> body) {
        if (body.get("value") == null) throw new OoaException("CR.BAD_INPUT", "The shared value needs a value", "Send value: text, a number, true or false, a list or a record.");
    }

    /**
     * Sets a shared value. mode create refuses a name taken in any case (SD2); update refuses a missing one; upsert (the
     * API's PUT) creates or changes but refuses a name taken in another case (SD9). A type change that drops team or
     * personal values is refused unless confirmDrop (SD3), saying how many. description null keeps the one there.
     */
    public void setGlobal(User by, String name, Object value, Boolean changeable, String type, String description, boolean confirmDrop, String mode, String ip) {
        cr.require(by, "globals.manage", "manage shared values");
        if (name == null || !name.matches("^[A-Za-z_][A-Za-z0-9_]{0,79}$")) throw new OoaException("CR.BAD_INPUT", "Shared value names use letters, digits and _ (not starting with a digit)", "For example reports_folder.");
        if (type != null && !ControlRoom.GLOBAL_TYPES.contains(type)) throw new OoaException("CR.BAD_INPUT", "The type is one of " + ControlRoom.GLOBAL_TYPES, "Choose one of the types.");
        if (description != null && description.strip().length() > 500) throw new OoaException("CR.BAD_INPUT", "The description is up to 500 characters", "Shorten the description.");
        Map<String, Object> before = globalSnapshot(name);
        for (Map<String, Object> o : db.query("SELECT name FROM global_values"))
            if (String.valueOf(o.get("name")).equalsIgnoreCase(name) && ("create".equals(mode) || !o.get("name").equals(name)))
                throw new OoaException("CR.CONFLICT", "A shared value is already called '" + o.get("name") + "'", "Choose another name, or open the one that has it.");
        if ("update".equals(mode) && before == null) throw ControlRoom.notFound("Shared value " + name);
        String effective = type != null ? type : before == null ? "any" : (String) before.get("type");
        String json = JsonLite.write(ControlRoom.typedGlobal(name, effective, value));
        if (json.length() > MAX_VALUE) throw new OoaException("CR.TOO_LARGE", "A shared value is at most 100000 characters", "Keep shared values under 100,000 characters; put larger data in a file in the repository instead.");
        List<String[]> drop = checkDrop(name, before, type, changeable, confirmDrop);
        long personal = drop.stream().filter(d -> d[0].equals("personal")).count(), team = drop.size() - personal;
        db.tx(() -> {
            if (db.update("UPDATE global_values SET json_value = ?, updated = ?, updated_by = ? WHERE name = ?", json, ControlRoom.now(), by.username(), name) == 0)
                db.update("INSERT INTO global_values (name, json_value, updated, updated_by) VALUES (?,?,?,?)", name, json, ControlRoom.now(), by.username());
            if (type != null) db.update("UPDATE global_values SET value_type = ? WHERE name = ?", type, name);
            if (description != null) db.update("UPDATE global_values SET description = ? WHERE name = ?", description.strip().isEmpty() ? null : description.strip(), name);
            for (String[] d : drop)
                db.update(d[0].equals("personal") ? "DELETE FROM user_global_values WHERE name = ? AND json_value = ?" : "DELETE FROM team_global_values WHERE name = ? AND json_value = ?", name, d[1]);
            if (changeable != null) {
                db.update("UPDATE global_values SET changeable = ? WHERE name = ?", changeable, name);
                if (!changeable) db.update("DELETE FROM user_global_values WHERE name = ?", name);
            }
            versions.keep("global", name, before, globalSnapshot(name), before == null ? "create" : "update", by.username());
            return null;
        });
        Map<String, Object> details = new LinkedHashMap<>();
        if (changeable != null) details.put("changeable", changeable);
        if (type != null) details.put("type", type);
        if (!drop.isEmpty()) { details.put("team_values_removed", team); details.put("personal_values_removed", personal); }
        // SD5: the audit keeps what the value was and is (short values only)
        String was = before == null ? null : JsonLite.write(before.get("value"));
        if (was != null && was.length() <= 500) details.put("was", was);
        if (json.length() <= 500) details.put("now", json);
        cr.audit.record(by.username(), before == null ? "global.create" : "global.set", "global", name, details.isEmpty() ? null : details, "ok", ip);
    }

    /** SD4: deleting refuses a missing value and one agents read (listed). */
    public void deleteGlobal(User by, String name, String ip) {
        cr.require(by, "globals.manage", "manage shared values");
        Map<String, Object> before = globalSnapshot(name);
        if (before == null) throw ControlRoom.notFound("Shared value " + name);
        List<String> agents = globalUsers(name);
        if (!agents.isEmpty())
            throw inUse("$global." + name + " is read", AgentRefs.seen(cr, by, agents), "Take it out of those agents first.");
        db.tx(() -> {
            db.update("DELETE FROM user_global_values WHERE name = ?", name);
            db.update("DELETE FROM team_global_values WHERE name = ?", name);
            db.update("DELETE FROM global_values WHERE name = ?", name);
            versions.keep("global", name, before, before, "delete", by.username());
            return null;
        });
        String was = JsonLite.write(before.get("value"));
        cr.audit.record(by.username(), "global.delete", "global", name, was.length() <= 500 ? Map.of("was", was) : null, "ok", ip);
    }

    List<String> globalUsers(String name) { return AgentRefs.agentsUsing(db, "global." + name, AgentRefs.sharedValue(name)); }

    public Map<String, Object> globalUsedBy(User by, String name) {
        cr.require(by, "globals.view", "view shared values");
        return AgentRefs.seen(cr, by, globalUsers(name)).toMap();
    }

    /** SD9: a shared value's team values, asked for when its dialog opens. */
    public List<Map<String, Object>> teamValues(User by, String name) {
        cr.require(by, "globals.view", "view shared values");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> v : db.query("SELECT v.team_id, t.name AS team_name, v.json_value FROM team_global_values v JOIN teams t ON t.id = v.team_id WHERE v.name = ? ORDER BY t.name", name))
            out.add(Map.of("team_id", v.get("team_id"), "team_name", v.get("team_name"), "value", JsonLite.parse((String) v.get("json_value"))));
        return out;
    }

    private static final Map<String, java.util.function.Function<Map<String, Object>, String>> GLOBAL_SORT = Map.of(
            "name", g -> String.valueOf(g.get("name")).toLowerCase(Locale.ROOT),
            "type", g -> String.valueOf(g.get("type")),
            "updated", g -> g.get("updated") == null ? "" : String.valueOf(g.get("updated")));

    /**
     * SD9: shared values searched (q: name, value, description), filtered (only: changeable or mine; type, a comma
     * list), sorted (name, type, updated) and paged; team values are counted, not listed.
     */
    public Map<String, Object> globalsPage(User by, Map<String, String> q) {
        cr.require(by, "globals.view", "view shared values");
        Map<String, Object> mine = new HashMap<>();
        for (Map<String, Object> v : db.query("SELECT name, json_value FROM user_global_values WHERE username = ?", by.username())) mine.put((String) v.get("name"), JsonLite.parse((String) v.get("json_value")));
        Map<String, Long> teams = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT name, COUNT(*) AS n FROM team_global_values GROUP BY name")) teams.put((String) r.get("name"), ((Number) r.get("n")).longValue());
        String text = q.getOrDefault("q", "").strip().toLowerCase(Locale.ROOT), only = q.getOrDefault("only", "");
        Set<String> types = new HashSet<>(ControlRoom.csv(q.get("type")));
        List<Map<String, Object>> all = new ArrayList<>(), f = new ArrayList<>();
        for (Map<String, Object> g : db.query("SELECT name, json_value, value_type, changeable, description, updated, updated_by FROM global_values ORDER BY name")) {
            Map<String, Object> m = new LinkedHashMap<>();
            String n = (String) g.get("name");
            m.put("name", n);
            m.put("value", JsonLite.parse((String) g.get("json_value")));
            m.put("type", g.get("value_type") == null ? "any" : g.get("value_type"));
            m.put("changeable", Boolean.TRUE.equals(g.get("changeable")));
            m.put("description", g.get("description"));
            m.put("updated", g.get("updated")); m.put("updated_by", g.get("updated_by"));
            if (Boolean.TRUE.equals(g.get("changeable")) && mine.containsKey(n)) m.put("my_value", mine.get(n));
            m.put("team_count", teams.getOrDefault(n, 0L));
            all.add(m);
            if (!text.isEmpty() && !(n + " " + g.get("json_value") + " " + Objects.toString(g.get("description"), "")).toLowerCase(Locale.ROOT).contains(text)) continue;
            if (only.equals("changeable") && !Boolean.TRUE.equals(m.get("changeable"))) continue;
            if (only.equals("mine") && !m.containsKey("my_value")) continue;
            if (!types.isEmpty() && !types.contains(String.valueOf(m.get("type")))) continue;
            f.add(m);
        }
        sort(f, q.getOrDefault("sort", ""), GLOBAL_SORT);
        Map<String, Object> out = new LinkedHashMap<>(ControlRoom.page("globals", f, q));
        out.put("all", all.size());
        out.put("changeable", all.stream().filter(g -> Boolean.TRUE.equals(g.get("changeable"))).count());
        return out;
    }

    /** SD9: every shared value as CSV: name, type, value (JSON for lists and records), changeable, description. */
    public String globalsCsv(User by) {
        cr.require(by, "globals.view", "view shared values");
        StringBuilder sb = new StringBuilder(Platform.Csv.row(List.of("name", "type", "value", "changeable", "description")));
        for (Map<String, Object> g : db.query("SELECT name, json_value, value_type, changeable, description FROM global_values ORDER BY name")) {
            Object v = JsonLite.parse((String) g.get("json_value"));
            sb.append(Platform.Csv.row(List.of((String) g.get("name"), g.get("value_type") == null ? "any" : (String) g.get("value_type"),
                    asCell(v instanceof String s ? s : JsonLite.write(v)), String.valueOf(Boolean.TRUE.equals(g.get("changeable"))), asCell(Objects.toString(g.get("description"), "")))));
        }
        return sb.toString();
    }

    /**
     * SD9: shared values from CSV (the export's columns; name and value needed). apply false: a preview, each row with
     * create or update and its error; apply true: the rows without errors are saved, the rest are reported.
     */
    public Map<String, Object> importGlobals(User by, String csvText, boolean apply, String ip) {
        cr.require(by, "globals.manage", "manage shared values");
        List<List<String>> rows = Platform.Csv.parse(csvText == null ? "" : csvText);
        if (rows.isEmpty()) throw new OoaException("CR.BAD_INPUT", "The file has no rows", "Export the shared values to see the columns, then fill them in.");
        List<String> head = rows.get(0).stream().map(h -> h.strip().toLowerCase(Locale.ROOT)).toList();
        int iName = head.indexOf("name"), iType = head.indexOf("type"), iValue = head.indexOf("value"), iCh = head.indexOf("changeable"), iDesc = head.indexOf("description");
        if (iName < 0 || iValue < 0) throw new OoaException("CR.BAD_INPUT", "The first row names the columns: name and value are needed", "Use the columns of the export: name, type, value, changeable, description.");
        if (rows.size() > 5001) throw new OoaException("CR.BAD_INPUT", "At most 5,000 rows at once", "Split the file.");
        List<Map<String, Object>> out = new ArrayList<>();
        int saved = 0, failed = 0;
        Map<String, String> there = new HashMap<>();
        for (Map<String, Object> g : db.query("SELECT name FROM global_values")) there.put(String.valueOf(g.get("name")).toLowerCase(Locale.ROOT), (String) g.get("name"));
        Set<String> inFile = new HashSet<>();
        for (int i = 1; i < rows.size(); i++) {
            List<String> r = rows.get(i);
            if (r.stream().allMatch(String::isBlank)) continue;
            String name = cell(r, iName), type = iType < 0 || cell(r, iType).isEmpty() ? null : cell(r, iType);
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("row", i + 1);
            line.put("name", name);
            try {
                String raw = fromCell(cell(r, iValue));
                Object value = type != null && List.of("number", "boolean", "list", "record").contains(type) ? JsonLite.parse(raw) : raw;
                if (type == null) { Map<String, Object> old = globalSnapshot(name); type = old == null ? "text" : (String) old.get("type"); }
                ControlRoom.typedGlobal(name, type, value);
                if (!name.matches("^[A-Za-z_][A-Za-z0-9_]{0,79}$")) throw new OoaException("CR.BAD_INPUT", "Shared value names use letters, digits and _ (not starting with a digit)", "Correct the name.");
                if (!inFile.add(name.toLowerCase(Locale.ROOT))) throw new OoaException("CR.BAD_INPUT", name + " is in the file twice", "Keep one row for each shared value.");
                String had = there.get(name.toLowerCase(Locale.ROOT));
                if (had != null && !had.equals(name)) throw new OoaException("CR.CONFLICT", "A shared value is already called '" + had + "'", "Write the name as it is there, or choose another name.");
                line.put("action", had == null ? "create" : "update");
                Boolean ch = iCh < 0 || cell(r, iCh).isEmpty() ? null : Boolean.valueOf(cell(r, iCh).equalsIgnoreCase("true"));
                if (Boolean.FALSE.equals(ch) && !cell(r, iCh).equalsIgnoreCase("false")) throw new OoaException("CR.BAD_INPUT", "changeable is true or false, not '" + cell(r, iCh) + "'", "Correct the row.");
                checkDrop(name, globalSnapshot(name), type, ch, false);
                if (apply) {
                    setGlobal(by, name, value, ch, type, iDesc < 0 ? null : fromCell(cell(r, iDesc)), false, "upsert", ip);
                    saved++;
                }
            } catch (RuntimeException e) {
                line.put("error", e.getMessage());
                failed++;
            }
            out.add(line);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("rows", out);
        res.put("saved", saved);
        res.put("errors", failed);
        if (apply) cr.audit.record(by.username(), "global.import", "global", null, Map.of("saved", saved, "errors", failed), failed == 0 ? "ok" : "partial", ip);
        return res;
    }

    /** Text that itself starts with ' and then a formula character gets another ', so fromCell can tell the two apart. */
    private static String asCell(String v) { return v.matches("(?s)'+[=+\\-@\t\r].*") ? "'" + v : v; }

    /** The text of a cell as it was before an export put a ' in front of a formula character. */
    private static String fromCell(String v) { return v.matches("(?s)'+[=+\\-@\t\r].*") ? v.substring(1) : v; }

    private static String cell(List<String> r, int i) { return i < r.size() ? r.get(i).strip() : ""; }
}
