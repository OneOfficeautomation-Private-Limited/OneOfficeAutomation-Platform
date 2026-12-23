package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.repository.Folders;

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

    /**
     * The agents a person may see among those that use a thing, and how many more there are in folders they cannot see
     * (as the Toolkits page shows them): a "used by" list never names an agent of a hidden folder.
     */
    public record Seen(List<String> agents, int hidden) {
        /** {agents, hidden}, as the used-by answers carry them. */
        public Map<String, Object> toMap() { return new LinkedHashMap<>(Map.of("agents", agents, "hidden", hidden)); }

        public int total() { return agents.size() + hidden; }

        /** "a, b and 2 agents in folders you cannot see"; at most max names. */
        public String words(int max) {
            List<String> named = agents.size() > max ? agents.subList(0, max) : agents;
            String more = agents.size() > max ? " and " + (agents.size() - max) + " more" : "";
            return String.join(", ", named) + more + (hidden == 0 ? "" : (named.isEmpty() ? "" : " and ") + hiddenWords(hidden));
        }
    }

    public static String hiddenWords(int hidden) { return hiddenWords(hidden, "agent", "agents"); }

    /** "1 workflow in a folder you cannot see", "2 workflows in folders you cannot see". */
    public static String hiddenWords(int hidden, String one, String many) { return hidden + " " + (hidden == 1 ? one : many) + " in folders you cannot see"; }

    /** The visible paths, then one line that counts the others: for the list in a refusal. */
    public static List<String> lines(Seen s, String prefix, String one, String many) {
        List<String> out = new ArrayList<>();
        for (String p : s.agents()) out.add(prefix + p);
        if (s.hidden() > 0) out.add(hiddenWords(s.hidden(), one, many));
        return out;
    }

    public static Seen seen(List<String> paths, java.util.function.Predicate<String> mayView) {
        List<String> visible = paths.stream().filter(mayView).toList();
        return new Seen(visible, paths.size() - visible.size());
    }

    public static Seen seen(ControlRoom cr, ControlRoom.User by, List<String> paths) {
        Map<String, Map<String, String>> entries = cr.folders.entries();
        return seen(paths, p -> Folders.atLeast(cr.folders.accessToFolder(by.username(), by.role(), Folders.folderOf(p), entries), "view"));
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
