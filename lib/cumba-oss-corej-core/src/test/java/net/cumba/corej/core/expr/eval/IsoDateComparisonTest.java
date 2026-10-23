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


    private static boolean lt(String a, String b)
    {
        return IsoDateComparison.fires(a, b, -1, false, false);
    }


    private static boolean le(String a, String b)
    {
        return IsoDateComparison.fires(a, b, -1, true, false);
    }


    private static boolean gt(String a, String b)
    {
        return IsoDateComparison.fires(a, b, 1, false, false);
    }


    private static boolean ge(String a, String b)
    {
        return IsoDateComparison.fires(a, b, 1, true, false);
    }


    /**
     * The hull rule's order operators keep {@code >} apart from {@code >=} and {@code <} apart from
     * {@code <=} on the boundary candidate (Pack CJ-2 W7, the BOUND rows of {@code fires} and
     * {@code disjoint}): a partial month's earliest candidate is its first day and its latest its
     * last day, so the last day is at or after every candidate but not definitely after the month,
     * the first day at or before every candidate but not definitely before it, and neither edge day
     * is definitely different from the month.
     */
    @Test
    void theHullRuleSeparatesTheStrictFromTheInclusiveOrderAtTheMonthsEdges()
    {
        assertTrue(ge("2012-06-30", "2012-06"), "the last day is at or after every candidate");
        assertFalse(gt("2012-06-30", "2012-06"), "the month may end on that very day");
        assertTrue(le("2012-06-01", "2012-06"), "the first day is at or before every candidate");
        assertFalse(lt("2012-06-01", "2012-06"), "the month may start on that very day");
        assertFalse(ge("2012-06-29", "2012-06"), "a day inside the month is not decided");
        assertTrue(gt("2012-07-01", "2012-06"));
        assertTrue(lt("2012-05-31", "2012-06"));
        assertFalse(ne("2012-06", "2012-06-30"), "the month's last day is one of its candidates");
        assertFalse(ne("2012-06-30", "2012-06"), "in either operand order");
        assertFalse(ne("2012-06-01", "2012-06"));
        assertTrue(ne("2012-06", "2012-07-01"));
        assertTrue(ne("2012-07-01", "2012-06"));
    }
}
