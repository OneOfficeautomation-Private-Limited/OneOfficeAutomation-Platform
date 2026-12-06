package com.oneofficeautomation.modules.chat;

import com.oneofficeautomation.controlroom.ControlRoom.User;
import com.oneofficeautomation.controlroom.Db;
import com.oneofficeautomation.controlroom.module.ModuleContext;

import com.oneofficeautomation.conversation.ChatEngine.ChatBot;
import com.oneofficeautomation.conversation.ChatPlatform;
import com.oneofficeautomation.conversation.Conversation;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.nio.file.Path;
import java.time.Clock;
import java.util.*;

import static com.oneofficeautomation.controlroom.module.ModuleContext.*;

/**
 * One Chat in the Command Center. The conversation itself (engines, confirmation, approval rules) is the conversation
 * module; this class is its host: it decides which agents a person may run (runs.start and folder run access, production
 * versions only), starts runs as that person on the chat_runner runner or pool, puts R3 requests in the Task inbox for
 * the chat_approvers, calls models through the AI Gateway (ChatModel) and writes the One Audit Trail.
 */
public final class Chat implements ChatPlatform {
    /** The stage name that marks a Task inbox approval or notice as One Chat's (it has no workflow run). */
    public static final String APPROVAL_STAGE = "chat_approval";
    public static final List<String> MODES = Conversation.MODES;

    private final ModuleContext ctx;
    private final ChatModel model;
    private final Conversation conversation;
    private final AssistantSettings settings;

    public Chat(ModuleContext ctx, Path dataDir) { this(ctx, dataDir, Clock.systemDefaultZone()); }

    public Chat(ModuleContext ctx, Path dataDir, Clock clock) {
        this.ctx = ctx;
        this.model = new ChatModel(ctx, dataDir);
        this.conversation = new Conversation(this, clock);
        this.settings = new AssistantSettings(ctx);
    }

    // ---- what the API, the Task inbox and the console call ----

    /** Handles one message from a signed-in person; see {@link Conversation#message}. */
    public Map<String, Object> message(User u, String sessionId, String text, String ip) { return message(u, sessionId, text, null, ip); }

    /**
     * As above, with the person's console language (en, de, fr, es, ja) for the replies; null keeps the chat's. The
     * answer language set in Settings > AI assistants (or the person's own, when the company leaves it open) wins.
     */
    public Map<String, Object> message(User u, String sessionId, String text, String lang, String ip) {
        String answerIn = settings.language(u, "chat");
        return conversation.message(person(u, ip), sessionId, text, answerIn != null ? answerIn : lang);
    }

    /** The person's chats still kept, newest first (S4: One Chat's Your chats). */
    public List<Map<String, Object>> chats(User u) { return conversation.chats(u.username()); }

    /** The messages of one of the person's chats, oldest first. */
    public List<Map<String, Object>> history(User u, String sessionId) { return conversation.history(u.username(), sessionId); }

    /** The person who asked for a chat approval task, or null for other tasks. */
    @SuppressWarnings("unchecked")
    public static String requester(Map<String, Object> task) {
        if (!APPROVAL_STAGE.equals(task.get("stage")) || task.get("data") == null) return null;
        return String.valueOf(((Map<String, Object>) JsonLite.parse((String) task.get("data"))).get("requested_by"));
    }

    /** Called by the Task inbox once an approver decides a chat approval task; returns the run id when one started. */
    @SuppressWarnings("unchecked")
    public String decided(Map<String, Object> task, User approver, String outcome, String comment, String ip) {
        return conversation.decided(String.valueOf(task.get("id")), (Map<String, Object>) JsonLite.parse((String) task.get("data")),
                person(approver, ip), "approved".equals(outcome), comment);
    }

    private static Person person(User u, String ip) { return new Person(u.username(), u.role(), ip); }

    private static User user(Person p) { return new User(p.username(), p.username(), p.role(), p.username(), false); }

    // ---- ChatPlatform: the Command Center's services for the conversation module ----

    @Override @SuppressWarnings("unchecked")
    public List<ChatBot> agents(Person p) {
        List<ChatBot> out = new ArrayList<>();
        if (!ctx.can(user(p), "runs.start")) return out;
        for (Map<String, Object> b : ctx.db().query("SELECT path FROM bots WHERE production_version IS NOT NULL AND deleted_at IS NULL ORDER BY path")) {
            String path = (String) b.get("path");
            if (!path.endsWith(".flow.json")) continue;
            try {
                ctx.requirePathAccess(p.username(), p.role(), path, "run", "run agents");
                out.add(ChatBot.of(path, (Map<String, Object>) ctx.agentContent(path, "production").get("flow")));
            } catch (OoaException e) { /* no access, or an unreadable version: not offered */ }
        }
        return out;
    }

