package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionContext;
import com.oneofficeautomation.sdk.ActionException;
import com.oneofficeautomation.sdk.OoaException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** G4: Python, JavaScript and VBScript sessions: one program kept for the steps of a run, state kept between steps. */
class ScriptSessionTest {
    @TempDir Path dir;
    final ScriptPackage pkg = new ScriptPackage();
    final Map<String, Object> sessions = new HashMap<>();

    ActionContext ctx() { return new ActionContext("run_1", "s1", "default", dir, sessions, new HashMap<>(), new AtomicBoolean(), List::of, (l, m) -> {}); }

    static String code(Executable e) { return assertThrows(OoaException.class, e).code(); }
    static int num(Object o) { return new BigDecimal(String.valueOf(o)).intValue(); }

    void closeAll() { for (Object o : sessions.values()) if (o instanceof AutoCloseable c) try { c.close(); } catch (Exception ignored) { } }

    @Test void helpersAreSafe() {
        assertEquals("0047007200fc", ScriptSession.hex("Grü"));
        assertEquals("Grüße \u20ac", ScriptSession.unhex(ScriptSession.hex("Grüße \u20ac")));
        assertEquals("{\"a\":\"Gr\\u00fc\"}", ScriptSession.ascii("{\"a\":\"Grü\"}"));
        assertEquals("e", ScriptPackage.vbsArg(null));
        assertEquals("bTrue", ScriptPackage.vbsArg(true));
        assertEquals("n(-2.5)", ScriptPackage.vbsArg(new BigDecimal("-2.5")));
        assertEquals("sa\"b", ScriptPackage.vbsArg("a\"b"));
        assertEquals(List.of("call", "Add", "", "2", "n1", "stwo"), ScriptPackage.vbsFields("call", "Add", null, List.of(1, "two")));
        assertEquals("SCRIPT.BAD_FUNCTION", code(() -> ScriptPackage.checkName("a;b()", ScriptSession.Kind.PYTHON, "function name")));
        assertEquals("SCRIPT.BAD_FUNCTION", code(() -> ScriptPackage.checkName("x.y", ScriptSession.Kind.VBSCRIPT, "function name")));
        assertEquals("tools.total", ScriptPackage.checkName(" tools.total ", ScriptSession.Kind.NODE, "function name"));
        assertNull(ScriptPackage.checkName("  ", ScriptSession.Kind.NODE, "variable name"));
        // a virtual environment folder means its own python
        assertEquals("SCRIPT.BAD_INTERPRETER", code(() -> ScriptPackage.pythonPrograms(ctx(), dir.toString())));
        assertEquals(List.of("C:/py/python.exe"), ScriptPackage.pythonPrograms(ctx(), "C:/py/python.exe"));
    }

    @Test void stepsWithoutAnOpenSessionSayWhatIsMissing() {
        assertEquals("SCRIPT.NO_SESSION", code(() -> pkg.runPython(ctx(), "1", null, null, null, 30, true, null, null, null, "nope", null)));
        assertEquals("SCRIPT.NO_SESSION", code(() -> pkg.runPythonFunction(ctx(), null, "f", null, null, 30, true, null, null, null, "nope")));
        assertEquals(Map.of("closed", false), pkg.closePythonSession(ctx(), "nope"));
        assertFalse(pkg.sessionOpen(ctx(), "python"));
        assertFalse(pkg.scriptSucceeded(ctx(), null), "nothing ran yet");
    }

