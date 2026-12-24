package com.oneofficeautomation.cli;

import com.oneofficeautomation.runner.JsonCodec;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/**
 * Snippets (Phase 2.10): named groups of steps kept in the workspace, in .ooa/snippets/<name>.json, so people who share a
 * workspace folder share them; and the few that ship with Studio (read only). A snippet is inserted like pasted steps, so
 * its ids are renewed and the variables it uses are added.
 */
final class Snippets {
    static final String FOLDER = ".ooa/snippets";
    private static final String NAME = "[" + com.oneofficeautomation.controlroom.repository.RepoNames.LETTERS + "][" + com.oneofficeautomation.controlroom.repository.RepoNames.LETTERS + " _-]{0,59}";
    private static final int MAX_BYTES = 1024 * 1024;

    private Snippets() {}

    /** The built-in snippets, then the workspace's, each with its name, description, steps and variables. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> list(Path root, JsonCodec json) throws IOException {
        List<Object> out = new ArrayList<>();
        try (InputStream in = Snippets.class.getResourceAsStream("/studio/snippets.json")) {
            if (in != null) for (Object o : (List<Object>) json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8))) {
                Map<String, Object> s = new LinkedHashMap<>((Map<String, Object>) o);
                s.put("builtIn", true);
                out.add(s);
            }
        }
        Path dir = root.resolve(FOLDER);
        if (Files.isDirectory(dir)) try (Stream<Path> files = Files.list(dir)) {
            for (Path p : files.filter(f -> f.getFileName().toString().endsWith(".json")).sorted().toList()) {
                try {
                    Map<String, Object> s = new LinkedHashMap<>((Map<String, Object>) json.parse(Files.readString(p)));
                    s.put("name", p.getFileName().toString().replaceAll("\\.json$", ""));
                    out.add(s);
                } catch (RuntimeException unreadable) { /* not a snippet: left out */ }
            }
        }
        return Map.of("snippets", out);
    }

    /** Saves a snippet; an existing one with that name is replaced only when the body says replace. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> save(Path root, JsonCodec json, Map<String, Object> b) throws IOException {
        String name = b.get("name") instanceof String given ? given.strip() : "";
        Path file = fileOf(root, name);
        if (!(b.get("steps") instanceof List<?> steps) || steps.isEmpty())
            throw new OoaException("STUDIO.BAD_REQUEST", "A snippet needs at least one step", "Select the steps to keep, then save them as a snippet.");
        if (Files.exists(file) && !Boolean.TRUE.equals(b.get("replace")))
            throw new OoaException("STUDIO.SNIPPET_EXISTS", "There is already a snippet called " + name, "Choose another name, or replace it.");
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("description", String.valueOf(b.getOrDefault("description", "")).strip());
        s.put("steps", steps);
        s.put("variables", b.get("variables") instanceof List<?> v ? v : List.of());
        String text = json.write(s, true);
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
            throw new OoaException("STUDIO.TOO_LARGE", "The snippet is larger than 1 MB", "Save fewer steps in it.");
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling("." + file.getFileName() + ".tmp");
        Files.writeString(tmp, text);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        return Map.of("saved", name);
    }

    static Map<String, Object> delete(Path root, String name) throws IOException {
        Path file = fileOf(root, name == null ? "" : name.strip());
        if (!Files.deleteIfExists(file)) throw new OoaException("STUDIO.NOT_FOUND", "No snippet called " + name, "Reload the Snippets tab; it may have been deleted.");
        return Map.of("deleted", name.strip());
    }

    /** The snippet's file: a plain name (letters, digits, spaces, _ and -) in the snippets folder, never a path. */
    private static Path fileOf(Path root, String name) {
        if (!name.matches(NAME))
            throw new OoaException("STUDIO.BAD_NAME", "Not a snippet name: " + name, "Use up to 60 letters, digits, spaces, _ or -.");
        Path dir = root.resolve(FOLDER).normalize(), file = dir.resolve(name + ".json").normalize();
        if (!file.getParent().equals(dir)) throw new OoaException("STUDIO.BAD_NAME", "Not a snippet name: " + name, "Use a plain name.");
        return file;
    }
}
