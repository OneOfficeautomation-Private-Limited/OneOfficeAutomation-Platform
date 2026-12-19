package com.oneofficeautomation.packages.transfer;

import com.jcraft.jsch.*;
import com.oneofficeautomation.runner.Values;
import com.oneofficeautomation.sdk.*;
import org.apache.commons.net.ftp.*;

import java.io.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

/** FTP, FTPS and SFTP: list, upload, download, rename, delete and create folders. */
@OoaPackage(id = "ooa.file_transfer", name = "FTP / SFTP", version = "1.0.0", description = "Connect to FTP, FTPS or SFTP servers to list, upload, download, rename and delete files.")
public final class FileTransferPackage {

    interface Conn extends AutoCloseable {
        List<Object> list(String dir) throws Exception;
        void download(String remote, Path local) throws Exception;
        void upload(Path local, String remote) throws Exception;
        void delete(String remote) throws Exception;
        void rename(String from, String to) throws Exception;
        void mkdir(String dir) throws Exception;
        void rmdir(String dir) throws Exception;
        void cd(String dir) throws Exception;
        String pwd() throws Exception;
        /** Best effort: set a remote file's modified time; servers that cannot are left as they are. */
        default void setModified(String remote, java.time.Instant time) throws Exception { }
        /** Listing with the most exact times the server offers, for comparing files; rows as in list. */
        default List<Object> listExact(String dir) throws Exception { return list(dir); }
        /** Seconds two modified times may differ by and still count as the same. */
        default long timeToleranceSeconds() { return 2; }
        @Override void close();
    }

