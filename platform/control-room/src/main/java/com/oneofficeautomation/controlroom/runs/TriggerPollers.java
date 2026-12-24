package com.oneofficeautomation.controlroom.runs;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.GraphMailSource;
import com.oneofficeautomation.controlroom.ImapMailSource;
import com.oneofficeautomation.controlroom.JsonPath;
import com.oneofficeautomation.controlroom.MailSource;
import com.oneofficeautomation.controlroom.NetGuard;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

/**
 * Server-side triggers: One CommandCenter polls mailboxes (IMAP, Microsoft 365 Outlook), ServiceNow tables and any
 * HTTP endpoint on each trigger's interval, and starts the trigger's agent once per new message, record or item.
 * Progress is kept in the trigger row: last_hash is the cursor (last UID, received time or update time), and the
 * universal poller keeps short hashes of the item ids it has seen in its config under "_seen".
 */
public final class TriggerPollers {
    static final int MAX_EVENTS = 50, MAX_SEEN = 300;
    private final ControlRoom cr;
    private final Map<String, Long> nextDue = new ConcurrentHashMap<>();
    private final Set<String> busy = ConcurrentHashMap.newKeySet();
    private final ExecutorService pool = Executors.newFixedThreadPool(4, r -> { Thread t = new Thread(r, "ooa-cr-poller"); t.setDaemon(true); return t; });
    /** Opens the mailbox of an email or outlook trigger; replaced in tests. */
    Function<Map<String, Object>, MailSource> mailSources = this::openMail;

    /** The trigger, its config and a way to read the vault references it names. */
    private record Ctx(Map<String, Object> trigger, Map<String, Object> config) {}

    public TriggerPollers(ControlRoom cr) { this.cr = cr; }

    /** One poll result: the new cursor, the payloads to fire for, and (universal poller) the ids seen. */
    public record Poll(String cursor, List<Map<String, Object>> payloads, List<String> seen) {}

    /** Called by the server clock: starts the polls that are due, at most one at a time per trigger. */
    public void tick() {
        long now = System.currentTimeMillis();
        for (Map<String, Object> t : cr.db.query("SELECT id, kind, config FROM triggers WHERE enabled = TRUE AND kind IN ('email', 'outlook', 'servicenow', 'http_poll')")) {
            String id = (String) t.get("id");
            if (nextDue.getOrDefault(id, 0L) > now || busy.contains(id)) continue;
            int every = ((Number) config(t).getOrDefault("interval_seconds", TriggerKinds.DEFAULT_INTERVAL)).intValue();
            nextDue.put(id, now + every * 1000L);
            busy.add(id);
            pool.submit(() -> { try { pollNow(id); } catch (RuntimeException ignored) { } finally { busy.remove(id); } });
        }
        try { retryDue(); } catch (RuntimeException ignored) { /* the next tick tries again */ }
        try { releaseDue(); } catch (RuntimeException ignored) { /* run review S21: the next tick tries again */ }
    }

    // ---------- run review S15: events whose run could not start ----------

    /** Tries again after 1, 5, 15 and 60 minutes; after the last, the event is set aside (status dead) until someone acts. */
    static final long[] RETRY_MINUTES = {1, 5, 15, 60};
    static final int MAX_EVENT = 70_000;   // encrypted, it fits the 100,000-character column

    /** Keeps an event whose run could not start, to try again; false when it is too large to keep. */
    public boolean keep(Map<String, Object> t, Map<String, Object> event, String source, String error) {
        String json = JsonLite.write(event);
        if (json.length() > MAX_EVENT) return false;
        String pid = ControlRoom.id("tpe");
        // the event (an email, a record) is kept encrypted, bound to this row, and only until it starts or is set aside
        try (com.oneofficeautomation.controlroom.Vault.Held held = cr.vault.hold()) {   // manage review V3: no key rotation between encrypt and store
            cr.db.update("INSERT INTO trigger_pending (id, trigger_id, created, event, attempts, next_try, last_error, status, source) VALUES (?,?,?,?,?,?,?,?,?)",
                    pid, t.get("id"), ControlRoom.now(), cr.vault.encrypt(json, "trigger_pending:" + pid), 1, ControlRoom.now().plus(java.time.Duration.ofMinutes(RETRY_MINUTES[0])), clip(error), "retry",
                    source == null ? null : source.length() > 60 ? source.substring(0, 60) : source);
        }
        return true;
    }

