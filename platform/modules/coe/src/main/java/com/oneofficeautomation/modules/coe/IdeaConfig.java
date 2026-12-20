package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;
import java.util.function.Function;

import static com.oneofficeautomation.controlroom.module.ModuleContext.now;

/**
 * Automation ideas' own settings (Ideas page > Settings, 20 Dec 2026, C3-C6/C11/X2): one row per part in the table
 * idea_config, each a JSON value with its default in code, so nothing is fixed in a list and an organisation that never
 * opens Settings keeps today's behaviour. A part is registered with its default and its check ({@link #part}); other
 * classes of the module (stages, scoring, departments...) register theirs, and a part nobody registered is refused.
 * Changing a part needs ideas.configure (administrators by default) and is audited.
 */
public final class IdeaConfig {
    /** A registered part: its default and the check that returns the value to keep (or throws CR.BAD_INPUT). */
    record Part(Object fallback, Function<Object, Object> check) { }

    private final ModuleContext ctx;
    private final Map<String, Part> parts = new LinkedHashMap<>();

    public IdeaConfig(ModuleContext ctx) { this.ctx = ctx; }

    /** Registers a part of the settings with its default and its check. */
    public void part(String name, Object fallback, Function<Object, Object> check) { parts.put(name, new Part(fallback, check)); }

    /** A part's value: the saved one, or its default when none is saved (or the saved one no longer passes its check). */
    public Object get(String name) {
        Part p = parts.get(name);
        if (p == null) throw ModuleContext.notFound("The ideas setting " + name);
        Map<String, Object> r = ctx.db().one("SELECT content FROM idea_config WHERE name = ?", name);
        if (r == null || r.get("content") == null) return p.fallback();
        try { return p.check().apply(JsonLite.parse(String.valueOf(r.get("content")))); }
        catch (RuntimeException e) { return p.fallback(); }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> map(String name) { return (Map<String, Object>) get(name); }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> list(String name) { return (List<Map<String, Object>>) get(name); }

    /** Every part, as the Settings tab shows it. */
    public Map<String, Object> all() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : parts.keySet()) out.put(k, get(k));
        return out;
    }

    /** Saves the parts given (others are kept); null for a part puts its default back. */
    public Map<String, Object> save(User by, Map<String, Object> body, String ip) {
        ctx.require(by, "ideas.configure", "change the settings of automation ideas");
        Map<String, Object> keep = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : body.entrySet()) {
            Part p = parts.get(e.getKey());
            if (p == null) throw new OoaException("CR.BAD_INPUT", "There is no ideas setting " + e.getKey());
            keep.put(e.getKey(), e.getValue() == null ? null : p.check().apply(e.getValue()));
        }
        ctx.db().tx(() -> {
            for (Map.Entry<String, Object> e : keep.entrySet()) {
                ctx.db().update("DELETE FROM idea_config WHERE name = ?", e.getKey());
                if (e.getValue() != null)
                    ctx.db().update("INSERT INTO idea_config (name, content, updated, updated_by) VALUES (?,?,?,?)", e.getKey(), JsonLite.write(e.getValue()), now(), by.username());
            }
            return null;
        });
        ctx.audit(by.username(), "idea.settings", "ideas", null, Map.of("parts", new ArrayList<>(keep.keySet())), "ok", ip);
        return all();
    }

    // ---------- small checks the parts share ----------

    static OoaException bad(String message) { return new OoaException("CR.BAD_INPUT", message); }

    static String str(Object o, String what, int max, boolean required) {
        String s = o == null ? "" : String.valueOf(o).trim();
        if (required && s.isEmpty()) throw bad("Give " + what);
        if (s.length() > max) throw bad(capital(what) + " is up to " + max + " characters");
        return s;
    }

    static Integer intIn(Object o, String what, int min, int max, boolean required) {
        if (o == null || String.valueOf(o).isBlank()) { if (required) throw bad("Give " + what); return null; }
        long v;
        try { v = o instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(o).trim()); }
        catch (NumberFormatException e) { throw bad(capital(what) + " is a whole number"); }
        if (v < min || v > max) throw bad(capital(what) + " is from " + min + " to " + max);
        return (int) v;
    }

    static boolean bool(Object o, boolean dflt) {
        if (o == null) return dflt;
        if (o instanceof Boolean b) return b;
        String s = String.valueOf(o).trim();
        return s.equals("1") || s.equalsIgnoreCase("true");
    }

    @SuppressWarnings("unchecked")
    static List<Object> listOf(Object o, String what, int max) {
        if (!(o instanceof List<?> l)) throw bad(capital(what) + " is a list");
        if (l.size() > max) throw bad(capital(what) + " has at most " + max + " entries");
        return (List<Object>) l;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> mapOf(Object o, String what) {
        if (!(o instanceof Map<?, ?> m)) throw bad(capital(what) + " is not in the right form");
        return (Map<String, Object>) m;
    }

    /** A key from a name: lower case letters, digits and _, at most max characters. */
    static String keyOf(String name, int max) {
        String k = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        if (k.isEmpty()) k = "k";
        return k.length() > max ? k.substring(0, max) : k;
    }

    static String capital(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }
}