    @Test void pythonSessionKeepsStateBetweenSteps() throws Exception {
        assumeTrue(OcrPgpTest.has(ProcessRunner.WINDOWS ? "python" : "python3"), "python not installed");
        ActionContext c = ctx();
        try {
            Map<String, Object> open = pkg.openPythonSession(c, null, null, "import math\nbase = 10", null, null, Map.of("OOA_T", "env-ok"), 60, true);
            assertTrue(String.valueOf(open.get("version")).startsWith("3."), String.valueOf(open));
            assertTrue(pkg.sessionOpen(c, "python"));
            assertTrue(((Set<?>) sessions.get(ActionContext.SHARED_SESSIONS)).contains("python"), "share lets agents this one runs use it");

            assertNull(pkg.runPython(c, "x = base * 2", null, null, null, 30, true, null, null, null, "python", null).get("result"));
            assertEquals(21, num(pkg.runPython(c, "x + 1", null, null, null, 30, true, null, null, null, "python", null).get("result")), "x stayed from the step before");
            assertEquals(20, num(pkg.runPython(c, "y = x", null, null, null, 30, true, null, null, null, "python", "y").get("result")));
            Map<String, Object> printed = pkg.runPython(c, "import os, sys\nprint('Grüße', sys.argv[1:], os.environ['OOA_T'])\nprint(sys.stdin.read())", null,
                    List.of("a", 2), "from input", 30, true, null, null, null, "python", null);
            assertEquals("Grüße ['a', '2'] env-ok\nfrom input", String.valueOf(printed.get("output")).strip());
            assertEquals("Grüße", pkg.runPython(c, "'Grüße'", null, null, null, 30, true, null, null, null, "python", null).get("result"));

            Map<String, Object> soft = pkg.runPython(c, "1 / 0", null, null, null, 30, false, null, null, null, "python", null);
            assertEquals(1, num(soft.get("exit_code")));
            assertTrue(String.valueOf(soft.get("error_output")).contains("ZeroDivisionError"), String.valueOf(soft));
            assertFalse(pkg.scriptSucceeded(c, "python"));
            assertFalse(pkg.scriptSucceeded(c, null));
            assertEquals("SCRIPT.FAILED", code(() -> pkg.runPython(c, "raise ValueError('bad')", null, null, null, 30, true, null, null, null, "python", null)));
            assertEquals(20, num(pkg.runPython(c, "x", null, null, null, 30, true, null, null, null, "python", null).get("result")), "an error does not end the session");
            assertTrue(pkg.scriptSucceeded(c, "python"));

            // a function: its code is loaded once, so state it keeps survives between calls
            String counter = "count = 0\ndef bump(step=1):\n    global count\n    count += step\n    print('bumped')\n    return {'count': count, 'pi': round(math.pi, 2)}\n";
            Map<String, Object> first = pkg.runPythonFunction(c, null, "bump", null, null, 30, true, null, null, counter, "python");
            assertEquals(1, num(((Map<?, ?>) first.get("result")).get("count")));
            assertEquals("bumped", first.get("output"));
            Map<String, Object> second = pkg.runPythonFunction(c, null, "bump", null, Map.of("step", 5), 30, true, null, null, counter, "python");
            assertEquals(6, num(((Map<?, ?>) second.get("result")).get("count")), "the code was not loaded again: " + second);
            assertEquals(6, num(pkg.runPythonFunction(c, null, "len", List.of(List.of(1, 2, 3, 4, 5, 6)), null, 30, true, null, null, null, "python").get("result")), "built-ins can be called");

            // a file with a helper next to it
            Files.writeString(dir.resolve("helper.py"), "def double(n):\n    return n * 2\n");
            Files.writeString(dir.resolve("tools.py"), "from helper import double\ndef quad(n):\n    return double(double(n))\n");
            assertEquals(12, num(pkg.runPythonFunction(c, "tools.py", "quad", List.of(3), null, 30, true, null, null, null, "python").get("result")));
            pkg.runPython(c, null, "tools.py", null, null, 30, true, null, null, null, "python", null);
            assertEquals(20, num(pkg.runPython(c, "quad(5)", null, null, null, 30, true, null, null, null, "python", null).get("result")), "a file run in the session defines its functions there");
            Map<String, Object> err = pkg.runPythonFunction(c, null, "nothing_here", null, null, 30, false, null, null, null, "python");
            assertTrue(String.valueOf(err.get("error")).startsWith("NameError"), String.valueOf(err));

            assertEquals("SCRIPT.WRONG_SESSION", code(() -> pkg.runJavaScript(c, "1", null, null, null, 30, true, null, null, null, "python", null)));
            assertEquals(Map.of("closed", true), pkg.closePythonSession(c, null));
            assertFalse(pkg.sessionOpen(c, "python"));
            assertNull(sessions.get("python"));
        } finally { closeAll(); }
    }

