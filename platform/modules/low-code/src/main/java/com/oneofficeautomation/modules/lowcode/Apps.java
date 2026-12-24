package com.oneofficeautomation.modules.lowcode;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Low-code apps (gap G67, upgraded 20 Dec 2026): pages of components, made in Build > Apps, that business people use
 * in the console (Run > My apps) without opening Studio. What an app may hold (component kinds, field types, button
 * actions) is kept in the {@link AppRegistry}.
 * <ul>
 * <li>An app acts with the rights of the person who published it (apps.manage), checked again at every use, never
 * with the rights of whoever uses it; so a business person can use an app without the right to start runs. Saving an
 * app checks the publisher may do every action in it (run the agents, change the entities, work the queues).</li>
 * <li>The browser only says which button was pressed and the field values; what the button does comes from the saved
 * app, so nobody can make an app do something it was not built to do. Field values are checked again here.</li>
 * <li>Draft and published (A6): makers save a draft and preview it; its users always get the published version.
 * Each publish is a version (who, when, comment) kept in app_versions, which can be compared and restored.</li>
 * <li>Who may use it and who may change it (A12): people, teams and roles (built-in or custom) as user:, team:,
 * role: principals; nobody named for use means everyone signed in, nobody named for change means every app maker.</li>
 * <li>Every action is audited as app:&lt;name&gt; for the user.</li>
 * </ul>
 */
public final class Apps {
    static final Pattern REF = Pattern.compile("\\{([A-Za-z][A-Za-z0-9_]{0,59})\\}");
    static final Pattern COLOUR = Pattern.compile("^#[0-9A-Fa-f]{6}$");
    static final Pattern LANGUAGE = Pattern.compile("^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8}){0,3}$");
    static final List<String> WIDTHS = List.of("narrow", "wide", "full");

    private final ModuleContext ctx;
    private final Db db;
    private final DataStore data;
    private final AppRegistry registry;

    public Apps(ModuleContext ctx, DataStore data) { this(ctx, data, defaultRegistry(ctx, data)); }

    public Apps(ModuleContext ctx, DataStore data, AppRegistry registry) { this.ctx = ctx; this.db = ctx.db(); this.data = data; this.registry = registry; }

    /** The registry with this module's own components, field types and actions. */
    static AppRegistry defaultRegistry(ModuleContext ctx, DataStore data) {
        AppRegistry r = new AppRegistry(() -> ctx.setting(AppRegistry.SETTING));
        r.component("heading", "Heading");
        r.component("text", "Text");
        r.component("input", "Field");
        r.component("button", "Button");
        r.component("records", "Records");
        r.component("result", "Result");
        FieldTypes.register(r, data, ctx.db());
        for (AppAction a : List.of(new RunAgentAction(), new CreateRecordAction(), new UpdateRecordAction(), new DeleteRecordAction(),
            new AddQueueItemAction(), new GoPageAction(), new OpenLinkAction(), new StartWorkflowAction(ctx), new SendDocumentAction(ctx), new AnswerTaskAction(ctx))) r.action(a);
        return r;
    }

    public AppRegistry registry() { return registry; }

    DataStore data() { return data; }

    ModuleContext ctx() { return ctx; }

    // ===================== definition =====================

