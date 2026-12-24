package com.oneofficeautomation.cli;

import com.oneofficeautomation.sdk.OoaException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * A save never replaces a file that changed since the page read it (upgrade review, 23 Dec 2026, item 3): another
 * window, a coding assistant or a shared folder may have written it. The page gets the file's hash when it reads an item
 * and sends it back with the save (base); when the file is another one by then, the save is refused and the page lets the
 * person compare and choose. A save without a base (an older page, a script) is taken as before.
 */
final class SaveGuard {
    private final Workspace ws;
    SaveGuard(Workspace ws) { this.ws = ws; }

    interface Write { void run() throws IOException; }

    /** Writes the item when its file is still the one the page read; returns the hash of what is there now. */
    synchronized String save(String path, String base, String next, Write write) throws IOException {
        Path p = ws.resolve(path);
        // a file that is gone is written again: that keeps the person's work, and replaces nobody's
        if (base != null && !base.isBlank() && Files.isRegularFile(p)) {
            byte[] now = Files.readAllBytes(p);
            if (!base.equals(Drafts.hash(now)) && (next == null || !Arrays.equals(now, next.getBytes(StandardCharsets.UTF_8))))
                throw new OoaException("STUDIO.CHANGED_ELSEWHERE", path + " was changed outside this window since it was opened",
                        "Compare the two and choose which one to keep.");
        }
        write.run();
        return Drafts.hash(Files.readAllBytes(p));
    }

    /** The hash of each item's file now; one that is gone or outside the workspace is left out. */
    Map<String, Object> hashes(List<?> paths) throws IOException {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Object o : paths) {
            Path p;
            try { p = ws.resolve(String.valueOf(o)); } catch (OoaException outside) { continue; }
            if (Files.isRegularFile(p)) out.put(String.valueOf(o), Drafts.hash(Files.readAllBytes(p)));
        }
        return out;
    }
}
