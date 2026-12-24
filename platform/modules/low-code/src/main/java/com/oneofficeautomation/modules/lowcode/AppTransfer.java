package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

import static com.oneofficeautomation.modules.lowcode.Apps.list;
import static com.oneofficeautomation.modules.lowcode.Apps.map;
import static com.oneofficeautomation.modules.lowcode.Apps.str;

/**
 * Moving apps between One CommandCenters, such as from a test one to production (upgrade A14/X5, 20 Dec 2026), and
 * copying them. An export is one JSON file: the app (its pages and settings, who may use and change it) and the names
 * of what it needs there: agents, data store entities, storage buckets and work queues. Import first checks those exist
 * and lists what is missing; an imported app always arrives as a draft, for a maker to check and publish.
 */
public final class AppTransfer {
    public static final String FORMAT = "ooa-app";

    private final ModuleContext ctx;
    private final Db db;
    private final Apps apps;

    public AppTransfer(ModuleContext ctx, Apps apps) { this.ctx = ctx; this.db = ctx.db(); this.apps = apps; }

    /** What an app's pages name: agents, entities, buckets, queues (each sorted, once). */
    static Map<String, Object> needs(Map<String, Object> def) {
        TreeSet<String> agents = new TreeSet<>(), entities = new TreeSet<>(), buckets = new TreeSet<>(), queues = new TreeSet<>();
        Map<String, Object> logo = map(map(def.get("settings")).get("logo_file"));
        if (!logo.isEmpty()) buckets.add(str(logo.get("bucket")));
        for (Object po : list(def.get("pages"))) for (Object co : list(map(po).get("components"))) {
            Map<String, Object> c = map(co);
            List<Object> buttons = new ArrayList<>();
            switch (str(c.get("kind"))) {
                case "input" -> {
                    if ("entity_choice".equals(c.get("type"))) entities.add(str(c.get("entity")));
                    if ("file".equals(c.get("type"))) buckets.add(str(c.get("bucket")));
                }
                case "records" -> { entities.add(str(c.get("entity"))); buttons.addAll(list(c.get("row_buttons"))); }
                case "button" -> buttons.add(c);
                default -> { }
            }
            for (Object b : buttons) {
                Map<String, Object> a = map(map(b).get("action"));
                switch (str(a.get("kind"))) {
                    case "run_agent" -> agents.add(str(a.get("agent")));
                    case "create_record", "update_record", "delete_record" -> entities.add(str(a.get("entity")));
                    case "add_queue_item" -> queues.add(str(a.get("queue")));
                    default -> { }
                }
            }
        }
        agents.remove(""); entities.remove(""); buckets.remove(""); queues.remove("");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("agents", new ArrayList<>(agents)); out.put("entities", new ArrayList<>(entities));
        out.put("buckets", new ArrayList<>(buckets)); out.put("queues", new ArrayList<>(queues));
        return out;
    }

    /** The app as one file; draft: its draft rather than its published pages. */
    public Map<String, Object> export(User by, String id, boolean draft, String ip) {
        Map<String, Object> app = apps.app(id);
        apps.requireEdit(by, app);
        Map<String, Object> def = apps.definition(app, draft);
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("name", app.get("name"));
        a.put("description", str(app.get("description")));
        a.put("folder", str(app.get("folder")));
        a.put("may_use", Apps.mayUseOf(app));
        a.put("editors", Apps.editorsOf(app));
        a.put("definition", def);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("format", FORMAT);
        out.put("format_version", 1);
        out.put("exported", ModuleContext.now().toString());
        out.put("exported_by", by.username());
        out.put("app", a);
        out.put("needs", needs(def));
        ctx.audit(by.username(), "app.export", "app", id, Map.of("name", app.get("name"), "draft", draft), "ok", ip);
        return out;
    }

