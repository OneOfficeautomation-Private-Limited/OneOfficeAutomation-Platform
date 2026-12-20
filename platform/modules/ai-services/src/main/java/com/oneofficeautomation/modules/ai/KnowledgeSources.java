package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.controlroom.module.RecordSource;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * A knowledge base's Sources tab (upgrade review 20 Dec 2026, B15): files uploaded on the page and web pages added
 * there, the documents and passages the base holds (whoever filled it: these sources or an agent's Build index step),
 * removing one document, and refreshing the base from its sources now or on a schedule, with the last refresh's result.
 * A refresh runs the very Build index action agents run (Knowledge Q&A), inside One CommandCenter, with the base's
 * settings (B16) and the model connections of the person who asks (a scheduled one: of the person who set the
 * schedule); without an embedding connection the base is searched by words only. Files are kept in the data folder
 * under knowledge/&lt;id&gt;/sources/. Every change is in the Audit Trail.
 */
public final class KnowledgeSources {
    static final int MAX_FILES = 500, MAX_PAGES = 200, MAX_RECORD_SOURCES = 20, MAX_RECORDS = 5000;
    static final String WEB_PAGES_SETTING = "ai_kb_web_pages", SCHEDULE_SETTING = "ai_kb_scheduled_refresh";
    private final ModuleContext ctx;
    private final KnowledgeBases kbs;
    private final TryBoxes tries;

    KnowledgeSources(ModuleContext ctx, KnowledgeBases kbs, TryBoxes tries) { this.ctx = ctx; this.kbs = kbs; this.tries = tries; }

    private Path files(Map<String, Object> kb) { return kbs.folder(kb).resolve("sources"); }

    /** {files, web_pages, documents, last_refresh, settings}. */
    public Map<String, Object> sources(User by, String id) {
        ctx.require(by, "repo.view", "see knowledge bases");
        Map<String, Object> kb = kbs.byName(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", kb.get("id")); out.put("name", kb.get("name"));
        out.put("files", fileList(kb));
        out.put("web_pages", kb.getOrDefault("web_pages", List.of()));
        out.put("documents", documents(kb));
        out.put("last_refresh", kb.get("last_refresh"));
        out.put("settings", KnowledgeSettings.of(kb).toMap());
        out.put("web_pages_allowed", ctx.intSetting(WEB_PAGES_SETTING) == 1);
        // B24: data store records as a source, when a module offers them (the kernel's RecordSource contract)
        RecordSource rs = ctx.service(RecordSource.class);
        out.put("records", kb.getOrDefault("records", List.of()));
        out.put("records_allowed", rs != null);
        List<String> entities = new ArrayList<>();
        if (rs != null) try { for (Map<String, Object> e : rs.entities(by)) entities.add(String.valueOf(e.get("name"))); } catch (OoaException ignored) { /* may not read the data store */ }
        out.put("entities", entities);
        return out;
    }

    private List<Map<String, Object>> fileList(Map<String, Object> kb) {
        List<Map<String, Object>> out = new ArrayList<>();
        Path dir = files(kb);
        if (!Files.isDirectory(dir)) return out;
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : s.filter(Files::isRegularFile).sorted().toList())
                out.add(Map.of("name", p.getFileName().toString(), "bytes", Files.size(p), "added", Files.getLastModifiedTime(p).toInstant().toString()));
        } catch (IOException e) { throw io(e); }
        return out;
    }

    static String safeFile(String name) {
        String n = name == null ? "" : name.strip();   // a name only: a folder in it (a/b.md, ../b.md) is refused, never stripped
        if (n.contains("/") || n.contains("\\") || !n.matches("[\\p{L}\\p{N} _.()&+,-]{1,150}") || n.startsWith(".") || n.contains(".."))
            throw new OoaException("CR.BAD_INPUT", "The file name '" + name + "' is not allowed", "Use letters, digits, spaces and _ . - ( ) in file names, up to 150.");
        return n;
    }

    static String typeOf(String name) { int d = name.lastIndexOf('.'); return d < 0 ? "" : name.substring(d + 1).toLowerCase(Locale.ROOT); }

    /** Adds (or replaces) a file: {name, content: Base64}. */
    public Map<String, Object> addFile(User by, String id, Map<String, Object> b, String ip) {
        ctx.require(by, "knowledge.manage", "manage knowledge bases");
        Map<String, Object> kb = kbs.byName(id);
        String name = safeFile(String.valueOf(b.get("name")));
        KnowledgeSettings s = KnowledgeSettings.of(kb);
        if (!s.fileTypes().contains(typeOf(name)))
            throw new OoaException("CR.BAD_INPUT", "This knowledge base takes " + String.join(", ", s.fileTypes()) + " files", "Add the type in the base's Settings, or convert the file.");
        byte[] content;
        try { content = Base64.getDecoder().decode(String.valueOf(b.get("content"))); }
        catch (IllegalArgumentException e) { throw new OoaException("CR.BAD_INPUT", "The file's content did not arrive whole", "Upload it again."); }
        if (content.length == 0) throw new OoaException("CR.BAD_INPUT", "The file " + name + " is empty");
        if (fileList(kb).size() >= MAX_FILES && !Files.exists(files(kb).resolve(name))) throw new OoaException("CR.BAD_INPUT", "A knowledge base has up to " + MAX_FILES + " uploaded files", "Use another knowledge base for more.");
        try {
            Files.createDirectories(files(kb));
            Path tmp = files(kb).resolve(name + ".part");
            Files.write(tmp, content);
            Files.move(tmp, files(kb).resolve(name), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) { throw io(e); }
        ctx.audit(by.username(), "knowledge.source.add", "knowledge_base", (String) kb.get("id"), Map.of("file", name, "bytes", content.length), "ok", ip);
        return sources(by, id);
    }

    /** Adds a web page by its address (https:// or http://); read when the base is refreshed. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> addPage(User by, String id, Map<String, Object> b, String ip) {
        ctx.require(by, "knowledge.manage", "manage knowledge bases");
        if (ctx.intSetting(WEB_PAGES_SETTING) != 1)
            throw new OoaException("CR.FORBIDDEN", "Reading web pages into knowledge bases is switched off", "An administrator switches it on in Manage > Settings.");
        String url = b.get("url") == null ? "" : String.valueOf(b.get("url")).strip();
        if (!url.matches("(?i)https?://[^\\s/?#]+\\S{0,2000}")) throw new OoaException("CR.BAD_INPUT", "Give the page's full address, starting with https://");
        ctx.checkHost(url, "A knowledge base's web page");
        Map<String, Object> kb = kbs.change(id, m -> {
            List<Object> pages = new ArrayList<>(m.get("web_pages") instanceof List<?> l ? l : List.of());
            if (pages.stream().anyMatch(p -> p instanceof Map<?, ?> pm && url.equalsIgnoreCase(String.valueOf(pm.get("url"))))) return m;
            if (pages.size() >= MAX_PAGES) throw new OoaException("CR.BAD_INPUT", "A knowledge base has up to " + MAX_PAGES + " web pages");
            pages.add(new LinkedHashMap<>(Map.of("url", url, "added", Instant.now().toString(), "by", by.username())));
            m.put("web_pages", pages);
            return m;
        });
        ctx.audit(by.username(), "knowledge.source.add", "knowledge_base", (String) kb.get("id"), Map.of("url", url), "ok", ip);
        return sources(by, id);
    }

    /**
     * B24: an entity's records as a source: {entity, max}. On each refresh the records (up to max, at most 5,000) are
     * read as the person refreshing, one document per entity, a section per record with its fields.
     */
    public Map<String, Object> addRecords(User by, String id, Map<String, Object> b, String ip) {
        ctx.require(by, "knowledge.manage", "manage knowledge bases");
        RecordSource rs = ctx.service(RecordSource.class);
        if (rs == null) throw new OoaException("CR.UNAVAILABLE", "Records cannot be added: the data store is not installed or is switched off", "Switch on the data store module, or add files instead.");
        String entity = b.get("entity") == null ? "" : String.valueOf(b.get("entity")).strip();
        if (rs.entities(by).stream().noneMatch(e -> entity.equalsIgnoreCase(String.valueOf(e.get("name")))))
            throw ModuleContext.notFound("The entity " + entity);
        int max = b.get("max") instanceof Number n ? n.intValue() : 1000;
        if (max < 1 || max > MAX_RECORDS) throw new OoaException("CR.BAD_INPUT", "Records to read is between 1 and " + MAX_RECORDS);
        Map<String, Object> kb = kbs.change(id, m -> {
            List<Object> list = new ArrayList<>(m.get("records") instanceof List<?> l ? l : List.of());
            list.removeIf(p -> p instanceof Map<?, ?> pm && entity.equalsIgnoreCase(String.valueOf(pm.get("entity"))));
            if (list.size() >= MAX_RECORD_SOURCES) throw new OoaException("CR.BAD_INPUT", "A knowledge base reads up to " + MAX_RECORD_SOURCES + " entities");
            list.add(new LinkedHashMap<>(Map.of("entity", entity, "max", max, "added", Instant.now().toString(), "by", by.username())));
            m.put("records", list);
            return m;
        });
        ctx.audit(by.username(), "knowledge.source.add", "knowledge_base", (String) kb.get("id"), Map.of("entity", entity, "max", max), "ok", ip);
        return sources(by, id);
    }

    /**
     * B25: limits one document to the people and agents of a folder: {source, folder}; an empty folder opens it again.
     * Runs of agents outside the folder, and people who may not see it, get the base without its passages.
     */
    public Map<String, Object> setDocumentFolder(User by, String id, Map<String, Object> b, String ip) {
        ctx.require(by, "knowledge.manage", "manage knowledge bases");
        String source = b.get("source") == null ? "" : String.valueOf(b.get("source"));
        String folder = b.get("folder") == null || String.valueOf(b.get("folder")).isBlank() ? "" : ctx.normalizeFolder(String.valueOf(b.get("folder")));
        Map<String, Object> kb0 = kbs.byName(id);
        if (documents(kb0).stream().noneMatch(d -> source.equals(d.get("source")))) throw ModuleContext.notFound("The document " + source);
        Map<String, Object> kb = kbs.change(id, m -> {
            Map<String, Object> r = new TreeMap<>(m.get("restricted") instanceof Map<?, ?> x ? KnowledgeBases.cast(x) : Map.of());
            if (folder.isEmpty()) r.remove(source); else r.put(source, folder);
            m.put("restricted", r);
            return m;
        });
        ctx.audit(by.username(), "knowledge.document.folder", "knowledge_base", (String) kb.get("id"), Map.of("source", source, "folder", folder), "ok", ip);
        return sources(by, id);
    }

    /** Removes an uploaded file or a web page from the sources: {kind: file|page, name|url}. The index keeps it until the next refresh. */
    public Map<String, Object> removeSource(User by, String id, Map<String, Object> b, String ip) {
        ctx.require(by, "knowledge.manage", "manage knowledge bases");
        Map<String, Object> kb = kbs.byName(id);
        String kind = String.valueOf(b.get("kind"));
        String what = dropSource(kb, kind, String.valueOf(b.get("file".equals(kind) ? "name" : "records".equals(kind) ? "entity" : "url")));
        if (what == null) throw ModuleContext.notFound("That source of " + kb.get("name"));
        ctx.audit(by.username(), "knowledge.source.remove", "knowledge_base", (String) kb.get("id"), Map.of("source", what), "ok", ip);
        return sources(by, id);
    }

    private String dropSource(Map<String, Object> kb, String kind, String which) {
        if ("file".equals(kind)) {
            Path p = files(kb).resolve(safeFile(which));
            try { return Files.deleteIfExists(p) ? p.getFileName().toString() : null; } catch (IOException e) { throw io(e); }
        }
        boolean[] gone = {false};
        if ("records".equals(kind)) {
            kbs.change((String) kb.get("id"), m -> {
                List<Object> list = new ArrayList<>(m.get("records") instanceof List<?> l ? l : List.of());
                gone[0] = list.removeIf(p -> p instanceof Map<?, ?> pm && which.equalsIgnoreCase(String.valueOf(pm.get("entity"))));
                m.put("records", list);
                return m;
            });
            return gone[0] ? which : null;
        }
        kbs.change((String) kb.get("id"), m -> {
            List<Object> pages = new ArrayList<>(m.get("web_pages") instanceof List<?> l ? l : List.of());
            gone[0] = pages.removeIf(p -> p instanceof Map<?, ?> pm && which.equalsIgnoreCase(String.valueOf(pm.get("url"))));
            m.put("web_pages", pages);
            return m;
        });
        return gone[0] ? which : null;
    }

    // ------------------------------------------------------------------ the index: documents and passages

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readIndex(Path index) {
        if (!Files.isRegularFile(index)) return null;
        try (InputStream in = new GZIPInputStream(Files.newInputStream(index))) {
            return (Map<String, Object>) JsonLite.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            throw new OoaException("KNOWLEDGE.BAD_INDEX", "The knowledge base's index cannot be read: " + e.getMessage(), "Refresh the base, or run its indexing agent again.");
        }
    }

    private Path index(Map<String, Object> kb) { return kbs.folder(kb).resolve("index.json.gz"); }

    /** The documents the index holds: {source, passages, characters}. */
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> documents(Map<String, Object> kb) {
        Map<String, Object> idx = readIndex(index(kb));
        Map<String, int[]> by = new TreeMap<>();
        if (idx != null) for (Object o : (List<Object>) idx.getOrDefault("chunks", List.of()))
            if (o instanceof Map<?, ?> c) {
                int[] n = by.computeIfAbsent(String.valueOf(c.get("source")), k -> new int[2]);
                n[0]++; n[1] += String.valueOf(c.get("text")).length();
            }
        Map<?, ?> restricted = kb.get("restricted") instanceof Map<?, ?> r ? r : Map.of();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, int[]> e : by.entrySet()) out.add(Map.of("source", e.getKey(), "passages", e.getValue()[0], "characters", e.getValue()[1],
            "folder", restricted.get(e.getKey()) == null ? "" : String.valueOf(restricted.get(e.getKey()))));
        return out;
    }

    /** One document's passages, in order: {seq, text}. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> passages(User by, String id, String source) {
        ctx.require(by, "repo.view", "see knowledge bases");
        Map<String, Object> idx = readIndex(index(kbs.byName(id)));
        List<Map<String, Object>> out = new ArrayList<>();
        if (idx != null) for (Object o : (List<Object>) idx.getOrDefault("chunks", List.of()))
            if (o instanceof Map<?, ?> c && String.valueOf(c.get("source")).equals(source)) out.add(Map.of("seq", c.get("seq"), "text", c.get("text")));
        if (out.isEmpty()) throw ModuleContext.notFound("The document " + source);
        return out;
    }

    /** Removes one document's passages from the index now, and its source (an uploaded file or web page of that name) so a refresh does not bring it back. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> removeDocument(User by, String id, Map<String, Object> b, String ip) {
        ctx.require(by, "knowledge.manage", "manage knowledge bases");
        Map<String, Object> kb = kbs.byName(id);
        String source = String.valueOf(b.get("source"));
        Map<String, Object> idx = readIndex(index(kb));
        if (idx == null) throw ModuleContext.notFound("The document " + source);
        List<Object> chunks = new ArrayList<>((List<Object>) idx.getOrDefault("chunks", List.of()));
        int before = chunks.size();
        chunks.removeIf(o -> o instanceof Map<?, ?> c && String.valueOf(c.get("source")).equals(source));
        if (chunks.size() == before) throw ModuleContext.notFound("The document " + source);
        idx.put("chunks", chunks);
        Set<String> docs = new HashSet<>();
        for (Object o : chunks) if (o instanceof Map<?, ?> c) docs.add(String.valueOf(c.get("source")));
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            try (GZIPOutputStream gz = new GZIPOutputStream(buf)) { gz.write(JsonLite.write(idx).getBytes(StandardCharsets.UTF_8)); }
            kbs.storeIndex(kb, buf.toByteArray(), chunks.size(), docs.size(), Map.of("updated_by", by.username()));
        } catch (IOException e) { throw io(e); }
        if (source.matches("(?i)https?://.*")) dropSource(kb, "page", source);
        else try { dropSource(kb, "file", source); } catch (OoaException ignored) { /* not an uploaded file (an agent's document) */ }
        ctx.audit(by.username(), "knowledge.document.remove", "knowledge_base", (String) kb.get("id"), Map.of("source", source, "passages", before - chunks.size()), "ok", ip);
        return sources(by, id);
    }

    // ------------------------------------------------------------------ refresh

    /** Refreshes the base from its sources now, as this person; the result is kept as the base's last refresh. */
    public Map<String, Object> refresh(User by, String id, String ip) {
        ctx.require(by, "knowledge.manage", "manage knowledge bases");
        Map<String, Object> kb = kbs.byName(id);
        Map<String, Object> result = refreshAs(by, kb, "now");
        ctx.audit(by.username(), "knowledge.refresh", "knowledge_base", (String) kb.get("id"), result, Boolean.TRUE.equals(result.get("ok")) ? "ok" : "failed", ip);
        if (!Boolean.TRUE.equals(result.get("ok"))) throw new OoaException(String.valueOf(result.get("code")), String.valueOf(result.get("error")), String.valueOf(result.getOrDefault("fix", "")));
        return sources(by, id);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> refreshAs(User by, Map<String, Object> kb, String how) {
        KnowledgeSettings s = KnowledgeSettings.of(kb);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("at", Instant.now().toString()); result.put("by", by.username()); result.put("how", how);
        try {
            List<Object> files = new ArrayList<>();
            if (!fileList(kb).isEmpty()) files.add(files(kb).toAbsolutePath().toString());
            List<Object> urls = new ArrayList<>();
            if (ctx.intSetting(WEB_PAGES_SETTING) == 1 && kb.get("web_pages") instanceof List<?> l)
                for (Object o : l) if (o instanceof Map<?, ?> p) { String u = String.valueOf(p.get("url")); ctx.checkHost(u, "A knowledge base's web page"); urls.add(u); }
            Path records = recordFiles(by, kb);
            if (records != null) files.add(records.toAbsolutePath().toString());
            if (files.isEmpty() && urls.isEmpty())
                throw new OoaException("KNOWLEDGE.NO_SOURCES", "This knowledge base has no sources to refresh from", "Upload files, add web pages or records on its Sources tab first.");
            String embedding = s.embeddingConnection().isBlank() ? null : s.embeddingConnection();
            if (embedding != null) {
                tries.aiOn();
                @SuppressWarnings("unchecked") List<String> mine = (List<String>) tries.connections(by).get("connections");
                if (!mine.contains(embedding))
                    throw new OoaException("AI.NO_CONNECTION", "The embedding connection " + embedding + " is not available to " + by.username(),
                        "Choose an embedding connection " + by.username() + " may use in the base's Settings, or leave it empty to search by words only.");
            }
            Map<String, Object> in = new HashMap<>();
            in.put("files", files); in.put("urls", urls); in.put("knowledge_base", kb.get("name"));
            in.put("chunk_size", s.passageSize()); in.put("overlap", s.overlap());
            if (embedding != null) in.put("connection", embedding);
            Function<Map<String, Object>, Map<String, Object>> service = req -> {
                if (!"publish".equals(req.get("op")) || !String.valueOf(kb.get("name")).equalsIgnoreCase(String.valueOf(req.get("name")).strip()))
                    throw new OoaException("CR.FORBIDDEN", "Only this knowledge base can be written here", "Refresh one knowledge base at a time.");
                try { kbs.storeIndex(kb, Base64.getDecoder().decode(String.valueOf(req.get("content"))), req.get("passages"), req.get("documents"), Map.of("updated_by", by.username())); }
                catch (IOException e) { throw io(e); }
                return Map.of("ok", true);
            };
            Map<String, Object> r = tries.run(by, embedding, Map.of(), "Knowledge base refresh", service, a -> ToolkitCall.run(ToolkitCall.KNOWLEDGE, "build_index", a, in));
            result.put("ok", true);
            result.put("passages", r.get("passages")); result.put("documents", r.get("documents"));
            List<Object> skipped = r.get("skipped") instanceof List<?> sk ? new ArrayList<>(sk) : List.of();
            result.put("skipped", skipped.size() > 50 ? skipped.subList(0, 50) : skipped);
            result.put("by_meaning", embedding != null);
        } catch (OoaException e) {
            result.put("ok", false); result.put("code", e.code()); result.put("error", e.getMessage()); result.put("fix", e.suggestedFix() == null ? "" : e.suggestedFix());
        } catch (RuntimeException e) {
            result.put("ok", false); result.put("code", "KNOWLEDGE.REFRESH_FAILED"); result.put("error", "The refresh stopped: " + e.getMessage());
        }
        kbs.change((String) kb.get("id"), m -> { m.put("last_refresh", result); return m; });
        return result;
    }

    /**
     * B24: writes the base's records sources as documents for a refresh, one per entity ("Orders records.md"), a section
     * per record; null when it has none. Read as the person refreshing, so only records they may see.
     */
    @SuppressWarnings("unchecked")
    private Path recordFiles(User by, Map<String, Object> kb) {
        if (!(kb.get("records") instanceof List<?> list) || list.isEmpty()) return null;
        RecordSource rs = ctx.service(RecordSource.class);
        if (rs == null) throw new OoaException("CR.UNAVAILABLE", "The data store is not installed or is switched off, so the base's records cannot be read", "Switch it on, or remove the records sources.");
        Path dir = kbs.folder(kb).resolve("records");
        try {
            if (Files.isDirectory(dir)) try (Stream<Path> s = Files.list(dir)) { for (Path p : s.toList()) Files.deleteIfExists(p); }
            Files.createDirectories(dir);
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> src)) continue;
                String entity = String.valueOf(src.get("entity"));
                int max = src.get("max") instanceof Number n ? n.intValue() : 1000;
                StringBuilder md = new StringBuilder("# " + entity + " records\n\n");
                for (Map<String, Object> r : rs.records(by, entity, max)) {
                    md.append("## ").append(entity).append(" ").append(r.getOrDefault("id", "")).append("\n\n");
                    for (Map.Entry<String, Object> f : r.entrySet()) {
                        if (f.getKey().equals("id") || f.getValue() == null) continue;
                        Object v = f.getValue();
                        md.append(f.getKey()).append(": ").append(v instanceof Map || v instanceof List ? JsonLite.write(v) : String.valueOf(v)).append("\n");
                    }
                    md.append("\n");
                }
                Files.writeString(dir.resolve(safeFile(entity.replaceAll("[^\\p{L}\\p{N} _.()&+,-]", "_") + " records.md")), md, StandardCharsets.UTF_8);
            }
        } catch (IOException e) { throw io(e); }
        return dir;
    }

    /** Clock job: refreshes the bases whose schedule is due, each as the person who set its schedule. */
    void scheduled() {
        if (ctx.intSetting(SCHEDULE_SETTING) != 1) return;
        for (Map<String, Object> kb : kbs.all()) {
            KnowledgeSettings s = KnowledgeSettings.of(kb);
            if ("off".equals(s.refresh())) continue;
            Duration every = "weekly".equals(s.refresh()) ? Duration.ofDays(7) : Duration.ofDays(1);
            Instant last = null;
            if (kb.get("last_refresh") instanceof Map<?, ?> lr) try { last = Instant.parse(String.valueOf(lr.get("at"))); } catch (RuntimeException ignored) { }
            if (last != null && last.plus(every).isAfter(Instant.now())) continue;
            User as = kb.get("refresh_as") == null ? null : ctx.activeUser(String.valueOf(kb.get("refresh_as")));
            if (as == null || !ctx.can(as, "knowledge.manage")) {
                Map<String, Object> r = new LinkedHashMap<>(Map.of("at", Instant.now().toString(), "how", "schedule", "ok", false, "code", "KNOWLEDGE.NO_OWNER",
                    "error", "The person who set the schedule can no longer refresh it", "fix", "Someone who manages knowledge bases saves the base's Settings again."));
                kbs.change((String) kb.get("id"), m -> { m.put("last_refresh", r); return m; });
                continue;
            }
            Map<String, Object> r = refreshAs(as, kb, "schedule");
            ctx.audit(as.username(), "knowledge.refresh", "knowledge_base", (String) kb.get("id"), r, Boolean.TRUE.equals(r.get("ok")) ? "ok" : "failed", null);
        }
    }

    private static OoaException io(IOException e) {
        return new OoaException("CR.IO", "Cannot use the knowledge base's files: " + e.getMessage(), "Check that the server's data folder has space and that the service account may read and write there.");
    }
}
