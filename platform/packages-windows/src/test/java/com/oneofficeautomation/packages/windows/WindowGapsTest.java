package com.oneofficeautomation.packages.windows;

import com.oneofficeautomation.sdk.ActionContext;
import com.oneofficeautomation.sdk.ActionException;
import org.junit.jupiter.api.Test;

import java.awt.Frame;
import java.awt.GraphicsEnvironment;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class WindowGapsTest {
    static ActionContext ctx() throws Exception {
        return new ActionContext("run", "s", "default", Files.createTempDirectory("ooa-win"), new HashMap<>(), new HashMap<>(), new AtomicBoolean(), List::of, (l, m) -> {});
    }

    /** RU-054: a started program that hands its file to a copy already open ends without a window; say so at once. */
    @Test void aProcessThatEndsWithoutAWindowIsReportedAtOnce() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win"), "Windows only");
        Process p = new ProcessBuilder(com.oneofficeautomation.sdk.WindowsTools.path("cmd.exe"), "/c", "exit", "0").start();
        p.waitFor(10, TimeUnit.SECONDS);
        ActionContext ctx = ctx();
        long t0 = System.nanoTime();
        ActionException e = assertThrows(ActionException.class, () -> WindowPackage.target(ctx, null, p.pid(), null, 30));
        assertEquals("WINDOW.NOT_FOUND", e.code());
        assertTrue(e.getMessage().contains("already open"), e.getMessage());
        assertTrue((System.nanoTime() - t0) / 1e9 < 10, "no 30-second wait");
        // with a title but no record of the program, nothing else is tried
        ActionException byTitle = assertThrows(ActionException.class, () -> WindowPackage.target(ctx, "OOA no such window " + System.nanoTime(), p.pid(), null, 1));
        assertEquals("WINDOW.NOT_FOUND", byTitle.code());
        assertTrue(byTitle.getMessage().contains("already open"), byTitle.getMessage());
    }

    /** RU-054 review: after the started process ends, only a window of the same program with the title is used. */
    @Test void theFallbackUsesOnlyAWindowOfTheSameProgram() throws Exception {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") || GraphicsEnvironment.isHeadless()) {
            System.out.println("SKIPPED: needs a Windows desktop");
            return;
        }
        String tag = "OOA-test-" + UUID.randomUUID().toString().substring(0, 8);
        Frame f = new Frame(tag);   // a window of this java.exe
        f.setSize(300, 200);
        f.setVisible(true);
        try {
            long until = System.currentTimeMillis() + 5000;
            while (WindowPackage.all().stream().noneMatch(w -> w.title().equals(tag)) && System.currentTimeMillis() < until) Thread.sleep(100);
            ActionContext ctx = ctx();
            // a cmd.exe that ended: the java window with the title is another program's, so it is not used
            Process cmd = new ProcessBuilder(com.oneofficeautomation.sdk.WindowsTools.path("cmd.exe"), "/c", "exit", "0").start();
            cmd.waitFor(10, TimeUnit.SECONDS);
            com.oneofficeautomation.packages.ApplicationPackage.remember(ctx, cmd.pid(), "cmd.exe");
            ActionException e = assertThrows(ActionException.class, () -> WindowPackage.target(ctx, tag, cmd.pid(), null, 1));
            assertEquals("WINDOW.NOT_FOUND", e.code());
            assertTrue(e.getMessage().contains("cmd.exe"), e.getMessage());
            // a java.exe that ended: the window of the same program is found by its title
            String java = ProcessHandle.current().info().command().orElseThrow();
            Process j = new ProcessBuilder(java, "-version").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            j.waitFor(30, TimeUnit.SECONDS);
            com.oneofficeautomation.packages.ApplicationPackage.remember(ctx, j.pid(), java);
            assertEquals(tag, WindowPackage.target(ctx, tag, j.pid(), null, 3).title());
        } finally {
            f.dispose();
        }
    }

    /** RU-054 re-test: a started program that keeps running with no window (Windows 11 Notepad) uses its own program's titled window. */
    @Test void aRunningProcessWithoutAWindowUsesTheSameProgramsTitledWindow() throws Exception {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") || GraphicsEnvironment.isHeadless()) {
            System.out.println("SKIPPED: needs a Windows desktop");
            return;
        }
        String tag = "OOA-test-" + UUID.randomUUID().toString().substring(0, 8);
        Frame f = new Frame(tag);   // a window of this java.exe
        f.setSize(300, 200);
        f.setVisible(true);
        java.nio.file.Path dir = Files.createTempDirectory("ooa-win-sleep");
        java.nio.file.Path src = dir.resolve("Sleep.java");
        Files.writeString(src, "class Sleep { public static void main(String[] a) throws Exception { Thread.sleep(60000); } }");
        String java = ProcessHandle.current().info().command().orElseThrow();
        Process j = new ProcessBuilder(java, src.toString()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        Process cmd = new ProcessBuilder(com.oneofficeautomation.sdk.WindowsTools.path("cmd.exe"), "/c", "ping", "-n", "60", "127.0.0.1").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            long until = System.currentTimeMillis() + 5000;
            while (WindowPackage.all().stream().noneMatch(w -> w.title().equals(tag)) && System.currentTimeMillis() < until) Thread.sleep(100);
            ActionContext ctx = ctx();
            // a java.exe still running with no window: after the grace time, the java window with the title is used
            long t0 = System.nanoTime();
            assertEquals(tag, WindowPackage.target(ctx, tag, j.pid(), null, 20).title());
            assertTrue((System.nanoTime() - t0) / 1e9 < 15, "found well before the time-out");
            assertTrue(j.isAlive(), "the started process still runs");
            // later steps that give only the process id use the same window
            assertEquals(tag, WindowPackage.target(ctx, null, j.pid(), null, 2).title());
            // a cmd.exe still running with no window: the java window is another program's, so it is not used
            ActionException e = assertThrows(ActionException.class, () -> WindowPackage.target(ctx, tag, cmd.pid(), null, 3));
            assertEquals("WINDOW.NOT_FOUND", e.code());
        } finally {
            j.destroyForcibly();
            cmd.descendants().forEach(ProcessHandle::destroyForcibly);
            cmd.destroyForcibly();
            f.dispose();
        }
    }

    @Test void patternsMustBeSpecific() {
        assertEquals("WINDOW.PATTERN_TOO_BROAD", assertThrows(ActionException.class, () -> WindowPackage.matcher("", false)).code());
        assertEquals("WINDOW.PATTERN_TOO_BROAD", assertThrows(ActionException.class, () -> WindowPackage.matcher("a", false)).code());
        assertEquals("WINDOW.PATTERN_TOO_BROAD", assertThrows(ActionException.class, () -> WindowPackage.matcher(".*", true)).code());
        assertEquals("WINDOW.BAD_PATTERN", assertThrows(ActionException.class, () -> WindowPackage.matcher("([a", true)).code());
        assertTrue(WindowPackage.matcher("notepad", false).test("Untitled - Notepad"));
        assertTrue(WindowPackage.matcher("^Invoice \\d+ - Excel$", true).test("Invoice 42 - Excel"));
        assertFalse(WindowPackage.matcher("^Invoice \\d+ - Excel$", true).test("Invoice x - Excel"));
        assertEquals("WINDOW.PATTERN_TOO_BROAD", assertThrows(ActionException.class, () -> WindowPackage.matcher("**", false)).code());
    }

    @Test void aPickedPointOverNoWindowIsMeasuredFromTheScreen() {
        Map<String, Object> p = WindowPackage.pointIn(120, 45, List.of());
        assertEquals("", p.get("window"));
        assertEquals(0, new java.math.BigDecimal(120).compareTo((java.math.BigDecimal) p.get("x")));
        assertEquals(0, new java.math.BigDecimal(45).compareTo((java.math.BigDecimal) p.get("screen_y")));
        assertFalse(p.containsKey("window_width"));
    }

    @Test void titlesMatchTheSameWayAsWindowFieldsElsewhere() {
        // contained text, as before
        assertTrue(WindowPackage.titleRule("notepad").test("Untitled - Notepad"));
        // wildcards over the whole title, and re: for a regular expression (case never matters)
        assertTrue(WindowPackage.titleRule("Invoice*- Excel").test("invoice 42.xlsx - excel"));
        assertFalse(WindowPackage.titleRule("Invoice*- Excel").test("Invoice 42.xlsx - Word"));
        assertTrue(WindowPackage.titleRule("re:^Invoice \\d+").test("Invoice 42 - Excel"));
        assertFalse(WindowPackage.titleRule("re:^Invoice \\d+").test("Old Invoice 42 - Excel"));
        // older agents: a * or ? in the title is still found as text in it
        assertTrue(WindowPackage.titleRule("*Untitled").test("*Untitled - Notepad"));
        assertTrue(WindowPackage.titleRule("Save changes?").test("Notepad - Save changes?"));
        assertEquals("WINDOW.BAD_PATTERN", assertThrows(ActionException.class, () -> WindowPackage.titleRule("re:([a")).code());
        // Close all keeps its "regular expression" tick for older agents, and now takes patterns without it
        assertTrue(WindowPackage.matcher("* - Notepad", false).test("a.txt - Notepad"));
    }

    @Test void windowAndDllOptions() throws Exception {
        assertArrayEquals(new int[]{10, 20, 300, 200}, WindowPackage.box(new int[]{10, 20, 640, 480}, null, null, 300, 200), "empty values keep the current ones");
        assertArrayEquals(new int[]{0, 5, 640, 480}, WindowPackage.box(new int[]{10, 20, 640, 480}, 0, 5, null, null));
        assertEquals("minimized", WindowPackage.state(2));
        assertEquals("maximized", WindowPackage.state(3));
        assertEquals("normal", WindowPackage.state(1));
        assertEquals(com.sun.jna.Function.ALT_CONVENTION, DllPackage.callFlags("stdcall"));
        assertEquals(com.sun.jna.Function.C_CONVENTION, DllPackage.callFlags(null));
        assertEquals("DLL.BAD_CONVENTION", assertThrows(ActionException.class, () -> DllPackage.callFlags("pascal")).code());
        ActionContext c = ctx();
        DllPackage dll = new DllPackage();
        assertEquals("DLL.NO_LIBRARY", assertThrows(ActionException.class, () -> dll.call(c, null, "GetTickCount", null, "int", null, "c")).code());
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) return;
        WindowPackage wp = new WindowPackage();
        assertEquals("WINDOW.BAD_SIZE", assertThrows(ActionException.class, () -> wp.moveResize(c, "x", null, null, 0, 10, null, 0, null)).code());
        assertEquals("WINDOW.NOT_FOUND", assertThrows(ActionException.class, () -> wp.getInfo(c, "OOA no such window " + UUID.randomUUID(), null, 0.3, null)).code());
        dll.open(c, "kernel32", "k");
        try {
            Object pid = dll.call(c, null, "GetCurrentProcessId", null, "int", "k", "stdcall").get("result");
            assertEquals(ProcessHandle.current().pid(), ((java.math.BigDecimal) pid).longValue());
        } finally { dll.close(c, "k"); }
        assertFalse(c.sessions().containsKey("k"));
    }

    /** Opens two AWT windows with a unique title, renames one, then closes both through the actions. Needs a desktop session on Windows. */
    @Test void setTitleAndCloseAll() throws Exception {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") || GraphicsEnvironment.isHeadless()) {
            System.out.println("    (no Windows desktop session; skipped)");
            return;
        }
        String tag = "OOA-test-" + UUID.randomUUID().toString().substring(0, 8);
        CountDownLatch closed = new CountDownLatch(2);
        List<Frame> frames = new ArrayList<>();
        for (int i = 1; i <= 2; i++) {
            Frame f = new Frame(tag + " window " + i);
            f.setSize(200, 100);
            f.addWindowListener(new WindowAdapter() { @Override public void windowClosing(WindowEvent e) { f.dispose(); closed.countDown(); } });
            f.setVisible(true);
            frames.add(f);
        }
        try {
            ActionContext c = ctx();
            WindowPackage wp = new WindowPackage();
            long end = System.currentTimeMillis() + 5000;
            while (WindowPackage.all().stream().filter(w -> w.title().startsWith(tag)).count() < 2 && System.currentTimeMillis() < end) Thread.sleep(100);
            assertEquals(tag + " window 1", wp.setTitle(c, tag + " window 1", tag + " renamed", null, 0, null).get("previous_title"));
            end = System.currentTimeMillis() + 3000;
            while (!frames.get(0).getTitle().equals(tag + " renamed") && System.currentTimeMillis() < end) Thread.sleep(50);
            assertTrue(WindowPackage.all().stream().anyMatch(w -> w.title().equals(tag + " renamed")));
            assertEquals("WINDOW.BAD_TITLE", assertThrows(ActionException.class, () -> wp.setTitle(c, tag, "two\nlines", null, 0, null)).code());
            // these frames belong to this process, like the run window and Studio, so Close all keeps them;
            // closing other programs' windows is covered by CommandSamplesTest (11-window-desktop.json)
            Map<String, Object> r = wp.closeAll(c, "^" + tag + " (renamed|window \\d)$", true);
            assertEquals(0, ((List<?>) r.get("closed")).size(), "the agent's own windows are never closed");
            assertFalse(closed.await(500, TimeUnit.MILLISECONDS), "no close request reached them");
        } finally {
            for (Frame f : frames) f.dispose();
        }
    }

    @Test void restoreAfterMaximiseAndMinimiseGivesTheNormalSize() throws Exception {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") || GraphicsEnvironment.isHeadless()) {
            System.out.println("SKIPPED: needs a Windows desktop");
            return;
        }
        String tag = "OOA-test-" + UUID.randomUUID().toString().substring(0, 8);
        Frame f = new Frame(tag);
        f.setSize(300, 200);
        f.setVisible(true);
        try {
            ActionContext c = ctx();
            WindowPackage wp = new WindowPackage();
            long end = System.currentTimeMillis() + 5000;
            while (WindowPackage.all().stream().noneMatch(w -> w.title().equals(tag)) && System.currentTimeMillis() < end) Thread.sleep(100);
            com.sun.jna.platform.win32.WinDef.HWND h = WindowPackage.all().stream().filter(w -> w.title().equals(tag)).findFirst().orElseThrow().hwnd();
            wp.maximize(c, tag, null, 0, null);
            assertEquals("maximized", WindowPackage.placementState(h));
            wp.minimize(c, tag, null, 0, null);
            assertEquals("minimized", WindowPackage.placementState(h));
            wp.restore(c, tag, null, 0, null);
            assertEquals("normal", WindowPackage.placementState(h), "Restore gives the normal size, not the maximised state from before");
        } finally {
            f.dispose();
        }
    }

    @Test void detailsAreAlsoSeparateOutputs() {
        Map<String, Object> d = new LinkedHashMap<>(Map.of("title", "T", "x", java.math.BigDecimal.ONE, "y", java.math.BigDecimal.TWO,
                "width", java.math.BigDecimal.TEN, "height", java.math.BigDecimal.valueOf(20), "state", "maximized"));
        Map<String, Object> out = WindowPackage.infoOutputs(d);
        assertSame(d, out.get("window"));
        assertEquals(java.math.BigDecimal.TEN, out.get("width"));
        assertEquals(java.math.BigDecimal.valueOf(20), out.get("height"));
        assertEquals(java.math.BigDecimal.ONE, out.get("x"));
        assertEquals(java.math.BigDecimal.TWO, out.get("y"));
        assertEquals("maximized", out.get("state"));
    }

    /** Finds an AWT window of this process by process id (narrowed by title). Needs a desktop session on Windows. */
    @Test void findsTheWindowByProcessId() throws Exception {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") || GraphicsEnvironment.isHeadless()) {
            System.out.println("    (no Windows desktop session; skipped)");
            return;
        }
        ActionContext c = ctx();
        WindowPackage wp = new WindowPackage();
        assertEquals("WINDOW.NO_TARGET", assertThrows(ActionException.class, () -> wp.getInfo(c, " ", null, 0, null)).code());
        Process done = new ProcessBuilder("cmd", "/c", "exit").start();
        done.waitFor(10, TimeUnit.SECONDS);
        assertEquals("WINDOW.NOT_FOUND", assertThrows(ActionException.class, () -> wp.getInfo(c, null, null, 0, done.pid())).code(), "a finished process has no window");

        String tag = "OOA-pid-" + UUID.randomUUID().toString().substring(0, 8);
        Frame f = new Frame(tag);
        f.setBounds(40, 50, 320, 200);
        f.setVisible(true);
        try {
            long pid = ProcessHandle.current().pid();
            Map<String, Object> r = wp.getInfo(c, tag, null, 5, pid);
            assertEquals(tag, ((Map<?, ?>) r.get("window")).get("title"));
            assertTrue(((java.math.BigDecimal) r.get("width")).intValue() > 0);
            assertTrue(((java.math.BigDecimal) r.get("height")).intValue() > 0);
            assertNotNull(r.get("x"));
            assertNotNull(r.get("y"));
            assertEquals("normal", r.get("state"));
            assertTrue(WindowPackage.mainWindow(pid, null).isPresent(), "without a title the process's first main window is used");
            assertEquals("WINDOW.NOT_FOUND", assertThrows(ActionException.class, () -> wp.getInfo(c, tag + " other", null, 0, pid)).code());
            assertEquals(tag, wp.waitFor(c, tag, 5, null, "open", true, pid).get("title"));
        } finally {
            f.dispose();
        }
    }
}
