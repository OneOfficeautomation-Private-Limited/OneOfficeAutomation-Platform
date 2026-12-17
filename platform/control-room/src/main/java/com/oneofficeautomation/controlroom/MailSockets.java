package com.oneofficeautomation.controlroom;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Connections to mail servers (IMAP and POP3 readers). With TLS, the certificate must be trusted <em>and</em> name the
 * server: Java checks the name by itself only for HTTPS, so without this any trusted certificate for another name would
 * be accepted and the mailbox password could be read by whoever sits in between (code scanning, 28 Nov 2026). The
 * server's name is also sent in the handshake (SNI), which mail hosts with several names need.
 */
final class MailSockets {
    private MailSockets() { }

    /** A connected socket to host:port, encrypted and checked when ssl is on; timeoutMs applies to connecting and reading. */
    static Socket open(String host, int port, boolean ssl, int timeoutMs, SSLSocketFactory tls) throws IOException {
        Socket plain = new Socket();
        try {
            plain.connect(new InetSocketAddress(host, port), timeoutMs);
            plain.setSoTimeout(timeoutMs);
            if (!ssl) return plain;
            SSLSocket t = (SSLSocket) tls.createSocket(plain, host, port, true);   // the host name goes in the handshake (SNI)
            SSLParameters p = t.getSSLParameters();
            p.setEndpointIdentificationAlgorithm("HTTPS");   // the certificate must name the server
            t.setSSLParameters(p);
            t.startHandshake();
            return t;
        } catch (IOException | RuntimeException e) {
            try { plain.close(); } catch (IOException ignored) { }
            throw e;
        }
    }

    static Socket open(String host, int port, boolean ssl, int timeoutMs) throws IOException {
        return open(host, port, ssl, timeoutMs, (SSLSocketFactory) SSLSocketFactory.getDefault());
    }
}
