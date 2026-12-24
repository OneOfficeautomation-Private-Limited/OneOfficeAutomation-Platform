package com.oneofficeautomation.controlroom.module;

import com.oneofficeautomation.controlroom.ControlRoom.User;

import java.util.List;
import java.util.Map;

/**
 * A kernel contract (AI building blocks upgrade B24, 21 Dec 2026): a module that keeps records (the data store) offers
 * them to other modules through this, so a knowledge base can be filled from an entity's records without one module
 * depending on another. Found with ctx.service(RecordSource.class); null when no module offers it (then knowledge
 * bases simply have no records sources). Each call checks the person's own permissions.
 */
public interface RecordSource {
    /** The entities the person may read: {name, description, records}. */
    List<Map<String, Object>> entities(User by);

    /** Up to max records of an entity, each as {id, fields...}, newest first; CR.NOT_FOUND for an unknown entity. */
    List<Map<String, Object>> records(User by, String entity, int max);
}
