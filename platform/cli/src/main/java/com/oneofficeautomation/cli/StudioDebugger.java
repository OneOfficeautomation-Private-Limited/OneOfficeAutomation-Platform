package com.oneofficeautomation.cli;

import com.oneofficeautomation.runner.Runner;
import com.oneofficeautomation.runner.expr.Expressions;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * OneAgentStudio's debugger: stops before steps that have a breakpoint, or after a step command (step into, over, out),
 * and holds the run until the developer continues. While stopped, the call stack and variables can be read and
 * variables changed. Breakpoints are step ids and apply in child agents too. "Run to here" (Phase 1.6) is a one-time
 * breakpoint on a step of the agent being run (not its child agents): it is removed when the run stops there, and it
 * goes with the run when the run ends first.
 * <p>
 * Phase 2.5: a breakpoint may be a plain step id or {step, enabled, condition, hitCount, log}. A condition is worked out
 * with the run's real values and stops only when true (an error in it stops, saying why); hitCount stops on that hit
 * only (counted among the hits whose condition held); a log message makes it a logpoint, which writes to the run log and
 * does not stop; a switched-off one is kept but skipped.
 * <p>
 * Phase 2.7: with break on failure, a failed step stops the run (reason "step failed", with the error) before Catch or
 * "continue on error" deals with it; Continue or a step command then lets that normal handling go on.
 */
final class StudioDebugger implements Runner.Debugger {
    enum Mode { RUN, STEP_INTO, STEP_OVER, STEP_OUT }

    private final Object lock = new Object();
    private final AtomicBoolean cancel;
    /** One breakpoint and its options (Phase 2.5). */
    record Breakpoint(String step, boolean enabled, String condition, int hitCount, String log) {
        /** A step id, or a map {step, enabled, condition, hitCount, log}; null when it names no step. */
        static Breakpoint of(Object o) {
            if (o instanceof Map<?, ?> m) {
                Object step = m.get("step");
                if (step == null || String.valueOf(step).isBlank()) return null;
                return new Breakpoint(String.valueOf(step), !Boolean.FALSE.equals(m.get("enabled")), text(m.get("condition")),
                        m.get("hitCount") instanceof Number n ? Math.max(0, n.intValue()) : 0, text(m.get("log")));
            }
            return o == null || String.valueOf(o).isBlank() ? null : new Breakpoint(String.valueOf(o), true, null, 0, null);
        }
        private static String text(Object v) { return v == null || String.valueOf(v).isBlank() ? null : String.valueOf(v); }
    }

    private final Map<String, Breakpoint> breakpoints = new HashMap<>();
    /** Hits per breakpoint step (where its condition held), for hit counts; kept when the breakpoints change. */
    private final Map<String, Integer> hits = new HashMap<>();
    private Mode mode;
    private int targetLevel;
    private Runner.Frame stopped;
    private String reason;
    private String runTo;
    private boolean breakOnFailure;
    /** The error of the failed step the run is stopped at (break on failure), else null. */
    private Map<String, Object> error;

    StudioDebugger(Collection<?> breakpoints, boolean stopAtStart, AtomicBoolean cancel) {
        breakpoints(breakpoints);
        this.mode = stopAtStart ? Mode.STEP_INTO : Mode.RUN;
        this.cancel = cancel;
    }

    /** Run to here: stop once before this step of the agent being run; null or blank for none. */
    StudioDebugger runTo(String stepId) { synchronized (lock) { runTo = stepId == null || stepId.isBlank() ? null : stepId; } return this; }

    /** Break on failure (Phase 2.7): stop when a step fails, before its error is handled. */
    StudioDebugger breakOnFailure(boolean on) { synchronized (lock) { breakOnFailure = on; } return this; }

    /** The one-time Run to here step still waiting, or null once it was reached. */
    String runTo() { synchronized (lock) { return runTo; } }

    @Override public void beforeStep(Runner.Frame frame) {
        synchronized (lock) {
            String why = hit(breakpoints.get(frame.stepId()), frame);
            boolean bp = why != null;
            boolean here = runTo != null && frame.depth() == 0 && runTo.equals(frame.stepId());
            if (here) runTo = null;   // one time only
            boolean stop = bp || here || switch (mode) {
                case STEP_INTO -> true;
                case STEP_OVER -> frame.level() <= targetLevel;
                case STEP_OUT -> frame.level() < targetLevel;
                case RUN -> false;
            };
            if (!stop) return;
            hold(frame, bp ? why : here ? "run to here" : "step", null);
        }
    }

