package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.sdk.OoaException;

import java.net.URI;
import java.util.*;

/**
 * A button opens a web address in a new tab (A10), such as a record's page on another site; the address may use
 * {field}. Only https:// (and http:// to this computer) addresses; the address comes from the saved app.
 */
final class OpenLinkAction implements AppAction {
    public String kind() { return "open_link"; }
    public String label() { return "Open a link"; }

    public void check(ActCheck c) {
        String url = RunAgentAction.str(c.action().get("url"));
        if (!url.startsWith("https://") && !url.startsWith("http://localhost")) throw new OoaException("CR.BAD_INPUT", "The button " + c.button() + " needs an https:// address to open");
    }

    public Map<String, Object> run(ActCall c) {
        String url = c.text("url");
        try {
            URI u = URI.create(url);
            boolean ok = "https".equals(u.getScheme()) || ("http".equals(u.getScheme()) && "localhost".equals(u.getHost()));
            if (!ok || u.getHost() == null) throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) {
            throw new OoaException("APP.BAD_LINK", "The link this button opens is not a valid web address", "Check the fields it uses.");
        }
        return new LinkedHashMap<>(Map.of("link", url));
    }
}
