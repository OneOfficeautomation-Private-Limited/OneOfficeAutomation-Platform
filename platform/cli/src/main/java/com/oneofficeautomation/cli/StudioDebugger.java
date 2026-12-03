package com.oneofficeautomation.cli;

import com.oneofficeautomation.runner.Runner;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * OneAgentStudio's debugger: stops before steps that have a breakpoint, or after a step command (step into, over, out),
 * and holds the run until the developer continues. While stopped, the call stack and variables can be read and
 * variables changed. Breakpoints are step ids and apply in child agents too. "Run to here" (Phase 1.6) is a one-time
 * breakpoint on a step of the agent being run (not its child agents): it is removed when the run stops there, and it
 * goes with the run when the run ends first.
 */
final class StudioDebugger implements Runner.Debugger {
    enum Mode { RUN, STEP_INTO, STEP_OVER, STEP_OUT }

    private final Object lock = new Object();
    private final AtomicBoolean cancel;
    private final Set<String> breakpoints = new HashSet<>();
    private Mode mode;
    private int targetLevel;
    private Runner.Frame stopped;
    private String reason;
    private String runTo;

    StudioDebugger(Collection<String> breakpoints, boolean stopAtStart, AtomicBoolean cancel) {
        this.breakpoints.addAll(breakpoints);
        this.mode = stopAtStart ? Mode.STEP_INTO : Mode.RUN;
        this.cancel = cancel;
    }

    /** Run to here: stop once before this step of the agent being run; null or blank for none. */
    StudioDebugger runTo(String stepId) { synchronized (lock) { runTo = stepId == null || stepId.isBlank() ? null : stepId; } return this; }

    /** The one-time Run to here step still waiting, or null once it was reached. */
    String runTo() { synchronized (lock) { return runTo; } }

    @Override public void beforeStep(Runner.Frame frame) {
        synchronized (lock) {
            boolean bp = breakpoints.contains(frame.stepId());
            boolean here = runTo != null && frame.depth() == 0 && runTo.equals(frame.stepId());
            if (here) runTo = null;   // one time only
            boolean stop = bp || here || switch (mode) {
                case STEP_INTO -> true;
                case STEP_OVER -> frame.level() <= targetLevel;
                case STEP_OUT -> frame.level() < targetLevel;
                case RUN -> false;
            };
            if (!stop) return;
            stopped = frame;
            reason = bp ? "breakpoint" : here ? "run to here" : "step";
            lock.notifyAll();
            while (stopped == frame && !cancel.get()) {
                try { lock.wait(200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new OoaException("RUN.CANCELLED", "Run thread interrupted", "The run was stopped before this step finished. Run the agent again when it should go on."); }
            }
        }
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

    void breakpoints(Collection<String> ids) { synchronized (lock) { breakpoints.clear(); breakpoints.addAll(ids); } }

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
            m.put("stack", stopped.stack());
            m.put("variables", stopped.variables());
            return m;
        }
    }

    /** Releases a stopped run (used when the run is stopped from OneAgentStudio). */
    void release() { synchronized (lock) { stopped = null; mode = Mode.RUN; lock.notifyAll(); } }
}
