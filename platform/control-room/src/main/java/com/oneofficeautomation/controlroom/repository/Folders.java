package com.oneofficeautomation.controlroom.repository;

import com.oneofficeautomation.controlroom.AgentRefs;
import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.Security;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;
import java.util.regex.Pattern;

import static com.oneofficeautomation.controlroom.ControlRoom.*;
import com.oneofficeautomation.controlroom.ControlRoom.User;

/**
 * Repository folders and folder permissions. A folder can give roles (role:bot_creator), teams (team:finance) and users (user:jane) one of
 * four levels of access to what it holds: view (see and export), run (also run and schedule), edit (also check out,
 * check in, delete and recover) and manage (also set the live version and labels). The nearest folder that has any
 * permission decides: a sub-folder without its own permissions follows its parent, and a folder with permissions
 * shuts out everyone it does not name. Where no folder up to the root has permissions, the role permissions alone
 * apply, as before folders had permissions. People who can set folder permissions (repo.permissions) see everything.
 * Role permissions still apply on top: folder access never grants what the role does not allow.
 */
public final class Folders {
    static final List<String> LEVELS = List.of("none", "view", "run", "edit", "manage");
    static final Pattern FOLDER = Pattern.compile("^[" + RepoNames.NAME_CHARS + "]+(/[" + RepoNames.NAME_CHARS + "]+){0,8}$");

    private final ControlRoom cr;
    private final Db db;
    /** Told inside every folder rename or move (modules keep what names folders in step; Manage review PO1). */
    public final FolderRenameHooks renameHooks = new FolderRenameHooks();

    public Folders(ControlRoom cr) { this.cr = cr; this.db = cr.db; }

    /** The folder an agent is in ("" for the root). */
    public static String folderOf(String path) { int i = path.lastIndexOf('/'); return i < 0 ? "" : path.substring(0, i); }

    static String parentOf(String folder) { return folderOf(folder); }

    public static boolean atLeast(String access, String level) { return LEVELS.indexOf(access) >= LEVELS.indexOf(level); }

    /** Permission entries by folder: folder -> principal -> access. */
    public Map<String, Map<String, String>> entries() {
        // looked up as the database compares names, or "finance" would have no permissions while it finds the agents of "Finance"
        Map<String, Map<String, String>> m = db.ignoresCase() ? new TreeMap<>(String.CASE_INSENSITIVE_ORDER) : new HashMap<>();
        for (Map<String, Object> r : db.query("SELECT folder, principal, access FROM folder_permissions"))
            m.computeIfAbsent((String) r.get("folder"), k -> new HashMap<>()).put((String) r.get("principal"), (String) r.get("access"));
        return m;
    }

    /** What a user may do in a folder: none, view, run, edit or manage. */
    public String accessToFolder(String username, String role, String folder, Map<String, Map<String, String>> all) {
        return accessToFolder(cr.teams.principalsOf(username, role), role, folder, all);
    }

    /** As above with the user's principals (user:, role:, team:) worked out once by the caller. */
    public String accessToFolder(List<String> principals, String role, String folder, Map<String, Map<String, String>> all) {
        if (cr.allowed(role, "repo.permissions")) return "manage";
        for (String p : principals) if (p.startsWith("role:") && !p.equals("role:*") && cr.allowed(p.substring(5), "repo.permissions")) return "manage";
        for (String f = folder; ; f = parentOf(f)) {
            Map<String, String> here = all.get(f);
            if (here != null && !here.isEmpty()) {
                String best = "none";
                for (String p : principals) {
                    String a = here.get(p);
                    if (a != null && LEVELS.indexOf(a) > LEVELS.indexOf(best)) best = a;
                }
                return best;
            }
            if (f.isEmpty()) return "manage";
        }
    }

    /** What a user may do with an agent or file (by its path): the folder it is stored in decides, not the one typed. */
    public String access(String username, String role, String path) { return accessToFolder(username, role, folderOf(stored(path)), entries()); }

    /**
     * The path as the repository has it: a database that ignores capitals finds "Finance/X" for "finance/x" too. The
     * path itself when nothing is stored there, and always when the database tells capitals apart.
     */
    public String stored(String path) {
        if (path == null || !db.ignoresCase()) return path;
        Map<String, Object> r = db.one("SELECT path FROM bots WHERE path = ?", path);
        if (r == null) r = db.one("SELECT path FROM repo_files WHERE path = ?", path);
        return r == null ? path : (String) r.get("path");
    }

