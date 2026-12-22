package com.oneofficeautomation.controlroom;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Manage review 22 Dec 2026 (CN8, SD4, SD6): the agents that name a shared thing (a shared value, an app connection, a
 * data store entity, an outside tool) in their content, so a delete or rename can list them first. The latest and the
 * production version of every agent that is not deleted are read: a cheap LIKE on the lower-cased content narrows the
 * rows, then the pattern decides.
 */
public final class AgentRefs {
    private AgentRefs() {}

    /** Most agent paths listed; the count is still exact up to this. */
    public static final int MAX = 200;

    /**
     * Paths of the agents whose latest or production content matches the pattern. The needle is a plain word that every
     * match contains (any case); characters LIKE treats specially are left out, so it only narrows the rows.
     */
    public static List<String> agentsUsing(Db db, String needle, Pattern match) {
        String like = "%" + String.join("%", needle.toLowerCase(Locale.ROOT).split("[%_\\\\\\[\\]]+")) + "%";
        Set<String> out = new TreeSet<>();
        for (Map<String, Object> r : db.query("SELECT b.path, v.content FROM bots b JOIN bot_versions v ON v.path = b.path "
                + "AND (v.version = b.latest_version OR v.version = b.production_version) WHERE b.deleted_at IS NULL AND LOWER(v.content) LIKE ?", like)) {
            if (out.size() >= MAX) break;
            if (match.matcher(String.valueOf(r.get("content"))).find()) out.add((String) r.get("path"));
        }
        return new ArrayList<>(out);
    }

    /** A pattern for $global.NAME (the name in any case, not followed by more name characters). */
    public static Pattern sharedValue(String name) {
        return Pattern.compile("(?i)\\$?global\\." + Pattern.quote(name) + "(?![A-Za-z0-9_])");
    }

    /** A pattern for a step input naming a thing: "key": "NAME" (any case for the name). */
    public static Pattern named(String key, String name) {
        return Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"(?i:" + Pattern.quote(name) + ")\"");
    }
}
