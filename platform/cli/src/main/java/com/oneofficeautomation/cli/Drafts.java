package com.oneofficeautomation.cli;

import com.oneofficeautomation.runner.JsonCodec;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;

/**
 * Work that must not get lost in Studio (upgrade review, 23 Dec 2026, item 2): a draft of each item with unsaved changes,
 * in .ooa/drafts, and the last {@value #KEEP} saves of each item, in .ooa/history. Both stay on this computer, are never
 * listed as workspace files and never checked in. The saved file itself is only read here.
 *
 * <p>How often Studio writes a draft is One CommandCenter's setting studio_draft_seconds (0: no drafts). Studio on its
 * own remembers the last answer in .ooa/drafts.json.
 */
final class Drafts {
    static final int KEEP = 20, DEFAULT_SECONDS = 5;
    /** The earlier saves of one item take at most this much; the newest one always stays. */
    static final long MAX_HISTORY_BYTES = 40L * 1024 * 1024;
    /** Drafts and earlier saves of a file that is no longer there are kept this long. */
    static final Duration ORPHANS = Duration.ofDays(30);
    private static final String STATE = "drafts.json", DRAFTS = "drafts", HISTORY = "history", SAVED = ".sav", KEPT_DRAFT = ".draft", PATH = "path.txt";

    private final Workspace ws;
    private final JsonCodec json;
    private final Path dir;

    Drafts(Workspace ws, JsonCodec json) { this.ws = ws; this.json = json; this.dir = ws.root.resolve(".ooa"); }

    // ---------- the setting ----------

    synchronized int seconds() {
        try {
            Path f = dir.resolve(STATE);
            if (Files.exists(f) && json.parse(Files.readString(f)) instanceof Map<?, ?> m && m.get("seconds") instanceof Number n) return Math.max(0, n.intValue());
        } catch (IOException | RuntimeException unreadable) { /* the default */ }
        return DEFAULT_SECONDS;
    }

    synchronized void remember(int seconds) throws IOException {
        if (seconds != seconds()) write(dir.resolve(STATE), json.write(Map.of("seconds", seconds), false));
    }

    // ---------- drafts ----------

    /** The drafts of items that are still there; a draft that says the same as the saved file is dropped. */
    synchronized List<Map<String, Object>> list() throws IOException {
        List<Map<String, Object>> out = new ArrayList<>();
        prune();
        for (Path f : files(dir.resolve(DRAFTS))) {
            Map<String, Object> d = read(f);
            if (d == null) continue;
            Path item = existing(String.valueOf(d.get("path")));
            if (item == null) continue;
            if (same(d.get("content"), item)) { Files.deleteIfExists(f); continue; }
            out.add(about(d, item));
        }
        out.sort(Comparator.comparing((Map<String, Object> d) -> String.valueOf(d.get("at"))).reversed());
        return out;
    }

    /** One draft with its content: a Map for an agent, text for any other item. */
    synchronized Map<String, Object> get(String path) throws IOException {
        Path item = item(path);
        Map<String, Object> d = read(draftFile(path));
        if (d == null) throw new OoaException("STUDIO.NOT_FOUND", "No unsaved changes are kept for " + path, "They may have been saved or discarded in another window.");
        Map<String, Object> out = about(d, item);
        out.put("content", d.get("content"));
        return out;
    }

    /** base: the hash of the file the changes were made to, when the page knows it. */
    synchronized Map<String, Object> put(String path, Object content, Object base) throws IOException {
        if (seconds() == 0) throw new OoaException("STUDIO.DRAFTS_OFF", "Automatic drafts are switched off", "Save your work, or ask an administrator to switch drafts on under Settings.");
        Path item = item(path);
        if (path.endsWith(Workspace.BOT_SUFFIX) ? !(content instanceof Map) : !(content instanceof String))
            throw new OoaException("STUDIO.BAD_REQUEST", "Nothing to keep for " + path, "Reload the Studio page; it may be older than the server.");
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("path", rel(path));
        d.put("at", Instant.now().toString());
        d.put("base", base instanceof String b && !b.isBlank() ? b : hash(Files.readAllBytes(item)));
        d.put("content", content);
        write(draftFile(path), json.write(d, false));
        return Map.of("path", rel(path), "at", d.get("at"));
    }

    synchronized void discard(String path) throws IOException {
        ws.resolve(path);   // a path inside the workspace only
        Files.deleteIfExists(draftFile(path));
    }