    /**
     * Run review S21: keeps an event until a time: held (active hours, too many runs) or batch (gathered into one run).
     * Held events start then as usual; a batch starts one run with every event of the trigger's batch.
     */
    public void hold(Map<String, Object> t, Map<String, Object> event, String source, String why, Instant until, String status) {
        String json = JsonLite.write(event);
        if (json.length() > MAX_EVENT) throw new OoaException("TRIGGER.EVENT_TOO_LARGE", "The event is too large to keep until the trigger may start a run",
                "Send a smaller event, or raise the trigger's runs-at-once limit so it starts a run at once instead of keeping the event.");
        String pid = ControlRoom.id("tpe");
        try (com.oneofficeautomation.controlroom.Vault.Held held = cr.vault.hold()) {   // manage review V3: no key rotation between encrypt and store
            cr.db.update("INSERT INTO trigger_pending (id, trigger_id, created, event, attempts, next_try, last_error, status, source) VALUES (?,?,?,?,?,?,?,?,?)",
                    pid, t.get("id"), ControlRoom.now(), cr.vault.encrypt(json, "trigger_pending:" + pid), 0, until, clip(why), status,
                    source == null ? null : source.length() > 60 ? source.substring(0, 60) : source);
        }
    }

    /** Run review S21: starts the held events and gathered batches that are due. */
    @SuppressWarnings("unchecked")
    public int releaseDue() {
        int started = 0;
        Instant now = ControlRoom.now();
        for (Map<String, Object> p : cr.db.query("SELECT id FROM trigger_pending WHERE status = 'held' AND next_try <= ? ORDER BY next_try LIMIT 50", now)) {
            // claimed by moving it to the retry list: retry() starts it (or holds it again: a new row) and removes this one
            if (cr.db.update("UPDATE trigger_pending SET status = 'retry', attempts = 0 WHERE id = ? AND status = 'held'", p.get("id")) == 1 && retry((String) p.get("id"))) started++;
        }
        for (Map<String, Object> g : cr.db.query("SELECT DISTINCT trigger_id FROM trigger_pending WHERE status = 'batch' AND next_try <= ?", now)) {
            String tid = (String) g.get("trigger_id");
            List<Map<String, Object>> rows = cr.db.query("SELECT id, event, source FROM trigger_pending WHERE trigger_id = ? AND status = 'batch' ORDER BY created LIMIT 1000", tid);
            List<Object> events = new ArrayList<>();
            List<Object> ids = new ArrayList<>();
            for (Map<String, Object> r : rows) {
                if (cr.db.update("UPDATE trigger_pending SET status = 'batching' WHERE id = ? AND status = 'batch'", r.get("id")) != 1) continue;
                ids.add(r.get("id"));
                try { events.add(JsonLite.parse(cr.vault.decrypt(String.valueOf(r.get("event")), "trigger_pending:" + r.get("id")))); } catch (RuntimeException unreadable) { /* skipped */ }
            }
            if (ids.isEmpty()) continue;
            Map<String, Object> t = cr.db.one("SELECT * FROM triggers WHERE id = ?", tid);
            Map<String, Object> event = new LinkedHashMap<>();
            if (!events.isEmpty() && events.get(0) instanceof Map<?, ?> first) event.putAll((Map<String, Object>) first);   // the first event's values, as one event would give
            event.put("events", events);
            event.put("event_count", events.size());
            try {
                if (t != null) { cr.fireTrigger(t, event, "batch:" + tid, null, true); started++; }
                for (Object id : ids) cr.db.update("DELETE FROM trigger_pending WHERE id = ?", id);
            } catch (OoaException e) {
                // the gathered run is kept as one event to try again, as any event whose run could not start
                for (Object id : ids) cr.db.update("DELETE FROM trigger_pending WHERE id = ?", id);
                if (t != null) keep(t, event, "batch:" + tid, e.getMessage());
            }
        }
        return started;
    }

