package com.oneofficeautomation.cli;

import com.oneofficeautomation.agent.Network;
import com.oneofficeautomation.sdk.JsonLite;
import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.function.UnaryOperator;

/**
 * {@code ooa repo}: One CommandCenter's agent repository from a build pipeline or a coding agent (Phase 4.1), with an
 * API key, best a Repository-only one (My account > Your API keys):
 * <pre>
 *   ooa repo list [--folder F] [--search Q]
 *   ooa repo versions PATH
 *   ooa repo get PATH [--version latest|production|N|LABEL] [--out FILE]
 *   ooa repo checkout PATH [--out FILE]
 *   ooa repo checkin FILE --path PATH --comment TEXT [--live]
 *   ooa repo undo-checkout PATH
 *   ooa repo analyze FILE|PATH [--version V] [--path PATH]
 *   ooa repo promote PATH --version N --comment TEXT
 * </pre>
 * The key comes from an environment variable only (OOA_API_KEY, or the one --key-env names), never from a file or the
 * command line; the address from --url or OOA_URL. --ca and --proxy work as for the runner. Every command takes --json
 * for scripts. Exit codes: 0 done; 1 problems found (code analysis errors, a file that does not validate) or wrong use;
 * 2 refused or failed (the server said no, or could not be reached).
 */
final class RepoCommand {
    private RepoCommand() { }

    /** Where environment variables are read; tests give their own. */
    static UnaryOperator<String> env = System::getenv;

    static final String KEY_ENV = "OOA_API_KEY", URL_ENV = "OOA_URL";

    /** Server codes that mean "the agent has problems", not "refused": exit 1, with the problems shown. */
    private static final Set<String> PROBLEMS = Set.of("CR.INVALID_BOT", "CR.POLICY_VIOLATION");
    /** Codes of a command line that cannot work as given (no address, no key, a file that is not JSON): exit 1. */
    private static final Set<String> WRONG_USE = Set.of("CLI.BAD_INPUT", "CLI.NO_KEY");

    /** The commands, with their options. */
    static void add(OoaCli c) {
        c.group("repo", "One CommandCenter's agent repository from a build pipeline, with an API key from the environment (OOA_API_KEY).");
        common(c.command("repo list", "List the agents you may see.", a -> run("list", a))
            .opt("--folder", "FOLDER", "Only agents in this folder and below.")
            .opt("--search", "TEXT", "Only agents whose path, id or description holds this text."));
        common(c.command("repo versions", "List an agent's versions, newest first, with their labels.", a -> run("versions", a))
            .param("PATH", "The agent's repository path, such as \"Finance/Invoice intake.flow.json\".", "1"));
        common(c.command("repo get", "Read one version of an agent, without checking it out.", a -> run("get", a))
            .param("PATH", "The agent's repository path.", "1")
            .opt("--version", "V", "latest (default), production, a version number or a version label.")
            .opt("--out", "FILE", "Write the agent file here instead of printing it."));
        common(c.command("repo checkout", "Check an agent out (it is locked for you) and write its latest version to a file.", a -> run("checkout", a))
            .param("PATH", "The agent's repository path.", "1")
            .opt("--out", "FILE", "The file to write (default: the agent's file name in this folder)."));
        common(c.command("repo checkin", "Check an agent file in as a new version; checks it out first when nobody else has it.", a -> run("checkin", a))
            .param("FILE", "The agent file (*.flow.json).", "1")
            .required("--path", "PATH", "The agent's repository path, such as \"Finance/Invoice intake.flow.json\".")
            .required("--comment", "TEXT", "What changed, for the version history.")
            .flag("--live", "Make the new version the live one (a go-live request when approval is on). A new agent's first version is always live."));
        common(c.command("repo undo-checkout", "Give back a check-out without checking anything in.", a -> run("undo-checkout", a))
            .param("PATH", "The agent's repository path.", "1"));
        common(c.command("repo analyze", "Check an agent against its folder's code-analysis rules; exit code 1 when a rule set to error is broken.", a -> run("analyze", a))
            .param("FILE|PATH", "An agent file on this computer, or an agent's repository path.", "1")
            .opt("--version", "V", "For a repository path: latest (default), production, a version number or a label.")
            .opt("--path", "PATH", "For a file: the repository path it will be checked in at, so that folder's rules apply."));
        common(c.command("repo promote", "Make a version the live one; with approval on, it becomes a go-live request.", a -> run("promote", a))
            .param("PATH", "The agent's repository path.", "1")
            .required("--version", "N", "The version to make live.")
            .required("--comment", "TEXT", "Why, for the approver and the audit trail."));
    }

