package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * Boundary pins of {@link ScalarSemantics}' string readers the mutation run found open: an offset,
 * a time separator or a hexadecimal mark at index 0, an offset that is the whole text, the blank
 * text, and the exact powers of ten. Tests only — the readers themselves are a later plan's.
 */
class ScalarSemanticsEdgesTest
{

    /** {@code 10^n} by repeated multiplication: exact, and 1 for {@code n = 0}. */
    @Test
    void exactPowersOfTen()
    {
        assertEquals(1000.0d, ScalarSemantics.exactPowerOfTen(3));
        assertEquals(1.0e22d, ScalarSemantics.exactPowerOfTen(22));
        assertEquals(1.0d, assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> ScalarSemantics.exactPowerOfTen(0)));
    }


    /** The empty text and an all-blank text are certain rejects of the JDK parse. */
    @Test
    void aBlankTextCannotBeAJavaDouble()
    {
        assertTrue(ScalarSemantics.cannotBeJavaDouble(""));
        assertTrue(ScalarSemantics.cannotBeJavaDouble("   "));
    }


    /**
     * An offset that starts at index 0 is an offset: the whole text, in each spelling — {@code Z},
     * {@code ±HH:MM}, {@code ±HHMM}.
     */
    @Test
    void anOffsetAtIndexZeroIsFound()
    {
        assertEquals(0, ScalarSemantics.offsetStart("Z"));
        assertEquals(0, ScalarSemantics.offsetStart("+01:00"));
        assertEquals(0, ScalarSemantics.offsetStart("+0100"));
        assertEquals(0, ScalarSemantics.offsetStart("-0530"));
    }


    /**
     * An hours-only offset {@code ±HH} needs a time component before it — a {@code T} or a
     * {@code ':'} anywhere before the sign, index 0 included — and may start at index 1.
     */
    @Test
    void anHoursOnlyOffsetAfterATimeComponentAtIndexZero()
    {
        assertEquals(1, ScalarSemantics.offsetStart("T+01"));
        assertEquals(3, ScalarSemantics.offsetStart("T10+01"));
        assertEquals(3, ScalarSemantics.offsetStart(":10+01"));
        assertEquals(-1, ScalarSemantics.offsetStart("2010-01"),
                "control: no time component, the tail is a date separator");
    }


    /**
     * A text that is nothing but its offset strips to the empty text (stripping and the UTC
     * normalisation alike: a shape with nothing to shift is handed back offset removed).
     */
    @Test
    void aTextThatIsOnlyAnOffsetStripsToEmpty()
    {
        assertEquals("", ScalarSemantics.stripTimezone("Z"));
        assertEquals("", ScalarSemantics.stripTimezone("+01:00"));
        assertEquals("", ScalarSemantics.normalizeToUtc("Z"));
    }


    /**
     * A fractional-seconds tail is stripped only after a two-digit time field: neither after a
     * field whose second digit is a separator nor after one whose first is.
     */
    @Test
    void aFractionNeedsTwoDigitsBeforeItsDot()
    {
        assertEquals("T1:.5", ScalarSemantics.stripFractionalSeconds("T1:.5"));
        assertEquals("T:5.123", ScalarSemantics.stripFractionalSeconds("T:5.123"));
        assertEquals("T10:30:45", ScalarSemantics.stripFractionalSeconds("T10:30:45.123"),
                "control");
    }


    /** A hexadecimal mark at index 0 is a JDK-only form too, in either case. */
    @Test
    void aHexMarkAtIndexZeroIsAJdkOnlyForm()
    {
        assertTrue(ScalarSemantics.isJdkOnlyNumberForm("x1"));
        assertTrue(ScalarSemantics.isJdkOnlyNumberForm("X1"));
    }
}