    @Test void aStuckPythonStepClosesItsSession() {
        assumeTrue(OcrPgpTest.has(ProcessRunner.WINDOWS ? "python" : "python3"), "python not installed");
        ActionContext c = ctx();
        try {
            pkg.openPythonSession(c, "slow", null, null, null, null, null, 60, false);
            ScriptSession s = (ScriptSession) sessions.get("slow");
            assertEquals("SCRIPT.TIMEOUT", code(() -> pkg.runPython(c, "import time\ntime.sleep(30)", null, null, null, 1, true, null, null, null, "slow", null)));
            assertFalse(s.alive(), "the stuck process was stopped");
            assertEquals("SCRIPT.LOAD_FAILED", code(() -> pkg.openPythonSession(c, "broken", null, "import no_such_module_ooa", null, null, null, 60, false)));
            assertNull(sessions.get("broken"), "a session whose first code fails is not left open");
        } finally { closeAll(); }
    }

    @Test void theRunnerClosesASessionAtTheEnd() {
        assumeTrue(OcrPgpTest.has(ProcessRunner.WINDOWS ? "python" : "python3"), "python not installed");
        ActionContext c = ctx();
        pkg.openPythonSession(c, null, null, null, null, null, null, 60, false);
        ScriptSession s = (ScriptSession) sessions.get("python");
        assertTrue(s.alive());
        closeAll();   // what the Runner does with every AutoCloseable session when the run ends
        assertFalse(s.alive());
    }

    @Test void nodeSessionKeepsStateAndAwaitsPromises() throws Exception {
        assumeTrue(OcrPgpTest.has("node"), "node not installed");
        ActionContext c = ctx();
        try {
            Map<String, Object> open = pkg.openJavaScriptSession(c, null, null, "var a = 5; let b = 6;", null, null, null, 60, false);
            assertTrue(String.valueOf(open.get("version")).startsWith("Node.js"), String.valueOf(open));
            assertEquals(11, num(pkg.runJavaScript(c, "a + b", null, null, null, 30, true, null, null, null, "javascript", null).get("result")));
            assertEquals(6, num(pkg.runJavaScript(c, "b", null, null, null, 30, true, null, null, null, "javascript", null).get("result")));
            assertEquals(6, num(pkg.runJavaScript(c, "1", null, null, null, 30, true, null, null, null, "javascript", "b").get("result")), "a let of an earlier step can be returned");
            Map<String, Object> printed = pkg.runJavaScript(c, "console.log('Grüße', process.argv.slice(2).join(','))", null, List.of("x", 1), null, 30, true, null, null, null, "javascript", null);
            assertEquals("Grüße x,1", printed.get("output"));
            Files.writeString(dir.resolve("calc.js"), "const path = require('path');\nmodule.exports = { tools: { later: async n => n * 3, base: () => path.basename('a/b.txt') } };\nfunction add(x, y) { return x + y + a; }\n");
            assertEquals(14, num(pkg.runJavaScriptFunction(c, "calc.js", "add", List.of(4, 5), 30, true, null, null, "javascript").get("result")));
            assertEquals(21, num(pkg.runJavaScriptFunction(c, null, "tools.later", List.of(7), 30, true, null, null, "javascript").get("result")), "promises are awaited");
            assertEquals("b.txt", pkg.runJavaScriptFunction(c, null, "tools.base", null, 30, true, null, null, "javascript").get("result"));
            assertEquals("SCRIPT.JAVASCRIPT_ERROR", code(() -> pkg.runJavaScriptFunction(c, null, "missing", null, 30, true, null, null, "javascript")));
            assertTrue(String.valueOf(pkg.runJavaScript(c, "throw new RangeError('nope')", null, null, null, 30, false, null, null, null, "javascript", null).get("error_output")).contains("RangeError"));
            assertFalse(pkg.scriptSucceeded(c, "javascript"));
            assertEquals(Map.of("closed", true), pkg.closeJavaScriptSession(c, null));
        } finally { closeAll(); }
    }

