package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;
import java.util.function.Function;

/**
 * Manage review PL6 (22 Dec 2026): the Licenses page's Allocation list of people, searched, filtered, sorted and paged on
 * the server (it read every user, at most 1000, and left out disabled holders), and seats given or taken back for many
 * people at once. Every person is listed with the person seats they hold, disabled ones too (a disabled holder still
 * takes a seat); seats held under a user name no longer in the user list are listed as well, so they can be taken back.
 * Each seat change goes through Licensing.assign, so seat limits, permission and audit are as for one change.
 */
final class LicenseAllocation {
    /** At most this many people in one bulk change. */
    static final int MAX_BULK = 500;
    private static final Map<String, Function<Map<String, Object>, Comparable<?>>> SORT = Map.of(
        "name", p -> String.valueOf(p.get("name")).toLowerCase(Locale.ROOT),
        "username", p -> String.valueOf(p.get("username")).toLowerCase(Locale.ROOT),
        "seats", p -> ((List<?>) p.get("seats")).size(),
        "state", p -> String.valueOf(p.get("state")));

    private final ControlRoom cr;

    LicenseAllocation(ControlRoom cr) { this.cr = cr; }

    private void mayAllocate(User by, String what) {
        if (!cr.can(by, "users.manage") && !Licensing.isAdmin(cr, by)) throw cr.denied(what);
    }

    /**
     * One page of people with their person seats. Filters: q (user name or display name), seat (a licence type: holds it;
     * "none": holds no person seat; "any": holds one), state (enabled, disabled, missing; comma lists), sort (a SORT key,
     * "-" first for the reverse), offset and limit. Returns the page, the total that match, all people, and how many
     * disabled or missing ones hold seats.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    Map<String, Object> page(User by, Map<String, String> q) {
        mayAllocate(by, "see license assignments");
        Map<String, List<String>> held = new HashMap<>();
        for (Map<String, Object> a : cr.db.query("SELECT principal, license_type FROM license_assignments WHERE principal_type = 'user' ORDER BY license_type"))
            held.computeIfAbsent(String.valueOf(a.get("principal")), k -> new ArrayList<>()).add(String.valueOf(a.get("license_type")));
        List<Map<String, Object>> all = new ArrayList<>();
        Set<String> known = new HashSet<>();
        for (Map<String, Object> u : cr.db.query("SELECT username, display_name, enabled FROM users ORDER BY username")) {
            String name = String.valueOf(u.get("username"));
            known.add(name);
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("username", name);
            p.put("name", u.get("display_name") == null || String.valueOf(u.get("display_name")).isBlank() ? name : u.get("display_name"));
            p.put("state", Boolean.TRUE.equals(u.get("enabled")) ? "enabled" : "disabled");
            p.put("seats", held.getOrDefault(name, List.of()));
            all.add(p);
        }
        // a seat held under a name that is no longer a user here (deleted, or renamed in the directory)
        for (Map.Entry<String, List<String>> e : held.entrySet()) if (!known.contains(e.getKey())) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("username", e.getKey()); p.put("name", e.getKey()); p.put("state", "missing"); p.put("seats", e.getValue());
            all.add(p);
        }
        String text = q.getOrDefault("q", "").strip().toLowerCase(Locale.ROOT);
        Set<String> state = new HashSet<>(ControlRoom.csv(q.get("state")));
        String seat = q.getOrDefault("seat", "").strip();
        List<Map<String, Object>> f = new ArrayList<>();
        for (Map<String, Object> p : all) {
            if (!text.isEmpty() && !(p.get("username") + " " + p.get("name")).toLowerCase(Locale.ROOT).contains(text)) continue;
            if (!state.isEmpty() && !state.contains(String.valueOf(p.get("state")))) continue;
            List<String> s = (List<String>) p.get("seats");
            if (seat.equals("none") && !s.isEmpty()) continue;
            if (seat.equals("any") && s.isEmpty()) continue;
            if (!seat.isEmpty() && !seat.equals("none") && !seat.equals("any") && !s.contains(seat)) continue;
            f.add(p);
        }
        String sort = q.getOrDefault("sort", "");
        boolean desc = sort.startsWith("-");
        Function<Map<String, Object>, Comparable<?>> key = SORT.getOrDefault(desc ? sort.substring(1) : sort, SORT.get("name"));
        Comparator<Map<String, Object>> c = Comparator.comparing(p -> (Comparable) key.apply(p));
        f.sort((desc ? c.reversed() : c).thenComparing(p -> String.valueOf(p.get("username")).toLowerCase(Locale.ROOT)));
        Map<String, Object> out = new LinkedHashMap<>(ControlRoom.page("people", f, q));
        out.put("all", all.size());
        out.put("disabled_holders", all.stream().filter(p -> "disabled".equals(p.get("state")) && !((List<?>) p.get("seats")).isEmpty()).count());
        out.put("missing_holders", all.stream().filter(p -> "missing".equals(p.get("state"))).count());
        return out;
    }

    /**
     * Gives (on) or takes back a person seat of one type for each of the user names, one after another, each as
     * Licensing.assign does it: a give stops counting once the seats run out, and each name says what happened
     * (given, taken back, unchanged or failed with why).
     */
    Map<String, Object> bulk(User by, String type, List<String> principals, boolean on, String ip) {
        mayAllocate(by, "assign licenses");
        if (!cr.can(by, "users.manage")) throw cr.denied("assign licenses");
        if (type == null || !License.TYPES.contains(type) || License.DEVICE_TYPES.contains(type))
            throw new OoaException("CR.BAD_INPUT", "Choose a person licence type: " + License.TYPES.stream().filter(t -> !License.DEVICE_TYPES.contains(t)).toList(),
                "Pick Developer, Citizen Developer or Attended Runner; runner seats are given one runner at a time.");
        if (principals == null || principals.isEmpty() || principals.size() > MAX_BULK)
            throw new OoaException("CR.BAD_INPUT", "Choose between 1 and " + MAX_BULK + " people", "Select fewer people and do the rest in a second step.");
        List<Map<String, Object>> results = new ArrayList<>();
        int changed = 0, failed = 0;
        for (String p : new LinkedHashSet<>(principals)) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("principal", p);
            try {
                boolean had = cr.licensing.has("user", p, type);
                if (had == on) r.put("status", "unchanged");
                else {
                    cr.licensing.assign(by, type, p, on, ip);
                    r.put("status", on ? "given" : "taken back");
                    changed++;
                }
            } catch (OoaException e) {
                r.put("status", "failed");
                r.put("error", e.getMessage());
                failed++;
            }
            results.add(r);
        }
        return Map.of("results", results, "changed", changed, "failed", failed);
    }
}
