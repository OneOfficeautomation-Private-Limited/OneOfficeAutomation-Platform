package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Terminal automation: IBM mainframe (TN3270) hosts through the open-source x3270 scripting engine
 * (s3270 on Linux/macOS, ws3270 from the wc3270 installer on Windows), IBM i (TN5250) hosts through
 * {@link Tn5250Session}, and VT100/ANSI, Linux and SCO ANSI hosts over SSH or Telnet through {@link VtSession}. Rows and columns are 1-based, as on screen.
 */
@OoaPackage(id = "ooa.terminal", name = "Terminal emulator", version = "1.2.0",
        description = "Connect to IBM mainframe 3270 screens, IBM i (AS/400) 5250 screens or VT100/ANSI hosts over SSH, type into fields, press Enter and function keys, and read screen text. 3270 needs the free wc3270 engine on the runner (wc3270 installer); 5250 and SSH need nothing.")
public final class TerminalPackage {

    static String exe() {
        String env = System.getenv("OOA_S3270");
        if (env != null && !env.isBlank()) return env;
        if (ProcessRunner.WINDOWS) for (String p : List.of("C:\\Program Files\\wc3270\\ws3270.exe", "C:\\Program Files (x86)\\wc3270\\ws3270.exe"))
            if (Files.isRegularFile(Path.of(p))) return p;
        return "s3270";
    }

    /**
     * True when this computer has the 3270 engine (ws3270 from the free wc3270 installer, s3270 on the PATH, or
     * OOA_S3270); 5250 and VT/SSH hosts need none. Studio's Problems check uses it to warn before a run (T2).
     */
    public static boolean engine3270Present() {
        String e = exe();
        if (!e.equals("s3270")) return Files.isRegularFile(Path.of(e));
        String path = System.getenv("PATH");
        if (path == null) return false;
        for (String dir : path.split(java.io.File.pathSeparator))
            for (String name : List.of("s3270", "s3270.exe", "ws3270.exe"))
                try { if (!dir.isBlank() && Files.isRegularFile(Path.of(dir.strip(), name))) return true; } catch (RuntimeException ignored) { }
        return false;
    }