    static String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }

    @SuppressWarnings("unchecked")
    static List<Object> list(Object o) { return o instanceof List<?> l ? (List<Object>) l : List.of(); }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) { return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of(); }

    /** The app's pages and settings, checked: ids unique, fields named, buttons with known actions whose {field} references exist. */
    Map<String, Object> clean(Object raw) { return clean(raw, registry); }

    @SuppressWarnings("unchecked")
    static Map<String, Object> clean(Object raw, AppRegistry reg) {
        if (!(raw instanceof Map<?, ?> d) || !(d.get("pages") instanceof List<?> pages) || pages.isEmpty())
            throw new OoaException("CR.BAD_INPUT", "An app has at least one page");
        if (pages.size() > 30) throw new OoaException("CR.BAD_INPUT", "An app has at most 30 pages");
        List<Object> outPages = new ArrayList<>();
        Set<String> pageIds = new HashSet<>(), compIds = new HashSet<>();
        for (Object po : pages) { String pid = str(map(po).get("id")); if (!pid.matches("[A-Za-z0-9_-]{1,40}") || !pageIds.add(pid)) throw new OoaException("CR.BAD_INPUT", "Each page has its own id (letters, digits, _ -)"); }
        for (Object po : pages) {
            Map<String, Object> p = map(po);
            List<Object> comps = list(p.get("components"));
            if (comps.size() > 100) throw new OoaException("CR.BAD_INPUT", "A page has at most 100 components");
            Set<String> fields = new LinkedHashSet<>();
            List<Object> outComps = new ArrayList<>();
            for (Object co : comps) {
                Map<String, Object> c = new LinkedHashMap<>(map(co));
                String kind = str(c.get("kind")), cid = str(c.get("id"));
                reg.component(kind);
                if (!cid.matches("[A-Za-z0-9_-]{1,40}") || !compIds.add(cid)) throw new OoaException("CR.BAD_INPUT", "Each component has its own id");
                if (kind.equals("input")) {
                    String n = str(c.get("name"));
                    if (!n.matches("[A-Za-z][A-Za-z0-9_]{0,59}") || n.startsWith("row_") || !fields.add(n))
                        throw new OoaException("CR.BAD_INPUT", "Each field on a page has its own name (letters, digits and _, not starting with row_)");
                    String t = c.get("type") == null ? "text" : str(c.get("type"));
                    reg.fieldType(t).check(c);
                }
                if (str(c.get("confirm")).length() > 300) throw new OoaException("CR.BAD_INPUT", "A confirmation is up to 300 characters");
                outComps.add(c);
            }
            for (Object co : outComps) {
                Map<String, Object> c = (Map<String, Object>) co;
                switch (str(c.get("kind"))) {
                    case "input" -> {
                        FieldRules.checkDefinition(c, fields);
                        if ("calculated".equals(c.get("type"))) Calc.check(str(c.get("formula")), fields);
                    }
                    case "button" -> button(reg, c, fields, Set.of());
                    case "records" -> {
                        if (str(c.get("entity")).isEmpty()) throw new OoaException("CR.BAD_INPUT", "A Records list needs its data store entity");
                        for (Object f : list(c.get("filters"))) for (String ref : refs(map(f).get("value")))
                            if (!fields.contains(ref)) throw new OoaException("CR.BAD_INPUT", "A filter of the list " + c.get("id") + " uses {" + ref + "}, which is not a field on its page");
                        Set<String> rowIds = new HashSet<>();
                        if (list(c.get("row_buttons")).size() > 10) throw new OoaException("CR.BAD_INPUT", "A Records list has at most 10 row buttons");
                        for (Object rb : list(c.get("row_buttons"))) {
                            Map<String, Object> b = map(rb);
                            if (!str(b.get("id")).matches("[A-Za-z0-9_-]{1,40}") || !rowIds.add(str(b.get("id")))) throw new OoaException("CR.BAD_INPUT", "Each row button has its own id");
                            button(reg, b, fields, Set.of("row_"));
                        }
                        if (c.get("limit") != null && !(c.get("limit") instanceof Number n && n.intValue() >= 1 && n.intValue() <= 500))
                            throw new OoaException("CR.BAD_INPUT", "A Records list shows from 1 to 500 rows a page");
                    }
                    default -> { }
                }
            }
            for (Object co : outComps) {
                Map<String, Object> c = (Map<String, Object>) co;
                List<Object> buttons = new ArrayList<>();
                if ("button".equals(c.get("kind"))) buttons.add(c);
                if ("records".equals(c.get("kind"))) buttons.addAll(list(c.get("row_buttons")));
                for (Object b : buttons) {
                    Map<String, Object> a = map(map(b).get("action"));
                    if ("go_page".equals(a.get("kind")) && !pageIds.contains(str(a.get("page"))))
                        throw new OoaException("CR.BAD_INPUT", "The button " + map(b).get("label") + " opens a page the app does not have");
                }
            }
            Map<String, Object> np = new LinkedHashMap<>();
            np.put("id", str(p.get("id"))); np.put("title", str(p.get("title")));
            String width = str(p.get("width"));
            if (!width.isEmpty()) { if (!WIDTHS.contains(width)) throw new OoaException("CR.BAD_INPUT", "A page's width is narrow, wide or full"); np.put("width", width); }
            if (p.get("columns") != null) { int cols = p.get("columns") instanceof Number n ? n.intValue() : 0; if (cols != 1 && cols != 2) throw new OoaException("CR.BAD_INPUT", "A page has one or two columns"); np.put("columns", cols); }
            np.put("components", outComps);
            outPages.add(np);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pages", outPages);
        Map<String, Object> settings = settings(map(((Map<String, Object>) raw).get("settings")), pageIds);
        if (!settings.isEmpty()) out.put("settings", settings);
        String json = JsonLite.write(out);
        if (json.length() > 200_000) throw new OoaException("CR.BAD_INPUT", "The app is too large (at most 200,000 characters)");
        return out;
    }

    /** A button (or a Records row button): a known action whose {field} references are fields of its page (or of the row). */
    private static void button(AppRegistry reg, Map<String, Object> c, Set<String> fields, Set<String> prefixes) {
        Map<String, Object> a = map(c.get("action"));
        String label = str(c.get("label"));
        reg.action(str(a.get("kind")), label.isEmpty() ? str(c.get("id")) : label);
        for (String ref : refs(a)) if (!fields.contains(ref) && prefixes.stream().noneMatch(ref::startsWith))
            throw new OoaException("CR.BAD_INPUT", "The button " + label + " uses {" + ref + "}, which is not a field on its page");
        for (Object r : list(c.get("requires"))) if (!fields.contains(str(r)))
            throw new OoaException("CR.BAD_INPUT", "The button " + label + " waits for " + r + ", which is not a field on its page");
        String after = str(c.get("after"));
        if (!after.isEmpty() && !after.equals("clear") && !after.equals("keep")) throw new OoaException("CR.BAD_INPUT", "After a button, its fields are cleared or kept");
    }

    /** App settings (A25): accent colour, logo, language, the page to open after a button, all optional. */
    static Map<String, Object> settings(Map<String, Object> s, Set<String> pageIds) {
        Map<String, Object> out = new LinkedHashMap<>();
        String accent = str(s.get("accent")), logo = str(s.get("logo")), lang = str(s.get("language")), after = str(s.get("after_submit"));
        if (!accent.isEmpty()) { if (!COLOUR.matcher(accent).matches()) throw new OoaException("CR.BAD_INPUT", "The accent colour is #RRGGBB, such as #1F5FBF"); out.put("accent", accent); }
        if (!logo.isEmpty()) { if (!logo.startsWith("https://") || logo.length() > 1000) throw new OoaException("CR.BAD_INPUT", "The logo is an https:// address"); out.put("logo", logo); }
        Map<String, Object> file = map(s.get("logo_file"));
        if (!str(file.get("bucket")).isEmpty()) {
            out.put("logo_file", Map.of("bucket", str(file.get("bucket")), "path", DataStore.filePath(file.get("path"))));
        }
        if (!lang.isEmpty()) { if (!LANGUAGE.matcher(lang).matches()) throw new OoaException("CR.BAD_INPUT", "The language is a language tag, such as en, fr-CA or pt-BR"); out.put("language", lang); }
        if (!after.isEmpty()) { if (!pageIds.contains(after)) throw new OoaException("CR.BAD_INPUT", "After a button, the app opens one of its own pages"); out.put("after_submit", after); }
        return out;
    }

    /** The {field} names an action's values use. */
    static Set<String> refs(Object o) {
        Set<String> out = new LinkedHashSet<>();
        if (o instanceof String s) { Matcher m = REF.matcher(s); while (m.find()) out.add(m.group(1)); }
        else if (o instanceof Map<?, ?> m) for (Object v : m.values()) out.addAll(refs(v));
        else if (o instanceof List<?> l) for (Object v : l) out.addAll(refs(v));
        return out;
    }

    /** A value with its {field} references filled in: "{amount}" alone keeps the field's own value (a number stays a number). */
    public static Object fill(Object o, Map<String, Object> fields) {
        if (o instanceof String s) {
            Matcher whole = REF.matcher(s);
            if (whole.matches()) return fields.get(whole.group(1));
            Matcher m = REF.matcher(s);
            StringBuilder b = new StringBuilder();
            while (m.find()) {
                Object v = fields.get(m.group(1));
                m.appendReplacement(b, Matcher.quoteReplacement(v == null ? "" : v instanceof List<?> l ? String.join(", ", l.stream().map(String::valueOf).toList()) : String.valueOf(v)));
            }
            m.appendTail(b);
            return b.toString();
        }
        if (o instanceof Map<?, ?> m) { Map<String, Object> out = new LinkedHashMap<>(); m.forEach((k, v) -> out.put(String.valueOf(k), fill(v, fields))); return out; }
        if (o instanceof List<?> l) { List<Object> out = new ArrayList<>(); for (Object v : l) out.add(fill(v, fields)); return out; }
        return o;
    }

    /** Whose rights the app's buttons use (run review M7): its named owner when one is set, else who published it last. */
    static String actsAs(Map<String, Object> app) { String o = str(app.get("owner")); return o.isEmpty() ? str(app.get("published_by")) : o; }

    /** The person whose rights the app uses (its owner, or its publisher), with their current role; refused when the account is gone or off. */
    User publisher(Map<String, Object> app) {
        Map<String, Object> u = db.one("SELECT id, username, role, display_name FROM users WHERE username = ? AND enabled = TRUE", actsAs(app));
        if (u == null) {
            if (!str(app.get("owner")).isEmpty()) throw new OoaException("APP.PUBLISHER_GONE", "The owner of the app " + app.get("name") + " (" + app.get("owner") + ") is no longer active",
                "Ask an app maker to name a new owner for it in Build > Apps (Owner…).");
            throw new OoaException("APP.PUBLISHER_GONE", "The person who published the app " + app.get("name") + " is no longer active",
                "Ask an app maker to name an owner for it in Build > Apps (Owner…), or to publish it again.");
        }
        return new User((String) u.get("id"), (String) u.get("username"), (String) u.get("role"), (String) u.get("display_name"), false);
    }

    /** The app's actions are checked with the saver's rights and, when someone else owns the app, with the owner's too (M7). */
    void checkActionsFor(User by, Map<String, Object> app, Map<String, Object> def) {
        checkActions(by, def);
        String owner = app == null ? "" : str(app.get("owner"));
        if (!owner.isEmpty() && !owner.equals(by.username())) checkActions(publisher(app), def);
    }

    /** The publisher may do every action in the app: run its agents, change its entities, work its queues. */
    @SuppressWarnings("unchecked")
    void checkActions(User by, Map<String, Object> def) {
        Set<String> pageIds = new HashSet<>();
        for (Object po : list(def.get("pages"))) pageIds.add(str(map(po).get("id")));
        Map<String, Object> logo = map(map(def.get("settings")).get("logo_file"));
        if (!logo.isEmpty()) { ctx.require(by, "data.view", "show a data store file as an app's logo"); data.bucket(str(logo.get("bucket"))); }
        for (Object po : list(def.get("pages"))) {
            Set<String> fields = new HashSet<>();
            for (Object co : list(map(po).get("components"))) if ("input".equals(map(co).get("kind"))) fields.add(str(map(co).get("name")));
            for (Object co : list(map(po).get("components"))) {
                Map<String, Object> c = (Map<String, Object>) co;
                if ("input".equals(c.get("kind")) && "file".equals(c.get("type"))) ctx.require(by, "data.edit", "take files in apps");
                if ("input".equals(c.get("kind")) && "entity_choice".equals(c.get("type"))) ctx.require(by, "data.view", "offer data store values in apps");
                if ("records".equals(c.get("kind"))) {
                    ctx.require(by, "data.view", "show data store records in apps");
                    Map<String, Object> e = data.entity(str(c.get("entity")));
                    List<String> names = FieldTypes.fieldNames(e);
                    if (!str(c.get("sort")).isEmpty() && !names.contains(str(c.get("sort")))) throw new OoaException("CR.BAD_INPUT", "The list " + c.get("id") + " sorts by '" + c.get("sort") + "', which the entity " + e.get("name") + " does not have");
                    for (Object f : list(c.get("filters"))) if (!names.contains(str(map(f).get("field"))) && !"id".equals(str(map(f).get("field"))))
                        throw new OoaException("CR.BAD_INPUT", "The list " + c.get("id") + " filters on '" + map(f).get("field") + "', which the entity " + e.get("name") + " does not have");
                    Set<String> rowFields = new HashSet<>(fields);
                    rowFields.add("row_id");
                    for (String n : names) rowFields.add("row_" + n);
                    for (Object rb : list(c.get("row_buttons"))) {
                        Map<String, Object> b = map(rb);
                        for (String ref : refs(b.get("action"))) if (!rowFields.contains(ref))
                            throw new OoaException("CR.BAD_INPUT", "The row button " + b.get("label") + " uses {" + ref + "}, which is not a field of its page or of the row");
                        checkButton(by, b, rowFields, pageIds);
                    }
                }
                if ("button".equals(c.get("kind"))) checkButton(by, c, fields, pageIds);
            }
        }
    }

    private void checkButton(User by, Map<String, Object> c, Set<String> fields, Set<String> pageIds) {
        Map<String, Object> a = map(c.get("action"));
        String label = str(c.get("label"));
        registry.action(str(a.get("kind")), label).check(new AppAction.ActCheck(ctx, data, by, a, label, fields, pageIds));
    }

    // ===================== the apps =====================

    static final String COLS = "id, name, description, definition, draft, audience, may_use, editors, folder, status, version, published_by, owner, created, created_by, updated, updated_by";

    Map<String, Object> app(String id) {
        Map<String, Object> r = db.one("SELECT " + COLS + " FROM apps WHERE id = ?", id);
        if (r == null) throw new OoaException("CR.NOT_FOUND", "App " + id + " not found", "Reload the page and choose it again; it may have been renamed, moved or deleted.");
        return r;
    }

    /** Who may use the app: its may_use principals, or (apps saved before 20 Dec 2026) the roles in audience. */
    static List<String> mayUseOf(Map<String, Object> app) {
        String v = str(app.get("may_use"));
        if (!v.isEmpty()) return List.of(v.split(","));
        String aud = str(app.get("audience"));
        if (aud.isEmpty()) return List.of();
        return Arrays.stream(aud.split(",")).map(r -> "role:" + r.trim()).toList();
    }

    static List<String> editorsOf(Map<String, Object> app) { String v = str(app.get("editors")); return v.isEmpty() ? List.of() : List.of(v.split(",")); }

    static boolean live(Map<String, Object> app) { return !"draft".equals(str(app.get("status"))); }

    private boolean named(User by, List<String> who) {
        if (who.isEmpty()) return true;
        List<String> mine = ctx.principalsOf(by.username(), by.role());
        return who.stream().anyMatch(mine::contains);
    }

    /** An app maker named among its editors (or any app maker when none are named); administrators always. */
    boolean mayEdit(User by, Map<String, Object> app) {
        if (!ctx.can(by, "apps.manage")) return false;
        return named(by, editorsOf(app)) || ctx.rolesOf(by.username(), by.role()).contains("admin");
    }

    /** Shared with the person (or everyone signed in), and published. */
    boolean sharedWith(User by, Map<String, Object> app) { return live(app) && named(by, mayUseOf(app)); }

    /**
     * May use: shared with them, or they may change the app (its drafts too). Run review M1: the right to make apps alone
     * no longer opens every live app, whose buttons act with someone else's rights.
     */
    boolean mayUse(User by, Map<String, Object> app) { return mayEdit(by, app) || sharedWith(by, app); }

    void requireUse(User by, Map<String, Object> app) {
        if (!mayUse(by, app)) throw new OoaException("CR.FORBIDDEN", "This app is not shared with you", "Ask the app's owner to share it with you.");
    }

    void requireEdit(User by, Map<String, Object> app) {
        ctx.require(by, "apps.manage", "make apps");
        if (!mayEdit(by, app)) throw new OoaException("CR.FORBIDDEN", "You may not change the app " + app.get("name"), "Ask one of the people who may change it to add you.");
    }

    private Map<String, Object> row(User by, Map<String, Object> r, boolean full, boolean draft) { return row(by, r, full, draft, null); }

    /** inactive: the people switched off (read once for a list), or null to look the app's owner up. */
    private Map<String, Object> row(User by, Map<String, Object> r, boolean full, boolean draft, Set<String> inactive) {
        Map<String, Object> m = new LinkedHashMap<>(r);
        // M7: whose rights its buttons use, and whether that account can still act (makers are warned when not)
        String acts = actsAs(r);
        m.put("owner", str(r.get("owner")));
        m.put("acts_as", acts);
        m.put("acts_as_active", inactive != null ? !inactive.contains(acts) : db.one("SELECT id FROM users WHERE username = ? AND enabled = TRUE", acts) != null);
        m.remove("definition"); m.remove("draft");
        m.put("audience", str(r.get("audience")).isEmpty() ? List.of() : List.of(str(r.get("audience")).split(",")));
        m.put("may_use", mayUseOf(r));
        m.put("editors", editorsOf(r));
        m.put("folder", str(r.get("folder")));
        m.put("status", live(r) ? "live" : "draft");
        m.put("version", r.get("version") == null ? (live(r) ? 1 : 0) : r.get("version"));
        m.put("has_draft", r.get("draft") != null);
        m.put("can_edit", by != null && mayEdit(by, r));
        if (full) m.put("definition", JsonLite.parse((String) (draft && r.get("draft") != null ? r.get("draft") : r.get("definition"))));
        return m;
    }

    /** The apps the person may use (and, for app makers, every app); mine: only those shared with them (Run > My apps). */
    public List<Map<String, Object>> list(User by) { return list(by, false); }

    public List<Map<String, Object>> list(User by, boolean mine) {
        // M9: My apps reads no use counts (it does not show them); its paged query is AppSubmissions.myApps
        Map<String, Long> used = mine ? Map.of() : AppUsage.usedCounts(db, 30);
        Set<String> inactive = inactive();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.query("SELECT " + COLS + " FROM apps ORDER BY name")) {
            if (mine ? !sharedWith(by, r) : !mayUse(by, r)) continue;
            Map<String, Object> m = row(by, r, false, false, inactive);
            if (!mine) m.put("used_30d", used.getOrDefault((String) r.get("id"), 0L));
            out.add(m);
        }
        return out;
    }

    /** The people switched off, read once for a list. */
    Set<String> inactive() {
        Set<String> out = new HashSet<>();
        for (Map<String, Object> u : db.query("SELECT username FROM users WHERE enabled = FALSE")) out.add(str(u.get("username")));
        return out;
    }

    /** A row of the list as My apps shows it. */
    Map<String, Object> listRow(User by, Map<String, Object> r, Set<String> inactive) { return row(by, r, false, false, inactive); }

    /** An app to use (its published version); its draft for those who may change it, when they ask for it (preview). */
    public Map<String, Object> get(User by, String id) { return get(by, id, false); }

    public Map<String, Object> get(User by, String id, boolean draft) {
        Map<String, Object> r = app(id);
        requireUse(by, r);
        boolean d = draft && mayEdit(by, r);
        Map<String, Object> m = row(by, r, true, d);
        m.put("draft_shown", d && r.get("draft") != null);
        if (!d) AppSubmissions.opened(db, by.username(), id);   // M9: recently opened
        return m;
    }

    /** Principals as stored: user:, team:, role: tokens that exist. */
    List<String> principals(Object raw, String what) {
        List<String> out = new ArrayList<>();
        Collection<?> l = raw instanceof Collection<?> c ? c : raw == null || str(raw).isEmpty() ? List.of() : List.of(str(raw).split(","));
        for (Object o : l) {
            String p = str(o);
            if (p.isEmpty() || out.contains(p)) continue;
            if (p.startsWith("role:")) { String r = p.substring(5); if (!r.equals("*") && !ctx.roleExists(r)) throw new OoaException("CR.NOT_FOUND", "No role " + r, "Choose " + what + " again."); }
            else if (p.startsWith("user:")) { if (db.one("SELECT id FROM users WHERE username = ?", p.substring(5)) == null) throw new OoaException("CR.NOT_FOUND", "No person " + p.substring(5), "Choose " + what + " again."); }
            else if (p.startsWith("team:")) { if (db.one("SELECT id FROM teams WHERE name = ?", p.substring(5)) == null) throw new OoaException("CR.NOT_FOUND", "No team " + p.substring(5), "Choose " + what + " again."); }
            else if (ctx.roleExists(p)) p = "role:" + p;   // apps saved before 20 Dec 2026 send bare role names
            else throw new OoaException("CR.BAD_INPUT", "'" + p + "' should look like user:jane, role:bot_runner or team:finance");
            if (!out.contains(p)) out.add(p);
        }
        if (String.join(",", out).length() > 4000) throw new OoaException("CR.BAD_INPUT", "Too many people, teams and roles for one app");
        return out;
    }

    /**
     * Saves an app. draft: true keeps the pages as a draft (its users still get the published version); otherwise the
     * pages are published as a new version, with the saver as the publisher whose rights the app uses.
     */
    public Map<String, Object> save(User by, String id, Map<String, Object> b, String ip) {
        ctx.require(by, "apps.manage", "make apps");
        Map<String, Object> before = id == null ? null : app(id);
        if (before != null) requireEdit(by, before);
        String name = str(b.get("name"));
        if (name.isEmpty() || name.length() > 120) throw new OoaException("CR.BAD_INPUT", "Give the app a name (up to 120 characters)");
        String desc = str(b.get("description"));
        if (desc.length() > 500) throw new OoaException("CR.BAD_INPUT", "The description is up to 500 characters");
        String rawFolder = str(b.get("folder"));
        String folder = rawFolder.isEmpty() || rawFolder.equals("/") ? "" : ModuleContext.folderPath(rawFolder);
        Map<String, Object> def = clean(b.get("definition"));
        checkActionsFor(by, before, def);
        List<String> use = principals(b.containsKey("may_use") ? b.get("may_use") : b.get("audience"), "who may use it");
        List<String> editors = b.containsKey("editors") ? principals(b.get("editors"), "who may change it") : before == null ? List.of() : editorsOf(before);
        if (!editors.isEmpty() && !named(by, editors) && !ctx.rolesOf(by.username(), by.role()).contains("admin"))
            throw new OoaException("CR.BAD_INPUT", "Keep yourself among the people who may change the app", "Add yourself, a team or a role you are in.");
        if (db.one("SELECT id FROM apps WHERE LOWER(name) = ? AND id <> ?", name.toLowerCase(Locale.ROOT), id == null ? "" : id) != null)
            throw new OoaException("CR.CONFLICT", "An app is already called '" + name + "'", "Choose another name, or open the one that has it.");
        boolean draft = Boolean.TRUE.equals(b.get("draft"));
        String aid = id == null ? id("app") : id;
        String json = JsonLite.write(def);
        db.tx(() -> {
            if (before == null) db.update("INSERT INTO apps (id, name, description, definition, draft, audience, may_use, editors, folder, status, version, published_by, created, created_by, updated, updated_by) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", aid, name, desc, json, draft ? json : null, "", String.join(",", use), String.join(",", editors), folder,
                draft ? "draft" : "live", draft ? 0 : 1, by.username(), now(), by.username(), now(), by.username());
            else if (draft) db.update("UPDATE apps SET name = ?, description = ?, draft = ?, audience = ?, may_use = ?, editors = ?, folder = ?, updated = ?, updated_by = ? WHERE id = ?",
                name, desc, json, "", String.join(",", use), String.join(",", editors), folder, now(), by.username(), aid);
            else db.update("UPDATE apps SET name = ?, description = ?, audience = ?, may_use = ?, editors = ?, folder = ?, updated = ?, updated_by = ? WHERE id = ?",
                name, desc, "", String.join(",", use), String.join(",", editors), folder, now(), by.username(), aid);
            if (!draft) {
                if (before != null) db.update("UPDATE apps SET draft = ? WHERE id = ?", json, aid);
                publishDraft(by, aid, str(b.get("comment")));
            }
            return null;
        });
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("name", name); details.put("may_use", use); details.put("editors", editors); details.put("draft", draft);
        ctx.audit(by.username(), id == null ? "app.create" : "app.update", "app", aid, details, "ok", ip);
        return get(by, aid, true);
    }

    /** Publishes the app's draft as its next version (A6). */
    public Map<String, Object> publish(User by, String id, Map<String, Object> b, String ip) {
        Map<String, Object> r = app(id);
        requireEdit(by, r);
        if (r.get("draft") == null) throw new OoaException("CR.BAD_INPUT", "The app has no draft to publish", "Change the app and save a draft first.");
        Map<String, Object> def = clean(JsonLite.parse((String) r.get("draft")));
        checkActionsFor(by, r, def);
        int v = db.tx(() -> publishDraft(by, id, str(b.get("comment"))));
        ctx.audit(by.username(), "app.publish", "app", id, Map.of("name", r.get("name"), "version", v), "ok", ip);
        return get(by, id, true);
    }

    /** The draft (or, for a new app, its first pages) becomes the published version; returns its number. */
    private int publishDraft(User by, String id, String comment) {
        Map<String, Object> r = app(id);
        String json = r.get("draft") != null ? (String) r.get("draft") : (String) r.get("definition");
        int v = AppVersions.next(db, id);
        if (comment.length() > 500) throw new OoaException("CR.BAD_INPUT", "A version's comment is up to 500 characters");
        db.update("UPDATE apps SET definition = ?, draft = NULL, status = 'live', version = ?, published_by = ?, updated = ?, updated_by = ? WHERE id = ?",
            json, v, by.username(), now(), by.username(), id);
        AppVersions.insert(db, id, v, (String) r.get("name"), json, comment, by.username());
        return v;
    }

    /** Throws the draft away: the app is its published version again. */
    public Map<String, Object> discardDraft(User by, String id, String ip) {
        Map<String, Object> r = app(id);
        requireEdit(by, r);
        if (!live(r)) throw new OoaException("CR.BAD_INPUT", "The app was never published", "Delete it instead, or publish it.");
        db.update("UPDATE apps SET draft = NULL, updated = ?, updated_by = ? WHERE id = ?", now(), by.username(), id);
        ctx.audit(by.username(), "app.discard_draft", "app", id, Map.of("name", r.get("name")), "ok", ip);
        return get(by, id, true);
    }

    /**
     * Names the app's owner (run review M7), whose rights its buttons use instead of the last publisher's, so the app
     * keeps working when its publisher leaves; empty goes back to the publisher. A maker may name themselves; an
     * administrator may name anyone. The owner must be active and may do every action of the published app.
     */
    public Map<String, Object> setOwner(User by, String id, Map<String, Object> b, String ip) {
        Map<String, Object> r = app(id);
        requireEdit(by, r);
        String owner = str(b.get("owner"));
        if (owner.startsWith("user:")) owner = owner.substring(5);
        String before = str(r.get("owner"));
        if (!owner.isEmpty()) {
            Map<String, Object> u = db.one("SELECT id, username, role, display_name, enabled FROM users WHERE username = ?", owner);
            if (u == null) throw new OoaException("CR.NOT_FOUND", "No person " + owner, "Choose the owner from the list of people.");
            if (!Boolean.TRUE.equals(u.get("enabled"))) throw new OoaException("CR.BAD_INPUT", owner + " is switched off", "Choose an active person as the owner.");
            boolean admin = ctx.rolesOf(by.username(), by.role()).contains("admin");
            if (!owner.equals(by.username()) && !admin && !owner.equals(before))
                throw new OoaException("CR.FORBIDDEN", "You may name only yourself as the owner", "Ask an administrator to name someone else; the app acts with its owner's rights.");
            User ou = new User((String) u.get("id"), (String) u.get("username"), (String) u.get("role"), (String) u.get("display_name"), false);
            if (live(r)) checkActions(ou, definition(r, false));
            if (r.get("draft") != null) checkActions(ou, definition(r, true));
        }
        String reason = str(b.get("reason"));
        if (reason.length() > 500) throw new OoaException("CR.BAD_INPUT", "The reason is up to 500 characters", "Shorten the reason.");
        db.update("UPDATE apps SET owner = ?, updated = ?, updated_by = ? WHERE id = ?", owner.isEmpty() ? null : owner, now(), by.username(), id);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("name", r.get("name")); details.put("from", before.isEmpty() ? "(publisher " + r.get("published_by") + ")" : before);
        details.put("to", owner.isEmpty() ? "(publisher " + r.get("published_by") + ")" : owner);
        if (!reason.isEmpty()) details.put("reason", reason);
        ctx.audit(by.username(), "app.owner", "app", id, details, "ok", ip);
        return get(by, id, true);
    }

    public void delete(User by, String id, String ip) {
        Map<String, Object> r = app(id);
        requireEdit(by, r);
        db.tx(() -> {
            db.update("DELETE FROM app_embeds WHERE app_id = ?", id);
            db.update("DELETE FROM app_versions WHERE app_id = ?", id);
            db.update("DELETE FROM app_marks WHERE app_id = ?", id);
            db.update("DELETE FROM app_requests WHERE app_id = ?", id);
            db.update("DELETE FROM apps WHERE id = ?", id);
            return null;
        });
        ctx.audit(by.username(), "app.delete", "app", id, Map.of("name", r.get("name")), "ok", ip);
    }

    // ===================== using an app =====================

    /** The definition used: the published one, or the draft for who may change the app when they preview it. */
    Map<String, Object> definition(Map<String, Object> app, boolean draft) {
        Object json = draft && app.get("draft") != null ? app.get("draft") : app.get("definition");
        return map(JsonLite.parse((String) json));
    }

    record Found(Map<String, Object> component, Map<String, Object> page) {}

    static Found component(Map<String, Object> def, String compId) {
        for (Object po : list(def.get("pages"))) for (Object co : list(map(po).get("components")))
            if (compId.equals(map(co).get("id"))) return new Found(map(co), map(po));
        throw new OoaException("CR.NOT_FOUND", "The app has no component " + compId, "Reload the page and choose it again; it may have been renamed, moved or deleted.");
    }

    /** A button was pressed: its saved action is done with the publisher's rights, with the page's field values. */
    public Map<String, Object> act(User by, String id, Map<String, Object> body, String ip) {
        Map<String, Object> app = app(id);
        try { requireUse(by, app); }
        catch (OoaException e) { auditPress(app, "app:" + app.get("name") + " for " + by.username(), body, e, ip); throw e; }   // M8
        boolean draft = Boolean.TRUE.equals(body.get("draft")) && mayEdit(by, app);
        if (!draft && !live(app)) throw new OoaException("CR.FORBIDDEN", "The app " + app.get("name") + " is not published yet", "Publish it first, or preview its draft.");
        return actAs(app, by.username(), by.username(), body, ip, null, null, draft);
    }

    Map<String, Object> actAs(Map<String, Object> app, String owner, String user, Map<String, Object> body, String ip) { return actAs(app, owner, user, body, ip, null, null, false); }

    /**
     * A button pressed by someone: owner is who may follow the runs it starts (a user name, or embed:&lt;link id&gt;),
     * user how the audit trail names them, limit the narrower rights of an embed link (or null), allowed the fields
     * the embed link may fill (or null for all).
     */
    Map<String, Object> actAs(Map<String, Object> app, String owner, String user, Map<String, Object> body, String ip, User limit, List<String> allowed, boolean draft) {
        String actor = "app:" + app.get("name") + " for " + user;
        // M6: a request id sent again (a retry, a second tab) is refused, so one press makes one record or run
        String requestId = AppSubmissions.requestId(body.get("request_id"));
        try {
            if (requestId != null) AppSubmissions.claim(db, str(app.get("id")), owner, requestId);
        } catch (OoaException e) { auditPress(app, actor, body, e, ip); throw e; }
        try {
            return press(app, owner, user, body, ip, limit, allowed, draft);
        } catch (RuntimeException e) {
            if (requestId != null) AppSubmissions.release(db, str(app.get("id")), owner, requestId);   // it did not happen: the same press may be sent again
            auditPress(app, actor, body, e, ip);   // M8: refused and failed presses are audited with the reason
            throw e;
        }
    }

    /** A refused or failed press in the audit trail: the button, why, and refused (not allowed, not valid) or failed. */
    void auditPress(Map<String, Object> app, String actor, Map<String, Object> body, RuntimeException e, String ip) {
        Map<String, Object> details = new LinkedHashMap<>();
        String compId = str(body.get("component"));
        String label = compId;
        try {
            Map<String, Object> c = component(definition(app, false), compId).component();
            label = str(c.get("label")).isEmpty() ? compId : str(c.get("label"));
            if (body.get("row_button") != null) for (Object rb : list(c.get("row_buttons")))
                if (str(map(rb).get("id")).equals(str(body.get("row_button")))) label = str(map(rb).get("label"));
        } catch (RuntimeException ignored) { /* the component is not in the published app */ }
        details.put("button", label);
        String code = e instanceof OoaException o ? o.code() : "CR.INTERNAL";
        details.put("code", code);
        details.put("reason", String.valueOf(e.getMessage()));
        boolean refused = code.contains("FORBIDDEN") || code.equals("APP.PUBLISHER_GONE") || code.equals("APP.REPEATED") || code.equals("APP.FIELD")
            || code.equals("CR.BAD_INPUT") || code.startsWith("DATA.") || code.equals("CR.NOT_FOUND") || code.equals("APP.NO_RECORD");
        try { ctx.audit(actor, "app.act", "app", str(app.get("id")), details, refused ? "refused" : "failed", ip); } catch (RuntimeException ignored) { /* the press's own error is what the person sees */ }
    }

    private Map<String, Object> press(Map<String, Object> app, String owner, String user, Map<String, Object> body, String ip, User limit, List<String> allowed, boolean draft) {
        String id = (String) app.get("id");
        Map<String, Object> def = definition(app, draft);
        Found f = component(def, str(body.get("component")));
        Map<String, Object> c = f.component();
        Map<String, Object> button;
        Map<String, Object> rowValues = new LinkedHashMap<>();
        User pub = publisher(app);
        if ("records".equals(c.get("kind")) && body.get("row_button") != null) {
            button = list(c.get("row_buttons")).stream().map(Apps::map).filter(b -> str(b.get("id")).equals(str(body.get("row_button")))).findFirst()
                .orElseThrow(() -> new OoaException("CR.NOT_FOUND", "The list has no such row button", "Reload the page and try again."));
            Map<String, Object> rec = rowRecord(app, def, c, str(body.get("record")), map(body.get("fields")), pub, limit);
            rowValues.put("row_id", rec.get("id"));
            map(rec.get("data")).forEach((k, v) -> rowValues.put("row_" + k, v));
        } else if ("button".equals(c.get("kind"))) button = c;
        else throw new OoaException("CR.BAD_INPUT", "Only buttons act");
        Map<String, Object> sent = new LinkedHashMap<>(map(body.get("fields")));
        if (allowed != null && !allowed.isEmpty()) sent.keySet().retainAll(allowed);
        Map<String, Object> a = map(button.get("action"));
        Set<String> used = new HashSet<>(refs(a));
        for (Object r : list(button.get("requires"))) used.add(str(r));
        Map<String, Object> fields = FieldRules.check(registry, list(f.page().get("components")), sent, used);
        fields.putAll(rowValues);
        AppAction action = registry.action(str(a.get("kind")), str(button.get("label")));
        String actor = "app:" + app.get("name") + " for " + user;
        Map<String, Object> result;
        try {
            result = new LinkedHashMap<>(action.run(new AppAction.ActCall(ctx, data, app, pub, limit, map(fill(a, fields)), fields, owner, actor, ip)));
            if (result.get("run_id") != null) AppSubmissions.started(db, str(result.get("run_id")), str(button.get("label")), owner);
        } catch (OoaException e) {
            throw friendly(e, a, f.page());
        }
        if ("go_page".equals(a.get("kind"))) return result;
        if (!Boolean.TRUE.equals(button.get("show_outputs"))) result.remove("outputs");
        result.put("message", fill(str(a.get("success")).isEmpty() ? "Done." : str(a.get("success")), fields));
        ctx.audit(actor, "app.act", "app", id, Map.of("button", str(button.get("label")), "action", a.get("kind")), "ok", ip);
        return result;
    }

    /**
     * A data store refusal said in the app's words (A20): the app's label for the field at fault, no record ids, and
     * the field named in details so the page can mark it.
     */
    static OoaException friendly(OoaException e, Map<String, Object> action, Map<String, Object> page) {
        if (!e.code().startsWith("DATA.") || e.details() == null || e.details().get("field") == null) {
            if (e.code().equals("DATA.NOT_FOUND")) return new OoaException("APP.NO_RECORD", "That record is no longer there", "Refresh the list; someone may have changed it.");
            return e;
        }
        String entityField = String.valueOf(e.details().get("field"));
        String pageField = null;
        for (Map.Entry<String, Object> v : map(action.get("values")).entrySet()) {
            if (!v.getKey().equalsIgnoreCase(entityField)) continue;
            Set<String> r = refs(v.getValue());
            if (r.size() == 1) pageField = r.iterator().next();
        }
        String label = entityField;
        for (Object co : list(page.get("components"))) {
            Map<String, Object> c = map(co);
            if ("input".equals(c.get("kind")) && str(c.get("name")).equals(pageField)) label = str(c.get("label")).isEmpty() ? pageField : str(c.get("label"));
        }
        String msg = switch (e.code()) {
            case "DATA.DUPLICATE" -> label + ": another record already has this value";
            case "DATA.REQUIRED" -> label + " is required";
            default -> label + ": " + e.getMessage().replaceFirst("^" + Pattern.quote(entityField) + " ", "");
        };
        Map<String, Object> details = new LinkedHashMap<>();
        if (pageField != null) details.put("field", pageField);
        return new OoaException(e.code(), msg, "Correct the field and try again.", false, details);
    }

    /** The row a row button acts on: a record of the list's entity that the list shows (its filters apply). */
    private Map<String, Object> rowRecord(Map<String, Object> app, Map<String, Object> def, Map<String, Object> c, String recordId, Map<String, Object> pageValues, User pub, User limit) {
        ctx.require(pub, "data.view", "show data store records in apps");
        if (limit != null) ctx.require(limit, "data.view", "show data store records in apps");
        Map<String, Object> e = data.entity(str(c.get("entity")));
        List<Object> filters = new ArrayList<>(filtersFor(c, pageValues));
        filters.add(Map.of("field", "id", "op", "=", "value", recordId));
        List<?> recs = list(data.query(e, filters, null, false, 1, 0, null).get("records"));
        if (recs.isEmpty()) throw new OoaException("APP.NO_RECORD", "That record is no longer in the list", "Refresh the list; someone may have changed it.");
        return map(recs.get(0));
    }

    /** How a run started from the app is going, and its outputs when it has finished: only for the person who started it. */
    public Map<String, Object> runStatus(User by, String id, String runId) { return runStatusFor(id, by.username(), runId); }

    Map<String, Object> runStatusFor(String id, String owner, String runId) {
        if (db.one("SELECT run_id FROM app_runs WHERE run_id = ? AND app_id = ? AND username = ?", runId, id, owner) == null)
            throw new OoaException("CR.NOT_FOUND", "Run " + runId + " was not started by you from this app", "Check the run in the app's run list; you see only runs you started from it.");
        Map<String, Object> r = db.one("SELECT status, outputs, error FROM runs WHERE id = ?", runId);
        if (r == null) throw new OoaException("CR.NOT_FOUND", "Run " + runId + " not found", "Check the run in the app's run list; you see only runs you started from it.");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", r.get("status"));
        m.put("outputs", r.get("outputs") == null ? Map.of() : JsonLite.parse((String) r.get("outputs")));
        if (r.get("error") != null) m.put("error", r.get("error"));
        return m;
    }

    /** The records a records component shows, with the publisher's right to see them. */
    public Map<String, Object> records(User by, String id, String compId, String search) { return recordsPage(by, id, compId, search == null ? Map.of() : Map.of("q", search)); }

    public Map<String, Object> recordsPage(User by, String id, String compId, Map<String, String> q) {
        Map<String, Object> app = app(id);
        requireUse(by, app);
        return recordsFor(app, compId, q, "1".equals(q.get("draft")) && mayEdit(by, app), null);
    }

    Map<String, Object> recordsFor(Map<String, Object> app, String compId, String search) { return recordsFor(app, compId, search == null ? Map.of() : Map.of("q", search), false, null); }

    /** The page's field values a list's filters use, sent as v.&lt;name&gt;. */
    static Map<String, Object> pageValues(Map<String, String> q) {
        Map<String, Object> out = new LinkedHashMap<>();
        q.forEach((k, v) -> { if (k.startsWith("v.")) out.put(k.substring(2), v); });
        return out;
    }

    /** A list's filters with the page's values filled in; a filter whose {field} is still empty is left out. */
    static List<Object> filtersFor(Map<String, Object> c, Map<String, Object> values) {
        List<Object> out = new ArrayList<>();
        for (Object o : list(c.get("filters"))) {
            Map<String, Object> f = map(o);
            String op = str(f.getOrDefault("op", "="));
            Object v = fill(f.get("value"), values);
            if (!refs(f.get("value")).isEmpty() && FieldRules.empty(v) && !op.equals("empty") && !op.equals("not_empty")) continue;
            Map<String, Object> m = new LinkedHashMap<>(f);
            m.put("value", v);
            out.add(m);
        }
        return out;
    }

    Map<String, Object> recordsFor(Map<String, Object> app, String compId, Map<String, String> q, boolean draft, User limit) {
        Map<String, Object> c = component(definition(app, draft), compId).component();
        if (!"records".equals(c.get("kind"))) throw new OoaException("CR.BAD_INPUT", "Not a records table");
        ctx.require(publisher(app), "data.view", "show data store records in apps");
        if (limit != null) ctx.require(limit, "data.view", "show data store records in apps");
        Map<String, Object> e = data.entity(str(c.get("entity")));
        List<String> names = FieldTypes.fieldNames(e);
        int size = c.get("limit") instanceof Number n ? Math.min(500, n.intValue()) : 100;
        int page = Math.max(1, ModuleContext.intOr(q.get("page"), 1));
        String sort = q.get("sort") != null && names.contains(q.get("sort")) ? q.get("sort") : str(c.get("sort")).isEmpty() ? null : str(c.get("sort"));
        boolean desc = q.get("desc") != null ? "1".equals(q.get("desc")) || "true".equals(q.get("desc")) : Boolean.TRUE.equals(c.get("descending"));
        boolean all = "1".equals(q.get("all"));
        Map<String, Object> r = data.query(e, filtersFor(c, pageValues(q)), sort, desc, all ? DataStore.MAX_QUERY : size, all ? 0 : (page - 1) * size, q.get("q"));
        Map<String, Object> out = new LinkedHashMap<>(r);
        out.put("entity", Map.of("id", e.get("id"), "name", e.get("name")));
        out.put("page_size", size);
        out.put("sort", sort == null ? "" : sort);
        out.put("desc", desc);
        return out;
    }

    /** A list's records as CSV (A11), when its maker allowed exporting it: its columns, at most 5000 rows. */
    @SuppressWarnings("unchecked")
    public byte[] recordsCsv(User by, String id, String compId, Map<String, String> q, String ip) {
        Map<String, Object> app = app(id);
        requireUse(by, app);
        return csv(app, compId, q, "1".equals(q.get("draft")) && mayEdit(by, app), null, by.username(), ip);
    }

    @SuppressWarnings("unchecked")
    byte[] csv(Map<String, Object> app, String compId, Map<String, String> q, boolean draft, User limit, String who, String ip) {
        Map<String, Object> c = component(definition(app, draft), compId).component();
        if (!Boolean.TRUE.equals(c.get("export"))) throw new OoaException("CR.FORBIDDEN", "This list cannot be exported", "Ask the app's maker to allow exporting it.");
        Map<String, String> all = new LinkedHashMap<>(q);
        all.put("all", "1");
        Map<String, Object> r = recordsFor(app, compId, all, draft, limit);
        List<String> cols = new ArrayList<>();
        for (Object o : list(c.get("columns"))) cols.add(str(o));
        if (cols.isEmpty()) for (Object o : list(r.get("fields"))) cols.add(str(map(o).get("name")));
        StringBuilder b = new StringBuilder(ModuleContext.csvRow(cols));
        for (Object o : list(r.get("records"))) {
            Map<String, Object> d = map(map(o).get("data"));
            List<String> cells = new ArrayList<>();
            for (String col : cols) cells.add(d.get(col) == null ? "" : String.valueOf(d.get(col)));
            b.append(ModuleContext.csvRow(cells));
        }
        ctx.audit("app:" + app.get("name") + " for " + who, "app.export_records", "app", (String) app.get("id"), Map.of("list", compId, "rows", list(r.get("records")).size()), "ok", ip);
        return b.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** The choices of a field that reads them from the server (a data store entity's values, or the people). */
    public List<Map<String, Object>> options(User by, String id, String compId, Map<String, String> q) {
        Map<String, Object> app = app(id);
        requireUse(by, app);
        return optionsFor(app, compId, "1".equals(q.get("draft")) && mayEdit(by, app), false);
    }

    List<Map<String, Object>> optionsFor(Map<String, Object> app, String compId, boolean draft, boolean embedded) {
        Map<String, Object> c = component(definition(app, draft), compId).component();
        List<Map<String, Object>> out = new ArrayList<>();
        if ("entity_choice".equals(c.get("type"))) {
            ctx.require(publisher(app), "data.view", "offer data store values in apps");
            for (String v : FieldTypes.entityValues(data, c, 1000)) out.add(Map.of("value", v, "label", v));
        } else if ("user".equals(c.get("type"))) {
            if (embedded) throw new OoaException("CR.FORBIDDEN", "People cannot be chosen in an app shown on another site", "Ask the app's maker for a text field instead.");
            for (Map<String, Object> u : db.query("SELECT username, display_name FROM users WHERE enabled = TRUE ORDER BY display_name, username"))
                out.add(Map.of("value", u.get("username"), "label", str(u.get("display_name")).isEmpty() ? u.get("username") : u.get("display_name")));
        } else throw new OoaException("CR.BAD_INPUT", "This field has no choices to read");
        return out;
    }

    /**
     * A file for a file field (A8): kept in the field's storage bucket under apps/&lt;app id&gt;/&lt;date&gt;/, with the
     * publisher's right to change files; the field's value is its path there.
     */
    public Map<String, Object> upload(User by, String id, String compId, String name, byte[] content, Map<String, String> q, String ip) {
        Map<String, Object> app = app(id);
        requireUse(by, app);
        return uploadFor(app, compId, name, content, "1".equals(q.get("draft")) && mayEdit(by, app), null, by.username(), ip);
    }

    Map<String, Object> uploadFor(Map<String, Object> app, String compId, String name, byte[] content, boolean draft, User limit, String who, String ip) {
        Map<String, Object> c = component(definition(app, draft), compId).component();
        if (!"input".equals(c.get("kind")) || !"file".equals(c.get("type"))) throw new OoaException("CR.BAD_INPUT", "This field does not take files");
        User pub = publisher(app);
        ctx.require(pub, "data.edit", "take files in apps");
        if (limit != null) ctx.require(limit, "data.edit", "take files in apps");
        String safe = str(name).replaceAll("[^A-Za-z0-9 _.()@+-]", "_");
        if (safe.isEmpty() || safe.equals(".") || safe.equals("..")) safe = "file";
        if (safe.length() > 100) safe = safe.substring(safe.length() - 100);
        String path = "apps/" + app.get("id") + "/" + LocalDate.now() + "/" + ModuleContext.secureToken(6).replaceAll("[^A-Za-z0-9]", "") + "-" + safe;
        Map<String, Object> r = data.put(data.bucket(str(c.get("bucket"))), path, content, false);
        ctx.audit("app:" + app.get("name") + " for " + who, "app.upload", "app", (String) app.get("id"), Map.of("field", str(c.get("name")), "path", r.get("path"), "bytes", content.length), "ok", ip);
        return Map.of("path", r.get("path"), "name", safe, "bytes", content.length);
    }

    /** The app's logo when it is a data store file (A25), read with the publisher's rights. */
    public byte[] logo(User by, String id) { Map<String, Object> app = app(id); requireUse(by, app); return logoOf(app); }

    byte[] logoOf(Map<String, Object> app) {
        Map<String, Object> f = map(map(definition(app, false).get("settings")).get("logo_file"));
        if (f.isEmpty()) throw notFound("The app's logo");
        ctx.require(publisher(app), "data.view", "show a data store file as an app's logo");
        return data.get(data.bucket(str(f.get("bucket"))), str(f.get("path")));
    }
}
