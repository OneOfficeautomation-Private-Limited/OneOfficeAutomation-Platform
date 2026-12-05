package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 4.1a (Q1): an API key has a scope. A Repository-only key (a build pipeline's) reaches the repository routes and
 * /api/auth/me and is refused everywhere else, and is never exchanged for a session token; a key for everything works
 * as before. The scope is in the key list and in the audit entry that records the key.
 */
class ApiKeyScopeTest {
    static final HttpClient HTTP = HttpClient.newHttpClient();

    record R(int status, Map<String, Object> body) {
        @SuppressWarnings("unchecked") String code() { return String.valueOf(((Map<String, Object>) body.getOrDefault("error", Map.of())).get("code")); }
        @SuppressWarnings("unchecked") String message() { return String.valueOf(((Map<String, Object>) body.getOrDefault("error", Map.of())).get("message")); }
    }

    @SuppressWarnings("unchecked")
    static R call(String base, String method, String path, String bearer, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(JsonLite.write(body)));
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        Object parsed = r.body().isBlank() ? Map.of() : JsonLite.parse(r.body());
        return new R(r.statusCode(), parsed instanceof Map ? (Map<String, Object>) parsed : Map.of("list", parsed));
    }

    @Test void aRepositoryOnlyKeyReachesTheRepositoryAndNothingElse() throws Exception {
        Path data = Files.createTempDirectory("ooa-key-scope");
        Db db = Db.embedded(data);
        ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
        ControlRoomServer server = new ControlRoomServer(cr, "127.0.0.1", 0);
        server.start();
        String base = "http://127.0.0.1:" + server.port() + "/api/";
        try {
            Map<String, Object> repoKey = cr.platform.createApiKey(admin, "pipeline", 30, "repo", "10.0.0.5");
            Map<String, Object> allKey = cr.platform.createApiKey(admin, "erp sync", 30, null);
            assertEquals("repo", repoKey.get("scope"));
            assertEquals("all", allKey.get("scope"), "no scope: everything the person may do, as before");
            assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> cr.platform.createApiKey(admin, "x", 30, "runs", null)).code());

            // the list shows each key's scope; the audit entry records it
            Map<String, Object> listed = new HashMap<>();
            for (Map<String, Object> k : cr.platform.apiKeys(admin)) listed.put(String.valueOf(k.get("name")), k.get("scope"));
            assertEquals(Map.of("pipeline", "repo", "erp sync", "all"), listed);
            String details = String.valueOf(db.one("SELECT details FROM audit WHERE action = ? AND object_id = ?", "apikey.create", repoKey.get("id")).get("details"));
            assertTrue(details.contains("scope") && details.contains("repo"), details);

            String repo = (String) repoKey.get("key"), all = (String) allKey.get("key");
            // the repository and who am I: yes
            assertEquals(200, call(base, "GET", "repo", repo, null).status());
            assertEquals(200, call(base, "GET", "repo/folders", repo, null).status());
            assertEquals("admin", call(base, "GET", "auth/me", repo, null).body().get("username"));
            // anything else: refused with the reason
            for (String route : List.of("dashboard", "runs", "users", "apikeys", "settings")) {
                R r = call(base, "GET", route, repo, null);
                assertEquals(403, r.status(), route + ": " + r.body());
                assertEquals("CR.FORBIDDEN", r.code());
                assertEquals("This API key may only use the repository", r.message());
            }
            assertEquals("CR.FORBIDDEN", call(base, "POST", "apikeys", repo, Map.of("name", "wider", "scope", "all")).code(), "it cannot make itself a wider key");
            // not exchanged for a session token, which would reach everything
            R token = call(base, "POST", "auth/token", null, Map.of("api_key", repo));
            assertEquals("CR.FORBIDDEN", token.code(), String.valueOf(token.body()));
            assertEquals("repo", call(base, "GET", "auth/token", repo, null).body().get("scope"));

            // a key for everything works as before
            assertEquals(200, call(base, "GET", "dashboard", all, null).status());
            assertEquals(200, call(base, "POST", "auth/token", null, Map.of("api_key", all)).status());
            // made over the API with a scope
            R made = call(base, "POST", "apikeys", all, Map.of("name", "nightly", "days", 30, "scope", "repo"));
            assertEquals("repo", made.body().get("scope"), String.valueOf(made.body()));
        } finally { server.stop(); db.close(); }
    }
}
