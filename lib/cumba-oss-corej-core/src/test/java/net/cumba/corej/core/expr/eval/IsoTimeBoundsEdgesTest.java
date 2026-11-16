package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Edge pins for {@link IsoTimeBounds}' two-digit field check: a field whose first digit is
 * {@code 0}, or whose second digit is {@code 0} or {@code 9}, is a digit field like any other.
 */
class IsoTimeBoundsEdgesTest
{

    /** {@code 05:10:09}, {@code 10:30} and {@code 09} are bounded at their own precision. */
    @Test
    void digitFieldsAtTheDigitRangesEnds()
    {
        assertEquals("05:10:09", IsoTimeBounds.lower("05:10:09"));
        assertEquals("05:10:09", IsoTimeBounds.upper("05:10:09"));
        assertEquals("10:30:00", IsoTimeBounds.lower("10:30"));
        assertEquals("09:59:59", IsoTimeBounds.upper("09"));
    }
}
