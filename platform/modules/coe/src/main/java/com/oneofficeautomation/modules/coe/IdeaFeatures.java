package com.oneofficeautomation.modules.coe;

import java.util.*;

import static com.oneofficeautomation.modules.coe.IdeaConfig.*;

/**
 * The switches of the Ideas page's parts (Settings > Features, extra-modular rule): each new part can be turned off on
 * its own without touching the others. All are on by default; switched off, the part's buttons are hidden and its
 * routes refuse, and the ideas themselves are unchanged.
 */
public final class IdeaFeatures {
    private IdeaFeatures() { }

    /** Every switch, in the order Settings shows them. */
    public static final List<String> NAMES = List.of("board", "comments", "attachments", "approvals", "start_building", "suggest", "report", "export");

    static Map<String, Object> defaults() {
        Map<String, Object> d = new LinkedHashMap<>();
        for (String n : NAMES) d.put(n, true);
        return d;
    }

    static Object check(Object raw) {
        Map<String, Object> in = mapOf(raw, "the features");
        Map<String, Object> out = new LinkedHashMap<>();
        for (String n : NAMES) out.put(n, bool(in.get(n), true));
        return out;
    }

    static boolean on(Map<String, Object> features, String name) { return !Boolean.FALSE.equals(features.get(name)); }
}
