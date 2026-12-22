package com.oneofficeautomation.controlroom.runs;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.People;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

import static com.oneofficeautomation.controlroom.ControlRoom.notFound;
import static com.oneofficeautomation.controlroom.ControlRoom.now;

/**
 * Run review X2 (21 Dec 2026): who may start runs as another person. A run that runs as someone uses that person's
 * vault access and default runner, so naming them is a grant they (or an administrator) give: user:x, role:r or team:t
 * may run agents as them. Everyone may run as themselves; administrators and people with runs.run_as_anyone (manage
 * review P5) may run as anyone. Checked when a
 * run starts (by hand, from a schedule or a trigger, at every firing), so a grant taken back stops the schedules and
 * triggers that relied on it.
 */
public final class RunAsGrants {
    private final ControlRoom cr;

    public RunAsGrants(ControlRoom cr) { this.cr = cr; }

    /** Whether requestedBy (with this role) may start runs as runAs. */
    public boolean may(String requestedBy, String role, String runAs) {
        if (runAs == null || runAs.isBlank() || runAs.equals(requestedBy)) return true;
        if (cr.rolesOf(requestedBy, role).stream().anyMatch(r -> cr.allowed(r, People.RUN_AS_ANYONE))) return true;   // administrators have it too
        List<String> mine = cr.teams.principalsOf(requestedBy, role);
        for (Map<String, Object> g : cr.db.query("SELECT principal FROM run_as_grants WHERE run_as = ?", runAs))
            if (mine.contains(String.valueOf(g.get("principal")))) return true;
        return false;
    }

    public void require(String requestedBy, String role, String runAs) {
        if (!may(requestedBy, role, runAs))
            throw new OoaException("CR.FORBIDDEN", requestedBy + " may not run agents as " + runAs,
                    "Ask " + runAs + " or an administrator to let you run agents as them (Users, Who may run as this person).");
    }

    /** Who may run as this person: themselves and administrators see it. */
    public List<Map<String, Object>> list(User by, String runAs) {
        mayManage(by, runAs);
        return cr.db.query("SELECT principal, granted_by, granted FROM run_as_grants WHERE run_as = ? ORDER BY principal", runAs);
    }

    /** Let a user, role or team run agents as this person. */
    public void grant(User by, String runAs, String principal, String ip) {
        mayManage(by, runAs);
        if (principal == null || principal.isBlank()) throw new OoaException("CR.BAD_INPUT", "Give who may run as " + runAs, "For example user:jane, role:bot_runner or team:finance.");
        String p = principal.strip();
        cr.teams.checkPrincipal(p);
        if (p.equals("user:" + runAs)) throw new OoaException("CR.BAD_INPUT", "Everyone may already run agents as themselves");
        if (cr.db.one("SELECT run_as FROM run_as_grants WHERE run_as = ? AND principal = ?", runAs, p) != null) return;
        cr.db.update("INSERT INTO run_as_grants (run_as, principal, granted_by, granted) VALUES (?,?,?,?)", runAs, p, by.username(), now());
        cr.audit.record(by.username(), "run_as.grant", "user", runAs, Map.of("principal", p), "ok", ip);
    }

    /** Take a grant back; schedules and triggers that relied on it stop starting runs (their firing records why). */
    public void revoke(User by, String runAs, String principal, String ip) {
        mayManage(by, runAs);
        if (cr.db.update("DELETE FROM run_as_grants WHERE run_as = ? AND principal = ?", runAs, principal) == 0) throw notFound("Grant");
        cr.audit.record(by.username(), "run_as.revoke", "user", runAs, Map.of("principal", principal), "ok", ip);
    }

    /** The schedules and triggers that run as this person, with whether their owner may still do so. */
    public List<Map<String, Object>> usedBy(User by, String runAs) {
        mayManage(by, runAs);
        List<Map<String, Object>> out = new ArrayList<>();
        for (String table : List.of("schedules", "triggers"))
            for (Map<String, Object> r : cr.db.query(table.equals("schedules") ? "SELECT id, name, bot_path, created_by FROM schedules WHERE run_as = ? ORDER BY name"
                    : "SELECT id, name, bot_path, created_by FROM triggers WHERE run_as = ? ORDER BY name", runAs)) {
                Map<String, Object> m = new LinkedHashMap<>(r);
                m.put("type", table.equals("schedules") ? "schedule" : "trigger");
                Map<String, Object> owner = cr.db.one("SELECT role FROM users WHERE username = ? AND enabled = TRUE", r.get("created_by"));
                m.put("allowed", owner != null && may(String.valueOf(r.get("created_by")), (String) owner.get("role"), runAs));
                out.add(m);
            }
        return out;
    }

    private void mayManage(User by, String runAs) {
        if (cr.db.one("SELECT id FROM users WHERE username = ?", runAs) == null) throw notFound("User " + runAs);
        if (!by.username().equals(runAs)) cr.require(by, People.RUN_AS_ANYONE, "decide who may run agents as other people");   // P5: who may hand it out could take it
    }
}
