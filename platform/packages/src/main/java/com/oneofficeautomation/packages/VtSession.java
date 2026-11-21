package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionException;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A VT100/ANSI host, reached over SSH ({@link VtSshSession}) or Telnet ({@link VtTelnetSession}). It answers the same
 * engine commands as the x3270 process (Ascii, MoveCursor, String, Enter, PF(n), Wait...), so every Terminal action
 * works on it unchanged. VT hosts have no keyboard lock: "wait for the host" means wait until it stops sending output.
 * Moving the cursor sends arrow keys, which only suits full-screen programs, not a shell prompt.
 */
abstract class VtSession extends TerminalPackage.Session {
    /** Output must pause this long before the host counts as done answering. */
    static final long QUIET_MS = 250;
    /** When the host sends nothing back after a key, stop waiting after this long. */
    static final long NO_ANSWER_MS = 1000;

    /** The terminal kinds a VT host may be told it is talking to (the name sent to the host). */
    static final List<String> EMULATIONS = List.of("vt100", "vt220", "xterm", "ansi", "linux", "scoansi");
    /** Text encodings on the line: UTF-8, a single-byte (ANSI) code page, or a double-byte (DBCS) one such as Shift-JIS. */
    static final List<String> ENCODINGS = List.of("utf-8", "ansi", "dbcs");

    final VtScreen screen;
    /** The terminal kind (one of {@link #EMULATIONS}); it decides which bytes the function and editing keys send. */
    final String emulation;
    final Charset charset;
    private final OutputStream toHost;
    private final Object signal = new Object();
    private volatile long lastOutput = System.nanoTime(), lastSent = System.nanoTime(), outputs, sentMark;
    private volatile boolean ended;
    /** Where MoveCursor put the cursor, until the host has caught up; null to use the screen cursor. */
    private int[] intended;

    VtSession(InputStream fromHost, OutputStream toHost, VtScreen screen, String emulation, Charset charset, String threadName) {
        this.toHost = toHost; this.screen = screen; this.emulation = emulation; this.charset = charset;
        Thread reader = new Thread(() -> read(fromHost), threadName);
        reader.setDaemon(true);
        reader.start();
    }

    /** True while the connection is open. */
    abstract boolean connected();

    /** Closes the connection. */
    abstract void disconnect();

    private void read(InputStream fromHost) {
        char[] buf = new char[8192];
        try (Reader r = new InputStreamReader(fromHost, charset)) {
            for (int n; (n = r.read(buf)) >= 0; ) {
                screen.feed(new String(buf, 0, n));
                String reply = screen.takeReplies();
                if (!reply.isEmpty()) synchronized (toHost) { toHost.write(reply.getBytes(StandardCharsets.ISO_8859_1)); toHost.flush(); }
                synchronized (signal) { lastOutput = System.nanoTime(); outputs++; signal.notifyAll(); }
            }
        } catch (IOException ignored) {
            // the connection closed; the last screen stays readable
        } finally {
            synchronized (signal) { ended = true; signal.notifyAll(); }
        }
    }

    /** True once the host has closed the connection (the last screen stays readable). */
    boolean ended() { return ended; }

    private void send(String s) {
        if (ended || !connected()) throw new ActionException("TERMINAL.ENDED", "The host closed the connection", "Connect again; the host may have signed the session out.");
        try {
            synchronized (toHost) { toHost.write(s.getBytes(charset)); toHost.flush(); }
        } catch (IOException e) { throw new ActionException("TERMINAL.IO_ERROR", e.getMessage(), "Check the network connection to the host, then connect again.", true); }
        synchronized (signal) { lastSent = System.nanoTime(); sentMark = outputs; }
    }

    private static final Pattern ASCII = Pattern.compile("Ascii\\((\\d+),(\\d+),(\\d+)\\)");
    private static final Pattern MOVE = Pattern.compile("MoveCursor\\((\\d+),(\\d+)\\)");
    private static final Pattern WAIT = Pattern.compile("Wait\\((\\d+),(\\w+)\\)");
    private static final Pattern PF = Pattern.compile("PF\\((\\d+)\\)");
    private static final Pattern CTRL = Pattern.compile("Ctrl\\(([A-Z@\\[\\\\\\]^_])\\)");
    private static final Pattern SEQ = Pattern.compile("Seq\\(([0-9a-f]+)\\)");
    /** Escape sequences for PF5 to PF20 (the VT220 function keys F5 to F20). */
    private static final String[] FKEYS = {"15", "17", "18", "19", "20", "21", "23", "24", "25", "26", "28", "29", "31", "32", "33", "34"};

