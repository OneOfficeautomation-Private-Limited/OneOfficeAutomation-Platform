package com.oneofficeautomation.modules.lowcode;

import java.util.Map;

/**
 * A type of field on an app's page (upgrade A8/A24, 20 Dec 2026), kept in the {@link AppRegistry}: what a field of
 * this type must have when the app is saved, and what a value sent for it may be when a button is pressed. The server
 * checks every value again; the browser's checks are only a help to the person.
 */
public interface AppFieldType {
    /** The stored type, such as email. */
    String type();

    /** Its name for people, such as "E-mail address". */
    String label();

    /** Checks a field of this type at save (its settings); throws OoaException (CR.BAD_INPUT) to refuse it. */
    default void check(Map<String, Object> field) { }

    /**
     * A value sent for the field, made into what the app's actions get (a number stays a number); throws OoaException
     * (APP.FIELD) when it is not one. Never called with an empty value.
     */
    default Object value(Map<String, Object> field, Object raw) { return raw; }

    /** True when people never type the value (hidden, calculated): the server fills it in. */
    default boolean filledByServer() { return false; }
}
