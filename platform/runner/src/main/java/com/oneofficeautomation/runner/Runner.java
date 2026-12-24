package com.oneofficeautomation.runner;

import com.oneofficeautomation.runner.expr.Expressions;
import com.oneofficeautomation.sdk.*;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Parameter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * ONEOFFICEAUTOMATION Runner: executes one OOA Flow run. Load -> Plan (validate) -> Execute (walk the step
 * tree) -> Stream events -> Finish. In production the Agent starts one Runner JVM per run inside a Job
 * Object / cgroup; leaf actions run on a dedicated worker thread (UI libraries need thread affinity),
 * parallel branches use virtual threads, and a stuck action raises STEP.TIMEOUT.
 */
public final class Runner {
    public static final int MAX_CHILD_DEPTH = 10;
    /** Session key of the run's log fields: name to value, added to every log event (ooa.log Add log fields). */
    public static final String LOG_FIELDS_SESSION = "ooa.log.fields";
    /** Extra time the agent's error handler gets when the run went over its time limit. */
    static final long HANDLER_GRACE_NANOS = 60L * 1_000_000_000L;
    /** How deep Run subflow calls may nest inside one agent (a subflow may call itself; this stops endless recursion). */
    public static final int MAX_SUBFLOW_DEPTH = 100;
    /** Go to jumps allowed in one run unless RunOptions.maxJumps says otherwise (stops endless jumping). */
    public static final int DEFAULT_MAX_JUMPS = 10_000;

    private final PackageRegistry registry;
    private final Map<String, Object> services;
    private final EventSink sink;
    private final Path workDir;
    private final FlowValidator validator;
    private final String tenantId;
    private final String principal;

    private Runner(Builder b) {
        this.registry = b.registry;
        this.services = Map.copyOf(b.services);
        this.sink = b.sink;
        this.workDir = b.workDir;
        this.validator = new FlowValidator(b.registry, b.schema);
        this.tenantId = b.tenantId;
        this.principal = b.principal;
    }

    public static Builder builder(PackageRegistry registry) { return new Builder(registry); }

    public static final class Builder {
        private final PackageRegistry registry;
        private final Map<String, Object> services = new HashMap<>();
        private EventSink sink = new EventSink.ListSink();
        private Path workDir = Path.of("").toAbsolutePath();
        private FlowSchemaValidator schema = FlowSchemaValidator.NONE;
        private String tenantId = "default";
        private String principal = "system";

        Builder(PackageRegistry registry) { this.registry = registry; }
        public Builder service(String name, Object s) { services.put(name, s); return this; }
        public Builder sink(EventSink s) { sink = s; return this; }
        public Builder workDir(Path p) { workDir = p.toAbsolutePath(); return this; }
        public Builder schemaValidator(FlowSchemaValidator v) { schema = v; return this; }
        public Builder tenant(String t) { tenantId = t; return this; }
        public Builder principal(String p) { principal = p; return this; }
        public Runner build() { return new Runner(this); }
    }

    public RunResult run(Map<String, Object> flow, Map<String, Object> inputs) { return run(flow, inputs, new RunOptions()); }

    public RunResult run(Map<String, Object> flow, Map<String, Object> inputs, RunOptions opts) {
        String runId = opts.runId != null ? opts.runId : "run_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Run r = new Run(flow, runId, opts.cancel != null ? opts.cancel : new AtomicBoolean(), opts.maxRunSeconds, 0);
        r.pause = opts.pause != null ? opts.pause : new AtomicBoolean();
        r.debugger = opts.debugger;
        r.startAt = opts.startAt;
        r.onlyStep = opts.onlyStep;
        r.carryOver = opts.carryOver;
        r.resumeAnswer = opts.resumeAnswer;
        r.trail = opts.trail;
        r.maxJumps = opts.maxJumps;
        r.stepDelayMs = opts.stepDelayMs;
        r.highlightTargets = opts.highlightTargets;
        r.parentRunId = opts.parentRunId;
        r.parentStep = opts.parentStep;
        return r.execute(inputs == null ? Map.of() : inputs, true);
    }

    /** Debug hook, called before every step (also in child agents). It may block to stop at breakpoints or step, and may read or change variables. */
    public interface Debugger {
        void beforeStep(Frame frame);
        /**
         * Phase 2.7: a step failed (the error as code, message, fix and details, with secrets masked), before Catch or
         * "continue on error" deals with it. It may block, as beforeStep does; the run then goes on with normal handling.
         */
        default void stepFailed(Frame frame, Map<String, Object> error) { }
    }

    /** What a debugger sees while a run is stopped before a step. */
    public interface Frame {
        String stepId();
        String action();
        /** Agent nesting: 0 for the agent being run, 1 for its child agents, and so on. */
        int depth();
        /** Step nesting across agents, for step over and step out: deeper steps have a higher level. */
        int level();
        String automation();
        /**
         * Outermost first: {automation, stepId} for each agent that is running, and for each Run subflow call within an
         * agent; entries for steps inside a subflow also have "subflow" (its name).
         */
        List<Map<String, Object>> stack();
        /** The subflow the step is in, or null for the agent's main steps. */
        default String subflow() { return null; }
        /** Declared variables of the current agent; credentials are masked. */
        Map<String, Object> variables();
        /** Change a variable while stopped (the value is converted to the variable's type). */
        void setVariable(String name, Object value);
        /**
         * The real value of a variable (or a built-in such as $sys) of this agent, for breakpoint conditions: never
         * shown, so credentials and private values come as they are.
         */
        default Object lookup(String name) { throw new OoaException("DEBUG.UNSUPPORTED", "This debugger view cannot read values", "Update the runner."); }
        /**
         * Phase 2.6: works out an expression read-only with this agent's values. The result is masked as Debug values
         * are (a private variable, or a value holding one of the run's secrets, shows as ****); an expression whose value
         * is a Credential is refused. Expressions cannot assign or call actions.
         */
        default Object evaluate(String expression) { throw new OoaException("DEBUG.UNSUPPORTED", "This debugger view cannot evaluate", "Update the runner."); }
        /**
         * Phase 2.5: a logpoint's message, with $name$ and ${...} filled in, written to the run log at this step (secrets
         * and private values masked, as every log line is).
         */
        default void log(String message) { }
    }

    /**
     * Run options. {@link #startAt(String)} and {@link #onlyStep(String)} are for testing from Studio ("Run from here" and
     * "Run this step only"), and apply to the agent being run, not to its child agents:
     * <ul>
     *   <li>Steps before the start step, in document order, are skipped: they are not run and emit no events.</li>
     *   <li>Blocks that contain the start step (If, Loop, Try, Step group, Parallel) are entered without evaluating them:
     *       an If's condition is not checked, a Loop runs one pass without setting its item or index variable, and a Parallel
     *       runs only the branch that holds the start step. Try keeps its Catch and Finally when the start step is in the Try
     *       part. After the enclosing blocks end, the run carries on normally with the steps that follow them.</li>
     *   <li>With onlyStep, the run ends successfully once the start step (and, for a block, everything inside it) has run.</li>
     *   <li>A start step inside a subflow runs that subflow from the step to its end, as if called; the main steps do not run
     *       and the run ends with the subflow.</li>
     * </ul>
     * The skipped steps never set their variables, so these keep their defaults and inputs, unless {@link #carryOver(Map)}
     * gives values (usually the ones an earlier run had when it reached the start step, from its {@link ValueTrail}).
     */
    public static final class RunOptions {
        String runId; AtomicBoolean cancel; Double maxRunSeconds; AtomicBoolean pause; Debugger debugger; String startAt; boolean onlyStep;
        Map<String, Object> carryOver; ValueTrail trail; int maxJumps = DEFAULT_MAX_JUMPS; Map<String, Object> resumeAnswer;
        /** Go to jumps allowed in the run (each child agent gets the same allowance); more fail the run with GOTO.LIMIT. */
        public RunOptions maxJumps(int n) { maxJumps = Math.max(0, n); return this; }
        public RunOptions startAt(String stepId) { startAt = stepId == null || stepId.isBlank() ? null : stepId; return this; }
        /**
         * With startAt: values for the agent's variables before the start step, in place of the ones the skipped steps
         * would have set. Inputs given to the run win; credentials, undeclared names and values of the wrong type are left out.
         */
        public RunOptions carryOver(Map<String, Object> values) { carryOver = values; return this; }
        /** Notes the agent's variable values as the run goes, for a later Run from here (see ValueTrail). */
        public RunOptions trail(ValueTrail t) { trail = t; return this; }
        public RunOptions onlyStep(String stepId) { startAt(stepId); onlyStep = startAt != null; return this; }
        /**
         * Resumes a suspended run (gap G36, see {@link RunSuspension}): starts at the step that suspended it, with the
         * values saved then; that step's action gets `answer` (what ended the wait) from RunSuspension.resumed.
         */
        public RunOptions resume(String stepId, Map<String, Object> values, Map<String, Object> answer) {
            startAt(stepId); carryOver = values == null ? Map.of() : values; resumeAnswer = answer == null ? Map.of() : answer; return this;
        }
        String parentRunId, parentStep;
        /**
         * Phase 4 G-b: this run is a tool run of another run's step (an AI agent's tool): its run.started names them, so
         * One CommandCenter places it in that run's trace.
         */
        public RunOptions parent(String runId, String stepId) { parentRunId = runId; parentStep = stepId; return this; }
        public RunOptions debugger(Debugger d) { debugger = d; return this; }
        public RunOptions pause(AtomicBoolean p) { pause = p; return this; }
        public RunOptions runId(String id) { runId = id; return this; }
        public RunOptions cancel(AtomicBoolean c) { cancel = c; return this; }
        public RunOptions maxRunSeconds(double s) { maxRunSeconds = s; return this; }
        long stepDelayMs; boolean highlightTargets;
        /** Phase 2.7, Studio debug runs only (never set on runners): waits this long before each step, up to 10 s. */
        public RunOptions stepDelayMs(long ms) { stepDelayMs = Math.max(0, Math.min(ms, 10_000)); return this; }
        /** Phase 2.7, Studio debug runs only: toolkits outline each UI element before acting on it (ActionContext.highlightTargets). */
        public RunOptions highlightTargets(boolean on) { highlightTargets = on; return this; }
    }

    /**
     * The variable values of a run (the agent being run, not its child agents): as they were when each step started for the
     * first time, and at the end. Credentials and secret values are never kept. Values are copies, as plain JSON values.
     */
    public static final class ValueTrail {
        final Map<String, Map<String, Object>> atStep = new ConcurrentHashMap<>();
        volatile Map<String, Object> atEnd;
        volatile boolean endedEarly;
        /**
         * The values when the run first reached `stepId`. When it never did because it failed or was stopped before, the
         * values it ended with; otherwise (a step it skipped or never got to on success) null.
         */
        public Map<String, Object> before(String stepId) {
            Map<String, Object> m = stepId == null ? null : atStep.get(stepId);
            return m != null ? m : endedEarly ? atEnd : null;
        }
        public boolean reached(String stepId) { return stepId != null && atStep.containsKey(stepId); }
        public Map<String, Object> atEnd() { return atEnd; }
        /** After a Run from here: the steps this run skipped keep the values an earlier run noted for them. */
        public ValueTrail keepFrom(ValueTrail older) {
            if (older != null && older != this) older.atStep.forEach(atStep::putIfAbsent);
            return this;
        }
    }

    // internal control-flow signals
    private static final class BreakSignal extends RuntimeException {
        final String label;
        BreakSignal(String label) { super(null, null, false, false); this.label = label; }
    }
    private static final class ContinueSignal extends RuntimeException {
        final String label;
        ContinueSignal(String label) { super(null, null, false, false); this.label = label; }
    }
    /** core/stop: ends the current agent; Finally blocks still run because it passes through them as an exception. */
    private static final class StopSignal extends RuntimeException {
        final boolean failed; final String reason;
        StopSignal(boolean failed, String reason) { super(null, null, false, false); this.failed = failed; this.reason = reason; }
    }

    /** core/goto: caught by the step list that holds the label, which carries on from it; Finally blocks run on the way. */
    private static final class GotoSignal extends RuntimeException {
        final String label;
        GotoSignal(String label) { super(null, null, false, false); this.label = label; }
    }
    /** core/exit_subflow: leaves the subflow being run; the Run subflow step that called it ends normally. */
    private static final class ExitSubflowSignal extends RuntimeException {
        ExitSubflowSignal() { super(null, null, false, false); }
    }

    private static String labelOf(RuntimeException e) {
        return e instanceof BreakSignal b ? b.label : e instanceof ContinueSignal c ? c.label : null;
    }

    /** Takes a screenshot for a Catch block (screenshot option). Register one as service "screen_capture"; otherwise the desktop is captured when there is one. */
    @FunctionalInterface
    public interface ScreenCapture { void capture(Path target) throws Exception; }

    /** Bot-level variable scope. Child bots get a new scope (inputs/outputs only). */
    /** Names reserved for built-in, read-only variables: $sys.* (system values) and $global.* (global values). */
    public static final Set<String> RESERVED = Set.of("sys", "global");
    /** File fields that read a picture: an Image variable may be given to them directly. */
    static final Set<String> PICTURE_INPUTS = Set.of("image", "template");

    /** One Watch for interruptions step being run: its handlers, how often each has responded, and its options. */
    record InterruptScope(String stepId, List<Map<String, Object>> handlers, java.util.concurrent.atomic.AtomicIntegerArray fired, double every, boolean retry) {}

    /** A thread's view of the interruption scopes around it, and whether a handler (or its check) is running now. */
    static final class Watch {
        final ArrayDeque<InterruptScope> scopes = new ArrayDeque<>();
        int handling;
        long lastCheck = System.nanoTime();
        Watch copy() { Watch w = new Watch(); w.scopes.addAll(scopes); w.handling = handling; return w; }
        boolean active() { return !scopes.isEmpty() && handling == 0; }
    }

    /**
     * Session key prefix (then ":" and the run id) of the check UI toolkits call before they act (UiGuard), so Watch for
     * interruptions also covers their waits: a Supplier of the names of the handlers that responded.
     */
    public static final String INTERRUPT_CHECK_SESSION = "ooa.interrupt_scope.check";
    /** Service a toolkit uses to work out a condition object as If does (an interrupt rule's when_condition): Function to Boolean. */
    public static final String CONDITION_SERVICE = "condition_evaluator";
    /**
     * Service that reads the items of a loop type or a command's list output, for the trigger loop's new items:
     * {source: "toolkit/id", inputs, connection, list_output, step} to a List.
     */
    public static final String ITEM_SOURCE_SERVICE = "item_source";

    /** Phase 2.12: the names of a flow's private variables (flag `private`). */
    public static Set<String> privateNames(Map<String, Object> flow) {
        Set<String> out = new HashSet<>();
        if (flow != null && flow.get("variables") instanceof List<?> vars)
            for (Object o : vars) if (o instanceof Map<?, ?> v && Boolean.TRUE.equals(v.get("private")) && v.get("name") instanceof String n) out.add(n);
        return out;
    }

    /** Phase 2.12: outputs as run history keeps them: a private output's value is masked. */
    public static Map<String, Object> maskPrivateOutputs(Map<String, Object> flow, Map<String, Object> outputs) {
        Set<String> priv = privateNames(flow);
        if (outputs == null || priv.isEmpty()) return outputs;
        Map<String, Object> out = new LinkedHashMap<>(outputs);
        out.replaceAll((n, v) -> priv.contains(n) && v != null ? SecureString.MASK : v);
        return out;
    }
    /** Most items one look at a source reads. */
    static final int MAX_SOURCE_ITEMS = 10_000;

    static final class Scope {
        final Map<String, String> types = new LinkedHashMap<>();
        final Map<String, Object> values = new HashMap<>();
        final Map<String, java.util.function.Supplier<Object>> builtins = new HashMap<>();
        /** Where relative file paths given to Image and Binary variables are read from (the run's working folder). */
        Path baseDir;
        /** Phase 2.12: the private variables, and what is told each value one of them is set to (the run masks it). */
        final Set<String> privates = new HashSet<>();
        java.util.function.Consumer<Object> onPrivate;

        synchronized Object get(String name) {
            java.util.function.Supplier<Object> b = builtins.get(name);
            if (b != null) return b.get();
            if (!types.containsKey(name)) throw new OoaException("VAR.UNDECLARED", "Variable '$" + name + "' is not declared",
                    "Declare '" + name + "' in the agent's variables.");
            Object v = values.get(name);
            // RU-065: a Credential variable's vault default is fetched the first time a step reads it, so an unused
            // credential that is missing from the vault does not stop the run, and a missing one in use fails at that step
            if (v instanceof Deferred d) { v = d.fetch.get(); values.put(name, v); }
            return v;
        }

        /** A value read from the vault the first time it is used. Never shown: logs and the debugger mask it. */
        record Deferred(java.util.function.Supplier<Object> fetch) {
            @Override public String toString() { return SecureString.MASK; }
        }

        synchronized Object set(String name, Object value) {
            if (builtins.containsKey(name)) throw new OoaException("VAR.READ_ONLY", "'" + name + "' is a built-in variable and cannot be changed",
                    "Assign to one of your own variables instead.");
            if (!types.containsKey(name)) throw new OoaException("VAR.UNDECLARED", "Variable '" + name + "' is not declared", "Add the variable in the Variables panel, or correct its name.");
            Object v = Values.coerce(value, types.get(name), name, baseDir);
            values.put(name, v);
            if (onPrivate != null && privates.contains(name)) onPrivate.accept(v);
            return v;
        }
    }

