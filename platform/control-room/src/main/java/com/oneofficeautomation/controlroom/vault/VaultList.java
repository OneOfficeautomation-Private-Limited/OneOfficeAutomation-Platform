package com.oneofficeautomation.controlroom.vault;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.Db;

import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;

import static com.oneofficeautomation.controlroom.ControlRoom.*;
import com.oneofficeautomation.controlroom.ControlRoom.User;

/**
 * Manage review V7: the Credentials list as a server page (as Schedules): only the folders the caller has a place in
 * are read, one row per credential with light columns, filtered (search, folders, needs my own value, expired or
 * expiring, turned off), sorted and cut to the page; only the page's rows get their attributes and the caller's own
 * values. The answer says the total after filters (server mode), the count before them, and per-list counts.
 */
public final class VaultList {
    private final ControlRoom cr;
    private final Db db;

    public VaultList(ControlRoom cr) { this.cr = cr; this.db = cr.db; }

    private static final Map<String, Function<Map<String, Object>, Comparable<?>>> SORT = Map.of(
            "name", r -> String.valueOf(r.get("name")).toLowerCase(Locale.ROOT),
            "folder", r -> String.valueOf(r.get("locker")).toLowerCase(Locale.ROOT),
            "owner", r -> String.valueOf(r.getOrDefault("owner", "") == null ? "" : r.get("owner")).toLowerCase(Locale.ROOT),
            "expires", r -> r.get("expires") instanceof String e && !e.isBlank() ? e : "9999-99-99",
            "updated", r -> String.valueOf(r.get("updated") == null ? "" : r.get("updated")));

