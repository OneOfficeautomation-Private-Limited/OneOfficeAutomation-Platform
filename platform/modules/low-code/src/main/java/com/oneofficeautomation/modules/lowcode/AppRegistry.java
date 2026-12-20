package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.sdk.OoaException;

import java.util.*;
import java.util.function.Supplier;

/**
 * What apps are made of (upgrade A24, 20 Dec 2026): the component kinds, field types and button actions, kept in one
 * registry instead of lists fixed in code. The module registers its own at start; code built on this module adds more
 * through {@code ModuleContext.service(AppRegistry.class)}. Each entry has its own switch: the setting
 * {@value #SETTING} lists the entries switched off, as group:key (component:records, field:file, action:delete_record);
 * empty, the default, keeps every entry on. A switched-off entry is refused when an app is saved and when it is used.
 */
public final class AppRegistry {
    public static final String SETTING = "apps_parts_off";

    /** A component kind: its stored kind and its name for people. */
    public record ComponentKind(String kind, String label) {}

    private final Map<String, ComponentKind> components = new LinkedHashMap<>();
    private final Map<String, AppFieldType> fieldTypes = new LinkedHashMap<>();
    private final Map<String, AppAction> actions = new LinkedHashMap<>();
    private final Supplier<Object> off;

    /** off: the setting's current value (read each time, so a change in Settings applies at once). */
    public AppRegistry(Supplier<Object> off) { this.off = off == null ? () -> "" : off; }

    public synchronized void component(String kind, String label) { add(components, kind, new ComponentKind(kind, label), "component"); }
    public synchronized void fieldType(AppFieldType t) { add(fieldTypes, t.type(), t, "field type"); }
    public synchronized void action(AppAction a) { add(actions, a.kind(), a, "action"); }

    private static <T> void add(Map<String, T> m, String key, T v, String what) {
        if (key == null || !key.matches("[a-z][a-z0-9_]{0,39}")) throw new IllegalArgumentException("Not a valid " + what + " key: " + key);
        if (m.putIfAbsent(key, v) != null) throw new IllegalStateException("The " + what + " " + key + " is registered twice");
    }

    /** Whether an entry is switched on (group: component, field, action). */
    public boolean on(String group, String key) {
        String v = off.get() == null ? "" : String.valueOf(off.get());
        for (String s : v.split("[,\\s]+")) if (s.trim().equalsIgnoreCase(group + ":" + key)) return false;
        return true;
    }

    public ComponentKind component(String kind) {
        ComponentKind k = components.get(kind);
        if (k == null || !on("component", kind)) throw new OoaException("CR.BAD_INPUT", "A component is one of " + String.join(", ", kindsOn(components.keySet(), "component")));
        return k;
    }

    public AppFieldType fieldType(String type) {
        AppFieldType t = fieldTypes.get(type);
        if (t == null || !on("field", type)) throw new OoaException("CR.BAD_INPUT", "A field's type is one of " + String.join(", ", kindsOn(fieldTypes.keySet(), "field")));
        return t;
    }

    /** The action of a kind, when it is registered, switched on and available here. */
    public AppAction action(String kind, String button) {
        AppAction a = actions.get(kind);
        if (a == null || !on("action", kind))
            throw new OoaException("CR.BAD_INPUT", "The button " + button + " needs an action: " + String.join(", ", kindsOn(actions.keySet(), "action")));
        if (a.unavailable() != null) throw new OoaException("CR.BAD_INPUT", "The button " + button + " cannot " + a.label().toLowerCase(Locale.ROOT) + ": " + a.unavailable());
        return a;
    }

    private List<String> kindsOn(Collection<String> keys, String group) { return keys.stream().filter(k -> on(group, k)).toList(); }

    /** Everything registered, for the builder: each entry with whether it is on and, when it cannot be used, why. */
    public synchronized Map<String, Object> describe() {
        List<Object> c = new ArrayList<>(), f = new ArrayList<>(), a = new ArrayList<>();
        components.values().forEach(k -> c.add(entry(k.kind(), k.label(), on("component", k.kind()), null)));
        fieldTypes.values().forEach(t -> f.add(entry(t.type(), t.label(), on("field", t.type()), null)));
        actions.values().forEach(x -> a.add(entry(x.kind(), x.label(), on("action", x.kind()), x.unavailable())));
        return Map.of("components", c, "field_types", f, "actions", a);
    }

    private static Map<String, Object> entry(String key, String label, boolean on, String why) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key); m.put("label", label); m.put("on", on);
        if (why != null) m.put("unavailable", why);
        return m;
    }
}
