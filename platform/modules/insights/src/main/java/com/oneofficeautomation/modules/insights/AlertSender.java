package com.oneofficeautomation.modules.insights;

import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * Monitor review AL10: alert posts to a webhook or to Microsoft Teams, kept in the database (alert_sends) before they
 * are sent, so none is lost when the server stops, and sent by the node that claims them. The event outbox of event
 * subscriptions (EventOutbox) is keyed to a subscription, so alerts keep their own table on the same pattern: claimed
 * for two minutes, tried again after 10 s, 1 min and 5 min (HTTP 408, 429, 5xx or no answer; other answers are
 * final), and the real outcome written on the alert (its delivery: "sent", or "failed" and why) and in its history.
 * Webhook posts are signed like event subscriptions: X-OOA-Signature is "sha256=" and the HMAC-SHA256, in hex, of
 * X-OOA-Timestamp, a dot and the body, keyed with the rule's signing secret (kept in the vault, AlertSecrets).
 * The address is read when the post is sent, never kept with it.
 */
public final class AlertSender {
    static final int ATTEMPTS = 4;
    static final long[] BACKOFF_SECONDS = {10, 60, 300};
    static final long CLAIM_SECONDS = 120;

    /** The answer to one attempt: delivered, the HTTP status (0: none), whether to try again, and why not. */
    public record Outcome(boolean ok, int status, boolean retry, String error) { }

    private final ModuleContext ctx;
    private final Db db;
    private final AlertSecrets secrets;
    private final AtomicBoolean running = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ooa-alert-sender"); t.setDaemon(true); return t; });
    /** Tests replace the poster (url, headers, body) -> outcome; null posts over HTTP. */
    volatile Poster poster;

    public interface Poster { Outcome post(String url, Map<String, String> headers, String body); }

    /** Tests: posts go to this instead of over HTTP (null: over HTTP again). */
    public void poster(Poster p) { this.poster = p; }

    public AlertSender(ModuleContext ctx, AlertSecrets secrets) { this.ctx = ctx; this.db = ctx.db(); this.secrets = secrets; }

    /** Keeps one post to send: target is webhook or teams:FOLDER/CREDENTIAL/ATTRIBUTE; purpose raised, cleared or test. */
    public String enqueue(String alertId, String ruleId, String target, String purpose, Map<String, Object> body) {
        String id = id("alsend");
        String json = JsonLite.write(body);
        if (json.length() > 99_000) json = json.substring(0, 99_000);
        db.update("INSERT INTO alert_sends (id, alert_id, rule_id, target, purpose, body, status, attempts, next_try, created) VALUES (?,?,?,?,?,?,?,?,?,?)",
                id, alertId, ruleId, target, purpose, json, "pending", 0, purpose.equals("test") ? null : purpose.equals("cleared") ? now() : now().plusSeconds(HOLD_SECONDS), now());   // a test is sent by the caller, not the clock
        return id;
    }

    /** A new alert's posts wait at most this long for its delivery to be stored (release), so their outcome is written over it, not under it. */
    private static final int HOLD_SECONDS = 30;

    /** The alert's delivery is stored: its new posts may go. */
    void release(String alertId) {
        db.update("UPDATE alert_sends SET next_try = ? WHERE alert_id = ? AND status = 'pending' AND attempts = 0 AND purpose <> 'test'", now(), alertId);
        sendDueInBackground();
    }

    /** Wakes the sender on its own thread (the clock calls this; one round at a time on this node). */
    public void sendDueInBackground() {
        if (!running.compareAndSet(false, true)) return;
        try { worker.submit(() -> { try { sendDue(); } catch (RuntimeException ignored) { /* the next round tries again */ } finally { running.set(false); } }); }
        catch (RuntimeException e) { running.set(false); }
    }

    /** Sends the posts that are due (at most 50 a round); returns how many were tried. */
    public int sendDue() {
        int n = 0;
        for (Map<String, Object> r : db.query("SELECT id FROM alert_sends WHERE status = 'pending' AND next_try <= ? ORDER BY created LIMIT 50", now())) {
            if (!claim((String) r.get("id"))) continue;
            attempt((String) r.get("id"));
            n++;
        }
        return n;
    }

    private boolean claim(String id) {
        Instant now = now();
        return db.update("UPDATE alert_sends SET claimed_until = ? WHERE id = ? AND status = 'pending' AND (claimed_until IS NULL OR claimed_until < ?)",
                now.plusSeconds(CLAIM_SECONDS), id, now) == 1;
    }

