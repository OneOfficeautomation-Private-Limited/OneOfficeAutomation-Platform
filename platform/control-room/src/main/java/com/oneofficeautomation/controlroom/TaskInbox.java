package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.module.Times;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

import static com.oneofficeautomation.controlroom.ControlRoom.*;

/**
 * The Task inbox (kernel, docs/architecture/13-modules.md): people's tasks (human_tasks) from every source: workflow
 * forms, approvals and notifications (the orchestration module's engine), Document Automation's reviews, One Chat's
 * approvals, AI agents' requests. Assigned to people, roles or everyone with a permission (perm:); claimed, released and
 * completed here. Feature modules decide who sees their kinds (TaskKind) and act on their stages (TaskStage); the
 * workflow engine describes its tasks and continues when one is done (WorkflowTasks).
 */
public final class TaskInbox {
    private final ControlRoom cr;
    private final Db db;

    TaskInbox(ControlRoom cr) { this.cr = cr; this.db = cr.db; }

    /** The workflow engine's view of its tasks, when the orchestration module is installed. */
    private ModuleContext.WorkflowTasks workflowTasks() { return cr.modules == null ? null : cr.modules.workflowTasks; }


    public boolean assignedTo(String assignee, User u) {
        List<String> roles = cr.rolesOf(u.username(), u.role());
        List<String> stand = standingInFor(u);   // run review Q18: people who delegated their tasks to this person today
        for (String a : String.valueOf(assignee).split(",")) {
            String t = a.trim();
            if (t.equals("user:" + u.username()) || t.equals("role:*") || (t.startsWith("role:") && roles.contains(t.substring(5)))) return true;
            if (t.startsWith("user:") && stand.contains(t.substring(5))) return true;
            if (t.startsWith("perm:") && cr.can(u, t.substring(5))) return true;   // everyone with a permission (e.g. perm:docs.review)
        }
        return false;
    }

    private boolean mayAct(User u, Map<String, Object> t) {
        return ownTask(u, t) || (cr.can(u, "tasks.act_for") && othersMayAct(t));
    }

    /** The task is the person's: claimed by them, or (not claimed) given to them. */
    private boolean ownTask(User u, Map<String, Object> t) {
        if ("claimed".equals(t.get("status"))) return u.username().equals(t.get("claimed_by"));
        return assignedTo((String) t.get("assignee"), u);
    }

    /** Run review Q22: a workflow step may forbid acting on its task for someone else. */
    private static boolean othersMayAct(Map<String, Object> t) { return !(t.get("others_may_act") instanceof Number n && n.intValue() == 0); }

    /** Run review Q22: acting on a task that is not the person's own, by the tasks.act_for permission. */
    private boolean onBehalf(User u, Map<String, Object> t) { return !ownTask(u, t) && cr.can(u, "tasks.act_for"); }

    /** Run review Q22: whose task it is, for the record of an action taken on their behalf. */
    private static String whose(Map<String, Object> t) { return String.valueOf(t.get("claimed_by") != null ? t.get("claimed_by") : t.get("assignee")); }

    /** Run review Q24: a task shared by several people (a role, a permission, everyone, or a list) is taken when opened, unless its step says not. */
    static boolean takeOnOpen(Map<String, Object> t) {
        if (t.get("take_on_open") instanceof Number n && n.intValue() == 0) return false;
        String a = String.valueOf(t.get("assignee")).replace(" ", "");
        return !"notification".equals(t.get("kind")) && (a.contains(",") || !a.startsWith("user:"));
    }

    /** Run review Q24: who has a task open now (task id → person → when last seen), kept in memory for two minutes. */
    private final Map<String, Map<String, Instant>> looking = new java.util.concurrent.ConcurrentHashMap<>();

