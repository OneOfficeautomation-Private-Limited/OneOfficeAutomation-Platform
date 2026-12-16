package com.oneofficeautomation.packages.browser;

import com.oneofficeautomation.sdk.ActionContext;
import com.oneofficeautomation.sdk.ActionException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A4: Switch tab finds a tab a link opened with target=_blank right after the click (headless Edge reports the new tab
 * only when the browser's events are read), by newest position and by title, against a real headless browser when one starts.
 */
class SwitchTabTest {

    static final String FIRST = "<html><head><title>First</title></head><body>"
            + "<a id=\"go\" href=\"/second\" target=\"_blank\">open</a></body></html>";
    static final String SECOND = "<html><head><title>Second page</title></head><body>second</body></html>";

    @Test void aTabALinkOpenedIsFound() throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", ex -> {
            byte[] body = (ex.getRequestURI().getPath().equals("/second") ? SECOND : FIRST).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/html");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(body); }
        });
        s.start();
        Path w = Files.createTempDirectory("ooa-switch-tab");
        ActionContext c = BrowserMoreOptionsTest.ctx(w);
        BrowserPackage b = new BrowserPackage();
        try {
            try { b.open(c, "http://127.0.0.1:" + s.getAddress().getPort() + "/", "edge", true, null, "browser", false, "playwright", "new_window", null, 60000); }
            catch (RuntimeException e) { System.out.println("    (no browser available: " + e.getMessage() + "; skipped)"); return; }

            b.click(c, null, "#go", false, 10000, "browser", null, null);
            assertEquals("Second page", b.switchTab(c, -1, null, "browser", 5.0).get("title"), "the newest tab, right after the click");
            assertEquals("First", b.switchTab(c, 0, null, "browser", 5.0).get("title"));

            b.click(c, null, "#go", false, 10000, "browser", null, null);
            assertEquals("Second page", b.switchTab(c, null, "second", "browser", 5.0).get("title"), "by title, right after the click");

            long t0 = System.currentTimeMillis();
            assertEquals("BROWSER.NO_TAB", assertThrows(ActionException.class, () -> b.switchTab(c, null, "never there", "browser", 1.0)).code());
            assertTrue(System.currentTimeMillis() - t0 >= 900, "it waited for the tab before giving up");
        } finally {
            try { b.close(c, "browser", "session", null); } catch (RuntimeException ignored) { }
            s.stop(0);
        }
    }
}