    @Override public boolean canViewRuns(Person p) { return ctx.can(user(p), "runs.view"); }

    @Override
    public String startRun(Person p, String path, Map<String, Object> inputs) { return startRun(p, path, inputs, "chat"); }

    /** Starts a run as the person on the chat runner or pool; source chat (the built-in engine) or onechat (the OneChat service). */
    public String startRun(Person p, String path, Map<String, Object> inputs, String source) {
        String target = setting("chat_runner").trim();
        String device = null, pool = null;
        if (!target.isEmpty() && (target.startsWith("pool_") || ctx.db().one("SELECT id FROM device_pools WHERE id = ?", target) != null)) pool = target;
        else if (!target.isEmpty()) device = target;
        else device = ctx.onlineRunner();
        if (device == null && pool == null) throw new Refused("no_runner", "no runner online");
        try {
            return (String) ctx.startRun(p.username(), p.role(), path, device, pool, inputs, source, p.ip(), 5, null, null, null).get("run_id");
        } catch (OoaException e) {
            // the reason as the platform gives it; the conversation module words the sentence around it in the person's language
            throw new Refused("refused", e.getMessage() + (e.suggestedFix() == null ? "" : " " + e.suggestedFix()));
        }
    }

    @Override
    public List<Map<String, Object>> recentRuns(Person p, int limit) {
        return ctx.db().query("SELECT id, bot_path, status, created FROM runs WHERE requested_by = ? ORDER BY created DESC LIMIT ?", p.username(), limit).stream()
                .map(r -> Map.<String, Object>of("run_id", r.get("id"), "agent", r.get("bot_path"), "status", r.get("status"))).toList();
    }

