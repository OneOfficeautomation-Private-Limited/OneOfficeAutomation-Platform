package com.oneofficeautomation.packages;

import com.oneofficeautomation.sdk.ActionException;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * The address rule for outside tools (Phase 4.9, Q15): MCP servers and A2A agents are reached over https:// only,
 * except on this computer or a private network, where http:// is allowed. One CommandCenter's registry of outside
 * tools, the MCP client and the A2A client all use it. An address may not carry a user name or password (tokens are
 * credentials from the vault).
 */
public final class OutsideAddress {
    private OutsideAddress() {}

    /** The address as a URI when the rule allows it; what names the tool in messages ("The MCP server"). */
    public static URI check(String url, String what) {
        String u = url == null ? "" : url.strip();
        URI uri;
        try { uri = new URI(u); } catch (URISyntaxException e) { uri = null; }
        String scheme = uri == null || uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (uri == null || uri.getHost() == null || !(scheme.equals("https") || scheme.equals("http")))
            throw new ActionException("OUTSIDE.BAD_ADDRESS", what + "'s address is not a web address: " + (u.length() > 80 ? u.substring(0, 80) + "…" : u),
                    "Give an address that starts with https://, such as https://tools.example.com/mcp.");
        if (uri.getRawUserInfo() != null)
            throw new ActionException("OUTSIDE.BAD_ADDRESS", what + "'s address holds a user name or password", "Take them out of the address; give the token as a credential from the vault.");
        if (scheme.equals("http") && !privateHost(uri.getHost()))
            throw new ActionException("OUTSIDE.NOT_HTTPS", what + " at " + uri.getHost() + " would be reached over http://, which is allowed only on this computer or a private network",
                    "Use its https:// address.");
        return uri;
    }

    /**
     * Whether a host is this computer or on a private network: every address it has is a loopback, private (10/8,
     * 172.16/12, 192.168/16), link-local or unique-local IPv6 (fc00::/7) address. A name that does not resolve is not.
     */
    public static boolean privateHost(String host) {
        String h = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        try {
            InetAddress[] all = InetAddress.getAllByName(h);
            if (all.length == 0) return false;
            for (InetAddress a : all) {
                boolean local = a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()
                        || (a.getAddress().length == 16 && (a.getAddress()[0] & 0xfe) == 0xfc);
                if (!local) return false;
            }
            return true;
        } catch (UnknownHostException | SecurityException e) {
            return false;
        }
    }
}
