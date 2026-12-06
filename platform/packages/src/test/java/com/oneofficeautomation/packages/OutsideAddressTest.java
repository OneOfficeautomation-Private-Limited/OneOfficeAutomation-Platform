package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 4.9c (Q15): outside tools over https://, or http:// only on this computer or a private network. */
class OutsideAddressTest {

    static String code(Runnable r) {
        try { r.run(); return "ok"; } catch (ActionException e) { return e.code(); }
    }

    @Test void httpsAnywhereHttpOnlyHereOrOnAPrivateNetwork() {
        for (String ok : List.of("https://tools.example.com/mcp", "https://8.8.8.8/a2a", "http://127.0.0.1:8080/mcp", "http://localhost/mcp", "http://[::1]:9/mcp",
                "http://10.1.2.3/mcp", "http://172.16.0.1/mcp", "http://192.168.0.5:3000/", "http://169.254.10.1/", "http://[fd12:3456::1]/mcp"))
            assertEquals("ok", code(() -> OutsideAddress.check(ok, "The MCP server")), ok);
        for (String plain : List.of("http://8.8.8.8/mcp", "http://172.32.0.1/mcp", "http://[2001:4860:4860::8888]/mcp", "http://no-such-host.invalid/mcp"))
            assertEquals("OUTSIDE.NOT_HTTPS", code(() -> OutsideAddress.check(plain, "The MCP server")), plain);
        for (String bad : List.of("ftp://files.example.com/", "file:///etc/passwd", "not an address", "", "https://user:secret@tools.example.com/mcp"))
            assertEquals("OUTSIDE.BAD_ADDRESS", code(() -> OutsideAddress.check(bad, "The A2A agent")), bad);
        ActionException e = assertThrows(ActionException.class, () -> OutsideAddress.check("http://8.8.8.8/mcp", "The MCP server"));
        assertTrue(e.getMessage().startsWith("The MCP server at 8.8.8.8 would be reached over http://"), e.getMessage());
    }

    @Test void theMcpClientFollowsTheRule() {
        assertEquals("OUTSIDE.NOT_HTTPS", code(() -> new McpClient("http://8.8.8.8/mcp", null, Duration.ofSeconds(1))));
        assertEquals("MCP.BAD_URL", code(() -> new McpClient("file:///etc/passwd", null, Duration.ofSeconds(1))));
        assertEquals("ok", code(() -> new McpClient("http://127.0.0.1:9/mcp", null, Duration.ofSeconds(1))));
    }
}
