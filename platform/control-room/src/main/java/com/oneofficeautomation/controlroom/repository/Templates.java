package com.oneofficeautomation.controlroom.repository;

import com.oneofficeautomation.controlroom.NetGuard;
import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.License;
import com.oneofficeautomation.controlroom.Security;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;

import com.oneofficeautomation.controlroom.ControlRoom.User;

/**
 * Agent templates (K7): ready-made agents people install into their agent repository and adapt. A template is an agent
 * bundle (Lifecycle export: the agent and the agents it calls) with a name, a description and a category.
 * <p>
 * Templates come from:
 * <ul>
 * <li><b>ONEOFFICEAUTOMATION's catalogue</b>: a feed signed with the vendor key, published by the store
 *     (store.oneofficeautomation.com, Get from Store, 3 Dec 2026) with the templates ONEOFFICEAUTOMATION and approved
 *     partners publish there (setting template_catalog_url; "off" for none). A feed file can also be uploaded, for Command
 *     Centers without internet access. A feed whose signature does not check out is refused as a whole. Each template
 *     may name its publisher, its page in the store and the product version it needs (min_product); an installed
 *     template is remembered with its version, so a newer one in the catalogue shows as an update.</li>
 * <li><b>The region's catalogue</b> (SaaS): a tenant shares one of its agents; once a region operator approves it,
 *     every tenant of the region can install it. Only the agents themselves are shared, never credentials or values.</li>
 * </ul>
 * Installing imports the bundle as Lifecycle import does (checksums, validation, all or nothing), into a chosen folder.
 * <p>
 * A template can also carry <b>Document Automation processes</b> (bundle.document_processes, with the document types
 * they read in bundle.document_types): sharing pulls their definitions from DocFlow, without what belongs to the
 * company that made them (email inbox, watched folder, delivery credentials, learned labels); installing creates them
 * as drafts in the installing company's DocFlow, in the chosen folder, with their "Start a bot" deliveries pointing at
 * the template's agents as installed there. A process already there (same name and folder) is kept, as agents are.
 * <pre>
 *   feed: {format: ooa-templates-1, payload: Base64 of {catalog, created, templates: [{id, name, description, category, version, bundle,
 *          publisher?, page?, min_product?}]}, signature}
 * </pre>
 */
public final class Templates {
    static final String FORMAT = "ooa-templates-1";
    /** The store's signed catalogue (an empty setting means this one; "off" for none). */
    public static final String DEFAULT_URL = "https://store.oneofficeautomation.com/catalogue/templates.json";
    /** A catalogue that could not be read is tried again after this long, so the page does not wait on every visit. */
    static final long RETRY_MS = 600_000;
    static final int MAX_FEED_BYTES = 20 * 1024 * 1024;
    public static final List<String> CATEGORIES = List.of("Finance", "Human resources", "Sales", "Customer service", "IT", "Operations", "Documents", "Other");

    /** The region's shared catalogue of a SaaS tenant (Tenants); null on premises. */
    public interface Shared {
        List<Map<String, Object>> approved();
        Map<String, Object> bundle(String id);
        Map<String, Object> submit(String tenantId, Map<String, Object> template);
    }

    private final ControlRoom cr;
    private final Supplier<PublicKey> key;
    public volatile Shared shared;
    /** Document Automation, for templates with processes (made when first needed; tests set their own). */
    private volatile List<Map<String, Object>> cached = List.of();
    private volatile long cachedAt;
    private volatile String cachedFrom = "";
    private volatile OoaException cachedProblem;
    /** When the catalogue in use was made (its signed created time; "" when unknown). */
    private volatile String cachedCreated = "";

    public Templates(ControlRoom cr) { this(cr, () -> License.publicKey(License.VENDOR_PUBLIC_KEY)); }
    public Templates(ControlRoom cr, Supplier<PublicKey> key) { this.cr = cr; this.key = key; }

    /** Templates of One CommandCenter that trust another catalogue key (tests of the vendor's catalogue). */
    public static Templates withKey(ControlRoom cr, PublicKey key) { return new Templates(cr, () -> key); }

    // ------------------------------------------------------------ feeds

