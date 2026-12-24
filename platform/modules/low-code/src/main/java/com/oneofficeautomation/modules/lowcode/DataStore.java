package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Business data store (gap G66):
 * <ul>
 * <li><b>Entities</b>: tables of business records (suppliers, cases, price lists) whose fields an administrator
 * defines (text, number, yes/no, date, choice; required or not, unique or not). Agents create, change, read, query and
 * delete records with the Data store toolkit; people see and change them in Manage > Data store.</li>
 * <li><b>Storage buckets</b>: named file areas that runs read and write while they run (unlike repository files,
 * which runs get read-only). Files are kept under the data folder, buckets/&lt;bucket id&gt;/.</li>
 * </ul>
 * Each entity and bucket may belong to a folder: then only agents in that folder (or below) can use it. People need
 * data.view to see, data.edit to change records and files, and data.manage to define entities and buckets.
 */
public final class DataStore {
    static final List<String> TYPES = List.of("text", "number", "boolean", "date", "choice");
    static final Pattern NAME = Pattern.compile("^[A-Za-z][A-Za-z0-9_ .-]{0,79}$");
    static final Pattern FIELD = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{0,59}$");
    static final Pattern FILE_PART = Pattern.compile("^[A-Za-z0-9 _.()@+-]{1,120}$");
    static final int MAX_FIELDS = 100, MAX_RECORDS = 200_000, MAX_QUERY = 5000, DEFAULT_MB = 25, MAX_MB = 200;

    private final ModuleContext ctx;
    private final Db db;
    private final Path root;

    public DataStore(ModuleContext ctx) { this.ctx = ctx; this.db = ctx.db(); this.root = ctx.dataDir().resolve("buckets"); }

    // ===================== definitions =====================

    static String folder(Object raw) {
        String f = raw == null ? "" : String.valueOf(raw).trim();
        return f.isEmpty() || f.equals("/") ? "" : ModuleContext.folderPath(f);
    }

    static String name(Object raw, String what) {
        String n = raw == null ? "" : String.valueOf(raw).trim();
        if (!NAME.matcher(n).matches()) throw new OoaException("CR.BAD_INPUT", "Give the " + what + " a name of up to 80 letters, digits, spaces and _ . -, starting with a letter");
        return n;
    }

    /** The fields as saved: [{name, type, required, unique, choices}]. */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> fields(Object raw) {
        if (!(raw instanceof List<?> l) || l.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Give the entity at least one field");
        if (l.size() > MAX_FIELDS) throw new OoaException("CR.BAD_INPUT", "An entity has at most " + MAX_FIELDS + " fields");
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object o : l) {
            if (!(o instanceof Map<?, ?> m)) throw new OoaException("CR.BAD_INPUT", "Each field is {name, type}");
            String n = String.valueOf(m.get("name")).trim(), t = m.get("type") == null ? "text" : String.valueOf(m.get("type"));
            if (!FIELD.matcher(n).matches()) throw new OoaException("CR.BAD_INPUT", "The field name '" + n + "' is not allowed", "Letters, digits and _, starting with a letter (up to 60).");
            if (n.equalsIgnoreCase("id") || !seen.add(n.toLowerCase(Locale.ROOT))) throw new OoaException("CR.BAD_INPUT", "The field name '" + n + "' is taken");
            if (!TYPES.contains(t)) throw new OoaException("CR.BAD_INPUT", "A field's type is one of " + String.join(", ", TYPES));
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("name", n); f.put("type", t);
            f.put("required", Boolean.TRUE.equals(m.get("required")));
            f.put("unique", Boolean.TRUE.equals(m.get("unique")));
            if (t.equals("choice")) {
                List<String> ch = new ArrayList<>();
                if (m.get("choices") instanceof List<?> cl) for (Object c : cl) { String s = String.valueOf(c).trim(); if (!s.isEmpty() && !ch.contains(s)) ch.add(s); }
                if (ch.isEmpty()) throw new OoaException("CR.BAD_INPUT", "The choice field '" + n + "' needs its choices");
                f.put("choices", ch);
            }
            out.add(f);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> entityRow(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>(r);
        m.put("fields", JsonLite.parse((String) r.get("fields")));
        m.put("records", ctx.count("SELECT COUNT(*) AS n FROM entity_records WHERE entity_id = ?", r.get("id")));
        return m;
    }

    public List<Map<String, Object>> entities(User by) {
        ctx.require(by, "data.view", "see the data store");
        Map<String, Map<String, String>> entries = ctx.folderEntries();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id, name, folder, description, fields, created, created_by, updated, updated_by FROM entities ORDER BY name")) {
            String access = access(by, r, entries);
            if (!ctx.atLeast(access, "view")) continue;   // manage review SD1: only entities of folders the person may see
            Map<String, Object> m = entityRow(r);
            m.put("can_edit", ctx.can(by, "data.edit") && ctx.atLeast(access, "edit"));
            m.put("can_manage", ctx.can(by, "data.manage") && ctx.atLeast(access, "manage"));
            out.add(m);
        }
        return out;
    }

    /** A folder was renamed or moved: its entities go with it: the folder itself and those below it. In the rename's transaction; answers how many. */
    int entitiesMoved(String from, String to) {
        return db.update("UPDATE entities SET folder = ? WHERE folder = ?", to, from)
                + db.update("UPDATE entities SET folder = CONCAT(?, SUBSTRING(folder, ?)) WHERE folder LIKE ? ESCAPE '!'", to, from.length() + 1, Db.likeBelow(from));
    }

    /** As above for buckets; their files stay where they are, kept by the bucket's id: the folder itself and those below it. In the rename's transaction; answers how many. */
    int bucketsMoved(String from, String to) {
        return db.update("UPDATE buckets SET folder = ? WHERE folder = ?", to, from)
                + db.update("UPDATE buckets SET folder = CONCAT(?, SUBSTRING(folder, ?)) WHERE folder LIKE ? ESCAPE '!'", to, from.length() + 1, Db.likeBelow(from));
    }

    // ===================== folder access for people (manage review SD1) =====================

    /** What the person may do in the folder an entity or bucket is kept for ("" = every folder: the root's access). */
    private String access(User by, Map<String, Object> thing, Map<String, Map<String, String>> entries) {
        String f = thing.get("folder") == null ? "" : String.valueOf(thing.get("folder"));
        return ctx.folderAccess(by.username(), by.role(), f, entries);
    }

    /** Refuses unless the person has the level (view, edit, manage) on the folder of the entity or bucket. */
    void requireFolder(User by, Map<String, Object> thing, String level, String what) {
        if (ctx.atLeast(access(by, thing, ctx.folderEntries()), level)) return;
        String f = thing.get("folder") == null ? "" : String.valueOf(thing.get("folder"));
        throw new OoaException("CR.FORBIDDEN", "You need " + (level.equals("view") ? "View" : level.equals("edit") ? "Edit" : "Manage") + " access to the folder "
                + (f.isEmpty() ? "(every folder)" : f) + " to " + what, "Ask an administrator for access to the folder, or ask someone who has it.");
    }

    // ===================== where used (manage review SD4, SD6) =====================

    /** Agents (latest or production version) whose steps name the entity or bucket: "entity": "NAME" or "bucket": "NAME". */
    public List<String> agentsUsing(String key, String name) {
        Pattern p = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"(?i:" + Pattern.quote(name) + ")\"");
        return ctx.agentsUsing(name, p);
    }

