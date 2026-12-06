package com.oneofficeautomation.runner;

import java.util.Map;

/** Runs a published bot by id (used by AI agents to call bots as tools). Provided by Studio, the Bot Agent or One CommandCenter. */
public interface BotInvoker {
    RunResult invoke(String automationId, Map<String, Object> inputs);

    /**
     * Runs the agent as a tool run of a step (Phase 4 G-b): with a run id of its own under the calling run's, and the
     * run and step that started it, so its events are told apart from the run's own and can be placed in the run's
     * trace. The Runner calls this for the steps it runs; a host that cannot give a run its id runs it as before.
     */
    default RunResult invoke(String automationId, Map<String, Object> inputs, SubRun sub) { return invoke(automationId, inputs); }

    /** A tool run's own run id (the calling run's id, the step's id and tool-N), and the run and step that started it. */
    record SubRun(String id, String parentRunId, String parentStep) { }
}
