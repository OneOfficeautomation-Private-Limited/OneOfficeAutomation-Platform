package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

import static com.oneofficeautomation.controlroom.module.ModuleContext.now;

/**
 * What a person did with apps (run review part 2, section 4, 21 Dec 2026):
 * <ul>
 * <li>M3/M4: My submissions, the runs a person's button presses started (app_runs, with the button and how the run
 * ended), paged on the server, per app or across apps; when such a run ends the person gets a notice in the bell (a
 * personal notice, as other modules send them; nothing is sent when the notifications module is off).</li>
 * <li>M6: a press may carry a request id; the same id from the same person for the same app is refused for a day, so
 * a retry or a second tab does not make a second record or run.</li>
 * <li>M9: My apps as a server query (search, folder, favourites, recently opened, paging), with no use counts.</li>
 * <li>M10: app runs are kept as long as runs are (Settings: run_retention_days); request ids a day.</li>
 * </ul>
 */
public final class AppSubmissions {
    static final Pattern REQUEST_ID = Pattern.compile("[A-Za-z0-9_-]{8,80}");
    static final List<String> OPEN = List.of("queued", "running", "paused", "suspended");

    private final ModuleContext ctx;
    private final Db db;
    private final Apps apps;

    public AppSubmissions(ModuleContext ctx, Apps apps) { this.ctx = ctx; this.db = ctx.db(); this.apps = apps; }

