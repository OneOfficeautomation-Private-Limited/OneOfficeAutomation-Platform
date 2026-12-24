package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.controlroom.repository.CustomToolkits;
import com.oneofficeautomation.controlroom.repository.RepoFiles;
import com.oneofficeautomation.controlroom.auth.RateLimiter;
import com.oneofficeautomation.controlroom.auth.Scim;
import com.oneofficeautomation.controlroom.auth.Sso;
import com.oneofficeautomation.controlroom.runs.RunWaits;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

/**
 * HTTP API and web console for Control Room. Browser sessions use an HttpOnly, SameSite=Strict cookie plus a required
 * X-OOA-Request header on every change (blocks cross-site request forgery); API clients use "Authorization: Bearer".
 * Agents authenticate with their device id and secret.
 */
public final class ControlRoomServer {
    private final RateLimiter limiter = new RateLimiter();

    /** The request size limit; the server sets it from Settings (Largest upload). */
    static volatile java.util.function.IntSupplier maxBody = () -> 5 * 1024 * 1024;
    public static final String COOKIE = "ooa_cr";
    private final ControlRoom cr;
    private final Sso sso;
    private final String host;
    private final int port;
    private HttpServer server;
    /** With HTTPS on: a plain-HTTP listener on 127.0.0.1 only, for this machine's own runner and Studio (see internalUrl). */
    private HttpServer internal;
    private javax.net.ssl.SSLContext tls;
    private ScheduledExecutorService clock;
    private final Map<String, HttpHandler> mounts = new LinkedHashMap<>();

    public ControlRoomServer(ControlRoom cr, String host, int port) {
        this.cr = cr; this.host = host; this.port = port; this.sso = new Sso(cr);
        // a SaaS region sets one request limit for all its tenants (TenantHost)
        if (cr.tenant == null) maxBody = () -> cr.platform.maxBodyBytes();
    }

    /** A tenant's One CommandCenter inside a SaaS region: no port of its own; the region's server hands it requests (TenantHost). */
    static ControlRoomServer forTenant(ControlRoom cr) { return new ControlRoomServer(cr, null, 0); }

    /** True when the browser reached One CommandCenter over HTTPS: served here directly, or through a TLS proxy that says so. */
    private static boolean overHttps(HttpExchange ex) { return ex instanceof HttpsExchange || "https".equalsIgnoreCase(ex.getRequestHeaders().getFirst("X-Forwarded-Proto")); }

    /** The Secure cookie flag whenever One CommandCenter is used over HTTPS, so the session cookie never travels in clear text. */
    private String secureFlag(HttpExchange ex) {
        return overHttps(ex) || String.valueOf(cr.platform.setting("public_url")).toLowerCase(Locale.ROOT).startsWith("https://") ? "; Secure" : "";
    }

    /** The address people use to reach One CommandCenter (Settings: public_url), for single sign-on redirects. */
    private String origin(HttpExchange ex) {
        String pub = String.valueOf(cr.platform.setting("public_url")).trim().replaceAll("/+$", "");
        if (!pub.isEmpty()) return pub;
        String host = ex.getRequestHeaders().getFirst("Host");
        return (overHttps(ex) ? "https://" : "http://") + (host == null ? "localhost" : host);
    }