    /** Run review Q24: the person has the task open; returns the others who have it open too. */
    public List<String> look(User u, String taskId) {
        Map<String, Object> t = db.one("SELECT * FROM human_tasks WHERE id = ?", taskId);
        if (t == null) throw notFound("Task");
        if (!mayAct(u, t) && !assignedTo((String) t.get("assignee"), u)) throw denied("see this task");
        Instant now = now(), old = now.minusSeconds(120);
        Map<String, Instant> who = looking.computeIfAbsent(taskId, k -> new java.util.concurrent.ConcurrentHashMap<>());
        who.put(u.username(), now);
        who.values().removeIf(at -> at.isBefore(old));
        looking.values().removeIf(Map::isEmpty);
        return who.keySet().stream().filter(n -> !n.equals(u.username())).sorted().toList();
    }

    /** Run review Q23: keys never shown on a task (the engine's own), and names whose values are masked. */
    static final java.util.regex.Pattern SENSITIVE = java.util.regex.Pattern.compile("(?i).*(password|passwd|secret|token|api_?key|pin|iban|card_?number|cvv|ssn).*");

    /**
     * Run review Q23: the data a task shows: internal keys (starting with _) left out, and fields the form marks as
     * sensitive, or named like a password, secret, token or card number, masked.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> shownData(Object data, Object form) {
        if (!(data instanceof Map<?, ?> d)) return Map.of();
        Set<String> masked = new HashSet<>();
        if (form instanceof Map<?, ?> f && f.get("fields") instanceof List<?> fields)
            for (Object o : fields) if (o instanceof Map<?, ?> x && Boolean.TRUE.equals(x.get("sensitive")) && x.get("id") != null) masked.add(String.valueOf(x.get("id")));
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : d.entrySet()) {
            String k = String.valueOf(e.getKey());
            if (k.startsWith("_")) continue;
            out.put(k, e.getValue() != null && (masked.contains(k) || SENSITIVE.matcher(k).matches()) ? "••••••" : e.getValue());
        }
        return out;
    }

    /**
     * Run review Q14: an SQL condition for the tasks that are the person's (assigned to them, a role of theirs, everyone,
     * a permission they have, or claimed or completed by them), so the limit applies after it, not before.
     */
    String mineClause(User u, List<Object> params) {
        String list = "CONCAT(',', REPLACE(assignee, ' ', ''), ',')";
        List<String> any = new ArrayList<>();
        List<String> tokens = new ArrayList<>(List.of("user:" + u.username(), "role:*"));
        for (String r : cr.rolesOf(u.username(), u.role())) tokens.add("role:" + r);
        for (String d : standingInFor(u)) tokens.add("user:" + d);   // run review Q18: delegated to this person
        List<String> perms = cr.permissionsOf(u);
        if (perms.contains("*")) any.add(list + " LIKE '%,perm:%'");
        else for (String p : perms) tokens.add("perm:" + p);
        for (String t : tokens) { any.add(list + " LIKE ?"); params.add("%," + t + ",%"); }
        any.add("claimed_by = ?"); params.add(u.username());
        any.add("completed_by = ?"); params.add(u.username());
        return "(" + String.join(" OR ", any) + ")";
    }

    /** Tasks for the signed-in person: assigned to them or their role (administrators see all with all=true). */
    public List<Map<String, Object>> tasks(User u, String status, boolean all) { return tasks(u, status, all, 500, 0); }

    /** The same, a page at a time (limit 1 to 500, from offset). */
    public List<Map<String, Object>> tasks(User u, String status, boolean all, int limit, int offset) { return tasks(u, status, all, limit, offset, null, null); }

    /** Run review Q20: the sorts of the task list (due first when none is given). */
    static final Map<String, String> TASK_SORT = Map.of("due", "COALESCE(due, created)", "created", "created", "priority", "COALESCE(priority, 0)", "title", "title", "completed", "COALESCE(completed, created)");

