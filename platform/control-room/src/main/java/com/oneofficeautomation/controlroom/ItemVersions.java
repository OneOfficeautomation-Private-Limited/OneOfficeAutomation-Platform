package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/**
 * Manage review 22 Dec 2026 (SD5): earlier values of shared things (shared values, app connections, data store
 * records), kept as version rows so a person sees the history in the item's dialog and restores one. Every save and
 * delete adds the state it left (a delete keeps the last value), and the first change of an item made before versions
 * existed keeps its earlier state first. At most {@link #KEEP} rows per item; older ones are removed.
 */
public final class ItemVersions {
    public static final int KEEP = 50;
    /** The largest value kept (characters of JSON); a larger one is kept as a note without the value. */
    static final int MAX_JSON = 200_000;

    private final Db db;

    public ItemVersions(Db db) { this.db = db; }

    /**
     * Keeps a version: the value the item has after the action (create, update, restore) or had before it (delete).
     * {@code before} is the item's state before this change, kept first when the item has no versions yet.
     */
    public void keep(String kind, String key, Object before, Object value, String action, String by) {
        if (before != null && db.one("SELECT id FROM item_versions WHERE kind = ? AND item_key = ? LIMIT 1", kind, key) == null)
            insert(kind, key, "earlier", before, null, ControlRoom.now().minusMillis(1));
        // a change in the same millisecond as the last one is kept just after it, so the history stays in order
        java.time.Instant at = ControlRoom.now();
        Map<String, Object> last = db.one("SELECT changed FROM item_versions WHERE kind = ? AND item_key = ? ORDER BY changed DESC LIMIT 1", kind, key);
        if (last != null) {
            java.time.Instant after = java.time.Instant.parse(String.valueOf(last.get("changed"))).plusMillis(1);
            if (after.isAfter(at)) at = after;
        }
        insert(kind, key, action, value, by, at);
        List<Map<String, Object>> rows = db.query("SELECT id FROM item_versions WHERE kind = ? AND item_key = ? ORDER BY changed DESC, id DESC", kind, key);
        for (int i = KEEP; i < rows.size(); i++) db.update("DELETE FROM item_versions WHERE id = ?", rows.get(i).get("id"));
    }

    private void insert(String kind, String key, String action, Object value, String by, java.time.Instant at) {
        String json = JsonLite.write(value);
        if (json.length() > MAX_JSON) json = JsonLite.write(Map.of("$too_large", json.length()));
        db.update("INSERT INTO item_versions (id, kind, item_key, action, json_value, changed, changed_by) VALUES (?,?,?,?,?,?,?)",
                ControlRoom.id("ver"), kind, key, action, json, at, by);
    }

    /** The item's versions, newest first: {id, action, value, changed, changed_by}. */
    public List<Map<String, Object>> list(String kind, String key) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id, action, json_value, changed, changed_by FROM item_versions WHERE kind = ? AND item_key = ? ORDER BY changed DESC, id DESC", kind, key))
            out.add(row(r));
        return out;
    }

    /** One version of the item, or CR.NOT_FOUND. */
    public Map<String, Object> get(String kind, String key, String id) {
        Map<String, Object> r = db.one("SELECT id, action, json_value, changed, changed_by FROM item_versions WHERE kind = ? AND item_key = ? AND id = ?", kind, key, id);
        if (r == null) throw new OoaException("CR.NOT_FOUND", "That earlier version is not kept any more", "Reload the history and choose another version; only the last " + KEEP + " are kept.");
        Map<String, Object> m = row(r);
        if (m.get("value") instanceof Map<?, ?> v && v.containsKey("$too_large"))
            throw new OoaException("CR.TOO_LARGE", "That version was too large to keep, so it cannot be restored", "Choose another version.");
        return m;
    }

    /** Removes an item's versions (when the thing it belongs to goes for good, such as a data store entity). */
    public void forget(String kind, String keyPrefix) {
        db.update("DELETE FROM item_versions WHERE kind = ? AND (item_key = ? OR item_key LIKE ? ESCAPE '!')", kind, keyPrefix, Db.likeBelow(keyPrefix));
    }

    private static Map<String, Object> row(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("action", r.get("action"));
        m.put("value", JsonLite.parse((String) r.get("json_value")));
        m.put("changed", r.get("changed") == null ? null : String.valueOf(r.get("changed")));
        m.put("changed_by", r.get("changed_by"));
        return m;
    }
}
