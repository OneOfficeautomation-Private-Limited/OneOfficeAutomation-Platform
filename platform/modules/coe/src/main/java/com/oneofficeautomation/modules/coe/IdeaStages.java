package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import java.util.*;

import static com.oneofficeautomation.modules.coe.IdeaConfig.*;

/**
 * The workflow of automation ideas (C4/C14, X2; the workflow plan of 21 Dec 2026, W1-W8): a list of stages in
 * Workflow settings instead of statuses fixed in code. Each stage has:
 * <ul>
 * <li>key (kept on the idea), name, colour, and kind: open, approved, building, testing, live or closed (what the stage
 * rail's groups, the board, the report and Start building understand by it);</li>
 * <li>who works on it: the permission it needs ({@code acts}: assess, build, test, manage, or empty: only the assignee
 * and the people named), the roles, teams and people named ({@code actors}) and the default assignee when an idea comes
 * in ({@code assignee}: a principal, or builder, owner or submitter for the idea's own people);</li>
 * <li>the moves it allows ({@code moves}: each a stage and its action, forward, back, reject, hold, withdraw,
 * decommission or reopen), the exit checks an idea must pass before it moves forward ({@code checks}: score, agent,
 * test_passed, signed_off), an optional time limit in days, and an optional approval before an idea comes in.</li>
 * </ul>
 * The default list is Submitted, Assessing, Approved, Building, SIT, UAT, Live and the closed stages Rejected, On hold,
 * Withdrawn and Decommissioned. Ideas made before keep their stage (the first seven keys are unchanged).
 */
public final class IdeaStages {
    public static final List<String> KINDS = List.of("open", "approved", "building", "testing", "live", "closed");
    public static final List<String> ACTIONS = List.of("forward", "back", "reject", "hold", "withdraw", "decommission", "reopen");
    /** Actions that need a reason (kept in the history and told to the people involved). */
    public static final Set<String> NEED_REASON = Set.of("back", "reject", "hold", "withdraw", "decommission", "reopen", "move");
    public static final List<String> ACTS = List.of("", "assess", "build", "test", "manage");
    public static final List<String> CHECKS = List.of("score", "agent", "test_passed", "signed_off");
    /** Colours a stage may have (the console's palette names); a #rrggbb value is also accepted. */
    public static final List<String> COLOURS = List.of("blue", "teal", "green", "amber", "red", "violet", "sky", "gold", "grey", "navy");

    private final ModuleContext ctx;
    private final IdeaConfig config;

    public IdeaStages(ModuleContext ctx, IdeaConfig config) {
        this.ctx = ctx;
        this.config = config;
        config.part("stages", defaults(), IdeaStages::check);
    }

    static Map<String, Object> move(String to, String action) { return new LinkedHashMap<>(Map.of("to", to, "action", action)); }

