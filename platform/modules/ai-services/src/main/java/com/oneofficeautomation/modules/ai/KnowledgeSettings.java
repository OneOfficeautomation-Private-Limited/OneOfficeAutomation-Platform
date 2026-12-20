package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

/**
 * A knowledge base's own settings (upgrade review 20 Dec 2026, B4, B15, B16), kept in its meta.json under "settings":
 * passage size and overlap (the indexing step's own defaults, 1,000 and 150 characters), the model connection that
 * makes embeddings (none: searched by words only), the file types that may be uploaded, the "no good match" cut-off
 * (passages under it are weak, and the model is not asked when the best is under it) and how often the base is
 * refreshed from its sources, and whether the model re-ranks the passages before answering (B26). A base saved before these existed reads the defaults, so nothing changes for it.
 */
record KnowledgeSettings(int passageSize, int overlap, String embeddingConnection, List<String> fileTypes, double minSimilarity, String refresh, boolean rerank) {
    static final List<String> DEFAULT_TYPES = List.of("txt", "md", "csv", "json", "xml", "html", "htm", "docx", "pdf");
    /** Every type the indexing step reads (the Office ones need the reader that comes with the runner). */
    static final List<String> KNOWN_TYPES = List.of("txt", "md", "markdown", "csv", "tsv", "json", "xml", "log", "html", "htm", "yaml", "yml", "docx", "pdf", "doc", "rtf", "ppt", "pptx");
    static final List<String> REFRESH = List.of("off", "daily", "weekly");
    static final double DEFAULT_MIN_SIMILARITY = 0.3;

    static KnowledgeSettings defaults() { return new KnowledgeSettings(1000, 150, "", DEFAULT_TYPES, DEFAULT_MIN_SIMILARITY, "off", false); }

    /** The settings of a base's meta.json, defaults for anything not set. */
    static KnowledgeSettings of(Map<String, Object> kb) {
        Object s = kb == null ? null : kb.get("settings");
        if (!(s instanceof Map<?, ?> m)) return defaults();
        try { return check(m); } catch (OoaException e) { return defaults(); }
    }

    /** Checks settings sent by the page: each one given replaces the default. */
    static KnowledgeSettings check(Map<?, ?> m) {
        KnowledgeSettings d = defaults();
        int size = num(m.get("passage_size"), d.passageSize), overlap = num(m.get("overlap"), d.overlap);
        if (size < 200 || size > 8000) throw new OoaException("CR.BAD_INPUT", "Passage size is between 200 and 8,000 characters");
        if (overlap < 0 || overlap > 2000 || overlap >= size) throw new OoaException("CR.BAD_INPUT", "Overlap is between 0 and 2,000 characters, and smaller than the passage size");
        String emb = m.get("embedding_connection") == null ? "" : String.valueOf(m.get("embedding_connection")).strip();
        if (emb.length() > 60) throw new OoaException("CR.BAD_INPUT", "The embedding connection is the name of a model connection");
        List<String> types = new ArrayList<>();
        if (m.get("file_types") instanceof List<?> l) {
            for (Object o : l) {
                String t = String.valueOf(o).strip().toLowerCase(Locale.ROOT).replaceFirst("^\\.", "");
                if (t.isEmpty() || types.contains(t)) continue;
                if (!KNOWN_TYPES.contains(t)) throw new OoaException("CR.BAD_INPUT", "Files of type ." + t + " cannot be indexed", "Choose from " + String.join(", ", KNOWN_TYPES) + ".");
                types.add(t);
            }
        } else types.addAll(d.fileTypes);
        if (types.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Choose at least one file type");
        double min = m.get("min_similarity") instanceof Number n ? n.doubleValue() : m.get("min_similarity") == null ? d.minSimilarity : Double.NaN;
        if (!(min >= 0 && min <= 1)) throw new OoaException("CR.BAD_INPUT", "The no good match cut-off is between 0 and 1");
        String refresh = m.get("refresh") == null ? d.refresh : String.valueOf(m.get("refresh"));
        if (!REFRESH.contains(refresh)) throw new OoaException("CR.BAD_INPUT", "Refresh is off, daily or weekly");
        if (m.get("rerank") != null && !(m.get("rerank") instanceof Boolean)) throw new OoaException("CR.BAD_INPUT", "Re-rank is true or false");
        return new KnowledgeSettings(size, overlap, emb, List.copyOf(types), min, refresh, Boolean.TRUE.equals(m.get("rerank")));
    }

    private static int num(Object v, int d) {
        if (v == null) return d;
        if (v instanceof Number n) return n.intValue();
        throw new OoaException("CR.BAD_INPUT", "Passage size and overlap are numbers");
    }

    Map<String, Object> toMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("passage_size", passageSize); out.put("overlap", overlap); out.put("embedding_connection", embeddingConnection);
        out.put("file_types", fileTypes); out.put("min_similarity", minSimilarity); out.put("refresh", refresh); out.put("rerank", rerank);
        return out;
    }
}
