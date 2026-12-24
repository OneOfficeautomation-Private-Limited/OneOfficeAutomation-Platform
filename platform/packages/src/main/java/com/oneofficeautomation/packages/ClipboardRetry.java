package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionException;

import java.util.function.Supplier;

/**
 * RU-056: another program may hold the system clipboard for a moment (a clipboard manager, a remote-desktop tool, a
 * program copying); Java then throws IllegalStateException "cannot open system clipboard". The clipboard is asked
 * again a few times before the step fails, and then with a typed error instead of ACTION.UNEXPECTED.
 */
final class ClipboardRetry {
    private ClipboardRetry() {}

    static final int TRIES = 8;
    static final long PAUSE_MS = 75;

    static <T> T call(Supplier<T> op) { return call(op, TRIES, PAUSE_MS); }

    static void run(Runnable op) { call(() -> { op.run(); return null; }); }

    static <T> T call(Supplier<T> op, int tries, long pauseMs) {
        IllegalStateException last = null;
        for (int i = 0; i < Math.max(1, tries); i++) {
            try { return op.get(); }
            catch (IllegalStateException e) {
                last = e;
                try { Thread.sleep(pauseMs * (i + 1)); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
            }
        }
        throw new ActionException("CLIPBOARD.BUSY", "Clipboard unavailable after " + Math.max(1, tries) + " tries: " + (last == null ? "interrupted" : last.getMessage()),
                "Another program held the clipboard; close programs that keep it (some remote-desktop tools do), then run the step again.", true);
    }
}