    /** Starts the kept events that are due (at most 50 a tick); each is claimed first, so two servers do not start it twice. */
    @SuppressWarnings("unchecked")
    public int retryDue() {
        int started = 0;
        Instant now = ControlRoom.now();
        for (Map<String, Object> p : cr.db.query("SELECT id, trigger_id, next_try FROM trigger_pending WHERE status = 'retry' AND next_try <= ? ORDER BY next_try LIMIT 50", now)) {
            if (cr.db.update("UPDATE trigger_pending SET next_try = ? WHERE id = ? AND status = 'retry' AND next_try = ?", now.plus(java.time.Duration.ofMinutes(10)), p.get("id"), Instant.parse(String.valueOf(p.get("next_try")))) != 1) continue;
            if (retry((String) p.get("id"))) started++;
        }
        return started;
    }

    /** Someone asked to try a kept event again now. */
    public boolean retryNow(String pendingId) {
        cr.db.update("UPDATE trigger_pending SET next_try = ? WHERE id = ?", ControlRoom.now().plus(java.time.Duration.ofMinutes(10)), pendingId);
        return retry(pendingId);
    }

    /** Starts one kept event now; true when its run started (the event is then gone). */
    @SuppressWarnings("unchecked")
    boolean retry(String pendingId) {
        Map<String, Object> p = cr.db.one("SELECT * FROM trigger_pending WHERE id = ?", pendingId);
        if (p == null) return false;
        Map<String, Object> t = cr.db.one("SELECT * FROM triggers WHERE id = ?", p.get("trigger_id"));
        if (t == null) { cr.db.update("DELETE FROM trigger_pending WHERE id = ?", pendingId); return false; }
        if (!Boolean.TRUE.equals(t.get("enabled"))) {   // a paused trigger keeps its events for when it is resumed
            cr.db.update("UPDATE trigger_pending SET next_try = ? WHERE id = ?", ControlRoom.now().plus(java.time.Duration.ofMinutes(RETRY_MINUTES[0])), pendingId);
            return false;
        }
        try {
            cr.fireTrigger(t, (Map<String, Object>) JsonLite.parse(cr.vault.decrypt(String.valueOf(p.get("event")), "trigger_pending:" + pendingId)), (String) p.get("source"), null);
            cr.db.update("DELETE FROM trigger_pending WHERE id = ?", pendingId);
            return true;
        } catch (OoaException e) {
            int attempts = ((Number) p.get("attempts")).intValue() + 1;
            boolean dead = attempts > RETRY_MINUTES.length;
            cr.db.update("UPDATE trigger_pending SET attempts = ?, last_error = ?, status = ?, next_try = ? WHERE id = ?", attempts, clip(e.getMessage()), dead ? "dead" : "retry",
                    dead ? null : ControlRoom.now().plus(java.time.Duration.ofMinutes(RETRY_MINUTES[attempts - 1])), pendingId);
            return false;
        }
    }

    /** Forget the schedule of a trigger, so it is polled at the next tick (after resume or a change). */
    public void reset(String id) { nextDue.remove(id); }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> config(Map<String, Object> t) {
        Object c = t.get("config");
        if (c == null || String.valueOf(c).isBlank()) return new LinkedHashMap<>();
        try { return new LinkedHashMap<>((Map<String, Object>) JsonLite.parse(String.valueOf(c))); } catch (RuntimeException e) { return new LinkedHashMap<>(); }
    }

