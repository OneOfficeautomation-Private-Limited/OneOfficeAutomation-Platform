package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.sdk.OoaException;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import static com.oneofficeautomation.modules.lowcode.FieldTypes.bad;
import static com.oneofficeautomation.modules.lowcode.FieldTypes.str;

/**
 * A field's own checks (upgrade A9, 20 Dec 2026), the same in the browser and, again, on the server when a button is
 * pressed: a default value, min and max (numbers, amounts, dates), length, a pattern with its own message, and simple
 * conditions that show the field or make it required ({field, op, value}; op =, !=, empty, not_empty). A field that a
 * condition hides is left out; calculated and read-only fields are worked out here, never taken from the browser.
 */
final class FieldRules {
    private FieldRules() { }

    static final List<String> OPS = List.of("=", "!=", "empty", "not_empty");

    /** Checks a field's rules at save. */
    @SuppressWarnings("unchecked")
    static void checkDefinition(Map<String, Object> f, Set<String> pageFields) {
        String n = str(f.get("name"));
        for (String k : List.of("show_when", "required_when")) {
            if (f.get(k) == null) continue;
            if (!(f.get(k) instanceof Map<?, ?> c) || !pageFields.contains(str(c.get("field"))) || !OPS.contains(str(((Map<String, Object>) c).getOrDefault("op", "="))))
                throw new OoaException("CR.BAD_INPUT", "The condition of the field " + n + " names a field of its page and one of " + String.join(", ", OPS));
            if (str(c.get("field")).equals(n)) throw new OoaException("CR.BAD_INPUT", "The field " + n + " cannot depend on itself");
        }
        String p = str(f.get("pattern"));
        if (!p.isEmpty()) {
            if (p.length() > 200) throw new OoaException("CR.BAD_INPUT", "The pattern of the field " + n + " is up to 200 characters");
            try { Pattern.compile(p); } catch (PatternSyntaxException e) { throw new OoaException("CR.BAD_INPUT", "The pattern of the field " + n + " is not a valid pattern: " + e.getDescription()); }
        }
        for (String k : List.of("min_length", "max_length"))
            if (f.get(k) != null && !(f.get(k) instanceof Number x && x.intValue() >= 0 && x.intValue() <= 10_000))
                throw new OoaException("CR.BAD_INPUT", "The length limits of the field " + n + " are whole numbers from 0 to 10,000");
        for (String k : List.of("min", "max")) {
            Object v = f.get(k);
            if (v == null || str(v).isEmpty()) continue;
            if (!str(v).matches("-?\\d+(\\.\\d+)?|\\d{4}-\\d{2}-\\d{2}")) throw new OoaException("CR.BAD_INPUT", "The " + k + " of the field " + n + " is a number or a date (yyyy-MM-dd)");
        }
        if (f.get("decimals") != null && !(f.get("decimals") instanceof Number d && d.intValue() >= 0 && d.intValue() <= 6))
            throw new OoaException("CR.BAD_INPUT", "The decimals of the field " + n + " are from 0 to 6");
    }

    /** Whether a condition holds for the values. */
    @SuppressWarnings("unchecked")
    static boolean holds(Object cond, Map<String, Object> values) {
        if (!(cond instanceof Map<?, ?> c)) return true;
        Object have = values.get(str(c.get("field")));
        boolean empty = have == null || str(have).isEmpty() || (have instanceof List<?> l && l.isEmpty()) || Boolean.FALSE.equals(have);
        String want = str(c.get("value"));
        return switch (str(((Map<String, Object>) c).getOrDefault("op", "="))) {
            case "empty" -> empty;
            case "not_empty" -> !empty;
            case "!=" -> !str(have).equalsIgnoreCase(want);
            default -> str(have).equalsIgnoreCase(want);
        };
    }

