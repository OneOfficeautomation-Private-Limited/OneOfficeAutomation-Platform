package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Instant;
import java.util.*;

import static com.oneofficeautomation.controlroom.ControlRoom.*;

/**
 * Manage review, People (22 Dec 2026). The rules for acting on people and roles, kept in one place:
 * <ul>
 * <li>P11: "Manage users" (users.manage) is split into users.create, users.edit, users.delete, users.reset (password,
 * two-step sign-in, unlock) and roles.manage. users.manage still gives all five, so existing custom roles keep working
 * (ControlRoom.allowed asks {@link #PARTS}); the schema upgrade also writes the five into roles that had it.</li>
 * <li>P1/P2: only administrators give or take the administrator role, change their own roles or shape roles with
 * permissions they do not hold; acting on someone (edit, reset, delete) needs every permission that person has; unlocking has its own rule (requireMayUnlock).</li>
 * <li>P3: the last enabled administrator is kept, checked inside the transaction with every administrator's row locked.</li>
 * <li>P4: where rules name a user, team or role ({@link #ruleUses}).</li>
 * <li>P6: where an account comes from ({@link #source}); the directory owns the role (directory and SCIM) and the
 * enabled state (SCIM) of the people it provisions, so the console refuses to change them.</li>
 * <li>P9: the Users list searched, filtered, sorted and paged on the server ({@link #usersPage}).</li>
 * <li>P10: CSV import with a preview and per-row errors ({@link #importUsers}) and bulk changes with a reason ({@link #bulk}).</li>
 * </ul>
 * Stateless: it reads everything from the database and ControlRoom's role caches.
 */
public final class People {
    public static final String UMBRELLA = "users.manage";
    public static final String CREATE = "users.create", EDIT = "users.edit", DELETE = "users.delete", RESET = "users.reset", ROLES = "roles.manage";
    /** P5: start runs as anyone (administrators always may). */
    public static final String RUN_AS_ANYONE = "runs.run_as_anyone";
    /** What users.manage gives. */
    public static final List<String> PARTS = List.of(CREATE, EDIT, DELETE, RESET, ROLES);
    static final int MAX_IMPORT = 5000;
    private static final String NAME = "^[A-Za-z0-9_.@-]{3,80}$", EMAIL = "^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$";

    private final ControlRoom cr;

    People(ControlRoom cr) { this.cr = cr; }

    /** A role's permissions with what users.manage gives added. */
    static Set<String> expand(Collection<String> perms) {
        Set<String> s = new TreeSet<>(perms);
        if (s.contains(UMBRELLA)) s.addAll(PARTS);
        return s;
    }

    /** Whether the person has the administrator role (it is only ever a main role). */
    public boolean isAdmin(User u) { return u != null && cr.rolesOf(u.username(), u.role()).contains("admin"); }

    /** Every permission the person has through all their roles (switched-off roles give nothing). */
    Set<String> effective(String username, String role) {
        Set<String> out = new TreeSet<>();
        for (String r : cr.rolesOf(username, role)) if (!cr.roleSwitchedOff(r)) out.addAll(cr.permissionsOf(r));
        return out;
    }

    // ===================== who may do what =====================

    /** The Users list and a person's page: any part of managing people. */
    public boolean mayListPeople(User by) { return cr.can(by, CREATE) || cr.can(by, EDIT) || cr.can(by, DELETE) || cr.can(by, RESET); }

    public void requireListPeople(User by) { if (!mayListPeople(by)) throw denied("see the people who can sign in"); }

    /** The roles list: those who manage roles, and those who give roles to people (for the role pickers). */
    public void requireRolesView(User by) { if (!cr.can(by, ROLES) && !cr.can(by, CREATE) && !cr.can(by, EDIT)) throw denied("see the roles"); }

    /**
     * P1/P2: acting on another person (changing them, resetting their password or two-step sign-in, deleting).
     * Administrators may act on anyone; others only on people who are not administrators and whose every permission they
     * have themselves. Acting on yourself is decided by the caller.
     */
    public void requireMayActOn(User by, Map<String, Object> target, String what) {
        String name = String.valueOf(target.get("username"));
        if (name.equals(by.username()) || isAdmin(by)) return;
        String role = (String) target.get("role");
        boolean admin = cr.rolesOf(name, role).contains("admin");
        if (admin || !effective(by.username(), by.role()).containsAll(effective(name, role)))
            throw new OoaException("CR.FORBIDDEN", name + " has permissions you do not have, so only an administrator may " + what,
                    "Ask an administrator to do it.");
    }