    /**
     * Polls one trigger now and starts its agent once per new item. Returns how many runs started and the error, if
     * any; the error is also kept in last_error, and the cursor in last_hash.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> pollNow(String id) {
        Map<String, Object> t = cr.db.one("SELECT * FROM triggers WHERE id = ?", id);
        if (t == null) throw ControlRoom.notFound("Trigger");
        String kind = (String) t.get("kind");
        if (kind.equals("mail")) {   // its mail account is read for all its rules: Check now reads the account now
            Map<String, Object> r = cr.mailRouter.readNow(String.valueOf(config(t).get("mail_account")));
            return Map.of("fired", r.getOrDefault("delivered", 0), "error", String.valueOf(r.getOrDefault("error", "")));
        }
        if (TriggerKinds.pushed(kind))
            throw new OoaException("CR.BAD_TRIGGER", "Trigger " + id + " starts when its module reports the event: there is nothing to check", "Nothing to check by hand; the trigger starts when the module reports the event.");
        // run review S16: one check at a time per trigger, across servers (the clock and Check now), so no item starts twice
        Instant claimAt = ControlRoom.now();
        if (cr.db.update("UPDATE triggers SET polling_until = ? WHERE id = ? AND (polling_until IS NULL OR polling_until < ?)", claimAt.plus(java.time.Duration.ofMinutes(5)), id, claimAt) != 1) {
            Map<String, Object> busyNow = new LinkedHashMap<>();
            busyNow.put("fired", 0);
            busyNow.put("error", null);
            busyNow.put("busy", true);
            return busyNow;
        }
        try { return pollClaimed(id); }
        finally { cr.db.update("UPDATE triggers SET polling_until = NULL WHERE id = ?", id); }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> pollClaimed(String id) {
        Map<String, Object> t = cr.db.one("SELECT * FROM triggers WHERE id = ?", id);
        if (t == null) throw ControlRoom.notFound("Trigger");
        String kind = (String) t.get("kind");
        Map<String, Object> cfg = config(t);
        Ctx c = new Ctx(t, cfg);
        String cursor = (String) t.get("last_hash");
        boolean fireExisting = Boolean.TRUE.equals(cfg.get("fire_existing"));
        Poll p;
        try {
            if (kind.equals("servicenow")) NetGuard.check(cr, String.valueOf(cfg.get("instance_url")), "The ServiceNow instance");
            if (kind.equals("http_poll")) NetGuard.check(cr, String.valueOf(cfg.get("url")), "The watched address");
            p = switch (kind) {
                case "email", "outlook" -> pollMail(mailSources.apply(withSecrets(c)), cfg, cursor, fireExisting);
                case "servicenow" -> pollServiceNow(cfg, cursor, fireExisting, ref -> secret(c, ref));
                case "http_poll" -> pollHttp(cfg, cursor, (List<String>) cfg.getOrDefault("_seen", List.of()), fireExisting, ref -> secret(c, ref));
                default -> throw new OoaException("CR.BAD_TRIGGER", "Trigger " + id + " is not polled by One CommandCenter", "Use Check now only on triggers One CommandCenter checks itself.");
            };
        } catch (IOException | RuntimeException e) {
            String msg = e instanceof OoaException ? e.getMessage() : e instanceof java.net.http.HttpTimeoutException ? "The address did not answer in time"
                    : e instanceof java.net.ConnectException || e instanceof java.nio.channels.UnresolvedAddressException ? "The address could not be reached" + (e.getMessage() == null ? "" : ": " + e.getMessage())
                    : e instanceof IOException && e.getMessage() != null ? e.getMessage() : e.toString();
            cr.db.update("UPDATE triggers SET last_error = ? WHERE id = ?", clip(msg), id);
            return Map.of("fired", 0, "error", String.valueOf(msg));
        }
        String input = switch (kind) { case "servicenow" -> "trigger_record"; case "http_poll" -> "trigger_item"; default -> "trigger_email"; };
        int fired = 0, kept = 0;
        String error = null;
        for (Map<String, Object> payload : p.payloads()) {
            Map<String, Object> ev = new LinkedHashMap<>(payload);
            ev.put("kind", kind);
            ev.put("trigger_id", id);
            ev.put("trigger_name", t.get("name"));
            ev.put("time", Instant.now().toString());
            Map<String, Object> event = Map.of(input, payload, "trigger_event", ev);
            try { cr.fireTrigger(t, event, "trigger:" + id, null); fired++; }
            catch (OoaException e) {
                // run review S15: the cursor moves on, so the event is kept to try again instead of being lost
                error = "Could not start the agent: " + e.getMessage();
                if (keep(t, event, "trigger:" + id, e.getMessage())) kept++;
                else error += " (the event is too large to keep for another try)";
            }
        }
        if (p.seen() != null) { cfg.put("_seen", p.seen()); cr.db.update("UPDATE triggers SET config = ? WHERE id = ?", JsonLite.write(cfg), id); }
        cr.db.update("UPDATE triggers SET last_hash = ?, last_error = ? WHERE id = ?", clip64(p.cursor()), error == null ? null : clip(error), id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("fired", fired);
        out.put("error", error);
        if (kept > 0) out.put("kept", kept);
        return out;
    }

    private static String clip(String s) { return s == null ? null : s.length() > 1900 ? s.substring(0, 1900) : s; }
    private static String clip64(String s) { return s == null ? null : s.length() > 64 ? s.substring(0, 64) : s; }

    // ---------- vault ----------
    /** A vault secret for a server-side trigger: the trigger's owner must be a consumer of the vault folder, as for runs. */
    String secret(Ctx c, String ref) {
        Map<String, Object> t = c.trigger();
        String actor = "trigger:" + t.get("id") + " for " + t.get("created_by");
        String[] p = ref == null ? new String[0] : ref.split("/");
        Map<String, Object> l = p.length == 3 ? cr.db.one("SELECT * FROM lockers WHERE name = ?", p[0]) : null;
        Map<String, Object> u = cr.db.one("SELECT role FROM users WHERE username = ? AND enabled = TRUE", t.get("created_by"));
        if (l == null || u == null || !cr.consumes((String) t.get("created_by"), (String) u.get("role"), l)) {
            cr.audit.record(actor, "credential.read", "credential", ref, Map.of("trigger", t.get("id")), "denied", null);
            throw new OoaException("VAULT.DENIED", "'" + t.get("created_by") + "' may not use vault folder '" + (p.length > 0 ? p[0] : ref) + "'",
                    "Ask the vault folder owner to add the trigger's owner as a consumer.");
        }
        Map<String, Object> row = cr.db.one("SELECT ciphertext FROM credentials WHERE locker = ? AND name = ? AND attribute = ?", p[0], p[1], p[2]);
        if (row == null) { cr.audit.record(actor, "credential.read", "credential", ref, Map.of("trigger", t.get("id")), "not_found", null); throw new OoaException("VAULT.NOT_FOUND", "Credential '" + ref + "' not found", "Check the credential's name and folder in Manage > Credentials, and that the agent's user may use it."); }
        cr.audit.record(actor, "credential.read", "credential", ref, Map.of("trigger", t.get("id")), "ok", null);
        return cr.vault.decrypt((String) row.get("ciphertext"), ref);
    }

