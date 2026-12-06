package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.runner.*;
import com.oneofficeautomation.sdk.*;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 4 G-b: One CommandCenter keeps every event of a run whose child agents and AI agent tool runs report too (one
 * numbering per job), in order, the run's own end included; an event too long for its column stays valid JSON; an
 * unreadable event does not stop the run view; progress counts the run's own steps.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RunEventsTest {
    Db db; ControlRoom cr; ControlRoom.User admin;
    Map<String, Object> dev;

    /** A step that runs an agent as a tool, as the AI agent step does with its tools. */
    @OoaPackage(id = "acme.tools", name = "Tools", version = "1.0.0", description = "Test commands.", publisher = "acme")
    public static final class Tools {
        @Action(id = "use", name = "Use a tool", description = "Runs an agent as a tool.")
        @Output(name = "status", type = OoaType.STRING, description = "How the tool run ended.")
        public Map<String, Object> use(ActionContext ctx, @Input(name = "automation", type = OoaType.STRING, description = "Agent.") String automation) {
            return Map.of("status", ctx.service("bot_invoker", BotInvoker.class).invoke(automation, Map.of()).status());
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> flow(String json) { return (Map<String, Object>) JsonLite.parse(json); }

    static final String CHILD = """
        {"kind":"TaskBot","id":"child","name":"child","variables":[],
         "steps":[{"id":"s1","action":"core/log","args":{"message":"child one"}},{"id":"s2","action":"core/log","args":{"message":"child two"}}]}""";
    static final String TOOL = """
        {"kind":"TaskBot","id":"tool","name":"tool","variables":[],"steps":[{"id":"s1","action":"core/log","args":{"message":"tool one"}}]}""";
    static final String PARENT = """
        {"kind":"TaskBot","id":"parent","name":"parent","description":"t","variables":[],
         "steps":[{"id":"s1","action":"core/log","args":{"message":"parent one"}},
                  {"id":"s2","action":"core/run_bot","args":{"automation":"child"}},
                  {"id":"s3","action":"acme.tools/use","args":{"automation":"tool"}},
                  {"id":"s4","action":"core/log","args":{"message":"parent last"}}]}""";

    /** The events a runner process sends for one job: the run, its child agent and its tool run, through one numbering. */
    static List<Object> jobEvents(String runId) {
        PackageRegistry registry = FirstPartyPackages.registry();
        PackageSigning.PublisherKey acme = PackageSigning.PublisherKey.generate("acme");
        registry.trust(acme);
        registry.install(Tools.class, PackageSigning.sign(Tools.class, acme));
        Map<String, String> flows = Map.of("child", CHILD, "tool", TOOL);
        AutomationRepository repo = (id, v) -> { String f = flows.get(id); if (f == null) throw new OoaException("REPO.NOT_FOUND", id); return flow(f); };
        Runner[] holder = new Runner[1];
        AtomicBoolean cancel = new AtomicBoolean();
        BotInvoker invoker = new BotInvoker() {
            public RunResult invoke(String id, Map<String, Object> in) { return holder[0].run(repo.get(id, "production"), in, new Runner.RunOptions().cancel(cancel)); }
            public RunResult invoke(String id, Map<String, Object> in, SubRun sub) {
                return holder[0].run(repo.get(id, "production"), in, new Runner.RunOptions().runId(sub.id()).parent(sub.parentRunId(), sub.parentStep()).cancel(cancel));
            }
        };
        List<Object> sent = new ArrayList<>();
        holder[0] = Runner.builder(registry).sink(EventSink.oneNumbering(e -> sent.add(e.toMap()))).service("repository", repo).service("bot_invoker", invoker).build();
        RunResult r = holder[0].run(flow(PARENT), Map.of(), new Runner.RunOptions().runId(runId));
        assertEquals("success", r.status(), String.valueOf(r.error()));
        return sent;
    }

    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-run-events");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        admin = RepositoryLifecycleTest.boot(cr);
        cr.checkin(admin, "Ev/Parent.flow.json", LicensingAndChecksTest.agent("parent"), "v1", true, null);
        Map<String, Object> r = cr.registerDevice((String) cr.createRegistrationKey(admin, 1, null).get("key"), "Ev-PC", "ev-pc", "Windows 11", "0.2.0", null);
        dev = cr.device((String) r.get("device_id"), (String) r.get("secret"));
    }

    @AfterAll void stop() { cr.triggerPollers.stop(); db.close(); }

    String runningRun() {
        String id = (String) cr.startRun("admin", "admin", "Ev/Parent.flow.json", (String) dev.get("id"), Map.of(), "manual", null).get("run_id");
        assertNotNull(cr.claimNext(dev));
        return id;
    }

    @SuppressWarnings("unchecked")
    @Test void everyEventOfTheJobIsKeptInOrder() {
        String id = runningRun();
        List<Object> sent = jobEvents(id);
        // the agent sends in batches, and may send a batch again after a lost answer
        for (int i = 0; i < sent.size(); i += 7) {
            List<Object> batch = sent.subList(i, Math.min(sent.size(), i + 7));
            cr.appendEvents(dev, id, batch);
            if (i == 7) cr.appendEvents(dev, id, batch);
        }
        assertEquals(sent.size(), cr.count("SELECT COUNT(*) AS n FROM run_events WHERE run_id = ?", id), "nothing dropped, nothing twice");
        List<Object> shown = (List<Object>) cr.run(admin, id, 0).get("events");
        assertEquals(sent.size(), shown.size());
        for (int i = 0; i < sent.size(); i++) {
            Map<String, Object> a = (Map<String, Object>) sent.get(i), b = (Map<String, Object>) shown.get(i);
            assertEquals(((Number) a.get("seq")).longValue(), ((Number) b.get("seq")).longValue());
            assertEquals(a.get("type"), b.get("type"));
            assertEquals(a.get("runId"), b.get("runId"), "each event keeps the run it came from");
        }
        Map<String, Object> last = (Map<String, Object>) shown.get(shown.size() - 1);
        assertEquals("run.finished", last.get("type"));
        assertEquals(id, last.get("runId"), "the run's own end is kept");
        assertTrue(shown.stream().anyMatch(e -> (id + ".s2").equals(((Map<?, ?>) e).get("runId"))), "the child agent's events are kept");
        assertTrue(shown.stream().anyMatch(e -> String.valueOf(((Map<?, ?>) e).get("runId")).startsWith(id + ".s3.tool-")), "the tool run's events are kept");
        // progress counts the run's own four steps, not the child's and the tool's
        Map<String, Object> p = cr.progress(id);
        assertEquals(4, p.get("total"));
        assertEquals(4, p.get("finished"));
        cr.finish(dev, id, Map.of("status", "success"));
    }

    @SuppressWarnings("unchecked")
    @Test void aLongEventStaysValidJsonAndAnUnreadableOneIsSkipped() {
        String id = runningRun();
        String big = "x".repeat(30_000);
        Map<String, Object> data = new LinkedHashMap<>(Map.of("level", "info", "message", big, "lines", Collections.nCopies(3000, "row")));
        cr.appendEvents(dev, id, List.of(Map.of("seq", 1, "runId", id, "type", "log", "ts", 1.0, "data", data),
                Map.of("seq", 2, "runId", id, "type", "log", "ts", 2.0, "data", Map.of("level", "info", "message", "short"))));
        String stored = (String) db.one("SELECT event FROM run_events WHERE run_id = ? AND seq = 1", id).get("event");
        assertTrue(stored.length() <= ControlRoom.EVENT_MAX, "fits the column");
        Map<String, Object> e = (Map<String, Object>) JsonLite.parse(stored);   // valid JSON
        assertEquals("log", e.get("type"));
        String msg = String.valueOf(((Map<String, Object>) e.get("data")).get("message"));
        assertTrue(msg.startsWith("xxxx") && msg.contains("more characters"), "the long text is shortened and says so");
        // an event cut by an older release cannot be read: the run view shows the others
        db.update("INSERT INTO run_events (run_id, seq, event) VALUES (?,?,?)", id, 3, "{\"seq\":3,\"type\":\"log\",\"data\":{\"message\":\"cut in the mid");
        cr.appendEvents(dev, id, List.of(Map.of("seq", 4, "runId", id, "type", "log", "ts", 4.0, "data", Map.of("level", "info", "message", "after"))));
        List<Object> shown = (List<Object>) cr.run(admin, id, 0).get("events");
        assertEquals(List.of(1L, 2L, 4L), shown.stream().map(x -> ((Number) ((Map<?, ?>) x).get("seq")).longValue()).toList());
        cr.finish(dev, id, Map.of("status", "success"));
    }
}