    @Test void jscriptSessionWhenNodeIsMissing() {
        assumeTrue(ProcessRunner.WINDOWS, "Windows only");
        ActionContext c = ctx();
        try {
            ScriptSession s = ScriptPackage.startJScript(c, dir, Map.of(), 60);
            sessions.put("js", s);
            assertTrue(String.valueOf(s.hello.get("result")).startsWith("JScript"), String.valueOf(s.hello));
            pkg.runJavaScript(c, "var n = 2; function times(x) { console.log('times'); return x * n; }", null, null, null, 30, true, null, null, null, "js", null);
            assertEquals(6, num(pkg.runJavaScript(c, "n * 3", null, null, null, 30, true, null, null, null, "js", null).get("result")));
            Map<String, Object> call = pkg.runJavaScriptFunction(c, null, "times", List.of(21), 30, true, null, null, "js");
            assertEquals(42, num(call.get("result")));
            assertEquals("times", call.get("output"));
            assertEquals("Grüße \u20ac", pkg.runJavaScript(c, "'Grüße' + ' \u20ac'", null, null, null, 30, true, null, null, null, "js", null).get("result"));
            assertEquals("in", pkg.runJavaScript(c, "process.stdin.read()", null, null, "in", 30, true, null, null, null, "js", null).get("result"));
            assertEquals("SCRIPT.JAVASCRIPT_ERROR", code(() -> pkg.runJavaScriptFunction(c, null, "nope", null, 30, true, null, null, "js")));
        } finally { closeAll(); }
    }

    @Test void vbscriptSessionKeepsStateBetweenSteps() throws Exception {
        assumeTrue(ProcessRunner.WINDOWS, "Windows only");
        ActionContext c = ctx();
        try {
            Map<String, Object> open = pkg.openVbScriptSession(c, null, null, "Function Add(a, b)\r\n  Add = a + b\r\nEnd Function\r\nDim counter\r\ncounter = 0", null, null, 60, false);
            assertTrue(String.valueOf(open.get("version")).startsWith("VBScript"), String.valueOf(open));
            assertEquals("5", pkg.runVbScriptFunction(c, null, "Add", List.of(2, 3), 30, true, null, "vbscript").get("result"), "numbers arrive as numbers");
            pkg.runVbScript(c, "counter = counter + 1", null, null, null, 30, true, null, null, "vbscript", null);
            pkg.runVbScript(c, "counter = counter + 1", null, null, null, 30, true, null, null, "vbscript", null);
            assertEquals("2", pkg.runVbScript(c, "x = 1", null, null, null, 30, true, null, null, "vbscript", "counter").get("result"), "counter stayed between steps");
            assertEquals("Grüße \"q\"", pkg.runVbScript(c, "s = OoaArguments(0) & \" \" & OoaArguments(1)", null, List.of("Grüße", "\"q\""), null, 30, true, null, null, "vbscript", "s").get("result"));
            Files.writeString(dir.resolve("lib.vbs"), "Function Shout(t)\r\n  Shout = UCase(t) & \"!\"\r\nEnd Function\r\n", StandardCharsets.ISO_8859_1);
            assertEquals("HÉ!", pkg.runVbScriptFunction(c, "lib.vbs", "Shout", List.of("hé"), 30, true, null, "vbscript").get("result"));
            assertEquals("SCRIPT.VBSCRIPT_ERROR", code(() -> pkg.runVbScriptFunction(c, null, "NoSuchFunction", null, 30, true, null, "vbscript")));
            Map<String, Object> soft = pkg.runVbScript(c, "Err.Raise 5001, \"agent\", \"broken\"", null, null, null, 30, false, null, null, "vbscript", null);
            assertTrue(String.valueOf(soft.get("error_output")).contains("broken"), String.valueOf(soft));
            assertFalse(pkg.scriptSucceeded(c, "vbscript"));
            assertEquals("5", pkg.runVbScriptFunction(c, null, "Add", List.of(2, 3), 30, true, null, "vbscript").get("result"), "an error does not end the session");
            assertTrue(pkg.scriptSucceeded(c, null));
            assertEquals(Map.of("closed", true), pkg.closeVbScriptSession(c, null));
        } finally { closeAll(); }
    }

    @Test void separateRunsAlsoFeedScriptSucceeded() {
        assumeTrue(OcrPgpTest.has(ProcessRunner.WINDOWS ? "python" : "python3"), "python not installed");
        ActionContext c = ctx();
        pkg.runPython(c, "import sys; sys.exit(3)", null, null, null, 30, false, null, null, null);
        assertFalse(pkg.scriptSucceeded(c, null));
        pkg.runPython(c, "print(1)", null, null, null, 30, true, null, null, null);
        assertTrue(pkg.scriptSucceeded(c, null));
    }
}
