package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@link IsoDateComparison}'s hull rule for equality (Pack CJ-2 W6, the {@code samePoint}
 * survivors): two operands are equal only when both are ONE candidate at the common precision and
 * it is the same one. A partial month is never equal to one of its days, in either operand order;
 * an interval of uncertainty whose halves name the same day is that day — the one hull-path operand
 * that is a single candidate.
 */
class IsoDateComparisonTest
{

    private static boolean eq(String a, String b)
    {
        return IsoDateComparison.fires(a, b, 0, true, false);
    }


    private static boolean ne(String a, String b)
    {
        return IsoDateComparison.fires(a, b, 0, true, true);
    }


    @Test
    void aPartialMonthIsNeverEqualToOneOfItsDays()
    {
        assertFalse(eq("2012-06", "2012-06-01"), "the month's first day is only one candidate");
        assertFalse(eq("2012-06-01", "2012-06"));
        assertFalse(eq("2012-06", "2012-06-30"));
        assertFalse(ne("2012-06", "2012-06-01"), "nor definitely different from it");
        assertTrue(ne("2012-06", "2012-07-01"));
    }


    @Test
    void aOneDayIntervalIsThatDay()
    {
        assertTrue(eq("2012-06-15/2012-06-15", "2012-06-15"));
        assertTrue(eq("2012-06-15", "2012-06-15/2012-06-15"));
        assertFalse(eq("2012-06-15/2012-06-15", "2012-06-16"));
        assertFalse(eq("2012-06-16", "2012-06-15/2012-06-15"));
        assertTrue(ne("2012-06-15/2012-06-15", "2012-06-16"));
        assertFalse(eq("2012-06-15/2012-06-16", "2012-06-15"), "a two-day interval is a span");
    }
}