    /**
     * Run review Q20: with a search (title, description, reference and the task's data, on the server) and a sort
     * (due, created, priority, title, completed; -name for descending).
     */
    public List<Map<String, Object>> tasks(User u, String status, boolean all, int limit, int offset, String search, String sort) {
        String st = status == null || status.isBlank() ? "open" : status;
        List<Map<String, Object>> out = new ArrayList<>();
        boolean admin = cr.can(u, "users.manage");
        List<Object> params = new ArrayList<>();
        String mineSql = admin && all ? "" : " AND " + mineClause(u, params);
        int n = Math.max(1, Math.min(500, limit)), from = Math.max(0, offset);
        List<Object> args = new ArrayList<>();
        if (!st.equals("open")) args.add(st);
        args.addAll(params);
        if (search != null && !search.isBlank()) {
            String like = "%" + search.strip().toLowerCase(Locale.ROOT) + "%";
            mineSql += " AND (LOWER(title) LIKE ? OR LOWER(COALESCE(description, '')) LIKE ? OR LOWER(COALESCE(data, '')) LIKE ?)";
            args.add(like); args.add(like); args.add(like);
        }
        String s = sort == null ? "" : sort;
        boolean desc = s.startsWith("-");
        String col = TASK_SORT.get(desc ? s.substring(1) : s);
        // a column is named once: SQL Server refuses the same one twice
        String order = col != null ? col + (desc ? " DESC" : "") + (col.equals("created") ? ", id" : ", created, id")
                : st.equals("open") ? "COALESCE(due, created), created, id" : "COALESCE(completed, created) DESC, id";
        String where = mineSql + " ORDER BY " + order + page(n, from);   // placeholders, a sort from TASK_SORT and numbers only
        List<Map<String, Object>> rows = st.equals("open")
                ? db.query("SELECT * FROM human_tasks WHERE status IN ('open', 'claimed')" + where, args.toArray())
                : st.equals("completed")   // run review Q17: Done holds cancelled tasks too, with who or what cancelled them
                ? db.query("SELECT * FROM human_tasks WHERE status IN (?, 'cancelled')" + where, args.toArray())
                : db.query("SELECT * FROM human_tasks WHERE status = ?" + where, args.toArray());
        List<String> stand = standingInFor(u);
        Map<String, Map<String, String>> folders = cr.folders.entries();
        Map<Object, Map<String, Object>> runs = new HashMap<>();   // each task's workflow, read once per run
        for (Map<String, Object> t : rows) {
            boolean mine = assignedTo((String) t.get("assignee"), u) || u.username().equals(t.get("claimed_by")) || u.username().equals(t.get("completed_by"));
            if (!mine && !(admin && all)) continue;
            if (!reviewVisible(u, t, folders)) continue;
            Map<String, Object> m = new LinkedHashMap<>(t);
            // where the task comes from (the workflow engine, a feature module: its name, reference and stage bar)
            ModuleContext.WorkflowTasks source = workflowTasks();
            if (t.get("workflow_run_id") != null && source != null) m.putAll(source.describe(t, runs));
            m.put("form", t.get("form") == null ? null : JsonLite.parse((String) t.get("form")));
            m.put("data", t.get("data") == null ? Map.of() : shownData(JsonLite.parse((String) t.get("data")), m.get("form")));   // run review Q23
            m.put("result", t.get("result") == null ? null : JsonLite.parse((String) t.get("result")));
            m.put("overdue", t.get("due") != null && "open,claimed".contains(String.valueOf(t.get("status"))) && Instant.parse(String.valueOf(t.get("due"))).isBefore(now()));
            m.put("at_risk", atRisk(t));   // run review Q20
            // run review Q18: a task seen through a delegation says whose it is
            String a = String.valueOf(t.get("assignee"));
            if (!assignedToSelf(a, u)) for (String d : stand) if (("," + a.replace(" ", "") + ",").contains(",user:" + d + ",")) { m.put("delegated_from", d); break; }
            m.put("can_act", mayAct(u, t) && Set.of("open", "claimed").contains(String.valueOf(t.get("status"))));
            if (onBehalf(u, t) && othersMayAct(t)) m.put("on_behalf_of", whose(t));   // run review Q22: the person acts for someone else, with a reason
            m.put("take_on_open", takeOnOpen(t));   // run review Q24
            m.remove("others_may_act");
            out.add(m);
        }
        return out;
    }