    @Override public void stepFailed(Runner.Frame frame, Map<String, Object> err) {
        synchronized (lock) {
            if (!breakOnFailure) return;
            hold(frame, "step failed: " + err.getOrDefault("code", "?") + " " + err.getOrDefault("message", ""), err);
        }
    }

    /** Stops the run at the frame (called holding the lock) until a command, release or cancel. */
    private void hold(Runner.Frame frame, String why, Map<String, Object> err) {
        stopped = frame;
        reason = why;
        error = err;
        lock.notifyAll();
        while (stopped == frame && !cancel.get()) {
            try { lock.wait(200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new OoaException("RUN.CANCELLED", "Run thread interrupted", "The run was stopped before this step finished. Run the agent again when it should go on."); }
        }
        error = null;
    }

    /** continue, stepInto, stepOver or stepOut. */
    void command(String cmd) {
        synchronized (lock) {
            if (stopped == null) throw new OoaException("DEBUG.NOT_STOPPED", "The run is not stopped at a step", "Wait until the run stops at a breakpoint or step, then try again.");
            int level = stopped.level();
            switch (cmd) {
                case "continue" -> mode = Mode.RUN;
                case "stepInto" -> mode = Mode.STEP_INTO;
                case "stepOver" -> { mode = Mode.STEP_OVER; targetLevel = level; }
                case "stepOut" -> { mode = Mode.STEP_OUT; targetLevel = level; }
                default -> throw new OoaException("DEBUG.BAD_COMMAND", "Unknown debug command '" + cmd + "'", "Use continue, stepInto, stepOver or stepOut.");
            }
            stopped = null;
            lock.notifyAll();
        }
    }

    /**
     * Whether a breakpoint stops the run here: null when not (none, switched off, its condition false, not yet its hit,
     * or a logpoint, which writes its message instead); otherwise the reason to show.
     */
    private String hit(Breakpoint bp, Runner.Frame frame) {
        if (bp == null || !bp.enabled()) return null;
        if (bp.condition() != null) {
            try { if (!Expressions.truthy(Expressions.evaluate(Expressions.plain(bp.condition()), frame::lookup))) return null; }
            catch (OoaException e) { return "breakpoint condition failed: " + e.getMessage(); }
        }
        int n = hits.merge(bp.step(), 1, Integer::sum);
        if (bp.hitCount() > 0 && n != bp.hitCount()) return null;
        if (bp.log() != null) { frame.log(bp.log()); return null; }
        return "breakpoint";
    }

    /** Replaces the breakpoints: step ids, or maps with options (Phase 2.5). */
    void breakpoints(Collection<?> list) {
        synchronized (lock) {
            breakpoints.clear();
            for (Object o : list) { Breakpoint b = Breakpoint.of(o); if (b != null) breakpoints.put(b.step(), b); }
        }
    }

    void setVariable(String name, Object value) {
        synchronized (lock) {
            if (stopped == null) throw new OoaException("DEBUG.NOT_STOPPED", "Variables can be changed only while the run is stopped at a step", "Pause the run at a step first, then change the variable.");
            stopped.setVariable(name, value);
        }
    }

    /**
     * Phase 2.6: works out expressions at the pause with the run's values, read-only and masked as Debug values are.
     * Each result is {expression, value} or {expression, error: {code, message}}.
     */
    List<Map<String, Object>> evaluate(List<String> expressions) {
        synchronized (lock) {
            if (stopped == null) throw new OoaException("DEBUG.NOT_STOPPED", "Expressions can be evaluated only while the run is stopped at a step", "Pause the run at a step first.");
            List<Map<String, Object>> out = new ArrayList<>();
            for (String e : expressions) {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("expression", e);
                try { r.put("value", stopped.evaluate(e)); }
                catch (OoaException x) { r.put("error", Map.of("code", x.code(), "message", String.valueOf(x.getMessage()))); }
                out.add(r);
            }
            return out;
        }
    }

    /** Null while running; otherwise where the run is stopped, why, the call stack and the variables. */
    Map<String, Object> state() {
        synchronized (lock) {
            if (stopped == null) return null;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("stepId", stopped.stepId());
            m.put("action", stopped.action());
            m.put("automation", stopped.automation());
            m.put("depth", stopped.depth());
            m.put("reason", reason);
            if (error != null) m.put("error", error);
            m.put("stack", stopped.stack());
            m.put("variables", stopped.variables());
            return m;
        }
    }

    /** Releases a stopped run (used when the run is stopped from OneAgentStudio). */
    void release() { synchronized (lock) { stopped = null; mode = Mode.RUN; lock.notifyAll(); } }
}
