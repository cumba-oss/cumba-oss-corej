package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import net.cumba.corej.core.exec.ScalarSemantics;
import org.junit.jupiter.api.Test;

/**
 * Edge pins for {@link IsoDurationBounds}' start bounds of a duration/end interval
 * ({@code PLAN-corej-iso-forms-date-portion}): the calendar-month search terminates and lands on
 * the start whose month arithmetic reaches the end, in UTC and under an offset; a fractional
 * calendar part or a start out of the calendar's range has no bound ({@code null}, never a text).
 */
class IsoDurationBoundsEdgesTest
{

    private static final Duration BOUND = Duration.ofSeconds(2);

    /**
     * {@code P1M/2003-12-16}: every start on 2003-11-16 reaches the end day — the month search runs
     * forward from the clipped candidate and stops there, both ends.
     */
    @Test
    void monthSearchFindsTheStartDay()
    {
        assertArrayEquals(new String[]
        {
                "2003-11-16T00:00:00", "2003-11-16T23:59:59"
        }, assertTimeoutPreemptively(BOUND,
                () -> IsoDatePortion.startBounds("P1M/2003-12-16", true)));
    }


    /** The same search under an offset end: {@code P2M/2003-12-16T10:00+05:00}. */
    @Test
    void monthSearchUnderAnOffset()
    {
        assertArrayEquals(new String[]
        {
                "2003-10-16T05:00:00", "2003-10-16T05:00:59"
        }, assertTimeoutPreemptively(BOUND,
                () -> IsoDatePortion.startBounds("P2M/2003-12-16T10:00+05:00", true)));
    }


    /** A fractional year has no calendar start: both bounds are {@code null}. */
    @Test
    void fractionalYearHasNoStartBound()
    {
        ScalarSemantics.IsoDuration d = ScalarSemantics.parseDuration("P1.5Y", false);
        assertNull(IsoDurationBounds.earliestStart("2003-12-16", "2003-12-16T00:00:00", d));
        assertNull(IsoDurationBounds.latestStart("2003-12-16", "2003-12-16T23:59:59", d));
    }


    /** A start beyond the calendar's range (two billion years back) has no bound either. */
    @Test
    void startOutOfTheCalendarHasNoBound()
    {
        ScalarSemantics.IsoDuration d = ScalarSemantics.parseDuration("P2000000000Y", false);
        assertNull(assertTimeoutPreemptively(BOUND,
                () -> IsoDurationBounds.earliestStart("2003-12-16", "2003-12-16T00:00:00", d)));
        assertNull(assertTimeoutPreemptively(BOUND,
                () -> IsoDurationBounds.latestStart("2003-12-16", "2003-12-16T23:59:59", d)));
    }
}
