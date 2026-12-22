package com.oneofficeautomation.controlroom.module;

import java.time.Instant;
import java.util.Comparator;
import java.util.Map;

/**
 * Times read from the database, which come back as ISO text. As text they must not be compared (a whole second has no
 * ".000", so 10:00:00Z sorts after 10:00:00.120Z) nor written back (PostgreSQL refuses text in a time column).
 */
public final class Times {
    private Times() { }

    /** The moment a value stands for, or null when it is empty or no time. */
    public static Instant of(Object v) {
        if (v instanceof Instant i) return i;
        if (v == null) return null;
        try { return Instant.parse(String.valueOf(v).trim()); } catch (java.time.format.DateTimeParseException e) { return null; }
    }

    /** Rows by the time under a key, oldest first; rows without one come first. Rows of the same moment keep their order. */
    public static Comparator<Map<String, Object>> by(String key) {
        return Comparator.comparing(m -> of(m.get(key)), Comparator.nullsFirst(Comparator.naturalOrder()));
    }

    /** The same, newest first. */
    public static Comparator<Map<String, Object>> newest(String key) { return by(key).reversed(); }
}
