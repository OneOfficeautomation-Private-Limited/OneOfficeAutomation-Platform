package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Each person's own list settings for the Ideas page (C1, C18, X1): the filters they saved under a name (kept as the
 * list's address query, such as stage=approved&sort=score) and the columns they hid. The built-in views (My ideas, To
 * assess, Approved not started) are worked out in the console from the stage kinds; these are the person's own. Nobody
 * sees another person's views.
 */
public final class IdeaViews {
    private final ModuleContext ctx;

    public IdeaViews(ModuleContext ctx) { this.ctx = ctx; }

    public Map<String, Object> mine(User u) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("views", ctx.db().query("SELECT id, name, query FROM idea_views WHERE username = ? ORDER BY name", u.username()));
        Map<String, Object> p = ctx.db().one("SELECT hidden_columns FROM idea_prefs WHERE username = ?", u.username());
        out.put("hidden_columns", p == null || p.get("hidden_columns") == null ? null : csv(p.get("hidden_columns")));
        return out;
    }

    public Map<String, Object> save(User u, Map<String, Object> b) {
        String name = b.get("name") == null ? "" : String.valueOf(b.get("name")).trim();
        String query = b.get("query") == null ? "" : String.valueOf(b.get("query")).trim();
        if (name.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Give the view a name");
        if (name.length() > 80) throw new OoaException("CR.BAD_INPUT", "A view's name is up to 80 characters");
        if (query.length() > 1000) throw new OoaException("CR.BAD_INPUT", "The view has too many filters to keep");
        // saving a view again under its name replaces it, so it never counts against the limit
        if (ctx.count("SELECT COUNT(*) AS n FROM idea_views WHERE username = ? AND name <> ?", u.username(), name) >= 30) throw new OoaException("CR.BAD_INPUT", "You can keep up to 30 views", "Delete one you no longer use.");
        ctx.db().update("DELETE FROM idea_views WHERE username = ? AND name = ?", u.username(), name);
        ctx.db().update("INSERT INTO idea_views (id, username, name, query, created) VALUES (?,?,?,?,?)", id("iv"), u.username(), name, query, now());
        return mine(u);
    }

    public Map<String, Object> delete(User u, String id) {
        if (ctx.db().update("DELETE FROM idea_views WHERE id = ? AND username = ?", id, u.username()) == 0) throw notFound("View " + id);
        return mine(u);
    }

    public Map<String, Object> columns(User u, Object hidden) {
        List<String> cols = new ArrayList<>();
        if (hidden instanceof List<?> l) for (Object o : l) { String s = String.valueOf(o); if (s.matches("[a-z_]{1,30}") && !cols.contains(s)) cols.add(s); }
        String joined = String.join(",", cols);
        if (joined.length() > 1000) throw new OoaException("CR.BAD_INPUT", "Too many columns");
        ctx.db().update("DELETE FROM idea_prefs WHERE username = ?", u.username());
        ctx.db().update("INSERT INTO idea_prefs (username, hidden_columns, updated) VALUES (?,?,?)", u.username(), joined, now());
        return mine(u);
    }
}
