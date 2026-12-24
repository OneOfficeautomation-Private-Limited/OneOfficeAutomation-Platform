package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import java.util.Map;
import java.util.Set;

/**
 * What an app's button does (upgrade A10/A24, 20 Dec 2026): one class per action, kept in the {@link AppRegistry} so
 * this module, and code built on it, add actions without changing Apps. The browser only says which button was pressed
 * and the field values; the action itself always comes from the saved app.
 * <ul>
 * <li>{@link #check} runs when the app is saved, as the person saving it (who becomes the publisher): it refuses an
 * action that person may not do, or that names something that does not exist.</li>
 * <li>{@link #run} runs when the button is pressed, with the publisher's rights (and, for an embed link with a narrower
 * "act as" role, that role's too: {@link ActCall#require} checks both), never with the rights of who pressed it.</li>
 * </ul>
 */
public interface AppAction {
    /** The stored kind, such as run_agent. */
    String kind();

    /** Its name for people, such as "Run an agent". */
    String label();

    /** Why it cannot be used on this One CommandCenter (null when it can); such actions are listed but refused at save. */
    default String unavailable() { return null; }

    /** Checks a button's action at save; throws OoaException (CR.BAD_INPUT, CR.FORBIDDEN, CR.NOT_FOUND) to refuse it. */
    void check(ActCheck c);

    /** Does it: returns what the page shows (message, outputs, run_id, page, link, refresh). */
    Map<String, Object> run(ActCall c);

    /** A button being saved: who saves it, the action, the button's label and the names its page offers. */
    record ActCheck(ModuleContext ctx, DataStore data, User by, Map<String, Object> action, String button, Set<String> fields, Set<String> pages) {}

    /**
     * A button being pressed: the app, its publisher, the narrower rights of an embed link (null for none), the action
     * with its {field} references already filled in, the values, who follows the runs it starts (owner), how the audit
     * names the person (actor).
     */
    record ActCall(ModuleContext ctx, DataStore data, Map<String, Object> app, User publisher, User limit, Map<String, Object> action,
                   Map<String, Object> fields, String owner, String actor, String ip) {
        /** The publisher, and the embed link's "act as" role when there is one, must both have the permission. */
        public void require(String permission, String what) {
            ctx.require(publisher, permission, what);
            if (limit != null) ctx.require(limit, permission, what);
        }
        public String appId() { return String.valueOf(app.get("id")); }
        public String text(String key) { Object v = action.get(key); return v == null ? "" : String.valueOf(v).trim(); }
    }
}