    private final class Run {
        final Map<String, Object> flow;
        final String runId;
        final AtomicBoolean cancel;
        long deadlineNanos;
        final int depth;
        final Scope scope = new Scope();
        { scope.baseDir = workDir; }
        /** Picture files written for Image values given to the Image commands' picture fields; deleted when the run ends. */
        final List<Path> tempFiles = new CopyOnWriteArrayList<>();
        final Map<String, Object> requires;
        Map<String, Object> sessions = new ConcurrentHashMap<>();
        boolean borrowedSessions;
        /** Sessions a parent lent to this child run (shared sessions): used here, never closed here. */
        final Set<String> lent = new HashSet<>();
        final List<String> secrets = new CopyOnWriteArrayList<>();
        final List<SecureString> secureValues = new CopyOnWriteArrayList<>();
        final AtomicLong seq = new AtomicLong();
        final AtomicInteger stepsExecuted = new AtomicInteger();
        final ThreadLocal<ExecutorService> worker = new ThreadLocal<>();
        AtomicBoolean pause = new AtomicBoolean();
        Debugger debugger;
        /** Debug settings (Phase 2.7, see RunOptions): a wait before each step, and outlined UI targets. Child agents get them too. */
        long stepDelayMs;
        boolean highlightTargets;
        /** Run from here / run this step only (see RunOptions): the start step, the ids of the blocks around it, and progress. */
        String startAt;
        boolean onlyStep;
        Set<String> startPath = Set.of();
        volatile boolean reached, onlyDone;
        Map<String, Object> carryOver;
        /** A resumed run (G36): the answer for the start step's action, handed over once. */
        Map<String, Object> resumeAnswer;
        final java.util.concurrent.atomic.AtomicBoolean resumeGiven = new java.util.concurrent.atomic.AtomicBoolean();
        ValueTrail trail;
        Run parent;
        String parentStep;
        /** The run that started this one when it is a tool run (Phase 4 G-b; a child agent has parent instead). */
        String parentRunId;
        /** Tool runs this run's steps started (AI agent tools), for their run ids. */
        final AtomicInteger toolRuns = new AtomicInteger();
        volatile int nesting;
        final List<ExecutorService> workers = new CopyOnWriteArrayList<>();
        /** Go to: the jumps allowed and made in this run. */
        int maxJumps = DEFAULT_MAX_JUMPS;
        final AtomicInteger jumps = new AtomicInteger();
        /** Run subflow calls in progress on this thread, outermost first: {subflow name, id of the calling step}. Parallel branches start with a copy. */
        final InheritableThreadLocal<ArrayDeque<String[]>> calls = new InheritableThreadLocal<>() {
            @Override protected ArrayDeque<String[]> initialValue() { return new ArrayDeque<>(); }
            @Override protected ArrayDeque<String[]> childValue(ArrayDeque<String[]> parent) { return new ArrayDeque<>(parent); }
        };
        /** Watch for interruptions: the scopes this thread is inside (innermost last); parallel branches start with a copy. */
        final InheritableThreadLocal<Watch> watch = new InheritableThreadLocal<>() {
            @Override protected Watch initialValue() { return new Watch(); }
            @Override protected Watch childValue(Watch parent) { return parent.copy(); }
        };
        /**
         * Phase 4.11: the step this thread is inside (a block, a loop, a parallel branch, a subflow call), told in each
         * step.started, so the run's trace nests exactly even when parallel branches interleave. Branches start inside it.
         */
        final InheritableThreadLocal<String> enclosing = new InheritableThreadLocal<>();

        @SuppressWarnings("unchecked")
        Run(Map<String, Object> flow, String runId, AtomicBoolean cancel, Double maxRunSeconds, int depth) {
            this.flow = flow; this.runId = runId; this.cancel = cancel; this.depth = depth;
            this.deadlineNanos = maxRunSeconds == null ? Long.MAX_VALUE : System.nanoTime() + (long) (maxRunSeconds * 1e9);
            for (Object o : (List<Object>) flow.getOrDefault("variables", List.of())) {
                Map<String, Object> v = (Map<String, Object>) o;
                scope.types.put((String) v.get("name"), (String) v.get("type"));
                if (Boolean.TRUE.equals(v.get("private"))) scope.privates.add((String) v.get("name"));
            }
            scope.onPrivate = this::notePrivate;
            Map<String, Object> req = (Map<String, Object>) flow.getOrDefault("requires", Map.of());
            this.requires = (Map<String, Object>) req.getOrDefault("packages", Map.of());
            scope.builtins.put("sys", this::systemValues);
            scope.builtins.put("global", this::globalValues);
            if (services.get("repository") instanceof AutomationRepository) sessions.put(ChildAgents.SESSION, (ChildAgents) this::childAgent);
        }

