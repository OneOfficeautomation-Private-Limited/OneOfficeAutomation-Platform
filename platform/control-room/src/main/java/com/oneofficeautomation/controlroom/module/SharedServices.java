package com.oneofficeautomation.controlroom.module;

import com.oneofficeautomation.controlroom.ControlRoom.User;

import java.util.List;
import java.util.Map;

/**
 * Services one part of One CommandCenter offers the others through {@link ModuleContext#provide} and
 * {@link ModuleContext#service} (Apps A10b, 20 Dec 2026). The kernel publishes these interfaces; the part that owns the
 * work offers an object of the type, and a module that uses it asks for it by type and gets null when the owner is not
 * running here. So a module never depends on another module's classes, and switching the owner off only makes the
 * service unavailable.
 */
public final class SharedServices {
    private SharedServices() {}

    /** Starts a workflow (offered by the orchestration module). */
    @FunctionalInterface
    public interface WorkflowStarter {
        /**
         * Starts the workflow at path as the person, with its start data and an optional reference (such as an order
         * number); the person's rights on the workflow apply. Returns the workflow run ({id, status, ...}).
         */
        Map<String, Object> start(User by, String path, Map<String, Object> data, String reference, String ip);
    }

    /** Sends documents to Document Automation processes (offered by the document automation module). */
    public interface DocumentIntake {
        /** The processes the person may see: id, name, folder, status (live or draft). */
        List<Map<String, Object>> processes(User by);

        /**
         * Sends one file to a live process (by name or id) as the person; source says where it came from, such as
         * "app:Orders". Returns {document_id, process, process_id, status}; the document is read in the background.
         */
        Map<String, Object> submit(User by, String process, String fileName, byte[] content, String source, String ip);
    }

    /** Answers Task inbox tasks (offered by the kernel). */
    @FunctionalInterface
    public interface TaskAnswers {
        /**
         * Completes a task as the person, by the inbox's own rules (only who may act on it; an approval is approved or
         * rejected, a form's answers are checked against the form). Returns the task as completed.
         */
        Map<String, Object> answer(User by, String taskId, String outcome, Map<String, Object> answers, String comment, String ip);
    }
}