    /**
     * The values of a page's fields, checked: each by its type and rules; required ones the button uses must be there.
     * Only the page's own fields are kept.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> check(AppRegistry reg, List<Object> components, Map<String, Object> sent, Set<String> used) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> calculated = new ArrayList<>();
        for (Object o : components) {
            Map<String, Object> f = (Map<String, Object>) o;
            if (!"input".equals(f.get("kind"))) continue;
            String n = str(f.get("name")), type = f.get("type") == null ? "text" : str(f.get("type"));
            AppFieldType t = reg.fieldType(type);
            if (!holds(f.get("show_when"), sent)) continue;
            if (type.equals("calculated")) { calculated.add(f); continue; }
            Object raw = t.filledByServer() ? f.get("default") : sent.get(n);
            if (empty(raw) && f.get("default") != null && type.equals("hidden")) raw = f.get("default");
            if (empty(raw)) {
                boolean required = Boolean.TRUE.equals(f.get("required")) || (f.get("required_when") != null && holds(f.get("required_when"), sent));
                if (required && used.contains(n)) throw bad(f, "is required");
                continue;
            }
            Object v = t.value(f, raw);
            rules(f, v);
            out.put(n, v);
        }
        for (Map<String, Object> f : calculated) {
            BigDecimal v = Calc.eval(str(f.get("formula")), out);
            if (v != null) out.put(str(f.get("name")), f.get("decimals") instanceof Number d ? v.setScale(d.intValue(), java.math.RoundingMode.HALF_UP) : v.stripTrailingZeros());
        }
        return out;
    }

    static boolean empty(Object v) { return v == null || (v instanceof String s && s.isBlank()) || (v instanceof List<?> l && l.isEmpty()); }

    private static void rules(Map<String, Object> f, Object v) {
        if (v instanceof BigDecimal n) {
            if (num(f.get("min")) != null && n.compareTo(num(f.get("min"))) < 0) throw bad(f, "is at least " + str(f.get("min")));
            if (num(f.get("max")) != null && n.compareTo(num(f.get("max"))) > 0) throw bad(f, "is at most " + str(f.get("max")));
            return;
        }
        if (!(v instanceof String s)) return;
        if ("date".equals(f.get("type"))) {
            if (!str(f.get("min")).isEmpty() && s.compareTo(str(f.get("min"))) < 0) throw bad(f, "is on or after " + str(f.get("min")));
            if (!str(f.get("max")).isEmpty() && s.compareTo(str(f.get("max"))) > 0) throw bad(f, "is on or before " + str(f.get("max")));
            return;
        }
        if (f.get("min_length") instanceof Number a && s.length() < a.intValue()) throw bad(f, "has at least " + a.intValue() + " characters");
        if (f.get("max_length") instanceof Number b && s.length() > b.intValue()) throw bad(f, "has at most " + b.intValue() + " characters");
        String p = str(f.get("pattern"));
        if (!p.isEmpty()) {
            boolean ok;
            try { ok = Pattern.compile(p).matcher(new Limited(s)).matches(); }
            catch (Limited.TooLong e) { ok = false; }
            if (!ok) throw bad(f, str(f.get("pattern_message")).isEmpty() ? "is not in the expected form" : str(f.get("pattern_message")));
        }
    }

    private static BigDecimal num(Object o) {
        try { return o == null || str(o).isEmpty() || str(o).contains("-") && str(o).length() == 10 ? null : new BigDecimal(str(o)); } catch (NumberFormatException e) { return null; }
    }

    /** Text that a pattern may read only so often, so a maker's pattern can never keep the server busy. */
    private record Limited(String s, int[] reads) implements CharSequence {
        static final class TooLong extends RuntimeException { TooLong() { super(null, null, false, false); } }
        Limited(String s) { this(s, new int[1]); }
        public int length() { return s.length(); }
        public char charAt(int i) { if (++reads[0] > 200_000) throw new TooLong(); return s.charAt(i); }
        public CharSequence subSequence(int a, int b) { return new Limited(s.substring(a, b), reads); }
        @Override public String toString() { return s; }
    }
}
