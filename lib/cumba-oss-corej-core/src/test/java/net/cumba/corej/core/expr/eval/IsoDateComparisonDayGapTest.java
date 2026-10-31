package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * EL4 ({@code PLAN-engine-limits-unowned} §6a): {@link IsoDateComparison#certainGapDays} — the
 * calendar-day distance from the latest instant of an end to the earliest instant of the next
 * start, read from the UTC-normalised hulls; {@link Long#MIN_VALUE} for an unbounded hull.
 */
class IsoDateComparisonDayGapTest
{

    private static final long UNBOUNDED = Long.MIN_VALUE;

    @ParameterizedTest(name = "{0} -> {1}: {2}")
    @CsvSource(
    {
            // complete dates
            "2020-01-01, 2020-01-01, 0", "2020-01-01, 2020-01-02, 1", "2020-01-01, 2020-01-03, 2",
            "2020-01-05, 2020-01-03, -2",
            // time precision: the calendar day decides, not the 24 h distance
            "2020-01-01T08:00, 2020-01-02T20:00, 1", "2020-01-01T23:59, 2020-01-03T00:00, 2",
            // partial dates: the end's LATEST day, the start's EARLIEST day
            "2020-01, 2020-01-15, -16", "2020-01, 2020-03-05, 34", "2020-01-31, 2020-02, 1",
            "2019, 2020-01-01, 1",
            // an offset is normalised to UTC before the day is read (D25)
            "2020-01-01T23:30+00:00, 2020-01-02T01:00+02:00, 0",
    })
    void dayDistance(String end, String start, long expected)
    {
        assertEquals(expected, IsoDateComparison.certainGapDays(end, start));
    }


    @ParameterizedTest(name = "{0} -> {1}: unbounded")
    @CsvSource(
    {
            "'', 2020-01-01", "2020-01-01, ''", "UNKNOWN, 2020-01-01", "2020-01-01, ----06-15",
            "2020-02-30, 2020-03-01", "junk, junk",
    })
    void anUnboundedHullPositionsNothing(String end, String start)
    {
        assertEquals(UNBOUNDED, IsoDateComparison.certainGapDays(end, start));
    }
}