    private static String page(int limit, int offset) { return " LIMIT " + limit + " OFFSET " + offset; }

    public long openTaskCount(User u) {
        long n = 0;
        Map<String, Map<String, String>> folders = cr.folders.entries();
        List<Object> params = new ArrayList<>();
        String where = mineClause(u, params);
        for (Map<String, Object> t : db.query("SELECT kind, data, assignee, claimed_by, status FROM human_tasks WHERE status IN ('open', 'claimed') AND " + where, params.toArray()))
            if (("claimed".equals(t.get("status")) ? u.username().equals(t.get("claimed_by")) : assignedTo((String) t.get("assignee"), u)) && reviewVisible(u, t, folders)) n++;
        return n;
    }

    /** A module's task (Document Automation's reviews) shows only to whom its module says, such as people who may see its folder. */
    @SuppressWarnings("unchecked")
    private boolean reviewVisible(User u, Map<String, Object> t, Map<String, Map<String, String>> folders) {
        ModuleContext.TaskKind rules = cr.modules == null ? null : cr.modules.taskKind(String.valueOf(t.get("kind")));
        if (rules == null || t.get("data") == null) return true;
        Object data = JsonLite.parse((String) t.get("data"));
        return rules.visible(u, data instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of(), folders);
    }

    /** Run review Q20: an open task with a due time and less than a quarter of its time left (and not yet overdue). */
    static boolean atRisk(Map<String, Object> t) {
        if (t.get("due") == null || !"open,claimed".contains(String.valueOf(t.get("status")))) return false;
        Instant due = Instant.parse(String.valueOf(t.get("due"))), created = Instant.parse(String.valueOf(t.get("created"))), now = now();
        if (!due.isAfter(now)) return false;
        return Duration.between(now, due).toMillis() * 4 < Duration.between(created, due).toMillis();
    }

    /** Assigned to the person without a delegation. */
    private boolean assignedToSelf(String assignee, User u) {
        List<String> roles = cr.rolesOf(u.username(), u.role());
        for (String a : String.valueOf(assignee).split(",")) {
            String t = a.trim();
            if (t.equals("user:" + u.username()) || t.equals("role:*") || (t.startsWith("role:") && roles.contains(t.substring(5)))) return true;
            if (t.startsWith("perm:") && cr.can(u, t.substring(5))) return true;
        }
        return false;
    }

    // ----- run review Q18: reassign, forward, delegation -----

    /** The people whose tasks this person stands in for today (their delegation names this person or one of their roles). */
    List<String> standingInFor(User u) {
        String today = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString();
        List<String> out = new ArrayList<>();
        List<String> me = new ArrayList<>(List.of("user:" + u.username()));
        for (String r : cr.rolesOf(u.username(), u.role())) me.add("role:" + r);
        for (Map<String, Object> d : db.query("SELECT from_user, to_target FROM task_delegations WHERE starts <= ? AND ends >= ?", today, today))
            if (me.contains(String.valueOf(d.get("to_target"))) && !u.username().equals(d.get("from_user"))) out.add(String.valueOf(d.get("from_user")));
        return out;
    }

