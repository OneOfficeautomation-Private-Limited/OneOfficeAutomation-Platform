package com.oneofficeautomation.cli;

import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * triggers.json, one trigger at a time (upgrade review, 23 Dec 2026, item 4). A trigger that cannot work now (its agent
 * or folder is gone, a value is wrong) stays in the list with its "problem" {code, message, suggested_fix}, which is
 * never written to the file, and the others are not touched. Each change reads the file again, so it only changes the
 * trigger it is about. A file that cannot be read is copied aside before it is written.
 */
final class TriggerList {
    static final String PROBLEM = "problem";
    private final Workspace ws;
    private final Consumer<String> onUnreadable;

    TriggerList(Workspace ws, Consumer<String> onUnreadable) { this.ws = ws; this.onUnreadable = onUnreadable; }

    Path file() { return ws.root.resolve("triggers.json"); }

    /** Every trigger of the file, the ones that cannot work with their problem. */
    synchronized List<Map<String, Object>> read() throws IOException {
        if (!Files.exists(file())) return List.of();
        String text = Files.readString(file());
        List<Map<String, Object>> out = new ArrayList<>();
        boolean lossless = true;
        try {
            if (!(JsonLite.parse(text) instanceof List<?> raw)) throw new IllegalArgumentException("it is not a list");
            for (Object o : raw) if (o instanceof Map<?, ?> m) out.add(plain(m)); else lossless = false;
        } catch (RuntimeException e) { keepAside(text, e.getMessage()); return List.of(); }
        if (!lossless) keepAside(text, "an entry is not a trigger");
        return checked(out);
    }

    /** The same triggers, each checked again: its agent or folder may have gone, or be back. */
    List<Map<String, Object>> checked(List<Map<String, Object>> list) {
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (Map<String, Object> was : list) {
            Map<String, Object> t = plain(was);
            // an id written by hand that is missing, wrong or used twice: a new one, so the page can name the trigger
            if (!(t.get("id") instanceof String id) || !id.matches(ID) || ids.contains(id)) t.put("id", freeId(ids));
            ids.add((String) t.get("id"));
            try { t = check(t); } catch (OoaException e) { t.put(PROBLEM, problem(e)); }
            out.add(t);
        }
        return out;
    }