    /** Permissions that run the platform or its people: someone who has one you lack is unlocked by an administrator. */
    static final Set<String> GUARDED = Set.of(UMBRELLA, CREATE, EDIT, DELETE, RESET, ROLES, RUN_AS_ANYONE, "settings.manage", "lockers.manage",
            "repo.production", "repo.permissions", "lifecycle.import", "devices.manage");

    /**
     * Unlocking someone after failed sign-ins. It gives no access (the password stays, and is not shown), so unlike a
     * password reset it does not need every permission the person has: a helpdesk role unlocks everyone except
     * administrators and people with a guarded permission it lacks itself.
     */
    public void requireMayUnlock(User by, Map<String, Object> target) {
        String name = String.valueOf(target.get("username"));
        if (name.equals(by.username()) || isAdmin(by)) return;
        String role = (String) target.get("role");
        Set<String> beyond = effective(name, role);
        beyond.retainAll(GUARDED);
        beyond.removeAll(effective(by.username(), by.role()));
        if (cr.rolesOf(name, role).contains("admin") || !beyond.isEmpty())
            throw new OoaException("CR.FORBIDDEN", name + " manages the platform or its people, so only an administrator may unlock them", "Ask an administrator to do it.");
    }

    /** P1: giving someone a role. The administrator role only by administrators; other roles only when you have all their permissions. */
    public void requireMayAssign(User by, String role) {
        if (isAdmin(by)) return;
        if ("admin".equals(role)) throw new OoaException("CR.FORBIDDEN", "Only an administrator gives or takes the administrator role", "Ask an administrator to do it.");
        if (!effective(by.username(), by.role()).containsAll(expand(cr.permissionsOf(role))))
            throw new OoaException("CR.FORBIDDEN", "The role " + role + " has permissions you do not have, so only an administrator may give it or take it away",
                    "Choose a role within your own permissions, or ask an administrator.");
    }

    /** P1: people other than administrators do not change their own roles. */
    public void requireNotOwnRoles(User by, String targetUsername) {
        if (targetUsername.equals(by.username()) && !isAdmin(by))
            throw new OoaException("CR.FORBIDDEN", "You cannot change your own roles", "Ask an administrator to change them.");
    }

    /** P1: creating, changing or deleting a role with these permissions (before and after) needs all of them, unless an administrator. */
    public void requireMayShapeRole(User by, String name, Collection<String> perms) {
        if (isAdmin(by)) return;
        Set<String> missing = new TreeSet<>(expand(perms));
        missing.removeAll(effective(by.username(), by.role()));
        if (!missing.isEmpty())
            throw new OoaException("CR.FORBIDDEN", "The role " + name + " has permissions you do not have (" + String.join(", ", missing) + "), so only an administrator may change it",
                    "Leave those permissions out, or ask an administrator.");
    }

    // ===================== the last administrator (P3) =====================

    /** Locks every enabled administrator's row for the rest of the transaction and says how many there are. */
    int lockEnabledAdmins() { return cr.db.update("UPDATE users SET enabled = enabled WHERE role = 'admin' AND enabled = TRUE"); }

    /** Whether this person is the only enabled administrator; call inside a transaction (the rows stay locked until it ends). */
    public boolean lastAdmin(String userId) {
        int admins = lockEnabledAdmins();
        Map<String, Object> r = cr.db.one("SELECT role, enabled FROM users WHERE id = ?", userId);
        return r != null && "admin".equals(r.get("role")) && Boolean.TRUE.equals(r.get("enabled")) && admins <= 1;
    }

    /** Refuses, inside a transaction, when this person is the only enabled administrator and is about to stop being one. */
    public void keepAnAdmin(String userId) {
        if (lastAdmin(userId)) throw new OoaException("CR.BAD_INPUT", "At least one enabled administrator is required", "Make someone else an administrator first.");
    }

    // ===================== where rules name someone (P4) =====================

