package com.oneofficeautomation.controlroom.module;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TimesTest {
    static Map<String, Object> row(Object at, String what) { Map<String, Object> m = new HashMap<>(); m.put("at", at); m.put("what", what); return m; }
    static List<Object> what(List<Map<String, Object>> rows) { return rows.stream().map(r -> r.get("what")).toList(); }

    @Test void aWholeSecondSortsBeforeTheMillisecondsAfterIt() {
        List<Map<String, Object>> rows = new ArrayList<>(List.of(row("2026-12-22T10:00:00.120Z", "later"), row("2026-12-22T10:00:00Z", "first"), row(null, "none"), row("2026-12-22T10:00:00.120Z", "same")));
        rows.sort(Times.by("at"));
        assertEquals(List.of("none", "first", "later", "same"), what(rows));
        rows.sort(Times.newest("at"));
        assertEquals(List.of("later", "same", "first", "none"), what(rows));
    }

    @Test void readsWhatTheDatabaseGivesAndNothingElse() {
        assertEquals(Instant.parse("2026-12-22T10:00:00Z"), Times.of("2026-12-22T10:00:00Z"));
        assertEquals(Instant.EPOCH, Times.of(Instant.EPOCH));
        assertNull(Times.of(null));
        assertNull(Times.of("yesterday"));
    }
}
