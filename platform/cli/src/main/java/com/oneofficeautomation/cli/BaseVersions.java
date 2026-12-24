package com.oneofficeautomation.cli;

import java.io.IOException;
import java.util.Map;

/**
 * Which repository version each private copy was made from (upgrade review, 23 Dec 2026, item 3), kept in
 * .ooa/bases.json: {local: {version, latest}}. "version" is the version in the copy, for Revert edits; "latest" is the
 * newest version there was when the person took it, so a check-in can tell a newer one of somebody else. They differ
 * only after checking out an older version on purpose.
 */
final class BaseVersions {
    record Base(int version, int latest) { }
    interface Store { Map<String, Object> read(); void write(Map<String, Object> all) throws IOException; }

    private final Store store;
    BaseVersions(Store store) { this.store = store; }

    void set(String local, Object version, Object latest) throws IOException {
        if (!(version instanceof Number v)) return;
        Map<String, Object> all = store.read();
        all.put(local, Map.of("version", v.intValue(), "latest", latest instanceof Number l ? l.intValue() : v.intValue()));
        store.write(all);
    }

    /** Null for a copy made before these were kept. */
    Base get(String local) {
        return store.read().get(local) instanceof Map<?, ?> m && m.get("version") instanceof Number v && m.get("latest") instanceof Number l
                ? new Base(v.intValue(), l.intValue()) : null;
    }
}
