package com.oneofficeautomation.packages;

import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.oneofficeautomation.sdk.ActionException;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

/** A VT100/ANSI host reached over SSH; the screen and keys are handled by {@link VtSession}. */
final class VtSshSession extends VtSession {
    private final com.jcraft.jsch.Session ssh;
    private final ChannelShell shell;

    private VtSshSession(com.jcraft.jsch.Session ssh, ChannelShell shell, InputStream fromHost, OutputStream toHost, VtScreen screen, String emulation, Charset charset) {
        super(fromHost, toHost, screen, emulation, charset, "ooa-terminal-vt");
        this.ssh = ssh; this.shell = shell;
    }

    /** Signs in, opens a shell with a pseudo-terminal of the given size, and starts reading the screen (UTF-8, VT100 keys). */
    static VtSshSession open(String host, int port, String user, String password, Path keyFile, String keyPassphrase, String fingerprint,
                             String term, int rows, int cols, int timeoutMs, Consumer<String> warn) {
        return open(host, port, user, password, keyFile, keyPassphrase, fingerprint, term, new VtScreen(rows, cols), StandardCharsets.UTF_8, timeoutMs, warn);
    }

    /** As above, on a prepared screen (its size, auto-wrap and device answer) and with the given character set. */
    static VtSshSession open(String host, int port, String user, String password, Path keyFile, String keyPassphrase, String fingerprint,
                             String term, VtScreen screen, Charset charset, int timeoutMs, Consumer<String> warn) {
        com.jcraft.jsch.Session s = null;
        try {
            JSch j = new JSch();
            if (keyFile != null) {
                if (!Files.isRegularFile(keyFile)) throw new ActionException("TERMINAL.KEY_FILE_NOT_FOUND", "Key file not found: " + keyFile, "Check the key_file path.");
                try {
                    if (keyPassphrase != null) j.addIdentity(keyFile.toString(), keyPassphrase); else j.addIdentity(keyFile.toString());
                } catch (JSchException e) {
                    throw new ActionException("TERMINAL.BAD_KEY_FILE", "The key file could not be read: " + e.getMessage(), "Use an OpenSSH or PEM private key, and give key_passphrase when the key is protected.");
                }
            }
            s = j.getSession(user, host, port);
            if (password != null) s.setPassword(password);
            s.setConfig("StrictHostKeyChecking", "no");
            s.setTimeout(timeoutMs);
            s.connect(timeoutMs);
            String actual = s.getHostKey().getFingerPrint(j);
            if (fingerprint != null && !fingerprint.isBlank()) {
                if (!fingerprint.trim().equalsIgnoreCase(actual)) throw new ActionException("TERMINAL.HOST_KEY_MISMATCH",
                        "Host fingerprint " + actual + " does not match the expected one", "This may be a different machine; confirm the fingerprint with the host's owner.");
            } else warn.accept("SSH host key not pinned (host fingerprint " + actual + "); set host_key_fingerprint to verify the host.");
            s.setTimeout(0);
            ChannelShell ch = (ChannelShell) s.openChannel("shell");
            ch.setPtyType(term, screen.cols, screen.rows, 0, 0);
            InputStream in = ch.getInputStream();
            OutputStream out = ch.getOutputStream();
            ch.connect(timeoutMs);
            return new VtSshSession(s, ch, in, out, screen, term, charset);
        } catch (JSchException e) {
            if (s != null) s.disconnect();
            String m = String.valueOf(e.getMessage());
            if (m.contains("Auth")) throw new ActionException("TERMINAL.AUTH_FAILED", "Sign-in to " + host + " failed", "Check the user, password or key file.");
            throw new ActionException("TERMINAL.CONNECT_FAILED", "Could not connect to " + host + ":" + port + ": " + m, "Check the host, port (22 for SSH) and network.", true);
        } catch (IOException e) {
            if (s != null) s.disconnect();
            throw new ActionException("TERMINAL.CONNECT_FAILED", "Could not open a terminal on " + host + ": " + e.getMessage(), "Check that the account may open an interactive shell.", true);
        } catch (RuntimeException e) {
            if (s != null) s.disconnect();
            throw e;
        }
    }

    @Override boolean connected() { return shell.isConnected(); }

    @Override void disconnect() {
        shell.disconnect();
        ssh.disconnect();
    }
}
