package com.oneofficeautomation.agent;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** A result One CommandCenter could not take is kept and sent until it can, also after the runner was started again. */
class ResultDeliveryTest {

    @Test void aKeptResultIsSentAfterTheRunnerStartsAgainAndNamedInTheHeartbeat() throws Exception {
        Path dir = Files.createTempDirectory("ooa-deliver"), cfg = dir.resolve("agent.json"), kept = dir.resolve("ws/unsent-results/run_kept.json");
        Files.createDirectories(kept.getParent());
        Files.writeString(kept, JsonLite.write(Map.of("status", "success", "outputs", Map.of("answer", "42"))));
        AtomicInteger tries = new AtomicInteger();
        CompletableFuture<String> got = new CompletableFuture<>();
        CompletableFuture<String> firstBeat = new CompletableFuture<>();
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8), path = ex.getRequestURI().getPath();
            int code = 200;
            byte[] out = "{}".getBytes();
            if (path.endsWith("/heartbeat")) firstBeat.complete(body);
            if (path.endsWith("/runs/run_kept/finish")) {
                if (tries.incrementAndGet() == 1) { code = 502; out = "<html>Bad gateway</html>".getBytes(); }   // the proxy answers while the server starts
                else got.complete(body);
            }
            ex.sendResponseHeaders(code, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        s.setExecutor(Executors.newCachedThreadPool(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; }));
        s.start();
        Files.writeString(cfg, JsonLite.write(Map.of("url", "http://127.0.0.1:" + s.getAddress().getPort(), "device_id", "d", "secret", "s", "name", "M1", "proxy", "none")));
        Agent a = new Agent(cfg, dir.resolve("ws")).intervals(200, 100);
        Thread t = new Thread(a::run);
        t.setDaemon(true);
        t.start();
        try {
            assertTrue(firstBeat.get(20, TimeUnit.SECONDS).contains("run_kept"), "One CommandCenter hears of it before it would call the run lost");
            assertTrue(got.get(20, TimeUnit.SECONDS).contains("42"));
            for (int i = 0; i < 50 && Files.exists(kept); i++) Thread.sleep(100);
            assertFalse(Files.exists(kept), "sent, so no longer kept");
        } finally { a.stop(); s.stop(0); }
    }

    @Test void onlyAnAnswerThatMayChangeIsTriedAgain() {
        assertTrue(Agent.laterMayWork(new OoaException("AGENT.UNREACHABLE", "x", "y")));
        assertTrue(Agent.laterMayWork(new OoaException("AGENT.BAD_RESPONSE", "One CommandCenter returned HTTP 503", "y")));
        assertTrue(Agent.laterMayWork(new OoaException("AGENT.HTTP_502", "x", "y")));
        assertFalse(Agent.laterMayWork(new OoaException("AGENT.BAD_RESPONSE", "One CommandCenter returned HTTP 413", "y")));
        assertFalse(Agent.laterMayWork(new OoaException("CR.NOT_FOUND", "Run not found", "y")));
    }
}
