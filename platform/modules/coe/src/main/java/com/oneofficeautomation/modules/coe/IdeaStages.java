package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import java.util.*;

import static com.oneofficeautomation.modules.coe.IdeaConfig.*;

/**
 * The pipeline stages of automation ideas (C4/C14, X2): a list in Settings instead of one fixed in code. Each stage has
 * a key (kept on the idea), a name, its place in the list, a colour, a kind (open, approved, building, live or closed:
 * what the board, the report and Start building understand by it), who may move ideas into it (empty: everyone who
 * assesses ideas) and, optionally, an approval: moving an idea into the stage then asks the approvers in the Task inbox
 * first. The default list is today's seven statuses, so nothing changes until someone edits it.
 */
public final class IdeaStages {
    public static final List<String> KINDS = List.of("open", "approved", "building", "live", "closed");
    /** Colours a stage may have (the console's palette names); a #rrggbb value is also accepted. */
    public static final List<String> COLOURS = List.of("blue", "teal", "green", "amber", "red", "violet", "grey");

    private final ModuleContext ctx;
    private final IdeaConfig config;

    public IdeaStages(ModuleContext ctx, IdeaConfig config) {
        this.ctx = ctx;
        this.config = config;
        config.part("stages", defaults(), IdeaStages::check);
    }

    static Map<String, Object> stage(String key, String name, String colour, String kind) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("key", key); s.put("name", name); s.put("colour", colour); s.put("kind", kind); s.put("movers", ""); s.put("approval", false); s.put("approvers", "");
        return s;
    }

    /** Today's seven statuses, in today's order. */
    static List<Map<String, Object>> defaults() {
        return List.of(stage("submitted", "Submitted", "blue", "open"), stage("assessing", "Assessing", "amber", "open"),
                stage("approved", "Approved", "teal", "approved"), stage("building", "Building", "violet", "building"),
                stage("live", "Live", "green", "live"), stage("rejected", "Rejected", "red", "closed"), stage("on_hold", "On hold", "grey", "closed"));
    }

    static Object check(Object raw) {
        List<Object> in = listOf(raw, "the stages", 30);
        if (in.isEmpty()) throw bad("Keep at least one stage");
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (Object o : in) {
            Map<String, Object> m = mapOf(o, "a stage");
            String name = str(m.get("name"), "each stage a name", 60, true);
            String key = str(m.get("key"), "the stage key", 20, false);
            if (key.isEmpty()) key = keyOf(name, 20);
            if (!key.matches("[a-z0-9_]{1,20}")) throw bad("A stage key is lower-case letters, digits and _ (up to 20)");
            if (!keys.add(key)) throw bad("Two stages have the key " + key);
            String kind = str(m.get("kind"), "the stage kind", 20, false);
            if (kind.isEmpty()) kind = "open";
            if (!KINDS.contains(kind)) throw bad("A stage kind is one of " + String.join(", ", KINDS));
            String colour = str(m.get("colour"), "the colour", 20, false);
            if (colour.isEmpty()) colour = "blue";
            if (!COLOURS.contains(colour) && !colour.matches("#[0-9a-fA-F]{6}")) throw bad("A stage colour is one of " + String.join(", ", COLOURS) + " or #rrggbb");
            Map<String, Object> s = stage(key, name, colour, kind);
            s.put("movers", principals(m.get("movers")));
            boolean approval = bool(m.get("approval"), false);
            s.put("approval", approval);
            String approvers = principals(m.get("approvers"));
            if (approval && approvers.isEmpty()) approvers = "role:admin";
            s.put("approvers", approvers);
            out.add(s);
        }
        return out;
    }

    /** A list of people, roles and teams (user:x, role:y, team:z, comma-separated), as the principal picker writes it. */
    static String principals(Object raw) {
        String s = str(raw, "who", 1000, false);
        List<String> out = new ArrayList<>();
        for (String p : s.split(",")) {
            String t = p.trim();
            if (t.isEmpty()) continue;
            if (!t.matches("(user|role|team):[^,]{1,120}")) throw bad("Name people, roles and teams as user:NAME, role:NAME or team:NAME");
            if (!out.contains(t)) out.add(t);
        }
        return String.join(",", out);
    }

    public List<Map<String, Object>> list() { return config.list("stages"); }

    public Map<String, Object> find(String key) {
        for (Map<String, Object> s : list()) if (s.get("key").equals(key)) return s;
        return null;
    }

    /** The first stage (new ideas start there). */
    public String first() { return String.valueOf(list().get(0).get("key")); }

    /** The first stage of a kind, or null. */
    public String firstOfKind(String kind) {
        for (Map<String, Object> s : list()) if (kind.equals(s.get("kind"))) return String.valueOf(s.get("key"));
        return null;
    }

    /** The kind of a stage; an idea in a stage since removed counts as open. */
    public String kindOf(String key) {
        Map<String, Object> s = find(key);
        return s == null ? "open" : String.valueOf(s.get("kind"));
    }

    /** Whether the person is one of the principals listed. */
    public boolean named(User u, String list) {
        if (list == null || list.isBlank()) return false;
        List<String> mine = ctx.principalsOf(u.username(), u.role());
        for (String p : list.split(",")) if (mine.contains(p.trim())) return true;
        return false;
    }

    /** Whether the person may move ideas into the stage: they assess ideas, and the stage names them (or names no one). */
    public boolean mayMoveInto(User u, Map<String, Object> stage) {
        if (!ctx.can(u, "ideas.manage")) return false;
        String movers = String.valueOf(stage.getOrDefault("movers", ""));
        return movers.isBlank() || named(u, movers);
    }
}
