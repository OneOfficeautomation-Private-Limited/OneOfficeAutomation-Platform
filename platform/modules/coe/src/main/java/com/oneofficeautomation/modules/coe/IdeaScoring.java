package com.oneofficeautomation.modules.coe;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

import static com.oneofficeautomation.modules.coe.IdeaConfig.*;

/**
 * How an idea's score (0-100) is worked out (C5/C17, X2): questions marked 1 to 5, each with its weight and a short
 * help for what a 1 and a 5 look like; the three parts of the score and their weights (how automatable, the benefit,
 * how easy it is to build); how the hours saved count (a log scale or a straight line, full marks at a number of hours);
 * and the complexity levels with the ease each gives. Kept in Settings; the default is the formula used before
 * 20 Dec 2026 and gives every idea the same score it had (IdeasTest checks that).
 * <p>
 * score = (P x wP + B x wB + E x wE) / (wP + wB + wE), where P is the weighted mean of the "automatable" questions
 * (mark / 5 x 100), B the hours saved on the chosen scale, mixed with any "benefit" questions marked, and E the ease of
 * the complexity chosen (medium when none). Without a mark for every "automatable" question there is no score.
 */
public final class IdeaScoring {
    /** The columns the three default questions are kept in (ideas made before settings existed). */
    static final Map<String, String> COLUMNS = Map.of("rules", "rules_score", "structured", "structured_score", "stable", "stable_score");

    public IdeaScoring(IdeaConfig config) { this.config = config; config.part("scoring", defaults(), IdeaScoring::check); }
    private final IdeaConfig config;