    private void html(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = ("<!doctype html><html><head><meta charset=\"utf-8\"><title>Signing in</title>" + body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        writeBody(ex, status, b);
    }

    /** A form post (application/x-www-form-urlencoded) as name to value. */
    static Map<String, String> formFields(String body) {
        Map<String, String> out = new HashMap<>();
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            try { out.put(java.net.URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8), java.net.URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8)); }
            catch (IllegalArgumentException ignored) { }
        }
        return out;
    }

    private static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;"); }

    /**
     * After a single sign-on: a same-site page that moves on, so the browser sends the new SameSite=Strict cookie, to
     * the page the sign-in started from (the new console comes back to /next/), never another site (safeReturn).
     */
    private static String continuePage(Map<String, Object> r) {
        String to = esc(ControlRoom.safeReturn(r.get("return") instanceof String s ? s : "/"));
        return "<meta http-equiv=\"refresh\" content=\"0;url=" + to + "\"></head><body><p>Signed in. <a href=\"" + to + "\">Continue to One CommandCenter</a></p></body></html>";
    }

    /** Serves another application under a path prefix on the same port (used by `ooa server` for Studio at /studio). Call before start(). */
    public ControlRoomServer mount(String prefix, HttpHandler handler) { mounts.put(prefix, handler); return this; }

    /** Serves HTTPS on the port with this context (from config/ooa-tls.properties). Call before start(). */
    public ControlRoomServer tls(javax.net.ssl.SSLContext ctx) { this.tls = ctx; return this; }

    public boolean https() { return tls != null; }

    /**
     * The address this machine's own runner and Studio use. Without HTTPS it is the port itself; with HTTPS it is a
     * plain-HTTP listener bound to 127.0.0.1 only (other machines cannot reach it), so they need no certificate trust.
     * Call before start(); the listener opens here.
     */
    public String internalUrl() throws IOException {
        if (tls == null) return "http://127.0.0.1:" + port;
        if (internal == null) internal = HttpServer.create(new InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
        return "http://127.0.0.1:" + internal.getAddress().getPort();
    }

    public void start() throws IOException {
        try {
            if (tls == null) server = HttpServer.create(new InetSocketAddress(host, port), 0);
            else {
                HttpsServer s = HttpsServer.create(new InetSocketAddress(host, port), 0);
                s.setHttpsConfigurator(new HttpsConfigurator(tls) {
                    @Override public void configure(HttpsParameters params) {
                        javax.net.ssl.SSLParameters sp = tls.getDefaultSSLParameters();
                        sp.setProtocols(new String[] { "TLSv1.3", "TLSv1.2" });   // no TLS 1.0 or 1.1
                        params.setSSLParameters(sp);
                    }
                });
                server = s;
            }
        }
        catch (java.net.BindException e) {
            throw new OoaException("CR.PORT_IN_USE", "Port " + port + " is already in use; another One CommandCenter may still be running", "Stop it, or start with --port " + (port + 1) + ".");
        }
        // one virtual thread per request: runners waiting for work (long polls) cost almost nothing while they wait
        server.setExecutor(Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("ooa-cr-http-", 0).factory()));
        server.createContext("/", this::handle);
        mounts.forEach(server::createContext);
        server.start();
        if (internal != null) {
            internal.setExecutor(Executors.newFixedThreadPool(4, r -> { Thread t = new Thread(r, "ooa-cr-local"); t.setDaemon(true); return t; }));
            internal.createContext("/", this::handle);
            mounts.forEach(internal::createContext);
            internal.start();
        }
        startBackground();
    }

    /** Schedules, triggers, queues, workflows and serverless runs: the work that goes on without requests. */
    void startBackground() {
        clock = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "ooa-cr-clock" + (cr.tenant == null ? "" : "-" + cr.tenant)); t.setDaemon(true); return t; });
        // with several nodes on one database, only the leader runs the background work (Cluster)
        cr.cluster.tick();
        // the outgoing proxy from Settings, checked every minute so a change made on another node arrives here too; it is
        // process-wide, so a SaaS region's tenants do not set it
        if (cr.tenant == null) clock.scheduleAtFixedRate(() -> { try { cr.platform.applyOutboundProxy(); } catch (RuntimeException ignored) { } }, 0, 60, TimeUnit.SECONDS);
        clock.scheduleAtFixedRate(() -> { try { cr.cluster.tick(); } catch (RuntimeException ignored) { } }, Cluster.RENEW_SECONDS, Cluster.RENEW_SECONDS, TimeUnit.SECONDS);
        clock.scheduleAtFixedRate(() -> { try { if (cr.cluster.isLeader()) { cr.tickSchedules(); cr.reap(); } } catch (RuntimeException ignored) { } }, 5, 15, TimeUnit.SECONDS);
        clock.scheduleAtFixedRate(() -> { try { if (cr.cluster.isLeader()) cr.platform.dispatch(); } catch (RuntimeException ignored) { } }, 3, 3, TimeUnit.SECONDS);
        // long-running agents (G36): resume suspended runs whose wait is over or timed out
        clock.scheduleWithFixedDelay(() -> { try { if (cr.cluster.isLeader()) cr.runWaits.tick(); } catch (RuntimeException ignored) { } }, 6, 5, TimeUnit.SECONDS);
        cr.serverless.start();
        clock.scheduleWithFixedDelay(() -> { try { if (cr.cluster.isLeader()) cr.triggerPollers.tick(); } catch (RuntimeException ignored) { } }, 7, 5, TimeUnit.SECONDS);
        // Mail accounts (MA-2): each mailbox with rules is read once per interval; its rules send each email on
        clock.scheduleWithFixedDelay(() -> { try { if (cr.cluster.isLeader()) cr.mailRouter.tick(); } catch (RuntimeException ignored) { } }, 9, 5, TimeUnit.SECONDS);
        // jobs feature modules added (Document Automation: review tasks every 20 s, email inboxes every 30 s), on the leader only
        for (Modules.Job j : cr.modules.jobs)
            clock.scheduleWithFixedDelay(() -> { try { if (cr.cluster.isLeader()) j.run().run(); } catch (RuntimeException ignored) { } },
                    j.delay().toMillis(), j.period().toMillis(), TimeUnit.MILLISECONDS);
    }

    public int port() { return server.getAddress().getPort(); }

    public void stop() { if (clock != null) clock.shutdownNow(); cr.cluster.release(); if (server != null) server.stop(0); if (internal != null) internal.stop(0); }

    // ------------------------------------------------------------------
    void handle(HttpExchange ex) throws IOException {
        try {
            String path = ex.getRequestURI().getPath();
            if (path.equals("/.well-known/oauth-protected-resource") || path.equals("/.well-known/oauth-protected-resource/api/mcp")) { protectedResource(ex); return; }
            if (path.startsWith("/api/")) api(ex, path.substring(5));
            else if (path.equals("/metrics")) metrics(ex);
            else if (path.equals("/scim/v2") || path.startsWith("/scim/v2/")) scim(ex, path.substring(Math.min(path.length(), 9)));
            else if (path.equals("/next")) { ex.getResponseHeaders().set("Location", "/next/"); securityHeaders(ex); writeBody(ex, 302, new byte[0]); }
            // One console (improvement list 13 Nov 2026, item 8: the classic console is removed): the bare address opens
            // it, and the classic console's addresses (/?classic, /?page=<id>) go to the same page in it.
            else if (path.equals("/")) { ex.getResponseHeaders().set("Location", consoleAddress(ex.getRequestURI().getRawQuery())); securityHeaders(ex); writeBody(ex, 302, new byte[0]); }
            else if (path.startsWith("/next/")) nextConsole(ex, path.substring(6));
            else if (path.startsWith("/embed/")) embedPage(ex, path.substring(7));
            else if (path.equals("/documents") || path.startsWith("/documents/")) documentsPage(ex, path);
            else serveStatic(ex, path);
        } catch (OoaException e) {
            int status = switch (e.code()) {
                case "CR.UNAUTHENTICATED", "CR.LOGIN_FAILED", "CR.MFA_WRONG_CODE", "CR.MFA_EXPIRED" -> 401;
                case "CR.FORBIDDEN", "CR.PASSWORD_CHANGE_REQUIRED", "CR.MFA_SETUP_REQUIRED", "VAULT.DENIED", "CR.CSRF", "CR.LICENSE_REQUIRED", "CR.LICENSE_EXPIRED", "CR.IP_BLOCKED", "CR.FILE_TYPE_BLOCKED" -> 403;
                case "CR.NOT_FOUND", "VAULT.NOT_FOUND" -> 404;
                case "CR.LOCKED", "CR.CONFLICT", "CR.NOT_CHECKED_OUT", "CR.DUPLICATE_ID", "CR.IN_USE", "CR.DELETED", "CR.LICENSE_LIMIT", "LICENSE.TOO_FEW_SEATS" -> 409;
                case "CR.POLICY_VIOLATION" -> 422;
                case "CR.LOCKED_OUT", "CR.RATE_LIMITED", "AI.PERSON_LIMIT", "AI.BUDGET_REACHED", "AI.CALL_LIMIT", "AI.RATE_LIMITED" -> 429;
                case "DOCS.UNAVAILABLE", "DOCS.TOKEN", "ONECHAT.UNREACHABLE", "ONECHAT.NOT_AVAILABLE", "ONECHAT.ERROR", "FEEDBACK.UNREACHABLE" -> 502;
                // the AI gateway (4.0): AI switched off, a request too large, and the model provider failing
                case "AI.DISABLED", "AI.MODEL_NOT_ALLOWED" -> 403;
                case "AI.TOO_LARGE", "CR.TOO_LARGE" -> 413;
                case "CR.DB_ERROR" -> 500;
                case "AI.TIMEOUT", "AI.UNREACHABLE", "AI.SERVER_ERROR", "AI.AUTH_FAILED", "AI.FORBIDDEN", "AI.NOT_FOUND", "AI.NO_KEY" -> 502;
                default -> 400;
            };
            if (status == 401 && ex.getRequestURI().getPath().equals("/api/mcp")) {
                // tells MCP clients where to learn how to get a token (RFC 9728)
                String base = String.valueOf(cr.platform.setting("public_url")).replaceAll("/+$", "");
                if (base.isEmpty()) base = (tls != null ? "https://" : "http://") + ex.getRequestHeaders().getFirst("Host");
                ex.getResponseHeaders().set("WWW-Authenticate", "Bearer resource_metadata=\"" + base + "/.well-known/oauth-protected-resource\"");
            }
            Map<String, Object> error = e.toMap();
            // a refusal repeats what was typed; a page of it helps nobody (L4-08)
            if (e.getMessage() != null && e.getMessage().length() > 600) error.put("message", e.getMessage().substring(0, 240) + "…");
            if (e.suggestedFix() == null || e.suggestedFix().isBlank()) error.put("suggestedFix", ServerFixes.forCode(e.code()));   // every error says what to do (E4)
            sendJson(ex, status, Map.of("error", error));
        } catch (IOException e) {
            // a server the request reached out to (a mail server, a web address) failed before any answer: still an answer,
            // never a dropped connection. Once the answer had started, the client itself went away: nothing to say.
            if (ex.getResponseCode() == -1) internalError(ex, e);
        } catch (ClassCastException | NumberFormatException e) {
            if (!badValue(ex, e)) internalError(ex, e);
        } catch (RuntimeException | Error e) {
            internalError(ex, e);
        } finally { ex.close(); }
    }

    /**
     * A value of the wrong kind in a request (a number where text belongs, text where a list belongs) fails where the
     * routes read the request, so it is the caller's to correct. The same failure further in is ours: false.
     */
    private boolean badValue(HttpExchange ex, RuntimeException e) throws IOException {
        for (StackTraceElement f : e.getStackTrace()) {
            if (f.getClassName().startsWith("java.") || f.getClassName().startsWith("jdk.")) continue;
            if (!f.getClassName().startsWith(ControlRoomServer.class.getName()) || ex.getResponseCode() != -1) return false;
            sendJson(ex, 400, Map.of("error", Map.of("code", "CR.BAD_INPUT", "message", "A value in the request is of the wrong kind, such as text where a number or a list belongs",
                    "suggestedFix", "Check the values sent against the API reference, then try again.")));
            return true;
        }
        return false;
    }

    /** Any failure still gets an answer, so a client never sees a dropped connection. */
    private void internalError(HttpExchange ex, Throwable e) {
        // error batch E8: a reference the person can give an administrator, who finds it in the log next to the details
        String ref = "ERR-" + Long.toString(System.currentTimeMillis(), 36).toUpperCase(java.util.Locale.ROOT) + "-" + Integer.toString((int) (Math.random() * 1296), 36).toUpperCase(java.util.Locale.ROOT);
        System.err.println("[" + ref + "] " + ex.getRequestMethod() + " " + ex.getRequestURI().getPath() + " failed:");
        e.printStackTrace();
        try { sendJson(ex, 500, Map.of("error", Map.of("code", "CR.INTERNAL", "message", "One CommandCenter could not finish this request (reference " + ref + ")",
                "suggestedFix", "Try again; if it keeps happening, give an administrator the reference " + ref + ": the server log has the details next to it."))); }
        catch (RuntimeException | IOException ignored) { /* the response had already started */ }
    }

    /**
     * GET /metrics (G38): Prometheus text. The IP allow list applies as for the API; the caller shows the metrics token
     * as the bearer, or is signed in with the metrics.view permission.
     */
    private void metrics(HttpExchange ex) throws IOException {
        if (!Set.of("GET", "HEAD").contains(ex.getRequestMethod())) { ex.getResponseHeaders().set("Allow", "GET"); securityHeaders(ex); writeBody(ex, 405, new byte[0]); return; }
        String ip = clientIp(ex, IpAllowList.parse(String.valueOf(cr.platform.setting("trusted_proxies"))));
        IpAllowList allow = IpAllowList.parse(String.valueOf(cr.platform.setting("ip_allow_list")));
        if (!isLoopback(ip) && !allow.isEmpty() && !allow.allows(ip)) throw new OoaException("CR.IP_BLOCKED", "This address may not use One CommandCenter", "Ask an administrator to add your network address to the allowed list (Manage > Policies > IP allow list).");
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        String bearer = auth != null && auth.startsWith("Bearer ") ? auth.substring(7).trim() : null;
        if (!cr.metrics.tokenMatches(bearer)) {
            if (bearer != null && bearer.startsWith("ooam_")) {
                ex.getResponseHeaders().set("WWW-Authenticate", "Bearer realm=\"metrics\"");
                throw new OoaException("CR.UNAUTHENTICATED", "The metrics token is wrong or was replaced", "Use the current metrics token (Manage > Settings > Monitoring); it changes when it is replaced.");
            }
            cr.require(user(ex, false), "metrics.view", "read the metrics");
        }
        securityHeaders(ex);
        ex.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
        writeBody(ex, 200, cr.metrics.text().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * SCIM 2.0 at /scim/v2 (Scim.java): a token from Settings as the bearer, the IP allow list as for the API, answers as
     * application/scim+json, errors in SCIM's own shape.
     */
    private void scim(HttpExchange ex, String path) throws IOException {
        String ip = clientIp(ex, IpAllowList.parse(String.valueOf(cr.platform.setting("trusted_proxies"))));
        IpAllowList allow = IpAllowList.parse(String.valueOf(cr.platform.setting("ip_allow_list")));
        try {
            if (!isLoopback(ip) && !allow.isEmpty() && !allow.allows(ip)) throw new Scim.Problem(403, null, "This address may not use One CommandCenter");
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            String tokenId = cr.scim.tokenId(auth != null && auth.startsWith("Bearer ") ? auth.substring(7).trim() : null);
            if (tokenId == null) {
                ex.getResponseHeaders().set("WWW-Authenticate", "Bearer realm=\"SCIM\"");
                throw new Scim.Problem(401, null, "A SCIM token from One CommandCenter's Settings is needed");
            }
            String m = ex.getRequestMethod();
            Object b = m.equals("POST") || m.equals("PUT") || m.equals("PATCH") ? body(ex) : null;
            String base = String.valueOf(cr.platform.setting("public_url")).trim().replaceAll("/+$", "");
            if (base.isEmpty()) base = (tls != null ? "https://" : "http://") + ex.getRequestHeaders().getFirst("Host");
            Scim.Answer a = cr.scim.handle(m, path, query(ex), b, base + "/scim/v2");
            scimReply(ex, a.status(), a.body());
        } catch (Scim.Problem p) {
            scimReply(ex, p.status, p.body());
        } catch (OoaException e) {
            scimReply(ex, e.code().equals("CR.TOO_LARGE") ? 413 : 400, new Scim.Problem(400, "invalidValue", e.getMessage()).body());
        }
    }

    private static void scimReply(HttpExchange ex, int status, Object body) throws IOException {
        securityHeaders(ex);
        if (body == null) { writeBody(ex, status, new byte[0]); return; }
        ex.getResponseHeaders().set("Content-Type", "application/scim+json; charset=utf-8");
        writeBody(ex, status, JsonLite.write(body).getBytes(StandardCharsets.UTF_8));
    }

    static Map<String, String> query(HttpExchange ex) {
        Map<String, String> q = new HashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw != null) for (String kv : raw.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0) q.put(URLDecoder.decode(kv.substring(0, i), StandardCharsets.UTF_8), URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
        }
        return q;
    }

    /** The request body as it came, within the Largest upload setting (G6: webhooks check signatures over these bytes). */
    static byte[] rawBody(HttpExchange ex) throws IOException {
        int limit = maxBody.getAsInt();
        byte[] b = ex.getRequestBody().readNBytes(limit + 1);
        if (b.length > limit) throw new OoaException("CR.TOO_LARGE", "The request is larger than the Largest upload setting allows", "Raise Settings > Largest upload, or send a smaller file");
        return b;
    }

    static Object body(HttpExchange ex) throws IOException {
        int limit = maxBody.getAsInt();
        byte[] b = ex.getRequestBody().readNBytes(limit + 1);
        if (b.length > limit) throw new OoaException("CR.TOO_LARGE", "The request is larger than the Largest upload setting allows", "Raise Settings > Largest upload, or send a smaller file");
        String t = new String(b, StandardCharsets.UTF_8);
        if (t.isBlank()) return new LinkedHashMap<>();
        try { return JsonLite.parse(t); } catch (IllegalArgumentException e) { throw new OoaException("CR.BAD_JSON", "Request body is not valid JSON", "Send the request body as JSON (Content-Type: application/json)."); }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) { if (o instanceof Map) return (Map<String, Object>) o; throw new OoaException("CR.BAD_JSON", "Expected a JSON object", "Send a JSON object ({ ... }), not a list or a single value."); }

    static String ip(HttpExchange ex) { return ex.getRemoteAddress().getAddress().getHostAddress(); }

    /**
     * The client's address: the connection's, or, when the connection comes from this computer or from a trusted proxy
     * (Settings: trusted_proxies, e.g. the load balancer), the last address in X-Forwarded-For that is not itself a
     * trusted proxy. A client that is not behind a trusted proxy cannot choose its address with the header.
     */
    static String clientIp(HttpExchange ex, IpAllowList trusted) {
        return clientIp(ip(ex), ex.getRemoteAddress().getAddress().isLoopbackAddress(), ex.getRequestHeaders().getFirst("X-Forwarded-For"), trusted);
    }

    static String clientIp(String peer, boolean peerIsLocal, String fwd, IpAllowList trusted) {
        boolean viaProxy = peerIsLocal || (!trusted.isEmpty() && trusted.allows(peer));
        if (!viaProxy || fwd == null || fwd.isBlank()) return peer;
        String[] hops = fwd.split(",");
        for (int i = hops.length - 1; i >= 0; i--) {
            String h = hops[i].trim();
            if (!h.matches("[0-9A-Fa-f:.]{2,45}")) return peer;   // not an address: do not trust the header
            if (i == 0 || trusted.isEmpty() || !trusted.allows(h)) return h;
        }
        return peer;
    }

    static boolean isLoopback(String address) {
        try { return java.net.InetAddress.getByName(address).isLoopbackAddress(); } catch (Exception e) { return false; }
    }

    static String token(HttpExchange ex) {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (auth != null && auth.startsWith("Bearer ")) return auth.substring(7).trim();
        String cookie = ex.getRequestHeaders().getFirst("Cookie");
        if (cookie != null) for (String c : cookie.split(";")) { String[] kv = c.trim().split("=", 2); if (kv.length == 2 && kv[0].equals(COOKIE)) return kv[1]; }
        return null;
    }

    /**
     * OAuth protected resource metadata (RFC 9728) for MCP clients: this One CommandCenter's MCP address and the identity
     * provider that issues tokens for it. Empty of authorization servers until MCP over OAuth is set up.
     */
    private void protectedResource(HttpExchange ex) throws IOException {
        String base = String.valueOf(cr.platform.setting("public_url")).replaceAll("/+$", "");
        if (base.isEmpty()) base = (tls != null ? "https://" : "http://") + ex.getRequestHeaders().getFirst("Host");
        String issuer = String.valueOf(cr.platform.setting("sso_issuer")).trim(), audience = String.valueOf(cr.platform.setting("mcp_oauth_audience")).trim();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("resource", audience.isEmpty() ? base + "/api/mcp" : audience);
        m.put("authorization_servers", issuer.isEmpty() || audience.isEmpty() ? List.of() : List.of(issuer));
        m.put("bearer_methods_supported", List.of("header"));
        String scope = String.valueOf(cr.platform.setting("mcp_oauth_scope")).trim();
        if (!scope.isEmpty()) m.put("scopes_supported", List.of(scope));
        m.put("resource_name", "ONEOFFICEAUTOMATION One CommandCenter (MCP)");
        sendJson(ex, 200, m);
    }

    private ControlRoom.User user(HttpExchange ex, boolean allowMustChange) {
        String t = token(ex);
        // MCP clients may send an OAuth access token (a JWT) from the identity provider instead of an API key
        boolean jwt = t != null && !t.startsWith("ooak_") && t.chars().filter(ch -> ch == '.').count() == 2 && ex.getRequestURI().getPath().equals("/api/mcp");
        Platform.ApiKeyUse key = !jwt && t != null && t.startsWith("ooak_") ? cr.platform.apiKey(t) : null;
        ControlRoom.User u = jwt ? cr.oauthUser(sso, t, ex.getRemoteAddress().getAddress().getHostAddress()) : t != null && t.startsWith("ooak_") ? (key == null ? null : key.user()) : cr.session(t);
        if (u == null) throw new OoaException("CR.UNAUTHENTICATED", "Please sign in", "Sign in again; your session may have ended.");
        // Phase 4.1: a Repository-only key (a build pipeline's) reaches the repository routes and nothing else
        String path = ex.getRequestURI().getPath();
        if (key != null && key.repositoryOnly() && !(path.startsWith("/api/") && Platform.repositoryRoute(path.substring(5))))
            throw new OoaException("CR.FORBIDDEN", "This API key may only use the repository",
                    "Use it for the /api/repo routes only (ooa repo), or make a key with the scope Everything you may do in My account > Your API keys.");
        boolean viaCookie = ex.getRequestHeaders().getFirst("Authorization") == null;
        if (viaCookie && !Set.of("GET", "HEAD").contains(ex.getRequestMethod()) && !"1".equals(ex.getRequestHeaders().getFirst("X-OOA-Request")))
            throw new OoaException("CR.CSRF", "Missing request header X-OOA-Request", "Send the header X-OOA-Request: 1 with every change request; the console does this itself, so reload the page.");
        if (u.mustChange() && !allowMustChange) throw new OoaException("CR.PASSWORD_CHANGE_REQUIRED", "Change your password before continuing", "Change your password first (the console asks for it after sign-in).");
        if (!allowMustChange && !t.startsWith("ooak_") && !jwt && cr.mfa.setupNeeded(u))
            throw new OoaException("CR.MFA_SETUP_REQUIRED", "Set up two-step sign-in before continuing", "Your administrator requires it for your account.");
        return u;
    }

    private Map<String, Object> device(HttpExchange ex) {
        Map<String, Object> d = cr.device(ex.getRequestHeaders().getFirst("X-OOA-Device"), ex.getRequestHeaders().getFirst("X-OOA-Device-Secret"));
        if (d == null) throw new OoaException("CR.UNAUTHENTICATED", "Unknown or disabled runner", "Re-register the OneRunner with a new registration key.");
        return d;
    }

    @SuppressWarnings("unchecked")
    private void api(HttpExchange ex, String route) throws IOException {
        String m = "HEAD".equals(ex.getRequestMethod()) ? "GET" : ex.getRequestMethod();   // HEAD is answered like GET, without the body
        String ip = clientIp(ex, IpAllowList.parse(String.valueOf(cr.platform.setting("trusted_proxies"))));
        Map<String, String> q = query(ex);
        String[] seg = route.split("/");
        boolean fromHere = isLoopback(ip);

        // the IP allow list (Settings): this computer and the health checks are always allowed; behind a proxy, the
        // client's own address counts (not the proxy's)
        if (!route.startsWith("health") && !fromHere) {
            IpAllowList allow = IpAllowList.parse(String.valueOf(cr.platform.setting("ip_allow_list")));
            if (!allow.isEmpty() && !allow.allows(ip)) {
                sendJson(ex, 403, Map.of("error", Map.of("code", "CR.IP_BLOCKED", "message", "This address may not use One CommandCenter", "retryable", false)));
                return;
            }
        }

        // per-address limits on the routes that need no session (a client on this computer without a proxy is not limited)
        String limitGroup = RateLimiter.group(m, route);
        if (limitGroup != null) {
            String who = fromHere ? null : ip;
            if (who != null && !limiter.allow(who, limitGroup)) {
                ex.getResponseHeaders().set("Retry-After", String.valueOf(limiter.retryAfter()));
                sendJson(ex, 429, Map.of("error", Map.of("code", "CR.RATE_LIMITED", "message", "Too many requests from this address; try again in a minute", "retryable", true)));
                return;
            }
        }

        // ---------- public ----------
        // public routes feature modules add, which they authenticate themselves (low-code: /api/embed/..., with the embed key)
        if (cr.modules.publicRoutes.get(seg[0]) instanceof ModuleContext.PublicRoute pr
                && pr.handle(ex, m, route.startsWith(seg[0] + "/") ? route.substring(seg[0].length() + 1) : "", ip)) return;
        if (m.equals("POST") && route.equals("auth/login")) {
            Map<String, Object> b = map(body(ex));
            // with the sign-in notice set to be accepted, a sign-in without the tick is refused
            if (cr.platform.intSetting("signin_notice_accept") == 1 && !String.valueOf(cr.platform.setting("signin_notice")).isBlank() && !Boolean.TRUE.equals(b.get("accepted")))
                throw new OoaException("CR.NOTICE_NOT_ACCEPTED", "Accept the notice on the sign-in page to sign in", "Tick the notice on the sign-in page, then sign in.");
            Map<String, Object> r = cr.login((String) b.get("username"), (String) b.get("password"), (String) b.get("code"), ip);
            if (r.get("token") == null) { sendJson(ex, 200, r); return; }   // two-step sign-in: the code comes next (auth/mfa)
            ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + r.get("token") + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=" + cr.platform.sessionLength().toSeconds() + secureFlag(ex));
            sendJson(ex, 200, r);
            return;
        }
        if (m.equals("POST") && route.equals("auth/mfa")) {
            Map<String, Object> b = map(body(ex));
            Map<String, Object> r = cr.loginMfa((String) b.get("mfa_token"), (String) b.get("code"), ip);
            ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + r.get("token") + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=" + cr.platform.sessionLength().toSeconds() + secureFlag(ex));
            sendJson(ex, 200, r);
            return;
        }
        if (m.equals("POST") && route.equals("auth/token")) {
            // an API key exchanged for a session token
            sendJson(ex, 200, cr.tokenFromApiKey((String) map(body(ex)).get("api_key"), ip));
            return;
        }
        if (m.equals("GET") && route.equals("auth/token")) { sendJson(ex, 200, cr.verifyToken(token(ex))); return; }
        // calls from other services that feature modules handle (Document Automation's DocFlow), authenticated by the module
        if (m.equals("POST") && cr.modules.callbacks.get(route) instanceof ModuleContext.CallbackRoute cb) { sendJson(ex, 200, cb.handle(ex, ip)); return; }
        // the AI gateway (ADR-002, 4.0): services a feature module registered (ModuleContext.aiCaller) call language models
        // with their own token, through Model connections and aliases
        if (m.equals("POST") && route.equals("ai/v1/chat")) {
            AiGateway.Caller caller = cr.aiGateway.authenticate(ex, ip);
            byte[] raw = rawBody(ex);
            Object parsed;
            try { parsed = JsonLite.parse(new String(raw, StandardCharsets.UTF_8)); }
            catch (IllegalArgumentException e) { throw new OoaException("CR.BAD_JSON", "Request body is not valid JSON", "Send the request body as JSON (Content-Type: application/json)."); }
            sendJson(ex, 200, cr.aiGateway.chat(caller, map(parsed), raw.length));
            return;
        }
        if (m.equals("GET") && route.equals("ai/v1/health")) { sendJson(ex, 200, cr.aiGateway.health(cr.aiGateway.authenticate(ex, ip))); return; }
        if (m.equals("GET") && route.equals("auth/sso")) {
            Map<String, Object> info = new LinkedHashMap<>(sso.info());
            info.put("saml", cr.saml.info());
            // the sign-in notice (Settings), shown before anyone signs in
            String notice = String.valueOf(cr.platform.setting("signin_notice"));
            if (!notice.isBlank()) info.put("notice", Map.of("text", notice, "accept", cr.platform.intSetting("signin_notice_accept") == 1));
            if (cr.directory.enabled()) info.put("directory", true);   // the sign-in form takes directory (AD) accounts too
            Map<String, Object> env = cr.platform.environment();   // which One CommandCenter this is (Settings)
            if (env != null) info.put("environment", env);
            sendJson(ex, 200, info);
            return;
        }
        if (m.equals("GET") && route.equals("auth/saml/metadata")) {
            byte[] b = cr.saml.metadata(origin(ex)).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/samlmetadata+xml; charset=utf-8");
            ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
            return;
        }
        if (m.equals("GET") && route.equals("auth/saml/start")) {
            ex.getResponseHeaders().set("Location", cr.saml.start(origin(ex), q.get("return")));
            ex.sendResponseHeaders(302, -1); ex.close();
            return;
        }
        if (m.equals("POST") && route.equals("auth/saml/acs")) {
            // the identity provider posts the form back (HTTP-POST binding)
            Map<String, String> form = new HashMap<>();
            for (String pair : new String(ex.getRequestBody().readNBytes(3_000_000), StandardCharsets.UTF_8).split("&")) {
                int i = pair.indexOf('=');
                if (i > 0) form.put(java.net.URLDecoder.decode(pair.substring(0, i), StandardCharsets.UTF_8), java.net.URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8));
            }
            try {
                Map<String, Object> r = cr.saml.acs(form.get("SAMLResponse"), origin(ex), ip);
                ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + r.get("token") + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=" + cr.platform.sessionLength().toSeconds() + secureFlag(ex));
                html(ex, 200, continuePage(r));
            } catch (OoaException e) {
                html(ex, 400, "</head><body style=\"font-family:sans-serif;padding:40px\"><h1>Sign-in did not work</h1><p>" + esc(e.getMessage()) + "</p>"
                        + (e.suggestedFix() == null ? "" : "<p>" + esc(e.suggestedFix()) + "</p>") + "<p><a href=\"/\">Back to the sign-in page</a></p></body></html>");
            }
            return;
        }
        if (m.equals("GET") && route.equals("auth/sso/start")) {
            ex.getResponseHeaders().set("Location", sso.start(origin(ex) + "/api/auth/sso/callback", q.get("return")));
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.sendResponseHeaders(302, -1);
            return;
        }
        if (m.equals("GET") && route.equals("auth/sso/callback")) {
            try {
                if (q.get("error") != null) throw new OoaException("SSO.DENIED", "The identity provider did not sign you in: " + q.get("error") + (q.get("error_description") != null ? " (" + q.get("error_description") + ")" : ""), "Check the sign-in settings in Manage > Settings > Sign-in, or ask your identity provider's administrator why you were refused.");
                Map<String, Object> r = sso.callback(q.get("code"), q.get("state"), origin(ex) + "/api/auth/sso/callback", ip);
                ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + r.get("token") + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=" + cr.platform.sessionLength().toSeconds() + secureFlag(ex));
                // A same-site page moves on to the console, so the browser sends the new SameSite=Strict cookie.
                html(ex, 200, continuePage(r));
            } catch (OoaException e) {
                html(ex, 400, "</head><body style=\"font-family:sans-serif;padding:40px\"><h1>Sign-in did not work</h1><p>" + esc(e.getMessage()) + "</p>"
                        + (e.suggestedFix() == null ? "" : "<p>" + esc(e.suggestedFix()) + "</p>") + "<p><a href=\"/\">Back to the sign-in page</a></p></body></html>");
            }
            return;
        }
        if (m.equals("POST") && seg.length == 2 && seg[0].equals("hooks")) {
            // G6: any content type (JSON, form, text or XML), signature and header checks, address-check challenges
            com.oneofficeautomation.controlroom.runs.Webhooks.Reply r = cr.webhook(seg[1], name -> ex.getRequestHeaders().getFirst(name), rawBody(ex),
                    ex.getRequestHeaders().getFirst("Content-Type"), ip);
            sendJson(ex, r.status(), r.body());
            return;
        }
        // approving from e-mail, Teams or a phone (G43): the signed link is the sign-in; the page asks to confirm first
        if (seg.length == 2 && seg[0].equals("tasks") && seg[1].equals("act") && (m.equals("GET") || m.equals("POST"))) {
            String page;
            if (m.equals("GET")) page = cr.taskChannels.page(q.get("t"));
            else {
                Map<String, String> f = formFields(new String(ex.getRequestBody().readNBytes(16_384), StandardCharsets.UTF_8));
                page = cr.taskChannels.act(f.get("t"), f.get("comment"), ip);
            }
            byte[] b = page.getBytes(StandardCharsets.UTF_8);
            securityHeaders(ex);
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            ex.getResponseHeaders().set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'");
            writeBody(ex, 200, b);
            return;
        }
        // long-running agents (G36): a one-time callback URL; the token is the secret, the body at most 64 KB
        if (m.equals("POST") && seg.length == 2 && seg[0].equals("callbacks")) {
            byte[] raw = ex.getRequestBody().readNBytes(RunWaits.MAX_CALLBACK_BODY + 1);
            sendJson(ex, 202, cr.runWaits.callback(seg[1], raw, ip));
            return;
        }
        if (m.equals("GET") && route.equals("health/ready")) {
            Map<String, Object> r = cr.readiness();
            sendJson(ex, "ready".equals(r.get("status")) ? 200 : 503, r);
            return;
        }
        if (m.equals("GET") && route.equals("health")) {
            Map<String, Object> health = new LinkedHashMap<>();
            health.put("status", "ok");
            // Studio works on this machine's private files, so it is only offered to browsers on this machine.
            if (mounts.containsKey("/studio") && ex.getRemoteAddress().getAddress().isLoopbackAddress()) health.put("studio", "/studio/");
            sendJson(ex, 200, health);
            return;
        }

        // ---------- agents ----------
        if (seg[0].equals("agent")) {
            // Settings: runners connect only over HTTPS; a runner on this computer always may
            if (cr.platform.intSetting("runner_require_https") == 1 && !overHttps(ex) && !ex.getRemoteAddress().getAddress().isLoopbackAddress())
                throw new OoaException("CR.HTTPS_REQUIRED", "Runners connect to One CommandCenter only over HTTPS", "Point the runner at the https:// address of One CommandCenter.");
            if (m.equals("POST") && route.equals("agent/register")) {
                Map<String, Object> b = map(body(ex));
                sendJson(ex, 200, cr.registerDevice((String) b.get("key"), (String) b.get("name"), (String) b.get("hostname"), (String) b.get("os"), (String) b.get("agent_version"), ip));
                return;
            }
            Map<String, Object> d = device(ex);
            if (m.equals("POST") && route.equals("agent/heartbeat")) sendJson(ex, 200, cr.heartbeat(d, map(body(ex))));
            else if (m.equals("POST") && route.equals("agent/rotate")) sendJson(ex, 200, cr.rotateSecret(d, ip));
            else if (m.equals("GET") && route.equals("agent/update/manifest")) { Map<String, Object> mf = cr.runnerUpdates.manifest(); if (mf == null) notFound(ex); else sendJson(ex, 200, mf); }
            else if (m.equals("GET") && route.equals("agent/update/file")) sendBytes(ex, cr.runnerUpdates.file(q.get("name")), "application/java-archive", q.get("name"));
            else if (m.equals("POST") && route.equals("agent/jobs/next")) {
                // ?wait=SECONDS: hold the request until work arrives (at most 25 s); without it, answer at once (older runners)
                long wait = q.get("wait") != null && q.get("wait").matches("\\d{1,3}") ? Long.parseLong(q.get("wait")) * 1000 : 0;
                sendJson(ex, 200, cr.nextJob(d, wait));
            }
            else if (m.equals("POST") && seg.length == 4 && seg[1].equals("runs") && seg[3].equals("events")) { cr.appendEvents(d, seg[2], (List<Object>) map(body(ex)).getOrDefault("events", List.of())); sendJson(ex, 200, Map.of("ok", true)); }
            else if (m.equals("POST") && seg.length == 4 && seg[1].equals("runs") && seg[3].equals("finish")) { cr.finish(d, seg[2], map(map(body(ex)).getOrDefault("result", Map.of()))); sendJson(ex, 200, Map.of("ok", true)); }
            else if (m.equals("POST") && route.equals("agent/credential")) {
                Map<String, Object> b = map(body(ex));
                String ref = (String) b.get("ref");
                sendJson(ex, 200, Map.of("value", cr.credentialForRun(d, (String) b.get("run_id"), ref), "password_only", cr.vaultAdmin.passwordOnly(ref)));
            }
            else if (m.equals("POST") && route.equals("agent/run-request")) {   // the Jobs and alerts toolkit of a running agent
                Map<String, Object> b = map(body(ex));
                sendJson(ex, 200, cr.runRequest(d, (String) b.get("run_id"), String.valueOf(b.get("call")), map(b.getOrDefault("args", Map.of()))));
            }
            // gap G30: an agent changes a shared value or a credential; One CommandCenter checks the run's user
            else if (m.equals("POST") && route.equals("agent/global-values")) {
                Map<String, Object> b = map(body(ex));
                sendJson(ex, 200, cr.agentWrites.setGlobal(d, (String) b.get("run_id"), (String) b.get("name"), b.get("value")));
            }
            else if (m.equals("POST") && route.equals("agent/vault")) {
                Map<String, Object> b = map(body(ex));
                String runId = (String) b.get("run_id"), ref = (String) b.get("ref");
                sendJson(ex, 200, "expiry".equals(b.get("op")) ? cr.agentWrites.credentialExpiry(d, runId, ref)
                    : cr.agentWrites.setCredential(d, runId, ref, b.get("value") instanceof String v ? v : null, b.get("expires")));
            }
            else if (m.equals("POST") && route.equals("agent/trigger-fired")) {
                Map<String, Object> b = map(body(ex));
                sendJson(ex, 200, b.get("event") instanceof Map<?, ?> e ? cr.localFired(d, (String) b.get("trigger_id"), (Map<String, Object>) e) : cr.fileFired(d, (String) b.get("trigger_id"), (String) b.get("file")));
            }
            else if (m.equals("POST") && (route.equals("agent/logs") || route.equals("agent/screen"))) { cr.runnerCare.receive(d, seg[1], map(body(ex))); sendJson(ex, 200, Map.of("ok", true)); }
            // the runner's answer to a device-credentials check or apply (round 3, item 9 B4)
            else if (m.equals("POST") && route.equals("agent/login")) { DeviceLogin.receive(cr, d, map(body(ex))); sendJson(ex, 200, Map.of("ok", true)); }
            // runner routes feature modules add (Document Automation's "Send document to process")
            else if (m.equals("POST") && cr.modules.agentRoutes.get(route.substring("agent/".length())) instanceof ModuleContext.AgentRoute ar) sendJson(ex, 200, ar.handle(ex, d, q));
            else if (m.equals("POST") && route.equals("agent/queues")) sendJson(ex, 200, cr.platform.queueTools.fromBot(d, map(body(ex))));   // work queues with central on (G31)
            else if (m.equals("POST") && route.equals("agent/locks")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.locks.forRun(d, (String) b.get("run_id"), b)); }   // Environment locks
            else if (m.equals("POST") && route.equals("agent/trigger-status")) { Map<String, Object> b = map(body(ex)); cr.localTriggerStatus(d, (String) b.get("trigger_id"), (String) b.get("error")); sendJson(ex, 200, Map.of("ok", true)); }
            else sendJson(ex, 404, Map.of("error", Map.of("code", "CR.NOT_FOUND", "message", "Unknown agent route")));
            return;
        }

        // ---------- signed-in users ----------
        if (route.equals("auth/me") && m.equals("GET")) { sendJson(ex, 200, cr.me(user(ex, true))); return; }
        if (route.equals("auth/logout") && m.equals("POST")) {
            ControlRoom.User u = user(ex, true);
            cr.logout(token(ex), u, ip);
            ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0" + secureFlag(ex));
            sendJson(ex, 200, Map.of("ok", true));
            return;
        }
        if (route.equals("auth/refresh") && m.equals("POST")) {
            ControlRoom.User u = user(ex, true);
            Map<String, Object> r = cr.refreshToken(token(ex), u, ip);
            if (ex.getRequestHeaders().getFirst("Authorization") == null)
                ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + r.get("token") + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=" + cr.platform.sessionLength().toSeconds() + secureFlag(ex));
            sendJson(ex, 200, r);
            return;
        }
        if (route.startsWith("auth/mfa/")) {
            ControlRoom.User u = user(ex, true);
            Map<String, Object> b = m.equals("POST") ? map(body(ex)) : Map.of();
            switch (route) {
                case "auth/mfa/status" -> sendJson(ex, 200, cr.mfa.status(u));
                case "auth/mfa/setup" -> sendJson(ex, 200, cr.mfa.setup(u, ip));
                case "auth/mfa/enable" -> sendJson(ex, 200, cr.mfa.enable(u, (String) b.get("code"), ip));
                case "auth/mfa/disable" -> { cr.mfa.disable(u, (String) b.get("password"), (String) b.get("code"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                default -> notFound(ex);
            }
            return;
        }
        if (route.equals("auth/password") && m.equals("POST")) {
            ControlRoom.User u = user(ex, true);
            Map<String, Object> b = map(body(ex));
            cr.changePassword(u, (String) b.get("current"), (String) b.get("new"), token(ex), ip);
            sendJson(ex, 200, Map.of("ok", true));
            return;
        }
        ControlRoom.User u = user(ex, false);
        // a feature module's route inside a kernel area (governance's /api/repo/analysis), by the longest whole-segment prefix
        Map.Entry<String, ModuleContext.UserRoute> sub = Modules.match(cr.modules.userRoutes, route);
        if (sub != null && sub.getKey().contains("/")) {
            sub.getValue().handle(ex, u, m, route.length() > sub.getKey().length() ? route.substring(sub.getKey().length() + 1) : "", ip);
            return;
        }
        switch (seg[0]) {
            case "dashboard" -> sendJson(ex, 200, cr.dashboard(u, q.get("tz")));
            // pages optional modules add (Document Automation): what is installed, for the menu's plug-in pages
            case "plugins" -> sendJson(ex, 200, Map.of("plugins", ConsolePlugin.installed()));
            // the feature modules running here (Settings > About)
            case "modules" -> sendJson(ex, 200, Map.of("modules", cr.modules.list()));
            case "changes" -> sendJson(ex, 200, cr.changes(u, q.get("since"), ControlRoom.intOr(q.get("wait"), 0)));
            case "license" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, cr.platform.license(u));
                else if (m.equals("POST") && seg.length == 1) sendJson(ex, 200, cr.licensing.install(u, (String) map(body(ex)).get("content"), ip));
                else if (m.equals("GET") && route.equals("license/assignments")) sendJson(ex, 200, cr.licensing.assignments(u));
                else if (m.equals("GET") && route.equals("license/usage")) sendJson(ex, 200, cr.licensing.usage(u, ControlRoom.intOr(q.get("days"), 90)));
                else if (m.equals("GET") && route.equals("license/usage/export")) sendText(ex, 200, "text/csv; charset=utf-8", cr.licensing.usageCsv(u), "license-use.csv");
                else if (m.equals("PUT") && route.equals("license/assignments")) {
                    Map<String, Object> b = map(body(ex));
                    sendJson(ex, 200, cr.licensing.assign(u, (String) b.get("license_type"), (String) b.get("principal"), !Boolean.FALSE.equals(b.get("assigned")), ip));
                }
                // manage review PL6: the Allocation list paged on the server, and seats given or taken back for many people
                else if (m.equals("GET") && route.equals("license/allocation")) sendJson(ex, 200, new LicenseAllocation(cr).page(u, q));
                else if (m.equals("POST") && route.equals("license/allocation/bulk")) {
                    Map<String, Object> b = map(body(ex));
                    List<String> names = b.get("principals") instanceof List<?> pl ? pl.stream().map(String::valueOf).toList() : List.of();
                    sendJson(ex, 200, new LicenseAllocation(cr).bulk(u, (String) b.get("license_type"), names, !Boolean.FALSE.equals(b.get("assigned")), ip));
                } else notFound(ex);
            }
            case "catalog" -> sendJson(ex, 200, Map.of("actions", cr.actionNames()));
            case "tasks" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("tasks", cr.tasks.tasks(u, q.get("status"), "true".equals(q.get("all")), ControlRoom.intOr(q.get("limit"), 500), ControlRoom.intOr(q.get("offset"), 0),
                        q.get("q"), q.get("sort"))));
                // run review Q18/Q19/Q21: several at once, delegations, forward or reassign, and a task's timeline
                else if (m.equals("POST") && seg.length == 2 && seg[1].equals("bulk")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, Map.of("results", cr.tasks.bulk(u, (List<Object>) b.get("ids"), String.valueOf(b.get("action")), (String) b.get("comment"), ip))); }
                else if (m.equals("GET") && seg.length == 2 && seg[1].equals("delegations")) sendJson(ex, 200, Map.of("delegations", cr.tasks.delegations(u, "true".equals(q.get("all")))));
                else if (m.equals("POST") && seg.length == 2 && seg[1].equals("delegations")) sendJson(ex, 200, cr.tasks.delegate(u, map(body(ex)), ip));
                else if (m.equals("DELETE") && seg.length == 3 && seg[1].equals("delegations")) { cr.tasks.endDelegation(u, seg[2], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("forward")) { Map<String, Object> b = map(body(ex)); cr.tasks.reassign(u, seg[1], (String) b.get("to"), (String) b.get("reason"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("timeline")) sendJson(ex, 200, Map.of("events", cr.tasks.timeline(u, seg[1])));
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("look")) sendJson(ex, 200, Map.of("others", cr.tasks.look(u, seg[1])));   // run review Q24
                else if (m.equals("POST") && seg.length == 3 && (seg[2].equals("claim") || seg[2].equals("release"))) { cr.tasks.claim(u, seg[1], seg[2].equals("release"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("complete")) {
                    Map<String, Object> b = map(body(ex));
                    sendJson(ex, 200, cr.tasks.complete(u, seg[1], (String) b.get("outcome"), b.get("answers") instanceof Map<?, ?> a ? (Map<String, Object>) a : Map.of(), (String) b.get("comment"), ip));
                }
                else notFound(ex);
            }
            // monitor review AG1-AG9: figures, the paged calls list, the CSV export (audit.export) and a call's logged prompt and answer (ai_prompts.view)
            case "governance" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, cr.platform.governance.overview(u, q));
                else if (m.equals("GET") && route.equals("governance/calls")) sendJson(ex, 200, cr.platform.governance.calls(u, q));
                else if (m.equals("GET") && route.equals("governance/export")) sendText(ex, 200, "text/csv; charset=utf-8", cr.platform.governance.csv(u, q, ip), "ai-calls.csv");
                else if (m.equals("GET") && seg.length == 4 && seg[1].equals("calls") && seg[3].equals("content")) sendJson(ex, 200, cr.platform.governance.content(u, seg[2], ip));
                else notFound(ex);
            }
            // model aliases of the AI gateway (4.0): the names services ask for, mapped to Model connections and fallbacks
            case "ai" -> {
                // with this month's use per alias and the default connection (Model names, 1 Dec 2026)
                // manage review CN2: seeing model names needs connections.view
                if (m.equals("GET") && route.equals("ai/v1/aliases")) { cr.connectionRules.requireView(u); sendJson(ex, 200, Map.of("aliases", cr.aiGateway.aliasesWithUsage(), "default", cr.aiGateway.defaults())); }
                else if (m.equals("GET") && route.equals("ai/v1/default")) { cr.connectionRules.requireView(u); sendJson(ex, 200, cr.aiGateway.defaults()); }
                // manage review CN7: where a deleted model name's callers would go, and keeping a model name as unavailable instead
                else if (m.equals("GET") && seg.length == 5 && route.startsWith("ai/v1/aliases/") && seg[4].equals("after-delete")) sendJson(ex, 200, cr.connectionRules.afterDelete(u, seg[3]));
                else if (m.equals("PUT") && seg.length == 5 && route.startsWith("ai/v1/aliases/") && seg[4].equals("unavailable")) {
                    cr.connectionRules.setUnavailable(u, seg[3], !Boolean.FALSE.equals(map(body(ex)).get("unavailable")), ip); sendJson(ex, 200, Map.of("ok", true));
                }
                else if (m.equals("PUT") && route.equals("ai/v1/default")) sendJson(ex, 200, cr.aiGateway.saveDefault(u, map(body(ex)), ip));
                else if (m.equals("PUT") && seg.length == 4 && route.startsWith("ai/v1/aliases/")) sendJson(ex, 200, cr.aiGateway.saveAlias(u, seg[3], map(body(ex)), ip));
                else if (m.equals("DELETE") && seg.length == 4 && route.startsWith("ai/v1/aliases/")) { cr.aiGateway.deleteAlias(u, seg[3], ip); sendJson(ex, 200, Map.of("ok", true)); }
                // Phase 4.13: thumbs up or down on an AI answer, with an optional comment
                else if (m.equals("POST") && route.equals("ai/feedback")) sendJson(ex, 200, new AiFeedback(cr).save(u, map(body(ex)), ip));
                else notFound(ex);
            }
            // help links (13 Nov 2026 round 3, item 6): where the Docs and Video links point, and links changed after
            // a release without rebuilding, from <data>/config/help-links.json ({"links": {"page:activity": {"doc": ".."}}})
            case "help-links" -> {
                if (!m.equals("GET")) { notFound(ex); return; }
                sendJson(ex, 200, helpLinks(u));
            }
            // Help > What's new in the console (Phase 3.10): what changed in this release, bundled like Studio's list
            case "whats-new" -> {
                if (!m.equals("GET")) { notFound(ex); return; }
                sendJson(ex, 200, Map.of("entries", whatsNew()));
            }
            // My account (round 3, item 9): a person's own profile, where they are signed in, and their runners
            // a ready runner installer (round 4, A1): GET runner-package/info says whether one can be made here;
            // GET runner-package?key=... streams the ZIP for a key the person made (My devices or Runner machines)
            case "runner-package" -> {
                if (!m.equals("GET")) { notFound(ex); return; }
                if (route.equals("runner-package/info")) { sendJson(ex, 200, RunnerPackage.availability(cr)); return; }
                java.time.Instant expires = RunnerPackage.checkKey(cr, u, q.get("key"));
                if (RunnerPackage.source(cr) == null) RunnerPackage.write(cr, OutputStream.nullOutputStream(), "", "", expires, "");   // says why, as an error
                securityHeaders(ex);
                ex.getResponseHeaders().set("Content-Type", "application/zip");
                ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"ooa-runner-" + u.username().replaceAll("[^A-Za-z0-9_.-]", "_") + ".zip\"");
                ex.getResponseHeaders().set("Cache-Control", "no-store");
                ex.sendResponseHeaders(200, 0);
                try (OutputStream os = ex.getResponseBody()) { RunnerPackage.write(cr, os, origin(ex), q.get("key"), expires, u.username()); }
                cr.audit.record(u.username(), "device.runner_package", "device", null, Map.of("from", String.valueOf(RunnerPackage.availability(cr).get("from"))), "ok", ip);
            }
            case "me" -> {
                if (m.equals("GET") && route.equals("me/profile")) sendJson(ex, 200, cr.myAccount.profile(u));
                else if (m.equals("GET") && route.equals("me/sessions")) sendJson(ex, 200, Map.of("sessions", cr.myAccount.sessions(u, token(ex))));
                else if (m.equals("POST") && route.equals("me/sessions/end-others")) sendJson(ex, 200, Map.of("ended", cr.myAccount.signOutOthers(u, token(ex), ip)));
                else if (m.equals("GET") && route.equals("me/devices")) sendJson(ex, 200, cr.myAccount.devices(u));
                // stage B (My settings): edit the profile, choose the default runner, connect this computer, device credentials
                else if (m.equals("PUT") && route.equals("me/profile")) { cr.myAccount.updateProfile(u, map(body(ex)), ip); sendJson(ex, 200, cr.myAccount.profile(u)); }
                else if (m.equals("GET") && route.equals("me/runner-choices")) sendJson(ex, 200, Map.of("runners", cr.myAccount.runnerChoices(u)));
                else if (m.equals("PUT") && route.equals("me/default-runner")) { cr.myAccount.chooseDefault(u, (String) map(body(ex)).get("device_id"), ip); sendJson(ex, 200, cr.myAccount.devices(u)); }
                else if (m.equals("POST") && route.equals("me/connect-key")) sendJson(ex, 200, cr.myAccount.connectKey(u, ip));
                else if (m.equals("PUT") && route.equals("me/device-credentials")) {
                    Map<String, Object> b = map(body(ex));
                    DeviceLogin.set(cr, u, (String) b.get("device_id"), (String) b.get("username"), (String) b.get("password"), ip);
                    sendJson(ex, 200, Map.of("ok", true));
                }
                else if (m.equals("DELETE") && route.equals("me/device-credentials")) { DeviceLogin.clear(cr, u, q.get("device_id"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && seg.length == 4 && seg[1].equals("devices") && (seg[3].equals("check-login") || seg[3].equals("apply-login"))) {
                    DeviceLogin.request(cr, u, seg[2], seg[3].equals("apply-login"), ip);
                    sendJson(ex, 200, Map.of("asked", true));
                }
                else notFound(ex);
            }
            case "database" -> {
                if (!m.equals("GET")) { notFound(ex); return; }
                cr.require(u, "settings.manage", "see the database details");
                sendJson(ex, 200, cr.db.info());
            }
            case "settings" -> {
                // G43: phone notifications for the signed-in person, and a test card for the Teams channel
                if (route.equals("me/push") && m.equals("GET")) { sendJson(ex, 200, cr.taskChannels.pushStatus(u)); return; }
                if (route.equals("me/push") && m.equals("POST")) { sendJson(ex, 200, cr.taskChannels.pushEnable(u, ip)); return; }
                if (route.equals("me/push") && m.equals("DELETE")) { cr.taskChannels.pushDisable(u, ip); sendJson(ex, 200, Map.of("ok", true)); return; }
                if (route.equals("me/push/test") && m.equals("POST")) { sendJson(ex, 200, cr.taskChannels.pushTest(u)); return; }
                if (m.equals("POST") && route.equals("settings/teams-test")) { sendJson(ex, 200, cr.taskChannels.teamsTest(u)); return; }
                if (m.equals("GET") && route.equals("settings/scim-tokens")) { sendJson(ex, 200, Map.of("tokens", cr.scim.tokens(u))); return; }
                if (m.equals("POST") && route.equals("settings/scim-tokens")) { sendJson(ex, 200, cr.scim.makeToken(u, (String) map(body(ex)).get("name"), ip)); return; }
                if (m.equals("DELETE") && route.startsWith("settings/scim-tokens/") && seg.length == 3) { cr.scim.revokeToken(u, seg[2], ip); sendJson(ex, 200, Map.of("ok", true)); return; }
                if (m.equals("POST") && route.equals("settings/ldap-test")) { cr.require(u, "settings.manage", "test the directory"); sendJson(ex, 200, cr.directory.test((String) map(body(ex)).get("username"))); return; }
                if (m.equals("POST") && route.equals("settings/siem-test")) { cr.require(u, "settings.manage", "test the SIEM connection"); sendJson(ex, 200, cr.syslog.testHttps(u.username())); return; }
                if (m.equals("POST") && route.equals("settings/syslog-test")) { cr.require(u, "settings.manage", "test the syslog connection"); sendJson(ex, 200, cr.syslog.test(u.username())); }
                else if (m.equals("POST") && route.equals("settings/mail-test")) sendJson(ex, 200, cr.mailer.test(u, (String) map(body(ex)).get("to"), ip));
                else if (m.equals("GET") && route.equals("settings/history")) sendJson(ex, 200, cr.platform.settingsAdmin.history(u, q.get("name")));
                else if (m.equals("GET") && route.equals("settings/export")) sendJson(ex, 200, cr.platform.settingsAdmin.export(u));
                else if (m.equals("POST") && route.equals("settings/import")) sendJson(ex, 200, cr.platform.settingsAdmin.importSettings(u, map(body(ex)), ip));
                else if (m.equals("POST") && route.equals("settings/reset")) sendJson(ex, 200, cr.platform.settingsAdmin.reset(u, map(body(ex)), ip));
                // manage review PL1: the settings (allow-lists, proxies, sign-in and log targets) are for those who manage them
                else if (m.equals("GET")) { cr.require(u, "settings.manage", "see the settings"); sendJson(ex, 200, cr.platform.settings()); }
                else if (m.equals("PUT")) sendJson(ex, 200, cr.platform.updateSettingsGuarded(u, map(body(ex)), ip));
                else notFound(ex);
            }
            case "roles" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("roles", cr.platform.roles(u), "permissions", Rbac.all()));
                else if (m.equals("GET") && seg.length == 2) sendJson(ex, 200, cr.platform.roles(u).stream().filter(r -> seg[1].equals(r.get("name"))).findFirst().orElseThrow(() -> ControlRoom.notFound("Role " + seg[1])));
                // manage review P7: create refuses a name in use; an edit carries the version it started from
                else if (m.equals("POST") && seg.length == 1) { Map<String, Object> b = map(body(ex)); cr.platform.createRole(u, (String) b.get("name"), (String) b.get("description"), b.get("permissions"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("PUT") && seg.length == 2) { Map<String, Object> b = map(body(ex)); cr.platform.saveRole(u, seg[1], (String) b.get("description"), b.get("permissions"), (String) b.get("version"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("DELETE") && seg.length == 2) { cr.platform.deleteRole(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "apikeys" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("keys", cr.platform.apiKeys(u)));
                else if (m.equals("POST") && seg.length == 1) { Map<String, Object> b = map(body(ex));
                    if (b.get("days") != null && !(b.get("days") instanceof Number)) throw new OoaException("CR.BAD_INPUT", "The days a key works for are a number");
                    sendJson(ex, 200, cr.platform.createApiKey(u, (String) b.get("name"), b.get("days") instanceof Number n ? n.intValue() : 90, b.get("scope") == null ? null : String.valueOf(b.get("scope")), ip)); }
                else if (m.equals("DELETE") && seg.length == 2) { cr.platform.deleteApiKey(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "pools" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("pools", cr.platform.pools(u)));
                else if (m.equals("GET") && seg.length == 2) sendJson(ex, 200, cr.platform.pools(u).stream().filter(p0 -> seg[1].equals(p0.get("id"))).findFirst().orElseThrow(() -> ControlRoom.notFound("Runner pool")));
                else if (m.equals("POST") && seg.length == 1) sendJson(ex, 200, cr.platform.savePool(u, null, map(body(ex)), ip));
                else if (m.equals("PUT") && seg.length == 2) sendJson(ex, 200, cr.platform.savePool(u, seg[1], map(body(ex)), ip));
                else if (m.equals("DELETE") && seg.length == 2) { cr.platform.deletePool(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                // a pool's auto-scaling (the runner-management module's route pool-scaling/{pool})
                else if (seg.length == 3 && seg[2].equals("scaling") && cr.modules.userRoutes.get("pool-scaling") instanceof ModuleContext.UserRoute ps) ps.handle(ex, u, m, seg[1], ip);
                else notFound(ex);
            }
            case "teams" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("teams", cr.teams.list(u)));
                else if (m.equals("POST") && seg.length == 1) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.teams.save(u, null, (String) b.get("name"), (String) b.get("description"), ip)); }
                else if (m.equals("PUT") && seg.length == 2) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.teams.save(u, seg[1], (String) b.get("name"), (String) b.get("description"), ip)); }
                else if (m.equals("DELETE") && seg.length == 2) { cr.teams.delete(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                // manage review P8: a whole list carries the version it was read at (a stale one is refused); PATCH sends only adds and removes
                else if (m.equals("PUT") && seg.length == 3 && seg[2].equals("members")) { Map<String, Object> b = map(body(ex)); cr.teams.setMembers(u, seg[1], (List<Object>) b.get("members"), (String) b.get("version"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("PATCH") && seg.length == 3 && seg[2].equals("members")) { Map<String, Object> b = map(body(ex)); cr.teams.changeMembers(u, seg[1], (List<Object>) b.get("add"), ControlRoom.csvList(b.get("remove")), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "vault" -> {
                String locker = q.get("locker"), name = q.get("name");
                if (m.equals("GET") && route.equals("vault/status")) sendJson(ex, 200, cr.vaultAdmin.status(u));
                else if (m.equals("POST") && route.equals("vault/rotate")) sendJson(ex, 200, cr.vaultAdmin.rotate(u, ip));
                else if (m.equals("GET") && route.equals("vault/credential")) sendJson(ex, 200, cr.vaultAdmin.credential(u, locker, name));
                else if (m.equals("GET") && route.equals("vault/requests")) sendJson(ex, 200, Map.of("requests", cr.vaultAdmin.requests(u)));
                // manage review V1: the password is typed again, so it travels in the body (never the address)
                else if (m.equals("POST") && route.equals("vault/value")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.vaultAdmin.unmaskedValue(u, (String) b.get("locker"), (String) b.get("name"), (String) b.get("attribute"), (String) b.get("password"), ip)); }
                else if (m.equals("PUT") && route.equals("vault/credential")) { List<String> cleared = cr.vaultAdmin.saveCredential(u, locker, name, map(body(ex)), ip); sendJson(ex, 200, Map.of("ok", true, "values_cleared", cleared)); }
                // manage review V6: a reason, where used, restorable; V7: the list as a server page
                else if (m.equals("DELETE") && route.equals("vault/credential")) sendJson(ex, 200, cr.vaultAdmin.deleteCredential(u, locker, name, q.get("reason"), "1".equals(q.get("in_use_ok")), ip));
                else if (m.equals("POST") && route.equals("vault/credentials/delete")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.vaultAdmin.trash.deleteMany(u, (List<Object>) b.get("items"), b.get("reason"), Boolean.TRUE.equals(b.get("in_use_ok")), ip)); }
                else if (m.equals("GET") && route.equals("vault/credentials")) sendJson(ex, 200, cr.vaultAdmin.list.page(u, q));
                else if (m.equals("GET") && route.equals("vault/where-used")) sendJson(ex, 200, Map.of("used_in", cr.vaultAdmin.whereUsed(u, locker, name)));
                else if (m.equals("GET") && route.equals("vault/trash")) sendJson(ex, 200, Map.of("deleted", cr.vaultAdmin.trash.list(u), "days", cr.vaultAdmin.trash.days()));
                else if (m.equals("POST") && route.equals("vault/trash/restore")) { cr.vaultAdmin.trash.restore(u, (String) map(body(ex)).get("id"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("DELETE") && route.equals("vault/trash")) { cr.vaultAdmin.trash.purge(u, q.get("id"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("PUT") && route.equals("vault/my-value")) { Map<String, Object> b = map(body(ex)); cr.vaultAdmin.setMyValue(u, (String) b.get("locker"), (String) b.get("name"), (String) b.get("attribute"), (String) b.get("value"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("DELETE") && route.equals("vault/my-value")) { cr.vaultAdmin.deleteMyValue(u, locker, name, q.get("attribute"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "analytics" -> {
                // the savings settings are the kernel's; everything else is the insights module's
                if (m.equals("POST") && route.equals("analytics/goal")) sendJson(ex, 200, cr.platform.setSavingsGoal(u, map(body(ex)), ip));
                else if (m.equals("POST") && route.equals("analytics/queue-savings")) { Map<String, Object> b = map(body(ex)); cr.platform.setQueueSavings(u, String.valueOf(b.get("queue_id")), b, ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (cr.modules.userRoutes.get("analytics") instanceof ModuleContext.UserRoute mr) mr.handle(ex, u, m, route.startsWith("analytics/") ? route.substring(10) : "", ip);
                else notFound(ex);
            }
            case "queue-models" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("models", cr.platform.workItemModels(u)));
                else if (m.equals("POST") && seg.length == 1) sendJson(ex, 200, cr.platform.saveWorkItemModel(u, null, map(body(ex)), ip));
                else if (m.equals("PUT") && seg.length == 2) sendJson(ex, 200, cr.platform.saveWorkItemModel(u, seg[1], map(body(ex)), ip));
                else if (m.equals("DELETE") && seg.length == 2) { cr.platform.deleteWorkItemModel(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "lifecycle" -> {
                if (m.equals("POST") && route.equals("lifecycle/export")) {
                    Map<String, Object> b = map(body(ex));
                    sendJson(ex, 200, cr.lifecycle.export(u, (List<Object>) b.get("paths"), b.get("version"), !Boolean.FALSE.equals(b.get("include_dependencies")), ip));
                } else if (m.equals("POST") && route.equals("lifecycle/import")) {
                    Map<String, Object> b = map(body(ex));
                    sendJson(ex, 200, cr.lifecycle.importBundle(u, b.get("bundle") instanceof Map<?, ?> bm ? (Map<String, Object>) bm : null, (String) b.get("conflict"),
                            Boolean.TRUE.equals(b.get("production")), (String) b.get("target_folder"), ip));
                } else if (m.equals("GET") && route.equals("lifecycle/targets")) sendJson(ex, 200, cr.lifecycle.targets(u));
                else if (m.equals("POST") && route.equals("lifecycle/promote")) sendJson(ex, 200, cr.lifecycle.promote(u, map(body(ex)), ip));
                else notFound(ex);
            }
            case "templates" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, cr.templates.list(u));
                else if (m.equals("POST") && route.equals("templates/install")) {
                    Map<String, Object> b = map(body(ex));
                    sendJson(ex, 200, cr.templates.install(u, (String) b.get("source"), (String) b.get("id"), (String) b.get("folder"), ip));
                } else if (m.equals("POST") && route.equals("templates/update")) {
                    Map<String, Object> b = map(body(ex));
                    sendJson(ex, 200, cr.templates.update(u, (String) b.get("source"), (String) b.get("id"), ip));
                } else if (m.equals("POST") && route.equals("templates/share")) {
                    Map<String, Object> b = map(body(ex));
                    List<String> processes = b.get("processes") instanceof List<?> pl ? pl.stream().map(String::valueOf).toList() : List.of();   // Document Automation processes
                    sendJson(ex, 200, cr.templates.share(u, (String) b.get("path"), (String) b.get("name"), (String) b.get("description"), (String) b.get("category"), processes, ip));
                } else if (m.equals("POST") && route.equals("templates/catalogue")) {
                    Map<String, Object> b = map(body(ex));
                    sendJson(ex, 200, cr.templates.upload(u, (String) b.get("text"), Boolean.TRUE.equals(b.get("older")), ip));
                }
                else if (m.equals("DELETE") && route.equals("templates/catalogue")) sendJson(ex, 200, cr.templates.removeUpload(u, ip));
                else if (m.equals("PUT") && route.equals("templates/folders")) {
                    Map<String, Object> b = map(body(ex));
                    List<String> fs = new ArrayList<>();
                    if (b.get("folders") instanceof List<?> l) for (Object o : l) fs.add(String.valueOf(o));
                    Map<String, String> placed = new LinkedHashMap<>();
                    if (b.get("placed") instanceof Map<?, ?> pm) pm.forEach((k, v) -> placed.put(String.valueOf(k), String.valueOf(v)));
                    sendJson(ex, 200, cr.templates.arrange(u, fs, placed, ip));
                }
                else notFound(ex);
            }
            case "queues" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("queues", cr.platform.queues(u)));
                else if (m.equals("GET") && seg.length == 2) sendJson(ex, 200, cr.platform.queue(u, seg[1]));
                else if (m.equals("PUT") && seg.length == 3 && seg[2].equals("members")) { cr.platform.setQueueMembers(u, seg[1], (List<Object>) map(body(ex)).get("members"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("GET") && seg.length == 4 && seg[2].equals("items") && seg[3].equals("export"))
                {
                    Map<String, Object> out = cr.platform.exportCsv(u, seg[1], q.get("status"), q.get("q"), q.get("tag"), ip);
                    ex.getResponseHeaders().set("X-Rows", String.valueOf(out.get("rows")));
                    if (Boolean.TRUE.equals(out.get("cut"))) ex.getResponseHeaders().set("X-Cut", String.valueOf(Platform.EXPORT_MAX));   // run review Q6
                    sendText(ex, 200, "text/csv; charset=utf-8", (String) out.get("csv"), "work-items.csv");
                }
                else if (m.equals("GET") && seg.length == 4 && seg[2].equals("items")) sendJson(ex, 200, cr.platform.item(u, seg[1], seg[3]));
                else if (m.equals("PUT") && seg.length == 4 && seg[2].equals("items")) { cr.platform.updateItem(u, seg[1], seg[3], map(body(ex)), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && seg.length == 4 && seg[2].equals("items") && seg[3].equals("csv")) sendJson(ex, 200, cr.platform.importCsv(u, seg[1], (String) map(body(ex)).get("csv"), ip));
                else if (m.equals("POST") && seg.length == 4 && seg[2].equals("items") && seg[3].equals("xlsx")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.platform.importXlsx(u, seg[1], (String) b.get("file"), (String) b.get("sheet"), ip)); }
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("export")) sendJson(ex, 200, cr.platform.exportQueue(u, seg[1], "true".equals(q.get("items"))));
                else if (m.equals("POST") && route.equals("queues/import")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.platform.importQueue(u, b.get("definition") instanceof Map<?, ?> dm ? (Map<String, Object>) dm : null, (String) b.get("name"), ip)); }
                else if (m.equals("POST") && seg.length == 1) sendJson(ex, 200, cr.platform.saveQueue(u, null, map(body(ex)), ip));
                else if (m.equals("PUT") && seg.length == 2) sendJson(ex, 200, cr.platform.saveQueue(u, seg[1], map(body(ex)), ip));
                else if (m.equals("DELETE") && seg.length == 2) { cr.platform.deleteQueue(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && seg.length == 3 && (seg[2].equals("start") || seg[2].equals("stop"))) { cr.platform.setProcessing(u, seg[1], seg[2].equals("start"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("items"))   // run review Q8: filters and sort from the address
                    sendJson(ex, 200, cr.platform.items(u, seg[1], q, ControlRoom.intOr(q.get("limit"), 100), ControlRoom.intOr(q.get("offset"), 0)));
                else if (m.equals("GET") && seg.length == 5 && seg[2].equals("items") && seg[4].equals("history")) sendJson(ex, 200, Map.of("events", cr.platform.itemHistory(u, seg[1], seg[3])));   // Q9
                else if (m.equals("POST") && seg.length == 5 && seg[2].equals("items") && seg[3].equals("matching")) {   // run review Q7: every item matching the filter
                    Map<String, Object> b = map(body(ex));
                    Map<String, String> f = new HashMap<>();
                    if (b.get("filter") instanceof Map<?, ?> fm) fm.forEach((k, v) -> { if (v != null) f.put(String.valueOf(k), String.valueOf(v)); });
                    sendJson(ex, 200, cr.platform.updateMatching(u, seg[1], f, seg[4], ControlRoom.instantOr(b.get("until")), (String) b.get("reason"), ip));
                }
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("items")) sendJson(ex, 200, cr.platform.addItems(u, seg[1], (List<Object>) map(body(ex)).get("items"), ip));
                // G31: tags, unlock, delete by filter, copy and move
                else if (m.equals("POST") && seg.length == 4 && seg[2].equals("items") && seg[3].equals("tag")) {
                    Map<String, Object> b = map(body(ex));
                    sendJson(ex, 200, Map.of("changed", cr.platform.queueTools.retag(u, u.username(), seg[1], (List<Object>) b.get("ids"), b.get("add"), b.get("remove"), ip)));
                }
                else if (m.equals("POST") && seg.length == 4 && seg[2].equals("items") && seg[3].equals("unlock"))
                    sendJson(ex, 200, Map.of("unlocked", cr.platform.queueTools.unlock(u, u.username(), seg[1], (List<Object>) map(body(ex)).get("ids"), null, ip)));
                else if (m.equals("POST") && seg.length == 4 && seg[2].equals("items") && seg[3].equals("purge"))
                    sendJson(ex, 200, Map.of("deleted", cr.platform.queueTools.deleteMatching(u, u.username(), seg[1], map(body(ex)), ip)));
                else if (m.equals("POST") && seg.length == 4 && seg[2].equals("items") && (seg[3].equals("copy") || seg[3].equals("move"))) {
                    Map<String, Object> b = map(body(ex));
                    sendJson(ex, 200, cr.platform.queueTools.transfer(u, u.username(), seg[1], String.valueOf(b.get("to_queue")), b, seg[3].equals("move"), ip));
                }
                // Phase 3.11: priority and data fields of several items at once
                else if (m.equals("POST") && seg.length == 4 && seg[2].equals("items") && seg[3].equals("change")) {
                    Map<String, Object> b = map(body(ex));
                    sendJson(ex, 200, cr.platform.changeItems(u, seg[1], b.get("ids") instanceof List<?> l ? (List<Object>) l : null, b.get("priority"), b.get("set"), ip));
                }
                else if (m.equals("POST") && seg.length == 4 && seg[2].equals("items")) {
                    Map<String, Object> b = map(body(ex));
                    Map<String, Object> r = new LinkedHashMap<>(cr.platform.updateItems(u, seg[1], (List<Object>) b.get("ids"), seg[3], ControlRoom.instantOr(b.get("until")), ip, true, (String) b.get("reason")));
                    r.put("ok", true);
                    sendJson(ex, 200, r);
                }
                else if (m.equals("POST") && seg.length == 5 && seg[2].equals("items") && seg[4].equals("validate")) sendJson(ex, 200, cr.platform.validateItem(u, seg[1], seg[3], map(body(ex)), ip));
                else notFound(ex);
            }
            case "connections" -> {
                if (m.equals("GET") && seg.length == 1 && q.get("offset") != null) sendJson(ex, 200, ControlRoom.page("connections", ConnectionRules.filtered(cr.platform.modelConnections(u), q), q));   // CN9
                else if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("connections", cr.platform.modelConnections(u)));
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("used-by")) sendJson(ex, 200, cr.connectionRules.usedBy(u, seg[1]));   // CN6
                else if (m.equals("POST") && route.equals("connections/test")) sendJson(ex, 200, cr.platform.testModelConnection(u, map(body(ex)), ip));
                else if (m.equals("PUT") && seg.length == 2) { Map<String, Object> b = new LinkedHashMap<>(map(body(ex))); b.put("name", seg[1]); cr.platform.saveModelConnection(u, b, ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("DELETE") && seg.length == 2) { cr.platform.deleteModelConnection(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "run-as" -> {   // run review X2: who may run agents as this person
                if (seg.length != 2) { notFound(ex); return; }
                String who = URLDecoder.decode(seg[1], StandardCharsets.UTF_8);
                if (m.equals("GET")) sendJson(ex, 200, Map.of("grants", cr.runAsGrants.list(u, who), "used_by", cr.runAsGrants.usedBy(u, who)));
                else if (m.equals("POST")) { cr.runAsGrants.grant(u, who, (String) map(body(ex)).get("principal"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("DELETE")) { cr.runAsGrants.revoke(u, who, q.get("principal"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "calendars" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("calendars", cr.platform.calendars(u)));
                else if (m.equals("PUT") && seg.length == 2) {   // weekend (gap G34) is changed only when the body has it
                    Map<String, Object> b = map(body(ex));
                    cr.platform.saveCalendar(u, URLDecoder.decode(seg[1], StandardCharsets.UTF_8), b.get("dates"), b.get("weekend"), b.containsKey("weekend"), ip);
                    sendJson(ex, 200, Map.of("ok", true));
                }
                else if (m.equals("DELETE") && seg.length == 2) { cr.platform.deleteCalendar(u, URLDecoder.decode(seg[1], StandardCharsets.UTF_8), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "toolkits" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("toolkits", cr.platform.toolkits(u)));
                else if (m.equals("GET") && route.equals("toolkits/custom")) sendJson(ex, 200, Map.of("versions", cr.customToolkits.list(u)));
                else if (m.equals("POST") && route.equals("toolkits/custom")) {
                    // the request body is the signed jar itself
                    sendJson(ex, 200, cr.customToolkits.upload(u, ex.getRequestBody().readNBytes(CustomToolkits.MAX_BYTES + 1), ip));
                }
                else if (m.equals("DELETE") && seg.length == 3 && seg[1].equals("custom")) sendJson(ex, 200, cr.customToolkits.delete(u, seg[2], "1".equals(q.get("confirm")) || "true".equals(q.get("confirm")), ip));
                else if (m.equals("POST") && seg.length == 4 && seg[1].equals("custom") && seg[3].equals("default")) sendJson(ex, 200, cr.customToolkits.setDefault(u, seg[2], ip));
                else if (m.equals("POST") && route.equals("toolkits/custom/delete-unused")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, Map.of("results", cr.customToolkits.deleteUnused(u, b.get("ids") instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of(), ip))); }
                else if (m.equals("GET") && route.equals("toolkits/store")) sendJson(ex, 200, cr.storeToolkits.list(u));
                else if (m.equals("GET") && route.equals("toolkits/publishers")) sendJson(ex, 200, Map.of("publishers", cr.customToolkits.publishers(u)));
                else if (m.equals("POST") && route.equals("toolkits/publishers")) { Map<String, Object> b = map(body(ex)); cr.customToolkits.addPublisher(u, (String) b.get("publisher"), (String) b.get("public_key"), Boolean.TRUE.equals(b.get("replace")), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("DELETE") && seg.length == 3 && seg[1].equals("publishers")) { cr.customToolkits.removePublisher(u, URLDecoder.decode(seg[2], StandardCharsets.UTF_8), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("used-by")) sendJson(ex, 200, Map.of("agents", cr.platform.toolkitUsers(u, seg[1])));
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("versions")) sendJson(ex, 200, cr.platform.toolkitVersions(u, seg[1]));
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("update-agents")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.platform.updateToolkitRange(u, seg[1], (String) b.get("range"), b.get("paths") instanceof List<?> l ? (List<Object>) l : null, ip)); }
                else if (m.equals("PATCH") && seg.length == 2) { cr.platform.setToolkitEnabled(u, seg[1], Boolean.TRUE.equals(map(body(ex)).get("enabled")), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "users" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, cr.usersPage(u, q));
                else if (m.equals("GET") && seg.length == 2) sendJson(ex, 200, cr.userDetail(u, seg[1]));
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("owns")) sendJson(ex, 200, cr.userOwns(u, seg[1]));   // run review part 2, A7/M7
                else if (m.equals("DELETE") && seg.length == 2) { cr.deleteUser(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && seg.length == 1) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.createUser(u, (String) b.get("username"), (String) b.get("display_name"), (String) b.get("role"), ip)); }
                else if (m.equals("PATCH") && seg.length == 2) { cr.updateUser(u, seg[1], map(body(ex)), ip); sendJson(ex, 200, Map.of("ok", true)); }
                // manage review P10: CSV import (apply false: a preview with each line's errors) and one change for several people, with a reason
                else if (m.equals("POST") && route.equals("users/import")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.people.importUsers(u, (String) b.get("csv"), Boolean.TRUE.equals(b.get("apply")), Boolean.TRUE.equals(b.get("mail")), ip)); }
                else if (m.equals("POST") && route.equals("users/bulk")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.people.bulk(u, (String) b.get("action"), ControlRoom.csvList(b.get("ids")), (String) b.get("value"), (String) b.get("reason"), ip)); }
                // manage review P2: resets carry a reason
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("reset-password")) sendJson(ex, 200, cr.resetPassword(u, seg[1], (String) map(body(ex)).get("reason"), ip));
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("unlock")) { cr.unlockUser(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("reset-mfa")) { cr.mfa.reset(u, seg[1], (String) map(body(ex)).get("reason"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("PUT") && seg.length == 3 && seg[2].equals("default-device")) { cr.setDefaultDevice(u, seg[1], (String) map(body(ex)).get("device_id"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "repo" -> {
                String p = q.get("path");
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("bots", cr.repoList(u, q.get("q"), q.get("folder"), "true".equals(q.get("deleted")))));
                else if (m.equals("GET") && route.equals("repo/folders")) {
                    // above: names of the folders on the way that may not be opened; top_access: what the person may do at the top level
                    List<Map<String, Object>> open = cr.folders.list(u);
                    sendJson(ex, 200, Map.of("folders", open, "above", com.oneofficeautomation.controlroom.repository.Folders.above(open), "top_access", cr.folders.access(u.username(), u.role(), "x")));
                }
                else if (m.equals("POST") && route.equals("repo/folders")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.folders.create(u, (String) b.get("path"), (String) b.get("description"), ip)); }
                else if (m.equals("DELETE") && route.equals("repo/folders")) { cr.folders.delete(u, p, ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && route.equals("repo/folders/rename")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.folders.rename(u, (String) b.get("from"), (String) b.get("to"), ip)); }
                else if (m.equals("GET") && route.equals("repo/permissions")) {
                    List<Map<String, Object>> rows = cr.folders.permissions(u, q.get("folder"));
                    sendJson(ex, 200, Map.of("folder", q.getOrDefault("folder", ""), "permissions", rows, "version", com.oneofficeautomation.controlroom.repository.Folders.permissionsVersion(rows)));
                }
                else if (m.equals("PUT") && route.equals("repo/permissions")) { Map<String, Object> b = map(body(ex)); cr.folders.setPermissions(u, (String) b.get("folder"), (List<Object>) b.get("permissions"), b.get("version") instanceof String v ? v : null, ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("GET") && route.equals("repo/files")) sendJson(ex, 200, Map.of("files", cr.repoFiles.list(u, q.get("folder"))));
                else if (m.equals("PUT") && route.equals("repo/files")) {
                    // the request body is the file itself
                    byte[] content = ex.getRequestBody().readNBytes((int) RepoFiles.MAX_BYTES + 1);
                    sendJson(ex, 200, cr.repoFiles.put(u, p, content, ex.getRequestHeaders().getFirst("Content-Type"), ip));
                }
                else if (m.equals("GET") && route.equals("repo/files/content")) {
                    Map<String, Object> f = cr.repoFiles.get(u, p);
                    String name = RepoFiles.check(p).substring(RepoFiles.check(p).lastIndexOf('/') + 1);
                    sendBytes(ex, (byte[]) f.get("content"), "application/octet-stream", name);
                }
                else if (m.equals("DELETE") && route.equals("repo/files")) { cr.repoFiles.delete(u, p, ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && route.equals("repo/move")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.moveBot(u, (String) b.get("path"), (String) b.get("folder"), ip)); }
                else if (m.equals("POST") && route.equals("repo/copy")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.copyBot(u, (String) b.get("path"), (String) b.get("to"), ip)); }
                else if (m.equals("POST") && route.equals("repo/delete")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.deleteBot(u, (String) b.get("path"), (String) b.get("reason"), ip)); }
                else if (m.equals("POST") && route.equals("repo/recover")) { cr.recoverBot(u, (String) map(body(ex)).get("path"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("PUT") && route.equals("repo/labels")) {
                    Map<String, Object> b = map(body(ex));
                    if (!(b.get("version") instanceof Number v)) throw new OoaException("CR.BAD_INPUT", "Give the version to label");
                    cr.setLabel(u, (String) b.get("path"), (String) b.get("label"), v.intValue(), ip); sendJson(ex, 200, Map.of("ok", true));
                }
                else if (m.equals("DELETE") && route.equals("repo/labels")) { cr.removeLabel(u, p, q.get("label"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("GET") && route.equals("repo/dependencies")) sendJson(ex, 200, cr.dependencies(u, p, q.getOrDefault("version", "latest")));
                else if (m.equals("GET") && route.equals("repo/bot")) sendJson(ex, 200, cr.getBot(u, p, q.getOrDefault("version", "latest")));
                else if (m.equals("GET") && route.equals("repo/versions")) sendJson(ex, 200, Map.of("versions", cr.versions(u, p)));
                else if (m.equals("POST") && route.equals("repo/roi")) { Map<String, Object> b = map(body(ex)); if (b.containsKey("hourly_cost") || b.containsKey("estimated_runs_month")) cr.platform.setAgentSavings(u, b, ip); else cr.platform.setMinutesSaved(u, (String) b.get("path"), b.get("minutes_saved"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && route.equals("repo/checkout")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.checkout(u, (String) b.get("path"), b.get("version"), ip)); }
                else if (m.equals("POST") && route.equals("repo/undo-checkout")) { cr.undoCheckout(u, (String) map(body(ex)).get("path"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && route.equals("repo/checkin")) {
                    Map<String, Object> b = map(body(ex));
                    // base_version (RU-061, optional): the version the copy was made from; a newer one refuses the check-in
                    Integer base = b.get("base_version") instanceof Number n ? n.intValue() : null;
                    sendJson(ex, 200, cr.checkin(u, (String) b.get("path"), map(b.get("flow")), (String) b.get("comment"), Boolean.TRUE.equals(b.get("production")), base, ip));
                } else if (m.equals("POST") && route.equals("repo/production")) {
                    Map<String, Object> b = map(body(ex));
                    sendJson(ex, 200, cr.setOrRequestProduction(u, (String) b.get("path"), ((Number) b.get("version")).intValue(), (String) b.get("comment"), ip));
                } else notFound(ex);
            }
            case "cluster" -> { cr.require(u, "settings.manage", "see One CommandCenter nodes"); sendJson(ex, 200, Map.of("nodes", cr.cluster.nodes(), "this_node", cr.cluster.nodeId)); }
            case "backups" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, cr.backups.status(u));
                else if (m.equals("POST") && seg.length == 1) sendJson(ex, 200, cr.backups.backupNow(u, ip));
                else notFound(ex);
            }
            case "devices" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, cr.devicesPage(u, q));
                else if (m.equals("GET") && route.equals("devices/runasusers")) sendJson(ex, 200, Map.of("users", cr.runAsUsers(u)));
                else if (m.equals("GET") && seg.length == 2) sendJson(ex, 200, cr.deviceDetail(u, seg[1]));
                else if (m.equals("DELETE") && seg.length == 2) { cr.deleteDevice(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("PATCH") && seg.length == 1) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.updateDevices(u, ControlRoom.csv(b.get("ids")), b, ip)); }
                else if (m.equals("POST") && route.equals("devices/enabled")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.setDevicesEnabled(u, ControlRoom.csv(b.get("ids")), Boolean.TRUE.equals(b.get("enabled")), ip)); }   // run review R23
                else if (m.equals("POST") && route.equals("devices/maintenance")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.runnerCare.setMaintenance(u, ControlRoom.csv(b.get("ids")), (String) b.get("mode"), ip)); }
                else if (m.equals("POST") && seg.length == 3 && (seg[2].equals("logs") || seg[2].equals("screen"))) sendJson(ex, 200, cr.runnerCare.request(u, seg[1], seg[2], ip));
                else if (m.equals("GET") && seg.length == 3 && (seg[2].equals("logs") || seg[2].equals("screen"))) sendJson(ex, 200, cr.runnerCare.file(u, seg[1], seg[2]));
                else if (m.equals("POST") && route.equals("devices/update")) sendJson(ex, 200, cr.runnerUpdates.request(u, ControlRoom.csv(map(body(ex)).get("ids")), ip));
                else if (m.equals("GET") && route.equals("devices/update")) { Map<String, Object> mf = cr.runnerUpdates.manifest(); sendJson(ex, 200, mf == null ? Map.of("available", false) : Map.of("available", true, "build", mf.get("build"), "version", mf.get("version"), "auto", cr.platform.intSetting("runner_auto_update") == 1)); }
                else if (m.equals("POST") && route.equals("devices/registration-key")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.createRegistrationKey(u, ((Number) b.getOrDefault("hours", 24)).intValue(), Boolean.TRUE.equals(b.get("temporary")), ip)); }
                else if (m.equals("PATCH") && seg.length == 2) {
                    Map<String, Object> b = map(body(ex));
                    if (b.containsKey("name")) cr.renameDevice(u, seg[1], (String) b.get("name"), ip);
                    if (b.containsKey("enabled")) cr.setDeviceEnabled(u, seg[1], Boolean.TRUE.equals(b.get("enabled")), ip);
                    if (b.containsKey("nickname") || b.containsKey("description")) cr.runnerCare.describe(u, seg[1], (String) b.get("nickname"), (String) b.get("description"), ip);
                    if (b.containsKey("log_level") || b.containsKey("device_type") || b.containsKey("after_run") || b.containsKey("cpu_max") || b.containsKey("mem_max")) cr.updateDevices(u, List.of(seg[1]), b, ip);
                    sendJson(ex, 200, Map.of("ok", true));
                }
                else notFound(ex);
            }
            case "runs" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, cr.runsPage(u, q));
                else if (m.equals("GET") && seg.length == 2 && seg[1].equals("summary")) sendJson(ex, 200, cr.runSummary(u));   // run review R7
                else if (m.equals("GET") && seg.length == 2 && seg[1].equals("changes")) sendJson(ex, 200, cr.runChanges(u));   // run review R7b
                else if (m.equals("GET") && seg.length == 2 && seg[1].equals("failures")) sendJson(ex, 200, cr.runFailures(u, q));   // run review R10
                else if (m.equals("POST") && route.equals("runs/purge")) sendJson(ex, 200, cr.platform.purgeNow(u, map(body(ex)), ip));
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("ai-calls")) sendJson(ex, 200, Map.of("calls", cr.platform.aiCallsOfRun(u, seg[1])));
                // Phase 4.12: "Why did this fail?", answered by the One Chat module (its route run-explain, with the run id)
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("explain")) {
                    if (cr.modules.userRoutes.get("run-explain") instanceof ModuleContext.UserRoute re) re.handle(ex, u, m, seg[1], ip);
                    else notFound(ex);
                }
                // Phase 4.11: the run's trace, built from its events (spans, AI calls per step, tokens and cost)
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("trace")) sendJson(ex, 200, new com.oneofficeautomation.controlroom.runs.RunTrace(cr).trace(u, seg[1]));
                else if (m.equals("POST") && seg.length == 1) {
                    Map<String, Object> b = map(body(ex));
                    // several targets at once (run-as users and/or runners): one run each
                    if (b.get("run_as_users") instanceof List || b.get("device_ids") instanceof List) { sendJson(ex, 200, cr.deploy(u, b, ip)); return; }
                    sendJson(ex, 200, cr.startRun(u.username(), u.role(), (String) b.get("bot_path"), (String) b.get("device_id"), (String) b.get("pool_id"),
                            (Map<String, Object>) b.getOrDefault("inputs", Map.of()), b.get("source") instanceof String src && src.equals("api") ? "api" : "manual", ip,
                            cr.runPriority(u, b.get("priority")), (String) b.get("callback_url"), (String) b.get("run_as"), (String) b.get("mode"), b.get("run_window")));
                } else if (m.equals("GET") && seg.length == 2) sendJson(ex, 200, cr.run(u, seg[1], Long.parseLong(q.getOrDefault("after", "0"))));
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("rerun")) sendJson(ex, 200, cr.rerun(u, seg[1], ip));
                else if (m.equals("POST") && seg.length == 3) { cr.control(u, seg[1], seg[2], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "schedules" -> {
                if (m.equals("GET") && seg.length == 1) {   // run review X5b: with offset, one page searched and filtered on the server
                    Map<String, String> sq = query(ex);
                    sendJson(ex, 200, sq.containsKey("offset") ? cr.schedulesPage(u, sq) : Map.of("schedules", cr.schedules(u)));
                }
                else if (m.equals("POST") && route.equals("schedules/bulk")) sendJson(ex, 200, cr.bulkSchedules(u, map(body(ex)), ip));
                else if (m.equals("GET") && route.equals("schedules/upcoming")) sendJson(ex, 200, new UpcomingRuns(cr).list(u, query(ex)));   // run review U1-U7
                else if (m.equals("GET") && route.equals("schedules/timeline")) {   // run review S14
                    Map<String, String> tq = query(ex);
                    int d = 1;
                    try { if (tq.get("days") != null) d = Integer.parseInt(tq.get("days").trim()); } catch (NumberFormatException ignored) { /* one day */ }
                    sendJson(ex, 200, cr.scheduleTimeline(u, ControlRoom.instant(tq.get("from"), false), d));
                }
                else if (m.equals("POST") && route.equals("schedules/preview")) sendJson(ex, 200, cr.previewSchedule(u, map(body(ex))));
                // 29 Nov 2026: overlaps with other schedules on the same runner or pool, and a schedule's history
                else if (m.equals("POST") && route.equals("schedules/conflicts")) sendJson(ex, 200, cr.scheduleConflicts(u, map(body(ex))));
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("history")) {
                    String lim = query(ex).get("limit"), off = query(ex).get("offset");
                    int n = 50, o = 0;
                    try { if (lim != null) n = Integer.parseInt(lim.trim()); if (off != null) o = Integer.parseInt(off.trim()); } catch (NumberFormatException ignored) { /* the default */ }
                    sendJson(ex, 200, cr.scheduleHistory(u, seg[1], n, o));   // run review S14: paged
                }
                // one run skipped or moved (29 Nov 2026): the next runs as they will happen, a change, and undoing it
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("upcoming")) {
                    String c = query(ex).get("count");
                    int n = 10;
                    try { if (c != null) n = Integer.parseInt(c.trim()); } catch (NumberFormatException ignored) { /* the default */ }
                    sendJson(ex, 200, cr.scheduleUpcoming(u, seg[1], n));
                }
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("run-changes")) sendJson(ex, 200, cr.changeScheduleRun(u, seg[1], map(body(ex)), ip));
                else if (m.equals("DELETE") && seg.length == 4 && seg[2].equals("run-changes")) sendJson(ex, 200, cr.undoScheduleRunChange(u, seg[1], seg[3], ip));
                else if (m.equals("GET") && seg.length == 2) sendJson(ex, 200, cr.schedule(u, seg[1]));
                else if (m.equals("POST") && seg.length == 1) sendJson(ex, 200, cr.createSchedule(u, map(body(ex)), ip));
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("run")) sendJson(ex, 200, cr.runScheduleNow(u, seg[1], ip));
                else if (m.equals("PUT") && seg.length == 2) { cr.updateSchedule(u, seg[1], map(body(ex)), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("PATCH") && seg.length == 2) { cr.setScheduleEnabled(u, seg[1], Boolean.TRUE.equals(map(body(ex)).get("enabled")), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("DELETE") && seg.length == 2) { cr.deleteSchedule(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "triggers" -> {
                // DA-1: "Sign in with Microsoft" for the Outlook trigger: whether it is offered, start, and poll
                if (seg.length >= 2 && seg[1].equals("ms-signin")) {
                    cr.require(u, "triggers.manage", "manage triggers");
                    if (m.equals("GET") && seg.length == 2) sendJson(ex, 200, Map.of("ready", cr.microsoft.ready()));
                    else if (m.equals("POST") && seg.length == 2) sendJson(ex, 200, cr.microsoft.start(u));
                    else if (m.equals("GET") && seg.length == 3) sendJson(ex, 200, cr.microsoft.poll(u, seg[2]));
                    else notFound(ex);
                }
                else if (m.equals("GET") && seg.length == 1) {   // run review X5b
                    Map<String, String> tq = query(ex);
                    sendJson(ex, 200, tq.containsKey("offset") ? cr.triggersPage(u, tq) : Map.of("triggers", cr.triggers(u)));
                }
                else if (m.equals("POST") && route.equals("triggers/bulk")) sendJson(ex, 200, cr.bulkTriggers(u, map(body(ex)), ip));   // run review S24
                else if (m.equals("GET") && seg.length == 2) sendJson(ex, 200, cr.trigger(u, seg[1]));
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("history")) sendJson(ex, 200, cr.triggerHistory(u, seg[1], query(ex)));   // Phase 3.9
                else if (m.equals("PUT") && seg.length == 2) { cr.updateTrigger(u, seg[1], map(body(ex)), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && seg.length == 1) sendJson(ex, 200, cr.createTrigger(u, map(body(ex)), ip));
                else if (m.equals("PATCH") && seg.length == 2) { cr.setTriggerEnabled(u, seg[1], Boolean.TRUE.equals(map(body(ex)).get("enabled")), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && seg.length == 3 && (seg[2].equals("pause") || seg[2].equals("resume"))) { cr.setTriggerEnabled(u, seg[1], seg[2].equals("resume"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("pending")) sendJson(ex, 200, Map.of("events", cr.triggerPending(u, seg[1])));   // run review S15
                else if (m.equals("POST") && seg.length == 5 && seg[2].equals("pending")) sendJson(ex, 200, cr.actOnTriggerPending(u, seg[1], seg[3], seg[4], ip));
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("poll")) sendJson(ex, 200, cr.checkTriggerNow(u, seg[1]));
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("secret")) {   // run review S22
                    Object h = map(body(ex)).get("overlap_hours");
                    sendJson(ex, 200, cr.replaceWebhookSecret(u, seg[1], h instanceof Number n ? n.intValue() : 24, ip));
                }
                else if (m.equals("DELETE") && seg.length == 2) { cr.deleteTrigger(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "lockers" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("lockers", cr.lockers(u)));
                else if (m.equals("POST") && seg.length == 1) { Map<String, Object> b = map(body(ex)); cr.createLocker(u, (String) b.get("name"), (String) b.get("description"), b.get("consumers"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("PATCH") && seg.length == 2) { Map<String, Object> b = map(body(ex)); cr.updateLocker(u, seg[1], b.get("consumers"), b.get("owners"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("PUT") && seg.length == 4) { cr.setCredential(u, seg[1], seg[2], seg[3], (String) map(body(ex)).get("value"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("DELETE") && seg.length == 4) { cr.deleteCredential(u, seg[1], seg[2], seg[3], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("PUT") && seg.length == 3 && seg[2].equals("external")) {
                    Map<String, Object> b = new LinkedHashMap<>(map(body(ex)));
                    Object secret = b.remove("secret");
                    cr.linkExternalVault(u, seg[1], b, secret instanceof String sv ? sv : null, ip); sendJson(ex, 200, Map.of("ok", true));
                }
                else if (m.equals("DELETE") && seg.length == 3 && seg[2].equals("external")) { cr.linkExternalVault(u, seg[1], null, null, ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("test")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.testExternalVault(u, seg[1], (String) b.get("credential"), (String) b.get("attribute"), ip)); }
                else if (m.equals("PUT") && seg.length == 3 && seg[2].equals("members")) { cr.vaultAdmin.setMembers(u, seg[1], map(body(ex)), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("DELETE") && seg.length == 2) { cr.vaultAdmin.deleteLocker(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "globals" -> {
                // manage review SD2-SD5, SD9: a paged list, create apart from change, history and restore, where used, team values on demand, CSV
                if (m.equals("GET") && seg.length == 1 && q.get("offset") != null) sendJson(ex, 200, cr.sharedData.globalsPage(u, q));
                else if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("globals", cr.globals(u)));
                else if (m.equals("GET") && route.equals("globals/export")) sendText(ex, 200, "text/csv; charset=utf-8", cr.sharedData.globalsCsv(u), "shared-values.csv");
                else if (m.equals("POST") && route.equals("globals/import")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.sharedData.importGlobals(u, (String) b.get("csv"), Boolean.TRUE.equals(b.get("apply")), ip)); }
                else if (m.equals("POST") && seg.length == 1) { Map<String, Object> b = map(body(ex));
                    SharedData.requireValue(b);
                    cr.sharedData.setGlobal(u, b.get("name") == null ? null : String.valueOf(b.get("name")).strip(), b.get("value"), b.get("changeable") instanceof Boolean c ? c : null,
                        b.get("type") instanceof String t && !t.isBlank() ? t : null, b.get("description") instanceof String d ? d : null, Boolean.TRUE.equals(b.get("confirm_drop")), "create", ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("used-by")) sendJson(ex, 200, cr.sharedData.globalUsedBy(u, seg[1]));
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("teams")) sendJson(ex, 200, Map.of("team_values", cr.sharedData.teamValues(u, seg[1])));
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("history")) sendJson(ex, 200, Map.of("versions", cr.sharedData.history(u, "global", seg[1])));
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("restore")) { Map<String, Object> b = map(body(ex));
                    cr.sharedData.restore(u, "global", seg[1], String.valueOf(b.get("version")), Boolean.TRUE.equals(b.get("confirm_drop")), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("PUT") && seg.length == 2) { Map<String, Object> b = map(body(ex));
                    SharedData.requireValue(b);
                    cr.sharedData.setGlobal(u, seg[1], b.get("value"), b.get("changeable") instanceof Boolean c ? c : null, b.get("type") instanceof String t && !t.isBlank() ? t : null,
                        b.get("description") instanceof String d ? d : null, Boolean.TRUE.equals(b.get("confirm_drop")), "existing".equals(b.get("mode")) ? "update" : "upsert", ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("PUT") && seg.length == 4 && seg[2].equals("teams")) { cr.setTeamGlobal(u, seg[1], seg[3], map(body(ex)).get("value"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("DELETE") && seg.length == 4 && seg[2].equals("teams")) { cr.deleteTeamGlobal(u, seg[1], seg[3], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("PUT") && seg.length == 3 && seg[2].equals("mine")) { cr.setMyGlobal(u, seg[1], map(body(ex)).get("value"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("DELETE") && seg.length == 3 && seg[2].equals("mine")) { cr.deleteMyGlobal(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("DELETE") && seg.length == 2) { cr.deleteGlobal(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "connection-kinds" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("kinds", cr.connectionKinds(u)));
                else notFound(ex);
            }
            case "mail-accounts" -> {   // Mail accounts (MA-1): mailboxes set up once and chosen by name
                var mail = cr.mailAccounts;
                if (seg.length >= 2 && seg[1].equals("ms-signin")) {   // Sign in with Microsoft for a mail account (work or personal)
                    cr.require(u, "globals.manage", "make mail accounts");
                    if (m.equals("GET") && seg.length == 2) sendJson(ex, 200, Map.of("ready", cr.microsoft.ready()));
                    else if (m.equals("POST") && seg.length == 2) sendJson(ex, 200, cr.microsoft.start(u, query(ex).getOrDefault("audience", "organizations"), "true".equals(query(ex).get("write")), "true".equals(query(ex).get("send"))));
                    else if (m.equals("GET") && seg.length == 3) sendJson(ex, 200, cr.microsoft.poll(u, seg[2]));
                    else notFound(ex);
                }
                else if (m.equals("GET") && seg.length == 1) { cr.require(u, "globals.view", "see mail accounts"); sendJson(ex, 200, Map.of("accounts", mail.list(u), "providers", mail.providers.list())); }
                else if (m.equals("GET") && seg.length == 2 && seg[1].equals("detect")) { cr.require(u, "globals.view", "see mail accounts"); sendJson(ex, 200, mail.providers.detect(query(ex).get("address"))); }
                else if (m.equals("POST") && seg.length == 1) sendJson(ex, 200, mail.save(u, null, map(body(ex)), ip));
                else if (m.equals("GET") && seg.length == 2) sendJson(ex, 200, mail.get(u, seg[1]));
                else if (m.equals("PUT") && seg.length == 2) sendJson(ex, 200, mail.save(u, seg[1], map(body(ex)), ip));
                else if (m.equals("DELETE") && seg.length == 2) { mail.delete(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("test")) sendJson(ex, 200, mail.test(u, seg[1]));
                // MA-2: an account's rules, their order, trying conditions, reading now, and Not matched
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("rules")) sendJson(ex, 200, cr.mailRouter.rules(u, seg[1]));
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("rules")) sendJson(ex, 200, cr.mailRouter.saveRule(u, null, seg[1], map(body(ex)), ip));
                else if (m.equals("PUT") && seg.length == 4 && seg[2].equals("rules") && seg[3].equals("order")) {
                    Object ids = map(body(ex)).get("ids");
                    cr.mailRouter.order(u, seg[1], ids instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of(), ip);
                    sendJson(ex, 200, Map.of("ok", true));
                }
                else if (m.equals("POST") && seg.length == 4 && seg[2].equals("rules") && seg[3].equals("try")) sendJson(ex, 200, cr.mailRouter.tryRule(u, seg[1], map(body(ex))));
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("read")) sendJson(ex, 200, cr.mailRouter.readNow(u, seg[1]));
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("unmatched")) sendJson(ex, 200, Map.of("emails", cr.mailRouter.unmatched(u, seg[1])));
                else notFound(ex);
            }
            case "mail-rules" -> {
                if (m.equals("GET") && seg.length == 1) { Map<String, String> qq = query(ex); sendJson(ex, 200, Map.of("rules", cr.mailRouter.rulesFor(u, qq.getOrDefault("target_kind", ""), qq.getOrDefault("target", "")))); }
                else if (m.equals("PUT") && seg.length == 2) sendJson(ex, 200, cr.mailRouter.saveRule(u, seg[1], null, map(body(ex)), ip));
                else if (m.equals("DELETE") && seg.length == 2) { cr.mailRouter.deleteRule(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "mail-unmatched" -> {   // send a not-matched email to a rule's target now, or ignore it
                if (m.equals("POST") && seg.length == 3 && seg[2].equals("send")) { cr.mailRouter.handleUnmatched(u, seg[1], String.valueOf(map(body(ex)).get("rule")), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("ignore")) { cr.mailRouter.handleUnmatched(u, seg[1], null, ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "saved-connections" -> {
                // manage review CN9, CN10, SD4, SD5: a paged list, a test before or after saving, where used, history and restore
                if (m.equals("GET") && seg.length == 1 && q.get("offset") != null) sendJson(ex, 200, cr.sharedData.connectionsPage(u, q));
                else if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("connections", cr.connections(u)));
                else if (m.equals("POST") && route.equals("saved-connections/test")) sendJson(ex, 200, cr.sharedData.testConnection(u, null, map(body(ex)), ip));
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("test")) sendJson(ex, 200, cr.sharedData.testConnection(u, seg[1], null, ip));
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("used-by")) sendJson(ex, 200, cr.sharedData.connectionUsedBy(u, seg[1]));
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("history")) sendJson(ex, 200, Map.of("versions", cr.sharedData.history(u, "connection", seg[1])));
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("restore")) {
                    cr.sharedData.restore(u, "connection", seg[1], String.valueOf(map(body(ex)).get("version")), false, ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("PUT") && seg.length == 2) { cr.saveConnection(u, seg[1], map(body(ex)), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("DELETE") && seg.length == 2) { cr.deleteConnection(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "run-waits" -> {   // Activity > Suspended (G36): suspended runs, resume now, cancel
                // run review R13: paged and filtered when the page asks (offset), the plain list otherwise
                if (m.equals("GET") && seg.length == 1 && q.get("offset") != null) sendJson(ex, 200, cr.runWaits.page(u, q));
                else if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("waits", cr.runWaits.list(u, q.get("status"), q.get("limit") != null && q.get("limit").matches("\\d{1,3}") ? Integer.parseInt(q.get("limit")) : 200)));
                else if (m.equals("POST") && route.equals("run-waits/bulk")) {
                    Map<String, Object> b = map(body(ex));
                    sendJson(ex, 200, cr.runWaits.bulk(u, ControlRoom.csv(b.get("ids")), String.valueOf(b.get("action")), b.get("result") instanceof Map<?, ?> r ? (Map<String, Object>) r : null, ip));
                }
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("resume")) {
                    Map<String, Object> b = map(body(ex));
                    sendJson(ex, 200, cr.runWaits.resumeNow(u, seg[1], b.get("result") instanceof Map<?, ?> r ? (Map<String, Object>) r : null, ip));
                }
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("cancel")) { cr.runWaits.cancel(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "event-subscriptions" -> {   // Manage > Event subscriptions (G38)
                // Phase 4.11: trace export (OTLP), before the subscription routes, as "otlp" is not a subscription id
                if (m.equals("GET") && route.equals("event-subscriptions/otlp")) sendJson(ex, 200, cr.events.traces.view(u));
                else if (m.equals("PUT") && route.equals("event-subscriptions/otlp")) sendJson(ex, 200, cr.events.traces.save(u, map(body(ex)), ip));
                else if (m.equals("POST") && route.equals("event-subscriptions/otlp/test")) sendJson(ex, 200, cr.events.traces.test(u, ip));
                else if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, cr.events.list(u));
                else if (m.equals("POST") && seg.length == 1) sendJson(ex, 200, cr.events.save(u, null, map(body(ex)), ip));
                else if (m.equals("PUT") && seg.length == 2) sendJson(ex, 200, cr.events.save(u, seg[1], map(body(ex)), ip));
                else if (m.equals("PATCH") && seg.length == 2) { cr.events.setEnabled(u, seg[1], Boolean.TRUE.equals(map(body(ex)).get("enabled")), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("DELETE") && seg.length == 2) { cr.events.delete(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("test")) sendJson(ex, 200, cr.events.test(u, seg[1], ip));
                // manage review PL8: the deliveries kept for a subscription, sending again, and resuming a paused one
                else if (m.equals("GET") && seg.length == 3 && seg[2].equals("deliveries")) sendJson(ex, 200, cr.events.deliveries(u, seg[1], q));
                else if (m.equals("GET") && seg.length == 4 && seg[2].equals("deliveries")) sendJson(ex, 200, cr.events.delivery(u, seg[1], seg[3]));
                else if (m.equals("POST") && seg.length == 5 && seg[2].equals("deliveries") && seg[4].equals("redeliver")) sendJson(ex, 200, cr.events.redeliver(u, seg[1], seg[3], ip));
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("redeliver-failed")) sendJson(ex, 200, cr.events.redeliverFailed(u, seg[1], ip));
                else if (m.equals("POST") && seg.length == 3 && seg[2].equals("resume")) { cr.events.resume(u, seg[1], ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "metrics-token" -> {   // the bearer token for GET /metrics (G38), shown once
                if (m.equals("POST") && seg.length == 1) sendJson(ex, 200, cr.metrics.makeToken(u, ip));
                else if (m.equals("DELETE") && seg.length == 1) { cr.metrics.deleteToken(u, ip); sendJson(ex, 200, Map.of("ok", true)); }
                else notFound(ex);
            }
            case "environment-locks" -> {   // Run > Environment locks; the name is a query parameter, as it may hold a slash
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, Map.of("locks", cr.locks.list(u)));
                else if (m.equals("DELETE") && seg.length == 1) sendJson(ex, 200, cr.locks.adminRelease(u, q.get("name"), q.get("reason"), ip));   // run review R30: with a reason
                // run review R28/R29: the catalogue, definitions and releasing several locks with a reason
                else if (m.equals("GET") && seg.length == 2 && seg[1].equals("catalogue")) sendJson(ex, 200, Map.of("locks", cr.locks.catalogue(u, q)));
                else if (m.equals("PUT") && seg.length == 2 && seg[1].equals("definitions")) sendJson(ex, 200, cr.locks.define(u, map(body(ex)), ip));
                else if (m.equals("DELETE") && seg.length == 2 && seg[1].equals("definitions")) { cr.locks.undefine(u, q.get("name"), ip); sendJson(ex, 200, Map.of("ok", true)); }
                else if (m.equals("POST") && seg.length == 2 && seg[1].equals("release")) { Map<String, Object> b = map(body(ex)); sendJson(ex, 200, cr.locks.adminReleaseMany(u, (List<Object>) b.get("names"), (String) b.get("reason"), ip)); }
                else notFound(ex);
            }
            case "audit" -> {
                if (m.equals("GET") && seg.length == 1) sendJson(ex, 200, cr.auditSearch(u, q));
                else if (m.equals("GET") && route.equals("audit/export")) sendAuditCsv(ex, u, q, ip);
                // manage review AU4: the quick check (from the last checkpoint) needs audit.view; the whole history (full=1) audit.export
                else if (m.equals("GET") && route.equals("audit/verify")) {
                    boolean full = "1".equals(q.get("full"));
                    cr.require(u, full ? "audit.export" : "audit.view", full ? "check the whole audit history" : "view the audit trail");
                    sendJson(ex, 200, cr.audit.verify(!full));
                }
                else if (m.equals("GET") && route.equals("audit/actors")) sendJson(ex, 200, Map.of("actors", AuditExport.actors(cr, u, q.get("q"), ControlRoom.intOr(q.get("limit"), 200))));
                else notFound(ex);
            }
            default -> {
                // a feature module's routes (Document Automation's /api/docflow/...); the kernel's own routes come first
                ModuleContext.UserRoute mr = cr.modules.userRoutes.get(seg[0]);
                if (mr == null) notFound(ex);
                else mr.handle(ex, u, m, route.startsWith(seg[0] + "/") ? route.substring(seg[0].length() + 1) : "", ip);
            }
        }
    }

    /**
     * The help links' addresses (Settings: help_docs_base, help_video_base; empty: the UI's own) and the links set
     * in {@code <data>/config/help-links.json}, read on each call so a changed file applies at once. A file that does
     * not parse is reported in the answer and ignored, so a typo never takes the help links away.
     */
    Map<String, Object> helpLinks() { return helpLinks(null); }

    /**
     * The same for a signed-in person, with the Help menu's addresses (Phase 3.10: release notes, support, feedback;
     * the built-in ones filled in, "off" for a hidden item) and what Copy support details needs: the database schema,
     * and the installation id for administrators and people who manage users only, as /api/license shows it.
     */
    Map<String, Object> helpLinks(ControlRoom.User u) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", ControlRoom.VERSION);   // the documentation of the release people are on
        out.put("docs_base", String.valueOf(cr.platform.setting("help_docs_base")).trim());
        out.put("video_base", String.valueOf(cr.platform.setting("help_video_base")).trim());
        out.put("link_mode", String.valueOf(cr.platform.setting("help_link_mode")));   // service or direct (G1)
        out.put("video_open", String.valueOf(cr.platform.setting("help_video_open")));  // tab or panel
        out.put("release_notes_url", cr.platform.helpAddress("help_release_notes_url"));
        out.put("support_url", cr.platform.helpAddress("help_support_url"));
        out.put("feedback_url", cr.platform.helpAddress("help_feedback_url"));
        out.put("schema", cr.db.schemaVersion());
        if (u != null && Licensing.isAdmin(cr, u)) out.put("install_id", cr.licensing.installId());   // manage review P11: a settings matter, no longer with managing users
        Path file = cr.dataDir == null ? null : cr.dataDir.resolve("config").resolve("help-links.json");
        Object links = Map.of();
        if (file != null && Files.isRegularFile(file)) {
            try {
                Object parsed = JsonLite.parse(Files.readString(file, StandardCharsets.UTF_8));
                if (parsed instanceof Map<?, ?> top && top.get("links") instanceof Map<?, ?> l) links = l;
                else out.put("problem", "help-links.json has no \"links\" object");
            } catch (Exception e) {
                out.put("problem", "help-links.json could not be read: " + e.getMessage());
            }
        }
        out.put("links", links);
        return out;
    }

    /**
     * The console's What's new list (Phase 3.10): the entries bundled in console/whats-new.json, in the format of
     * Studio's ({date, title, text, doc}). A list that is missing or does not parse gives none, so Help never breaks.
     */
    static List<Object> whatsNew() {
        try (InputStream in = ControlRoomServer.class.getResourceAsStream("/console/whats-new.json")) {
            return in != null && JsonLite.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)) instanceof List<?> l ? new ArrayList<>(l) : List.of();
        } catch (IOException | RuntimeException e) { return List.of(); }
    }

    private static void notFound(HttpExchange ex) throws IOException { sendJson(ex, 404, Map.of("error", Map.of("code", "CR.NOT_FOUND", "message", "Unknown API route"))); }

    private static void securityHeaders(HttpExchange ex) {
        var h = ex.getResponseHeaders();
        h.set("X-Content-Type-Options", "nosniff");
        h.set("X-Frame-Options", "DENY");
        if (overHttps(ex)) h.set("Strict-Transport-Security", "max-age=31536000");
        h.set("Referrer-Policy", "no-referrer");
        h.set("Cache-Control", "no-store");
        h.set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
    }

    /** A text download (CSV) with a file name. */
    static void sendText(HttpExchange ex, int status, String type, String body, String filename) throws IOException {
        securityHeaders(ex);
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Content-Disposition", com.oneofficeautomation.controlroom.repository.RepoNames.attachment(filename));
        writeBody(ex, status, b);
    }

    /**
     * Manage review AU3: the audit trail as CSV, streamed as it is read. The headers say how many records match and
     * whether the export was cut (X-Ooa-Matching, X-Ooa-Records, X-Ooa-Cut), as they go before the rows.
     */
    private void sendAuditCsv(HttpExchange ex, ControlRoom.User u, Map<String, String> q, String ip) throws IOException {
        AuditExport.Plan plan = AuditExport.plan(cr, u, q);
        securityHeaders(ex);
        var h = ex.getResponseHeaders();
        h.set("Content-Type", "text/csv; charset=utf-8");
        h.set("Content-Disposition", "attachment; filename=\"audit-trail.csv\"");
        h.set("X-Ooa-Matching", String.valueOf(plan.matching()));
        h.set("X-Ooa-Records", String.valueOf(plan.records()));
        if (plan.cut()) h.set("X-Ooa-Cut", String.valueOf(plan.max()));
        if ("HEAD".equalsIgnoreCase(ex.getRequestMethod())) { ex.sendResponseHeaders(200, -1); ex.close(); return; }
        ex.sendResponseHeaders(200, 0);
        try (var w = new java.io.BufferedWriter(new java.io.OutputStreamWriter(ex.getResponseBody(), StandardCharsets.UTF_8))) { AuditExport.write(cr, u, q, plan, w, ip); }
    }

    /** A file download; always sent as an attachment so the browser never shows it inside the console. */
    static void sendBytes(HttpExchange ex, byte[] b, String type, String filename) throws IOException {
        securityHeaders(ex);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Content-Disposition", com.oneofficeautomation.controlroom.repository.RepoNames.attachment(filename));
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        writeBody(ex, 200, b);
    }

    /** Sends a reply body; a HEAD request gets the same status and headers without a body (HTTP does not allow one). */
    static void writeBody(HttpExchange ex, int status, byte[] b) throws IOException {
        if ("HEAD".equalsIgnoreCase(ex.getRequestMethod())) { ex.sendResponseHeaders(status, -1); ex.close(); return; }
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(b); }
    }

    static void sendJson(HttpExchange ex, int status, Object body) throws IOException {
        securityHeaders(ex);
        byte[] b = JsonLite.write(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        writeBody(ex, status, b);
    }

    private static final Map<String, String> TYPES = Map.of("html", "text/html; charset=utf-8", "js", "text/javascript; charset=utf-8", "css", "text/css; charset=utf-8", "png", "image/png", "svg", "image/svg+xml",
        "json", "application/json; charset=utf-8", "ico", "image/x-icon");

    /** Files of the rebuilt console (platform/ui's console.html and its assets, built into /studio-next/ with Studio's). */
    private static final java.util.regex.Pattern NEXT_FILE = java.util.regex.Pattern.compile("^assets/[A-Za-z0-9._-]+\\.(js|css|svg|woff2|png)$");
    /** A built file named with its content hash (name-XXXXXXXX.ext, as the console's build names them). */
    static final java.util.regex.Pattern HASHED_FILE = java.util.regex.Pattern.compile("^assets/[A-Za-z0-9._-]+-[A-Za-z0-9_-]{8}\\.(js|css|svg|woff2|png)$");
    private static final java.security.SecureRandom NONCES = new java.security.SecureRandom();

    /**
     * The rebuilt console, served beside today's at /next/ while it is built (docs/architecture/12-ui-redesign.md, C0).
     * Its page gets a fresh style nonce each time: the dialogs' one style element carries it, every other inline style
     * is still refused. A copy built without Node.js has no page and says how to build one.
     */
    private void nextConsole(HttpExchange ex, String file) throws IOException {
        // the console as an app on phones (G69): its manifest, icons and service worker, made here
        if (file.equals("manifest.webmanifest") || file.equals("sw.js") || file.equals("icon-192.png") || file.equals("icon-512.png")) {
            securityHeaders(ex);
            switch (file) {
                case "manifest.webmanifest" -> { ex.getResponseHeaders().set("Content-Type", "application/manifest+json"); writeBody(ex, 200, MobileApp.manifest()); }
                case "sw.js" -> { ex.getResponseHeaders().set("Content-Type", "text/javascript; charset=utf-8"); writeBody(ex, 200, MobileApp.serviceWorker()); }
                default -> { ex.getResponseHeaders().set("Content-Type", "image/png"); writeBody(ex, 200, MobileApp.icon(file.equals("icon-192.png") ? 192 : 512)); }
            }
            return;
        }
        boolean page = file.isEmpty() || file.equals("index.html");
        if (!page && !NEXT_FILE.matcher(file).matches()) { sendJson(ex, 404, Map.of("error", "not found")); return; }
        try (InputStream in = ControlRoomServer.class.getResourceAsStream("/studio-next/" + (page ? "console.html" : file))) {
            if (in == null) {
                if (!page) { sendJson(ex, 404, Map.of("error", "not found")); return; }
                securityHeaders(ex);
                ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
                writeBody(ex, 503, "The new console was not built into this copy. Build it with Node.js 22 installed: gradlew :cli:installDist".getBytes(StandardCharsets.UTF_8));
                return;
            }
            byte[] b = in.readAllBytes();
            securityHeaders(ex);
            if (page) {
                byte[] r = new byte[16];
                NONCES.nextBytes(r);
                String nonce = Base64.getEncoder().encodeToString(r);
                b = new String(b, StandardCharsets.UTF_8).replace("__CSP_NONCE__", nonce).getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self' 'nonce-" + nonce
                        + "'; script-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
            }
            ex.getResponseHeaders().set("Content-Type", page ? "text/html; charset=utf-8" : TYPES.getOrDefault(file.substring(file.lastIndexOf('.') + 1), "application/octet-stream"));
            // A11: a built file's name carries a hash of its content, so the browser may keep it; the page never is kept.
            // A reload during a deploy then fetches only the page, not every file again from a server that is restarting.
            if (!page && HASHED_FILE.matcher(file).matches()) ex.getResponseHeaders().set("Cache-Control", "max-age=31536000, immutable");
            writeBody(ex, 200, b);
        }
    }

    /**
     * /embed/&lt;link id&gt; (G68): the console's page for an app embedded in another site. Only the sites the link names
     * may frame it; the key travels in the URL's fragment, never to this server in the page request.
     */
    private void embedPage(HttpExchange ex, String id) throws IOException {
        if (id.startsWith("assets/")) { nextConsole(ex, id); return; }   // the page's files, by the same relative paths as under /next/
        // which sites may frame it: the module that made the page says (low-code's embed links); without one, no page
        ModuleContext.FrameOrigins fo = cr.modules.embeddablePages.get("embed");
        String origins = fo == null ? null : fo.forPage(id);
        if (origins == null) { securityHeaders(ex); ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8"); writeBody(ex, 404, "No such embed link".getBytes(StandardCharsets.UTF_8)); return; }
        try (InputStream in = ControlRoomServer.class.getResourceAsStream("/studio-next/console.html")) {
            if (in == null) { securityHeaders(ex); writeBody(ex, 503, "The console was not built into this copy".getBytes(StandardCharsets.UTF_8)); return; }
            byte[] r = new byte[16];
            NONCES.nextBytes(r);
            String nonce = Base64.getEncoder().encodeToString(r);
            byte[] b = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("__CSP_NONCE__", nonce).getBytes(StandardCharsets.UTF_8);
            securityHeaders(ex);
            ex.getResponseHeaders().remove("X-Frame-Options");
            ex.getResponseHeaders().set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self' 'nonce-" + nonce
                + "'; script-src 'self'; frame-ancestors 'self' " + origins + "; base-uri 'none'; form-action 'self'");
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            writeBody(ex, 200, b);
        }
    }

    /** Files of Document Automation's page (platform/ui's docflow.html, built with Studio into /studio-next/). */
    private static final java.util.regex.Pattern DOCS_FILE = java.util.regex.Pattern.compile("^(|assets/[A-Za-z0-9._-]+\\.(js|css|svg|woff2|png))$");

    /**
     * Build > Document Automation at /documents/. The page signs in like the console (it asks /api/auth/me) and reaches
     * DocFlow only through /api/docflow/ (the document-automation module). A build made without Node.js has no page and says so.
     */
    private void documentsPage(HttpExchange ex, String path) throws IOException {
        if (path.equals("/documents")) { ex.getResponseHeaders().set("Location", "/documents/"); securityHeaders(ex); writeBody(ex, 302, new byte[0]); return; }
        String name = path.substring("/documents/".length());
        if (!DOCS_FILE.matcher(name).matches()) { sendJson(ex, 404, Map.of("error", "not found")); return; }
        try (InputStream in = ControlRoomServer.class.getResourceAsStream("/studio-next/" + (name.isEmpty() ? "docflow.html" : name))) {
            if (in == null && name.isEmpty()) {
                securityHeaders(ex);
                ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
                writeBody(ex, 503, "Document Automation's page was not built into this copy. Build it with Node.js 22 installed: gradlew :cli:installDist".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (in == null) { sendJson(ex, 404, Map.of("error", "not found")); return; }
            byte[] b = in.readAllBytes();
            securityHeaders(ex);
            if (name.isEmpty()) {
                // a fresh nonce per page for the one style element the dialogs add, as in Studio
                byte[] r = new byte[16];
                NONCES.nextBytes(r);
                String nonce = Base64.getEncoder().encodeToString(r);
                b = new String(b, StandardCharsets.UTF_8).replace("__CSP_NONCE__", nonce).getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self' 'nonce-" + nonce + "'; script-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
                ex.getResponseHeaders().set("Content-Type", TYPES.get("html"));
            } else {
                ex.getResponseHeaders().set("Content-Type", name.endsWith(".woff2") ? "font/woff2" : TYPES.getOrDefault(name.substring(name.lastIndexOf('.') + 1), "application/octet-stream"));
            }
            writeBody(ex, 200, b);
        }
    }

    /** Where a classic console address goes in the console: /?page=users to /next/#/users, anything else to /next/. */
    static String consoleAddress(String rawQuery) {
        if (rawQuery != null)
            for (String part : rawQuery.split("&"))
                if (part.startsWith("page=") && part.substring(5).matches("[a-z][a-z0-9-]{0,40}")) return "/next/#/" + part.substring(5);
        return "/next/";
    }

    /** The product's images (the sign-in page's logo, the icons); the classic console's pages are gone (13 Nov 2026). */
    private void serveStatic(HttpExchange ex, String path) throws IOException {
        String name = path.substring(1);
        if (!name.matches("^[A-Za-z0-9_.-]+\\.(png|ico|svg)$")) { sendJson(ex, 404, Map.of("error", "not found")); return; }
        try (InputStream in = ControlRoomServer.class.getResourceAsStream("/console/" + name)) {
            if (in == null) { sendJson(ex, 404, Map.of("error", "not found")); return; }
            byte[] b = in.readAllBytes();
            securityHeaders(ex);
            ex.getResponseHeaders().set("Content-Type", TYPES.getOrDefault(name.substring(name.lastIndexOf('.') + 1), "application/octet-stream"));
            writeBody(ex, 200, b);
        }
    }
}
