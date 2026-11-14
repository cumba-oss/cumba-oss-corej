package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import net.cumba.corej.core.exec.IsoDateCorpus;
import net.cumba.corej.core.exec.IsoDatePart;
import net.cumba.corej.core.exec.ScalarSemantics;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code PLAN-corej-iso-forms-date-portion} — the date portion of an ISO value
 * ({@link IsoDatePortion}, SDTMIG 3.4 &sect;4.4.4): every text not starting with {@code P} reads
 * exactly as {@link IsoDatePart} reads it (DP-C3, DP-C8), and a duration before an end
 * ({@code PT2H/2003-12-15T10:00}, &sect;4.4.3.2) has the computed start's day when every consistent
 * start falls on it (DP-Q1 (b), owner 2026-11-14: <i>"agree as recommended"</i>) — checked against
 * a brute-force forward search over candidate starts.
 */
class IsoDatePortionTest
{

    /** The section-4 forms of the plan other than D2, the duration before an end. */
    private static final List<String> FORMS = List.of("2003-12-15T-:15", "2003---15T07:15",
            "--12-15T07:15", "2003-12-15/2003-12-20", "2003-12-15/2003-12-15T12:00",
            "2003-12-15T10:00/PT2H", "2003-12-15/PT2H");

    /** The oracle grid's durations: hours, days, weeks, months, years, fractional seconds. */
    private static final List<String> DURATIONS = List.of("PT0S", "PT1H", "PT2H", "PT23H59M", "P1D",
            "P2D", "P1W", "P1DT12H", "P1M", "P2M", "P1MT2H", "P1Y", "P1Y1M", "P1Y2M3DT4H5M6S",
            "PT0.5S", "PT30.5S", "PT1.5H", "P0.5D");

    /** Ends beyond the corpus' date halves: month ends, leap days, midnight, coarse precisions. */
    private static final List<String> EXTRA_ENDS = List.of("2003-02-28", "2004-02-29", "2003-03-31",
            "2003-03-30", "2003-03-01", "2003-03-01T01:00", "2004-03-01T00:30",
            "2003-12-15T00:00:00", "2003-12-15T23:59:59", "2003-12", "2004", "2003-12-15T10",
            "2005-02-28T10:00", "2003-12-15T10:00+05:30", "2004-02-29T00:00:00Z", "2003-12-31",
            "2003-05-31T01:00",
            // DP-C12: a clamp gap inside a masked day's month, and the day after a shorter month
            "2003-04--T07:15", "2003-03-29", "2003-01-31", "2003-12-31T01:00-05:00");

    // ------------------------------------------------------------------ not a duration/end

    @Test
    void everyTextNotStartingWithPReadsAsTheTenCharacterPrefix()
    {
        List<String> inputs = new ArrayList<>(FORMS);
        Stream.of(IsoDateCorpus.CANONICAL, IsoDateCorpus.MASKED_SHAPES,
                IsoDateCorpus.OMITTED_COMPONENT_FORMS, IsoDateCorpus.DURATION_INTERVALS,
                IsoDateCorpus.DURATION_INTERVAL_HULLS).flatMap(List::stream)
                .filter(s -> !s.startsWith("P")).forEach(inputs::add);
        assertTrue(inputs.size() >= 60, () -> inputs.size() + " inputs");
        for (String s : inputs)
        {
            assertEquals(IsoDatePart.epochDay(s), IsoDatePortion.epochDay(s), s);
            assertNull(IsoDatePortion.startBounds(s, false), s);
            assertNull(IsoDatePortion.startBounds(s, true), s);
        }
        // the section-4 date portions themselves: the start's day, none for a masked month or no
        // year
        assertEquals(day("2003-12-15"), IsoDatePortion.epochDay("2003-12-15/2003-12-15T12:00"));
        assertEquals(day("2003-12-15"), IsoDatePortion.epochDay("2003-12-15/PT2H"));
        assertEquals(IsoDatePart.NOT_A_DATE, IsoDatePortion.epochDay("2003---15T07:15"));
        assertEquals(IsoDatePart.NOT_A_DATE, IsoDatePortion.epochDay("--12-15T07:15"));
        assertEquals(IsoDatePart.NOT_A_DATE, IsoDatePortion.epochDay(""));
    }


