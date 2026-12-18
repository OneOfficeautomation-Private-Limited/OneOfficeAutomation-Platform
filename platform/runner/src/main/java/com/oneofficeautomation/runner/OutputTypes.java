package com.oneofficeautomation.runner;

import com.oneofficeautomation.sdk.OoaType;

import java.util.EnumSet;
import java.util.Set;

/**
 * RU-043: whether a command output of one type can be stored in a variable of another, as Values.coerce decides when
 * the step runs. Only pairs coerce always refuses are named, so validate never refuses an agent that would run: a Table
 * goes into a Dictionary (it is one), a List of rows into a Table, a text into a Number when it reads as one.
 */
final class OutputTypes {
    private OutputTypes() {}

    private static final Set<OoaType> SCALAR = EnumSet.of(OoaType.STRING, OoaType.NUMBER, OoaType.BOOLEAN, OoaType.DATETIME, OoaType.TIME, OoaType.TIMESPAN);
    private static final Set<OoaType> STRUCTURE = EnumSet.of(OoaType.LIST, OoaType.DICTIONARY, OoaType.RECORD, OoaType.TABLE);

    /** True when every value of the output's type is refused by a variable of the given type. */
    static boolean refused(OoaType output, OoaType variable) {
        if (output == variable || output == OoaType.ANY || variable == OoaType.ANY) return false;
        return switch (variable) {
            // a List variable takes only a list
            case LIST -> SCALAR.contains(output) || output == OoaType.DICTIONARY || output == OoaType.RECORD || output == OoaType.TABLE;
            // a Dictionary or Record takes any dictionary, a Table included, never a list or a single value
            case DICTIONARY, RECORD -> SCALAR.contains(output) || output == OoaType.LIST;
            // a Table takes a table or a list of rows (and a Dictionary that is a table)
            case TABLE -> SCALAR.contains(output);
            // a single value is never read from a list, a dictionary or a table
            case NUMBER, BOOLEAN, DATETIME, TIME, TIMESPAN -> STRUCTURE.contains(output);
            default -> false;
        };
    }
}
