package com.oneofficeautomation.packages;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * RU-014: the comparisons a Query records filter takes. The symbols (=, !=, >, ...) are what the store reads; the words the
 * step's hint and error text use (equals, not_equals, greater_than ...) and their short forms (eq, ne, gt ...) are turned
 * into those symbols before the filters leave the runner, so the local store and One CommandCenter read the same thing.
 */
final class DataFilterOps {
    private DataFilterOps() {}

    static final String ACCEPTED = "=, !=, >, >=, <, <=, contains, starts_with, empty or not_empty "
            + "(or the words equals, not_equals, greater_than, greater_or_equal, less_than, less_or_equal)";

    /** The symbol for a comparison word; anything not known is returned as given, so the store names it in its error. */
    static String normalize(String op) {
        if (op == null) return "=";
        String o = op.trim().toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        return switch (o) {
            case "=", "==", "eq", "equal", "equals", "is" -> "=";
            case "!=", "<>", "ne", "neq", "not_equal", "not_equals", "is_not" -> "!=";
            case ">", "gt", "greater", "greater_than" -> ">";
            case ">=", "ge", "gte", "greater_or_equal", "greater_than_or_equal", "greater_than_or_equals" -> ">=";
            case "<", "lt", "less", "less_than" -> "<";
            case "<=", "le", "lte", "less_or_equal", "less_than_or_equal", "less_than_or_equals" -> "<=";
            case "contains", "includes" -> "contains";
            case "starts_with", "startswith", "begins_with" -> "starts_with";
            case "empty", "is_empty" -> "empty";
            case "not_empty", "is_not_empty" -> "not_empty";
            default -> op.trim();
        };
    }

    /** A copy of the filters with each op as a symbol; entries that are not dictionaries are kept as they are. */
    @SuppressWarnings("unchecked")
    static List<Object> normalize(List<Object> filters) {
        if (filters == null) return List.of();
        List<Object> out = new ArrayList<>(filters.size());
        for (Object f : filters) {
            if (f instanceof Map<?, ?> m && m.containsKey("op")) {
                Map<String, Object> c = new LinkedHashMap<>((Map<String, Object>) m);
                c.put("op", normalize(m.get("op") == null ? null : String.valueOf(m.get("op"))));
                out.add(c);
            } else out.add(f);
        }
        return out;
    }
}
