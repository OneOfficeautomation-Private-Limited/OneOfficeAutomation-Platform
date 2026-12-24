package com.oneofficeautomation.cli;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.ActionCatalog;
import com.oneofficeautomation.sdk.JsonLite;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** F18: command help that the real-user test found unclear (RU-009, 023, 024, 025, 034, 035, 037, 055). */
class CommandHelpTest {
    static final String CATALOG = ActionCatalog.jsonl(FirstPartyPackages.registry().allManifests());

    @SuppressWarnings("unchecked")
    static String entry(String id) {
        for (String l : CATALOG.lines().skip(1).toList()) {
            Map<String, Object> e = (Map<String, Object>) JsonLite.parse(l);
            if (id.equals(e.get("id"))) return l;
        }
        return fail("no catalog entry " + id);
    }

    @Test void helpSaysWhatTheRealUserTestMissed() {
        assertTrue(entry("ooa.terminal/clear_screen").contains("3270 and 5250 sessions only"), "RU-009");
        assertTrue(entry("core/interrupt_scope").contains("a pop-up already showing is dealt with before the step starts"), "RU-023");
        assertTrue(entry("ooa.interrupts/add_rule").contains("read once"), "RU-024");
        assertTrue(entry("ooa.workload/each_item").contains("each item is taken once"), "RU-025");
        assertTrue(entry("ooa.workload/each_item").contains("takes again an item that a system failure put back"), "RU-025: retries still work");
        assertTrue(entry("ooa.file/create_symbolic_link").contains("Create symbolic links"), "RU-034");
        assertTrue(entry("ooa.folder/create_symbolic_link").contains("Create symbolic links"), "RU-034");
        assertTrue(entry("ooa.coded/run_python_agent").contains("path=\\\"a.csv\\\""), "RU-035: the example shows keywords");
        assertTrue(entry("ooa.okta/unlock_user").contains("was_locked"), "RU-037");
        assertTrue(entry("ooa.browser/element_action").contains("a heading row is row 1"), "RU-055");
    }
}