    /** Refuses a new agent or file whose path, or a folder of it, differs from one that is there only in capitals. */
    public void requireNewName(String path) {
        for (String sql : List.of("SELECT path FROM bots WHERE LOWER(path) = LOWER(?)", "SELECT path FROM repo_files WHERE LOWER(path) = LOWER(?)")) {
            List<Map<String, Object>> same = db.query(sql, path);
            if (same.stream().anyMatch(r -> path.equals(r.get("path")))) return;   // it is there under this very name
            if (!same.isEmpty()) throw otherCase((String) same.get(0).get("path"), path);
        }
        RepoNames.requireNewName(path.substring(path.lastIndexOf('/') + 1), RepoNames.FILE_MAX);
        requireNewFolderName(folderOf(path));
    }

    /** As above for a folder and the folders above it. */
    void requireNewFolderName(String folder) {
        if (folder.isEmpty()) return;
        requireNewFolderName(parentOf(folder));
        Set<String> spelled = new TreeSet<>();
        for (Map<String, Object> r : db.query("SELECT path FROM repo_folders WHERE LOWER(path) = LOWER(?)", folder)) spelled.add((String) r.get("path"));
        for (String sql : List.of("SELECT path FROM bots WHERE LOWER(path) LIKE LOWER(?) ESCAPE '!'", "SELECT path FROM repo_files WHERE LOWER(path) LIKE LOWER(?) ESCAPE '!'",
                "SELECT path FROM repo_folders WHERE LOWER(path) LIKE LOWER(?) ESCAPE '!'"))
            for (Map<String, Object> r : db.query(sql, Db.likeBelow(folder)))
                spelled.add(((String) r.get("path")).substring(0, folder.length()));
        if (spelled.isEmpty()) RepoNames.requireNewName(folder.substring(folder.lastIndexOf('/') + 1), RepoNames.FOLDER_MAX);
        else if (!spelled.contains(folder)) throw otherCase(spelled.iterator().next(), folder);
    }

    private static OoaException otherCase(String there, String given) {
        return new OoaException("CR.CONFLICT", "'" + given + "' differs from '" + there + "' only in capital letters", "Use the name that is there, or choose another name.");
    }

    /** Refuses with CR.FORBIDDEN unless the user has at least this level of access to the agent's folder. */
    public void require(String username, String role, String path, String level, String what) {
        String a = access(username, role, path);
        if (!atLeast(a, level)) {
            String f = folderOf(path);
            throw new OoaException("CR.FORBIDDEN", "You do not have permission to " + what + " in the folder '" + (f.isEmpty() ? "(root)" : f) + "'",
                    "Ask someone who manages the folder's permissions for " + level + " access.");
        }
    }
    public void require(User u, String path, String level, String what) { require(u.username(), u.role(), path, level, what); }

    /** Whether the person may at least see the agent at this path. */
    public boolean mayView(User u, String path) { return atLeast(access(u.username(), u.role(), path), "view"); }

    /**
     * Run review X1: an SQL condition that keeps only rows whose agent path (the column) the person may reach at this
     * level, for lists of runs, schedules and triggers; null when nothing is hidden from them (no folder has its own
     * permissions, or they may set folder permissions). The nearest folder with permissions decides, as in
     * accessToFolder: a path is hidden when it is under a folder the person may not reach, unless a deeper folder with
     * its own permissions is in between. Parameters are added to params.
     */
    public String scopeClause(User u, String level, String column, List<Object> params) {
        Map<String, Map<String, String>> all = entries();
        all.values().removeIf(Map::isEmpty);
        if (all.isEmpty()) return null;
        List<String> principals = cr.teams.principalsOf(u.username(), u.role());
        List<String> denied = new ArrayList<>();
        for (String f : all.keySet()) if (!atLeast(accessToFolder(principals, u.role(), f, all), level)) denied.add(f);
        if (denied.isEmpty()) return null;
        List<String> any = new ArrayList<>();
        for (String f : denied) {
            List<String> parts = new ArrayList<>();
            if (!f.isEmpty()) { parts.add(column + " LIKE ? ESCAPE '!'"); params.add(Db.likeBelow(f)); }
            List<String> deeper = new ArrayList<>();
            for (String g : all.keySet())
                if (!g.equals(f) && (f.isEmpty() || g.regionMatches(db.ignoresCase(), 0, f + "/", 0, f.length() + 1))) { deeper.add(column + " LIKE ? ESCAPE '!'"); params.add(Db.likeBelow(g)); }
            if (!deeper.isEmpty()) parts.add("NOT (" + String.join(" OR ", deeper) + ")");
            any.add(parts.isEmpty() ? "1 = 1" : "(" + String.join(" AND ", parts) + ")");
        }
        return "NOT (" + String.join(" OR ", any) + ")";
    }

