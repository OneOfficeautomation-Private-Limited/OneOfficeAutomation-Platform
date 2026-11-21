package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionException;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

/**
 * A VT100/ANSI, Linux or SCO ANSI host reached over Telnet (RFC 854); the screen and keys are handled by
 * {@link VtSession}. The client tells the host its terminal kind (RFC 1091) and screen size (RFC 1073), lets the host
 * echo and suppress go-ahead, and declines every other option. Telnet sends the password in plain text, so SSH is
 * preferred wherever the host offers it.
 */
final class VtTelnetSession extends VtSession {
    static final int IAC = 255, DONT = 254, DO = 253, WONT = 252, WILL = 251, SB = 250, SE = 240;
    static final int BINARY = 0, ECHO = 1, SGA = 3, TTYPE = 24, NAWS = 31;

    private final Socket socket;

    private VtTelnetSession(Socket socket, InputStream in, OutputStream out, VtScreen screen, String emulation, Charset charset) {
        super(in, out, screen, emulation, charset, "ooa-terminal-telnet");
        this.socket = socket;
    }

    /** Connects, and starts reading the screen; the first screen (usually a sign-in prompt) is waited for by Connect. */
    static VtTelnetSession open(String host, int port, String term, VtScreen screen, Charset charset, int timeoutMs) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setTcpNoDelay(true);
            OutputStream raw = new BufferedOutputStream(s.getOutputStream());
            Telnet t = new Telnet(s.getInputStream(), raw, term, screen.cols, screen.rows);
            return new VtTelnetSession(s, t, t.output(), screen, term, charset);
        } catch (UnknownHostException e) {
            close(s);
            throw new ActionException("TERMINAL.CONNECT_FAILED", "Unknown host " + host, "Check the host name.");
        } catch (IOException e) {
            close(s);
            throw new ActionException("TERMINAL.CONNECT_FAILED", "Could not connect to " + host + ":" + port + ": " + e.getMessage(), "Check the host, port (23 for Telnet) and network.", true);
        }
    }

    private static void close(Socket s) { try { s.close(); } catch (IOException ignored) { } }

    @Override boolean connected() { return !socket.isClosed(); }

    @Override void disconnect() { close(socket); }

    /**
     * The Telnet layer: reading strips commands and answers option requests; writing doubles 0xFF and, until the host
     * agrees to binary, sends a carriage return as CR NUL as the protocol asks.
     */
    static final class Telnet extends FilterInputStream {
        private final OutputStream out;
        private final byte[] term;
        private final int cols, rows;
        private final Set<Integer> agreedLocal = new HashSet<>(), agreedRemote = new HashSet<>();
        private volatile boolean binaryOut;

        Telnet(InputStream in, OutputStream out, String term, int cols, int rows) {
            super(in);
            this.out = out; this.term = term.toUpperCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII); this.cols = cols; this.rows = rows;
        }

        @Override public int read() throws IOException {
            while (true) {
                int b = in.read();
                if (b != IAC) return b;
                int c = in.read();
                if (c < 0) return -1;
                switch (c) {
                    case IAC -> { return IAC; }
                    case DO, DONT, WILL, WONT -> { int opt = in.read(); if (opt < 0) return -1; negotiate(c, opt); }
                    case SB -> subnegotiation();
                    default -> { /* NOP, GA, DM, ...: nothing to do */ }
                }
            }
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            int first = read();
            if (first < 0) return -1;
            b[off] = (byte) first;
            int n = 1;
            // keep going while more is already waiting, so the screen is fed in large pieces
            while (n < len && in.available() > 0) {
                int next = in.read();
                if (next < 0) break;
                if (next == IAC) {
                    int c = in.read();
                    if (c < 0) break;
                    if (c == IAC) { b[off + n++] = (byte) IAC; continue; }
                    if (c == DO || c == DONT || c == WILL || c == WONT) { int opt = in.read(); if (opt < 0) break; negotiate(c, opt); }
                    else if (c == SB) subnegotiation();
                    continue;
                }
                b[off + n++] = (byte) next;
            }
            return n;
        }

        @Override public boolean markSupported() { return false; }

        /** How this client answers an option request; it answers only a change, so requests never loop. */
        void negotiate(int verb, int opt) throws IOException {
            switch (verb) {
                case DO -> {
                    boolean yes = opt == TTYPE || opt == NAWS || opt == SGA || opt == BINARY;
                    if (yes) {
                        if (agreedLocal.add(opt)) send(IAC, WILL, opt);
                        if (opt == NAWS) sendSize();
                        if (opt == BINARY) binaryOut = true;
                    } else send(IAC, WONT, opt);
                }
                case DONT -> { if (agreedLocal.remove(opt)) send(IAC, WONT, opt); if (opt == BINARY) binaryOut = false; }
                case WILL -> {
                    boolean yes = opt == ECHO || opt == SGA || opt == BINARY;
                    if (yes) { if (agreedRemote.add(opt)) send(IAC, DO, opt); }
                    else send(IAC, DONT, opt);
                }
                case WONT -> { if (agreedRemote.remove(opt)) send(IAC, DONT, opt); }
                default -> { }
            }
        }

        private void subnegotiation() throws IOException {
            ByteArrayOutputStream sb = new ByteArrayOutputStream();
            for (int b; (b = in.read()) >= 0; ) {
                if (b == IAC) {
                    int c = in.read();
                    if (c == SE || c < 0) break;
                    sb.write(c);
                } else sb.write(b);
            }
            byte[] d = sb.toByteArray();
            if (d.length >= 2 && (d[0] & 0xff) == TTYPE && d[1] == 1) {          // SEND: answer IS <terminal kind>
                ByteArrayOutputStream r = new ByteArrayOutputStream();
                r.write(IAC); r.write(SB); r.write(TTYPE); r.write(0); r.writeBytes(term); r.write(IAC); r.write(SE);
                synchronized (out) { out.write(r.toByteArray()); out.flush(); }
            }
        }

        private void sendSize() throws IOException {
            ByteArrayOutputStream r = new ByteArrayOutputStream();
            r.write(IAC); r.write(SB); r.write(NAWS);
            for (int v : new int[]{cols >> 8, cols & 0xff, rows >> 8, rows & 0xff}) { r.write(v); if (v == IAC) r.write(IAC); }
            r.write(IAC); r.write(SE);
            synchronized (out) { out.write(r.toByteArray()); out.flush(); }
        }

        private void send(int... bytes) throws IOException {
            synchronized (out) { for (int b : bytes) out.write(b); out.flush(); }
        }

        /** The stream the terminal writes keys and text to. */
        OutputStream output() {
            return new OutputStream() {
                @Override public void write(int b) throws IOException { write(new byte[]{(byte) b}, 0, 1); }
                @Override public void write(byte[] b, int off, int len) throws IOException {
                    synchronized (out) { out.write(escape(b, off, len, binaryOut)); }
                }
                @Override public void flush() throws IOException { synchronized (out) { out.flush(); } }
            };
        }

        /** Data bytes as Telnet sends them: 0xFF doubled, and (outside binary mode) a lone CR followed by NUL. */
        static byte[] escape(byte[] b, int off, int len, boolean binary) {
            ByteArrayOutputStream o = new ByteArrayOutputStream(len + 8);
            for (int i = off; i < off + len; i++) {
                int v = b[i] & 0xff;
                o.write(v);
                if (v == IAC) o.write(IAC);
                else if (v == '\r' && !binary && (i + 1 >= off + len || b[i + 1] != '\n')) o.write(0);
            }
            return o.toByteArray();
        }
    }
}
