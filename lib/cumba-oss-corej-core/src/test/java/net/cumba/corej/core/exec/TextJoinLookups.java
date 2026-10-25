package net.cumba.corej.core.exec;

import net.cumba.datatable.values.DataValueSupport;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * The typed answer of a hand-built {@link JoinLookup} that knows its joined cell as text: exactly
 * what the interface's {@code lookupValue} default derived from the {@code String} channel before
 * that channel went (CJ-2 C106) — {@code null} reads as the computed {@code MIS}, any other text as
 * a {@code STRING} value — so the test doubles answer what they answered before.
 */
public final class TextJoinLookups
{

    private TextJoinLookups()
    {
    }


    /**
     * The typed cell for a fake's text.
     *
     * @param text
     *            the fake's cell text, or {@code null} for "no value"
     * @return the typed cell, never {@code null}
     */
    public static IDataValue cell(@Nullable String text)
    {
        return text == null ? ScalarSemantics.computedMissing()
                : DataValueSupport.getAsDataValue(text, DataValueType.STRING);
    }
}
