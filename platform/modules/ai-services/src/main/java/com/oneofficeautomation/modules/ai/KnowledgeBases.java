package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import static com.oneofficeautomation.controlroom.module.ModuleContext.id;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;

/**
 * Knowledge bases (gap G71): knowledge indexes kept in One CommandCenter, so many agents ask the same documents and an
 * index is refreshed in one place. A base is made in Build > Knowledge bases (name, the folder whose agents may use it,
 * what it holds); an indexing agent fills and refreshes it with Knowledge Q&A > Build index (files, folders, web pages,
 * texts), usually on a schedule; agents search and ask it by name. Runs fetch it once and again only when it changed.
 * <p>Kept in the data folder under knowledge/&lt;id&gt;/: meta.json and index.json.gz (the Knowledge Q&A index as the
 * runner built it, embeddings included). Nothing about the documents is sent anywhere by One CommandCenter itself.
 */
public final class KnowledgeBases {
    static final long MAX_BYTES = 200L * 1024 * 1024;

    private final ModuleContext ctx;
    private final Path root;

    public KnowledgeBases(ModuleContext ctx) { this.ctx = ctx; this.root = ctx.dataDir().resolve("knowledge"); }

    @SuppressWarnings("unchecked")
    synchronized List<Map<String, Object>> all() {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!Files.isDirectory(root)) return out;
        try (Stream<Path> s = Files.list(root)) {
            for (Path d : s.sorted().toList()) {
                Path m = d.resolve("meta.json");
                if (Files.isRegularFile(m)) try { out.add((Map<String, Object>) JsonLite.parse(Files.readString(m, StandardCharsets.UTF_8))); } catch (IOException | RuntimeException ignored) { }
            }
        } catch (IOException e) { throw new OoaException("CR.IO", "Cannot read the knowledge bases: " + e.getMessage(), "Check that the server's data folder has space and that the service account may read and write there."); }
        out.sort(Comparator.comparing(m -> String.valueOf(m.get("name")).toLowerCase(Locale.ROOT)));
        return out;
    }

    public Map<String, Object> byName(String name) {
        for (Map<String, Object> m : all()) if (String.valueOf(m.get("name")).equalsIgnoreCase(String.valueOf(name).strip()) || String.valueOf(m.get("id")).equals(name)) return m;
        throw new OoaException("CR.NOT_FOUND", "No knowledge base '" + name + "'", "Make it in Build > Knowledge bases first.");
    }

    private void save(Map<String, Object> m) {
        try {
            Path d = root.resolve((String) m.get("id"));
            Files.createDirectories(d);
            Path tmp = d.resolve("meta.json.tmp");
            Files.writeString(tmp, JsonLite.write(m), StandardCharsets.UTF_8);
            Files.move(tmp, d.resolve("meta.json"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) { throw new OoaException("CR.IO", "Cannot save the knowledge base: " + e.getMessage(), "Check that the server's data folder has space and that the service account may read and write there."); }
    }

    /** The list: each base with its settings (defaults where none are set) and its sources' counts. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> list(User by) {
        ctx.require(by, "repo.view", "see knowledge bases");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : all()) {
            Map<String, Object> r = new LinkedHashMap<>(m);
            r.put("settings", KnowledgeSettings.of(m).toMap());
            r.put("web_pages", m.getOrDefault("web_pages", List.of()));
            out.add(r);
        }
        return out;
    }

    /** Changes a base's meta.json under the lock: the change gets the current copy and returns what to keep. */
    synchronized Map<String, Object> change(String id, java.util.function.UnaryOperator<Map<String, Object>> edit) {
        Map<String, Object> m = edit.apply(new LinkedHashMap<>(byName(id)));
        save(m);
        return m;
    }

    Path folder(Map<String, Object> kb) { return root.resolve((String) kb.get("id")); }

    /** Keeps a new index for a base (from a run's Build index, or a refresh from its sources), with who made it. */
    synchronized void storeIndex(Map<String, Object> kb, byte[] gz, Object passages, Object documents, Map<String, Object> by) throws IOException {
        if (gz.length > MAX_BYTES) throw new OoaException("CR.TOO_LARGE", "A knowledge base is up to 200 MB", "Split the documents over more than one knowledge base.");
        Path index = root.resolve((String) kb.get("id")).resolve("index.json.gz");
        Files.createDirectories(index.getParent());
        Path tmp = index.resolveSibling("index.json.gz.tmp");
        Files.write(tmp, gz);
        Files.move(tmp, index, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        Map<String, Object> nm = new LinkedHashMap<>(byName((String) kb.get("id")));
        nm.put("sha256", sha(gz)); nm.put("bytes", gz.length); nm.put("passages", passages); nm.put("documents", documents);
        nm.put("updated", Instant.now().toString());
        nm.remove("updated_by_run"); nm.remove("updated_by_agent"); nm.remove("updated_by");
        nm.putAll(by);
        save(nm);
    }

    /** X5: a base's settings (not its documents) as one file, to make the same base in another One CommandCenter. */
    public Map<String, Object> export(User by, String id, String ip) {
        ctx.require(by, "repo.view", "see knowledge bases");
        Map<String, Object> m = byName(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("format", "ooa-knowledge-base-settings"); out.put("format_version", 1);
        out.put("name", m.get("name")); out.put("folder", m.get("folder")); out.put("description", m.getOrDefault("description", ""));
        out.put("settings", KnowledgeSettings.of(m).toMap());
        List<Object> pages = new ArrayList<>();
        if (m.get("web_pages") instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> p) pages.add(p.get("url"));
        out.put("web_pages", pages);
        out.put("exported", Instant.now().toString());
        ctx.audit(by.username(), "knowledge.export", "knowledge_base", (String) m.get("id"), Map.of("name", m.get("name")), "ok", ip);
        return out;
    }

    /** X5: makes a base from an exported settings file (its documents are added and refreshed here). */
    @SuppressWarnings("unchecked")
    public Map<String, Object> importSettings(User by, Map<String, Object> b, String ip) {
        ctx.require(by, "knowledge.manage", "manage knowledge bases");
        if (!(b.get("file") instanceof Map<?, ?> f) || !"ooa-knowledge-base-settings".equals(f.get("format")))
            throw new OoaException("CR.BAD_INPUT", "This is not a knowledge base settings file", "Choose a file made with Export on a knowledge base's menu.");
        String name = b.get("name") instanceof String n && !n.isBlank() ? n : String.valueOf(f.get("name"));
        KnowledgeSettings settings = f.get("settings") instanceof Map<?, ?> sm ? KnowledgeSettings.check(sm) : KnowledgeSettings.defaults();
        Map<String, Object> made = save(by, null, Map.of("name", name, "folder", f.get("folder") == null ? "" : f.get("folder"), "description", f.get("description") == null ? "" : f.get("description")), ip);
        List<Object> pages = new ArrayList<>();
        if (f.get("web_pages") instanceof List<?> l) for (Object o : l) {
            String url = String.valueOf(o).strip();
            if (url.matches("(?i)https?://\\S{1,2000}")) pages.add(new LinkedHashMap<>(Map.of("url", url, "added", Instant.now().toString(), "by", by.username())));
        }
        Map<String, Object> out = change((String) made.get("id"), m -> { m.put("settings", settings.toMap()); m.put("web_pages", pages); return m; });
        ctx.audit(by.username(), "knowledge.import", "knowledge_base", (String) made.get("id"), Map.of("name", name), "ok", ip);
        return out;
    }

    /** X1/B22: the settings of one base, saved by someone who manages knowledge bases. */
    public Map<String, Object> saveSettings(User by, String id, Map<String, Object> b, String ip) {
        ctx.require(by, "knowledge.manage", "manage knowledge bases");
        KnowledgeSettings s = KnowledgeSettings.check(b);
        Map<String, Object> out = change(id, m -> {
            m.put("settings", s.toMap());
            // a scheduled refresh runs as the person who set the schedule (their model connections, their rights)
            if (!"off".equals(s.refresh())) m.put("refresh_as", by.username()); else m.remove("refresh_as");
            return m;
        });
        ctx.audit(by.username(), "knowledge.settings", "knowledge_base", (String) out.get("id"), s.toMap(), "ok", ip);
        return out;
    }

    public synchronized Map<String, Object> save(User by, String id, Map<String, Object> b, String ip) {
        ctx.require(by, "knowledge.manage", "manage knowledge bases");
        String name = b.get("name") == null ? "" : String.valueOf(b.get("name")).strip();
        if (!name.matches("[" + com.oneofficeautomation.controlroom.repository.RepoNames.LETTERS + " _.-]{1,80}") || name.contains("..")) throw new OoaException("CR.BAD_INPUT", "Give the knowledge base a name of up to 80 letters, digits, spaces and _ . -");
        String folder = b.get("folder") == null || String.valueOf(b.get("folder")).isBlank() ? "" : ctx.normalizeFolder(String.valueOf(b.get("folder")));
        String desc = b.get("description") == null ? "" : String.valueOf(b.get("description")).strip();
        if (desc.length() > 1000) throw new OoaException("CR.BAD_INPUT", "The description is up to 1,000 characters");
        for (Map<String, Object> o : all()) if (String.valueOf(o.get("name")).equalsIgnoreCase(name) && !o.get("id").equals(id)) throw new OoaException("CR.CONFLICT", "A knowledge base is already called '" + name + "'", "Choose another name, or open the one that has it.");
        Map<String, Object> m;
        if (id == null) {
            m = new LinkedHashMap<>();
            m.put("id", id("kb")); m.put("created", Instant.now().toString()); m.put("created_by", by.username());
            m.put("passages", 0); m.put("documents", 0); m.put("bytes", 0); m.put("sha256", "");
        } else m = new LinkedHashMap<>(byName(id));
        m.put("name", name); m.put("folder", folder); m.put("description", desc);
        save(m);
        ctx.audit(by.username(), id == null ? "knowledge.create" : "knowledge.update", "knowledge_base", (String) m.get("id"), Map.of("name", name, "folder", folder), "ok", ip);
        return m;
    }

    public synchronized void delete(User by, String id, String ip) {
        ctx.require(by, "knowledge.manage", "manage knowledge bases");
        Map<String, Object> m = byName(id);
        try { deleteTree(root.resolve((String) m.get("id"))); } catch (Exception e) { throw new OoaException("CR.IO", "Cannot delete it: " + e.getMessage(), "Check that the server's data folder has space and that the service account may read and write there."); }
        ctx.audit(by.username(), "knowledge.delete", "knowledge_base", (String) m.get("id"), Map.of("name", m.get("name")), "ok", ip);
    }

    /** A running run publishes or fetches a base: {op: publish|fetch, name, ...}; the run's agent must be in the base's folder. */
    public Map<String, Object> forRun(Map<String, Object> device, Map<String, Object> body) {
        Map<String, Object> run = ctx.runOfDevice(device, (String) body.get("run_id"));
        if (!"running".equals(run.get("status"))) throw new OoaException("CR.FORBIDDEN", "Only running agents can use knowledge bases", "Use this from a step of a running agent.");
        Map<String, Object> r = body.get("request") instanceof Map<?, ?> rq ? cast(rq) : Map.of();
        Map<String, Object> m = byName(String.valueOf(r.get("name")));
        String folder = String.valueOf(m.get("folder"));
        if (!folder.isEmpty() && !String.valueOf(run.get("bot_path")).startsWith(folder + "/"))
            throw new OoaException("CR.FORBIDDEN", "The knowledge base " + m.get("name") + " is only for agents in " + folder, "Run the agent from the folder the knowledge base is for, or ask an administrator to share it more widely.");
        try {
            if ("publish".equals(r.get("op"))) {
                byte[] gz = Base64.getDecoder().decode(String.valueOf(r.get("content")));
                storeIndex(m, gz, r.get("passages"), r.get("documents"), Map.of("updated_by_run", run.get("id"), "updated_by_agent", run.get("bot_path")));
                ctx.audit("agent:" + run.get("bot_path"), "knowledge.publish", "knowledge_base", (String) m.get("id"), Map.of("passages", String.valueOf(r.get("passages")), "run", run.get("id")), "ok", null);
                return Map.of("ok", true);
            }
            // B25: documents limited to a folder are left out for agents outside it
            String path = String.valueOf(run.get("bot_path"));
            return fetch(m, r.get("sha256"), f -> path.startsWith(f + "/"));
        } catch (IOException e) { throw new OoaException("CR.IO", "Cannot use the knowledge base: " + e.getMessage(), "Check that the server's data folder has space and that the service account may read and write there.", true, null); }
    }

    /** A base's index for whoever asks it (a run, or the page's Ask box): {not_modified} when the asker has this SHA-256 already. */
    Map<String, Object> fetch(Map<String, Object> m, Object haveSha) { return fetch(m, haveSha, f -> true); }

    /**
     * The index as the asker may have it (B25): passages of documents limited to a folder the asker may not use
     * (mayUse says, for a folder) are left out, so the asker gets a smaller index of its own, with its own SHA-256.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> fetch(Map<String, Object> m, Object haveSha, java.util.function.Predicate<String> mayUse) {
        Path index = root.resolve((String) m.get("id")).resolve("index.json.gz");
        if (!Files.isRegularFile(index)) throw new OoaException("KNOWLEDGE.EMPTY", "The knowledge base " + m.get("name") + " has no index yet", "Run its indexing agent (Build index with this knowledge base).");
        Set<String> hidden = new HashSet<>();
        if (m.get("restricted") instanceof Map<?, ?> r) for (Map.Entry<?, ?> e : r.entrySet()) if (!mayUse.test(String.valueOf(e.getValue()))) hidden.add(String.valueOf(e.getKey()));
        if (hidden.isEmpty() && haveSha != null && !String.valueOf(haveSha).isEmpty() && String.valueOf(m.get("sha256")).equals(haveSha)) return Map.of("not_modified", true, "sha256", m.get("sha256"));
        try {
            byte[] gz = Files.readAllBytes(index);
            if (!hidden.isEmpty()) {
                Map<String, Object> idx;
                try (java.io.InputStream in = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(gz))) {
                    idx = (Map<String, Object>) com.oneofficeautomation.sdk.JsonLite.parse(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                }
                List<Object> chunks = new ArrayList<>((List<Object>) idx.getOrDefault("chunks", List.of()));
                chunks.removeIf(o -> o instanceof Map<?, ?> c && hidden.contains(String.valueOf(c.get("source"))));
                idx.put("chunks", chunks);
                java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                try (java.util.zip.GZIPOutputStream out = new java.util.zip.GZIPOutputStream(buf)) { out.write(com.oneofficeautomation.sdk.JsonLite.write(idx).getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
                gz = buf.toByteArray();
                if (haveSha != null && sha(gz).equals(haveSha)) return Map.of("not_modified", true, "sha256", haveSha);
            }
            return Map.of("sha256", sha(gz), "content", Base64.getEncoder().encodeToString(gz));
        } catch (IOException e) { throw new OoaException("CR.IO", "Cannot use the knowledge base: " + e.getMessage(), "Check that the server's data folder has space and that the service account may read and write there.", true, null); }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> cast(Map<?, ?> m) { return (Map<String, Object>) m; }

    static String sha(byte[] b) {
        try { return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(b)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** Deletes a folder and everything in it (a base's index files). */
    private static void deleteTree(java.nio.file.Path dir) throws java.io.IOException {
        if (!java.nio.file.Files.exists(dir)) return;
        try (var walk = java.nio.file.Files.walk(dir)) {
            for (java.nio.file.Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) { p.toFile().setWritable(true); java.nio.file.Files.deleteIfExists(p); }
        }
    }
}
