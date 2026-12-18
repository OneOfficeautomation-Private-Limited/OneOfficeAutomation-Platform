package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.sdk.JsonLite;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** RU-059: an agent a Child agent succeeded condition runs goes with the run, as a Run Agent step's child does. */
class ChildAgentConditionsTest {
    @Test @SuppressWarnings("unchecked")
    void conditionsAnywhereInAStepNameTheirAgents() {
        Map<String, Object> flow = (Map<String, Object>) JsonLite.parse("""
            {"kind":"TaskBot","id":"p","name":"p","steps":[
              {"id":"r","action":"core/run_bot","args":{"automation":"RU_01_01"}},
              {"id":"i","action":"core/if","args":{"condition":{"condition":"core/agent_succeeded","args":{"automation":"RU_01_11"}}},
               "elseIf":[{"condition":{"not":{"condition":"core/agent_succeeded","args":{"automation":"RU_01_12"}}},"children":[]}],
               "children":[{"id":"w","action":"core/loop","args":{"iterator":"while","condition":{"all":[{"condition":"core/agent_succeeded","args":{"automation":"RU_01_13"}}]}}}]},
              {"id":"d","action":"core/if","args":{"condition":{"condition":"core/agent_succeeded","args":{"automation":"$dynamic$"}}}}]}""");
        assertEquals(List.of("RU_01_01", "RU_01_11", "RU_01_12", "RU_01_13"), ControlRoom.childBotIds(flow));
    }
}
