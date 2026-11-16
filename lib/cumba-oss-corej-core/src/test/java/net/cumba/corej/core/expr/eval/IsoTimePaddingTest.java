package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * GS4 (b) (owner 2026-10-25, "a leading blank stays non-numeric" — a numeric-parse ruling) applied
 * to time values by precedent, as to the date shapes (coordinator, 2026-11-16; PF-cumba-corej round
 * 5): a time led by a blank (any char up to U+0020) has no core and no hull; trailing padding is
 * dropped by {@link String#trim()}'s set, as before — a trailing NUL goes, an ideographic space
 * (U+3000) stays and leaves the value unpositionable.
 */
class IsoTimePaddingTest
{

    @Test
    void aTimeLedByABlankHasNoCoreAndNoHull()
    {
        for (String s : new String[]
        {
                " 10:30", "\t10:30", "\u000010:30", " T08:30 ", " 10"
        })
        {
            assertNull(IsoTimeBounds.core(s), s);
            assertNull(IsoTimeBounds.lower(s), s);
            assertNull(IsoTimeBounds.upper(s), s);
        }
    }


    @Test
    void trailingPaddingIsTrimsSet()
    {
        assertEquals("10:30:00", IsoTimeBounds.lower("10:30 "));
        assertEquals("08:30:00", IsoTimeBounds.lower("T08:30 "));
        assertEquals("10:30:59", IsoTimeBounds.upper("10:30\u0000"));
        assertNull(IsoTimeBounds.lower("10:30　"), "U+3000 is not in trim()'s set");
    }


    /** The user-visible consequence, as for the dates: one side unbounded, so != fires. */
    @Test
    void aLeadingBlankOperandIsUnpositionableInAComparison()
    {
        assertTrue(IsoTimeComparison.fires(" 10:30", "10:30", 0, true, true), "!= fires");
        assertFalse(IsoTimeComparison.fires(" 10:30", "10:30", 0, true, false), "== is false");
        assertFalse(IsoTimeComparison.fires(" 10:30", "11:00", -1, false, false), "< is false");
        assertTrue(IsoTimeComparison.fires("10:30 ", "10:30", 0, true, false),
                "control: a trailing blank still compares equal");
    }
}
