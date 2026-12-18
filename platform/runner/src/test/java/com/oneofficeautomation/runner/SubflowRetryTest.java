package com.oneofficeautomation.runner;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static com.oneofficeautomation.runner.SubflowsGotoTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** RU-022: a retry policy on Run subflow runs the subflow again; on other built-in steps validate says it does nothing. */
class SubflowRetryTest {
    /** A subflow that fails with PORTAL.UNAVAILABLE until it has run `failures` + 1 times. */
    static Map<String, Object> flaky(int failures, String retry) {
        return flow("[{\"id\":\"c\",\"action\":\"core/run_subflow\",\"args\":{\"subflow\":\"Portal\"}" + retry + "}]",
                "[{\"name\":\"Portal\",\"steps\":[" + inc("p1") + ",{\"id\":\"p2\",\"action\":\"core/if\",\"args\":{\"condition\":\"$n <= " + failures + "\"},"
                + "\"children\":[{\"id\":\"p3\",\"action\":\"core/throw\",\"args\":{\"code\":\"PORTAL.UNAVAILABLE\",\"message\":\"Portal down\"}}]}]}]");
    }

    @Test void runSubflowIsRetriedForTheCodesItsPolicyNames() {
        String policy = ",\"retry\":{\"max\":3,\"codes\":[\"PORTAL.UNAVAILABLE\"],\"delayMs\":1}";
        assertEquals(java.util.List.of(), problems(flaky(2, policy)));
        RunResult r = run(flaky(2, policy));
        assertTrue(r.ok(), String.valueOf(r.error()));
        assertEquals(new BigDecimal("3"), r.outputs().get("n"), "ran three times: two failures, then success");

        RunResult tooMany = run(flaky(5, policy));
        assertFalse(tooMany.ok());
        assertEquals("PORTAL.UNAVAILABLE", tooMany.error().get("code"));
        assertEquals(new BigDecimal("4"), tooMany.outputs().get("n"), "the first run and three retries");

        RunResult otherCode = run(flaky(2, ",\"retry\":{\"max\":3,\"codes\":[\"OTHER.CODE\"],\"delayMs\":1}"));
        assertFalse(otherCode.ok());
        assertEquals(new BigDecimal("1"), otherCode.outputs().get("n"), "a code the policy does not name is not retried");

        RunResult none = run(flaky(1, ""));
        assertFalse(none.ok(), "no policy: no retry, as before");
    }

    @Test void validateSaysWhenRetryDoesNothing() {
        Map<String, Object> f = flow("[{\"id\":\"s\",\"action\":\"core/set\",\"args\":{\"variable\":\"n\",\"value\":1},\"retry\":{\"max\":2}}]", null);
        assertTrue(messages(f).contains("A retry policy does nothing on core/set"), messages(f));
    }
}