    /** Changes the list as it is in the file now, and writes it. */
    synchronized List<Map<String, Object>> change(Function<List<Map<String, Object>>, List<Map<String, Object>>> change) throws IOException {
        List<Map<String, Object>> next = change.apply(new ArrayList<>(read()));
        Path tmp = file().resolveSibling(".triggers.json.saving");
        Files.writeString(tmp, JsonLite.write(next.stream().map(TriggerList::plain).toList()), StandardCharsets.UTF_8);
        try { Files.move(tmp, file(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
        catch (AtomicMoveNotSupportedException e) { Files.move(tmp, file(), StandardCopyOption.REPLACE_EXISTING); }
        return checked(next);
    }

    /** Adds the trigger, or replaces the one with its id. It must work: a new mistake is refused, not stored. */
    List<Map<String, Object>> put(String id, Map<?, ?> trigger) throws IOException {
        Map<String, Object> t = plain(trigger);
        t.put("id", id);
        Map<String, Object> good = check(t);
        return change(list -> {
            for (int i = 0; i < list.size(); i++) if (id.equals(list.get(i).get("id"))) { list.set(i, good); return list; }
            list.add(good);
            return list;
        });
    }

    List<Map<String, Object>> remove(String id) throws IOException {
        return change(list -> { list.removeIf(t -> id.equals(t.get("id"))); return list; });
    }

    /** Replaces the whole list. Each trigger must work, except one that is in the list already and was not changed. */
    List<Map<String, Object>> replace(List<?> raw) throws IOException {
        return change(now -> {
            List<Map<String, Object>> out = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            for (Object o : raw) {
                if (!(o instanceof Map<?, ?> m)) throw new OoaException("TRIGGER.INVALID", "Each trigger must be an object", "Reload the page and save the triggers again.");
                Map<String, Object> t = plain(m);
                boolean kept = now.stream().anyMatch(x -> x.containsKey(PROBLEM) && plain(x).equals(t));
                Map<String, Object> good = kept ? t : check(t);
                if (!ids.add(String.valueOf(good.get("id")))) throw badId();
                out.add(good);
            }
            return out;
        });
    }

    /** An agent, or a folder with agents, was renamed or moved: its triggers start it where it is now; so does a watched workspace folder. */
    List<Map<String, Object>> moved(String from, String to) throws IOException {
        return change(list -> {
            for (Map<String, Object> t : list) {
                t.computeIfPresent("bot", (k, v) -> under(v, from, to));
                if ("file".equals(t.get("type"))) t.computeIfPresent("folder", (k, v) -> under(v, from, to));
            }
            return list;
        });
    }

    private static Object under(Object path, String from, String to) {
        String p = String.valueOf(path).replace('\\', '/');
        return p.equals(from) || p.startsWith(from + "/") ? to + p.substring(from.length()) : path;
    }

    private static final String ID = "^[A-Za-z0-9_-]{1,40}$";
    private static OoaException badId() { return new OoaException("TRIGGER.BAD_ID", "Trigger ids must be unique: letters, digits, - and _", "Give every trigger its own id of letters, digits, - and _."); }

    /** The trigger with its defaults, or why it cannot work. */
    private Map<String, Object> check(Map<String, Object> t) {
        String id = String.valueOf(t.get("id"));
        if (!id.matches(ID)) throw badId();
        String bot = String.valueOf(t.get("bot"));
        if (!bot.endsWith(Workspace.BOT_SUFFIX) || !isFile(bot)) throw new OoaException("TRIGGER.BAD_BOT", "Trigger '" + id + "': agent not found: " + bot, "Choose an agent from the workspace.");
        switch (String.valueOf(t.get("type"))) {
            case "file" -> {
                Path dir;
                try { dir = folder(t); } catch (InvalidPathException e) { dir = null; }
                if (dir == null || !Files.isDirectory(dir)) throw new OoaException("TRIGGER.BAD_FOLDER", "Trigger '" + id + "': folder not found: " + t.get("folder"), "Create the folder first.");
                t.putIfAbsent("pattern", "*");
                try { FileSystems.getDefault().getPathMatcher("glob:" + t.get("pattern")); }
                catch (IllegalArgumentException e) { throw new OoaException("TRIGGER.BAD_PATTERN", "Trigger '" + id + "': not a file pattern: " + t.get("pattern"), "Write it with * and ?, for example *.pdf."); }
            }
            case "schedule" -> {
                boolean every = t.get("every_minutes") != null, daily = t.get("daily_at") != null;
                if (every == daily) throw new OoaException("TRIGGER.BAD_SCHEDULE", "Trigger '" + id + "': give either every_minutes or daily_at (HH:mm)", "Fill in either every_minutes or daily_at.");
                if (every && !String.valueOf(t.get("every_minutes")).matches("0*[1-9]\\d{0,8}(\\.\\d*)?")) throw new OoaException("TRIGGER.BAD_SCHEDULE", "every_minutes must be at least 1", "Set every_minutes to 1 or more.");
                if (daily && !String.valueOf(t.get("daily_at")).matches("^([01]\\d|2[0-3]):[0-5]\\d$")) throw new OoaException("TRIGGER.BAD_SCHEDULE", "daily_at must look like 08:30", "Write the time as hours and minutes, for example 08:30.");
            }
            case "webhook" -> {
                if (!(t.get("secret") instanceof String s) || s.length() < 16) throw new OoaException("TRIGGER.WEAK_SECRET", "Trigger '" + id + "': webhook secret must be at least 16 characters", "Use a webhook secret of at least 16 characters.");
            }
            default -> throw new OoaException("TRIGGER.BAD_TYPE", "Trigger '" + id + "': type must be file, schedule or webhook", "Choose file, schedule or webhook.");
        }
        t.putIfAbsent("enabled", true);
        return t;
    }

    private boolean isFile(String path) {
        try { return Files.isRegularFile(ws.resolve(path)); } catch (InvalidPathException e) { return false; }
    }

    Path folder(Map<String, Object> t) {
        String f = String.valueOf(t.get("folder"));
        Path p = Path.of(f);
        return p.isAbsolute() ? p.normalize() : ws.resolve(f);
    }

    private static Map<String, Object> plain(Map<?, ?> t) {
        Map<String, Object> out = new LinkedHashMap<>();
        t.forEach((k, v) -> { if (!PROBLEM.equals(k)) out.put(String.valueOf(k), v); });
        return out;
    }

    private static Map<String, Object> problem(OoaException e) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("code", e.code()); p.put("message", e.getMessage()); p.put("suggested_fix", e.suggestedFix());
        return p;
    }

    private static String freeId(Set<String> ids) {
        for (int i = 1; ; i++) if (!ids.contains("trigger-" + i)) return "trigger-" + i;
    }

    /** Keeps a file that cannot be read whole beside it, once for the same content. */
    private void keepAside(String text, String why) throws IOException {
        Path copy = file().resolveSibling("triggers-unreadable-" + Integer.toHexString(text.hashCode()) + ".json");
        if (Files.exists(copy)) return;
        Files.writeString(copy, text, StandardCharsets.UTF_8);
        onUnreadable.accept("triggers.json could not be read whole (" + why + "); a copy is kept as " + copy.getFileName());
    }
}