    @SuppressWarnings({"unchecked", "rawtypes"})
    public Map<String, Object> page(User by, Map<String, String> q) {
        Map<String, String> roles = new LinkedHashMap<>();
        Map<String, Map<String, Object>> folders = new LinkedHashMap<>();
        for (Map<String, Object> l : db.query("SELECT * FROM lockers ORDER BY name")) {
            String role = cr.lockerRole(by, l);
            if (role == null) continue;
            roles.put((String) l.get("name"), role);
            folders.put((String) l.get("name"), l);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (roles.isEmpty()) {
            out.put("credentials", List.of()); out.put("total", 0); out.put("all", 0);
            out.put("counts", Map.of("missing", 0, "expired", 0, "soon", 0, "disabled", 0)); out.put("facets", Map.of("folders", List.of()));
            return out;
        }
        List<Object> params = new ArrayList<>(roles.keySet());
        String where = " WHERE locker IN (" + String.join(",", Collections.nCopies(roles.size(), "?")) + ")";   // placeholders only
        Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
        for (Map<String, Object> m : db.query("SELECT locker, name, owner, description, user_attributes, expires, disabled FROM credential_meta" + where, params.toArray())) {
            Map<String, Object> r = new LinkedHashMap<>(m);
            rows.put(m.get("locker") + "/" + m.get("name"), r);
        }
        for (Map<String, Object> c : db.query("SELECT locker, name, COUNT(*) AS n, MAX(updated) AS updated FROM credentials" + where + " GROUP BY locker, name", params.toArray())) {
            Map<String, Object> r = rows.computeIfAbsent(c.get("locker") + "/" + c.get("name"), k -> new LinkedHashMap<>(Map.of("locker", c.get("locker"), "name", c.get("name"))));
            r.put("updated", c.get("updated") == null ? null : String.valueOf(c.get("updated")));
            r.put("shared_values", ((Number) c.get("n")).intValue());
        }
        // the caller's own values: one query for all
        Map<String, Set<String>> mine = new HashMap<>();
        List<Object> p2 = new ArrayList<>(params); p2.add(by.username());
        for (Map<String, Object> v : db.query("SELECT locker, name, attribute FROM credential_user_values" + where + " AND username = ?", p2.toArray()))
            mine.computeIfAbsent(v.get("locker") + "/" + v.get("name"), k -> new HashSet<>()).add((String) v.get("attribute"));
        String today = VaultCare.today().toString(), soon = VaultCare.today().plusDays(14).toString();
        int missing = 0, expired = 0, soonN = 0, disabled = 0;
        for (Map.Entry<String, Map<String, Object>> e : rows.entrySet()) {
            Map<String, Object> r = e.getValue();
            List<String> ua = csv(r.get("user_attributes"));
            Set<String> my = mine.getOrDefault(e.getKey(), Set.of());
            boolean needs = ua.stream().anyMatch(a -> !my.contains(a));
            String ex = r.get("expires") instanceof String s && !s.isBlank() ? s : null;
            boolean isExpired = ex != null && ex.compareTo(today) < 0, isSoon = ex != null && !isExpired && ex.compareTo(soon) <= 0;
            r.put("needs_mine", needs); r.put("is_expired", isExpired); r.put("is_soon", isSoon);
            r.put("disabled", Boolean.TRUE.equals(r.get("disabled")));
            if (needs) missing++;
            if (isExpired) expired++;
            if (isSoon) soonN++;
            if (Boolean.TRUE.equals(r.get("disabled"))) disabled++;
        }
        String text = q.getOrDefault("q", "").strip().toLowerCase(Locale.ROOT);
        Set<String> folder = new HashSet<>(csv(q.get("folder")));
        boolean onlyMine = "1".equals(q.get("mine")), onlyExpiry = "1".equals(q.get("expiry")), onlyOff = "1".equals(q.get("off"));
        List<Map<String, Object>> f = new ArrayList<>();
        for (Map<String, Object> r : rows.values()) {
            if (!text.isEmpty() && !(r.get("locker") + "/" + r.get("name") + " " + r.getOrDefault("owner", "") + " " + r.getOrDefault("description", "") + " " + r.getOrDefault("user_attributes", ""))
                    .toLowerCase(Locale.ROOT).contains(text)) continue;
            if (!folder.isEmpty() && !folder.contains(String.valueOf(r.get("locker")))) continue;
            if (onlyMine && !Boolean.TRUE.equals(r.get("needs_mine"))) continue;
            if (onlyExpiry && !Boolean.TRUE.equals(r.get("is_expired")) && !Boolean.TRUE.equals(r.get("is_soon"))) continue;
            if (onlyOff && !Boolean.TRUE.equals(r.get("disabled"))) continue;
            f.add(r);
        }
        String sort = q.getOrDefault("sort", "");
        boolean desc = sort.startsWith("-");
        Function<Map<String, Object>, Comparable<?>> key = SORT.getOrDefault(desc ? sort.substring(1) : sort, SORT.get("folder"));
        Comparator<Map<String, Object>> c = Comparator.comparing(r -> (Comparable) key.apply(r));
        c = (desc ? c.reversed() : c).thenComparing(r -> (r.get("locker") + "/" + r.get("name")).toLowerCase(Locale.ROOT));
        f.sort(c);
        int offset = Math.max(0, intOr(q.get("offset"), 0)), limit = Math.max(1, Math.min(500, intOr(q.get("limit"), 50)));
        List<Map<String, Object>> pageRows = new ArrayList<>(f.subList(Math.min(offset, f.size()), Math.min(f.size(), offset + limit)));
        // only the page's rows: attributes, the caller's own, the folder's company vault and the caller's place
        for (Map<String, Object> r : pageRows) {
            String l = (String) r.get("locker"), n = (String) r.get("name");
            List<String> attrs = new ArrayList<>();
            for (Map<String, Object> a : db.query("SELECT attribute FROM credentials WHERE locker = ? AND name = ? ORDER BY attribute", l, n)) attrs.add((String) a.get("attribute"));
            r.put("attributes", attrs);
            r.put("user_attributes", csv(r.get("user_attributes")));
            r.put("my_values", new ArrayList<>(mine.getOrDefault(l + "/" + n, Set.of())));
            r.putAll(VaultAdmin.expiry(r.get("expires")));
            r.put("my_role", roles.get(l));
            Object ext = folders.get(l).get("external");
            r.put("external", ext == null ? null : com.oneofficeautomation.sdk.JsonLite.parse((String) ext) instanceof Map<?, ?> em ? em.get("provider") : null);
            r.put("can_change", cr.canChangeCredential(by, folders.get(l), n));
        }
        out.put("credentials", pageRows);
        out.put("total", f.size());
        out.put("all", rows.size());
        out.put("counts", Map.of("missing", missing, "expired", expired, "soon", soonN, "disabled", disabled));
        out.put("facets", Map.of("folders", new ArrayList<>(roles.keySet())));
        return out;
    }

    private static int intOr(String s, int d) { try { return s == null || s.isBlank() ? d : Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return d; } }
}