    /** What is missing here for an exported app: [{kind, name}]. */
    List<Map<String, Object>> missing(Map<String, Object> needs) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : list(needs.get("agents")))
            if (db.one("SELECT path FROM bots WHERE path = ? AND production_version IS NOT NULL", str(o)) == null) out.add(Map.of("kind", "agent", "name", str(o)));
        for (Object o : list(needs.get("entities"))) {
            try { apps.data().entity(str(o)); } catch (OoaException e) { out.add(Map.of("kind", "entity", "name", str(o))); }
        }
        for (Object o : list(needs.get("buckets"))) {
            try { apps.data().bucket(str(o)); } catch (OoaException e) { out.add(Map.of("kind", "bucket", "name", str(o))); }
        }
        for (Object o : list(needs.get("queues")))
            if (db.one("SELECT id FROM queues WHERE name = ?", str(o)) == null) out.add(Map.of("kind", "queue", "name", str(o)));
        return out;
    }

    private static Map<String, Object> appOf(Map<String, Object> file) {
        if (!FORMAT.equals(file.get("format")) || !(file.get("app") instanceof Map<?, ?>))
            throw new OoaException("CR.BAD_INPUT", "This is not an app export file", "Choose a file made with Export in Build > Apps.");
        return map(file.get("app"));
    }

    /**
     * Imports an exported app as a draft. check: only says what is missing and which people, teams and roles do not
     * exist here (they are left out). name: another name, such as when the app's name is taken.
     */
    public Map<String, Object> importApp(User by, Map<String, Object> b, String ip) {
        ctx.require(by, "apps.manage", "make apps");
        Map<String, Object> file = map(b.get("file"));
        Map<String, Object> a = appOf(file);
        Map<String, Object> def = apps.clean(a.get("definition"));
        List<Map<String, Object>> missing = missing(needs(def));
        String name = str(b.get("name")).isEmpty() ? str(a.get("name")) : str(b.get("name"));
        boolean taken = db.one("SELECT id FROM apps WHERE LOWER(name) = ?", name.toLowerCase(Locale.ROOT)) != null;
        List<String> use = new ArrayList<>(), editors = new ArrayList<>(), dropped = new ArrayList<>();
        for (Object o : list(a.get("may_use"))) keep(str(o), use, dropped);
        for (Object o : list(a.get("editors"))) keep(str(o), editors, dropped);
        if (!editors.isEmpty() && !editors.contains("user:" + by.username())) editors.add("user:" + by.username());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", name);
        out.put("name_taken", taken);
        out.put("needs", needs(def));
        out.put("missing", missing);
        out.put("dropped", dropped);
        if (Boolean.TRUE.equals(b.get("check"))) return out;
        if (!missing.isEmpty()) throw new OoaException("CR.BAD_INPUT", "This One CommandCenter lacks what the app needs: "
            + String.join(", ", missing.stream().map(m -> m.get("kind") + " " + m.get("name")).toList()), "Bring those over first, then import the app again.");
        Map<String, Object> save = new LinkedHashMap<>();
        save.put("name", name);
        save.put("description", a.get("description"));
        save.put("folder", a.get("folder"));
        save.put("definition", def);
        save.put("may_use", use);
        save.put("editors", editors);
        save.put("draft", true);
        Map<String, Object> made = apps.save(by, null, save, ip);
        ctx.audit(by.username(), "app.import", "app", (String) made.get("id"), Map.of("name", name, "dropped", dropped), "ok", ip);
        out.put("app", made);
        return out;
    }

    private void keep(String p, List<String> into, List<String> dropped) {
        try { into.addAll(apps.principals(List.of(p), "")); } catch (OoaException e) { if (!dropped.contains(p)) dropped.add(p); }
    }

    /** A copy of an app (its draft, else its published pages) as a new draft. */
    public Map<String, Object> duplicate(User by, String id, Map<String, Object> b, String ip) {
        Map<String, Object> app = apps.app(id);
        apps.requireUse(by, app);
        ctx.require(by, "apps.manage", "make apps");
        String name = str(b.get("name"));
        if (name.isEmpty()) {
            String base = app.get("name") + " (copy)";
            name = base;
            for (int i = 2; db.one("SELECT id FROM apps WHERE LOWER(name) = ?", name.toLowerCase(Locale.ROOT)) != null; i++) name = app.get("name") + " (copy " + i + ")";
            if (name.length() > 120) name = name.substring(name.length() - 120);
        }
        Map<String, Object> save = new LinkedHashMap<>();
        save.put("name", name);
        save.put("description", app.get("description"));
        save.put("folder", app.get("folder"));
        save.put("definition", apps.definition(app, apps.mayEdit(by, app)));
        save.put("may_use", Apps.mayUseOf(app));
        save.put("draft", true);
        Map<String, Object> made = apps.save(by, null, save, ip);
        ctx.audit(by.username(), "app.duplicate", "app", (String) made.get("id"), Map.of("name", name, "from", id), "ok", ip);
        return made;
    }
}