        /** $sys.*: evaluated at the moment of use, so date and time are always current. */
        Map<String, Object> systemValues() {
            java.time.LocalDateTime local = java.time.LocalDateTime.now().withNano(0);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", local.toLocalDate().toString());
            m.put("time", local.toLocalTime().toString());
            m.put("now", java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).withNano(0));
            m.put("today", java.time.LocalDate.now(java.time.ZoneOffset.UTC).atStartOfDay());
            m.put("year", java.math.BigDecimal.valueOf(local.getYear()));
            m.put("month", java.math.BigDecimal.valueOf(local.getMonthValue()));
            m.put("day", java.math.BigDecimal.valueOf(local.getDayOfMonth()));
            m.put("weekday", local.getDayOfWeek().getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH));
            m.put("hour", java.math.BigDecimal.valueOf(local.getHour()));
            m.put("minute", java.math.BigDecimal.valueOf(local.getMinute()));
            m.put("second", java.math.BigDecimal.valueOf(local.getSecond()));
            m.put("millisecond", java.math.BigDecimal.valueOf(System.currentTimeMillis() % 1000));
            m.put("day_of_year", java.math.BigDecimal.valueOf(local.getDayOfYear()));
            m.put("timestamp", java.math.BigDecimal.valueOf(System.currentTimeMillis()));
            m.put("os_version", System.getProperty("os.version", ""));
            m.put("processors", java.math.BigDecimal.valueOf(Runtime.getRuntime().availableProcessors()));
            m.put("user_domain", Objects.requireNonNullElse(System.getenv("USERDOMAIN"), ""));
            m.put("home_folder", System.getProperty("user.home", ""));
            m.put("file_separator", java.io.File.separator);
            if (java.lang.management.ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
                long total = os.getTotalMemorySize(), free = os.getFreeMemorySize();
                double cpu = os.getCpuLoad();
                m.put("cpu_usage", cpu < 0 ? null : java.math.BigDecimal.valueOf(Math.round(cpu * 1000) / 10.0));
                m.put("total_ram_mb", java.math.BigDecimal.valueOf(total / (1024 * 1024)));
                m.put("ram_usage_mb", java.math.BigDecimal.valueOf((total - free) / (1024 * 1024)));
            }
            m.put("user", System.getProperty("user.name", ""));
            String host;
            try { host = java.net.InetAddress.getLocalHost().getHostName(); } catch (Exception e) { host = "unknown"; }
            m.put("machine", host);
            m.put("os", System.getProperty("os.name", ""));
            m.put("run_id", runId);
            m.put("bot_id", String.valueOf(flow.getOrDefault("id", "")));
            m.put("bot_name", String.valueOf(flow.getOrDefault("name", "")));
            m.put("principal", principal);
            m.put("workspace", workDir.toString());
            m.put("temp_folder", System.getProperty("java.io.tmpdir", ""));
            m.put("newline", "\n");
            m.put("tab", "\t");
            m.put("empty", "");
            return m;
        }

        /** $global.*: shared values from the global values service (Control Room) or global-values.json in the workspace. */
        @SuppressWarnings("unchecked")
        Map<String, Object> globalValues() {
            Object svc = services.get("global_values");
            if (svc instanceof java.util.function.Supplier<?> sup) { Object v = sup.get(); return v instanceof Map ? (Map<String, Object>) v : Map.of(); }
            java.nio.file.Path p = workDir.resolve("global-values.json");
            if (!java.nio.file.Files.isRegularFile(p)) return Map.of();
            try { Object v = JsonLite.parse(java.nio.file.Files.readString(p)); return v instanceof Map ? (Map<String, Object>) v : Map.of(); }
            catch (Exception e) { throw new OoaException("GLOBALS.INVALID", "global-values.json is not valid JSON: " + e.getMessage(), "Fix the file in the workspace."); }
        }

        /**
         * Saved connections by name: from the connections service (One CommandCenter) or connections.json in the
         * workspace. Each is {"package": "ooa.servicenow", "values": {input: value}, "credentials": {input: vault ref}}.
         */
        @SuppressWarnings("unchecked")
        Map<String, Object> connections() {
            Object svc = services.get("connections");
            if (svc instanceof java.util.function.Supplier<?> sup) { Object v = sup.get(); return v instanceof Map ? (Map<String, Object>) v : Map.of(); }
            java.nio.file.Path p = workDir.resolve("connections.json");
            if (!java.nio.file.Files.isRegularFile(p)) return Map.of();
            try { Object v = JsonLite.parse(java.nio.file.Files.readString(p)); return v instanceof Map ? (Map<String, Object>) v : Map.of(); }
            catch (Exception e) { throw new OoaException("CONNECTION.INVALID", "connections.json is not valid JSON: " + e.getMessage(), "Fix the file in the workspace."); }
        }

        /**
         * The step's arguments with the inputs it leaves empty taken from the saved connection: plain values as they
         * are, credentials fetched from the vault just in time (and masked in logs). What the step sets itself wins.
         */
        /**
         * The saved connection that the toolkit's Connect step chose in this run (ConnectionSession; the latest wins),
         * or null: the toolkit's later steps without a connection of their own use it.
         */
        String connectedAs(String pid) {
            ConnectionSession best = null;
            for (Object o : sessions.values())
                if (o instanceof ConnectionSession c && pid.equals(c.packageId()) && (best == null || c.openedAt() >= best.openedAt())) best = c;
            return best == null ? null : best.connection();
        }

        /** Loops and conditions of a toolkit use its Connect step's connection too (they have no connection of their own). */
        Map<String, Object> withConnectedAs(String pid, ActionSpec spec, Map<String, Object> raw) {
            String cn = connectedAs(pid);
            return cn == null ? raw : withConnection(cn, pid, spec, raw);
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> withConnection(String name, String pid, ActionSpec spec, Map<String, Object> raw) {
            if (!(connections().get(name) instanceof Map<?, ?> found))
                throw new OoaException("CONNECTION.NOT_FOUND", "There is no saved connection named '" + name + "'",
                        "Create it under Connections (One CommandCenter or OneAgentStudio), or choose another connection on the step.");
            Map<String, Object> conn = (Map<String, Object>) found;
            Object pkgOf = conn.get("package");
            if (pkgOf instanceof String cp && !cp.isBlank() && !cp.equals(pid))
                throw new OoaException("CONNECTION.WRONG_TOOLKIT", "Connection '" + name + "' is for " + cp + ", not " + pid, "Choose a connection made for " + pid + ".");
            Map<String, Object> out = new LinkedHashMap<>(raw == null ? Map.of() : raw);
            java.util.function.Predicate<String> empty = k -> out.get(k) == null || (out.get(k) instanceof String s && s.isBlank());
            // K8: a connection saved under an input's former name still fills the renamed input
            if (conn.get("values") instanceof Map<?, ?> vals)
                for (var e : spec.currentArgs((Map<String, Object>) vals).entrySet()) if (spec.input(e.getKey()).isPresent() && empty.test(e.getKey())) out.put(e.getKey(), e.getValue());
            // manage review CN5: a header whose value comes from the vault ("headers.Name"), added unless the step sends that header itself
            if (conn.get("credentials") instanceof Map<?, ?> creds && spec.input("headers").isPresent())
                for (var e : ((Map<String, Object>) creds).entrySet()) {
                    if (!e.getKey().startsWith("headers.")) continue;
                    String header = e.getKey().substring(8);
                    Map<String, Object> hs = out.get("headers") instanceof Map<?, ?> h ? new LinkedHashMap<>((Map<String, Object>) h) : new LinkedHashMap<>();
                    if (hs.keySet().stream().anyMatch(k -> k.equalsIgnoreCase(header))) continue;
                    CredentialVault vault = (CredentialVault) services.get("vault");
                    if (vault == null) throw new OoaException("VAULT.UNAVAILABLE", "No vault configured for the headers of connection '" + name + "'", "Run the agent from One CommandCenter (which holds the vault), or set up the Private workspace's vault in Settings.");
                    SecureString s = vault.getSecret(String.valueOf(e.getValue()), principal);
                    secrets.add(s.reveal()); secureValues.add(s);
                    hs.put(header, s);
                    out.put("headers", hs);
                }
            if (conn.get("credentials") instanceof Map<?, ?> creds)
                for (var e : spec.currentArgs((Map<String, Object>) creds).entrySet()) {
                    if (spec.input(e.getKey()).isEmpty() || !empty.test(e.getKey())) continue;
                    CredentialVault vault = (CredentialVault) services.get("vault");
                    if (vault == null) throw new OoaException("VAULT.UNAVAILABLE", "No vault configured for the credentials of connection '" + name + "'", "Run the agent from One CommandCenter (which holds the vault), or set up the Private workspace's vault in Settings.");
                    SecureString s = vault.getSecret(String.valueOf(e.getValue()), principal);
                    secrets.add(s.reveal()); secureValues.add(s);
                    out.put(e.getKey(), s);
                }
            // A1: a connection that signs in by itself gives a fresh access token to a step that takes one and has none
            Map<String, Object> vals = conn.get("values") instanceof Map<?, ?> v ? (Map<String, Object>) v : Map.of();
            // R2 (batch 8): web steps (REST, SOAP) take it as their bearer token
            // K1 (batch 10): or the input the toolkit marks as taking the sign-in's token (Slack's bot token, Asana's token...)
            String tokenInput = spec.inputs().stream().filter(i -> i.signInToken() && i.takesSignInToken()).map(ActionSpec.InputSpec::name).findFirst()
                    .orElse(spec.input("access_token").isPresent() ? "access_token" : spec.input("bearer_token").isPresent() ? "bearer_token" : null);
            if (OAuthSignIn.configured(vals) && tokenInput != null && empty.test(tokenInput)) {
                CredentialVault vault = (CredentialVault) services.get("vault");
                Map<String, Object> creds = conn.get("credentials") instanceof Map<?, ?> c ? (Map<String, Object>) c : Map.of();
                SecureString t = OAuthSignIn.token(name, vals, creds, ref -> {
                    if (vault == null) throw new OoaException("VAULT.UNAVAILABLE", "No vault configured for the sign-in of connection '" + name + "'", "Run the agent from One CommandCenter (which holds the vault), or set up the Private workspace's vault in Settings.");
                    SecureString s = vault.getSecret(ref, principal);
                    secrets.add(s.reveal()); secureValues.add(s);
                    return s;
                });
                secrets.add(t.reveal()); secureValues.add(t);
                out.put(tokenInput, t);
                // K1 (batch 10): a step that says what kind of token it gets (Snowflake) is told the sign-in's kind
                if (spec.input("token_type").isPresent() && empty.test("token_type"))
                    out.put("token_type", "snowflake_key_pair".equals(OAuthSignIn.grant(vals)) ? "KEYPAIR_JWT" : "OAUTH");
            }
            return out;
        }

        void emit(String type, String stepId, Map<String, Object> data) {
            sink.emit(new RunEvent(runId, seq.incrementAndGet(), type, System.currentTimeMillis() / 1000.0, stepId, data));
        }

        Map<String, Object> data(Object... kv) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
            return m;
        }

        /**
         * Phase 2.12: a private variable's value, as text when it has 4 or more characters, joins the run's secrets, so
         * it is masked wherever a secret is (step logs, events, debug views).
         */
        void notePrivate(Object v) {
            if (v == null || v instanceof SecureString) return;
            String t;
            try { t = Values.text(v); } catch (RuntimeException e) { return; }
            if (t.length() >= 4 && !secrets.contains(t)) secrets.add(t);
        }

        /** Whether a variable's value is never shown: a credential, a private variable, or a value that is one of the run's secrets. */
        boolean hidden(String name, Object v) {
            return v instanceof SecureString || v instanceof Scope.Deferred || (name != null && scope.privates.contains(name)) || (v instanceof String str && secrets.contains(str));
        }

        /** A value with the run's secrets masked inside it: text has each secret replaced; other values that hold one are masked whole. */
        Object masked(Object v) {
            if (v instanceof String str) return com.oneofficeautomation.sdk.SecretMask.apply(str, secrets);   // RU-019
            if (v instanceof Map || v instanceof List) {
                String t = JsonLite.write(Values.toDisplay(v));
                if (!com.oneofficeautomation.sdk.SecretMask.apply(t, secrets).equals(t)) return SecureString.MASK;
            }
            return v;
        }

        /** Phase 2.6: an expression worked out at a pause, masked as Debug values are; a Credential result is refused. */
        Object evaluateForDebug(String expression) {
            String src = com.oneofficeautomation.runner.expr.Expressions.plain(expression == null ? "" : expression.strip());
            if (src.isEmpty()) throw new OoaException("DEBUG.BAD_EXPRESSION", "Type an expression to evaluate", "For example $total * 2 or $rows.length.");
            if (src.startsWith("${") && src.endsWith("}")) src = src.substring(2, src.length() - 1);
            Object v;
            try { v = com.oneofficeautomation.runner.expr.Expressions.evaluate(src, this::lookup); }
            catch (OoaException e) {
                // an error message could quote a value: it is masked as values are
                String msg = String.valueOf(masked(e.getMessage()));
                throw new OoaException(e.code(), msg, e.suggestedFix());
            }
            if (v instanceof SecureString)
                throw new OoaException("DEBUG.SECRET", "The expression gives a credential, which is never shown", "Evaluate a value that is not a credential.");
            for (String ref : com.oneofficeautomation.runner.expr.Expressions.references(Map.of("expr", src)))
                if (scope.privates.contains(ref)) return SecureString.MASK;
            if (v instanceof String s && secrets.contains(s)) return SecureString.MASK;
            return Values.toDisplay(masked(v));
        }

        /** A variable's value as events show it: masked when it is hidden, otherwise short, with the run's secrets masked. */
        String repr(String name, Object v) { return hidden(name, v) ? SecureString.MASK : Values.safeRepr(v, secrets); }

        void log(String level, String message, String stepId) {
            message = com.oneofficeautomation.sdk.SecretMask.apply(message, secrets);   // RU-019: whole values, not inside words
            emit("log", stepId, logData(level, message));
        }

        /** A log event's data: level and message, plus the run's log fields (Add log fields) when any are set. */
        @SuppressWarnings("unchecked")
        Map<String, Object> logData(String level, String message) {
            Map<String, Object> d = data("level", level, "message", message);
            if (sessions.get(LOG_FIELDS_SESSION) instanceof Map<?, ?> f && !f.isEmpty()) d.put("fields", new LinkedHashMap<>((Map<String, Object>) f));
            return d;
        }

        @SuppressWarnings("unchecked")
        RunResult execute(Map<String, Object> inputs, boolean validate) {
            long t0 = System.nanoTime();
            String aid = String.valueOf(flow.getOrDefault("id", "?"));
            String status = "success";
            Map<String, Object> error = null;
            OoaException handled = null;
            String planHash = "";
            try {
                if ("Agent".equals(flow.get("kind")))
                    throw new OoaException("RUN.WRONG_KIND", "Agent definitions run in the agent runtime, not the Runner", "Use `ooa agent run`.");
                if (validate) validator.validateOrThrow(flow);
                bindInputs(inputs);
                planHash = planHash(inputs);
                String startIn = null;   // run from a step inside a subflow: only that subflow runs, from the step to its end
                if (startAt != null) {
                    List<String> path = pathTo((List<Object>) flow.get("steps"), startAt);
                    if (path == null) for (var sub : Steps.subflows(flow).entrySet())
                        if ((path = pathTo(sub.getValue(), startAt)) != null) { startIn = sub.getKey(); break; }
                    if (path == null) throw new OoaException("RUN.START_NOT_FOUND", "There is no step '" + startAt + "' in agent " + aid,
                            "Choose a step of the agent being run.");
                    startPath = Set.copyOf(path.subList(0, path.size() - 1));
                }
                List<String> carried = startAt != null && carryOver != null ? applyCarryOver(inputs) : List.of();
                Map<String, Object> started = data("automation", aid, "kind", flow.get("kind"), "planHash", planHash, "depth", depth,
                        "totalSteps", Steps.walkFlow(flow).size() - Steps.walk(Steps.onErrorSteps(flow)).size(), "startAt", startAt, "onlyStep", onlyStep);
                // Phase 4 G-b: a child agent or a tool run says which run and step started it, so its events are placed under that step
                String calledFrom = parent != null ? parent.runId : parentRunId;
                if (calledFrom != null) { started.put("parentRunId", calledFrom); started.put("parentStep", parentStep); }
                emit("run.started", null, started);
                if (startAt != null) log("info", (onlyStep ? "Running only step " : "Running from step ") + startAt
                        + (startIn == null ? "" : " in subflow " + startIn + " (the run ends with the subflow)") + "; earlier steps are skipped", null);
                if (!carried.isEmpty()) {
                    log("info", "Values from the last run: " + String.join(", ", carried), null);
                    for (String n : carried) emit("variable.set", null, data("name", n, "value", repr(n, scope.values.get(n)), "carried", true));
                }
                try {
                    if (startIn != null) runSubflow(startIn, null);
                    else execSteps((List<Object>) flow.get("steps"), true);
                } catch (OoaException e) { if (!handleError(e)) throw e; handled = e; }
            } catch (OoaException e) {
                status = "RUN.CANCELLED".equals(e.code()) ? "stopped" : RunSuspension.CODE.equals(e.code()) && depth == 0 ? "suspended" : "failed";
                error = e.toMap();
            } catch (BreakSignal | ContinueSignal e) {
                status = "failed";
                error = new OoaException("FLOW.BAD_BREAK", "break/continue used outside a loop" + (labelOf(e) == null ? "" : " with label '" + labelOf(e) + "'"), "Put Break and Continue inside a loop (and use the label of a loop around them).").toMap();
            } catch (GotoSignal e) {
                status = "failed";
                error = new OoaException("FLOW.BAD_GOTO", "Go to label '" + e.label + "': there is no such label in the step list or in a list around it",
                        "Put a Label step with this name in the same list as the Go to, or in a list around it.").toMap();
            } catch (ExitSubflowSignal e) {
                status = "failed";
                error = new OoaException("FLOW.BAD_EXIT_SUBFLOW", "Exit subflow used outside a subflow", "Use Stop agent to end the agent's main steps.").toMap();
            } catch (StopSignal e) {
                if (e.failed) {
                    status = "failed";
                    error = new OoaException("AGENT.STOPPED", e.reason == null || e.reason.isEmpty() ? "The agent was stopped by a Stop agent step" : e.reason, "Nothing to fix: a Stop agent step ended the run on purpose.").toMap();
                }
            } catch (RuntimeException e) {
                status = "failed";
                error = new OoaException("RUN.INTERNAL", "Internal runner error: " + e, "Run the agent again; if it keeps happening, report it with the run log.").toMap();
            } finally {
                if (!borrowedSessions) closeSessions();
                workers.forEach(ExecutorService::shutdownNow);
                for (Path p : tempFiles) { try { java.nio.file.Files.deleteIfExists(p); } catch (java.io.IOException ignored) { } }
                tempFiles.clear();
                calls.remove();
            }
            Map<String, Object> outputs = new LinkedHashMap<>();
            for (Object o : (List<Object>) flow.getOrDefault("variables", List.of())) {
                Map<String, Object> v = (Map<String, Object>) o;
                if (java.util.Arrays.asList("output", "in_out").contains(v.get("direction"))) outputs.put((String) v.get("name"), scope.values.get(v.get("name")) instanceof Scope.Deferred ? null : scope.values.get(v.get("name")));
            }
            // a private output is masked in the event; the result still carries it, for a parent agent
            Map<String, Object> shownOutputs = new LinkedHashMap<>(outputs);
            shownOutputs.replaceAll((n, v) -> v == null ? null : hidden(n, v) ? SecureString.MASK : masked(v));
            long dur = (System.nanoTime() - t0) / 1_000_000;
            if (trail != null && depth == 0) { trail.endedEarly = !"success".equals(status); trail.atEnd = snapshot(); }
            Map<String, Object> finished = data("status", status, "durationMs", dur, "error", error, "outputs", shownOutputs);
            if (handled != null) finished.put("handledError", handled.toMap());   // ended as succeeded by the error handler
            emit("run.finished", null, finished);
            if (depth == 0) { secureValues.forEach(SecureString::wipe); secrets.clear(); }
            return new RunResult(runId, aid, status, outputs, error, dur, planHash, stepsExecuted.get());
        }

        @SuppressWarnings("unchecked")
        void bindInputs(Map<String, Object> inputs) {
            Map<String, Map<String, Object>> declared = new LinkedHashMap<>();
            for (Object o : (List<Object>) flow.getOrDefault("variables", List.of())) {
                Map<String, Object> v = (Map<String, Object>) o;
                declared.put((String) v.get("name"), v);
            }
            List<String> unknown = inputs.keySet().stream()
                    .filter(k -> !declared.containsKey(k) || !java.util.Arrays.asList("input", "in_out").contains(declared.get(k).get("direction"))).toList();
            if (!unknown.isEmpty()) throw new OoaException("RUN.INPUT_UNKNOWN", "Unknown input(s): " + String.join(", ", unknown),
                    "Only variables with direction 'input' can be supplied.");
            for (var e : declared.entrySet()) {
                String name = e.getKey();
                Map<String, Object> v = e.getValue();
                boolean isInput = java.util.Arrays.asList("input", "in_out").contains(v.get("direction"));
                // 14 Nov 2026: an input given as nothing (null, or empty text for a type that is not text) counts
                // as not given: its default applies, and only a Required one stops the run
                if (isInput && inputs.containsKey(name) && !givenEmpty(inputs.get(name), (String) v.get("type"))) {
                    Object val = inputs.get(name);
                    if (val instanceof Map<?, ?> m && m.size() == 1 && m.containsKey("$credential")) {
                        checkVaultRef(name, val);
                        CredentialVault vault = (CredentialVault) services.get("vault");
                        if (vault == null) throw new OoaException("VAULT.UNAVAILABLE", "No vault configured for credential inputs", "Run the agent from One CommandCenter (which holds the vault), or set up the Private workspace's vault in Settings.");
                        val = vault.getSecret(String.valueOf(m.get("$credential")), principal);
                    }
                    if (val instanceof SecureString s) { secrets.add(s.reveal()); secureValues.add(s); }
                    if (v.get("enum") instanceof List<?> en && en.stream().noneMatch(x -> Values.looseEquals(x, inputs.get(name))))
                        throw new OoaException("RUN.INPUT_INVALID", "Input '" + name + "' must be one of " + en, "Give one of the values the message lists.");
                    scope.set(name, val);
                } else if (v.containsKey("default")) {
                    Object d = Values.deepCopy(v.get("default"));
                    // a Credential variable's default is a vault reference (real-world tests finding 7): fetched from the
                    // vault and masked as the run starts, as a vault reference given as an input is
                    if ("Credential".equals(v.get("type")) && d instanceof Map<?, ?> dm && dm.containsKey("$credential")) {
                        final Object ref = d;
                        checkVaultRef(name, ref);
                        scope.values.put(name, new Scope.Deferred(() -> credentialArg(name, ref)));
                    } else {
                        if ("Credential".equals(v.get("type")) && d != null) d = credentialArg(name, d);
                        scope.set(name, d);
                    }
                } else if (isInput && Boolean.TRUE.equals(v.get("required"))) {
                    throw new OoaException("RUN.INPUT_MISSING", "Required input '" + name + "' has no value",
                            v.get("description") != null ? (String) v.get("description") : "Provide a " + v.get("type") + " value for '" + name + "'.");
                }
            }
            // a variable with no value starts empty for its type (text "", an empty list, dictionary or table, No),
            // so steps that read it carry on; a Number or a date stays empty until something sets it
            for (var e : declared.entrySet()) {
                String name = e.getKey(), type = String.valueOf(e.getValue().get("type"));
                if (scope.values.get(name) != null) continue;
                Object empty = switch (type) {
                    case "String" -> "";
                    case "List" -> new ArrayList<>();
                    case "Dictionary", "Record" -> new LinkedHashMap<>();
                    case "Table" -> new LinkedHashMap<>(Map.of("columns", new ArrayList<>(), "rows", new ArrayList<>()));
                    case "Boolean" -> Boolean.FALSE;
                    default -> null;
                };
                if (empty != null) { try { scope.set(name, empty); } catch (OoaException ignored) { /* a type that takes no empty value */ } }
            }
        }

        /** An input given as nothing: null, or blank text for a type that is not text. */
        private boolean givenEmpty(Object val, String type) {
            if (val == null) return true;
            return val instanceof String s && s.isBlank() && !"String".equals(type) && !"Any".equals(type) && type != null;
        }

        /** Run from here: the carried-over values that were set, by name; see RunOptions.carryOver. */
        List<String> applyCarryOver(Map<String, Object> inputs) {
            List<String> set = new ArrayList<>();
            for (var e : carryOver.entrySet()) {
                String name = e.getKey(), type = scope.types.get(name);
                if (type == null || "Credential".equals(type) || scope.privates.contains(name) || inputs.containsKey(name) || e.getValue() == null) continue;
                try { scope.set(name, Values.deepCopy(e.getValue())); set.add(name); }
                catch (OoaException ignored) { /* the variable's type changed since: keep its default */ }
            }
            return set;
        }

        /** The variables as plain JSON copies, without credentials or secret values (ValueTrail). */
        Map<String, Object> snapshot() {
            Map<String, Object> out = new LinkedHashMap<>();
            synchronized (scope) {
                for (var e : scope.types.entrySet()) {
                    Object v = scope.values.get(e.getKey());
                    if (v == null || "Credential".equals(e.getValue()) || hidden(e.getKey(), v)) continue;
                    out.put(e.getKey(), Values.toJsonable(v));
                }
            }
            return out;
        }

        /** Same Flow + inputs + package versions -> same plan (determinism, replay, audit). */
        @SuppressWarnings("unchecked")
        String planHash(Map<String, Object> inputs) {
            Map<String, Object> logic = new LinkedHashMap<>(flow);
            logic.remove("ui");
            Map<String, Object> versions = new TreeMap<>();
            for (Map<String, Object> s : Steps.walkFlow(flow)) {
                String pid = String.valueOf(s.get("action")).split("/")[0];
                try { versions.put(pid, registry.resolve(pid, (String) requires.get(pid)).version()); }
                catch (OoaException e) { versions.put(pid, "?"); }
            }
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                for (Object part : List.of(logic, versions, Values.toJsonable(inputs)))
                    md.update(JsonLite.canonical(part).getBytes(StandardCharsets.UTF_8));
                return HexFormat.of().formatHex(md.digest());
            } catch (Exception e) { return ""; }
        }

        void closeSessions() {
            for (Map.Entry<String, Object> e : sessions.entrySet())
                if (!lent.contains(e.getKey()) && e.getValue() instanceof AutoCloseable c) try { c.close(); } catch (Exception ignored) { }
            sessions.clear();
        }

        Object lookup(String name) { return scope.get(name); }

        void check() {
            if (cancel.get()) throw new OoaException("RUN.CANCELLED", "Run was stopped from One CommandCenter", "Nothing to fix: someone stopped the run in One CommandCenter.");
            if (pause.get()) {
                emit("run.paused", null, data());
                while (pause.get() && !cancel.get()) {
                    try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new OoaException("RUN.CANCELLED", "Run thread interrupted", "The run was stopped before this step finished. Run the agent again when it should go on."); }
                }
                if (cancel.get()) throw new OoaException("RUN.CANCELLED", "Run was stopped while paused", "The run was stopped before this step finished. Run the agent again when it should go on.");
                emit("run.resumed", null, data());
            }
            if (System.nanoTime() > deadlineNanos)
                throw new OoaException("RUN.TIMEOUT", "Run exceeded its maximum duration", "Raise the run time limit (Settings > Runner machines > Stop a run after), or split the agent.");
        }

        @SuppressWarnings("unchecked")
        void execSteps(List<Object> steps, boolean topLevel) {
            boolean continueDefault = topLevel && "continue".equals(((Map<String, Object>) flow.getOrDefault("errorHandling", Map.of())).get("default"));
            execList(steps, continueDefault, !topLevel);
        }

        /**
         * Runs a step list in order. A Go to whose label is in this list (and was not caught by a list inside it) carries
         * on from the label; any other Go to goes up to the lists around this one.
         */
        @SuppressWarnings("unchecked")
        void execList(List<Object> steps, boolean forceContinue, boolean nested) {
            if (nested) nesting++;
            try {
                List<Object> list = steps == null ? List.of() : steps;
                for (int i = 0; i < list.size(); i++) {
                    if (onlyDone) return;
                    Map<String, Object> s = (Map<String, Object>) list.get(i);
                    boolean off = Boolean.TRUE.equals(s.get("disabled"));
                    String id = String.valueOf(s.get("id"));
                    if (startAt != null && !reached) {
                        if (id.equals(startAt)) reached = true;
                        // a disabled block around the start step does not run: the run starts after it (usage review item 25)
                        else if (off && startPath.contains(id)) { reached = true; continue; }
                        else { if (startPath.contains(id)) enterTowards(s); continue; }
                    }
                    try {
                        if (!off) execStep(s, forceContinue);
                    } catch (GotoSignal g) {
                        int at = labelIndex(list, g.label);
                        if (at < 0) throw g;
                        i = at - 1;   // the loop's i++ lands on the label
                        continue;
                    }
                    if (onlyStep && id.equals(startAt)) onlyDone = true;
                }
            } finally { if (nested) nesting--; }
        }

        /** Where the Label step with this name is in a list (disabled or not), or -1. */
        @SuppressWarnings("unchecked")
        int labelIndex(List<Object> list, String label) {
            for (int i = 0; i < list.size(); i++)
                if (list.get(i) instanceof Map<?, ?> m && "core/label".equals(m.get("action")) && m.get("args") instanceof Map<?, ?> a
                        && label.equals(String.valueOf(a.get("name")).strip())) return i;
            return -1;
        }

        /**
         * Runs a subflow by name in this run: same variables, sessions and events. Exit subflow ends it; Exit loop,
         * Continue loop and Go to cannot leave it. `callStep` is the Run subflow step (null for Run from here inside it).
         */
        void runSubflow(String name, String callStep) {
            List<Object> body = Steps.subflows(flow).get(name);
            if (body == null) throw new OoaException("SUBFLOW.NOT_FOUND", "There is no subflow named '" + name + "'",
                    Steps.subflows(flow).isEmpty() ? "Add the subflow to the agent, or remove the Run subflow step." : "Subflows: " + String.join(", ", Steps.subflows(flow).keySet()) + ".");
            ArrayDeque<String[]> stack = calls.get();
            if (stack.size() >= MAX_SUBFLOW_DEPTH) throw new OoaException("SUBFLOW.DEPTH", "Subflows are nested more than " + MAX_SUBFLOW_DEPTH + " deep (subflow '" + name + "')",
                    "A subflow that runs itself needs a condition that stops it; check the Run subflow steps.");
            stack.addLast(new String[]{name, callStep});
            try {
                execSteps(body, false);
            } catch (ExitSubflowSignal e) {
                log("info", "Left subflow " + name, callStep);
            } catch (BreakSignal | ContinueSignal e) {
                throw new OoaException("FLOW.BAD_BREAK", "Exit loop or Continue loop in subflow '" + name + "' is not inside a loop of the subflow"
                        + (labelOf(e) == null ? "" : " with label '" + labelOf(e) + "'"), "A subflow can only leave or continue its own loops.");
            } catch (GotoSignal e) {
                throw new OoaException("FLOW.BAD_GOTO", "Go to label '" + e.label + "' in subflow '" + name + "': the label is not in the subflow",
                        "Go to can only jump to a label in the same subflow, in the same step list or a list around it.");
            } finally { stack.removeLast(); }
        }

        /** The subflow the current thread is in, or null in the main steps. */
        String currentSubflow() { ArrayDeque<String[]> s = calls.get(); return s.isEmpty() ? null : s.peekLast()[0]; }

        /** Ids from the outermost block down to the step with `id`, or null when the agent has no such step. */
        @SuppressWarnings("unchecked")
        List<String> pathTo(List<Object> steps, String id) {
            for (Object o : steps == null ? List.of() : steps) {
                if (!(o instanceof Map)) continue;
                Map<String, Object> s = (Map<String, Object>) o;
                String sid = String.valueOf(s.get("id"));
                if (sid.equals(id)) return new ArrayList<>(List.of(sid));
                List<List<Object>> sections = new ArrayList<>();
                for (String k : List.of("children", "else", "finally", "default")) sections.add(list(s, k));
                for (String k : List.of("elseIf", "catch", "cases", "handlers"))
                    for (Object b : list(s, k)) if (b instanceof Map<?, ?> bm && bm.get("children") instanceof List<?> c) sections.add((List<Object>) c);
                sections.addAll(Steps.stateLists(s));
                for (List<Object> sec : sections) {
                    List<String> p = pathTo(sec, id);
                    if (p != null) { p.add(0, sid); return p; }
                }
            }
            return null;
        }

        boolean holdsStart(List<Object> steps) { return pathTo(steps, startAt) != null; }

        /**
         * Run from here: goes into a block that holds the start step without evaluating it (no If condition, one Loop pass
         * without item variables, only the Parallel branch that holds the step, a Switch case without comparing its
         * values). A Try keeps its Catch and Finally. A State machine starts in the state that holds the step (or on the
         * transition that does) and then carries on as usual.
         */
        @SuppressWarnings("unchecked")
        void enterTowards(Map<String, Object> step) {
            check();
            String act = String.valueOf(step.get("action")), sid = String.valueOf(step.get("id"));
            log("info", "Entering " + act + " [" + sid + "] without evaluating it, to reach step " + startAt, sid);
            if (act.equals("core/state_machine")) {
                Map<String, Object> a = step.get("args") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
                List<Map<String, Object>> states = Steps.states(step);
                for (Map<String, Object> st : states) {
                    if (holdsStart(list(st, "entry"))) { stateMachine(step, a, sid, st, null); return; }
                    for (Map<String, Object> t : Steps.transitions(st))
                        if (holdsStart(list(t, "steps"))) { stateMachine(step, a, sid, st, t); return; }
                }
                return;
            }
            List<Object> kids = list(step, "children");
            if (holdsStart(kids)) {
                switch (act) {
                    case "core/try" -> tryBlock(step);
                    case "core/interrupt_scope" -> interruptScope(step, step.get("args") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of(), sid);
                    case "core/parallel" -> { for (Object b : kids) if (holdsStart(List.of(b))) { execSteps(List.of(b), false); break; } }
                    case "core/loop" -> {
                        Map<String, Object> a = step.get("args") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
                        String label = optText(a.get("label"));
                        try { execSteps(kids, false); }
                        catch (ContinueSignal | BreakSignal e) { if (labelOf(e) != null && !labelOf(e).equals(label)) throw e; }
                    }
                    default -> execSteps(kids, false);
                }
                return;
            }
            for (String k : List.of("else", "finally", "default")) if (holdsStart(list(step, k))) { execSteps(list(step, k), false); return; }
            for (String k : List.of("elseIf", "catch", "cases", "handlers"))
                for (Object b : list(step, k))
                    if (b instanceof Map<?, ?> bm && bm.get("children") instanceof List<?> c && holdsStart((List<Object>) c)) { execSteps((List<Object>) c, false); return; }
        }

        /** The debugger's view of this run, stopped before `step`. */
        Frame frame(Map<String, Object> step) {
            Run run = this;
            List<String[]> subCalls = List.copyOf(calls.get());
            return new Frame() {
                public String stepId() { return String.valueOf(step.get("id")); }
                public String action() { return String.valueOf(step.get("action")); }
                public int depth() { return depth; }
                public int level() { int l = nesting; for (Run p = parent; p != null; p = p.parent) l += p.nesting + 1; return l; }
                public String automation() { return String.valueOf(flow.getOrDefault("id", "?")); }
                public String subflow() { return subCalls.isEmpty() ? null : subCalls.get(subCalls.size() - 1)[0]; }
                public List<Map<String, Object>> stack() {
                    LinkedList<Map<String, Object>> out = new LinkedList<>();
                    // this agent: the step, then the Run subflow steps that led to it (innermost first, as they are added at the front)
                    String in = subflow();
                    out.addFirst(in == null ? Map.of("automation", automation(), "stepId", stepId()) : Map.of("automation", automation(), "stepId", stepId(), "subflow", in));
                    for (int k = subCalls.size() - 1; k >= 0; k--) {
                        String caller = k > 0 ? subCalls.get(k - 1)[0] : null, callStep = subCalls.get(k)[1];
                        if (callStep == null) continue;   // Run from here inside a subflow: no step called it
                        out.addFirst(caller == null ? Map.of("automation", automation(), "stepId", callStep) : Map.of("automation", automation(), "stepId", callStep, "subflow", caller));
                    }
                    String at = parentStep;
                    for (Run p = parent; p != null; at = p.parentStep, p = p.parent)
                        out.addFirst(Map.of("automation", String.valueOf(p.flow.getOrDefault("id", "?")), "stepId", at == null ? "" : at));
                    return out;
                }
                public Map<String, Object> variables() {
                    Map<String, Object> out = new LinkedHashMap<>();
                    synchronized (run.scope) {
                        for (String name : run.scope.types.keySet()) {
                            Object v = run.scope.values.get(name);
                            out.put(name, run.hidden(name, v) ? SecureString.MASK : Values.toDisplay(v));
                        }
                    }
                    return out;
                }
                public Object lookup(String name) { return run.lookup(name); }
                public Object evaluate(String expression) { return run.evaluateForDebug(expression); }
                public void log(String message) {
                    String text;
                    try { text = Values.text(Expressions.resolve(message == null ? "" : message, run::lookup)); }
                    catch (OoaException e) { text = message + " (could not fill in: " + e.getMessage() + ")"; }
                    run.log("info", text, stepId());
                }
                public void setVariable(String name, Object value) {
                    if (run.scope.types.containsKey(name) && "Credential".equals(run.scope.types.get(name)))
                        throw new OoaException("DEBUG.READ_ONLY", "Credentials cannot be changed while debugging", "Stop debugging to change credentials.");
                    Object stored = run.scope.set(name, value);
                    emit("variable.set", stepId(), data("name", name, "value", repr(name, stored), "edited", true));
                }
            };
        }

        @SuppressWarnings("unchecked")
        List<Object> list(Map<String, Object> step, String key) {
            return step.get(key) instanceof List<?> l ? (List<Object>) l : List.of();
        }

        /** Phase 2.7 slow step: waits before a step in short slices, so Stop and Pause still answer at once. */
        void stepDelay() {
            if (stepDelayMs <= 0) return;
            long end = System.nanoTime() + stepDelayMs * 1_000_000;
            for (long left; (left = end - System.nanoTime()) > 0; ) {
                check();
                try { Thread.sleep(Math.min(left / 1_000_000 + 1, 50)); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new OoaException("RUN.CANCELLED", "Run thread interrupted", "The run was stopped before this step finished. Run the agent again when it should go on."); }
            }
        }

        void execStep(Map<String, Object> step, boolean forceContinue) {
            check();
            stepDelay();
            if (debugger != null) { debugger.beforeStep(frame(step)); check(); }
            String sid = String.valueOf(step.get("id")), act = String.valueOf(step.get("action"));
            if (trail != null && depth == 0 && !trail.atStep.containsKey(sid)) trail.atStep.put(sid, snapshot());
            // Phase 4.11: where the step sits: the step it is inside, and the sub-run (child agent or tool run) it belongs to
            String outer = enclosing.get();
            Map<String, Object> started = data("action", act);
            if (outer != null) started.put("parent", outer);
            if (parent != null || parentRunId != null) started.put("subRun", runId);
            emit("step.started", sid, started);
            long t0 = System.nanoTime();
            try {
                String pid = act.substring(0, act.indexOf('/')), aid = act.substring(act.indexOf('/') + 1);
                enclosing.set(sid);
                try { if (pid.equals("core")) execCore(step, aid); else execLeaf(step, pid, aid); }
                finally { enclosing.set(outer); }
                stepsExecuted.incrementAndGet();
            } catch (BreakSignal | ContinueSignal | StopSignal | GotoSignal | ExitSubflowSignal sig) {
                reportHealed(sid);
                emit("step.finished", sid, data("action", act, "durationMs", (System.nanoTime() - t0) / 1_000_000));
                throw sig;
            } catch (OoaException e) {
                if ("RUN.CANCELLED".equals(e.code())) { healedSteps.remove(sid); throw e; }
                if (RunSuspension.CODE.equals(e.code())) {   // the run is suspended here (G36): no continue-on-error
                    e.atStep(sid);
                    reportHealed(sid);
                    emit("step.finished", sid, data("action", act, "durationMs", (System.nanoTime() - t0) / 1_000_000, "suspended", true));
                    throw e;
                }
                e.atStep(sid);
                Map<String, Object> d = data("action", act, "durationMs", (System.nanoTime() - t0) / 1_000_000);
                d.putAll(e.toMap());
                reportHealed(sid);   // the element was found by a fallback even if the step then failed: the captured object is out of date
                emit("step.failed", sid, d);
                // Phase 2.7 break on failure: the debugger hears of it first, then Catch or continue-on-error takes over.
                // Only once, on the step where the error started: not again on each block it leaves, nor on the step
                // that ran a child agent (the child shares this debugger and was stopped on its own failing step).
                if (debugger != null && sid.equals(e.stepId()) && !e.details().containsKey("childRunId")) {
                    Map<String, Object> err = new LinkedHashMap<>();
                    for (var en : e.toMap().entrySet()) err.put(en.getKey(), masked(en.getValue()));
                    debugger.stepFailed(frame(step), err);
                    check();
                }
                if (Boolean.TRUE.equals(step.get("continueOnError")) || forceContinue) {
                    log("warning", "Continuing after error " + e.code(), sid);
                    return;
                }
                throw e;
            }
            reportHealed(sid);
            emit("step.finished", sid, data("action", act, "durationMs", (System.nanoTime() - t0) / 1_000_000));
        }

        @SuppressWarnings("unchecked")
        void execCore(Map<String, Object> step, String aid) {
            // RU-022: a retry policy works on toolkit steps, Run subflow and Run agent; on other built-in steps it does
            // nothing. Said in the run log (not refused), so agents saved with one keep running as before.
            if (step.get("retry") != null && !CorePackage.RETRYABLE.contains(aid) && retryWarned.add(String.valueOf(step.get("id"))))
                log("warning", "The retry policy of this core/" + aid + " step does nothing: retry works on toolkit steps, Run subflow and Run agent "
                        + "(put the steps to retry in a subflow and give the Run subflow step the policy)", String.valueOf(step.get("id")));
            Map<String, Object> a = step.get("args") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            String sid = String.valueOf(step.get("id"));
            switch (aid) {
                case "if" -> {
                    if (condition(a.get("condition"), sid)) { execSteps(list(step, "children"), false); return; }
                    for (Object b : list(step, "elseIf")) {
                        Map<String, Object> br = (Map<String, Object>) b;
                        if (condition(br.get("condition"), sid)) { execSteps((List<Object>) br.get("children"), false); return; }
                    }
                    execSteps(list(step, "else"), false);
                }
                case "switch" -> switchStep(step, a, sid);
                case "state_machine" -> stateMachine(step, a, sid, null, null);
                case "loop" -> loop(step, a);
                case "try" -> tryBlock(step);
                case "interrupt_scope" -> interruptScope(step, a, sid);
                case "step" -> execSteps(list(step, "children"), false);
                case "parallel" -> parallel(step, a);
                case "set" -> assign((String) a.get("variable"), a.get("value"), sid);
                case "set_many" -> {
                    // in order, so a later value can use a variable assigned above it
                    if (!(a.get("assignments") instanceof List<?> l))
                        throw new OoaException("FLOW.INVALID", "Assign several variables needs a list of assignments", "Add records with variable and value.", false, null);
                    for (Object o : l) {
                        if (!(o instanceof Map<?, ?> m) || !(m.get("variable") instanceof String v) || v.isBlank())
                            throw new OoaException("FLOW.INVALID", "Each assignment needs a variable name", "Give every row a declared variable.", false, null);
                        assign(v, m.get("value"), sid);
                    }
                }
                case "log" -> log(String.valueOf(a.getOrDefault("level", "info")), Values.text(resolve(a.get("message"))), sid);
                case "delay" -> delay(a);
                case "wait_until" -> {
                    double timeout = Values.toNumber(resolve(a.getOrDefault("timeout_seconds", BigDecimal.valueOf(30)))).doubleValue();
                    double poll = Values.toNumber(resolve(a.getOrDefault("poll_seconds", BigDecimal.ONE))).doubleValue();
                    boolean failOnTimeout = !Boolean.FALSE.equals(Values.coerce(resolve(a.getOrDefault("fail_on_timeout", true)), "Boolean", "fail_on_timeout"));
                    long end = System.nanoTime() + (long) (timeout * 1e9);
                    boolean met = true;
                    while (!condition(a.get("condition"), sid)) {
                        if (System.nanoTime() >= end) {
                            if (failOnTimeout) throw new OoaException("WAIT.TIMEOUT", "Condition not met within " + timeout + " s", "Raise the wait's timeout, or check why the condition is not met (the screen or data it waits for).", true, null);
                            log("info", "Condition not met within " + timeout + " s; carrying on", sid);
                            met = false;
                            break;
                        }
                        sleep(poll);
                    }
                    storeOutputs(step, Map.of("met", met));
                }
                case "throw" -> {
                    Object fix = resolve(a.get("suggested_fix"));
                    Object details = resolve(a.get("details"));
                    boolean retryable = Boolean.TRUE.equals(Values.coerce(resolve(a.get("retryable")), "Boolean", "retryable"));
                    // the message of Throw is optional (command review C6): without one, the code says what happened
                    String code = Values.text(resolve(a.get("code")));
                    Object msg = resolve(a.get("message"));
                    String message = msg == null || Values.text(msg).isBlank() ? "Error " + code : Values.text(msg);
                    throw new OoaException(code, message, fix == null ? null : Values.text(fix),
                            retryable, details instanceof Map<?, ?> d ? (Map<String, Object>) d : null);
                }
                case "comment" -> { }
                case "break" -> throw new BreakSignal(optText(a.get("label")));
                case "continue" -> throw new ContinueSignal(optText(a.get("label")));
                case "stop" -> {
                    String msg = optText(a.get("message"));
                    boolean failed = "failed".equals(optText(a.get("status")));
                    log(failed ? "error" : "info", "Agent stopped" + (msg == null ? "" : ": " + msg), sid);
                    throw new StopSignal(failed, msg);
                }
                case "pause" -> pauseHere(a, sid);
                case "run_bot" -> withStepRetry(step, sid, () -> runChild(step, a));
                case "run_subflow" -> {
                    String name = optText(a.get("subflow"));
                    if (name == null) throw new OoaException("SUBFLOW.NOT_FOUND", "Run subflow has no subflow chosen", "Choose the subflow to run.");
                    withStepRetry(step, sid, () -> runSubflow(name.strip(), sid));
                }
                case "exit_subflow" -> {
                    // outside a subflow it reaches the run, which fails with FLOW.BAD_EXIT_SUBFLOW
                    throw new ExitSubflowSignal();
                }
                case "label" -> { }
                case "goto" -> {
                    String label = Values.text(a.get("label")).strip();
                    if (jumps.incrementAndGet() > maxJumps)
                        throw new OoaException("GOTO.LIMIT", "The run made more than " + maxJumps + " Go to jumps (last to label '" + label + "')",
                                "Go to may be jumping round endlessly: check the condition that ends it, or use a Loop.");
                    throw new GotoSignal(label);
                }
                default -> throw new OoaException("FLOW.UNKNOWN_ACTION", "Unknown core action '" + aid + "'", "Update the runner; the agent uses a command this runner does not know.");
            }
        }

        /** Assign variable, and each row of Assign several variables. */
        void assign(String variable, Object raw, String sid) {
            Object value = resolve(raw);
            // a Credential variable set from a vault reference gets the secret, fetched just in time
            if ("Credential".equals(scope.types.get(variable)) && value instanceof Map<?, ?> m && m.containsKey("$credential"))
                value = credentialArg(variable, value);
            Object stored = scope.set(variable, value);
            emit("variable.set", sid, data("name", variable, "value", repr(variable, stored)));
        }

        Object resolve(Object v) { return Expressions.resolve(v, this::lookup); }

        /**
         * core/switch: the value is compared with each case's values in order and the first case with a match runs; when
         * none matches, the default steps run. No fall-through. Exit loop and Continue loop inside a case reach the loop.
         */
        @SuppressWarnings("unchecked")
        void switchStep(Map<String, Object> step, Map<String, Object> a, String sid) {
            String match = Objects.requireNonNullElse(optText(a.get("match")), "equals");
            if (!CorePackage.SWITCH_MATCHES.contains(match))
                throw new OoaException("SWITCH.BAD_MATCH", "Unknown match '" + match + "'", "Use one of " + String.join(", ", CorePackage.SWITCH_MATCHES) + ".");
            boolean byCondition = match.equals("expression");
            Object value = byCondition ? null : resolve(a.get("value"));
            Map<String, Object> opts = !byCondition && flag(a, "ignore_case", false) ? Map.of("ignoreCase", true) : Map.of();
            String shown = byCondition ? "" : " (value " + Values.safeRepr(value, secrets) + ")";
            List<Object> cases = list(step, "cases");
            for (int i = 0; i < cases.size(); i++) {
                Map<String, Object> c = cases.get(i) instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
                for (Object raw : list(c, "values")) {
                    boolean hit;
                    if (byCondition) hit = condition(raw, sid);
                    else {
                        try { hit = Conditions.compare(CorePackage.switchOperator(match), value, resolve(raw), opts); }
                        catch (java.util.regex.PatternSyntaxException e) {
                            throw new OoaException("SWITCH.BAD_REGEX", "Case " + (i + 1) + " has an invalid pattern: " + e.getDescription(), "Fix the regular expression.");
                        }
                    }
                    if (hit) {
                        log("info", "Switch: case " + (i + 1) + " matched" + shown, sid);
                        execSteps(list(c, "children"), false);
                        return;
                    }
                }
            }
            boolean hasDefault = step.get("default") instanceof List<?>;
            log("info", "Switch: no case matched" + shown + (hasDefault ? "; running the default steps" : "; nothing to run"), sid);
            execSteps(list(step, "default"), false);
        }

        /**
         * core/state_machine: enters the initial state (the first when none is named) and runs its entry steps; a final state
         * then ends the step, otherwise the state's transitions are tried in order and the first whose condition is true
         * (or that has none) runs its steps and enters its target state. No true transition fails with STATE.NO_TRANSITION;
         * more than max_transitions fails with STATE.LIMIT. Exit loop and Continue loop reach a loop around the state
         * machine; Go to cannot leave it. Run from here passes the state (and transition) that holds the start step.
         */
        void stateMachine(Map<String, Object> step, Map<String, Object> a, String sid, Map<String, Object> fromState, Map<String, Object> fromTransition) {
            Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
            for (Map<String, Object> st : Steps.states(step)) byName.putIfAbsent(String.valueOf(st.get("name")), st);
            if (byName.isEmpty()) throw new OoaException("STATE.NOT_FOUND", "The state machine has no states", "Add the states and their transitions.");
            String initial = optText(a.get("initial"));
            Object maxRaw = resolve(a.get("max_transitions"));
            long max = maxRaw == null || "".equals(maxRaw) ? 1000 : Values.toNumber(maxRaw).longValue();
            Map<String, Object> state = fromState != null ? fromState : stateNamed(byName, initial == null ? byName.keySet().iterator().next() : initial.strip(), null);
            Map<String, Object> pending = fromTransition;   // Run from here on a transition: its steps run before the next state
            long taken = 0;
            try {
                while (true) {
                    String name = String.valueOf(state.get("name"));
                    if (pending == null) {
                        log("info", "State machine: entered state '" + name + "'", sid);
                        execSteps(list(state, "entry"), false);
                        if (onlyDone) return;
                        if (Boolean.TRUE.equals(state.get("final"))) {
                            log("info", "State machine: ended in final state '" + name + "'", sid);
                            return;
                        }
                        List<Map<String, Object>> ts = Steps.transitions(state);
                        int n = 0;
                        while (n < ts.size() && pending == null) {
                            Object when = ts.get(n).get("when");
                            if (when == null || condition(when, sid)) pending = ts.get(n);
                            else n++;
                        }
                        if (pending == null)
                            throw new OoaException("STATE.NO_TRANSITION", "No transition out of state '" + name + "' is true",
                                    "Add a transition without a condition as the last one (it is taken when no other is), or mark the state final.");
                        if (++taken > max)
                            throw new OoaException("STATE.LIMIT", "The state machine took more than " + max + " transitions (last out of state '" + name + "')",
                                    "The states may be going round endlessly: check the transition conditions, or raise max_transitions.");
                        log("info", "State machine: from '" + name + "' to '" + pending.get("to") + "' (transition " + (n + 1) + ")", sid);
                    }
                    execSteps(list(pending, "steps"), false);
                    if (onlyDone) return;
                    state = stateNamed(byName, String.valueOf(pending.get("to")), name);
                    pending = null;
                }
            } catch (GotoSignal g) {
                throw new OoaException("FLOW.BAD_GOTO", "Go to label '" + g.label + "' would leave the state machine",
                        "Go to can only jump to a label in the same step list of a state, or a list inside it.");
            }
        }

        /** The state with this name; `from` is the state whose transition leads there (null for the initial state). */
        Map<String, Object> stateNamed(Map<String, Map<String, Object>> byName, String name, String from) {
            Map<String, Object> st = byName.get(name);
            if (st == null) throw new OoaException("STATE.NOT_FOUND", "There is no state named '" + name + "'"
                    + (from == null ? " to start in" : " (a transition of state '" + from + "' leads there)"), "States: " + String.join(", ", byName.keySet()) + ".");
            return st;
        }

        String optText(Object raw) {
            Object v = resolve(raw);
            return v == null || Values.text(v).isEmpty() ? null : Values.text(v);
        }

        boolean flag(Map<String, Object> a, String key, boolean def) {
            Object v = resolve(a.get(key));
            return v == null ? def : Boolean.TRUE.equals(Values.coerce(v, "Boolean", key));
        }

        void delay(Map<String, Object> a) {
            double low = Values.toNumber(resolve(a.get("seconds"))).doubleValue();
            Object maxRaw = resolve(a.get("random_max"));
            double wait = low;
            if (maxRaw != null && !"".equals(maxRaw)) {
                double high = Values.toNumber(maxRaw).doubleValue();
                if (high < low) throw new OoaException("DELAY.BAD_RANGE", "random_max (" + Values.text(maxRaw) + ") is smaller than seconds (" + Values.text(resolve(a.get("seconds"))) + ")",
                        "Give a random_max at least as large as seconds.");
                wait = low + ThreadLocalRandom.current().nextDouble() * (high - low);
            }
            if (wait < 0) throw new OoaException("DELAY.BAD_VALUE", "A delay cannot be negative", "Use 0 or more.");
            String unit = optText(a.get("unit"));
            if (unit != null && !unit.equals("seconds") && !unit.equals("milliseconds") && !unit.equals("minutes"))
                throw new OoaException("DELAY.BAD_UNIT", "Unknown delay unit '" + unit + "'", "Use seconds, milliseconds or minutes.");
            sleep("milliseconds".equals(unit) ? wait / 1000 : "minutes".equals(unit) ? wait * 60 : wait);
        }

        /** core/pause: the same pause One CommandCenter button uses, started from inside the agent. */
        void pauseHere(Map<String, Object> a, String sid) {
            String msg = optText(a.get("message"));
            Object t = resolve(a.get("timeout_seconds"));
            long end = t == null || "".equals(t) ? Long.MAX_VALUE : System.nanoTime() + (long) (Values.toNumber(t).doubleValue() * 1e9);
            log("info", "Paused by the agent" + (msg == null ? "" : ": " + msg), sid);
            emit("run.paused", sid, data("message", msg, "byAgent", true));
            pause.set(true);
            while (pause.get() && !cancel.get() && System.nanoTime() < end) {
                try { Thread.sleep(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new OoaException("RUN.CANCELLED", "Run thread interrupted", "The run was stopped before this step finished. Run the agent again when it should go on."); }
            }
            pause.set(false);
            if (cancel.get()) throw new OoaException("RUN.CANCELLED", "Run was stopped while paused", "The run was stopped before this step finished. Run the agent again when it should go on.");
            emit("run.resumed", sid, data());
        }

        void sleep(double seconds) {
            long end = System.nanoTime() + (long) (seconds * 1e9);
            while (true) {
                check();
                // Watch for interruptions is also watched while the agent waits (Delay, Wait for condition, keep checking)
                if (watch.get().active()) watchInterrupts(null, true);
                long left = end - System.nanoTime();
                if (left <= 0) return;
                try { Thread.sleep(Math.min(left / 1_000_000 + 1, 50)); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new OoaException("RUN.CANCELLED", "Run thread interrupted", "The run was stopped before this step finished. Run the agent again when it should go on."); }
            }
        }

        @SuppressWarnings("unchecked")
        boolean condition(Object c, String stepId) {
            if (c == null) return false;
            if (c instanceof Boolean b) return b;
            if (c instanceof String s) return Expressions.truthy(Expressions.evaluate(s, this::lookup));
            if (c instanceof Map<?, ?> raw) {
                Map<String, Object> m = (Map<String, Object>) raw;
                // "keep checking for up to N seconds" first, so it also wraps a Not or a group (wait until a file is gone)
                if (m.containsKey("waitSeconds")) {
                    double wait = Values.toNumber(resolve(m.get("waitSeconds"))).doubleValue();
                    double poll = m.containsKey("pollSeconds") ? Values.toNumber(resolve(m.get("pollSeconds"))).doubleValue() : 0.5;
                    Map<String, Object> once = new LinkedHashMap<>(m);
                    once.remove("waitSeconds"); once.remove("pollSeconds");
                    long end = System.nanoTime() + (long) (wait * 1e9);
                    while (true) {
                        if (condition(once, stepId)) return true;
                        if (System.nanoTime() >= end) return false;
                        sleep(Math.max(0.01, poll));
                    }
                }
                if (m.get("all") instanceof List<?> l) { for (Object x : l) if (!condition(x, stepId)) return false; return true; }
                if (m.get("any") instanceof List<?> l) { for (Object x : l) if (condition(x, stepId)) return true; return false; }
                if (m.containsKey("not")) return !condition(m.get("not"), stepId);
                if (m.containsKey("expr")) return Expressions.truthy(Expressions.evaluate(String.valueOf(m.get("expr")), this::lookup));
                if (m.containsKey("op")) {
                    Map<String, Object> opts = new HashMap<>();
                    for (String k : List.of("ignoreCase", "trim", "includeTime", "ignoreLineBreaks")) if (m.containsKey(k)) opts.put(k, onOff(m.get(k), k));
                    // the ticks as OneAgentStudio words them, for a value taken from a variable: Match case, Compare the date only
                    if (m.containsKey("matchCase") && !opts.containsKey("ignoreCase")) opts.put("ignoreCase", !onOff(m.get("matchCase"), "matchCase"));
                    if (m.containsKey("dateOnly") && !opts.containsKey("includeTime")) opts.put("includeTime", !onOff(m.get("dateOnly"), "dateOnly"));
                    Object left = resolve(m.get("left")), right = resolve(m.get("right"));
                    if (Boolean.TRUE.equals(opts.get("ignoreLineBreaks"))) { left = noBreaks(left); right = noBreaks(right); }
                    return Conditions.compare(String.valueOf(m.get("op")), left, right, opts);
                }
                if (m.get("condition") instanceof String addr) {
                    String pid = addr.substring(0, addr.indexOf('/')), cid = addr.substring(addr.indexOf('/') + 1);
                    PackageRegistry.LoadedPackage pkg = registry.resolve(pid, (String) requires.get(pid));
                    ActionSpec spec = pkg.spec("condition", cid);
                    if (spec == null) throw new OoaException("FLOW.UNKNOWN_CONDITION", "Unknown condition '" + addr + "'", "Update the runner; the agent uses a condition this runner does not know.");
                    Object r = invoke(pkg, spec, prepareArgs(spec, withConnectedAs(pid, spec, (Map<String, Object>) resolve(m.getOrDefault("args", Map.of())))), ctx(stepId));
                    return Boolean.TRUE.equals(r);
                }
            }
            return Expressions.truthy(resolve(c));
        }

        Object noBreaks(Object v) { return v instanceof String s ? s.replace("\r", "").replace("\n", "") : v; }

        /** A comparison option (a tick or a Boolean variable) as true or false; empty is false. */
        boolean onOff(Object raw, String name) {
            Object v = resolve(raw);
            return v != null && !"".equals(v) && Boolean.TRUE.equals(Values.coerce(v, "Boolean", name));
        }

        Long optLong(Object raw, String name) {
            Object v = resolve(raw);
            if (v == null || "".equals(v)) return null;
            BigDecimal d = Values.toNumber(v);
            if (d.stripTrailingZeros().scale() > 0) throw new OoaException("LOOP.BAD_RANGE", "'" + name + "' must be a whole number, got " + Values.text(d), "Use 0, 1, 2 ...");
            return d.longValue();
        }

        /** Applies from_index, to_index, step and reverse to a finite list; each entry is {item, zero-based position}. */
        List<Object[]> select(List<Object> all, Long from, Long to, long every, boolean reverse) {
            List<Object[]> out = new ArrayList<>();
            long hi = to == null ? all.size() - 1 : Math.min(all.size() - 1, to);
            for (long i = from == null ? 0 : from; i <= hi; i += every) out.add(new Object[]{all.get((int) i), BigDecimal.valueOf(i)});
            if (reverse) Collections.reverse(out);
            return out;
        }

        @SuppressWarnings("unchecked")
        void loop(Map<String, Object> step, Map<String, Object> a) {
            String sid = String.valueOf(step.get("id"));
            long limit = Values.toNumber(resolve(a.getOrDefault("max_iterations", BigDecimal.valueOf(100000)))).longValue();
            String it = String.valueOf(a.get("iterator"));
            String label = optText(a.get("label"));
            Long from = optLong(a.get("from_index"), "from_index"), to = optLong(a.get("to_index"), "to_index");
            if ((from != null && from < 0) || (to != null && to < 0))
                throw new OoaException("LOOP.BAD_RANGE", "from_index and to_index cannot be negative", "Indexes start at 0.");
            boolean reverse = flag(a, "reverse", false);
            if (it.equals("triggers")) { triggerLoop(step, a, sid, label, limit); return; }
            Iterator<Object[]> items;
            AutoCloseable release = null;   // a toolkit iterator holding something open (an input hook) is closed when the loop ends
            switch (it) {
                case "times" -> {
                    long n = Values.toNumber(resolve(a.get("count"))).longValue();
                    Object st = resolve(a.get("start")), inc = resolve(a.get("step"));
                    BigDecimal start = st == null || "".equals(st) ? BigDecimal.ZERO : Values.toNumber(st);
                    BigDecimal by = inc == null || "".equals(inc) ? BigDecimal.ONE : Values.toNumber(inc);
                    items = new Iterator<>() {
                        long i = 0;
                        public boolean hasNext() { return i < n; }
                        public Object[] next() { Object[] r = {start.add(by.multiply(BigDecimal.valueOf(i))), BigDecimal.valueOf(i)}; i++; return r; }
                    };
                }
                case "while" -> {
                    boolean atEnd = flag(a, "check_at_end", false);
                    items = new Iterator<>() {
                        long i = 0;
                        public boolean hasNext() { return (atEnd && i == 0) || condition(a.get("condition"), sid); }
                        public Object[] next() { return new Object[]{null, BigDecimal.valueOf(i++)}; }
                    };
                }
                case "list", "dictionary", "dictionary_keys", "dictionary_values", "table_rows" -> {
                    long every = stepOf(a);
                    Object over = resolve(a.get("over"));
                    List<Object> all = new ArrayList<>();
                    if (over != null) switch (it) {
                        case "list" -> all.addAll((List<Object>) Values.coerce(over, "List", "over"));
                        case "dictionary" -> ((Map<String, Object>) Values.coerce(over, "Dictionary", "over")).forEach((k, v) -> {
                            Map<String, Object> e = new LinkedHashMap<>(); e.put("key", k); e.put("value", v); all.add(e);
                        });
                        case "dictionary_keys" -> all.addAll(((Map<String, Object>) Values.coerce(over, "Dictionary", "over")).keySet());
                        case "dictionary_values" -> all.addAll(((Map<String, Object>) Values.coerce(over, "Dictionary", "over")).values());
                        default -> {
                            Map<String, Object> t = (Map<String, Object>) Values.coerce(over, "Table", "over");
                            List<Object> cols = (List<Object>) t.get("columns");
                            for (Object r : (List<Object>) t.get("rows")) {
                                Map<String, Object> rec = new LinkedHashMap<>();
                                List<Object> row = (List<Object>) r;
                                for (int i = 0; i < cols.size(); i++) rec.put(String.valueOf(cols.get(i)), i < row.size() ? row.get(i) : null);
                                all.add(rec);
                            }
                        }
                    }
                    items = select(all, from, to, every, reverse).iterator();
                }
                default -> {
                    long every = stepOf(a);
                    String pid = it.substring(0, it.indexOf('/')), iid = it.substring(it.indexOf('/') + 1);
                    PackageRegistry.LoadedPackage pkg = registry.resolve(pid, (String) requires.get(pid));
                    ActionSpec spec = pkg.spec("iterator", iid);
                    if (spec == null) throw new OoaException("FLOW.UNKNOWN_ITERATOR", "Unknown iterator '" + it + "'", "Update the runner; the agent uses a loop kind this runner does not know.");
                    Object res = invoke(pkg, spec, prepareArgs(spec, withConnectedAs(pid, spec, (Map<String, Object>) resolve(a.getOrDefault("iterator_args", Map.of())))), ctx(sid));
                    Iterator<Object> src = ((Iterable<Object>) res).iterator();
                    if (src instanceof AutoCloseable c) release = c;
                    if (reverse) {
                        List<Object> all = new ArrayList<>();
                        while (src.hasNext()) {
                            if (all.size() > limit) throw new OoaException("LOOP.LIMIT", "Loop exceeded " + limit + " iterations", "A reversed loop reads every item first; raise max_iterations or turn reverse off.");
                            all.add(src.next());
                        }
                        items = select(all, from, to, every, true).iterator();
                    } else items = lazyRange(src, from == null ? 0 : from, to, every);
                }
            }
            try {
                long i = 0;
                while (items.hasNext()) {
                    if (i >= limit) throw new OoaException("LOOP.LIMIT", "Loop exceeded " + limit + " iterations",
                            "Check the loop condition or raise max_iterations.");
                    check();
                    Object[] cur = items.next();
                    if (a.get("as") instanceof String as) scope.set(as, cur[0]);
                    if (a.get("index") instanceof String idx) scope.set(idx, cur[1]);
                    // chosen columns of the current row straight into their own variables
                    if (a.get("columns_to") instanceof Map<?, ?> cols && cur[0] instanceof Map<?, ?> row)
                        for (Map.Entry<?, ?> e : cols.entrySet()) {
                            String var = Expressions.nameOf(String.valueOf(e.getValue()));
                            if (var.isEmpty()) continue;
                            if (!row.containsKey(e.getKey())) throw new OoaException("LOOP.NO_COLUMN", "The current row has no column '" + e.getKey() + "'", "Columns: " + row.keySet() + ".");
                            scope.set(var, row.get(e.getKey()));
                        }
                    i++;
                    loopItems.push(cur[0] == null ? NO_ITEM : cur[0]);
                    try { execSteps(list(step, "children"), false); }
                    catch (ContinueSignal c) { if (c.label != null && !c.label.equals(label)) throw c; }
                    catch (BreakSignal b) { if (b.label != null && !b.label.equals(label)) throw b; break; }
                    finally { loopItems.poll(); }
                }
            } finally {
                if (release != null) try { release.close(); } catch (Exception ignored) { }
            }
        }

        /** End of one trigger's events in a trigger loop. */
        static final Object TRIGGER_ENDED = new Object();

        /**
         * core/loop with iterator "triggers": every handler's trigger (a toolkit loop type such as ooa.triggerloop/file_arrives)
         * is watched at once; each event runs the steps of its handler, in the order the events came (events that come while
         * steps run wait their turn). The loop ends when every trigger has ended (its max_events or max_seconds), on Exit loop,
         * at max_iterations (LOOP.LIMIT) or when the run is stopped. A trigger's error ends the loop with that error.
         */
        @SuppressWarnings("unchecked")
        void triggerLoop(Map<String, Object> step, Map<String, Object> a, String sid, String label, long limit) {
            List<Map<String, Object>> hs = new ArrayList<>();
            for (Map<String, Object> h : Steps.handlers(step)) if (!Boolean.TRUE.equals(h.get("disabled"))) hs.add(h);
            if (hs.isEmpty()) throw new OoaException("LOOP.NO_TRIGGERS", "The trigger loop has no handlers", "Add a handler with the event it waits for (a new file, a key press, a new e-mail...).");
            BlockingQueue<Object[]> events = new LinkedBlockingQueue<>(1000);
            AtomicBoolean done = new AtomicBoolean();
            List<Thread> pumps = new ArrayList<>();
            List<AutoCloseable> releases = new ArrayList<>();
            try {
                for (int k = 0; k < hs.size(); k++) {
                    Map<String, Object> h = hs.get(k);
                    String trig = h.get("trigger") instanceof String t ? t.strip() : "";
                    if (!trig.contains("/")) throw new OoaException("LOOP.NO_TRIGGERS", "Handler " + (k + 1) + " of the trigger loop has no trigger", "Choose the event the handler waits for.");
                    String pid = trig.substring(0, trig.indexOf('/')), iid = trig.substring(trig.indexOf('/') + 1);
                    PackageRegistry.LoadedPackage pkg = registry.resolve(pid, (String) requires.get(pid));
                    ActionSpec spec = pkg.spec("iterator", iid);
                    if (spec == null) throw new OoaException("FLOW.UNKNOWN_ITERATOR", "Unknown trigger '" + trig + "'", "Update the runner; the agent uses a trigger this runner does not know.");
                    Object res = invoke(pkg, spec, prepareArgs(spec, (Map<String, Object>) resolve(h.getOrDefault("args", Map.of()))), ctx(sid));
                    Iterator<Object> src = ((Iterable<Object>) res).iterator();
                    if (src instanceof AutoCloseable c) releases.add(c);
                    int idx = k;
                    pumps.add(Thread.ofVirtual().name("ooa-trigger-" + runId + "-" + k).start(() -> {
                        try {
                            while (!done.get() && src.hasNext()) events.put(new Object[]{idx, src.next()});
                            if (!done.get()) events.put(new Object[]{idx, TRIGGER_ENDED});
                        } catch (InterruptedException ie) { /* the loop ended */ }
                        catch (RuntimeException e) {
                            if (!done.get()) events.offer(new Object[]{idx, e instanceof OoaException ? e
                                    : new OoaException("TRIGGER.FAILED", "Trigger '" + trig + "' failed: " + e, "Check the trigger's settings, then run the agent again.")});
                        }
                    }));
                }
                int ended = 0;
                long n = 0;
                while (ended < hs.size()) {
                    check();
                    Object[] ev;
                    try { ev = events.poll(100, TimeUnit.MILLISECONDS); }
                    catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw new OoaException("RUN.CANCELLED", "Run thread interrupted", "The run was stopped before this step finished. Run the agent again when it should go on."); }
                    if (ev == null) continue;
                    if (ev[1] == TRIGGER_ENDED) { ended++; continue; }
                    if (ev[1] instanceof OoaException e) throw e;
                    if (n >= limit) throw new OoaException("LOOP.LIMIT", "Loop exceeded " + limit + " iterations", "Check the loop condition or raise max_iterations.");
                    Map<String, Object> h = hs.get((Integer) ev[0]);
                    Object item = ev[1];
                    String as = h.get("as") instanceof String s && !s.isBlank() ? s.strip() : a.get("as") instanceof String s2 ? s2 : null;
                    if (as != null) scope.set(Expressions.nameOf(as).isEmpty() ? as : Expressions.nameOf(as), item);
                    if (a.get("index") instanceof String idxVar) scope.set(idxVar, BigDecimal.valueOf(n));
                    n++;
                    log("info", "Trigger loop: " + handlerName(h, (Integer) ev[0]) + " fired", sid);
                    loopItems.push(item == null ? NO_ITEM : item);
                    try { execSteps(list(h, "children"), false); }
                    catch (ContinueSignal c) { if (c.label != null && !c.label.equals(label)) throw c; }
                    catch (BreakSignal b) { if (b.label != null && !b.label.equals(label)) throw b; break; }
                    finally { loopItems.poll(); }
                }
            } finally {
                done.set(true);
                pumps.forEach(Thread::interrupt);
                for (AutoCloseable c : releases) try { c.close(); } catch (Exception ignored) { }
            }
        }

        long stepOf(Map<String, Object> a) {
            Long every = optLong(a.get("step"), "step");
            if (every == null) return 1;
            if (every < 1) throw new OoaException("LOOP.BAD_RANGE", "step must be 1 or more for this iterator, got " + every, "Use 1 to visit every item, 2 for every second item.");
            return every;
        }

        /** Toolkit iterators can be endless (trigger loops), so the range is applied while reading. */
        Iterator<Object[]> lazyRange(Iterator<Object> src, long lo, Long to, long every) {
            return new Iterator<Object[]>() {
                long pos = -1; Object[] pending; boolean done;
                void advance() {
                    while (!done && pending == null) {
                        if (to != null && pos >= to) { done = true; return; }
                        if (!src.hasNext()) { done = true; return; }
                        Object x = src.next();
                        pos++;
                        if (pos < lo || (pos - lo) % every != 0) continue;
                        pending = new Object[]{x, BigDecimal.valueOf(pos)};
                    }
                }
                public boolean hasNext() { advance(); return pending != null; }
                public Object[] next() { advance(); Object[] r = pending; pending = null; return r; }
            };
        }

        private List<Map<String, Object>> walked;

        /** The error as a Catch variable: code, message, suggestedFix, stepId, plus the failing step's action and its line (1-based position in the agent). */
        @SuppressWarnings("unchecked")
        Map<String, Object> errorInfo(OoaException e) {
            Map<String, Object> m = new LinkedHashMap<>(e.toMap());
            // the main steps then the error handler's, numbered on as OneAgentStudio shows them; subflows are numbered apart
            if (walked == null) {
                walked = Steps.walk(flow.get("steps") instanceof List<?> l ? (List<Object>) l : List.of());
                walked.addAll(Steps.walk(Steps.onErrorSteps(flow)));
            }
            Object line = null, action = null;
            for (int i = 0; i < walked.size(); i++)
                if (String.valueOf(walked.get(i).get("id")).equals(e.stepId())) { line = BigDecimal.valueOf(i + 1); action = walked.get(i).get("action"); break; }
            String inSub = null;
            if (line == null)   // a step of a subflow: its line within the subflow, as OneAgentStudio numbers it
                for (var sub : Steps.subflows(flow).entrySet()) {
                    List<Map<String, Object>> w = Steps.walk(sub.getValue());
                    for (int i = 0; i < w.size() && line == null; i++)
                        if (String.valueOf(w.get(i).get("id")).equals(e.stepId())) { line = BigDecimal.valueOf(i + 1); action = w.get(i).get("action"); inSub = sub.getKey(); }
                    if (line != null) break;
                }
            m.put("line", line);
            m.put("action", action);
            if (inSub != null) m.put("subflow", inSub);
            return m;
        }

        /** Screenshot for a Catch block; never fails the Catch. Returns the file path, or null when no picture could be taken. */
        String screenshot(Object option, String stepId) {
            if (Boolean.FALSE.equals(services.get("error_screenshots"))) { log("info", "Error screenshots are switched off in One CommandCenter's Settings", stepId); return null; }
            Object v = resolve(option);
            String name = v instanceof String s && !s.isBlank() && !s.equalsIgnoreCase("true") ? s
                    : "screenshots/" + runId + "_" + stepId + "_" + System.currentTimeMillis() + ".png";
            Path target = workDir.resolve(name).toAbsolutePath();
            try {
                if (target.getParent() != null) java.nio.file.Files.createDirectories(target.getParent());
                if (services.get("screen_capture") instanceof ScreenCapture sc) sc.capture(target);
                else if (!java.awt.GraphicsEnvironment.isHeadless()) {
                    java.awt.Rectangle all = new java.awt.Rectangle(java.awt.Toolkit.getDefaultToolkit().getScreenSize());
                    javax.imageio.ImageIO.write(new java.awt.Robot().createScreenCapture(all), "png", target.toFile());
                } else { log("warning", "No screen to capture for the error screenshot", stepId); return null; }
                return target.toString();
            } catch (Exception | LinkageError ex) {
                log("warning", "Could not take the error screenshot: " + ex.getMessage(), stepId);
                return null;
            }
        }

        /**
         * The agent's error handler (flow "onError"): runs once when an error escapes every Try block of the main steps,
         * while browsers, files and windows are still open. Returns true when the run is to end as succeeded ("then":
         * "succeed"); false ends it failed with the original error. Stop and cancel never reach it; an error inside the
         * handler is logged and the run fails with the original error (the handler never handles its own errors).
         */
        boolean handleError(OoaException e) {
            Map<String, Object> h = Steps.onError(flow);
            if (h == null || "RUN.CANCELLED".equals(e.code()) || RunSuspension.CODE.equals(e.code())) return false;
            String sid = e.stepId();
            boolean succeed = "succeed".equals(h.get("then"));
            // a run that went over its time limit gets a short extra time for its handler
            if ("RUN.TIMEOUT".equals(e.code()) || System.nanoTime() > deadlineNanos) deadlineNanos = System.nanoTime() + HANDLER_GRACE_NANOS;
            emit("error_handler.started", sid, data("code", e.code(), "message", e.getMessage(), "then", succeed ? "succeed" : "fail"));
            log("info", "Running the agent's error handler for " + e.code(), sid);
            long t0 = System.nanoTime();
            String outcome = "done";
            try {
                Map<String, Object> err = errorInfo(e);
                err.put("stack", frame(Map.of("id", sid == null ? "" : sid)).stack());
                if (h.get("screenshot") != null && !Boolean.FALSE.equals(h.get("screenshot"))) err.put("screenshot", screenshot(h.get("screenshot"), sid == null ? "run" : sid));
                if (h.get("as") instanceof String as && !as.isBlank()) scope.set(as, err);
                // as a Catch (usage review item 20): the message and the line number in variables of their own
                if (h.get("message_to") instanceof String mt && !mt.isBlank()) scope.set(mt, e.getMessage());
                if (h.get("line_to") instanceof String lt && !lt.isBlank()) scope.set(lt, err.get("line"));
                execSteps(Steps.onErrorSteps(flow), false);
            } catch (StopSignal stop) {
                log("info", "A Stop step ended the error handler", sid);
            } catch (OoaException x) {
                if ("RUN.CANCELLED".equals(x.code())) { emitHandlerFinished(sid, "stopped", t0); throw x; }
                log("error", "The error handler failed with " + x.code() + ": " + x.getMessage() + "; the run fails with the original error " + e.code(), x.stepId());
                outcome = "failed"; succeed = false;
            } catch (BreakSignal | ContinueSignal | GotoSignal | ExitSubflowSignal x) {
                log("error", "The error handler used " + (x instanceof GotoSignal ? "Go to with a label outside its steps"
                        : x instanceof ExitSubflowSignal ? "Exit subflow outside a subflow" : "break/continue outside a loop")
                        + "; the run fails with the original error " + e.code(), sid);
                outcome = "failed"; succeed = false;
            }
            emitHandlerFinished(sid, outcome, t0);
            if (succeed) log("warning", "The error handler handled " + e.code() + " (" + e.getMessage() + "); the run ends as succeeded", sid);
            return succeed;
        }

        void emitHandlerFinished(String sid, String outcome, long t0) {
            emit("error_handler.finished", sid, data("status", outcome, "durationMs", (System.nanoTime() - t0) / 1_000_000));
        }

        @SuppressWarnings("unchecked")
        void tryBlock(Map<String, Object> step) {
            String sid = String.valueOf(step.get("id"));
            boolean suspending = false;
            try {
                execSteps(list(step, "children"), false);
            } catch (OoaException e) {
                if ("RUN.CANCELLED".equals(e.code())) throw e;
                // suspended in the Try part (G36): neither Catch nor Finally runs now; the resumed run enters the Try again
                if (RunSuspension.CODE.equals(e.code())) { suspending = true; throw e; }
                boolean handled = false;
                for (Object o : list(step, "catch")) {
                    Map<String, Object> c = (Map<String, Object>) o;
                    List<Object> codes = c.get("codes") instanceof List<?> l ? (List<Object>) l : List.of();
                    boolean match = ErrorCodes.anyMatches(codes, e.code());   // exact, PREFIX.* or a kind such as NOT_FOUND
                    if (match) {
                        Map<String, Object> err = errorInfo(e);
                        if (c.get("screenshot") != null && !Boolean.FALSE.equals(c.get("screenshot"))) err.put("screenshot", screenshot(c.get("screenshot"), e.stepId() == null ? sid : e.stepId()));
                        if (c.get("as") instanceof String as) scope.set(as, err);
                        if (c.get("message_to") instanceof String mt) scope.set(mt, e.getMessage());
                        if (c.get("line_to") instanceof String lt) scope.set(lt, err.get("line"));
                        log("info", "Caught " + e.code(), sid);
                        List<Object> body = c.get("children") instanceof List<?> l ? (List<Object>) l : List.of();
                        // continueOnError: every step of the Catch runs even when one fails (execList also handles Go to in it)
                        if (Boolean.TRUE.equals(c.get("continueOnError"))) execList(body, true, true);
                        else execSteps(body, false);
                        handled = true;
                        if (Boolean.TRUE.equals(c.get("rethrow"))) throw e;
                        break;
                    }
                }
                if (!handled) throw e;
            } finally {
                if (!suspending && !list(step, "finally").isEmpty()) execSteps(list(step, "finally"), false);
            }
        }

        /**
         * core/interrupt_scope (Watch for interruptions): runs its steps while its handlers are watched, before each toolkit
         * step, while the agent waits (Delay, Wait for condition, a check that keeps checking) and before UI toolkits act. A
         * handler whose condition is true runs its steps, then the others are checked; nothing is watched while a handler
         * runs. With retry_failed_step, a toolkit step that failed runs once more when a handler then dealt with something.
         */
        void interruptScope(Map<String, Object> step, Map<String, Object> a, String sid) {
            List<Map<String, Object>> hs = new ArrayList<>();
            for (Map<String, Object> h : Steps.handlers(step)) if (!Boolean.TRUE.equals(h.get("disabled"))) hs.add(h);
            Object ev = resolve(a.get("check_every_seconds"));
            double every = ev == null || "".equals(ev) ? 0.5 : Math.max(0.1, Values.toNumber(ev).doubleValue());
            InterruptScope s = new InterruptScope(sid, hs, new java.util.concurrent.atomic.AtomicIntegerArray(hs.size()), every, flag(a, "retry_failed_step", false));
            sessions.putIfAbsent(INTERRUPT_CHECK_SESSION + ":" + runId, (java.util.function.Supplier<List<String>>) () -> watchInterrupts(null, false));
            Watch w = watch.get();
            w.scopes.addLast(s);
            if (hs.isEmpty()) log("warning", "Watch for interruptions has no handlers: nothing is watched", sid);
            try { execSteps(list(step, "children"), false); }
            finally {
                w.scopes.removeLastOccurrence(s);
                int total = 0;
                for (int i = 0; i < hs.size(); i++) total += s.fired().get(i);
                if (total > 0) log("info", "Watch for interruptions: handlers responded " + total + " time(s)", sid);
            }
        }

        /** The name a handler is known by in the log: its name, or its position. */
        String handlerName(Map<String, Object> h, int i) {
            return h.get("name") instanceof String n && !n.isBlank() ? n.strip() : "handler " + (i + 1);
        }

        /**
         * Checks the handlers of the scopes this thread is in (the innermost scope first, each scope's handlers in order) and
         * runs the steps of each whose condition is true. Returns the names of the handlers that responded. `sid` is the step
         * about to run (null while waiting); with `due`, only when check_every_seconds has passed since the last check.
         */
        List<String> watchInterrupts(String sid, boolean due) {
            Watch w = watch.get();
            if (!w.active()) return List.of();
            long now = System.nanoTime();
            if (due) {
                double every = Double.MAX_VALUE;
                for (InterruptScope s : w.scopes) every = Math.min(every, s.every());
                if (now - w.lastCheck < (long) (every * 1e9)) return List.of();
            }
            List<String> done = new ArrayList<>();
            w.handling++;
            try {
                Iterator<InterruptScope> it = w.scopes.descendingIterator();
                while (it.hasNext()) {
                    InterruptScope s = it.next();
                    for (int i = 0; i < s.handlers().size(); i++) {
                        Map<String, Object> h = s.handlers().get(i);
                        Object maxRaw = resolve(h.get("max_times"));
                        int max = maxRaw == null || "".equals(maxRaw) ? 0 : Values.toNumber(maxRaw).intValue();
                        if (max > 0 && s.fired().get(i) >= max) continue;
                        String name = handlerName(h, i);
                        boolean hit;
                        try { hit = condition(h.get("when"), s.stepId()); }
                        catch (OoaException e) {
                            if ("RUN.CANCELLED".equals(e.code()) || "RUN.TIMEOUT".equals(e.code())) throw e;
                            log("warning", "Interruption '" + name + "' could not be checked: " + e.getMessage(), s.stepId());
                            continue;
                        }
                        if (!hit) continue;
                        s.fired().incrementAndGet(i);
                        done.add(name);
                        emit("interrupt.handled", s.stepId(), data("handler", name, "beforeStep", sid, "times", s.fired().get(i)));
                        log("info", "Interruption '" + name + "' found" + (sid == null ? " while waiting" : " before step " + sid) + ": running its steps", s.stepId());
                        try { execSteps(list(h, "children"), false); }
                        catch (GotoSignal g) {
                            throw new OoaException("FLOW.BAD_GOTO", "Go to label '" + g.label + "' would leave the steps of interruption handler '" + name + "'",
                                    "Go to can only jump to a label inside the same handler.");
                        }
                    }
                }
            } finally {
                w.handling--;
                w.lastCheck = System.nanoTime();
            }
            return done;
        }

        /** After a toolkit step failed: true when a scope around it retries failed steps and a handler then dealt with something. */
        boolean retryAfterInterrupt(String sid, OoaException err) {
            Watch w = watch.get();
            if (!w.active() || w.scopes.stream().noneMatch(InterruptScope::retry)) return false;
            List<String> handled = watchInterrupts(sid, false);
            if (handled.isEmpty()) return false;
            log("warning", "Step " + sid + " failed with " + err.code() + " while an interruption was showing (" + String.join(", ", handled) + "); running it again", sid);
            return true;
        }

        @SuppressWarnings("unchecked")
        void parallel(Map<String, Object> step, Map<String, Object> a) {
            int n = Values.toNumber(resolve(a.getOrDefault("max_concurrency", BigDecimal.valueOf(4)))).intValue();
            List<Map<String, Object>> branches = new ArrayList<>();
            for (Object o : list(step, "children")) if (!Boolean.TRUE.equals(((Map<String, Object>) o).get("disabled"))) branches.add((Map<String, Object>) o);
            Semaphore permits = new Semaphore(Math.max(1, n));
            List<OoaException> errors = new CopyOnWriteArrayList<>();
            List<StopSignal> stops = new CopyOnWriteArrayList<>();
            List<ExitSubflowSignal> exits = new CopyOnWriteArrayList<>();
            try (ExecutorService ex = Executors.newVirtualThreadPerTaskExecutor()) {
                for (Map<String, Object> b : branches) ex.submit(() -> {
                    try { permits.acquire(); execStep(b, false); }
                    catch (OoaException e) { errors.add(e); }
                    catch (StopSignal s) { stops.add(s); }
                    catch (GotoSignal g) {
                        errors.add(new OoaException("FLOW.BAD_GOTO", "Go to label '" + g.label + "' cannot leave a Parallel branch",
                                "Jump only to labels inside the same branch.").atStep(String.valueOf(b.get("id"))));
                    }
                    catch (ExitSubflowSignal x) { exits.add(x); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    finally { permits.release(); }
                });
            }
            if (!errors.isEmpty()) throw errors.get(0);
            if (!stops.isEmpty()) throw stops.get(0);
            if (!exits.isEmpty()) throw exits.get(0);   // Exit subflow in a branch: the subflow ends once every branch is done
        }

        @SuppressWarnings("unchecked")
        void runChild(Map<String, Object> step, Map<String, Object> a) {
            if (depth + 1 > MAX_CHILD_DEPTH) throw new OoaException("CHILD.DEPTH", "Child agent nesting is too deep",
                    "Keep child agent chains under " + MAX_CHILD_DEPTH + " levels; check for recursion.");
            AutomationRepository repo = (AutomationRepository) services.get("repository");
            if (repo == null) throw new OoaException("SERVICE.UNAVAILABLE", "No agent repository available for child agents", "Run the agent from One CommandCenter or Studio, which give child agents a repository.");
            Map<String, Object> args = (Map<String, Object>) resolve(a);
            String automation = Values.text(args.get("automation"));
            Object version = args.get("version") == null || "".equals(args.get("version")) ? "production" : args.get("version");
            String mode = args.get("repeat_mode") == null || "".equals(args.get("repeat_mode")) ? "times" : Values.text(args.get("repeat_mode")).strip();
            if (!List.of("times", "for_duration", "until_stopped").contains(mode))
                throw new OoaException("CHILD.BAD_REPEAT", "Unknown repeat_mode '" + mode + "'", "Use times, for_duration or until_stopped.");
            int repeat = !mode.equals("times") ? Integer.MAX_VALUE : args.get("repeat") == null || "".equals(args.get("repeat")) ? 1 : Values.toNumber(args.get("repeat")).intValue();
            if (repeat < 1) throw new OoaException("CHILD.BAD_REPEAT", "repeat must be 1 or more, got " + repeat, "Use 1 to run the child once.");
            long repeatEnd = Long.MAX_VALUE;
            if (mode.equals("for_duration")) {
                Object fs = args.get("repeat_for_seconds");
                if (fs == null || "".equals(fs)) throw new OoaException("CHILD.BAD_REPEAT", "repeat_for_seconds is needed to repeat for a length of time", "Give the number of seconds to keep running the child.");
                double secs = Values.toNumber(fs).doubleValue();
                if (secs < 0) throw new OoaException("CHILD.BAD_REPEAT", "repeat_for_seconds cannot be negative", "Use 0 or more seconds.");
                repeatEnd = System.nanoTime() + (long) (secs * 1e9);
            }
            boolean numbered = repeat > 1;
            double repeatDelay = args.get("repeat_delay_seconds") == null ? 0 : Values.toNumber(args.get("repeat_delay_seconds")).doubleValue();
            boolean failOnError = args.get("fail_on_error") == null || Boolean.TRUE.equals(Values.coerce(args.get("fail_on_error"), "Boolean", "fail_on_error"));
            boolean same = args.get("same_session") != null && Boolean.TRUE.equals(Values.coerce(args.get("same_session"), "Boolean", "same_session"));
            Double timeout = args.get("timeout_seconds") == null || "".equals(args.get("timeout_seconds")) ? null : Values.toNumber(args.get("timeout_seconds")).doubleValue();
            if (timeout != null && timeout <= 0) throw new OoaException("CHILD.BAD_TIMEOUT", "timeout_seconds must be more than 0", "Leave it empty for no limit.");
            Map<String, Object> childInputs = args.get("inputs") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            Map<String, Object> outputs = Map.of(), error = new LinkedHashMap<>();
            String status = "success";
            int runs = 0;
            for (int r = 0; r < repeat; r++) {
                // for a length of time: a new run starts only while time is left (the first always runs); until stopped: Stop ends it
                if (r > 0 && System.nanoTime() >= repeatEnd) break;
                if (r > 0) check();
                if (r > 0 && repeatDelay > 0) sleep(repeatDelay);
                Map<String, Object> childFlow = repo.get(automation, version);
                Run child = new Run(childFlow, runId + "." + step.get("id") + (numbered ? "." + (r + 1) : ""), cancel, timeout, depth + 1);
                child.pause = pause;
                child.debugger = debugger;
                child.stepDelayMs = stepDelayMs;
                child.highlightTargets = highlightTargets;
                child.parent = this;
                child.parentStep = String.valueOf(step.get("id"));
                child.maxJumps = maxJumps;
                if (same) { child.sessions = sessions; child.borrowedSessions = true; }
                else if (sessions.get(ActionContext.SHARED_SESSIONS) instanceof Set<?> shared) {
                    // sessions opened with "agents this one runs may use it": lent to the child, which leaves them open
                    for (Object n : shared) if (n instanceof String name && sessions.get(name) != null) { child.sessions.put(name, sessions.get(name)); child.lent.add(name); }
                    child.sessions.put(ActionContext.SHARED_SESSIONS, shared);
                }
                RunResult res = child.executeAsChild(childInputs, deadlineNanos, secrets);
                runs++;
                stepsExecuted.addAndGet(res.stepsExecuted());
                if ("stopped".equals(res.status())) throw new OoaException("RUN.CANCELLED", "Child run was stopped", "The run was stopped before this step finished. Run the agent again when it should go on.");
                outputs = res.outputs();
                if (!res.ok()) {
                    Map<String, Object> err = res.error() == null ? Map.of() : res.error();
                    String code = String.valueOf(err.getOrDefault("code", "CHILD.FAILED"));
                    String msg = "Child agent '" + automation + "' failed: " + err.get("message");
                    if ("RUN.TIMEOUT".equals(code) && timeout != null) { code = "CHILD.TIMEOUT"; msg = "Child agent '" + automation + "' did not finish within " + Values.text(BigDecimal.valueOf(timeout)) + " s"; }
                    if (failOnError) throw new OoaException(code, msg, (String) err.get("suggestedFix"), false,
                            Map.of("childRunId", res.runId(), "childStepId", String.valueOf(err.get("stepId"))));
                    status = "failed";
                    error = new LinkedHashMap<>();
                    error.put("code", code); error.put("message", msg); error.put("stepId", err.get("stepId")); error.put("childRunId", res.runId());
                    log("warning", msg + " (carrying on: fail_on_error is off)", String.valueOf(step.get("id")));
                }
            }
            if (args.get("output_map") instanceof Map<?, ?> om) {
                for (var e : ((Map<String, Object>) om).entrySet()) {
                    if (!outputs.containsKey(e.getKey())) {
                        if ("failed".equals(status)) continue;
                        throw new OoaException("CHILD.OUTPUT_MISSING", "Child agent '" + automation + "' has no output '" + e.getKey() + "'",
                                "Outputs: " + String.join(", ", outputs.keySet()) + ".");
                    }
                    Object v = outputs.get(e.getKey());
                    Object stored = scope.set(Values.text(e.getValue()), Values.toJsonable(v) == v ? v : normalise(v));
                    emit("variable.set", String.valueOf(step.get("id")), data("name", Values.text(e.getValue()), "value", repr(Values.text(e.getValue()), stored)));
                }
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("outputs", outputs);
            result.put("status", status);
            result.put("error", error);
            result.put("runs", BigDecimal.valueOf(runs));
            storeOutputs(step, result);
        }

        /** A child agent started by a package action (for example an interrupt handler) rather than by a run_bot step. */
        Map<String, Object> childAgent(String automation, Map<String, Object> inputs) {
            if (depth + 1 > MAX_CHILD_DEPTH) throw new OoaException("CHILD.DEPTH", "Child agent nesting is too deep",
                    "Keep child agent chains under " + MAX_CHILD_DEPTH + " levels; check for recursion.");
            AutomationRepository repo = (AutomationRepository) services.get("repository");
            Run child = new Run(repo.get(automation, "production"), runId + ".handler-" + UUID.randomUUID().toString().substring(0, 8), cancel, null, depth + 1);
            child.pause = pause;
            child.debugger = debugger;
            child.stepDelayMs = stepDelayMs;
            child.highlightTargets = highlightTargets;
            child.parent = this;
            child.parentStep = "interrupt";
            RunResult res = child.executeAsChild(inputs == null ? Map.of() : inputs, deadlineNanos, secrets);
            stepsExecuted.addAndGet(res.stepsExecuted());
            if ("stopped".equals(res.status())) throw new OoaException("RUN.CANCELLED", "Child run was stopped", "The run was stopped before this step finished. Run the agent again when it should go on.");
            if (!res.ok()) {
                Map<String, Object> err = res.error() == null ? Map.of() : res.error();
                throw new OoaException(String.valueOf(err.getOrDefault("code", "CHILD.FAILED")), "Child agent '" + automation + "' failed: " + err.get("message"),
                        (String) err.get("suggestedFix"));
            }
            return res.outputs();
        }

        RunResult executeAsChild(Map<String, Object> inputs, long parentDeadline, List<String> parentSecrets) {
            secrets.addAll(parentSecrets);
            deadlineNanos = Math.min(deadlineNanos, parentDeadline);  // a child agent cannot outlive the run that started it
            RunResult res = execute(inputs, true);
            // the child's secrets and private values stay masked in the parent (a private output it hands back, say)
            for (String sec : secrets) if (!parentSecrets.contains(sec)) parentSecrets.add(sec);
            return res;
        }

        // ----- leaf actions -----
        /** Platform services plus this run's read-only variable view. */
        private Map<String, Object> stepServices;

        /** Items of the loops around the running step, innermost first (offered to commands as the current item). */
        final Deque<Object> loopItems = new java.util.concurrent.ConcurrentLinkedDeque<>();
        static final Object NO_ITEM = new Object();

        Map<String, Object> stepServices() {
            if (stepServices == null) {
                Map<String, Object> m = new HashMap<>(services);
                m.putIfAbsent(FlowVariables.SERVICE, new FlowVariables() {
                    public Map<String, String> declared() { synchronized (scope) { return new LinkedHashMap<>(scope.types); } }
                    public Object value(String name) { synchronized (scope) { return scope.values.get(name); } }
                });
                m.putIfAbsent(RunSuspension.SERVICE, suspension());
                // coded agents (G70): a toolkit command the code calls runs as part of the calling step
                m.putIfAbsent("action_invoker", (java.util.function.Function<Map<String, Object>, Object>) this::invokeForCode);
                // an interrupt rule's condition (Add interrupt rule, when_condition) is worked out as If's condition is
                m.putIfAbsent(CONDITION_SERVICE, (java.util.function.Function<Object, Object>) c -> condition(c, "interrupt"));
                m.putIfAbsent(ITEM_SOURCE_SERVICE, (java.util.function.Function<Map<String, Object>, Object>) this::readItems);
                // the item of the innermost loop around the step: "the current email" for steps that leave their id empty
                m.putIfAbsent(ActionContext.LOOP_ITEM_SERVICE, (java.util.function.Supplier<Object>) () -> { Object o = loopItems.peek(); return o == NO_ITEM ? null : o; });
                // the agent's name: dialogs use it as their window title when the step gives none
                m.putIfAbsent(ActionContext.AGENT_NAME_SERVICE, String.valueOf(flow.getOrDefault("name", "")));
                if (highlightTargets) m.put(ActionContext.HIGHLIGHT_TARGETS_SERVICE, Boolean.TRUE);
                // Phase 4.7: events a command adds to the run (guardrail), under its step
                m.putIfAbsent(ActionContext.RUN_EVENTS_SERVICE, (ActionContext.RunEvents) (type, sid, d) -> { if (ActionContext.COMMAND_EVENTS.contains(type)) emit(type, sid, new LinkedHashMap<>(d)); });
                stepServices = java.util.Collections.unmodifiableMap(m);
            }
            return stepServices;
        }

        /**
         * A toolkit command called by a coded agent's code (G70): {action: "toolkit/command", inputs, step}. It is checked
         * and run as a step's command is (inputs, vault references, the agent's toolkit versions), and logged under the
         * calling step.
         */
        @SuppressWarnings("unchecked")
        Object invokeForCode(Map<String, Object> req) {
            String action = String.valueOf(req.get("action"));
            int slash = action.lastIndexOf('/');
            if (slash <= 0) throw new OoaException("CODE.BAD_CALL", "Name the command as toolkit/command, such as ooa.excel/read_range", "Write the command as toolkit/command, for example ooa.excel/read_range.");
            String pid = action.substring(0, slash), aid = action.substring(slash + 1);
            PackageRegistry.LoadedPackage pkg = registry.resolve(pid, (String) requires.get(pid));
            ActionSpec spec = pkg.spec("action", aid);
            if (spec == null) throw new OoaException("FLOW.UNKNOWN_ACTION", pid + "@" + pkg.version() + " has no action '" + aid + "'", "Install the toolkit version the agent was built with, or update the step to the installed version.");
            registry.recordUsage(pid, pkg.version(), String.valueOf(flow.getOrDefault("id", "?")));
            String sid = String.valueOf(req.getOrDefault("step", "code"));
            Map<String, Object> args = prepareArgs(spec, req.get("inputs") instanceof Map<?, ?> in ? (Map<String, Object>) in : Map.of());
            emit("log", sid, logData("info", "The code calls " + action));
            return invoke(pkg, spec, args, ctx(sid));
        }

        /**
         * The items of a loop type, or the list output of a command, read once (the trigger loop's new items): checked and
         * run as a step's are (inputs, a saved connection with its vault credentials, the agent's toolkit versions).
         */
        @SuppressWarnings("unchecked")
        Object readItems(Map<String, Object> req) {
            String source = String.valueOf(req.get("source")).strip();
            int slash = source.lastIndexOf('/');
            if (slash <= 0) throw new OoaException("TRIGGER.NO_SOURCE", "Name the source as toolkit/loop type or toolkit/command", "For example ooa.email/emails.");
            String pid = source.substring(0, slash), id = source.substring(slash + 1);
            PackageRegistry.LoadedPackage pkg = registry.resolve(pid, (String) requires.get(pid));
            ActionSpec spec = pkg.spec("iterator", id);
            boolean command = spec == null;
            if (command) spec = pkg.spec("action", id);
            if (spec == null) throw new OoaException("TRIGGER.NO_SOURCE", pid + "@" + pkg.version() + " has no loop type or command '" + id + "'", "Choose a loop type or a command that gives a list.");
            String sid = String.valueOf(req.getOrDefault("step", "trigger"));
            Map<String, Object> raw = spec.currentArgs(req.get("inputs") instanceof Map<?, ?> in ? new LinkedHashMap<>((Map<String, Object>) in) : new LinkedHashMap<>());
            if (req.get("connection") instanceof String cn && !cn.isBlank()) raw = withConnection(cn.strip(), pid, spec, raw);
            Object res = invoke(pkg, spec, prepareArgs(spec, raw), ctx(sid));
            List<Object> out = new ArrayList<>();
            if (!command) {
                Iterator<Object> it = ((Iterable<Object>) res).iterator();
                try { while (it.hasNext() && out.size() < MAX_SOURCE_ITEMS) out.add(it.next()); }
                finally { if (it instanceof AutoCloseable c) try { c.close(); } catch (Exception ignored) { } }
                return out;
            }
            Map<String, Object> result = res instanceof Map<?, ?> r ? (Map<String, Object>) r : Map.of();
            String name = req.get("list_output") instanceof String lo && !lo.isBlank() ? lo.strip() : null;
            if (name == null) for (ActionSpec.OutputSpec o : spec.outputs()) if (o.type() == OoaType.LIST) { name = o.name(); break; }
            if (name == null || !(result.get(name) instanceof List<?> l))
                throw new OoaException("TRIGGER.NO_LIST", source + " gives no list" + (name == null ? "" : " in output '" + name + "'"),
                        "Name the output that holds the list in list_output.");
            for (Object o : l) { if (out.size() >= MAX_SOURCE_ITEMS) break; out.add(o); }
            return out;
        }

        /** Suspend and resume for this run (G36): where it may stop, what it saves, and the answer when it comes back. */
        RunSuspension suspension() {
            return new RunSuspension() {
                @SuppressWarnings("unchecked")
                public Map<String, Object> prepare(String stepId) {
                    if (depth > 0) refuse("in a child agent", "Suspend in the agent that One CommandCenter runs, after the Run agent step.");
                    if (currentSubflow() != null) refuse("in a subflow", "Suspend in the agent's main steps; a resumed run cannot return to the step that called the subflow.");
                    List<String> path = pathTo((List<Object>) flow.get("steps"), stepId);
                    if (path == null) refuse("in the error handler or a subflow", "Suspend in the agent's main steps.");
                    Map<String, Map<String, Object>> byId = new HashMap<>();
                    for (Map<String, Object> s : Steps.walkFlow(flow)) byId.putIfAbsent(String.valueOf(s.get("id")), s);
                    for (int i = 0; i < path.size() - 1; i++) {
                        Map<String, Object> block = byId.getOrDefault(path.get(i), Map.of());
                        String act = String.valueOf(block.get("action"));
                        if (!RESUMABLE_BLOCKS.contains(act))
                            refuse("inside " + act + " [" + path.get(i) + "]", act.equals("core/loop")
                                    ? "A resumed run cannot continue a loop where it stopped: put the steps after the wait in their own agent run per item (a work queue), or suspend before or after the loop."
                                    : "Suspend outside the block.");
                        String next = path.get(i + 1);
                        if (act.equals("core/try") && list(block, "children").stream().noneMatch(o -> o instanceof Map<?, ?> m && next.equals(String.valueOf(m.get("id")))))
                            refuse("in the Catch or Finally of Try [" + path.get(i) + "]", "Suspend in the Try part, or after the Try.");
                    }
                    List<String> open = new ArrayList<>();
                    for (var e : sessions.entrySet()) if (e.getValue() instanceof AutoCloseable) open.add(e.getKey());
                    if (!open.isEmpty()) {
                        Collections.sort(open);
                        throw new OoaException("LONGRUN.SESSION_OPEN", "These sessions are open and cannot be carried to the resumed run: " + String.join(", ", open),
                                "Close them (Close browser, Close workbook, Close file...) before the wait, and open them again after it.");
                    }
                    Map<String, Object> values = snapshot();
                    List<String> leftOut = new ArrayList<>();
                    synchronized (scope) {
                        for (var t : scope.types.entrySet()) {
                            if (NOT_CARRIED.contains(t.getValue()) && scope.values.get(t.getKey()) != null) leftOut.add(t.getKey());
                            if (NOT_CARRIED.contains(t.getValue())) values.remove(t.getKey());
                        }
                    }
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("values", values);
                    out.put("left_out", leftOut);
                    return out;
                }

                public Map<String, Object> resumed(String stepId) {
                    if (depth > 0 || resumeAnswer == null || stepId == null || !stepId.equals(startAt)) return null;
                    return resumeGiven.compareAndSet(false, true) ? resumeAnswer : null;
                }

                void refuse(String where, String fix) {
                    throw new OoaException("LONGRUN.CANNOT_SUSPEND", "The run cannot be suspended " + where + ": it could not be resumed at the right place", fix);
                }
            };
        }

        ActionContext ctx(String stepId) {
            Map<String, Object> svc = stepServices();
            // Phase 4 G-b: an agent the step runs as a tool (AI agent tools) is a tool run of this run and step, with its own run id
            if (stepId != null && svc.get("bot_invoker") instanceof BotInvoker host) {
                svc = new HashMap<>(svc);
                svc.put("bot_invoker", toolInvoker(host, stepId));
            }
            return new ActionContext(runId, stepId, tenantId, workDir, sessions, svc, cancel, () -> List.copyOf(secrets),
                    (lvl, msg) -> emit("log", stepId, logData(lvl, msg))).onHealed(by -> { if (stepId != null) healedSteps.put(stepId, by); });
        }

        /** The host's bot invoker for one step: each agent it runs gets the run id <run>.<step>.tool-N and knows this run and step. */
        BotInvoker toolInvoker(BotInvoker host, String stepId) {
            return new BotInvoker() {
                public RunResult invoke(String automationId, Map<String, Object> inputs) {
                    return host.invoke(automationId, inputs, new SubRun(runId + "." + stepId + ".tool-" + toolRuns.incrementAndGet(), runId, stepId));
                }
                public RunResult invoke(String automationId, Map<String, Object> inputs, SubRun sub) { return host.invoke(automationId, inputs, sub); }
            };
        }

        /** Phase 3.7: steps whose element a fallback locator found (self-healing), with the strategy; reported once the step ends. */
        final Map<String, String> healedSteps = new java.util.concurrent.ConcurrentHashMap<>();

        /** RU-022: steps whose retry policy does nothing, already said in the run log (once per step, not per loop pass). */
        final Set<String> retryWarned = java.util.concurrent.ConcurrentHashMap.newKeySet();

        /** Emits step.healed {by} when the step healed (before its step.finished or step.failed); older servers ignore it. */
        void reportHealed(String sid) {
            String by = healedSteps.remove(sid);
            if (by != null) emit("step.healed", sid, data("by", by));
        }

        /** Key under which prepareArgs hands the files chosen by name rules to invoke (never an input name). */
        static final String SELECTED_FILES = "\u0000selectedFiles";

        /** The folder of a name-rule selection, relative to the work folder and confined to it like any path. */
        Path ruleFolder(String folder) {
            Path p = Path.of(folder);
            Path r = p.isAbsolute() ? p : workDir.resolve(p);
            if (Boolean.TRUE.equals(services.get("confine_paths")) && !r.toAbsolutePath().normalize().startsWith(workDir.toAbsolutePath().normalize()))
                throw new ActionException("FILE.OUTSIDE_WORKSPACE", "This run may only use files in its own workspace, not " + folder, "Use a folder relative to the workspace.");
            return r;
        }

        Map<String, Object> prepareArgs(ActionSpec spec, Map<String, Object> raw) {
            raw = spec.currentArgs(raw);
            Map<String, Object> out = new LinkedHashMap<>();
            Map<String, List<Path>> selected = new LinkedHashMap<>();
            for (ActionSpec.InputSpec in : spec.inputs()) {
                Object v = raw == null ? null : raw.get(in.name());
                // A required Text that the step fills from a value which turns out missing (a null field, an empty cell) is
                // empty text, exactly as an empty text written in the step is: Trim of nothing is nothing, not an error.
                if (v == null && in.type() == OoaType.STRING && in.required() && in.defaultValue() == null && raw != null && raw.containsKey(in.name()))
                    v = "";
                if (in.type() == OoaType.CREDENTIAL) v = credentialArg(in.name(), v);
                else if (in.acceptsCredential() && v instanceof Map<?, ?> cm && cm.containsKey("$credential")) {
                    // a Text input that may come from the vault (host, user, connection string): read just in time, masked
                    Object sec = credentialArg(in.name(), v);
                    v = sec instanceof SecureString ss ? ss.reveal() : sec;
                }
                else if (v != null) refuseVaultReference(in.name(), v, 0);
                // an element of a shared object repository (G42) is read from its file just before the step runs
                if ("object".equals(in.name()) && ObjectRepositories.isReference(v)) v = ObjectRepositories.resolve(workDir, v);
                // a File input given as name rules ({"$files": ...}): every match goes to the command, the first is its value
                if (in.type() == OoaType.FILE && com.oneofficeautomation.sdk.FileSelection.isSelection(v)) {
                    com.oneofficeautomation.sdk.FileSelection sel = com.oneofficeautomation.sdk.FileSelection.parse(v);
                    List<Path> found = sel.resolve(this::ruleFolder);
                    selected.put(in.name(), found);
                    if (found.isEmpty() && in.required())
                        throw new ActionException("FILE.NO_MATCH", "No file matches: " + sel.describe(),
                                "Check the folder and the rules (the field's Name rule mode), or wait for the file first with Wait for file.");
                    v = found.isEmpty() ? null : found.get(0).toString();
                }
                if (v != null) {
                    if (in.type() == OoaType.FILE && v instanceof com.oneofficeautomation.sdk.ImageValue img && PICTURE_INPUTS.contains(in.name())) v = pictureFile(img);
                    if (in.type() != OoaType.ANY && in.type() != OoaType.CREDENTIAL && !(v instanceof SecureString)) {
                        try { v = Values.coerce(v, in.type().flowName(), in.name(), workDir); }
                        catch (OoaException e) {
                            // name the step's input, not a variable: "Input 'values' expects Dictionary, got List"
                            if ("VAR.INVALID".equals(e.code()))   // "Input 'decimals': Cannot convert String value "two" to Number"
                                throw new OoaException(e.code(), "Input '" + in.name() + "': " + e.getMessage(), e.suggestedFix(), false, null);
                            if (!"VAR.TYPE_MISMATCH".equals(e.code())) throw e;
                            throw new OoaException(e.code(), e.getMessage().replaceFirst("^Variable '", "Input '"),
                                    "Give " + in.name() + " a " + in.type().flowName() + (in.description().isEmpty() ? "." : ": " + in.description()), false, null);
                        }
                    }
                    if (!in.pattern().isEmpty() && v instanceof String s && !java.util.regex.Pattern.compile(in.pattern()).matcher(s).find())
                        throw new ActionException("ACTION.INPUT_INVALID", "Input '" + in.name() + "' value '" + s + "' does not match " + in.pattern(), in.description());
                    out.put(in.name(), v);
                } else if (in.defaultValue() != null) {
                    out.put(in.name(), in.defaultValue());
                } else if (in.required()) {
                    throw new ActionException("ACTION.INPUT_MISSING", "Input '" + in.name() + "' has no value"
                            + (raw != null && raw.containsKey(in.name()) ? ": what it refers to is empty or missing" : ""), in.description());
                }
            }
            if (!selected.isEmpty()) out.put(SELECTED_FILES, selected);
            return out;
        }

        /**
         * A Credential field of a step: a vault reference {"$credential": "locker/credential/attribute"} written in the step
         * is fetched from the vault just in time (as for run inputs and connections) and masked in logs; a Credential
         * variable is passed as it is. Plain text is passed on (Office passwords accept it; connectors refuse it) but masked
         * in logs. Any other dictionary or list is refused, so a reference can never be used as the secret itself.
         */
        Object credentialArg(String name, Object v) {
            if (v == null || v instanceof SecureString) return v;
            if (v instanceof String s && s.isEmpty()) return null;
            if (v instanceof Map<?, ?> m && m.containsKey("$credential")) {
                Object ref = m.get("$credential");
                if (m.size() != 1 || !(ref instanceof String r) || r.isBlank())
                    throw new ActionException("VAULT.BAD_REF", "Input '" + name + "' has a malformed vault reference",
                            "Write it as {\"$credential\": \"locker/credential/attribute\"}.");
                checkVaultRef(name, v);
                CredentialVault vault = (CredentialVault) services.get("vault");
                if (vault == null) throw new OoaException("VAULT.UNAVAILABLE", "No vault is configured, so the credential for input '" + name + "' cannot be read",
                        "Run the agent where a vault is set up (One CommandCenter, or OOA_SECRET_... variables for local runs).");
                SecureString sec = vault.getSecret(r.strip(), principal);
                secrets.add(sec.reveal()); secureValues.add(sec);
                return sec;
            }
            if (v instanceof Map<?, ?> || v instanceof List<?>)
                throw new ActionException("VAR.SECURE_REQUIRED", "Input '" + name + "' needs a Credential, got " + Values.typeName(v),
                        "Give a vault reference {\"$credential\": \"locker/credential/attribute\"} or a Credential variable.");
            String plain = Values.text(v);
            if (plain.length() >= 4) secrets.add(plain);
            return v;
        }

        /** The one vault naming rule (RU-028, RU-060), checked before the vault is asked, with the same words everywhere. */
        void checkVaultRef(String name, Object v) {
            if (v instanceof Map<?, ?> m && m.get("$credential") instanceof String r) {
                String why = com.oneofficeautomation.sdk.VaultNames.problem(r, 3, 3);
                if (why != null) throw new ActionException("VAULT.BAD_REF", "'" + name + "': " + why, com.oneofficeautomation.sdk.VaultNames.fix());
            }
        }

        /** A vault reference is only resolved in Credential fields; anywhere else it would be sent as text, so it is refused. */
        void refuseVaultReference(String name, Object v, int depth) {
            if (depth > 6 || v == null) return;
            if (v instanceof Map<?, ?> m) {
                if (m.containsKey("$credential"))
                    throw new ActionException("VAULT.REFERENCE_NOT_ALLOWED", "Input '" + name + "' is not a Credential field, so the vault reference in it would be sent as plain text",
                            "Use the command's Credential field for the secret (for example password, bearer_token or access_token).");
                for (Object x : m.values()) refuseVaultReference(name, x, depth + 1);
            } else if (v instanceof List<?> l) for (Object x : l) refuseVaultReference(name, x, depth + 1);
        }

        Object invoke(PackageRegistry.LoadedPackage pkg, ActionSpec spec, Map<String, Object> args, ActionContext ctx) {
            Parameter[] ps = spec.method().getParameters();
            Object[] call = new Object[ps.length];
            if (args.get(SELECTED_FILES) instanceof Map<?, ?> sel) ctx.withSelectedFiles((Map<String, List<Path>>) sel);
            call[0] = ctx;
            for (int i = 1; i < ps.length; i++) {
                ActionSpec.InputSpec in = spec.inputs().get(i - 1);
                call[i] = JavaArgs.convert(args.get(in.name()), ps[i].getType(), in.name());
            }
            try {
                return spec.method().invoke(pkg.instance(), call);
            } catch (InvocationTargetException e) {
                Throwable t = e.getCause();
                if (t instanceof OoaException oe) throw oe;
                // error batch E8: a plain IllegalArgumentException with a message is a wrong input (an Excel sheet name, a hotkey)
                if (t instanceof IllegalArgumentException && t.getMessage() != null && !t.getMessage().isBlank())
                    throw new ActionException("ACTION.INPUT_INVALID", t.getMessage(), "Correct the step's input the message names, then run the step again.");
                throw new ActionException("ACTION.UNEXPECTED", pkg.id() + "/" + spec.id() + " raised " + t.getClass().getSimpleName() + ": " + t.getMessage(),
                        "Run the step again; if it keeps happening, report it to the toolkit's publisher with the run id.");
            } catch (IllegalAccessException e) {
                throw new ActionException("ACTION.UNEXPECTED", "Cannot call " + pkg.id() + "/" + spec.id() + ": " + e.getMessage(), "Update the toolkit; if it keeps happening, report it with the run log.");
            } catch (Error e) {
                if (e instanceof VirtualMachineError) throw e;
                // the native executable knows every toolkit's commands but runs only the built-in toolkits
                throw new ActionException("ACTION.NOT_IN_THIS_PROGRAM", pkg.id() + "/" + spec.id() + " cannot run in this program: " + e.getMessage(),
                        "Run the automation with the full install (bin\\ooa.bat run) or on a runner.");
            }
        }

        Object callWithTimeout(Callable<Object> fn, double timeoutSeconds) {
            ExecutorService ex = worker.get();
            if (ex == null) {
                ex = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "ooa-action-" + runId); t.setDaemon(true); return t; });
                worker.set(ex);
                workers.add(ex);
            }
            long start = System.nanoTime();
            long stepEnd = start + (long) Math.min(timeoutSeconds * 1e9, Long.MAX_VALUE / 4.0);
            if (deadlineNanos != Long.MAX_VALUE && start >= deadlineNanos)
                throw new OoaException("RUN.TIMEOUT", "Run exceeded its maximum duration", "Raise the run time limit (Settings > Runner machines > Stop a run after), or split the agent.");
            // the step's Watch for interruptions goes with it, so a UI toolkit's check on the worker sees the same scopes
            Watch caller = watch.get().copy();
            String inside = enclosing.get();   // and the step it is in, as the worker thread was made for an earlier step
            Future<Object> f = ex.submit(() -> { watch.set(caller); enclosing.set(inside); try { return fn.call(); } finally { watch.remove(); enclosing.remove(); } });
            try {
                // the step's own timeout, the run's time limit and Stop all end a running step (a long Databricks wait used to
                // run far past the run limit, and Stop waited for the step to finish)
                while (true) {
                    long now = System.nanoTime(), end = Math.min(stepEnd, deadlineNanos);
                    if (now >= end) throw new TimeoutException();
                    try { return f.get(Math.min(TimeUnit.NANOSECONDS.toMillis(end - now) + 1, 200), TimeUnit.MILLISECONDS); }
                    catch (TimeoutException slice) {
                        if (cancel.get()) {
                            f.cancel(true); ex.shutdownNow(); worker.remove();
                            throw new OoaException("RUN.CANCELLED", "Run was stopped from One CommandCenter while a step was running", "Nothing to fix: someone stopped the run in One CommandCenter.");
                        }
                    }
                }
            } catch (TimeoutException e) {
                f.cancel(true);
                ex.shutdownNow();
                worker.remove();
                if (System.nanoTime() >= deadlineNanos && deadlineNanos < stepEnd)
                    throw new OoaException("RUN.TIMEOUT", "Run exceeded its maximum duration while a step was running; the step was stopped",
                            "Raise the run time limit (Settings > Runner machines > Stop a run after), or split the agent.");
                throw new OoaException("STEP.TIMEOUT", "Action did not finish within " + timeoutSeconds + " s",
                        "Raise timeoutSeconds on the step or check the target application.", true, null);
            } catch (ExecutionException e) {
                if (e.getCause() instanceof OoaException oe) throw oe;
                if (e.getCause() instanceof RuntimeException re) throw re;
                throw new IllegalStateException(e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new OoaException("RUN.CANCELLED", "Run thread interrupted", "The run was stopped before this step finished. Run the agent again when it should go on.");
            }
        }

        @SuppressWarnings("unchecked")
        void execLeaf(Map<String, Object> step, String pid, String aid) {
            String sid = String.valueOf(step.get("id"));
            PackageRegistry.LoadedPackage pkg = registry.resolve(pid, (String) requires.get(pid));
            ActionSpec spec = pkg.spec("action", aid);
            if (spec == null) throw new OoaException("FLOW.UNKNOWN_ACTION", pid + "@" + pkg.version() + " has no action '" + aid + "'", "Install the toolkit version the agent was built with, or update the step to the installed version.");
            registry.recordUsage(pid, pkg.version(), String.valueOf(flow.getOrDefault("id", "?")));
            Map<String, Object> eh = (Map<String, Object>) flow.getOrDefault("errorHandling", Map.of());
            Map<String, Object> policy = step.get("retry") instanceof Map<?, ?> m ? (Map<String, Object>) m
                    : eh.get("retry") instanceof Map<?, ?> m2 ? (Map<String, Object>) m2 : Map.of();
            int maxRetry = Values.toNumber(policy.getOrDefault("max", BigDecimal.ZERO)).intValue();
            double timeout = step.get("timeoutSeconds") != null ? Values.toNumber(step.get("timeoutSeconds")).doubleValue() : spec.timeoutSeconds();
            int attempt = 0;
            Object result;
            boolean againAfterInterrupt = false;
            watchInterrupts(sid, false);   // Watch for interruptions: a pop-up showing now is dealt with before the step acts
            while (true) {
                OoaException err;
                try {
                    Map<String, Object> raw = spec.currentArgs((Map<String, Object>) resolve(
                            FormulaInputs.asExpressions(pid + "/" + aid, (Map<String, Object>) step.getOrDefault("args", Map.of()))));
                    String cn = step.get("connection") instanceof String s && !s.isBlank() ? s.strip() : connectedAs(pid);
                    if (cn != null) raw = withConnection(cn, pid, spec, raw);
                    Map<String, Object> args = prepareArgs(spec, raw);
                    ActionContext c = ctx(sid);
                    result = callWithTimeout(() -> invoke(pkg, spec, args, c), timeout);
                    break;
                } catch (OoaException e) {
                    if ("RUN.CANCELLED".equals(e.code()) || RunSuspension.CODE.equals(e.code())) throw e;
                    err = e;
                } catch (RuntimeException e) {
                    err = new ActionException("ACTION.UNEXPECTED", pid + "/" + aid + " raised " + e.getClass().getSimpleName() + ": " + e.getMessage(),
                            "Report this to the toolkit publisher with the run id.");
                }
                if (!againAfterInterrupt && retryAfterInterrupt(sid, err)) { againAfterInterrupt = true; continue; }
                if (!retries(policy, attempt, maxRetry, err)) throw err;
                attempt++;
                waitBeforeRetry(policy, attempt, sid, err);
            }
            storeOutputs(step, result instanceof Map<?, ?> r ? (Map<String, Object>) r : Map.of());
        }

        /** Whether a step's retry policy runs it again after this error: within max, for the codes it names (or a retryable error). */
        @SuppressWarnings("unchecked")
        boolean retries(Map<String, Object> policy, int attempt, int maxRetry, OoaException err) {
            List<Object> codes = policy.get("codes") instanceof List<?> l ? (List<Object>) l : null;
            return attempt < maxRetry && (codes != null ? !codes.isEmpty() && ErrorCodes.anyMatches(codes, err.code()) : err.retryable());
        }

        void waitBeforeRetry(Map<String, Object> policy, int attempt, String sid, OoaException err) {
            double delay = Values.toNumber(policy.getOrDefault("delayMs", BigDecimal.valueOf(500))).doubleValue() / 1000;
            if ("exponential".equals(policy.get("backoff"))) delay *= Math.pow(2, attempt - 1);
            emit("step.retry", sid, data("attempt", attempt, "code", err.code(), "delayMs", (long) (delay * 1000)));
            sleep(delay);
        }

        /**
         * RU-022: Run subflow and Run agent steps follow their own retry policy, as toolkit steps do: the subflow or the
         * child agent runs again when it fails with a code the policy names. (The agent-wide policy stays for toolkit
         * steps, whose failures it was written for.)
         */
        @SuppressWarnings("unchecked")
        void withStepRetry(Map<String, Object> step, String sid, Runnable body) {
            Map<String, Object> policy = step.get("retry") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            int maxRetry = Values.toNumber(policy.getOrDefault("max", BigDecimal.ZERO)).intValue();
            for (int attempt = 0; ; ) {
                try { body.run(); return; }
                catch (OoaException err) {
                    if ("RUN.CANCELLED".equals(err.code()) || RunSuspension.CODE.equals(err.code()) || !retries(policy, attempt, maxRetry, err)) throw err;
                    attempt++;
                    waitBeforeRetry(policy, attempt, sid, err);
                }
            }
        }

        @SuppressWarnings("unchecked")
        void storeOutputs(Map<String, Object> step, Map<String, Object> result) {
            Map<String, Object> out = step.get("out") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            for (var e : out.entrySet()) {
                if (!result.containsKey(e.getKey()))
                    throw new ActionException("ACTION.OUTPUT_MISSING", "Action did not return output '" + e.getKey() + "'", "Update the toolkit; it did not return an output it declares.");
                Object v = result.get(e.getKey());
                if (v instanceof SecureString s) { secrets.add(s.reveal()); secureValues.add(s); }
                Object stored;
                try { stored = scope.set(String.valueOf(e.getValue()), Values.toJsonable(v) == v ? v : normalise(v)); }
                catch (OoaException te) {
                    // RU-043: say which output went where, and what it is (a Table, not a Dictionary)
                    if (!"VAR.TYPE_MISMATCH".equals(te.code())) throw te;
                    throw new OoaException(te.code(), "Output '" + e.getKey() + "' is a " + Values.typeName(v) + ", which variable '" + e.getValue() + "' cannot hold: " + te.getMessage(),
                            "Store it in a variable of type " + Values.typeName(v) + ", or change the type of '" + e.getValue() + "'.", false, null);
                }
                emit("variable.set", String.valueOf(step.get("id")), data("name", e.getValue(), "value", repr(String.valueOf(e.getValue()), stored)));
            }
        }

        /** An Image given to a picture field (which takes a file): written once to a temporary PNG, deleted when the run ends. */
        String pictureFile(com.oneofficeautomation.sdk.ImageValue img) {
            try {
                Path p = java.nio.file.Files.createTempFile("ooa-image-", ".png");
                tempFiles.add(p);
                java.nio.file.Files.write(p, img.bytes());
                return p.toString();
            } catch (java.io.IOException e) {
                throw new OoaException("ACTION.INPUT_INVALID", "Cannot hand the Image to the command as a file: " + e.getMessage(), "Check that the runner's temporary folder may be written.");
            }
        }

        /** Package results may use int/long/double; the runtime model uses BigDecimal. SecureString is kept. */
        Object normalise(Object v) {
            if (v instanceof SecureString || v instanceof java.time.LocalDateTime || v instanceof java.time.LocalTime || v instanceof java.time.Duration
                    || v instanceof com.oneofficeautomation.sdk.ImageValue || v instanceof com.oneofficeautomation.sdk.BinaryValue) return v;
            return Values.toJsonable(v);
        }
    }
}