    /** Every rule that names this principal (user:x, team:t or role:r): agent folders, work queues, vault folders, run-as grants. */
    public List<String> ruleUses(String principal) {
        List<String> used = new ArrayList<>();
        for (Map<String, Object> r : cr.db.query("SELECT DISTINCT folder FROM folder_permissions WHERE principal = ? ORDER BY folder", principal))
            used.add("agent folder " + (String.valueOf(r.get("folder")).isEmpty() ? "(top)" : r.get("folder")));
        for (Map<String, Object> r : cr.db.query("SELECT DISTINCT q.name FROM queue_members m JOIN queues q ON q.id = m.queue_id WHERE m.principal = ? ORDER BY q.name", principal))
            used.add("work queue " + r.get("name"));
        for (Map<String, Object> l : cr.db.query("SELECT name, consumers, managers, participants FROM lockers ORDER BY name"))
            for (String k : List.of("consumers", "managers", "participants")) if (csv(l.get(k)).contains(principal)) { used.add("vault folder " + l.get("name")); break; }
        for (Map<String, Object> g : cr.db.query("SELECT run_as FROM run_as_grants WHERE principal = ? ORDER BY run_as", principal)) used.add("running agents as " + g.get("run_as"));
        return used;
    }

    /** P12: ruleUses for every team at once (team name -> uses), one query per kind of rule. */
    Map<String, List<String>> teamRuleUses() {
        Map<String, List<String>> out = new HashMap<>();
        for (Map<String, Object> r : cr.db.query("SELECT DISTINCT principal, folder FROM folder_permissions WHERE principal LIKE 'team:%' ORDER BY folder"))
            out.computeIfAbsent(String.valueOf(r.get("principal")).substring(5), k -> new ArrayList<>()).add("agent folder " + (String.valueOf(r.get("folder")).isEmpty() ? "(top)" : r.get("folder")));
        for (Map<String, Object> r : cr.db.query("SELECT DISTINCT m.principal, q.name FROM queue_members m JOIN queues q ON q.id = m.queue_id WHERE m.principal LIKE 'team:%' ORDER BY q.name"))
            out.computeIfAbsent(String.valueOf(r.get("principal")).substring(5), k -> new ArrayList<>()).add("work queue " + r.get("name"));
        for (Map<String, Object> l : cr.db.query("SELECT name, consumers, managers, participants FROM lockers ORDER BY name")) {
            Set<String> teams = new TreeSet<>();
            for (String k : List.of("consumers", "managers", "participants")) for (String p : csv(l.get(k))) if (p.startsWith("team:")) teams.add(p.substring(5));
            for (String t : teams) out.computeIfAbsent(t, k -> new ArrayList<>()).add("vault folder " + l.get("name"));
        }
        for (Map<String, Object> g : cr.db.query("SELECT principal, run_as FROM run_as_grants WHERE principal LIKE 'team:%' ORDER BY run_as"))
            out.computeIfAbsent(String.valueOf(g.get("principal")).substring(5), k -> new ArrayList<>()).add("running agents as " + g.get("run_as"));
        return out;
    }

    // ===================== where an account comes from (P6) =====================

    /** local, directory (LDAP or SCIM) or sso (linked to the identity provider at sign-in). */
    static String source(Map<String, Object> r) {
        if (r.get("directory") != null && !String.valueOf(r.get("directory")).isBlank()) return "directory";
        return r.get("sso_subject") != null ? "sso" : "local";
    }

    /**
     * P6: the directory sets the role of the people it provides (LDAP at each sign-in, SCIM at each push) and SCIM sets
     * whether they are enabled, so a change here would be undone silently; it is refused with where to make it instead.
     */
    public void requireConsoleOwns(Map<String, Object> r, boolean role, boolean enabled) {
        String dir = r.get("directory") == null ? "" : String.valueOf(r.get("directory"));
        if (role && (dir.equals("ldap") || dir.equals("scim")))
            throw new OoaException("CR.BAD_INPUT", r.get("username") + "'s main role comes from the directory's groups",
                    "Change their groups in the directory (or the groups-to-roles list in Settings > Sign-in); further roles can be given here.");
        if (enabled && dir.equals("scim"))
            throw new OoaException("CR.BAD_INPUT", r.get("username") + " is provided by the identity provider, which decides whether they can sign in",
                    "Turn the account on or off in the identity provider; it tells One CommandCenter straight away.");
    }

    // ===================== the Users list (P9) =====================

    private static Instant instant(Object v) {
        if (v == null) return null;
        if (v instanceof Instant i) return i;
        if (v instanceof java.sql.Timestamp t) return t.toInstant();
        try { return Instant.parse(String.valueOf(v)); } catch (RuntimeException e) { return null; }
    }

