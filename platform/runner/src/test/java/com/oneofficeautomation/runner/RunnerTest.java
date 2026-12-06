package com.oneofficeautomation.runner;

import com.oneofficeautomation.runner.expr.Expressions;
import com.oneofficeautomation.sdk.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RunnerTest {
    static final AtomicInteger CALLS = new AtomicInteger();

    @OoaPackage(id = "acme.flaky", name = "Flaky", version = "1.0.0", description = "Controllable failures for tests.", publisher = "acme")
    public static final class Flaky {
        @Action(id = "sometimes", name = "Sometimes fails", description = "Fails the first N calls with a retryable error.")
        @Output(name = "attempts", type = OoaType.NUMBER, description = "Calls so far.")
        public Map<String, Object> sometimes(ActionContext ctx, @Input(name = "fail_times", type = OoaType.NUMBER, description = "Failures.") int failTimes) {
            int n = CALLS.incrementAndGet();
            if (n <= failTimes) throw new ActionException("ACME.TRANSIENT", "transient", null, true);
            return Map.of("attempts", n);
        }

        @Action(id = "slow", name = "Slow", description = "Sleeps.", timeoutSeconds = 0.2)
        public Map<String, Object> slow(ActionContext ctx, @Input(name = "seconds", type = OoaType.NUMBER, description = "Sleep.") double s) throws Exception {
            Thread.sleep((long) (s * 1000));
            return Map.of();
        }

        @Action(id = "crash", name = "Crash", description = "Throws a plain Java exception.")
        public Map<String, Object> crash(ActionContext ctx) { throw new ArithmeticException("bug"); }

        @Action(id = "wrong_input", name = "Wrong input", description = "Refuses its input with a plain IllegalArgumentException.")
        public Map<String, Object> wrongInput(ActionContext ctx) { throw new IllegalArgumentException("Sheet name 'A/B' contains one of : / ? * [ ]"); }

        @Action(id = "heals", name = "Heals", description = "Finds its element by a fallback locator (self-healing), then fails when asked.")
        public Map<String, Object> heals(ActionContext ctx, @Input(name = "fail", type = OoaType.BOOLEAN, description = "Fail after healing.", required = false, defaultValue = "false") boolean fail) {
            ctx.healed("name");
            if (fail) throw new ActionException("ACME.AFTER_HEAL", "clicked the wrong thing", null);
            return Map.of();
        }

        @Action(id = "leaky_log", name = "Leaky log", description = "Logs a secret by mistake.")
        public Map<String, Object> leakyLog(ActionContext ctx, @Input(name = "secret", type = OoaType.CREDENTIAL, description = "Credential.") SecureString s) {
            ctx.info("password is " + s.reveal());
            return Map.of();
        }
    }

    static PackageRegistry registry() {
        PackageSigning.PublisherKey first = PackageSigning.PublisherKey.generate("oneofficeautomation");
        PackageSigning.PublisherKey acme = PackageSigning.PublisherKey.generate("acme");
        PackageRegistry r = new PackageRegistry();
        r.trust(first); r.trust(acme);
        r.install(CorePackage.class, PackageSigning.sign(CorePackage.class, first));
        r.install(Flaky.class, PackageSigning.sign(Flaky.class, acme));
        return r;
    }

    static Map<String, Object> bot(List<Object> steps, List<Object> vars) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("kind", "TaskBot"); f.put("id", "t"); f.put("name", "t"); f.put("variables", vars); f.put("steps", steps);
        return f;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> j(String json) { return (Map<String, Object>) JsonLite.parse(json); }

    static Object eval(String src, Map<String, Object> vars) { return Expressions.evaluate(src, vars::get); }

    @Test void expressionsUseExactDecimals() {
        assertEquals(0, ((BigDecimal) eval("0.1 + 0.2", Map.of())).compareTo(new BigDecimal("0.3")));
        assertEquals(new BigDecimal("2.35"), eval("round(2.345, 2)", Map.of()));
        assertEquals(true, eval("2 * 3 > 5 and not false", Map.of()));
        assertEquals("ACME", eval("upper($s)", Map.of("s", "acme")));
    }

    @Test void expressionSyntaxErrorsAreTyped() {
        for (String bad : List.of("1 +", "upper(", "foo()", "$s.upper()"))
            assertEquals("EXPR.INVALID", assertThrows(OoaException.class, () -> eval(bad, Map.of("s", "x"))).code(), bad);
        assertEquals("EXPR.DIV_ZERO", assertThrows(OoaException.class, () -> eval("1 / 0", Map.of())).code());
    }

    @Test void secretsCannotLeakThroughExpressions() {
        Map<String, Object> vars = Map.of("pw", new SecureString("hunter2", "x"));
        for (String src : List.of("upper($pw)", "$pw + 'x'", "$pw == 'hunter2'", "len($pw)"))
            assertEquals("VAR.SECURE_LEAK", assertThrows(OoaException.class, () -> eval(src, vars)).code(), src);
    }

    @Test void retryWithBackoff() {
        CALLS.set(0);
        EventSink.ListSink sink = new EventSink.ListSink();
        Runner r = Runner.builder(registry()).sink(sink).build();
        RunResult res = r.run(bot(List.of(j("{\"id\":\"s\",\"action\":\"acme.flaky/sometimes\",\"args\":{\"fail_times\":2},"
                + "\"out\":{\"attempts\":\"n\"},\"retry\":{\"max\":3,\"backoff\":\"exponential\",\"delayMs\":1}}")),
                List.of(j("{\"name\":\"n\",\"type\":\"Number\",\"direction\":\"output\"}"))), Map.of());
        assertTrue(res.ok(), String.valueOf(res.error()));
        assertEquals(0, ((BigDecimal) res.outputs().get("n")).compareTo(BigDecimal.valueOf(3)));
        assertEquals(2, sink.ofType("step.retry").size());
    }

    /** Phase 3.7: a step whose element a fallback locator found reports step.healed {by} once, before it ends (finished or failed). */
    @Test void healedStepsAreReported() {
        EventSink.ListSink sink = new EventSink.ListSink();
        RunResult res = Runner.builder(registry()).sink(sink).build().run(bot(List.of(
                j("{\"id\":\"a\",\"action\":\"acme.flaky/heals\"}"),
                j("{\"id\":\"b\",\"action\":\"core/log\",\"args\":{\"message\":\"plain\"}}"),
                j("{\"id\":\"c\",\"action\":\"acme.flaky/heals\",\"args\":{\"fail\":true},\"continueOnError\":true}")), List.of()), Map.of());
        assertTrue(res.ok(), String.valueOf(res.error()));
        List<RunEvent> healed = sink.ofType("step.healed");
        assertEquals(List.of("a", "c"), healed.stream().map(RunEvent::stepId).toList(), "once per healed step, also when it then failed");
        assertEquals("name", healed.get(0).data().get("by"));
        List<String> forA = sink.events().stream().filter(e -> "a".equals(e.stepId())).map(RunEvent::type).toList();
        assertTrue(forA.indexOf("step.healed") < forA.indexOf("step.finished"), String.valueOf(forA));
        assertTrue(sink.ofType("log").stream().anyMatch(e -> String.valueOf(e.data()).contains("Captured object found by its name (self-healing)")), "the warning line stays");
    }

    @Test void actionTimeout() {
        RunResult res = Runner.builder(registry()).build().run(bot(List.of(j("{\"id\":\"s\",\"action\":\"acme.flaky/slow\",\"args\":{\"seconds\":2}}")), List.of()), Map.of());
        assertEquals("STEP.TIMEOUT", res.error().get("code"));
        assertEquals("s", res.error().get("stepId"));
    }

    @Test void packageBugBecomesTypedError() {
        RunResult res = Runner.builder(registry()).build().run(bot(List.of(j("{\"id\":\"s\",\"action\":\"acme.flaky/crash\"}")), List.of()), Map.of());
        assertEquals("ACTION.UNEXPECTED", res.error().get("code"));
        assertTrue(String.valueOf(res.error().get("message")).contains("ArithmeticException"));
        assertTrue(String.valueOf(res.error().get("suggestedFix")).contains("report it"));
    }

    /** Error batch E8: a toolkit's plain IllegalArgumentException is a wrong input, said as such with what to do. */
    @Test void plainWrongInputBecomesInputError() {
        RunResult res = Runner.builder(registry()).build().run(bot(List.of(j("{\"id\":\"s\",\"action\":\"acme.flaky/wrong_input\"}")), List.of()), Map.of());
        assertEquals("ACTION.INPUT_INVALID", res.error().get("code"));
        assertEquals("Sheet name 'A/B' contains one of : / ? * [ ]", res.error().get("message"));
        assertTrue(String.valueOf(res.error().get("suggestedFix")).startsWith("Correct the step's input"));
    }

    @Test void secretsAreRedactedFromEvents() {
        EventSink.ListSink sink = new EventSink.ListSink();
        CredentialVault vault = new CredentialVault.InMemory().put("test", "app", "password", "s3cr3t");
        Runner r = Runner.builder(registry()).sink(sink).service("vault", vault).build();
        RunResult res = r.run(bot(List.of(j("{\"id\":\"s\",\"action\":\"acme.flaky/leaky_log\",\"args\":{\"secret\":\"$pw\"}}")),
                List.of(j("{\"name\":\"pw\",\"type\":\"Credential\",\"direction\":\"input\",\"required\":true}"))),
                Map.of("pw", Map.of("$credential", "test/app/password")));
        assertTrue(res.ok(), String.valueOf(res.error()));
        String all = JsonLite.write(sink.events().stream().map(RunEvent::toMap).toList());
        assertFalse(all.contains("s3cr3t"));
        assertTrue(all.contains("****"));
    }

    /** Phase 2.12: a private variable's value is masked in step logs, variable events, the trail and run.finished; the result keeps it. */
    @Test void privateVariablesAreMaskedEverywhere() {
        EventSink.ListSink sink = new EventSink.ListSink();
        Runner r = Runner.builder(registry()).sink(sink).build();
        Runner.ValueTrail trail = new Runner.ValueTrail();
        RunResult res = r.run(bot(List.of(
                        j("{\"id\":\"s1\",\"action\":\"core/set\",\"args\":{\"variable\":\"pin\",\"value\":\"7391-xyz\"}}"),
                        j("{\"id\":\"s2\",\"action\":\"core/log\",\"args\":{\"message\":\"pin is ${pin}\"}}"),
                        j("{\"id\":\"s3\",\"action\":\"core/set\",\"args\":{\"variable\":\"copy\",\"value\":\"code ${pin}\"}}"),
                        j("{\"id\":\"s4\",\"action\":\"core/set\",\"args\":{\"variable\":\"short\",\"value\":\"ab\"}}")),
                List.of(j("{\"name\":\"pin\",\"type\":\"String\",\"direction\":\"output\",\"private\":true}"),
                        j("{\"name\":\"copy\",\"type\":\"String\",\"direction\":\"output\"}"),
                        j("{\"name\":\"short\",\"type\":\"String\",\"private\":true}"))),
                Map.of(), new Runner.RunOptions().trail(trail));
        assertTrue(res.ok(), String.valueOf(res.error()));
        String all = JsonLite.write(sink.events().stream().map(RunEvent::toMap).toList());
        assertFalse(all.contains("7391-xyz"), all);
        assertFalse(all.contains("\"ab\""), "a short private value is masked in its own variable events: " + all);
        assertTrue(all.contains("pin is ****"), "the log step is masked");
        assertTrue(all.contains("code ****"), "another variable holding the value is masked too");
        assertEquals("7391-xyz", res.outputs().get("pin"), "the result still carries a private output (for a parent agent)");
        assertFalse(trail.atEnd().containsKey("pin"), "the trail never keeps a private value");
        Map<String, Object> outs = Runner.maskPrivateOutputs(bot(List.of(), List.of(j("{\"name\":\"pin\",\"type\":\"String\",\"private\":true}"))), res.outputs());
        assertEquals("****", outs.get("pin"), "run history keeps a private output masked");
        assertEquals("code 7391-xyz", outs.get("copy"));
    }

    /** Phase 2.12: a private output handed to a parent agent stays masked in the parent's events. */
    @Test void privateOutputOfAChildStaysMaskedInTheParent() {
        EventSink.ListSink sink = new EventSink.ListSink();
        Map<String, Object> child = bot(List.of(j("{\"id\":\"c1\",\"action\":\"core/set\",\"args\":{\"variable\":\"tok\",\"value\":\"tk-99887766\"}}")),
                List.of(j("{\"name\":\"tok\",\"type\":\"String\",\"direction\":\"output\",\"private\":true}")));
        child.put("id", "child");
        AutomationRepository repo = (id, version) -> child;
        Runner r = Runner.builder(registry()).sink(sink).service("repository", repo).build();
        RunResult res = r.run(bot(List.of(
                        j("{\"id\":\"s1\",\"action\":\"core/run_bot\",\"args\":{\"automation\":\"child\",\"output_map\":{\"tok\":\"got\"}}}"),
                        j("{\"id\":\"s2\",\"action\":\"core/log\",\"args\":{\"message\":\"got ${got}\"}}")),
                List.of(j("{\"name\":\"got\",\"type\":\"String\",\"direction\":\"output\"}"))), Map.of());
        assertTrue(res.ok(), String.valueOf(res.error()));
        assertEquals("tk-99887766", res.outputs().get("got"), "the parent gets the real value");
        String all = JsonLite.write(sink.events().stream().map(RunEvent::toMap).toList());
        assertFalse(all.contains("tk-99887766"), all);
    }

    /** Phase 2.6: Evaluate at a pause: real values, masked as Debug values are, credentials refused, nothing changed. */
    @Test void evaluateAtAPauseIsMaskedAndReadOnly() {
        CredentialVault vault = new CredentialVault.InMemory().put("test", "app", "password", "s3cr3t-pw");
        Map<String, Object> seen = new LinkedHashMap<>();
        Runner.Debugger dbg = f -> {
            if (!"s3".equals(f.stepId())) return;
            for (String e : List.of("$n * 2", "$pin", "'pin ' + $pin", "$pw", "$note", "$missing", "$n = 5", "len($n"))
                try { seen.put(e, f.evaluate(e)); } catch (OoaException x) { seen.put(e, x.code()); }
            seen.put("after", f.lookup("n"));
        };
        Runner r = Runner.builder(registry()).service("vault", vault).build();
        RunResult res = r.run(bot(List.of(
                        j("{\"id\":\"s1\",\"action\":\"core/set\",\"args\":{\"variable\":\"pin\",\"value\":\"77-31-90\"}}"),
                        j("{\"id\":\"s2\",\"action\":\"core/set\",\"args\":{\"variable\":\"note\",\"value\":\"pw is s3cr3t-pw\"}}"),
                        j("{\"id\":\"s3\",\"action\":\"core/log\",\"args\":{\"message\":\"x\"}}")),
                List.of(j("{\"name\":\"n\",\"type\":\"Number\",\"default\":21}"),
                        j("{\"name\":\"pin\",\"type\":\"String\",\"private\":true}"),
                        j("{\"name\":\"note\",\"type\":\"String\"}"),
                        j("{\"name\":\"pw\",\"type\":\"Credential\",\"direction\":\"input\",\"required\":true}"))),
                Map.of("pw", Map.of("$credential", "test/app/password")), new Runner.RunOptions().debugger(dbg));
        assertTrue(res.ok(), String.valueOf(res.error()));
        assertEquals(0, new BigDecimal("42").compareTo((BigDecimal) seen.get("$n * 2")));
        assertEquals("****", seen.get("$pin"), "a private variable");
        assertEquals("****", seen.get("'pin ' + $pin"), "anything worked out from a private variable");
        assertEquals("DEBUG.SECRET", seen.get("$pw"), "a credential is refused");
        assertEquals("pw is ****", seen.get("$note"), "a secret inside another value");
        assertEquals("VAR.UNDECLARED", seen.get("$missing"));
        assertEquals("EXPR.INVALID", seen.get("$n = 5"), "no assignments");
        assertEquals("EXPR.INVALID", seen.get("len($n"));
        assertEquals(0, new BigDecimal("21").compareTo((BigDecimal) seen.get("after")), "evaluating changed nothing");
    }

    @Test void cancelStopsRun() throws Exception {
        AtomicBoolean cancel = new AtomicBoolean();
        new Thread(() -> { try { Thread.sleep(100); } catch (InterruptedException ignored) { } cancel.set(true); }).start();
        long t0 = System.nanoTime();
        RunResult res = Runner.builder(registry()).build().run(bot(List.of(j("{\"id\":\"d\",\"action\":\"core/delay\",\"args\":{\"seconds\":5}}")), List.of()),
                Map.of(), new Runner.RunOptions().cancel(cancel));
        assertEquals("stopped", res.status());
        assertTrue((System.nanoTime() - t0) / 1e9 < 2);
    }

    @Test void parallelBranchesRunConcurrently() {
        long t0 = System.nanoTime();
        RunResult res = Runner.builder(registry()).build().run(bot(List.of(j("{\"id\":\"p\",\"action\":\"core/parallel\",\"children\":["
                + "{\"id\":\"a\",\"action\":\"core/delay\",\"args\":{\"seconds\":0.3}},"
                + "{\"id\":\"b\",\"action\":\"core/delay\",\"args\":{\"seconds\":0.3}},"
                + "{\"id\":\"c\",\"action\":\"core/delay\",\"args\":{\"seconds\":0.3}}]}")), List.of()), Map.of());
        assertTrue(res.ok());
        assertTrue((System.nanoTime() - t0) / 1e9 < 0.8);
    }

    @Test void planHashIgnoresLayout() {
        Runner r = Runner.builder(registry()).build();
        Map<String, Object> f = bot(List.of(j("{\"id\":\"c\",\"action\":\"core/comment\"}")), List.of());
        String h1 = r.run(f, Map.of()).planHash();
        Map<String, Object> withUi = new LinkedHashMap<>(f);
        withUi.put("ui", Map.of("c", Map.of("x", 1)));
        assertEquals(h1, r.run(withUi, Map.of()).planHash());
    }

    @Test void validationReportsAllProblemsWithFixes() {
        Map<String, Object> f = bot(List.of(
                j("{\"id\":\"s\",\"action\":\"core/set\",\"args\":{\"variable\":\"ghost\",\"value\":\"${nobody}\"}}"),
                j("{\"id\":\"s\",\"action\":\"ooa.nothing/act\"}")), List.of());
        List<Map<String, Object>> problems = new FlowValidator(registry(), null).validate(f);
        String all = problems.toString();
        for (String frag : List.of("Duplicate step id", "not declared", "not installed")) assertTrue(all.contains(frag), frag);
    }

    /** Phase 0.2: requires.runtime is a version or range the toolkits' syntax reads. */
    @Test void runtimeRangeIsChecked() {
        for (String ok : List.of("0.6.0", ">=0.6.0", "^1.2.0", "~1.2.0", "*", "")) {
            Map<String, Object> f = new LinkedHashMap<>(bot(List.of(), List.of()));
            f.put("requires", Map.of("runtime", ok));
            assertFalse(new FlowValidator(registry(), null).validate(f).toString().contains("requires/runtime"), ok);
        }
        for (Object bad : List.of(">=0.6", "newest", "1.2.0-beta", 6)) {
            Map<String, Object> f = new LinkedHashMap<>(bot(List.of(), List.of()));
            f.put("requires", Map.of("runtime", bad));
            assertTrue(new FlowValidator(registry(), null).validate(f).toString().contains("requires/runtime"), String.valueOf(bad));
        }
    }
}