    /** Where an entity is used, for the delete prompt: {agents, records}. Needs data.view and View on its folder. */
    public Map<String, Object> entityUsedBy(User by, String idOrName) {
        ctx.require(by, "data.view", "see the data store");
        Map<String, Object> e = entity(idOrName);
        requireFolder(by, e, "view", "see this entity");
        Map<String, Object> out = ctx.agentsSeen(by, agentsUsing("entity", (String) e.get("name"))).toMap();
        out.put("records", ctx.count("SELECT COUNT(*) AS n FROM entity_records WHERE entity_id = ?", e.get("id")));
        return out;
    }

    /** Where a bucket is used, for the delete prompt: {agents}. */
    public Map<String, Object> bucketUsedBy(User by, String idOrName) {
        ctx.require(by, "data.view", "see the data store");
        Map<String, Object> b = bucket(idOrName);
        requireFolder(by, b, "view", "see this bucket");
        return ctx.agentsSeen(by, agentsUsing("bucket", (String) b.get("name"))).toMap();
    }

    /** Refuses a rename or delete while agents name the thing by its name (CR.IN_USE with used_by). */
    private void refuseWhileUsed(User by, String key, String name, String doing) {
        List<String> users = agentsUsing(key, name);
        if (users.isEmpty()) return;
        var seen = ctx.agentsSeen(by, users);   // agents of folders the person may not see are counted, not named
        throw new OoaException("CR.IN_USE", "The " + key + " " + name + " is used by " + users.size() + " agent" + (users.size() == 1 ? "" : "s") + ": " + seen.words(10),
                "Change those agents to use another " + key + " first, then " + doing + ".", false, Map.of("used_by", seen.agents(), "hidden", seen.hidden()));
    }

