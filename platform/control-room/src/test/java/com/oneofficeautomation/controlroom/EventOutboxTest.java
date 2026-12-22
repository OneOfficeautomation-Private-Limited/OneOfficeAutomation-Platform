package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Manage review PL7 and PL8: deliveries kept in the outbox (a restart, a full in-memory queue), sent again on request,
 * a subscription paused with an alert after failing in a row; the connection going to the checked address (DNS
 * rebinding) and the allow-list of receivers inside the network.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EventOutboxTest {
    Db db; ControlRoom cr; ControlRoom.User admin; Path data;
    HttpServer receiver;
    int port;
    record Got(String path, Map<String, String> headers, String body) {
        @SuppressWarnings("unchecked") Map<String, Object> json() { return (Map<String, Object>) JsonLite.parse(body); }
        String eventId() { return headers.get("x-ooa-event-id"); }
    }
    final List<Got> got = new CopyOnWriteArrayList<>();
    final Map<String, Integer> answer = new ConcurrentHashMap<>();
    final Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();
    static final long WAIT_MS = 20_000;

    @BeforeAll void start() throws Exception {
        data = Files.createTempDirectory("ooa-outbox");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.events.backoffMs = new long[] { 50, 100 };
        receiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        receiver.createContext("/", ex -> {
            String path = ex.getRequestURI().getPath();
            Map<String, String> h = new HashMap<>();
            ex.getRequestHeaders().forEach((k, v) -> h.put(k.toLowerCase(Locale.ROOT), v.get(0)));
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            calls.computeIfAbsent(path, k -> new AtomicInteger()).incrementAndGet();
            int code = answer.getOrDefault(path, 200);
            if (code / 100 == 2) got.add(new Got(path, h, body));
            ex.sendResponseHeaders(code, -1);
            ex.close();
        });
        receiver.setExecutor(Executors.newFixedThreadPool(8));
        receiver.start();
        port = receiver.getAddress().getPort();
        cr.platform.updateSettings(admin, Map.of("events_allow_http", 1, "events_allow_private", 1), null);
    }

    @AfterAll void stop() { receiver.stop(0); cr.triggerPollers.stop(); db.close(); }

    @BeforeEach void clean() throws InterruptedException {
        cr.events.resolver = InetAddress::getAllByName;
        cr.platform.updateSettings(admin, Map.of("events_allow_http", 1, "events_allow_private", 1, "events_internal_allow", "", "events_pause_after_failures", 20), null);
        for (Map<String, Object> s : db.query("SELECT id FROM event_subscriptions")) cr.events.delete(admin, (String) s.get("id"), null);
        settle();
        got.clear(); answer.clear(); calls.clear();
    }

    void settle() throws InterruptedException {
        long until = System.currentTimeMillis() + WAIT_MS;
        while (System.currentTimeMillis() < until && cr.events.pending() > 0) Thread.sleep(25);
    }

    String sub(String path, String events) {
        return (String) cr.events.save(admin, null, new HashMap<>(Map.of("name", "Sub " + path, "url", "http://127.0.0.1:" + port + path, "events", List.of(events))), null).get("id");
    }

    List<Got> waitFor(Predicate<Got> p, int count) throws InterruptedException {
        long until = System.currentTimeMillis() + WAIT_MS;
        while (System.currentTimeMillis() < until) {
            List<Got> m = got.stream().filter(p).toList();
            if (m.size() >= count) return m;
            Thread.sleep(25);
        }
        return got.stream().filter(p).toList();
    }

    void waitUntil(java.util.function.BooleanSupplier c) throws InterruptedException {
        long until = System.currentTimeMillis() + WAIT_MS;
        while (System.currentTimeMillis() < until && !c.getAsBoolean()) Thread.sleep(25);
        assertTrue(c.getAsBoolean(), "in time");
    }

    long rows(String sub, String status) { return cr.count("SELECT COUNT(*) AS n FROM event_outbox WHERE sub_id = ? AND status = ?", sub, status); }

    @Test void deliveriesWaitInTheOutboxAndSurviveARestart() throws Exception {
        String id = sub("/kept", "alert.raised");
        db.update("UPDATE event_subscriptions SET paused_at = ?, paused_reason = 'test' WHERE id = ?", ControlRoom.now(), id);
        for (int i = 0; i < 5; i++) cr.events.emit("alert.raised", Map.of("rule", "kept " + i));
        waitUntil(() -> rows(id, "pending") == 5);
        Thread.sleep(300);
        assertNull(calls.get("/kept"), "a paused subscription's deliveries wait");
        assertEquals(0, cr.events.pending(), "waiting for a paused subscription does not count as pending");

        // a new server on the same database (a restart) sends what waited, once each
        ControlRoom again = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        try {
            again.events.resume(admin, id, null);
            again.events.checkRunners();
            List<Got> g = waitFor(x -> x.path().equals("/kept"), 5);
            assertEquals(5, g.size());
            Thread.sleep(300);
            assertEquals(5, got.stream().filter(x -> x.path().equals("/kept")).map(Got::eventId).distinct().count(), "each event once");
            assertEquals(5, calls.get("/kept").get());
            waitUntil(() -> rows(id, "delivered") == 5);
            assertEquals(1L, cr.count("SELECT COUNT(*) AS n FROM audit WHERE action = 'events.subscription_resume' AND object_id = ?", id));
        } finally { again.triggerPollers.stop(); }
    }

    @Test void anEventTheQueueHadNoRoomForIsStillSent() throws Exception {
        String id = sub("/raw", "alert.raised");
        // the overflow path: the event kept as one fan-out row, turned into the subscription's delivery by the sender
        cr.events.outbox.addRaw(new EventSubscriptions.Event("evt-raw-1", "alert.raised", ControlRoom.now().toString(), new LinkedHashMap<>(Map.of("rule", "overflow"))));
        List<Got> g = waitFor(x -> x.path().equals("/raw"), 1);
        assertEquals(1, g.size());
        assertEquals("evt-raw-1", g.get(0).eventId());
        waitUntil(() -> rows(id, "delivered") == 1 && cr.count("SELECT COUNT(*) AS n FROM event_outbox WHERE status IN ('fanout', 'fanning')") == 0);
        // a burst: nothing dropped
        long before = cr.events.dropped.get();
        for (int i = 0; i < 300; i++) cr.events.emit("alert.raised", Map.of("rule", "burst " + i));
        assertEquals(301, waitFor(x -> x.path().equals("/raw"), 301).size());
        assertEquals(before, cr.events.dropped.get());
    }

    @Test void longRunLogsAreCutToFit() {
        List<Object> lines = new ArrayList<>();
        for (int i = 0; i < 3000; i++) lines.add(Map.of("seq", i, "message", "x".repeat(60)));
        String json = EventOutbox.dataJson(new LinkedHashMap<>(Map.of("run_id", "r1", "lines", lines)));
        assertTrue(json.length() <= EventOutbox.MAX_DATA);
        assertTrue(json.contains("\"truncated\":true") && json.contains("\"run_id\":\"r1\""));
    }

    @Test @SuppressWarnings("unchecked")
    void failedDeliveriesAreListedAndSentAgain() throws Exception {
        answer.put("/gone", 410);
        String id = sub("/gone", "alert.raised");
        cr.events.emit("alert.raised", Map.of("rule", "one"));
        cr.events.emit("alert.raised", Map.of("rule", "two"));
        waitUntil(() -> rows(id, "failed") == 2);
        Map<String, Object> page = cr.events.deliveries(admin, id, Map.of("status", "failed"));
        assertEquals(2L, ((Number) page.get("total")).longValue());
        assertEquals(2L, ((Map<String, Object>) page.get("counts")).get("failed"));
        Map<String, Object> first = ((List<Map<String, Object>>) page.get("deliveries")).get(0);
        assertEquals("410", first.get("last_status"));
        String did = (String) first.get("id");
        assertEquals(1, ((List<Object>) cr.events.delivery(admin, id, did).get("attempts_log")).size(), "410 is final: one attempt");
        Map<String, Object> listed = ((List<Map<String, Object>>) cr.events.list(admin).get("subscriptions")).get(0);
        assertEquals(2L, ((Map<String, Object>) listed.get("deliveries")).get("failed"), "the list counts failed deliveries");

        answer.put("/gone", 200);
        cr.events.redeliver(admin, id, did, null);
        waitUntil(() -> rows(id, "delivered") == 1);
        assertEquals(2, ((List<Object>) cr.events.delivery(admin, id, did).get("attempts_log")).size(), "both attempts are logged");
        // one still waiting cannot be sent again (paused here so it stays waiting)
        db.update("UPDATE event_subscriptions SET paused_at = ? WHERE id = ?", ControlRoom.now(), id);
        db.update("UPDATE event_outbox SET status = 'pending' WHERE id = ?", did);
        assertEquals("CR.CONFLICT", assertThrows(OoaException.class, () -> cr.events.redeliver(admin, id, did, null)).code());
        db.update("UPDATE event_outbox SET status = 'delivered' WHERE id = ?", did);
        db.update("UPDATE event_subscriptions SET paused_at = NULL WHERE id = ?", id);
        assertEquals(1, ((Number) cr.events.redeliverFailed(admin, id, null).get("redelivered")).intValue());
        waitUntil(() -> rows(id, "delivered") == 2 && rows(id, "failed") == 0);
        assertEquals(1L, cr.count("SELECT COUNT(*) AS n FROM audit WHERE action = 'events.redeliver_failed' AND object_id = ?", id));
        assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> cr.events.deliveries(admin, id, Map.of("status", "lost"))).code());
        ControlRoom.User viewer = new ControlRoom.User("u-v", "v", "viewer", "V", false, false, false);
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> cr.events.redeliverFailed(viewer, id, null)).code());
        assertEquals("CR.FORBIDDEN", assertThrows(OoaException.class, () -> cr.events.deliveries(viewer, id, Map.of())).code());
        // deleting the subscription takes its deliveries with it
        cr.events.delete(admin, id, null);
        assertEquals(0L, cr.count("SELECT COUNT(*) AS n FROM event_outbox WHERE sub_id = ?", id));
    }

    @Test void aSubscriptionFailingInARowIsPausedWithAnAlert() throws Exception {
        cr.platform.updateSettings(admin, Map.of("events_pause_after_failures", 2), null);
        sub("/alerts", "alert.raised");
        answer.put("/bad", 400);
        String bad = sub("/bad", "run.log");
        cr.events.emit("run.log", Map.of("lines", List.of("a")));
        cr.events.emit("run.log", Map.of("lines", List.of("b")));
        waitUntil(() -> db.one("SELECT paused_at FROM event_subscriptions WHERE id = ?", bad).get("paused_at") != null);
        List<Got> alert = waitFor(x -> x.path().equals("/alerts") && "Event subscription paused".equals(((Map<?, ?>) x.json().get("data")).get("rule")), 1);
        assertEquals(1, alert.size(), "an alert says so");
        assertEquals(1L, cr.count("SELECT COUNT(*) AS n FROM audit WHERE action = 'events.subscription_pause' AND object_id = ?", bad));
        settle();
        int sent = calls.get("/bad").get();
        cr.events.emit("run.log", Map.of("lines", List.of("c")));
        waitUntil(() -> rows(bad, "pending") == 1);
        Thread.sleep(300);
        assertEquals(sent, calls.get("/bad").get(), "nothing is sent while paused");
        assertNotNull(cr.events.list(admin).get("pause_after_failures"));

        answer.put("/bad", 200);
        cr.events.resume(admin, bad, null);
        assertEquals(1, waitFor(x -> x.path().equals("/bad"), 1).size(), "the waiting one goes after resuming");
        assertEquals(0, ((Number) db.one("SELECT failures FROM event_subscriptions WHERE id = ?", bad).get("failures")).intValue());
    }

    /** A resolver that answers with the given addresses in turn (the last repeats) and counts the look-ups. */
    static EventSubscriptions.Resolver answers(AtomicInteger lookups, String... ips) {
        return host -> {
            if (host.matches("[0-9.]+") || host.contains(":")) return new InetAddress[] { InetAddress.getByName(host) };   // an address answers for itself
            int n = lookups.getAndIncrement();
            String ip = ips[Math.min(n, ips.length - 1)];
            List<InetAddress> out = new ArrayList<>();
            for (String one : ip.split(",")) {
                try { out.add(InetAddress.getByAddress(host, InetAddress.getByName(one).getAddress())); }
                catch (UnknownHostException e) { throw e; }
            }
            return out.toArray(new InetAddress[0]);
        };
    }

    @Test void theConnectionGoesToTheCheckedAddress() throws Exception {
        cr.platform.updateSettings(admin, Map.of("events_allow_private", 0, "events_internal_allow", "hooks.corp.test"), null);
        AtomicInteger lookups = new AtomicInteger();
        cr.events.resolver = answers(lookups, "127.0.0.1");
        String id = (String) cr.events.save(admin, null, new HashMap<>(Map.of("name", "Pinned", "url", "http://hooks.corp.test:" + port + "/pinned", "events", List.of("alert.raised"))), null).get("id");
        lookups.set(0);
        Map<String, Object> t = cr.events.test(admin, id, null);
        assertEquals(true, t.get("ok"), String.valueOf(t));
        assertEquals(1, lookups.get(), "the name is looked up once; the connection uses that answer");
        Got g = waitFor(x -> x.path().equals("/pinned"), 1).get(0);
        assertEquals("hooks.corp.test:" + port, g.headers().get("host"), "the Host header keeps the name");

        // rebinding: a name that answered with a public address now answers with a private one, and is refused before any connection
        cr.platform.updateSettings(admin, Map.of("events_internal_allow", ""), null);
        AtomicInteger l2 = new AtomicInteger();
        cr.events.resolver = answers(l2, "93.184.215.14", "127.0.0.1");
        cr.events.checkAddress("https://rebind.example.test/x");   // the first answer is public
        assertEquals("EVENTS.ADDRESS_BLOCKED", assertThrows(OoaException.class, () -> cr.events.checkAddress("https://rebind.example.test/x")).code());
        EventSubscriptions.Sub s = new EventSubscriptions.Sub("x", "x", "http://rebind.example.test:" + port + "/rebind", List.of("*"), "json", null, List.of());
        EventSubscriptions.Outcome o = cr.events.send(s, new EventSubscriptions.Event("evt-r", "test", ControlRoom.now().toString(), new LinkedHashMap<>()));
        assertFalse(o.ok());
        assertFalse(o.retry(), "a blocked address is not tried again");
        assertNull(calls.get("/rebind"), "nothing reached the private address");
        // one private address among public ones is enough to refuse
        cr.events.resolver = answers(new AtomicInteger(), "93.184.215.14,10.0.0.5");
        assertEquals("EVENTS.ADDRESS_BLOCKED", assertThrows(OoaException.class, () -> cr.events.checkAddress("https://mixed.example.test/x")).code());
    }

    @Test void receiversInsideTheNetworkAreAllowedOneByOne() {
        cr.platform.updateSettings(admin, Map.of("events_allow_private", 0), null);
        AtomicInteger l = new AtomicInteger();
        cr.events.resolver = answers(l, "10.20.1.5");
        assertEquals("EVENTS.ADDRESS_BLOCKED", assertThrows(OoaException.class, () -> cr.events.checkAddress("https://siem.corp.test/x")).code());
        // a range allows its addresses for any name
        cr.platform.updateSettings(admin, Map.of("events_internal_allow", "10.20.0.0/16"), null);
        cr.events.checkAddress("https://siem.corp.test/x");
        cr.events.checkAddress("https://10.20.9.9/x");
        assertEquals("EVENTS.ADDRESS_BLOCKED", assertThrows(OoaException.class, () -> cr.events.checkAddress("https://10.21.0.1/x")).code());
        // a name (or *.domain) allows what it answers with, except link-local addresses such as cloud metadata
        cr.platform.updateSettings(admin, Map.of("events_internal_allow", "*.corp.test, other.example.test"), null);
        cr.events.checkAddress("https://siem.corp.test/x");
        assertEquals("EVENTS.ADDRESS_BLOCKED", assertThrows(OoaException.class, () -> cr.events.checkAddress("https://elsewhere.example.test/x")).code());
        cr.events.resolver = answers(new AtomicInteger(), "169.254.169.254");
        assertEquals("EVENTS.ADDRESS_BLOCKED", assertThrows(OoaException.class, () -> cr.events.checkAddress("https://meta.corp.test/x")).code());
        // .internal and localhost names only when listed
        cr.events.resolver = answers(new AtomicInteger(), "10.1.1.1");
        assertEquals("EVENTS.ADDRESS_BLOCKED", assertThrows(OoaException.class, () -> cr.events.checkAddress("https://hooks.internal/x")).code());
        cr.platform.updateSettings(admin, Map.of("events_internal_allow", "hooks.internal"), null);
        cr.events.checkAddress("https://hooks.internal/x");
        // wrong entries are refused when saved
        for (String bad : List.of("not a host!", "10.0.0.0/99", "http://x.example"))
            assertEquals("CR.BAD_INPUT", assertThrows(OoaException.class, () -> cr.platform.updateSettings(admin, Map.of("events_internal_allow", bad), null), bad).code(), bad);
        // the old switch still allows every private address
        cr.platform.updateSettings(admin, Map.of("events_internal_allow", "", "events_allow_private", 1), null);
        cr.events.resolver = answers(new AtomicInteger(), "192.168.5.5");
        cr.events.checkAddress("https://anything.example.test/x");
    }

    @Test void theUpgradeTo58AddsTheOutbox() throws Exception {
        try (Db old = SchemaUpgradeTest.fresh()) {
            SchemaUpgradeTest.upTo(old, 57);
            old.migrate();
            assertTrue(SchemaUpgradeTest.has(old, "SELECT id, event_id, sub_id, event_type, event_time, data, status, attempts, round_tries, next_try, claimed_by, claimed_until, "
                + "last_status, last_error, created, delivered_at FROM event_outbox WHERE 1 = 0"));
            assertTrue(SchemaUpgradeTest.has(old, "SELECT id, delivery_id, at, status, error, duration_ms, node FROM event_delivery_attempts WHERE 1 = 0"));
            assertTrue(SchemaUpgradeTest.has(old, "SELECT paused_at, paused_reason FROM event_subscriptions WHERE 1 = 0"));
        }
    }
}
