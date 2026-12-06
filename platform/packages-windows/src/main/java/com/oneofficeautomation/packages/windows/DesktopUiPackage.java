package com.oneofficeautomation.packages.windows;

import com.oneofficeautomation.packages.UiGuard;
import com.oneofficeautomation.packages.ui.SelfHealing;
import com.oneofficeautomation.sdk.*;

import java.math.BigDecimal;
import java.util.*;

/**
 * Desktop objects: find controls in Windows applications by the UI Automation properties recorded at capture time
 * (see {@link DesktopObject} for the object format) and act on them. All UI Automation work goes through one helper
 * process per agent run ({@link UiaBridge}), kept in the run's sessions and stopped when the run ends.
 *
 * <p>Before each action the run's interrupt rules are checked. When the properties marked "use" find nothing, the
 * other recorded properties are tried (AutomationId, Name, ClassName, HelpText, each with the ControlType, and last the
 * ControlType alone when exactly one such control exists) and the one that found the object is logged.
 */
@OoaPackage(id = "ooa.desktop_ui", name = "Desktop objects", version = "1.0.0",
        description = "Capture controls in Windows applications and find them again by their UI Automation properties to click, type, read and select.")
public final class DesktopUiPackage {
    public static final String SESSION = "ooa.desktop_ui.bridge";
    static final long CALL_TIMEOUT_MS = 30_000;

    static final String D_OBJECT = "The captured object (from Pick object or OneAgentStudio's desktop capture): window, properties with match and use, path and index.";
    static final String D_TIMEOUT = "How long to wait for the object to appear, in seconds.";

