package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionContext;
import com.oneofficeautomation.sdk.ActionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** RU-056 clipboard retries and RU-030 a missing service in a condition. */
class DesktopRetriesTest {
    @TempDir Path dir;

    @Test void theClipboardIsAskedAgainWhileAnotherProgramHoldsIt() {
        AtomicInteger calls = new AtomicInteger();
        String got = ClipboardRetry.call(() -> {
            if (calls.incrementAndGet() < 3) throw new IllegalStateException("cannot open system clipboard");
            return "pasted";
        }, 5, 1);
        assertEquals("pasted", got);
        assertEquals(3, calls.get());
        ActionException e = assertThrows(ActionException.class, () -> ClipboardRetry.call(() -> { throw new IllegalStateException("cannot open system clipboard"); }, 3, 1));
        assertEquals("CLIPBOARD.BUSY", e.code());
        assertTrue(e.retryable());
    }

    /** Review of RU-056: reading the clipboard is retried as well. */
    @Test void readingTheClipboardIsRetriedToo() {
        AtomicInteger calls = new AtomicInteger();
        java.awt.datatransfer.Clipboard busy = new java.awt.datatransfer.Clipboard("test") {
            @Override public synchronized java.awt.datatransfer.Transferable getContents(Object requestor) {
                if (calls.incrementAndGet() < 3) throw new IllegalStateException("cannot open system clipboard");
                return new java.awt.datatransfer.StringSelection("copied");
            }
        };
        assertEquals("copied", DesktopPackage.clipboardText(busy));
        assertEquals(3, calls.get());
    }

    @Test void aServiceThatIsNotInstalledIsNotRunning() {
        assumeTrue(ProcessRunner.WINDOWS, "Windows only");
        ActionContext ctx = new ActionContext("run", "s", "default", dir, new HashMap<>(), new HashMap<>(), new AtomicBoolean(), List::of, (l, m) -> {});
        assertFalse(new ServicesPackage().isRunning(ctx, "OoaNoSuchService" + System.nanoTime()));
    }
}
