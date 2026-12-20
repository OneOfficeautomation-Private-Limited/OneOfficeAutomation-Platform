package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;
import static com.oneofficeautomation.modules.coe.IdeaConfig.*;

/**
 * Files kept with an idea (C7): a process document, screenshots, a recording. Stored as the data store keeps its
 * files, under the server's data folder (ideas/{idea}/{file id}), with a row in idea_files for the name, type, size and
 * who added it. Limits in Settings: the largest file (and never more than Settings' largest upload) and the file types
 * allowed (by extension). Anyone who may see ideas may download; the person who added a file, the idea's author while it
 * is in the first stage, and the automation team may add and delete. Switch: Settings > Features > Attachments.
 */
public final class IdeaFiles {
    static final String TYPES = "pdf,doc,docx,xls,xlsx,ppt,pptx,txt,csv,png,jpg,jpeg,gif,webp,mp4,webm,zip,vsdx,bpmn";

    private final ModuleContext ctx;
    private final IdeaConfig config;

    public IdeaFiles(ModuleContext ctx, IdeaConfig config) {
        this.ctx = ctx;
        this.config = config;
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("max_mb", 10);
        d.put("types", TYPES);
        config.part("files", d, IdeaFiles::check);
    }

    static Object check(Object raw) {
        Map<String, Object> in = mapOf(raw, "the file settings");
        Map<String, Object> out = new LinkedHashMap<>();
        Integer mb = intIn(in.get("max_mb"), "the largest file", 1, 1024, false);
        out.put("max_mb", mb == null ? 10 : mb);
        String types = str(in.get("types"), "the file types", 1000, false).toLowerCase(Locale.ROOT).replace(".", "").replaceAll("\\s+", "");
        for (String t : types.split(",")) if (!t.isEmpty() && !t.matches("[a-z0-9]{1,10}")) throw bad("File types are extensions such as pdf, png, mp4, separated by commas");
        out.put("types", types.isEmpty() ? TYPES : types);
        return out;
    }

    private Path root() {
        if (ctx.dataDir() == null) throw new OoaException("CR.UNAVAILABLE", "This server keeps no files", "Ask an administrator to give One CommandCenter a data folder.");
        return ctx.dataDir().resolve("ideas");
    }

    public List<Map<String, Object>> list(String ideaId) {
        return ctx.db().query("SELECT id, name, content_type, size_bytes AS bytes, uploaded_by, uploaded FROM idea_files WHERE idea_id = ? ORDER BY uploaded, id", ideaId);
    }

    /** The file name as kept: no folders, no control characters, at most 200 characters. */
    static String cleanName(String name) {
        String n = name == null ? "" : name.replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}\"<>|:*?]", "").trim();
        if (n.isEmpty() || n.equals(".") || n.equals("..")) throw new OoaException("CR.BAD_INPUT", "Give the file a name");
        return n.length() > 200 ? n.substring(n.length() - 200) : n;
    }

    public Map<String, Object> add(User by, String ideaId, String fileName, String contentType, byte[] content, String ip) {
        String name = cleanName(fileName);
        Map<String, Object> rules = config.map("files");
        String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        List<String> allowed = Arrays.asList(String.valueOf(rules.get("types")).split(","));
        if (!allowed.contains(ext)) throw new OoaException("CR.BAD_INPUT", "Files of type ." + ext + " cannot be added to ideas", "Allowed: " + String.join(", ", allowed) + ". An administrator can change the list in the Ideas settings.");
        long max = Math.min(((Number) rules.get("max_mb")).longValue() * 1024 * 1024, ctx.maxBody());
        if (content.length > max) throw new OoaException("CR.TOO_LARGE", "Files added to ideas are up to " + (max / 1024 / 1024) + " MB", "Add a smaller file, or a link to it in a comment.");
        if (content.length == 0) throw new OoaException("CR.BAD_INPUT", "The file is empty");
        String id = id("ifl");
        Path p = root().resolve(safe(ideaId)).resolve(id);
        try {
            Files.createDirectories(p.getParent());
            Path tmp = p.resolveSibling(id + ".part");
            Files.write(tmp, content);
            Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new OoaException("CR.IO", "Cannot save the file: " + e.getMessage(), "Check that the server's data folder has space and that the service account may write there.", true, null);
        }
        String type = contentType == null || contentType.isBlank() || contentType.length() > 100 ? "application/octet-stream" : contentType;
        ctx.db().update("INSERT INTO idea_files (id, idea_id, name, content_type, size_bytes, uploaded_by, uploaded) VALUES (?,?,?,?,?,?,?)",
                id, ideaId, name, type, (long) content.length, by.username(), now());
        ctx.audit(by.username(), "idea.file_add", "idea", ideaId, Map.of("file", id, "name", name, "bytes", content.length), "ok", ip);
        return Map.of("id", id, "name", name, "bytes", content.length);
    }

    public Map<String, Object> row(String ideaId, String fileId) {
        Map<String, Object> r = ctx.db().one("SELECT id, name, content_type, size_bytes AS bytes, uploaded_by FROM idea_files WHERE id = ? AND idea_id = ?", fileId, ideaId);
        if (r == null) throw notFound("File " + fileId);
        return r;
    }

    public byte[] read(String ideaId, String fileId) {
        row(ideaId, fileId);
        try { return Files.readAllBytes(root().resolve(safe(ideaId)).resolve(safe(fileId))); }
        catch (IOException e) { throw new OoaException("CR.NOT_FOUND", "The file is no longer on the server", "Add it again."); }
    }

    public void delete(User by, String ideaId, String fileId, String ip) {
        Map<String, Object> r = row(ideaId, fileId);
        if (!by.username().equals(r.get("uploaded_by")) && !ctx.can(by, "ideas.manage"))
            throw new OoaException("CR.FORBIDDEN", "You may delete the files you added", "Ask the automation team to remove it.");
        ctx.db().update("DELETE FROM idea_files WHERE id = ?", fileId);
        try { Files.deleteIfExists(root().resolve(safe(ideaId)).resolve(safe(fileId))); } catch (IOException ignored) { /* the row is gone; the file goes with the idea */ }
        ctx.audit(by.username(), "idea.file_delete", "idea", ideaId, Map.of("file", fileId, "name", r.get("name")), "ok", ip);
    }

    /** Removes every file of an idea (the idea was deleted). */
    public void deleteAll(String ideaId) {
        ctx.db().update("DELETE FROM idea_files WHERE idea_id = ?", ideaId);
        if (ctx.dataDir() == null) return;
        Path dir = root().resolve(safe(ideaId));
        if (!Files.isDirectory(dir)) return;
        try (var s = Files.list(dir)) { for (Path p : s.toList()) Files.deleteIfExists(p); Files.deleteIfExists(dir); }
        catch (IOException ignored) { /* left on disk; nothing points at it */ }
    }

    /** Ids are made by the server; anything else in a path is refused. */
    static String safe(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,60}")) throw notFound("File");
        return id;
    }
}
