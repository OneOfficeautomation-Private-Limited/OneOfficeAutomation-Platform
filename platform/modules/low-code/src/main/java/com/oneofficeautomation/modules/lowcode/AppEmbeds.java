package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Apps embedded in other web pages (gap G68): an app maker makes an embed link for an app, naming the sites allowed to
 * show it in a frame (another site such as a CRM, a service desk or an intranet, or a chat tab). The link is
 * /embed/&lt;id&gt;#k=&lt;key&gt;:
 * <ul>
 * <li>The key is in the URL's fragment, which browsers never send to servers or in Referer headers; the page sends
 * it as a header to /api/embed/... and only those four calls (the app, a button, a run's status, a records table)
 * accept it, for that one app. It is shown once and kept only as its SHA-256 hash.</li>
 * <li>The page may be framed only by the sites named (Content-Security-Policy frame-ancestors); the console itself
 * stays unframeable, and browser sessions keep their SameSite=Strict cookie.</li>
 * <li>Nobody signs in: the embed link stands for whoever has it, so make one only for what that page's users may do.
 * Each press is audited as app:&lt;name&gt; for embed:&lt;link name&gt;, with the publisher's rights as for any app use.</li>
 * <li>The host page may fill fields from the URL's query (?customer=ACME), such as the record the person is on.</li>
 * <li>Upgrade A15 (20 Dec 2026): a link may expire; it may act as a chosen role, which narrows the publisher's rights
 * (an action needs both the publisher's and that role's permission, so it is never wider); it may allow only some
 * fields to be filled; it counts its uses and names who made it.</li>
 * </ul>
 * A chat app package (a manifest and two icons, in the format a common chat product reads) puts the link in a chat tab.
 */
public final class AppEmbeds {
    static final Pattern ORIGIN = Pattern.compile("^https://(\\*\\.)?[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+(:\\d{1,5})?$|^http://localhost(:\\d{1,5})?$");
    static final int MAX_ORIGINS = 10;

    private final ModuleContext ctx;
    private final Db db;

    private final Apps apps;

    public AppEmbeds(ModuleContext ctx, Apps apps) { this.ctx = ctx; this.db = ctx.db(); this.apps = apps; }

    static List<String> origins(Object raw) {
        List<String> out = new ArrayList<>();
        Collection<?> l = raw instanceof Collection<?> c ? c : raw == null ? List.of() : List.of(String.valueOf(raw).split("[,\\s]+"));
        for (Object o : l) {
            String s = String.valueOf(o).trim().replaceAll("/+$", "");
            if (s.isEmpty()) continue;
            if (!ORIGIN.matcher(s).matches()) throw new OoaException("CR.BAD_INPUT", "'" + s + "' is not a site address", "Use https://host (or https://*.host), such as https://crm.acme.example.");
            if (!out.contains(s)) out.add(s);
        }
        if (out.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Name at least one site that may show the app", "Such as https://crm.acme.example or https://*.intranet.acme.example.");
        if (out.size() > MAX_ORIGINS) throw new OoaException("CR.BAD_INPUT", "At most " + MAX_ORIGINS + " sites per embed link");
        return out;
    }

    static final String COLS = "id, app_id, name, origins, created, created_by, last_used, expires, act_as, allowed_fields, uses";

    private static Map<String, Object> row(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>(r);
        m.remove("key_hash");
        m.put("origins", List.of(String.valueOf(r.get("origins")).split(" ")));
        String f = r.get("allowed_fields") == null ? "" : String.valueOf(r.get("allowed_fields"));
        m.put("allowed_fields", f.isEmpty() ? List.of() : List.of(f.split(",")));
        m.put("uses", r.get("uses") == null ? 0 : r.get("uses"));
        m.put("expired", r.get("expires") != null && java.time.Instant.parse(String.valueOf(r.get("expires"))).isBefore(java.time.Instant.now()));
        return m;
    }

    public List<Map<String, Object>> list(User by, String appId) {
        ctx.require(by, "apps.manage", "manage embed links");
        apps.app(appId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT " + COLS + " FROM app_embeds WHERE app_id = ? ORDER BY created", appId)) out.add(row(r));
        return out;
    }

    /** A new embed link; its key is in the answer this once. */
    public Map<String, Object> make(User by, String appId, Map<String, Object> b, String ip) {
        ctx.require(by, "apps.manage", "manage embed links");
        Map<String, Object> app = apps.app(appId);
        apps.requireEdit(by, app);
        String name = b.get("name") == null ? "" : String.valueOf(b.get("name")).trim();
        if (name.isEmpty() || name.length() > 80) throw new OoaException("CR.BAD_INPUT", "Give the embed link a name (up to 80 characters), such as Account page in the CRM");
        List<String> origins = origins(b.get("origins"));
        if (ctx.count("SELECT COUNT(*) AS n FROM app_embeds WHERE app_id = ?", appId) >= 20) throw new OoaException("CR.BAD_INPUT", "An app has at most 20 embed links");
        java.time.Instant expires = expiry(b.get("expires"));
        String actAs = b.get("act_as") == null ? "" : String.valueOf(b.get("act_as")).trim();
        if (!actAs.isEmpty() && !ctx.roleExists(actAs)) throw new OoaException("CR.NOT_FOUND", "No role " + actAs, "Choose a role from the list.");
        List<String> allowed = allowedFields(b.get("allowed_fields"));
        String id = id("emb"), key = "ooae_" + ModuleContext.secureToken(24);
        db.update("INSERT INTO app_embeds (id, app_id, name, key_hash, origins, created, created_by, expires, act_as, allowed_fields, uses) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            id, appId, name, ModuleContext.sha256(key), String.join(" ", origins), now(), by.username(), expires, actAs.isEmpty() ? null : actAs, String.join(",", allowed), 0);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("embed", id); details.put("name", name); details.put("origins", origins); details.put("app", app.get("name"));
        details.put("expires", expires == null ? "" : expires.toString()); details.put("act_as", actAs); details.put("allowed_fields", allowed);
        ctx.audit(by.username(), "app.embed_create", "app", appId, details, "ok", ip);
        Map<String, Object> m = new LinkedHashMap<>(row(db.one("SELECT " + COLS + " FROM app_embeds WHERE id = ?", id)));
        m.put("key", key);
        m.put("path", "/embed/" + id + "#k=" + key);
        return m;
    }

    /** An expiry date (yyyy-MM-dd, the end of that day in UTC) or time; null for none; never in the past. */
    static java.time.Instant expiry(Object raw) {
        String s = raw == null ? "" : String.valueOf(raw).trim();
        if (s.isEmpty()) return null;
        java.time.Instant t;
        try { t = ModuleContext.instant(s, true); } catch (RuntimeException e) { throw new OoaException("CR.BAD_INPUT", "The expiry is a date, such as 2027-03-31"); }
        if (t == null || t.isBefore(java.time.Instant.now())) throw new OoaException("CR.BAD_INPUT", "The expiry is a date in the future");
        return t;
    }

    static List<String> allowedFields(Object raw) {
        List<String> out = new ArrayList<>();
        Collection<?> l = raw instanceof Collection<?> c ? c : raw == null ? List.of() : List.of(String.valueOf(raw).split("[,\\s]+"));
        for (Object o : l) {
            String s = String.valueOf(o).trim();
            if (s.isEmpty()) continue;
            if (!s.matches("[A-Za-z][A-Za-z0-9_]{0,59}")) throw new OoaException("CR.BAD_INPUT", "'" + s + "' is not a field name");
            if (!out.contains(s)) out.add(s);
        }
        if (String.join(",", out).length() > 2000) throw new OoaException("CR.BAD_INPUT", "Too many fields for one link");
        return out;
    }

    public void delete(User by, String appId, String embedId, String ip) {
        ctx.require(by, "apps.manage", "manage embed links");
        apps.requireEdit(by, apps.app(appId));
        Map<String, Object> r = db.one("SELECT name FROM app_embeds WHERE id = ? AND app_id = ?", embedId, appId);
        if (r == null) throw notFound("Embed link " + embedId);
        db.update("DELETE FROM app_embeds WHERE id = ?", embedId);
        ctx.audit(by.username(), "app.embed_delete", "app", appId, Map.of("embed", embedId, "name", r.get("name")), "ok", ip);
    }

    /** The sites that may frame the embed page, for its Content-Security-Policy; null when there is no such link. */
    public String frameAncestors(String embedId) {
        Map<String, Object> r = embedId == null || !embedId.matches("emb_[a-f0-9]{16}") ? null : db.one("SELECT origins FROM app_embeds WHERE id = ?", embedId);
        return r == null ? null : String.valueOf(r.get("origins"));
    }

    /** The link and its app, when the key is right (compared by hash, in constant time) and the link has not expired. */
    Map<String, Object> resolve(String embedId, String key) {
        Map<String, Object> r = embedId == null ? null : db.one("SELECT id, app_id, name, key_hash, expires, act_as, allowed_fields FROM app_embeds WHERE id = ?", embedId);
        if (r == null || key == null || !ModuleContext.constantEquals(ModuleContext.sha256(key), (String) r.get("key_hash")))
            throw new OoaException("CR.UNAUTHENTICATED", "This embed link is not valid any more", "Ask the app's maker for a new link.");
        if (r.get("expires") != null && java.time.Instant.parse(String.valueOf(r.get("expires"))).isBefore(java.time.Instant.now()))
            throw new OoaException("CR.UNAUTHENTICATED", "This embed link has expired", "Ask the app's maker for a new link.");
        db.update("UPDATE app_embeds SET last_used = ? WHERE id = ?", now(), embedId);
        return r;
    }

    /** The link's app, published (a link never shows a draft). */
    private Map<String, Object> appOf(Map<String, Object> e) {
        Map<String, Object> a = apps.app((String) e.get("app_id"));
        if (!Apps.live(a)) throw new OoaException("CR.FORBIDDEN", "This app is not published yet", "Ask the app's maker to publish it.");
        return a;
    }

    /** The narrower rights of a link that acts as a role: a person who is only that role (null for none). */
    static User limitOf(Map<String, Object> e) {
        String role = e.get("act_as") == null ? "" : String.valueOf(e.get("act_as"));
        return role.isEmpty() ? null : new User("embed:" + e.get("id"), "embed:" + e.get("id"), role, "Embed link " + e.get("name"), false);
    }

    static List<String> allowedOf(Map<String, Object> e) {
        String f = e.get("allowed_fields") == null ? "" : String.valueOf(e.get("allowed_fields"));
        return f.isEmpty() ? null : List.of(f.split(","));
    }

    // what the embed page may do: exactly what a person using the app may, for this one app
    public Map<String, Object> app(String embedId, String key) {
        Map<String, Object> e = resolve(embedId, key);
        Map<String, Object> a = appOf(e);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", a.get("id")); out.put("name", a.get("name")); out.put("definition", apps.definition(a, false));
        out.put("audience", List.of()); out.put("published_by", a.get("published_by"));
        List<String> allowed = allowedOf(e);
        if (allowed != null) out.put("allowed_fields", allowed);
        return out;
    }

    public Map<String, Object> act(String embedId, String key, Map<String, Object> body, String ip) {
        Map<String, Object> e = resolve(embedId, key);
        Map<String, Object> r = apps.actAs(appOf(e), "embed:" + e.get("id"), "embed:" + e.get("name"), body, ip, limitOf(e), allowedOf(e), false);
        db.update("UPDATE app_embeds SET uses = COALESCE(uses, 0) + 1 WHERE id = ?", embedId);
        return r;
    }

    public Map<String, Object> runStatus(String embedId, String key, String runId) {
        Map<String, Object> e = resolve(embedId, key);
        return apps.runStatusFor((String) e.get("app_id"), "embed:" + e.get("id"), runId);
    }

    public Map<String, Object> records(String embedId, String key, String comp, String search) { return recordsPage(embedId, key, comp, search == null ? Map.of() : Map.of("q", search)); }

    public Map<String, Object> recordsPage(String embedId, String key, String comp, Map<String, String> q) {
        Map<String, Object> e = resolve(embedId, key);
        return apps.recordsFor(appOf(e), comp, q, false, limitOf(e));
    }

    public List<Map<String, Object>> options(String embedId, String key, String comp) {
        Map<String, Object> e = resolve(embedId, key);
        return apps.optionsFor(appOf(e), comp, false, true);
    }

    public byte[] csv(String embedId, String key, String comp, Map<String, String> q, String ip) {
        Map<String, Object> e = resolve(embedId, key);
        return apps.csv(appOf(e), comp, q, false, limitOf(e), "embed:" + e.get("name"), ip);
    }

    public Map<String, Object> upload(String embedId, String key, String comp, String name, byte[] content, String ip) {
        Map<String, Object> e = resolve(embedId, key);
        return apps.uploadFor(appOf(e), comp, name, content, false, limitOf(e), "embed:" + e.get("name"), ip);
    }

    public byte[] logo(String embedId, String key) { return apps.logoOf(appOf(resolve(embedId, key))); }

    // ===================== chat app package =====================

    /** A chat app package: manifest.json with a static tab showing the embed link, and the two icons the format asks for. */
    public byte[] chatPackage(User by, String appId, String embedId, String key, String baseUrl) {
        ctx.require(by, "apps.manage", "manage embed links");
        Map<String, Object> e = resolve(embedId, key);
        if (!appId.equals(e.get("app_id"))) throw notFound("Embed link " + embedId);
        String base = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
        if (!base.startsWith("https://")) throw new OoaException("CR.BAD_INPUT", "A chat app package needs One CommandCenter's https:// address", "Set Public address in Settings, or open the console over https.");
        Map<String, Object> app = apps.app(appId);
        String host = base.replaceFirst("^https://", "").replaceAll("[:/].*$", "");
        String name = String.valueOf(app.get("name"));
        String shortName = name.length() > 30 ? name.substring(0, 30) : name;
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("$schema", "https://developer.microsoft.com/en-us/json-schemas/teams/v1.17/MicrosoftTeams.schema.json");
        manifest.put("manifestVersion", "1.17");
        manifest.put("version", "1.0.0");
        manifest.put("id", UUID.nameUUIDFromBytes(("ooa-app-embed:" + embedId).getBytes(StandardCharsets.UTF_8)).toString());
        manifest.put("developer", Map.of("name", "OneOfficeAutomation", "websiteUrl", base, "privacyUrl", base, "termsOfUseUrl", base));
        manifest.put("name", Map.of("short", shortName, "full", name));
        String desc = app.get("description") == null || String.valueOf(app.get("description")).isBlank() ? "An app from One CommandCenter" : String.valueOf(app.get("description"));
        manifest.put("description", Map.of("short", desc.length() > 80 ? desc.substring(0, 80) : desc, "full", desc));
        manifest.put("icons", Map.of("color", "color.png", "outline", "outline.png"));
        manifest.put("accentColor", "#2F6FDE");
        manifest.put("staticTabs", List.of(Map.of("entityId", embedId, "name", shortName, "contentUrl", base + "/embed/" + embedId + "#k=" + key,
            "websiteUrl", base + "/embed/" + embedId, "scopes", List.of("personal"))));
        manifest.put("permissions", List.of("identity"));
        manifest.put("validDomains", List.of(host));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            z.putNextEntry(new ZipEntry("manifest.json")); z.write(JsonLite.write(manifest).getBytes(StandardCharsets.UTF_8)); z.closeEntry();
            z.putNextEntry(new ZipEntry("color.png")); z.write(icon(192, true)); z.closeEntry();
            z.putNextEntry(new ZipEntry("outline.png")); z.write(icon(32, false)); z.closeEntry();
        } catch (IOException ex) { throw new OoaException("CR.INTERNAL", "Cannot make the chat app package: " + ex.getMessage(), "Try again; if it keeps happening, an administrator can look in the server log."); }
        ctx.audit(by.username(), "app.embed_chat_package", "app", appId, Map.of("embed", embedId), "ok", null);
        return out.toByteArray();
    }

    /** The package's icons: a 192 px colour square, and a 32 px white outline on transparent. */
    static byte[] icon(int size, boolean color) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        if (color) { g.setColor(new Color(0x2F6FDE)); g.fillRect(0, 0, size, size); }
        g.setColor(Color.WHITE);
        int m = size / 5, w = size - 2 * m;
        g.setStroke(new BasicStroke(Math.max(2f, size / 16f)));
        g.drawRoundRect(m, m, w, w, size / 6, size / 6);
        g.fillRect(m + w / 4, m + w / 3, w / 2, Math.max(2, size / 16));
        g.fillRect(m + w / 4, m + w / 2 + w / 12, w / 3, Math.max(2, size / 16));
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try { ImageIO.write(img, "png", out); } catch (IOException e) { throw new OoaException("CR.INTERNAL", e.getMessage(), "Try again; if it keeps happening, an administrator can look in the server log."); }
        return out.toByteArray();
    }
}
