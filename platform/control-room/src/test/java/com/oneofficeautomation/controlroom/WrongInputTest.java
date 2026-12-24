package com.oneofficeautomation.controlroom;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Full product test L4-08: values of the wrong kind are refused in plain words, never saved as "null" or answered in the database's words. */
class WrongInputTest {

    @Test void refusesValuesOfTheWrongKindInPlainWords() throws Exception {
        Path data = Files.createTempDirectory("ooa-wrong-input");
        Db db = Db.embedded(data);
        try {
            ControlRoom cr = new ControlRoom(db, data, FirstPartyPackages.registry(), null);
            ControlRoom.User admin = RepositoryLifecycleTest.boot(cr);
            Map<String, Object> noName = new HashMap<>(); noName.put("name", null);
            assertEquals("Queue names have 1 to 120 characters", refusal(() -> cr.platform.saveQueue(admin, null, noName, null)));
            assertEquals("Queue names have 1 to 120 characters", refusal(() -> cr.platform.saveQueue(admin, null, Map.of("name", List.of(1)), null)));
            assertEquals("A list or record was sent where a text or a number belongs", refusal(() -> cr.platform.saveQueue(admin, null, Map.of("name", "q1", "description", Map.of("a", 1)), null)));
            assertTrue(db.query("SELECT id FROM queues").isEmpty(), "nothing was saved");
            cr.platform.saveQueue(admin, null, Map.of("name", "q2", "description", "a\0b"), null);
            assertEquals("ab", db.one("SELECT description FROM queues").get("description"), "the empty character is left out");
            assertEquals("Give the agent whose version gets the label", refusal(() -> cr.setLabel(admin, null, "UAT", 1, null)));
            assertEquals("Type the folder's name", refusal(() -> cr.folders.create(admin, null, "", null)));
        } finally { db.close(); }
    }

    private static String refusal(org.junit.jupiter.api.function.Executable act) { return assertThrows(OoaException.class, act).getMessage(); }
}
