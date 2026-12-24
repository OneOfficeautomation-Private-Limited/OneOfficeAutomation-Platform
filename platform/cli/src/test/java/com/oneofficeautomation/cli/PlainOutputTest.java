package com.oneofficeautomation.cli;

import org.junit.jupiter.api.Test;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** Full product test, 23 Dec 2026: what goes to a file or another program is UTF-8 on every computer. */
class PlainOutputTest {
    @Test
    void outputToAFileIsUtf8AndAConsoleKeepsItsOwn() {
        PrintStream out = System.out, err = System.err;
        try {
            Ooa.plainOutput(true);
            assertSame(out, System.out);
            Ooa.plainOutput(false);
            assertEquals(StandardCharsets.UTF_8, System.out.charset());
            assertEquals(StandardCharsets.UTF_8, System.err.charset());
        } finally { System.setOut(out); System.setErr(err); }
    }
}