    @Override synchronized List<String> cmd(String action) {
        Matcher m;
        if (action.equals("Ascii()")) return screen.lines();
        if ((m = ASCII.matcher(action)).matches()) return List.of(screen.text(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))));
        if (action.equals("Query(Cursor)")) { int[] c = screen.cursor(); return List.of(c[0] + " " + c[1]); }
        if ((m = MOVE.matcher(action)).matches()) { moveTo(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))); return List.of(); }
        if ((m = WAIT.matcher(action)).matches()) { waitFor(Integer.parseInt(m.group(1)), m.group(2)); return List.of(); }
        if (action.startsWith("String(\"") && action.endsWith("\")")) {
            send(unquote(action.substring(8, action.length() - 2)));
            intended = null;
            return List.of();
        }
        if (action.equals("EraseEOF")) {
            int[] at = position();
            erase(screen.text(at[0], at[1], screen.cols - at[1]).stripTrailing().length());
            return List.of();
        }
        if (action.equals("Quit")) { disconnect(); return List.of(); }
        if (action.equals("Reset")) return List.of();
        String keys = keys(action, emulation);
        if (keys == null) throw new ActionException("TERMINAL.NOT_ON_VT", action + " is a 3270 command; VT hosts have no such key",
                "Use keys a VT host understands: Enter, Tab, BackTab, arrows, Home, End, PageUp, PageDown, BackSpace, Delete, Insert, Escape, Ctrl+C, PF1-PF20.");
        send(keys);
        intended = null;
        return List.of();
    }

    @Override TerminalPackage.Snapshot snapshot() {
        int[] c = screen.cursor();
        return new TerminalPackage.Snapshot(screen.lines(), c[0], c[1], ended || !connected());
    }

    /** The bytes a key sends on a VT100/VT220 terminal. */
    static String keys(String action) { return keys(action, "vt100"); }

    /**
     * The bytes a key sends on the given terminal kind: the Linux console and SCO ANSI terminals send their own codes for
     * the function keys (and SCO ANSI for Home, End, Page Up, Page Down and Insert); the others send VT220 codes.
     */
    static String keys(String action, String emulation) {
        Matcher m;
        if ((m = SEQ.matcher(action)).matches()) return new String(java.util.HexFormat.of().parseHex(m.group(1)), StandardCharsets.UTF_8);
        boolean sco = "scoansi".equals(emulation), linux = "linux".equals(emulation);
        if ((m = PF.matcher(action)).matches()) {
            int n = Integer.parseInt(m.group(1));
            if (n < 1) return null;
            // SCO ANSI: F1 = ESC [ M ... F12 = ESC [ X; PF13 to PF20 are Shift+F1 to Shift+F8 (ESC [ Y, ESC [ Z, ESC [ a ...)
            if (sco) return n <= 12 ? "\033[" + (char) ('M' + n - 1) : n <= 20 ? "\033[" + "YZabcdefghij".charAt(n - 13) : null;
            if (linux && n <= 5) return "\033[[" + (char) ('A' + n - 1);
            if (n <= 4) return "\033O" + (char) ('P' + n - 1);
            return n <= 20 ? "\033[" + FKEYS[n - 5] + "~" : null;
        }
        if ((m = CTRL.matcher(action)).matches()) return String.valueOf((char) (m.group(1).charAt(0) - '@'));
        if (sco) {
            switch (action) {
                case "Home" -> { return "\033[H"; }
                case "End", "FieldEnd" -> { return "\033[F"; }
                case "PageUp" -> { return "\033[I"; }
                case "PageDown" -> { return "\033[G"; }
                case "Insert" -> { return "\033[L"; }
                case "Delete" -> { return "\177"; }
                case "BackSpace" -> { return "\b"; }
                default -> { }
            }
        }
        if (linux) {
            switch (action) {
                case "Home" -> { return "\033[1~"; }
                case "End", "FieldEnd" -> { return "\033[4~"; }
                default -> { }
            }
        }
        return switch (action) {
            case "Enter" -> "\r"; case "Newline" -> "\n"; case "Tab" -> "\t"; case "BackTab" -> "\033[Z";
            case "Up" -> "\033[A"; case "Down" -> "\033[B"; case "Right" -> "\033[C"; case "Left" -> "\033[D";
            case "Home" -> "\033[H"; case "End", "FieldEnd" -> "\033[F"; case "PageUp" -> "\033[5~"; case "PageDown" -> "\033[6~";
            case "BackSpace" -> "\177"; case "Delete" -> "\033[3~"; case "Insert" -> "\033[2~"; case "Escape" -> "\033";
            default -> null;
        };
    }

    private int[] position() { return intended != null ? intended : screen.cursor(); }

    /** Moves the host's cursor with arrow keys, from where it is (or was last sent) to row r, column c (0-based). */
    private void moveTo(int r, int c) {
        int[] from = position();
        StringBuilder b = new StringBuilder();
        b.append((r < from[0] ? "\033[A" : "\033[B").repeat(Math.abs(r - from[0])));
        b.append((c < from[1] ? "\033[D" : "\033[C").repeat(Math.abs(c - from[1])));
        if (b.length() > 0) send(b.toString());
        intended = new int[]{r, c};
    }

    /** Deletes n characters at the cursor with the Delete key (nothing is sent when n is 0, so an empty prompt is never closed). */
    void erase(int n) { if (n > 0) send(keys("Delete", emulation).repeat(n)); }

    private static String unquote(String q) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < q.length(); i++) {
            char c = q.charAt(i);
            if (c == '\\' && i + 1 < q.length()) c = q.charAt(++i);
            b.append(c);
        }
        return b.toString();
    }

    private void waitFor(int seconds, String what) {
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        switch (what) {
            case "Seconds" -> { sleepUntil(end); return; }
            case "Output" -> {
                long seen = outputs;
                synchronized (signal) {
                    while (outputs == seen && !ended) if (!pause(end)) throw timedOut(seconds, "sent nothing new");
                }
            }
            default -> { }
        }
        // InputField, Unlock, 3270Mode and after Output: wait until the host has answered (or plainly will not) and gone quiet.
        synchronized (signal) {
            while (!ended) {
                long now = System.nanoTime();
                boolean answered = outputs > sentMark || now - lastSent > NO_ANSWER_MS * 1_000_000;
                if (answered && now - lastOutput >= QUIET_MS * 1_000_000) return;
                if (!pause(end)) throw timedOut(seconds, "kept sending output");
            }
        }
    }

    /** Waits on the signal for up to 50 ms; false once the deadline has passed. */
    private boolean pause(long end) {
        if (System.nanoTime() > end) return false;
        try { signal.wait(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new ActionException("TERMINAL.INTERRUPTED", "Stopped while waiting for the host", "The run was stopped before this step finished. Run the agent again when it should go on."); }
        return true;
    }

    private void sleepUntil(long end) {
        synchronized (signal) { while (pause(end)) { /* just wait */ } }
    }

    private static ActionException timedOut(int seconds, String what) {
        return new ActionException("TERMINAL.COMMAND_FAILED", "Wait timed out: the host " + what + " for " + seconds + " s", "Wait for specific text instead, or allow more time.");
    }

    @Override public void close() { closeScreenWindow(); disconnect(); }

    /** The terminal name told to the host. */
    static String termName(String emulation) {
        String e = emulation == null || emulation.isBlank() ? "vt100" : emulation.trim().toLowerCase(Locale.ROOT).replace(" ", "").replace("-", "");
        if (e.equals("sco") || e.equals("scoansi")) e = "scoansi";
        if (!EMULATIONS.contains(e))
            throw new ActionException("TERMINAL.BAD_EMULATION", "Unknown emulation '" + emulation + "'", "Use " + String.join(", ", EMULATIONS) + ".");
        return e;
    }

    /**
     * The character set on the line: UTF-8 (the default), a single-byte code page for ansi (Windows-1252 when none is
     * given), or a double-byte one for dbcs (Shift-JIS, 932, when none is given).
     */
    static Charset charset(String encoding, String codePage) {
        String e = encoding == null || encoding.isBlank() ? "utf-8" : encoding.trim().toLowerCase(Locale.ROOT).replace("_", "-");
        if (e.equals("utf8")) e = "utf-8";
        if (!ENCODINGS.contains(e))
            throw new ActionException("TERMINAL.BAD_ENCODING", "Unknown encoding '" + encoding + "'", "Use utf-8, ansi (a single-byte code page) or dbcs (a double-byte code page such as Shift-JIS).");
        if (e.equals("utf-8")) return StandardCharsets.UTF_8;
        String cp = codePage == null || codePage.isBlank() ? (e.equals("ansi") ? "windows-1252" : "windows-31j") : codePage.trim();
        String digits = cp.replaceAll("\\D", "");
        List<String> names = digits.equals("932") ? List.of("windows-31j", "Shift_JIS") : digits.isEmpty() ? List.of(cp)
                : List.of(cp, "windows-" + digits, "cp" + digits, "x-windows-" + digits, "x-IBM" + digits, "IBM" + digits, "ISO-8859-" + digits);
        for (String name : names) {
            try {
                Charset c = Charset.forName(name);
                boolean single = c.newEncoder().maxBytesPerChar() == 1;
                if (single == e.equals("ansi")) return c;
            } catch (RuntimeException ignored) {
                // try the next spelling
            }
        }
        throw new ActionException("TERMINAL.BAD_CODE_PAGE", "Code page '" + codePage + "' is not available as a " + (e.equals("ansi") ? "single-byte" : "double-byte") + " encoding",
                e.equals("ansi") ? "Use a single-byte code page such as 1252, 1250, 437 or 850." : "Use a double-byte code page such as 932 (Japanese Shift-JIS), 936, 949 or 950.");
    }
}
