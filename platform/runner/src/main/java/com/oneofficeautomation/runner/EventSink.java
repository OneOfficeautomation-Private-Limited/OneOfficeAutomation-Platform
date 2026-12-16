package com.oneofficeautomation.runner;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Receives run events. Implementations: in-memory, console, JSON lines, Agent gRPC stream. */
public interface EventSink {
    void emit(RunEvent e);

    /**
     * One numbering for every event leaving a job (Phase 4 G-b). Each run numbers its own events from 1, and a child
     * agent or an AI agent's tool run is a run of its own, while One CommandCenter keeps one event per run and number:
     * without this, a child's events whose number was taken were dropped, and so were the parent's later events. The
     * event keeps its own run id, so the sub-run it came from is still known. Numbers and order stay together even when
     * parallel branches emit at once.
     */
    static EventSink oneNumbering(EventSink target) {
        java.util.concurrent.atomic.AtomicLong seq = new java.util.concurrent.atomic.AtomicLong();
        Object lock = new Object();
        return e -> {
            synchronized (lock) { target.emit(new RunEvent(e.runId(), seq.incrementAndGet(), e.type(), e.ts(), e.stepId(), e.data())); }
        };
    }

    final class ListSink implements EventSink {
        private final List<RunEvent> events = Collections.synchronizedList(new ArrayList<>());
        @Override public void emit(RunEvent e) { events.add(e); }
        public List<RunEvent> events() { synchronized (events) { return new ArrayList<>(events); } }
        public List<RunEvent> ofType(String t) { return events().stream().filter(e -> e.type().equals(t)).toList(); }
    }

    final class ConsoleSink implements EventSink {
        private final boolean verbose;
        public ConsoleSink(boolean verbose) { this.verbose = verbose; }
        @Override public void emit(RunEvent e) {
            if (!verbose && (e.type().equals("variable.set") || e.type().equals("step.started"))) return;
            String detail = switch (e.type()) {
                case "step.finished" -> e.data().get("action") + " (" + e.data().get("durationMs") + " ms)";
                case "step.failed" -> e.data().get("code") + ": " + e.data().get("message");
                case "log" -> e.data().get("message") + (e.data().get("fields") instanceof java.util.Map<?, ?> f && !f.isEmpty() ? "  " + Values.safeRepr(f) : "");
                case "run.finished" -> e.data().get("status") + " in " + e.data().get("durationMs") + " ms";
                case "run.started" -> String.valueOf(e.data().get("automation"));
                default -> Values.safeRepr(e.data());
            };
            System.err.println("  " + (e.stepId() != null ? "[" + e.stepId() + "] " : "") + e.type() + "  " + detail);
        }
    }
}