    /** disabled, locked (after failed sign-ins), pending (a temporary password) or active. */
    static String status(Map<String, Object> u, Instant now) {
        if (!Boolean.TRUE.equals(u.get("enabled"))) return "disabled";
        Instant locked = instant(u.get("locked_until"));
        if (locked != null && locked.isAfter(now)) return "locked";
        return Boolean.TRUE.equals(u.get("must_change")) ? "pending" : "active";
    }

    private static String text(Object v) { return v == null ? "" : String.valueOf(v).toLowerCase(Locale.ROOT); }

    private static final Map<String, java.util.function.Function<Map<String, Object>, String>> SORT = Map.of(
            "username", u -> text(u.get("username")),
            "name", u -> (text(u.get("first_name")) + " " + text(u.get("last_name"))).trim(),
            "display", u -> text(u.get("display_name")),
            "email", u -> text(u.get("email")),
            "status", u -> text(u.get("status")),
            "role", u -> text(u.get("role")),
            "source", u -> text(u.get("source")),
            "login", u -> u.get("last_login") == null ? "" : String.valueOf(instant(u.get("last_login"))),
            "created", u -> u.get("created") == null ? "" : String.valueOf(instant(u.get("created"))));

    /**
     * One page of people. q: text; searchIn: any, username, name, email or description; status, role, source: comma
     * lists (role matches main and further roles); enabled: true/false (older callers); sort: a SORT key, "-" first for
     * descending; group: role or status (sorted by it first, so a page keeps its groups); offset, limit. Returns the
     * page, the total that match, and counts of everyone (all, active, locked).
     */
    public Map<String, Object> usersPage(User by, Map<String, String> q) {
        requireListPeople(by);
        Instant now = now();
        List<Map<String, Object>> all = new ArrayList<>();
        for (Map<String, Object> u : cr.db.query("SELECT id, username, display_name, first_name, last_name, description, email, role, enabled, must_change, last_login, created, "
                + "locked_until, mfa_enabled, directory, sso_subject FROM users ORDER BY username")) {
            Map<String, Object> m = new LinkedHashMap<>(u);
            m.remove("sso_subject");
            m.put("source", source(u));
            m.put("status", status(u, now));
            m.put("roles", cr.rolesOf((String) u.get("username"), (String) u.get("role")));
            all.add(m);
        }
        String find = q.getOrDefault("q", "").strip().toLowerCase(Locale.ROOT), in = q.getOrDefault("searchIn", "any");
        Set<String> status = new HashSet<>(csv(q.get("status"))), roles = new HashSet<>(csv(q.get("role"))), source = new HashSet<>(csv(q.get("source")));
        String enabled = q.get("enabled");
        List<Map<String, Object>> f = new ArrayList<>();
        for (Map<String, Object> u : all) {
            if (!find.isEmpty()) {
                String hay = switch (in) {
                    case "username" -> text(u.get("username"));
                    case "name" -> text(u.get("first_name")) + " " + text(u.get("last_name")) + " " + text(u.get("display_name"));
                    case "email" -> text(u.get("email"));
                    case "description" -> text(u.get("description"));
                    default -> String.join(" ", text(u.get("username")), text(u.get("display_name")), text(u.get("first_name")), text(u.get("last_name")), text(u.get("email")), text(u.get("description")));
                };
                if (!hay.contains(find)) continue;
            }
            if (!status.isEmpty() && !status.contains(String.valueOf(u.get("status")))) continue;
            if (!roles.isEmpty() && ((List<?>) u.get("roles")).stream().noneMatch(roles::contains)) continue;
            if (!source.isEmpty() && !source.contains(String.valueOf(u.get("source")))) continue;
            if (enabled != null && !enabled.isBlank() && !String.valueOf(u.get("enabled")).equals(enabled)) continue;
            f.add(u);
        }
        String sort = q.getOrDefault("sort", "");
        boolean desc = sort.startsWith("-");
        var key = SORT.getOrDefault(desc ? sort.substring(1) : sort, SORT.get("username"));
        Comparator<Map<String, Object>> c = Comparator.comparing(key);
        c = (desc ? c.reversed() : c).thenComparing(SORT.get("username"));
        var group = "role".equals(q.get("group")) ? SORT.get("role") : "status".equals(q.get("group")) ? SORT.get("status") : null;
        if (group != null) c = Comparator.comparing(group).thenComparing(c);
        f.sort(c);
        Map<String, Object> out = new LinkedHashMap<>(page("users", f, q));
        out.put("all", all.size());
        out.put("active", all.stream().filter(u -> Boolean.TRUE.equals(u.get("enabled"))).count());
        out.put("locked", all.stream().filter(u -> "locked".equals(u.get("status"))).count());
        return out;
    }

