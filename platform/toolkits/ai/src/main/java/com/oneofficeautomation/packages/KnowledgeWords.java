package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionContext;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * RU-016: the stop words the knowledge search leaves out of a question, so an unrelated question that shares only
 * "what" or "the" with a passage does not match it. The list is knowledge-stop-words.txt (English, French, German,
 * Spanish, Portuguese, Italian, Dutch); a file named by the system property ooa.knowledge.stop_words adds words.
 * That file is read once and read again when it changes.
 */
final class KnowledgeWords {
    private KnowledgeWords() {}

    static final String EXTRA_PROPERTY = "ooa.knowledge.stop_words";
    private static volatile Set<String> builtIn;
    private record Extra(Path path, long modified, Set<String> words) {}
    private static volatile Extra extra;

    static Set<String> stopWords() {
        Set<String> s = builtIn;
        if (s == null) {
            s = new HashSet<>();
            try (InputStream in = KnowledgeWords.class.getResourceAsStream("knowledge-stop-words.txt")) {
                if (in != null) add(s, new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException ignored) { }
            builtIn = s = Set.copyOf(s);
        }
        Set<String> more = extraWords();
        if (more.isEmpty()) return s;
        Set<String> all = new HashSet<>(s);
        all.addAll(more);
        return all;
    }

    /** The customer's own words, cached until the file changes; none when the property is not set or the file is missing. */
    private static Set<String> extraWords() {
        Path p = extraPath();
        if (p == null || !Files.isRegularFile(p)) return Set.of();
        try {
            long modified = Files.getLastModifiedTime(p).toMillis();
            Extra e = extra;
            if (e != null && e.path().equals(p) && e.modified() == modified) return e.words();
            Set<String> w = new HashSet<>();
            add(w, Files.readString(p, StandardCharsets.UTF_8));
            extra = new Extra(p, modified, Set.copyOf(w));
            return extra.words();
        } catch (IOException | RuntimeException e) { return Set.of(); }
    }

    private static Path extraPath() {
        String name = System.getProperty(EXTRA_PROPERTY);
        if (name == null || name.isBlank()) return null;
        try { return Path.of(name.strip()); } catch (RuntimeException e) { return Path.of("?"); }
    }

    /** A warning in the run's log when the property names a file that is not there. */
    static void warnIfMissing(ActionContext ctx) {
        Path p = extraPath();
        if (p != null && !Files.isRegularFile(p))
            ctx.warn("The extra stop-word file " + System.getProperty(EXTRA_PROPERTY) + " (system property " + EXTRA_PROPERTY + ") was not found; only the built-in stop words are used.");
    }

    static void add(Set<String> into, String text) {
        for (String line : text.split("\\R")) {
            if (line.isBlank() || line.strip().startsWith("#")) continue;
            for (String w : line.strip().toLowerCase(Locale.ROOT).split("\\s+")) if (!w.isEmpty()) into.add(w);
        }
    }

    /** The question's meaningful words; all of its words when every one is a stop word. */
    static List<String> meaningful(List<String> words) {
        Set<String> stop = stopWords();
        List<String> out = new ArrayList<>();
        for (String w : new LinkedHashSet<>(words)) if (!stop.contains(w)) out.add(w);
        return out.isEmpty() ? new ArrayList<>(new LinkedHashSet<>(words)) : out;
    }
}
