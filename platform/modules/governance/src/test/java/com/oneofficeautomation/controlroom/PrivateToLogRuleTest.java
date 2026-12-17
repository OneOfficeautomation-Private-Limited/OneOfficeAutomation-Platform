package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.modules.governance.CodeAnalysis;
import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.JsonLite;
import org.junit.jupiter.api.*;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.12: a warning when a Log step writes a private variable. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PrivateToLogRuleTest {
    Db db; ControlRoom cr;
    @BeforeAll void start() throws Exception {
        Path data = Files.createTempDirectory("ooa-privlog");
        db = Db.embedded(data);
        cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
        RepositoryLifecycleTest.boot(cr);
    }
    @AfterAll void stop() { db.close(); }

    @SuppressWarnings("unchecked")
    @Test void logOfAPrivateVariableIsAWarning() {
        CodeAnalysis ca = cr.modules.service(CodeAnalysis.class);
        Map<String, Object> rule = (Map<String, Object>) ((Map<String, Object>) ca.policy().get("rules")).get("private_to_log");
        assertEquals(true, rule.get("enabled"));
        assertEquals("warning", rule.get("severity"));
        Map<String, Object> agent = (Map<String, Object>) JsonLite.parse("""
            {"kind":"TaskBot","id":"p","name":"p","description":"d",
              "variables":[{"name":"pin","type":"String","private":true},{"name":"pin2","type":"String"}],
              "steps":[{"id":"a","action":"core/log","args":{"message":"pin is ${pin}"}},
                {"id":"b","action":"core/log","args":{"message":"other ${pin2}"}},
                {"id":"c","action":"core/set","args":{"variable":"pin2","value":"$pin"}}]}""");
        List<Map<String, Object>> found = ca.check(agent, ca.policy()).stream().filter(v -> "private_to_log".equals(v.get("rule"))).toList();
        assertEquals(1, found.size(), String.valueOf(found));
        assertEquals("a", found.get(0).get("step"));
    }
}
