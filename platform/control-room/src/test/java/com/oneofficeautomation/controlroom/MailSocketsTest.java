package com.oneofficeautomation.controlroom;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.*;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/** Mail readers check that the server's certificate names the server (code scanning, 28 Nov 2026). */
class MailSocketsTest {

    /** A self-signed certificate for the given DNS name, made with the JDK's keytool. */
    static KeyStore certificateFor(Path dir, String dnsName) throws Exception {
        Path p12 = dir.resolve(dnsName + ".p12");
        String keytool = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win") ? "keytool.exe" : "keytool").toString();
        Process pr = new ProcessBuilder(keytool, "-genkeypair", "-alias", "k", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
                "-storetype", "PKCS12", "-keystore", p12.toString(), "-storepass", "pw-123456", "-keypass", "pw-123456",
                "-dname", "CN=" + dnsName, "-ext", "SAN=dns:" + dnsName).redirectErrorStream(true).start();
        pr.getInputStream().readAllBytes();
        assertEquals(0, pr.waitFor());
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(p12)) { ks.load(in, "pw-123456".toCharArray()); }
        return ks;
    }

    /** Opens a TLS server with this certificate, answers one "+OK" greeting, and connects to it as "localhost" trusting it. */
    static String greetingFrom(KeyStore serverKeys) throws Exception {
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(serverKeys, "pw-123456".toCharArray());
        SSLContext server = SSLContext.getInstance("TLS");
        server.init(kmf.getKeyManagers(), null, null);
        KeyStore trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        Certificate cert = serverKeys.getCertificate("k");
        trust.setCertificateEntry("server", cert);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trust);
        SSLContext client = SSLContext.getInstance("TLS");
        client.init(null, tmf.getTrustManagers(), null);
        try (SSLServerSocket ss = (SSLServerSocket) server.getServerSocketFactory().createServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = ss.accept()) { s.getOutputStream().write("+OK ready\r\n".getBytes(StandardCharsets.US_ASCII)); s.getOutputStream().flush(); }
                catch (IOException ignored) { /* the client refused the certificate */ }
            });
            t.start();
            try (Socket s = MailSockets.open("localhost", ss.getLocalPort(), true, 5000, client.getSocketFactory())) {
                byte[] b = new byte[64];
                int n = s.getInputStream().read(b);
                return new String(b, 0, Math.max(0, n), StandardCharsets.US_ASCII).strip();
            } finally { t.join(5000); }
        }
    }

    @Test void aCertificateThatNamesTheServerIsAccepted(@TempDir Path dir) throws Exception {
        assertEquals("+OK ready", greetingFrom(certificateFor(dir, "localhost")));
    }

    @Test void aTrustedCertificateForAnotherNameIsRefused(@TempDir Path dir) throws Exception {
        KeyStore other = certificateFor(dir, "mail.other.example");
        SSLHandshakeException e = assertThrows(SSLHandshakeException.class, () -> greetingFrom(other));
        assertTrue(String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT).contains("localhost") || String.valueOf(e.getMessage()).contains("No subject alternative"),
                e.getMessage());
    }

    @Test void withoutTlsTheSocketIsPlain() throws Exception {
        try (java.net.ServerSocket ss = new java.net.ServerSocket(0); Socket s = MailSockets.open("127.0.0.1", ss.getLocalPort(), false, 2000)) {
            assertFalse(s instanceof SSLSocket);
            assertEquals(2000, s.getSoTimeout());
        }
    }
}