    static Map<String, Object> stage(String key, String name, String colour, String kind, String acts, String assignee, Integer limitDays,
                                     List<String> checks, List<Map<String, Object>> moves) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("key", key); s.put("name", name); s.put("colour", colour); s.put("kind", kind);
        s.put("acts", acts); s.put("actors", ""); s.put("assignee", assignee);
        s.put("approval", false); s.put("approvers", "");
        s.put("limit_days", limitDays); s.put("checks", checks); s.put("moves", moves);
        return s;
    }

    /** The default workflow (W1/W2). */
    static List<Map<String, Object>> defaults() {
        return List.of(
            stage("submitted", "Submitted", "blue", "open", "assess", "", 5, List.of(),
                List.of(move("assessing", "forward"), move("on_hold", "hold"), move("rejected", "reject"), move("withdrawn", "withdraw"))),
            stage("assessing", "Assessing", "amber", "open", "assess", "", 10, List.of("score"),
                List.of(move("approved", "forward"), move("submitted", "back"), move("on_hold", "hold"), move("rejected", "reject"), move("withdrawn", "withdraw"))),
            stage("approved", "Approved", "teal", "approved", "assess", "", 10, List.of(),
                List.of(move("building", "forward"), move("assessing", "back"), move("on_hold", "hold"), move("rejected", "reject"))),
            stage("building", "Building", "violet", "building", "build", "builder", 20, List.of("agent"),
                List.of(move("sit", "forward"), move("approved", "back"), move("on_hold", "hold"), move("rejected", "reject"))),
            stage("sit", "SIT", "sky", "testing", "test", "", 5, List.of("test_passed"),
                List.of(move("uat", "forward"), move("building", "back"), move("on_hold", "hold"))),
            stage("uat", "UAT", "gold", "testing", "", "owner", 10, List.of("signed_off"),
                List.of(move("live", "forward"), move("building", "back"), move("sit", "back"), move("on_hold", "hold"))),
            stage("live", "Live", "green", "live", "manage", "builder", null, List.of(),
                List.of(move("building", "back"), move("decommissioned", "decommission"))),
            stage("rejected", "Rejected", "red", "closed", "manage", "", null, List.of(), List.of(move("submitted", "reopen"))),
            stage("on_hold", "On hold", "grey", "closed", "assess", "", null, List.of(), List.of(move("rejected", "reject"))),
            stage("withdrawn", "Withdrawn", "grey", "closed", "manage", "", null, List.of(), List.of(move("submitted", "reopen"))),
            stage("decommissioned", "Decommissioned", "navy", "closed", "manage", "", null, List.of(), List.of()));
    }

    @SuppressWarnings("unchecked")
    static Object check(Object raw) {
        List<Object> in = listOf(raw, "the stages", 30);
        if (in.isEmpty()) throw bad("Keep at least one stage");
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> keys = new LinkedHashSet<>();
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
            String acts = str(m.get("acts"), "the permission it needs", 20, false);
            if (!ACTS.contains(acts)) throw bad("A stage needs one of the permissions assess, build, test or manage, or none (only its assignee and the people named)");
            // "movers" was the name before the workflow (20 Dec 2026)
            String actors = principals(m.containsKey("actors") ? m.get("actors") : m.get("movers"));
            String assignee = str(m.get("assignee"), "the default assignee", 300, false);
            if (!assignee.isEmpty() && !List.of("builder", "owner", "submitter").contains(assignee)) assignee = principals(assignee);
            if (assignee.contains(",")) throw bad("A stage's default assignee is one person, team or role");
            Integer limit = intIn(m.get("limit_days"), "the time limit", 1, 3650, false);
            List<String> checks = new ArrayList<>();
            if (m.get("checks") != null) for (Object c : listOf(m.get("checks"), "the exit checks", 10)) {
                String k = String.valueOf(c);
                if (!CHECKS.contains(k)) throw bad("An exit check is one of " + String.join(", ", CHECKS));
                if (!checks.contains(k)) checks.add(k);
            }
            Map<String, Object> s = stage(key, name, colour, kind, acts, assignee, limit, checks, new ArrayList<>());
            s.put("actors", actors);
            boolean approval = bool(m.get("approval"), false);
            s.put("approval", approval);
            String approvers = str(m.get("approvers"), "the approvers", 1000, false);
            approvers = approvers.equals("owner") ? "owner" : principals(approvers);
            if (approval && approvers.isEmpty()) approvers = "role:admin";
            s.put("approvers", approvers);
            List<Map<String, Object>> moves = (List<Map<String, Object>>) s.get("moves");
            if (m.get("moves") != null) for (Object mo : listOf(m.get("moves"), "the moves", 20)) {
                Map<String, Object> mm = mapOf(mo, "a move");
                String to = str(mm.get("to"), "the stage a move goes to", 20, true);
                String action = str(mm.get("action"), "the move's action", 20, false);
                if (action.isEmpty()) action = "forward";
                if (!ACTIONS.contains(action)) throw bad("A move's action is one of " + String.join(", ", ACTIONS));
                if (to.equals(key)) throw bad("A stage cannot move to itself");
                for (Map<String, Object> x : moves) if (x.get("to").equals(to)) throw bad("The stage " + name + " lists the move to " + to + " twice");
                moves.add(move(to, action));
            }
            out.add(s);
        }
        // every move goes to a stage on the list
        for (Map<String, Object> s : out)
            for (Map<String, Object> mv : (List<Map<String, Object>>) s.get("moves"))
                if (!keys.contains(String.valueOf(mv.get("to")))) throw bad("The stage " + s.get("name") + " moves to " + mv.get("to") + ", which is not on the list");
        if ("closed".equals(out.get(0).get("kind"))) throw bad("The first stage, where new ideas start, cannot be a closed one");
        return out;
    }

    /** A list of people, roles and teams (user:x, role:y, team:z, comma-separated), as the principal picker writes it. */
    static String principals(Object raw) {
        String s = raw instanceof List<?> l ? String.join(",", l.stream().map(String::valueOf).toList()) : str(raw, "who", 1000, false);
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

    /** The move from one stage to another, as the workflow lists it, or null. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> moveOf(String from, String to) {
        Map<String, Object> s = find(from);
        if (s == null) return null;
        for (Map<String, Object> m : (List<Map<String, Object>>) s.getOrDefault("moves", List.of())) if (to.equals(m.get("to"))) return m;
        return null;
    }

    /** Whether the person is one of the principals listed. */
    public boolean named(User u, String list) {
        if (list == null || list.isBlank()) return false;
        List<String> mine = ctx.principalsOf(u.username(), u.role());
        for (String p : list.split(",")) if (mine.contains(p.trim())) return true;
        return false;
    }

    /** Whether the person has the permission a stage needs (empty: nobody by permission alone). */
    public boolean hasActs(User u, Map<String, Object> stage) {
        String acts = String.valueOf(stage.getOrDefault("acts", ""));
        return !acts.isEmpty() && ctx.can(u, "ideas." + acts);
    }

    /**
     * Whether the person works on an idea in its stage (R2): ideas.manage always; otherwise the stage's permission
     * and being its assignee or one of the people the stage names, or, while nobody is assigned or named, the
     * permission alone. A stage that needs no permission is worked on by its assignee and the people named only.
     */
    public boolean mayAct(User u, Map<String, Object> idea, Map<String, Object> stage) {
        if (ctx.can(u, "ideas.manage")) return true;
        if (stage == null) return false;
        String assignee = idea.get("assignee") == null ? "" : String.valueOf(idea.get("assignee"));
        String actors = String.valueOf(stage.getOrDefault("actors", ""));
        boolean mine = named(u, assignee) || named(u, actors);
        if (String.valueOf(stage.getOrDefault("acts", "")).isEmpty()) return mine;
        if (!hasActs(u, stage)) return false;
        return mine || (assignee.isBlank() && actors.isBlank());
    }
}
