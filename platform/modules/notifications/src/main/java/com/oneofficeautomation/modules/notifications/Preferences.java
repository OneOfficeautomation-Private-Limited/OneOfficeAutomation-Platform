package com.oneofficeautomation.modules.notifications;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/**
 * Notification preferences (G2 N2, 16 Dec 2026; docs/design/notifications-architecture.md): for each catalogued event,
 * three ways to be told: in the app (the bell), by e-mail at once, and in the e-mail summary. All three off is off.
 *
 * <p>Three levels, each one over the one before: the catalogue's defaults, the workspace's defaults, the defaults of a
 * person's roles (a channel is on when any of their roles turns it on), and the person's own choice from the bell's
 * cog. An administrator may lock an event, for everyone (workspace) or for a role: the person then cannot change it.
 * The bell honours "in the app" at once; the two e-mail channels are used once e-mail is set up (N3).
 *
 * <p>Table notification_prefs (the module's schema version 2): scope workspace (key *), role (key: the role) or person
 * (key: the username), the event, the three channels and the lock (workspace and role rows only).
 */
public final class Preferences {
    /** The three channels, in the order the console shows them. */
    public static final List<String> CHANNELS = List.of("in_app", "email_now", "summary");
    static final String WORKSPACE = "*";

    /** A resolved choice: the channels, whether a lock fixes it, and which level it came from. */
    public record Choice(boolean inApp, boolean emailNow, boolean summary, boolean locked, String from) {
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("in_app", inApp); m.put("email_now", emailNow); m.put("summary", summary); m.put("locked", locked); m.put("from", from);
            return m;
        }
        boolean wants(String channel) {
            return switch (channel) { case "in_app" -> inApp; case "email_now" -> emailNow; case "summary" -> summary; default -> false; };
        }
    }

    private final ModuleContext ctx;
    private final Db db;

    public Preferences(ModuleContext ctx) { this.ctx = ctx; this.db = ctx.db(); }

    /**
     * The catalogue's default for an event: in the app always; e-mail at once for critical events (as the design says);
     * the summary for errors and warnings. A workspace changes these with its own defaults.
     */
    static Choice catalogueDefault(Catalogue.Event e) {
        String s = e.severity();
        return new Choice(true, s.equals("critical"), s.equals("error") || s.equals("warning"), false, "default");
    }

    // ---------- reading ----------

    /** What this person gets for every catalogued event. */
    public Map<String, Choice> forPerson(User u) {
        List<String> roles = ctx.rolesOf(u.username(), u.role());
        Map<String, Map<String, Object>> workspace = rows("workspace", WORKSPACE);
        Map<String, List<Map<String, Object>>> byRole = new HashMap<>();
        if (!roles.isEmpty()) for (Map<String, Object> r : db.query("SELECT * FROM notification_prefs WHERE scope = 'role' AND scope_key IN (" + marks(roles.size()) + ")", roles.toArray()))
            byRole.computeIfAbsent((String) r.get("event"), k -> new ArrayList<>()).add(r);
        Map<String, Map<String, Object>> mine = rows("person", u.username());
        Map<String, Choice> out = new LinkedHashMap<>();
        for (Catalogue.Event e : Catalogue.EVENTS.values()) out.put(e.type(), resolve(e, workspace.get(e.type()), byRole.getOrDefault(e.type(), List.of()), mine.get(e.type())));
        return out;
    }

    /** The levels, one over the other: a lock stops the levels below it. */
    static Choice resolve(Catalogue.Event e, Map<String, Object> workspace, List<Map<String, Object>> roles, Map<String, Object> person) {
        Choice c = catalogueDefault(e);
        if (workspace != null) {
            c = choice(workspace, "workspace");
            if (c.locked()) return c;
        }
        if (!roles.isEmpty()) {
            boolean app = false, now = false, sum = false, locked = false;
            for (Map<String, Object> r : roles) {
                app |= bool(r.get("in_app")); now |= bool(r.get("email_now")); sum |= bool(r.get("summary")); locked |= bool(r.get("locked"));
            }
            c = new Choice(app, now, sum, locked, "role");
            if (locked) return c;
        }
        if (person != null) c = new Choice(bool(person.get("in_app")), bool(person.get("email_now")), bool(person.get("summary")), false, "person");
        return c;
    }

    /** The events a person does not want in the bell (the list and the count leave them out). */
    public Set<String> hiddenInApp(User u) {
        Set<String> off = new HashSet<>();
        forPerson(u).forEach((type, c) -> { if (!c.inApp()) off.add(type); });
        return off;
    }

    /** The people's own view for the cog: every event with its label, severity and their resolved choice. */
    public Map<String, Object> mine(User u) {
        Map<String, Choice> mine = forPerson(u);
        List<Map<String, Object>> events = new ArrayList<>();
        for (Catalogue.Event e : Catalogue.EVENTS.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("event", e.type()); m.put("label", e.label()); m.put("severity", e.severity());
            m.putAll(mine.get(e.type()).toMap());
            events.add(m);
        }
        return Map.of("events", events, "channels", CHANNELS, "may_set_defaults", ctx.can(u, "settings.manage"));
    }

    /** For administrators: the catalogue's defaults, the workspace's and every role's rows. */
    public Map<String, Object> defaults(User by) {
        ctx.require(by, "settings.manage", "set notification defaults");
        List<Map<String, Object>> events = new ArrayList<>();
        for (Catalogue.Event e : Catalogue.EVENTS.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("event", e.type()); m.put("label", e.label()); m.put("severity", e.severity());
            m.put("catalogue", catalogueDefault(e).toMap());
            events.add(m);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT * FROM notification_prefs WHERE scope IN ('workspace', 'role') ORDER BY scope DESC, scope_key, event")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("scope", r.get("scope")); m.put("role", "role".equals(r.get("scope")) ? r.get("scope_key") : null); m.put("event", r.get("event"));
            m.putAll(choice(r, String.valueOf(r.get("scope"))).toMap());
            m.put("updated", String.valueOf(r.get("updated"))); m.put("updated_by", r.get("updated_by"));
            rows.add(m);
        }
        return Map.of("events", events, "rows", rows, "channels", CHANNELS);
    }

    // ---------- changing ----------

    /** A person's own choice for one event (refused when locked); reset: back to the defaults. */
    public Map<String, Object> setMine(User u, Map<String, Object> b) {
        String event = event(b.get("event"));
        Choice now = forPerson(u).get(event);
        if (now.locked()) throw new OoaException("CR.FORBIDDEN", "Your administrator has set how you are told about this event", "Ask an administrator to change it.");
        if (Boolean.TRUE.equals(b.get("reset"))) db.update("DELETE FROM notification_prefs WHERE scope = 'person' AND scope_key = ? AND event = ?", u.username(), event);
        else upsert("person", u.username(), event, channels(b, now), false, u.username());
        return mine(u);
    }

    /** An administrator's default for everyone (scope workspace) or a role, with its lock; reset removes the row. */
    public Map<String, Object> setDefault(User by, Map<String, Object> b, String ip) {
        ctx.require(by, "settings.manage", "set notification defaults");
        String event = event(b.get("event"));
        String scope = String.valueOf(b.getOrDefault("scope", "workspace"));
        String key;
        if (scope.equals("workspace")) key = WORKSPACE;
        else if (scope.equals("role")) {
            key = b.get("role") instanceof String r ? r.strip() : "";
            if (key.isEmpty() || !ctx.roleExists(key)) throw new OoaException("CR.BAD_INPUT", "Choose a role that exists", "Roles are under Manage > Roles.");
        } else throw new OoaException("CR.BAD_INPUT", "Scope must be workspace or role");
        boolean reset = Boolean.TRUE.equals(b.get("reset"));
        if (reset) db.update("DELETE FROM notification_prefs WHERE scope = ? AND scope_key = ? AND event = ?", scope, key, event);
        else upsert(scope, key, event, channels(b, catalogueDefault(Catalogue.EVENTS.get(event))), Boolean.TRUE.equals(b.get("locked")), by.username());
        Map<String, Object> d = new LinkedHashMap<>(b);
        d.put("scope", scope); d.put("event", event);
        ctx.audit(by.username(), "notification.defaults", "notification_prefs", scope + ":" + key + ":" + event, d, "ok", ip);
        return defaults(by);
    }

    // ---------- helpers ----------

    private Map<String, Map<String, Object>> rows(String scope, String key) {
        Map<String, Map<String, Object>> out = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT * FROM notification_prefs WHERE scope = ? AND scope_key = ?", scope, key)) out.put((String) r.get("event"), r);
        return out;
    }

    private void upsert(String scope, String key, String event, boolean[] ch, boolean locked, String by) {
        Object now = ControlRoom.now();
        int n = db.update("UPDATE notification_prefs SET in_app = ?, email_now = ?, summary = ?, locked = ?, updated = ?, updated_by = ? WHERE scope = ? AND scope_key = ? AND event = ?",
                ch[0], ch[1], ch[2], locked, now, by, scope, key, event);
        if (n == 0) db.update("INSERT INTO notification_prefs (scope, scope_key, event, in_app, email_now, summary, locked, updated, updated_by) VALUES (?,?,?,?,?,?,?,?,?)",
                scope, key, event, ch[0], ch[1], ch[2], locked, now, by);
    }

    /** The three channels from a request; a channel left out keeps its value in base. */
    private static boolean[] channels(Map<String, Object> b, Choice base) {
        boolean[] out = new boolean[3];
        for (int i = 0; i < 3; i++) {
            String ch = CHANNELS.get(i);
            Object v = b.get(ch);
            if (v != null && !(v instanceof Boolean)) throw new OoaException("CR.BAD_INPUT", ch + " must be true or false");
            out[i] = v == null ? base.wants(ch) : (Boolean) v;
        }
        return out;
    }

    private static String event(Object o) {
        if (!(o instanceof String s) || !Catalogue.has(s)) throw new OoaException("CR.BAD_INPUT", "Unknown notification event", "Events: " + String.join(", ", Catalogue.EVENTS.keySet()));
        return s;
    }

    private static Choice choice(Map<String, Object> r, String from) {
        return new Choice(bool(r.get("in_app")), bool(r.get("email_now")), bool(r.get("summary")), bool(r.get("locked")), from);
    }

    static boolean bool(Object o) { return o instanceof Boolean b ? b : o instanceof Number n ? n.intValue() != 0 : "true".equalsIgnoreCase(String.valueOf(o)) || "1".equals(String.valueOf(o)); }

    private static String marks(int n) { return String.join(",", Collections.nCopies(n, "?")); }
}
