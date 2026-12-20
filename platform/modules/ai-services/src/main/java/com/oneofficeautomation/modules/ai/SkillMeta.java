package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.now;

/**
 * What a Prompt Skill has besides its versioned definition (upgrade review 20 Dec 2026, B12, B14, B20), in the module's
 * own table ai_skill_meta: the display name people read (the code name stays what agents call), the live version agents
 * get (none: the newest, as before), and who it is shared with (roles, teams, people, folders). A skill without a row
 * behaves as it did before this table existed.
 */
final class SkillMeta {
    static final int MAX_DISPLAY = 200;
    private final Db db;

    SkillMeta(Db db) { this.db = db; }

    /** The skill's row, or an empty one: {display_name, live_version, share}. */
    Map<String, Object> of(String name) {
        Map<String, Object> r = db.one("SELECT display_name, live_version, shared_with FROM ai_skill_meta WHERE name = ?", name);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("display_name", r == null || r.get("display_name") == null ? "" : r.get("display_name"));
        out.put("live_version", r == null ? null : r.get("live_version"));
        out.put("share", r == null ? List.of() : shareOf(r.get("shared_with")));
        return out;
    }

    /** Every skill's row by name, read once (the list). */
    Map<String, Map<String, Object>> all() {
        Map<String, Map<String, Object>> out = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT name, display_name, live_version, shared_with FROM ai_skill_meta")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("display_name", r.get("display_name") == null ? "" : r.get("display_name"));
            m.put("live_version", r.get("live_version"));
            m.put("share", shareOf(r.get("shared_with")));
            out.put(String.valueOf(r.get("name")), m);
        }
        return out;
    }

    static List<String> shareOf(Object stored) {
        if (stored == null || String.valueOf(stored).isBlank()) return List.of();
        try {
            List<String> out = new ArrayList<>();
            if (JsonLite.parse(String.valueOf(stored)) instanceof List<?> l) for (Object o : l) out.add(String.valueOf(o));
            return out;
        } catch (RuntimeException e) { return List.of(); }
    }

    private void ensure(String name) {
        if (db.one("SELECT name FROM ai_skill_meta WHERE name = ?", name) == null)
            db.update("INSERT INTO ai_skill_meta (name, display_name, live_version, shared_with, updated) VALUES (?,?,?,?,?)", name, null, null, null, now());
    }

    static String checkDisplay(Object v) {
        String d = v == null ? "" : String.valueOf(v).strip();
        if (d.length() > MAX_DISPLAY) throw new OoaException("CR.BAD_INPUT", "The display name is up to " + MAX_DISPLAY + " characters");
        return d;
    }

    void setDisplay(String name, String display) {
        ensure(name);
        db.update("UPDATE ai_skill_meta SET display_name = ?, updated = ? WHERE name = ?", display.isEmpty() ? null : display, now(), name);
    }

    /** The live version: a number, or null to follow the newest. */
    void setLive(String name, Integer version) {
        ensure(name);
        db.update("UPDATE ai_skill_meta SET live_version = ?, updated = ? WHERE name = ?", version, now(), name);
    }

    void setShare(String name, List<String> share) {
        ensure(name);
        db.update("UPDATE ai_skill_meta SET shared_with = ?, updated = ? WHERE name = ?", share.isEmpty() ? null : JsonLite.write(share), now(), name);
    }

    void delete(String name) { db.update("DELETE FROM ai_skill_meta WHERE name = ?", name); }
}
