package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.sdk.OoaException;

import java.util.*;
import java.util.regex.Pattern;

import static com.oneofficeautomation.controlroom.ControlRoom.*;
import com.oneofficeautomation.controlroom.ControlRoom.User;

/**
 * Teams: named groups of people, each a member or a lead. A team is named as team:finance wherever access is given to
 * people (folder permissions, vault folder members and consumers, queue members), so adding someone to the team gives
 * them all of it. Administrators (teams.manage) create teams; leads change their own team's members.
 */
public final class Teams {
    public static final Pattern NAME = Pattern.compile("^[A-Za-z0-9_.-]{1,80}$");
    static final Set<String> ROLES = Set.of("member", "lead");
    private final ControlRoom cr;
    private final Db db;

    Teams(ControlRoom cr) { this.cr = cr; this.db = cr.db; }

    /** The names of the teams a user is in. */
    List<String> teamsOf(String username) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT t.name FROM teams t JOIN team_members m ON m.team_id = t.id WHERE m.username = ? ORDER BY t.name", username)) out.add((String) r.get("name"));
        return out;
    }

    /** Every way a rule can name this user: user:x, role:r, role:* and team:t for each of their teams. */
    public List<String> principalsOf(String username, String role) {
        List<String> p = new ArrayList<>(List.of("user:" + username));
        for (String r : cr.rolesOf(username, role)) p.add("role:" + r);
        p.add("role:*");
        for (String t : teamsOf(username)) p.add("team:" + t);
        return p;
    }

    /** Checks a principal written in a rule: user:x, role:r (or role:*) or team:t, and that it exists. */
    public void checkPrincipal(String principal) {
        if (principal.startsWith("user:")) { if (db.one("SELECT id FROM users WHERE username = ?", principal.substring(5)) == null) throw notFound("User " + principal.substring(5)); }
        else if (principal.startsWith("role:")) { String r = principal.substring(5); if (!r.equals("*") && !cr.roleExists(r)) throw notFound("Role " + r); }
        else if (principal.startsWith("team:")) { if (db.one("SELECT id FROM teams WHERE name = ?", principal.substring(5)) == null) throw notFound("Team " + principal.substring(5)); }
        else throw new OoaException("CR.BAD_INPUT", "'" + principal + "' should look like user:jane, role:bot_runner or team:finance");
    }

    /**
     * Teams with their members; people without teams.manage see the teams they are in. Manage review P12: the members
     * and where rules name each team are read once for all teams; each team says the version of its member list (P8).
     */
    public List<Map<String, Object>> list(User by) {
        boolean all = cr.can(by, "teams.manage") || cr.people.mayListPeople(by);
        Map<String, List<Map<String, Object>>> members = new HashMap<>();
        for (Map<String, Object> m : db.query("SELECT team_id, username, team_role FROM team_members ORDER BY team_role DESC, username"))
            members.computeIfAbsent((String) m.get("team_id"), k -> new ArrayList<>()).add(Map.of("username", m.get("username"), "team_role", m.get("team_role")));
        Map<String, List<String>> uses = all ? cr.people.teamRuleUses() : null;
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> t : db.query("SELECT * FROM teams ORDER BY name")) {
            List<Map<String, Object>> mine = members.getOrDefault((String) t.get("id"), List.of());
            if (!all && mine.stream().noneMatch(m -> by.username().equals(m.get("username")))) continue;
            Map<String, Object> m = new LinkedHashMap<>(t);
            m.put("members", mine);
            m.put("members_version", membersVersion(mine));
            m.put("used_in", uses != null ? uses.getOrDefault((String) t.get("name"), List.of()) : usedIn((String) t.get("name")));
            out.add(m);
        }
        return out;
    }

    /** Manage review P8: a member list's version, from who is in it and as what. */
    static String membersVersion(List<Map<String, Object>> members) {
        List<String> each = new ArrayList<>();
        for (Map<String, Object> m : members) each.add(m.get("username") + "=" + m.get("team_role"));
        Collections.sort(each);
        return Security.sha256(String.join(",", each)).substring(0, 16);
    }

    public Map<String, Object> save(User by, String teamId, String name, String description, String ip) {
        cr.require(by, "teams.manage", "manage teams");
        String n = name == null ? "" : name.trim();
        if (!NAME.matcher(n).matches()) throw new OoaException("CR.BAD_INPUT", "Team names use letters, digits, . _ - (up to 80)");
        String id = teamId == null || teamId.isBlank() ? id("team") : teamId;
        if (teamId == null || teamId.isBlank()) {
            cr.nameFree("SELECT name FROM teams WHERE LOWER(name) = ?", "team", n);
            db.update("INSERT INTO teams (id, name, description, created, created_by) VALUES (?,?,?,?,?)", id, n, description, now(), by.username());
        }
        else {
            Map<String, Object> old = db.one("SELECT name FROM teams WHERE id = ?", id);
            if (old == null) throw notFound("Team");
            if (!old.get("name").equals(n)) throw new OoaException("CR.BAD_INPUT", "A team keeps its name (rules name it as team:" + old.get("name") + "); create a new team instead");
            db.update("UPDATE teams SET description = ? WHERE id = ?", description, id);
        }
        cr.audit.record(by.username(), "team.save", "team", n, null, "ok", ip);
        return Map.of("id", id, "name", n);
    }

    /** Where rules name the team: agent folders, work queues, vault folders and run-as grants (manage review P4; an access review). */
    List<String> usedIn(String name) { return cr.people.ruleUses("team:" + name); }

    /** Deletes a team that no rule names any more (folder permissions, vault folders, queue members, run-as grants). */
    public void delete(User by, String teamId, String ip) {
        cr.require(by, "teams.manage", "manage teams");
        Map<String, Object> t = db.one("SELECT name FROM teams WHERE id = ?", teamId);
        if (t == null) throw notFound("Team");
        List<String> used = usedIn((String) t.get("name"));
        if (!used.isEmpty()) throw new OoaException("CR.IN_USE", "The team is still named in " + String.join(", ", used), "Remove it there first.", false, Map.of("used_by", used));
        db.tx(() -> { db.update("DELETE FROM team_members WHERE team_id = ?", teamId); db.update("DELETE FROM team_global_values WHERE team_id = ?", teamId);
            db.update("DELETE FROM teams WHERE id = ?", teamId); return null; });
        cr.audit.record(by.username(), "team.delete", "team", (String) t.get("name"), null, "ok", ip);
    }

    /** Replaces the members [{username, role: member | lead}]. Administrators, or a lead of the team (who stays a lead). */
    public void setMembers(User by, String teamId, List<Object> members, String ip) { setMembers(by, teamId, members, null, ip); }

    /**
     * Replaces the members. Manage review P8: with version (the team's members_version when the list was read), a list
     * changed by someone else since is refused, so neither change is lost.
     */
    public void setMembers(User by, String teamId, List<Object> members, String version, String ip) {
        Map<String, Object> t = db.one("SELECT name FROM teams WHERE id = ?", teamId);
        if (t == null) throw notFound("Team");
        boolean admin = cr.can(by, "teams.manage");
        boolean lead = db.one("SELECT username FROM team_members WHERE team_id = ? AND username = ? AND team_role = 'lead'", teamId, by.username()) != null;
        if (!admin && !lead) throw denied("change this team's members");
        List<String[]> clean = clean(members);
        db.tx(() -> {
            if (version != null && !version.isBlank() && !version.equals(membersVersion(current(teamId))))
                throw new OoaException("CR.CONFLICT", "Someone else changed the members of " + t.get("name") + " while you were changing them", "Reload the team, then make your change again.");
            apply(by, teamId, admin, clean);
            return null;
        });
        cr.audit.record(by.username(), "team.members", "team", (String) t.get("name"), Map.of("members", clean.stream().map(c -> c[0] + "=" + c[1]).toList()), "ok", ip);
    }

    /**
     * Manage review P8: adds and removes members (add: [{username, role}], remove: user names), applied to the list as it
     * is now, so two people changing the team at once both keep their changes. The same rules as setMembers.
     */
    public void changeMembers(User by, String teamId, List<Object> add, List<String> remove, String ip) {
        Map<String, Object> t = db.one("SELECT name FROM teams WHERE id = ?", teamId);
        if (t == null) throw notFound("Team");
        boolean admin = cr.can(by, "teams.manage");
        boolean lead = db.one("SELECT username FROM team_members WHERE team_id = ? AND username = ? AND team_role = 'lead'", teamId, by.username()) != null;
        if (!admin && !lead) throw denied("change this team's members");
        List<String[]> adds = clean(add);
        Set<String> gone = new HashSet<>(remove == null ? List.of() : remove);
        db.tx(() -> {
            Map<String, String[]> next = new LinkedHashMap<>();
            for (Map<String, Object> m : current(teamId)) if (!gone.contains((String) m.get("username"))) next.put((String) m.get("username"), new String[]{(String) m.get("username"), (String) m.get("team_role")});
            for (String[] a : adds) next.put(a[0], a);
            apply(by, teamId, admin, new ArrayList<>(next.values()));
            return null;
        });
        cr.audit.record(by.username(), "team.members", "team", (String) t.get("name"), Map.of("added", adds.stream().map(c -> c[0] + "=" + c[1]).toList(), "removed", new ArrayList<>(gone)), "ok", ip);
    }

    private List<Map<String, Object>> current(String teamId) {
        return db.query("SELECT username, team_role FROM team_members WHERE team_id = ? ORDER BY team_role DESC, username", teamId);
    }

    /** [{username, role}] checked: a known person, member or lead, each once. */
    private List<String[]> clean(List<Object> members) {
        List<String[]> clean = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object o : members == null ? List.of() : members) {
            if (!(o instanceof Map<?, ?> m)) throw new OoaException("CR.BAD_INPUT", "Each member is {username, role}");
            String u = String.valueOf(m.get("username")), r = m.get("role") == null ? "member" : String.valueOf(m.get("role"));
            if (!ROLES.contains(r)) throw new OoaException("CR.BAD_INPUT", "A team role is member or lead");
            if (db.one("SELECT id FROM users WHERE username = ?", u) == null) throw notFound("User " + u);
            if (seen.add(u)) clean.add(new String[]{u, r});
        }
        return clean;
    }

    /** Writes the member list: a lead keeps themselves as a lead, and only administrators appoint or remove leads. */
    private void apply(User by, String teamId, boolean admin, List<String[]> clean) {
        if (!admin && clean.stream().noneMatch(c -> c[0].equals(by.username()) && c[1].equals("lead")))
            throw new OoaException("CR.BAD_INPUT", "Keep yourself as a lead, or you could not change the team any more");
        if (!admin) {
            // a lead changes the members; only administrators appoint or remove leads (as GitHub's maintainers)
            Set<String> before = new HashSet<>();
            for (Map<String, Object> m : db.query("SELECT username FROM team_members WHERE team_id = ? AND team_role = 'lead'", teamId)) before.add((String) m.get("username"));
            Set<String> after = new HashSet<>();
            for (String[] c : clean) if (c[1].equals("lead")) after.add(c[0]);
            if (!before.equals(after)) throw new OoaException("CR.FORBIDDEN", "Only an administrator appoints or removes team leads", "Change the members only, or ask an administrator.");
        }
        db.update("DELETE FROM team_members WHERE team_id = ?", teamId);
        for (String[] c : clean) db.update("INSERT INTO team_members (team_id, username, team_role) VALUES (?,?,?)", teamId, c[0], c[1]);
    }
}
