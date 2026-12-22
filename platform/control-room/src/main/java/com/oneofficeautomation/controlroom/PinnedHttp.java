package com.oneofficeautomation.controlroom;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;

/**
 * One HTTP/1.1 POST to an address that was already checked (manage review PL7). The JDK's HttpClient looks the host name
 * up again when it connects, so a name that answered with a public address for the check could answer with a private one
 * for the connection (DNS rebinding). Here the connection goes to the checked address itself, while the Host header, the
 * TLS server name (SNI) and the certificate check still use the host name from the address, so a receiver's certificate
 * is verified as before. Redirects are not followed; only the status line of the answer is read.
 */
final class PinnedHttp {
    private PinnedHttp() { }

    /** Posts body to uri over a connection to the first of addresses that answers; returns the HTTP status. */
    static int post(URI uri, List<InetAddress> addresses, Map<String, String> headers, byte[] body, int connectMs, int readMs) throws IOException {
        boolean tls = "https".equalsIgnoreCase(uri.getScheme());
        String host = uri.getHost();
        if (host == null || host.isEmpty()) throw new IOException("The address has no host name");
        String bare = host.startsWith("[") ? host.substring(1, host.length() - 1) : host;
        int port = uri.getPort() > 0 ? uri.getPort() : tls ? 443 : 80;
        Socket plain = null;
        IOException last = null;
        for (InetAddress a : addresses) {
            Socket s = new Socket();
            try { s.connect(new InetSocketAddress(a, port), connectMs); plain = s; break; }
            catch (IOException e) { last = e; s.close(); }
        }
        if (plain == null) throw last != null ? last : new IOException("No address to connect to");
        plain.setSoTimeout(readMs);   // the TLS handshake too
        try (Socket sock = tls ? secure(plain, bare, port) : plain) {
            sock.setSoTimeout(readMs);
            String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
            if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
            boolean defaultPort = uri.getPort() <= 0 || (tls && port == 443) || (!tls && port == 80);
            StringBuilder h = new StringBuilder("POST ").append(path).append(" HTTP/1.1\r\n")
                .append("Host: ").append(host).append(defaultPort ? "" : ":" + port).append("\r\n")
                .append("Content-Length: ").append(body.length).append("\r\n")
                .append("Connection: close\r\n");
            for (Map.Entry<String, String> e : headers.entrySet()) {
                String v = e.getValue();
                if (v == null) continue;
                if (e.getKey().matches(".*[\\r\\n:].*") || v.indexOf('\r') >= 0 || v.indexOf('\n') >= 0) throw new IOException("A header holds a line break: " + e.getKey());
                h.append(e.getKey()).append(": ").append(v).append("\r\n");
            }
            h.append("\r\n");
            OutputStream out = sock.getOutputStream();
            out.write(h.toString().getBytes(StandardCharsets.ISO_8859_1));
            out.write(body);
            out.flush();
            return status(sock.getInputStream());
        }
    }

    /** TLS over the connected socket, with the host name for SNI and for the certificate check. */
    private static Socket secure(Socket plain, String host, int port) throws IOException {
        SSLContext ctx;
        try { ctx = SSLContext.getDefault(); } catch (NoSuchAlgorithmException e) { plain.close(); throw new IOException(e); }
        SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(plain, host, port, true);
        SSLParameters p = s.getSSLParameters();
        p.setEndpointIdentificationAlgorithm("HTTPS");
        if (!literal(host)) p.setServerNames(List.of(new SNIHostName(host)));
        s.setSSLParameters(p);
        s.startHandshake();
        return s;
    }

    static boolean literal(String host) { return host.contains(":") || host.matches("\\d{1,3}(\\.\\d{1,3}){3}"); }

    /** The status code from the answer's first line (HTTP/1.1 200 OK). */
    static int status(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        for (int c; (c = in.read()) != -1 && c != '\n'; ) { if (line.size() > 1000) break; line.write(c); }
        String l = line.toString(StandardCharsets.ISO_8859_1).trim();
        String[] p = l.split(" ");
        if (p.length < 2 || !p[0].startsWith("HTTP/")) throw new IOException("Not an HTTP answer" + (l.isEmpty() ? "" : ": " + (l.length() > 80 ? l.substring(0, 80) : l)));
        try { return Integer.parseInt(p[1]); } catch (NumberFormatException e) { throw new IOException("Not an HTTP status: " + p[1]); }
    }
}