    // ===================== resets (P2) =====================

    /** A reason given for acting on someone: required, at most 500 characters. */
    static String reason(String reason, String what) {
        String r = reason == null ? "" : reason.strip();
        if (r.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Give a reason to " + what, "Type why, for example the ticket it comes from; the audit trail keeps it.");
        if (r.length() > 500) throw new OoaException("CR.BAD_INPUT", "The reason is too long (at most 500 characters)", "Shorten the reason.");
        return r;
    }

    /** The person someone acts on, by id or user name, with their role. */
    Map<String, Object> target(String idOrName) {
        Map<String, Object> r = cr.db.one("SELECT id, username, role, enabled, email, directory FROM users WHERE id = ? OR username = ?", idOrName, idOrName);
        if (r == null) throw notFound("User");
        return r;
    }

    /** Tells the person by e-mail (when e-mail is set up and they have an address); true when a message was sent. */
    boolean tell(String username, String subject, String body) {
        try { return !cr.mailPeople(List.of(username), subject, body, "user", username).isEmpty(); }
        catch (RuntimeException e) { return false; }
    }

    private String signOff() {
        Object url = cr.platform.setting("public_url");
        return (url == null || String.valueOf(url).isBlank() ? "" : "\n\nOne CommandCenter: " + url) + "\n\nIf you did not expect this, tell your administrator.";
    }

    /** P2: a new temporary password, with a reason; the person is told by e-mail (without the password). */
    public Map<String, Object> resetPassword(User by, String idOrName, String reason, String ip) {
        cr.require(by, RESET, "reset passwords");
        Map<String, Object> r = target(idOrName);
        requireMayActOn(by, r, "reset their password");
        String why = reason(reason, "reset a password");
        String temp = Security.token(12);
        cr.db.update("UPDATE users SET password_hash = ?, must_change = TRUE, failed = 0, locked_until = NULL WHERE id = ?", Security.hashPassword(temp.toCharArray()), r.get("id"));
        cr.db.update("DELETE FROM sessions WHERE user_id = ?", r.get("id"));
        boolean mailed = tell((String) r.get("username"), "Your One CommandCenter password was reset",
                "Your password for One CommandCenter (user " + r.get("username") + ") was reset by " + by.username() + ".\nReason: " + why
                        + "\n\nThey give you a temporary password; you choose your own at your next sign-in." + signOff());
        cr.audit.record(by.username(), "user.reset_password", "user", (String) r.get("username"), Map.of("reason", why, "mailed", mailed), "ok", ip);
        return Map.of("temporary_password", temp, "mailed", mailed);
    }

    /** P2: two-step sign-in set up again at the next sign-in, with a reason; the person is told by e-mail. */
    public void resetTwoStep(User by, String idOrName, String reason, String ip) {
        cr.require(by, RESET, "reset two-step sign-in");
        Map<String, Object> r = target(idOrName);
        requireMayActOn(by, r, "reset their two-step sign-in");
        String why = reason(reason, "reset two-step sign-in");
        cr.mfa.clear((String) r.get("id"));
        cr.db.update("DELETE FROM sessions WHERE user_id = ?", r.get("id"));
        boolean mailed = tell((String) r.get("username"), "Your One CommandCenter two-step sign-in was reset",
                "Two-step sign-in for One CommandCenter (user " + r.get("username") + ") was reset by " + by.username() + ".\nReason: " + why
                        + "\n\nYou set it up again at your next sign-in." + signOff());
        cr.audit.record(by.username(), "user.mfa_reset", "user", (String) r.get("username"), Map.of("reason", why, "mailed", mailed), "ok", ip);
    }

    /** Unlocks an account locked after failed sign-ins (the password stays); who may be unlocked: requireMayUnlock. */
    public void unlock(User by, String idOrName, String ip) {
        cr.require(by, RESET, "unlock accounts");
        Map<String, Object> r = target(idOrName);
        requireMayUnlock(by, r);
        cr.db.update("UPDATE users SET failed = 0, locked_until = NULL WHERE id = ?", r.get("id"));
        cr.audit.record(by.username(), "user.unlock", "user", (String) r.get("username"), null, "ok", ip);
    }

    // ===================== CSV import (P10) =====================

    /** The import file's columns, by their header (case, spaces and _ - ignored), to their field. */
    private static final Map<String, String> COLUMNS = Map.ofEntries(
            Map.entry("username", "username"), Map.entry("user", "username"), Map.entry("login", "username"),
            Map.entry("displayname", "display_name"), Map.entry("email", "email"), Map.entry("emailaddress", "email"), Map.entry("mail", "email"),
            Map.entry("firstname", "first_name"), Map.entry("givenname", "first_name"), Map.entry("lastname", "last_name"), Map.entry("familyname", "last_name"),
            Map.entry("surname", "last_name"), Map.entry("description", "description"), Map.entry("role", "role"), Map.entry("mainrole", "role"),
            Map.entry("furtherroles", "further_roles"), Map.entry("teams", "teams"), Map.entry("team", "teams"));

    private static List<String> many(String v) {
        List<String> out = new ArrayList<>();
        for (String s : (v == null ? "" : v).split("[;|]")) { String t = s.strip(); if (!t.isEmpty() && !out.contains(t)) out.add(t); }
        return out;
    }

    /**
     * Imports people from CSV text: a header row (user name is required; display name, e-mail, first name, last name,
     * description, role, further roles and teams are optional; several roles or teams are separated by ; or |) and one
     * person a line. Each line is checked as Create user and Save changes check it; apply false only says what would
     * happen. With apply, the lines without errors are created (each with a temporary password, shown once in the
     * answer) and, with mail and e-mail set up, each new person with an address gets their temporary password by e-mail.
     */
    public Map<String, Object> importUsers(User by, String text, boolean apply, boolean mail, String ip) {
        cr.require(by, CREATE, "create users");
        if (text == null || text.isBlank()) throw new OoaException("CR.BAD_INPUT", "The file is empty", "Choose a CSV file with a header row and one person a line.");
        if (text.length() > 5_000_000) throw new OoaException("CR.BAD_INPUT", "The file is too big", "Import at most " + MAX_IMPORT + " people at a time.");
        List<List<String>> rows = new ArrayList<>();
        for (List<String> r : Platform.Csv.parse(text)) if (r.stream().anyMatch(c -> !c.isBlank())) rows.add(r);
        if (rows.isEmpty()) throw new OoaException("CR.BAD_INPUT", "The file is empty", "Choose a CSV file with a header row and one person a line.");
        Map<String, Integer> col = new HashMap<>();
        List<String> ignored = new ArrayList<>();
        List<String> header = rows.get(0);
        for (int i = 0; i < header.size(); i++) {
            String field = COLUMNS.get(header.get(i).toLowerCase(Locale.ROOT).replaceAll("[^a-z]", ""));
            if (field == null) { if (!header.get(i).isBlank()) ignored.add(header.get(i).strip()); }
            else col.putIfAbsent(field, i);
        }
        if (!col.containsKey("username")) throw new OoaException("CR.BAD_INPUT", "The first line names no user name column",
                "Start the file with a header line, for example: User name,Display name,E-mail,Role");
        if (rows.size() - 1 > MAX_IMPORT) throw new OoaException("CR.BAD_INPUT", "The file has " + (rows.size() - 1) + " people", "Import at most " + MAX_IMPORT + " people at a time.");
        boolean mayTeams = cr.can(by, "teams.manage");
        Map<String, String> teamIds = new HashMap<>();
        for (Map<String, Object> t : cr.db.query("SELECT id, name FROM teams")) teamIds.put((String) t.get("name"), (String) t.get("id"));
        Set<String> names = new HashSet<>(), emails = new HashSet<>();
        for (Map<String, Object> u : cr.db.query("SELECT username, email FROM users")) {
            names.add(text(u.get("username")));
            if (u.get("email") != null) emails.add(text(u.get("email")));
        }
        Set<String> fileNames = new HashSet<>(), fileEmails = new HashSet<>();
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 1; i < rows.size(); i++) {
            List<String> r = rows.get(i);
            java.util.function.Function<String, String> cell = k -> col.containsKey(k) && col.get(k) < r.size() ? r.get(col.get(k)).strip() : "";
            String username = cell.apply("username"), email = cell.apply("email").toLowerCase(Locale.ROOT), role = cell.apply("role");
            if (role.isEmpty()) role = "viewer";
            List<String> further = many(cell.apply("further_roles")), teams = many(cell.apply("teams"));
            List<String> errors = new ArrayList<>();
            if (!username.matches(NAME)) errors.add("user name: use 3-80 letters, digits, . _ @ -");
            else if (names.contains(username.toLowerCase(Locale.ROOT))) errors.add("user name: " + username + " exists already");
            else if (!fileNames.add(username.toLowerCase(Locale.ROOT))) errors.add("user name: " + username + " is in the file twice");
            if (!email.isEmpty()) {
                if (email.length() > 200 || !email.matches(EMAIL)) errors.add("e-mail: not an e-mail address");
                else if (emails.contains(email)) errors.add("e-mail: another user has " + email);
                else if (!fileEmails.add(email)) errors.add("e-mail: " + email + " is in the file twice");
            }
            if (cell.apply("display_name").length() > 200) errors.add("display name: at most 200 characters");
            if (cell.apply("first_name").length() > 100) errors.add("first name: at most 100 characters");
            if (cell.apply("last_name").length() > 100) errors.add("last name: at most 100 characters");
            if (cell.apply("description").length() > 500) errors.add("description: at most 500 characters");
            for (String x : concat(List.of(role), further)) {
                try {
                    cr.requireAssignable(x);
                    if (further.contains(x) && x.equals("admin")) throw new OoaException("CR.BAD_INPUT", "Administrator can only be a main role", "Give it as the role.");
                    requireMayAssign(by, x);
                } catch (OoaException e) { errors.add("role " + x + ": " + e.getMessage()); }
            }
            if (!teams.isEmpty() && !mayTeams) errors.add("teams: adding people to teams needs the Manage teams permission");
            else for (String t : teams) if (!teamIds.containsKey(t)) errors.add("teams: there is no team " + t);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("line", i + 1);
            m.put("username", username);
            m.put("display_name", cell.apply("display_name").isEmpty() ? username : cell.apply("display_name"));
            m.put("email", email);
            m.put("first_name", cell.apply("first_name"));
            m.put("last_name", cell.apply("last_name"));
            m.put("description", cell.apply("description"));
            m.put("role", role);
            m.put("further_roles", further.stream().filter(x -> !x.equals(m.get("role"))).toList());
            m.put("teams", teams);
            m.put("errors", errors);
            m.put("status", errors.isEmpty() ? "ready" : "error");
            out.add(m);
        }
        long ready = out.stream().filter(m -> "ready".equals(m.get("status"))).count();
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("rows", out);
        answer.put("ready", ready);
        answer.put("errors", out.size() - ready);
        answer.put("ignored_columns", ignored);
        answer.put("mail_set_up", cr.mailer.configured());
        if (!apply || ready == 0) { answer.put("created", 0); return answer; }
        Map<String, String> passwords = new HashMap<>();
        cr.db.tx(() -> {
            for (Map<String, Object> m : out) {
                if (!"ready".equals(m.get("status"))) continue;
                String name = (String) m.get("username"), temp = Security.token(12), id = id("usr");
                passwords.put(name, temp);
                cr.db.update("INSERT INTO users (id, username, display_name, password_hash, role, enabled, must_change, failed, created) VALUES (?,?,?,?,?,?,?,?,?)",
                        id, name, m.get("display_name"), Security.hashPassword(temp.toCharArray()), m.get("role"), true, true, 0, now());
                cr.db.update("UPDATE users SET email = ?, first_name = ?, last_name = ?, description = ? WHERE id = ?", blank(m.get("email")), blank(m.get("first_name")),
                        blank(m.get("last_name")), blank(m.get("description")), id);
                for (Object x : (List<?>) m.get("further_roles")) cr.db.update("INSERT INTO user_roles (username, role) VALUES (?,?)", name, x);
                for (Object t : (List<?>) m.get("teams")) cr.db.update("INSERT INTO team_members (team_id, username, team_role) VALUES (?,?,?)", teamIds.get(String.valueOf(t)), name, "member");
            }
            return null;
        });
        cr.loadUserRoles();
        boolean mayMail = mail && cr.mailer.configured();
        for (Map<String, Object> m : out) {
            String name = (String) m.get("username");
            if (!"ready".equals(m.get("status"))) continue;   // a refused line may repeat the name of one that was created
            m.put("status", "created");
            m.put("temporary_password", passwords.get(name));
            boolean mailed = mayMail && !String.valueOf(m.get("email")).isEmpty() && tell(name, "Your One CommandCenter account",
                    "An account was made for you in One CommandCenter by " + by.username() + ".\n\nUser name: " + name + "\nTemporary password: " + passwords.get(name)
                            + "\n\nYou choose your own password at your first sign-in." + signOff());
            m.put("mailed", mailed);
            cr.audit.record(by.username(), "user.create", "user", name, Map.of("role", m.get("role"), "via", "import", "mailed", mailed), "ok", ip);
        }
        cr.audit.record(by.username(), "user.import", "user", null, Map.of("created", passwords.size(), "skipped", out.size() - passwords.size()), "ok", ip);
        answer.put("created", passwords.size());
        return answer;
    }

