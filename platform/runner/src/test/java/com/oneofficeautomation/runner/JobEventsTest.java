package com.oneofficeautomation.runner;

import com.oneofficeautomation.sdk.*;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 4 G-b: the events of one job (the run, its child agents and its AI agent tool runs) share one numbering, so One
 * CommandCenter, which keeps one event per run and number, keeps them all; each event keeps the run id it came from.
 */
class JobEventsTest {

    /** A step that runs an agent as a tool, as the AI agent step does with its tools. */
    @OoaPackage(id = "acme.tools", name = "Tools", version = "1.0.0", description = "Test commands.", publisher = "acme")
    public static final class Tools {
        @Action(id = "use", name = "Use a tool", description = "Runs an agent as a tool.")
        @Output(name = "status", type = OoaType.STRING, description = "How the tool run ended.")
        public Map<String, Object> use(ActionContext ctx, @Input(name = "automation", type = OoaType.STRING, description = "Agent.") String automation) {
            RunResult r = ctx.service("bot_invoker", BotInvoker.class).invoke(automation, Map.of());
            return Map.of("status", r.status());
        }
    }

    static PackageRegistry registry() {
        PackageSigning.PublisherKey first = PackageSigning.PublisherKey.generate("oneofficeautomation"), acme = PackageSigning.PublisherKey.generate("acme");
        PackageRegistry r = new PackageRegistry();
        r.trust(first); r.trust(acme);
        r.install(CorePackage.class, PackageSigning.sign(CorePackage.class, first));
        r.install(Tools.class, PackageSigning.sign(Tools.class, acme));
        return r;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> flow(String json) { return (Map<String, Object>) JsonLite.parse(json); }

    static final String CHILD = """
        {"kind":"TaskBot","id":"child","name":"child","variables":[],
         "steps":[{"id":"s1","action":"core/log","args":{"message":"child one"}},{"id":"s2","action":"core/log","args":{"message":"child two"}}]}""";
    static final String TOOL = """
        {"kind":"TaskBot","id":"tool","name":"tool","variables":[],
         "steps":[{"id":"s1","action":"core/log","args":{"message":"tool one"}}]}""";
    static final String PARENT = """
        {"kind":"TaskBot","id":"parent","name":"parent","variables":[],
         "steps":[{"id":"s1","action":"core/log","args":{"message":"parent one"}},
                  {"id":"s2","action":"core/run_bot","args":{"automation":"child"}},
                  {"id":"s3","action":"acme.tools/use","args":{"automation":"tool"}},
                  {"id":"s4","action":"core/parallel","children":[
                     {"id":"b1","action":"core/log","args":{"message":"branch one"}},
                     {"id":"b2","action":"core/step","children":[{"id":"b2a","action":"core/log","args":{"message":"branch two"}}]}]},
                  {"id":"s5","action":"core/log","args":{"message":"parent last"}}]}""";

    /** A Runner as a runner process builds it: one sink for the job, and a bot invoker running tool agents on the same Runner. */
    static Runner jobRunner(EventSink sink) {
        Map<String, String> flows = Map.of("child", CHILD, "tool", TOOL);
        AutomationRepository repo = (id, version) -> {
            String f = flows.get(id);
            if (f == null) throw new OoaException("REPO.NOT_FOUND", id);
            return flow(f);
        };
        Runner[] holder = new Runner[1];
        AtomicBoolean cancel = new AtomicBoolean();
        BotInvoker invoker = new BotInvoker() {
            public RunResult invoke(String id, Map<String, Object> in) { return holder[0].run(repo.get(id, "production"), in, new Runner.RunOptions().cancel(cancel)); }
            public RunResult invoke(String id, Map<String, Object> in, SubRun sub) {
                return holder[0].run(repo.get(id, "production"), in, new Runner.RunOptions().runId(sub.id()).parent(sub.parentRunId(), sub.parentStep()).cancel(cancel));
            }
        };
        holder[0] = Runner.builder(registry()).sink(sink).service("repository", repo).service("bot_invoker", invoker).build();
        return holder[0];
    }

    @Test void oneNumberingForTheWholeJob() {
        EventSink.ListSink got = new EventSink.ListSink();
        RunResult r = jobRunner(EventSink.oneNumbering(got)).run(flow(PARENT), Map.of(), new Runner.RunOptions().runId("run_job1"));
        assertEquals("success", r.status(), String.valueOf(r.error()));
        List<RunEvent> events = got.events();
        for (int i = 0; i < events.size(); i++) assertEquals(i + 1, events.get(i).seq(), "numbered 1, 2, 3... across the run, its child and its tool run");
        Set<String> runs = new LinkedHashSet<>();
        for (RunEvent e : events) runs.add(e.runId());
        assertTrue(runs.contains("run_job1"));
        assertTrue(runs.contains("run_job1.s2"), "the child agent's events keep the child's run id: " + runs);
        assertTrue(runs.stream().anyMatch(id -> id.startsWith("run_job1.s3.tool-")), "the tool run's events keep its own run id: " + runs);
        RunEvent last = events.get(events.size() - 1);
        assertEquals("run.finished", last.type());
        assertEquals("run_job1", last.runId(), "the run's own end is its last event");
        assertEquals(3, events.stream().filter(e -> e.type().equals("run.started")).count(), "the run, the child and the tool run");
    }

    /** Phase 4.11a: step.started says which step it is inside and which sub-run it belongs to, so the trace nests exactly. */
    @Test void stepStartedSaysWhereItSits() {
        EventSink.ListSink got = new EventSink.ListSink();
        RunResult r = jobRunner(EventSink.oneNumbering(got)).run(flow(PARENT), Map.of(), new Runner.RunOptions().runId("run_job3"));
        assertEquals("success", r.status(), String.valueOf(r.error()));
        Map<String, Map<String, Object>> started = new HashMap<>();
        for (RunEvent e : got.events())
            if (e.type().equals("step.started")) started.put(e.runId() + "|" + e.stepId(), e.data());
        // the run's own steps: top-level ones sit nowhere, branch steps sit in the parallel step, b2a in b2; no sub-run
        assertNull(started.get("run_job3|s1").get("parent"));
        assertNull(started.get("run_job3|s1").get("subRun"));
        assertEquals("s4", started.get("run_job3|b1").get("parent"));
        assertEquals("s4", started.get("run_job3|b2").get("parent"));
        assertEquals("b2", started.get("run_job3|b2a").get("parent"));
        assertNull(started.get("run_job3|s5").get("parent"), "the step after the parallel block sits nowhere again");
        // the child agent's steps belong to its sub-run, and sit at its top (its run.started names the calling step)
        Map<String, Object> child = started.get("run_job3.s2|s1");
        assertEquals("run_job3.s2", child.get("subRun"));
        assertNull(child.get("parent"));
        // the tool run's step too, though the tool step runs on the action worker thread
        String toolKey = started.keySet().stream().filter(k -> k.startsWith("run_job3.s3.tool-")).findFirst().orElseThrow();
        assertEquals(toolKey.substring(0, toolKey.indexOf('|')), started.get(toolKey).get("subRun"));
        assertNull(started.get(toolKey).get("parent"));
        RunEvent toolStart = got.events().stream().filter(e -> e.type().equals("run.started") && e.runId().startsWith("run_job3.s3.tool-")).findFirst().orElseThrow();
        assertEquals("run_job3", toolStart.data().get("parentRunId"));
        assertEquals("s3", toolStart.data().get("parentStep"));
    }

    @Test void withoutOneNumberingEachRunCountsFromOne() {
        EventSink.ListSink got = new EventSink.ListSink();
        jobRunner(got).run(flow(PARENT), Map.of(), new Runner.RunOptions().runId("run_job2"));
        long ones = got.events().stream().filter(e -> e.seq() == 1).count();
        assertEquals(3, ones, "each run numbers from 1 by itself: the reason the job's sink numbers them again");
    }
}
