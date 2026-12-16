package com.oneofficeautomation.cli;

import com.oneofficeautomation.sdk.JsonLite;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Studio step S1: OneAgentStudio from the Start menu (ooa studio --open, shown again when running already), the address
 * offered in Connect (--url, the last one, the runner's registration), the lock file the runner reads, and Update now
 * (GET /api/info update_waiting, POST /api/close).
 */
class StudioOpenFromStartMenuTest {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    final Consumer<String> browser = StudioOpen.browser;

    @AfterEach void restore() { StudioOpen.browser = browser; }

    static HttpResponse<String> send(String method, String url) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).method(method, HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test void openShowsARunningStudioAgainInsteadOfFailing() throws Exception {
        int port = StudioControlRoomTest.freePort();
        assertFalse(StudioOpen.running(port), "nothing listens yet");
        new StudioServer(Files.createTempDirectory("ooa-s1-ws"), port, Path.of("/nonexistent")).start();
        assertTrue(StudioOpen.running(port));

        List<String> opened = new ArrayList<>();
        StudioOpen.browser = opened::add;
        assertEquals(0, Ooa.studio(new HashMap<>(Map.of("open", "true", "port", String.valueOf(port), "workspace", Files.createTempDirectory("ooa-s1-ws2").toString()))));
        assertEquals(List.of("http://localhost:" + port + "/"), opened, "the browser opens at the Studio that runs");
    }

    @Test void anotherProgramOnThePortIsNotStudio() throws Exception {
        HttpServer other = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        other.createContext("/", ex -> { byte[] b = "{\"product\":\"Something else\"}".getBytes(StandardCharsets.UTF_8); ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close(); });
        other.start();
        try { assertFalse(StudioOpen.running(other.getAddress().getPort())); } finally { other.stop(0); }
    }

    @Test void connectOffersTheRunnersOneCommandCenter() throws Exception {
        Path root = Files.createTempDirectory("ooa-s1-link");
        ControlRoomLink link = new ControlRoomLink(new Workspace(root));
        Path agent = root.resolve("agent.json");
        assertEquals("http://localhost:8720", link.lastUrl(agent), "nothing known: this computer");
        Files.writeString(agent, JsonLite.write(Map.of("url", "https://cc.example.com:8720/", "device_id", "d1", "secret", "s")));
        assertEquals("https://cc.example.com:8720", link.lastUrl(agent), "the runner's registration");
        Files.writeString(agent, "{ not json");
        assertEquals("http://localhost:8720", link.lastUrl(agent), "a broken registration is passed over");
        Files.writeString(agent, JsonLite.write(Map.of("url", "https://cc.example.com:8720")));
        Files.createDirectories(root.resolve(".ooa"));
        Files.writeString(root.resolve(".ooa/controlroom.json"), JsonLite.write(Map.of("url", "https://last.example.com")));
        assertEquals("https://last.example.com", link.lastUrl(agent), "the last address used comes first");
        link.offer("https://given.example.com:8720/");
        assertEquals("https://given.example.com:8720", link.lastUrl(agent), "--url comes before all");
        assertThrows(com.oneofficeautomation.sdk.OoaException.class, () -> link.offer("javascript:alert(1)"));
    }

    @Test void theLockNamesThisStudioAndTheRunnerSeesIt() throws Exception {
        Path home = Files.createTempDirectory("ooa-s1-home");
        Path lock = StudioLock.write(home, 8710);
        assertEquals(home.resolve("studio.lock"), lock);
        Map<?, ?> m = (Map<?, ?>) JsonLite.parse(Files.readString(lock));
        assertEquals(ProcessHandle.current().pid(), ((Number) m.get("pid")).longValue());
        assertEquals(8710, ((Number) m.get("port")).intValue());
        assertNotNull(java.time.Instant.parse(String.valueOf(m.get("started"))));
        StudioLock.remove(lock, ProcessHandle.current().pid() + 1);
        assertTrue(Files.exists(lock), "another process's lock is left alone");
        StudioLock.remove(lock, ProcessHandle.current().pid());
        assertFalse(Files.exists(lock));
    }

    @SuppressWarnings("unchecked")
    @Test void updateNowClosesStudioOnlyByAPostFromItsOwnPage() throws Exception {
        Path home = Files.createTempDirectory("ooa-s1-home");
        int port = StudioControlRoomTest.freePort();
        StudioServer studio = new StudioServer(Files.createTempDirectory("ooa-s1-ws"), port, Path.of("/nonexistent")).installedAt(home);
        CountDownLatch closed = new CountDownLatch(1);
        studio.exit = closed::countDown;
        studio.start();
        String base = "http://127.0.0.1:" + port + "/api/";
        assertNull(((Map<String, Object>) JsonLite.parse(send("GET", base + "info").body())).get("update_waiting"));
        Files.createDirectories(home.resolve("update"));
        Files.writeString(home.resolve("update/waiting"), "build1");
        assertEquals(true, ((Map<String, Object>) JsonLite.parse(send("GET", base + "info").body())).get("update_waiting"));

        assertEquals(400, send("GET", base + "close").statusCode(), "closing needs a POST");
        HttpResponse<String> other = HTTP.send(HttpRequest.newBuilder(URI.create(base + "close")).header("Origin", "http://evil.example").POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(403, other.statusCode(), "another site cannot close Studio");
        assertEquals(1, closed.getCount());
        assertEquals(200, send("POST", base + "close").statusCode());
        assertTrue(closed.await(10, TimeUnit.SECONDS), "Studio ends after answering");
    }
}