    static Map<String, Object> question(String key, String name, String help1, String help5, int weight, String part) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("key", key); q.put("name", name); q.put("help_1", help1); q.put("help_5", help5); q.put("weight", weight); q.put("part", part);
        return q;
    }

    static Map<String, Object> level(String key, String name, int ease) {
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("key", key); l.put("name", name); l.put("ease", ease);
        return l;
    }

    /** Today's formula: three equal questions (half), hours on a log scale full at 10,000 a year (three tenths), ease (a fifth). */
    static Map<String, Object> defaults() {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("questions", List.of(
                question("rules", "Rule-based", "Most steps need a person's judgement", "Clear rules, no judgement", 1, "automatable"),
                question("structured", "Structured inputs", "Scans, handwriting or free text", "Digital forms and fields", 1, "automatable"),
                question("stable", "Stable", "The process or its screens change often", "The process and its screens rarely change", 1, "automatable")));
        d.put("weight_automatable", 50);
        d.put("weight_benefit", 30);
        d.put("weight_ease", 20);
        d.put("hours_scale", "log");
        d.put("hours_full", 10000);
        d.put("hours_weight", 1);
        d.put("complexity", List.of(level("low", "Low", 100), level("medium", "Medium", 60), level("high", "High", 25)));
        d.put("complexity_default", "medium");
        return d;
    }

    static Object check(Object raw) {
        Map<String, Object> in = mapOf(raw, "the scoring");
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> qs = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        int automatable = 0;
        for (Object o : listOf(in.get("questions"), "the questions", 20)) {
            Map<String, Object> m = mapOf(o, "a question");
            String name = str(m.get("name"), "each question a name", 80, true);
            String key = str(m.get("key"), "the question key", 30, false);
            if (key.isEmpty()) key = keyOf(name, 30);
            if (!key.matches("[a-z0-9_]{1,30}")) throw bad("A question key is lower-case letters, digits and _");
            if (!keys.add(key)) throw bad("Two questions have the key " + key);
            String part = str(m.get("part"), "the part", 20, false);
            if (part.isEmpty()) part = "automatable";
            if (!part.equals("automatable") && !part.equals("benefit")) throw bad("A question counts towards automatable or benefit");
            if (part.equals("automatable")) automatable++;
            qs.add(question(key, name, str(m.get("help_1"), "the help for 1", 200, false), str(m.get("help_5"), "the help for 5", 200, false),
                    intIn(m.get("weight"), "a question's weight", 1, 100, false) == null ? 1 : intIn(m.get("weight"), "a question's weight", 1, 100, false), part));
        }
        if (automatable == 0) throw bad("Keep at least one question about how automatable the process is");
        out.put("questions", qs);
        int wa = weight(in, "weight_automatable", 50), wb = weight(in, "weight_benefit", 30), we = weight(in, "weight_ease", 20);
        if (wa + wb + we == 0) throw bad("Give at least one part of the score a weight");
        out.put("weight_automatable", wa); out.put("weight_benefit", wb); out.put("weight_ease", we);
        String scale = str(in.get("hours_scale"), "how hours count", 10, false);
        if (scale.isEmpty()) scale = "log";
        if (!scale.equals("log") && !scale.equals("linear")) throw bad("Hours count on a log scale or a straight line");
        out.put("hours_scale", scale);
        Integer full = intIn(in.get("hours_full"), "the hours for full marks", 10, 10_000_000, false);
        out.put("hours_full", full == null ? 10000 : full);
        Integer hw = intIn(in.get("hours_weight"), "the weight of hours in the benefit", 0, 100, false);
        out.put("hours_weight", hw == null ? 1 : hw);
        List<Map<String, Object>> levels = new ArrayList<>();
        Set<String> lk = new HashSet<>();
        for (Object o : listOf(in.get("complexity"), "the complexity levels", 10)) {
            Map<String, Object> m = mapOf(o, "a complexity level");
            String name = str(m.get("name"), "each complexity level a name", 40, true);
            String key = str(m.get("key"), "the level key", 10, false);
            if (key.isEmpty()) key = keyOf(name, 10);
            if (!key.matches("[a-z0-9_]{1,10}")) throw bad("A complexity key is lower-case letters, digits and _ (up to 10)");
            if (!lk.add(key)) throw bad("Two complexity levels have the key " + key);
            levels.add(level(key, name, intIn(m.get("ease"), "the ease of " + name, 0, 100, true)));
        }
        if (levels.isEmpty()) throw bad("Keep at least one complexity level");
        out.put("complexity", levels);
        String dflt = str(in.get("complexity_default"), "the complexity when none is chosen", 10, false);
        out.put("complexity_default", lk.contains(dflt) ? dflt : levels.get(levels.size() > 1 ? 1 : 0).get("key"));
        return out;
    }

    private static int weight(Map<String, Object> in, String k, int dflt) {
        Integer v = intIn(in.get(k), "a part's weight", 0, 100, false);
        return v == null ? dflt : v;
    }

    public Map<String, Object> rules() { return config.map("scoring"); }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> questions() { return (List<Map<String, Object>>) rules().get("questions"); }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> levels() { return (List<Map<String, Object>>) rules().get("complexity"); }

    public boolean hasLevel(String key) {
        for (Map<String, Object> l : levels()) if (l.get("key").equals(key)) return true;
        return false;
    }

    /** The score with its parts explained ({score, parts: [{part, value, weight}], missing}). */
    public Map<String, Object> explain(Map<String, Integer> marks, String complexity, double hoursYear) { return explain(rules(), marks, complexity, hoursYear); }

    @SuppressWarnings("unchecked")
    static Map<String, Object> explain(Map<String, Object> rules, Map<String, Integer> marks, String complexity, double hoursYear) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> qs = (List<Map<String, Object>>) rules.get("questions");
        // how automatable: the weighted mean of its questions; every one must be marked
        long sum = 0, weights = 0, bSum = 0, bWeights = 0;
        List<String> missing = new ArrayList<>();
        for (Map<String, Object> q : qs) {
            int w = ((Number) q.get("weight")).intValue();
            Integer m = marks.get((String) q.get("key"));
            if ("benefit".equals(q.get("part"))) { if (m != null) { bSum += (long) w * m; bWeights += w; } }
            else if (m == null) missing.add((String) q.get("name"));
            else { sum += (long) w * m; weights += w; }
        }
        double full = ((Number) rules.get("hours_full")).doubleValue();
        double hours = "linear".equals(rules.get("hours_scale")) ? Math.min(100, hoursYear / full * 100)
                : Math.min(100, (100.0 / Math.log10(full)) * Math.log10(1 + hoursYear));
        int hw = ((Number) rules.getOrDefault("hours_weight", 1)).intValue();
        double benefit = bWeights == 0 ? hours : (hours * hw + bSum / 5.0 * 100) / (hw + bWeights);
        String level = complexity == null || complexity.isBlank() ? String.valueOf(rules.get("complexity_default")) : complexity;
        int ease = 60;
        String levelName = level;
        for (Map<String, Object> l : (List<Map<String, Object>>) rules.get("complexity"))
            if (l.get("key").equals(level)) { ease = ((Number) l.get("ease")).intValue(); levelName = String.valueOf(l.get("name")); }
        int wa = ((Number) rules.get("weight_automatable")).intValue(), wb = ((Number) rules.get("weight_benefit")).intValue(), we = ((Number) rules.get("weight_ease")).intValue();
        double total = wa + wb + we;
        List<Map<String, Object>> parts = new ArrayList<>();
        Double potential = missing.isEmpty() && weights > 0 ? sum / (weights * 5.0) * 100 : null;
        parts.add(part("automatable", potential, wa / total));
        parts.add(part("benefit", benefit, wb / total));
        parts.add(part("ease", (double) ease, we / total));
        out.put("parts", parts);
        out.put("hours_year", Math.round(hoursYear));
        out.put("complexity", levelName);
        out.put("missing", missing);
        out.put("score", potential == null ? null : (int) Math.round(wa / total * potential + wb / total * benefit + we / total * ease));
        return out;
    }

    private static Map<String, Object> part(String name, Double value, double weight) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("part", name);
        p.put("value", value == null ? null : BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP).doubleValue());
        p.put("weight", BigDecimal.valueOf(weight * 100).setScale(1, RoundingMode.HALF_UP).doubleValue());
        return p;
    }

    /** The score alone. */
    public static Integer score(Map<String, Object> rules, Map<String, Integer> marks, String complexity, double hoursYear) {
        return (Integer) explain(rules, marks, complexity, hoursYear).get("score");
    }
}