    /** The person went on without choosing Restore or Discard: the draft moves to the earlier saves, so it is not written over. */
    synchronized void setAside(String path) throws IOException {
        item(path);
        Map<String, Object> d = read(draftFile(path));
        if (d == null) return;
        Object c = d.get("content");
        addToHistory(path, (c instanceof String s ? s : json.write(c, true)).getBytes(StandardCharsets.UTF_8), KEPT_DRAFT, Instant.parse(String.valueOf(d.get("at"))));
        Files.deleteIfExists(draftFile(path));
    }

    // ---------- earlier saves ----------

    /** Called before a save replaces the file: what is there now becomes an earlier save, unless nothing changes. */
    synchronized void beforeSave(String path, String next) throws IOException {
        Path p = ws.resolve(path);
        if (!Files.isRegularFile(p)) return;
        byte[] now = Files.readAllBytes(p);
        if (!Arrays.equals(now, next.getBytes(StandardCharsets.UTF_8))) addToHistory(path, now, SAVED, Files.getLastModifiedTime(p).toInstant());
    }

    synchronized List<Map<String, Object>> history(String path) throws IOException {
        item(path);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Path f : saves(path)) {
            String n = f.getFileName().toString();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", n);
            m.put("at", Files.getLastModifiedTime(f).toInstant().toString());   // when it was saved, not when it was replaced
            m.put("size", Files.size(f));
            if (n.endsWith(KEPT_DRAFT)) m.put("draft", true);
            out.add(m);
        }
        return out;
    }

    synchronized Map<String, Object> saved(String path, String id) throws IOException {
        item(path);
        // the id is one of the names listed, so it can never be a path
        Path f = saves(path).stream().filter(x -> x.getFileName().toString().equals(id)).findFirst().orElseThrow(() ->
                new OoaException("STUDIO.NOT_FOUND", "That earlier save of " + path + " is no longer kept", "Open Earlier saves again; only the last " + KEEP + " are kept."));
        String text = Files.readString(f);
        return Map.of("path", rel(path), "content", path.endsWith(Workspace.BOT_SUFFIX) ? json.parse(text) : text);
    }

    // ---------- renamed, moved and deleted items ----------

    /** An item or folder got another path: what is kept for it, and for everything in it, follows. */
    synchronized void moved(String from, String to) throws IOException {
        String f = rel(from), t = rel(to);
        if (f.equals(t)) return;
        for (Path d : files(dir.resolve(DRAFTS))) {
            Map<String, Object> m = read(d);
            String now = m == null ? null : follow(String.valueOf(m.get("path")), f, t);
            if (now == null) continue;
            m.put("path", now);
            write(draftFile(now), json.write(m, false));
            Files.deleteIfExists(d);
        }
        for (Path h : folders()) {
            String now = follow(pathOf(h), f, t);
            if (now == null) continue;
            Path target = dir.resolve(HISTORY).resolve(key(now));
            Files.writeString(h.resolve(PATH), now);
            if (!Files.exists(target)) { Files.move(h, target); continue; }
            for (Path s : files(h)) if (!s.getFileName().toString().equals(PATH)) Files.move(s, target.resolve(s.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            remove(h);
        }
    }

    /** An item or folder went to the trash: its drafts go; its earlier saves are kept under the trash's path for a while. */
    synchronized void deleted(String path, String trashed) throws IOException {
        String p = rel(path);
        for (Path d : files(dir.resolve(DRAFTS))) {
            Map<String, Object> m = read(d);
            if (m != null && follow(String.valueOf(m.get("path")), p, p + "/") != null) Files.deleteIfExists(d);
        }
        moved(path, trashed);
    }

    private static String follow(String path, String from, String to) {
        return path.equals(from) ? to : path.startsWith(from + "/") ? to + path.substring(from.length()) : null;
    }

    // ---------- files ----------

    private void addToHistory(String path, byte[] content, String kind, Instant savedAt) throws IOException {
        Path h = dir.resolve(HISTORY).resolve(key(rel(path)));
        Files.createDirectories(h);
        if (!Files.exists(h.resolve(PATH))) Files.writeString(h.resolve(PATH), rel(path));
        List<Path> have = saves(path);
        if (!have.isEmpty() && Arrays.equals(Files.readAllBytes(have.get(0)), content)) return;
        long at = Math.max(System.currentTimeMillis(), have.isEmpty() ? 0 : time(have.get(0)) + 1);   // always after the last one
        Path tmp = h.resolve("." + at + ".tmp");
        Files.write(tmp, content);
        Files.setLastModifiedTime(tmp, java.nio.file.attribute.FileTime.from(savedAt));
        Files.move(tmp, h.resolve(at + kind), StandardCopyOption.REPLACE_EXISTING);
        long size = 0;
        List<Path> all = saves(path);
        for (int i = 0; i < all.size(); i++) {
            size += Files.size(all.get(i));
            if (i > 0 && (i >= KEEP || size > MAX_HISTORY_BYTES)) Files.deleteIfExists(all.get(i));
        }
    }

    /** The earlier saves of an item, the newest first. */
    private List<Path> saves(String path) throws IOException {
        return files(dir.resolve(HISTORY).resolve(key(rel(path)))).stream()
                .filter(f -> f.getFileName().toString().matches("\\d{1,18}\\.(sav|draft)"))
                .sorted(Comparator.comparingLong(Drafts::time).reversed()).toList();
    }

    private static long time(Path f) { String n = f.getFileName().toString(); return Long.parseLong(n.substring(0, n.indexOf('.'))); }

    /** What is kept for files that are gone (deleted, or moved outside Studio) goes after a while. */
    private void prune() throws IOException {
        Instant old = Instant.now().minus(ORPHANS);
        for (Path f : files(dir.resolve(DRAFTS))) {
            Map<String, Object> d = read(f);
            if ((d == null || existing(String.valueOf(d.get("path"))) == null) && Files.getLastModifiedTime(f).toInstant().isBefore(old)) Files.deleteIfExists(f);
        }
        for (Path h : folders()) if (existing(pathOf(h)) == null && Files.getLastModifiedTime(h).toInstant().isBefore(old)) remove(h);
    }

    private Map<String, Object> about(Map<String, Object> d, Path item) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", d.get("path"));
        m.put("at", d.get("at"));
        m.put("changed", !hash(Files.readAllBytes(item)).equals(d.get("base")));   // the saved file is not the one the changes were made to
        return m;
    }

    private boolean same(Object content, Path item) throws IOException {
        String text = Files.readString(item);
        if (content instanceof String s) return s.equals(text);
        try { return json.parse(text).equals(json.parse(json.write(content, false))); } catch (RuntimeException unreadable) { return false; }
    }

    private Path item(String path) {
        Path p = ws.resolve(path);
        if (!Files.isRegularFile(p)) throw new OoaException("STUDIO.NOT_FOUND", "Not in the workspace: " + path, "Reload the workspace (F5); it may have been renamed, moved or deleted.");
        return p;
    }

    private Path existing(String path) {
        try { Path p = ws.resolve(path); return Files.isRegularFile(p) ? p : null; } catch (RuntimeException outside) { return null; }
    }

    private static String rel(String path) { return path.replace('\\', '/').replaceAll("^/+", ""); }

    private Path draftFile(String path) { return dir.resolve(DRAFTS).resolve(key(rel(path)) + ".json"); }

    @SuppressWarnings("unchecked")
    private Map<String, Object> read(Path f) {
        try { return Files.isRegularFile(f) && json.parse(Files.readString(f)) instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m) : null; }
        catch (IOException | RuntimeException unreadable) { return null; }
    }

    private static List<Path> files(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) return List.of();
        try (Stream<Path> s = Files.list(folder)) { return s.filter(Files::isRegularFile).filter(f -> !f.getFileName().toString().startsWith(".")).toList(); }
    }

    private List<Path> folders() throws IOException {
        Path h = dir.resolve(HISTORY);
        if (!Files.isDirectory(h)) return List.of();
        try (Stream<Path> s = Files.list(h)) { return s.filter(Files::isDirectory).toList(); }
    }

    private static String pathOf(Path h) { try { return Files.readString(h.resolve(PATH)); } catch (IOException none) { return ""; } }

    private static void remove(Path folder) throws IOException {
        try (Stream<Path> s = Files.list(folder)) { for (Path f : s.toList()) Files.deleteIfExists(f); }
        Files.deleteIfExists(folder);
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling("." + file.getFileName() + ".tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    private static String key(String path) { return hash(path.getBytes(StandardCharsets.UTF_8)).substring(0, 40); }

    static String hash(byte[] b) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