    /** One s3270 process: send an action line, read data lines until "ok" or "error". */
    public static class Session implements AutoCloseable {
        final Process proc; final BufferedWriter in; final BufferedReader out;
        /** Friendly key names set with Set key mapping (upper-case name to key). */
        final Map<String, String> keyAliases = new java.util.concurrent.ConcurrentHashMap<>();
        /** The host this session talks to (shown in the screen window's title). */
        volatile String host = "";
        /** The prompt the host shows when it is ready for the next command, set on Connect; null for a shell prompt. */
        volatile java.util.regex.Pattern prompt;
        /** The live screen window of an attended run (Show terminal), or null. */
        volatile TerminalScreenWindow window;
        /** True for VT100/ANSI hosts (SSH or Telnet), which take escape sequences instead of 3270 keys. */
        boolean isVt() { return this instanceof VtSession; }
        /** For engines that answer the commands themselves instead of through a process ({@link VtSession}). */
        Session() { proc = null; in = null; out = null; }
        Session(Process p) { this(p, new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8), new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8)); }
        /** Also used by tests with an in-memory engine (no process). */
        Session(Process p, Writer w, Reader r) { proc = p; in = new BufferedWriter(w); out = new BufferedReader(r); }
        synchronized List<String> cmd(String action) {
            try {
                in.write(action); in.newLine(); in.flush();
                List<String> data = new ArrayList<>();
                String prev = null;
                for (String line; (line = out.readLine()) != null; ) {
                    if (line.equals("ok")) return data;
                    if (line.equals("error")) throw new ActionException("TERMINAL.COMMAND_FAILED", action.replaceAll("String\\(.*\\)", "String(****)") + " failed: " + String.join(" ", data).trim(),
                            "Check the connection and that the cursor is in an input field.");
                    if (line.startsWith("data: ")) data.add(line.substring(6)); else if (line.equals("data:")) data.add("");
                    prev = line;
                }
                throw new ActionException("TERMINAL.ENDED", "The terminal engine stopped unexpectedly", "Check the host address and network.");
            } catch (IOException e) { throw new ActionException("TERMINAL.IO_ERROR", e.getMessage(), "Check that the file or folder exists, is not open in another program, and that the runner's account may read and write it.", true); }
        }
        /** The current screen and cursor, for the screen window; engines that keep the screen themselves read it without waiting for a step. */
        Snapshot snapshot() {
            List<String> lines = cmd("Ascii()");
            int[] c = cursor(this);
            return new Snapshot(lines, c[0] - 1, c[1] - 1, false);
        }
        /** Closes the screen window, when one is open. */
        final void closeScreenWindow() {
            TerminalScreenWindow w = window;
            window = null;
            if (w != null) w.close();
        }
        @Override public void close() {
            closeScreenWindow();
            try { cmd("Quit"); } catch (RuntimeException ignored) { }
            if (proc == null) return;
            try { if (!proc.waitFor(3, TimeUnit.SECONDS)) proc.destroyForcibly(); } catch (InterruptedException e) { proc.destroyForcibly(); Thread.currentThread().interrupt(); }
        }
    }

    /** What the screen shows: its rows, the cursor (0-based row and column) and whether the host has closed the connection. */
    record Snapshot(List<String> lines, int row, int column, boolean ended) { }

    static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) { if (c == '"' || c == '\\') b.append('\\'); if (c >= 32) b.append(c); }
        return b.append('"').toString();
    }

    private static Session s(ActionContext ctx, String name) { return ctx.session(name, Session.class); }

    /** Test hook: when set, Connect uses it (with the engine command line) instead of starting s3270. */
    interface EngineStarter { Session start(List<String> command) throws IOException; }
    static volatile EngineStarter testStarter;

    private static final String D_SESSION = "Session name.";
    private static final String D_WAIT = "Seconds to wait for the host to unlock the keyboard after the key.";

    private static final String VT = "terminal_type=vt-ssh|vt-telnet", SSH = "terminal_type=vt-ssh", BLOCK = "terminal_type=tn3270e|tn3270|tn5250|tn5250e";
    /** The kinds of host Connect reaches. */
    static final List<String> TYPES = List.of("tn3270e", "tn3270", "tn5250", "tn5250e", "vt-ssh", "vt-telnet");
    /** 3270 screen models (an -E model also takes colours and other extended attributes); 5250 displays follow in {@link Tn5250Session#MODELS}. */
    static final java.util.regex.Pattern MODEL_3270 = java.util.regex.Pattern.compile("327[89]-[2-5](-E)?");

    @Action(id = "connect", name = "Connect", category = "Terminal", timeoutSeconds = 120, capabilities = "network", description = "Connect to an IBM 3270 or 5250 host, or to a VT100/ANSI, Linux or SCO ANSI host over SSH or Telnet, and wait for the first screen. 3270 needs the free wc3270 engine installed on the runner; the others need nothing.",
            panel = "host, port, terminal_type, emulation, tls, model, code_page, encoding, user, password, [Sign in with a key file: key_file, key_passphrase], [Ask for a specific device name: lu_name], [Wait for text on the first screen: wait_for_text], show_window, session"
                    + " | prompt, connect_timeout_seconds, wait_for_input_field, host_key_fingerprint, auto_wrap, device_attributes, screen_rows, screen_columns")
    public Map<String, Object> connect(ActionContext ctx,
            @Input(name = "host", type = OoaType.STRING, acceptsCredential = true, description = "Host name or address, typed or from the vault.") String host,
            @Input(name = "port", type = OoaType.NUMBER, required = false, min = 1, max = 65535, description = "Port; 23 for 3270, 5250 and Telnet (992 is common with TLS) and 22 for SSH when empty.") Integer port,
            @Input(name = "tls", type = OoaType.BOOLEAN, required = false, defaultValue = "false", visibleWhen = BLOCK, description = "Use a TLS-encrypted connection.") boolean tls,
            @Input(name = "model", type = OoaType.STRING, required = false, defaultValue = "\"3279-2\"", enumValues = {"3279-2", "3279-3", "3279-4", "3279-5", "3278-2", "3278-3", "3278-4", "3278-5",
                    "3279-2-E", "3279-3-E", "3279-4-E", "3279-5-E", "3278-2-E", "3278-3-E", "3278-4-E", "3278-5-E",
                    "3179-2", "3180-2", "3196-A1", "3477-FC", "3477-FG", "3486-BA", "3487-HA", "3487-HC", "5251-11", "5291-1", "5292-2"}, visibleWhen = BLOCK,
                    description = "Screen model. 3270: 2 = 24x80, 3 = 32x80, 4 = 43x80, 5 = 27x132, 3278 is monochrome and -E adds extended attributes (colours, highlighting). 5250: 3477-FC, 3477-FG and 3180-2 are 27x132, the others 24x80.") String model,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = D_SESSION) String session,
            @Input(name = "terminal_type", type = OoaType.STRING, required = false, defaultValue = "\"tn3270e\"", enumValues = {"tn3270e", "tn3270", "tn5250", "tn5250e", "vt-ssh", "vt-telnet"},
                    description = "tn3270e (extended 3270, the usual mainframe choice) or plain tn3270; tn5250 or tn5250e (extended: tells the host the device, keyboard and code page) for IBM i hosts; vt-ssh or vt-telnet for VT100/ANSI, Linux or SCO ANSI hosts.") String terminalType,
            @Input(name = "connect_timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "30", description = "Seconds to wait for the connection and the first screen.") int connectTimeout,
            @Input(name = "lu_name", type = OoaType.STRING, required = false, visibleWhen = BLOCK, description = "Device name to request from the host (3270 logical unit, or 5250 display device); any free one when empty.") String luName,
            @Input(name = "code_page", type = OoaType.STRING, required = false, example = "cp037",
                    description = "Code page. 3270 and 5250: cp037 (US, Canada), cp273 (Germany, Austria), cp277 (Denmark, Norway), cp278 (Finland, Sweden), cp280 (Italy), cp284 (Spain), cp285 (UK), cp297 (France), cp500 (international), cp1047, or cp1140 to cp1149 (with the euro); the engine default (cp037) when empty. VT with ansi or dbcs encoding: e.g. 1252 or 932.") String codePage,
            @Input(name = "wait_for_input_field", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Wait until the first screen has a field to type into (on VT hosts: until the host stops sending); turn off for hosts that show a read-only banner first.") boolean waitForInput,
            @Input(name = "wait_for_text", type = OoaType.STRING, required = false, example = "USERID", description = "Text the first screen must show (e.g. a logon prompt) before the agent continues; no check when empty.") String waitText,
            @Input(name = "user", type = OoaType.STRING, required = false, acceptsCredential = true, visibleWhen = SSH, description = "SSH user name, typed or from the vault.") String user,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false, visibleWhen = SSH, description = "SSH password from the vault; leave empty when signing in with a key file.") Object password,
            @Input(name = "key_file", type = OoaType.FILE, required = false, visibleWhen = SSH, description = "Private key file for SSH sign-in (instead of, or as well as, a password).") String keyFile,
            @Input(name = "key_passphrase", type = OoaType.CREDENTIAL, required = false, visibleWhen = SSH, description = "Passphrase of the key file, when it has one.") Object keyPassphrase,
            @Input(name = "host_key_fingerprint", type = OoaType.STRING, required = false, example = "SHA256:...", visibleWhen = SSH, description = "Expected SSH host fingerprint; the connection stops when the host shows a different one. Strongly recommended.") String fingerprint,
            @Input(name = "emulation", type = OoaType.STRING, required = false, defaultValue = "\"vt100\"", enumValues = {"vt100", "vt220", "xterm", "ansi", "linux", "scoansi"}, visibleWhen = VT,
                    description = "Terminal kind told to the host; it decides which control codes the host sends and which codes the function keys send (linux and scoansi have their own).") String emulation,
            @Input(name = "screen_rows", type = OoaType.NUMBER, required = false, defaultValue = "24", min = 5, max = 255, visibleWhen = VT, description = "Screen height in rows for VT hosts.") int screenRows,
            @Input(name = "screen_columns", type = OoaType.NUMBER, required = false, defaultValue = "80", min = 20, max = 255, visibleWhen = VT, description = "Screen width in columns for VT hosts.") int screenCols,
            @Input(name = "encoding", type = OoaType.STRING, required = false, defaultValue = "\"utf-8\"", enumValues = {"utf-8", "ansi", "dbcs"}, visibleWhen = VT,
                    description = "Text encoding on VT hosts: utf-8, ansi (a single-byte code page, Windows-1252 unless code_page says otherwise) or dbcs (a double-byte one, Japanese Shift-JIS 932 unless code_page says otherwise).") String encoding,
            @Input(name = "device_attributes", type = OoaType.STRING, required = false, example = "\\e[?62;1;6c", visibleWhen = VT,
                    description = "Answer sent when a VT host asks which terminal this is, e.g. \\e[?62;1;6c for a VT220; the VT100 answer when empty.") String deviceAttributes,
            @Input(name = "auto_wrap", type = OoaType.BOOLEAN, required = false, defaultValue = "true", visibleWhen = VT, description = "Text that reaches the right edge continues on the next row; when off it stays on the last column.") boolean autoWrap,
            @Input(name = "prompt", type = OoaType.STRING, required = false, example = "$",
                    description = "The prompt the host shows when it is ready for the next command, e.g. $ or ===> (re: and a regular expression for a pattern); later steps can wait for it.") String prompt,
            @Input(name = "show_window", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Show a window with the live screen while the agent works (attended runs on a desktop; ignored without one).") boolean showWindow) {
        if (host == null || !host.matches("^[A-Za-z0-9.-]{1,253}$")) throw new ActionException("TERMINAL.BAD_HOST", "Invalid host '" + host + "'", "Give a host name or IP address (letters, digits, . - and :).");
        String type = terminalType == null || terminalType.isBlank() ? "tn3270e" : terminalType.trim().toLowerCase(Locale.ROOT);
        if (!TYPES.contains(type))
            throw new ActionException("TERMINAL.UNSUPPORTED_TYPE", "Terminal type '" + terminalType + "' is not supported", "Use tn3270e or tn3270 for IBM 3270 hosts, tn5250 or tn5250e for IBM i hosts, or vt-ssh or vt-telnet for VT100/ANSI, Linux and SCO ANSI hosts.");
        int p = port == null ? (type.equals("vt-ssh") ? 22 : 23) : port;
        if (p < 1 || p > 65535) throw new ActionException("TERMINAL.BAD_PORT", "Invalid port " + p, "Use 23 for telnet, 992 for TLS or 22 for SSH.");
        java.util.regex.Pattern promptPattern = promptPattern(prompt);
        Map<String, Object> out;
        if (type.startsWith("vt-")) out = connectVt(ctx, type, host, p, session, connectTimeout, waitForInput, waitText, user, password, keyFile, keyPassphrase, fingerprint, emulation, screenRows, screenCols,
                encoding, codePage, deviceAttributes, autoWrap);
        else {
            if (luName != null && !luName.isBlank() && !luName.matches("^[A-Za-z0-9#@$._-]{1,16}$")) throw new ActionException("TERMINAL.BAD_LU", "Invalid LU name '" + luName + "'", "Give the LU name as the host administrator gave it (letters and digits).");
            if (codePage != null && !codePage.isBlank() && !codePage.matches("^[A-Za-z0-9_-]{1,32}$")) throw new ActionException("TERMINAL.BAD_CODE_PAGE", "Invalid code page '" + codePage + "'", "Example: cp037.");
            int wait = Math.max(1, connectTimeout <= 0 ? 30 : connectTimeout);
            if (type.startsWith("tn5250")) {
                Session t = Tn5250Session.open(host, p, tls, Tn5250Session.termType(model), luName == null || luName.isBlank() ? null : luName.trim(),
                        Tn5250Session.charset(codePage), (int) Math.min(600_000L, wait * 1000L), type.equals("tn5250e") ? (codePage == null ? "" : codePage) : null);
                t.host = host;
                out = started(ctx, t, session, wait, waitForInput ? "InputField" : "3270Mode", waitText);
            } else out = connect3270(ctx, type, host, p, tls, model, session, wait, luName, codePage, waitForInput, waitText);
        }
        Session t = s(ctx, session);
        t.prompt = promptPattern;
        if (showWindow) openWindow(ctx, session, t, false);
        return out;
    }

    /** Earlier signature, kept for callers written before Telnet, encodings, the session prompt and the screen window. */
    public Map<String, Object> connect(ActionContext ctx, String host, Integer port, boolean tls, String model, String session, String terminalType, int connectTimeout,
                                       String luName, String codePage, boolean waitForInput, String waitText, String user, Object password, String keyFile, Object keyPassphrase,
                                       String fingerprint, String emulation, int screenRows, int screenCols) {
        return connect(ctx, host, port, tls, model, session, terminalType, connectTimeout, luName, codePage, waitForInput, waitText, user, password, keyFile, keyPassphrase,
                fingerprint, emulation, screenRows, screenCols, "utf-8", null, true, null, false);
    }

    private Map<String, Object> connect3270(ActionContext ctx, String type, String host, int p, boolean tls, String model, String session, int wait,
                                            String luName, String codePage, boolean waitForInput, String waitText) {
        String m = model == null || model.isBlank() ? "3279-2" : model.trim().toUpperCase(Locale.ROOT);
        if (!MODEL_3270.matcher(m).matches()) throw new ActionException("TERMINAL.BAD_MODEL", "Model '" + model + "' is not a 3270 display",
                "Use 3278-n or 3279-n with n from 2 to 5, with -E for extended attributes (for example 3279-2-E); the 5250 models need terminal type tn5250.");
        List<String> command = new ArrayList<>(List.of(exe(), "-model", m));
        if (codePage != null && !codePage.isBlank()) { command.add("-codepage"); command.add(codePage.trim()); }
        Session t;
        try {
            EngineStarter hook = testStarter;
            t = hook != null ? hook.start(command) : new Session(new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start());
        } catch (IOException e) { throw new ActionException("TERMINAL.NOT_INSTALLED", "The x3270 terminal engine is not installed", "Install wc3270 (Windows) or s3270, or set OOA_S3270 to its path."); }
        t.host = host;
        String target = (tls ? "L:" : "") + (type.equals("tn3270") ? "N:" : "") + (luName == null || luName.isBlank() ? "" : luName.trim() + "@") + host + ":" + p;
        try {
            t.cmd("Connect(" + target + ")");
            t.cmd("Wait(" + wait + "," + (waitForInput ? "InputField" : "3270Mode") + ")");
        } catch (RuntimeException e) { t.close(); throw e; }
        ctx.sessions().put(session, t);
        if (waitText != null && !waitText.isEmpty()) {
            try { waitForText(ctx, waitText, wait, session, null, null, true, false, true, 500); }
            catch (RuntimeException e) { ctx.sessions().remove(session); t.close(); throw e; }
        }
        return Map.of();
    }

    /**
     * A prompt as Connect takes it: plain text the line before the cursor ends with (blanks after it allowed), or
     * re: and a regular expression; null when empty.
     */
    static java.util.regex.Pattern promptPattern(String prompt) {
        if (prompt == null || prompt.isBlank()) return null;
        String p = prompt.strip();
        try {
            if (p.regionMatches(true, 0, "re:", 0, 3)) return java.util.regex.Pattern.compile(p.substring(3));
            return java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(p) + "\\s*$");
        } catch (java.util.regex.PatternSyntaxException e) {
            throw new ActionException("TERMINAL.BAD_PATTERN", "Invalid prompt pattern: " + e.getDescription(), "Write the prompt as plain text (e.g. $), or re: and a regular expression such as re:[$#>]\\s*$.");
        }
    }

    /** Earlier signature, kept for callers written before the extra connect options. */
    public Map<String, Object> connect(ActionContext ctx, String host, int port, boolean tls, String model, String session) {
        return connect(ctx, host, port, tls, model, session, "tn3270e", 30, null, null, true, null);
    }

    /** Earlier signature, kept for callers written before SSH (VT) hosts. */
    public Map<String, Object> connect(ActionContext ctx, String host, int port, boolean tls, String model, String session, String terminalType,
                                       int connectTimeout, String luName, String codePage, boolean waitForInput, String waitText) {
        return connect(ctx, host, port, tls, model, session, terminalType, connectTimeout, luName, codePage, waitForInput, waitText,
                null, null, null, null, null, "vt100", 24, 80);
    }

    private Map<String, Object> connectVt(ActionContext ctx, String type, String host, int port, String session, int connectTimeout, boolean waitForInput, String waitText,
                                          String user, Object password, String keyFile, Object keyPassphrase, String fingerprint, String emulation, int screenRows, int screenCols,
                                          String encoding, String codePage, String deviceAttributes, boolean autoWrap) {
        boolean ssh = type.equals("vt-ssh");
        String term = VtSession.termName(emulation);
        java.nio.charset.Charset cs = VtSession.charset(encoding, codePage);
        if (screenRows < 5 || screenRows > 255 || screenCols < 20 || screenCols > 255)
            throw new ActionException("TERMINAL.BAD_SCREEN_SIZE", "Screen size " + screenRows + " x " + screenCols + " is out of range", "Use 5-255 rows and 20-255 columns; 24 x 80 suits most hosts.");
        VtScreen screen = new VtScreen(screenRows, screenCols);
        screen.autoWrap(autoWrap);
        screen.deviceAttributes(deviceAnswer(deviceAttributes));
        int wait = Math.max(1, connectTimeout <= 0 ? 30 : connectTimeout);
        int timeoutMs = (int) Math.min(600_000L, wait * 1000L);
        Session t;
        if (ssh) {
            if (user == null || user.isBlank()) throw new ActionException("TERMINAL.NO_USER", "SSH hosts need a user name", "Fill in user.");
            boolean hasKey = keyFile != null && !keyFile.isBlank();
            String pw = password instanceof SecureString ss ? ss.reveal() : password == null ? null : com.oneofficeautomation.runner.Values.text(password);
            if ((pw == null || pw.isEmpty()) && !hasKey) throw new ActionException("TERMINAL.NO_SIGN_IN", "Give a password or a key file to sign in to " + host, "Fill in password (a Credential) or key_file.");
            String kp = keyPassphrase instanceof SecureString ks ? ks.reveal() : null;
            t = VtSshSession.open(host, port, user.strip(), pw == null || pw.isEmpty() ? null : pw, hasKey ? ctx.resolvePath(keyFile) : null, kp, fingerprint,
                    term, screen, cs, timeoutMs, ctx::warn);
        } else {
            ctx.warn("Telnet sends what is typed, passwords included, without encryption; use vt-ssh where the host offers SSH.");
            t = VtTelnetSession.open(host, port, term, screen, cs, timeoutMs);
        }
        t.host = host;
        return started(ctx, t, session, wait, waitForInput ? "InputField" : null, waitText);
    }

    /** The Device Attributes answer as typed (\e or ^[ for Escape allowed), checked; null when empty. */
    static String deviceAnswer(String typed) {
        if (typed == null || typed.isBlank()) return null;
        String s = typed.strip();
        String answer = s.contains("\\") || s.contains("^") ? escapeSequence(s) : s;
        if (answer.length() > 64 || !answer.chars().allMatch(c -> c == 27 || (c >= 32 && c < 127)))
            throw new ActionException("TERMINAL.BAD_DEVICE_ANSWER", "The device answer must be up to 64 plain characters, with \\e for Escape",
                    "Write it as the host expects, e.g. \\e[?62;1;6c for a VT220, or leave it empty for the VT100 answer.");
        return answer;
    }

    /** After an SSH or 5250 connection: wait for the first screen (what: an engine Wait condition, or null), and its text when asked, then keep the session. */
    private Map<String, Object> started(ActionContext ctx, Session t, String session, int wait, String what, String waitText) {
        try { if (what != null) t.cmd("Wait(" + wait + "," + what + ")"); }
        catch (RuntimeException e) { t.close(); throw e; }
        ctx.sessions().put(session, t);
        if (waitText != null && !waitText.isEmpty()) {
            try { waitForText(ctx, waitText, wait, session, null, null, true, false, true, 500); }
            catch (RuntimeException e) { ctx.sessions().remove(session); t.close(); throw e; }
        }
        return Map.of();
    }

    /**
     * Presses a key (a name set with Set key mapping, Enter, PF3...) and, for keys that go to the host, waits for the
     * keyboard to unlock (VT: for the host to answer). A mapped name may stand for a raw escape sequence or a macro of
     * text and {keys}.
     */
    private static void press(Session t, String key, boolean waitForHost, int timeout) {
        String mapped = t.keyAliases.get(aliasKey(key));
        for (KeyPart part : mapped != null ? keyParts(mapped, t) : List.of(new KeyPart(null, keyAction(key, t)))) {
            if (part.text() != null) { t.cmd("String(" + quote(part.text()) + ")"); continue; }
            t.cmd(part.action());
            if (waitForHost && (t.isVt() || !LOCAL_KEYS.contains(part.action()))) t.cmd("Wait(" + Math.max(1, timeout) + ",InputField)");
        }
    }

    /** One piece of a mapped key: text to type, or an engine key action. */
    record KeyPart(String text, String action) { }

    /** The name a key mapping is kept under: other spellings of a key are one name (Page Up, PAGE_UP, PgUp), and KEY_ in front is dropped. */
    static String aliasKey(String name) {
        String u = name == null ? "" : name.trim().toUpperCase(Locale.ROOT);
        if (u.startsWith("KEY_") && u.length() > 4) u = u.substring(4);
        return KeyNames.terminal(u);
    }

    /**
     * What a mapped key sends: a key name (Enter, PF3), SEQ: or a raw escape sequence starting with \ or ^[ (VT hosts,
     * e.g. \x1b[11~), or a macro of text and keys in braces, e.g. {Home}{EraseEOF} or menu{Enter}; {{ types a brace.
     */
    static List<KeyPart> keyParts(String target, Session t) {
        String v = target.strip();
        if (v.startsWith("\\") || v.startsWith("^[")) return List.of(new KeyPart(null, keyAction("SEQ:" + v, t)));
        if (v.indexOf('{') < 0) return List.of(new KeyPart(null, keyAction(v, t)));
        List<KeyPart> parts = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '{' && i + 1 < v.length() && v.charAt(i + 1) == '{') { text.append('{'); i++; continue; }
            if (c == '}' && i + 1 < v.length() && v.charAt(i + 1) == '}') { text.append('}'); i++; continue; }
            if (c != '{') { text.append(c); continue; }
            int end = v.indexOf('}', i);
            if (end < 0) throw new ActionException("TERMINAL.BAD_KEY", "The key macro '" + target + "' has a { without a }", "Write keys in braces, e.g. {Home}{EraseEOF}; {{ types a brace.");
            if (!text.isEmpty()) { parts.add(new KeyPart(text.toString(), null)); text.setLength(0); }
            parts.add(new KeyPart(null, keyAction(v.substring(i + 1, end).strip(), t)));
            i = end;
        }
        if (!text.isEmpty()) parts.add(new KeyPart(text.toString(), null));
        return parts;
    }

    private static final String D_WAIT_PROMPT = "Wait for the session's prompt (set on Connect; a shell prompt such as $ or # when none is set).";
    private static final String D_WAIT_WHEN = "When to wait for the text or prompt: after (typing and the key), before, or both.";

    @Action(id = "send_text", name = "Type text", category = "Terminal", timeoutSeconds = 120, description = "Type text at a row and column, or at the cursor; Credentials are typed without being logged.",
            panel = "session, text, [Press a key after typing: press_key], delay_after_ms, [Wait for text: wait_for_text], wait_for_prompt, wait_when | row, column, clear_field, timeout_seconds")
    public Map<String, Object> sendText(ActionContext ctx,
            @Input(name = "text", description = "Text, or a Credential variable for passwords.") Object text,
            @Input(name = "row", type = OoaType.NUMBER, required = false, description = "Row (1-based); the cursor position when empty. On VT (SSH) hosts the cursor is moved with arrow keys, which suits full-screen programs.") Integer row,
            @Input(name = "column", type = OoaType.NUMBER, required = false, description = "Column (1-based).") Integer col,
            @Input(name = "clear_field", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Erase the rest of the field first.") boolean clear,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = D_SESSION) String session,
            @Input(name = "press_key", type = OoaType.STRING, required = false, example = "Enter", newStepDefault = "\"Enter\"", description = "Key to press after typing, e.g. Enter or PF8; none when empty.") String pressKey,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "30", description = D_WAIT) int timeout,
            @Input(name = "delay_after_ms", type = OoaType.NUMBER, required = false, defaultValue = "0", description = "Extra pause after typing (and the key), in milliseconds.") int delay,
            @Input(name = "wait_for_text", type = OoaType.STRING, required = false, description = "Text that must appear on the screen (waits up to timeout_seconds); no check when empty.") String waitText,
            @Input(name = "wait_for_prompt", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = D_WAIT_PROMPT) boolean waitPrompt,
            @Input(name = "wait_when", type = OoaType.STRING, required = false, defaultValue = "\"after\"", enumValues = {"after", "before", "both"}, description = D_WAIT_WHEN) String waitWhen) {
        Session t = s(ctx, session);
        String when = waitWhen(waitWhen);
        if (!when.equals("after")) await(ctx, t, session, waitText, waitPrompt, timeout);
        if (row != null && col != null) {
            if (row < 1 || col < 1) throw new ActionException("TERMINAL.BAD_POSITION", "Row and column start at 1", "Give row and column numbers from 1 (the top-left corner is row 1, column 1).");
            t.cmd("MoveCursor(" + (row - 1) + "," + (col - 1) + ")");
        }
        if (clear) t.cmd("EraseEOF");
        String v = text instanceof SecureString ss ? ss.reveal() : com.oneofficeautomation.runner.Values.text(text);
        t.cmd("String(" + quote(v) + ")");
        if (pressKey != null && !pressKey.isBlank()) press(t, pressKey, true, timeout);
        pause(ctx, delay);
        if (!when.equals("before")) await(ctx, t, session, waitText, waitPrompt, timeout);
        return Map.of();
    }

    /** Earlier signature, kept for callers written before the prompt waits. */
    public Map<String, Object> sendText(ActionContext ctx, Object text, Integer row, Integer col, boolean clear, String session, String pressKey, int timeout, int delay, String waitText) {
        return sendText(ctx, text, row, col, clear, session, pressKey, timeout, delay, waitText, false, "after");
    }

    /** Earlier signature, kept for callers written before press_key and timeout_seconds. */
    public Map<String, Object> sendText(ActionContext ctx, Object text, Integer row, Integer col, boolean clear, String session) {
        return sendText(ctx, text, row, col, clear, session, null, 30, 0, null);
    }

    @Action(id = "send_key", name = "Press key", category = "Terminal", timeoutSeconds = 120, description = "Press Enter, Tab, Clear, a PF or PA key, and wait for the host to answer.",
            panel = "session, key, delay_after_ms, [Wait for text: wait_for_text], wait_for_prompt, wait_when | wait_for_host, timeout_seconds, repeat")
    public Map<String, Object> sendKey(ActionContext ctx,
            @Input(name = "key", type = OoaType.STRING, example = "Enter", description = "Enter, Tab, BackTab, Clear, Reset, EraseEOF, EraseInput, Home, Newline, Up, Down, Left, Right, BackSpace, Delete, Insert, FieldEnd, Dup, FieldMark, Attn, SysReq, PF1 to PF24 or PA1 to PA3. 5250 (IBM i) hosts also take FieldExit, Help, Print, PageUp and PageDown (Roll Down and Roll Up), but not PA keys or FieldMark. VT (SSH) hosts also take Escape, End, PageUp, PageDown and Ctrl+letter, e.g. Ctrl+C.") String key,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = D_SESSION) String session,
            @Input(name = "wait_for_host", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "After keys that go to the host (Enter, PF, PA, Clear...), wait until it unlocks the keyboard.") boolean waitForHost,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "30", description = D_WAIT) int timeout,
            @Input(name = "repeat", type = OoaType.NUMBER, required = false, defaultValue = "1", description = "How many times to press the key, e.g. 3 x Tab.") int repeat,
            @Input(name = "delay_after_ms", type = OoaType.NUMBER, required = false, defaultValue = "0", description = "Extra pause after the key, in milliseconds.") int delay,
            @Input(name = "wait_for_text", type = OoaType.STRING, required = false, description = "Text that must appear on the screen (waits up to timeout_seconds); no check when empty.") String waitText,
            @Input(name = "wait_for_prompt", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = D_WAIT_PROMPT) boolean waitPrompt,
            @Input(name = "wait_when", type = OoaType.STRING, required = false, defaultValue = "\"after\"", enumValues = {"after", "before", "both"}, description = D_WAIT_WHEN) String waitWhen) {
        Session t = s(ctx, session);
        if (repeat < 1 || repeat > 200) throw new ActionException("TERMINAL.BAD_REPEAT", "Repeat must be between 1 and 200", "Set Repeat between 1 and 200.");
        String when = waitWhen(waitWhen);
        if (!when.equals("after")) await(ctx, t, session, waitText, waitPrompt, timeout);
        for (int i = 0; i < repeat; i++) press(t, key, waitForHost, timeout);
        pause(ctx, delay);
        if (!when.equals("before")) await(ctx, t, session, waitText, waitPrompt, timeout);
        return Map.of();
    }

    /** Earlier signature, kept for callers written before the prompt waits. */
    public Map<String, Object> sendKey(ActionContext ctx, String key, String session, boolean waitForHost, int timeout, int repeat, int delay, String waitText) {
        return sendKey(ctx, key, session, waitForHost, timeout, repeat, delay, waitText, false, "after");
    }

    /** Earlier signature, kept for callers written before the wait options. */
    public Map<String, Object> sendKey(ActionContext ctx, String key, String session) { return sendKey(ctx, key, session, true, 30, 1, 0, null); }

    private void after(ActionContext ctx, String session, int delayMs, String waitText, int timeout) {
        pause(ctx, delayMs);
        if (waitText != null && !waitText.isEmpty()) waitForText(ctx, waitText, Math.max(1, timeout), session, null, null, true, false, true, 500);
    }

    private static void pause(ActionContext ctx, int delayMs) {
        if (delayMs < 0 || delayMs > 600_000) throw new ActionException("TERMINAL.BAD_DELAY", "The delay must be between 0 and 600000 ms", "Set the delay between 0 and 600,000 ms.");
        if (delayMs > 0) HttpJson.pause(ctx, delayMs);
    }

    static String waitWhen(String v) {
        String w = v == null || v.isBlank() ? "after" : v.strip().toLowerCase(Locale.ROOT);
        if (!List.of("after", "before", "both").contains(w))
            throw new ActionException("TERMINAL.BAD_OPTION", "Unknown wait_when '" + v + "'", "Use after, before or both.");
        return w;
    }

    /** Waits for the text and then the prompt, when asked (up to timeout seconds each). */
    private void await(ActionContext ctx, Session t, String session, String waitText, boolean waitPrompt, int timeout) {
        if (waitText != null && !waitText.isEmpty()) waitForText(ctx, waitText, Math.max(1, timeout), session, null, null, true, false, true, 500);
        if (waitPrompt) {
            java.util.regex.Pattern p = t.prompt != null ? t.prompt : SHELL_PROMPT;
            if (awaitPrompt(ctx, t, p, Math.max(1, timeout), 300) == null)
                throw new ActionException("TERMINAL.NO_PROMPT", "The prompt " + p.pattern() + " did not appear within " + Math.max(1, timeout) + " s; the cursor line shows '" + beforeCursor(t)[0].strip() + "'",
                        "Check the previous step reached the expected screen, or change the prompt on Connect.", true);
        }
    }

    /** A shell prompt: the text before the cursor ends with $, #, > or %. */
    static final java.util.regex.Pattern SHELL_PROMPT = java.util.regex.Pattern.compile("[$#>%]\\s*$");

    /** The text before the cursor on its row, and the whole row. */
    private static String[] beforeCursor(Session t) {
        List<String> lines = t.cmd("Ascii()");
        int[] cur = cursor(t);
        String line = cur[0] >= 1 && cur[0] <= lines.size() ? lines.get(cur[0] - 1) : "";
        return new String[]{line.substring(0, Math.min(line.length(), Math.max(0, cur[1] - 1))), line};
    }

    /**
     * Waits until the text before the cursor matches the prompt and the screen has stayed unchanged quietMs (so a
     * prompt-like character in the middle of output does not count); the prompt row, or null on time-out.
     */
    private static String awaitPrompt(ActionContext ctx, Session t, java.util.regex.Pattern p, double timeout, int quietMs) {
        long end = System.nanoTime() + (long) (timeout * 1e9);
        String last = null;
        long stableSince = System.nanoTime();
        while (true) {
            String screen = String.join("\n", t.cmd("Ascii()"));
            if (!screen.equals(last)) { last = screen; stableSince = System.nanoTime(); }
            String[] bc = beforeCursor(t);
            boolean quiet = (System.nanoTime() - stableSince) / 1_000_000 >= quietMs;
            if (quiet && p.matcher(bc[0]).find()) return bc[1].stripTrailing();
            if (System.nanoTime() > end) return null;
            HttpJson.pause(ctx, 100);
        }
    }

    @Action(id = "get_screen", name = "Get screen text", category = "Terminal", idempotent = true,
            description = "Read the screen as text, one line per row: some rows, the last line with text, a rectangle, or the screen with the rows that scrolled off the top.",
            panel = "session, part, from_row, to_row, from_column, to_column | trim_lines, include_hidden")
    @Output(name = "text", type = OoaType.STRING, description = "Screen text.")
    @Output(name = "lines", type = OoaType.LIST, description = "One item per row.")
    public Map<String, Object> getScreen(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = D_SESSION) String session,
            @Input(name = "trim_lines", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Remove trailing spaces from each row.") boolean trim,
            @Input(name = "from_row", type = OoaType.NUMBER, required = false, defaultValue = "1", visibleWhen = "part=rows|area", description = "First row to return (1-based).") int fromRow,
            @Input(name = "to_row", type = OoaType.NUMBER, required = false, defaultValue = "0", visibleWhen = "part=rows|area", description = "Last row to return; 0 for the bottom of the screen.") int toRow,
            @Input(name = "part", type = OoaType.STRING, required = false, defaultValue = "\"rows\"", enumValues = {"rows", "last_line", "area", "scroll_back"},
                    description = "What to read: rows (from_row to to_row; the whole screen by default), last_line (the lowest row with text), area (rows and columns), or scroll_back (VT hosts: up to 2,000 rows that scrolled off the top, then the screen).") String part,
            @Input(name = "from_column", type = OoaType.NUMBER, required = false, defaultValue = "1", visibleWhen = "part=area", description = "First column of the area (1-based).") int fromCol,
            @Input(name = "to_column", type = OoaType.NUMBER, required = false, defaultValue = "0", visibleWhen = "part=area", description = "Last column of the area; 0 for the right edge.") int toCol,
            @Input(name = "include_hidden", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Also show the text of hidden (non-display) fields on 3270 and 5250 screens, such as typed passwords; hidden text stays blank otherwise.") boolean includeHidden) {
        Session t = s(ctx, session);
        String what = part == null || part.isBlank() ? "rows" : part.strip().toLowerCase(Locale.ROOT);
        if (!List.of("rows", "last_line", "area", "scroll_back").contains(what))
            throw new ActionException("TERMINAL.BAD_OPTION", "Unknown part '" + part + "'", "Use rows, last_line, area or scroll_back.");
        List<String> all;
        if (what.equals("scroll_back") && t instanceof VtSession v) all = v.screen.linesWithHistory();
        else if (includeHidden && t instanceof Tn5250Session f) all = f.linesWithHidden();
        else if (includeHidden && !t.isVt() && !(t instanceof Tn5250Session)) all = bufferLines(buffer(t));
        else all = t.cmd("Ascii()");
        List<String> rows = new ArrayList<>();
        if (what.equals("last_line")) {
            String last = "";
            for (int i = all.size() - 1; i >= 0; i--) if (!all.get(i).isBlank()) { last = all.get(i); break; }
            rows.add(last);
        } else if (what.equals("scroll_back")) rows.addAll(all);
        else {
            int from = Math.max(1, fromRow), to = toRow <= 0 ? all.size() : Math.min(toRow, all.size());
            for (int i = from - 1; i < to; i++) {
                String line = all.get(i);
                if (what.equals("area")) {
                    int c0 = Math.min(line.length(), Math.max(1, fromCol) - 1), c1 = toCol <= 0 ? line.length() : Math.min(line.length(), toCol);
                    line = c0 < c1 ? line.substring(c0, c1) : "";
                }
                rows.add(line);
            }
        }
        rows.replaceAll(r -> trim ? r.stripTrailing() : r);
        return Map.of("text", String.join("\n", rows), "lines", new ArrayList<Object>(rows));
    }

    /** Earlier signature, kept for callers written before the part options. */
    public Map<String, Object> getScreen(ActionContext ctx, String session, boolean trim, int fromRow, int toRow) {
        return getScreen(ctx, session, trim, fromRow, toRow, "rows", 1, 0, false);
    }

    /** The screen from ReadBuffer(Ascii) output with every character shown, hidden fields included; field attribute positions are blanks. */
    static List<String> bufferLines(List<String> rows) {
        List<String> out = new ArrayList<>(rows.size());
        for (String row : rows) {
            StringBuilder b = new StringBuilder();
            for (String tok : row.trim().split("\\s+")) {
                if (tok.isEmpty() || tok.startsWith("SA(")) continue;
                if (tok.startsWith("SF(")) { b.append(' '); continue; }
                int c;
                try { c = Integer.parseInt(tok, 16); } catch (NumberFormatException e) { c = '?'; }
                b.appendCodePoint(c < 32 ? ' ' : c);
            }
            out.add(b.toString());
        }
        return out;
    }

    /** Earlier signature, kept for callers written before the row range options. */
    public Map<String, Object> getScreen(ActionContext ctx, String session) { return getScreen(ctx, session, false, 1, 0); }

    @Action(id = "get_text", name = "Get text at position", category = "Terminal", idempotent = true, description = "Read text from a row and column for a given length.",
            panel = "session, row, column, length | trim")
    @Output(name = "text", type = OoaType.STRING, description = "Text (trimmed unless trim is off).")
    public Map<String, Object> getText(ActionContext ctx,
            @Input(name = "row", type = OoaType.NUMBER, description = "Row (1-based).") int row,
            @Input(name = "column", type = OoaType.NUMBER, description = "Column (1-based).") int col,
            @Input(name = "length", type = OoaType.NUMBER, description = "Number of characters.") int len,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = D_SESSION) String session,
            @Input(name = "trim", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Remove leading and trailing spaces.") boolean trim) {
        if (row < 1 || col < 1 || len < 1) throw new ActionException("TERMINAL.BAD_POSITION", "Row, column and length start at 1", "Give row, column and length from 1.");
        List<String> d = s(ctx, session).cmd("Ascii(" + (row - 1) + "," + (col - 1) + "," + len + ")");
        String v = String.join("", d);
        return Map.of("text", trim ? v.strip() : v);
    }

    /** Earlier signature, kept for callers written before the trim option. */
    public Map<String, Object> getText(ActionContext ctx, int row, int col, int len, String session) { return getText(ctx, row, col, len, session, true); }

    @Action(id = "wait_for_text", name = "Wait for text", category = "Terminal", timeoutSeconds = 600, description = "Wait until text appears (or disappears) on the screen or at a position.",
            panel = "session, text, wait_until_gone, timeout_seconds | [Look at one position only: row, column], case_sensitive, fail_on_timeout, poll_interval_ms")
    @Output(name = "found", type = OoaType.BOOLEAN, description = "True when the condition was met in time (false only when fail_on_timeout is off).")
    public Map<String, Object> waitForText(ActionContext ctx,
            @Input(name = "text", type = OoaType.STRING, description = "Text to wait for.") String text,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "30", description = "Maximum wait.") double timeout,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = D_SESSION) String session,
            @Input(name = "row", type = OoaType.NUMBER, required = false, description = "Only look at text starting at this row (1-based); anywhere when empty.") Integer row,
            @Input(name = "column", type = OoaType.NUMBER, required = false, description = "Column (1-based) of that position.") Integer col,
            @Input(name = "case_sensitive", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Match upper and lower case exactly.") boolean cs,
            @Input(name = "wait_until_gone", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Wait until the text is no longer shown, e.g. a PLEASE WAIT message.") boolean gone,
            @Input(name = "fail_on_timeout", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Stop with an error on timeout; when off, found is false instead.") boolean failOnTimeout,
            @Input(name = "poll_interval_ms", type = OoaType.NUMBER, required = false, defaultValue = "500", description = "How often to look at the screen.") int poll) {
        Session t = s(ctx, session);
        if (row != null && (row < 1 || col == null || col < 1)) throw new ActionException("TERMINAL.BAD_POSITION", "Give both row and column, starting at 1", "Fill in both row and column, from 1.");
        String want = cs ? text : text.toLowerCase(Locale.ROOT);
        long end = System.nanoTime() + (long) (timeout * 1e9);
        while (true) {
            String shown = row != null ? String.join("", t.cmd("Ascii(" + (row - 1) + "," + (col - 1) + "," + Math.max(1, text.length()) + ")")) : String.join("\n", t.cmd("Ascii()"));
            if (!cs) shown = shown.toLowerCase(Locale.ROOT);
            boolean present = row != null ? shown.startsWith(want) : shown.contains(want);
            if (present != gone) return Map.of("found", true);
            if (System.nanoTime() > end) {
                if (!failOnTimeout) return Map.of("found", false);
                throw new ActionException("TERMINAL.TEXT_NOT_FOUND", "'" + text + "' did not " + (gone ? "disappear" : "appear") + " within " + timeout + " s", "Check the previous step reached the expected screen.", true);
            }
            HttpJson.pause(ctx, Math.max(50, Math.min(poll, 10_000)));
        }
    }

    /** Earlier signature, kept for callers written before the position and timeout options. */
    public Map<String, Object> waitForText(ActionContext ctx, String text, double timeout, String session) {
        return waitForText(ctx, text, timeout, session, null, null, true, false, true, 500);
    }

    @Action(id = "wait", name = "Wait for screen", category = "Terminal", timeoutSeconds = 600,
            description = "Wait until the host unlocks the keyboard, shows an input field, changes the screen, or a number of seconds passes.",
            panel = "session, condition, row, column, timeout_seconds | fail_on_timeout")
    @Output(name = "met", type = OoaType.BOOLEAN, description = "True when the condition was met in time (false only when fail_on_timeout is off).")
    public Map<String, Object> waitFor(ActionContext ctx,
            @Input(name = "condition", type = OoaType.STRING, required = false, defaultValue = "\"input_field\"",
                    enumValues = {"input_field", "unlock", "screen_change", "screen_blank", "cursor_at", "cursor_leaves", "prompt", "seconds"},
                    description = "input_field: a typeable field is shown; unlock: keyboard unlocked (terminal ready); screen_change: the host sends new output; "
                            + "screen_blank: the screen is empty; cursor_at / cursor_leaves: the cursor reaches or leaves row and column; prompt: the session's prompt (set on Connect, else a shell prompt) shows; seconds: just pause.") String condition,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "30", description = "Maximum wait (the pause length for seconds).") int timeout,
            @Input(name = "fail_on_timeout", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Stop with an error on timeout; when off, met is false instead.") boolean failOnTimeout,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = D_SESSION) String session,
            @Input(name = "row", type = OoaType.NUMBER, required = false, description = "Row (1-based) for cursor_at and cursor_leaves.") Integer row,
            @Input(name = "column", type = OoaType.NUMBER, required = false, description = "Column (1-based) for cursor_at and cursor_leaves.") Integer col) {
        Session t = s(ctx, session);
        String c = condition == null ? "input_field" : condition;
        if (timeout < 1 || timeout > 3600) throw new ActionException("TERMINAL.BAD_TIMEOUT", "The timeout must be between 1 and 3600 seconds", "Set the timeout between 1 and 3600 seconds.");
        if (c.equals("prompt")) {
            java.util.regex.Pattern p = t.prompt != null ? t.prompt : SHELL_PROMPT;
            if (awaitPrompt(ctx, t, p, timeout, 300) != null) return Map.of("met", true);
            if (!failOnTimeout) return Map.of("met", false);
            throw new ActionException("TERMINAL.WAIT_TIMEOUT", "The prompt " + p.pattern() + " did not appear within " + timeout + " s", "Check the previous step reached the expected screen, or change the prompt on Connect.", true);
        }
        if (Set.of("screen_blank", "cursor_at", "cursor_leaves").contains(c)) {
            if (!c.equals("screen_blank") && (row == null || col == null || row < 1 || col < 1))
                throw new ActionException("TERMINAL.NO_POSITION", "Give the row and column for " + c, "Rows and columns start at 1.");
            long end = System.nanoTime() + timeout * 1_000_000_000L;
            while (true) {
                boolean met;
                if (c.equals("screen_blank")) met = String.join("", t.cmd("Ascii()")).isBlank();
                else {
                    int[] cur = cursor(t);
                    boolean at = cur[0] == row && cur[1] == col;
                    met = c.equals("cursor_at") == at;
                }
                if (met) return Map.of("met", true);
                if (System.nanoTime() > end) {
                    if (!failOnTimeout) return Map.of("met", false);
                    throw new ActionException("TERMINAL.WAIT_TIMEOUT", "The condition " + c + " was not met within " + timeout + " s", "Check the previous step reached the expected screen.", true);
                }
                HttpJson.pause(ctx, 250);
            }
        }
        String what = switch (c) {
            case "input_field" -> "InputField"; case "unlock" -> "Unlock"; case "screen_change" -> "Output"; case "seconds" -> "Seconds";
            default -> throw new ActionException("TERMINAL.BAD_CONDITION", "Unknown condition '" + condition + "'", "Use input_field, unlock, screen_change, screen_blank, cursor_at, cursor_leaves, prompt or seconds.");
        };
        try { t.cmd("Wait(" + timeout + "," + what + ")"); }
        catch (ActionException e) {
            if (failOnTimeout || !"TERMINAL.COMMAND_FAILED".equals(e.code())) throw e;
            return Map.of("met", false);
        }
        return Map.of("met", true);
    }

    /** Cursor position, 1-based {row, column}, from the engine's Query(Cursor). */
    static int[] cursor(Session t) {
        List<String> d = t.cmd("Query(Cursor)");
        String[] p = String.join(" ", d).trim().split("\\s+");
        try { return new int[]{Integer.parseInt(p[0]) + 1, Integer.parseInt(p[1]) + 1}; }
        catch (RuntimeException e) { throw new ActionException("TERMINAL.NO_CURSOR", "The engine did not report a cursor position: " + String.join(" ", d), "Check the session is connected."); }
    }

    @Action(id = "disconnect", name = "Disconnect", category = "Terminal", description = "Disconnect and close the terminal.",
            panel = "session")
    public Map<String, Object> disconnect(ActionContext ctx, @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = "Session name.") String session) {
        Object o = ctx.sessions().remove(session);
        if (o instanceof Session t) t.close();
        return Map.of();
    }


    // ---- Fields, cursor, screen and key mappings ----

    /** Turns a key name (Enter, PF3, PA1, ...) into the engine action. */
    static String keyAction(String key) { return keyAction(key, false); }

    /** As above, for the kind of host the session talks to. */
    static String keyAction(String key, Session t) {
        return t instanceof Tn5250Session ? Tn5250Session.keyAction(key) : keyAction(key, t.isVt());
    }

    /** As above; VT hosts also take Escape, End, PageUp, PageDown and Ctrl+letter (e.g. Ctrl+C), but not the 3270-only keys. */
    static String keyAction(String key, boolean vt) {
        String k = KeyNames.terminal(key);   // K1: Page Up, PAGE_UP, PgUp, Del, Return, AA's KEY_ENTER...
        if (vt) {
            if (k.startsWith("SEQ:")) return "Seq(" + HexFormat.of().formatHex(escapeSequence(key.trim().substring(4)).getBytes(StandardCharsets.UTF_8)) + ")";
            if (k.matches("ALT\\s*[+-]\\s*\\S")) return "Seq(" + HexFormat.of().formatHex(("\033" + key.trim().substring(key.trim().length() - 1)).getBytes(StandardCharsets.UTF_8)) + ")";
            if (k.matches("F([1-9]|1[0-9]|20)")) return "PF(" + k.substring(1) + ")";
            if (k.matches("CTRL\\s*[+-]\\s*[A-Z]")) return "Ctrl(" + k.charAt(k.length() - 1) + ")";
            if (k.matches("PF(2[1-4])|PA[1-3]") || Set.of("CLEAR", "ERASEINPUT", "DUP", "FIELDMARK", "ATTN", "SYSREQ").contains(k))
                throw new ActionException("TERMINAL.KEY_NOT_ON_VT", "The key '" + key + "' exists only on 3270 terminals",
                        "On VT hosts use Enter, Tab, arrows, Home, End, PageUp, PageDown, BackSpace, Delete, Escape, Ctrl+C, Alt+X, PF1-PF20 or SEQ:\\e[24~ for any escape sequence.");
            switch (k) {
                case "ESCAPE", "ESC" -> { return "Escape"; }
                case "END" -> { return "End"; }
                case "PAGEUP" -> { return "PageUp"; }
                case "PAGEDOWN" -> { return "PageDown"; }
                default -> { }
            }
        }
        if (k.matches("PF([1-9]|1[0-9]|2[0-4])")) return "PF(" + k.substring(2) + ")";
        if (k.matches("F([1-9]|1[0-9]|2[0-4])")) return "PF(" + k.substring(1) + ")";   // F5 means PF5 on 3270, as on 5250
        if (k.matches("PA[1-3]")) return "PA(" + k.substring(2) + ")";
        return switch (k) {
            case "ENTER" -> "Enter"; case "TAB" -> "Tab"; case "BACKTAB" -> "BackTab"; case "CLEAR" -> "Clear";
            case "RESET" -> "Reset"; case "ERASEEOF" -> "EraseEOF"; case "HOME" -> "Home";
            case "ERASEINPUT" -> "EraseInput"; case "NEWLINE" -> "Newline"; case "UP" -> "Up"; case "DOWN" -> "Down";
            case "LEFT" -> "Left"; case "RIGHT" -> "Right"; case "BACKSPACE" -> "BackSpace"; case "DELETE" -> "Delete";
            case "INSERT" -> "Insert"; case "FIELDEND" -> "FieldEnd"; case "DUP" -> "Dup"; case "FIELDMARK" -> "FieldMark";
            case "ATTN" -> "Attn"; case "SYSREQ" -> "SysReq";
            default -> throw new ActionException("TERMINAL.BAD_KEY", "Unknown key '" + key + "'", vt
                    ? "Use Enter, Tab, arrows, Home, End, PageUp, PageDown, BackSpace, Delete, Escape, Ctrl+C, Alt+X, PF1-PF20, SEQ:\\e[24~ for any escape sequence, or a name set with Set key mapping."
                    : "Use Enter, Tab, Clear, PF1-PF24 or PA1-PA3, or a name set with Set key mapping.");
        };
    }

    /**
     * Characters for an escape sequence written as text: \\e or ^[ is Escape, \\xNN a byte in hex, ^A to ^Z control keys,
     * \\r \\n \\t \\b as usual and \\\\ a backslash; e.g. "\\e[24~" is F12 on a VT220 and "\\eOP" is PF1.
     */
    static String escapeSequence(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                switch (n) {
                    case 'e', 'E' -> b.append('\033');
                    case 'r' -> b.append('\r'); case 'n' -> b.append('\n'); case 't' -> b.append('\t'); case 'b' -> b.append('\b');
                    case '\\' -> b.append('\\'); case '^' -> b.append('^');
                    case 'x', 'X' -> {
                        try { b.append((char) Integer.parseInt(s.substring(i + 1, i + 3), 16)); i += 2; }
                        catch (RuntimeException e) { throw badSequence(s); }
                    }
                    default -> throw badSequence(s);
                }
            } else if (c == '^' && i + 1 < s.length() && (s.charAt(i + 1) == '[' || Character.isLetter(s.charAt(i + 1)))) {
                char n = Character.toUpperCase(s.charAt(++i));
                b.append(n == '[' ? '\033' : (char) (n - '@'));
            } else b.append(c);
        }
        if (b.isEmpty()) throw badSequence(s);
        return b.toString();
    }

    private static ActionException badSequence(String s) {
        return new ActionException("TERMINAL.BAD_KEY", "Cannot read the escape sequence '" + s + "'", "Write Escape as \\e or ^[, bytes as \\x1b, control keys as ^C, e.g. SEQ:\\e[24~.");
    }

    @Action(id = "wait_for_prompt", name = "Wait for prompt", category = "Terminal", timeoutSeconds = 600,
            description = "On VT (SSH) hosts: wait until the host has finished writing and the cursor sits after a prompt such as $, # or >, e.g. after a command.",
            panel = "session, prompt, timeout_seconds | quiet_ms, fail_on_timeout")
    @Output(name = "found", type = OoaType.BOOLEAN, description = "True when the prompt appeared in time (false only when fail_on_timeout is off).")
    @Output(name = "prompt_line", type = OoaType.STRING, description = "The line with the prompt, as shown.")
    public Map<String, Object> waitForPrompt(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = D_SESSION) String session,
            @Input(name = "prompt", type = OoaType.STRING, required = false, defaultValue = "\"[$#>%]\\\\s*$\"", example = "[$#>]\\s*$",
                    description = "Regular expression the text before the cursor must end with; when empty, the prompt set on Connect, else a shell prompt ($, #, >, %).") String prompt,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "30", min = 1, max = 3600, description = "Maximum wait.") double timeout,
            @Input(name = "quiet_ms", type = OoaType.NUMBER, required = false, defaultValue = "300", min = 0, max = 10000, description = "The screen must stay unchanged this long, so a prompt-like character in the middle of output does not count.") int quietMs,
            @Input(name = "fail_on_timeout", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Stop with an error on timeout; when off, found is false instead.") boolean failOnTimeout) {
        Session t = s(ctx, session);
        java.util.regex.Pattern p;
        try { p = prompt == null || prompt.isBlank() ? (t.prompt != null ? t.prompt : SHELL_PROMPT) : java.util.regex.Pattern.compile(prompt); }
        catch (java.util.regex.PatternSyntaxException e) { throw new ActionException("TERMINAL.BAD_PATTERN", "Invalid prompt pattern: " + e.getDescription(), "Use a regular expression such as [$#>]\\s*$."); }
        if (timeout <= 0 || timeout > 3600) throw new ActionException("TERMINAL.BAD_TIMEOUT", "The timeout must be between 1 and 3600 seconds", "Set the timeout between 1 and 3600 seconds.");
        String line = awaitPrompt(ctx, t, p, timeout, Math.max(0, quietMs));
        if (line != null) return Map.of("found", true, "prompt_line", line);
        if (!failOnTimeout) return Map.of("found", false, "prompt_line", "");
        throw new ActionException("TERMINAL.NO_PROMPT", "No prompt matching " + p.pattern() + " within " + timeout + " s; the cursor line shows '" + beforeCursor(t)[0].strip() + "'",
                "Check the command finished, or change the prompt pattern.", true);
    }

    /** Keys handled by the terminal itself; nothing is sent to the host, so there is nothing to wait for. */
    static final Set<String> LOCAL_KEYS = Set.of("Tab", "BackTab", "Home", "EraseEOF", "EraseInput", "Newline", "Up", "Down", "Left", "Right",
            "BackSpace", "Delete", "Insert", "FieldEnd", "FieldExit", "Dup", "FieldMark");

    /** One 3270 field: position of its first character (1-based), length and attribute flags. */
    record Field(int index, int row, int column, int length, boolean isProtected, boolean numeric, boolean hidden, String text) {
        Map<String, Object> asMap(boolean reveal) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("index", java.math.BigDecimal.valueOf(index)); m.put("row", java.math.BigDecimal.valueOf(row)); m.put("column", java.math.BigDecimal.valueOf(column));
            m.put("length", java.math.BigDecimal.valueOf(length)); m.put("protected", isProtected); m.put("numeric", numeric); m.put("hidden", hidden);
            m.put("text", hidden && !reveal ? "" : text.strip());
            return m;
        }
    }

    /**
     * Parses ReadBuffer(Ascii) output. Each row is a list of tokens: "SF(c0=xx,...)" marks a field attribute position,
     * "SA(...)" changes character attributes without using a position, anything else is the hex code of one character.
     */
    static List<Field> parseFields(List<String> rows) {
        List<Integer> codes = new ArrayList<>();          // -1 - attr for field attribute positions, else the character
        int cols = 0;
        for (String row : rows) {
            int n = 0;
            for (String tok : row.trim().split("\\s+")) {
                if (tok.isEmpty() || tok.startsWith("SA(")) continue;
                if (tok.startsWith("SF(")) {
                    int attr = 0;
                    for (String kv : tok.substring(3, tok.length() - (tok.endsWith(")") ? 1 : 0)).split(","))
                        if (kv.toLowerCase(Locale.ROOT).startsWith("c0=")) attr = Integer.parseInt(kv.substring(3), 16);
                    codes.add(-1 - attr);
                } else {
                    int c;
                    try { c = Integer.parseInt(tok, 16); } catch (NumberFormatException e) { c = '?'; }
                    codes.add(c < 32 ? ' ' : c);
                }
                n++;
            }
            if (n > 0) cols = Math.max(cols, n);
        }
        List<Integer> fa = new ArrayList<>();
        for (int i = 0; i < codes.size(); i++) if (codes.get(i) < 0) fa.add(i);
        List<Field> out = new ArrayList<>();
        int total = codes.size();
        if (cols == 0) return out;
        for (int f = 0; f < fa.size(); f++) {
            int at = fa.get(f), next = fa.get((f + 1) % fa.size());
            int len = fa.size() == 1 ? total - 1 : Math.floorMod(next - at - 1, total);
            int attr = -1 - codes.get(at);
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i <= len; i++) sb.appendCodePoint(codes.get((at + i) % total));
            int start = (at + 1) % total;
            out.add(new Field(out.size() + 1, start / cols + 1, start % cols + 1, len, (attr & 0x20) != 0, (attr & 0x10) != 0, (attr & 0x0c) == 0x0c, sb.toString()));
        }
        return out;
    }

    static int columns(List<String> rows) {
        for (String row : rows) {
            int n = 0;
            for (String tok : row.trim().split("\\s+")) if (!tok.isEmpty() && !tok.startsWith("SA(")) n++;
            if (n > 0) return n;
        }
        return 80;
    }

    /** The field holding a screen position, or the field after a label (the next unprotected one when forInput). */
    static Field locate(List<Field> fields, int cols, int totalRows, Integer row, Integer col, String label, boolean forInput) {
        if (fields.isEmpty()) throw new ActionException("TERMINAL.NO_FIELDS", "The screen has no fields", "Wait for a formatted screen before reading fields.");
        if (label != null && !label.isBlank()) {
            String want = label.strip().toLowerCase(Locale.ROOT);
            for (int i = 0; i < fields.size(); i++) {
                if (!fields.get(i).text().toLowerCase(Locale.ROOT).contains(want)) continue;
                for (int j = 1; j < fields.size(); j++) {
                    Field c = fields.get((i + j) % fields.size());
                    if (!forInput || !c.isProtected()) return c;
                }
            }
            throw new ActionException("TERMINAL.FIELD_NOT_FOUND", "No field follows the label '" + label + "'", "Check the label text exactly as shown on the screen.");
        }
        if (row == null || col == null) throw new ActionException("TERMINAL.NO_POSITION", "Give a row and column, or a label", "Rows and columns start at 1.");
        int total = cols * totalRows, pos = (row - 1) * cols + (col - 1);
        for (Field f : fields) {
            int start = (f.row() - 1) * cols + (f.column() - 1);
            int off = Math.floorMod(pos - start, total);
            if (off < f.length() || Math.floorMod(start - 1, total) == pos) return f;
        }
        throw new ActionException("TERMINAL.FIELD_NOT_FOUND", "No field at row " + row + ", column " + col, "Use Get all fields to see the field positions.");
    }

    private static List<String> buffer(Session t) { return t.cmd("ReadBuffer(Ascii)"); }

    /** The fields of the current screen with the screen size; VT screens get theirs from {@link #vtFields}. */
    record Fields(List<Field> list, int cols, int rows) { }

    static Fields fields(Session t) {
        if (t instanceof VtSession v) return new Fields(vtFields(v.screen.lines()), v.screen.cols, v.screen.rows);
        if (t instanceof Tn5250Session f) return new Fields(f.fieldList(), f.cols(), f.rows());
        List<String> buf = buffer(t);
        return new Fields(parseFields(buf), columns(buf), buf.size());
    }

    private static final java.util.regex.Pattern VT_RUN = java.util.regex.Pattern.compile("\\S+(?: \\S+)*");

    /**
     * VT hosts send plain text without the field layout a 3270 host sends, so fields are read from the text:
     * each row is cut where two or more spaces separate text. Text up to a colon that ends a word ("Name:") is a
     * protected label, followed by one blank and an input field that runs to just before the next label on the
     * row, or to the row's end. Other text is protected.
     */
    static List<Field> vtFields(List<String> lines) {
        List<Field> out = new ArrayList<>();
        for (int r = 0; r < lines.size(); r++) {
            String line = lines.get(r);
            List<int[]> runs = new ArrayList<>();
            for (java.util.regex.Matcher m = VT_RUN.matcher(line); m.find(); ) runs.add(new int[]{m.start(), m.end()});
            for (int i = 0; i < runs.size(); i++) {
                int start = runs.get(i)[0], end = runs.get(i)[1], colon = labelColon(line, start, end);
                if (colon < 0) { out.add(vtField(out, r, start, end, true, line)); continue; }
                out.add(vtField(out, r, start, colon + 1, true, line));
                int next = i + 1;
                while (next < runs.size() && labelColon(line, runs.get(next)[0], runs.get(next)[1]) < 0) next++;
                int from = Math.min(line.length(), colon + 2), to = next < runs.size() ? runs.get(next)[0] - 1 : line.length();
                if (from < to) out.add(vtField(out, r, from, to, false, line));
                i = next - 1;
            }
        }
        return out;
    }

    /** Index of a colon in line[start, end) that ends a word (followed by a blank or the end of the run), or -1. */
    private static int labelColon(String line, int start, int end) {
        for (int i = start; i < end; i++) if (line.charAt(i) == ':' && (i + 1 == end || line.charAt(i + 1) == ' ')) return i;
        return -1;
    }

    private static Field vtField(List<Field> before, int row, int start, int end, boolean isProtected, String line) {
        return new Field(before.size() + 1, row + 1, start + 1, end - start, isProtected, false, false, line.substring(start, end));
    }

    @Action(id = "get_all_fields", name = "Get all fields", category = "Fields", idempotent = true, description = "List every field on the screen with its position, length, protection and text.",
            panel = "session, only_input_fields")
    @Output(name = "table", type = OoaType.TABLE, description = "Columns: index, row, column, length, protected, numeric, hidden, text.")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of fields.")
    public Map<String, Object> getAllFields(ActionContext ctx,
            @Input(name = "only_input_fields", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Return only unprotected (typeable) fields.") boolean onlyInput,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = "Session name.") String session) {
        List<Object> rows = new ArrayList<>();
        for (Field f : fields(s(ctx, session)).list()) {
            if (onlyInput && f.isProtected()) continue;
            rows.add(new ArrayList<>(f.asMap(false).values()));
        }
        return Map.of("table", com.oneofficeautomation.runner.Values.table(List.of("index", "row", "column", "length", "protected", "numeric", "hidden", "text"), rows),
                "count", java.math.BigDecimal.valueOf(rows.size()));
    }

    @Action(id = "get_field", name = "Get field", category = "Fields", idempotent = true, description = "Read one field, found by a screen position inside it or by the label just before it.",
            panel = "session, (Find the field by: Position = row, column / Label = label / Field number = index)")
    @Output(name = "text", type = OoaType.STRING, description = "Field text (trimmed; empty for hidden fields).")
    @Output(name = "field", type = OoaType.DICTIONARY, description = "index, row, column, length, protected, numeric, hidden, text.")
    public Map<String, Object> getField(ActionContext ctx,
            @Input(name = "row", type = OoaType.NUMBER, required = false, description = "Row of any position in the field (1-based).") Integer row,
            @Input(name = "column", type = OoaType.NUMBER, required = false, description = "Column of that position (1-based).") Integer col,
            @Input(name = "label", type = OoaType.STRING, required = false, description = "Label text shown before the field; used instead of row and column.") String label,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = D_SESSION) String session,
            @Input(name = "index", type = OoaType.NUMBER, required = false, description = "Field number as listed by Get all fields, counted from 1 (add 1 to a number counted from 0); used instead of position or label.") Integer index) {
        Fields fs = fields(s(ctx, session));
        Field f = index != null ? byIndex(fs.list(), index) : locate(fs.list(), fs.cols(), fs.rows(), row, col, label, false);
        Map<String, Object> m = f.asMap(false);
        return Map.of("text", m.get("text"), "field", m);
    }

    /** Earlier signature, kept for callers written before the index option. */
    public Map<String, Object> getField(ActionContext ctx, Integer row, Integer col, String label, String session) { return getField(ctx, row, col, label, session, null); }

    static Field byIndex(List<Field> fields, int index) {
        if (index < 1 || index > fields.size()) throw new ActionException("TERMINAL.FIELD_NOT_FOUND", "There is no field number " + index + " (the screen has " + fields.size() + ")", "Use Get all fields to see the field numbers.");
        return fields.get(index - 1);
    }

    @Action(id = "set_field", name = "Set field", category = "Fields", timeoutSeconds = 120, description = "Replace the contents of an input field, found by position, label or field number; Credentials are typed without being logged.",
            panel = "session, (Find the field by: Position = row, column / Label = label / Field number = index), text, [Press a key after filling: press_key], [Wait for text afterwards: wait_for_text] | timeout_seconds")
    public Map<String, Object> setField(ActionContext ctx,
            @Input(name = "text", description = "Text, or a Credential variable for passwords.") Object text,
            @Input(name = "row", type = OoaType.NUMBER, required = false, description = "Row of any position in the field (1-based).") Integer row,
            @Input(name = "column", type = OoaType.NUMBER, required = false, description = "Column of that position (1-based).") Integer col,
            @Input(name = "label", type = OoaType.STRING, required = false, description = "Label text shown before the field; the next input field after it is used.") String label,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = D_SESSION) String session,
            @Input(name = "index", type = OoaType.NUMBER, required = false, description = "Field number as listed by Get all fields, counted from 1 (add 1 to a number counted from 0); used instead of position or label.") Integer index,
            @Input(name = "press_key", type = OoaType.STRING, required = false, example = "Enter", description = "Key to press after filling the field; none when empty.") String pressKey,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "30", description = D_WAIT) int timeout,
            @Input(name = "wait_for_text", type = OoaType.STRING, required = false, description = "Text that must appear on the screen afterwards, e.g. the next screen's title (waits up to timeout_seconds); no check when empty.") String waitText) {
        Session t = s(ctx, session);
        Fields fs = fields(t);
        Field f = index != null ? byIndex(fs.list(), index) : locate(fs.list(), fs.cols(), fs.rows(), row, col, label, true);
        if (f.isProtected()) throw new ActionException("TERMINAL.PROTECTED_FIELD", "The field at row " + f.row() + ", column " + f.column() + " cannot be typed into", "Pick an input field; Get all fields shows which are protected.");
        String v = text instanceof SecureString ss ? ss.reveal() : com.oneofficeautomation.runner.Values.text(text);
        if (v.length() > f.length()) throw new ActionException("TERMINAL.TOO_LONG", "The value has " + v.length() + " characters but the field holds " + f.length(), "Shorten the value.");
        t.cmd("MoveCursor(" + (f.row() - 1) + "," + (f.column() - 1) + ")");
        if (t instanceof VtSession vt) vt.erase(f.text().stripTrailing().length()); else t.cmd("EraseEOF");
        if (!v.isEmpty()) t.cmd("String(" + quote(v) + ")");
        if (pressKey != null && !pressKey.isBlank()) press(t, pressKey, true, timeout);
        after(ctx, session, 0, waitText, timeout);
        return Map.of();
    }

    /** Earlier signature, kept for callers written before wait_for_text. */
    public Map<String, Object> setField(ActionContext ctx, Object text, Integer row, Integer col, String label, String session, Integer index, String pressKey, int timeout) {
        return setField(ctx, text, row, col, label, session, index, pressKey, timeout, null);
    }

    /** Earlier signature, kept for callers written before the index and press_key options. */
    public Map<String, Object> setField(ActionContext ctx, Object text, Integer row, Integer col, String label, String session) {
        return setField(ctx, text, row, col, label, session, null, null, 30);
    }

    @Action(id = "search_field", name = "Find text on screen", category = "Fields", idempotent = true, description = "Find where a piece of text appears on the screen.",
            panel = "session, text | occurrence, case_sensitive, whole_field")
    @Output(name = "found", type = OoaType.BOOLEAN, description = "True when the text was found.")
    @Output(name = "row", type = OoaType.NUMBER, description = "Row of the first character (0 when not found).")
    @Output(name = "column", type = OoaType.NUMBER, description = "Column of the first character (0 when not found).")
    @Output(name = "field_index", type = OoaType.NUMBER, description = "Number of the field holding the match, as in Get all fields (0 when not found or the screen has no fields).")
    @Output(name = "count", type = OoaType.NUMBER, description = "How many times the text appears on the screen.")
    public Map<String, Object> searchField(ActionContext ctx,
            @Input(name = "text", type = OoaType.STRING, description = "Text to look for.") String text,
            @Input(name = "occurrence", type = OoaType.NUMBER, required = false, defaultValue = "1", description = "Which match to return when the text appears more than once.") int occurrence,
            @Input(name = "case_sensitive", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Match upper and lower case exactly.") boolean cs,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = D_SESSION) String session,
            @Input(name = "whole_field", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Only match a field whose whole (trimmed) text equals the search text.") boolean wholeField) {
        Session t = s(ctx, session);
        java.math.BigDecimal zero = java.math.BigDecimal.ZERO;
        if (wholeField) {
            int seen = 0, total = 0; Field hit = null;
            for (Field f : fields(t).list()) {
                String v = f.hidden() ? "" : f.text().strip();
                if (cs ? v.equals(text) : v.equalsIgnoreCase(text)) { total++; if (++seen == Math.max(1, occurrence)) hit = f; }
            }
            if (hit == null) return Map.of("found", false, "row", zero, "column", zero, "field_index", zero, "count", java.math.BigDecimal.valueOf(total));
            int lead = hit.text().length() - hit.text().stripLeading().length();
            return Map.of("found", true, "row", java.math.BigDecimal.valueOf(hit.row()), "column", java.math.BigDecimal.valueOf(hit.column() + lead),
                    "field_index", java.math.BigDecimal.valueOf(hit.index()), "count", java.math.BigDecimal.valueOf(total));
        }
        List<String> lines = t.cmd("Ascii()");
        String want = cs ? text : text.toLowerCase(Locale.ROOT);
        int seen = 0, hr = 0, hc = 0;
        for (int r = 0; r < lines.size(); r++) {
            String line = cs ? lines.get(r) : lines.get(r).toLowerCase(Locale.ROOT);
            for (int i = line.indexOf(want); i >= 0 && !want.isEmpty(); i = line.indexOf(want, i + 1))
                if (++seen == Math.max(1, occurrence)) { hr = r + 1; hc = i + 1; }
        }
        if (hr == 0) return Map.of("found", false, "row", zero, "column", zero, "field_index", zero, "count", java.math.BigDecimal.valueOf(seen));
        int idx = 0;
        try { Fields fs = fields(t); idx = locate(fs.list(), fs.cols(), fs.rows(), hr, hc, null, false).index(); }
        catch (ActionException ignored) { /* unformatted screen: no field number */ }
        return Map.of("found", true, "row", java.math.BigDecimal.valueOf(hr), "column", java.math.BigDecimal.valueOf(hc), "field_index", java.math.BigDecimal.valueOf(idx), "count", java.math.BigDecimal.valueOf(seen));
    }

    /** Earlier signature, kept for callers written before the whole_field option. */
    public Map<String, Object> searchField(ActionContext ctx, String text, int occurrence, boolean cs, String session) { return searchField(ctx, text, occurrence, cs, session, false); }

    @Action(id = "set_cursor", name = "Set cursor", category = "Terminal", description = "Move the cursor to a row and column.",
            panel = "session, row, column")
    public Map<String, Object> setCursor(ActionContext ctx,
            @Input(name = "row", type = OoaType.NUMBER, description = "Row (1-based).") int row,
            @Input(name = "column", type = OoaType.NUMBER, description = "Column (1-based).") int col,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = "Session name.") String session) {
        if (row < 1 || col < 1) throw new ActionException("TERMINAL.BAD_POSITION", "Row and column start at 1", "Give row and column numbers from 1 (the top-left corner is row 1, column 1).");
        s(ctx, session).cmd("MoveCursor(" + (row - 1) + "," + (col - 1) + ")");
        return Map.of();
    }

    @Action(id = "get_cursor", name = "Get cursor position", category = "Terminal", idempotent = true, description = "Read the row and column where the cursor is.",
            panel = "session")
    @Output(name = "row", type = OoaType.NUMBER, description = "Cursor row (1-based).")
    @Output(name = "column", type = OoaType.NUMBER, description = "Cursor column (1-based).")
    public Map<String, Object> getCursor(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = D_SESSION) String session) {
        int[] c = cursor(s(ctx, session));
        return Map.of("row", java.math.BigDecimal.valueOf(c[0]), "column", java.math.BigDecimal.valueOf(c[1]));
    }

    @Action(id = "clear_screen", name = "Clear screen", category = "Terminal", timeoutSeconds = 120, description = "Erase all input fields locally, or send the Clear key to the host.",
            panel = "session | send_to_host")
    public Map<String, Object> clearScreen(ActionContext ctx,
            @Input(name = "send_to_host", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Send the Clear key to the host (blanks the whole screen) instead of only erasing input fields.") boolean host,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = "Session name.") String session) {
        Session t = s(ctx, session);
        if (host) { t.cmd("Clear"); t.cmd("Wait(30,InputField)"); }
        else t.cmd("EraseInput");
        return Map.of();
    }

    /** Screen windows open on a desktop; tests that only check what Show and Hide send to the host turn them off. */
    static volatile boolean screenWindows = true;

    /** Opens (or brings to the front) the live screen window of a session; without a desktop it only notes that in the log. */
    private static void openWindow(ActionContext ctx, String session, Session t, boolean onTop) {
        if (!screenWindows || java.awt.GraphicsEnvironment.isHeadless()) {
            ctx.info("This runner has no desktop to show the terminal on; the session goes on without a window (Get screen text reads what the host shows).");
            return;
        }
        TerminalScreenWindow w = t.window;
        if (w != null && w.isOpen()) { w.toFront(); return; }
        try { t.window = TerminalScreenWindow.open(TerminalScreenWindow.title(session, t.host), t::snapshot, onTop); }
        catch (RuntimeException e) { ctx.warn("The terminal screen window could not open (" + e.getMessage() + "); the session goes on without it."); }
    }

    @Action(id = "show_terminal", name = "Show terminal", category = "Terminal",
            description = "Show a read-only window with the session's live screen and cursor, for a person watching an attended run; without a desktop it only notes that in the log.",
            panel = "session | always_on_top")
    public Map<String, Object> showTerminal(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = "Session name.") String session,
            @Input(name = "always_on_top", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Keep the window in front of other windows.") boolean onTop) {
        openWindow(ctx, session, s(ctx, session), onTop);
        return Map.of();
    }

    /** Earlier signature, kept for callers written before always_on_top. */
    public Map<String, Object> showTerminal(ActionContext ctx, String session) { return showTerminal(ctx, session, false); }

    @Action(id = "hide_terminal", name = "Hide terminal", category = "Terminal", description = "Close the session's screen window; the session stays connected.",
            panel = "session")
    public Map<String, Object> hideTerminal(ActionContext ctx, @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = "Session name.") String session) {
        Session t = s(ctx, session);
        if (t.window == null) ctx.info("No screen window is open for session '" + session + "'.");
        t.closeScreenWindow();
        return Map.of();
    }

    @Action(id = "set_key_mapping", name = "Set key mapping", category = "Terminal",
            description = "Give keys friendly names, or change what a key sends, for this session: a key (Submit = Enter), a raw escape sequence on VT hosts (PageUp = \\x1b[5~) or a macro of text and {keys}; used by Press key and by the keys of Type text and Set field.",
            panel = "session, mappings")
    @Output(name = "mappings", type = OoaType.DICTIONARY, description = "All names set in this session.")
    public Map<String, Object> setKeyMapping(ActionContext ctx,
            @Input(name = "mappings", type = OoaType.DICTIONARY, example = "{\"Submit\": \"Enter\", \"F1\": \"\\\\x1b[11~\", \"Clear line\": \"{Home}{EraseEOF}\"}",
                    description = "Name or key to what it sends: a key, a raw escape sequence starting with \\ (VT hosts), or text with {keys}; an empty value removes the name.") Map<String, Object> mappings,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"terminal\"", description = "Session name.") String session) {
        Session t = s(ctx, session);
        if (mappings != null) for (var e : mappings.entrySet()) {
            String alias = aliasKey(e.getKey());
            if (alias.isEmpty()) throw new ActionException("TERMINAL.BAD_KEY", "A key mapping needs a name", "Give each mapping a name, e.g. Submit or PageUp.");
            String target = e.getValue() == null ? "" : com.oneofficeautomation.runner.Values.text(e.getValue()).trim();
            if (target.isEmpty()) { t.keyAliases.remove(alias); continue; }
            keyParts(target, t);   // checked now, so a typo stops this step rather than a later one
            t.keyAliases.put(alias, target);
        }
        return Map.of("mappings", new LinkedHashMap<String, Object>(new TreeMap<>(t.keyAliases)));
    }
}