    static String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }

    // ===================== M6: request ids =====================

    /** The press's request id, or null when it sent none; refused when it is not 8 to 80 letters, digits, _ or -. */
    static String requestId(Object raw) {
        String v = str(raw);
        if (v.isEmpty()) return null;
        if (!REQUEST_ID.matcher(v).matches()) throw new OoaException("CR.BAD_INPUT", "The request id is 8 to 80 letters, digits, _ or -", "Reload the page and press the button again.");
        return v;
    }

    /** Takes the request id for this person and app; refused when it was already used (in the last day). */
    static void claim(Db db, String appId, String who, String requestId) {
        OoaException repeated = new OoaException("APP.REPEATED", "This press was already sent", "See My submissions for what it did; change the form or reload the page to send a new one.");
        if (db.one("SELECT request_id FROM app_requests WHERE app_id = ? AND username = ? AND request_id = ?", appId, who, requestId) != null) throw repeated;
        try { db.update("INSERT INTO app_requests (app_id, username, request_id, created) VALUES (?,?,?,?)", appId, who, requestId, now()); }
        catch (RuntimeException e) { throw repeated; }   // the same id from a second tab at the same moment
    }

    /** The press did not happen (refused or failed): its request id may be sent again. */
    static void release(Db db, String appId, String who, String requestId) {
        try { db.update("DELETE FROM app_requests WHERE app_id = ? AND username = ? AND request_id = ?", appId, who, requestId); } catch (RuntimeException ignored) { }
    }

    // ===================== M3: the run and its presser =====================

    /** A button started a run: the button is kept with it, and the run says whom it was started for. */
    static void started(Db db, String runId, String button, String who) {
        db.update("UPDATE app_runs SET button = ?, status = 'queued' WHERE run_id = ?", button.length() > 200 ? button.substring(0, 200) : button, runId);
        db.update("UPDATE runs SET on_behalf_of = ? WHERE id = ?", who.length() > 80 ? who.substring(0, 80) : who, runId);
    }

    /** A run (or a chain of suspended and resumed runs) ended: kept on its app run, and the person who pressed is told. */
    public void ended(Map<String, Object> run, String status) {
        String runId = str(run.get("id"));
        Map<String, Object> ar = db.one("SELECT run_id, app_id, username, button FROM app_runs WHERE run_id = ?", runId);
        if (ar == null) return;
        db.update("UPDATE app_runs SET status = ?, ended = ? WHERE run_id = ?", status, now(), runId);
        String who = str(ar.get("username"));
        if (who.startsWith("embed:")) return;   // a person on another site has no bell here
        Map<String, Object> app = db.one("SELECT id, name FROM apps WHERE id = ?", ar.get("app_id"));
        if (app == null) return;
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("personal", true);
        ev.put("to", List.of("user:" + who));
        ev.put("rule", "App " + app.get("name"));
        ev.put("subject", str(ar.get("button")).isEmpty() ? str(app.get("name")) : str(ar.get("button")));
        ev.put("message", switch (status) {
            case "success" -> "Your submission finished.";
            case "stopped" -> "Your submission was stopped before it finished.";
            default -> "Your submission did not finish: it " + status + ". Open My submissions for the reason.";
        });
        ev.put("link", "#/my-apps?app=" + app.get("id") + "&subs=1");
        ev.put("severity", "warning");
        try { ctx.emitEvent("alert.raised", ev); } catch (RuntimeException ignored) { /* a notice never stops the run's end */ }
    }

    /**
     * The person's own submissions, newest first: one app's (appId) or every app's (null). status: open (still
     * running), success, failed, stopped. offset/limit page it. Each says when, the button, how it is going or ended,
     * its outputs and error, and whether the person may open the run itself (they may view runs of that agent).
     */
    public Map<String, Object> list(User by, String appId, Map<String, String> q) {
        StringBuilder where = new StringBuilder(" WHERE ar.username = ?");
        List<Object> p = new ArrayList<>(List.of(by.username()));
        if (appId != null) { apps.app(appId); where.append(" AND ar.app_id = ?"); p.add(appId); }
        String status = str(q.get("status"));
        if (status.equals("open")) where.append(" AND COALESCE(r.status, ar.status, 'queued') IN ('queued', 'running', 'paused', 'suspended')");
        else if (List.of("success", "failed", "stopped").contains(status)) { where.append(" AND COALESCE(r.status, ar.status) = ?"); p.add(status); }
        else if (!status.isEmpty()) throw new OoaException("CR.BAD_INPUT", "The status is open, success, failed or stopped", "Choose a status from the list.");
        String from = " FROM app_runs ar LEFT JOIN runs r ON r.id = ar.run_id LEFT JOIN apps a ON a.id = ar.app_id";
        long total = ((Number) db.one("SELECT COUNT(*) AS n" + from + where, p.toArray()).get("n")).longValue();
        int offset = Math.max(0, ModuleContext.intOr(q.get("offset"), 0)), limit = Math.max(1, Math.min(200, ModuleContext.intOr(q.get("limit"), 25)));
        List<Object> page = new ArrayList<>(p);
        page.add(limit); page.add(offset);
        List<Map<String, Object>> items = new ArrayList<>();
        boolean runsView = ctx.can(by, "runs.view");
        for (Map<String, Object> r : db.query("SELECT ar.run_id, ar.app_id, ar.button, ar.created, ar.status AS kept_status, ar.ended, r.status AS run_status, r.outputs, r.error, "
                + "r.bot_path, r.finished, a.name AS app_name" + from + where + " ORDER BY ar.created DESC, ar.run_id DESC LIMIT ? OFFSET ?", page.toArray())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("run_id", r.get("run_id"));
            m.put("app_id", r.get("app_id"));
            m.put("app_name", str(r.get("app_name")).isEmpty() ? "(deleted app)" : r.get("app_name"));
            m.put("button", str(r.get("button")));
            m.put("created", r.get("created"));
            String st = r.get("run_status") != null ? str(r.get("run_status")) : str(r.get("kept_status")).isEmpty() ? "unknown" : str(r.get("kept_status"));
            m.put("status", st);
            Object ended = r.get("finished") != null ? r.get("finished") : r.get("ended");
            if (ended != null) m.put("ended", ended);
            if (r.get("outputs") != null && !OPEN.contains(st)) { try { m.put("outputs", JsonLite.parse((String) r.get("outputs"))); } catch (RuntimeException ignored) { } }
            if (r.get("error") != null) m.put("error", errorText(r.get("error")));
            m.put("can_open", r.get("bot_path") != null && runsView && ctx.mayView(by, (String) r.get("bot_path")));
            items.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", total);
        return out;
    }

    /** A run's error, kept as JSON ({code, message, ...}), as the words people read. */
    static String errorText(Object raw) {
        String s = str(raw);
        try { if (JsonLite.parse(s) instanceof Map<?, ?> m && m.get("message") != null) return String.valueOf(m.get("message")); } catch (RuntimeException ignored) { }
        return s;
    }

    // ===================== M9: My apps, favourites and recent =====================

    /** The person opened the app (to use it): it is among their recent apps. */
    static void opened(Db db, String username, String appId) {
        try {
            if (db.update("UPDATE app_marks SET last_opened = ? WHERE username = ? AND app_id = ?", now(), username, appId) == 0)
                db.update("INSERT INTO app_marks (username, app_id, favourite, last_opened) VALUES (?,?,?,?)", username, appId, false, now());
        } catch (RuntimeException ignored) { /* recent apps are a convenience: never stop the app opening */ }
    }

    /** Marks an app the person may use as a favourite, or not. */
    public Map<String, Object> favourite(User by, String appId, boolean on) {
        Map<String, Object> app = apps.app(appId);
        apps.requireUse(by, app);
        if (db.update("UPDATE app_marks SET favourite = ? WHERE username = ? AND app_id = ?", on, by.username(), appId) == 0)
            db.update("INSERT INTO app_marks (username, app_id, favourite, last_opened) VALUES (?,?,?,?)", by.username(), appId, on, null);
        return Map.of("id", appId, "favourite", on);
    }

    /**
     * Run > My apps: the live apps shared with the person, read with one query (no use counts): q searches name and
     * description, folder takes the folder and its subfolders ("/" the top level), view is all, favourites or recent;
     * sort name, -name, updated or -updated; offset/limit page it. Also returns the folders and the views' counts.
     */
    public Map<String, Object> myApps(User by, Map<String, String> q) {
        StringBuilder where = new StringBuilder(" WHERE (status IS NULL OR status <> 'draft')");
        List<Object> p = new ArrayList<>();
        String text = str(q.get("q")).toLowerCase(Locale.ROOT);
        if (!text.isEmpty()) {
            String like = "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            where.append(" AND (LOWER(name) LIKE ? ESCAPE '!' OR LOWER(COALESCE(description, '')) LIKE ? ESCAPE '!')");
            p.add(like); p.add(like);
        }
        Map<String, Map<String, Object>> marks = new HashMap<>();
        for (Map<String, Object> m : db.query("SELECT app_id, favourite, last_opened FROM app_marks WHERE username = ?", by.username())) marks.put(str(m.get("app_id")), m);
        Set<String> inactive = apps.inactive();
        String folder = str(q.get("folder"));
        String view = str(q.get("view"));
        if (!view.isEmpty() && !List.of("all", "favourites", "recent").contains(view)) throw new OoaException("CR.BAD_INPUT", "The view is all, favourites or recent", "Choose a view from the list.");
        Set<String> folders = new TreeSet<>();
        List<Map<String, Object>> shown = new ArrayList<>();
        int all = 0, favs = 0, recent = 0;
        for (Map<String, Object> r : db.query("SELECT " + Apps.COLS + " FROM apps" + where + " ORDER BY name", p.toArray())) {
            if (!apps.sharedWith(by, r)) continue;
            String f = str(r.get("folder"));
            if (!f.isEmpty()) folders.add(f);
            if (!inFolder(f, folder)) continue;
            Map<String, Object> mark = marks.get(str(r.get("id")));
            boolean fav = mark != null && Boolean.TRUE.equals(mark.get("favourite"));
            Object last = mark == null ? null : mark.get("last_opened");
            all++; if (fav) favs++; if (last != null) recent++;
            if (view.equals("favourites") && !fav) continue;
            if (view.equals("recent") && last == null) continue;
            Map<String, Object> m = apps.listRow(by, r, inactive);
            m.put("favourite", fav);
            if (last != null) m.put("last_opened", last);
            shown.add(m);
        }
        String sort = str(q.get("sort"));
        Comparator<Map<String, Object>> by0 = switch (sort.replaceFirst("^-", "")) {
            case "updated" -> Comparator.comparing(m -> str(m.get("updated")));
            case "opened" -> Comparator.comparing(m -> str(m.get("last_opened")));
            default -> Comparator.comparing(m -> str(m.get("name")).toLowerCase(Locale.ROOT));
        };
        if (sort.isEmpty() && view.equals("recent")) by0 = Comparator.<Map<String, Object>, String>comparing(m -> str(m.get("last_opened"))).reversed();
        else if (sort.startsWith("-")) by0 = by0.reversed();
        shown.sort(by0);
        int offset = Math.max(0, ModuleContext.intOr(q.get("offset"), 0)), limit = Math.max(1, Math.min(200, ModuleContext.intOr(q.get("limit"), 50)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("apps", shown.subList(Math.min(offset, shown.size()), Math.min(shown.size(), offset + limit)));
        out.put("total", shown.size());
        out.put("counts", Map.of("all", all, "favourites", favs, "recent", recent));
        out.put("folders", new ArrayList<>(folders));
        return out;
    }

    /** As the console's folder filter: empty is every folder, "/" the top level, else the folder and its subfolders. */
    static boolean inFolder(String f, String want) {
        String n = norm(f), w = norm(want);
        if (want == null || want.isEmpty()) return true;
        if (want.equals("/")) return n.isEmpty();
        return n.equalsIgnoreCase(w) || n.toLowerCase(Locale.ROOT).startsWith(w.toLowerCase(Locale.ROOT) + "/");
    }

    private static String norm(String f) { String s = str(f); while (s.startsWith("/")) s = s.substring(1); while (s.endsWith("/")) s = s.substring(0, s.length() - 1); return s; }

    // ===================== M10: retention =====================

    /**
     * App runs older than runs are kept (Settings: run_retention_days; 0 keeps them), request ids after a day, and
     * marks of apps that are gone. Returns the app runs removed.
     */
    public int purge() {
        int n = 0;
        int days = ctx.intSetting("run_retention_days");
        if (days > 0) n = db.update("DELETE FROM app_runs WHERE created < ?", Instant.now().minus(Duration.ofDays(days)));
        db.update("DELETE FROM app_requests WHERE created < ?", Instant.now().minus(Duration.ofDays(1)));
        db.update("DELETE FROM app_marks WHERE NOT EXISTS (SELECT 1 FROM apps a WHERE a.id = app_marks.app_id)");
        return n;
    }
}
