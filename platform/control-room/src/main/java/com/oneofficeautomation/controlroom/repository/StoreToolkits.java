package com.oneofficeautomation.controlroom.repository;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.NetGuard;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import com.oneofficeautomation.sdk.ToolkitJar;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * Toolkits in the store (Get from Store, 3 Dec 2026): the list the store publishes at /catalogue/toolkits.json, with
 * whether each publisher is trusted here and which versions are installed. The list is not signed; each jar is, by its
 * publisher, and the upload checks that signature against the key trusted here. Downloading needs an account in the
 * store, so an administrator downloads the jar from the toolkit's store page and uploads it (the same with or without
 * internet access); trusting a publisher from this list shows the key's fingerprint, to compare with the store's page.
 * Setting store_url: the store's address (empty: the ONEOFFICEAUTOMATION store, "off": no store).
 */
public final class StoreToolkits {
    public static final String DEFAULT_STORE = "https://store.oneofficeautomation.com";
    static final int MAX_BYTES = 2 * 1024 * 1024;
    static final long KEEP_MS = 600_000;
    private final ControlRoom cr;
    private volatile List<Map<String, Object>> cached;
    private volatile long cachedAt;
    private volatile String cachedFrom = "";

    public StoreToolkits(ControlRoom cr) { this.cr = cr; }

    /** The store's address, or null when it is off. */
    public String store() {
        String s = String.valueOf(cr.platform.setting("store_url")).trim().replaceAll("/+$", "");
        if (s.equalsIgnoreCase("off")) return null;
        return s.isEmpty() || s.equals("null") ? DEFAULT_STORE : s;
    }

    /** The key's fingerprint as the store shows it: the first 16 hex digits of the SHA-256 of the key, in fours. */
    public static String fingerprint(String keyB64) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(keyB64.trim()));
            return java.util.HexFormat.of().formatHex(d).substring(0, 16).replaceAll("(.{4})(?!$)", "$1 ");
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** The store's toolkits, each with trusted ("yes", "no", "other_key"), installed versions and compatible. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> list(User by) {
        cr.require(by, "toolkits.manage", "see the toolkits in the store");
        String store = store();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("store", store);
        out.put("toolkits", store == null ? List.of() : shape(store, fetch(store)));
        return out;
    }

    /** The store's entries as shown here: checked, with what is trusted and installed here (no network; tests call it). */
    public List<Map<String, Object>> shape(String store, List<Map<String, Object>> raw) {
        Map<String, String> trusted = new HashMap<>();
        for (Map<String, Object> p : cr.db.query("SELECT publisher, public_key FROM toolkit_publishers")) trusted.put(String.valueOf(p.get("publisher")), String.valueOf(p.get("public_key")));
        Map<String, List<String>> installed = new HashMap<>();
        for (Map<String, Object> v : cr.db.query("SELECT toolkit_id, version FROM custom_toolkits ORDER BY uploaded"))
            installed.computeIfAbsent(String.valueOf(v.get("toolkit_id")), k -> new ArrayList<>()).add(String.valueOf(v.get("version")));
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> t : raw) {
            String id = str(t.get("id")), publisher = str(t.get("publisher")), key = str(t.get("publisher_key")), version = str(t.get("version"));
            if (!id.matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+") || !publisher.matches("[a-z0-9][a-z0-9-]{1,59}") || !version.matches("\\d+(\\.\\d+){0,3}")) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("name", str(t.get("name")).isEmpty() ? id : str(t.get("name")));
            m.put("summary", str(t.get("summary")));
            m.put("publisher", publisher);
            m.put("version", version);
            String normal = null;
            try { if (!key.isEmpty()) normal = ToolkitJar.encode(ToolkitJar.publicKey(key)); } catch (RuntimeException e) { normal = null; }
            if (normal != null) { m.put("publisher_key", normal); m.put("fingerprint", fingerprint(normal)); }
            String here = trusted.get(publisher);
            m.put("trusted", here == null ? "no" : here.equals(normal) ? "yes" : "other_key");
            // the product's own toolkits come with it; the name cannot be trusted for uploads
            m.put("reserved", publisher.equalsIgnoreCase("oneofficeautomation"));
            String min = str(t.get("min_product"));
            if (min.matches("\\d+(\\.\\d+){0,3}")) m.put("min_product", min);
            m.put("compatible", !min.matches("\\d+(\\.\\d+){0,3}") || ControlRoom.compareVersions(ControlRoom.VERSION, min) >= 0);
            if (str(t.get("sha256")).matches("[0-9a-f]{64}")) m.put("sha256", str(t.get("sha256")));
            // links only into this store
            String page = str(t.get("page"));
            if (page.startsWith(store + "/items/") && !page.matches(".*[\\s<>\"].*")) m.put("page", page);
            m.put("installed", installed.getOrDefault(id, List.of()));
            list.add(m);
        }
        return list;
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> fetch(String store) {
        if (store.equals(cachedFrom) && cached != null && System.currentTimeMillis() - cachedAt < KEEP_MS) return cached;
        String url = store + "/catalogue/toolkits.json";
        if (!url.startsWith("https://")) throw new OoaException("STORE.BAD_URL", "The store's address starts with https://", "Correct the store address in Settings (General).");
        NetGuard.check(cr, url, "The store");
        try {
            HttpResponse<byte[]> r = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build()
                .send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            if (r.statusCode() / 100 != 2) throw new IOException("HTTP " + r.statusCode());
            if (r.body().length > MAX_BYTES) throw new IOException("the list is larger than 2 MB");
            Object parsed = JsonLite.parse(new String(r.body(), StandardCharsets.UTF_8));
            if (!(parsed instanceof Map<?, ?> m) || !"ooa-toolkits-1".equals(m.get("format")) || !(m.get("toolkits") instanceof List<?> l)) throw new IOException("the answer is not the store's toolkit list");
            List<Map<String, Object>> got = new ArrayList<>();
            for (Object o : l) if (o instanceof Map<?, ?> t) got.add((Map<String, Object>) t);
            cached = got; cachedAt = System.currentTimeMillis(); cachedFrom = store;
            return got;
        } catch (IOException | RuntimeException e) {
            throw new OoaException("STORE.UNAVAILABLE", "The store cannot be reached: " + (e instanceof IOException io ? Templates.reason(io) : e.getMessage()),
                    "Check the store address in Settings (General) and that this server may reach it. Without internet access, download toolkits from the store on another computer and upload them here.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OoaException("STORE.UNAVAILABLE", "The store cannot be reached: interrupted", "Try again.");
        }
    }
}
