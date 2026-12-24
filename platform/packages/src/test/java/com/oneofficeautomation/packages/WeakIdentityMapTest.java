package com.oneofficeautomation.packages;

import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;

import static org.junit.jupiter.api.Assertions.*;

class WeakIdentityMapTest {
    record Settings(String model) { }

    private static WeakReference<Settings> addOne(WeakIdentityMap<Settings, String> map) {
        Settings s = new Settings("m");
        map.put(s, "first");
        return new WeakReference<>(s);
    }

    /** Two calls with the same settings: the second keeps its connection when the first call's settings are gone. */
    @Test void anEqualObjectThatGoesAwayTakesNothingWithIt() throws Exception {
        WeakIdentityMap<Settings, String> map = new WeakIdentityMap<>();
        WeakReference<Settings> first = addOne(map);
        Settings second = new Settings("m");
        map.put(second, "second");
        for (int i = 0; i < 100 && first.get() != null; i++) { System.gc(); Thread.sleep(10); }
        assertNull(first.get(), "the first settings are no longer in use");
        assertEquals("second", map.get(second));
        for (int i = 0; i < 100 && map.size() > 1; i++) { map.put(second, "second"); Thread.sleep(10); }
        assertEquals(1, map.size(), "what is no longer in use is dropped");
    }

    @Test void equalObjectsKeepTheirOwnValue() {
        WeakIdentityMap<Settings, String> map = new WeakIdentityMap<>();
        Settings a = new Settings("m"), b = new Settings("m");
        map.put(a, "one"); map.put(b, "two");
        assertEquals("one", map.get(a));
        assertEquals("two", map.get(b));
        assertNull(map.get(new Settings("m")));
        assertNull(map.get(null));
    }
}
