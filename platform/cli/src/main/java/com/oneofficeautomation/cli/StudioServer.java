package com.oneofficeautomation.cli;

import com.oneofficeautomation.packages.FirstPartyPackages;
import com.oneofficeautomation.runner.*;
import com.oneofficeautomation.sdk.OoaException;
import com.oneofficeautomation.sdk.PackageRegistry;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

/**
 * OOA Studio preview: a local developer workbench for building, validating and running bots against the
 * real Runner and packages. Binds to 127.0.0.1 only, rejects cross-site requests, and reads/writes bot files
 * only inside {workspace}/bots. The production Studio is the React app served by One CommandCenter.
 */
public final class StudioServer {
    private static final int MAX_BODY = 5 * 1024 * 1024;

    private final Workspace ws;
    private final Path workspace;
    private final PackageRegistry registry = FirstPartyPackages.registry();
    private final JsonCodec json = Ooa.codec();
    private final FlowSchemaValidator schema = Ooa.schemaValidator();
    private final int port;
    private final Drafts drafts;
    private final SaveGuard saves;
    private TriggerService triggers;
    private ControlRoomLink cr;
    private final Map<String, LiveRun> live = new java.util.concurrent.ConcurrentHashMap<>();
    /** Each agent's variable values from its last run here, for Run from here (by agent id; the 50 most recent agents). */
    private final Map<String, Runner.ValueTrail> trails = java.util.Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Runner.ValueTrail> e) { return size() > 50; }
    });

    /** A run started from Studio in the background, so the UI can follow it live and pause or stop it. */
    static final class LiveRun {
        final String id; final EventSink.ListSink sink = new EventSink.ListSink();
        final java.util.concurrent.atomic.AtomicBoolean cancel = new java.util.concurrent.atomic.AtomicBoolean();
        final java.util.concurrent.atomic.AtomicBoolean pause = new java.util.concurrent.atomic.AtomicBoolean();
        volatile RunResult result; volatile long finishedAt; final long startedAt = System.currentTimeMillis();
        volatile StudioDebugger debugger;
        volatile Path objectsFile;   // with record_objects: the captured objects of the elements the run found
        LiveRun(String id) { this.id = id; }
    }
    private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);

    /** Path prefix when Studio shares a port with Control Room ("/studio"), or "" when it runs on its own port. */
    private String base = "";
    /** Control Room on the same server (`ooa server`), used to connect Studio automatically; null when standalone. */
    private String sameServerControlRoom;
    /** The installation `ooa studio` runs from, when on its own (its lock file, StudioLock); null otherwise. */
    private Path installHome;
    /** The One CommandCenter address `ooa studio --url` offers in the Connect form; null for the usual choice. */
    private String offeredUrl;
    /** Ends this process after POST /api/close (a test replaces it). */
    Runnable exit = () -> System.exit(0);

    StudioServer(Path workspace, int port, Path examples) throws IOException {
        this.ws = new Workspace(workspace);
        this.workspace = ws.root;
        this.port = port;
        this.drafts = new Drafts(ws, json);
        saves = new SaveGuard(ws);
        ws.seedIfEmpty(examples);
    }

    /** AGENTS.md for coding agents (Phase 1.8): off until a start command allows it (ooa studio without --no-agents-md, ooa server). */
    private volatile boolean agentsMd;

    /**
     * Writes AGENTS.md and a short CLAUDE.md into the workspace where they are missing (never over a file that is there,
     * and nothing is removed later). {@code allowed}: the start command's choice. {@code commandCenter}: One
     * CommandCenter's studio_agents_md when it is known at start (ooa server, same process); null when Studio is on its
     * own and not signed in yet, so the answer of its last sign-in counts. Signing in later reads the setting again.
     */
    StudioServer agentsMd(boolean allowed, Boolean commandCenter) throws IOException {
        agentsMd = allowed;
        if (!allowed) return this;
        if (commandCenter != null) AgentsMd.remember(workspace, commandCenter);
        if (commandCenter != null ? commandCenter : AgentsMd.lastKnownOn(workspace)) AgentsMd.write(workspace);
        return this;
    }

    /** Studio in One CommandCenter's own server: the browser's sign-in there is used instead of asking again. */
    private void adoptSignIn(HttpExchange ex) {
        if (sameServerControlRoom == null || cr.connected()) return;
        String token = sessionCookie(ex);
        if (token != null) try { cr.adopt(sameServerControlRoom, token); afterSignIn(); } catch (OoaException ignored) { /* signed out, or a password change is pending */ }
    }

    /**
     * Drafts of unsaved changes and the earlier saves (see Drafts). GET drafts lists them and says how often Studio keeps
     * one: One CommandCenter's setting while signed in, asked each time Studio opens, else its last answer.
     */
    @SuppressWarnings("unchecked")
    private void drafts(HttpExchange ex, String method, String route) throws IOException {
        Map<String, String> q = query(ex);
        String path = q.getOrDefault("path", "");
        if (route.equals("drafts") && method.equals("GET")) {
            adoptSignIn(ex);
            if (cr.connected()) try {
                if (cr.call("GET", "auth/me", null, true).get("studio_draft_seconds") instanceof Number n) drafts.remember(n.intValue());
            } catch (OoaException unreachable) { /* its last answer counts */ }
            sendJson(ex, 200, Map.of("seconds", drafts.seconds(), "drafts", drafts.list()));
        } else if (route.equals("drafts/item") && method.equals("GET")) {
            sendJson(ex, 200, drafts.get(path));
        } else if (route.equals("drafts/item") && method.equals("PUT")) {
            sendJson(ex, 200, putDraft(path, body(ex)));
        } else if (route.equals("drafts/item") && method.equals("DELETE")) {
            drafts.discard(path);
            sendJson(ex, 200, Map.of("discarded", path));
        } else if (route.equals("drafts/set-aside") && method.equals("POST")) {
            drafts.setAside(path);
            sendJson(ex, 200, Map.of("path", path));
        } else if (route.equals("history") && method.equals("GET")) {
            sendJson(ex, 200, q.containsKey("id") ? drafts.saved(path, q.get("id")) : Map.of("saves", drafts.history(path), "keep", Drafts.KEEP));
        } else send(ex, 405, "text/plain", "Method not allowed");
    }

    /** Just signed in to One CommandCenter: its studio_agents_md (GET auth/me) is kept, and when on the files are written. */
    private void afterSignIn() {
        if (!agentsMd || cr == null || !cr.connected()) return;
        try {
            if (!(cr.call("GET", "auth/me", null, true).get("studio_agents_md") instanceof Boolean on)) return;   // an older One CommandCenter
            AgentsMd.remember(workspace, on);
            if (on) AgentsMd.write(workspace);
        } catch (OoaException | IOException e) { /* a help for coding assistants, never a reason for a sign-in to fail */ }
    }

    private Map<String, Object> putDraft(String path, Object body) throws IOException {
        return body instanceof Map<?, ?> m ? drafts.put(path, m.get("content"), m.get("base")) : drafts.put(path, null, null);
    }

    /** Studio on its own from an installation: tells whether the runner holds an update until Studio is closed. */
    StudioServer installedAt(Path home) { this.installHome = home; return this; }

    /** The One CommandCenter address offered in the Connect form (ooa studio --url); never a password. */
    StudioServer offerUrl(String url) { this.offeredUrl = ControlRoomLink.checkedUrl(url); return this; }

    void start() throws IOException {
        HttpServer server;
        try { server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0); }
        catch (java.net.BindException e) {
            throw new OoaException("STUDIO.PORT_IN_USE", "Port " + port + " is already in use; another OneAgentStudio may still be running",
                    "Stop the other OneAgentStudio (Ctrl+C in its window), or start this one with --port " + (port + 1) + ".");
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
        startServices();
        System.out.println("ONEOFFICEAUTOMATION OneAgentStudio (preview) is running.");
        System.out.println("  Open:      http://localhost:" + port);
        System.out.println("  Workspace: " + workspace);
        System.out.println("  Press Ctrl+C to stop.");
    }

    /**
     * Prepares Studio to be served by Control Room's server under a prefix such as /studio (see `ooa server`). Studio still
     * answers only browsers on this machine, because it reads and writes the developer's private workspace.
     */
    com.sun.net.httpserver.HttpHandler mountedAt(String prefix, String controlRoomUrl) {
        this.base = prefix;
        this.sameServerControlRoom = controlRoomUrl;
        startServices();
        return this::handle;
    }

    Path workspaceRoot() { return workspace; }

    private void startServices() {
        FirstPartyPackages.warmUp();   // e.g. PDF's font list, so the first PDF step run here does not wait for it
        cr = new ControlRoomLink(ws);
        if (offeredUrl != null) cr.offer(offeredUrl);
        triggers = new TriggerService(ws, (botPath, inputs) -> runFile(botPath, inputs));
        triggers.start();
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            if (!ex.getRemoteAddress().getAddress().isLoopbackAddress()) { send(ex, 403, "text/plain", "OneAgentStudio is only available on this computer"); return; }
            String host = Optional.ofNullable(ex.getRequestHeaders().getFirst("Host")).orElse("");
            if (!host.startsWith("localhost:") && !host.startsWith("127.0.0.1:")) { send(ex, 403, "text/plain", "Forbidden host"); return; }
            String origin = ex.getRequestHeaders().getFirst("Origin");
            if (origin != null && !origin.equals("http://localhost:" + port) && !origin.equals("http://127.0.0.1:" + port)) {
                send(ex, 403, "text/plain", "Cross-site request refused"); return;
            }
            String path = ex.getRequestURI().getPath();
            if (!base.isEmpty()) {
                if (path.equals(base)) { ex.getResponseHeaders().set("Location", base + "/"); send(ex, 302, "text/plain", "Moved"); return; }
                if (!path.startsWith(base + "/")) { send(ex, 404, "text/plain", "Not found"); return; }
                path = path.substring(base.length());
            }
            String method = "HEAD".equals(ex.getRequestMethod()) ? "GET" : ex.getRequestMethod();   // HEAD is answered like GET, without the body
            if (path.startsWith("/api/")) api(ex, method, path.substring(5));
            else asset(ex, path);
        } catch (OoaException e) {
            int status = switch (e.code()) {
                case "CR.LOCKED", "CR.NOT_CHECKED_OUT", "CR.DUPLICATE_ID", "CR.CONFLICT" -> 409;
                case "CR.FORBIDDEN", "TRIGGER.FORBIDDEN" -> 403;
                case "CR.NOT_FOUND", "STUDIO.NOT_FOUND", "CONNECTOR.NOT_FOUND" -> 404;
                case "CONNECTOR.EXISTS", "STUDIO.SNIPPET_EXISTS" -> 409;
                default -> 400;
            };
            sendJson(ex, status, Map.of("error", e.toMap()));
        } catch (RuntimeException e) {
            sendJson(ex, 500, Map.of("error", new OoaException("STUDIO.INTERNAL", String.valueOf(e), "Try again; if it keeps happening, report it with Studio's log.").toMap()));
        } finally {
            ex.close();
        }
    }

    /**
     * Studio's page and files (platform/ui, built into /studio-next/), at the root. The preview's old address /next/
     * goes there. A build made without Node.js has no page, and says how to build one.
     */
    private void asset(HttpExchange ex, String path) throws IOException {
        if (path.equals("/next") || path.startsWith("/next/")) { ex.getResponseHeaders().set("Location", base + "/"); send(ex, 302, "text/plain", "Moved"); return; }
        if ((path.equals("/") || path.equals("/index.html")) && StudioServer.class.getResource("/studio-next/index.html") == null) {
            send(ex, 503, "text/plain; charset=utf-8", "OneAgentStudio's page was not built into this copy. Build it with Node.js 22 installed: gradlew :cli:installDist");
            return;
        }
        nextAsset(ex, path.substring(1));
    }

    /** Files of the new Studio (platform/ui, built by :cli:uiBuild into /studio-next/), served at the root. */
    private static final java.util.regex.Pattern NEXT_FILE = java.util.regex.Pattern.compile("^(index\\.html|assets/[A-Za-z0-9._-]+\\.(js|css|svg|woff2|png))$");
    private static final java.security.SecureRandom NONCES = new java.security.SecureRandom();

    private void nextAsset(HttpExchange ex, String file) throws IOException {
        String name = file.isEmpty() ? "index.html" : file;
        if (!NEXT_FILE.matcher(name).matches()) { send(ex, 404, "text/plain", "Not found"); return; }
        try (InputStream in = StudioServer.class.getResourceAsStream("/studio-next/" + name)) {
            if (in == null) { send(ex, 404, "text/plain", "Not found"); return; }
            if (name.equals("index.html")) {
                // a fresh nonce per page: the one style element the dialogs add (to stop the page scrolling behind them)
                // carries it, so the policy still refuses every other inline style
                byte[] r = new byte[16];
                NONCES.nextBytes(r);
                String nonce = Base64.getEncoder().encodeToString(r);
                byte[] page = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("__CSP_NONCE__", nonce).getBytes(StandardCharsets.UTF_8);
                // data: images: the pictures Capture and Record keep of each element (an image never runs script)
                sendBytes(ex, 200, "text/html; charset=utf-8", page,
                        "default-src 'self'; img-src 'self' data:; style-src 'self' 'nonce-" + nonce + "'; script-src 'self'; frame-ancestors 'none'");
                return;
            }
            String type = name.endsWith(".js") ? "text/javascript; charset=utf-8" : name.endsWith(".css") ? "text/css; charset=utf-8"
                    : name.endsWith(".svg") ? "image/svg+xml" : name.endsWith(".woff2") ? "font/woff2" : name.endsWith(".png") ? "image/png" : "text/html; charset=utf-8";
            sendBytes(ex, 200, type, in.readAllBytes());
        }
    }

    @SuppressWarnings("unchecked")
    private void api(HttpExchange ex, String method, String route) throws IOException {
        if (method.equals("GET") && route.equals("info")) {
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("product", "ONEOFFICEAUTOMATION OneAgentStudio");
            info.put("edition", "preview");
            info.put("workspace", workspace.toString());
            info.put("controlRoom", sameServerControlRoom == null ? null : "/");
            if (StudioLock.updateWaiting(installHome)) info.put("update_waiting", true);
            sendJson(ex, 200, info);
        } else if (route.equals("close")) {
            // Update now (S1, item 6): Studio on its own closes so the runner's waiting update can go in. Only a POST
            // from Studio's own page (handle() refuses other sites and other computers); Studio never closes by itself.
            if (!method.equals("POST")) throw new OoaException("STUDIO.METHOD", "Closing needs a POST", "Use Update now in OneAgentStudio.");
            if (!base.isEmpty()) throw new OoaException("STUDIO.NOT_ALONE", "OneAgentStudio is part of One CommandCenter here and does not close on its own", "Stop ONEOFFICEAUTOMATION from its window instead.");
            sendJson(ex, 200, Map.of("closing", true));
            Thread.ofVirtual().start(() -> { try { Thread.sleep(500); } catch (InterruptedException ignored) { } exit.run(); });
        } else if (method.equals("GET") && route.equals("blueprints")) {
            // agents to start from (Create > Start from), shared by both Studios
            try (InputStream in = StudioServer.class.getResourceAsStream("/studio/blueprints.json")) {
                sendJson(ex, 200, Map.of("blueprints", in == null ? List.of() : json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8))));
            }
        } else if (method.equals("GET") && route.equals("whats-new")) {
            // Help > What's new (Phase 1.9): what changed in this release, bundled with Studio like the blueprints
            try (InputStream in = StudioServer.class.getResourceAsStream("/studio/whats-new.json")) {
                sendJson(ex, 200, Map.of("entries", in == null ? List.of() : json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8))));
            }
        } else if (method.equals("GET") && route.equals("packages")) {
            sendJson(ex, 200, Map.of("packages", registry.allManifests()));
        } else if (method.equals("GET") && route.equals("tree")) {
            sendJson(ex, 200, Map.of("workspace", workspace.toString(), "tree", ws.tree()));
        } else if (method.equals("GET") && route.equals("agents")) {
            // every agent in the workspace with its id and variables, for Run Agent's agent choice and variable mapping
            List<Object> agents = new ArrayList<>();
            try (Stream<Path> s = Files.walk(workspace)) {
                for (Path p : s.filter(f -> f.toString().endsWith(Workspace.BOT_SUFFIX))
                        .filter(f -> !workspace.relativize(f).toString().startsWith(".")).sorted().toList()) {
                    try {
                        Map<String, Object> f = (Map<String, Object>) json.parse(Files.readString(p));
                        Map<String, Object> a = new LinkedHashMap<>();
                        a.put("path", workspace.relativize(p).toString().replace('\\', '/'));
                        a.put("id", f.getOrDefault("id", ""));
                        a.put("name", f.getOrDefault("name", ""));
                        a.put("variables", f.getOrDefault("variables", List.of()));
                        // the agents it runs (Run agent steps), for the "Run by" note in Studio
                        Set<Object> runs = new LinkedHashSet<>();
                        if (f.get("steps") instanceof List<?>)
                            for (Map<String, Object> st : Steps.walkFlow(f))
                                if ("core/run_bot".equals(st.get("action")) && st.get("args") instanceof Map<?, ?> args && args.get("automation") instanceof String id && !id.isBlank()) runs.add(id);
                        a.put("runs", new ArrayList<>(runs));
                        agents.add(a);
                    } catch (RuntimeException | IOException ignored) { /* not a readable agent */ }
                }
            }
            sendJson(ex, 200, Map.of("agents", agents));
        } else if (route.equals("bot")) {
            String rel = query(ex).getOrDefault("path", "");
            if (!rel.endsWith(Workspace.BOT_SUFFIX)) throw new OoaException("STUDIO.NOT_A_BOT", "Not an agent file: " + rel, "Agents end with .flow.json.");
            Path p = ws.resolve(rel);
            if (method.equals("GET")) {
                if (!Files.isRegularFile(p)) throw new OoaException("STUDIO.NOT_FOUND", "Agent not found: " + rel, "Reload the workspace (F5); it may have been renamed, moved or deleted.");
                {
                    byte[] file = Files.readAllBytes(p);   // read once, so the hash is of the very flow sent
                    sendJson(ex, 200, Map.of("path", rel, "flow", json.parse(new String(file, java.nio.charset.StandardCharsets.UTF_8)), "hash", Drafts.hash(file)));
                }
            } else if (method.equals("PUT")) {
                if (!Files.isDirectory(p.getParent())) throw new OoaException("STUDIO.NOT_FOUND", "Folder not found for " + rel, "Choose a folder that exists; reload the workspace if it was renamed or moved.");
                if (cr.isClone(rel)) throw new OoaException("STUDIO.CLONE_READ_ONLY", rel + " is a clone, which is read-only",
                        "Check it out on the Public tab to change it, or use Copy to Private for a copy of your own.");
                Map<String, Object> flow = (Map<String, Object>) body(ex);
                String text = json.write(flow, true);
                String hash = saves.save(rel, query(ex).get("base"), text, () -> {
                    drafts.beforeSave(rel, text);
                    Path tmp = p.resolveSibling("." + p.getFileName() + ".tmp");
                    Files.writeString(tmp, text);
                    Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
                });
                List<Map<String, Object>> problems = new ArrayList<>(validator().validate(flow));
                problems.addAll(repositoryProblems(flow));
                sendJson(ex, 200, Map.of("saved", rel, "problems", problems, "hash", hash));
            } else send(ex, 405, "text/plain", "Method not allowed");
        } else if (method.equals("POST") && route.equals("files/upload")) {
            // Raw bytes, so uploads are not limited by the JSON body size: POST files/upload?parent=<folder>&name=<file name>
            Map<String, String> q = query(ex);
            byte[] data = ex.getRequestBody().readNBytes(MAX_UPLOAD + 1);
            if (data.length > MAX_UPLOAD) throw new OoaException("STUDIO.TOO_LARGE", "Uploads are limited to " + (MAX_UPLOAD / 1024 / 1024) + " MB per file", "Upload a smaller file, or put large files in a share the runner reads.");
            sendJson(ex, 200, Map.of("path", ws.upload(q.getOrDefault("parent", ""), q.getOrDefault("name", ""), data)));
        } else if (method.equals("GET") && route.equals("files/download")) {
            download(ex, query(ex).getOrDefault("path", ""));
        } else if (method.equals("POST") && route.equals("files/hashes")) {
            // the open items' files as they are now, so the page sees what changed outside it
            sendJson(ex, 200, Map.of("hashes", saves.hashes(body(ex) instanceof Map<?, ?> m && m.get("paths") instanceof List<?> l ? l : List.of())));
        } else if (method.equals("POST") && route.startsWith("files/")) {
            Map<String, Object> b = (Map<String, Object>) body(ex);
            String path = String.valueOf(b.getOrDefault("path", ""));
            String result = switch (route.substring(6)) {
                case "copy" -> giveCopyItsOwnId(ws.copy(path, String.valueOf(b.getOrDefault("to", ""))));
                case "duplicate" -> giveCopyItsOwnId(ws.duplicate(path));
                case "reveal" -> reveal(path);
                case "folder" -> ws.createFolder(String.valueOf(b.getOrDefault("parent", "")), String.valueOf(b.get("name")));
                case "bot" -> ws.createBot(String.valueOf(b.getOrDefault("parent", "")), String.valueOf(b.get("name")),
                        String.valueOf(b.getOrDefault("kind", "TaskBot")), v -> json.write(v, true));
                case "item" -> ws.createItem(String.valueOf(b.getOrDefault("parent", "")), String.valueOf(b.get("name")), String.valueOf(b.get("type")), v -> json.write(v, true));
                case "rename" -> triggers.unwatched(path, () -> ws.rename(path, String.valueOf(b.get("name"))));
                case "move" -> triggers.unwatched(path, () -> ws.move(path, String.valueOf(b.getOrDefault("to", ""))));
                case "delete" -> triggers.unwatched(path, () -> ws.delete(path));
                default -> throw new OoaException("STUDIO.UNKNOWN", "Unknown file operation " + route, "Update the Studio page (reload it); it is older than the server.");
            };
            if (route.equals("files/rename") || route.equals("files/move")) { drafts.moved(path, result); triggers.moved(path, result); }
            if (route.equals("files/delete")) drafts.deleted(path, result);
            sendJson(ex, 200, Map.of("path", result));
        } else if (method.equals("GET") && route.equals("objects/catalogue")) {
            sendJson(ex, 200, Map.of("repositories", objectCatalogue()));
        } else if (method.equals("POST") && route.equals("objects/add")) {
            sendJson(ex, 200, addToRepository((Map<String, Object>) body(ex)));
        } else if (route.equals("item")) {
            String rel = query(ex).getOrDefault("path", "");
            if (method.equals("GET")) {
                Path p = ws.resolve(rel);
                {
                    String hash = Files.isRegularFile(p) ? Drafts.hash(Files.readAllBytes(p)) : "";   // before the text: a change in between shows as one
                    sendJson(ex, 200, Map.of("path", rel, "type", ws.typeOf(p), "text", ws.readItem(rel), "hash", hash));
                }
            } else if (method.equals("PUT")) {
                Object b = body(ex);
                String text = b instanceof Map<?, ?> m && m.get("text") instanceof String t ? t : null;
                String hash = saves.save(rel, query(ex).get("base"), text, () -> {
                    if (text != null && Workspace.editable(ws.resolve(rel).getFileName().toString())) drafts.beforeSave(rel, text);
                    ws.writeItem(rel, text, json::parse);
                });
                sendJson(ex, 200, Map.of("saved", rel, "hash", hash));
            } else send(ex, 405, "text/plain", "Method not allowed");
        } else if (route.equals("drafts") || route.startsWith("drafts/") || route.equals("history")) {
            drafts(ex, method, route);
        } else if (route.equals("model-connections") && method.equals("GET")) {
            // Model connections (model-connections.json); "connections" are the saved connector connections below
            Path f = ws.root.resolve("model-connections.json");
            sendJson(ex, 200, Files.isRegularFile(f) ? json.parse(Files.readString(f)) : Map.of("default", "", "connections", List.of()));
        } else if (route.equals("model-connections") && method.equals("PUT")) {
            sendJson(ex, 200, saveConnections(body(ex)));
        } else if (route.equals("connectors") || route.startsWith("connectors/")) {
            connectors(ex, method, route.substring("connectors".length()));
        } else if (method.equals("POST") && route.equals("assistant/build")) {
            sendJson(ex, 200, assistantBuild((Map<String, Object>) body(ex)));
        } else if (method.equals("GET") && route.equals("assistant/info")) {
            sendJson(ex, 200, assistantInfo());
        } else if (method.equals("POST") && route.equals("assistant/feedback")) {
            sendJson(ex, 200, assistantFeedback((Map<String, Object>) body(ex)));
        } else if (method.equals("GET") && route.equals("assistant/describe-change")) {
            sendJson(ex, 200, describeChangeInfo());
        } else if (method.equals("POST") && route.equals("assistant/describe-change")) {
            sendJson(ex, 200, describeChange((Map<String, Object>) body(ex)));
        } else if (method.equals("POST") && route.equals("ai/feedback")) {
            sendJson(ex, 200, aiFeedback((Map<String, Object>) body(ex)));
        } else if (method.equals("GET") && route.equals("deps")) {
            sendJson(ex, 200, dependencies(query(ex).getOrDefault("path", "")));
        } else if (route.equals("snippets")) {
            // Phase 2.10: the workspace's snippets (.ooa/snippets) and Studio's own
            if (method.equals("GET")) sendJson(ex, 200, Snippets.list(ws.root, json));
            else if (method.equals("PUT")) sendJson(ex, 200, Snippets.save(ws.root, json, (Map<String, Object>) body(ex)));
            else if (method.equals("DELETE")) sendJson(ex, 200, Snippets.delete(ws.root, query(ex).get("name")));
            else send(ex, 405, "text/plain", "Method not allowed");
        } else if (method.equals("POST") && route.equals("refactor/rename-io")) {
            // Phase 2.11: an input or output renamed; the Run agent steps of its callers here are listed, then changed when ticked
            sendJson(ex, 200, RenameIo.run(ws, json, cr, (Map<String, Object>) body(ex)));
        } else if (method.equals("POST") && route.equals("condition/test")) {
            sendJson(ex, 200, testCondition((Map<String, Object>) body(ex)));
        } else if (method.equals("POST") && route.equals("formula/preview")) {
            // Calculate and Set Yes/No (16 Nov 2026): a formula's result with the agent's variable values (their defaults),
            // so the person sees what it gives while typing it; nothing runs but the sandboxed expression language
            Map<String, Object> b = (Map<String, Object>) body(ex);
            String expr = String.valueOf(b.getOrDefault("expr", "")).strip();
            Map<String, Object> vals = b.get("variables") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            Map<String, Object> out = new LinkedHashMap<>();
            List<String> missing = new ArrayList<>();
            try {
                for (String ref : com.oneofficeautomation.runner.expr.Expressions.references(Map.of("expr", expr))) {
                    String root = ref.split("[.\\[]", 2)[0];
                    if (vals.get(root) == null && !missing.contains(root)) missing.add(root);
                }
                if (missing.isEmpty()) {
                    Object v = com.oneofficeautomation.runner.expr.Expressions.evaluate(expr, vals::get);
                    if (v instanceof java.math.BigDecimal n) v = com.oneofficeautomation.runner.expr.Functions.plain(n);   // 44.25, not 44.250
                    out.put("value", com.oneofficeautomation.runner.Values.toJsonable(v));
                    out.put("text", com.oneofficeautomation.runner.Values.text(v));
                    out.put("type", com.oneofficeautomation.runner.Values.typeName(v));
                }
            } catch (OoaException e) {
                out.put("error", Map.of("code", e.code(), "message", e.getMessage()));
            }
            out.put("missing", missing);
            sendJson(ex, 200, out);
        } else if (method.equals("POST") && route.equals("validate")) {
            Map<String, Object> checked = (Map<String, Object>) body(ex);
            List<Object> problems = new ArrayList<>(validator().validate(checked));
            problems.addAll(onThisComputer(checked));
            sendJson(ex, 200, Map.of("problems", problems));
        } else if (method.equals("POST") && route.equals("run")) {
            Map<String, Object> req = (Map<String, Object>) body(ex);
            EventSink.ListSink sink = new EventSink.ListSink();
            Runner runner = runner(sink);
            Map<String, Object> inputs = req.get("inputs") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            RunResult r = runner.run((Map<String, Object>) req.get("flow"), inputs, new Runner.RunOptions().maxRunSeconds(300));
            sendJson(ex, 200, Map.of("result", r.toMap(), "events", sink.events().stream().map(RunEvent::toMap).toList()));
        } else if (route.startsWith("cr/")) {
            String r = route.substring(3);
            Map<String, String> q = query(ex);
            if (method.equals("GET") && r.equals("status")) {
                // Same server as Control Room: reuse the browser's Control Room sign-in instead of asking again.
                adoptSignIn(ex);
                Map<String, Object> st = new LinkedHashMap<>(cr.status());
                st.put("sameServer", sameServerControlRoom != null);
                sendJson(ex, 200, st);
            }
            else if (method.equals("POST") && r.equals("connect")) {
                Map<String, Object> b = (Map<String, Object>) body(ex);
                Map<String, Object> st = cr.connect((String) b.get("url"), (String) b.get("username"), (String) b.get("password"), (String) b.get("code"), Boolean.TRUE.equals(b.get("accepted")));
                afterSignIn();
                sendJson(ex, 200, st);
            }
            else if (method.equals("POST") && r.equals("disconnect")) { cr.disconnect(); sendJson(ex, 200, cr.status()); }
            else if (method.equals("POST") && r.equals("analyze")) {
                // Phase 2.8 code analysis for the Problems tab: signed in, the folder's policy in One CommandCenter;
                // otherwise the built-in rules as they come, here, and the answer says so (signed_in false)
                Map<String, Object> b = (Map<String, Object>) body(ex);
                if (!(b.get("flow") instanceof Map<?, ?> f)) throw new OoaException("STUDIO.BAD_INPUT", "Send the agent to analyse as flow", "Send {flow, path}.");
                Map<String, Object> out = new LinkedHashMap<>(cr.connected() ? cr.analyze(b.get("path") instanceof String p ? p : null, (Map<String, Object>) f)
                        : com.oneofficeautomation.modules.governance.CodeAnalysis.analyzeWithDefaults((Map<String, Object>) f));
                out.put("signed_in", cr.connected());
                sendJson(ex, 200, out);
            }
            else if (method.equals("GET") && r.equals("repo")) { Map<String, Object> out = new LinkedHashMap<>(cr.repo(q.get("q"))); out.put("mapping", cr.mapping()); sendJson(ex, 200, out); }
            else if (method.equals("GET") && r.equals("folders")) sendJson(ex, 200, cr.folders());
            else if (method.equals("GET") && r.equals("outside-tools")) sendJson(ex, 200, cr.outsideTools());
            else if (method.equals("GET") && r.equals("versions")) sendJson(ex, 200, cr.versions(q.get("path")));
            // Phase 2.9: one version's file, read only, for comparing versions step by step
            else if (method.equals("GET") && r.equals("version")) sendJson(ex, 200, cr.version(q.get("path"), q.get("version")));
            else if (method.equals("POST") && r.equals("checkout")) { Map<String, Object> b = (Map<String, Object>) body(ex); sendJson(ex, 200, cr.checkout((String) b.get("path"), b.get("version"), json)); }
            else if (method.equals("POST") && r.equals("checkin")) { Map<String, Object> b = (Map<String, Object>) body(ex); sendJson(ex, 200, cr.checkin((String) b.get("local"), (String) b.get("path"), (String) b.get("comment"), Boolean.TRUE.equals(b.get("production")), b.get("replaces") instanceof Number n ? n.intValue() : null, json)); }
            else if (method.equals("GET") && r.equals("states")) sendJson(ex, 200, cr.states(json));
            // a step's Credential field: the vault credentials the person may use (names only, never values)
            else if (method.equals("GET") && r.equals("credentials")) sendJson(ex, 200, Map.of("connected", cr.connected(), "credentials", cr.connected() ? cr.credentials() : List.of()));
            else if (method.equals("GET") && r.equals("files")) sendJson(ex, 200, Map.of("files", cr.repoFiles()));
            else if (method.equals("POST") && r.equals("clone")) sendJson(ex, 200, cr.cloneBot((String) ((Map<String, Object>) body(ex)).get("path"), json));
            else if (method.equals("POST") && r.equals("copy")) { Map<String, Object> b = (Map<String, Object>) body(ex); sendJson(ex, 200, cr.copyToPrivate((String) b.get("path"), (String) b.get("to"), json)); }
            else if (method.equals("POST") && r.equals("revert")) {
                // the copy as it was stays under Earlier saves; unsaved changes to it are thrown away with the rest
                String local = (String) ((Map<String, Object>) body(ex)).get("local");
                drafts.beforeSave(local, "");
                Map<String, Object> done = cr.revert(local, json);
                drafts.discard(local);
                sendJson(ex, 200, done);
            }
            else if (method.equals("POST") && r.equals("undo-checkout")) { cr.undoCheckout((String) ((Map<String, Object>) body(ex)).get("path")); sendJson(ex, 200, Map.of("ok", true)); }
            else send(ex, 404, "text/plain", "Unknown API route");
        } else if (method.equals("POST") && route.equals("runs")) {
            Map<String, Object> req = (Map<String, Object>) body(ex);
            Map<String, Object> flow = (Map<String, Object>) req.get("flow");
            Map<String, Object> inputs = (Map<String, Object>) req.getOrDefault("inputs", Map.of());
            List<Map<String, Object>> problems = validator().validate(flow);
            if (!problems.isEmpty()) { sendJson(ex, 400, Map.of("error", Map.of("code", "FLOW.INVALID", "message", problems.size() + " problem(s): fix them before running"), "problems", problems)); return; }
            live.values().removeIf(r -> r.finishedAt > 0 && System.currentTimeMillis() - r.finishedAt > 600_000);
            if (live.values().stream().filter(r -> r.result == null).count() >= 4) throw new OoaException("STUDIO.TOO_MANY_RUNS", "Four runs are already in progress", "Wait for a run to finish or stop one.");
            String id = "run_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            LiveRun lr = new LiveRun(id);
            Runner.RunOptions opts = new Runner.RunOptions().runId(id).cancel(lr.cancel).pause(lr.pause).maxRunSeconds(3600);
            if (Boolean.TRUE.equals(req.get("debug"))) {
                // step ids, or {step, enabled, condition, hitCount, log} (Phase 2.5)
                List<Object> bps = new ArrayList<>();
                if (req.get("breakpoints") instanceof List<?> l) bps.addAll(l);
                lr.debugger = new StudioDebugger(bps, Boolean.TRUE.equals(req.get("stopAtStart")), lr.cancel);
                // the step menu's "Run to here" (Phase 1.6): a one-time breakpoint on that step
                if (req.get("run_to") instanceof String to) lr.debugger.runTo(to);
                // Debug settings (Phase 2.7), for debug runs only: slow step, outlined UI targets, break on failure
                lr.debugger.breakOnFailure(Boolean.TRUE.equals(req.get("break_on_failure")));
                if (req.get("step_delay_ms") instanceof Number n) opts.stepDelayMs(n.longValue());
                opts.highlightTargets(Boolean.TRUE.equals(req.get("highlight_targets")));
                opts.debugger(lr.debugger).maxRunSeconds(86400);
            }
            // Step menu: "Run this step only" (only_step) and "Run from here" (start_at); see Runner.RunOptions.
            if (req.get("only_step") instanceof String only && !only.isBlank()) opts.onlyStep(only);
            else if (req.get("start_at") instanceof String from && !from.isBlank()) opts.startAt(from);
            // ...with the values the agent's last run here had at that step (carry_over), in place of the skipped steps' work
            String agentKey = String.valueOf(flow.getOrDefault("id", flow.getOrDefault("name", "")));
            Runner.ValueTrail lastTrail = trails.get(agentKey), trail = new Runner.ValueTrail();
            opts.trail(trail);
            String carried = null;
            String from = req.get("only_step") instanceof String o && !o.isBlank() ? o : req.get("start_at") instanceof String s && !s.isBlank() ? s : null;
            if (from != null && !Boolean.FALSE.equals(req.get("carry_over")) && lastTrail != null && lastTrail.before(from) != null) {
                opts.carryOver(lastTrail.before(from));
                carried = lastTrail.reached(from) ? "step" : "end";
            }
            // "Convert selectors to captured objects": the run notes every element its web steps find by selector
            if (Boolean.TRUE.equals(req.get("record_objects"))) {
                try { lr.objectsFile = Files.createTempFile("ooa-objects-", ".jsonl"); }
                catch (IOException e) { throw new OoaException("STUDIO.IO", "Cannot create the file for recorded objects: " + e.getMessage(), "Check that the workspace folder may be written."); }
                recordObjects(lr.objectsFile.toString());
            }
            live.put(id, lr);
            Thread t = new Thread(() -> {
                try { lr.result = runner(lr.sink).run(flow, inputs, opts); }
                catch (RuntimeException e) { lr.result = new RunResult(id, null, "failed", Map.of(), Map.of("code", "STUDIO.RUN_CRASHED", "message", String.valueOf(e.getMessage())), System.currentTimeMillis() - lr.startedAt, null, 0); }
                finally {
                    lr.finishedAt = System.currentTimeMillis(); if (lr.objectsFile != null) recordObjects(null);
                    if (trail.atEnd() != null) trails.put(agentKey, trail.keepFrom(lastTrail));
                }
            }, "ooa-studio-run-" + id);
            t.setDaemon(true);
            t.start();
            // the run window on the desktop, on top of the applications the agent works in (item 1, 21 Nov 2026): Studio's
            // Run menu sends run_window as true or {size, minimised}; a debug run shows the dock instead
            com.oneofficeautomation.runner.RunWindow.Options window = com.oneofficeautomation.runner.RunWindow.Options.from(req.get("run_window"));
            if (window != null && lr.debugger == null)
                com.oneofficeautomation.runner.RunWindow.open(String.valueOf(flow.getOrDefault("name", "Agent")), flow, lr.sink, lr.pause, lr.cancel,
                        () -> lr.result != null, com.oneofficeautomation.runner.RunWindow.names(registry.allManifests()), window);
            Map<String, Object> started = new LinkedHashMap<>();
            started.put("run_id", id);
            if (carried != null) started.put("carried_over", carried);
            sendJson(ex, 202, started);
        } else if (method.equals("GET") && route.matches("runs/run_[a-f0-9]{16}/objects")) {
            LiveRun lr = live.get(route.substring(5, route.indexOf("/objects")));
            if (lr == null || lr.objectsFile == null) throw new OoaException("STUDIO.NOT_FOUND", "This run did not record objects", "Run the agent again with Record objects turned on.");
            List<Object> lines = new ArrayList<>();
            for (String line : Files.readAllLines(lr.objectsFile, StandardCharsets.UTF_8)) if (!line.isBlank()) lines.add(json.parse(line));
            sendJson(ex, 200, Map.of("objects", lines, "finished", lr.result != null));
        } else if (method.equals("GET") && route.matches("runs/run_[a-f0-9]{16}")) {
            LiveRun lr = live.get(route.substring(5));
            if (lr == null) throw new OoaException("STUDIO.NOT_FOUND", "Unknown or expired run", "The run has ended; start it again to look at it.");
            int after = Integer.parseInt(query(ex).getOrDefault("after", "0"));
            List<Map<String, Object>> evs = new ArrayList<>();
            for (RunEvent e : lr.sink.events()) if (e.seq() > after) evs.add(e.toMap());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("run_id", lr.id);
            Map<String, Object> dbg = lr.result == null && lr.debugger != null ? lr.debugger.state() : null;
            out.put("state", lr.result != null ? lr.result.status() : dbg != null ? "debugging" : lr.pause.get() ? "paused" : "running");
            if (dbg != null) out.put("debug", dbg);
            out.put("elapsed_ms", (lr.finishedAt > 0 ? lr.finishedAt : System.currentTimeMillis()) - lr.startedAt);
            out.put("events", evs);
            if (lr.result != null) out.put("result", lr.result.toMap());
            sendJson(ex, 200, out);
        } else if (method.equals("POST") && route.matches("runs/run_[a-f0-9]{16}/(pause|resume|stop)")) {
            String[] parts = route.split("/");
            LiveRun lr = live.get(parts[1]);
            if (lr == null) throw new OoaException("STUDIO.NOT_FOUND", "Unknown or expired run", "The run has ended; start it again to look at it.");
            switch (parts[2]) {
                case "pause" -> lr.pause.set(true);
                case "resume" -> lr.pause.set(false);
                default -> { lr.cancel.set(true); lr.pause.set(false); if (lr.debugger != null) lr.debugger.release(); }
            }
            sendJson(ex, 200, Map.of("ok", true));
        } else if (method.equals("POST") && route.matches("runs/run_[a-f0-9]{16}/evaluate")) {
            // Phase 2.6: Evaluate and Watch, read-only at the pause, masked as Debug values are
            LiveRun lr = live.get(route.split("/")[1]);
            if (lr == null || lr.debugger == null) throw new OoaException("STUDIO.NOT_FOUND", "Unknown run, or the run is not being debugged", "Start the run with Debug to use the debugger.");
            Map<String, Object> b = (Map<String, Object>) body(ex);
            List<String> exprs = new ArrayList<>();
            if (b.get("expressions") instanceof List<?> l) for (Object o : l) exprs.add(String.valueOf(o));
            else if (b.get("expression") != null) exprs.add(String.valueOf(b.get("expression")));
            if (exprs.size() > 50) throw new OoaException("STUDIO.BAD_INPUT", "Up to 50 expressions at a time", "Remove some from the Watch list.");
            sendJson(ex, 200, Map.of("results", lr.debugger.evaluate(exprs)));
        } else if (method.equals("POST") && route.matches("runs/run_[a-f0-9]{16}/(debug|breakpoints|variable)")) {
            String[] parts = route.split("/");
            LiveRun lr = live.get(parts[1]);
            if (lr == null || lr.debugger == null) throw new OoaException("STUDIO.NOT_FOUND", "Unknown run, or the run is not being debugged", "Start the run with Debug to use the debugger.");
            Map<String, Object> b = (Map<String, Object>) body(ex);
            switch (parts[2]) {
                case "debug" -> lr.debugger.command(String.valueOf(b.get("command")));
                case "breakpoints" -> lr.debugger.breakpoints(b.get("ids") instanceof List<?> l ? l : b.get("breakpoints") instanceof List<?> l2 ? l2 : List.of());
                default -> lr.debugger.setVariable(String.valueOf(b.get("name")), b.get("value"));
            }
            sendJson(ex, 200, Map.of("ok", true));
        } else if (method.equals("POST") && route.equals("capture")) {
            Map<String, Object> req = (Map<String, Object>) body(ex);
            if (registry.allManifests().stream().noneMatch(m -> "ooa.browser".equals(m.get("id"))))
                throw new OoaException("STUDIO.NO_BROWSER_MODULE", "The Browser module is not installed", "Add packages-browser to ooa.optionalModules in gradle.properties.");
            Map<String, Object> flow = new LinkedHashMap<>();
            flow.put("kind", "TaskBot"); flow.put("id", "studio_capture"); flow.put("name", "OneAgentStudio capture");
            flow.put("variables", List.of(Map.of("name", "selector", "type", "String", "direction", "output"), Map.of("name", "element", "type", "Dictionary", "direction", "output"),
                    Map.of("name", "object", "type", "Dictionary", "direction", "output"), Map.of("name", "alternatives", "type", "Dictionary", "direction", "output")));
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("url", String.valueOf(req.getOrDefault("url", "about:blank")));
            args.put("browser", String.valueOf(req.getOrDefault("browser", "edge")));
            // pick in a window that is already open (a browser with a debugging port), instead of opening a new one
            for (String k : List.of("endpoint", "tab_title", "tab_url")) if (req.get(k) != null && !String.valueOf(req.get(k)).isBlank()) args.put(k, String.valueOf(req.get(k)));
            if (req.get("tab_id") instanceof Number n) args.put("tab_id", n);
            flow.put("steps", List.of(Map.of("id", "pick", "action", "ooa.browser/pick_element", "args", args,
                    "out", Map.of("selector", "selector", "element", "element", "object", "object", "alternatives", "alternatives"))));
            RunResult r = runner(new EventSink.ListSink()).run(flow, Map.of(), new Runner.RunOptions().maxRunSeconds(900));
            if (!r.ok()) sendJson(ex, 400, Map.of("error", r.error()));
            else sendJson(ex, 200, r.outputs());
        } else if (method.equals("POST") && route.equals("capture/test")) {
            // Design time: open the page, outline every element the captured object matches, and report how many match.
            Map<String, Object> req = (Map<String, Object>) body(ex);
            if (registry.allManifests().stream().noneMatch(m -> "ooa.browser".equals(m.get("id"))))
                throw new OoaException("STUDIO.NO_BROWSER_MODULE", "The Browser module is not installed", "Add packages-browser to ooa.optionalModules in gradle.properties.");
            Map<String, Object> flow = new LinkedHashMap<>();
            flow.put("kind", "TaskBot"); flow.put("id", "studio_capture_test"); flow.put("name", "OneAgentStudio capture test");
            flow.put("variables", List.of(Map.of("name", "count", "type", "Number", "direction", "output"), Map.of("name", "first", "type", "Dictionary", "direction", "output")));
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("url", String.valueOf(req.getOrDefault("url", "about:blank")));
            args.put("object", Map.of("literal", req.get("object")));
            args.put("browser", String.valueOf(req.getOrDefault("browser", "edge")));
            flow.put("steps", List.of(Map.of("id", "test", "action", "ooa.browser/test_object", "args", args, "out", Map.of("count", "count", "first", "first"))));
            RunResult r = runner(new EventSink.ListSink()).run(flow, Map.of(), new Runner.RunOptions().maxRunSeconds(300));
            if (!r.ok()) sendJson(ex, 400, Map.of("error", r.error()));
            else sendJson(ex, 200, r.outputs());
        } else if (method.equals("POST") && route.equals("capture-desktop")) {
            captureDesktop(ex);
        } else if (method.equals("POST") && route.equals("pick-point")) {
            pickPoint(ex);
        } else if (method.equals("GET") && route.equals("windows")) {
            listWindows(ex);
        } else if (method.equals("GET") && route.equals("printers")) {
            // G2: printer fields choose from the printers of this computer, where OneAgentStudio runs the agent
            List<Object> names = new ArrayList<>();
            for (javax.print.PrintService s : javax.print.PrintServiceLookup.lookupPrintServices(null, null)) names.add(s.getName());
            javax.print.PrintService d = javax.print.PrintServiceLookup.lookupDefaultPrintService();
            sendJson(ex, 200, Map.of("printers", names, "default_printer", d == null ? "" : d.getName()));
        } else if (method.equals("GET") && route.equals("fs/list")) {
            sendJson(ex, 200, listFolder(query(ex).getOrDefault("path", "")));
        } else if (method.equals("POST") && route.equals("fs/pick")) {
            // Browse… opens Windows' own Open / Select folder dialog on this computer (item 4); only for a browser on
            // this same computer, never for a request from elsewhere (it would pop up on the server's desktop)
            Map<String, Object> b = body(ex) instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            if (!ex.getRemoteAddress().getAddress().isLoopbackAddress() || !NativeFileDialog.available())
                throw new OoaException("STUDIO.NO_NATIVE_DIALOG", "Windows' file dialog is not available here", "Choose from the list instead (Studio is used from another computer, or not on Windows).");
            boolean folder = Boolean.TRUE.equals(b.get("folder"));
            String picked;
            try { picked = NativeFileDialog.pick(folder, String.valueOf(b.getOrDefault("start", "")), folder ? "Choose a folder" : "Choose a file"); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new OoaException("STUDIO.NO_NATIVE_DIALOG", "The file dialog was interrupted", "Try Browse… again, or choose from the list."); }
            catch (IllegalStateException e) { throw new OoaException("STUDIO.NO_NATIVE_DIALOG", e.getMessage(), "Choose from the list instead."); }
            sendJson(ex, 200, picked == null ? Map.of("cancelled", true) : Map.of("path", picked));
        } else if (method.equals("POST") && route.equals("fs/match")) {
            // the files a File field's name rules match now, for the preview under the rules
            Object b = body(ex);
            com.oneofficeautomation.sdk.FileSelection sel = com.oneofficeautomation.sdk.FileSelection.parse(Map.of(com.oneofficeautomation.sdk.FileSelection.KEY, b));
            List<Path> found = sel.resolve(f -> { Path p = Path.of(f); return p.isAbsolute() ? p : ws.root.resolve(p); });
            List<String> names = new ArrayList<>();
            for (Path p : found.subList(0, Math.min(50, found.size()))) names.add(p.getFileName().toString());
            sendJson(ex, 200, Map.of("count", found.size(), "files", names, "described", sel.describe()));
        } else if (method.equals("GET") && route.equals("search")) {
            sendJson(ex, 200, Map.of("results", search(query(ex).getOrDefault("q", ""))));
        } else if (route.equals("clipboard") && (method.equals("GET") || method.equals("PUT"))) {
            Path clip = ws.root.resolve(".ooa").resolve("shared-clipboard.json");
            if (method.equals("PUT")) {
                Object b = body(ex);
                if (!(b instanceof Map<?, ?> m) || !(m.get("steps") instanceof List)) throw new OoaException("STUDIO.BAD_CLIPBOARD", "Send {steps: [...]}", "Copy steps from the editor and paste them again.");
                Files.createDirectories(clip.getParent());
                Files.writeString(clip, json.write(Map.of("steps", m.get("steps"), "variables", m.get("variables") instanceof List ? m.get("variables") : List.of(),
                        "copied_by", System.getProperty("user.name", ""), "copied_at", java.time.Instant.now().toString()), false), StandardCharsets.UTF_8);
                sendJson(ex, 200, Map.of("ok", true));
            } else sendJson(ex, 200, Files.exists(clip) ? json.parse(Files.readString(clip)) : Map.of("steps", List.of()));
        } else if (route.equals("connections") || route.startsWith("connections/")) {
            savedConnections(ex, method, route.equals("connections") ? null : route.substring("connections/".length()));
        } else if (method.equals("GET") && route.equals("builtins")) {
            Runner probe = runner(new EventSink.ListSink());
            Map<String, Object> flow = Map.of("kind", "TaskBot", "id", "probe", "name", "OneAgentStudio", "variables",
                    List.of(Map.of("name", "s", "type", "Any", "direction", "output"), Map.of("name", "g", "type", "Any", "direction", "output")),
                    "steps", List.of(Map.of("id", "a", "action", "core/set", "args", Map.of("variable", "s", "value", "$sys")),
                            Map.of("id", "b", "action", "core/set", "args", Map.of("variable", "g", "value", "$global"))));
            RunResult r = probe.run(flow, Map.of());
            sendJson(ex, 200, Map.of("sys", r.ok() ? r.outputs().get("s") : Map.of(), "global", r.ok() ? r.outputs().get("g") : Map.of(),
                    "error", r.ok() ? Map.of() : r.error()));
        } else if (method.equals("POST") && route.equals("record")) {
            Map<String, Object> req = (Map<String, Object>) body(ex);
            boolean desktop = "desktop".equals(req.get("target"));
            String module = desktop ? "ooa.desktop_ui" : "ooa.browser";
            if (registry.allManifests().stream().noneMatch(m -> module.equals(m.get("id"))))
                throw desktop ? new OoaException("STUDIO.NO_DESKTOP_MODULE", "The Windows desktop module is not installed", "Add packages-windows to ooa.optionalModules in gradle.properties.")
                        : new OoaException("STUDIO.NO_BROWSER_MODULE", "The Browser module is not installed", "Add packages-browser to ooa.optionalModules in gradle.properties.");
            Map<String, Object> flow = new LinkedHashMap<>();
            flow.put("kind", "TaskBot"); flow.put("id", "studio_recorder"); flow.put("name", "OneAgentStudio recorder");
            flow.put("variables", List.of(Map.of("name", "steps", "type", "List", "direction", "output")));
            Map<String, Object> args = new LinkedHashMap<>();
            if (!desktop) {
                args.put("url", String.valueOf(req.getOrDefault("url", "about:blank")));
                args.put("browser", String.valueOf(req.getOrDefault("browser", "edge")));
                // record in an open tab: of a browser connected through the extension (tab_id), or of the browser agents
                // keep open on its debugging port (endpoint, with the tab's title and address)
                if (req.get("tab_id") instanceof Number n) args.put("tab_id", n);
                for (String k : List.of("endpoint", "tab_title", "tab_url")) if (req.get(k) != null && !String.valueOf(req.get(k)).isBlank()) args.put(k, String.valueOf(req.get(k)));
            } else {
                // the application window chosen in Studio: it comes to the front and only its clicks and typing are recorded
                for (String k : List.of("window_title", "process")) if (req.get(k) != null && !String.valueOf(req.get(k)).isBlank()) args.put(k, String.valueOf(req.get(k)));
            }
            flow.put("steps", List.of(Map.of("id", "rec", "action", module + "/record", "args", args, "out", Map.of("steps", "steps"))));
            // the recording's progress (GET record/progress) and Cancel (POST record/cancel) while this request waits
            EventSink.ListSink sink = new EventSink.ListSink();
            java.util.concurrent.atomic.AtomicBoolean cancel = new java.util.concurrent.atomic.AtomicBoolean();
            recording = new Recording(sink, cancel);
            try {
                RunResult r = runner(sink).run(flow, Map.of(), new Runner.RunOptions().maxRunSeconds(3700).cancel(cancel));
                if (cancel.get()) sendJson(ex, 200, Map.of("steps", List.of(), "cancelled", true));
                else if (!r.ok()) sendJson(ex, 400, Map.of("error", r.error()));
                else sendJson(ex, 200, Map.of("steps", r.outputs().get("steps")));
            } finally { recording = null; }
        } else if (method.equals("GET") && route.equals("record/progress")) {
            Recording rec = recording;
            long n = rec == null ? 0 : rec.sink().events().stream().filter(e -> String.valueOf(e.data()).contains("Recorded step")).count();
            sendJson(ex, 200, Map.of("recording", rec != null, "count", n));
        } else if (method.equals("POST") && route.equals("record/cancel")) {
            Recording rec = recording;
            if (rec != null) rec.cancel().set(true);
            sendJson(ex, 200, Map.of("ok", true));
        } else if (method.equals("GET") && route.equals("triggers")) {
            sendJson(ex, 200, Map.of("triggers", triggers.list(), "log", triggers.recentLog()));
        } else if (method.equals("PUT") && route.equals("triggers")) {
            Object b = body(ex);
            if (!(b instanceof List)) throw new OoaException("TRIGGER.INVALID", "Send a list of triggers", "Reload the page and save the triggers again.");
            sendJson(ex, 200, Map.of("triggers", triggers.change(l -> l.replace((List<?>) b))));
        } else if (method.equals("PUT") && route.matches("triggers/[A-Za-z0-9_-]{1,40}")) {
            if (!(body(ex) instanceof Map<?, ?> t)) throw new OoaException("TRIGGER.INVALID", "Send one trigger", "Reload the page and save the trigger again.");
            sendJson(ex, 200, Map.of("triggers", triggers.change(l -> l.put(route.substring(9), t))));
        } else if (method.equals("DELETE") && route.matches("triggers/[A-Za-z0-9_-]{1,40}")) {
            sendJson(ex, 200, Map.of("triggers", triggers.change(l -> l.remove(route.substring(9)))));
        } else if (method.equals("POST") && route.matches("triggers/[A-Za-z0-9_-]{1,40}/run")) {
            RunResult r = triggers.runNow(route.split("/")[1]);
            sendJson(ex, 200, Map.of("result", r.toMap()));
        } else if (method.equals("POST") && route.matches("hooks/[A-Za-z0-9_-]{1,40}")) {
            String secret = ex.getRequestHeaders().getFirst("X-OOA-Secret");
            if (secret == null) secret = query(ex).get("secret");
            sendJson(ex, 202, triggers.webhook(route.substring(6), secret, body(ex)));
        } else send(ex, 404, "text/plain", "Unknown API route");
    }

    /**
     * POST pick-point {timeout_seconds?: 60}: runs ooa.window/pick_point, where a person points at a place in any window and
     * presses Ctrl+Shift+C (M1). 200 {x, y, screen_x, screen_y, window, window_width, window_height}; 400 {error} on timeout.
     */
    @SuppressWarnings("unchecked")
    private void pickPoint(HttpExchange ex) throws IOException {
        Map<String, Object> req = body(ex) instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        if (registry.allManifests().stream().noneMatch(man -> "ooa.window".equals(man.get("id"))))
            throw new OoaException("STUDIO.NO_DESKTOP_MODULE", "The Window toolkit is not installed", "Add packages-windows to ooa.optionalModules in gradle.properties and run Studio on Windows.");
        Map<String, Object> args = new LinkedHashMap<>();
        if (req.get("timeout_seconds") != null) args.put("timeout_seconds", req.get("timeout_seconds"));
        List<String> outs = List.of("x", "y", "screen_x", "screen_y", "window", "window_width", "window_height");
        Map<String, Object> flow = new LinkedHashMap<>();
        flow.put("kind", "TaskBot"); flow.put("id", "studio_pick_point"); flow.put("name", "OneAgentStudio pick a point");
        flow.put("variables", outs.stream().map(o -> (Object) Map.of("name", o, "type", o.equals("window") ? "String" : "Number", "direction", "output")).toList());
        Map<String, Object> out = new LinkedHashMap<>();
        for (String o : outs) out.put(o, o);
        flow.put("steps", List.of(Map.of("id", "pick", "action", "ooa.window/pick_point", "args", args, "out", out)));
        RunResult r = runner(new EventSink.ListSink()).run(flow, Map.of(), new Runner.RunOptions().maxRunSeconds(900));
        if (!r.ok()) sendJson(ex, 400, Map.of("error", r.error()));
        else sendJson(ex, 200, r.outputs());
    }

    /**
     * POST capture-desktop {timeout_seconds?: 60, screenshot?: true, highlight?: true}: runs ooa.desktop_ui/pick_object, where a
     * person points at a control in any Windows application and presses Ctrl+Shift+C. 200 {object: {...captured object...}};
     * 400 {error: {code, message, hint}} on timeout or failure.
     */
    @SuppressWarnings("unchecked")
    private void captureDesktop(HttpExchange ex) throws IOException {
        Map<String, Object> req = body(ex) instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        if (registry.allManifests().stream().noneMatch(man -> "ooa.desktop_ui".equals(man.get("id"))))
            throw new OoaException("STUDIO.NO_DESKTOP_MODULE", "The Desktop objects toolkit is not installed", "Add packages-windows to ooa.optionalModules in gradle.properties and run Studio on Windows.");
        Map<String, Object> args = new LinkedHashMap<>();
        for (String k : List.of("timeout_seconds", "screenshot", "highlight")) if (req.get(k) != null) args.put(k, req.get(k));
        Map<String, Object> flow = new LinkedHashMap<>();
        flow.put("kind", "TaskBot"); flow.put("id", "studio_capture_desktop"); flow.put("name", "OneAgentStudio desktop capture");
        flow.put("variables", List.of(Map.of("name", "object", "type", "Dictionary", "direction", "output")));
        flow.put("steps", List.of(Map.of("id", "pick", "action", "ooa.desktop_ui/pick_object", "args", args, "out", Map.of("object", "object"))));
        RunResult r = runner(new EventSink.ListSink()).run(flow, Map.of(), new Runner.RunOptions().maxRunSeconds(900));
        if (!r.ok()) sendJson(ex, 400, Map.of("error", r.error()));
        else sendJson(ex, 200, Map.of("object", r.outputs().get("object")));
    }

    /**
     * GET windows[?endpoints=http://127.0.0.1:9222,9333][&desktop=false]: runs ooa.browser/list_windows for the window choice of
     * web actions. 200 {windows: [{source: "browser" | "application", title, url, browser}]}; browser tabs come from browsers with a
     * debugging port, desktop titles only on Windows.
     */
    /**
     * Browse… in a step's file or folder field: a folder of this computer (OneAgentStudio only answers this computer,
     * so it shows the person's own disks), folders first, then files, by name; with no path, the places to start
     * from: the workspace, the home folder and the drives.
     */
    Map<String, Object> listFolder(String path) throws IOException {
        List<Map<String, Object>> places = new ArrayList<>();
        places.add(Map.of("name", "Workspace", "path", ws.root.toAbsolutePath().normalize().toString()));
        places.add(Map.of("name", "Home", "path", Path.of(System.getProperty("user.home")).toString()));
        for (Path root : FileSystems.getDefault().getRootDirectories()) places.add(Map.of("name", root.toString(), "path", root.toString()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("places", places);
        if (path == null || path.isBlank()) { out.put("entries", places.stream().map(p -> Map.of("name", p.get("name"), "path", p.get("path"), "dir", true)).toList()); return out; }
        Path dir = Path.of(path.strip()).toAbsolutePath().normalize();
        if (!Files.isDirectory(dir)) dir = dir.getParent() != null && Files.isDirectory(dir.getParent()) ? dir.getParent() : null;
        if (dir == null) throw new OoaException("STUDIO.NOT_A_FOLDER", "There is no folder " + path, "Choose a place on the left.");
        List<Map<String, Object>> entries = new ArrayList<>();
        try (Stream<Path> s = Files.list(dir)) {
            s.limit(5000).forEach(p -> {
                try { if (Files.isHidden(p)) return; } catch (IOException ignored) { return; }
                entries.add(Map.of("name", p.getFileName().toString(), "path", p.toString(), "dir", Files.isDirectory(p)));
            });
        } catch (AccessDeniedException e) { throw new OoaException("STUDIO.NO_ACCESS", "This folder cannot be opened: " + dir, "Choose another folder."); }
        entries.sort(Comparator.comparing((Map<String, Object> m) -> !(Boolean) m.get("dir")).thenComparing(m -> String.valueOf(m.get("name")).toLowerCase(Locale.ROOT)));
        out.put("path", dir.toString());
        if (dir.getParent() != null) out.put("parent", dir.getParent().toString());
        out.put("entries", entries);
        return out;
    }

    private void listWindows(HttpExchange ex) throws IOException {
        if (registry.allManifests().stream().noneMatch(m -> "ooa.browser".equals(m.get("id"))))
            throw new OoaException("STUDIO.NO_BROWSER_MODULE", "The Browser module is not installed", "Add packages-browser to ooa.optionalModules in gradle.properties.");
        Map<String, String> q = query(ex);
        Map<String, Object> args = new LinkedHashMap<>();
        String eps = q.getOrDefault("endpoints", "");
        if (!eps.isBlank()) args.put("endpoints", Arrays.stream(eps.split(",")).map(String::trim).filter(e -> !e.isEmpty()).toList());
        args.put("include_desktop", !"false".equalsIgnoreCase(q.getOrDefault("desktop", "true")));
        Map<String, Object> flow = new LinkedHashMap<>();
        flow.put("kind", "TaskBot"); flow.put("id", "studio_list_windows"); flow.put("name", "OneAgentStudio window list");
        flow.put("variables", List.of(Map.of("name", "windows", "type", "List", "direction", "output")));
        flow.put("steps", List.of(Map.of("id", "list", "action", "ooa.browser/list_windows", "args", args, "out", Map.of("windows", "windows"))));
        RunResult r = runner(new EventSink.ListSink()).run(flow, Map.of(), new Runner.RunOptions().maxRunSeconds(60));
        if (!r.ok()) sendJson(ex, 400, Map.of("error", r.error()));
        else sendJson(ex, 200, Map.of("windows", r.outputs().get("windows") instanceof List<?> l ? l : List.of()));
    }

    private FlowValidator validator() { return new FlowValidator(registry, schema); }

    /**
     * What Check now adds about this computer, not the agent (T2): a 3270 Connect step when no 3270 engine is
     * installed here. It never stops a save; runners with the engine run the step.
     */
    static List<Map<String, Object>> onThisComputer(Map<String, Object> flow) {
        List<Map<String, Object>> out = new ArrayList<>();
        List<String> tn3270 = new ArrayList<>();
        stepsOf(flow, s -> {
            if (!"ooa.terminal/connect".equals(s.get("action"))) return;
            Object type = s.get("args") instanceof Map<?, ?> a ? a.get("terminal_type") : null;
            String t = type == null ? "tn3270e" : String.valueOf(type);
            if (t.startsWith("tn3270") && s.get("id") != null) tn3270.add(String.valueOf(s.get("id")));
        });
        if (!tn3270.isEmpty() && !com.oneofficeautomation.packages.TerminalPackage.engine3270Present())
            for (String id : tn3270) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("stepId", id); m.put("path", "args.terminal_type");
                m.put("message", "On this computer: no 3270 terminal engine is installed, so this Connect step can't run here");
                m.put("suggestedFix", "Install the free wc3270 on each runner that runs it (and here to try it); 5250 and SSH need nothing.");
                out.add(m);
            }
        return out;
    }

    /** Every step of a flow, nested ones and subflows included. */
    @SuppressWarnings("unchecked")
    static void stepsOf(Object node, java.util.function.Consumer<Map<String, Object>> each) {
        if (node instanceof Map<?, ?> m) {
            if (m.get("action") instanceof String) each.accept((Map<String, Object>) m);
            for (Map.Entry<?, ?> e : m.entrySet()) if (!"args".equals(e.getKey())) stepsOf(e.getValue(), each);
        } else if (node instanceof List<?> l) for (Object o : l) stepsOf(o, each);
    }

    /** The recording in progress, for its live count and Cancel. */
    record Recording(EventSink.ListSink sink, java.util.concurrent.atomic.AtomicBoolean cancel) {}
    private volatile Recording recording;

    private static final int MAX_UPLOAD = 50 * 1024 * 1024;
    private static final long MAX_DOWNLOAD = 200L * 1024 * 1024;

    /**
     * A copied or duplicated agent gets its own agent id (from its new name; with "_copy" when the name, and so the id,
     * stayed the same in another folder), so it does not clash with the original at check-in.
     */
    @SuppressWarnings("unchecked")
    private String giveCopyItsOwnId(String rel) throws IOException {
        if (!rel.endsWith(Workspace.BOT_SUFFIX)) return rel;
        Path p = ws.resolve(rel);
        try {
            Map<String, Object> flow = (Map<String, Object>) json.parse(Files.readString(p));
            String name = p.getFileName().toString();
            name = name.substring(0, name.length() - Workspace.BOT_SUFFIX.length());
            String id = com.oneofficeautomation.controlroom.repository.RepoNames.idFrom(name);
            flow.put("id", id.equals(String.valueOf(flow.get("id"))) ? id + "_copy" : id);
            flow.put("name", name);
            Files.writeString(p, json.write(flow, true));
        } catch (RuntimeException unreadable) { /* not a valid agent file: keep the plain copy */ }
        return rel;
    }

    /** GET files/download?path=: a file as it is, or a folder as a .zip (hidden entries left out). */
    private void download(HttpExchange ex, String rel) throws IOException {
        Path p = ws.resolve(rel);
        if (!Files.exists(p) || Files.isSymbolicLink(p)) throw new OoaException("STUDIO.NOT_FOUND", "Not found: " + rel, "Reload the workspace (F5); it may have been renamed, moved or deleted.");
        byte[] bytes;
        String name = p.equals(ws.root) ? "workspace" : p.getFileName().toString();
        if (Files.isDirectory(p)) {
            var buf = new java.io.ByteArrayOutputStream();
            long total = 0;
            try (var zip = new java.util.zip.ZipOutputStream(buf); Stream<Path> s = Files.walk(p)) {
                for (Path x : s.filter(Files::isRegularFile).toList()) {
                    Path r = p.relativize(x);
                    boolean hidden = false;
                    for (Path part : r) if (part.toString().startsWith(".")) hidden = true;
                    if (hidden || Files.isSymbolicLink(x)) continue;
                    total += Files.size(x);
                    if (total > MAX_DOWNLOAD) throw new OoaException("STUDIO.TOO_LARGE", "The folder is larger than 200 MB", "Download smaller folders, or copy it in File Explorer.");
                    zip.putNextEntry(new java.util.zip.ZipEntry(name + "/" + r.toString().replace('\\', '/')));
                    Files.copy(x, zip);
                    zip.closeEntry();
                }
            }
            bytes = buf.toByteArray();
            name = name + ".zip";
        } else {
            if (Files.size(p) > MAX_DOWNLOAD) throw new OoaException("STUDIO.TOO_LARGE", "The file is larger than 200 MB", "Copy it in File Explorer instead.");
            bytes = Files.readAllBytes(p);
        }
        ex.getResponseHeaders().set("Content-Disposition", "attachment; filename*=UTF-8''" + java.net.URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"));
        sendBytes(ex, 200, "application/octet-stream", bytes);
    }

    /** Opens File Explorer at a workspace item (Windows). Started with an argument list, never through a shell. */
    private String reveal(String rel) throws IOException {
        Path p = ws.resolve(rel);
        if (!Files.exists(p)) throw new OoaException("STUDIO.NOT_FOUND", "Not found: " + rel, "Reload the workspace (F5); it may have been renamed, moved or deleted.");
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win"))
            throw new OoaException("STUDIO.UNSUPPORTED", "Open in File Explorer works on Windows only", "Open the workspace folder yourself: " + ws.root);
        List<String> cmd = Files.isDirectory(p) ? List.of("explorer.exe", p.toString()) : List.of("explorer.exe", "/select," + p);
        new ProcessBuilder(cmd).start();
        return rel;
    }

    /**
     * Custom connectors in {workspace}/connectors: GET connectors (list), POST connectors/import {text, name?, server?, overwrite?},
     * GET connectors/{name} (definition) and DELETE connectors/{name}. Specs are OpenAPI 3.x, Swagger 2.0 or Postman v2.1.
     */
    @SuppressWarnings("unchecked")
    private void connectors(HttpExchange ex, String method, String rest) throws IOException {
        String name = rest.startsWith("/") ? java.net.URLDecoder.decode(rest.substring(1), StandardCharsets.UTF_8) : "";
        if (name.isEmpty() && method.equals("GET")) {
            sendJson(ex, 200, Map.of("connectors", com.oneofficeautomation.packages.ConnectorStore.list(workspace)));
        } else if (name.equals("import") && method.equals("POST")) {
            Object b = body(ex);
            if (!(b instanceof Map<?, ?> m) || !(m.get("text") instanceof String text))
                throw new OoaException("CONNECTOR.EMPTY_SPEC", "Send {text: <file content>, name?, server?}", "Choose the API description file again.");
            Map<String, Object> def = com.oneofficeautomation.packages.ConnectorImporter.importSpec(text,
                    m.get("name") instanceof String n ? n : null, m.get("server") instanceof String sv ? sv : null);
            String path = com.oneofficeautomation.packages.ConnectorStore.save(workspace, def, !Boolean.FALSE.equals(m.get("overwrite")));
            sendJson(ex, 200, Map.of("path", path, "connector", def));
        } else if (!name.isEmpty() && method.equals("GET")) {
            sendJson(ex, 200, Map.of("connector", com.oneofficeautomation.packages.ConnectorStore.load(workspace, name)));
        } else if (!name.isEmpty() && method.equals("DELETE")) {
            if (!com.oneofficeautomation.packages.ConnectorStore.delete(workspace, name))
                throw new OoaException("CONNECTOR.NOT_FOUND", "There is no connector named '" + name + "'", "Check the connector's name in Manage connectors.");
            sendJson(ex, 200, Map.of("deleted", name));
        } else send(ex, 405, "text/plain", "Method not allowed");
    }

    private static final Set<String> PROVIDERS = Set.of("openai", "azure_openai", "anthropic", "openai_compatible", "huggingface", "aws_bedrock_sagemaker", "aws_bedrock", "google_vertex");

    /** Saves model-connections.json. API keys are only references (vault credential or environment variable), never values. */
    @SuppressWarnings("unchecked")
    Map<String, Object> saveConnections(Object body) throws IOException {
        if (!(body instanceof Map<?, ?> m) || !(m.get("connections") instanceof List<?> list))
            throw new OoaException("AI.BAD_CONNECTIONS", "Send {default, connections: [...]}", "Reload the page and save the model connections again.");
        Set<String> names = new HashSet<>();
        List<Object> clean = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> c)) throw new OoaException("AI.BAD_CONNECTIONS", "Each connection is an object", "Reload the page and save the model connections again.");
            String name = String.valueOf(c.get("name") == null ? "" : c.get("name")).trim();
            if (!name.matches("^[A-Za-z0-9_.-]{1,60}$") || !names.add(name))
                throw new OoaException("AI.BAD_CONNECTIONS", "Connection names are unique and use letters, digits, . _ - (got '" + name + "')", "Give each connection its own name of letters, digits, . _ and -.");
            if (!PROVIDERS.contains(String.valueOf(c.get("provider")))) throw new OoaException("AI.BAD_PROVIDER", "Unknown provider for '" + name + "'", "Use " + PROVIDERS + ".");
            if (c.get("api_key") instanceof String) throw new OoaException("AI.KEY_IN_FILE", "API keys are never stored in connections",
                    "Use api_key_env (an environment variable name) or a vault credential reference.");
            Map<String, Object> keep = new LinkedHashMap<>();
            for (String k : List.of("name", "provider", "model", "base_url", "api_key_env", "api_key", "description"))
                if (c.get(k) != null && !"".equals(c.get(k))) keep.put(k, k.equals("name") ? name : c.get(k));
            if (keep.get("api_key") != null && !(keep.get("api_key") instanceof Map<?, ?> km && km.get("$credential") instanceof String))
                throw new OoaException("AI.BAD_CONNECTIONS", "api_key must be {\"$credential\": \"vault folder/credential/attribute\"}", "Choose the API key's credential in the connection.");
            clean.add(keep);
        }
        String def = m.get("default") instanceof String d && names.contains(d) ? d : names.isEmpty() ? "" : names.iterator().next();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("default", def);
        out.put("connections", clean);
        Path f = ws.root.resolve("model-connections.json");
        Path tmp = f.resolveSibling(".model-connections.json.saving");
        Files.writeString(tmp, json.write(out, true), StandardCharsets.UTF_8);
        Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
        return out;
    }

    /**
     * The AI assistant: turns a description into agent steps using a Model Connection. The model gets the action
     * catalog (ids, names, required inputs) and the agent's variables, answers with JSON, and the result is validated
     * before OneAgentStudio shows it for review.
     */
    @SuppressWarnings("unchecked")
    /**
     * What the person did with the assistant's suggestion (inserted or discarded), passed to One CommandCenter, which
     * sends it to the OneChat model that made it when its Settings allow (S6). On its own Studio sends nothing.
     */
    /**
     * What the assistant dialog needs (S6, design A): signed in, One CommandCenter's answer (whether its Studio assistant
     * uses a OneChat model, and the mode to start on); on its own, nothing (the dialog looks at the chosen connection).
     */
    Map<String, Object> assistantInfo() {
        if (cr == null || !cr.connected()) return Map.of("via", "studio");
        try {
            Map<String, Object> r = new LinkedHashMap<>(cr.call("GET", "assistants/studio/info", null, true));
            r.put("via", "cc");
            return r;
        } catch (OoaException e) { return Map.of("via", "cc"); }
    }

    /** OneChat's model name for a mode on one of Studio's own connections, or null when it is not a OneChat model (S6). */
    @SuppressWarnings("unchecked")
    String oneChatModel(String connection, String mode) {
        if (mode == null || mode.isBlank()) return null;
        String m = mode.trim().toLowerCase(java.util.Locale.ROOT);
        if (!List.of("auto", "fast", "smart", "ultra").contains(m)) throw new OoaException("ASSISTANT.BAD_MODE", "How hard it works is auto, fast, smart or ultra", "Pick Auto, Fast, Smart or Ultra.");
        try {
            Path f = ws.root.resolve("model-connections.json");
            if (!Files.isRegularFile(f)) return null;
            Map<String, Object> all = (Map<String, Object>) json.parse(Files.readString(f));
            String name = connection == null || connection.isBlank() || connection.equals("default") ? String.valueOf(all.get("default")) : connection;
            for (Object o : (List<Object>) all.getOrDefault("connections", List.of()))
                if (o instanceof Map<?, ?> c && name.equals(c.get("name")) && "openai_compatible".equals(c.get("provider"))
                        && String.valueOf(c.get("model")).matches("ooa-(flow-)?assistant.*"))
                    return m.equals("auto") ? "ooa-flow-assistant" : "ooa-flow-assistant-" + m;
        } catch (java.io.IOException | RuntimeException e) { return null; }
        return null;
    }

    Map<String, Object> assistantFeedback(Map<String, Object> req) {
        if (cr == null || !cr.connected()) return Map.of("sent", false, "reason", "not_signed_in");
        try { return cr.call("POST", "assistants/studio/feedback", req, true, java.time.Duration.ofSeconds(20)); }
        catch (OoaException e) { return Map.of("sent", false, "reason", e.getMessage()); }
    }

    /** Phase 4.13: thumbs up or down on the assistant's suggestion, kept by One CommandCenter while Studio is signed in to it. */
    Map<String, Object> aiFeedback(Map<String, Object> req) {
        if (cr == null || !cr.connected()) return Map.of("sent", false, "reason", "not_signed_in");
        Map<String, Object> b = new LinkedHashMap<>(req);
        b.put("kind", "studio_assistant");
        try { Map<String, Object> r = new LinkedHashMap<>(cr.call("POST", "ai/feedback", b, true, java.time.Duration.ofSeconds(20))); r.put("sent", true); return r; }
        catch (OoaException e) { return Map.of("sent", false, "reason", e.getMessage()); }
    }

    Map<String, Object> assistantBuild(Map<String, Object> req) {
        String prompt = String.valueOf(req.getOrDefault("prompt", "")).trim();
        if (prompt.isEmpty()) throw new OoaException("ASSISTANT.EMPTY", "Describe what the agent should do", "Describe what the agent should do in a sentence or two.");
        String connection = String.valueOf(req.getOrDefault("connection", "default"));
        String mode = req.get("mode") == null ? null : String.valueOf(req.get("mode"));
        StringBuilder catalog = new StringBuilder();
        for (Map<String, Object> m : registry.allManifests())
            for (Object ao : (List<Object>) m.getOrDefault("actions", List.of())) {
                Map<String, Object> a = (Map<String, Object>) ao;
                Map<String, Object> in = (Map<String, Object>) a.getOrDefault("inputs", Map.of());
                Map<String, Object> props = (Map<String, Object>) in.getOrDefault("properties", Map.of());
                List<Object> requiredIn = (List<Object>) in.getOrDefault("required", List.of());
                catalog.append(m.get("id")).append('/').append(a.get("id")).append(" | ").append(a.get("name"))
                        .append(" | inputs: ").append(String.join(", ", props.keySet().stream().map(k -> requiredIn.contains(k) ? k + "*" : k).toList()))
                        .append(" | outputs: ").append(String.join(", ", ((Map<String, Object>) a.getOrDefault("outputs", Map.of())).keySet())).append('\n');
            }
        Map<String, Object> flow = req.get("flow") instanceof Map<?, ?> f ? (Map<String, Object>) f : Map.of();
        String system = "You design steps for ONEOFFICEAUTOMATION agents. Answer with one JSON object only: "
                + "{\"variables\": [{\"name\", \"type\", \"direction\"?: \"input\"|\"output\", \"default\"?}], \"steps\": [step...], \"notes\": \"short explanation\"}. "
                + "A step is {\"id\": \"a1\", \"action\": \"package/action\", \"args\": {input: value}, \"out\": {output: variableName}}. "
                + "Containers: core/if has \"args\": {\"condition\": {\"op\": \"eq|ne|gt|ge|lt|le|contains|empty|notEmpty\", \"left\", \"right\"}}, \"children\" and \"else\"; "
                + "core/switch has \"args\": {\"value\": \"$status\", \"match\"?: \"equals|contains|starts_with|ends_with|regex|expression\"}, "
                + "\"cases\": [{\"values\": [v1, v2], \"children\": []}] (only the first matching case runs) and \"default\": []; "
                + "core/state_machine has \"args\": {\"initial\": \"StateName\"} and \"states\": [{\"name\", \"entry\": [], \"transitions\": [{\"to\": \"OtherState\", \"when\"?: condition, \"steps\": []}], \"final\"?: true}] "
                + "(the first true transition is taken; one without \"when\" is the last, default one; a final state ends it); "
                + "core/loop has \"args\": {\"iterator\": \"list|times|table_rows|dictionary|while\", \"over\" or \"count\", \"as\"} and \"children\"; "
                + "core/try has \"children\", \"catch\": [{\"codes\": [], \"as\": \"error\", \"children\": []}], \"finally\": []. "
                + "To set several variables at once use core/set_many with \"args\": {\"assignments\": [{\"variable\": \"name\", \"value\": ...}]}, run in order. "
                + "Errors no Try catches end the agent; its On error steps (flow \"onError\", edited apart from these steps) then run once, so answer with steps for the request only. "
                + "core/run_subflow {\"subflow\": name} runs one of the agent's subflows (named step lists sharing its variables"
                + (Steps.subflows(flow).isEmpty() ? "; this agent has none" : "; this agent's: " + String.join(", ", Steps.subflows(flow).keySet())) + "). "
                + "core/label {\"name\"} marks a place; core/goto {\"label\"} carries on from a label in the same step list or a list around it (prefer core/loop). "
                + "Reference variables as $name, or inside text as ${name}. Declare every variable you use. Types: String, Number, Boolean, DateTime, List, "
                + "Dictionary, Table, Record, File, Credential, Any, Time, TimeSpan, Image, Binary. Secrets are Credential inputs. Use only actions from this catalog "
                + "(* = required input):\n" + catalog;
        String user = "Existing variables: " + json.write(flow.getOrDefault("variables", List.of()), false) + "\nRequest: " + prompt;
        String[] notice = {null};
        String text = viaCommandCenter(system, user, flow, mode, notice);
        if (text == null) text = locally(system, user, connection, oneChatModel(connection, mode));
        int a = text.indexOf('{'), b = text.lastIndexOf('}');
        if (a < 0 || b <= a) throw new OoaException("ASSISTANT.NOT_JSON", "The model did not answer with steps", "Rephrase the request and try again.");
        Map<String, Object> answer;
        try { answer = (Map<String, Object>) json.parse(text.substring(a, b + 1)); }
        catch (RuntimeException e) { throw new OoaException("ASSISTANT.NOT_JSON", "The model's answer was not valid JSON", "Try again; smaller requests work better."); }
        List<Object> vars = new ArrayList<>((List<Object>) flow.getOrDefault("variables", List.of()));
        Set<String> have = new HashSet<>();
        for (Object v : vars) have.add(String.valueOf(((Map<String, Object>) v).get("name")));
        for (Object v : (List<Object>) answer.getOrDefault("variables", List.of()))
            if (v instanceof Map<?, ?> vm && have.add(String.valueOf(vm.get("name")))) vars.add(v);
        Map<String, Object> check = new LinkedHashMap<>(flow);
        check.putIfAbsent("kind", "TaskBot"); check.putIfAbsent("id", "check"); check.putIfAbsent("name", "check");
        check.put("variables", vars);
        check.put("steps", answer.getOrDefault("steps", List.of()));
        // the agent's subflows by name only, so Run subflow steps check but their steps' ids do not clash with new ones
        if (flow.containsKey("subflows"))
            check.put("subflows", Steps.subflows(flow).keySet().stream().map(n -> (Object) Map.of("name", n, "steps", List.of())).toList());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("variables", answer.getOrDefault("variables", List.of()));
        out.put("steps", answer.getOrDefault("steps", List.of()));
        String notes = String.valueOf(answer.getOrDefault("notes", ""));
        // S6: One CommandCenter's note when OneChat could not answer and the Studio assistant's own model did
        out.put("notes", notice[0] == null ? notes : notes.isBlank() ? notice[0] : notice[0] + " " + notes);
        out.put("problems", validator().validate(check));
        return out;
    }

    /**
     * While Studio is signed in to One CommandCenter (S2, 20 Nov 2026), the company's Studio assistant settings answer:
     * its model, creativity, length, instructions and skills, with the person's own choices (Settings > AI assistants >
     * Studio assistant). Null when Studio is on its own, or when that One CommandCenter has no such settings yet.
     */
    private String viaCommandCenter(String system, String user, Map<String, Object> flow, String mode, String[] notice) {
        if (cr == null || !cr.connected()) return null;
        try {
            // the open agent goes too: the OneChat service (when One CommandCenter uses it) gets it as context (S5)
            Map<String, Object> body = new LinkedHashMap<>(Map.of("system", system, "prompt", user, "agent", flow));
            if (mode != null && !mode.isBlank()) body.put("mode", mode);
            Map<String, Object> r = cr.call("POST", "assistants/studio/complete", body, true, java.time.Duration.ofSeconds(330));
            if (r.get("notice") != null) notice[0] = String.valueOf(r.get("notice"));
            return String.valueOf(r.getOrDefault("text", ""));
        } catch (OoaException e) {
            // an older One CommandCenter, without the AI assistants settings: Studio's own connections answer, as before
            if (e.code().endsWith("NOT_FOUND") || e.code().endsWith("HTTP_404")) return null;
            throw e;
        }
    }

    /** An older One CommandCenter without the route (or without the AI assistants module): Studio's own connections answer. */
    private static boolean notThere(OoaException e) { return e.code().endsWith("NOT_FOUND") || e.code().endsWith("HTTP_404"); }

    /**
     * Phase 4.4: whether Suggest in the check-in dialog can be offered, and why not: {available, reason?, via}. Signed
     * in, One CommandCenter answers (AI switched on, the person's allowed model, allowance left), and its "no" stands;
     * only an older One CommandCenter without the route, or Studio on its own, falls back to Studio's own connections.
     */
    Map<String, Object> describeChangeInfo() {
        if (cr != null && cr.connected()) {
            try {
                Map<String, Object> r = new LinkedHashMap<>(cr.call("GET", "assistants/studio/describe", null, true));
                r.put("via", "cc");
                return r;
            } catch (OoaException e) {
                if (!notThere(e)) return Map.of("available", false, "reason", e.getMessage(), "via", "cc");
            }
        }
        return ownConnection() != null ? Map.of("available", true, "via", "studio")
                : Map.of("available", false, "via", "studio", "reason", "Studio has no model connection yet: set one up from Build from a description, or sign in to One CommandCenter.");
    }

    /**
     * Phase 4.4: {note, via}: the "What changed" note for the outline the dialog sends (ChangeNote: step names, commands
     * and changed field names, never values). Only the outline's own keys are passed on. Signed in, One CommandCenter's
     * Studio assistant answers (POST /api/assistants/studio/describe); on 404, or on its own, Studio's own connection.
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> describeChange(Map<String, Object> req) {
        Map<String, Object> outline = new LinkedHashMap<>();
        for (String k : List.of("agent", "first", "steps", "variables", "settings")) if (req.get(k) != null) outline.put(k, req.get(k));
        boolean first = Boolean.TRUE.equals(outline.get("first"));
        if (cr != null && cr.connected()) {
            try {
                Map<String, Object> r = cr.call("POST", "assistants/studio/describe", outline, true, java.time.Duration.ofSeconds(120));
                return Map.of("note", String.valueOf(r.getOrDefault("note", "")), "via", "cc");
            } catch (OoaException e) { if (!notThere(e)) throw e; }
        }
        String prompt = com.oneofficeautomation.modules.chat.ChangeNote.prompt(outline);
        String connection = ownConnection();
        if (connection == null) throw new OoaException("ASSISTANT.NO_MODEL", "Studio has no model connection", "Set one up from Build from a description, or sign in to One CommandCenter.");
        String text = locally(com.oneofficeautomation.modules.chat.ChangeNote.system(first, null), prompt, connection, null);
        return Map.of("note", com.oneofficeautomation.modules.chat.ChangeNote.tidy(text, first), "via", "studio");
    }

    /** Studio's own model connection for a short answer: the default one, else the first; null when there is none. */
    @SuppressWarnings("unchecked")
    private String ownConnection() {
        try {
            Path f = ws.root.resolve("model-connections.json");
            if (!Files.isRegularFile(f)) return null;
            Map<String, Object> all = (Map<String, Object>) json.parse(Files.readString(f));
            List<Object> list = (List<Object>) all.getOrDefault("connections", List.of());
            String def = all.get("default") == null ? "" : String.valueOf(all.get("default"));
            for (Object o : list) if (o instanceof Map<?, ?> c && !def.isBlank() && def.equals(c.get("name"))) return def;
            for (Object o : list) if (o instanceof Map<?, ?> c && c.get("name") != null) return String.valueOf(c.get("name"));
        } catch (IOException | RuntimeException e) { return null; }
        return null;
    }

    /** Studio on its own: one Prompt step on this computer with Studio's own Model Connection. */
    private String locally(String system, String user, String connection, String modelName) {
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("kind", "TaskBot"); run.put("id", "studio_assistant"); run.put("name", "OneAgentStudio assistant");
        // The texts go in as inputs, so their $name and ${...} examples are never read as variable references.
        run.put("variables", List.of(Map.of("name", "answer", "type", "String", "direction", "output"),
                Map.of("name", "request", "type", "String", "direction", "input"), Map.of("name", "instructions", "type", "String", "direction", "input")));
        run.put("steps", List.of(Map.of("id", "ask", "action", "ooa.genai/prompt", "out", Map.of("text", "answer"),
                "args", stepArgs(connection, modelName))));
        RunResult r = runner(new EventSink.ListSink()).run(run, Map.of("request", user, "instructions", system), new Runner.RunOptions().maxRunSeconds(300));
        if (!r.ok()) throw new OoaException(String.valueOf(r.error().getOrDefault("code", "ASSISTANT.FAILED")), "The assistant could not answer: " + r.error().get("message"),
                (String) r.error().get("suggestedFix"));
        return String.valueOf(r.outputs().get("answer"));
    }

    /** The Prompt step's settings; a OneChat model's mode goes in as its model name (S6). */
    private static Map<String, Object> stepArgs(String connection, String modelName) {
        Map<String, Object> a = new LinkedHashMap<>(Map.of("prompt", "$request", "system", "$instructions", "connection", connection, "temperature", java.math.BigDecimal.ZERO,
                "max_tokens", java.math.BigDecimal.valueOf(4000), "mask_pii", false));
        if (modelName != null) a.put("model", modelName);
        return a;
    }

    /** What a bot uses (child bots, agent tools, scripts, AI Skills, files) and which bots use it. */
    @SuppressWarnings("unchecked")
    Map<String, Object> dependencies(String rel) throws IOException {
        Path self = ws.resolve(rel);
        if (!Files.isRegularFile(self) || !rel.endsWith(Workspace.BOT_SUFFIX)) throw new OoaException("STUDIO.NOT_A_BOT", "Not an agent file: " + rel, "Open a .flow.json agent file.");
        Map<String, Object> flow = (Map<String, Object>) json.parse(Files.readString(self));
        Map<String, String> botsById = new LinkedHashMap<>();
        Map<String, List<Map<String, Object>>> stepsByBot = new LinkedHashMap<>();
        try (var st = Files.walk(ws.root, 12)) {
            for (Path p : st.filter(f -> f.getFileName().toString().endsWith(Workspace.BOT_SUFFIX)).toList()) {
                String r = ws.rel(p);
                if (r.startsWith(".") || r.contains("/.")) continue;
                try {
                    Map<String, Object> f = (Map<String, Object>) json.parse(Files.readString(p));
                    botsById.putIfAbsent(String.valueOf(f.get("id")), r);
                    stepsByBot.put(r, com.oneofficeautomation.runner.Steps.walkFlow(f));
                } catch (RuntimeException ignored) { /* unreadable bot */ }
            }
        }
        List<Map<String, Object>> bots = new ArrayList<>(), scripts = new ArrayList<>(), skills = new ArrayList<>(), files = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> step : com.oneofficeautomation.runner.Steps.walkFlow(flow)) {
            String action = String.valueOf(step.get("action"));
            Map<String, Object> args = step.get("args") instanceof Map ? (Map<String, Object>) step.get("args") : Map.of();
            List<String> botIds = new ArrayList<>();
            if (action.equals("core/run_bot") && args.get("automation") instanceof String a) botIds.add(a);
            if (action.equals("ooa.ai_agent/run")) for (String k : List.of("tools", "sensitive_tools")) if (args.get(k) instanceof List<?> l) for (Object x : l) if (x instanceof String xs && !xs.startsWith("mcp:") && !xs.startsWith("a2a:")) botIds.add(xs);   // not outside tools (4.9d)
            for (String id : botIds) if (seen.add("bot:" + id)) bots.add(dep(id, botsById.get(id), step));
            if (action.equals("ooa.ai_skills/run") && args.get("skill") instanceof String sk && !sk.startsWith("$") && seen.add("skill:" + sk)) {
                String path = Workspace.SKILLS_FOLDER + "/" + sk + ".json";
                skills.add(dep(sk, Files.isRegularFile(ws.root.resolve(path)) ? path : null, step));
            }
            for (Map.Entry<String, Object> e : args.entrySet()) {
                if (!(e.getValue() instanceof String v) || v.startsWith("$") || v.length() > 300 || !v.matches("^[^<>|\"*?\\r\\n]+\\.[A-Za-z0-9]{1,8}$")) continue;
                Path f;
                try { f = ws.resolve(v); } catch (OoaException outside) { continue; }
                if (!Files.isRegularFile(f) || !seen.add("file:" + v)) continue;
                (action.startsWith("ooa.script/") ? scripts : files).add(dep(v, ws.rel(f), step));
            }
        }
        // shared object repositories (G42): checked in and sent with the agent like its other files
        for (Map<String, Object> ref : ObjectRepositories.references(flow)) {
            String repo = String.valueOf(ref.get("repository"));
            if (!seen.add("file:" + repo)) continue;
            Path f;
            try { f = ws.resolve(repo); } catch (OoaException outside) { f = null; }
            files.add(dep(repo, f != null && Files.isRegularFile(f) ? ws.rel(f) : null, Map.of("id", ref.get("step"))));
        }
        List<Map<String, Object>> usedBy = new ArrayList<>();
        String myId = String.valueOf(flow.get("id"));
        stepsByBot.forEach((path, steps) -> {
            if (path.equals(rel)) return;
            for (Map<String, Object> st : steps) {
                Map<String, Object> a = st.get("args") instanceof Map ? (Map<String, Object>) st.get("args") : Map.of();
                boolean calls = "core/run_bot".equals(st.get("action")) && myId.equals(a.get("automation"));
                if ("ooa.ai_agent/run".equals(st.get("action"))) for (String k : List.of("tools", "sensitive_tools")) if (a.get(k) instanceof List<?> l && l.contains(myId)) calls = true;
                if (calls) { usedBy.add(Map.of("name", path.replaceAll("\\.flow\\.json$", ""), "path", path, "step", String.valueOf(st.get("id")))); return; }
            }
        });
        return Map.of("bots", bots, "scripts", scripts, "skills", skills, "files", files, "usedBy", usedBy);
    }

    /** Problems with the shared object repository elements an agent uses: a missing file or element (G42). */
    List<Map<String, Object>> repositoryProblems(Map<String, Object> flow) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> ref : ObjectRepositories.references(flow)) {
            try {
                Map<String, Object> repo = ObjectRepositories.read(ws.root, String.valueOf(ref.get("repository")));
                if (ObjectRepositories.find(repo, String.valueOf(ref.get("element"))) == null)
                    out.add(problem(ref, "The object repository " + ref.get("repository") + " has no element " + ref.get("element"), "Choose the element again from the repository."));
            } catch (OoaException e) { out.add(problem(ref, e.getMessage(), "Check the repository file, or choose the element again.")); }
        }
        return out;
    }

    private static Map<String, Object> problem(Map<String, Object> ref, String message, String fix) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("stepId", ref.get("step")); m.put("path", "args/object"); m.put("message", message); m.put("suggestedFix", fix);
        return m;
    }

    /** Every object repository in the workspace with its elements (path, description, technology), for the picker. */
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> objectCatalogue() throws IOException {
        List<Map<String, Object>> out = new ArrayList<>();
        try (var st = Files.walk(ws.root, 12)) {
            for (Path p : st.filter(f -> f.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(Workspace.OBJECTS_SUFFIX)).sorted().toList()) {
                String r = ws.rel(p);
                if (r.startsWith(".") || r.contains("/.")) continue;
                Map<String, Object> repo;
                try { repo = ObjectRepositories.read(ws.root, r); } catch (OoaException bad) { continue; }
                List<Map<String, Object>> elements = new ArrayList<>();
                for (String e : ObjectRepositories.elements(repo)) {
                    Map<String, Object> el = ObjectRepositories.find(repo, e);
                    Map<String, Object> obj = el != null && el.get("object") instanceof Map<?, ?> o ? (Map<String, Object>) o : Map.of();
                    elements.add(Map.of("element", e, "description", String.valueOf(el == null ? "" : el.getOrDefault("description", "")),
                            "technology", String.valueOf(obj.getOrDefault("technology", ""))));
                }
                out.add(Map.of("path", r, "name", String.valueOf(repo.getOrDefault("name", r)), "elements", elements));
            }
        }
        return out;
    }

    /**
     * Adds a captured object to a repository as Application / Screen / Element, making the application and screen when
     * they are new. An element of the same name is replaced only with replace: true. Returns the reference for the step.
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> addToRepository(Map<String, Object> b) throws IOException {
        String repoPath = String.valueOf(b.getOrDefault("repository", "")).strip();
        String app = String.valueOf(b.getOrDefault("application", "")).strip(), screen = String.valueOf(b.getOrDefault("screen", "")).strip(),
                name = b.get("name") instanceof String given ? given.strip() : "";
        for (String n : List.of(app, screen, name))
            if (n.isEmpty() || n.contains("/") || n.length() > 120) throw new OoaException("STUDIO.BAD_NAME", "Application, screen and element names are 1 to 120 characters, without /", "Use 1 to 120 characters without / in the name.");
        if (!(b.get("object") instanceof Map<?, ?> obj) || ObjectRepositories.isReference(obj))
            throw new OoaException("STUDIO.BAD_INPUT", "Give the captured object to keep in the repository", "Capture the object first, then keep it.");
        // a copy: the cached repository is not changed in place
        Map<String, Object> repo = (Map<String, Object>) json.parse(json.write(ObjectRepositories.read(ws.root, repoPath), false));
        List<Object> apps = (List<Object>) repo.computeIfAbsent("applications", k -> new ArrayList<>());
        Map<String, Object> a = named(apps, app, "screens");
        Map<String, Object> sc = named((List<Object>) a.get("screens"), screen, "elements");
        List<Object> els = (List<Object>) sc.get("elements");
        Map<String, Object> el = new LinkedHashMap<>();
        el.put("name", name); el.put("description", String.valueOf(b.getOrDefault("description", ""))); el.put("object", obj);
        int at = -1;
        for (int i = 0; i < els.size(); i++) if (els.get(i) instanceof Map<?, ?> m && name.equals(m.get("name"))) at = i;
        if (at >= 0 && !Boolean.TRUE.equals(b.get("replace")))
            throw new OoaException("STUDIO.EXISTS", "\"" + app + " / " + screen + " / " + name + "\" is already in the repository", "Choose another name, or replace it.");
        if (at >= 0) els.set(at, el); else els.add(el);
        Path p = ws.resolve(repoPath);
        Path tmp = p.resolveSibling("." + p.getFileName() + ".tmp");
        Files.writeString(tmp, json.write(repo, true));
        Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
        return Map.of("repository", repoPath, "element", app + "/" + screen + "/" + name);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> named(List<Object> list, String name, String childKey) {
        for (Object o : list) if (o instanceof Map<?, ?> m && name.equals(m.get("name"))) {
            Map<String, Object> mm = (Map<String, Object>) m;
            mm.computeIfAbsent(childKey, k -> new ArrayList<>());
            return mm;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name); m.put("description", ""); m.put(childKey, new ArrayList<>());
        list.add(m);
        return m;
    }

    private static Map<String, Object> dep(String name, String path, Map<String, Object> step) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("path", path);
        m.put("missing", path == null);
        m.put("step", String.valueOf(step.get("id")));
        return m;
    }

    /** Finds bots whose name, path, description, commands or variables match the query. */
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> search(String q) throws IOException {
        String needle = q.trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> out = new ArrayList<>();
        if (needle.length() < 2) return out;
        Map<String, String> names = new HashMap<>();
        for (Map<String, Object> m : registry.allManifests())
            for (Object a : (List<Object>) m.getOrDefault("actions", List.of()))
                names.put(m.get("id") + "/" + ((Map<String, Object>) a).get("id"), ((Map<String, Object>) a).get("name") + " " + m.get("name"));
        try (var st = Files.walk(ws.root, 12)) {
            for (Path p : st.filter(f -> f.getFileName().toString().endsWith(Workspace.BOT_SUFFIX)).toList()) {
                String rel = ws.root.relativize(p).toString().replace('\\', '/');
                if (rel.startsWith(".") || rel.contains("/.")) continue;
                List<String> why = new ArrayList<>();
                if (rel.toLowerCase(Locale.ROOT).contains(needle)) why.add("name");
                try {
                    Map<String, Object> f = (Map<String, Object>) json.parse(Files.readString(p));
                    if (String.valueOf(f.getOrDefault("description", "")).toLowerCase(Locale.ROOT).contains(needle)) why.add("description");
                    if (String.valueOf(f.getOrDefault("id", "")).toLowerCase(Locale.ROOT).contains(needle)) why.add("agent id");
                    for (Map<String, Object> step : com.oneofficeautomation.runner.Steps.walkFlow(f)) {
                        String a = String.valueOf(step.get("action"));
                        String name = names.getOrDefault(a, "");
                        if ((a + " " + name + " " + step.getOrDefault("description", "")).toLowerCase(Locale.ROOT).contains(needle)) { why.add("uses " + a); break; }
                    }
                    for (Object v : (List<Object>) f.getOrDefault("variables", List.of()))
                        if (String.valueOf(((Map<String, Object>) v).get("name")).toLowerCase(Locale.ROOT).contains(needle)) { why.add("variable " + ((Map<String, Object>) v).get("name")); break; }
                } catch (RuntimeException e) { /* unreadable bot: match by name only */ }
                if (!why.isEmpty()) out.add(Map.of("path", rel, "matches", why));
                if (out.size() >= 100) break;
            }
        }
        return out;
    }

    /**
     * The If builder's Test (T6): runs the condition once with sample values for the variables it uses, in a one-step
     * agent (If, then a true or false answer), so it is judged exactly as in a run. {condition, variables: [{name, type,
     * value}]} gives {result} or {error}.
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> testCondition(Map<String, Object> req) {
        List<Object> vars = new ArrayList<>();
        Map<String, Object> inputs = new LinkedHashMap<>();
        if (req.get("variables") instanceof List<?> l) for (Object o : l) {
            if (!(o instanceof Map<?, ?> v) || !(v.get("name") instanceof String n) || !n.matches("[A-Za-z_][A-Za-z0-9_]*") || n.equals("ooa_condition_result")) continue;
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("name", n);
            d.put("type", v.get("type") instanceof String t ? t : "Any");
            d.put("direction", "input");
            vars.add(d);
            if (v.containsKey("value")) inputs.put(n, v.get("value"));
        }
        vars.add(Map.of("name", "ooa_condition_result", "type", "Boolean", "direction", "output"));
        Map<String, Object> flow = new LinkedHashMap<>();
        flow.put("kind", "TaskBot"); flow.put("id", "condition_test"); flow.put("name", "Condition test");
        flow.put("variables", vars);
        Map<String, Object> ifStep = new LinkedHashMap<>();
        ifStep.put("id", "test"); ifStep.put("action", "core/if");
        ifStep.put("args", Map.of("condition", req.get("condition") == null ? false : req.get("condition")));
        ifStep.put("children", List.of(Map.of("id", "yes", "action", "core/set", "args", Map.of("variable", "ooa_condition_result", "value", true))));
        ifStep.put("else", List.of(Map.of("id", "no", "action", "core/set", "args", Map.of("variable", "ooa_condition_result", "value", false))));
        flow.put("steps", List.of(ifStep));
        try {
            RunResult r = runner(new EventSink.ListSink()).run(flow, inputs, new Runner.RunOptions().maxRunSeconds(30));
            if (!r.ok()) { Map<String, Object> m = r.toMap(); return Map.of("error", m.get("error") == null ? "The condition could not be checked" : m.get("error")); }
            return Map.of("result", Boolean.TRUE.equals(r.outputs().get("ooa_condition_result")));
        } catch (OoaException e) { return Map.of("error", e.toMap()); }
    }

    /** One configured Runner: repository, vault and bot invoker services (agents can call bots; nesting is limited). */
    Runner runner(EventSink sink) {
        BotInvoker invoker = (automationId, inputs) -> {
            if (DEPTH.get() >= 5) throw new OoaException("AGENT.TOO_DEEP", "Agents calling agents calling agents are nested too deeply", "Simplify the agent's tools.");
            DEPTH.set(DEPTH.get() + 1);
            try { return runner(new EventSink.ListSink()).run(new FolderRepository().get(automationId, "production"), inputs, new Runner.RunOptions().maxRunSeconds(600)); }
            finally { DEPTH.set(DEPTH.get() - 1); }
        };
        return Runner.builder(registry).sink(sink).workDir(workspace).schemaValidator(schema)
                .service("repository", new FolderRepository()).service("vault", new EnvVault()).service("bot_invoker", invoker)
                .principal(System.getProperty("user.name", "developer")).build();
    }

    /** Runs a bot file; only inputs the bot declares are passed (e.g. trigger_file, payload). */
    @SuppressWarnings("unchecked")
    RunResult runFile(String botPath, Map<String, Object> inputs) {
        try {
            Map<String, Object> flow = (Map<String, Object>) json.parse(Files.readString(ws.resolve(botPath)));
            Set<String> declared = new HashSet<>();
            for (Object v : (List<Object>) flow.getOrDefault("variables", List.of()))
                if (java.util.Arrays.asList("input", "in_out").contains(((Map<String, Object>) v).get("direction"))) declared.add(String.valueOf(((Map<String, Object>) v).get("name")));
            Map<String, Object> in = new LinkedHashMap<>();
            inputs.forEach((k, v) -> { if (declared.contains(k)) in.put(k, v); });
            return runner(new EventSink.ListSink()).run(flow, in, new Runner.RunOptions().maxRunSeconds(3600));
        } catch (IOException e) { throw new OoaException("STUDIO.NOT_FOUND", "Cannot read agent " + botPath + ": " + e.getMessage(), "Check that the agent file exists and is valid JSON."); }
    }

    /** Child bots (core/run_bot) resolve to any bot in the workspace with that automation id. */
    private final class FolderRepository implements AutomationRepository {
        @SuppressWarnings("unchecked")
        @Override public Map<String, Object> get(String automationId, Object version) {
            try (Stream<Path> s = Files.walk(workspace)) {
                for (Path p : s.filter(f -> f.toString().endsWith(Workspace.BOT_SUFFIX))
                        .filter(f -> !workspace.relativize(f).toString().startsWith(".")).toList()) {
                    Map<String, Object> f = (Map<String, Object>) json.parse(Files.readString(p));
                    if (automationId.equals(f.get("id"))) return f;
                }
            } catch (IOException e) { throw new OoaException("REPO.IO", e.getMessage(), "Check that the workspace folder may be written."); }
            throw new OoaException("REPO.NOT_FOUND", "Automation '" + automationId + "' not found in the workspace",
                    "Save the child agent anywhere in the workspace; its agent id must match.");
        }
    }

    /** Turns object recording on (a file) or off (null) in the browser toolkit, when that module is installed. */
    private static void recordObjects(String file) {
        try { Class.forName("com.oneofficeautomation.packages.browser.ObjectRecorder").getMethod("recordTo", String.class).invoke(null, file); }
        catch (ReflectiveOperationException e) { throw new OoaException("STUDIO.NO_BROWSER_MODULE", "The Browser module is not installed", "Add packages-browser to ooa.optionalModules in gradle.properties."); }
    }

    private Object body(HttpExchange ex) throws IOException {
        byte[] b = ex.getRequestBody().readNBytes(MAX_BODY + 1);
        if (b.length > MAX_BODY) throw new OoaException("STUDIO.TOO_LARGE", "Request body exceeds 5 MB", "Send less at a time (at most 5 MB).");
        String text = new String(b, StandardCharsets.UTF_8);
        return text.isBlank() ? null : json.parse(text);
    }

    private static String sessionCookie(HttpExchange ex) {
        String cookie = ex.getRequestHeaders().getFirst("Cookie");
        if (cookie != null) for (String c : cookie.split(";")) {
            String[] kv = c.trim().split("=", 2);
            if (kv.length == 2 && kv[0].equals(com.oneofficeautomation.controlroom.ControlRoomServer.COOKIE)) return kv[1];
        }
        return null;
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> q = new HashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw != null) for (String kv : raw.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0) q.put(java.net.URLDecoder.decode(kv.substring(0, i), StandardCharsets.UTF_8),
                    java.net.URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
        }
        return q;
    }

    private void sendJson(HttpExchange ex, int code, Object body) throws IOException {
        send(ex, code, "application/json; charset=utf-8", json.write(body, false));
    }

    private static void send(HttpExchange ex, int code, String type, String body) throws IOException {
        sendBytes(ex, code, type, body.getBytes(StandardCharsets.UTF_8));
    }

    /** Sends a reply body; a HEAD request gets the same status and headers without a body (HTTP does not allow one). */
    /**
     * Saved connections of this workspace (connections.json, read by local runs): a connector's address and settings
     * plus vault references for its secrets. GET lists them; PUT connections/NAME saves one; DELETE removes it.
     */
    @SuppressWarnings("unchecked")
    private void savedConnections(HttpExchange ex, String method, String name) throws IOException {
        Path file = workspace.resolve("connections.json");
        Map<String, Object> all = new TreeMap<>(Files.isRegularFile(file) && json.parse(Files.readString(file)) instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of());
        if (method.equals("GET") && name == null) {
            List<Map<String, Object>> out = new ArrayList<>();
            all.forEach((k, v) -> { Map<String, Object> c = new LinkedHashMap<>(); c.put("name", k); if (v instanceof Map<?, ?> vm) c.putAll((Map<String, Object>) vm); out.add(c); });
            sendJson(ex, 200, Map.of("connections", out));
            return;
        }
        if (name == null || !name.matches("^[" + com.oneofficeautomation.controlroom.repository.RepoNames.LETTERS + "][" + com.oneofficeautomation.controlroom.repository.RepoNames.LETTERS + " _.-]{0,79}$"))
            throw new OoaException("STUDIO.BAD_INPUT", "Connection names use letters, digits, spaces, _ . and - (up to 80)", "Example: ServiceNow production.");
        if (method.equals("DELETE")) {
            if (all.remove(name) == null) throw new OoaException("STUDIO.NOT_FOUND", "No saved connection '" + name + "'", "Check the connection's name in the workspace's saved connections.");
        } else if (method.equals("PUT")) {
            Map<String, Object> b = (Map<String, Object>) body(ex);
            String pkg = b.get("package") instanceof String s ? s.strip() : "";
            if (!pkg.matches("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$")) throw new OoaException("STUDIO.BAD_INPUT", "Choose the toolkit the connection is for", "Example: ooa.servicenow.");
            Map<String, Object> values = b.get("values") instanceof Map<?, ?> v ? (Map<String, Object>) v : Map.of();
            Map<String, Object> creds = b.get("credentials") instanceof Map<?, ?> v ? (Map<String, Object>) v : Map.of();
            for (var e : creds.entrySet())
                if (!(e.getValue() instanceof String ref) || !ref.matches("^[^/]{1,120}/[^/]{1,120}/[^/]{1,120}$"))
                    throw new OoaException("STUDIO.BAD_INPUT", "Credential '" + e.getKey() + "' must be a vault reference folder/credential/attribute", "Secrets are never stored in a connection.");
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("package", pkg);
            if (b.get("description") instanceof String d && !d.isBlank()) c.put("description", d.strip());
            c.put("values", values); c.put("credentials", creds);
            all.put(name, c);
        } else { send(ex, 405, "text/plain", "Method not allowed"); return; }
        Files.writeString(file, json.write(all, true), StandardCharsets.UTF_8);
        sendJson(ex, 200, Map.of("ok", true));
    }

    static void writeBody(HttpExchange ex, int status, byte[] b) throws IOException {
        if ("HEAD".equalsIgnoreCase(ex.getRequestMethod())) { ex.sendResponseHeaders(status, -1); ex.close(); return; }
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(b); }
    }

    private static void sendBytes(HttpExchange ex, int code, String type, byte[] b) throws IOException {
        sendBytes(ex, code, type, b, "default-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self'; frame-ancestors 'none'");
    }

    private static void sendBytes(HttpExchange ex, int code, String type, byte[] b, String policy) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.getResponseHeaders().set("Content-Security-Policy", policy);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        writeBody(ex, code, b);
    }
}
