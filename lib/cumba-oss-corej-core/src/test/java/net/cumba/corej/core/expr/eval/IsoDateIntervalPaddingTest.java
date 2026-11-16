package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/**
 * GS4 (b) (a leading blank is no shape; applied to the date shapes by precedent, coordinator
 * 2026-11-16) on an ISO interval of uncertainty, the whole value and each half alike (RV-PF3
 * LOW-1): a value led by a blank, and a half led by one, have no bounds; trailing blanks — of the
 * whole value or of the left half before the solidus — are dropped.
 */
class IsoDateIntervalPaddingTest
{

    @Test
    void aLeadingBlankOnTheIntervalOrOnAHalfLeavesNoBounds()
    {
        for (String s : new String[]
        {
                " 2003-12-15/2003-12-20", "2003-12-15/ 2003-12-20", "\t2003-12-15/2003-12-20"
        })
        {
            assertNull(IsoDateBounds.lower(s), s);
            assertNull(IsoDateBounds.upper(s), s);
        }
    }


    @Test
    void trailingBlanksAreDropped()
    {
        for (String s : new String[]
        {
                "2003-12-15/2003-12-20", "2003-12-15/2003-12-20 ", "2003-12-15 /2003-12-20"
        })
        {
            assertEquals("2003-12-15T00:00:00", IsoDateBounds.lower(s), s);
            assertEquals("2003-12-20T23:59:59", IsoDateBounds.upper(s), s);
        }
    }
}
