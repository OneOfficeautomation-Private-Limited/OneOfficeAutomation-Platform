package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionContext;
import com.oneofficeautomation.sdk.ActionException;
import com.oneofficeautomation.sdk.JsonLite;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * An interpreter kept running for the steps of one run (Scripts > Open Python / JavaScript / VBScript session, .NET >
 * Open assembly): a start file written to a temporary file reads one request per line on standard input and answers each
 * with one line that starts with a marker; anything else the program prints is collected as the request's output.
 * State (variables, functions, loaded objects) stays in the program between steps. Requests are sent one at a time.
 * Closed with its whole process tree by Close, or when the run ends (the Runner closes every AutoCloseable session).
 * <p>
 * Python, Node.js and the .NET host take JSON lines (made ASCII, so no code page can garble them); JScript and VBScript
 * (Windows Script Host) take each character as 4 hex digits, as their consoles read and write the system code page.
 */
final class ScriptSession implements AutoCloseable {
    enum Kind {
        PYTHON("Python"), NODE("JavaScript"), JSCRIPT("JavaScript"), VBSCRIPT("VBScript"), DOTNET(".NET");
        final String language;
        Kind(String language) { this.language = language; }
        boolean hex() { return this == JSCRIPT || this == VBSCRIPT; }
    }

    static final String MARK = "__OOA_RESULT__";
    /** Error output kept for messages (the newest characters). */
    static final int MAX_ERR = 64_000;

    final Kind kind;
    final String program;
    final Process process;
    final Map<String, Object> hello;
    /** Sources already run in this session (a file with its time stamp, or typed code), so a function call loads them once. */
    final Set<String> loaded = ConcurrentHashMap.newKeySet();
    /** Whether the last request worked; null before any. */
    volatile Boolean lastOk;

    private final Path boot;
    private final Writer stdin;
    private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
    private final StringBuilder err = new StringBuilder();
    private final Object lock = new Object();
    private volatile boolean outDone;

    /** What one request gave back: the answer and any other lines the program printed meanwhile. */
    record Reply(Map<String, Object> data, String printed) {
        boolean ok() { return Boolean.TRUE.equals(data.get("ok")); }
    }