    /** An agent bundle (as Lifecycle export makes) from agent files: path in the repository -> the agent's JSON. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> bundleOf(Map<String, String> agents, String source) {
        List<Object> list = new ArrayList<>();
        for (Map.Entry<String, String> e : agents.entrySet()) {
            Map<String, Object> flow = (Map<String, Object>) JsonLite.parse(e.getValue());
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("path", e.getKey());
            a.put("bot_id", flow.get("id"));
            a.put("name", flow.get("name"));
            a.put("version", 1);
            a.put("production", true);
            a.put("included_as", "chosen");
            a.put("sha256", Security.sha256(e.getValue()));
            a.put("content", e.getValue());
            list.add(a);
        }
        Map<String, Object> bundle = new LinkedHashMap<>();
        bundle.put("format", Lifecycle.FORMAT);
        bundle.put("format_version", Lifecycle.FORMAT_VERSION);
        bundle.put("exported_at", Instant.now().toString());
        bundle.put("exported_by", "ONEOFFICEAUTOMATION");
        bundle.put("source", source);
        bundle.put("agents", list);
        bundle.put("checksum", Lifecycle.checksum(list));
        return bundle;
    }

    /** Makes a signed feed (the vendor's tool, ooa release templates). */
    public static String makeFeed(String catalog, List<Map<String, Object>> templates, PrivateKey key) { return makeFeed(catalog, templates, key, Instant.now()); }

