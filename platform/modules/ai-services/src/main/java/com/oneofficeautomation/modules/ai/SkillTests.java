package com.oneofficeautomation.modules.ai;

import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import static com.oneofficeautomation.controlroom.module.ModuleContext.id;
import static com.oneofficeautomation.controlroom.module.ModuleContext.now;

/**
 * A Prompt Skill's test set (upgrade review 20 Dec 2026, B7): sample inputs with the answer expected, kept per skill in
 * ai_skill_tests, so a skill is checked after a change or a model switch. Each case has a check: the answer equals a
 * value, contains it, matches a pattern, or a JSON field of the answer equals a value. Runs (on the saved version or on
 * the draft being edited) are kept in ai_skill_test_runs with the version they ran on; a draft's run is given the
 * version it is saved as.
 */
final class SkillTests {
    static final List<String> CHECKS = List.of("equals", "contains", "matches", "json_field", "ai_check");
    static final int MAX_CASES = 50;
    private final Db db;

    SkillTests(Db db) { this.db = db; }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> cases(String skill) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id, name, inputs, check_kind, expected, json_field FROM ai_skill_tests WHERE skill = ? ORDER BY seq", skill)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id")); m.put("name", r.get("name") == null ? "" : r.get("name"));
            m.put("inputs", r.get("inputs") == null ? Map.of() : JsonLite.parse(String.valueOf(r.get("inputs"))));
            m.put("check", r.get("check_kind")); m.put("expected", r.get("expected") == null ? "" : r.get("expected"));
            m.put("field", r.get("json_field") == null ? "" : r.get("json_field"));
            out.add(m);
        }
        return out;
    }

    /** Replaces the skill's test set with the cases given (checked first). */
    List<Map<String, Object>> replace(String skill, Object value) {
        if (!(value instanceof List<?> l)) throw new OoaException("CR.BAD_INPUT", "Give the tests as a list");
        if (l.size() > MAX_CASES) throw new OoaException("CR.BAD_INPUT", "A skill has up to " + MAX_CASES + " tests");
        List<Object[]> rows = new ArrayList<>();
        int seq = 0;
        for (Object o : l) {
            if (!(o instanceof Map<?, ?> m)) throw new OoaException("CR.BAD_INPUT", "Each test is {name, inputs, check, expected, field}");
            String check = m.get("check") == null ? "contains" : String.valueOf(m.get("check"));
            if (!CHECKS.contains(check)) throw new OoaException("CR.BAD_INPUT", "A test's check is equals, contains, matches, json_field or ai_check");
            String name = m.get("name") == null ? "" : String.valueOf(m.get("name")).strip();
            String expected = m.get("expected") == null ? "" : String.valueOf(m.get("expected"));
            String field = m.get("field") == null ? "" : String.valueOf(m.get("field")).strip();
            if (name.length() > 200 || expected.length() > 4000 || field.length() > 200) throw new OoaException("CR.BAD_INPUT", "A test's name and field are up to 200 characters, its expected value up to 4,000");
            if (check.equals("ai_check") && expected.isBlank()) throw new OoaException("CR.BAD_INPUT", "Test " + (seq + 1) + ": say what a good answer does, for the AI check to mark it by");
            if (check.equals("json_field") && field.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Test " + (seq + 1) + ": say which JSON field to check");
            if (check.equals("matches")) try { Pattern.compile(expected); } catch (PatternSyntaxException e) { throw new OoaException("CR.BAD_INPUT", "Test " + (seq + 1) + ": the pattern is not valid: " + e.getDescription()); }
            Object in = m.get("inputs") == null ? Map.of() : m.get("inputs");
            if (!(in instanceof Map)) throw new OoaException("CR.BAD_INPUT", "A test's inputs are {name: value}");
            String inputs = JsonLite.write(in);
            if (inputs.length() > 20000) throw new OoaException("CR.BAD_INPUT", "A test's inputs are up to 20,000 characters");
            rows.add(new Object[]{id("skt"), skill, seq++, name, inputs, check, expected, field.isEmpty() ? null : field});
        }
        db.tx(() -> {
            db.update("DELETE FROM ai_skill_tests WHERE skill = ?", skill);
            for (Object[] r : rows) db.update("INSERT INTO ai_skill_tests (id, skill, seq, name, inputs, check_kind, expected, json_field) VALUES (?,?,?,?,?,?,?,?)", r);
            return null;
        });
        return cases(skill);
    }

    /** Whether an answer passes a case, and why not: {passed, reason}. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> judge(Map<String, Object> c, String text, Object json) {
        String check = String.valueOf(c.get("check")), expected = String.valueOf(c.getOrDefault("expected", ""));
        String answer = text == null ? "" : text.strip();
        boolean ok;
        String why;
        switch (check) {
            case "equals" -> { ok = answer.equals(expected.strip()); why = "The answer is not exactly the expected value"; }
            case "matches" -> {
                boolean found;
                try { found = Pattern.compile(expected, Pattern.DOTALL).matcher(new Timed(answer, 2_000)).find(); why = "The answer does not match the pattern"; }
                catch (IllegalStateException slow) { found = false; why = "The pattern took too long to check: make it simpler"; }
                ok = found;
            }
            case "json_field" -> {
                Object j = json;
                if (j == null) try { j = JsonLite.parse(answer); } catch (RuntimeException e) { j = null; }
                Object v = j;
                for (String part : String.valueOf(c.get("field")).split("\\.")) v = v instanceof Map<?, ?> m ? m.get(part) : null;
                String got = v == null ? null : v instanceof String s ? s : JsonLite.write(v);
                ok = got != null && got.strip().equals(expected.strip());
                why = got == null ? "The answer has no field " + c.get("field") : "The field " + c.get("field") + " is " + cut(got);
            }
            default -> { ok = answer.toLowerCase(Locale.ROOT).contains(expected.strip().toLowerCase(Locale.ROOT)); why = "The answer does not contain the expected value"; }
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("passed", ok);
        r.put("reason", ok ? "" : why);
        return r;
    }

    /** The answer for a pattern a person typed: the check stops after a time limit, so a pattern that backtracks forever cannot hold the server. */
    private record Timed(CharSequence s, long end) implements CharSequence {
        Timed(CharSequence s, int millis) { this(s, System.nanoTime() + millis * 1_000_000L); }
        public char charAt(int i) { if (System.nanoTime() > end) throw new IllegalStateException("pattern timeout"); return s.charAt(i); }
        public int length() { return s.length(); }
        public CharSequence subSequence(int a, int b) { return new Timed(s.subSequence(a, b), end); }
        @Override public String toString() { return s.toString(); }
    }

    private static String cut(String s) { return s.length() > 120 ? s.substring(0, 120) + "…" : s; }

    /** Keeps a run's results: the version it ran on (null for a draft), who ran it, with which connection, and each case's outcome. */
    Map<String, Object> keep(String skill, Integer version, String by, String connection, List<Map<String, Object>> results) {
        int passed = 0;
        for (Map<String, Object> r : results) if (Boolean.TRUE.equals(r.get("passed"))) passed++;
        String id = id("skr");
        String json = JsonLite.write(results);
        if (json.length() > 100_000) json = JsonLite.write(results.stream().map(r -> { Map<String, Object> m = new LinkedHashMap<>(r); m.remove("answer"); return (Object) m; }).toList());
        db.update("INSERT INTO ai_skill_test_runs (id, skill, version, ts, run_by, connection, passed, failed, results) VALUES (?,?,?,?,?,?,?,?,?)",
            id, skill, version, now(), by, connection, passed, results.size() - passed, json);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id); out.put("version", version); out.put("passed", passed); out.put("failed", results.size() - passed); out.put("results", results);
        return out;
    }

    /** Gives a draft's run the version it was saved as (only the person's own run, of this skill, not yet given one). */
    void attach(String skill, String runId, int version, String by) {
        if (runId == null || runId.isBlank()) return;
        db.update("UPDATE ai_skill_test_runs SET version = ? WHERE id = ? AND skill = ? AND version IS NULL AND run_by = ?", version, runId, skill, by);
    }

    /** The latest runs, newest first: {id, version, ts, run_by, connection, passed, failed}. */
    List<Map<String, Object>> runs(String skill, int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT id, version, ts, run_by, connection, passed, failed FROM ai_skill_test_runs WHERE skill = ? ORDER BY ts DESC", skill)) {
            out.add(r);
            if (out.size() >= limit) break;
        }
        return out;
    }

    /** One run with its results. */
    Map<String, Object> run(String skill, String id) {
        Map<String, Object> r = db.one("SELECT id, version, ts, run_by, connection, passed, failed, results FROM ai_skill_test_runs WHERE skill = ? AND id = ?", skill, id);
        if (r == null) throw com.oneofficeautomation.controlroom.module.ModuleContext.notFound("Test run " + id);
        Map<String, Object> out = new LinkedHashMap<>(r);
        out.put("results", JsonLite.parse(String.valueOf(r.get("results"))));
        return out;
    }

    /** The latest run of every skill (for the list's Last test result column): by skill name. */
    Map<String, Map<String, Object>> latestBySkill() {
        Map<String, Map<String, Object>> out = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT skill, version, ts, passed, failed FROM ai_skill_test_runs ORDER BY ts DESC"))
            out.putIfAbsent(String.valueOf(r.get("skill")), r);
        return out;
    }

    /** The latest run on each version of one skill: by version. */
    Map<Integer, Map<String, Object>> latestByVersion(String skill) {
        Map<Integer, Map<String, Object>> out = new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT version, ts, passed, failed FROM ai_skill_test_runs WHERE skill = ? AND version IS NOT NULL ORDER BY ts DESC", skill))
            out.putIfAbsent(((Number) r.get("version")).intValue(), r);
        return out;
    }

    void delete(String skill) {
        db.update("DELETE FROM ai_skill_tests WHERE skill = ?", skill);
        db.update("DELETE FROM ai_skill_test_runs WHERE skill = ?", skill);
    }
}
