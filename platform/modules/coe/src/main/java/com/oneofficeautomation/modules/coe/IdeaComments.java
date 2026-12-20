package com.oneofficeautomation.modules.coe;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;
import com.oneofficeautomation.sdk.OoaException;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * The discussion kept with an idea (C7): comments by anyone signed in, with @name mentions. A mentioned person who
 * exists and is active hears of it through the bell (a personal notice, sent as the kernel's alert.raised event that the
 * notifications module keeps for the named person only; without that module nothing is sent and the comment still
 * stands). The author and the automation team may delete a comment. Switch: Settings > Features > Comments.
 */
public final class IdeaComments {
    static final Pattern MENTION = Pattern.compile("(?<![\\w@])@([A-Za-z0-9][A-Za-z0-9._-]{0,79})");

    private final ModuleContext ctx;

    public IdeaComments(ModuleContext ctx) { this.ctx = ctx; }

    public List<Map<String, Object>> list(String ideaId) {
        return ctx.db().query("SELECT id, body, author, created FROM idea_comments WHERE idea_id = ? ORDER BY created, id", ideaId);
    }

    /** The people a text mentions who exist and are active, in order, each once. */
    List<String> mentions(String body) {
        List<String> out = new ArrayList<>();
        Matcher m = MENTION.matcher(body);
        while (m.find()) {
            String name = m.group(1).replaceAll("[.]+$", "");
            if (!out.contains(name) && ctx.activeUser(name) != null) out.add(name);
        }
        return out;
    }

    public Map<String, Object> add(User by, Map<String, Object> idea, String text, String ip) {
        String body = text == null ? "" : text.trim();
        if (body.isEmpty()) throw new OoaException("CR.BAD_INPUT", "Write the comment first");
        if (body.length() > 4000) throw new OoaException("CR.BAD_INPUT", "A comment is up to 4000 characters");
        String id = id("icm"), ideaId = String.valueOf(idea.get("id"));
        ctx.db().update("INSERT INTO idea_comments (id, idea_id, body, author, created) VALUES (?,?,?,?,?)", id, ideaId, body, by.username(), now());
        List<String> told = new ArrayList<>();
        for (String name : mentions(body)) {
            if (name.equals(by.username())) continue;
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("personal", true);
            ev.put("to", List.of("user:" + name));
            ev.put("rule", by.username() + " mentioned you on an idea");
            ev.put("subject", String.valueOf(idea.get("title")));
            ev.put("message", body.length() > 300 ? body.substring(0, 300) + "…" : body);
            ev.put("link", "#/ideas?idea=" + ideaId);
            ev.put("severity", "warning");
            ctx.emitEvent("alert.raised", ev);
            told.add(name);
        }
        ctx.audit(by.username(), "idea.comment", "idea", ideaId, Map.of("comment", id, "mentioned", told), "ok", ip);
        return Map.of("id", id, "mentioned", told);
    }

    public void delete(User by, String ideaId, String commentId, String ip) {
        Map<String, Object> c = ctx.db().one("SELECT author FROM idea_comments WHERE id = ? AND idea_id = ?", commentId, ideaId);
        if (c == null) throw notFound("Comment " + commentId);
        if (!by.username().equals(c.get("author")) && !ctx.can(by, "ideas.manage"))
            throw new OoaException("CR.FORBIDDEN", "You may delete your own comments", "Ask the automation team to remove it.");
        ctx.db().update("DELETE FROM idea_comments WHERE id = ?", commentId);
        ctx.audit(by.username(), "idea.comment_delete", "idea", ideaId, Map.of("comment", commentId), "ok", ip);
    }
}
