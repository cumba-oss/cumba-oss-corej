package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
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


    /**
     * EB1 at the J-a fold (R1 HIGH): an hour-precision value with a sub-hour offset is the whole
     * local hour — {@code 2003-12-15T08+05:30} is {@code [02:30:00, 03:29:59]} UTC — and it takes
     * the <b>hull</b> path, never the complete fast path: its UTC core {@code 2003-12-15T02:30}
     * looks like a minute-precision point, but the value denotes sixty candidates at that
     * precision. On the fast path {@code < 03:00} answered {@code true} (02:30 &lt; 03:00) and
     * {@code == 02:30} answered {@code true}; both are wrong for an hour that may end at 03:29.
     */
    @Test
    void anHourWithASubHourOffsetIsTheWholeHourNotAMinutePoint()
    {
        String hour = "2003-12-15T08+05:30";
        assertFalse(lt(hour, "2003-12-15T03:00"), "03:00 lies inside the hour 02:30-03:29");
        assertFalse(gt(hour, "2003-12-15T03:00"));
        assertTrue(lt(hour, "2003-12-15T03:30"), "every candidate ends before 03:30");
        assertTrue(le(hour, "2003-12-15T03:29"), "the last candidate minute is 03:29");
        assertFalse(lt(hour, "2003-12-15T03:29"));
        assertTrue(ge(hour, "2003-12-15T02:30"), "the first candidate minute is 02:30");
        assertFalse(gt(hour, "2003-12-15T02:30"));
        assertTrue(gt(hour, "2003-12-15T02:29"));
        assertFalse(eq(hour, "2003-12-15T02:30"), "an hour is sixty candidates, not a point");
        assertFalse(ne(hour, "2003-12-15T02:30"), "nor definitely different from its first one");
        assertFalse(ne(hour, "2003-12-15T03:29"));
        assertTrue(ne(hour, "2003-12-15T03:30"));
        assertTrue(ne(hour, "2003-12-15T02:29"));
        // in the other operand position, and against the same hour written at a whole-hour
        // offset, which still is a point-free hour hull
        assertFalse(gt("2003-12-15T03:00", hour));
        assertTrue(gt("2003-12-15T03:30", hour));
        assertFalse(ne(hour, "2003-12-15T07:30+05:00"), "07:30+05:00 is 02:30Z, a candidate");
        assertFalse(ne(hour, "2003-12-15T03"), "the UTC hour 03 shares 03:00-03:29 with it");
        assertTrue(ne(hour, "2003-12-15T04"));
        // the bound builtins read the same hull at the value's own (minute) precision
        assertEquals("2003-12-15T02:30", IsoDateComparison.bound(hour, false));
        assertEquals("2003-12-15T03:29", IsoDateComparison.bound(hour, true));
    }


    /**
     * J-a fold 2 (MED, caused by the EB1 hull): the shape is a <b>point at its own grain</b>, the
     * local hour. Two identical values — or the same hour spelt at two offsets — have equal hulls
     * that are each one hour of their own tier, so {@code ==} is true and {@code !=} false, as
     * {@code T08 == T08} and {@code T08+05:00 == T08+05:00} are (the clip at the hour tier makes
     * those points; the sub-hour shape spans two UTC hour buckets, which the clip cannot express).
     * Against a minute inside the hour the pair stays indeterminate: not equal, not different. J-a
     * fold 3 (MED): the same point answers {@code <=} and {@code >=} true, as {@code T08 <= T08}
     * does, while the strict {@code <} / {@code >} stay false.
     */
    @Test
    void twoIdenticalSubHourOffsetHoursAreTheSameHour()
    {
        String hour = "2003-12-15T08+05:30";
        assertTrue(eq(hour, hour), "the same local hour is one hour");
        assertFalse(ne(hour, hour));
        assertTrue(eq(hour, "2003-12-15T13+10:30"),
                "the same instant hull, spelt at another offset");
        assertFalse(ne(hour, "2003-12-15T13+10:30"));
        // J-a fold 3: the same point is <= and >= itself, never < or >
        assertTrue(le(hour, hour), "the same hour is <= itself");
        assertTrue(ge(hour, hour), "the same hour is >= itself");
        assertTrue(le(hour, "2003-12-15T13+10:30"));
        assertTrue(ge(hour, "2003-12-15T13+10:30"));
        assertTrue(le("2003-12-15T13+10:30", hour));
        assertTrue(ge("2003-12-15T13+10:30", hour));
        assertFalse(lt(hour, hour));
        assertFalse(gt(hour, hour));
        assertFalse(lt(hour, "2003-12-15T13+10:30"));
        assertFalse(gt(hour, "2003-12-15T13+10:30"));
        assertTrue(le("2003-12-15T08", "2003-12-15T08"), "control: the plain hour");
        assertTrue(ge("2003-12-15T08", "2003-12-15T08"), "control: the plain hour");
        assertTrue(eq("2003-12-15T08+0530", hour), "compact spelling");
        // controls: the whole-hour neighbours were points already, and stay so
        assertTrue(eq("2003-12-15T08", "2003-12-15T08"));
        assertTrue(eq("2003-12-15T08+05:00", "2003-12-15T08+05:00"));
        assertTrue(eq("2003-12-15T08+05:00", "2003-12-15T03"));
        // a minute inside the hour: indeterminate both ways
        assertFalse(eq(hour, "2003-12-15T02:30"));
        assertFalse(ne(hour, "2003-12-15T02:30"));
        assertFalse(le(hour, "2003-12-15T02:30"), "a minute inside the hour: not definitely <=");
        assertTrue(ge(hour, "2003-12-15T02:30"), "its first minute: every candidate is >= it");
        // two different local hours at the same offset: different
        assertTrue(ne(hour, "2003-12-15T09+05:30"));
        assertFalse(eq(hour, "2003-12-15T09+05:30"));
    }
}
