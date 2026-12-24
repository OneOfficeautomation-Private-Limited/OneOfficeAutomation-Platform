package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.now;

/**
 * An app's versions (upgrade A6/X4, 20 Dec 2026): every publish keeps the pages as they were published, with who,
 * when and a comment, in app_versions. Makers list them, read one to compare it with another (or with the draft) and
 * restore one, which publishes it again as a new version, so nothing is lost and the trail stays in order.
 */
public final class AppVersions {
    private final ModuleContext ctx;
    private final Db db;
    private final Apps apps;

    public AppVersions(ModuleContext ctx, Apps apps) { this.ctx = ctx; this.db = ctx.db(); this.apps = apps; }

    static int next(Db db, String appId) {
        Map<String, Object> r = db.one("SELECT MAX(version) AS v FROM app_versions WHERE app_id = ?", appId);
        return r == null || r.get("v") == null ? 1 : ((Number) r.get("v")).intValue() + 1;
    }

    static void insert(Db db, String appId, int version, String name, String json, String comment, String by) {
        db.update("INSERT INTO app_versions (app_id, version, name, definition, comment, published, published_by) VALUES (?,?,?,?,?,?,?)",
            appId, version, name, json, comment == null || comment.isBlank() ? null : comment, now(), by);
    }

    /** The versions, newest first, without their pages. */
    public List<Map<String, Object>> list(User by, String appId) {
        Map<String, Object> app = apps.app(appId);
        apps.requireEdit(by, app);
        List<Map<String, Object>> out = new ArrayList<>();
        Object live = app.get("version");
        for (Map<String, Object> r : db.query("SELECT version, name, comment, published, published_by FROM app_versions WHERE app_id = ? ORDER BY version DESC", appId)) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("live", Apps.live(app) && live != null && ((Number) live).intValue() == ((Number) r.get("version")).intValue());
            out.add(m);
        }
        return out;
    }

    /** One version with its pages; "draft" names the draft (or the published pages when there is no draft). */
    public Map<String, Object> get(User by, String appId, String version) {
        Map<String, Object> app = apps.app(appId);
        apps.requireEdit(by, app);
        if (version.equals("draft")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("version", "draft");
            m.put("name", app.get("name"));
            m.put("definition", apps.definition(app, true));
            return m;
        }
        Map<String, Object> r = row(appId, version);
        Map<String, Object> m = new LinkedHashMap<>(r);
        m.put("definition", JsonLite.parse((String) r.get("definition")));
        return m;
    }

    private Map<String, Object> row(String appId, String version) {
        int v;
        try { v = Integer.parseInt(version); } catch (NumberFormatException e) { throw new OoaException("CR.BAD_INPUT", "A version is a number"); }
        Map<String, Object> r = db.one("SELECT version, name, definition, comment, published, published_by FROM app_versions WHERE app_id = ? AND version = ?", appId, v);
        if (r == null) throw ModuleContext.notFound("Version " + v + " of the app");
        return r;
    }

    /** Publishes an earlier version again, as the next version; checked as any publish (the restorer becomes the publisher). */
    public Map<String, Object> restore(User by, String appId, String version, String ip) {
        Map<String, Object> app = apps.app(appId);
        apps.requireEdit(by, app);
        Map<String, Object> r = row(appId, version);
        Map<String, Object> def = apps.clean(JsonLite.parse((String) r.get("definition")));
        apps.checkActions(by, def);
        db.update("UPDATE apps SET draft = ? WHERE id = ?", JsonLite.write(def), appId);
        Map<String, Object> out = apps.publish(by, appId, Map.of("comment", "Restored version " + r.get("version")), ip);
        ctx.audit(by.username(), "app.restore", "app", appId, Map.of("name", app.get("name"), "from_version", r.get("version")), "ok", ip);
        return out;
    }
}
