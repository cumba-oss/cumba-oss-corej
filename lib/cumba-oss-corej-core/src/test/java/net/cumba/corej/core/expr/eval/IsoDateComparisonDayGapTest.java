package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import net.cumba.corej.core.ShallowStackExtension;
import net.cumba.corej.core.exec.IsoDateCorpus;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * EL4 ({@code PLAN-engine-limits-unowned} §6a): {@link IsoDateComparison#certainGapDays} — the
 * calendar-day distance from the latest instant of an end to the earliest instant of the next
 * start, read from the UTC-normalised hulls; {@link Long#MIN_VALUE} for an unbounded hull.
 */
@ExtendWith(ShallowStackExtension.class)
class IsoDateComparisonDayGapTest
{

    private static final long UNBOUNDED = Long.MIN_VALUE;

    private static final int UNPOSITIONABLE_SAMPLE = 60;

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


    /**
     * The single reading ({@code Side.readOnce}: both bounds from one {@link IsoDateBounds#hullOf})
     * answers the gap and the whole window exactly as the separate bound reads
     * ({@link IsoDateBounds#lower} / {@link IsoDateBounds#upper}) and the string form of
     * {@link IsoDateComparison#fires} do — over every ordered pair of the positionable
     * {@code IsoDateCorpus} values and the first {@value #UNPOSITIONABLE_SAMPLE} unpositionable
     * ones (the whole corpus squared is out of a unit test's reach).
     */
    @Test
    void theOneHullReadingAnswersAsTheSeparateBoundReads()
    {
        List<String> values = new ArrayList<>();
        int unpositionable = 0;
        for (String v : new LinkedHashSet<>(IsoDateCorpus.all()))
        {
            boolean positionable = IsoDateBounds.lower(v) != null && IsoDateBounds.upper(v) != null;
            if (positionable || unpositionable++ < UNPOSITIONABLE_SAMPLE)
            {
                values.add(v);
            }
        }
        List<String> disagreements = new ArrayList<>();
        long inWindow = 0;
        long bounded = 0;
        for (String end : values)
        {
            for (String start : values)
            {
                long gap = referenceGap(end, start);
                boolean window = gap != UNBOUNDED && gap < 2
                        && !IsoDateComparison.fires(end, start, 1, false, false);
                if (IsoDateComparison.certainGapDays(end, start) != gap
                        || IsoDateComparison.withinDayWindow(end, start) != window)
                {
                    disagreements.add(end + " -> " + start);
                }
                bounded += gap != UNBOUNDED ? 1 : 0;
                inWindow += window ? 1 : 0;
            }
        }
        assertEquals(List.of(), disagreements.subList(0, Math.min(20, disagreements.size())),
                disagreements.size() + " disagreements");
        assertTrue(inWindow > 1_000 && bounded - inWindow > 1_000, "a non-vacuous pair space: "
                + bounded + " bounded, " + inWindow + " in the window");
    }


    /** The gap as the pre-EL4-fold code read it: four separate bound reads. */
    private static long referenceGap(String end, String start)
    {
        @Nullable
        String endUpper = IsoDateBounds.upper(end);
        @Nullable
        String startLower = IsoDateBounds.lower(start);
        if (endUpper == null || startLower == null || IsoDateBounds.lower(end) == null
                || IsoDateBounds.upper(start) == null)
        {
            return UNBOUNDED;
        }
        try
        {
            return LocalDate.parse(startLower.substring(0, 10)).toEpochDay()
                    - LocalDate.parse(endUpper.substring(0, 10)).toEpochDay();
        }
        catch (DateTimeException | IndexOutOfBoundsException e)
        {
            return UNBOUNDED;
        }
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


    /**
     * {@link IsoDateComparison#dayGap}'s catch (UNREACHABLE-AUDIT group 2): every bound
     * {@link IsoDateBounds} renders reads a calendar day, so no value reaches it — a bound that
     * does not (a broken promise of the renderer) positions nothing rather than fail the run.
     */
    @Test
    void aRenderedBoundThatReadsNoCalendarDayPositionsNothing()
    {
        assertEquals(2, IsoDateComparison.dayGap("2020-01-01T23:59:59", "2020-01-03T00:00:00"),
                "the control: two well-formed bounds");
        assertEquals(UNBOUNDED, IsoDateComparison.dayGap("2020-01-01T23:59:59", "2020-02-30T00:00"),
                "no such day");
        assertEquals(UNBOUNDED, IsoDateComparison.dayGap("2020-01", "2020-01-03T00:00:00"),
                "shorter than a day");
    }


    /**
     * {@link IsoDateComparison#packed}'s fail-loud (UNREACHABLE-AUDIT group 2): a bound outside
     * {@code yyyy-MM-ddTHH:mm:ss} is an engine invariant broken, refused rather than ordered
     * wrongly — the length, a separator and a digit position each.
     */
    @Test
    void aMalformedBoundIsRefusedLoudly()
    {
        assertEquals(20200102030405L, IsoDateComparison.packed("2020-01-02T03:04:05"),
                "the control: the documented shape");
        assertEquals(20190929095959L, IsoDateComparison.packed("2019-09-29T09:59:59"),
                "the digit range's upper edge");
        for (String malformed : List.of("2020-01-02T03:04", "2020-01-02T03:04:05Z",
                "2020/01-02T03:04:05", "2020-01-02 03:04:05", "2020-01-02T03:04-05",
                "2020-0x-02T03:04:05", "2020-01-02T03:04:5/"))
        {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> IsoDateComparison.packed(malformed), malformed);
            assertEquals("IsoDateBounds rendered a bound outside yyyy-MM-ddTHH:mm:ss: '" + malformed
                    + "'", e.getMessage());
        }
    }
}
