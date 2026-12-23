package com.oneofficeautomation.cli;

import com.oneofficeautomation.sdk.JsonLite;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Upgrade review item 4 (23 Dec 2026): one broken trigger never costs the others. */
@SuppressWarnings("unchecked")
class TriggersKeptTest {
    @TempDir Path root;
    private final HttpClient http = HttpClient.newHttpClient();

    private String start() throws Exception {
        int port = StudioControlRoomTest.freePort();
        new StudioServer(root, port, Path.of("/nonexistent")).start();
        return "http://127.0.0.1:" + port;
    }
    private Map<String, Object> call(String base, String method, String route, Object body) throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/api/" + route)).header("Content-Type", "application/json").header("X-OOA-Request", "1")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(JsonLite.write(body))).build(), HttpResponse.BodyHandlers.ofString());
        return (Map<String, Object>) JsonLite.parse(r.body());
    }
    private void agent(String path) throws Exception {
        Files.createDirectories(root.resolve(path).getParent());
        Files.writeString(root.resolve(path), "{\"kind\":\"TaskBot\",\"id\":\"a\",\"name\":\"a\",\"variables\":[],\"steps\":[]}");
    }
    private static Map<String, Object> daily(String id, String bot) { return new LinkedHashMap<>(Map.of("id", id, "bot", bot, "type", "schedule", "daily_at", "03:0" + id.length(), "enabled", true)); }
    private Map<String, Map<String, Object>> list(String base) throws Exception { return byId(call(base, "GET", "triggers", null)); }
    private static Map<String, Map<String, Object>> byId(Map<String, Object> answer) {
        return ((List<Map<String, Object>>) answer.get("triggers")).stream().collect(Collectors.toMap(t -> (String) t.get("id"), t -> t));
    }
    private Set<String> onDisk() throws Exception {
        return ((List<Map<String, Object>>) JsonLite.parse(Files.readString(root.resolve("triggers.json")))).stream().map(t -> (String) t.get("id")).collect(Collectors.toSet());
    }

    @Test void aBrokenTriggerStaysAndTheOthersStillLoad() throws Exception {
        agent("Finance/Good.flow.json");
        Files.writeString(root.resolve("triggers.json"), JsonLite.write(List.of(daily("good", "Finance/Good.flow.json"), daily("gone", "Finance/Gone.flow.json"))));
        String base = start();
        assertEquals(Set.of("good", "gone"), list(base).keySet());
        assertNull(list(base).get("good").get("problem"));
        assertEquals("TRIGGER.BAD_BOT", ((Map<String, Object>) list(base).get("gone").get("problem")).get("code"));
        assertEquals("TRIGGER.BAD_BOT", ((Map<String, Object>) call(base, "POST", "triggers/gone/run", null).get("error")).get("code"));

        // adding, changing and deleting one leaves the others, the broken one too, and its problem is not written
        call(base, "PUT", "triggers/new", daily("new", "Finance/Good.flow.json"));
        assertEquals(Set.of("good", "gone", "new"), onDisk());
        Map<String, Object> off = daily("good", "Finance/Good.flow.json");
        off.put("enabled", false);
        assertEquals(false, byId(call(base, "PUT", "triggers/good", off)).get("good").get("enabled"));
        call(base, "DELETE", "triggers/new", null);
        assertEquals(Set.of("good", "gone"), onDisk());
        assertFalse(Files.readString(root.resolve("triggers.json")).contains("problem"));
        // a new mistake is refused
        assertEquals("TRIGGER.BAD_BOT", ((Map<String, Object>) call(base, "PUT", "triggers/x", daily("x", "Finance/Gone.flow.json")).get("error")).get("code"));
        // a page from before this change sends the whole list: the broken one it was given may stay in it
        List<Object> whole = new ArrayList<>(list(base).values());
        assertEquals(Set.of("good", "gone"), byId(call(base, "PUT", "triggers", whole)).keySet());

        // the agent is back: the trigger works again by itself (the next look is within 20 seconds)
        agent("Finance/Gone.flow.json");
        assertTrue(StudioServerRoutesTest.waitFor(() -> list(base).get("gone").get("problem") == null, 30_000));
    }

    @Test void aTriggerAddedByAnotherWindowIsKept() throws Exception {
        agent("A.flow.json");
        String base = start();
        call(base, "PUT", "triggers/one", daily("one", "A.flow.json"));
        Files.writeString(root.resolve("triggers.json"), JsonLite.write(List.of(daily("one", "A.flow.json"), daily("other", "A.flow.json"))));
        call(base, "PUT", "triggers/two", daily("two", "A.flow.json"));
        assertEquals(Set.of("one", "other", "two"), onDisk());
    }

    @Test void aFileThatCannotBeReadIsKeptAside() throws Exception {
        agent("A.flow.json");
        String broken = "[{\"id\":\"one\", oops";
        Files.writeString(root.resolve("triggers.json"), broken);
        String base = start();
        assertEquals(Set.of(), list(base).keySet());
        call(base, "PUT", "triggers/two", daily("two", "A.flow.json"));
        assertEquals(Set.of("two"), onDisk());
        try (var files = Files.list(root)) {
            Path copy = files.filter(p -> p.getFileName().toString().startsWith("triggers-unreadable-")).findFirst().orElseThrow();
            assertEquals(broken, Files.readString(copy));
        }
    }

    @Test void triggersFollowARenamedAgentAndAMovedFolder() throws Exception {
        agent("Finance/Check.flow.json");
        Files.createDirectories(root.resolve("Finance/In"));
        Files.createDirectories(root.resolve("Team"));
        String base = start();
        call(base, "PUT", "triggers/t", daily("t", "Finance/Check.flow.json"));
        call(base, "PUT", "triggers/f", Map.of("id", "f", "bot", "Finance/Check.flow.json", "type", "file", "folder", "Finance/In"));
        call(base, "POST", "files/rename", Map.of("path", "Finance/Check.flow.json", "name", "Check 2"));
        assertEquals("Finance/Check 2.flow.json", list(base).get("t").get("bot"));
        call(base, "POST", "files/move", Map.of("path", "Finance", "to", "Team"));
        assertEquals("Team/Finance/Check 2.flow.json", list(base).get("t").get("bot"));
        assertEquals("Team/Finance/In", list(base).get("f").get("folder"));
        assertTrue(list(base).values().stream().allMatch(t -> t.get("problem") == null), String.valueOf(list(base)));
    }

    @Test void oneMissingFolderDoesNotStopTheOthersFromWatching() throws Exception {
        agent("A.flow.json");
        Files.createDirectories(root.resolve("in"));
        Files.writeString(root.resolve("triggers.json"), JsonLite.write(List.of(
                Map.of("id", "lost", "bot", "A.flow.json", "type", "file", "folder", "not-there", "enabled", true),
                Map.of("id", "ok", "bot", "A.flow.json", "type", "file", "folder", "in", "enabled", true))));
        String base = start();
        assertEquals("TRIGGER.BAD_FOLDER", ((Map<String, Object>) list(base).get("lost").get("problem")).get("code"));
        Files.writeString(root.resolve("in/x.txt"), "x");
        assertTrue(StudioServerRoutesTest.waitFor(() -> ((List<Map<String, Object>>) call(base, "GET", "triggers", null).get("log")).stream()
                .anyMatch(e -> "ok".equals(e.get("trigger")) && "success".equals(e.get("status"))), 15_000));
    }
}