    /**
     * Gives an open task to another person or role with a reason. Forward: by someone the task is theirs to work on;
     * reassign: by an administrator (users.manage), for any task. The task goes back to open, unclaimed.
     */
    public void reassign(User u, String taskId, String to, String reason, String ip) {
        Map<String, Object> t = db.one("SELECT * FROM human_tasks WHERE id = ?", taskId);
        if (t == null) throw notFound("Task");
        if (!Set.of("open", "claimed").contains(String.valueOf(t.get("status")))) throw new OoaException("CR.CONFLICT", "This task is already " + t.get("status"), "Reload the Task inbox: someone else has acted on it.");
        boolean admin = cr.can(u, "users.manage");
        if (!admin && !mayAct(u, t)) throw denied("forward this task");
        String target = checkTarget(to);
        if (reason == null || reason.isBlank()) throw new OoaException("CR.BAD_INPUT", "Say why the task goes to someone else");
        if (db.update("UPDATE human_tasks SET assignee = ?, status = 'open', claimed_by = NULL WHERE id = ? AND status IN ('open', 'claimed')", target, taskId) == 0)
            throw new OoaException("CR.CONFLICT", "Someone else completed this task just now", "Reload the inbox.");
        Map<String, Object> detail = new LinkedHashMap<>(Map.of("from", String.valueOf(t.get("assignee")), "to", target, "reason", reason.strip().length() > 300 ? reason.strip().substring(0, 300) : reason.strip()));
        cr.audit.record(u.username(), admin && !mayAct(u, t) ? "task.reassign" : "task.forward", "task", taskId, detail, "ok", ip);
    }

    /** user:<name> of an enabled person, or role:<role>. */
    private String checkTarget(String to) {
        String v = to == null ? "" : to.strip();
        if (!v.contains(":")) v = "user:" + v;
        if (v.startsWith("user:")) {
            if (db.one("SELECT username FROM users WHERE username = ? AND enabled = TRUE", v.substring(5)) == null) throw notFound("User " + v.substring(5));
        } else if (!v.startsWith("role:") || v.length() < 6) throw new OoaException("CR.BAD_INPUT", "Give a user name, or role:<role>");
        else if (!v.equals("role:*") && !cr.roleExists(v.substring(5))) throw notFound("Role " + v.substring(5));
        return v;
    }

    /** A person's delegations (their own; administrators: everyone's with all). */
    public List<Map<String, Object>> delegations(User u, boolean all) {
        return all && cr.can(u, "users.manage") ? db.query("SELECT * FROM task_delegations ORDER BY starts DESC")
            : db.query("SELECT * FROM task_delegations WHERE from_user = ? ORDER BY starts DESC", u.username());
    }

    /** While away: the person's tasks also go to another person or a role from one day to another (at most a year). */
    public Map<String, Object> delegate(User u, Map<String, Object> b, String ip) {
        String target = checkTarget((String) b.get("to"));
        if (target.equals("user:" + u.username())) throw new OoaException("CR.BAD_INPUT", "Delegate to someone else");
        java.time.LocalDate s, e;
        try { s = java.time.LocalDate.parse(String.valueOf(b.get("starts"))); e = java.time.LocalDate.parse(String.valueOf(b.get("ends"))); }
        catch (RuntimeException x) { throw new OoaException("CR.BAD_INPUT", "Give the first and last day as YYYY-MM-DD"); }
        if (e.isBefore(s) || s.plusYears(1).isBefore(e)) throw new OoaException("CR.BAD_INPUT", "The last day is on or after the first, within a year");
        String reason = b.get("reason") instanceof String r && !r.isBlank() ? (r.strip().length() > 500 ? r.strip().substring(0, 500) : r.strip()) : null;
        String id = id("dlg");
        db.update("INSERT INTO task_delegations (id, from_user, to_target, starts, ends, reason, created) VALUES (?,?,?,?,?,?,?)", id, u.username(), target, s.toString(), e.toString(), reason, now());
        cr.audit.record(u.username(), "task.delegate", "user", u.username(), Map.of("to", target, "starts", s.toString(), "ends", e.toString()), "ok", ip);
        return Map.of("id", id);
    }

    public void endDelegation(User u, String id, String ip) {
        Map<String, Object> d = db.one("SELECT from_user FROM task_delegations WHERE id = ?", id);
        if (d == null) throw notFound("Delegation");
        if (!u.username().equals(d.get("from_user")) && !cr.can(u, "users.manage")) throw denied("end this delegation");
        db.update("DELETE FROM task_delegations WHERE id = ?", id);
        cr.audit.record(u.username(), "task.delegate_end", "user", String.valueOf(d.get("from_user")), Map.of("id", id), "ok", ip);
    }

