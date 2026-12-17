package com.oneofficeautomation.sdk;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/** Windows' own programs are started by their full path (code scanning, 28 Nov 2026). */
class WindowsToolsTest {
    static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    @Test void windowsProgramsGetTheirFullPath() {
        for (String p : new String[]{"powershell", "powershell.exe", "reg", "rundll32", "cmd.exe"}) {
            String full = WindowsTools.path(p);
            if (WINDOWS) {
                assertTrue(Path.of(full).isAbsolute() && Files.isRegularFile(Path.of(full)), p + " -> " + full);
                assertTrue(full.toLowerCase(Locale.ROOT).contains("\\system32\\"), full);
            } else assertEquals(p, full);
        }
    }

    @Test void otherProgramsKeepTheirName() {
        assertEquals("pg_ctl", WindowsTools.path("pg_ctl"));
        assertEquals("notepad.exe", WindowsTools.path("notepad.exe"));
    }
}