    private static String blank(Object v) { return v == null || String.valueOf(v).isBlank() ? null : String.valueOf(v); }

    private static List<String> concat(List<String> a, List<String> b) { List<String> out = new ArrayList<>(a); out.addAll(b); return out; }

    // ===================== bulk changes (P10) =====================

    /**
     * The same change for several people, with a reason the audit trail keeps: set_role (the main role), add_role (a
     * further role) or add_team (as a member). Each person is checked as Save changes checks them; one that cannot be
     * changed does not stop the others. Returns what happened to each.
     */
    public Map<String, Object> bulk(User by, String action, List<String> ids, String value, String reason, String ip) {
        String why = reason(reason, "change several people at once");
        if (ids == null || ids.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Choose the people to change", "Tick them in the list first.");
        if (ids.size() > 1000) throw new OoaException("CR.BAD_INPUT", "At most 1000 people at a time", "Change them in smaller groups.");
        if (value == null || value.isBlank()) throw new OoaException("CR.BAD_INPUT", "Choose the role or team", "Pick one in the list.");
        String teamId = null;
        switch (action == null ? "" : action) {
            case "set_role", "add_role" -> { cr.require(by, EDIT, "change people's roles"); cr.requireAssignable(value); requireMayAssign(by, value); }
            case "add_team" -> {
                cr.require(by, "teams.manage", "add people to teams");
                Map<String, Object> t = cr.db.one("SELECT id FROM teams WHERE name = ? OR id = ?", value, value);
                if (t == null) throw notFound("Team " + value);
                teamId = (String) t.get("id");
            }
            default -> throw new OoaException("CR.BAD_INPUT", "Unknown change '" + action + "'", "Use set_role, add_role or add_team.");
        }
        List<Map<String, Object>> results = new ArrayList<>();
        int done = 0;
        for (String id : ids) {
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("id", id);
            try {
                Map<String, Object> r = target(id);
                res.put("username", r.get("username"));
                switch (action) {
                    case "set_role" -> cr.updateUser(by, (String) r.get("id"), Map.of("role", value), ip);
                    case "add_role" -> {
                        List<String> further = new ArrayList<>(cr.extraRoles.getOrDefault((String) r.get("username"), List.of()));
                        if (!further.contains(value) && !value.equals(r.get("role"))) { further.add(value); cr.updateUser(by, (String) r.get("id"), Map.of("further_roles", further), ip); }
                    }
                    default -> {
                        requireMayActOn(by, r, "add them to a team");
                        if (cr.db.one("SELECT username FROM team_members WHERE team_id = ? AND username = ?", teamId, r.get("username")) == null)
                            cr.db.update("INSERT INTO team_members (team_id, username, team_role) VALUES (?,?,?)", teamId, r.get("username"), "member");
                    }
                }
                res.put("ok", true);
                done++;
            } catch (OoaException e) {
                res.put("ok", false);
                res.put("error", e.getMessage());
            }
            results.add(res);
        }
        cr.audit.record(by.username(), "user.bulk", "user", null, Map.of("change", action, "value", value, "reason", why, "people",
                results.stream().filter(x -> Boolean.TRUE.equals(x.get("ok"))).map(x -> String.valueOf(x.get("username"))).toList()), "ok", ip);
        return Map.of("results", results, "done", done, "failed", results.size() - done);
    }
}