    /** RV-O23 L6: the {@code P} arm is total — a solidus-free {@code P…} has no date portion. */
    @ParameterizedTest
    @ValueSource(strings =
    {
            "P", "PT2H", "P00000001DT12", "P1D", "PT2H/", "P1D/2003-12-15/2003-12-16"
    })
    void aPWithoutAnEndHasNoDatePortion(String s)
    {
        assertEquals(IsoDatePart.NOT_A_DATE, IsoDatePortion.epochDay(s));
        assertNull(IsoDatePortion.startBounds(s, false));
        assertNull(IsoDatePortion.startBounds(s, true));
    }

    // ------------------------------------------------------------------ duration before an end


    /** DP-Q1 (b): the computed start's local day, where every consistent start falls on it. */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', value =
    {
            "PT2H/2003-12-15T10:00       | 2003-12-15", "PT2H/2003-12-15T01:00       | 2003-12-14",
            "PT2H/2003-12-15T01:00+05:00 | 2003-12-14", "P2D/2003-12-15              | 2003-12-13",
            "P1M/2003-03-15              | 2003-02-15", "P2D/2003-12-15T-:15         | 2003-12-13",
            "P1D/2003-12-15              | 2003-12-14", "PT0S/2003-12-15T10:00:00    | 2003-12-15",
            // DP-C12: the exact earliest start — only from 30 November 22:00 does + P1MT2H reach
            // 31 December, so every consistent start is on the 30th (the earlier of PACK L L2's two
            // backward orders gave 29 November 22:00 and missed the day)
            "P1MT2H/2003-12-31           | 2003-11-30", "P1MT2H/2003-05-31T01:00     | 2003-04-30",
            "P1MT2H/9999-12-31           | 9999-11-30"
    })
    void aDurationBeforeAnEndHasTheComputedStartsDay(String s, String expected)
    {
        assertEquals(day(expected), IsoDatePortion.epochDay(s));
        assertEquals(expected, IsoDatePortion.startDate(s, false));
    }


    /**
     * No determined start day: the starts span two days (a date-only end, an hour mask, the
     * month-end clamp), no year (DP-C2), a signed, empty or second duration, or a fractional year
     * or month (DP-C11).
     */
    @ParameterizedTest
    @ValueSource(strings =
    {
            "PT2H/2003-12-15", "P1M/2003-02-28", "PT2H/2003-12-15T-:15", "PT2H/--12-15",
            "-P1D/2003-12-15", "P/2003-12-15", "PT2H/PT2H", "P0.5M/2003-12-15T10:00",
            "P1.5Y/2005-02-28T10:00", "PT0.5S/2003-12-15T00:00:00", "P1D/0000-01-01",
            // DP-C12: no start reaches the end (no day plus a month is 30 March) — no date portion
            // (the earlier backward order answered the clamp's day, 28 February)
            "P1M/2003-03-30", "P2M/2003-01-31T10:00"
    })
    void aDurationBeforeAnEndWithoutADeterminedStartHasNone(String s)
    {
        assertEquals(IsoDatePart.NOT_A_DATE, IsoDatePortion.epochDay(s));
        assertNull(IsoDatePortion.startDate(s, false));
        assertNull(IsoDatePortion.startDate(s, true));
    }


    /** DP-C11: a fractional year or month computes no start at all — not even its bounds. */
    @Test
    void aFractionalYearOrMonthHasNoBounds()
    {
        assertNull(IsoDatePortion.startBounds("P0.5M/2003-12-15T10:00", false));
        assertNull(IsoDatePortion.startBounds("P1.5Y/2005-02-28T10:00", true));
        // a whole-valued decimal is not a fraction
        assertNotNull(IsoDatePortion.startBounds("P1.0M/2003-03-15", false));
    }


    /**
     * RV-O23 M3: the local bounds read the end's written clock, the UTC bounds its instant — one
     * interval spelled {@code 2003-12-15T23:00-05:00/PT2H} has its start on 16 December in UTC.
     */
    @Test
    void theUtcBoundsReadTheInstantAndTheLocalOnesTheWrittenClock()
    {
        String s = "PT2H/2003-12-16T01:00-05:00";
        assertArrayEquals(new String[]
        {
                "2003-12-16T04:00:00", "2003-12-16T04:00:59"
        }, IsoDatePortion.startBounds(s, true));
        assertArrayEquals(new String[]
        {
                "2003-12-15T23:00:00", "2003-12-15T23:00:59"
        }, IsoDatePortion.startBounds(s, false));
        assertEquals("2003-12-16", IsoDatePortion.startDate(s, true));
        assertEquals(day("2003-12-15"), IsoDatePortion.epochDay(s));
    }


    /** The month-end clamp: every start from 28 to 31 January reaches 28 February. */
    @Test
    void theLatestStartCrossesTheMonthEndClamp()
    {
        assertArrayEquals(new String[]
        {
                "2003-01-28T00:00:00", "2003-01-31T23:59:59"
        }, IsoDatePortion.startBounds("P1M/2003-02-28", false));
        // PACK L L2's own example: the exact earliest start (DP-C12) for the earliest, the clamp
        // for the latest
        assertArrayEquals(new String[]
        {
                "2003-01-28T23:00:00", "2003-01-31T23:00:59"
        }, IsoDatePortion.startBounds("P1MT2H/2003-03-01T01:00", false));
        // DP-C12, the case PACK L L2's earlier order got a day early: 29 November 22:00 + P1MT2H is
        // 30 December 00:00, short of 31 December
        assertArrayEquals(new String[]
        {
                "2003-11-30T22:00:00", "2003-11-30T23:59:59"
        }, IsoDatePortion.startBounds("P1MT2H/2003-12-31", false));
        // no start reaches 30 March: the earliest lies past the clamp gap, after the latest
        assertArrayEquals(new String[]
        {
                "2003-03-01T00:00:00", "2003-02-28T23:59:59"
        }, IsoDatePortion.startBounds("P1M/2003-03-30", false));
    }

    // ------------------------------------------------------------------ the oracle


    /**
     * Every {@code duration/end} value of a grid — the date halves of
     * {@link IsoDateCorpus#DURATION_INTERVAL_HULLS} and further month ends, leap days and
     * midnights, times a duration grid — against a brute-force forward search: every candidate day
     * in {@code [end − d − 4 days, end]}, each instant moved by {@code + d} with {@code java.time}
     * (DI-Q1 (a): months with the month-end clamp, then the fixed seconds, exact to the
     * nanosecond), kept when it lands inside the end's local hull. The reader's earliest bound
     * ({@link IsoDurationBounds#farthest}) <b>is</b> the earliest consistent second (DP-C12: the
     * exact inverse of the addition), its latest ({@link IsoDurationBounds#latestStart}) at or
     * after the latest, and its day is the search's day exactly when the search finds one; where no
     * start reaches the end there is no day.
     */
    @Test
    void theStartBoundsBracketEveryConsistentStartOfABruteForceSearch()
    {
        List<String> ends = new ArrayList<>(EXTRA_ENDS);
        for (String value : IsoDateCorpus.DURATION_INTERVAL_HULLS)
        {
            int slash = value.indexOf('/');
            String left = value.substring(0, slash);
            String right = value.substring(slash + 1);
            ends.add(left.startsWith("P") ? right : left);
        }
        int determined = 0;
        int spanning = 0;
        int empty = 0;
        int outOfRange = 0;
        List<String> failures = new ArrayList<>();
        List<String> missed = new ArrayList<>();
        for (String end : ends)
        {
            String local = ScalarSemantics.stripTimezone(end.trim());
            String lower = IsoDateBounds.halfBound(local, false);
            String upper = IsoDateBounds.halfBound(local, true);
            if (lower == null || upper == null)
            {
                continue; // no year (DP-C2): no hull to search
            }
            for (String duration : DURATIONS)
            {
                String s = duration + "/" + end;
                Search search = Search.of(LocalDateTime.parse(lower), LocalDateTime.parse(upper),
                        Objects.requireNonNull(ScalarSemantics.parseDuration(duration, false)));
                String @Nullable [] bounds = IsoDatePortion.startBounds(s, false);
                if (search.leavesTheYearRange())
                {
                    outOfRange++;
                    if (bounds != null)
                    {
                        failures.add(s + ": a start outside 0000–9999 has bounds");
                    }
                    continue;
                }
                if (bounds == null)
                {
                    failures.add(s + ": no bounds");
                    continue;
                }
                if (search.first == null || search.last == null)
                {
                    empty++; // no start reaches the end: nothing to bracket, and no day (DP-C12)
                    if (IsoDatePortion.startDate(s, false) != null)
                    {
                        failures.add(s + ": no start reaches the end, yet the day "
                                + IsoDatePortion.startDate(s, false));
                    }
                    continue;
                }
                if (!LocalDateTime.parse(bounds[0]).equals(search.earliest))
                {
                    failures.add(s + ": earliest " + bounds[0] + ", search " + search.earliest);
                }
                if (LocalDateTime.parse(bounds[1]).isBefore(search.latest))
                {
                    failures.add(s + ": latest " + bounds[1] + " before " + search.latest);
                }
                String expected = search.first.equals(search.last) ? search.first.toString() : null;
                String answered = IsoDatePortion.startDate(s, false);
                if (answered != null && !answered.equals(expected))
                {
                    failures.add(s + ": day " + answered + ", search " + search.first + " … "
                            + search.last);
                }
                if (answered == null && expected != null)
                {
                    missed.add(s);
                }
                if (expected != null)
                {
                    determined++;
                }
                else
                {
                    spanning++;
                }
            }
        }
        assertTrue(failures.isEmpty(), () -> failures.size() + " disagreements:\n  "
                + String.join("\n  ", failures.subList(0, Math.min(40, failures.size()))));
        // not vacuous: both outcomes, many times over
        int d = determined;
        int sp = spanning;
        assertTrue(d >= 100 && sp >= 100, () -> d + " determined, " + sp + " spanning");
        assertTrue(outOfRange >= 1, "the 0000-01-01 end leaves the year range");
        // DP-C12: the earliest bound is exact, so no day the search finds is missed — PACK L L2's
        // earlier backward order missed P1MT2H/2003-12-31 and its kind (a month end after a
        // shorter month, a fixed time on top)
        assertTrue(missed.isEmpty(), () -> "days the reader misses: " + missed);
        int e = empty;
        assertTrue(e >= 1, "a value no start reaches (P1M/2003-03-30) is in the grid");
        System.out.println("IsoDatePortionTest oracle: " + d + " determined, " + sp + " spanning, "
                + e + " unreachable, " + outOfRange + " out of range");
    }


    private static long day(String isoDate)
    {
        return LocalDate.parse(isoDate).toEpochDay();
    }

    /**
     * The brute-force search: the consistent start days, and the earliest and latest consistent
     * second (a second stands for every instant in it, as a bound second does).
     */
    private static final class Search
    {

        private static final long NANOS_PER_SECOND = 1_000_000_000L;

        private static final long LAST_NANO = NANOS_PER_SECOND - 1;

        private static final int WINDOW_DAYS = 4;

        @Nullable
        LocalDate first;

        @Nullable
        LocalDate last;

        @Nullable
        LocalDateTime earliest;

        @Nullable
        LocalDateTime latest;

        private final LocalDateTime lower;

        private final LocalDateTime upperExclusive;

        private final long months;

        private final long fixedNanos;

        private Search(LocalDateTime lower, LocalDateTime upper, ScalarSemantics.IsoDuration d)
        {
            this.lower = lower;
            this.upperExclusive = upper.plusSeconds(1);
            this.months = whole(d.years()) * 12 + whole(d.months());
            BigDecimal seconds = BigDecimal.ZERO.add(scaled(d.weeks(), 604_800))
                    .add(scaled(d.days(), 86_400)).add(scaled(d.hours(), 3_600))
                    .add(scaled(d.minutes(), 60))
                    .add(d.seconds() == null ? BigDecimal.ZERO : d.seconds());
            this.fixedNanos = seconds.movePointRight(9).longValueExact();
        }


        static Search of(LocalDateTime lower, LocalDateTime upper, ScalarSemantics.IsoDuration d)
        {
            Search s = new Search(lower, upper, d);
            s.run();
            return s;
        }


        /** A consistent start before 0000-01-01, where the reader computes none (DI-5). */
        boolean leavesTheYearRange()
        {
            return first != null && first.getYear() < 0;
        }


        private void run()
        {
            LocalDate from = lower.toLocalDate().minusMonths(months)
                    .minusDays(fixedNanos / NANOS_PER_SECOND / 86_400 + WINDOW_DAYS);
            for (LocalDate day = from; !day.isAfter(upperExclusive.toLocalDate()); day = day
                    .plusDays(1))
            {
                // the addition is monotone within a day: the day's instants reach the hull iff its
                // first lands before the hull's end and its last at or after the hull's start
                boolean reachesTheHull = moved(day.atStartOfDay()).isBefore(upperExclusive)
                        && !moved(day.atStartOfDay().plusSeconds(86_399).plusNanos(LAST_NANO))
                                .isBefore(lower);
                if (reachesTheHull)
                {
                    if (first == null)
                    {
                        first = day;
                    }
                    last = day;
                }
            }
            if (first != null && last != null)
            {
                earliest = earliestSecond(first);
                latest = latestSecond(last);
            }
        }


        /** The forward addition: months (clamped), then the fixed time, exact. */
        private LocalDateTime moved(LocalDateTime start)
        {
            return start.plusMonths(months).plusNanos(fixedNanos);
        }


        /** The first second of {@code day} some instant of which lands at or after the hull. */
        private LocalDateTime earliestSecond(LocalDate day)
        {
            int lo = 0;
            int hi = 86_399;
            while (lo < hi)
            {
                int mid = (lo + hi) >>> 1;
                if (moved(day.atStartOfDay().plusSeconds(mid).plusNanos(LAST_NANO)).isBefore(lower))
                {
                    lo = mid + 1;
                }
                else
                {
                    hi = mid;
                }
            }
            return day.atStartOfDay().plusSeconds(lo);
        }


        /** The last second of {@code day} whose first instant lands before the hull's end. */
        private LocalDateTime latestSecond(LocalDate day)
        {
            int lo = 0;
            int hi = 86_399;
            while (lo < hi)
            {
                int mid = (lo + hi + 1) >>> 1;
                if (moved(day.atStartOfDay().plusSeconds(mid)).isBefore(upperExclusive))
                {
                    lo = mid;
                }
                else
                {
                    hi = mid - 1;
                }
            }
            return day.atStartOfDay().plusSeconds(lo);
        }


        private static long whole(@Nullable BigDecimal component)
        {
            return component == null ? 0 : component.longValueExact();
        }


        private static BigDecimal scaled(@Nullable BigDecimal component, long unit)
        {
            return component == null ? BigDecimal.ZERO
                    : component.multiply(BigDecimal.valueOf(unit));
        }
    }
}
