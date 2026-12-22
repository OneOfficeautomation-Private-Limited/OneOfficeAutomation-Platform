package com.oneofficeautomation.modules.governance;

import com.oneofficeautomation.controlroom.module.Times;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Manage > Policies (1 Nov 2026): named policies given to folders, of two kinds. Code analysis
 * policies hold the rules agents are checked against and whether errors stop check-in; AI guardrails say how AI steps
 * must treat personal data, which models they may use and how harmful content is handled. A folder uses its own policy
 * of a kind, or the nearest folder's above it; one policy of each kind per folder. Folders with no code analysis policy
 * use the default one (code_policy, "Default code analysis"); folders with no AI guardrails keep each AI step's settings.
 * Seeing policies needs repo.view; changing them needs settings.manage, as the default policy did.
 */
public final class Policies {
    public static final String DEFAULT_ID = "default", DEFAULT_NAME = "Default code analysis";
    public static final Map<String, String> KINDS = Map.of("code", "Code analysis", "ai", "AI guardrails");
    /** Personal data an AI guardrails policy may mask: names and places, contact details, payment, government ids, network addresses. */
    public static final List<String> MASK_KINDS = List.of("names", "contacts", "payment", "government", "network");
    /**
     * The error codes an AI guardrails policy stops a step with: a model not allowed, an answer flagged, toxic language
     * in a prompt or an answer, prompt injection and a tool rule that blocks (Phase 4.7).
     */
    public static final Set<String> STOPS = Set.of("AI.MODEL_NOT_ALLOWED", "AI.CONTENT_FLAGGED", "AI.TOXIC_PROMPT", "AI.TOXIC_ANSWER", "AI.PROMPT_INJECTION", "AI.TOOL_BLOCKED",
            "AI.REGION_NOT_ALLOWED");

    private final ModuleContext ctx;
    private final Db db;

    private final CodeAnalysis codeAnalysis;

    public Policies(ModuleContext ctx, CodeAnalysis codeAnalysis) { this.ctx = ctx; this.db = ctx.db(); this.codeAnalysis = codeAnalysis; }

    /**
     * The module's schema version 2 (Manage review PO3): which policy each folder has, one row per kind and folder, so
     * "one policy of each kind per folder" holds even when two people save at once; the policy names (in lower case, so
     * two policies never share a name); and every saved state of a policy, to see and restore.
     */
    static List<String> schema() {
        return List.of(
                "CREATE TABLE policy_folders (kind VARCHAR(20) NOT NULL, folder VARCHAR(400) NOT NULL, policy_id VARCHAR(40) NOT NULL, PRIMARY KEY (kind, folder))",
                "CREATE INDEX policy_folders_policy ON policy_folders (policy_id)",
                "CREATE TABLE policy_names (name_key VARCHAR(120) PRIMARY KEY, policy_id VARCHAR(40) NOT NULL)",
                "CREATE TABLE policy_versions (policy_id VARCHAR(40) NOT NULL, version INT NOT NULL, name VARCHAR(120) NOT NULL, kind VARCHAR(20) NOT NULL, "
                        + "description VARCHAR(500), rules VARCHAR(20000) NOT NULL, folders VARCHAR(4000) NOT NULL, saved TIMESTAMP NOT NULL, saved_by VARCHAR(80), "
                        + "note VARCHAR(300), PRIMARY KEY (policy_id, version))");
    }

    /**
     * At start: policies saved before schema version 2 get their folder and name rows and a first version. A folder two
     * old policies both named (possible before) stays with the first; the other keeps it in its list, shown as a clash.
     */
    @SuppressWarnings("unchecked")
    void fillIndex() {
        for (Map<String, Object> p : db.query("SELECT id, name, kind, description, rules, folders, updated, updated_by FROM policies p "
                + "WHERE NOT EXISTS (SELECT 1 FROM policy_versions v WHERE v.policy_id = p.id) ORDER BY created")) {
            String pid = (String) p.get("id");
            try {
                db.tx(() -> {
                    if (db.one("SELECT policy_id FROM policy_names WHERE name_key = ?", nameKey((String) p.get("name"))) == null)
                        db.update("INSERT INTO policy_names (name_key, policy_id) VALUES (?,?)", nameKey((String) p.get("name")), pid);
                    for (Object f : (List<Object>) JsonLite.parse((String) p.get("folders")))
                        if (db.one("SELECT policy_id FROM policy_folders WHERE kind = ? AND folder = ?", p.get("kind"), String.valueOf(f)) == null)
                            db.update("INSERT INTO policy_folders (kind, folder, policy_id) VALUES (?,?,?)", p.get("kind"), String.valueOf(f), pid);
                    db.update("INSERT INTO policy_versions (policy_id, version, name, kind, description, rules, folders, saved, saved_by, note) VALUES (?,?,?,?,?,?,?,?,?,?)",
                            pid, 1, p.get("name"), p.get("kind"), p.get("description"), p.get("rules"), p.get("folders"), Times.of(p.get("updated")), p.get("updated_by"), "as it was before versions were kept");
                    return null;
                });
            } catch (RuntimeException e) { /* another server filled it at the same time */ }
        }
    }