    private ScriptSession(Kind kind, String program, Process process, Path boot, Charset outCharset, ActionContext ctx, double timeoutSeconds) {
        this.kind = kind;
        this.program = program;
        this.process = process;
        this.boot = boot;
        this.stdin = new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8);
        Thread out = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream(), outCharset))) {
                for (String l; (l = r.readLine()) != null; ) lines.add(l);
            } catch (IOException ignored) { }
            finally { outDone = true; }
        }, "ooa-script-session-out");
        Thread errReader = new Thread(() -> drain(process.getErrorStream(), outCharset), "ooa-script-session-err");
        out.setDaemon(true); errReader.setDaemon(true);
        out.start(); errReader.start();
        Map<String, Object> h;
        try { h = await(timeoutSeconds, ctx).data(); }
        catch (RuntimeException e) { close(); throw e; }
        this.hello = h;
    }

    private void drain(InputStream in, Charset cs) {
        try (InputStreamReader r = new InputStreamReader(in, cs)) {
            char[] b = new char[4096];
            for (int n; (n = r.read(b)) > 0; ) synchronized (err) {
                err.append(b, 0, n);
                if (err.length() > MAX_ERR) err.delete(0, err.length() - MAX_ERR);
            }
        } catch (IOException ignored) { }
    }

    String errorOutput() { synchronized (err) { return err.toString(); } }

    /**
     * Starts the program and waits for its ready line. The start file is deleted when the session closes.
     * PROCESS.NOT_FOUND when the program cannot start; SCRIPT.SESSION_FAILED (with exit_code and the error text) when it
     * ends before it is ready.
     */
    static ScriptSession start(Kind kind, List<String> command, Path boot, Path dir, Map<String, String> env, ActionContext ctx, double timeoutSeconds) {
        ProcessBuilder pb = new ProcessBuilder(command);
        if (dir != null) pb.directory(dir.toFile());
        Object runEnv = ctx.sessions() == null ? null : ctx.sessions().get(ProcessRunner.RUN_ENV_SESSION);
        if (runEnv instanceof Map<?, ?> m) m.forEach((k, v) -> { if (v == null || String.valueOf(v).isEmpty()) pb.environment().remove(String.valueOf(k)); else pb.environment().put(String.valueOf(k), String.valueOf(v)); });
        if (kind == Kind.PYTHON) { pb.environment().put("PYTHONIOENCODING", "utf-8"); pb.environment().put("PYTHONUNBUFFERED", "1"); }
        if (env != null) ApplicationPackage.applyEnv(pb.environment(), env);
        Process p;
        try { p = pb.start(); }
        catch (IOException e) {
            deleteQuietly(boot);
            throw new ActionException("PROCESS.NOT_FOUND", "Cannot start '" + command.get(0) + "': " + e.getMessage(), "Check the program is installed and on the PATH, or give its full path.");
        }
        Charset cs = kind.hex() ? CommandSession.consoleCharset() : StandardCharsets.UTF_8;
        return new ScriptSession(kind, command.get(0), p, boot, cs, ctx, timeoutSeconds);
    }

    /** Sends one request and waits for its answer; on time-out the session is closed (the code may be stuck) and SCRIPT.TIMEOUT thrown. */
    Reply request(Map<String, Object> req, double timeoutSeconds, ActionContext ctx) {
        synchronized (lock) {
            if (!process.isAlive()) throw ended();
            lines.clear();
            try {
                stdin.write(encode(req));
                stdin.write(kind.hex() ? "\r\n" : "\n");
                stdin.flush();
            } catch (IOException e) { throw ended(); }
            return await(timeoutSeconds, ctx);
        }
    }

    private Reply await(double timeoutSeconds, ActionContext ctx) {
        long deadline = System.nanoTime() + (long) (Math.max(1, timeoutSeconds) * 1e9);
        StringBuilder printed = new StringBuilder();
        while (true) {
            String l;
            try { l = lines.poll(100, TimeUnit.MILLISECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); close(); throw new ActionException("RUN.CANCELLED", "Interrupted", "The run was stopped before this step finished. Run the agent again when it should go on."); }
            if (l != null) {
                int at = l.indexOf(MARK);
                if (at >= 0) {
                    if (at > 0) printed.append(l, 0, at).append('\n');
                    return new Reply(decode(l.substring(at + MARK.length()).strip()), printed.toString().strip());
                }
                printed.append(l).append('\n');
                continue;
            }
            if (outDone && lines.isEmpty()) {
                try { process.waitFor(2, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                throw ended();
            }
            if (System.nanoTime() > deadline) {
                close();
                throw new ActionException("SCRIPT.TIMEOUT", "The " + kind.language + " session did not answer within " + (long) Math.max(1, timeoutSeconds)
                        + " s, so it was closed", "Raise timeout_seconds, or check the code does not wait for input or loop for ever; open the session again to go on.", true);
            }
            try { ctx.checkCancelled(); }
            catch (RuntimeException c) { close(); throw c; }
        }
    }

    private ActionException ended() {
        int code;
        try { code = process.exitValue(); } catch (IllegalThreadStateException e) { code = -1; }
        String why = errorOutput().strip();
        return new ActionException("SCRIPT.SESSION_FAILED", "The " + kind.language + " session has ended" + (code == -1 ? "" : " (exit code " + code + ")")
                + (why.isEmpty() ? "" : ": " + ApplicationPackage.tail(why)), "Read the error, fix the code or the program, then open the session again.",
                false, Map.of("exit_code", code, "error_output", ApplicationPackage.tail(why)));
    }

    private String encode(Map<String, Object> req) {
        if (kind == Kind.VBSCRIPT) {
            List<?> fields = (List<?>) req.get("$fields");
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < fields.size(); i++) { if (i > 0) s.append('\u0001'); s.append(fields.get(i) == null ? "" : String.valueOf(fields.get(i))); }
            return hex(s.toString());
        }
        String json = JsonLite.write(req);
        return kind == Kind.JSCRIPT ? hex(json) : ascii(json);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> decode(String payload) {
        try {
            if (kind == Kind.VBSCRIPT) {
                String[] parts = unhex(payload).split("\u0001", 2);
                Map<String, Object> m = new LinkedHashMap<>();
                boolean ok = parts[0].equals("1");
                m.put("ok", ok);
                String text = parts.length > 1 ? parts[1] : "";
                if (ok) m.put("result", text); else { m.put("type", "Error"); m.put("message", text); }
                return m;
            }
            Object o = JsonLite.parse(kind == Kind.JSCRIPT ? unhex(payload) : payload);
            if (o instanceof Map<?, ?> m) return (Map<String, Object>) m;
        } catch (RuntimeException ignored) { }
        throw new ActionException("SCRIPT.BAD_RESULT", "The " + kind.language + " session sent an answer that could not be read", "Open the session again; if it keeps happening, report it with the step's code.");
    }

    /** JSON with every character above 126 written as \\uXXXX, so it passes any code page unchanged. */
    static String ascii(String json) {
        StringBuilder s = new StringBuilder(json.length());
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c < 127) s.append(c); else s.append(String.format("\\u%04x", (int) c));
        }
        return s.toString();
    }

    /** Each UTF-16 character as 4 hex digits (what the Windows Script Host start files read and write). */
    static String hex(String text) {
        StringBuilder s = new StringBuilder(text.length() * 4);
        for (int i = 0; i < text.length(); i++) s.append(String.format("%04x", (int) text.charAt(i)));
        return s.toString();
    }

    static String unhex(String hex) {
        StringBuilder s = new StringBuilder(hex.length() / 4);
        for (int i = 0; i + 4 <= hex.length(); i += 4) s.append((char) Integer.parseInt(hex.substring(i, i + 4), 16));
        return s.toString();
    }

    boolean alive() { return process.isAlive(); }

    /** Asks the program to end, then stops it and every process it started, and deletes the start file. */
    @Override public void close() {
        if (process.isAlive()) {
            try {
                synchronized (stdin) {
                    stdin.write(kind == Kind.VBSCRIPT ? encode(Map.of("$fields", List.of("quit"))) : encode(Map.of("op", "quit")));
                    stdin.write(kind.hex() ? "\r\n" : "\n");
                    stdin.flush();
                }
                process.waitFor(2, TimeUnit.SECONDS);
            } catch (IOException ignored) {
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        if (process.isAlive()) {
            List<ProcessHandle> tree = process.descendants().toList();
            for (int i = tree.size() - 1; i >= 0; i--) tree.get(i).destroyForcibly();
            process.destroyForcibly();
            try { process.waitFor(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        try { stdin.close(); } catch (IOException ignored) { }
        deleteQuietly(boot);
    }

    static void deleteQuietly(Path p) {
        if (p != null) try { Files.deleteIfExists(p); } catch (IOException ignored) { }
    }
}