    // ----- run review Q19: several tasks at once -----

    /** claim, release, approve, reject (one comment for all) or done (notifications); a result for each task. */
    public List<Map<String, Object>> bulk(User u, List<Object> ids, String action, String comment, String ip) {
        if (ids == null || ids.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Choose at least one task");
        if (ids.size() > 200) throw new OoaException("CR.TOO_LARGE", "At most 200 tasks at a time", "Select 200 tasks or fewer and do the rest in a second step.");
        if (!Set.of("claim", "release", "approve", "reject", "done").contains(action)) throw new OoaException("CR.BAD_INPUT", "The action is claim, release, approve, reject or done");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : ids) {
            String id = String.valueOf(o);
            try {
                switch (action) {
                    case "claim", "release" -> claim(u, id, action.equals("release"), ip);
                    case "approve", "reject" -> {
                        Map<String, Object> t = db.one("SELECT kind FROM human_tasks WHERE id = ?", id);
                        if (t == null) throw notFound("Task");
                        if (!"approval".equals(t.get("kind"))) throw new OoaException("CR.BAD_INPUT", "Not an approval: open it to complete it");
                        complete(u, id, action.equals("approve") ? "approved" : "rejected", Map.of(), comment, ip);
                    }
                    default -> {
                        Map<String, Object> t = db.one("SELECT kind FROM human_tasks WHERE id = ?", id);
                        if (t == null) throw notFound("Task");
                        if (!"notification".equals(t.get("kind"))) throw new OoaException("CR.BAD_INPUT", "Only notices are marked done together: open the task to complete it");
                        complete(u, id, null, Map.of(), comment, ip);
                    }
                }
                out.add(Map.of("id", id, "ok", true));
            } catch (OoaException e) {
                out.add(Map.of("id", id, "ok", false, "error", e.getMessage() == null ? e.code() : e.getMessage()));
            }
        }
        return out;
    }

    // ----- run review Q21: a task's timeline -----

