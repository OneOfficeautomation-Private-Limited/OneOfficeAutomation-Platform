package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/**
 * Who may use a Prompt Skill besides its owner (upgrade review 20 Dec 2026, B14 and X3): everyone (the old Shared box),
 * or chosen roles, teams, people and folders, written as the console's one sharing picker writes them: role:NAME,
 * team:NAME, user:NAME, and folder:PATH (people who may see that folder, and so the agents they run from it). Checked
 * on the server when the list is read, a skill is opened, and a run is given its skills.
 */
final class SkillSharing {
    static final int MAX = 50;
    private final ModuleContext ctx;

    SkillSharing(ModuleContext ctx) { this.ctx = ctx; }

    /** The tokens to keep, checked: at most 50, each user:, role:, team: or folder: with a name. */
    List<String> check(Object value) {
        List<String> out = new ArrayList<>();
        if (value == null) return out;
        if (!(value instanceof List<?> l)) throw new OoaException("CR.BAD_INPUT", "Share with is a list such as [\"role:finance\", \"team:sales\", \"folder:Finance\"]");
        for (Object o : l) {
            String t = String.valueOf(o).strip();
            if (t.isEmpty()) continue;
            int c = t.indexOf(':');
            String kind = c > 0 ? t.substring(0, c) : "", name = c > 0 ? t.substring(c + 1).strip() : "";
            if (!Set.of("user", "role", "team", "folder").contains(kind) || name.isEmpty() || name.length() > 300)
                throw new OoaException("CR.BAD_INPUT", "Share with '" + t + "' is not a role, team, person or folder", "Pick roles, teams, people or folders in Share with.");
            if (kind.equals("role") && !name.equals("*") && !ctx.roleExists(name)) throw ModuleContext.notFound("Role " + name);
            String token = kind.equals("folder") ? "folder:" + ctx.normalizeFolder(name) : kind + ":" + name;
            if (!out.contains(token)) out.add(token);
        }
        if (out.size() > MAX) throw new OoaException("CR.BAD_INPUT", "Share a skill with up to " + MAX + " roles, teams, people and folders", "Share it with a team or a role instead of many people.");
        return out;
    }

    /** Whether a person is one the skill is shared with (by role, team, name or a folder they may see). */
    boolean allows(String username, String role, List<String> share) {
        if (share == null || share.isEmpty() || username == null) return false;
        List<String> mine = ctx.principalsOf(username, role);
        Map<String, Map<String, String>> entries = null;
        for (String t : share) {
            if (mine.contains(t)) return true;
            if (t.startsWith("folder:")) {
                if (entries == null) entries = ctx.folderEntries();
                try { if (ctx.atLeast(ctx.folderAccess(username, role, t.substring(7), entries), "view")) return true; }
                catch (RuntimeException ignored) { /* a folder that is gone shares with no one */ }
            }
        }
        return false;
    }

    boolean allows(User u, List<String> share) { return allows(u.username(), u.role(), share); }

    /** For a run: the person it runs as, by name (their main role read from their account). */
    boolean allowsRunAs(String principal, List<String> share) {
        if (share == null || share.isEmpty()) return false;
        User u = ctx.activeUser(principal);
        return u != null && allows(u, share);
    }
}
