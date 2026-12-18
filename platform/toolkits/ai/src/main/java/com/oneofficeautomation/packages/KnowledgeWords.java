package com.oneofficeautomation.packages;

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
 */
final class KnowledgeWords {
    private KnowledgeWords() {}

    static final String EXTRA_PROPERTY = "ooa.knowledge.stop_words";
    private static volatile Set<String> builtIn;

    static Set<String> stopWords() {
        Set<String> s = builtIn;
        if (s == null) {
            s = new HashSet<>();
            try (InputStream in = KnowledgeWords.class.getResourceAsStream("knowledge-stop-words.txt")) {
                if (in != null) add(s, new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException ignored) { }
            builtIn = s = Set.copyOf(s);
        }
        String extra = System.getProperty(EXTRA_PROPERTY);
        if (extra == null || extra.isBlank()) return s;
        Set<String> all = new HashSet<>(s);
        try { add(all, Files.readString(Path.of(extra.strip()), StandardCharsets.UTF_8)); } catch (IOException | RuntimeException ignored) { }
        return all;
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