    /** What happened to a task, oldest first: made, claimed, given back, forwarded, reminded, escalated, completed (from the audit trail). */
    public List<Map<String, Object>> timeline(User u, String taskId) {
        Map<String, Object> t = db.one("SELECT * FROM human_tasks WHERE id = ?", taskId);
        if (t == null) throw notFound("Task");
        if (!mayAct(u, t) && !u.username().equals(t.get("completed_by")) && !u.username().equals(t.get("claimed_by"))) throw denied("see this task");
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(new LinkedHashMap<>(Map.of("at", String.valueOf(t.get("created")), "action", "task.create", "actor", "", "detail", Map.of("assignee", String.valueOf(t.get("assignee"))))));
        if (t.get("escalated") != null) out.add(new LinkedHashMap<>(Map.of("at", String.valueOf(t.get("escalated")), "action", "task.escalate", "actor", "", "detail", Map.of())));
        for (Map<String, Object> a : db.query("SELECT ts, actor, action, details FROM audit WHERE object_id = ? AND action LIKE 'task.%' ORDER BY seq LIMIT 200", taskId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("at", String.valueOf(a.get("ts"))); m.put("actor", a.get("actor")); m.put("action", a.get("action"));
            Object d = null;
            try { d = a.get("details") == null ? null : JsonLite.parse(String.valueOf(a.get("details"))); } catch (RuntimeException ignored) { /* not JSON */ }
            m.put("detail", d instanceof Map<?, ?> ? d : Map.of());
            out.add(m);
        }
        out.sort(Times.by("at"));
        return out;
    }

    public void claim(User u, String taskId, boolean release, String ip) {
        Map<String, Object> t = db.one("SELECT * FROM human_tasks WHERE id = ?", taskId);
        if (t == null) throw notFound("Task");
        if (!mayAct(u, t)) throw denied("work on this task");
        boolean forOther = onBehalf(u, t);
        if (release) {
            db.update("UPDATE human_tasks SET status = 'open', claimed_by = NULL WHERE id = ? AND status = 'claimed'", taskId);
        } else {
            if (db.update("UPDATE human_tasks SET status = 'claimed', claimed_by = ? WHERE id = ? AND status = 'open'", u.username(), taskId) == 0)
                throw new OoaException("CR.CONFLICT", "Someone else took this task", "Refresh the inbox.");
        }
        cr.audit.record(u.username(), release ? "task.release" : "task.claim", "task", taskId, forOther ? Map.of("on_behalf_of", whose(t)) : null, "ok", ip);
    }

    /** Completes a task: form answers (checked against the form), an approval outcome, or dismissing a notification. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> complete(User u, String taskId, String outcome, Map<String, Object> answers, String comment, String ip) {
        Map<String, Object> t = db.one("SELECT * FROM human_tasks WHERE id = ?", taskId);
        if (t == null) throw notFound("Task");
        if (!Set.of("open", "claimed").contains(String.valueOf(t.get("status")))) throw new OoaException("CR.CONFLICT", "This task is already " + t.get("status"), "Reload Agent activity: the run has moved on, so this action no longer applies.");
        if (!mayAct(u, t)) throw denied("complete this task");
        // run review Q22: someone acting on another person's task says why; the record says on whose behalf
        boolean forOther = onBehalf(u, t);
        if (forOther && (comment == null || comment.isBlank()))
            throw new OoaException("CR.BAD_INPUT", "This task is " + whose(t) + "'s: say why you complete it for them", "Write the reason in the comment.");
        String kind = String.valueOf(t.get("kind"));
        ModuleContext.TaskKind moduleKind = cr.modules == null ? null : cr.modules.taskKind(kind);
        if (moduleKind != null && moduleKind.completeElsewhere() != null)
            throw new OoaException("CR.BAD_INPUT", moduleKind.completeElsewhere(), "The task then closes by itself.");
        // a stage a feature module owns (One Chat's R3 approvals: never your own request, administrators included)
        ModuleContext.TaskStage moduleStage = cr.modules == null ? null : cr.modules.taskStage(t.get("stage"));
        if (moduleStage != null) moduleStage.checkComplete(u, t);
        if (t.get("workflow_run_id") != null && workflowTasks() != null) workflowTasks().checkComplete(u, t, outcome, comment);
        Map<String, Object> result = new LinkedHashMap<>();
        String forcedNext = null;
        String out;
        switch (kind) {
            case "form" -> {
                result.putAll(checkAnswers(t.get("form") == null ? Map.of() : (Map<String, Object>) JsonLite.parse((String) t.get("form")), answers == null ? Map.of() : answers));
                out = "submitted";
            }
            case "approval" -> {
                if (!Set.of("approved", "rejected").contains(String.valueOf(outcome))) throw new OoaException("CR.BAD_INPUT", "Choose approved or rejected");
                out = outcome;
                result.put("approved", out.equals("approved"));
                result.put("approver", u.username());
                if (comment != null && !comment.isBlank()) result.put("comment", comment);
                if (out.equals("rejected") && t.get("workflow_run_id") != null && workflowTasks() != null) {
                    String onReject = workflowTasks().onReject(t);   // the workflow's stage says where a rejection goes
                    forcedNext = onReject.equals("continue") ? null : onReject;
                }
            }
            default -> out = "done";
        }
        // run review Q15: only one completion wins; a second (another tab, another person) is told, and nothing runs twice
        boolean admin = forOther;
        // run review Q16: the comment is kept for every kind of task (it was kept for approvals only)
        String note = comment == null || comment.isBlank() ? null : comment.strip().length() > 2000 ? comment.strip().substring(0, 2000) : comment.strip();
        if (db.update("UPDATE human_tasks SET status = 'completed', outcome = ?, result = ?, completed = ?, completed_by = ?, claimed_by = COALESCE(claimed_by, ?), task_comment = ? "
                + "WHERE id = ? AND (status = 'open' OR (status = 'claimed'" + (admin ? "" : " AND claimed_by = ?") + "))",
                admin ? new Object[]{out, JsonLite.write(result), now(), u.username(), u.username(), note, taskId}
                      : new Object[]{out, JsonLite.write(result), now(), u.username(), u.username(), note, taskId, u.username()}) == 0)
            throw new OoaException("CR.CONFLICT", "Someone else completed or took this task just now", "Reload the inbox to see what was decided.");
        Map<String, Object> detail = new LinkedHashMap<>(Map.of("outcome", out));
        if (note != null) detail.put("comment", note.length() > 300 ? note.substring(0, 300) + "…" : note);
        if (forOther) detail.put("on_behalf_of", whose(t));
        cr.audit.record(u.username(), "task.complete", "task", taskId, detail, "ok", ip);
        if (t.get("workflow_run_id") != null && !kind.equals("notification") && workflowTasks() != null)
            workflowTasks().completed(t, kind.equals("approval") ? out : "task_completed", result, u.username(), forcedNext);
        if (moduleStage != null) {
            String runId = moduleStage.decided(t, u, out, comment, ip);
            if (runId != null) return Map.of("ok", true, "outcome", out, "run_id", runId);
        }
        return Map.of("ok", true, "outcome", out);
    }

    /** Checks answers against the form: required fields, numbers and their range, choices from the options. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> checkAnswers(Map<String, Object> form, Map<String, Object> answers) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Object o : (List<Object>) form.getOrDefault("fields", List.of())) {
            if (!(o instanceof Map<?, ?> raw)) continue;
            Map<String, Object> f = (Map<String, Object>) raw;
            String type = String.valueOf(f.get("type"));
            if (type.equals("heading") || type.equals("paragraph") || !(f.get("id") instanceof String id)) continue;
            String label = String.valueOf(f.getOrDefault("label", id));
            Object v = answers.get(id);
            boolean empty = v == null || (v instanceof String s && s.isBlank());
            if (empty) {
                if (Boolean.TRUE.equals(f.get("required")) && !type.equals("checkbox")) throw new OoaException("CR.BAD_INPUT", label + " is required");
                if (type.equals("checkbox")) out.put(id, false);
                continue;
            }
            switch (type) {
                case "number" -> {
                    double d;
                    try { d = v instanceof Number n ? n.doubleValue() : Double.parseDouble(String.valueOf(v).trim()); }
                    catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", label + " needs a number"); }
                    if (f.get("min") instanceof Number mn && d < mn.doubleValue()) throw new OoaException("CR.BAD_INPUT", label + " must be at least " + mn);
                    if (f.get("max") instanceof Number mx && d > mx.doubleValue()) throw new OoaException("CR.BAD_INPUT", label + " must be at most " + mx);
                    out.put(id, new java.math.BigDecimal(String.valueOf(v).trim()));
                }
                case "checkbox" -> out.put(id, Boolean.TRUE.equals(v) || "true".equals(String.valueOf(v)));
                case "dropdown", "radio" -> {
                    if (f.get("options") instanceof List<?> opts && !opts.contains(String.valueOf(v))) throw new OoaException("CR.BAD_INPUT", label + ": choose one of " + opts);
                    out.put(id, String.valueOf(v));
                }
                case "email" -> {
                    if (!String.valueOf(v).matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) throw new OoaException("CR.BAD_INPUT", label + " needs an e-mail address");
                    out.put(id, String.valueOf(v).trim());
                }
                case "date" -> {
                    try { java.time.LocalDate.parse(String.valueOf(v)); } catch (RuntimeException e) { throw new OoaException("CR.BAD_INPUT", label + " needs a date (YYYY-MM-DD)"); }
                    out.put(id, String.valueOf(v));
                }
                default -> out.put(id, String.valueOf(v));
            }
        }
        return out;
    }
}