    /** Whether the repository has the folder: made with New folder, or holding agents or files (itself or below). */
    public static boolean exists(Db db, String folder) {
        String under = Db.likeBelow(folder);
        return db.one("SELECT path FROM repo_folders WHERE path = ? OR path LIKE ? ESCAPE '!' LIMIT 1", folder, under) != null
                || db.one("SELECT path FROM bots WHERE path LIKE ? ESCAPE '!' AND deleted_at IS NULL LIMIT 1", under) != null
                || db.one("SELECT path FROM repo_files WHERE path LIKE ? ESCAPE '!' LIMIT 1", under) != null;
    }

    /** Every folder (made explicitly or holding agents), with the caller's access, agent count and whether it has its own permissions. */
    public List<Map<String, Object>> list(User by) {
        cr.require(by, "repo.view", "view the agent repository");
        Map<String, Map<String, String>> all = entries();
        List<String> mine = cr.teams.principalsOf(by.username(), by.role());
        TreeMap<String, Map<String, Object>> out = new TreeMap<>();
        java.util.function.Consumer<String> add = f -> {
            for (String x = f; !x.isEmpty(); x = parentOf(x)) out.computeIfAbsent(x, k -> new LinkedHashMap<>(Map.of("path", k)));
        };
        for (Map<String, Object> r : db.query("SELECT path, description, created, created_by FROM repo_folders")) {
            add.accept((String) r.get("path"));
            out.get(r.get("path")).putAll(r);
        }
        Map<String, Integer> counts = new HashMap<>();
        for (Map<String, Object> b : db.query("SELECT path FROM bots WHERE deleted_at IS NULL")) {
            String f = folderOf((String) b.get("path"));
            add.accept(f);
            counts.merge(f, 1, Integer::sum);
        }
        for (Map<String, Object> b : db.query("SELECT path FROM repo_files")) add.accept(folderOf((String) b.get("path")));
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> f : out.values()) {
            String p = (String) f.get("path");
            String a = accessToFolder(mine, by.role(), p, all);
            if (a.equals("none")) continue;
            Map<String, Object> m = new LinkedHashMap<>(f);
            m.put("access", a);
            m.put("agents", counts.getOrDefault(p, 0));
            m.put("has_permissions", all.containsKey(p));
            list.add(m);
        }
        return list;
    }

    /**
     * The folders above the ones list() gives that the person may not open themselves: names only, so a list can show the
     * way to a folder further down. Their names are already part of that folder's path.
     */
    public static List<String> above(List<Map<String, Object>> listed) {
        Set<String> open = new HashSet<>();
        for (Map<String, Object> f : listed) open.add((String) f.get("path"));
        Set<String> above = new TreeSet<>();
        for (String f : open) for (String x = parentOf(f); !x.isEmpty(); x = parentOf(x)) if (!open.contains(x)) above.add(x);
        return List.copyOf(above);
    }

    public Map<String, Object> create(User by, String path, String description, String ip) {
        cr.require(by, "repo.checkin", "create folders");
        String p = normalize(path);
        require(by, p, "edit", "create folders");   // edit access to the parent folder (p's folder is its parent)
        if (db.one("SELECT path FROM repo_folders WHERE path = ?", p) != null) throw new OoaException("CR.CONFLICT", "The folder '" + p + "' already exists", "Choose another name, or use the folder that is there.");
        requireNewFolderName(p);
        db.update("INSERT INTO repo_folders (path, description, created, created_by) VALUES (?,?,?,?)", p, description, now(), by.username());
        cr.audit.record(by.username(), "repo.folder_create", "folder", p, null, "ok", ip);
        return Map.of("path", p);
    }

    /**
     * A check-in into a folder the repository does not have yet makes it, and every missing folder above it; the
     * permission needed is edit access, as for New folder, which check-in has
     * already required. Each made folder is recorded in the Audit trail as made by that check-in.
     */
    public void makeForCheckIn(User by, String agentPath, String ip) {
        for (String f = folderOf(agentPath); !f.isEmpty(); f = parentOf(f)) {
            String under = f + "/";
            boolean exists = db.one("SELECT path FROM repo_folders WHERE path = ?", f) != null
                    || db.query("SELECT path FROM bots").stream().anyMatch(b -> ((String) b.get("path")).startsWith(under))
                    || db.query("SELECT path FROM repo_files").stream().anyMatch(b -> ((String) b.get("path")).startsWith(under));
            if (exists) return;   // the folders above it exist too
            db.update("INSERT INTO repo_folders (path, description, created, created_by) VALUES (?,?,?,?)", f, "", now(), by.username());
            cr.audit.record(by.username(), "repo.folder_create", "folder", f, Map.of("by", "check-in of " + agentPath), "ok", ip);
        }
    }

    /** Removes an empty folder (no agents in it or below, deleted ones included) and its permissions. */
    public void delete(User by, String path, String ip) {
        cr.require(by, "repo.delete", "delete folders");
        String p = normalize(path);
        require(by, p + "/x", "manage", "delete folders");
        String like = Db.likeBelow(p);
        if (cr.count("SELECT COUNT(*) AS n FROM bots WHERE path LIKE ? ESCAPE '!'", like) + cr.count("SELECT COUNT(*) AS n FROM repo_files WHERE path LIKE ? ESCAPE '!'", like) > 0)
            throw new OoaException("CR.CONFLICT", "The folder '" + p + "' is not empty", "Move or delete its agents and files first (deleted agents stay recoverable and also keep the folder).");
        db.tx(() -> {
            db.update("DELETE FROM repo_folders WHERE path = ? OR path LIKE ? ESCAPE '!'", p, like);
            db.update("DELETE FROM folder_permissions WHERE folder = ? OR folder LIKE ? ESCAPE '!'", p, like);
            return null;
        });
        cr.audit.record(by.username(), "repo.folder_delete", "folder", p, null, "ok", ip);
    }

    /**
     * Renames or moves a folder with everything in it: agents (every version, label and analysis report), the
     * schedules, triggers, queues and Agent APIs that run them, their run history, sub-folders and folder permissions.
     * Refused when an agent in it is checked out by someone else, or when a workflow names an agent or form in it by path
     * (change the workflow first, so it never points at a missing path).
     */
    public Map<String, Object> rename(User by, String from, String to, String ip) {
        cr.require(by, "repo.checkin", "move folders");
        String f = normalize(from), t = normalize(to);
        if (f.equals(t)) return Map.of("path", t, "agents", 0, "moved", Map.of());
        if (t.startsWith(f + "/")) throw new OoaException("CR.BAD_INPUT", "A folder cannot move inside itself");
        require(by, f + "/x", "manage", "move this folder");
        require(by, t, "edit", "move folders here");
        String likeF = Db.likeBelow(f), likeT = Db.likeBelow(t);
        if (cr.count("SELECT COUNT(*) AS n FROM bots WHERE path LIKE ? ESCAPE '!'", likeF) + cr.count("SELECT COUNT(*) AS n FROM repo_files WHERE path LIKE ? ESCAPE '!'", likeF) == 0
                && db.one("SELECT path FROM repo_folders WHERE path = ?", f) == null) throw notFound("Folder " + f);
        if (cr.count("SELECT COUNT(*) AS n FROM bots WHERE path LIKE ? ESCAPE '!'", likeT) + cr.count("SELECT COUNT(*) AS n FROM repo_files WHERE path LIKE ? ESCAPE '!'", likeT) > 0
                || db.one("SELECT path FROM repo_folders WHERE path = ?", t) != null)
            throw new OoaException("CR.CONFLICT", "There is already a folder " + t, "Choose another name.");
        requireNewFolderName(t.equalsIgnoreCase(f) ? parentOf(t) : t);   // changing only the capitals of its own name is fine
        for (Map<String, Object> b : db.query("SELECT path, locked_by FROM bots WHERE path LIKE ? ESCAPE '!' AND locked_by IS NOT NULL", likeF))
            if (!by.username().equals(b.get("locked_by"))) throw new OoaException("CR.LOCKED", (mayView(by, (String) b.get("path")) ? b.get("path") : "An agent in a folder you cannot see") + " is checked out by " + b.get("locked_by"), "Ask them to check it in first.");
        List<String> refs = new ArrayList<>();
        for (Map<String, Object> w : db.query("SELECT b.path, v.content FROM bots b JOIN bot_versions v ON v.path = b.path AND v.version = b.latest_version WHERE b.path LIKE ? ESCAPE '!' AND b.deleted_at IS NULL", "%.process.json"))
            if (!String.valueOf(w.get("path")).startsWith(f + "/") && String.valueOf(w.get("content")).contains("\"" + f + "/")) refs.add((String) w.get("path"));
        if (!refs.isEmpty()) {
            List<String> seen = AgentRefs.lines(AgentRefs.seen(cr, by, refs), "", "workflow", "workflows");
            throw new OoaException("CR.IN_USE", "Workflows name agents or forms of this folder by path: " + String.join(", ", seen),
                    "Point those workflows at the new folder after moving, or move them along.", false, Map.of("used_by", seen));
        }
        int start = f.length() + 1;
        Map<String, Object> along = new LinkedHashMap<>();
        int moved = db.tx(() -> {
            int n = db.update("UPDATE bots SET path = CONCAT(?, SUBSTRING(path, ?)) WHERE path LIKE ? ESCAPE '!'", t, start, likeF);
            db.update("UPDATE bot_versions SET path = CONCAT(?, SUBSTRING(path, ?)) WHERE path LIKE ? ESCAPE '!'", t, start, likeF);
            db.update("UPDATE bot_labels SET path = CONCAT(?, SUBSTRING(path, ?)) WHERE path LIKE ? ESCAPE '!'", t, start, likeF);
            db.update("UPDATE code_analysis SET path = CONCAT(?, SUBSTRING(path, ?)) WHERE path LIKE ? ESCAPE '!'", t, start, likeF);
            db.update("UPDATE schedules SET bot_path = CONCAT(?, SUBSTRING(bot_path, ?)) WHERE bot_path LIKE ? ESCAPE '!'", t, start, likeF);
            db.update("UPDATE triggers SET bot_path = CONCAT(?, SUBSTRING(bot_path, ?)) WHERE bot_path LIKE ? ESCAPE '!'", t, start, likeF);
            db.update("UPDATE queues SET bot_path = CONCAT(?, SUBSTRING(bot_path, ?)) WHERE bot_path LIKE ? ESCAPE '!'", t, start, likeF);
            db.update("UPDATE api_tasks SET bot_path = CONCAT(?, SUBSTRING(bot_path, ?)) WHERE bot_path LIKE ? ESCAPE '!'", t, start, likeF);
            db.update("UPDATE runs SET bot_path = CONCAT(?, SUBSTRING(bot_path, ?)) WHERE bot_path LIKE ? ESCAPE '!'", t, start, likeF);
            db.update("UPDATE workflow_runs SET path = CONCAT(?, SUBSTRING(path, ?)) WHERE path LIKE ? ESCAPE '!'", t, start, likeF);
            cr.figures.rollup.folderMoved(f, t);   // monitor review: figures, output names, rate history, KPIs, AI calls, alerts
            db.update("UPDATE repo_folders SET path = CONCAT(?, SUBSTRING(path, ?)) WHERE path LIKE ? ESCAPE '!'", t, start, likeF);
            db.update("UPDATE repo_folders SET path = ? WHERE path = ?", t, f);
            db.update("UPDATE folder_permissions SET folder = CONCAT(?, SUBSTRING(folder, ?)) WHERE folder LIKE ? ESCAPE '!'", t, start, likeF);
            db.update("UPDATE folder_permissions SET folder = ? WHERE folder = ?", t, f);
            db.update("UPDATE repo_files SET path = CONCAT(?, SUBSTRING(path, ?)) WHERE path LIKE ? ESCAPE '!'", t, start, likeF);
            // what modules keep by folder (folder policies, data, outside tools) moves in the same step; a listener that fails undoes the move
            along.clear();
            along.putAll(renameHooks.fire(f, t));
            return n;
        });
        cr.audit.record(by.username(), "repo.folder_rename", "folder", f, Map.of("to", t, "agents", moved, "moved", along), "ok", ip);
        return Map.of("path", t, "agents", moved, "moved", along);
    }

    /** Who may do what in a folder: for those who set folder permissions, and those named with Manage on this folder. */
    public List<Map<String, Object>> permissions(User by, String folder) {
        cr.require(by, "repo.view", "view the agent repository");
        String f = folder == null ? "" : folder.isEmpty() ? "" : normalize(folder);
        require(by, f.isEmpty() ? "x" : f + "/x", "manage", "see who has access");
        return db.query("SELECT principal, access, updated, updated_by FROM folder_permissions WHERE folder = ? ORDER BY principal", f);
    }

    /** A permission list's version, from who has what: it tells a list changed since it was read. */
    public static String permissionsVersion(List<Map<String, Object>> list) {
        List<String> each = new ArrayList<>();
        for (Map<String, Object> p : list) each.add(p.get("principal") + "=" + p.get("access"));
        Collections.sort(each);
        return Security.sha256(String.join("\n", each));
    }

    public void setPermissions(User by, String folder, List<Object> list, String ip) { setPermissions(by, folder, list, null, ip); }

    /**
     * Replaces a folder's permissions; an empty list removes them, so the folder follows its parent again. With version
     * (permissionsVersion when the list was read), a list someone else changed since is refused, so neither change is
     * lost. The audit trail keeps the list as it was and as it is now.
     */
    @SuppressWarnings("unchecked")
    public void setPermissions(User by, String folder, List<Object> list, String version, String ip) {
        cr.require(by, "repo.permissions", "set folder permissions");
        String f = folder == null || folder.isEmpty() ? "" : normalize(folder);
        List<Map<String, Object>> clean = new ArrayList<>();
        for (Object o : list == null ? List.of() : list) {
            if (!(o instanceof Map<?, ?> m)) throw new OoaException("CR.BAD_INPUT", "Each permission is {principal, access}");
            String principal = String.valueOf(m.get("principal")), access = String.valueOf(m.get("access"));
            if (!LEVELS.contains(access) || access.equals("none")) throw new OoaException("CR.BAD_INPUT", "Access is view, run, edit or manage");
            cr.teams.checkPrincipal(principal);
            clean.add(Map.of("principal", principal, "access", access));
        }
        List<Map<String, Object>> was = db.tx(() -> {
            List<Map<String, Object>> before = db.query("SELECT principal, access FROM folder_permissions WHERE folder = ? ORDER BY principal", f);
            if (version != null && !version.isBlank() && !version.equals(permissionsVersion(before)))
                throw new OoaException("CR.CONFLICT", "Someone else changed the permissions of " + (f.isEmpty() ? "the top folder" : f) + " while you were changing them",
                        "Load the list again, then make your change.");
            db.update("DELETE FROM folder_permissions WHERE folder = ?", f);
            for (Map<String, Object> e : clean)
                db.update("INSERT INTO folder_permissions (folder, principal, access, updated, updated_by) VALUES (?,?,?,?,?)", f, e.get("principal"), e.get("access"), now(), by.username());
            return before;
        });
        cr.audit.record(by.username(), "repo.folder_permissions", "folder", f.isEmpty() ? "(root)" : f, Map.of("was", was, "permissions", clean), "ok", ip);
    }

    public static String normalize(String path) {
        String p = path == null ? "" : RepoNames.composed(path).trim().replace('\\', '/').replaceAll("/+$", "").replaceAll("^/+", "");
        if (!FOLDER.matcher(p).matches() || p.contains("..")) throw new OoaException("CR.BAD_PATH", p.isEmpty() ? "Type the folder's name" : "Invalid folder '" + path + "'", "Use names with letters, digits, spaces and . _ ( ) -, separated by /.");
        return p;
    }
}