    static String nameKey(String name) { return name.strip().toLowerCase(Locale.ROOT); }

    /** Whether a repository folder exists: made as a folder, or holding agents or files (deleted agents too). */
    boolean folderExists(String folder) {
        if (db.one("SELECT path FROM repo_folders WHERE path = ?", folder) != null) return true;
        String like = likeBelow(folder);
        return db.one("SELECT path FROM bots WHERE path LIKE ? LIMIT 1", like) != null || db.one("SELECT path FROM repo_files WHERE path LIKE ? LIMIT 1", like) != null;
    }

    /** LIKE pattern for everything below a folder, with % and _ in the name taken literally. */
    static String likeBelow(String folder) { return folder.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "/%"; }

    /** Every policy, the default code analysis one first. */
    public List<Map<String, Object>> list(User by) {
        ctx.require(by, "repo.view", "see policies");
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(defaultPolicy());
        for (Map<String, Object> r : db.query("SELECT id, name, kind, description, rules, folders, created, created_by, updated, updated_by FROM policies ORDER BY kind, name"))
            out.add(withChecks(row(r)));
        return out;
    }

    public Map<String, Object> get(User by, String id) {
        ctx.require(by, "repo.view", "see policies");
        if (DEFAULT_ID.equals(id)) return defaultPolicy();
        Map<String, Object> r = db.one("SELECT id, name, kind, description, rules, folders, created, created_by, updated, updated_by FROM policies WHERE id = ?", id);
        if (r == null) throw notFound("Policy " + id);
        return withChecks(row(r));
    }