    /** A vault secret for a trigger, with the same rules as for polling (G6: a webhook's signature and header secrets). */
    public String triggerSecret(Map<String, Object> trigger, String ref) { return secret(new Ctx(trigger, config(trigger)), ref); }

    /** The trigger's config with its vault references resolved, for opening a mailbox. */
    private Map<String, Object> withSecrets(Ctx c) {
        Map<String, Object> m = new LinkedHashMap<>(c.config());
        m.put("kind", c.trigger().get("kind"));
        for (String k : List.of("password_ref", "token_ref", "client_secret_ref"))
            if (m.get(k) instanceof String ref) m.put(k.replace("_ref", ""), secret(c, ref));
        return m;
    }

    private MailSource openMail(Map<String, Object> m) {
        if ("email".equals(m.get("kind"))) NetGuard.check(cr, String.valueOf(m.get("host")), "The mail server");
        else if (m.get("login_url") instanceof String login && !login.isBlank()) NetGuard.check(cr, login, "The sign-in address");
        if ("email".equals(m.get("kind")))
            return new ImapMailSource((String) m.get("host"), ((Number) m.get("port")).intValue(), !Boolean.FALSE.equals(m.get("ssl")), (String) m.get("username"),
                    (String) m.get("password"), (String) m.getOrDefault("mail_folder", "INBOX"), 30_000);
        String token = (String) m.get("token");
        if (token == null && m.get("ms_signin") instanceof String signIn) token = signedIn(signIn);
        if (token == null) {
            try { token = GraphMailSource.clientCredentialsToken((String) m.get("login_url"), (String) m.get("tenant_id"), (String) m.get("client_id"), (String) m.get("client_secret"), (String) m.get("graph_scope")); }
            catch (IOException e) { throw new OoaException("CR.TRIGGER_SIGN_IN", "Microsoft sign-in failed: " + e.getMessage(), "Sign in to Microsoft again in the trigger's connection, or check that the app may still read the mailbox."); }
        }
        // national clouds (and tests) give Microsoft Graph's address once for the server: OOA_MICROSOFT_GRAPH_URL
        String graph = m.get("graph_url") instanceof String g && !g.isBlank() ? g : System.getProperty("ooa.microsoft.graph.url", System.getenv("OOA_MICROSOFT_GRAPH_URL"));
        return new GraphMailSource(graph == null || graph.isBlank() ? null : graph, (String) m.get("mailbox"), (String) m.get("mail_folder"), token);
    }

