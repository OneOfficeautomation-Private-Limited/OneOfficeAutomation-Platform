package com.oneofficeautomation.controlroom.repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Told when a repository folder is renamed or moved (Manage review PO1), so what names folders outside the kernel (a
 * module's folder policies) moves along. The kernel never knows who listens: modules register through
 * {@code ModuleContext.onFolderRenamed}. Listeners run inside the rename's database transaction: a listener that
 * throws undoes the whole rename, so a folder never moves without what names it.
 */
public final class FolderRenameHooks {
    /** One listener: rewrite every reference to {@code from} (and the folders below it) to {@code to}. */
    @FunctionalInterface public interface Listener { void renamed(String from, String to); }

    /** As a listener, for things people know by name: answers how many moved, so the rename can say so. */
    @FunctionalInterface public interface Mover { int moved(String from, String to); }

    private final Map<String, Mover> movers = new java.util.concurrent.ConcurrentSkipListMap<>();

    /** Moves one kind of thing along; what is its key in the rename's answer, such as "entities". */
    public void addMover(String what, Mover m) { movers.put(what, m); }

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    private final List<Listener> pathListeners = new CopyOnWriteArrayList<>();

    public void add(Listener l) { listeners.add(l); }

    /** Told for an agent's own move as well as a folder's: for what is kept by agent path (use {@link #moved}). */
    public void addPath(Listener l) { pathListeners.add(l); }

    /** A folder moved: calls every listener, in the caller's transaction. Answers how many of each kind moved (only those that did). */
    Map<String, Object> fire(String from, String to) {
        for (Listener l : listeners) l.renamed(from, to);
        for (Listener l : pathListeners) l.renamed(from, to);
        Map<String, Object> counts = new LinkedHashMap<>();
        movers.forEach((what, m) -> { int n = m.moved(from, to); if (n > 0) counts.put(what, n); });
        return counts;
    }

    /** One agent moved: calls the path listeners, in the caller's transaction. */
    public void agentMoved(String from, String to) { if (!from.equals(to)) for (Listener l : pathListeners) l.renamed(from, to); }

    /**
     * The folder's path after {@code from} moved to {@code to}: the folder itself, or one below it, gets the new start;
     * any other folder gives null (it did not move).
     */
    public static String moved(String folder, String from, String to) {
        if (folder == null || from == null || from.isEmpty()) return null;
        if (folder.equals(from)) return to;
        if (folder.startsWith(from + "/")) return to + folder.substring(from.length());
        return null;
    }
}