    public Map<String, Object> entity(String idOrName) {
        Map<String, Object> r = db.one("SELECT id, name, folder, description, fields, created, created_by, updated, updated_by FROM entities WHERE id = ? OR LOWER(name) = ?",
            idOrName, String.valueOf(idOrName).toLowerCase(Locale.ROOT));
        if (r == null) throw new OoaException("CR.NOT_FOUND", "No entity '" + idOrName + "' in the data store", "Use the entity's name as shown in Manage > Data store.");
        return r;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> saveEntity(User by, String id, Map<String, Object> b, String ip) {
        ctx.require(by, "data.manage", "define data store entities");
        String n = name(b.get("name"), "entity"), f = folder(b.get("folder"));
        requireFolder(by, Map.of("folder", f), "manage", "keep entities there");
        String desc = b.get("description") == null ? null : String.valueOf(b.get("description")).trim();
        if (desc != null && desc.length() > 500) throw new OoaException("CR.BAD_INPUT", "The description is up to 500 characters");
        List<Map<String, Object>> fs = fields(b.get("fields"));
        if (db.one("SELECT id FROM entities WHERE LOWER(name) = ? AND id <> ?", n.toLowerCase(Locale.ROOT), id == null ? "" : id) != null)
            throw new OoaException("CR.CONFLICT", "An entity is already called '" + n + "'", "Choose another name, or open the one that has it.");
        if (id == null || db.one("SELECT id FROM entities WHERE id = ? AND folder = ?", id, f) == null) ctx.requireFolderExists(f);
        String eid = id == null ? id("ent") : id;
        if (id == null) db.update("INSERT INTO entities (id, name, folder, description, fields, created, created_by, updated, updated_by) VALUES (?,?,?,?,?,?,?,?,?)",
            eid, n, f, desc, JsonLite.write(fs), now(), by.username(), now(), by.username());
        else {
            Map<String, Object> old = db.one("SELECT id, name, folder FROM entities WHERE id = ?", id);
            if (old == null) throw notFound("Entity " + id);
            requireFolder(by, old, "manage", "change this entity");
            // manage review SD6: agents find an entity by its name, so it keeps its name while they use it
            if (!String.valueOf(old.get("name")).equalsIgnoreCase(n)) refuseWhileUsed(by, "entity", (String) old.get("name"), "rename it");
            db.update("UPDATE entities SET name = ?, folder = ?, description = ?, fields = ?, updated = ?, updated_by = ? WHERE id = ?", n, f, desc, JsonLite.write(fs), now(), by.username(), id);
        }
        ctx.audit(by.username(), id == null ? "data.entity_create" : "data.entity_update", "entity", eid, Map.of("name", n, "folder", f, "fields", fs.size()), "ok", ip);
        return entityRow(entity(eid));
    }

    public void deleteEntity(User by, String id, String ip) {
        ctx.require(by, "data.manage", "define data store entities");
        Map<String, Object> e = entity(id);
        requireFolder(by, e, "manage", "delete this entity");
        refuseWhileUsed(by, "entity", (String) e.get("name"), "delete it");   // manage review SD4
        long n = ctx.count("SELECT COUNT(*) AS n FROM entity_records WHERE entity_id = ?", e.get("id"));
        db.tx(() -> { db.update("DELETE FROM entity_records WHERE entity_id = ?", e.get("id")); db.update("DELETE FROM entities WHERE id = ?", e.get("id")); return null; });
        ctx.forgetVersions(VERSIONS, (String) e.get("id"));
        ctx.audit(by.username(), "data.entity_delete", "entity", (String) e.get("id"), Map.of("name", e.get("name"), "records", n), "ok", ip);
    }

    // ===================== records =====================

    /** A value checked against its field: numbers as numbers, yes/no as booleans, dates as yyyy-MM-dd, choices from the list. */
    @SuppressWarnings("unchecked")
    static Object value(Map<String, Object> f, Object v) {
        String n = (String) f.get("name");
        if (v == null || (v instanceof String s && s.isBlank())) return null;
        switch ((String) f.get("type")) {
            case "number" -> {
                if (v instanceof Number x) return new BigDecimal(x.toString());
                try { return new BigDecimal(String.valueOf(v).trim()); } catch (NumberFormatException e) { throw new OoaException("DATA.BAD_VALUE", n + " is a number, not '" + v + "'", "Give a value of the type the message names.", false, Map.of("field", n)); }
            }
            case "boolean" -> {
                if (v instanceof Boolean x) return x;
                String s = String.valueOf(v).trim().toLowerCase(Locale.ROOT);
                if (List.of("true", "yes", "1").contains(s)) return true;
                if (List.of("false", "no", "0").contains(s)) return false;
                throw new OoaException("DATA.BAD_VALUE", n + " is yes or no, not '" + v + "'", "Give a value of the type the message names.", false, Map.of("field", n));
            }
            case "date" -> {
                String s = String.valueOf(v).trim();
                try { return LocalDate.parse(s.length() > 10 ? s.substring(0, 10) : s).toString(); }
                catch (DateTimeParseException e) { throw new OoaException("DATA.BAD_VALUE", n + " is a date (yyyy-MM-dd), not '" + v + "'", "Give a value of the type the message names.", false, Map.of("field", n)); }
            }
            case "choice" -> {
                String s = String.valueOf(v).trim();
                if (!((List<Object>) f.get("choices")).contains(s)) throw new OoaException("DATA.BAD_VALUE", n + " is one of " + f.get("choices") + ", not '" + s + "'", "Give a value of the type the message names.", false, Map.of("field", n));
                return s;
            }
            default -> {
                String s = v instanceof Map || v instanceof List ? JsonLite.write(v) : String.valueOf(v);
                if (s.length() > 10_000) throw new OoaException("DATA.BAD_VALUE", n + " is up to 10,000 characters", "Give a value of the type the message names.", false, Map.of("field", n));
                return s;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> checked(Map<String, Object> entity, String recordId, Map<String, Object> given, Map<String, Object> before) {
        List<Map<String, Object>> fs = (List<Map<String, Object>>) JsonLite.parse((String) entity.get("fields"));
        Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
        for (Map<String, Object> f : fs) byName.put(((String) f.get("name")).toLowerCase(Locale.ROOT), f);
        Map<String, Object> data = new LinkedHashMap<>(before == null ? Map.of() : before);
        for (Map.Entry<String, Object> e : given.entrySet()) {
            if (e.getKey().equals("id")) continue;
            Map<String, Object> f = byName.get(e.getKey().toLowerCase(Locale.ROOT));
            if (f == null) throw new OoaException("DATA.NO_FIELD", "The entity " + entity.get("name") + " has no field '" + e.getKey() + "'", "Fields: " + fs.stream().map(x -> x.get("name")).toList());
            Object v = value(f, e.getValue());
            if (v == null) data.remove(f.get("name")); else data.put((String) f.get("name"), v);
        }
        for (Map<String, Object> f : fs) {
            Object v = data.get(f.get("name"));
            if (Boolean.TRUE.equals(f.get("required")) && v == null) throw new OoaException("DATA.REQUIRED", "The field " + f.get("name") + " is required", "Fill in the field the message names.", false, Map.of("field", f.get("name")));
            if (Boolean.TRUE.equals(f.get("unique")) && v != null)
                for (Map<String, Object> other : containing(entity, String.valueOf(v)))
                    if (!other.get("id").equals(recordId) && String.valueOf(v).equalsIgnoreCase(String.valueOf(((Map<String, Object>) other.get("data")).get(f.get("name")))))
                        throw new OoaException("DATA.DUPLICATE", "Another record already has " + f.get("name") + " " + v, "Record " + other.get("id"), false, Map.of("field", f.get("name"), "record", other.get("id")));
        }
        if (JsonLite.write(data).length() > 100_000) throw new OoaException("DATA.TOO_LARGE", "A record is up to 100,000 characters", "Store less in one record or file, or put large files in a share.");
        return data;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> all(Map<String, Object> entity) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id, data, created, created_by, updated, updated_by FROM entity_records WHERE entity_id = ? ORDER BY created, id", entity.get("id"))) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("data", JsonLite.parse((String) r.get("data")));
            out.add(m);
        }
        return out;
    }

    /**
     * Manage review SD8: the records whose stored text may hold the words of a value (a LIKE on the lower-cased JSON),
     * so a unique check reads only the likely clashes, not every record. Characters LIKE treats specially only split
     * the words; a value with no words reads every record.
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> containing(Map<String, Object> entity, String text) {
        String like = like(text);
        if (like == null) return all(entity);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id, data, created, created_by, updated, updated_by FROM entity_records WHERE entity_id = ? AND LOWER(data) LIKE ? ORDER BY created, id", entity.get("id"), like)) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("data", JsonLite.parse((String) r.get("data")));
            out.add(m);
        }
        return out;
    }

    /** %word%word% from the letters and digits of a text, lower-cased; null when it has none. */
    static String like(String text) {
        String[] words = text == null ? new String[0] : Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")).filter(w -> !w.isEmpty()).toArray(String[]::new);
        return words.length == 0 ? null : "%" + String.join("%", words) + "%";
    }

    /** Manage review SD5: the kind of version rows of data store records (key: entity id/record id). */
    static final String VERSIONS = "data_record";

    private static String versionKey(Map<String, Object> entity, String id) { return entity.get("id") + "/" + id; }

    Map<String, Object> create(Map<String, Object> entity, Map<String, Object> given, String who) {
        if (ctx.count("SELECT COUNT(*) AS n FROM entity_records WHERE entity_id = ?", entity.get("id")) >= MAX_RECORDS)
            throw new OoaException("DATA.FULL", "The entity " + entity.get("name") + " has " + MAX_RECORDS + " records, the most it can hold", "Delete records you no longer need, or use another entity.");
        String id = id("rec");
        Map<String, Object> data = checked(entity, id, given, null);
        db.update("INSERT INTO entity_records (id, entity_id, data, created, created_by, updated, updated_by) VALUES (?,?,?,?,?,?,?)", id, entity.get("id"), JsonLite.write(data), now(), who, now(), who);
        ctx.keepVersion(VERSIONS, versionKey(entity, id), null, data, "create", who);
        return record(entity, id);
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> change(Map<String, Object> entity, String id, Map<String, Object> given, String who, boolean replace) {
        Map<String, Object> before = record(entity, id);
        Map<String, Object> data = checked(entity, id, given, replace ? null : (Map<String, Object>) before.get("data"));
        db.update("UPDATE entity_records SET data = ?, updated = ?, updated_by = ? WHERE id = ? AND entity_id = ?", JsonLite.write(data), now(), who, id, entity.get("id"));
        ctx.keepVersion(VERSIONS, versionKey(entity, id), before.get("data"), data, "update", who);
        return record(entity, id);
    }

    public Map<String, Object> record(Map<String, Object> entity, String id) {
        Map<String, Object> r = db.one("SELECT id, data, created, created_by, updated, updated_by FROM entity_records WHERE id = ? AND entity_id = ?", id, entity.get("id"));
        if (r == null) throw new OoaException("DATA.NOT_FOUND", "No record " + id + " in " + entity.get("name"), "Check the record's id or the file's path; it may have been deleted.");
        Map<String, Object> m = new LinkedHashMap<>(r);
        m.put("data", JsonLite.parse((String) r.get("data")));
        return m;
    }

    boolean remove(Map<String, Object> entity, String id) { return remove(entity, id, null); }

    /** Deletes a record, keeping its last value as a version (manage review SD5) so it can be restored. */
    boolean remove(Map<String, Object> entity, String id, String who) {
        Map<String, Object> r = db.one("SELECT data FROM entity_records WHERE id = ? AND entity_id = ?", id, entity.get("id"));
        if (r == null || db.update("DELETE FROM entity_records WHERE id = ? AND entity_id = ?", id, entity.get("id")) == 0) return false;
        ctx.keepVersion(VERSIONS, versionKey(entity, id), null, JsonLite.parse((String) r.get("data")), "delete", who);
        return true;
    }

    /**
     * Records matching every filter ({field, op, value}; op =, !=, &gt;, &gt;=, &lt;, &lt;=, contains, starts_with,
     * empty, not_empty), sorted by a field, a page at a time. Text compares without case; numbers and dates by value.
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> query(Map<String, Object> entity, List<Object> filters, String sort, boolean desc, int limit, int offset, String search) {
        List<Map<String, Object>> fs = (List<Map<String, Object>>) JsonLite.parse((String) entity.get("fields"));
        Map<String, Map<String, Object>> byName = new HashMap<>();
        for (Map<String, Object> f : fs) byName.put(((String) f.get("name")).toLowerCase(Locale.ROOT), f);
        List<Map<String, Object>> hits = new ArrayList<>();
        String s = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        for (Map<String, Object> r : all(entity)) {
            Map<String, Object> d = (Map<String, Object>) r.get("data");
            boolean ok = s.isEmpty() || r.get("id").toString().toLowerCase(Locale.ROOT).contains(s) || d.values().stream().anyMatch(v -> String.valueOf(v).toLowerCase(Locale.ROOT).contains(s));
            for (Object o : filters == null ? List.of() : filters) {
                if (!ok) break;
                Map<String, Object> flt = (Map<String, Object>) o;
                String fn = String.valueOf(flt.get("field"));
                Map<String, Object> f = byName.get(fn.toLowerCase(Locale.ROOT));
                if (f == null && !fn.equalsIgnoreCase("id")) throw new OoaException("DATA.NO_FIELD", "The entity " + entity.get("name") + " has no field '" + fn + "'", "Use a field the entity has, or add it in Build > Apps > Data.");
                Object have = f == null ? r.get("id") : d.get(f.get("name"));
                ok = matches(f, have, String.valueOf(flt.getOrDefault("op", "=")), flt.get("value"));
            }
            if (ok) hits.add(r);
        }
        if (sort != null && !sort.isBlank()) {
            Map<String, Object> f = byName.get(sort.toLowerCase(Locale.ROOT));
            if (f == null) throw new OoaException("DATA.NO_FIELD", "Cannot sort by '" + sort + "': no such field", "Use a field the entity has, or add it in Build > Apps > Data.");
            Comparator<Map<String, Object>> c = (a, b) -> compare(f, ((Map<String, Object>) a.get("data")).get(f.get("name")), ((Map<String, Object>) b.get("data")).get(f.get("name")));
            hits.sort(desc ? c.reversed() : c);
        }
        int total = hits.size(), from = Math.min(Math.max(0, offset), total), to = Math.min(total, from + Math.max(1, Math.min(limit, MAX_QUERY)));
        return Map.of("records", hits.subList(from, to), "total", total, "fields", fs);
    }

    static int compare(Map<String, Object> f, Object a, Object b) {
        if (a == null || b == null) return a == null ? (b == null ? 0 : 1) : -1;   // empty values last
        if ("number".equals(f.get("type"))) return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString()));
        return String.valueOf(a).compareToIgnoreCase(String.valueOf(b));
    }

    static boolean matches(Map<String, Object> f, Object have, String op, Object want) {
        if (op.equals("empty")) return have == null;
        if (op.equals("not_empty")) return have != null;
        if (have == null) return op.equals("!=");
        Object w = f == null ? (want == null ? null : String.valueOf(want)) : value(f, want);
        String h = String.valueOf(have).toLowerCase(Locale.ROOT), ws = String.valueOf(w).toLowerCase(Locale.ROOT);
        int c = w == null ? 1 : f == null ? h.compareTo(ws) : compare(f, have, w);
        return switch (op) {
            case "=" -> c == 0;
            case "!=" -> c != 0;
            case ">" -> c > 0;
            case ">=" -> c >= 0;
            case "<" -> c < 0;
            case "<=" -> c <= 0;
            case "contains" -> h.contains(ws);
            case "starts_with" -> h.startsWith(ws);
            default -> throw new OoaException("DATA.BAD_FILTER", "Unknown comparison '" + op + "'", "Use =, !=, >, >=, <, <=, contains, starts_with, empty or not_empty.");
        };
    }

    // console: records

    /** Record orders the database sorts by (manage review SD8); a field sorts in Java over the matching rows only. */
    static final Map<String, String> RECORD_ORDER = Map.of("", "created, id", "created", "created, id", "-created", "created DESC, id DESC",
            "updated", "updated, id", "-updated", "updated DESC, id DESC", "id", "id", "-id", "id DESC");

    static int whole(String v, int dflt, int min, int max, String what) {
        if (v == null || v.isBlank()) return dflt;
        int n;
        try { n = Integer.parseInt(v.strip()); } catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", what + " is a whole number", "Give a number from " + min + " to " + max + "."); }
        if (n < min || n > max) throw new OoaException("CR.BAD_INPUT", what + " is from " + min + " to " + max, "Give a number from " + min + " to " + max + ".");
        return n;
    }

    /** Whether a record holds the text searched for: a value or the id with the text itself, or its words in order over the values. */
    private static boolean holds(Map<String, Object> record, String text) {
        String t = text.strip().toLowerCase(Locale.ROOT);
        if (String.valueOf(record.get("id")).toLowerCase(Locale.ROOT).contains(t)) return true;
        StringBuilder values = new StringBuilder();
        for (Object v : ((Map<?, ?>) record.get("data")).values()) {
            String s = String.valueOf(v).toLowerCase(Locale.ROOT);
            if (s.contains(t)) return true;
            values.append(s).append('\n');
        }
        int at = 0;
        String[] words = Arrays.stream(t.split("[^\\p{L}\\p{N}]+")).filter(w -> !w.isEmpty()).toArray(String[]::new);
        for (String w : words) { int i = values.indexOf(w, at); if (i < 0) return false; at = i + w.length(); }
        return words.length > 0;
    }

    /** The stored rows of a query as records, their data read. */
    private List<Map<String, Object>> read(List<Map<String, Object>> rows) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("data", JsonLite.parse((String) r.get("data")));
            out.add(m);
        }
        return out;
    }

    /**
     * Manage review SD8: one page of an entity's records for a person, searched (q: words of any value or the id; the
     * database narrows the rows, then the values decide, never the field names) and paged in the database without a search: {records, total, fields}. sort is created, updated or id (- first for newest first) or a
     * field name (desc=true for descending); limit 1-5000 (200), offset from 0.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> records(User by, String entityId, Map<String, String> q) {
        ctx.require(by, "data.view", "see the data store");
        Map<String, Object> e = entity(entityId);
        requireFolder(by, e, "view", "see this entity's records");
        int limit = whole(q.get("limit"), 200, 1, MAX_QUERY, "The page size"), offset = whole(q.get("offset"), 0, 0, MAX_RECORDS, "The offset");
        List<Map<String, Object>> fs = (List<Map<String, Object>>) JsonLite.parse((String) e.get("fields"));
        List<Object> params = new ArrayList<>(List.of(e.get("id")));
        String like = like(q.get("q")), where = "entity_id = ?";
        if (like != null) { where = "entity_id = ? AND (LOWER(data) LIKE ? OR LOWER(id) LIKE ?)"; params.add(like); params.add(like); }
        String text = q.get("q") == null ? "" : q.get("q").strip();
        boolean search = !text.isEmpty();
        long total = search ? 0 : ctx.count("SELECT COUNT(*) AS n FROM entity_records WHERE " + where, params.toArray());
        String sort = q.get("sort") == null ? "" : q.get("sort").strip();
        boolean desc = "true".equals(q.get("desc"));
        List<Map<String, Object>> page = new ArrayList<>();
        if (RECORD_ORDER.containsKey(sort)) {
            String order = RECORD_ORDER.get(desc && !sort.isEmpty() && !sort.startsWith("-") ? "-" + sort : desc && sort.isEmpty() ? "-created" : sort);
            if (search) {
                List<Map<String, Object>> hits = read(db.query("SELECT id, data, created, created_by, updated, updated_by FROM entity_records WHERE " + where + " ORDER BY " + order, params.toArray()))
                        .stream().filter(r -> holds(r, text)).toList();
                total = hits.size();
                page = hits.subList(Math.min(offset, hits.size()), Math.min(hits.size(), offset + limit));
            } else {
                List<Object> p = new ArrayList<>(params);
                p.add(limit); p.add(offset);
                page = read(db.query("SELECT id, data, created, created_by, updated, updated_by FROM entity_records WHERE " + where + " ORDER BY " + order + " LIMIT ? OFFSET ?", p.toArray()));
            }
        } else {
            Map<String, Object> f = fs.stream().filter(x -> String.valueOf(x.get("name")).equalsIgnoreCase(sort)).findFirst()
                    .orElseThrow(() -> new OoaException("DATA.NO_FIELD", "Cannot sort by '" + sort + "': no such field", "Use a field the entity has, or add it in Build > Apps > Data."));
            List<Map<String, Object>> hits = read(db.query("SELECT id, data, created, created_by, updated, updated_by FROM entity_records WHERE " + where, params.toArray()));
            if (search) { hits.removeIf(r -> !holds(r, text)); total = hits.size(); }
            Comparator<Map<String, Object>> c = (a, b) -> compare(f, ((Map<String, Object>) a.get("data")).get(f.get("name")), ((Map<String, Object>) b.get("data")).get(f.get("name")));
            hits.sort(desc ? c.reversed() : c);
            page = hits.subList(Math.min(offset, hits.size()), Math.min(hits.size(), offset + limit));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", page); out.put("total", (int) total); out.put("fields", fs);
        return out;
    }

    /** Manage review SD8: every matching record as CSV (id, the fields, created, updated), for Export. */
    @SuppressWarnings("unchecked")
    public byte[] recordsCsv(User by, String entityId, Map<String, String> q) {
        Map<String, Object> e = entity(entityId);
        List<Map<String, Object>> fs = (List<Map<String, Object>>) JsonLite.parse((String) e.get("fields"));
        StringBuilder sb = new StringBuilder();
        List<String> head = new ArrayList<>(List.of("id"));
        for (Map<String, Object> f : fs) head.add((String) f.get("name"));
        head.add("created"); head.add("updated");
        sb.append(csvLine(head));
        Map<String, String> pq = new HashMap<>(q);
        pq.put("limit", String.valueOf(MAX_QUERY));
        for (int offset = 0; ; offset += MAX_QUERY) {
            pq.put("offset", String.valueOf(offset));
            List<Map<String, Object>> page = (List<Map<String, Object>>) records(by, entityId, pq).get("records");
            for (Map<String, Object> r : page) {
                Map<String, Object> d = (Map<String, Object>) r.get("data");
                List<String> cells = new ArrayList<>(List.of(String.valueOf(r.get("id"))));
                for (Map<String, Object> f : fs) cells.add(d.get(f.get("name")) == null ? "" : String.valueOf(d.get(f.get("name"))));
                cells.add(String.valueOf(r.get("created"))); cells.add(r.get("updated") == null ? "" : String.valueOf(r.get("updated")));
                sb.append(csvLine(cells));
            }
            if (page.size() < MAX_QUERY || offset + MAX_QUERY >= MAX_RECORDS) break;
        }
        ctx.audit(by.username(), "data.records_export", "entity", (String) e.get("id"), Map.of("name", e.get("name")), "ok", null);
        return sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** One CSV line: cells with a comma, quote or line break are quoted; a cell starting with = + - @ gets a ' so a spreadsheet keeps it as text. */
    static String csvLine(List<String> cells) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            String c = cells.get(i) == null ? "" : cells.get(i);
            if (!c.isEmpty() && "=+-@".indexOf(c.charAt(0)) >= 0 && !c.matches("-?\\d+(\\.\\d+)?")) c = "'" + c;
            if (c.contains(",") || c.contains("\"") || c.contains("\n") || c.contains("\r")) c = "\"" + c.replace("\"", "\"\"") + "\"";
            if (i > 0) sb.append(',');
            sb.append(c);
        }
        return sb.append("\r\n").toString();
    }

    /**
     * Manage review SD8: records from a CSV the console read ({rows: [{field: text}], dry_run}): each row is checked as a
     * new record; a dry run only reports, otherwise the rows that pass are added. Answers {results: [{row, ok, id?,
     * error?}], created}. At most 5,000 rows at a time.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> importRecords(User by, String entityId, Map<String, Object> body, String ip) {
        ctx.require(by, "data.edit", "change data store records");
        Map<String, Object> e = entity(entityId);
        requireFolder(by, e, "edit", "change this entity's records");
        List<Object> rows = body.get("rows") instanceof List<?> l ? (List<Object>) l : List.of();
        if (rows.isEmpty()) throw new OoaException("CR.BAD_INPUT", "The file has no rows to add", "Give a CSV file with a header row of field names and one record per line.");
        if (rows.size() > MAX_QUERY) throw new OoaException("CR.BAD_INPUT", "At most " + MAX_QUERY + " rows at a time", "Split the file into parts of up to " + MAX_QUERY + " rows.");
        boolean dry = Boolean.TRUE.equals(body.get("dry_run"));
        List<Map<String, Object>> results = new ArrayList<>();
        int created = 0;
        List<String> unique = ((List<Map<String, Object>>) JsonLite.parse((String) e.get("fields"))).stream().filter(f -> Boolean.TRUE.equals(f.get("unique"))).map(f -> (String) f.get("name")).toList();
        Map<String, Integer> inFile = new HashMap<>();   // a dry run stores nothing, so rows that clash with each other are found here
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("row", i + 1);
            try {
                Map<String, Object> given = new LinkedHashMap<>(rows.get(i) instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of());
                given.keySet().removeAll(List.of("id", "created", "updated"));
                if (dry) {
                    Map<String, Object> data = checked(e, "", given, null);
                    for (String f : unique) {
                        Integer first = data.get(f) == null ? null : inFile.get(f + "\n" + String.valueOf(data.get(f)).toLowerCase(Locale.ROOT));
                        if (first != null) throw new OoaException("DATA.DUPLICATE", "Row " + first + " of the file already has " + f + " " + data.get(f), "Keep one row for each value of a field marked unique.");
                    }
                    for (String f : unique) if (data.get(f) != null) inFile.put(f + "\n" + String.valueOf(data.get(f)).toLowerCase(Locale.ROOT), i + 1);
                }
                else { res.put("id", create(e, given, by.username()).get("id")); created++; }
                res.put("ok", true);
            } catch (OoaException x) {
                res.put("ok", false);
                res.put("error", x.getMessage());
            }
            results.add(res);
        }
        if (!dry) ctx.audit(by.username(), "data.records_import", "entity", (String) e.get("id"), Map.of("name", e.get("name"), "created", created, "rows", rows.size()), "ok", ip);
        return Map.of("results", results, "created", created);
    }

    /** Manage review SD8: deletes the chosen records at once ({ids}, up to 1,000): {deleted, missing}. Each keeps a version. */
    public Map<String, Object> deleteRecords(User by, String entityId, Map<String, Object> body, String ip) {
        ctx.require(by, "data.edit", "change data store records");
        Map<String, Object> e = entity(entityId);
        requireFolder(by, e, "edit", "change this entity's records");
        List<String> ids = new ArrayList<>();
        if (body.get("ids") instanceof List<?> l) for (Object o : l) if (o != null && !String.valueOf(o).isBlank() && !ids.contains(String.valueOf(o))) ids.add(String.valueOf(o));
        if (ids.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Choose the records to delete", "Tick one or more records in the list first.");
        if (ids.size() > 1000) throw new OoaException("CR.BAD_INPUT", "At most 1,000 records at a time", "Delete fewer records at once.");
        List<String> missing = new ArrayList<>();
        int deleted = 0;
        for (String id : ids) if (remove(e, id, by.username())) deleted++; else missing.add(id);
        ctx.audit(by.username(), "data.records_delete", "entity", (String) e.get("id"), Map.of("name", e.get("name"), "deleted", deleted), "ok", ip);
        return Map.of("deleted", deleted, "missing", missing);
    }

    /** Manage review SD5: a record's kept versions, newest first (also after it was deleted). */
    public List<Map<String, Object>> recordHistory(User by, String entityId, String id) {
        ctx.require(by, "data.view", "see the data store");
        Map<String, Object> e = entity(entityId);
        requireFolder(by, e, "view", "see this entity's records");
        return ctx.versions(VERSIONS, versionKey(e, id));
    }

    /**
     * Manage review SD5: puts a kept version back ({version}): the record's data is replaced, or a deleted record comes
     * back with the same id. The version is checked against the fields as they are now.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> restoreRecord(User by, String entityId, String id, Map<String, Object> body, String ip) {
        ctx.require(by, "data.edit", "change data store records");
        Map<String, Object> e = entity(entityId);
        requireFolder(by, e, "edit", "change this entity's records");
        Map<String, Object> v = ctx.version(VERSIONS, versionKey(e, id), String.valueOf(body.get("version")));
        Map<String, Object> data = v.get("value") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        Map<String, Object> now = db.one("SELECT data FROM entity_records WHERE id = ? AND entity_id = ?", id, e.get("id"));
        Map<String, Object> checkedData = checked(e, id, data, null);
        if (now == null) {
            if (ctx.count("SELECT COUNT(*) AS n FROM entity_records WHERE entity_id = ?", e.get("id")) >= MAX_RECORDS)
                throw new OoaException("DATA.FULL", "The entity " + e.get("name") + " has " + MAX_RECORDS + " records, the most it can hold", "Delete records you no longer need, or use another entity.");
            db.update("INSERT INTO entity_records (id, entity_id, data, created, created_by, updated, updated_by) VALUES (?,?,?,?,?,?,?)", id, e.get("id"), JsonLite.write(checkedData), now(), by.username(), now(), by.username());
        } else db.update("UPDATE entity_records SET data = ?, updated = ?, updated_by = ? WHERE id = ? AND entity_id = ?", JsonLite.write(checkedData), now(), by.username(), id, e.get("id"));
        ctx.keepVersion(VERSIONS, versionKey(e, id), null, checkedData, "restore", by.username());
        ctx.audit(by.username(), "data.record_restore", "entity_record", id, Map.of("entity", e.get("name"), "version", v.get("id"), "was_deleted", now == null), "ok", ip);
        return record(e, id);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> saveRecord(User by, String entityId, String id, Map<String, Object> body, String ip) {
        ctx.require(by, "data.edit", "change data store records");
        Map<String, Object> e = entity(entityId);
        requireFolder(by, e, "edit", "change this entity's records");
        Map<String, Object> data = body.get("data") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        Map<String, Object> r = id == null ? create(e, data, by.username()) : change(e, id, data, by.username(), true);
        ctx.audit(by.username(), id == null ? "data.record_create" : "data.record_update", "entity_record", (String) r.get("id"), Map.of("entity", e.get("name")), "ok", ip);
        return r;
    }

    public void deleteRecord(User by, String entityId, String id, String ip) {
        ctx.require(by, "data.edit", "change data store records");
        Map<String, Object> e = entity(entityId);
        requireFolder(by, e, "edit", "change this entity's records");
        if (!remove(e, id, by.username())) throw notFound("Record " + id);
        ctx.audit(by.username(), "data.record_delete", "entity_record", id, Map.of("entity", e.get("name")), "ok", ip);
    }

    // ===================== storage buckets =====================

    Map<String, Object> bucket(String idOrName) {
        Map<String, Object> r = db.one("SELECT id, name, folder, description, max_mb, created, created_by FROM buckets WHERE id = ? OR LOWER(name) = ?",
            idOrName, String.valueOf(idOrName).toLowerCase(Locale.ROOT));
        if (r == null) throw new OoaException("CR.NOT_FOUND", "No storage bucket '" + idOrName + "'", "Use the bucket's name as shown in Manage > Data store.");
        return r;
    }

    public List<Map<String, Object>> buckets(User by) {
        ctx.require(by, "data.view", "see the data store");
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Map<String, String>> entries = ctx.folderEntries();
        for (Map<String, Object> r : db.query("SELECT id, name, folder, description, max_mb, created, created_by FROM buckets ORDER BY name")) {
            String access = access(by, r, entries);
            if (!ctx.atLeast(access, "view")) continue;   // manage review SD1
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("can_edit", ctx.can(by, "data.edit") && ctx.atLeast(access, "edit"));
            m.put("can_manage", ctx.can(by, "data.manage") && ctx.atLeast(access, "manage"));
            long[] n = usage((String) r.get("id"));
            m.put("files", n[0]); m.put("bytes", n[1]);
            out.add(m);
        }
        return out;
    }

    private long[] usage(String bucketId) {
        Path d = root.resolve(bucketId);
        if (!Files.isDirectory(d)) return new long[2];
        try (Stream<Path> s = Files.walk(d)) {
            long[] n = new long[2];
            s.filter(Files::isRegularFile).forEach(p -> { n[0]++; try { n[1] += Files.size(p); } catch (IOException ignored) { } });
            return n;
        } catch (IOException e) { return new long[2]; }
    }

    private static int megabytes(Object v) {
        try { return (int) Double.parseDouble(String.valueOf(v).strip()); }
        catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", "The most a file may hold is a number of MB, not '" + v + "'", "Give a whole number from 1 to " + MAX_MB + "."); }
    }

    public Map<String, Object> saveBucket(User by, String id, Map<String, Object> b, String ip) {
        ctx.require(by, "data.manage", "define storage buckets");
        String n = name(b.get("name"), "bucket"), f = folder(b.get("folder"));
        requireFolder(by, Map.of("folder", f), "manage", "keep buckets there");
        String desc = b.get("description") == null ? null : String.valueOf(b.get("description")).trim();
        if (desc != null && desc.length() > 500) throw new OoaException("CR.BAD_INPUT", "The description is up to 500 characters");
        int mb = b.get("max_mb") == null || String.valueOf(b.get("max_mb")).isBlank() ? DEFAULT_MB : megabytes(b.get("max_mb"));
        if (mb < 1 || mb > MAX_MB) throw new OoaException("CR.BAD_INPUT", "A file is up to between 1 and " + MAX_MB + " MB");
        if (db.one("SELECT id FROM buckets WHERE LOWER(name) = ? AND id <> ?", n.toLowerCase(Locale.ROOT), id == null ? "" : id) != null)
            throw new OoaException("CR.CONFLICT", "A bucket is already called '" + n + "'", "Choose another name, or open the one that has it.");
        if (id == null || db.one("SELECT id FROM buckets WHERE id = ? AND folder = ?", id, f) == null) ctx.requireFolderExists(f);
        String bid = id == null ? id("bkt") : id;
        if (id == null) db.update("INSERT INTO buckets (id, name, folder, description, max_mb, created, created_by) VALUES (?,?,?,?,?,?,?)", bid, n, f, desc, mb, now(), by.username());
        else {
            Map<String, Object> old = db.one("SELECT id, name, folder FROM buckets WHERE id = ?", id);
            if (old == null) throw notFound("Bucket " + id);
            requireFolder(by, old, "manage", "change this bucket");
            if (!String.valueOf(old.get("name")).equalsIgnoreCase(n)) refuseWhileUsed(by, "bucket", (String) old.get("name"), "rename it");
            db.update("UPDATE buckets SET name = ?, folder = ?, description = ?, max_mb = ? WHERE id = ?", n, f, desc, mb, id);
        }
        ctx.audit(by.username(), id == null ? "data.bucket_create" : "data.bucket_update", "bucket", bid, Map.of("name", n, "folder", f), "ok", ip);
        return bucket(bid);
    }

    public void deleteBucket(User by, String id, String ip) {
        ctx.require(by, "data.manage", "define storage buckets");
        Map<String, Object> b = bucket(id);
        requireFolder(by, b, "manage", "delete this bucket");
        refuseWhileUsed(by, "bucket", (String) b.get("name"), "delete it");
        long[] n = usage((String) b.get("id"));
        db.update("DELETE FROM buckets WHERE id = ?", b.get("id"));
        deleteTree(root.resolve((String) b.get("id")));
        ctx.audit(by.username(), "data.bucket_delete", "bucket", (String) b.get("id"), Map.of("name", b.get("name"), "files", n[0]), "ok", ip);
    }

    private static void deleteTree(Path d) {
        if (!Files.exists(d)) return;
        try (Stream<Path> s = Files.walk(d)) { s.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.delete(p); } catch (IOException ignored) { } }); }
        catch (IOException ignored) { }
    }

    /** A file's place in its bucket: parts of letters, digits, spaces and _ . ( ) @ + -, separated by /. */
    static String filePath(Object raw) {
        String p = raw == null ? "" : String.valueOf(raw).trim().replace('\\', '/').replaceAll("^/+", "");
        if (p.isEmpty() || p.length() > 400) throw new OoaException("DATA.BAD_PATH", "Give the file's path in the bucket (up to 400 characters)", "Give a path inside the bucket, without .. or a leading /.");
        for (String part : p.split("/")) if (!FILE_PART.matcher(part).matches() || part.equals(".") || part.equals(".."))
            throw new OoaException("DATA.BAD_PATH", "The path '" + p + "' is not allowed", "Use letters, digits, spaces and _ . ( ) @ + -, with / between folders.");
        return p;
    }

    private Path file(Map<String, Object> b, String path) {
        Path base = root.resolve((String) b.get("id")).normalize(), p = base.resolve(filePath(path)).normalize();
        if (!p.startsWith(base)) throw new OoaException("DATA.BAD_PATH", "The path leaves the bucket", "Give a path inside the bucket, without .. or a leading /.");
        return p;
    }

    List<Map<String, Object>> files(Map<String, Object> b, String prefix) {
        Path base = root.resolve((String) b.get("id"));
        List<Map<String, Object>> out = new ArrayList<>();
        if (!Files.isDirectory(base)) return out;
        String pre = prefix == null ? "" : prefix.trim().replace('\\', '/').replaceAll("^/+", "");
        try (Stream<Path> s = Files.walk(base)) {
            s.filter(Files::isRegularFile).sorted().forEach(p -> {
                String rel = base.relativize(p).toString().replace('\\', '/');
                if (!rel.startsWith(pre) || rel.endsWith(".part")) return;
                try { out.add(Map.of("path", rel, "bytes", Files.size(p), "modified", Files.getLastModifiedTime(p).toInstant().toString())); } catch (IOException ignored) { }
            });
        } catch (IOException e) { throw new UncheckedIOException(e); }
        return out;
    }

    Map<String, Object> put(Map<String, Object> b, String path, byte[] content, boolean overwrite) {
        long max = ((Number) b.get("max_mb")).longValue() * 1024 * 1024;
        if (content.length > max) throw new OoaException("DATA.TOO_LARGE", "Files in the bucket " + b.get("name") + " are up to " + b.get("max_mb") + " MB", "Store less in one record or file, or put large files in a share.");
        Path p = file(b, path);
        if (!overwrite && Files.exists(p)) throw new OoaException("DATA.EXISTS", "The bucket " + b.get("name") + " already has " + filePath(path), "Turn on Replace, or choose another path.");
        try {
            Files.createDirectories(p.getParent());
            Path tmp = p.resolveSibling(p.getFileName() + ".part");
            Files.write(tmp, content);
            Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) { throw new OoaException("DATA.IO", "Cannot save the file: " + e.getMessage(), "Check that the server's data folder has space and that the service account may read and write there.", true, null); }
        return Map.of("path", filePath(path), "bytes", content.length);
    }

    byte[] get(Map<String, Object> b, String path) {
        Path p = file(b, path);
        if (!Files.isRegularFile(p)) throw new OoaException("DATA.NOT_FOUND", "The bucket " + b.get("name") + " has no file " + filePath(path), "Check the record's id or the file's path; it may have been deleted.");
        try { return Files.readAllBytes(p); } catch (IOException e) { throw new OoaException("DATA.IO", "Cannot read the file: " + e.getMessage(), "Check that the server's data folder has space and that the service account may read and write there.", true, null); }
    }

    boolean deleteFile(Map<String, Object> b, String path) {
        try { return Files.deleteIfExists(file(b, path)); } catch (IOException e) { throw new OoaException("DATA.IO", "Cannot delete the file: " + e.getMessage(), "Check that the server's data folder has space and that the service account may read and write there.", true, null); }
    }

    // console: files
    public List<Map<String, Object>> files(User by, String bucketId, String prefix) {
        ctx.require(by, "data.view", "see the data store");
        Map<String, Object> b = bucket(bucketId);
        requireFolder(by, b, "view", "see this bucket's files");
        return files(b, prefix);
    }

    public Map<String, Object> upload(User by, String bucketId, String path, byte[] content, String ip) {
        ctx.require(by, "data.edit", "change files in storage buckets");
        Map<String, Object> b = bucket(bucketId);
        requireFolder(by, b, "edit", "change this bucket's files");
        Map<String, Object> r = put(b, path, content, true);
        ctx.audit(by.username(), "data.file_upload", "bucket", (String) b.get("id"), Map.of("path", r.get("path"), "bytes", content.length), "ok", ip);
        return r;
    }

    public byte[] download(User by, String bucketId, String path) {
        ctx.require(by, "data.view", "see the data store");
        Map<String, Object> b = bucket(bucketId);
        requireFolder(by, b, "view", "see this bucket's files");
        return get(b, path);
    }

    public void removeFile(User by, String bucketId, String path, String ip) {
        ctx.require(by, "data.edit", "change files in storage buckets");
        Map<String, Object> b = bucket(bucketId);
        requireFolder(by, b, "edit", "change this bucket's files");
        if (!deleteFile(b, path)) throw notFound("File " + path);
        ctx.audit(by.username(), "data.file_delete", "bucket", (String) b.get("id"), Map.of("path", filePath(path)), "ok", ip);
    }

    // ===================== for runs (through the Bot Agent) =====================

    /** The run may use an entity or bucket kept for its folder (or one for every folder). */
    static void checkFolder(Map<String, Object> run, Map<String, Object> thing, String what) {
        String f = (String) thing.get("folder");
        String path = String.valueOf(run.get("bot_path"));
        if (f != null && !f.isEmpty() && !path.startsWith(f + "/"))
            throw new OoaException("CR.FORBIDDEN", "The " + what + " " + thing.get("name") + " is only for agents in " + f, "Move the agent into " + f + ", or ask an administrator to change the " + what + "'s folder.");
    }

    /**
     * A running run asks the data store: {op, entity | bucket, ...}. The run must be this runner's and running; who
     * changed a record is the run's user, through the agent.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> forRun(Map<String, Object> device, Map<String, Object> body) {
        Map<String, Object> run = ctx.runOfDevice(device, (String) body.get("run_id"));
        if (!"running".equals(run.get("status"))) throw new OoaException("CR.FORBIDDEN", "Only running agents can use the data store", "Use this from a step of a running agent.");
        String who = ModuleContext.fitActor("agent:" + run.get("bot_path") + " for " + (run.get("run_as") != null ? run.get("run_as") : run.get("requested_by")), 80);   // created_by and updated_by
        Map<String, Object> r = body.get("request") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        String op = String.valueOf(r.get("op"));
        if (List.of("upload", "download", "list_files", "delete_file").contains(op)) {
            Map<String, Object> b = bucket(String.valueOf(r.get("bucket")));
            checkFolder(run, b, "bucket");
            return switch (op) {
                case "upload" -> put(b, String.valueOf(r.get("path")), Base64.getDecoder().decode(String.valueOf(r.get("content"))), !Boolean.FALSE.equals(r.get("overwrite")));
                case "download" -> Map.of("content", Base64.getEncoder().encodeToString(get(b, String.valueOf(r.get("path")))));
                case "list_files" -> Map.of("files", files(b, r.get("prefix") == null ? "" : String.valueOf(r.get("prefix"))));
                default -> Map.of("deleted", deleteFile(b, String.valueOf(r.get("path"))));
            };
        }
        Map<String, Object> e = entity(String.valueOf(r.get("entity")));
        checkFolder(run, e, "entity");
        Map<String, Object> data = r.get("data") instanceof Map<?, ?> d ? (Map<String, Object>) d : Map.of();
        String id = r.get("id") == null ? null : String.valueOf(r.get("id"));
        return switch (op) {
            case "create" -> create(e, data, who);
            case "update" -> change(e, id, data, who, false);
            case "get" -> record(e, id);
            case "delete" -> Map.of("deleted", remove(e, id, who));
            case "query" -> query(e, r.get("filters") instanceof List<?> l ? (List<Object>) l : List.of(), (String) r.get("sort"), Boolean.TRUE.equals(r.get("descending")),
                r.get("limit") instanceof Number n ? n.intValue() : 1000, r.get("offset") instanceof Number n ? n.intValue() : 0, null);
            default -> throw new OoaException("CR.BAD_INPUT", "Unknown data store operation " + op);
        };
    }
}
