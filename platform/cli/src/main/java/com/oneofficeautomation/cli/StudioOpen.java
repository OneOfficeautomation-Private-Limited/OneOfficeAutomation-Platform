package com.oneofficeautomation.cli;

import com.oneofficeautomation.sdk.JsonLite;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.Map;

/**
 * {@code ooa studio --open} (the Start menu's OneAgentStudio): whether a OneAgentStudio answers on a port already, so a
 * second start only opens the browser at it instead of failing with STUDIO.PORT_IN_USE.
 */
final class StudioOpen {
    static final String PRODUCT = "ONEOFFICEAUTOMATION OneAgentStudio";

    private StudioOpen() { }

    /** Opens the browser at an address (a test replaces it). */
    static java.util.function.Consumer<String> browser = Ooa::openBrowser;

    static String address(int port) { return "http://localhost:" + port + "/"; }

    /** True when GET /api/info on this computer's port answers as OneAgentStudio (asked at 127.0.0.1, where Studio listens). */
    static boolean running(int port) {
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/info")).timeout(Duration.ofSeconds(5)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            return r.statusCode() == 200 && JsonLite.parse(r.body()) instanceof Map<?, ?> m && PRODUCT.equals(m.get("product"));
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return false;
        }
    }
}