    /** Sends one post now (claimed, or for a test) and records what happened; returns the outcome. */
    public Outcome attempt(String id) {
        Map<String, Object> s = db.one("SELECT * FROM alert_sends WHERE id = ?", id);
        if (s == null) return new Outcome(false, 0, false, "gone");
        String target = String.valueOf(s.get("target")), body = String.valueOf(s.get("body"));
        Outcome o;
        try {
            String url;
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Content-Type", "application/json");
            if (target.startsWith("teams:")) {
                url = ctx.systemCredential(target.substring(6));
                if (url == null || !url.trim().startsWith("https://")) throw new OoaException("ALERT.TEAMS_ADDRESS", "The vault value " + target.substring(6) + " is not an https address",
                        "Keep the channel's Teams Workflows or incoming-webhook address (https) in that vault credential.");
                url = url.trim();
            } else {
                AlertSecrets.Webhook w = secrets.read(String.valueOf(s.get("rule_id")));
                if (w == null) throw new OoaException("ALERT.NO_WEBHOOK", "The rule no longer has a webhook", "Give the rule a webhook address again, or ignore this post.");
                url = secrets.address(w);
                String ts = String.valueOf(Instant.now().getEpochSecond());
                headers.put("User-Agent", "OOA-Alerts/1");
                headers.put("X-OOA-Event", "cleared".equals(s.get("purpose")) ? "alert.cleared" : "test".equals(s.get("purpose")) ? "alert.test" : "alert.raised");
                headers.put("X-OOA-Timestamp", ts);
                if (w.secret() != null) headers.put("X-OOA-Signature", "sha256=" + ModuleContext.webhookSignature(w.secret(), ts, body));
            }
            ctx.checkHost(url, target.startsWith("teams:") ? "The Teams address" : "The webhook");
            o = post(url, headers, body);
        } catch (OoaException e) {
            o = new Outcome(false, 0, false, e.getMessage());
        }
        record(s, o);
        return o;
    }

    private Outcome post(String url, Map<String, String> headers, String body) {
        Poster p = poster;
        if (p != null) return p.post(url, headers, body);
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20)).POST(HttpRequest.BodyPublishers.ofString(body));
            headers.forEach(b::header);
            int c = http.send(b.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
            if (c / 100 == 2) return new Outcome(true, c, false, null);
            return new Outcome(false, c, c == 408 || c == 429 || c >= 500, "The receiver answered HTTP " + c);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Outcome(false, 0, true, "Stopped while sending");
        } catch (Exception e) {
            return new Outcome(false, 0, true, "No answer: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    /** Writes the attempt: sent, due again, or failed; on a final answer, the alert's delivery and history say so. */
    private void record(Map<String, Object> s, Outcome o) { db.saveAll(() -> { recordNow(s, o); return null; }); }

    private void recordNow(Map<String, Object> s, Outcome o) {
        int attempts = ((Number) s.get("attempts")).intValue() + 1;
        String status = o.ok() ? "sent" : o.retry() && attempts < ATTEMPTS ? "pending" : "failed";
        Instant next = status.equals("pending") ? now().plusSeconds(BACKOFF_SECONDS[Math.min(attempts - 1, BACKOFF_SECONDS.length - 1)]) : null;
        String error = o.error() == null ? null : o.error().length() > 990 ? o.error().substring(0, 990) : o.error();
        db.update("UPDATE alert_sends SET status = ?, attempts = ?, next_try = ?, claimed_until = NULL, last_status = ?, last_error = ?, sent = ? WHERE id = ?",
                status, attempts, next, o.status() == 0 ? null : String.valueOf(o.status()), error, o.ok() ? now() : null, s.get("id"));
        if (status.equals("pending")) return;
        if ("test".equals(s.get("purpose"))) { ctx.audit("system", "alert.webhook", "alert_rule", String.valueOf(s.get("rule_id")), Map.of("to", String.valueOf(s.get("target")), "purpose", "test",
                "outcome", o.ok() ? "sent" : String.valueOf(error)), o.ok() ? "ok" : "failed", null); return; }
        String target = String.valueOf(s.get("target")), alertId = String.valueOf(s.get("alert_id"));
        String what = target.startsWith("teams:") ? "Teams " + target.substring(6) : "webhook";
        String text = o.ok() ? "sent" + (o.status() > 0 ? " (HTTP " + o.status() + ")" : "") : "failed after " + attempts + (attempts == 1 ? " attempt: " : " attempts: ") + error;
        ctx.audit("system", "alert.webhook", "alert", alertId, Map.of("to", what, "purpose", String.valueOf(s.get("purpose")), "outcome", text), o.ok() ? "ok" : "failed", null);
        if ("cleared".equals(s.get("purpose"))) { AlertActions.history(db, alertId, "system", "sent", what + " told it cleared: " + text); return; }
        AlertActions.history(db, alertId, "system", "sent", what + ": " + text);
        updateDelivery(alertId, target, o.ok(), text);
    }

    @SuppressWarnings("unchecked")
    private void updateDelivery(String alertId, String target, boolean ok, String text) {
        Map<String, Object> a = db.one("SELECT delivery FROM alerts WHERE id = ?", alertId);
        if (a == null) return;
        Map<String, Object> d = new LinkedHashMap<>();
        try { if (a.get("delivery") instanceof String j && !j.isBlank() && JsonLite.parse(j) instanceof Map<?, ?> m) d.putAll((Map<String, Object>) m); } catch (RuntimeException ignored) { }
        if (target.startsWith("teams:")) {
            String ref = target.substring(6);
            List<Object> waiting = new ArrayList<>(d.get("teams_waiting") instanceof List<?> l ? l : List.of());
            waiting.remove(ref);
            if (waiting.isEmpty()) d.remove("teams_waiting"); else d.put("teams_waiting", waiting);
            String key = ok ? "teams" : "not_teams";
            List<Object> to = new ArrayList<>(d.get(key) instanceof List<?> l ? l : List.of());
            if (!to.contains(ref)) to.add(ref);
            d.put(key, to);
            if (!ok) d.put("teams_note", "Teams " + ref + ": " + text);
        } else d.put("webhook", text);
        db.update("UPDATE alerts SET delivery = ? WHERE id = ?", JsonLite.write(d), alertId);
    }
}
