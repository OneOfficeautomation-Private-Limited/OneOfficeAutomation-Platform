package com.oneofficeautomation.runner;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * RU-013: command inputs whose text is a formula (Calculate, Set Yes/No). Typed as text, a formula is worked out as an
 * expression with the run's variables, so $a * $b works as $a$ * $b$ does, the same as in a condition. Studio saves
 * these fields as {"expr": ...} already; a text with ${...} in it keeps being filled in as text first, as before.
 */
final class FormulaInputs {
    private FormulaInputs() {}

    private static final Map<String, Set<String>> INPUTS = Map.of(
            "ooa.number/calculate", Set.of("formula"),
            "ooa.boolean/set", Set.of("formula"));

    /** The step's arguments with each formula text written as {"expr": text}; the same map when there is none. */
    static Map<String, Object> asExpressions(String action, Map<String, Object> args) {
        Set<String> names = INPUTS.get(action);
        if (names == null || args == null) return args;
        Map<String, Object> out = null;
        for (String n : names)
            if (args.get(n) instanceof String s && !s.isBlank() && s.indexOf('$') >= 0 && !s.contains("${")) {
                if (out == null) out = new LinkedHashMap<>(args);
                out.put(n, Map.of("expr", s));
            }
        return out == null ? args : out;
    }
}