    static void windows() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win"))
            throw new ActionException("SYSTEM.WINDOWS_ONLY", "Desktop objects work on Windows only", "Run this agent on a Windows runner.");
    }

    /** The run's helper, started on first use; a helper placed in the session by a test is used as is. */
    static UiaBridge bridge(ActionContext ctx) {
        if (ctx.sessions().get(SESSION) instanceof UiaBridge b && b.alive()) return b;
        windows();
        UiaBridge b = UiaBridge.start();
        ctx.sessions().put(SESSION, b);
        return b;
    }

    static Object call(ActionContext ctx, String op, Map<String, Object> args) {
        return bridge(ctx).call(op, args, CALL_TIMEOUT_MS, ctx::checkCancelled);
    }

    // ---------- finding ----------
    /** An element found by the helper: its properties (including "ref", the helper's handle for it). */
    record Element(Map<String, Object> props) {
        Object ref() { return props.get("ref"); }
        Map<String, Object> publicProps() {
            Map<String, Object> m = new LinkedHashMap<>(props);
            m.remove("ref");
            return m;
        }
    }

    @SuppressWarnings("unchecked")
    static List<Object> windowHandles(ActionContext ctx, DesktopObject.WindowSpec spec) {
        List<Object> handles = new ArrayList<>();
        if (spec.active()) { handles.add(call(ctx, "foreground", Map.of())); return handles; }
        // top-level windows first (one UI Automation call); the dialogs windows own (a validation pop-up, a Save As box) only
        // when no top-level window matches, since listing them asks every open window (real-world tests finding 6)
        for (boolean owned : new boolean[]{false, true}) {
            for (Object o : (List<Object>) call(ctx, "windows", Map.of("owned", owned))) {
                Map<String, Object> w = (Map<String, Object>) o;
                if (spec.test(String.valueOf(w.get("title")), String.valueOf(w.get("process")), String.valueOf(w.get("class_name")))) handles.add(w.get("handle"));
            }
            if (!handles.isEmpty()) break;
        }
        return handles;
    }

    /** The control each search of this run found, by window and rules, with the window it was in (see {@link #findAll}). */
    static final String FOUND = "ooa.desktop_ui.found";

    record Remembered(Object window, Element element) {}

    @SuppressWarnings("unchecked")
    static Map<String, Remembered> found(ActionContext ctx) {
        if (ctx.sessions().get(FOUND) instanceof Map<?, ?> m) return (Map<String, Remembered>) m;
        Map<String, Remembered> m = new java.util.concurrent.ConcurrentHashMap<>();
        ctx.sessions().put(FOUND, m);
        return m;
    }

    /**
     * Every element in the matching windows that satisfies all rules, in UI Automation tree order.
     * <p>A search that found one control in one window is remembered for the rest of the run: while that window still
     * matches the window rule, the next step re-checks the control (still there, still matching every rule) instead of
     * searching the window again, which costs one cross-process call per control for WinForms windows, about a second
     * each step (real-world tests finding 6). A failed re-check searches again. Searches by control type alone, or that
     * need the extra properties, are not remembered.
     */
    @SuppressWarnings("unchecked")
    static List<Element> findAll(ActionContext ctx, DesktopObject.WindowSpec spec, List<DesktopObject.Rule> rules) {
        boolean remember = !spec.active() && !DesktopObject.needsDetail(rules) && rules.stream().anyMatch(r -> !r.name().equals("ControlType"));
        String key = remember ? spec + "|" + rules : null;
        List<Object> handles = spec.isEmpty() ? null : windowHandles(ctx, spec);
        if (handles != null && handles.isEmpty()) {
            if (key != null) found(ctx).remove(key);
            return List.of();
        }
        Remembered known = key == null ? null : found(ctx).get(key);
        if (known != null) {
            if (handles == null || handles.contains(known.window())) {
                try {
                    List<Object> names = new ArrayList<>();
                    for (DesktopObject.Rule r : rules) if (!names.contains(r.name())) names.add(r.name());
                    Map<String, Object> live = new LinkedHashMap<>(known.element().props());   // the other properties as the search read them
                    live.putAll((Map<String, Object>) call(ctx, "recheck", Map.of("ref", known.element().ref(), "props", names)));
                    if (DesktopObject.matchesAll(rules, live)) return List.of(new Element(live));
                } catch (ActionException gone) { /* searched again below */ }
            }
            found(ctx).remove(key);
        }
        List<Element> out = search(ctx, handles, rules);
        if (key != null && out.size() == 1 && (handles == null || handles.size() == 1))
            found(ctx).put(key, new Remembered(handles == null ? null : handles.get(0), out.get(0)));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Element> search(ActionContext ctx, List<Object> handles, List<DesktopObject.Rule> rules) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (handles != null) args.put("windows", handles);
        Map<String, Object> pre = new LinkedHashMap<>();
        for (DesktopObject.Rule r : rules)
            if (r.match().equals("equals") && (r.name().equals("ControlType") || r.name().equals("AutomationId")) && !r.value().isEmpty()) pre.put(r.name(), r.value());
        if (!pre.isEmpty()) args.put("prefilter", pre);
        if (DesktopObject.needsDetail(rules)) args.put("detail", true);
        List<Element> out = new ArrayList<>();
        for (Object o : (List<Object>) call(ctx, "find", args)) {
            Map<String, Object> p = (Map<String, Object>) o;
            if (DesktopObject.matchesAll(rules, p)) out.add(new Element(p));
        }
        return out;
    }

    /** Resolves one candidate of the healing chain once, without waiting. */
    static Optional<Element> resolve(ActionContext ctx, DesktopObject o, SelfHealing.Candidate c) {
        if (c.strategy().equals("anchor")) return nearAnchor(ctx, o, null);
        List<Element> found = findAll(ctx, o.window(), DesktopObject.decode(c.query()));
        if (c.strategy().equals("control_type")) return found.size() == 1 ? Optional.of(found.get(0)) : Optional.empty();
        if (c.strategy().equals("properties") && found.size() > 1 && o.anchor() != null && o.index() == 0) {
            // Several match: the anchor decides (the one nearest to where the object sat next to it).
            Optional<Element> near = nearAnchor(ctx, o, found);
            if (near.isPresent()) return near;
        }
        return DesktopObject.pick(found, o.index(), !c.strategy().equals("properties"));
    }

    /**
     * The control next to the object's anchor: the anchor is found by its own properties, then the candidate whose
     * top-left corner is nearest to anchor + offset. Without candidates, controls of the recorded ControlType within
     * 250 pixels are considered.
     */
    static Optional<Element> nearAnchor(ActionContext ctx, DesktopObject o, List<Element> candidates) {
        DesktopObject a = o.anchor();
        if (a == null) return Optional.empty();
        Optional<Element> anchor = DesktopObject.pick(findAll(ctx, a.window(), a.primary()), a.index(), false);
        if (anchor.isEmpty()) return Optional.empty();
        double[] at = DesktopObject.topLeft(anchor.get().props().get("BoundingRectangle"));
        if (at == null) return Optional.empty();
        double max = 250;
        if (candidates == null) {
            String ct = o.recorded("ControlType");
            if (ct == null || ct.isBlank()) return Optional.empty();
            candidates = findAll(ctx, o.window(), List.of(new DesktopObject.Rule("ControlType", ct, "equals")));
        } else max = Double.MAX_VALUE;
        List<Map<String, ?>> props = new ArrayList<>();
        for (Element e : candidates) props.add(e.props());
        int i = DesktopObject.nearest(props, at[0] + o.anchorDx, at[1] + o.anchorDy, max);
        return i < 0 ? Optional.empty() : Optional.of(candidates.get(i));
    }

    /** Sets the window size recorded in the object (window.resize) on every matching window. */
    static void resizeWindows(ActionContext ctx, DesktopObject o) {
        if (o.resizeWidth <= 0 || o.window().isEmpty()) return;
        for (Object h : windowHandles(ctx, o.window()))
            call(ctx, "resize", Map.of("handle", h, "width", BigDecimal.valueOf(o.resizeWidth), "height", BigDecimal.valueOf(o.resizeHeight)));
    }

    /** Checks interrupt rules, then finds the object (healing if needed), waiting up to the timeout. */
    static SelfHealing.Found<Element> locate(ActionContext ctx, DesktopObject o, double timeoutSeconds) {
        UiGuard.before(ctx);
        try { resizeWindows(ctx, o); } catch (ActionException e) { ctx.warn("Could not resize the window: " + e.getMessage()); }
        List<SelfHealing.Candidate> chain = new ArrayList<>(o.chain());
        if (o.anchor() != null) {
            // the anchor the user set is tried before the weakest guess, "the only control of that type in the window",
            // which would otherwise win in simple windows (one edit box) and could pick the wrong control in others
            int at = chain.size();
            for (int i = 0; i < chain.size(); i++) if (chain.get(i).strategy().equals("control_type")) { at = i; break; }
            chain.add(at, new SelfHealing.Candidate("anchor", "anchor"));
        }
        try {
            // a heal is reported to the step (ActionContext.healed: the warning line and the run's Healed count); act() also returns it as healed_by
            return SelfHealing.locate(chain, c -> resolve(ctx, o, c), (long) (Math.max(0, timeoutSeconds) * 1000), SelfHealing.SYSTEM, 400,
                    () -> UiGuard.before(ctx), ctx);
        } catch (ActionException e) {
            if (!"UI.ELEMENT_NOT_FOUND".equals(e.code())) throw e;
            throw new ActionException("DESKTOP_UI.OBJECT_NOT_FOUND", "The desktop object " + describe(o) + " was not found within " + timeoutSeconds + " s",
                    "Check the application window is open, or capture the object again and review which properties are used.", true);
        }
    }

    static String describe(DesktopObject o) {
        StringJoiner j = new StringJoiner(", ", "[", "]");
        for (DesktopObject.Rule r : o.primary()) j.add(r.name() + " " + r.match() + " '" + r.value() + "'");
        String w = o.window().title() == null ? "" : " in window '" + o.window().title() + "'";
        return j + w + (o.index() > 0 ? " #" + o.index() : "");
    }

    static Object act(ActionContext ctx, Element e, String action, Map<String, Object> options) {
        // Phase 2.7 debug setting "Highlight UI targets": a red frame round the control first (best effort)
        if (ctx.highlightTargets()) {
            try { call(ctx, "act", new LinkedHashMap<>(Map.of("ref", e.ref(), "action", "highlight", "ms", 600))); }
            catch (RuntimeException ignored) { }
        }
        Map<String, Object> args = new LinkedHashMap<>(options);
        args.put("ref", e.ref());
        args.put("action", action);
        return call(ctx, "act", args);
    }

    // ---------- actions ----------
    public static final String[] ACTIONS = {"click", "set_text", "get_text", "get_property", "get_all_properties", "select_item", "expand", "collapse",
            "toggle", "check", "uncheck", "invoke", "focus", "get_children", "get_list_items", "get_table", "wait_appear", "wait_disappear",
            "scroll_into_view", "get_coordinates",
            // G4 (AA parity)
            "get_status", "select", "get_total_rows", "get_total_columns", "get_cell_text", "get_cell_index_by_text", "set_cell_text", "click_cell",
            "click_cell_by_text", "set_cell_by_text", "get_selected", "get_selected_index", "get_total_items", "select_path", "set_date", "set_position", "scroll",
            "click_toolbar_button", "get_focused", "get_all_text", "get_children_values"};

    @Action(id = "object_action", name = "Desktop object action", category = "Capture", timeoutSeconds = 600, capabilities = "desktop",
            description = "Find a captured control in a Windows application and act on it: click, set or read text, read properties, select, expand, toggle, check, list items, read a grid, wait for it or get its position.",
            panel = "object, action, click_type, text, property, item, row, column, find_text, scroll_direction | click_method, offset_x, offset_y, clear_first, text_method, type_delay_ms, item_index, index_from_one, scroll_amount, scroll_times, timeout_seconds, if_not_found, run_in_background")
    @Output(name = "result", type = OoaType.ANY, description = "What the action returns: text for get_text, a value for get_property, a dictionary for get_all_properties and get_coordinates, a list for get_children and get_list_items, a table for get_table, true/false for the wait actions.")
    @Output(name = "healed_by", type = OoaType.STRING, description = "Empty when the object was found by its used properties; otherwise the recorded property that found it (update the object).")
    @Output(name = "found", type = OoaType.BOOLEAN, description = "False when the step was skipped because the object was not found (if_not_found = continue).")
    public Map<String, Object> objectAction(ActionContext ctx,
            @Input(name = "object", type = OoaType.DICTIONARY, description = D_OBJECT) Map<String, Object> object,
            @Input(name = "action", type = OoaType.STRING, required = false, defaultValue = "\"click\"", enumValues = {"click", "set_text", "get_text", "get_property", "get_all_properties",
                    "select_item", "expand", "collapse", "toggle", "check", "uncheck", "invoke", "focus", "get_children", "get_list_items", "get_table", "wait_appear",
                    "wait_disappear", "scroll_into_view", "get_coordinates", "get_status", "select", "get_total_rows", "get_total_columns", "get_cell_text",
                    "get_cell_index_by_text", "set_cell_text", "click_cell", "click_cell_by_text", "set_cell_by_text", "get_selected", "get_selected_index", "get_total_items",
                    "select_path", "set_date", "set_position", "scroll", "click_toolbar_button", "get_focused", "get_all_text", "get_children_values"},
                    description = "What to do with the object.") String action,
            @Input(name = "click_type", type = OoaType.STRING, required = false, defaultValue = "\"left\"", enumValues = {"left", "right", "double", "middle"},
                    description = "click: which click to make.") String clickType,
            @Input(name = "click_method", type = OoaType.STRING, required = false, defaultValue = "\"auto\"", enumValues = {"auto", "pattern", "mouse"},
                    description = "click: pattern presses the control through UI Automation without moving the mouse (left click only); mouse moves the pointer and clicks; auto uses a pattern when the control offers one, else the mouse.") String clickMethod,
            @Input(name = "offset_x", type = OoaType.NUMBER, required = false, defaultValue = "0", description = "click with the mouse: pixels right of the object's centre (negative for left).") int offsetX,
            @Input(name = "offset_y", type = OoaType.NUMBER, required = false, defaultValue = "0", description = "click with the mouse: pixels below the object's centre (negative for above).") int offsetY,
            @Input(name = "text", type = OoaType.ANY, required = false, description = "set_text: the text to enter (a Credential is accepted and never logged).") Object text,
            @Input(name = "clear_first", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "set_text: remove the existing text first; false appends.") boolean clearFirst,
            @Input(name = "text_method", type = OoaType.STRING, required = false, defaultValue = "\"auto\"", enumValues = {"auto", "set_value", "type"},
                    description = "set_text: set_value writes the value directly through UI Automation; type sends key presses one character at a time; auto writes directly when the control allows it, else types.") String textMethod,
            @Input(name = "type_delay_ms", type = OoaType.NUMBER, required = false, defaultValue = "0", description = "set_text with typing: pause between characters in milliseconds.") int typeDelay,
            @Input(name = "property", type = OoaType.STRING, required = false, example = "Value", description = "get_property: the property to read, e.g. Name, Value, IsEnabled, ToggleState, IsSelected, ExpandCollapseState.") String property,
            @Input(name = "item", type = OoaType.STRING, required = false, description = "select_item: the text of the item to select in a list, combo box, tree or tab control.") String item,
            @Input(name = "item_index", type = OoaType.NUMBER, required = false, description = "select_item: the position of the item to select (0 is the first), used when item is empty.") Integer itemIndex,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "10", description = D_TIMEOUT + " For wait_disappear, how long to wait for it to go.") double timeout,
            @Input(name = "if_not_found", type = OoaType.STRING, required = false, defaultValue = "\"error\"", enumValues = {"error", "continue"},
                    description = "When the object is not there in time: error stops with an error; continue skips this step (result is empty, found is false) and carries on.") String ifNotFound,
            @Input(name = "run_in_background", type = OoaType.BOOLEAN, required = false, defaultValue = "false",
                    description = "Work through UI Automation only: the window is not brought to the front and the mouse and keyboard are not used, so the application can stay behind other windows or minimised. Clicks and text then need a control that supports it (a single left click; text set directly).") boolean runInBackground,
            @Input(name = "row", type = OoaType.NUMBER, required = false, visibleWhen = "action=get_cell_text|set_cell_text|click_cell", description = "Grid cell actions: the row, 1 for the first (G4).") Integer row,
            @Input(name = "column", type = OoaType.NUMBER, required = false, visibleWhen = "action=get_cell_text|set_cell_text|click_cell", description = "Grid cell actions: the column, 1 for the first (G4).") Integer column,
            @Input(name = "find_text", type = OoaType.STRING, required = false, visibleWhen = "action=get_cell_index_by_text|click_cell_by_text|set_cell_by_text",
                    description = "The text of the cell to find (an exact match first, else the first containing it) (G4).") String findText,
            @Input(name = "scroll_direction", type = OoaType.STRING, required = false, defaultValue = "\"down\"", enumValues = {"up", "down", "left", "right"}, visibleWhen = "action=scroll",
                    description = "scroll: which way (G4).") String scrollDirection,
            @Input(name = "scroll_amount", type = OoaType.STRING, required = false, defaultValue = "\"line\"", enumValues = {"line", "page"}, visibleWhen = "action=scroll",
                    description = "scroll: a line or a page at a time (G4).") String scrollAmount,
            @Input(name = "scroll_times", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, max = 1000, visibleWhen = "action=scroll", description = "scroll: how many times (G4).") int scrollTimes,
            @Input(name = "index_from_one", type = OoaType.BOOLEAN, required = false, defaultValue = "false", newStepDefault = "true",
                    description = "item_index counts from 1 for the first item, as Get selected index does; off counts from 0 as older steps did (G4).") boolean indexFromOne) {
        if ("continue".equals(ifNotFound)) {
            try { return objectAction(ctx, object, action, clickType, clickMethod, offsetX, offsetY, text, clearFirst, textMethod, typeDelay, property, item, itemIndex, timeout, "error", runInBackground,
                    row, column, findText, scrollDirection, scrollAmount, scrollTimes, indexFromOne); }
            catch (ActionException e) {
                if (!Set.of("DESKTOP_UI.OBJECT_NOT_FOUND", "DESKTOP_UI.WAIT_TIMEOUT").contains(e.code())) throw e;
                ctx.warn("Skipped '" + action + "': " + e.getMessage());
                Map<String, Object> m = out(null, "");
                m.put("found", false);
                return m;
            }
        }
        DesktopObject o = DesktopObject.parse(object);
        String a = action == null || action.isBlank() ? "click" : action;
        if (!Arrays.asList(ACTIONS).contains(a))
            throw new ActionException("DESKTOP_UI.BAD_ACTION", "Unknown object action '" + a + "'", "Use one of " + String.join(", ", ACTIONS) + ".");
        if (a.equals("wait_appear") || a.equals("wait_disappear")) {
            boolean ok = waitFor(ctx, o, a.equals("wait_appear"), timeout);
            if (!ok) throw new ActionException("DESKTOP_UI.WAIT_TIMEOUT", "The desktop object " + describe(o) + (a.equals("wait_appear") ? " did not appear" : " did not disappear") + " within " + timeout + " s",
                    "Raise timeout_seconds, or use Wait for object with fail_on_timeout false to branch instead.", true);
            return out(true, "");
        }
        if (runInBackground) {
            if (a.equals("click") && clickType != null && !clickType.equals("left"))
                throw new ActionException("DESKTOP_UI.NOT_IN_BACKGROUND", "A " + clickType + " click needs the mouse, which Run in background does not use",
                        "Use a left click, or turn off Run in background.");
            if (a.equals("focus")) throw new ActionException("DESKTOP_UI.NOT_IN_BACKGROUND", "Focus brings the window to the front, which Run in background does not do", "Turn off Run in background.");
            clickMethod = "pattern";
            textMethod = "set_value";
        }
        if (a.equals("select_item") && indexFromOne && itemIndex != null && (item == null || item.isEmpty())) {
            if (itemIndex < 1) throw new ActionException("DESKTOP_UI.NO_ITEM", "item_index counts from 1; " + itemIndex + " is not an item", "Give 1 for the first item.");
            itemIndex = itemIndex - 1;
        }
        SelfHealing.Found<Element> f = locate(ctx, o, timeout);
        String healed = f.healed() ? f.by().strategy() : "";
        Map<String, Object> opt = new LinkedHashMap<>();
        Object result;
        try {
            Object more = more(ctx, a, f, opt, clickType, text, row, column, findText, scrollDirection, scrollAmount, scrollTimes, itemIndex == null ? null : itemIndex + (indexFromOne ? 0 : 1));   // the tool bar counts from 1
            result = more != NOT_MINE ? more : act(ctx, a, f, opt, clickType, clickMethod, offsetX, offsetY, text, clearFirst, textMethod, typeDelay, property, item, itemIndex);
        }
        catch (ActionException e) {
            if (!runInBackground || !"DESKTOP_UI.NOT_SUPPORTED".equals(e.code())) throw e;
            throw new ActionException("DESKTOP_UI.NOT_IN_BACKGROUND", "This " + describe(o) + " cannot be used without the mouse and keyboard: " + e.getMessage(),
                    "Turn off Run in background for this step (the window will then come to the front).");
        }
        return out(result, healed);
    }

    private static Object act(ActionContext ctx, String a, SelfHealing.Found<Element> f, Map<String, Object> opt, String clickType, String clickMethod, int offsetX, int offsetY,
            Object text, boolean clearFirst, String textMethod, int typeDelay, String property, String item, Integer itemIndex) {
        return switch (a) {
            case "click" -> {
                String ct = clickType == null ? "left" : clickType;
                opt.put("button", ct.equals("double") ? "left" : ct);
                opt.put("double", ct.equals("double"));
                opt.put("method", clickMethod == null ? "auto" : clickMethod);
                opt.put("offset_x", BigDecimal.valueOf(offsetX));
                opt.put("offset_y", BigDecimal.valueOf(offsetY));
                act(ctx, f.element(), "click", opt);
                yield true;
            }
            case "set_text" -> {
                String t = text instanceof SecureString s ? s.reveal() : text == null ? "" : String.valueOf(text);
                opt.put("text", t);
                opt.put("clear_first", clearFirst);
                opt.put("method", textMethod == null ? "auto" : textMethod);
                opt.put("delay_ms", BigDecimal.valueOf(Math.max(0, typeDelay)));
                act(ctx, f.element(), "set_text", opt);
                yield true;
            }
            case "get_text" -> act(ctx, f.element(), "get_text", opt);
            case "get_all_properties" -> act(ctx, f.element(), "properties", opt);
            case "get_property" -> {
                if (property == null || property.isBlank()) throw new ActionException("DESKTOP_UI.NO_PROPERTY", "Give the property to read", "For example Name, Value or IsEnabled.");
                yield property(ctx, f.element(), property);
            }
            case "select_item" -> {
                if ((item == null || item.isEmpty()) && itemIndex == null) throw new ActionException("DESKTOP_UI.NO_ITEM", "Give the item text or item_index to select", "Fill in the item's text, or item_index.");
                if (item != null && !item.isEmpty()) opt.put("item", item); else opt.put("item_index", BigDecimal.valueOf(itemIndex));
                act(ctx, f.element(), "select_item", opt);
                yield true;
            }
            case "get_children" -> act(ctx, f.element(), "children", opt);
            case "get_list_items" -> act(ctx, f.element(), "list_items", opt);
            case "get_table" -> act(ctx, f.element(), "table", opt);
            case "get_coordinates" -> act(ctx, f.element(), "coordinates", opt);
            case "toggle" -> act(ctx, f.element(), "toggle", opt);
            case "scroll_into_view" -> act(ctx, f.element(), "scroll_into_view", opt);
            default -> act(ctx, f.element(), a, opt);   // expand, collapse, check, uncheck, invoke, focus
        };
    }

    /** The action before G4 added grid, list, menu, slider and scroll actions. */
    public Map<String, Object> objectAction(ActionContext ctx, Map<String, Object> object, String action, String clickType, String clickMethod, int offsetX, int offsetY,
            Object text, boolean clearFirst, String textMethod, int typeDelay, String property, String item, Integer itemIndex, double timeout, String ifNotFound, boolean runInBackground) {
        return objectAction(ctx, object, action, clickType, clickMethod, offsetX, offsetY, text, clearFirst, textMethod, typeDelay, property, item, itemIndex, timeout, ifNotFound,
                runInBackground, null, null, null, "down", "line", 1, false);
    }

    private static final Object NOT_MINE = new Object();

    /** G4 (AA parity): states, grid cells, selections, menu paths, dates, sliders, scrolling, tool bars, focus and all text. */
    @SuppressWarnings("unchecked")
    private static Object more(ActionContext ctx, String a, SelfHealing.Found<Element> f, Map<String, Object> opt, String clickType, Object text,
                               Integer row, Integer column, String findText, String dir, String amount, int times, Integer toolbarIndex) {
        String t = text instanceof SecureString s ? s.reveal() : text == null ? "" : String.valueOf(text);
        java.util.function.Supplier<String> need = () -> {
            if (t.isEmpty()) throw new ActionException("DESKTOP_UI.NO_TEXT", "The action '" + a + "' needs text", "Fill in text.");
            return t;
        };
        java.util.function.Supplier<String> find = () -> {
            if (findText == null || findText.isBlank()) throw new ActionException("DESKTOP_UI.NO_TEXT", "The action '" + a + "' needs find_text, the text of the cell to find", "Fill in find_text.");
            return findText;
        };
        java.util.function.Consumer<String> cellAt = (what) -> {
            if (row == null || column == null) throw new ActionException("DESKTOP_UI.NO_CELL", "The action '" + a + "' needs a row and a column (1 for the first)", "Fill in row and column.");
            opt.put("row", BigDecimal.valueOf(row)); opt.put("column", BigDecimal.valueOf(column));
        };
        return switch (a) {
            case "get_status" -> act(ctx, f.element(), "get_status", opt);
            case "select" -> act(ctx, f.element(), "select", opt);
            case "get_total_rows", "get_total_columns" -> {
                Map<String, Object> size = (Map<String, Object>) act(ctx, f.element(), "grid_size", opt);
                yield new BigDecimal(String.valueOf(size.get(a.equals("get_total_rows") ? "rows" : "columns")));
            }
            case "get_cell_text" -> { cellAt.accept(a); yield act(ctx, f.element(), "cell_text", opt); }
            case "set_cell_text" -> { cellAt.accept(a); opt.put("text", t); yield act(ctx, f.element(), "set_cell_text", opt); }
            case "click_cell" -> { cellAt.accept(a); opt.put("button", clickType == null ? "left" : clickType); yield act(ctx, f.element(), "click_cell", opt); }
            case "get_cell_index_by_text" -> { opt.put("text", find.get()); yield numbers((Map<String, Object>) act(ctx, f.element(), "find_cell", opt)); }
            case "click_cell_by_text", "set_cell_by_text" -> {
                opt.put("text", find.get());
                Map<String, Object> at = (Map<String, Object>) act(ctx, f.element(), "find_cell", opt);
                int r = ((Number) at.get("row")).intValue(), c = ((Number) at.get("column")).intValue();
                if (r == 0) throw new ActionException("DESKTOP_UI.ITEM_NOT_FOUND", "No cell of the grid has the text " + findText, "Check the text, or read the grid with get_table.");
                Map<String, Object> o2 = new LinkedHashMap<>(Map.of("row", BigDecimal.valueOf(r), "column", BigDecimal.valueOf(c)));
                if (a.equals("set_cell_by_text")) { o2.put("text", t); act(ctx, f.element(), "set_cell_text", o2); }
                else { o2.put("button", clickType == null ? "left" : clickType); act(ctx, f.element(), "click_cell", o2); }
                yield true;
            }
            case "get_selected" -> {
                List<Object> names = (List<Object>) act(ctx, f.element(), "selected", opt);
                yield names.isEmpty() ? "" : names.size() == 1 ? names.get(0) : names;
            }
            case "get_selected_index" -> new BigDecimal(String.valueOf(act(ctx, f.element(), "selected_index", opt)));
            case "get_total_items" -> new BigDecimal(String.valueOf(act(ctx, f.element(), "total_items", opt)));
            case "select_path" -> { opt.put("text", need.get()); yield act(ctx, f.element(), "select_path", opt); }
            case "set_date" -> {   // a date picker takes the date as its own text shows it
                opt.put("text", need.get()); opt.put("clear_first", true); opt.put("method", "auto"); opt.put("delay_ms", BigDecimal.ZERO);
                act(ctx, f.element(), "set_text", opt);
                yield true;
            }
            case "set_position" -> { opt.put("text", need.get()); yield act(ctx, f.element(), "set_position", opt); }
            case "scroll" -> {
                opt.put("direction", dir == null ? "down" : dir); opt.put("amount", amount == null ? "line" : amount); opt.put("times", BigDecimal.valueOf(Math.max(1, times)));
                yield act(ctx, f.element(), "scroll", opt);
            }
            case "click_toolbar_button" -> {
                if (toolbarIndex == null) throw new ActionException("DESKTOP_UI.NO_ITEM", "Give item_index, the button's position on the tool bar", "Fill in item_index.");
                opt.put("item_index", BigDecimal.valueOf(toolbarIndex)); opt.put("button", "right".equals(clickType) ? "right" : "left");
                yield act(ctx, f.element(), "toolbar_button", opt);
            }
            case "get_focused" -> call(ctx, "focused", Map.of());
            case "get_all_text" -> act(ctx, f.element(), "all_text", opt);
            case "get_children_values" -> {
                List<Object> out = new ArrayList<>();
                for (Object o : (List<Object>) act(ctx, f.element(), "children", opt))
                    if (o instanceof Map<?, ?> m) out.add(new LinkedHashMap<>(Map.of("name", String.valueOf(m.get("Name")), "value", String.valueOf(m.get("Value")))));
                yield out;
            }
            default -> NOT_MINE;
        };
    }

    private static Map<String, Object> numbers(Map<String, Object> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        m.forEach((k, v) -> out.put(k, v instanceof Number n ? BigDecimal.valueOf(n.longValue()) : v));
        return out;
    }

    @Action(id = "get_text_at_point", name = "Get text at a point", category = "Capture", idempotent = true, capabilities = "desktop",
            description = "Read the text of whatever control is at a point on the screen, e.g. a scrolling text area or a label (G4).",
            panel = "x, y")
    @Output(name = "text", type = OoaType.STRING, description = "The control's text, or empty.")
    public Map<String, Object> textAtPoint(ActionContext ctx,
            @Input(name = "x", type = OoaType.NUMBER, description = "Screen position from the left, in pixels.") int x,
            @Input(name = "y", type = OoaType.NUMBER, description = "Screen position from the top, in pixels.") int y) {
        Object t = call(ctx, "text_at", Map.of("x", BigDecimal.valueOf(x), "y", BigDecimal.valueOf(y)));
        return Map.of("text", t == null ? "" : String.valueOf(t));
    }

    static Map<String, Object> out(Object result, String healed) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("result", result);
        m.put("healed_by", healed);
        return m;
    }

    @SuppressWarnings("unchecked")
    static Object property(ActionContext ctx, Element e, String name) {
        Map<String, Object> all = (Map<String, Object>) act(ctx, e, "properties", Map.of());
        for (Map.Entry<String, Object> en : all.entrySet()) if (en.getKey().equalsIgnoreCase(name.trim())) return en.getValue();
        throw new ActionException("DESKTOP_UI.UNKNOWN_PROPERTY", "The object has no property '" + name + "'", "Available: " + String.join(", ", all.keySet()) + ".");
    }

    /** Polls until the object is present (appear) or absent (disappear). Disappearing uses only the used properties, without healing. */
    static boolean waitFor(ActionContext ctx, DesktopObject o, boolean appear, double timeoutSeconds) {
        long end = System.currentTimeMillis() + (long) (Math.max(0, timeoutSeconds) * 1000);
        UiGuard.before(ctx);
        while (true) {
            boolean present;
            if (appear) {
                try { locate(ctx, o, 0); present = true; }
                catch (ActionException e) { if (!"DESKTOP_UI.OBJECT_NOT_FOUND".equals(e.code())) throw e; present = false; }
            } else present = DesktopObject.pick(findAll(ctx, o.window(), o.primary()), o.index(), false).isPresent();
            if (present == appear) return true;
            if (System.currentTimeMillis() >= end) return false;
            ctx.checkCancelled();
            SelfHealing.SYSTEM.sleep(400);
        }
    }

    // ---------- MSAA (IAccessible), for older applications ----------
    private static final String D_WIN_TITLE = "Title of the application window: text it contains, or a pattern with * and ?.";
    private static final String D_WIN_PROCESS = "Program of the window, e.g. myerp.exe (optional, narrows the search).";
    private static final String D_MSAA_ROLE = "MSAA role, e.g. push button, editable text, list item, check box (contains, or * and ?).";

    /** The first window that matches, or an error naming what was looked for. */
    static Object msaaWindow(ActionContext ctx, String title, String process) {
        if ((title == null || title.isBlank()) && (process == null || process.isBlank()))
            throw new ActionException("DESKTOP_UI.BAD_INPUT", "Give the window title or its program", "Fill in the window's title or its program.");
        String match = title != null && (title.contains("*") || title.contains("?")) ? "wildcard" : "contains";
        List<Object> h = windowHandles(ctx, new DesktopObject.WindowSpec(title, match, process, null));
        if (h.isEmpty()) throw new ActionException("DESKTOP_UI.OBJECT_NOT_FOUND", "No open window matches " + (title == null || title.isBlank() ? process : "'" + title + "'"),
                "Open the application first, or check the title.", true);
        return h.get(0);
    }

    @SuppressWarnings("unchecked")
    static List<Object> msaaFind(ActionContext ctx, Object handle, String name, String role, String value, int max) {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("handle", handle); req.put("name", name == null ? "" : name); req.put("role", role == null ? "" : role); req.put("value", value == null ? "" : value);
        req.put("max", BigDecimal.valueOf(max));
        return (List<Object>) call(ctx, "msaa_find", req);
    }

    @Action(id = "find_legacy_objects", name = "Find legacy (MSAA) objects", category = "Capture", idempotent = true, capabilities = "desktop",
            description = "List the controls of an older application through MSAA (IAccessible), for programs UI Automation does not describe well: name, role, value, default action, state and position, each with its path.",
            panel = "window_title, name, role, value | process, max")
    @Output(name = "objects", type = OoaType.LIST, description = "Matching objects: path, name, role, value, description, default_action, state, unavailable, checked, invisible, focusable, bounds.")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of matching objects.")
    public Map<String, Object> findLegacyObjects(ActionContext ctx,
            @Input(name = "window_title", type = OoaType.STRING, required = false, description = D_WIN_TITLE) String title,
            @Input(name = "name", type = OoaType.STRING, required = false, description = "Name of the control (contains, or * and ?); empty for any.") String name,
            @Input(name = "role", type = OoaType.STRING, required = false, description = D_MSAA_ROLE) String role,
            @Input(name = "value", type = OoaType.STRING, required = false, description = "Value of the control (contains, or * and ?); empty for any.") String value,
            @Input(name = "process", type = OoaType.STRING, required = false, description = D_WIN_PROCESS) String process,
            @Input(name = "max", type = OoaType.NUMBER, required = false, defaultValue = "500", min = 1, max = 5000, description = "At most this many objects.") int max) {
        UiGuard.before(ctx);
        List<Object> list = msaaFind(ctx, msaaWindow(ctx, title, process), name, role, value, max);
        return Map.of("objects", list, "count", BigDecimal.valueOf(list.size()));
    }

    @Action(id = "legacy_object_action", name = "Legacy (MSAA) object action", category = "Capture", timeoutSeconds = 600, capabilities = "desktop",
            description = "Act on a control of an older application through MSAA: its default action (press a button, check a box), set or get its value, select it, or read its properties. Find it by name and role, or by path.",
            panel = "window_title, (Find the control by: Name and role = name, role, index / Path = path), action, value | process, timeout_seconds")
    @Output(name = "result", description = "The value read (get_value), the properties (get_properties), or true.")
    @Output(name = "object", type = OoaType.DICTIONARY, description = "The object acted on: path, name, role, value and the rest.")
    @SuppressWarnings("unchecked")
    public Map<String, Object> legacyObjectAction(ActionContext ctx,
            @Input(name = "window_title", type = OoaType.STRING, required = false, description = D_WIN_TITLE) String title,
            @Input(name = "name", type = OoaType.STRING, required = false, description = "Name of the control (contains, or * and ?).") String name,
            @Input(name = "role", type = OoaType.STRING, required = false, description = D_MSAA_ROLE) String role,
            @Input(name = "index", type = OoaType.NUMBER, required = false, defaultValue = "0", min = 0, description = "Which match to use when several do, 0 for the first.") int index,
            @Input(name = "path", type = OoaType.STRING, required = false, example = "0.3.1", description = "The object's path from Find legacy objects, instead of name and role.") String path,
            @Input(name = "action", type = OoaType.STRING, required = false, defaultValue = "\"default_action\"", enumValues = {"default_action", "set_value", "get_value", "select", "get_properties"},
                    description = "default_action presses, checks or opens it as the application defines; set_value types the value into it.") String action,
            @Input(name = "value", type = OoaType.STRING, required = false, visibleWhen = "action=set_value", description = "The value to set.") String value,
            @Input(name = "process", type = OoaType.STRING, required = false, description = D_WIN_PROCESS) String process,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "10", min = 0, description = "How long to wait for the window and the control, in seconds.") double timeout) {
        UiGuard.before(ctx);
        String act = action == null || action.isBlank() ? "default_action" : action;
        long end = System.currentTimeMillis() + (long) (Math.max(0, timeout) * 1000);
        Map<String, Object> target = null;
        Object handle = null;
        while (true) {
            try {
                handle = msaaWindow(ctx, title, process);
                if (path != null && !path.isBlank()) {
                    target = (Map<String, Object>) call(ctx, "msaa_act", Map.of("handle", handle, "path", path.strip(), "action", "properties"));
                } else {
                    if ((name == null || name.isBlank()) && (role == null || role.isBlank())) throw new ActionException("DESKTOP_UI.BAD_INPUT", "Give the control's name, role or path", "Give a control's name, role or path; Capture in the step fills them in.");
                    List<Object> found = msaaFind(ctx, handle, name, role, null, index + 1);
                    if (found.size() > index) target = (Map<String, Object>) found.get(index);
                }
            } catch (ActionException e) {
                if (!"DESKTOP_UI.OBJECT_NOT_FOUND".equals(e.code()) || System.currentTimeMillis() >= end) throw e;
            }
            if (target != null || System.currentTimeMillis() >= end) break;
            ctx.checkCancelled();
            SelfHealing.SYSTEM.sleep(400);
        }
        if (target == null) throw new ActionException("DESKTOP_UI.OBJECT_NOT_FOUND", "No control " + (name == null || name.isBlank() ? "" : "named '" + name + "' ") + (role == null || role.isBlank() ? "" : "with role '" + role + "' ") + "in the window",
                "Use Find legacy objects to see the names and roles the application gives its controls.", true);
        Object result = switch (act) {
            case "get_properties" -> target;
            default -> {
                Map<String, Object> req = new LinkedHashMap<>(Map.of("handle", handle, "path", target.get("path"), "action", act.equals("get_value") ? "get_value" : act));
                if (act.equals("set_value")) req.put("value", value == null ? "" : value);
                yield call(ctx, "msaa_act", req);
            }
        };
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("result", result);
        out.put("object", target);
        return out;
    }

    @Action(id = "find_objects", name = "Find desktop objects", category = "Capture", idempotent = true, capabilities = "desktop",
            description = "Return every control that matches the object's used properties (the index is ignored), with their recorded properties.",
            panel = "object | timeout_seconds")
    @Output(name = "objects", type = OoaType.LIST, description = "One dictionary of properties per matching control, in the order UI Automation lists them.")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of matching controls.")
    public Map<String, Object> findObjects(ActionContext ctx,
            @Input(name = "object", type = OoaType.DICTIONARY, description = D_OBJECT) Map<String, Object> object,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "0", description = "How long to wait for at least one match, in seconds; 0 looks once.") double timeout) {
        DesktopObject o = DesktopObject.parse(object);
        UiGuard.before(ctx);
        long end = System.currentTimeMillis() + (long) (Math.max(0, timeout) * 1000);
        List<Element> found;
        while ((found = findAll(ctx, o.window(), o.primary())).isEmpty() && System.currentTimeMillis() < end) { ctx.checkCancelled(); SelfHealing.SYSTEM.sleep(400); }
        List<Object> list = new ArrayList<>();
        for (Element e : found) list.add(e.publicProps());
        return Map.of("objects", list, "count", BigDecimal.valueOf(list.size()));
    }

    @Action(id = "get_object_properties", name = "Get object properties", category = "Capture", idempotent = true, capabilities = "desktop",
            description = "Find a captured control and return all its current UI Automation properties and states.",
            panel = "object | timeout_seconds")
    @Output(name = "properties", type = OoaType.DICTIONARY, description = "Current properties: the recorded ones plus states such as IsReadOnly, ToggleState, IsSelected, ExpandCollapseState and SupportedPatterns.")
    @SuppressWarnings("unchecked")
    public Map<String, Object> getObjectProperties(ActionContext ctx,
            @Input(name = "object", type = OoaType.DICTIONARY, description = D_OBJECT) Map<String, Object> object,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "10", description = D_TIMEOUT) double timeout) {
        SelfHealing.Found<Element> f = locate(ctx, DesktopObject.parse(object), timeout);
        return Map.of("properties", act(ctx, f.element(), "properties", Map.of()));
    }

    @Action(id = "wait_for_object", name = "Wait for desktop object", category = "Capture", timeoutSeconds = 3600, capabilities = "desktop",
            description = "Wait until a captured control appears, or until it disappears, in a Windows application.",
            panel = "object, state, timeout_seconds | fail_on_timeout")
    @Output(name = "found", type = OoaType.BOOLEAN, description = "True when the wait ended in the requested state; false after a timeout when fail_on_timeout is false.")
    public Map<String, Object> waitForObject(ActionContext ctx,
            @Input(name = "object", type = OoaType.DICTIONARY, description = D_OBJECT) Map<String, Object> object,
            @Input(name = "state", type = OoaType.STRING, required = false, defaultValue = "\"appear\"", enumValues = {"appear", "disappear"}, description = "Wait for the object to appear or to disappear.") String state,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "30", description = "Maximum wait in seconds.") double timeout,
            @Input(name = "fail_on_timeout", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Fail the step when the time runs out; false returns found = false instead.") boolean fail) {
        DesktopObject o = DesktopObject.parse(object);
        boolean appear = !"disappear".equals(state);
        boolean ok = waitFor(ctx, o, appear, timeout);
        if (!ok && fail) throw new ActionException("DESKTOP_UI.WAIT_TIMEOUT", "The desktop object " + describe(o) + (appear ? " did not appear" : " did not disappear") + " within " + timeout + " s",
                "Raise timeout_seconds, or set fail_on_timeout to false to branch instead.", true);
        return Map.of("found", ok);
    }

    @Action(id = "get_table", name = "Get desktop table", category = "Capture", idempotent = true, capabilities = "desktop",
            description = "Read a grid, table or detailed list view in a Windows application into a Data Table.",
            panel = "object | max_rows, timeout_seconds")
    @Output(name = "table", type = OoaType.TABLE, description = "The cell texts; columns are named after the grid's column headers.")
    @Output(name = "row_count", type = OoaType.NUMBER, description = "Number of rows read.")
    @SuppressWarnings("unchecked")
    public Map<String, Object> getTable(ActionContext ctx,
            @Input(name = "object", type = OoaType.DICTIONARY, description = "The captured grid, table or list control. " + D_OBJECT) Map<String, Object> object,
            @Input(name = "max_rows", type = OoaType.NUMBER, required = false, defaultValue = "10000", description = "Stop after this many rows.") int maxRows,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "10", description = D_TIMEOUT) double timeout) {
        SelfHealing.Found<Element> f = locate(ctx, DesktopObject.parse(object), timeout);
        Map<String, Object> t = (Map<String, Object>) act(ctx, f.element(), "table", Map.of("max_rows", BigDecimal.valueOf(Math.max(1, maxRows))));
        Map<String, Object> table = tableOf((List<Object>) t.get("columns"), (List<Object>) t.get("rows"));
        return Map.of("table", table, "row_count", BigDecimal.valueOf(((List<?>) table.get("rows")).size()));
    }

    /** Data Table with unique, non-empty column names (Column1, Name_2, ...). */
    static Map<String, Object> tableOf(List<Object> columns, List<Object> rows) {
        List<String> cols = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < columns.size(); i++) {
            String c = columns.get(i) == null ? "" : String.valueOf(columns.get(i)).strip();
            if (c.isEmpty()) c = "Column" + (i + 1);
            String base = c;
            for (int n = 2; !seen.add(c.toLowerCase(Locale.ROOT)); n++) c = base + "_" + n;
            cols.add(c);
        }
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("columns", cols);
        t.put("rows", rows == null ? new ArrayList<>() : new ArrayList<>(rows));
        return t;
    }

    @Action(id = "pick_object", name = "Pick desktop object", category = "Capture", timeoutSeconds = 900, capabilities = "desktop",
            description = "Design time: point at a control in any Windows application and press Ctrl+Shift+C. A red frame shows the control under the pointer. Returns the captured object, ready for the other Desktop objects actions.",
            panel = "timeout_seconds, highlight | screenshot")
    @Output(name = "object", type = OoaType.DICTIONARY, description = "The captured object: technology, window, properties (with match and use), path, index and screenshot.")
    @SuppressWarnings("unchecked")
    public Map<String, Object> pickObject(ActionContext ctx,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "60", description = "How long to wait for the Ctrl+Shift+C press, in seconds.") double timeout,
            @Input(name = "screenshot", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Include a PNG image of the control (base64) in the object.") boolean screenshot,
            @Input(name = "highlight", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Draw a red frame around the control under the pointer while picking.") boolean highlight) {
        long ms = (long) (Math.max(1, timeout) * 1000);
        ctx.info("Point at the control and press Ctrl+Shift+C (waiting " + (ms / 1000) + " s)");
        Map<String, Object> raw = (Map<String, Object>) bridge(ctx).call("pick",
                Map.of("timeout_ms", BigDecimal.valueOf(ms), "screenshot", screenshot, "highlight", highlight), ms + CALL_TIMEOUT_MS, ctx::checkCancelled);
        return Map.of("object", captured(ctx, raw));
    }

    @Action(id = "record", name = "Record desktop actions", category = "Recorder", timeoutSeconds = 3600, capabilities = "desktop",
            description = "Design time: records clicks and typing in a Windows application until Stop recording is pressed on the recording bar. "
                    + "With a window, that window comes to the front and only clicks and typing in its application (with its dialogs) are recorded; "
                    + "without one, everything on the desktop is. Each click or field becomes a Desktop object action step with the full captured object; password fields are never read.",
            panel = "window_title, process | timeout_seconds, screenshot")
    @Output(name = "steps", type = OoaType.LIST, description = "The recorded steps (ooa.desktop_ui/object_action), ready to insert into an agent.")
    @Output(name = "count", type = OoaType.NUMBER, description = "Number of recorded steps.")
    @SuppressWarnings("unchecked")
    public Map<String, Object> record(ActionContext ctx,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "1800", description = "The longest the recording may run, in seconds.") double timeout,
            @Input(name = "screenshot", type = OoaType.BOOLEAN, required = false, defaultValue = "true", description = "Include a PNG image of each control (base64) in its object.") boolean screenshot,
            @Input(name = "window_title", type = OoaType.STRING, required = false, description = "The window to record in, by its exact title (from the open-windows list).") String windowTitle,
            @Input(name = "process", type = OoaType.STRING, required = false, description = "The window's program (process name, such as notepad), to tell windows with the same title apart.") String process) {
        long ms = (long) (Math.max(5, timeout) * 1000);
        String title = windowTitle == null ? "" : windowTitle, proc = process == null ? "" : process;
        ctx.info(title.isEmpty() && proc.isEmpty() ? "Recording desktop actions: work in the application, then press Stop recording on the bar at the top right"
                : "Recording in '" + (title.isEmpty() ? proc : title) + "': work in it, then press Stop recording on the bar at the top right");
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("timeout_ms", BigDecimal.valueOf(ms)); req.put("screenshot", screenshot);
        if (!title.isEmpty()) req.put("window_title", title);
        if (!proc.isEmpty()) req.put("process", proc);
        List<Object> events = (List<Object>) bridge(ctx).call("record", req,
                CALL_TIMEOUT_MS + 60_000, ctx::checkCancelled, p -> ctx.info("Recorded step " + p.get("count") + " (" + p.get("kind") + ")"));
        return stepsFromEvents(ctx, events);
    }

    /** Turns the helper's recorded clicks and typing into object_action steps. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> stepsFromEvents(ActionContext ctx, List<Object> events) {
        List<Object> steps = new ArrayList<>();
        boolean password = false;
        for (Object x : events) {
            if (!(x instanceof Map<?, ?> em)) continue;
            Map<String, Object> e = (Map<String, Object>) em;
            if (!(e.get("capture") instanceof Map<?, ?> cap)) continue;
            Map<String, Object> obj = captured(ctx, (Map<String, Object>) cap);
            String kind = String.valueOf(e.get("kind")), what = describe(DesktopObject.parse(obj));
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("object", obj);
            String note;
            if (kind.equals("type")) {
                boolean pwd = Boolean.TRUE.equals(e.get("password"));
                password |= pwd;
                args.put("action", "set_text");
                args.put("text", pwd ? "$password" : String.valueOf(e.getOrDefault("text", "")));
                note = pwd ? "Recorded password field: map a Credential variable named password" : "Recorded typing in " + what;
            } else {
                args.put("action", "click");
                if (!kind.equals("click")) args.put("click_type", kind.equals("double_click") ? "double" : "right");
                note = "Recorded " + kind.replace('_', ' ') + " on " + what;
            }
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("action", "ooa.desktop_ui/object_action");
            s.put("args", args);
            s.put("description", note);
            steps.add(s);
        }
        ctx.info("Recorded " + steps.size() + " action(s)" + (password ? "; password fields use the variable $password" : ""));
        return Map.of("steps", steps, "count", BigDecimal.valueOf(steps.size()));
    }

    /** Builds the object from a raw capture and sets its index: the captured control's position among the matches in its window. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> captured(ActionContext ctx, Map<String, Object> raw) {
        Map<String, Object> obj = DesktopObject.fromCapture(raw);
        Map<String, Object> el = raw.get("element") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        Object rid = el.get("RuntimeId");
        Object handle = raw.get("window") instanceof Map<?, ?> w ? w.get("handle") : null;
        if (rid != null && handle != null) {
            try {
                DesktopObject o = DesktopObject.parse(obj);
                Map<String, Object> args = new LinkedHashMap<>();
                args.put("windows", List.of(handle));
                List<Object> all = (List<Object>) call(ctx, "find", args);
                int i = 0;
                for (Object x : all) {
                    Map<String, Object> p = (Map<String, Object>) x;
                    if (!DesktopObject.matchesAll(o.primary(), p)) continue;
                    if (String.valueOf(rid).equals(String.valueOf(p.get("RuntimeId")))) { obj.put("index", BigDecimal.valueOf(i)); break; }
                    i++;
                }
            } catch (ActionException e) { ctx.warn("Could not work out the object's index: " + e.getMessage()); }
        }
        return obj;
    }

    @Action(id = "get_parent", name = "Get parent object", category = "Capture", idempotent = true, capabilities = "desktop",
            description = "Find a captured control and return the control that contains it, one or more levels up or the nearest of a given type (for example the panel or table row around a label), as an object the other Desktop objects actions accept.",
            panel = "object, (Go up: A number of levels = levels / To the nearest of a type = control_type) | timeout_seconds")
    @Output(name = "parent", type = OoaType.DICTIONARY, description = "The containing control as a captured object: pass it to Desktop object action, Get desktop table and the others.")
    @Output(name = "name", type = OoaType.STRING, description = "Its Name.")
    @Output(name = "control_type", type = OoaType.STRING, description = "Its type, e.g. Pane, Group, DataItem.")
    @Output(name = "automation_id", type = OoaType.STRING, description = "Its AutomationId; empty when it has none.")
    @Output(name = "levels_up", type = OoaType.NUMBER, description = "How many levels above the control it is.")
    @SuppressWarnings("unchecked")
    public Map<String, Object> getParent(ActionContext ctx,
            @Input(name = "object", type = OoaType.DICTIONARY, description = D_OBJECT) Map<String, Object> object,
            @Input(name = "levels", type = OoaType.NUMBER, required = false, defaultValue = "1", min = 1, max = 50, description = "How many levels to go up: 1 is the direct container.") int levels,
            @Input(name = "control_type", type = OoaType.STRING, required = false, example = "Pane",
                    description = "Go up to the nearest container of this type instead, e.g. Pane, Group, DataItem, Table, List, Window.") String controlType,
            @Input(name = "timeout_seconds", type = OoaType.NUMBER, required = false, defaultValue = "10", description = D_TIMEOUT) double timeout) {
        if (levels < 1 || levels > 50) throw new ActionException("DESKTOP_UI.BAD_OPTION", "levels must be 1 to 50", "Go up 1 to 50 levels.");
        SelfHealing.Found<Element> f = locate(ctx, DesktopObject.parse(object), timeout);
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("ref", f.element().ref());
        args.put("levels", BigDecimal.valueOf(levels));
        if (controlType != null && !controlType.isBlank()) args.put("control_type", controlType.strip());
        Map<String, Object> raw = (Map<String, Object>) call(ctx, "parent", args);   // DESKTOP_UI.NO_PARENT when there is none
        Map<String, Object> el = raw.get("element") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("parent", captured(ctx, raw));
        out.put("name", String.valueOf(el.getOrDefault("Name", "")));
        out.put("control_type", String.valueOf(el.getOrDefault("ControlType", "")));
        out.put("automation_id", String.valueOf(el.getOrDefault("AutomationId", "")));
        out.put("levels_up", raw.get("levels_up") instanceof Number n ? BigDecimal.valueOf(n.longValue()) : BigDecimal.ONE);
        return out;
    }

    @Condition(id = "object_exists", name = "Desktop object exists",
            description = "True when the captured control can be found now in a Windows application (self-healing applies), and, when asked, is enabled or has the keyboard focus.")
    public boolean objectExists(ActionContext ctx, @Input(name = "object", type = OoaType.DICTIONARY, description = D_OBJECT) Map<String, Object> object,
            @Input(name = "state", type = OoaType.STRING, required = false, defaultValue = "\"exists\"", enumValues = {"exists", "enabled", "focused"},
                    description = "G1 (AA parity): what to check besides being there: nothing more, that it can be used (enabled), or that it has the keyboard focus.") String state,
            @Input(name = "wait_seconds", type = OoaType.NUMBER, required = false, defaultValue = "0", min = 0, max = 3600,
                    description = "Keep trying this many seconds until it is so; 0 checks once (G4).") double wait) {
        String want = state == null || state.isBlank() ? "exists" : state.strip();
        if (!List.of("exists", "enabled", "focused").contains(want))
            throw new ActionException("DESKTOP_UI.BAD_STATE", "Unknown state '" + state + "'", "Use exists, enabled or focused.");
        DesktopObject o = DesktopObject.parse(object);
        return ctx.keepTrying(wait, () -> {
            SelfHealing.Found<Element> f;
            try { f = locate(ctx, o, 0); }
            catch (ActionException e) { if ("DESKTOP_UI.OBJECT_NOT_FOUND".equals(e.code())) return false; throw e; }
            if (want.equals("exists")) return true;
            Object v = property(ctx, f.element(), want.equals("enabled") ? "IsEnabled" : "HasKeyboardFocus");
            return Boolean.TRUE.equals(v) || "true".equalsIgnoreCase(String.valueOf(v));
        });
    }

    /** The condition as before (no state, no wait): saved agents and callers keep working. */
    public boolean objectExists(ActionContext ctx, Map<String, Object> object) { return objectExists(ctx, object, "exists", 0); }

    public boolean objectExists(ActionContext ctx, Map<String, Object> object, String state) { return objectExists(ctx, object, state, 0); }

    public boolean objectExists(ActionContext ctx, Map<String, Object> object, double wait) { return objectExists(ctx, object, "exists", wait); }

}