    /**
     * A policy as the page shows it: its version, the folders it names that no longer exist (missing_folders: it applies
     * to nothing there), and folders another policy of its kind holds (clashes, from before one policy per folder was
     * enforced).
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> withChecks(Map<String, Object> p) {
        List<String> missing = new ArrayList<>(), clashes = new ArrayList<>();
        for (Object o : (List<Object>) p.get("folders")) {
            String f = String.valueOf(o);
            if (!folderExists(f)) missing.add(f);
            Map<String, Object> holder = db.one("SELECT policy_id FROM policy_folders WHERE kind = ? AND folder = ?", p.get("kind"), f);
            if (holder != null && !p.get("id").equals(holder.get("policy_id"))) clashes.add(f);
        }
        p.put("missing_folders", missing);
        p.put("folder_clashes", clashes);
        p.put("version", currentVersion((String) p.get("id")));
        return p;
    }

    int currentVersion(String id) {
        Map<String, Object> v = db.one("SELECT MAX(version) AS v FROM policy_versions WHERE policy_id = ?", id);
        return v == null || v.get("v") == null ? 0 : ((Number) v.get("v")).intValue();
    }

    /** Every saved state of a policy, newest first (rules included, so the page can show what changed). */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> versions(User by, String id) {
        ctx.require(by, "repo.view", "see policies");
        if (DEFAULT_ID.equals(id)) return List.of();
        if (db.one("SELECT id FROM policies WHERE id = ?", id) == null) throw notFound("Policy " + id);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> v : db.query("SELECT version, name, kind, description, rules, folders, saved, saved_by, note FROM policy_versions WHERE policy_id = ? ORDER BY version DESC", id)) {
            Map<String, Object> m = new LinkedHashMap<>(v);
            m.put("rules", JsonLite.parse((String) v.get("rules")));
            m.put("folders", JsonLite.parse((String) v.get("folders")));
            out.add(m);
        }
        return out;
    }

    /**
     * Saves an earlier version as the newest (Manage review PO3). Folders that no longer exist are left out and named in
     * left_out; a folder another policy holds now refuses the restore, as a save would.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> restore(User by, String id, int version, String ip) {
        ctx.require(by, "settings.manage", "change policies");
        Map<String, Object> v = db.one("SELECT name, description, rules, folders FROM policy_versions WHERE policy_id = ? AND version = ?", id, version);
        if (v == null) throw notFound("Version " + version + " of policy " + id);
        List<String> folders = new ArrayList<>(), leftOut = new ArrayList<>();
        Map<String, Object> cur = db.one("SELECT folders FROM policies WHERE id = ?", id);
        if (cur == null) throw notFound("Policy " + id);
        List<Object> now = (List<Object>) JsonLite.parse((String) cur.get("folders"));
        for (Object f : (List<Object>) JsonLite.parse((String) v.get("folders"))) {
            String s = String.valueOf(f);
            if (now.contains(s) || folderExists(s)) folders.add(s); else leftOut.add(s);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", v.get("name"));
        body.put("description", v.get("description"));
        body.put("rules", JsonLite.parse((String) v.get("rules")));
        body.put("folders", folders);
        Map<String, Object> out = new LinkedHashMap<>(save(by, id, body, ip, "restored from version " + version));
        out.put("left_out", leftOut);
        return out;
    }

    /** Makes (no id) or changes a policy; the default code analysis policy keeps its name and covers every other folder. */
    public Map<String, Object> save(User by, String id, Map<String, Object> body, String ip) { return save(by, id, body, ip, null); }

    @SuppressWarnings("unchecked")
    Map<String, Object> save(User by, String id, Map<String, Object> body, String ip, String note) {
        ctx.require(by, "settings.manage", "change policies");
        Map<String, Object> rulesIn = body.get("rules") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        if (DEFAULT_ID.equals(id)) { codeAnalysis.savePolicy(by, rulesIn, ip); return defaultPolicy(); }
        Map<String, Object> old = id == null ? null : db.one("SELECT name, kind, description, rules, folders FROM policies WHERE id = ?", id);
        if (id != null && old == null) throw notFound("Policy " + id);
        // a save carries the version it started from (optional): a policy changed since by someone else is not overwritten
        if (old != null && body.get("version") instanceof Number v && v.intValue() != currentVersion(id))
            throw new OoaException("CR.CONFLICT", "The policy was changed by someone else since you opened it (version " + currentVersion(id) + ")",
                    "Open the policy again to see the change, then make yours.");
        String kind = old != null ? (String) old.get("kind") : String.valueOf(body.get("kind"));
        if (!KINDS.containsKey(kind)) throw new OoaException("CR.BAD_INPUT", "A policy is code (Code analysis) or ai (AI guardrails)");
        String name = body.get("name") == null ? "" : String.valueOf(body.get("name")).trim();
        if (name.isEmpty() || name.length() > 120) throw new OoaException("CR.BAD_INPUT", "Give the policy a name (up to 120 characters)");
        if (name.equalsIgnoreCase(DEFAULT_NAME) || db.one("SELECT id FROM policies WHERE LOWER(name) = ? AND id <> ?", name.toLowerCase(Locale.ROOT), id == null ? "" : id) != null)
            throw new OoaException("CR.CONFLICT", "A policy is already called '" + name + "'", "Choose another name.");
        List<Object> oldFolders = old == null ? List.of() : (List<Object>) JsonLite.parse((String) old.get("folders"));
        List<String> folders = new ArrayList<>();
        if (body.get("folders") instanceof List<?> l) for (Object f : l) {
            String p = ctx.normalizeFolder(String.valueOf(f));
            // a folder newly given must exist (one the policy already names may have gone: it is kept and shown as missing)
            if (!oldFolders.contains(p) && !folderExists(p))
                throw new OoaException("CR.BAD_INPUT", "There is no folder '" + p + "' in the repository", "Pick an existing folder, or make the folder first (Build > Agents, New folder).");
            if (!folders.contains(p)) folders.add(p);
        }
        // one policy of each kind per folder, so a folder's rules are never in doubt
        for (String f : folders) {
            Map<String, Object> holder = db.one("SELECT p.name FROM policy_folders pf JOIN policies p ON p.id = pf.policy_id WHERE pf.kind = ? AND pf.folder = ? AND pf.policy_id <> ?",
                    kind, f, id == null ? "" : id);
            if (holder != null) throw new OoaException("CR.CONFLICT", "The folder '" + f + "' already has the " + KINDS.get(kind).toLowerCase(Locale.ROOT) + " policy '" + holder.get("name") + "'",
                    "Take the folder out of that policy first, or change that policy instead.");
        }
        Map<String, Object> rules = kind.equals("code") ? CodeAnalysis.clean(rulesIn) : cleanGuardrails(rulesIn);
        String description = body.get("description") == null ? "" : String.valueOf(body.get("description")).trim();
        if (description.length() > 500) throw new OoaException("CR.BAD_INPUT", "The description is up to 500 characters");
        String pid = id == null ? id("pol") : id;
        try {
            db.tx(() -> {
                if (id == null) db.update("INSERT INTO policies (id, name, kind, description, rules, folders, created, created_by, updated, updated_by) VALUES (?,?,?,?,?,?,?,?,?,?)",
                        pid, name, kind, description, JsonLite.write(rules), JsonLite.write(folders), now(), by.username(), now(), by.username());
                else db.update("UPDATE policies SET name = ?, description = ?, rules = ?, folders = ?, updated = ?, updated_by = ? WHERE id = ?",
                        name, description, JsonLite.write(rules), JsonLite.write(folders), now(), by.username(), pid);
                // the name and folder rows are unique: of two saves at once, the second fails here and nothing of it is kept
                db.update("DELETE FROM policy_names WHERE policy_id = ?", pid);
                db.update("INSERT INTO policy_names (name_key, policy_id) VALUES (?,?)", nameKey(name), pid);
                db.update("DELETE FROM policy_folders WHERE policy_id = ?", pid);
                for (String f : folders) db.update("INSERT INTO policy_folders (kind, folder, policy_id) VALUES (?,?,?)", kind, f, pid);
                addVersion(pid, name, kind, description, JsonLite.write(rules), JsonLite.write(folders), by.username(), note);
                return null;
            });
        } catch (OoaException e) {
            if (!"CR.CONFLICT".equals(e.code())) throw e;
            throw new OoaException("CR.CONFLICT", "Someone saved a policy with this name or one of these folders at the same time", "Open the policies again and check which policy has the folder.");
        }
        // the Audit trail keeps each field as it was and as it is now (was is empty for a new policy)
        Map<String, Object> changes = new LinkedHashMap<>();
        wasNow(changes, "name", old == null ? null : old.get("name"), name);
        wasNow(changes, "kind", old == null ? null : old.get("kind"), kind);
        wasNow(changes, "folders", old == null ? null : JsonLite.parse((String) old.get("folders")), folders);
        wasNow(changes, "description", old == null ? null : old.get("description"), description);
        wasNow(changes, "rules", old == null ? null : JsonLite.parse((String) old.get("rules")), rules);
        if (note != null) changes.put("note", note);
        ctx.audit(by.username(), id == null ? "policy.create" : "policy.update", "policy", pid, changes, "ok", ip);
        return get(by, pid);
    }

    private void addVersion(String pid, String name, String kind, String description, String rules, String folders, String by, String note) {
        db.update("INSERT INTO policy_versions (policy_id, version, name, kind, description, rules, folders, saved, saved_by, note) VALUES (?,?,?,?,?,?,?,?,?,?)",
                pid, currentVersion(pid) + 1, name, kind, description, rules, folders, now(), by, note);
    }

    /**
     * Manage review PO1: a folder was renamed or moved (inside the rename's transaction). Every policy naming it, or a
     * folder below it, names the new path; a stale entry of another policy of the same kind for the new path (a folder
     * that did not exist) gives way. Each changed policy gets a version and an Audit trail entry.
     */
    @SuppressWarnings("unchecked")
    void folderRenamed(String from, String to) {
        Set<String> ids = new LinkedHashSet<>();
        for (Map<String, Object> r : db.query("SELECT policy_id FROM policy_folders WHERE folder = ? OR folder LIKE ?", from, likeBelow(from))) ids.add((String) r.get("policy_id"));
        for (String pid : ids) {
            Map<String, Object> p = db.one("SELECT name, kind, description, rules, folders FROM policies WHERE id = ?", pid);
            if (p == null) continue;
            List<String> was = new ArrayList<>(), now = new ArrayList<>();
            for (Object o : (List<Object>) JsonLite.parse((String) p.get("folders"))) was.add(String.valueOf(o));
            for (String f : was) {
                String m = com.oneofficeautomation.controlroom.repository.FolderRenameHooks.moved(f, from, to);
                String nf = m == null ? f : m;
                if (!now.contains(nf)) now.add(nf);
            }
            if (now.equals(was)) continue;
            for (String f : was) {
                String nf = com.oneofficeautomation.controlroom.repository.FolderRenameHooks.moved(f, from, to);
                if (nf == null) continue;
                db.update("DELETE FROM policy_folders WHERE kind = ? AND folder = ? AND policy_id = ?", p.get("kind"), f, pid);
                Map<String, Object> other = db.one("SELECT policy_id FROM policy_folders WHERE kind = ? AND folder = ?", p.get("kind"), nf);
                if (other != null) dropFolder((String) other.get("policy_id"), nf, from, to);
                db.update("INSERT INTO policy_folders (kind, folder, policy_id) VALUES (?,?,?)", p.get("kind"), nf, pid);
            }
            db.update("UPDATE policies SET folders = ? WHERE id = ?", JsonLite.write(now), pid);
            String note = "folder " + from + " moved to " + to;
            addVersion(pid, (String) p.get("name"), (String) p.get("kind"), (String) p.get("description"), (String) p.get("rules"), JsonLite.write(now), "system", note);
            Map<String, Object> changes = new LinkedHashMap<>();
            wasNow(changes, "folders", was, now);
            changes.put("note", note);
            ctx.audit("system", "policy.folders_moved", "policy", pid, changes, "ok", null);
        }
    }

    /** Takes a stale folder (one that did not exist) out of a policy, when a moved folder now has that path. */
    @SuppressWarnings("unchecked")
    private void dropFolder(String pid, String folder, String from, String to) {
        Map<String, Object> p = db.one("SELECT name, kind, description, rules, folders FROM policies WHERE id = ?", pid);
        db.update("DELETE FROM policy_folders WHERE kind = ? AND folder = ? AND policy_id = ?", p == null ? "" : p.get("kind"), folder, pid);
        if (p == null) return;
        List<Object> was = (List<Object>) JsonLite.parse((String) p.get("folders"));
        List<Object> now = new ArrayList<>(was);
        now.remove(folder);
        db.update("UPDATE policies SET folders = ? WHERE id = ?", JsonLite.write(now), pid);
        String note = "folder " + folder + " taken out: " + from + " moved there and keeps its own policy";
        addVersion(pid, (String) p.get("name"), (String) p.get("kind"), (String) p.get("description"), (String) p.get("rules"), JsonLite.write(now), "system", note);
        Map<String, Object> changes = new LinkedHashMap<>();
        wasNow(changes, "folders", was, now);
        changes.put("note", note);
        ctx.audit("system", "policy.folders_moved", "policy", pid, changes, "ok", null);
    }

    public void delete(User by, String id, String ip) {
        ctx.require(by, "settings.manage", "change policies");
        if (DEFAULT_ID.equals(id)) throw new OoaException("CR.BAD_INPUT", "The default code analysis policy cannot be deleted", "Change its rules instead.");
        Map<String, Object> r = db.one("SELECT name, kind, description, rules, folders FROM policies WHERE id = ?", id);
        if (r == null) throw notFound("Policy " + id);
        db.tx(() -> {
            db.update("DELETE FROM policies WHERE id = ?", id);
            db.update("DELETE FROM policy_folders WHERE policy_id = ?", id);
            db.update("DELETE FROM policy_names WHERE policy_id = ?", id);
            db.update("DELETE FROM policy_versions WHERE policy_id = ?", id);
            return null;
        });
        // what was deleted, in full, so the Audit trail can tell what the folders lost
        Map<String, Object> gone = new LinkedHashMap<>();
        gone.put("name", r.get("name"));
        gone.put("kind", r.get("kind"));
        gone.put("folders", JsonLite.parse((String) r.get("folders")));
        gone.put("description", r.get("description"));
        gone.put("rules", JsonLite.parse((String) r.get("rules")));
        ctx.audit(by.username(), "policy.delete", "policy", id, gone, "ok", ip);
    }

    /** The policy of a kind for a folder: its own, or the nearest folder's above it; null when there is none. */
    public Map<String, Object> find(String kind, String folder) {
        String pid = findId(kind, folder);
        if (pid == null) return null;
        Map<String, Object> r = db.one("SELECT id, name, kind, description, rules, folders, created, created_by, updated, updated_by FROM policies WHERE id = ?", pid);
        return r == null ? null : row(r);
    }

    /** The id of the policy of a kind for a folder (its own, or the nearest folder's above it), from the folder rows. */
    String findId(String kind, String folder) {
        for (String f = folder == null ? "" : folder; ; f = ModuleContext.folderOf(f)) {
            Map<String, Object> r = db.one("SELECT policy_id FROM policy_folders WHERE kind = ? AND folder = ?", kind, f);
            if (r != null) return (String) r.get("policy_id");
            if (f.isEmpty()) return null;
        }
    }

    /**
     * AI guardrails as saved: mask (personal data always masked, whatever an AI step says), models (the model connections
     * agents may use; empty: any) and content (how answers are checked for harmful content: off, log or block).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> cleanGuardrails(Map<String, Object> in) {
        Map<String, Object> g = new LinkedHashMap<>();
        g.put("mask", !Boolean.FALSE.equals(in.get("mask")));
        // the kinds of personal data masked (all by default)
        List<String> kinds = new ArrayList<>();
        if (in.get("mask_kinds") instanceof List<?> l) for (Object o : l) {
            String k = String.valueOf(o);
            if (!MASK_KINDS.contains(k)) throw new OoaException("CR.BAD_INPUT", "Personal data kinds: " + MASK_KINDS);
            if (!kinds.contains(k)) kinds.add(k);
        }
        if ((Boolean) g.get("mask") && in.containsKey("mask_kinds") && kinds.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Tick at least one kind of personal data to mask, or switch masking off");
        g.put("mask_kinds", kinds.isEmpty() ? MASK_KINDS : kinds);
        List<String> models = new ArrayList<>();
        if (in.get("models") instanceof List<?> l) for (Object o : l) {
            String n = String.valueOf(o);
            if (db.one("SELECT name FROM model_connections WHERE name = ?", n) == null)
                throw new OoaException("CR.BAD_INPUT", "There is no model connection named '" + n + "'", "Pick models from Model connections.");
            if (!models.contains(n)) models.add(n);
        }
        g.put("models", models);
        String content = in.get("content") == null ? "off" : String.valueOf(in.get("content"));
        if (!Set.of("off", "log", "block").contains(content)) throw new OoaException("CR.BAD_INPUT", "The content check is off, log or block");
        g.put("content", content);
        // toxicity: prompts and answers of every AI step rated offline (threats, self-harm, hate, insults, swearing), for any model provider
        Map<String, Object> tox = in.get("toxicity") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        String action = tox.get("action") == null ? "off" : String.valueOf(tox.get("action"));
        if (!Set.of("off", "log", "block").contains(action)) throw new OoaException("CR.BAD_INPUT", "The toxicity check is off, log or block");
        String level = tox.get("level") == null ? "medium" : String.valueOf(tox.get("level"));
        if (!Set.of("low", "medium", "high").contains(level)) throw new OoaException("CR.BAD_INPUT", "The toxicity level is low, medium or high");
        List<String> terms = new ArrayList<>();
        if (tox.get("terms") instanceof List<?> l) for (Object o : l) { String t = String.valueOf(o).strip(); if (!t.isEmpty() && !terms.contains(t)) terms.add(t); }
        if (terms.size() > 500) throw new OoaException("CR.BAD_INPUT", "At most 500 blocked terms");
        g.put("toxicity", Map.of("action", action, "level", level, "terms", terms));
        // Phase 4.7 (Q10): the offline prompt-injection check of AI agent steps: off, log (a guardrail line) or block (the step stops)
        String injection = in.get("injection") == null ? "off" : String.valueOf(in.get("injection"));
        if (!Set.of("off", "log", "block").contains(injection)) throw new OoaException("CR.BAD_INPUT", "The prompt-injection check is off, log or block");
        g.put("injection", injection);
        // Q11: tool-call rules, the first that matches a tool decides; "ask" goes to the step's approvers, else these
        g.put("tool_rules", cleanToolRules(in.get("tool_rules")));
        g.put("approvers", cleanApprovers(in.get("approvers")));
        g.put("data_regions", cleanRegions(in.get("data_regions")));
        return g;
    }

    /**
     * 4.8 (Q14): the data regions where the folder's AI steps may send data (empty: any), as written on model
     * connections; an open list, so any place name in any language is accepted, at most 50.
     */
    static List<String> cleanRegions(Object in) {
        List<String> out = new ArrayList<>();
        if (in instanceof List<?> l) for (Object o : l) {
            String r = String.valueOf(o).strip();
            if (r.isEmpty()) continue;
            if (!r.matches("^[\\p{L}\\p{N} ._()/,'&-]{1,60}$"))
                throw new OoaException("CR.BAD_INPUT", "'" + (r.length() > 60 ? r.substring(0, 60) : r) + "' is not a data region name", "Use letters, digits, spaces and . , ( ) / ' & - (at most 60).");
            if (out.stream().noneMatch(r::equalsIgnoreCase)) out.add(r);
        }
        if (out.size() > 50) throw new OoaException("CR.BAD_INPUT", "At most 50 data regions");
        return out;
    }

    /** What a tool rule may do with a call: allow it, log it, block it (the step stops) or ask a person first. */
    public static final List<String> TOOL_ACTIONS = List.of("allow", "log", "block", "ask");

    /**
     * Q11: tool rules as saved: [{tool, action}], at most 200. A tool is an agent id, an agent path or folder,
     * mcp:NAME, mcp:*, a2a:NAME, a2a:*, knowledge, form, or * for every tool.
     */
    static List<Map<String, Object>> cleanToolRules(Object v) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!(v instanceof List<?> l)) return out;
        for (Object o : l) {
            if (!(o instanceof Map<?, ?> r)) continue;
            String tool = r.get("tool") == null ? "" : String.valueOf(r.get("tool")).strip();
            String action = r.get("action") == null ? "" : String.valueOf(r.get("action")).strip();
            if (tool.isEmpty() && action.isEmpty()) continue;   // an empty row of the editor
            if (tool.isEmpty() || tool.length() > 300) throw new OoaException("CR.BAD_INPUT", "Each tool rule names a tool (up to 300 characters)",
                    "Name an agent id, path or folder, mcp:NAME, a2a:NAME, knowledge, form, or * for every tool.");
            if (!TOOL_ACTIONS.contains(action)) throw new OoaException("CR.BAD_INPUT", "A tool rule's action is allow, log, block or ask, not '" + action + "'");
            if ((tool.startsWith("mcp:") || tool.startsWith("a2a:")) && tool.length() == 4) throw new OoaException("CR.BAD_INPUT", "Name the tool after " + tool + " (or * for all of them)");
            out.add(new LinkedHashMap<>(Map.of("tool", tool, "action", action)));
        }
        if (out.size() > 200) throw new OoaException("CR.BAD_INPUT", "At most 200 tool rules");
        return out;
    }

    /** Approvers as saved: user:NAME and role:NAME, separated by commas (empty: none). */
    static String cleanApprovers(Object v) {
        String s = v == null ? "" : String.valueOf(v).strip();
        if (s.isEmpty()) return "";
        List<String> parts = new ArrayList<>();
        for (String p : s.split(",")) {
            String t = p.strip();
            if (t.isEmpty()) continue;
            if (!t.matches("^(user|role):[^,\\s][^,]{0,99}$")) throw new OoaException("CR.BAD_INPUT", "Approvers are user:NAME or role:NAME, separated by commas, not '" + t + "'",
                    "For example role:supervisor, user:maria.");
            parts.add(t);
        }
        return String.join(", ", parts);
    }

    /**
     * What an AI guardrails policy stopped over the last days (30), or between from and to (ISO times or dates): the steps
     * it stopped (a model not allowed, an answer flagged), latest first, and the personal data it masked by kind, for the
     * agents whose folders it applies to.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> stopped(User by, String id, Map<String, String> q) {
        ctx.require(by, "settings.manage", "see what a policy stopped");
        Map<String, Object> p = get(by, id);
        if (!"ai".equals(p.get("kind"))) throw new OoaException("CR.BAD_INPUT", "Only AI guardrails stop steps");
        java.time.Instant until = q.get("to") == null || q.get("to").isBlank() ? now() : instant(q.get("to"), true);
        java.time.Instant since = q.get("from") == null || q.get("from").isBlank() ? until.minus(java.time.Duration.ofDays(Math.max(1, Math.min(365, intOr(q.get("days"), 30)))))
            : instant(q.get("from"), false);
        if (since.isAfter(until)) throw new OoaException("CR.BAD_INPUT", "The start of the period is after its end");
        Map<String, Boolean> mine = new HashMap<>();   // agent path -> this policy applies to it
        java.util.function.Predicate<String> applies = path -> mine.computeIfAbsent(path, x -> id.equals(findId("ai", ModuleContext.folderOf(x))));
        List<Map<String, Object>> steps = new ArrayList<>();
        int total = 0;
        Map<String, Long> masked = new TreeMap<>();
        long calls = 0;
        // Manage review PO2: the database picks the runs and AI calls in the policy's folders, in the period, with a stop
        // code; Java only checks that no nearer folder has its own policy
        List<Object> folderParams = new ArrayList<>();
        StringBuilder inFolders = new StringBuilder();
        for (Object f : (List<Object>) p.get("folders")) {
            inFolders.append(inFolders.length() == 0 ? "" : " OR ").append("bot_path LIKE ?");
            folderParams.add(likeBelow(String.valueOf(f)));
        }
        if (folderParams.isEmpty()) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("stopped", steps); out.put("stopped_total", 0); out.put("masked", masked); out.put("calls_masked", 0L);
            return out;
        }
        StringBuilder codes = new StringBuilder();
        List<Object> params = new ArrayList<>(List.of(since, until));
        params.addAll(folderParams);
        for (String c : new TreeSet<>(STOPS)) { codes.append(codes.length() == 0 ? "" : " OR ").append("error LIKE ?"); params.add("%\"" + c + "\"%"); }
        String where = "status = 'failed' AND created >= ? AND created < ? AND error IS NOT NULL AND (" + inFolders + ") AND (" + codes + ")";
        for (Map<String, Object> r : db.query("SELECT id, bot_path, created, error FROM runs WHERE " + where + " ORDER BY created DESC", params.toArray())) {
            String path = (String) r.get("bot_path");
            if (!applies.test(path)) continue;
            Object e;
            try { e = JsonLite.parse(String.valueOf(r.get("error"))); } catch (IllegalArgumentException x) { continue; }
            if (!(e instanceof Map<?, ?> em) || !STOPS.contains(String.valueOf(em.get("code")))) continue;
            total++;
            if (steps.size() < 50) steps.add(Map.of("run_id", r.get("id"), "agent", path, "created", String.valueOf(r.get("created")), "code", String.valueOf(em.get("code")),
                "message", String.valueOf(em.get("message"))));
        }
        List<Object> callParams = new ArrayList<>(List.of(since, until));
        callParams.addAll(folderParams);
        where = "ts >= ? AND ts < ? AND masked IS NOT NULL AND (" + inFolders + ")";
        for (Map<String, Object> c : db.query("SELECT bot_path, masked FROM ai_calls WHERE " + where, callParams.toArray())) {
            if (c.get("bot_path") == null || !applies.test((String) c.get("bot_path"))) continue;
            Object m;
            try { m = JsonLite.parse(String.valueOf(c.get("masked"))); } catch (IllegalArgumentException x) { continue; }
            if (!(m instanceof Map<?, ?> mm) || mm.isEmpty()) continue;
            calls++;
            for (var e : ((Map<String, Object>) mm).entrySet()) if (e.getValue() instanceof Number n) masked.merge(e.getKey(), n.longValue(), Long::sum);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("stopped", steps); out.put("stopped_total", total); out.put("masked", masked); out.put("calls_masked", calls);
        return out;
    }

    /** The AI guardrails for an agent, by its folder, with the policy's name, as sent with its runs; null when there are none. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> guardrailsFor(String agentPath) {
        Map<String, Object> p = find("ai", ModuleContext.folderOf(agentPath == null ? "" : agentPath));
        if (p == null) return null;
        Map<String, Object> g = new LinkedHashMap<>((Map<String, Object>) p.get("rules"));
        g.put("name", p.get("name"));
        if (g.get("tool_rules") instanceof List<?> l && !l.isEmpty()) g.put("tool_rules", withAgents((List<Map<String, Object>>) l));
        return g;
    }

    /**
     * Q11: tool rules as a run receives them. A runner knows tool agents by id only, so a rule that names an agent path or
     * a folder gets the ids of the agents it covers (agents), looked up when the run starts.
     */
    List<Map<String, Object>> withAgents(List<Map<String, Object>> rules) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rules) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            String tool = String.valueOf(r.get("tool"));
            if (agentPathOrFolder(tool)) {
                String t = tool.replaceAll("/+$", "");
                List<String> ids = new ArrayList<>();
                for (Map<String, Object> b : db.query("SELECT bot_id, path FROM bots WHERE deleted_at IS NULL AND (path = ? OR path = ? OR path LIKE ?)",
                        t, t + ".flow.json", t + "/%")) {   // a _ or % in the name may match more; the check below keeps only real ones
                    String path = String.valueOf(b.get("path"));
                    if ((path.equals(t) || path.equals(t + ".flow.json") || path.startsWith(t + "/")) && b.get("bot_id") != null && !ids.contains(String.valueOf(b.get("bot_id"))))
                        ids.add(String.valueOf(b.get("bot_id")));
                }
                m.put("agents", ids);
            }
            out.add(m);
        }
        return out;
    }

    /** Whether a tool rule names agents by path or folder (rather than an id, an outside tool, knowledge, form or *). */
    static boolean agentPathOrFolder(String tool) {
        return !(tool.startsWith("mcp:") || tool.startsWith("a2a:") || Set.of("knowledge", "form", "*").contains(tool)) && (tool.contains("/") || tool.endsWith(".flow.json"));
    }

    private Map<String, Object> defaultPolicy() {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("id", DEFAULT_ID);
        d.put("name", DEFAULT_NAME);
        d.put("kind", "code");
        d.put("description", "Rules for every folder without its own code analysis policy.");
        d.put("rules", codeAnalysis.policy());
        d.put("folders", List.of());
        d.put("built_in", true);
        Map<String, Object> row = db.one("SELECT updated, updated_by FROM code_policy WHERE id = 1");
        if (row != null) { d.put("updated", row.get("updated")); d.put("updated_by", row.get("updated_by")); }
        return d;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> row(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>(r);
        Map<String, Object> saved = (Map<String, Object>) JsonLite.parse((String) r.get("rules"));
        m.put("rules", "code".equals(r.get("kind")) ? CodeAnalysis.effective(saved) : saved);
        m.put("folders", JsonLite.parse((String) r.get("folders")));
        m.put("built_in", false);
        return m;
    }

    /** Adds {key: {was, now}} to an Audit trail entry's details. */
    static void wasNow(Map<String, Object> details, String key, Object was, Object now) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("was", was);
        m.put("now", now);
        details.put(key, m);
    }

    private static int intOr(String v, int dflt) { try { return v == null ? dflt : Integer.parseInt(v.trim()); } catch (NumberFormatException e) { return dflt; } }
}