    private static OoaCli.Cmd common(OoaCli.Cmd c) {
        return c.opt("--url", "URL", "One CommandCenter's address, such as https://commandcenter:8720 (default: the OOA_URL environment variable).")
            .opt("--key-env", "VAR", "The environment variable holding the API key (default OOA_API_KEY). The key is never given on the command line.")
            .opt("--ca", "FILE", "A certificate to trust for One CommandCenter (its own, or the company's CA).")
            .opt("--proxy", "PROXY", "system (default), none, or http://host:port.")
            .flag("--json", "Print the result as JSON, for scripts.");
    }

    /** Runs one command; errors become an exit code (1 or 2) and a message, as JSON with --json. */
    static int run(String verb, OoaCli.Args a) {
        boolean json = a.has("json");
        try {
            Server s = connect(a.o());
            return switch (verb) {
                case "list" -> list(s, a, json);
                case "versions" -> versions(s, a, json);
                case "get" -> get(s, a, json, false);
                case "checkout" -> get(s, a, json, true);
                case "checkin" -> checkin(s, a, json);
                case "undo-checkout" -> undo(s, a, json);
                case "analyze" -> analyze(s, a, json);
                case "promote" -> promote(s, a, json);
                default -> throw new IllegalArgumentException(verb);
            };
        } catch (OoaException e) {
            int code = WRONG_USE.contains(e.code()) || PROBLEMS.contains(e.code()) ? 1 : 2;
            if (json) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("code", e.code()); err.put("message", e.getMessage());
                if (e.suggestedFix() != null) err.put("suggestedFix", e.suggestedFix());
                if (e.details() != null) err.put("details", e.details());
                System.out.println(JsonLite.write(Map.of("ok", false, "error", err)));
            } else {
                System.err.println("error: " + e);
                if (e.details() != null && e.details().get("problems") instanceof List<?> problems)
                    for (Object p : problems) if (p instanceof Map<?, ?> m) System.err.println("  [" + (m.get("stepId") != null ? m.get("stepId") : m.get("path")) + "] " + m.get("message"));
                if (e.details() != null && e.details().get("violations") instanceof List<?> found)
                    for (Object p : found) if (p instanceof Map<?, ?> m) System.err.println("  " + String.valueOf(m.get("severity")).toUpperCase(Locale.ROOT) + "  " + (m.get("step") == null ? "" : "[" + m.get("step") + "] ") + m.get("message") + "  (" + m.get("rule") + ")");
            }
            return code;
        } catch (IOException e) {
            // a file of this computer that cannot be read or written
            String msg = "Cannot use the file: " + e.getMessage();
            if (json) System.out.println(JsonLite.write(Map.of("ok", false, "error", Map.of("code", "CLI.BAD_INPUT", "message", msg))));
            else System.err.println("error: [CLI.BAD_INPUT] " + msg);
            return 1;
        }
    }

    // ------------------------------------------------------------------ the commands

    @SuppressWarnings("unchecked")
    static int list(Server s, OoaCli.Args a, boolean json) {
        StringBuilder q = new StringBuilder("repo?q=").append(enc(a.o().getOrDefault("search", "")));
        if (a.has("folder")) q.append("&folder=").append(enc(a.get("folder")));
        List<Object> bots = (List<Object>) ((Map<String, Object>) s.call("GET", q.toString(), null)).getOrDefault("bots", List.of());
        if (json) { print(Map.of("ok", true, "agents", bots)); return 0; }
        System.out.printf("%-50s %7s %5s  %s%n", "PATH", "LATEST", "LIVE", "CHECKED OUT BY");
        for (Object o : bots) {
            Map<String, Object> b = (Map<String, Object>) o;
            System.out.printf("%-50s %7s %5s  %s%n", b.get("path"), "v" + b.get("latest_version"), b.get("production_version") == null ? "-" : "v" + b.get("production_version"),
                b.get("locked_by") == null ? "" : b.get("locked_by"));
        }
        System.out.println(bots.size() + " agent(s)");
        return 0;
    }

    @SuppressWarnings("unchecked")
    static int versions(Server s, OoaCli.Args a, boolean json) {
        String path = a.pos(0);
        List<Object> list = (List<Object>) ((Map<String, Object>) s.call("GET", "repo/versions?path=" + enc(path), null)).getOrDefault("versions", List.of());
        if (json) { print(Map.of("ok", true, "path", path, "versions", list)); return 0; }
        System.out.printf("%-8s %-16s %-14s %-20s %s%n", "VERSION", "LABELS", "BY", "WHEN", "WHAT CHANGED");
        for (Object o : list) {
            Map<String, Object> v = (Map<String, Object>) o;
            System.out.printf("%-8s %-16s %-14s %-20s %s%n", "v" + v.get("version"), String.join(",", ((List<Object>) v.getOrDefault("labels", List.of())).stream().map(String::valueOf).toList()),
                v.get("author"), String.valueOf(v.get("created")).replace("T", " ").replaceAll("\\.\\d+Z?$", ""), v.getOrDefault("comment", ""));
        }
        return 0;
    }

    /** get (read only) or checkout (locks it, then writes the file). */
    @SuppressWarnings("unchecked")
    static int get(Server s, OoaCli.Args a, boolean json, boolean checkout) throws IOException {
        String path = a.pos(0);
        Map<String, Object> r = checkout ? (Map<String, Object>) s.call("POST", "repo/checkout", Map.of("path", path))
                : (Map<String, Object>) s.call("GET", "repo/bot?path=" + enc(path) + "&version=" + enc(a.o().getOrDefault("version", "latest")), null);
        String text = Ooa.codec().write(r.get("flow"), true);
        Path out = a.has("out") ? Path.of(a.get("out")) : checkout ? Path.of(path.substring(path.lastIndexOf('/') + 1)) : null;
        if (out != null) {
            if (out.toAbsolutePath().getParent() != null) Files.createDirectories(out.toAbsolutePath().getParent());
            Files.writeString(out, text + System.lineSeparator(), StandardCharsets.UTF_8);
        }
        if (json) {
            Map<String, Object> m = new LinkedHashMap<>(Map.of("ok", true, "path", path, "version", r.get("version")));
            if (checkout) m.put("checked_out", true);
            if (out != null) m.put("file", out.toString()); else m.put("flow", r.get("flow"));
            print(m);
        } else if (out == null) System.out.println(text);
        else System.out.println((checkout ? "Checked out " : "Wrote ") + path + " v" + r.get("version") + " to " + out + (checkout ? "; it is locked for you until you check it in or undo the check-out." : "."));
        return 0;
    }

    /**
     * Q2: checks the agent out and in again in one go when nobody else has it checked out (refused when someone else
     * does). An agent with no live version goes live, as in Studio. A check-out it made itself is given back when the
     * check-in is refused, so no lock is left behind.
     */
    @SuppressWarnings("unchecked")
    static int checkin(Server s, OoaCli.Args a, boolean json) throws IOException {
        String path = a.get("path");
        Map<String, Object> flow;
        try { flow = (Map<String, Object>) Ooa.codec().parse(Files.readString(Path.of(a.pos(0)), StandardCharsets.UTF_8)); }
        catch (RuntimeException e) { throw new OoaException("CLI.BAD_INPUT", a.pos(0) + " is not an agent file (JSON): " + e.getMessage(), "Check the file with ooa validate."); }
        String me = String.valueOf(((Map<String, Object>) s.call("GET", "auth/me", null)).get("username"));
        Map<String, Object> agent = find(s, path);
        boolean lockedHere = false;
        if (agent != null) {
            Object by = agent.get("locked_by");
            if (by != null && !me.equals(by))
                throw new OoaException("CR.LOCKED", "Checked out by " + by + " since " + agent.get("locked_at"), "Ask them to check it in, or an administrator to undo the check-out.");
            if (by == null) { s.call("POST", "repo/checkout", Map.of("path", path)); lockedHere = true; }
        }
        boolean live = a.has("live") || agent == null || agent.get("production_version") == null;
        Map<String, Object> r;
        try {
            r = (Map<String, Object>) s.call("POST", "repo/checkin", Map.of("path", path, "flow", flow, "comment", a.get("comment"), "production", live));
        } catch (OoaException e) {
            if (lockedHere) try { s.call("POST", "repo/undo-checkout", Map.of("path", path)); } catch (OoaException ignored) { /* the refusal is what matters */ }
            throw e;
        }
        boolean request = r.get("production_request") != null;
        if (json) {
            Map<String, Object> m = new LinkedHashMap<>(Map.of("ok", true, "path", path, "version", r.get("version"), "created", Boolean.TRUE.equals(r.get("created")), "live", live && !request));
            if (request) m.put("production_request", r.get("production_request"));
            print(m);
        } else System.out.println("Checked in " + path + " as version " + r.get("version")
                + (request ? "; it waits for approval before it goes live." : live ? "; it is now the live version." : "; the live version is unchanged."));
        return 0;
    }

    static int undo(Server s, OoaCli.Args a, boolean json) {
        s.call("POST", "repo/undo-checkout", Map.of("path", a.pos(0)));
        if (json) print(Map.of("ok", true, "path", a.pos(0)));
        else System.out.println("Check-out of " + a.pos(0) + " undone; others can check it out again.");
        return 0;
    }

    /** A file is analysed as it is (with --path, against that folder's rules); a repository path as stored. */
    @SuppressWarnings("unchecked")
    static int analyze(Server s, OoaCli.Args a, boolean json) throws IOException {
        String what = a.pos(0);
        Path file = Path.of(what);
        Map<String, Object> body = new LinkedHashMap<>();
        if (Files.isRegularFile(file)) {
            try { body.put("flow", Ooa.codec().parse(Files.readString(file, StandardCharsets.UTF_8))); }
            catch (RuntimeException e) { throw new OoaException("CLI.BAD_INPUT", what + " is not an agent file (JSON): " + e.getMessage(), "Check the file with ooa validate."); }
            if (a.has("path")) body.put("path", a.get("path"));
        } else {
            body.put("path", what);
            body.put("version", a.o().getOrDefault("version", "latest"));
        }
        Map<String, Object> r = (Map<String, Object>) s.call("POST", "repo/analyze", body);
        int errors = r.get("errors") instanceof Number n ? n.intValue() : 0;
        if (json) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("ok", errors == 0);
            print(m);
        } else {
            for (Object o : (List<Object>) r.getOrDefault("violations", List.of())) {
                Map<String, Object> v = (Map<String, Object>) o;
                System.out.println("  " + String.valueOf(v.get("severity")).toUpperCase(Locale.ROOT) + "  " + (v.get("step") == null ? "" : "[" + v.get("step") + "] ") + v.get("message") + "  (" + v.get("rule") + ")");
            }
            System.out.println(what + ": " + errors + " error(s), " + r.get("warnings") + " warning(s)" + (r.get("policy") != null ? ", rules: " + r.get("policy") : ""));
        }
        return errors == 0 ? 0 : 1;
    }

    @SuppressWarnings("unchecked")
    static int promote(Server s, OoaCli.Args a, boolean json) {
        String path = a.pos(0);
        int version;
        try { version = Integer.parseInt(a.get("version").trim().replaceFirst("^v", "")); }
        catch (NumberFormatException e) { throw new OoaException("CLI.BAD_INPUT", "--version is a version number, not " + a.get("version"), "Give the number of the version to make live, such as --version 4."); }
        Map<String, Object> r = (Map<String, Object>) s.call("POST", "repo/production", Map.of("path", path, "version", version, "comment", a.get("comment")));
        Object request = r.get("production_request");
        if (json) {
            Map<String, Object> m = new LinkedHashMap<>(Map.of("ok", true, "path", path, "version", version, "live", request == null));
            if (request != null) m.put("production_request", request);
            print(m);
        } else System.out.println(request == null ? "v" + version + " of " + path + " is now the live version."
                : "Asked for v" + version + " of " + path + " to go live; it waits for approval" + (request instanceof Map<?, ?> rq && rq.get("id") != null ? " (request " + rq.get("id") + ")." : "."));
        return 0;
    }

    /** The agent at exactly this path, or null when the repository has none (a new agent). */
    @SuppressWarnings("unchecked")
    static Map<String, Object> find(Server s, String path) {
        for (Object o : (List<Object>) ((Map<String, Object>) s.call("GET", "repo?q=" + enc(path), null)).getOrDefault("bots", List.of()))
            if (o instanceof Map<?, ?> b && path.equals(b.get("path"))) return (Map<String, Object>) b;
        return null;
    }

    // ------------------------------------------------------------------ the connection

    /** One CommandCenter's address, the key and a client with the trusted certificates and proxy. */
    record Server(String base, String key, HttpClient http) {
        /** One call to /api/PATH; a refusal becomes an OoaException with the server's code and message. */
        @SuppressWarnings("unchecked")
        Object call(String method, String path, Object body) {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "/api/" + path)).timeout(Duration.ofSeconds(120))
                .header("Authorization", "Bearer " + key).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(JsonLite.write(body)));
            HttpResponse<String> r;
            try { r = http.send(b.build(), HttpResponse.BodyHandlers.ofString()); }
            catch (IOException e) {
                throw new OoaException("CLI.UNREACHABLE", "Cannot reach One CommandCenter at " + base + (e.getMessage() == null ? "" : ": " + e.getMessage()),
                    "Check --url (or OOA_URL), the network and --proxy; for a company certificate give --ca.");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new OoaException("CLI.UNREACHABLE", "Interrupted while waiting for One CommandCenter", "Run the command again.");
            }
            Object json;
            try { json = r.body().isBlank() ? Map.of() : JsonLite.parse(r.body()); }
            catch (RuntimeException e) {
                throw new OoaException("CLI.BAD_RESPONSE", "One CommandCenter answered HTTP " + r.statusCode() + " without JSON", "Check the address; a proxy or another web server may have answered.");
            }
            if (r.statusCode() / 100 != 2) {
                Map<String, Object> err = json instanceof Map<?, ?> m && m.get("error") instanceof Map<?, ?> e ? (Map<String, Object>) e : Map.of();
                String code = err.get("code") == null ? "CLI.BAD_RESPONSE" : String.valueOf(err.get("code"));
                throw new OoaException(code, String.valueOf(err.getOrDefault("message", "HTTP " + r.statusCode())),
                    err.get("suggestedFix") == null ? null : String.valueOf(err.get("suggestedFix")), false, err.get("details") instanceof Map<?, ?> d ? (Map<String, Object>) d : null);
            }
            return json;
        }
    }

    static Server connect(Map<String, String> o) {
        String url = o.containsKey("url") ? o.get("url") : env.apply(URL_ENV);
        if (url == null || url.isBlank())
            throw new OoaException("CLI.BAD_INPUT", "Say which One CommandCenter to use", "Give --url https://commandcenter:8720, or set the environment variable OOA_URL.");
        url = url.strip().replaceAll("/+$", "");
        if (!url.matches("^https?://[A-Za-z0-9.\\-:\\[\\]]+(/.*)?$"))
            throw new OoaException("CLI.BAD_INPUT", "Not a web address: " + url, "Give One CommandCenter's address, such as https://commandcenter:8720.");
        String var = o.getOrDefault("key-env", KEY_ENV);
        String key = env.apply(var);
        if (key == null || key.isBlank())
            throw new OoaException("CLI.NO_KEY", "No API key in the environment variable " + var,
                "Make a key in One CommandCenter (My account > Your API keys; Repository only for a pipeline), keep it in your pipeline's secret store and give it to the command as " + var + ".");
        String proxy = o.getOrDefault("proxy", "system");
        Network net;
        try { net = new Network(o.containsKey("ca") ? Path.of(o.get("ca")) : null, proxy, null, null); }
        catch (OoaException e) { throw new OoaException("CLI.BAD_INPUT", "The proxy is system, none or http://host:port, not " + proxy, "Give --proxy system, none or http://host:port."); }
        if (net.viaWindows()) throw new OoaException("CLI.BAD_INPUT", "ooa repo cannot sign in to a proxy with Windows sign-in", "Give --proxy system, none or http://host:port.");
        HttpClient.Builder b = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15));
        net.apply(b, url);
        return new Server(url, key.strip(), b.build());
    }

    static String enc(String s) { return ControlRoomLink.enc(s == null ? "" : s); }

    private static void print(Map<String, Object> m) { System.out.println(JsonLite.write(m)); }
}