    /** As above, made at a given time (the created time decides which of two catalogues is newer). */
    public static String makeFeed(String catalog, List<Map<String, Object>> templates, PrivateKey key, Instant created) {
        for (Map<String, Object> t : templates) check(t);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("catalog", catalog);
        body.put("created", created.toString());
        body.put("templates", templates);
        byte[] payload = JsonLite.write(body).getBytes(StandardCharsets.UTF_8);
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(key);
            s.update(payload);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("format", FORMAT);
            m.put("payload", Base64.getEncoder().encodeToString(payload));
            m.put("signature", Base64.getEncoder().encodeToString(s.sign()));
            return JsonLite.write(m);
        } catch (GeneralSecurityException e) { throw new OoaException("TEMPLATES.SIGN_FAILED", "Signing failed: " + e.getMessage(), "Check the vendor's template signing key."); }
    }

    /** The templates of a signed feed; a feed that is not signed with the key is refused whole. */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> readFeed(String text, PublicKey key) {
        return (List<Map<String, Object>>) readFeedBody(text, key).get("templates");
    }

    /** A signed feed's body: catalog, created (when the vendor made it) and its checked templates. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> readFeedBody(String text, PublicKey key) {
        Map<String, Object> m;
        try { m = (Map<String, Object>) JsonLite.parse(text.trim()); } catch (RuntimeException e) { throw notAFeed(); }
        if (!FORMAT.equals(m.get("format")) || !(m.get("payload") instanceof String p) || !(m.get("signature") instanceof String s)) throw notAFeed();
        byte[] payload;
        try {
            payload = Base64.getDecoder().decode(p);
            Signature v = Signature.getInstance("Ed25519");
            v.initVerify(key);
            v.update(payload);
            if (!v.verify(Base64.getDecoder().decode(s))) throw new OoaException("TEMPLATES.BAD_SIGNATURE", "The template catalogue's signature is not valid: it was changed or not made by ONEOFFICEAUTOMATION", "Use a catalogue made by ONEOFFICEAUTOMATION, or ask its publisher for a correct one.");
        } catch (OoaException e) { throw e; }
        catch (Exception e) { throw new OoaException("TEMPLATES.BAD_SIGNATURE", "The template catalogue's signature is not valid: it was changed or not made by ONEOFFICEAUTOMATION", "Use a catalogue made by ONEOFFICEAUTOMATION, or ask its publisher for a correct one."); }
        Map<String, Object> body = (Map<String, Object>) JsonLite.parse(new String(payload, StandardCharsets.UTF_8));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : (List<Object>) body.getOrDefault("templates", List.of())) {
            Map<String, Object> t = (Map<String, Object>) o;
            check(t);
            out.add(t);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("catalog", body.get("catalog"));
        r.put("created", body.get("created") instanceof String c ? c : "");
        r.put("templates", out);
        return r;
    }

    private static OoaException notAFeed() { return new OoaException("TEMPLATES.BAD_FEED", "This is not a ONEOFFICEAUTOMATION template catalogue", "Use a catalogue made by ONEOFFICEAUTOMATION, or ask its publisher for a correct one."); }

    /** A template has an id, a name, a category and an agent bundle; publisher, page and min_product are text when given. */
    static void check(Map<String, Object> t) {
        for (String k : List.of("publisher", "page", "min_product")) if (t.get(k) != null && !(t.get(k) instanceof String))
            throw new OoaException("TEMPLATES.BAD_TEMPLATE", "Template " + t.get("id") + ": " + k + " is not text", "Make the catalogue again with ooa release templates.");
        if (!(t.get("id") instanceof String id) || !id.matches("^[a-z0-9][a-z0-9_-]{0,79}$")) throw new OoaException("TEMPLATES.BAD_TEMPLATE", "A template needs an id of lower-case letters, digits, - and _", "Give the template an id of lower-case letters, digits, - and _.");
        if (!(t.get("name") instanceof String n) || n.isBlank()) throw new OoaException("TEMPLATES.BAD_TEMPLATE", "Template " + id + " has no name", "Give the template a name.");
        if (!(t.get("bundle") instanceof Map<?, ?> b) || !Lifecycle.FORMAT.equals(b.get("format"))) throw new OoaException("TEMPLATES.BAD_TEMPLATE", "Template " + id + " holds no agent bundle", "Add the agent bundle to the template.");
    }

    /** ONEOFFICEAUTOMATION's templates: an uploaded feed file, else the catalogue address (fetched at most hourly). */
    List<Map<String, Object>> vendor() {
        Path uploaded = cr.dataDir.resolve("templates").resolve("catalogue.json");
        String url = String.valueOf(cr.platform.setting("template_catalog_url")).trim();
        if (url.isEmpty()) url = DEFAULT_URL;
        String from = Files.exists(uploaded) ? uploaded.toString() : url;
        long age = System.currentTimeMillis() - cachedAt;
        if (from.equals(cachedFrom) && cachedProblem != null && age < RETRY_MS) throw cachedProblem;
        if (from.equals(cachedFrom) && cachedProblem == null && age < 3_600_000) return cached;
        List<Map<String, Object>> got;
        String created = "";
        try {
            if (Files.exists(uploaded)) { Map<String, Object> b = readFeedBody(Files.readString(uploaded), key.get()); got = feedTemplates(b); created = (String) b.get("created"); }
            else if (url.equalsIgnoreCase("off")) got = List.of();
            else {
                String text = fetch(url);
                // the store answers 404 until its first catalogue is signed: no templates yet, not a fault here
                if (text == null) got = List.of();
                else { Map<String, Object> b = readFeedBody(text, key.get()); got = feedTemplates(b); created = (String) b.get("created"); }
            }
        } catch (IOException | OoaException e) {
            OoaException problem = e instanceof OoaException oe ? oe : from.equals(DEFAULT_URL)
                ? new OoaException("TEMPLATES.UNAVAILABLE", "The store's template catalogue cannot be reached from this server (" + reason(e) + ")",
                    "Templates from the store appear here once this server can reach store.oneofficeautomation.com. Without internet access, upload the catalogue file (Manage > Upload a catalogue file), or type off in Settings (template catalogue).")
                : new OoaException("TEMPLATES.UNAVAILABLE", "The template catalogue cannot be read: " + reason(e),
                    "Check the address in Settings (template catalogue) and that this server may reach it, or upload the catalogue file (Manage > Upload a catalogue file).");
            cachedProblem = problem; cachedAt = System.currentTimeMillis(); cachedFrom = from;
            throw problem;
        }
        cached = got; cachedCreated = created; cachedProblem = null; cachedAt = System.currentTimeMillis(); cachedFrom = from;
        return got;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> feedTemplates(Map<String, Object> body) { return (List<Map<String, Object>>) body.get("templates"); }

    private Path uploadedFile() { return cr.dataDir.resolve("templates").resolve("catalogue.json"); }
    private Path metaFile() { return cr.dataDir.resolve("templates").resolve("catalogue-meta.json"); }

    /** What is noted about uploaded catalogues: uploaded, uploaded_by, created (of the file in use) and newest_seen. */
    @SuppressWarnings("unchecked")
    private synchronized Map<String, Object> meta() {
        try { if (Files.exists(metaFile()) && JsonLite.parse(Files.readString(metaFile())) instanceof Map<?, ?> m) return new LinkedHashMap<>((Map<String, Object>) m); }
        catch (IOException | RuntimeException e) { /* a damaged file: nothing noted */ }
        return new LinkedHashMap<>();
    }

    private synchronized void saveMeta(Map<String, Object> m) {
        try { Files.createDirectories(metaFile().getParent()); Files.writeString(metaFile(), JsonLite.write(m)); }
        catch (IOException e) { throw new OoaException("TEMPLATES.SAVE", "Cannot save the catalogue: " + e.getMessage(), "Check that the server's data folder has space and that the service account may write there."); }
    }

    /**
     * Manage review PL10: where the templates come from (uploaded: a catalogue file uploaded here, used until it is
     * removed; online: the catalogue address; off), when the catalogue in use was made, and for an uploaded file when
     * and by whom it was uploaded.
     */
    public Map<String, Object> catalogue() {
        Map<String, Object> m = new LinkedHashMap<>();
        String url = String.valueOf(cr.platform.setting("template_catalog_url")).trim();
        if (url.isEmpty()) url = DEFAULT_URL;
        Map<String, Object> meta = meta();
        if (Files.exists(uploadedFile())) {
            m.put("source", "uploaded");
            m.put("uploaded", meta.get("uploaded"));
            m.put("uploaded_by", meta.get("uploaded_by"));
            m.put("created", meta.getOrDefault("created", cachedCreated));
        } else if (url.equalsIgnoreCase("off")) m.put("source", "off");
        else {
            m.put("source", "online");
            m.put("url", url);
            if (cachedProblem == null && !cachedCreated.isEmpty()) m.put("created", cachedCreated);
        }
        return m;
    }

    /** Why a download failed, in plain words: a certificate the server does not accept, a name it cannot find, or the error itself. */
    public static String reason(Exception e) {
        if (e instanceof javax.net.ssl.SSLException) return "its certificate is not accepted";
        if (e instanceof java.net.UnknownHostException || e instanceof java.nio.channels.UnresolvedAddressException) return "the address is not found";
        if (e instanceof java.net.ConnectException || e instanceof java.net.http.HttpConnectTimeoutException) return "no connection";
        return String.valueOf(e.getMessage());
    }

    private String fetch(String url) throws IOException {
        if (!url.startsWith("https://") && !url.startsWith("http://")) throw new OoaException("TEMPLATES.BAD_URL", "The template catalogue address starts with https://", "Give the catalogue's address starting with https://.");
        NetGuard.check(cr, url, "The template catalogue");
        try {
            HttpResponse<byte[]> r = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build()
                .send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            if (r.statusCode() == 404 && url.equals(DEFAULT_URL)) return null;
            if (r.statusCode() / 100 != 2) throw new IOException("HTTP " + r.statusCode() + " from " + url);
            if (r.body().length > MAX_FEED_BYTES) throw new IOException("the catalogue is larger than 20 MB");
            return new String(r.body(), StandardCharsets.UTF_8);
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("interrupted"); }
    }

    // ------------------------------------------------------------ what people do

    /** The templates people may install: ONEOFFICEAUTOMATION's and, in SaaS, the region's approved ones (without their content). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> list(User by) {
        cr.require(by, "repo.view", "see templates");
        List<Map<String, Object>> out = new ArrayList<>();
        String problem = null;
        try { for (Map<String, Object> t : vendor()) out.add(summary(t, "vendor", "ONEOFFICEAUTOMATION")); }
        catch (OoaException e) { problem = e.getMessage() + (e.suggestedFix() == null ? "" : ". " + e.suggestedFix()); }
        Shared s = shared;
        if (s != null) for (Map<String, Object> t : s.approved()) out.add(summary(t, "region", String.valueOf(t.get("publisher"))));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("templates", out);
        Map<String, Object> layout = folders();
        Map<String, String> placed = (Map<String, String>) layout.get("placed");
        List<String> folders = (List<String>) layout.get("folders");
        Map<String, List<Map<String, Object>>> installs = installs();
        Set<String> present = new HashSet<>();
        for (Map<String, Object> b : cr.db.query("SELECT path FROM bots WHERE deleted_at IS NULL")) present.add(String.valueOf(b.get("path")));
        for (Map<String, Object> t : out) {   // a template whose folder has gone sits at the top, under All templates
            String f = placed.getOrDefault(t.get("source") + ":" + t.get("id"), String.valueOf(t.get("category")));
            t.put("folder", folders.contains(f) ? f : "");
            // manage review PL9: installed where the install record says, at the exact paths it put the agents (still there)
            List<Map<String, Object>> where = new ArrayList<>();
            Map<String, Object> latest = null;
            for (Map<String, Object> rec : installs.getOrDefault(t.get("source") + ":" + t.get("id"), List.of())) {
                List<String> paths = new ArrayList<>();
                for (String p : pathsOf(rec, (List<Object>) t.get("agents")))
                    if (present.contains(p) && !"none".equals(cr.folders.access(by.username(), by.role(), p))) paths.add(p);
                if (paths.isEmpty()) continue;
                Map<String, Object> w = new LinkedHashMap<>();
                w.put("folder", rec.get("folder")); w.put("version", rec.get("version")); w.put("installed", rec.get("installed")); w.put("by", rec.get("installed_by"));
                w.put("paths", paths);
                where.add(w);
                if (latest == null || String.valueOf(rec.get("installed")).compareTo(String.valueOf(latest.get("installed"))) > 0) latest = rec;
            }
            t.put("installed", !where.isEmpty());
            t.put("installed_in", where);
            if (latest != null) {
                t.put("installed_version", latest.get("version"));
                t.put("installed_folder", latest.get("folder"));
                t.put("update_available", ControlRoom.compareVersions(String.valueOf(t.get("version")), String.valueOf(latest.get("version"))) > 0);
            }
        }
        m.put("catalogue", catalogue());
        m.put("categories", folders);
        m.put("can_arrange", cr.can(by, "settings.manage"));
        m.put("can_share", s != null && cr.can(by, "lifecycle.export"));
        if (problem != null) m.put("problem", problem);
        return m;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> summary(Map<String, Object> t, String source, String publisher) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("source", source);
        m.put("id", t.get("id"));
        m.put("name", t.get("name"));
        m.put("description", t.getOrDefault("description", ""));
        m.put("category", t.getOrDefault("category", "Other"));
        m.put("version", String.valueOf(t.getOrDefault("version", "1")));
        // the signed catalogue may name the publisher (the store's partners); older catalogues are all ONEOFFICEAUTOMATION's
        m.put("publisher", t.get("publisher") instanceof String p && !p.isBlank() ? p.trim() : publisher);
        if (t.get("page") instanceof String page && page.matches("https://[^\\s<>\"]+")) m.put("page", page);
        if (t.get("min_product") instanceof String min && min.matches("\\d+(\\.\\d+){0,3}")) {
            m.put("min_product", min);
            m.put("compatible", ControlRoom.compareVersions(ControlRoom.VERSION, min) >= 0);
        } else m.put("compatible", true);
        List<Object> agents = new ArrayList<>();
        Object b = t.get("bundle");
        if (b instanceof Map<?, ?> bm && bm.get("agents") instanceof List<?> l)
            for (Object a : l) if (a instanceof Map<?, ?> am) agents.add(am.get("path"));
        m.put("agents", agents);
        m.put("processes", processNames(b));
        return m;
    }

    /** The names of the Document Automation processes a template's bundle carries. */
    public static List<Object> processNames(Object bundle) {
        List<Object> out = new ArrayList<>();
        if (bundle instanceof Map<?, ?> bm && bm.get("document_processes") instanceof List<?> l)
            for (Object p : l) if (p instanceof Map<?, ?> pm) out.add(pm.get("name"));
        return out;
    }

    /** Installs a template into a folder (created when missing); agents already there are kept (skip). */
    public Map<String, Object> install(User by, String source, String id, String folder, String ip) {
        return put(by, source, id, folder, "skip", "template.install", ip);
    }

    /**
     * Updates an installed template to the catalogue's version: its agents get a new version each, in the folder it was
     * installed in. Nothing goes live: the version in production stays until someone chooses the new one (with approval
     * where that is switched on), as after any import.
     */
    public Map<String, Object> update(User by, String source, String id, String ip) {
        cr.require(by, "lifecycle.import", "update templates");
        Map<String, Object> was = null;
        for (Map<String, Object> rec : installs().getOrDefault(source + ":" + id, List.of()))
            if (was == null || String.valueOf(rec.get("installed")).compareTo(String.valueOf(was.get("installed"))) > 0) was = rec;
        if (was == null) throw new OoaException("TEMPLATES.NOT_INSTALLED", "Template '" + id + "' was not installed from the catalogue here", "Install it first.");
        return put(by, source, id, String.valueOf(was.get("folder")), "overwrite", "template.update", ip);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> put(User by, String source, String id, String folder, String conflict, String action, String ip) {
        cr.require(by, "lifecycle.import", "install templates");
        Map<String, Object> bundle = null, template = null;
        if ("vendor".equals(source)) {
            for (Map<String, Object> t : vendor()) if (t.get("id").equals(id)) { bundle = (Map<String, Object>) t.get("bundle"); template = t; }
        } else if ("region".equals(source) && shared != null) {
            bundle = shared.bundle(id);
            for (Map<String, Object> t : shared.approved()) if (id.equals(t.get("id"))) template = t;
        }
        if (bundle == null) throw new OoaException("CR.NOT_FOUND", "No template '" + id + "'", "Reload the page and choose it again; it may have been renamed, moved or deleted.");
        if (template != null && template.get("min_product") instanceof String min && min.matches("\\d+(\\.\\d+){0,3}") && ControlRoom.compareVersions(ControlRoom.VERSION, min) < 0)
            throw new OoaException("TEMPLATES.NEEDS_NEWER", "Template '" + template.get("name") + "' needs One CommandCenter " + min + " or later (this is " + ControlRoom.VERSION + ")",
                    "Update One CommandCenter first, or use another template.");
        String version = template == null ? "1" : String.valueOf(template.getOrDefault("version", "1"));
        String target = folder == null || folder.isBlank() ? "Templates" : folder;
        Map<String, Object> r = new LinkedHashMap<>(cr.lifecycle.importBundle(by, bundle, conflict, false, target, ip));
        // what feature modules add to templates (Document Automation's processes), each creating its part of the bundle
        List<Map<String, Object>> processes = new ArrayList<>();
        if (Boolean.TRUE.equals(r.get("ok")) && cr.modules != null) for (ModuleContext.TemplatePart part : cr.modules.templateParts) processes.addAll(part.install(by, bundle, target));
        boolean processesOk = processes.stream().noneMatch(p -> "failed".equals(p.get("status")));
        if (Boolean.TRUE.equals(r.get("ok"))) {
            List<String> paths = new ArrayList<>();
            if (r.get("results") instanceof List<?> rl) for (Object o : rl) if (o instanceof Map<?, ?> rm && !"failed".equals(rm.get("status"))) paths.add(String.valueOf(rm.get("path")));
            remember(source + ":" + id, version, target, paths, by);
        }
        cr.audit.record(by.username(), action, "template", source + ":" + id, Map.of("folder", target, "version", version, "ok", r.get("ok"), "processes", processes.size()),
                Boolean.TRUE.equals(r.get("ok")) && processesOk ? "ok" : "failed", ip);
        r.put("folder", target);
        r.put("version", version);
        if (!processes.isEmpty()) { r.put("processes", processes); r.put("processes_ok", processesOk); }
        return r;
    }

    /** SaaS: offers one of the tenant's agents (with the agents it calls) to the region's catalogue, for an operator to approve. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> share(User by, String path, String name, String description, String category, String ip) {
        return share(by, path, name, description, category, List.of(), ip);
    }

    /** As above, with Document Automation processes (their ids) that go along with the agent. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> share(User by, String path, String name, String description, String category, List<String> processes, String ip) {
        cr.require(by, "lifecycle.export", "share templates");
        Shared s = shared;
        if (s == null) throw new OoaException("TEMPLATES.NO_REGION", "Sharing templates is part of the SaaS service", "On premises, export the agent (Export / promote) and send the file.");
        if (name == null || name.isBlank() || name.length() > 120) throw new OoaException("CR.BAD_INPUT", "Give the template a name (at most 120 characters)");
        if (description != null && description.length() > 2000) throw new OoaException("CR.BAD_INPUT", "The description is at most 2000 characters");
        Map<String, Object> bundle = new LinkedHashMap<>(cr.lifecycle.export(by, List.<Object>of(path), "production", true, ip));
        if (processes != null && !processes.isEmpty() && cr.modules != null)
            for (ModuleContext.TemplatePart part : cr.modules.templateParts) part.addToBundle(by, bundle, processes);
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("name", name.trim());
        t.put("description", description == null ? "" : description.trim());
        t.put("category", ((List<String>) folders().get("folders")).contains(category) ? category : "Other");
        t.put("bundle", bundle);
        t.put("submitted_by", by.username());
        Map<String, Object> r = s.submit(cr.tenant, t);
        cr.audit.record(by.username(), "template.share", "bot", path, Map.of("template", r.get("id"), "agents", ((List<Object>) bundle.get("agents")).size(),
                "processes", processNames(bundle).size()), "ok", ip);
        return r;
    }

    // ------------------------------------------------------------ what is installed

    /**
     * Manage review PL9: the install record, one row per template and folder it was installed into (template_installs),
     * with the exact paths the install put its agents at. Records kept in installed.json by earlier releases move into
     * the table once (their paths are the folder and the template's agent paths, as installing makes them).
     * Returns "source:id" -> its installs.
     */
    @SuppressWarnings("unchecked")
    synchronized Map<String, List<Map<String, Object>>> installs() {
        migrateLegacy();
        Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : cr.db.query("SELECT template_key, folder, version, paths, installed, installed_by FROM template_installs ORDER BY installed")) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("installed", r.get("installed") == null ? "" : String.valueOf(r.get("installed")));
            Object p = r.get("paths") == null ? null : JsonLite.parse(String.valueOf(r.get("paths")));
            m.put("paths", p instanceof List<?> l ? l : null);
            out.computeIfAbsent(String.valueOf(r.get("template_key")), k -> new ArrayList<>()).add(m);
        }
        return out;
    }

    /** The paths a record's install put agents at; an older record without them: the folder and the template's agent paths. */
    @SuppressWarnings("unchecked")
    static List<String> pathsOf(Map<String, Object> rec, List<Object> agents) {
        if (rec.get("paths") instanceof List<?> l) return l.stream().map(String::valueOf).toList();
        String folder = String.valueOf(rec.getOrDefault("folder", ""));
        String prefix = folder.isBlank() ? "" : Folders.normalize(folder) + "/";
        List<String> out = new ArrayList<>();
        for (Object a : agents == null ? List.of() : agents) out.add(prefix + a);
        return out;
    }

    @SuppressWarnings("unchecked")
    private void migrateLegacy() {
        Path f = cr.dataDir.resolve("templates").resolve("installed.json");
        if (!Files.exists(f)) return;
        try {
            if (JsonLite.parse(Files.readString(f)) instanceof Map<?, ?> m)
                for (Map.Entry<?, ?> e : m.entrySet()) if (e.getValue() instanceof Map<?, ?> v) {
                    String key = String.valueOf(e.getKey()), folder = String.valueOf(v.get("folder"));
                    if (cr.db.one("SELECT id FROM template_installs WHERE template_key = ? AND folder = ?", key, folder) != null) continue;
                    Instant at;
                    try { at = Instant.parse(String.valueOf(v.get("installed"))); } catch (RuntimeException x) { at = Instant.now(); }
                    cr.db.update("INSERT INTO template_installs (id, template_key, folder, version, paths, installed, installed_by) VALUES (?,?,?,?,?,?,?)",
                        ControlRoom.id("tpi"), key, folder, String.valueOf(v.get("version")), null, at, v.get("by") == null ? null : String.valueOf(v.get("by")));
                }
            Files.move(f, f.resolveSibling("installed.json.moved"), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) { /* a damaged file: nothing to move; it is tried again next time */ }
    }

    private synchronized void remember(String key, String version, String folder, List<String> paths, User by) {
        cr.db.tx(() -> {
            cr.db.update("DELETE FROM template_installs WHERE template_key = ? AND folder = ?", key, folder);
            cr.db.update("INSERT INTO template_installs (id, template_key, folder, version, paths, installed, installed_by) VALUES (?,?,?,?,?,?,?)",
                ControlRoom.id("tpi"), key, folder, version, JsonLite.write(paths), Instant.now(), by.username());
            return null;
        });
    }

    // ------------------------------------------------------------ template folders

    /**
     * How the templates are arranged here (review round 2, 31 Oct 2026): administrators make, rename and delete folders
     * (nested with /) and move templates between them, as in Automation. The catalogue's categories are the first
     * folders; a template sits in its category until it is moved. Kept beside the uploaded catalogue, in folders.json.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> folders() {
        Path f = cr.dataDir.resolve("templates").resolve("folders.json");
        try {
            if (Files.exists(f)) {
                Map<String, Object> m = (Map<String, Object>) JsonLite.parse(Files.readString(f));
                Map<String, String> placed = new LinkedHashMap<>();
                if (m.get("placed") instanceof Map<?, ?> p) p.forEach((k, v) -> placed.put(String.valueOf(k), String.valueOf(v)));
                return Map.of("folders", List.copyOf((List<String>) m.getOrDefault("folders", CATEGORIES)), "placed", placed);
            }
        } catch (IOException | RuntimeException e) { /* a damaged file: the categories again */ }
        return Map.of("folders", CATEGORIES, "placed", Map.of());
    }

    /** Saves the folders and where templates sit ("" is the top; administrators). A folder inside another needs that folder too. */
    public Map<String, Object> arrange(User by, List<String> folders, Map<String, String> placed, String ip) {
        cr.require(by, "settings.manage", "arrange the templates");
        if (folders == null || folders.isEmpty() || folders.size() > 500) throw new OoaException("CR.BAD_INPUT", "Give between 1 and 500 folders");
        Set<String> seen = new LinkedHashSet<>();
        for (String f : folders) {
            String n = f == null ? "" : f.trim();
            if (n.isEmpty() || n.length() > 120 || n.startsWith("/") || n.endsWith("/") || n.contains("//") || !n.matches("[^\\\\<>:\"|?*]+"))
                throw new OoaException("CR.BAD_INPUT", "A folder name is 1 to 120 characters, without \\ < > : \" | ? * (use / for a folder inside another)");
            if (!seen.add(n)) throw new OoaException("CR.BAD_INPUT", "The folder '" + n + "' is there twice");
        }
        for (String n : seen) if (n.contains("/") && !seen.contains(n.substring(0, n.lastIndexOf('/'))))
            throw new OoaException("CR.BAD_INPUT", "The folder '" + n + "' is inside '" + n.substring(0, n.lastIndexOf('/')) + "', which is not there");
        Map<String, String> place = new LinkedHashMap<>();
        if (placed != null) placed.forEach((k, v) -> {
            if (!v.isEmpty() && !seen.contains(v)) throw new OoaException("CR.BAD_INPUT", "There is no folder '" + v + "' to put a template in");
            place.put(k, v);
        });
        Path f = cr.dataDir.resolve("templates").resolve("folders.json");
        try { Files.createDirectories(f.getParent()); Files.writeString(f, JsonLite.write(Map.of("folders", List.copyOf(seen), "placed", place))); }
        catch (IOException e) { throw new OoaException("CR.IO", "Cannot save the template folders: " + e.getMessage(), "Check that the server's data folder has space and that the service account may write there."); }
        cr.audit.record(by.username(), "template.folders", "template", null, Map.of("folders", seen.size(), "placed", place.size()), "ok", ip);
        return Map.of("folders", List.copyOf(seen), "placed", place);
    }

    /** Uploads a signed catalogue file (administrators; for One CommandCenter without internet access). */
    public Map<String, Object> upload(User by, String text, String ip) { return upload(by, text, false, ip); }

    /**
     * As above. Manage review PL10: a catalogue made before the one in use (or before the newest one uploaded here) is
     * refused unless older is true, so a signed but out-of-date file cannot quietly roll the templates back.
     */
    public synchronized Map<String, Object> upload(User by, String text, boolean older, String ip) {
        cr.require(by, "settings.manage", "upload a template catalogue");
        if (text == null || text.length() > MAX_FEED_BYTES) throw new OoaException("CR.BAD_INPUT", "Upload the catalogue file (templates.json, at most 20 MB)");
        Map<String, Object> body = readFeedBody(text, key.get());
        List<Map<String, Object>> got = feedTemplates(body);
        String created = String.valueOf(body.get("created"));
        Map<String, Object> meta = meta();
        String inUse = Files.exists(uploadedFile()) ? String.valueOf(meta.getOrDefault("created", "")) : cachedFrom.equals(uploadedFile().toString()) ? "" : cachedCreated;
        String newest = String.valueOf(meta.getOrDefault("newest_seen", ""));
        String compare = inUse.compareTo(newest) > 0 ? inUse : newest;
        if (!older && !compare.isEmpty() && (created.isEmpty() || created.compareTo(compare) < 0))
            throw new OoaException("TEMPLATES.OLDER", "This catalogue was made " + (created.isEmpty() ? "at an unknown time" : "on " + created.substring(0, Math.min(10, created.length())))
                + ", before the one already used here (" + compare.substring(0, Math.min(10, compare.length())) + ")",
                "Download the newest catalogue from the store, or confirm to go back to this older one.");
        Path f = uploadedFile();
        try { Files.createDirectories(f.getParent()); Files.writeString(f, text); }
        catch (IOException e) { throw new OoaException("TEMPLATES.SAVE", "Cannot save the catalogue: " + e.getMessage(), "Check that the server's data folder has space and that the service account may write there."); }
        meta.put("uploaded", Instant.now().toString());
        meta.put("uploaded_by", by.username());
        meta.put("created", created);
        if (created.compareTo(newest) > 0) meta.put("newest_seen", created);
        saveMeta(meta);
        cachedFrom = "";
        cr.audit.record(by.username(), "template.catalogue_upload", "templates", null, Map.of("templates", got.size(), "created", created, "older", older), "ok", ip);
        return Map.of("templates", got.size(), "created", created);
    }

    /** Manage review PL10: removes the uploaded catalogue file, so the catalogue address (Settings) is used again. */
    public synchronized Map<String, Object> removeUpload(User by, String ip) {
        cr.require(by, "settings.manage", "remove the uploaded template catalogue");
        Path f = uploadedFile();
        if (!Files.exists(f)) throw new OoaException("CR.NOT_FOUND", "No catalogue file is uploaded here", "Nothing to remove: the templates already come from the catalogue address in Settings.");
        try { Files.delete(f); }
        catch (IOException e) { throw new OoaException("TEMPLATES.SAVE", "Cannot remove the catalogue file: " + e.getMessage(), "Check that the service account may change the server's data folder."); }
        Map<String, Object> meta = meta();
        meta.remove("uploaded"); meta.remove("uploaded_by"); meta.remove("created");
        saveMeta(meta);
        cachedFrom = "";
        cr.audit.record(by.username(), "template.catalogue_remove", "templates", null, null, "ok", ip);
        return catalogue();
    }
}