    static final class Ftp implements Conn {
        final FTPClient c;
        Boolean mlsd;   // whether the server offers MLSD (UTC times to the second); asked once
        /** RU-027: the zone the server writes LIST times in; null keeps the FTP library's reading, in the runner's own zone. */
        final java.time.ZoneId listZone;
        Ftp(FTPClient c) { this(c, null); }
        Ftp(FTPClient c, java.time.ZoneId listZone) { this.c = c; this.listZone = listZone; }
        private void check(boolean ok, String what) throws IOException { if (!ok) throw new IOException(what + " failed: " + c.getReplyString().trim()); }
        boolean exactTimes() {
            if (mlsd == null) { try { mlsd = c.hasFeature("MLST") || c.hasFeature("MLSD"); } catch (IOException e) { mlsd = false; } }
            return mlsd;
        }
        public List<Object> listExact(String dir) throws IOException {
            boolean exact = exactTimes();
            FTPFile[] files = exact ? c.mlistDir(dir) : c.listFiles(dir);
            // an empty answer may mean a missing folder; a sync must not take that for "no files"
            if (!FTPReply.isPositiveCompletion(c.getReplyCode())) throw new FileNotFoundException("Listing " + dir + " failed: " + c.getReplyString().trim());
            return rows(files, exact ? null : listZone);   // MLSD times are UTC already
        }
        public long timeToleranceSeconds() { return exactTimes() ? 2 : 60; }   // LIST gives times to the minute, in listZone
        public List<Object> list(String dir) throws IOException { return rows(c.listFiles(dir), listZone); }
        /** Rows {name, is_folder, size, modified (UTC)}; listZone, when given, is the zone the LIST text's clock times are in. */
        static List<Object> rows(FTPFile[] files, java.time.ZoneId listZone) {
            List<Object> rows = new ArrayList<>();
            for (FTPFile f : files) {
                if (f == null || f.getName().equals(".") || f.getName().equals("..")) continue;
                rows.add(new ArrayList<>(Arrays.asList(f.getName(), f.isDirectory(), BigDecimal.valueOf(f.getSize()), utc(f.getTimestamp(), listZone))));
            }
            return rows;
        }
        /** RU-027: the listed clock time (as the library parsed it, in the calendar's zone) read in listZone, as UTC. */
        static LocalDateTime utc(java.util.Calendar t, java.time.ZoneId listZone) {
            if (t == null) return null;
            java.time.Instant at = t.toInstant();
            if (listZone != null) at = LocalDateTime.ofInstant(at, t.getTimeZone().toZoneId()).atZone(listZone).toInstant();
            return LocalDateTime.ofInstant(at, ZoneOffset.UTC);
        }
        public void download(String r, Path l) throws IOException { try (OutputStream o = Files.newOutputStream(l)) { check(c.retrieveFile(r, o), "Download of " + r); } }
        public void upload(Path l, String r) throws IOException { try (InputStream i = Files.newInputStream(l)) { check(c.storeFile(r, i), "Upload to " + r); } }
        public void delete(String r) throws IOException { check(c.deleteFile(r), "Delete of " + r); }
        public void rename(String f, String t) throws IOException { check(c.rename(f, t), "Rename of " + f); }
        public void mkdir(String d) throws IOException { check(c.makeDirectory(d), "Create folder " + d); }
        public void rmdir(String d) throws IOException { check(c.removeDirectory(d), "Delete folder " + d); }
        public void cd(String d) throws IOException { check(c.changeWorkingDirectory(d), "Change folder to " + d); }
        public String pwd() throws IOException { String p = c.printWorkingDirectory(); if (p == null) throw new IOException("Cannot read the current folder: " + c.getReplyString().trim()); return p; }
        public void setModified(String r, java.time.Instant t) throws IOException {   // MFMT; many servers support it, the rest refuse it
            c.setModificationTime(r, java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC).format(t));
        }
        public void close() { try { c.logout(); } catch (IOException ignored) { } try { c.disconnect(); } catch (IOException ignored) { } }
    }

    static final class Sftp implements Conn {
        final com.jcraft.jsch.Session s; final ChannelSftp ch;
        Sftp(com.jcraft.jsch.Session s, ChannelSftp ch) { this.s = s; this.ch = ch; }
        public List<Object> list(String dir) throws SftpException {
            List<Object> rows = new ArrayList<>();
            for (Object o : ch.ls(dir == null || dir.isBlank() ? "." : dir)) {
                ChannelSftp.LsEntry e = (ChannelSftp.LsEntry) o;
                if (e.getFilename().equals(".") || e.getFilename().equals("..")) continue;
                SftpATTRS a = e.getAttrs();
                rows.add(new ArrayList<>(Arrays.asList(e.getFilename(), a.isDir(), BigDecimal.valueOf(a.getSize()), LocalDateTime.ofEpochSecond(a.getMTime(), 0, ZoneOffset.UTC))));
            }
            return rows;
        }
        public void download(String r, Path l) throws SftpException { ch.get(r, l.toString()); }
        public void upload(Path l, String r) throws SftpException { ch.put(l.toString(), r); }
        public void delete(String r) throws SftpException { ch.rm(r); }
        public void rename(String f, String t) throws SftpException { ch.rename(f, t); }
        public void mkdir(String d) throws SftpException { ch.mkdir(d); }
        public void rmdir(String d) throws SftpException { ch.rmdir(d); }
        public void cd(String d) throws SftpException { ch.cd(d); }
        public String pwd() throws SftpException { return ch.pwd(); }
        public void setModified(String r, java.time.Instant t) throws SftpException { ch.setMtime(r, (int) t.getEpochSecond()); }
        public void close() { ch.disconnect(); s.disconnect(); }
    }

    private static Conn conn(ActionContext ctx, String name) { return ctx.session(name, Conn.class); }

    private static ActionException fail(Exception e, String what) {
        String m = String.valueOf(e.getMessage());
        if (e instanceof JSchException && m.contains("Auth")) return new ActionException("TRANSFER.AUTH_FAILED", "Sign-in failed: " + m, "Check the user, password or private key.");
        if (e instanceof SftpException se && se.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) return new ActionException("TRANSFER.NOT_FOUND", what + ": no such file or folder", "Check the remote path.");
        if (e instanceof SftpException se && se.id == ChannelSftp.SSH_FX_PERMISSION_DENIED) return new ActionException("TRANSFER.ACCESS_DENIED", what + ": permission denied", "Check that the server account in the connection may read or write this folder.");
        // JSch wraps the socket error ("java.net.ConnectException: Connection refused: getsockopt"): say what it means
        boolean network = e.getCause() instanceof IOException || e instanceof java.net.SocketException || e instanceof java.net.UnknownHostException
                || (e instanceof JSchException && (m.contains("Exception") || m.contains("timeout")));
        if (network) return new ActionException("TRANSFER.UNREACHABLE", what + ": " + com.oneofficeautomation.packages.NetErrors.reason(e, null),
                "Check the host, port and protocol (SFTP is usually port 22, FTP 21, FTPS 990), and that a firewall allows the connection.", true);
        if (e instanceof IOException && !(e instanceof FileNotFoundException)) return new ActionException("TRANSFER.FAILED", what + ": " + com.oneofficeautomation.packages.NetErrors.clean(m), "Check the connection and paths.", true);
        return new ActionException("TRANSFER.FAILED", what + ": " + com.oneofficeautomation.packages.NetErrors.clean(m), "Check the server's address, port and the sign-in in the connection; the message has the server's answer.");
    }

    public Map<String, Object> connect(ActionContext ctx, String protocol, String host, Integer port, String user, Object password, String key, Object keyPass,
                                       String fingerprint, String session, boolean passive, boolean implicit, String mode, int timeout) {
        return connect(ctx, protocol, host, port, user, password, key, keyPass, fingerprint, session, passive, implicit, mode, timeout, 0, 5, null);
    }

    public Map<String, Object> connect(ActionContext ctx, String protocol, String host, Integer port, String user, Object password, String key, Object keyPass,
                                       String fingerprint, String session, boolean passive, boolean implicit, String mode, int timeout, int retryAttempts, double retryDelay, String startFolder) {
        return connect(ctx, protocol, host, port, user, password, key, keyPass, fingerprint, session, passive, implicit, mode, timeout, retryAttempts, retryDelay, startFolder, false, null);
    }

    public Map<String, Object> connect(ActionContext ctx, String protocol, String host, Integer port, String user, Object password, String key, Object keyPass,
                                       String fingerprint, String session, boolean passive, boolean implicit, String mode, int timeout, int retryAttempts, double retryDelay, String startFolder,
                                       boolean anonymous, String ftpsEncryption) {
        return connect(ctx, protocol, host, port, user, password, key, keyPass, fingerprint, session, passive, implicit, mode, timeout, retryAttempts, retryDelay, startFolder, anonymous, ftpsEncryption, null);
    }

    @Action(id = "connect", name = "Connect", category = "Connection", timeoutSeconds = 600, capabilities = "network",
            description = "Connect and sign in to an FTP, FTPS or SFTP server, optionally trying again when the server cannot be reached and starting in a chosen folder.",
            panel = "protocol, host, port, anonymous, user, password, private_key, key_passphrase, host_key_fingerprint, passive_mode, ftps_encryption, implicit_tls, transfer_mode, session"
                    + " | timeout_seconds, [Try again when connecting fails: retry_attempts, retry_delay_seconds], start_folder, server_time_zone")
    public Map<String, Object> connect(ActionContext ctx,
            @Input(name = "protocol", type = OoaType.STRING, enumValues = {"sftp", "ftps", "ftp"}, description = "sftp (SSH), ftps (FTP over TLS) or plain ftp.") String protocol,
            @Input(name = "host", type = OoaType.STRING, description = "Server name or address.") String host,
            @Input(name = "port", type = OoaType.NUMBER, required = false, min = 1, max = 65535, description = "Port; 22 for SFTP, 21 for FTP/FTPS when empty.") Integer port,
            @Input(name = "user", type = OoaType.STRING, required = false, acceptsCredential = true, visibleWhen = "anonymous!=true", description = "User name; it may come from the vault.") String user,
            @Input(name = "password", type = OoaType.CREDENTIAL, required = false, description = "Password from the vault.") Object password,
            @Input(name = "private_key", type = OoaType.FILE, required = false, visibleWhen = "protocol=sftp", description = "SFTP private key file (instead of a password).") String key,
            @Input(name = "key_passphrase", type = OoaType.CREDENTIAL, required = false, visibleWhen = "protocol=sftp", description = "Private key passphrase.") Object keyPass,
            @Input(name = "host_key_fingerprint", type = OoaType.STRING, required = false, visibleWhen = "protocol=sftp", description = "Expected SFTP server fingerprint (SHA256:...); strongly recommended.") String fingerprint,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session,
            @Input(name = "passive_mode", type = OoaType.BOOLEAN, required = false, defaultValue = "true", visibleWhen = "protocol=ftp|ftps", description = "FTP/FTPS: the client opens the data connections (works through most firewalls); false uses active mode.") boolean passive,
            @Input(name = "implicit_tls", type = OoaType.BOOLEAN, required = false, defaultValue = "false", visibleWhen = "protocol=ftps", description = "FTPS: use implicit TLS (usually port 990) instead of explicit TLS after connecting.") boolean implicit,
            @Input(name = "transfer_mode", type = OoaType.STRING, required = false, defaultValue = "\"binary\"", enumValues = {"binary", "ascii"},
                    visibleWhen = "protocol=ftp|ftps", description = "FTP/FTPS: binary copies files byte for byte; ascii converts line endings of text files.") String mode,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "20", description = "How long to wait when connecting and for each server reply.") int timeout,
            @Input(name = "retry_attempts", type = OoaType.NUMBER, required = false, defaultValue = "0", min = 0, max = 20,
                    description = "How many more times to try when the server cannot be reached or drops the connection; 0 tries once. A wrong password or server fingerprint is never retried.") int retryAttempts,
            @Input(name = "retry_delay_seconds", type = OoaType.NUMBER, required = false, defaultValue = "5", min = 0, max = 600,
                    description = "Seconds to wait between tries.") double retryDelay,
            @Input(name = "start_folder", type = OoaType.STRING, required = false, example = "/outgoing",
                    description = "Remote folder to change to right after signing in; later relative paths start from it.") String startFolder,
            @Input(name = "anonymous", type = OoaType.BOOLEAN, required = false, defaultValue = "false", visibleWhen = "protocol=ftp|ftps",
                    description = "Sign in as anonymous, for public FTP servers (G5).") boolean anonymous,
            @Input(name = "ftps_encryption", type = OoaType.STRING, required = false, enumValues = {"explicit", "implicit"}, visibleWhen = "protocol=ftps",
                    description = "FTPS: explicit (TLS after connecting, usually port 21) or implicit (TLS from the start, usually 990); overrides implicit_tls (G5).") String ftpsEncryption,
            @Input(name = "server_time_zone", type = OoaType.STRING, required = false, defaultValue = "\"local\"", visibleWhen = "protocol=ftp|ftps",
                    description = "FTP/FTPS: the time zone of the times in the server's plain folder listing. local (the default, as before) reads them in the runner's own time zone; "
                            + "give UTC or a name such as Asia/Kolkata when the server is in another zone, which many servers are (UTC). Servers that give exact times (MLSD) are always read as UTC.") String serverTimeZone) {
        java.time.ZoneId listZone = listZone(serverTimeZone);
        if (anonymous) {
            if (protocol.equals("sftp")) throw new ActionException("TRANSFER.BAD_OPTION", "SFTP has no anonymous sign-in", "Give a user, or use ftp.");
            user = "anonymous";
            if (password == null) password = new SecureString("guest@example.com", "anonymous");
        }
        if (user == null || user.isBlank()) throw new ActionException("TRANSFER.BAD_OPTION", "Give the user name", "Fill in user, or tick anonymous for a public FTP server.");
        if (ftpsEncryption != null && !ftpsEncryption.isBlank()) implicit = ftpsEncryption.strip().equalsIgnoreCase("implicit");
        String tm = mode == null || mode.isBlank() ? "binary" : mode.strip().toLowerCase(Locale.ROOT);
        if (!tm.equals("binary") && !tm.equals("ascii")) throw new ActionException("TRANSFER.BAD_MODE", "Unknown transfer_mode '" + mode + "'", "Use binary or ascii.");
        if (implicit && !protocol.equals("ftps")) throw new ActionException("TRANSFER.BAD_OPTION", "implicit_tls applies to ftps only", "Set protocol to ftps or turn off implicit_tls.");
        if (retryAttempts < 0 || retryAttempts > 20) throw new ActionException("TRANSFER.BAD_OPTION", "retry_attempts must be from 0 to 20, not " + retryAttempts, "Use 0 to try once, or a small number such as 3.");
        if (retryDelay < 0 || retryDelay > 600 || Double.isNaN(retryDelay))
            throw new ActionException("TRANSFER.BAD_OPTION", "retry_delay_seconds must be from 0 to 600, not " + retryDelay, "Use a delay such as 5 seconds.");
        for (int attempt = 0; ; attempt++) {
            try {
                Conn c = connectOnce(ctx, protocol, host, port, user, password, key, keyPass, fingerprint, passive, implicit, tm, timeout, listZone);
                if (startFolder != null && !startFolder.isBlank()) {
                    try { c.cd(startFolder.strip()); }
                    catch (Exception e) { c.close(); throw fail(e, "Changing folder to " + startFolder.strip()); }
                }
                ctx.sessions().put(session, c);
                return Map.of();
            } catch (ActionException e) {
                if (attempt >= retryAttempts || !retryable(e)) {
                    if (attempt > 0) throw new ActionException(e.code(), e.getMessage() + " (after " + (attempt + 1) + " tries)", e.suggestedFix(), e.retryable());
                    throw e;
                }
                ctx.warn("Connecting to " + host + " failed (try " + (attempt + 1) + " of " + (retryAttempts + 1) + "): " + com.oneofficeautomation.packages.NetErrors.reason(e, null) + "; trying again in " + retryDelay + " s.");
                pause(ctx, retryDelay);
            }
        }
    }

    /** RU-027: the zone of a plain FTP listing's times; empty or local is null, the runner's own zone as before (opt-in for others). */
    static java.time.ZoneId listZone(String name) {
        if (name == null || name.isBlank() || name.strip().equalsIgnoreCase("local")) return null;
        try { return java.time.ZoneId.of(name.strip()); }
        catch (java.time.DateTimeException e) { throw new ActionException("TRANSFER.BAD_OPTION", "Unknown server_time_zone '" + name + "'", "Use UTC, local or a name such as Europe/London or Asia/Kolkata."); }
    }

    /** Connection problems are worth another try; a refused sign-in, a wrong fingerprint or a missing start folder are not. */
    static boolean retryable(ActionException e) {
        return switch (e.code()) {
            case "TRANSFER.AUTH_FAILED", "TRANSFER.HOST_KEY_MISMATCH", "TRANSFER.NOT_FOUND", "TRANSFER.ACCESS_DENIED", "TRANSFER.BAD_MODE", "TRANSFER.BAD_OPTION" -> false;
            default -> e.getMessage() == null || !e.getMessage().startsWith("Changing folder to ");
        };
    }

    private static void pause(ActionContext ctx, double seconds) {
        long end = System.nanoTime() + (long) (seconds * 1e9);
        while (true) {
            ctx.checkCancelled();
            long left = end - System.nanoTime();
            if (left <= 0) return;
            try { Thread.sleep(Math.min(250, Math.max(1, left / 1_000_000))); }
            catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw new ActionException("TRANSFER.CANCELLED", "Stopped while waiting to connect again", "The run was stopped before this step finished. Run the agent again when it should go on."); }
        }
    }

    /** One connection and sign-in; the caller stores the session. */
    private static Conn connectOnce(ActionContext ctx, String protocol, String host, Integer port, String user, Object password, String key, Object keyPass,
                                    String fingerprint, boolean passive, boolean implicit, String tm, int timeout, java.time.ZoneId listZone) {
        String pw = password instanceof SecureString s ? s.reveal() : null;
        int ms = (int) Math.max(1000, Math.min(600_000L, timeout * 1000L));
        try {
            Conn c;
            if (protocol.equals("sftp")) {
                JSch j = new JSch();
                if (key != null && !key.isBlank()) {
                    if (keyPass instanceof SecureString kp) j.addIdentity(ctx.resolvePath(key).toString(), kp.reveal()); else j.addIdentity(ctx.resolvePath(key).toString());
                }
                com.jcraft.jsch.Session s = j.getSession(user, host, port == null ? 22 : port);
                if (pw != null) s.setPassword(pw);
                s.setConfig("StrictHostKeyChecking", "no");
                s.setTimeout(ms);
                s.connect(ms);
                String actual = s.getHostKey().getFingerPrint(j);
                if (fingerprint != null && !fingerprint.isBlank()) {
                    if (!fingerprint.trim().equalsIgnoreCase(actual)) { s.disconnect(); throw new ActionException("TRANSFER.HOST_KEY_MISMATCH",
                            "Server fingerprint " + actual + " does not match the expected one", "Possible man-in-the-middle attack; confirm the fingerprint with the server owner."); }
                } else ctx.warn("SFTP host key not pinned (server fingerprint " + actual + "); set host_key_fingerprint to verify the server.");
                ChannelSftp ch = (ChannelSftp) s.openChannel("sftp");
                ch.connect(ms);
                c = new Sftp(s, ch);
            } else {
                FTPClient f = protocol.equals("ftps") ? new FTPSClient(implicit) : new FTPClient();
                f.setConnectTimeout(ms);
                f.setDefaultTimeout(ms);
                f.connect(host, port == null ? (implicit ? 990 : 21) : port);
                if (!FTPReply.isPositiveCompletion(f.getReplyCode())) { f.disconnect(); throw new IOException("Server refused the connection: " + f.getReplyString()); }
                if (!f.login(user, pw == null ? "" : pw)) { f.disconnect(); throw new ActionException("TRANSFER.AUTH_FAILED", "FTP sign-in failed", "Check the user and password."); }
                if (f instanceof FTPSClient s) { s.execPBSZ(0); s.execPROT("P"); }
                if (passive) f.enterLocalPassiveMode(); else f.enterLocalActiveMode();
                f.setFileType(tm.equals("ascii") ? FTP.ASCII_FILE_TYPE : FTP.BINARY_FILE_TYPE);
                if (protocol.equals("ftp")) ctx.warn("Plain FTP sends passwords unencrypted; prefer SFTP or FTPS.");
                c = new Ftp(f, listZone);
            }
            return c;
        } catch (ActionException e) { throw e;
        } catch (Exception e) { throw fail(e, "Connecting to " + host); }
    }

    @Action(id = "list", name = "List files", category = "Files", idempotent = true, timeoutSeconds = 300, capabilities = "network", description = "List a remote folder.",
            panel = "session, folder, pattern, kind | modified_after, modified_before")
    @Output(name = "table", type = OoaType.TABLE, description = "Columns: name, is_folder, size, modified.")
    public Map<String, Object> list(ActionContext ctx,
            @Input(name = "folder", type = OoaType.STRING, required = false, defaultValue = "\".\"", description = "Remote folder.") String dir,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session,
            @Input(name = "pattern", type = OoaType.STRING, required = false, defaultValue = "\"*\"", example = "*.csv", description = "Only names matching this wildcard (* and ?).") String pattern,
            @Input(name = "kind", type = OoaType.STRING, required = false, defaultValue = "\"all\"", enumValues = {"all", "files", "folders"}, description = "List files, folders or both.") String kind,
            @Input(name = "modified_after", type = OoaType.DATETIME, required = false, description = "Only items changed on or after this time (UTC) (G5).") LocalDateTime after,
            @Input(name = "modified_before", type = OoaType.DATETIME, required = false, description = "Only items changed before this time (UTC) (G5).") LocalDateTime before) {
        java.util.function.Predicate<String> m = wildcard(pattern);
        String k = kind == null || kind.isBlank() ? "all" : kind;
        try {
            List<Object> rows = new ArrayList<>();
            for (Object o : conn(ctx, session).list(dir)) {
                List<?> r = (List<?>) o;
                boolean folder = Boolean.TRUE.equals(r.get(1));
                if (!m.test(String.valueOf(r.get(0))) || (k.equals("files") && folder) || (k.equals("folders") && !folder) || !within(r, after, before)) continue;
                rows.add(o);
            }
            return Map.of("table", Values.table(List.of("name", "is_folder", "size", "modified"), rows));
        }
        catch (Exception e) { throw fail(e, "Listing " + dir); }
    }

    public Map<String, Object> list(ActionContext ctx, String dir, String session, String pattern, String kind) { return list(ctx, dir, session, pattern, kind, null, null); }

    @Action(id = "download", name = "Download", category = "Files", timeoutSeconds = 3600, capabilities = {"network", "filesystem"}, description = "Download a remote file.",
            panel = "session, remote_path, local_path | overwrite")
    public Map<String, Object> download(ActionContext ctx,
            @Input(name = "remote_path", type = OoaType.STRING, description = "Remote file.") String remote,
            @Input(name = "local_path", type = OoaType.FILE, description = "Where to save it.") String local,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session,
            @Input(name = "overwrite", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Replace an existing local file; when false an existing file stops the step.") boolean overwrite) {
        Path l = ctx.resolvePath(local);
        if (!overwrite && Files.exists(l)) throw new ActionException("FILE.EXISTS", "Local file already exists: " + l, "Set overwrite to true or choose another path.");
        try { if (l.getParent() != null) Files.createDirectories(l.getParent()); conn(ctx, session).download(remote, l); }
        catch (Exception e) { throw fail(e, "Downloading " + remote); }
        return Map.of();
    }

    @Action(id = "upload", name = "Upload", category = "Files", timeoutSeconds = 3600, capabilities = {"network", "filesystem"}, description = "Upload a local file.",
            panel = "session, local_path, remote_path | overwrite")
    public Map<String, Object> upload(ActionContext ctx,
            @Input(name = "local_path", type = OoaType.FILE, description = "File to upload.") String local,
            @Input(name = "remote_path", type = OoaType.STRING, description = "Remote path including the file name.") String remote,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session,
            @Input(name = "overwrite", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Replace an existing remote file; when false an existing file stops the step.") boolean overwrite) {
        Path l = ctx.resolvePath(local);
        if (!Files.isRegularFile(l)) throw new ActionException("FILE.NOT_FOUND", "File not found: " + l, "Check the path.");
        Conn cn = conn(ctx, session);
        if (!overwrite && remoteRow(cn, remote) != null) throw new ActionException("TRANSFER.EXISTS", "Remote file already exists: " + remote, "Set overwrite to true or choose another path.");
        try { cn.upload(l, remote); } catch (Exception e) { throw fail(e, "Uploading to " + remote); }
        return Map.of();
    }

    @Action(id = "delete", name = "Delete", category = "Files", timeoutSeconds = 120, capabilities = "network", description = "Delete a remote file.",
            panel = "session, remote_path")
    public Map<String, Object> delete(ActionContext ctx,
            @Input(name = "remote_path", type = OoaType.STRING, description = "Remote file.") String remote,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session) {
        try { conn(ctx, session).delete(remote); } catch (Exception e) { throw fail(e, "Deleting " + remote); }
        return Map.of();
    }

    @Action(id = "rename", name = "Rename or move", category = "Files", timeoutSeconds = 120, capabilities = "network", description = "Rename or move a remote file.",
            panel = "session, from, to")
    public Map<String, Object> rename(ActionContext ctx,
            @Input(name = "from", type = OoaType.STRING, description = "Current path.") String from,
            @Input(name = "to", type = OoaType.STRING, description = "New path.") String to,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session) {
        try { conn(ctx, session).rename(from, to); } catch (Exception e) { throw fail(e, "Renaming " + from); }
        return Map.of();
    }

    @Action(id = "create_folder", name = "Create folder", category = "Files", timeoutSeconds = 120, capabilities = "network",
            description = "Create a remote folder, and the folders on its path that are missing (e.g. /in/2026/11).",
            panel = "session, folder")
    public Map<String, Object> mkdir(ActionContext ctx,
            @Input(name = "folder", type = OoaType.STRING, description = "Remote folder.") String dir,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session) {
        Conn c = conn(ctx, session);
        // S1 (batch 8): the missing folders on the path first, as a sample found /in/2026 failing when /in was not there
        String d = dir == null ? "" : dir.replace('\\', '/');
        StringBuilder sofar = new StringBuilder(d.startsWith("/") ? "/" : "");
        String[] parts = d.split("/");
        for (int i = 0; i < parts.length - 1; i++) {
            if (parts[i].isEmpty()) continue;
            sofar.append(parts[i]);
            ensureFolder(c, sofar.toString());
            sofar.append('/');
        }
        try { c.mkdir(dir); } catch (Exception e) { throw fail(e, "Creating " + dir); }
        return Map.of();
    }

    // ---------- Working folder and whole folders ----------

    static String join(String dir, String name) {
        if (dir == null || dir.isBlank() || dir.equals(".")) return name;
        return dir.endsWith("/") ? dir + name : dir + "/" + name;
    }

    private static final int MAX_DEPTH = 64;

    /** Remote entry names that would write outside the target folder are refused. */
    static String safeEntry(String name) {
        if (name == null || name.isEmpty() || name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\") || name.contains("\0") || name.contains(":"))
            throw new ActionException("TRANSFER.UNSAFE_NAME", "The server listed an unsafe file name '" + name + "'", "The folder was not copied; check the server.");
        return name;
    }

    /** Wildcard match for remote names: * any text, ? one character; case-insensitive. Empty or * matches everything. */
    static java.util.function.Predicate<String> wildcard(String pattern) {
        if (pattern == null || pattern.isBlank() || pattern.strip().equals("*")) return n -> true;
        StringBuilder re = new StringBuilder();
        for (char ch : pattern.strip().toCharArray()) re.append(ch == '*' ? ".*" : ch == '?' ? "." : java.util.regex.Pattern.quote(String.valueOf(ch)));
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(re.toString(), java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL);
        return n -> n != null && p.matcher(n).matches();
    }

    static String parentOf(String remote) {
        int i = remote.lastIndexOf('/');
        return i < 0 ? "." : i == 0 ? "/" : remote.substring(0, i);
    }

    /** Listing row {name, is_folder, size, modified} of one remote path, or null when it does not exist. */
    static List<?> remoteRow(Conn c, String remote) {
        String name = remote.substring(remote.lastIndexOf('/') + 1);
        try {
            for (Object o : c.list(parentOf(remote))) if (((List<?>) o).get(0).equals(name)) return (List<?>) o;
        } catch (Exception e) { return null; }
        return null;
    }

    static boolean newer(Object remoteModified, Path local) {
        if (!(remoteModified instanceof LocalDateTime t) || !Files.exists(local)) return true;
        try { return t.toInstant(ZoneOffset.UTC).isAfter(Files.getLastModifiedTime(local).toInstant()); } catch (IOException e) { return true; }
    }

    @Action(id = "delete_files", name = "Delete files", category = "Files", timeoutSeconds = 3600, capabilities = "network",
            description = "Delete the files in a remote folder whose names match a wildcard such as *.tmp.",
            panel = "session, folder, pattern")
    @Output(name = "deleted", type = OoaType.LIST, description = "Remote paths of the deleted files.")
    public Map<String, Object> deleteFiles(ActionContext ctx,
            @Input(name = "folder", type = OoaType.STRING, description = "Remote folder.") String dir,
            @Input(name = "pattern", type = OoaType.STRING, example = "*.tmp", description = "Wildcard of the files to delete (* and ?); * deletes every file.") String pattern,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session) {
        if (pattern == null || pattern.isBlank()) throw new ActionException("TRANSFER.NO_PATTERN", "Give the wildcard of the files to delete", "Use * to delete every file in the folder.");
        java.util.function.Predicate<String> m = wildcard(pattern);
        Conn c = conn(ctx, session);
        List<Object> done = new ArrayList<>();
        try {
            for (Object o : c.list(dir)) {
                ctx.checkCancelled();
                List<?> row = (List<?>) o;
                String name = safeEntry(String.valueOf(row.get(0)));
                if (Boolean.TRUE.equals(row.get(1)) || !m.test(name)) continue;
                c.delete(join(dir, name));
                done.add(join(dir, name));
            }
        } catch (ActionException e) { throw e;
        } catch (Exception e) { throw fail(e, "Deleting files in " + dir); }
        return Map.of("deleted", done);
    }

    @Action(id = "change_folder", name = "Change folder", category = "Folders", timeoutSeconds = 120, capabilities = "network",
            description = "Change the session's current remote folder; later relative paths start from it.",
            panel = "session, (Go to: A folder = folder / The parent folder = to_parent)")
    @Output(name = "folder", type = OoaType.STRING, description = "Current remote folder after the change.")
    public Map<String, Object> changeFolder(ActionContext ctx,
            @Input(name = "folder", type = OoaType.STRING, required = false, example = "/outgoing/invoices", description = "Remote folder, absolute or relative to the current one.") String dir,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session,
            @Input(name = "to_parent", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Go up to the parent folder (G5).") boolean toParent) {
        if (toParent) dir = "..";
        if (dir == null || dir.isBlank()) throw new ActionException("TRANSFER.BAD_OPTION", "Give the folder", "Fill in folder, or go to the parent folder.");
        Conn c = conn(ctx, session);
        try { c.cd(dir); return Map.of("folder", c.pwd()); } catch (Exception e) { throw fail(e, "Changing folder to " + dir); }
    }

    public Map<String, Object> changeFolder(ActionContext ctx, String dir, String session) { return changeFolder(ctx, dir, session, false); }

    /** True when a listing row's modified time is inside the range (either end may be empty). */
    static boolean within(List<?> row, LocalDateTime after, LocalDateTime before) {
        Object m = row.get(3);
        if (after == null && before == null) return true;
        if (!(m instanceof LocalDateTime t)) return false;
        return (after == null || !t.isBefore(after)) && (before == null || t.isBefore(before));
    }

    @Action(id = "download_files", name = "Get files", category = "Files", timeoutSeconds = 7200, capabilities = {"network", "filesystem"},
            description = "Download every file of a remote folder whose name matches a pattern, optionally only those changed in a date range (G5).",
            panel = "session, folder, pattern, local_folder, overwrite | modified_after, modified_before, transfer_mode")
    @Output(name = "files", type = OoaType.LIST, description = "The saved local files.")
    public Map<String, Object> downloadFiles(ActionContext ctx,
            @Input(name = "folder", type = OoaType.STRING, required = false, defaultValue = "\".\"", description = "Remote folder.") String dir,
            @Input(name = "pattern", type = OoaType.STRING, required = false, defaultValue = "\"*\"", example = "*.csv", description = "Only names matching this wildcard (* and ?).") String pattern,
            @Input(name = "local_folder", type = OoaType.FILE, description = "Folder on the runner to save into.") String local,
            @Input(name = "overwrite", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Replace local files of the same name; off skips them.") boolean overwrite,
            @Input(name = "modified_after", type = OoaType.DATETIME, required = false, description = "Only files changed on or after this time (UTC).") LocalDateTime after,
            @Input(name = "modified_before", type = OoaType.DATETIME, required = false, description = "Only files changed before this time (UTC).") LocalDateTime before,
            @Input(name = "transfer_mode", type = OoaType.STRING, required = false, enumValues = {"binary", "ascii"}, description = "FTP/FTPS: binary or ascii for these files; the session's when empty.") String mode,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session) {
        Conn c = conn(ctx, session);
        java.util.function.Predicate<String> m = wildcard(pattern);
        Path to = ctx.resolvePath(local);
        List<Object> saved = new ArrayList<>();
        try {
            Files.createDirectories(to);
            mode(c, mode);
            String base = dir == null || dir.isBlank() || dir.equals(".") ? "" : dir.replaceAll("/+$", "") + "/";
            for (Object o : c.list(dir == null || dir.isBlank() ? "." : dir)) {
                List<?> r = (List<?>) o;
                String name = String.valueOf(r.get(0));
                if (Boolean.TRUE.equals(r.get(1)) || !m.test(name) || !within(r, after, before)) continue;
                Path l = to.resolve(name);
                if (Files.exists(l) && !overwrite) { ctx.info("Kept " + l + " (already there)"); continue; }
                ctx.checkCancelled();
                c.download(base + name, l);
                saved.add(l.toString());
            }
        } catch (ActionException e) { throw e; } catch (Exception e) { throw fail(e, "Downloading from " + dir); }
        return Map.of("files", saved);
    }

    @Action(id = "upload_files", name = "Put files", category = "Files", timeoutSeconds = 7200, capabilities = {"network", "filesystem"},
            description = "Upload several local files, or those matching a pattern in a local folder, into a remote folder (G5).",
            panel = "session, (Files: A list of files = files / Files matching a pattern = local_folder, pattern), remote_folder, overwrite | transfer_mode")
    @Output(name = "uploaded", type = OoaType.LIST, description = "The remote paths written.")
    public Map<String, Object> uploadFiles(ActionContext ctx,
            @Input(name = "files", type = OoaType.LIST, required = false, description = "Local files to upload.") List<Object> files,
            @Input(name = "local_folder", type = OoaType.FILE, required = false, description = "A local folder whose matching files are uploaded.") String localFolder,
            @Input(name = "pattern", type = OoaType.STRING, required = false, defaultValue = "\"*\"", description = "With local_folder: only names matching this wildcard.") String pattern,
            @Input(name = "remote_folder", type = OoaType.STRING, required = false, defaultValue = "\".\"", description = "Remote folder to upload into.") String remote,
            @Input(name = "overwrite", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Replace remote files of the same name; off skips them.") boolean overwrite,
            @Input(name = "transfer_mode", type = OoaType.STRING, required = false, enumValues = {"binary", "ascii"}, description = "FTP/FTPS: binary or ascii for these files; the session's when empty.") String mode,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session) {
        List<Path> paths = new ArrayList<>();
        if (files != null) for (Object f : files) paths.add(ctx.resolvePath(com.oneofficeautomation.runner.Values.text(f)));
        if (localFolder != null && !localFolder.isBlank()) {
            java.util.function.Predicate<String> m = wildcard(pattern);
            try (var st = Files.list(ctx.resolvePath(localFolder))) { st.filter(Files::isRegularFile).filter(p -> m.test(p.getFileName().toString())).sorted().forEach(paths::add); }
            catch (IOException e) { throw new ActionException("FILE.NOT_FOUND", "Cannot read the folder " + localFolder + ": " + e.getMessage(), "Check the path."); }
        }
        if (paths.isEmpty()) throw new ActionException("TRANSFER.BAD_OPTION", "No files to upload", "Give files, or a local folder with matching files.");
        Conn c = conn(ctx, session);
        String base = remote == null || remote.isBlank() || remote.equals(".") ? "" : remote.replaceAll("/+$", "") + "/";
        List<Object> done = new ArrayList<>();
        try {
            mode(c, mode);
            for (Path p : paths) {
                if (!Files.isRegularFile(p)) throw new ActionException("FILE.NOT_FOUND", "File not found: " + p, "Check the path.");
                String r = base + p.getFileName();
                if (!overwrite && remoteRow(c, r) != null) { ctx.info("Kept " + r + " (already there)"); continue; }
                ctx.checkCancelled();
                c.upload(p, r);
                done.add(r);
            }
        } catch (ActionException e) { throw e; } catch (Exception e) { throw fail(e, "Uploading to " + remote); }
        return Map.of("uploaded", done);
    }

    /** FTP/FTPS: binary or ascii for the next transfers (SFTP has no transfer type). */
    static void mode(Conn c, String mode) throws IOException {
        if (mode == null || mode.isBlank() || !(c instanceof Ftp f)) return;
        f.c.setFileType(mode.strip().equalsIgnoreCase("ascii") ? FTP.ASCII_FILE_TYPE : FTP.BINARY_FILE_TYPE);
    }

    @Action(id = "delete_folder", name = "Delete folder", category = "Folders", timeoutSeconds = 3600, capabilities = "network",
            description = "Delete a remote folder; a folder with contents is deleted only when recursive is true.",
            panel = "session, folder | recursive")
    @Output(name = "deleted_files", type = OoaType.NUMBER, description = "Files deleted inside the folder.")
    public Map<String, Object> deleteFolder(ActionContext ctx,
            @Input(name = "folder", type = OoaType.STRING, description = "Remote folder to delete.") String dir,
            @Input(name = "recursive", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Also delete everything inside.") boolean recursive,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session) {
        String d = dir == null ? "" : dir.strip();
        if (d.isEmpty() || d.equals(".") || d.equals("/") || d.equals("..") || d.equals("~") || d.matches("/*\\.?/*"))
            throw new ActionException("TRANSFER.PROTECTED", "Refusing to delete '" + dir + "'", "Point to a specific sub-folder.");
        Conn c = conn(ctx, session);
        int[] files = {0};
        try {
            if (!recursive && !c.list(d).isEmpty())
                throw new ActionException("TRANSFER.NOT_EMPTY", "Remote folder is not empty: " + d, "Set recursive to true to delete its contents.");
            removeTree(ctx, c, d, files, 0);
        } catch (ActionException e) { throw e;
        } catch (Exception e) { throw fail(e, "Deleting folder " + d); }
        return Map.of("deleted_files", BigDecimal.valueOf(files[0]));
    }

    private static void removeTree(ActionContext ctx, Conn c, String dir, int[] files, int depth) throws Exception {
        if (depth > MAX_DEPTH) throw new ActionException("TRANSFER.TOO_DEEP", "Folder nesting deeper than " + MAX_DEPTH + " levels under " + dir, "Copy a folder nearer to the files, or flatten the folder structure.");
        for (Object o : c.list(dir)) {
            ctx.checkCancelled();
            List<?> row = (List<?>) o;
            String child = join(dir, safeEntry(String.valueOf(row.get(0))));
            if (Boolean.TRUE.equals(row.get(1))) removeTree(ctx, c, child, files, depth + 1);
            else { c.delete(child); files[0]++; }
        }
        c.rmdir(dir);
    }

    @Action(id = "upload_folder", name = "Upload folder", category = "Folders", timeoutSeconds = 7200, capabilities = {"network", "filesystem"},
            description = "Upload a local folder with all its files and sub-folders, creating remote folders as needed.",
            panel = "session, local_folder, pattern, remote_folder | include_subfolders, overwrite, only_newer")
    @Output(name = "files", type = OoaType.LIST, description = "Remote paths of the uploaded files.")
    public Map<String, Object> uploadFolder(ActionContext ctx,
            @Input(name = "local_folder", type = OoaType.FILE, description = "Local folder to upload.") String local,
            @Input(name = "remote_folder", type = OoaType.STRING, description = "Remote folder that receives the contents.") String remote,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session,
            @Input(name = "pattern", type = OoaType.STRING, required = false, defaultValue = "\"*\"", example = "*.csv", description = "Only files whose names match this wildcard (* and ?).") String pattern,
            @Input(name = "include_subfolders", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Also copy sub-folders and their files.") boolean sub,
            @Input(name = "overwrite", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Replace files that already exist; when false they are skipped.") boolean overwrite,
            @Input(name = "only_newer", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Copy a file only when it is newer than the existing copy (by modified time).") boolean onlyNewer) {
        Copy opts = new Copy(wildcard(pattern), sub, overwrite, onlyNewer);
        Path l = ctx.resolvePath(local);
        if (!Files.isDirectory(l)) throw new ActionException("FILE.NOT_FOUND", "Folder not found: " + l, "Check the local folder path.");
        Conn c = conn(ctx, session);
        List<Object> done = new ArrayList<>();
        try { uploadTree(ctx, c, l, remote, done, 0, opts); }
        catch (ActionException e) { throw e;
        } catch (Exception e) { throw fail(e, "Uploading folder " + l); }
        return Map.of("files", done);
    }

    private static void ensureFolder(Conn c, String dir) {
        try { c.mkdir(dir); } catch (Exception ignored) { }  // usually "already exists"; a real problem shows on the first upload
    }

    /** Options of Upload folder and Download folder. */
    record Copy(java.util.function.Predicate<String> match, boolean subfolders, boolean overwrite, boolean onlyNewer,
                java.util.function.Predicate<Object> when) {
        Copy(java.util.function.Predicate<String> match, boolean subfolders, boolean overwrite, boolean onlyNewer) {
            this(match, subfolders, overwrite, onlyNewer, t -> true);
        }
        static final Copy ALL = new Copy(n -> true, true, true, false);
    }

    private static void uploadTree(ActionContext ctx, Conn c, Path local, String remote, List<Object> done, int depth, Copy o) throws Exception {
        if (depth > MAX_DEPTH) throw new ActionException("TRANSFER.TOO_DEEP", "Folder nesting deeper than " + MAX_DEPTH + " levels under " + local, "Copy a folder nearer to the files, or flatten the folder structure.");
        ensureFolder(c, remote);
        Map<String, Object> existing = new HashMap<>();  // remote name -> modified time
        if (!o.overwrite() || o.onlyNewer()) for (Object row : c.list(remote)) existing.put(String.valueOf(((List<?>) row).get(0)), ((List<?>) row).get(3));
        List<Path> children;
        try (java.util.stream.Stream<Path> s = Files.list(local)) { children = s.sorted().toList(); }
        for (Path p : children) {
            ctx.checkCancelled();
            String name = p.getFileName().toString(), target = join(remote, name);
            if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) { if (o.subfolders()) uploadTree(ctx, c, p, target, done, depth + 1, o); continue; }
            if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) || !o.match().test(name)) continue;
            if (existing.containsKey(name)) {
                if (!o.overwrite()) continue;
                if (o.onlyNewer() && existing.get(name) instanceof LocalDateTime t && !Files.getLastModifiedTime(p).toInstant().isAfter(t.toInstant(ZoneOffset.UTC))) continue;
            }
            c.upload(p, target);
            done.add(target);
        }
    }

    public Map<String, Object> downloadFolder(ActionContext ctx, String remote, String local, String session, String pattern, boolean sub, boolean overwrite, boolean onlyNewer) {
        return downloadFolder(ctx, remote, local, session, pattern, sub, overwrite, onlyNewer, null, null, null);
    }

    @Action(id = "download_folder", name = "Download folder", category = "Folders", timeoutSeconds = 7200, capabilities = {"network", "filesystem"},
            description = "Download a remote folder with all its files and sub-folders into a local folder; optionally only files changed in the last days or between two dates.",
            panel = "session, remote_folder, pattern, local_folder, (Changed: Any time = / In the last days = modified_within_days / Between dates = modified_after, modified_before) | include_subfolders, overwrite, only_newer")
    @Output(name = "files", type = OoaType.LIST, description = "Local paths of the downloaded files.")
    public Map<String, Object> downloadFolder(ActionContext ctx,
            @Input(name = "remote_folder", type = OoaType.STRING, description = "Remote folder to download.") String remote,
            @Input(name = "local_folder", type = OoaType.FILE, description = "Local folder that receives the contents.") String local,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session,
            @Input(name = "pattern", type = OoaType.STRING, required = false, defaultValue = "\"*\"", example = "*.csv", description = "Only files whose names match this wildcard (* and ?).") String pattern,
            @Input(name = "include_subfolders", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Also copy sub-folders and their files.") boolean sub,
            @Input(name = "overwrite", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Replace files that already exist; when false they are skipped.") boolean overwrite,
            @Input(name = "only_newer", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Copy a file only when it is newer than the existing copy (by modified time).") boolean onlyNewer,
            @Input(name = "modified_within_days", type = OoaType.NUMBER, required = false, min = 0,
                    description = "Only files the server reports as changed in this many days up to now (0 = today, from midnight UTC).") Integer withinDays,
            @Input(name = "modified_after", type = OoaType.DATETIME, required = false, description = "Only files changed at or after this time (UTC).") LocalDateTime after,
            @Input(name = "modified_before", type = OoaType.DATETIME, required = false, description = "Only files changed before this time (UTC).") LocalDateTime before) {
        if (withinDays != null && (after != null || before != null))
            throw new ActionException("TRANSFER.BAD_FILTER", "Both a number of days and dates were given", "Filter by the last days or by dates, not both.");
        if (after != null && before != null && !before.isAfter(after))
            throw new ActionException("TRANSFER.BAD_FILTER", "modified_before (" + before + ") is not after modified_after (" + after + ")", "Give a later end date.");
        LocalDateTime from = withinDays != null ? LocalDateTime.now(ZoneOffset.UTC).toLocalDate().minusDays(withinDays).atStartOfDay() : after;
        boolean filtered = from != null || before != null;
        // a file whose time the server does not report cannot be shown to match, so a date filter leaves it out
        java.util.function.Predicate<Object> when = !filtered ? t -> true
                : t -> t instanceof LocalDateTime m && (from == null || !m.isBefore(from)) && (before == null || m.isBefore(before));
        Copy opts = new Copy(wildcard(pattern), sub, overwrite, onlyNewer, when);
        Path l = ctx.resolvePath(local).toAbsolutePath().normalize();
        Conn c = conn(ctx, session);
        List<Object> done = new ArrayList<>();
        try { downloadTree(ctx, c, remote, l, done, 0, opts); }
        catch (ActionException e) { throw e;
        } catch (Exception e) { throw fail(e, "Downloading folder " + remote); }
        return Map.of("files", done);
    }

    private static void downloadTree(ActionContext ctx, Conn c, String remote, Path local, List<Object> done, int depth, Copy o) throws Exception {
        if (depth > MAX_DEPTH) throw new ActionException("TRANSFER.TOO_DEEP", "Folder nesting deeper than " + MAX_DEPTH + " levels under " + remote, "Copy a folder nearer to the files, or flatten the folder structure.");
        Files.createDirectories(local);
        for (Object entry : c.list(remote)) {
            ctx.checkCancelled();
            List<?> row = (List<?>) entry;
            String name = safeEntry(String.valueOf(row.get(0)));
            Path target = local.resolve(name).normalize();
            if (!target.startsWith(local)) throw new ActionException("TRANSFER.UNSAFE_NAME", "The server listed an unsafe file name '" + name + "'", "Ask the server's administrator to rename the file; names with .. or / are refused to keep the runner's folders safe.");
            if (Boolean.TRUE.equals(row.get(1))) { if (o.subfolders()) downloadTree(ctx, c, join(remote, name), target, done, depth + 1, o); continue; }
            if (!o.match().test(name) || !o.when().test(row.get(3))) continue;
            if (Files.exists(target) && (!o.overwrite() || (o.onlyNewer() && !newer(row.get(3), target)))) continue;
            c.download(join(remote, name), target);
            done.add(target.toString());
        }
    }

    // ---------- Raw FTP command ----------

    /** Commands that would change the connection itself (sign-in, security, data channel set-up, closing). */
    static final Set<String> CONNECTION_COMMANDS = Set.of("USER", "PASS", "ACCT", "QUIT", "REIN", "PORT", "EPRT", "LPRT", "PASV", "EPSV", "LPSV", "AUTH", "PROT", "PBSZ", "CCC");
    /** Commands that need a data connection, which a raw command does not open. */
    static final Set<String> DATA_COMMANDS = Set.of("LIST", "NLST", "MLSD", "RETR", "STOR", "STOU", "APPE");

    /** Splits "SITE CHMOD 644 a.txt" into {"SITE", "CHMOD 644 a.txt"}; refuses what cannot be sent safely. */
    static String[] parseCommand(String command) {
        String c = command == null ? "" : command.strip();
        if (c.isEmpty()) throw new ActionException("TRANSFER.BAD_COMMAND", "Give the FTP command to send", "For example FEAT, SYST or SITE CHMOD 644 file.txt.");
        if (c.indexOf('\r') >= 0 || c.indexOf('\n') >= 0 || c.indexOf('\0') >= 0)
            throw new ActionException("TRANSFER.BAD_COMMAND", "The FTP command must be a single line", "Send one command per step.");
        int sp = c.indexOf(' ');
        String verb = (sp < 0 ? c : c.substring(0, sp)).toUpperCase(Locale.ROOT);
        String args = sp < 0 ? null : c.substring(sp + 1).strip();
        if (!verb.matches("[A-Z]{3,4}"))
            throw new ActionException("TRANSFER.BAD_COMMAND", "'" + verb + "' is not an FTP command name", "FTP commands are 3 or 4 letters, such as FEAT, SYST, SITE or MDTM.");
        if (CONNECTION_COMMANDS.contains(verb))
            throw new ActionException("TRANSFER.BAD_COMMAND", verb + " changes the connection itself and cannot be sent as a raw command",
                    "Use Connect and Disconnect to sign in, choose security or passive mode, and close the session.");
        if (DATA_COMMANDS.contains(verb))
            throw new ActionException("TRANSFER.BAD_COMMAND", verb + " needs a data connection, which a raw command does not open",
                    "Use List files, Download or Upload instead.");
        return new String[]{verb, args == null || args.isEmpty() ? null : args};
    }

    @Action(id = "send_command", name = "Send FTP command", category = "Connection", timeoutSeconds = 300, capabilities = "network",
            description = "Send one raw command, such as SITE CHMOD 644 file.txt, FEAT or SYST, to an FTP or FTPS server and return its reply. SFTP sessions do not take raw commands.",
            panel = "session, command")
    @Output(name = "reply_code", type = OoaType.NUMBER, description = "The server's three-digit reply code, such as 200 or 550.")
    @Output(name = "reply_text", type = OoaType.STRING, description = "The server's reply, all lines.")
    @Output(name = "ok", type = OoaType.BOOLEAN, description = "True when the reply code is 2xx or 3xx.")
    public Map<String, Object> sendCommand(ActionContext ctx,
            @Input(name = "command", type = OoaType.STRING, example = "SITE CHMOD 644 report.csv",
                    description = "The command and its arguments. Commands that sign in, change security or the data channel, or close the connection are refused.") String command,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session) {
        String[] cmd = parseCommand(command);
        Conn c = conn(ctx, session);
        if (!(c instanceof Ftp f)) throw new ActionException("TRANSFER.NOT_SUPPORTED", "Session '" + session + "' is not an FTP or FTPS session; SFTP has no raw commands",
                "Use the other File transfer actions on SFTP sessions.");
        try {
            int code = f.c.sendCommand(cmd[0], cmd[1]);
            String text = String.valueOf(f.c.getReplyString()).replace("\r\n", "\n").strip();
            return Map.of("reply_code", BigDecimal.valueOf(code), "reply_text", text, "ok", code >= 200 && code < 400);
        } catch (Exception e) { throw fail(e, "Sending " + cmd[0]); }
    }

    // ---------- Synchronise folders ----------

    /** One file seen by a sync: size in bytes and modified time (null when the server does not report it). */
    record SyncFile(long size, java.time.Instant modified) { }

    /** The files under one folder, by path relative to it ("a/b.csv"), and its sub-folders. */
    record SyncSide(SortedMap<String, SyncFile> files, Set<String> folders) {
        SyncSide() { this(new TreeMap<>(), new HashSet<>()); }
    }

    static SyncSide scanLocal(Path root, boolean sub, java.util.function.Predicate<String> match) throws IOException {
        SyncSide side = new SyncSide();
        if (!Files.isDirectory(root)) return side;
        try (java.util.stream.Stream<Path> s = Files.walk(root, sub ? MAX_DEPTH : 1)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                if (p.equals(root)) continue;
                String rel = root.relativize(p).toString().replace('\\', '/');
                if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) side.folders().add(rel);
                else if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) && match.test(p.getFileName().toString()))
                    side.files().put(rel, new SyncFile(Files.size(p), Files.getLastModifiedTime(p).toInstant()));
            }
        }
        return side;
    }

    private static void scanRemote(ActionContext ctx, Conn c, String root, String rel, boolean sub, java.util.function.Predicate<String> match, SyncSide side, int depth) throws Exception {
        if (depth > MAX_DEPTH) throw new ActionException("TRANSFER.TOO_DEEP", "Folder nesting deeper than " + MAX_DEPTH + " levels under " + root, "Copy a folder nearer to the files, or flatten the folder structure.");
        for (Object o : c.listExact(rel.isEmpty() ? root : join(root, rel))) {
            ctx.checkCancelled();
            List<?> row = (List<?>) o;
            String name = safeEntry(String.valueOf(row.get(0))), child = rel.isEmpty() ? name : rel + "/" + name;
            if (Boolean.TRUE.equals(row.get(1))) {
                side.folders().add(child);
                if (sub) scanRemote(ctx, c, root, child, sub, match, side, depth + 1);
            } else if (match.test(name)) {
                long size = row.get(2) instanceof Number n ? n.longValue() : -1;
                side.files().put(child, new SyncFile(size, row.get(3) instanceof LocalDateTime t ? t.toInstant(ZoneOffset.UTC) : null));
            }
        }
    }

    /** Whether the source copy should replace the target copy under the chosen comparison. */
    static boolean differs(SyncFile src, SyncFile tgt, String compare, long toleranceSeconds) {
        boolean bySize = src.size() != tgt.size();
        boolean byTime = src.modified() == null || tgt.modified() == null || src.modified().isAfter(tgt.modified().plusSeconds(toleranceSeconds));
        return switch (compare) {
            case "size" -> bySize;
            case "both" -> bySize || byTime;
            default -> byTime;
        };
    }

    @Action(id = "sync_folder", name = "Synchronise folders", category = "Folders", timeoutSeconds = 7200, capabilities = {"network", "filesystem"},
            description = "Make a local and a remote folder match: copy new and changed files one way or both ways, optionally delete files that are no longer on the source side, or only report what would change.",
            panel = "session, direction, local_folder, remote_folder, pattern, compare | include_subfolders, delete_extra, dry_run")
    @Output(name = "uploaded", type = OoaType.NUMBER, description = "Files copied to the server (or that would be, in a dry run).")
    @Output(name = "downloaded", type = OoaType.NUMBER, description = "Files copied from the server.")
    @Output(name = "deleted", type = OoaType.NUMBER, description = "Files deleted on the target side.")
    @Output(name = "skipped", type = OoaType.NUMBER, description = "Source files left alone because the target copy is the same, or, in both directions, because neither copy is newer.")
    @Output(name = "details", type = OoaType.LIST, description = "One entry per file: {path, action}; path is relative to the folders, action is upload, download, delete_remote, delete_local, skip or conflict.")
    public Map<String, Object> syncFolder(ActionContext ctx,
            @Input(name = "direction", type = OoaType.STRING, enumValues = {"upload", "download", "both"},
                    description = "upload makes the remote folder match the local one, download the other way round; both copies each side's new and newer files to the other.") String direction,
            @Input(name = "local_folder", type = OoaType.FILE, description = "Local folder.") String local,
            @Input(name = "remote_folder", type = OoaType.STRING, description = "Remote folder.") String remote,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session,
            @Input(name = "pattern", type = OoaType.STRING, required = false, defaultValue = "\"*\"", example = "*.csv", description = "Only files whose names match this wildcard (* and ?); other files are neither copied nor deleted.") String pattern,
            @Input(name = "include_subfolders", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Also synchronise sub-folders and their files.") boolean sub,
            @Input(name = "compare", type = OoaType.STRING, required = false, defaultValue = "\"newer\"", enumValues = {"newer", "size", "both"},
                    description = "When a file is on both sides, copy it when the source is newer (newer), when the sizes differ (size), or either (both). Times within 2 seconds count as the same; on FTP servers that only give times to the minute, within a minute.") String compare,
            @Input(name = "delete_extra", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Delete files on the target side that are not on the source side; folders are left in place. Not allowed when direction is both.") boolean deleteExtra,
            @Input(name = "dry_run", type = OoaType.BOOLEAN, required = false, defaultValue = "false", description = "Only report what would be copied and deleted; change nothing.") boolean dryRun) {
        String dir = direction == null ? "" : direction.strip().toLowerCase(Locale.ROOT);
        if (!Set.of("upload", "download", "both").contains(dir))
            throw new ActionException("TRANSFER.BAD_OPTION", "Unknown direction '" + direction + "'", "Use upload, download or both.");
        String cmp = compare == null || compare.isBlank() ? "newer" : compare.strip().toLowerCase(Locale.ROOT);
        if (!Set.of("newer", "size", "both").contains(cmp))
            throw new ActionException("TRANSFER.BAD_OPTION", "Unknown compare '" + compare + "'", "Use newer, size or both.");
        if (deleteExtra && dir.equals("both"))
            throw new ActionException("TRANSFER.BAD_OPTION", "delete_extra cannot be used when direction is both", "Choose upload or download to mirror one side onto the other, or turn off delete_extra.");
        if (remote == null || remote.isBlank()) throw new ActionException("TRANSFER.BAD_OPTION", "Give the remote folder", "Use . for the session's current folder.");
        String r = remote.strip();
        Path l = ctx.resolvePath(local).toAbsolutePath().normalize();
        if (dir.equals("upload") && !Files.isDirectory(l)) throw new ActionException("FILE.NOT_FOUND", "Folder not found: " + l, "Check the local folder path.");
        java.util.function.Predicate<String> match = wildcard(pattern);
        Conn c = conn(ctx, session);
        long tolerance = c.timeToleranceSeconds();
        boolean up = !dir.equals("download"), down = !dir.equals("upload");

        int[] uploaded = {0}, downloaded = {0}, deleted = {0}, skipped = {0};
        List<Object> details = new ArrayList<>();
        try {
            SyncSide loc = scanLocal(l, sub, match);
            SyncSide rem = new SyncSide();
            if (up && !dryRun) ensureFolder(c, r);
            try { scanRemote(ctx, c, r, "", sub, match, rem, 0); }
            catch (ActionException e) { throw e; }
            catch (Exception e) { if (!(up && dryRun)) throw e; }   // a dry-run upload to a folder that does not exist yet
            if (down && !dryRun) Files.createDirectories(l);

            SortedSet<String> paths = new TreeSet<>(loc.files().keySet());
            paths.addAll(rem.files().keySet());
            for (String p : paths) {
                ctx.checkCancelled();
                SyncFile lf = loc.files().get(p), rf = rem.files().get(p);
                String action;
                if (rf == null) action = up ? "upload" : deleteExtra ? "delete_local" : null;
                else if (lf == null) action = down ? "download" : deleteExtra ? "delete_remote" : null;
                else if (dir.equals("upload")) action = differs(lf, rf, cmp, tolerance) ? "upload" : "skip";
                else if (dir.equals("download")) action = differs(rf, lf, cmp, tolerance) ? "download" : "skip";
                else if (!differs(lf, rf, cmp, tolerance) && !differs(rf, lf, cmp, tolerance)) action = "skip";
                else if (lf.modified() != null && rf.modified() != null && lf.modified().isAfter(rf.modified().plusSeconds(tolerance))) action = "upload";
                else if (lf.modified() != null && rf.modified() != null && rf.modified().isAfter(lf.modified().plusSeconds(tolerance))) action = "download";
                else action = "conflict";   // the copies differ but neither is clearly newer: leave both
                if (action == null) continue;   // a file only on the target side, and delete_extra is off

                String remotePath = join(r, p);
                Path localPath = l.resolve(p).normalize();
                if (!localPath.startsWith(l)) throw new ActionException("TRANSFER.UNSAFE_NAME", "The server listed an unsafe file name '" + p + "'", "Ask the server's administrator to rename the file; names with .. or / are refused to keep the runner's folders safe.");
                switch (action) {
                    case "upload" -> {
                        if (!dryRun) {
                            int slash = p.lastIndexOf('/');
                            if (slash > 0) makeRemoteFolders(c, r, p.substring(0, slash), rem.folders());
                            c.upload(localPath, remotePath);
                            try { c.setModified(remotePath, lf.modified()); } catch (Exception ignored) { }   // keeps the next "newer" comparison steady
                        }
                        uploaded[0]++;
                    }
                    case "download" -> {
                        if (!dryRun) {
                            Files.createDirectories(localPath.getParent());
                            c.download(remotePath, localPath);
                            if (rf.modified() != null) Files.setLastModifiedTime(localPath, java.nio.file.attribute.FileTime.from(rf.modified()));
                        }
                        downloaded[0]++;
                    }
                    case "delete_remote" -> { if (!dryRun) c.delete(remotePath); deleted[0]++; }
                    case "delete_local" -> { if (!dryRun) Files.delete(localPath); deleted[0]++; }
                    default -> skipped[0]++;
                }
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("path", p);
                d.put("action", action);
                details.add(d);
            }
        } catch (ActionException e) { throw e;
        } catch (Exception e) { throw fail(e, "Synchronising " + l + " with " + r); }
        if (dryRun) ctx.info("Dry run: nothing was copied or deleted.");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("uploaded", BigDecimal.valueOf(uploaded[0]));
        out.put("downloaded", BigDecimal.valueOf(downloaded[0]));
        out.put("deleted", BigDecimal.valueOf(deleted[0]));
        out.put("skipped", BigDecimal.valueOf(skipped[0]));
        out.put("details", details);
        return out;
    }

    /** Creates each missing remote folder on the way to rel ("a/b"), remembering what exists. */
    private static void makeRemoteFolders(Conn c, String root, String rel, Set<String> known) {
        String[] parts = rel.split("/");
        StringBuilder sofar = new StringBuilder();
        for (String part : parts) {
            if (sofar.length() > 0) sofar.append('/');
            sofar.append(part);
            if (known.add(sofar.toString())) ensureFolder(c, join(root, sofar.toString()));
        }
    }

    @Action(id = "disconnect", name = "Disconnect", category = "Connection", description = "Close the connection.",
            panel = "session")
    public Map<String, Object> disconnect(ActionContext ctx,
            @Input(name = "session", type = OoaType.STRING, required = false, defaultValue = "\"transfer\"", description = "Session name.") String session) {
        Object o = ctx.sessions().remove(session);
        if (o instanceof Conn c) c.close();
        return Map.of();
    }
}