    /** A token from the trigger's "Sign in with Microsoft", while the person who signed in is still an active user. */
    private String signedIn(String signIn) {
        Map<String, Object> row = cr.microsoft.row(signIn);
        if (row == null) throw new OoaException("CR.MS_SIGNIN", "This trigger's Microsoft sign-in is not known", "Make the trigger again and choose Sign in with Microsoft.");
        if (cr.db.one("SELECT id FROM users WHERE username = ? AND enabled = TRUE", row.get("started_by")) == null)
            throw new OoaException("CR.MS_SIGNIN", "'" + row.get("started_by") + "', who signed in with Microsoft for this trigger, is not an active user",
                    "Make the trigger again and sign in with Microsoft as someone who is.");
        try { return cr.microsoft.accessToken(signIn); }
        catch (IOException e) { throw new OoaException("CR.TRIGGER_SIGN_IN", e.getMessage(), "Check that this server can reach Microsoft; the trigger tries again at its next check."); }
    }

    // ---------- pollers (static, tested with fakes) ----------
    public static Poll pollMail(MailSource src, Map<String, Object> cfg, String cursor, boolean fireExisting) throws IOException {
        MailSource.Batch b = src.fetch(cursor, fireExisting);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : b.messages()) if (MailSource.matches(m, cfg) && out.size() < MAX_EVENTS) out.add(m);
        return new Poll(b.cursor(), out, null);
    }

    /**
     * New or updated ServiceNow records matching the encoded query, oldest change first. The cursor is
     * "sys_updated_on|sys_id" of the last record handled (UTC, as the Table API returns it).
     */
    @SuppressWarnings("unchecked")
    public static Poll pollServiceNow(Map<String, Object> cfg, String cursor, boolean fireExisting, Function<String, String> secrets) throws IOException {
        String base = String.valueOf(cfg.get("instance_url")).replaceAll("/+$", "") + "/api/now/table/" + cfg.get("table");
        Map<String, String> headers = new LinkedHashMap<>();
        if (cfg.get("token_ref") instanceof String tr) headers.put("Authorization", "Bearer " + secrets.apply(tr));
        else headers.put("Authorization", "Basic " + Base64.getEncoder().encodeToString((cfg.get("username") + ":" + secrets.apply((String) cfg.get("password_ref"))).getBytes(StandardCharsets.UTF_8)));
        String q = cfg.get("query") instanceof String s && !s.isBlank() ? s + "^" : "";
        String common = "&sysparm_display_value=false&sysparm_exclude_reference_link=true";
        if (cursor == null || !cursor.contains("|")) {
            if (fireExisting) cursor = "1970-01-01 00:00:00|";
            else {
                Object r = PollHttp.getJson(base + "?sysparm_query=" + PollHttp.enc(q + "ORDERBYDESCsys_updated_on") + "&sysparm_limit=1&sysparm_fields=sys_id,sys_updated_on" + common, headers);
                List<Object> rows = r instanceof Map<?, ?> m && m.get("result") instanceof List<?> l ? (List<Object>) l : List.of();
                if (rows.isEmpty()) return new Poll("1970-01-01 00:00:00|", List.of(), null);
                Map<String, Object> top = (Map<String, Object>) rows.get(0);
                return new Poll(top.get("sys_updated_on") + "|" + top.get("sys_id"), List.of(), null);
            }
        }
        String ts = cursor.substring(0, cursor.indexOf('|')), lastId = cursor.substring(cursor.indexOf('|') + 1);
        Object r = PollHttp.getJson(base + "?sysparm_query=" + PollHttp.enc(q + "sys_updated_on>=" + ts + "^ORDERBYsys_updated_on^ORDERBYsys_id")
                + "&sysparm_limit=" + (MAX_EVENTS * 2) + common, headers);
        List<Object> rows = r instanceof Map<?, ?> m && m.get("result") instanceof List<?> l ? (List<Object>) l : List.of();
        List<Map<String, Object>> out = new ArrayList<>();
        String newCursor = cursor;
        for (Object o : rows) {
            Map<String, Object> rec = new LinkedHashMap<>((Map<String, Object>) o);
            String u = String.valueOf(rec.get("sys_updated_on")), sid = String.valueOf(rec.get("sys_id"));
            if (u.compareTo(ts) < 0 || (u.equals(ts) && sid.compareTo(lastId) <= 0)) continue;
            if (out.size() >= MAX_EVENTS) break;
            rec.put("change", String.valueOf(rec.get("sys_created_on")).equals(u) ? "new" : "updated");
            rec.put("table", cfg.get("table"));
            out.add(rec);
            newCursor = u + "|" + sid;
        }
        return new Poll(newCursor, out, null);
    }

    /** Universal poller: calls the URL, takes the items at items_path and fires once per item whose id_field is new. */
    public static Poll pollHttp(Map<String, Object> cfg, String cursor, List<String> seen, boolean fireExisting, Function<String, String> secrets) throws IOException {
        Map<String, String> headers = new LinkedHashMap<>();
        if (cfg.get("headers") instanceof Map<?, ?> h) h.forEach((k, v) -> headers.put(String.valueOf(k), String.valueOf(v)));
        if (cfg.get("auth_ref") instanceof String ar) headers.put("Authorization", "Bearer " + secrets.apply(ar));
        Object json = PollHttp.getJson(String.valueOf(cfg.get("url")), headers);
        List<Object> items = JsonPath.compile(String.valueOf(cfg.getOrDefault("items_path", "$"))).items(json);
        JsonPath idPath = JsonPath.compile(String.valueOf(cfg.get("id_field")));
        boolean baseline = cursor == null && !fireExisting;
        LinkedHashSet<String> known = new LinkedHashSet<>(seen == null ? List.of() : seen);
        List<Map<String, Object>> out = new ArrayList<>();
        String last = cursor;
        int missingIds = 0;
        for (Object item : items) {
            Object idv = idPath.first(item);
            if (idv == null) { missingIds++; continue; }
            String h = hash(String.valueOf(idv));
            last = h;
            if (!known.add(h) || baseline) continue;
            if (out.size() >= MAX_EVENTS) { known.remove(h); continue; }   // the rest fire at the next poll
            Map<String, Object> payload = new LinkedHashMap<>();
            if (item instanceof Map<?, ?> m) m.forEach((k, v) -> payload.put(String.valueOf(k), v)); else payload.put("value", item);
            payload.put("item_id", String.valueOf(idv));
            out.add(payload);
        }
        if (!items.isEmpty() && missingIds == items.size()) throw new IOException("No item has the id field '" + cfg.get("id_field") + "'");
        List<String> keep = new ArrayList<>(known);
        if (keep.size() > MAX_SEEN) keep = keep.subList(keep.size() - MAX_SEEN, keep.size());
        return new Poll(last == null ? "none" : last, out, keep);
    }

    static String hash(String id) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8)), 0, 8); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    public void stop() { pool.shutdownNow(); }
}
