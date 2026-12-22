package com.oneofficeautomation.packages;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Notes about objects, kept for as long as each object itself is in use. An object is its own key, never an equal one: with
 * a WeakHashMap two equal records share one entry, and that entry goes when the first of them is no longer in use.
 */
final class WeakIdentityMap<K, V> {
    private final Map<Object, V> map = new ConcurrentHashMap<>();
    private final ReferenceQueue<K> gone = new ReferenceQueue<>();

    private static final class Key<K> extends WeakReference<K> {
        private final int hash;
        Key(K k, ReferenceQueue<K> q) { super(k, q); hash = System.identityHashCode(k); }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object o) {
            if (this == o) return true;
            Object mine = get();
            return mine != null && o instanceof Key<?> other && other.get() == mine;
        }
    }

    void put(K key, V value) {
        for (Reference<? extends K> r; (r = gone.poll()) != null; ) map.remove(r);
        map.put(new Key<>(key, gone), value);
    }

    V get(K key) { return key == null ? null : map.get(new Key<>(key, null)); }

    int size() { return map.size(); }
}
