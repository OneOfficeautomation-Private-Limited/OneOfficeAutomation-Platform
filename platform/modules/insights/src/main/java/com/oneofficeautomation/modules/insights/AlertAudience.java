package com.oneofficeautomation.modules.insights;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import java.util.*;

/**
 * Monitor review AL1/AL3/AL7: who may see an alert, and who may be told of it.
 * <ul>
 *   <li>An alert about an agent (bot_path) is for people who may see the agent's folder; one about runners or pools
 *   for people who see runners (devices.view); about a work queue for people who see that queue; about an AI budget
 *   for people who see model connections; about a trigger for people who see triggers. The list, its open count and
 *   acknowledging all apply this, the list in SQL so a page is a full page.</li>
 *   <li>At delivery each named person (user:NAME) is checked as they are now, a role (role:NAME) as the role alone (its
 *   members may only see more), and an e-mail address that belongs to a person as that person. People who may not see
 *   the alert are left out and listed as left out. Channels that go outside (other e-mail addresses, Teams, the
 *   webhook) get the alert in full only while the rule's last editor may see it; otherwise they get a notice without
 *   the details (the rule and the severity, and where to look).</li>
 * </ul>
 */
public final class AlertAudience {
    static final Set<String> RUNNER_KINDS = Set.of("runner_offline", "runner_old_version", "pool_no_runner");
    static final Set<String> QUEUE_KINDS = Set.of("queue_overdue", "queue_held");

    private final ModuleContext ctx;
    private final Db db;

    public AlertAudience(ModuleContext ctx) { this.ctx = ctx; this.db = ctx.db(); }

    /** Whether the alert (bot_path, kind, subject) is about something not everyone may see. */
    static boolean restricted(Map<String, Object> a) {
        String kind = String.valueOf(a.get("kind"));
        return a.get("bot_path") != null || RUNNER_KINDS.contains(kind) || QUEUE_KINDS.contains(kind) || kind.equals("ai_budget") || kind.equals("trigger_events_kept");
    }

    /** Whether this person may see the alert now. */
    public boolean visible(User u, Map<String, Object> a) {
        if (a.get("bot_path") instanceof String bot && !ctx.mayView(u, bot)) return false;
        String kind = String.valueOf(a.get("kind"));
        if (RUNNER_KINDS.contains(kind)) return ctx.can(u, "devices.view");
        if (QUEUE_KINDS.contains(kind)) return ctx.can(u, "queues.view") && (a.get("subject") == null || ctx.queueAllows(u, String.valueOf(a.get("subject")), "view"));
        if (kind.equals("ai_budget")) return ctx.can(u, "connections.view") || ctx.can(u, "connections.manage");
        if (kind.equals("trigger_events_kept")) return ctx.can(u, "triggers.view");
        return true;
    }

    /**
     * Adds to conds (with params) what keeps the alerts list to those this person may see: the folder clause on
     * bot_path, and the kinds and queues they may not see.
     */
    public void where(User u, List<String> conds, List<Object> params) {
        String scope = ctx.folderScope(u, "view", "bot_path", params);
        if (scope != null) conds.add("(bot_path IS NULL OR " + scope + ")");
        if (!ctx.can(u, "devices.view")) conds.add("kind NOT IN ('runner_offline', 'runner_old_version', 'pool_no_runner')");
        if (!ctx.can(u, "connections.view") && !ctx.can(u, "connections.manage")) conds.add("kind <> 'ai_budget'");
        if (!ctx.can(u, "triggers.view")) conds.add("kind <> 'trigger_events_kept'");
        if (!ctx.can(u, "queues.view")) conds.add("kind NOT IN ('queue_overdue', 'queue_held')");
        else {
            List<String> hidden = new ArrayList<>();
            for (Map<String, Object> q : db.query("SELECT id FROM queues")) if (!ctx.queueAllows(u, (String) q.get("id"), "view")) hidden.add((String) q.get("id"));
            if (!hidden.isEmpty()) conds.add("NOT (kind IN ('queue_overdue', 'queue_held') AND " + ModuleContext.sqlIn("subject", hidden, params) + ")");
        }
    }

    // ---------- recipients ----------

    /** An enabled person by user name, or null. */
    User person(String username) {
        Map<String, Object> r = db.one("SELECT * FROM users WHERE username = ? AND enabled = TRUE", username);
        return r == null ? null : ModuleContext.userOf(r);
    }

    /** The enabled person an e-mail address belongs to, or null (an address outside). */
    User personByAddress(String address) {
        Map<String, Object> r = db.one("SELECT * FROM users WHERE LOWER(email) = ? AND enabled = TRUE", address.trim().toLowerCase(Locale.ROOT));
        return r == null ? null : ModuleContext.userOf(r);
    }

    /** Whether a recipient (user:NAME or role:NAME) may be told of the alert. */
    public boolean mayBeTold(String recipient, Map<String, Object> a) {
        if (!restricted(a)) return true;
        if (recipient.startsWith("user:")) {
            User u = person(recipient.substring(5));
            return u != null && visible(u, a);
        }
        if (recipient.startsWith("role:")) {
            String role = recipient.substring(5);
            if (role.equals("*") || !ctx.roleExists(role)) return false;
            // the role alone: no person of that name exists (user names have no colon; PostgreSQL refuses a zero character), so only the role's own permissions and folder entries count
            return visible(new User("role:" + role, "role:" + role, role, role, false), a);
        }
        return false;
    }

    /** Whether channels outside (other addresses, Teams, the webhook) may get the alert in full: its rule's last editor may see it. */
    public boolean outsideInFull(Map<String, Object> rule, Map<String, Object> a) {
        if (!restricted(a)) return true;
        Object who = rule.get("updated_by") != null ? rule.get("updated_by") : rule.get("created_by");
        if (who == null) return false;
        User u = person(String.valueOf(who));
        return u != null && visible(u, a);
    }
}
