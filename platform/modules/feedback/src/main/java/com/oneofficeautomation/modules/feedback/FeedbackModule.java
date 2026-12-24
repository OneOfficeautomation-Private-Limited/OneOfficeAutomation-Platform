package com.oneofficeautomation.modules.feedback;

import com.oneofficeautomation.controlroom.ControlRoom;
import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.CommandCenterModule;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Send feedback (G3, 16 Dec 2026): Help > Send feedback opens a short form that files a request on the support portal
 * (its REST API, /api/v1/tickets) through a service key, with the version, page and workspace attached. The key and the
 * portal organisation are the server's, not a workspace's: environment settings OOA_FEEDBACK_KEY (a support portal API
 * key, "ooa_<id>_<secret>") and OOA_FEEDBACK_ORG (the organisation the requests are filed under), OOA_FEEDBACK_API for
 * another portal (default https://support.oneofficeautomation.com/api/v1). On the cloud they go in
 * /etc/ooa-cloud/ENV/ooa.env. Until both are set, or with the setting feedback_form_on = 0, the form is not offered
 * and the console opens the Help menu's feedback address instead.
 *
 * <p>What it adds: GET /api/feedback (whether the form is offered), POST /api/feedback (send), table feedback_sent (who
 * sent what when, and the ticket: at most 5 a person an hour), audit feedback.send. It calls no other module.
 */
public final class FeedbackModule implements CommandCenterModule {
    public static final String VERSION = "1.0.0";
    public static final String DEFAULT_API = "https://support.oneofficeautomation.com/api/v1";
    /** What the feedback is about; the console offers these, and the request's subject starts with the label. */
    public static final Map<String, String> KINDS = new LinkedHashMap<>();
    static { KINDS.put("problem", "Something to fix"); KINDS.put("idea", "An idea"); KINDS.put("other", "Other"); }
    static final int PER_HOUR = 5;
    static final int MAX_TEXT = 4000;

    private ModuleContext ctx;
    /** Tests give a fake portal's client. */
    public HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public String id() { return "feedback"; }
    public String name() { return "Feedback"; }
    public String version() { return VERSION; }

    public List<List<String>> schema() {
        return List.of(List.of(
                "CREATE TABLE feedback_sent (id VARCHAR(40) PRIMARY KEY, username VARCHAR(80) NOT NULL, kind VARCHAR(20) NOT NULL, page VARCHAR(300), "
                        + "ticket VARCHAR(40), status VARCHAR(10) NOT NULL, created TIMESTAMP NOT NULL)",
                "CREATE INDEX feedback_sent_user ON feedback_sent (username, created)"));
    }

    /** An environment setting, or the same name as a Java system property (lower case, dots: ooa.feedback.key) for tests. */
    static String env(String name) {
        String p = System.getProperty(name.toLowerCase(java.util.Locale.ROOT).replace('_', '.'));
        if (p != null && !p.isBlank()) return p.trim();
        String v = System.getenv(name);
        return v == null || v.isBlank() ? null : v.trim();
    }

    /** Why the form is not offered, or null when it is. */
    public String why() {
        if ("0".equals(String.valueOf(ctx.setting("feedback_form_on")))) return "off";
        if (env("OOA_FEEDBACK_KEY") == null || env("OOA_FEEDBACK_ORG") == null) return "not_set_up";
        try { Integer.parseInt(env("OOA_FEEDBACK_ORG")); } catch (NumberFormatException e) { return "not_set_up"; }
        return null;
    }

    public void start(ModuleContext ctx) {
        this.ctx = ctx;
        ctx.provide(FeedbackModule.class, this);
        ctx.defineSetting("feedback_form_on", 1, (v, saas) -> {
            if (!v.equals("0") && !v.equals("1")) throw new OoaException("CR.BAD_INPUT", "Setting 'feedback_form_on' must be 0 or 1");
        });
        // signed-in people only
        ctx.route("feedback", (ex, u, m, route, ip) -> {
            Object out;
            if (m.equals("GET") && route.isEmpty()) {
                String why = why();
                out = why == null ? Map.of("form", true, "kinds", KINDS) : Map.of("form", false, "why", why);
            } else if (m.equals("POST") && route.isEmpty()) out = send(u, ctx.jsonBody(ex), ip);
            else throw ModuleContext.notFound("The route /api/feedback/" + route);
            ctx.sendJson(ex, 200, out);
        });
    }

    /** Files one request on the support portal; returns its number and address. */
    public Map<String, Object> send(User u, Map<String, Object> b, String ip) {
        String why = why();
        if (why != null) throw new OoaException("FEEDBACK.NOT_SET_UP", "The feedback form is not set up on this server", "Use Help > Get support instead.");
        String kind = String.valueOf(b.getOrDefault("kind", "other"));
        if (!KINDS.containsKey(kind)) throw new OoaException("CR.BAD_INPUT", "What is it about: " + String.join(", ", KINDS.keySet()));
        String text = b.get("text") == null ? "" : String.valueOf(b.get("text")).strip();
        if (text.length() < 5) throw new OoaException("CR.BAD_INPUT", "Write a few words of feedback");
        if (text.length() > MAX_TEXT) throw new OoaException("CR.BAD_INPUT", "Feedback is at most " + MAX_TEXT + " characters");
        String page = b.get("page") == null ? "" : String.valueOf(b.get("page")).strip();
        if (page.length() > 300) page = page.substring(0, 300);
        Instant now = ControlRoom.now();
        Map<String, Object> c = ctx.db().one("SELECT COUNT(*) AS n FROM feedback_sent WHERE username = ? AND created > ?", u.username(), now.minus(Duration.ofHours(1)));
        if (c != null && ((Number) c.get("n")).intValue() >= PER_HOUR)
            throw new OoaException("CR.RATE_LIMITED", "At most " + PER_HOUR + " feedback requests an hour", "Try again later, or use Help > Get support.");

        Map<String, Object> person = ctx.db().one("SELECT display_name, email FROM users WHERE username = ?", u.username());
        String who = (person != null && person.get("display_name") != null ? person.get("display_name") + " (" + u.username() + ")" : u.username())
                + (person != null && person.get("email") != null && !String.valueOf(person.get("email")).isBlank() ? ", " + person.get("email") : "");
        Object base = ctx.setting("public_url");
        String first = text.replaceAll("\\s+", " ");
        String subject = KINDS.get(kind) + ": " + (first.length() > 70 ? first.substring(0, 69) + "…" : first);
        String body = text + "\n\n---\nSent from the product (Help > Send feedback)\nBy: " + who
                + "\nWorkspace: " + (base == null || String.valueOf(base).isBlank() ? "(no public address set)" : base)
                + "\nPage: " + (page.isEmpty() ? "(not given)" : page) + "\nVersion: " + ControlRoom.VERSION;
        Map<String, Object> ticket = new LinkedHashMap<>();
        ticket.put("subject", subject);
        ticket.put("body", body);
        ticket.put("product_version", ControlRoom.VERSION);
        ticket.put("organisation_id", Integer.parseInt(env("OOA_FEEDBACK_ORG")));

        String api = env("OOA_FEEDBACK_API") == null ? DEFAULT_API : env("OOA_FEEDBACK_API").replaceAll("/+$", "");
        String id = ControlRoom.id("fb");
        try {
            URI uri = URI.create(api + "/tickets");
            ctx.checkHost(uri.getHost(), "The support portal");
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20))
                    .header("Authorization", "Bearer " + env("OOA_FEEDBACK_KEY")).header("Content-Type", "application/json").header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JsonLite.write(ticket))).build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() / 100 != 2) throw new IOException("the support portal answered " + r.statusCode());
            Object parsed = JsonLite.parse(r.body());
            Map<?, ?> t = parsed instanceof Map<?, ?> m ? (m.get("ticket") instanceof Map<?, ?> inner ? inner : m) : Map.of();
            String number = t.get("number") == null ? null : String.valueOf(t.get("number"));
            ctx.db().update("INSERT INTO feedback_sent (id, username, kind, page, ticket, status, created) VALUES (?,?,?,?,?,?,?)", id, u.username(), kind, page, number, "sent", now);
            ctx.audit(u.username(), "feedback.send", "feedback", id, Map.of("kind", kind, "ticket", number == null ? "" : number), "ok", ip);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("sent", true);
            out.put("ticket", number);
            if (t.get("url") != null) out.put("url", String.valueOf(t.get("url")));
            return out;
        } catch (IOException | RuntimeException e) {
            ctx.db().update("INSERT INTO feedback_sent (id, username, kind, page, ticket, status, created) VALUES (?,?,?,?,?,?,?)", id, u.username(), kind, page, null, "failed", now);
            ctx.audit(u.username(), "feedback.send", "feedback", id, Map.of("kind", kind), "failed", ip);
            if (e instanceof OoaException o) throw o;
            throw new OoaException("FEEDBACK.UNREACHABLE", "The feedback could not be sent: " + e.getMessage(), "Try again later, or use Help > Get support.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OoaException("FEEDBACK.UNREACHABLE", "The feedback could not be sent", "Try again later.");
        }
    }
}
