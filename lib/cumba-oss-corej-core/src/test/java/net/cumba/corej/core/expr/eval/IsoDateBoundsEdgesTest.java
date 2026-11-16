package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Edge pins for {@link IsoDateBounds}: the hour-precision tier's digit and range checks (PI-Q4
 * (ii): {@code yyyy-MM-ddTHH} is determined for hours 00–23 only), the four-digit-year guard of a
 * masked value's offset-shifted bounds at both ends of the digit range, and the masked precision
 * tier (MB4) of each finest component, a sub-hour offset in both spellings, and an undecodable
 * masked core.
 */
class IsoDateBoundsEdgesTest
{

    private static int maskedPrecision(String s)
    {
        String core = IsoDateBounds.core(s);
        assertNotNull(core, s);
        return IsoDateBounds.maskedPrecision(s.trim(), core);
    }


    /**
     * Hour precision is determined for every hour 00–23 — a first digit {@code 0}, a second digit
     * {@code 0} or {@code 9} included — with a one-hour hull.
     */
    @Test
    void hourPrecisionIsDeterminedForEveryDigitShape()
    {
        for (String hour : new String[]
        {
                "00", "05", "09", "10", "19", "20", "23"
        })
        {
            String s = "2003-12-15T" + hour;
            assertTrue(IsoDateBounds.isDetermined(s), s);
            assertEquals(new IsoDateBounds.Hull("2003-12-15T" + hour + ":00:00",
                    "2003-12-15T" + hour + ":59:59", true), IsoDateBounds.hullOf(s), s);
        }
    }


    /** Hour 24 (and beyond) is no hour: not determined, no hull. */
    @Test
    void hourBeyond23IsNoHour()
    {
        for (String s : new String[]
        {
                "2003-12-15T24", "2003-12-15T30", "2003-12-15T99"
        })
        {
            assertFalse(IsoDateBounds.isDetermined(s), s);
            assertNull(IsoDateBounds.hullOf(s), s);
        }
    }


    /**
     * A masked value's offset-shifted bounds keep a four-digit year at both ends of the digit
     * range: years {@code 0999} and {@code 9999} stay bounded, while a shift out of year 9999 has
     * no hull.
     */
    @Test
    void maskedShiftedBoundsKeepFourDigitYearsAtBothDigitEnds()
    {
        assertEquals(new IsoDateBounds.Hull("0999-01-15T09:00:00", "0999-12-15T09:00:59", false),
                IsoDateBounds.hullOf("0999---15T10:00+01:00"));
        assertEquals(new IsoDateBounds.Hull("9999-01-15T09:00:00", "9999-12-15T09:00:59", false),
                IsoDateBounds.hullOf("9999---15T10:00+01:00"));
        assertNull(IsoDateBounds.hullOf("9999---31T23:00-05:00"),
                "the upper bound leaves year 9999");
    }


    /**
     * MB4: a masked hour carries the minute tier exactly when its offset has a non-zero minute, in
     * either spelling ({@code ±HH:MM} or {@code ±HHMM}); a whole-hour offset keeps the hour tier.
     */
    @Test
    void maskedHourTierFollowsTheOffsetsMinutes()
    {
        assertEquals(16, maskedPrecision("2003---15T10+05:30"));
        assertEquals(16, maskedPrecision("2003---15T10+0530"));
        assertEquals(13, maskedPrecision("2003---15T10+05:00"));
        assertEquals(13, maskedPrecision("2003---15T10+0500"));
        assertEquals(13, maskedPrecision("2003---15T10+05"));
        assertEquals(13, maskedPrecision("2003---15T10Z"));
    }


    /**
     * MB4 without a time: the day tier for a masked month with a day, the month tier for a
     * year-month with an omitted day.
     */
    @Test
    void maskedDateTierIsItsFinestComponent()
    {
        assertEquals(10, maskedPrecision("2003---15"));
        assertEquals(7, maskedPrecision("2003-12--"));
        assertEquals(16, maskedPrecision("2003---15T-:15"));
    }


    /**
     * A masked shape no layout decodes (a doubly decorated {@code 2012-06--ZZ}) has no tier:
     * {@code -1}, never the tier 0.
     */
    @Test
    void undecodableMaskedCoreHasNoTier()
    {
        assertEquals(-1, maskedPrecision("2012-06--ZZ"));
    }
}
