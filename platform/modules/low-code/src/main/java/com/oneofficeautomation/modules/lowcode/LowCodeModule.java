package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.controlroom.module.CommandCenterModule;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Low-code, a feature module of One CommandCenter (docs/architecture/13-modules.md): apps (Build > Apps, gap G67,
 * used from Run > My apps), apps embedded in other sites (G68: embed links, /api/embed/... with the embed key, the page
 * /embed/{link}) and the business data store (Manage > Data store, G66, with /api/agent/data for runners). Its first
 * tables are in the kernel's frozen baseline (versions 42-44); the permissions data.* and apps.manage are still listed
 * by the kernel. The upgrades of 20 Dec 2026 (drafts and versions, sharing with people and teams, folders, embed link
 * limits) add their columns and tables in {@link #schema()}.
 */
public final class LowCodeModule implements CommandCenterModule {
    public static final String VERSION = "1.1.0";

    public String id() { return "low-code"; }
    public String name() { return "Low-code apps and data store"; }
    public String version() { return VERSION; }

    /**
     * Version 1 (20 Dec 2026): apps get a folder, a draft beside the published pages, a status and version number, and
     * who may use and change them as user:/team:/role: principals; app_versions keeps every published version (the
     * apps of before start at version 1); embed links get an expiry, an "act as" role, the fields they may fill and a
     * use count.
     */
    public List<List<String>> schema() {
        return List.of(List.of(
            "ALTER TABLE apps ADD COLUMN folder VARCHAR(400)",
            "ALTER TABLE apps ADD COLUMN draft VARCHAR(200000)",
            "ALTER TABLE apps ADD COLUMN status VARCHAR(10)",
            "ALTER TABLE apps ADD COLUMN version INT",
            "ALTER TABLE apps ADD COLUMN may_use VARCHAR(4000)",
            "ALTER TABLE apps ADD COLUMN editors VARCHAR(4000)",
            "CREATE TABLE app_versions (app_id VARCHAR(40) NOT NULL, version INT NOT NULL, name VARCHAR(120) NOT NULL, definition VARCHAR(200000) NOT NULL, "
                + "comment VARCHAR(500), published TIMESTAMP NOT NULL, published_by VARCHAR(80) NOT NULL, PRIMARY KEY (app_id, version))",
            "INSERT INTO app_versions (app_id, version, name, definition, comment, published, published_by) SELECT id, 1, name, definition, 'Published before versions were kept', updated, published_by FROM apps",
            "UPDATE apps SET status = 'live', version = 1",
            "ALTER TABLE app_embeds ADD COLUMN expires TIMESTAMP",
            "ALTER TABLE app_embeds ADD COLUMN act_as VARCHAR(80)",
            "ALTER TABLE app_embeds ADD COLUMN allowed_fields VARCHAR(2000)",
            "ALTER TABLE app_embeds ADD COLUMN uses INT"),
            // version 2 (run review M6/M7/M9, 21 Dec 2026): a named owner whose rights the app uses instead of the last
            // publisher; the request ids of button presses (a repeated one is refused; kept a day); each person's
            // favourite and recently opened apps
            List.of(
                "ALTER TABLE apps ADD COLUMN owner VARCHAR(80)",
                "CREATE TABLE app_requests (app_id VARCHAR(40) NOT NULL, username VARCHAR(120) NOT NULL, request_id VARCHAR(80) NOT NULL, created TIMESTAMP NOT NULL, "
                    + "PRIMARY KEY (app_id, username, request_id))",
                "CREATE INDEX app_requests_created ON app_requests (created)",
                "CREATE TABLE app_marks (username VARCHAR(80) NOT NULL, app_id VARCHAR(40) NOT NULL, favourite BOOLEAN, last_opened TIMESTAMP, PRIMARY KEY (username, app_id))"));
    }

    /** The type of an app's logo file, from its name; refuses types a browser could run (such as SVG). */
    static String imageType(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".gif")) return "image/gif";
        if (p.endsWith(".webp")) return "image/webp";
        throw new OoaException("CR.BAD_INPUT", "An app's logo is a PNG, JPEG, GIF or WebP file");
    }

    public void start(ModuleContext ctx) {
        // its permissions (administrators have them all; the built-in roles named here too)
        ctx.permission("data.view", "viewer", "bot_runner", "bot_creator");
        ctx.permission("data.edit", "bot_creator");
        ctx.permission("apps.manage", "bot_creator");
        ctx.permission("data.manage");
        // A24: registry entries switched off (component:records, field:file, action:delete_record); empty keeps all on
        ctx.defineSetting(AppRegistry.SETTING, "", (v, saas) -> {
            // each part checked on its own (one pattern over the whole list could take exponential time on a crafted value)
            if (!v.isBlank() && !java.util.Arrays.stream(v.strip().split("[,\\s]+")).allMatch(p -> p.matches("(component|field|action):[a-z][a-z0-9_]*")))
                throw new OoaException("CR.BAD_INPUT", "List the parts to switch off as group:key, separated by commas, such as action:delete_record, field:file");
        });
        DataStore data = new DataStore(ctx);
        Apps apps = new Apps(ctx, data);
        AppEmbeds embeds = new AppEmbeds(ctx, apps);
        AppVersions versions = new AppVersions(ctx, apps);
        AppTransfer transfer = new AppTransfer(ctx, apps);
        AppUsage usage = new AppUsage(ctx, apps);
        AppSubmissions submissions = new AppSubmissions(ctx, apps);
        ctx.provide(DataStore.class, data);
        ctx.onFolderRenamed("entities", data::entitiesMoved);
        ctx.onFolderRenamed("buckets", data::bucketsMoved);
        // B24 (AI building blocks): records offered to other modules (knowledge bases) through the kernel's contract
        ctx.provide(com.oneofficeautomation.controlroom.module.RecordSource.class, new com.oneofficeautomation.controlroom.module.RecordSource() {
            public java.util.List<java.util.Map<String, Object>> entities(com.oneofficeautomation.controlroom.ControlRoom.User by) { return data.entities(by); }
            @SuppressWarnings("unchecked")
            public java.util.List<java.util.Map<String, Object>> records(com.oneofficeautomation.controlroom.ControlRoom.User by, String entity, int max) {
                Object r = data.records(by, String.valueOf(data.entity(entity).get("id")), java.util.Map.of("limit", String.valueOf(Math.max(1, Math.min(max, 5000))))).get("records");
                return r instanceof java.util.List<?> l ? (java.util.List<java.util.Map<String, Object>>) l : java.util.List.of();
            }
        });
        ctx.provide(Apps.class, apps);
        ctx.provide(AppRegistry.class, apps.registry());
        ctx.provide(AppEmbeds.class, embeds);
        ctx.provide(AppVersions.class, versions);
        ctx.provide(AppTransfer.class, transfer);
        ctx.provide(AppUsage.class, usage);
        ctx.provide(AppSubmissions.class, submissions);
        // run review M4: a run started from an app ended: kept on its app run, and the person who pressed is told
        ctx.onRunEnded((run, status, result) -> submissions.ended(run, status));
        // run review M10: app runs kept as long as runs, request ids a day
        ctx.every(java.time.Duration.ofMinutes(10), java.time.Duration.ofHours(1), submissions::purge);

        // /api/apps: made by apps.manage; used by their audience, acting with the publisher's rights
        ctx.route("apps", (ex, u, m, route, ip) -> {
            String[] seg = route.isEmpty() ? new String[0] : route.split("/");
            Map<String, String> q = ctx.query(ex);
            if (m.equals("POST") && seg.length == 4 && seg[1].equals("embeds") && seg[3].equals("chat-package")) {
                Map<String, Object> b = ctx.jsonBody(ex);
                ctx.sendFile(ex, embeds.chatPackage(u, seg[0], seg[2], (String) b.get("key"), (String) b.get("base_url")), "application/zip", "chat-app.zip");
                return;
            }
            if (m.equals("GET") && seg.length == 4 && seg[1].equals("records") && seg[3].equals("csv")) {
                ctx.sendFile(ex, apps.recordsCsv(u, seg[0], seg[2], q, ip), "text/csv", seg[2] + ".csv");
                return;
            }
            if (m.equals("GET") && seg.length == 2 && seg[1].equals("logo")) {
                byte[] img = apps.logo(u, seg[0]);
                ctx.sendFile(ex, img, imageType(String.valueOf(Apps.map(Apps.map(apps.definition(apps.app(seg[0]), false).get("settings")).get("logo_file")).get("path"))), "logo");
                return;
            }
            Object out;
            if (m.equals("GET") && seg.length == 0) out = Map.of("apps", apps.list(u, "1".equals(q.get("mine"))));
            else if (m.equals("POST") && seg.length == 0) out = apps.save(u, null, ctx.jsonBody(ex), ip);
            else if (m.equals("GET") && route.equals("registry")) out = apps.registry().describe();
            // run review M9: My apps as a server query; M3: the person's own submissions, across apps or per app
            else if (m.equals("GET") && route.equals("mine")) out = submissions.myApps(u, q);
            else if (m.equals("GET") && route.equals("submissions")) out = submissions.list(u, null, q);
            // A10b: the Document Automation processes an app maker may send documents to (empty when that module is off)
            else if (m.equals("GET") && route.equals("document-processes")) {
                ctx.require(u, "apps.manage", "make apps");
                com.oneofficeautomation.controlroom.module.SharedServices.DocumentIntake di = ctx.service(com.oneofficeautomation.controlroom.module.SharedServices.DocumentIntake.class);
                out = Map.of("processes", di == null ? List.of() : di.processes(u));
            }
            else if (m.equals("POST") && route.equals("import")) out = transfer.importApp(u, ctx.jsonBody(ex), ip);
            else if (m.equals("GET") && seg.length == 1) out = apps.get(u, seg[0], "1".equals(q.get("draft")));
            else if (m.equals("PUT") && seg.length == 1) out = apps.save(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("DELETE") && seg.length == 1) { apps.delete(u, seg[0], ip); out = Map.of("ok", true); }
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("act")) out = apps.act(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("submissions")) out = submissions.list(u, seg[0], q);
            else if (m.equals("PUT") && seg.length == 2 && seg[1].equals("favourite")) out = submissions.favourite(u, seg[0], Boolean.TRUE.equals(ctx.jsonBody(ex).get("on")));
            else if (m.equals("PUT") && seg.length == 2 && seg[1].equals("owner")) out = apps.setOwner(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("publish")) out = apps.publish(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("discard")) out = apps.discardDraft(u, seg[0], ip);
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("duplicate")) out = transfer.duplicate(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("export")) out = transfer.export(u, seg[0], "1".equals(q.get("draft")), ip);
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("usage")) out = usage.usage(u, seg[0]);
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("versions")) out = Map.of("versions", versions.list(u, seg[0]));
            else if (m.equals("GET") && seg.length == 3 && seg[1].equals("versions")) out = versions.get(u, seg[0], seg[2]);
            else if (m.equals("POST") && seg.length == 4 && seg[1].equals("versions") && seg[3].equals("restore")) out = versions.restore(u, seg[0], seg[2], ip);
            else if (m.equals("GET") && seg.length == 3 && seg[1].equals("runs")) out = apps.runStatus(u, seg[0], seg[2]);
            else if (m.equals("GET") && seg.length == 3 && seg[1].equals("records")) out = apps.recordsPage(u, seg[0], seg[2], q);
            else if (m.equals("GET") && seg.length == 3 && seg[1].equals("options")) out = Map.of("options", apps.options(u, seg[0], seg[2], q));
            else if (m.equals("PUT") && seg.length == 3 && seg[1].equals("files"))
                out = apps.upload(u, seg[0], seg[2], q.get("name"), ex.getRequestBody().readNBytes(DataStore.MAX_MB * 1024 * 1024 + 1), q, ip);
            // embed links (G68)
            else if (m.equals("GET") && seg.length == 2 && seg[1].equals("embeds")) out = Map.of("embeds", embeds.list(u, seg[0]));
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("embeds")) out = embeds.make(u, seg[0], ctx.jsonBody(ex), ip);
            else if (m.equals("DELETE") && seg.length == 3 && seg[1].equals("embeds")) { embeds.delete(u, seg[0], seg[2], ip); out = Map.of("ok", true); }
            else throw ModuleContext.notFound("The route /api/apps/" + route);
            ctx.sendJson(ex, 200, out);
        });

        // /api/data: entities and their records, storage buckets and their files
        ctx.route("data", (ex, u, m, route, ip) -> {
            String[] seg = route.isEmpty() ? new String[0] : route.split("/");
            Map<String, String> q = ctx.query(ex);
            Object out;
            if (seg.length >= 1 && seg[0].equals("entities")) {
                if (m.equals("GET") && seg.length == 1) out = Map.of("entities", data.entities(u));
                else if (m.equals("POST") && seg.length == 1) out = data.saveEntity(u, null, ctx.jsonBody(ex), ip);
                else if (m.equals("PUT") && seg.length == 2) out = data.saveEntity(u, seg[1], ctx.jsonBody(ex), ip);
                else if (m.equals("DELETE") && seg.length == 2) { data.deleteEntity(u, seg[1], ip); out = Map.of("ok", true); }
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("records")) out = data.records(u, seg[1], q);
                // manage review SD4/SD5/SD8: where an entity is used, CSV export and import, bulk delete, a record's history and restore
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("used-by")) out = data.entityUsedBy(u, seg[1]);
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("records.csv")) {
                    Map<String, Object> e = data.entity(seg[1]);
                    ctx.sendFile(ex, data.recordsCsv(u, seg[1], q), "text/csv; charset=utf-8", String.valueOf(e.get("name")).replaceAll("[^A-Za-z0-9_.-]+", "_") + ".csv");
                    return;
                }
                else if (m.equals("POST") && seg.length == 4 && seg[2].equals("records") && seg[3].equals("import")) out = data.importRecords(u, seg[1], ctx.jsonBody(ex), ip);
                else if (m.equals("POST") && seg.length == 4 && seg[2].equals("records") && seg[3].equals("delete")) out = data.deleteRecords(u, seg[1], ctx.jsonBody(ex), ip);
                else if (m.equals("GET") && seg.length == 5 && seg[2].equals("records") && seg[4].equals("history")) out = Map.of("versions", data.recordHistory(u, seg[1], seg[3]));
                else if (m.equals("POST") && seg.length == 5 && seg[2].equals("records") && seg[4].equals("restore")) out = data.restoreRecord(u, seg[1], seg[3], ctx.jsonBody(ex), ip);
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("records")) out = data.saveRecord(u, seg[1], null, ctx.jsonBody(ex), ip);
                else if (m.equals("PUT") && seg.length == 4 && seg[2].equals("records")) out = data.saveRecord(u, seg[1], seg[3], ctx.jsonBody(ex), ip);
                else if (m.equals("DELETE") && seg.length == 4 && seg[2].equals("records")) { data.deleteRecord(u, seg[1], seg[3], ip); out = Map.of("ok", true); }
                else throw ModuleContext.notFound("The route /api/data/" + route);
            } else if (seg.length >= 1 && seg[0].equals("buckets")) {
                if (m.equals("GET") && seg.length == 1) out = Map.of("buckets", data.buckets(u));
                else if (m.equals("POST") && seg.length == 1) out = data.saveBucket(u, null, ctx.jsonBody(ex), ip);
                else if (m.equals("PUT") && seg.length == 2) out = data.saveBucket(u, seg[1], ctx.jsonBody(ex), ip);
                else if (m.equals("DELETE") && seg.length == 2) { data.deleteBucket(u, seg[1], ip); out = Map.of("ok", true); }
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("used-by")) out = data.bucketUsedBy(u, seg[1]);
                // files: the path is a query parameter, as it holds slashes; the upload's body is the file itself
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("files")) out = Map.of("files", data.files(u, seg[1], q.get("prefix")));
                else if (m.equals("PUT") && seg.length == 3 && seg[2].equals("files"))
                    out = data.upload(u, seg[1], q.get("path"), ex.getRequestBody().readNBytes(DataStore.MAX_MB * 1024 * 1024 + 1), ip);
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("file")) {
                    String p0 = DataStore.filePath(q.get("path"));
                    ctx.sendFile(ex, data.download(u, seg[1], p0), "application/octet-stream", p0.substring(p0.lastIndexOf('/') + 1));
                    return;
                }
                else if (m.equals("DELETE") && seg.length == 3 && seg[2].equals("files")) { data.removeFile(u, seg[1], q.get("path"), ip); out = Map.of("ok", true); }
                else throw ModuleContext.notFound("The route /api/data/" + route);
            } else throw ModuleContext.notFound("The route /api/data/" + route);
            ctx.sendJson(ex, 200, out);
        });
        // a runner's run reads and writes the data store
        ctx.agentRoute("data", (ex, device, q) -> data.forRun(device, ctx.jsonBody(ex)));

        // apps embedded in other sites: the embed key, never a session, and only for that link's app
        ctx.publicRoute("embed", (ex, m, route, ip) -> {
            String[] seg = route.isEmpty() ? new String[0] : route.split("/");
            String key = ex.getRequestHeaders().getFirst("X-OOA-Embed-Key");
            Map<String, String> q = ctx.query(ex);
            if (m.equals("GET") && seg.length == 4 && seg[1].equals("records") && seg[3].equals("csv")) {
                ctx.sendFile(ex, embeds.csv(seg[0], key, seg[2], q, ip), "text/csv", seg[2] + ".csv");
                return true;
            }
            if (m.equals("GET") && seg.length == 2 && seg[1].equals("logo")) {
                byte[] img = embeds.logo(seg[0], key);
                Map<String, Object> e = embeds.resolve(seg[0], key);
                ctx.sendFile(ex, img, imageType(String.valueOf(Apps.map(Apps.map(apps.definition(apps.app((String) e.get("app_id")), false).get("settings")).get("logo_file")).get("path"))), "logo");
                return true;
            }
            Object out;
            if (m.equals("GET") && seg.length == 2 && seg[1].equals("app")) out = embeds.app(seg[0], key);
            else if (m.equals("POST") && seg.length == 2 && seg[1].equals("act")) out = embeds.act(seg[0], key, ctx.jsonBody(ex), ip);
            else if (m.equals("GET") && seg.length == 3 && seg[1].equals("runs")) out = embeds.runStatus(seg[0], key, seg[2]);
            else if (m.equals("GET") && seg.length == 3 && seg[1].equals("records")) out = embeds.recordsPage(seg[0], key, seg[2], q);
            else if (m.equals("GET") && seg.length == 3 && seg[1].equals("options")) out = Map.of("options", embeds.options(seg[0], key, seg[2]));
            else if (m.equals("PUT") && seg.length == 3 && seg[1].equals("files"))
                out = embeds.upload(seg[0], key, seg[2], q.get("name"), ex.getRequestBody().readNBytes(DataStore.MAX_MB * 1024 * 1024 + 1), ip);
            else throw ModuleContext.notFound("The route /api/embed/" + route);
            ctx.sendJson(ex, 200, out);
            return true;
        });
        // /embed/{link}: only the sites the link names may frame the page
        ctx.embeddablePage("embed", embeds::frameAncestors);
    }
}