    /** Phase 4.12: the person's latest failed runs, newest first, with the error code of each (for "my failed runs"). */
    @Override
    public List<Map<String, Object>> failedRuns(Person p, int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : ctx.db().query("SELECT id, bot_path, error, finished FROM runs WHERE requested_by = ? AND status = ? ORDER BY created DESC LIMIT ?", p.username(), "failed", limit)) {
            String code = null;
            try { if (r.get("error") instanceof String s && JsonLite.parse(s) instanceof Map<?, ?> e && e.get("code") != null) code = String.valueOf(e.get("code")); }
            catch (RuntimeException ignored) { /* an unreadable error: no code */ }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("run_id", r.get("id"));
            row.put("agent", r.get("bot_path"));
            row.put("code", code);
            row.put("finished", r.get("finished") == null ? null : String.valueOf(r.get("finished")));
            out.add(row);
        }
        return out;
    }

    /** An approval task in the Task inbox for the chat_approvers (default role:admin); never decided by the person who asked. */
    @Override
    public String requestApproval(Person p, ApprovalRequest r) { return requestApproval(p, r, "chat"); }

    /** As above, for the engine that asked: chat (built in) or onechat (the OneChat service, which hears the decision as an event). */
    public String requestApproval(Person p, ApprovalRequest r, String source) {
        String taskId = id("task");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("source", source);
        data.put("agent", r.agent());
        data.put("inputs", r.inputs());
        data.put("requested_by", p.username());
        data.put("session_id", r.sessionId());
        data.put("confirmation", r.confirmationId());
        data.put("input_hash", r.inputHash());
        String approvers = setting("chat_approvers").trim();
        ctx.db().update("INSERT INTO human_tasks (id, workflow_run_id, stage, kind, title, description, data, assignee, status, created) VALUES (?,?,?,?,?,?,?,?,?,?)",
                taskId, null, APPROVAL_STAGE, "approval", "Approve " + r.agentName() + " for " + p.username(),
                p.username() + " asked One Chat: " + r.summary() + " It runs as " + p.username() + " once you approve.",
                JsonLite.write(data), approvers.isEmpty() ? "role:admin" : approvers, "open", now());
        return taskId;
    }

    @Override
    public void notify(String username, String title, String message, Map<String, Object> data) {
        ctx.db().update("INSERT INTO human_tasks (id, workflow_run_id, stage, kind, title, description, data, assignee, status, created) VALUES (?,?,?,?,?,?,?,?,?,?)",
                id("task"), null, APPROVAL_STAGE, "notification", title, message, JsonLite.write(data), "user:" + username, "open", now());
    }

    @Override
    public Person person(String username) {
        Map<String, Object> u = ctx.db().one("SELECT role FROM users WHERE username = ?", username);
        return u == null ? null : new Person(username, (String) u.get("role"), null);
    }

    @Override public String setting(String name) { Object v = ctx.setting(name); return v == null ? "" : String.valueOf(v); }

    /**
     * A model call with the person's AI assistants settings for One Chat: their model (or the company's), creativity,
     * the longest answer, and the company's, the skills' and their own instructions added to the system message.
     */
    @Override
    public Map<String, Object> callModel(Person p, String connection, List<Map<String, Object>> messages, List<Map<String, Object>> tools, String purpose) {
        AssistantSettings.Effective e = settings.effective(user(p), "chat");
        settings.checkAllowance(user(p), "chat");
        List<Map<String, Object>> sent = remembering(p, e.memory(), messages);
        return model.call(user(p), e.connection().isBlank() ? connection : e.connection(), withInstructions(sent, e.instructions()), tools, purpose,
                e.temperature(), e.maxTokens(), e.maskPii(), e.timeoutSeconds(), "One Chat");
    }

    /**
     * The messages as the memory setting allows (S4): off keeps only the instructions and the current message; chat
     * (the default) keeps this chat; across also gives the model the notes the person asked it to remember.
     */
    List<Map<String, Object>> remembering(Person p, String memory, List<Map<String, Object>> messages) {
        if (memory.equals("off") && messages.size() > 2) {
            List<Map<String, Object>> out = new ArrayList<>();
            if ("system".equals(messages.get(0).get("role"))) out.add(messages.get(0));
            out.add(messages.get(messages.size() - 1));
            return out;
        }
        if (memory.equals("across")) {
            List<Map<String, Object>> notes = settings.notes(p.username());
            if (!notes.isEmpty()) {
                StringBuilder b = new StringBuilder("What the person asked you to remember (use it when it helps):");
                for (Map<String, Object> n : notes) b.append("\n- ").append(n.get("note"));
                return withInstructions(messages, b.toString());
            }
        }
        return messages;
    }

    // ---- S4: memory, how long chats are kept, and the person's chats ----

    @Override public String memoryMode(Person p) { return settings.effective(user(p), "chat").memory(); }

    @Override public void remember(Person p, String note) {
        try { settings.remember(user(p), note, p.ip()); }
        catch (OoaException e) { throw new Refused("refused", e.getMessage() + (e.suggestedFix() == null ? "" : " " + e.suggestedFix())); }
    }

    @Override public java.time.Duration keepChats() { return settings.keepChats(); }

    @Override @SuppressWarnings("unchecked")
    public List<Map<String, Object>> storedChats(String username) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : ctx.db().query("SELECT data FROM chat_sessions WHERE username = ? ORDER BY updated DESC LIMIT ?", username, 20))
            try { out.add((Map<String, Object>) JsonLite.parse((String) r.get("data"))); } catch (RuntimeException ignored) { /* an unreadable chat: left out */ }
        return out;
    }

    /** The messages with the instructions added to the first system message (or a system message put first). */
    static List<Map<String, Object>> withInstructions(List<Map<String, Object>> messages, String instructions) {
        if (instructions == null || instructions.isBlank()) return messages;
        List<Map<String, Object>> out = new ArrayList<>(messages);
        if (!out.isEmpty() && "system".equals(out.get(0).get("role"))) {
            Map<String, Object> first = new LinkedHashMap<>(out.get(0));
            first.put("content", first.get("content") + "\n\n" + instructions);
            out.set(0, first);
        } else out.add(0, Map.of("role", "system", "content", instructions));
        return out;
    }

    /** The tool rules for this person (Settings > AI assistants > One Chat > Tools and permissions, and their own "ask me first"). */
    @Override public String policy(Person p, String group) { return settings.policy(user(p), group); }

    /** The administration tools this person's permissions allow (the kernel's AdminTools), as One Chat tools (S3). */
    @Override @SuppressWarnings("unchecked")
    public List<Tool> adminTools(Person p) {
        List<Tool> out = new ArrayList<>();
        for (Map<String, Object> t : ctx.adminTools(user(p))) {
            List<String> examples = t.get("examples") instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of();
            List<Map<String, Object>> inputs = t.get("inputs") instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
            ChatBot bot = new ChatBot(Conversation.TOOL_PREFIX + t.get("id"), String.valueOf(t.get("name")), String.valueOf(t.get("description")),
                    String.valueOf(t.get("risk")), examples, List.of(), List.of(), inputs, Map.of());
            out.add(new Tool(bot, String.valueOf(t.get("group")), (String) t.get("undo"), (String) t.get("page")));
        }
        return out;
    }

    /** Uses an administration tool as the person, through the kernel, which checks the console permission and audits it. */
    @Override
    public Map<String, Object> runTool(Person p, String path, Map<String, Object> inputs) {
        if (!path.startsWith(Conversation.TOOL_PREFIX)) throw new Refused("refused", "Not an administration tool.");
        try { return ctx.runAdminTool(user(p), path.substring(Conversation.TOOL_PREFIX.length()), inputs, p.ip()); }
        catch (OoaException e) { throw new Refused("refused", e.getMessage() + (e.suggestedFix() == null ? "" : " " + e.suggestedFix())); }
    }

    /** The AI assistants settings (Settings > AI assistants, My account > AI assistants). */
    public AssistantSettings settings() { return settings; }

    @Override
    public void audit(Person p, String action, String objectType, String objectId, Map<String, Object> details) {
        ctx.audit(p.username(), action, objectType, objectId, details, "ok", p.ip());
    }

    @Override public String newId(String prefix) { return id(prefix); }

    @Override @SuppressWarnings("unchecked")
    public Map<String, Object> loadSession(String id) {
        Map<String, Object> r = ctx.db().one("SELECT data FROM chat_sessions WHERE id = ?", id);
        return r == null ? null : (Map<String, Object>) JsonLite.parse((String) r.get("data"));
    }

    @Override
    public void saveSession(String id, String username, Map<String, Object> data) {
        String json = JsonLite.write(data);
        if (ctx.db().update("UPDATE chat_sessions SET data = ?, updated = ? WHERE id = ? AND username = ?", json, now(), id, username) == 0)
            ctx.db().update("INSERT INTO chat_sessions (id, username, data, updated) VALUES (?,?,?,?)", id, username, json, now());
    }

    @Override public void deleteSessionsIdleSince(java.time.Instant cutoff) {
        ctx.db().update("DELETE FROM chat_sessions WHERE updated < ?", cutoff);
        ctx.db().update("DELETE FROM chat_runs WHERE created < ?", cutoff.minus(java.time.Duration.ofDays(7)));
    }

    @Override public void watchRun(String runId, String sessionId, String username) {
        ctx.db().update("INSERT INTO chat_runs (run_id, session_id, username, created, notified) VALUES (?,?,?,?,?)", runId, sessionId, username, now(), false);
    }

    /**
     * Tells each chat about its runs that have ended, whichever way they ended (the runner reported, the runner was lost,
     * stopped before it started, refused at dispatch). Called when a run finishes and on every clock tick; each run is
     * claimed first, so it is reported once even with several Command Center nodes.
     */
    @SuppressWarnings("unchecked")
    public void deliverRunUpdates() {
        for (Map<String, Object> r : ctx.db().query("SELECT c.run_id, c.session_id, c.username, r.bot_path, r.status, r.outputs, r.error FROM chat_runs c "
                + "JOIN runs r ON r.id = c.run_id WHERE c.notified = ? AND r.status IN ('success', 'failed', 'stopped')", false)) {
            if (ctx.db().update("UPDATE chat_runs SET notified = ? WHERE run_id = ? AND notified = ?", true, r.get("run_id"), false) == 0) continue; // another node has it
            try {
                conversation.runFinished((String) r.get("session_id"), (String) r.get("username"), (String) r.get("run_id"), agentName((String) r.get("bot_path")),
                        (String) r.get("status"), r.get("outputs") instanceof String o ? (Map<String, Object>) JsonLite.parse(o) : Map.of(),
                        r.get("error") instanceof String e ? (Map<String, Object>) JsonLite.parse(e) : null);
            } catch (RuntimeException e) {
                ctx.audit("system", "chat.run_update", "run", (String) r.get("run_id"), String.valueOf(e.getMessage()), "failed", null);
            }
        }
    }

    /** The agent's display name from its production version, else its file name. */
    @SuppressWarnings("unchecked")
    private String agentName(String path) {
        try { return ChatBot.of(path, (Map<String, Object>) ctx.agentContent(path, "production").get("flow")).name(); }
        catch (RuntimeException e) { return String.valueOf(path).replaceAll("^.*/", "").replaceAll("\\.flow\\.json$", ""); }
    }
}
