package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.exec.IsoDateCorpus;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code PLAN-iso-duration-interval-bounds} — the interval with a duration half (SDTMIG 3.4
 * &sect;4.4.3.2 p. 41, <i>"Interval with Uncertainty"</i>:
 * {@code YYYY-MM-DDThh:mm:ss/PnYnMnDTnHnMnS} and {@code PnYnMnDTnHnMnS/YYYY-MM-DDThh:mm:ss}) gets
 * the hull of its instants (Fix #212 D1): {@code [lower(start), upper(start) + d]} and
 * {@code [lower(end) − d, upper(end)]} (DI-1), with calendar months added in the date half's own
 * offset and the java.time month-end clamp (DI-Q1 (a), DI-6), a computed bound rounded outward to
 * whole seconds (DI-4), {@code null} outside year 0000–9999 (DI-5), the date half's precision tier
 * (DI-3). Rows numbered as the plan's section 4.
 */
class IsoDurationIntervalBoundsTest
{

    private static final DateTimeFormatter SECOND = DateTimeFormatter
            .ofPattern("uuuu-MM-dd'T'HH:mm:ss");

    /** Row 1, the comparisons' operand {@code A}. */
    private static final String A = "2003-12-15T10:00/PT2H";

    @Nested
    class Bounds
    {

        @ParameterizedTest(name = "#{0} {1}")
        @CsvSource(delimiter = '|', value =
        {
                "1  | 2003-12-15T10:00/PT2H             | 2003-12-15T10:00:00 | 2003-12-15T12:00:59 | 2003-12-15T10:00    | 2003-12-15T12:00",
                "2  | PT2H/2003-12-15T10:00             | 2003-12-15T08:00:00 | 2003-12-15T10:00:59 | 2003-12-15T08:00    | 2003-12-15T10:00",
                "3  | 2003-12-15/P1D                    | 2003-12-15T00:00:00 | 2003-12-16T23:59:59 | 2003-12-15          | 2003-12-16",
                "4  | P1D/2003-12-15                    | 2003-12-14T00:00:00 | 2003-12-15T23:59:59 | 2003-12-14          | 2003-12-15",
                "5  | 2003/P1Y                          | 2003-01-01T00:00:00 | 2004-12-31T23:59:59 | 2003-01-01          | 2004-12-31",
                "6  | 2003-12-15T10:00:00/P1DT2H30M     | 2003-12-15T10:00:00 | 2003-12-16T12:30:00 | 2003-12-15T10:00:00 | 2003-12-16T12:30:00",
                "7  | 2003-12-15T10:00/PT0.5H           | 2003-12-15T10:00:00 | 2003-12-15T10:30:59 | 2003-12-15T10:00    | 2003-12-15T10:30",
                "8  | 2003-12-15T10:00/P4.5W            | 2003-12-15T10:00:00 | 2004-01-15T22:00:59 | 2003-12-15T10:00    | 2004-01-15T22:00",
                "9  | 2003-01-31/P1M                    | 2003-01-31T00:00:00 | 2003-02-28T23:59:59 | 2003-01-31          | 2003-02-28",
                "10 | 2003-02-10/P1M                    | 2003-02-10T00:00:00 | 2003-03-10T23:59:59 | 2003-02-10          | 2003-03-10",
                "11 | P1M/2003-03-15                    | 2003-02-15T00:00:00 | 2003-03-15T23:59:59 | 2003-02-15          | 2003-03-15",
                "12 | 2003-02-10/P1.5M                  | 2003-02-10T00:00:00 | 2003-03-26T11:59:59 | 2003-02-10          | 2003-03-26",
                "13 | 2003-12-15T10:00/P1Y2M3DT4H5M6S   | 2003-12-15T10:00:00 | 2005-02-18T14:06:05 | 2003-12-15T10:00    | 2005-02-18T14:06",
                "14 | 2004-02-29/P1Y                    | 2004-02-29T00:00:00 | 2005-02-28T23:59:59 | 2004-02-29          | 2005-02-28",
                "15 | P1Y/2005-02-28                    | 2004-02-28T00:00:00 | 2005-02-28T23:59:59 | 2004-02-28          | 2005-02-28",
                "16 | 2003-01-30T23:00-05:00/P1M        | 2003-01-31T04:00:00 | 2003-03-01T04:00:59 | 2003-01-31T04:00    | 2003-03-01T04:00",
                "17 | 2003-12-15T-:15/PT2H              | 2003-12-15T00:15:00 | 2003-12-16T01:15:59 | 2003-12-15T00:15    | 2003-12-16T01:15",
                "18 | 2003---15/P1D                     | 2003-01-15T00:00:00 | 2003-12-16T23:59:59 | 2003-01-15          | 2003-12-16",
                "19 | 2003-12-15T10:00+05:30/PT2H       | 2003-12-15T04:30:00 | 2003-12-15T06:30:59 | 2003-12-15T04:30    | 2003-12-15T06:30",
                "20 | 2003-12-15T10:00/PT0S             | 2003-12-15T10:00:00 | 2003-12-15T10:00:59 | 2003-12-15T10:00    | 2003-12-15T10:00",
                "21 | 2003-12-15T10:00:00/PT0.5S        | 2003-12-15T10:00:00 | 2003-12-15T10:00:01 | 2003-12-15T10:00:00 | 2003-12-15T10:00:01",
                "22 | 2003-12-15T10:00:59/PT30.5S       | 2003-12-15T10:00:59 | 2003-12-15T10:01:30 | 2003-12-15T10:00:59 | 2003-12-15T10:01:30",
                "23 | PT0.5S/2003-12-15T10:00:00        | 2003-12-15T09:59:59 | 2003-12-15T10:00:00 | 2003-12-15T09:59:59 | 2003-12-15T10:00:00",
                // T2 fold L1: an hour with a half-hour offset is minute-tier (EB1), on the end half
                // too
                "24 | PT2H/2003-12-15T10+05:30          | 2003-12-15T02:30:00 | 2003-12-15T05:29:59 | 2003-12-15T02:30    | 2003-12-15T05:29",
                "25 | 2003-12-15T04:40/2003-12-15T10+05:30 | 2003-12-15T04:40:00 | 2003-12-15T05:29:59 | 2003-12-15T04:40 | 2003-12-15T05:29",
                // T2 fold L2: dur/end starts at the earliest start that reaches the end (28-31 Jan
                // +
                // P1M = 28 Feb)
                "26 | P1MT2H/2003-03-01T01:00           | 2003-01-28T23:00:00 | 2003-03-01T01:00:59 | 2003-01-28T23:00    | 2003-03-01T01:00",
                // DP-C12 (PLAN-corej-iso-forms-date-portion P1b): the exact inverse of the addition
                // where a day's addition lands on the target day — L2's earlier backward order
                // started 27 a day early (29 Nov 22:00 + P1MT2H = 30 Dec 00:00)
                "27 | P1MT2H/2003-12-31                 | 2003-11-30T22:00:00 | 2003-12-31T23:59:59 | 2003-11-30          | 2003-12-31",
                // RV-O23-M M-2 (b): a target day in the clamp gap (no day plus a month is 31 March,
                // 30 March, 31 December, 30 March from P1MT48H) keeps the shipped placement, L2's
                // earlier order — 28 and 31 Feb 23:15 / 28 Feb / 30 Nov (P1b moved them past the
                // gap: 1 March, 1 March, 1 December), 31 a day before the clamp day itself
                "28 | P1MT8H/2003-04--T07:15            | 2003-02-28T23:15:00 | 2003-04-30T07:15:59 | 2003-02-28T23:15    | 2003-04-30T07:15",
                "29 | P1M/2003-03-30                    | 2003-02-28T00:00:00 | 2003-03-30T23:59:59 | 2003-02-28          | 2003-03-30",
                "30 | P1M/2003-12-31                    | 2003-11-30T00:00:00 | 2003-12-31T23:59:59 | 2003-11-30          | 2003-12-31",
                "31 | P1MT48H/2003-04-01T00:00          | 2003-02-27T00:00:00 | 2003-04-01T00:00:59 | 2003-02-27T00:00    | 2003-04-01T00:00"
        })
        void placed(int row, String value, String lower, String upper, String earliest,
                String latest)
        {
            assertEquals(lower, IsoDateBounds.lower(value), "lower");
            assertEquals(upper, IsoDateBounds.upper(value), "upper");
            IsoDateBounds.Hull hull = IsoDateBounds.hullOf(value);
            assertNotNull(hull, "hullOf");
            assertEquals(lower, hull.lower(), "hullOf.lower");
            assertEquals(upper, hull.upper(), "hullOf.upper");
            assertFalse(hull.determined(), "an interval is never determined (D5)");
            assertTrue(IsoDateBounds.canPosition(value), "canPosition");
            assertFalse(IsoDateBounds.isDetermined(value), "isDetermined");
            assertEquals(earliest, IsoDateComparison.bound(value, false), "earliest_possible");
            assertEquals(latest, IsoDateComparison.bound(value, true), "latest_possible");
            assertTrue(CalendarDates.isValidDate(value), "valid (IV1)");
            assertFalse(IsoDateBounds.intervalInverted(value), "a duration never runs backwards");
        }


        /** Row 24 — pins: null before this plan and after it. */
        @ParameterizedTest
        @ValueSource(strings =
        {
                // DI-2: no year, or no date half at all
                "-----T07:15/PT2H", "--12-15/P1D", "R5/PT2H",
                // DI-5: a computed bound outside 0000-9999, a component too large to add
                "9999-12-31/P1D", "P1D/0000-01-01", "2003/P99999999999Y",
                // DI-11 / D6: a signed, doubled or malformed duration half, three components
                "2003-12-15/-P1D", "PT2H/PT2H", "2003-12-15T10:00/PT2h",
                "2003-12-15T10:00/PT2H/2003-12-16"
        })
        void unplaced(String value)
        {
            assertNull(IsoDateBounds.lower(value), "lower");
            assertNull(IsoDateBounds.upper(value), "upper");
            assertNull(IsoDateBounds.hullOf(value), "hullOf");
            assertFalse(IsoDateBounds.canPosition(value), "canPosition");
            assertNull(IsoDateComparison.bound(value, false), "earliest_possible");
            assertNull(IsoDateComparison.bound(value, true), "latest_possible");
        }
    }


    /**
     * Section 7 item 1 — the oracle: the D1 hull computed with {@code java.time} from a
     * hand-written candidate range of the date half (first and last candidate second, local time,
     * the half's own offset), every candidate second and its last nanosecond moved by the duration
     * ({@code plus(Period).plus(Duration)} / {@code minus}), converted to UTC, each end rendered as
     * its containing second. Never calls engine code for the expected value. ⚠ Row 12's
     * {@code P1.5M}: {@code Period} holds no fraction, so the oracle re-implements the rule (the
     * half month at Q1's longest month, 0.5 × 31 d) — that row checks the arithmetic, not the rule.
     */
    @Nested
    class Oracle
    {

        @ParameterizedTest(name = "#{0} {1}")
        @CsvSource(delimiter = '|', value =
        {
                // row | value | first candidate | last candidate | offset | forward | period |
                // duration
                "1  | 2003-12-15T10:00/PT2H           | 2003-12-15T10:00:00 | 2003-12-15T10:00:59 | Z      | true  | P0D     | PT2H",
                "2  | PT2H/2003-12-15T10:00           | 2003-12-15T10:00:00 | 2003-12-15T10:00:59 | Z      | false | P0D     | PT2H",
                "3  | 2003-12-15/P1D                  | 2003-12-15T00:00:00 | 2003-12-15T23:59:59 | Z      | true  | P1D     | PT0S",
                "4  | P1D/2003-12-15                  | 2003-12-15T00:00:00 | 2003-12-15T23:59:59 | Z      | false | P1D     | PT0S",
                "5  | 2003/P1Y                        | 2003-01-01T00:00:00 | 2003-12-31T23:59:59 | Z      | true  | P1Y     | PT0S",
                "6  | 2003-12-15T10:00:00/P1DT2H30M   | 2003-12-15T10:00:00 | 2003-12-15T10:00:00 | Z      | true  | P1D     | PT2H30M",
                "7  | 2003-12-15T10:00/PT0.5H         | 2003-12-15T10:00:00 | 2003-12-15T10:00:59 | Z      | true  | P0D     | PT30M",
                "8  | 2003-12-15T10:00/P4.5W          | 2003-12-15T10:00:00 | 2003-12-15T10:00:59 | Z      | true  | P31D    | PT12H",
                "9  | 2003-01-31/P1M                  | 2003-01-31T00:00:00 | 2003-01-31T23:59:59 | Z      | true  | P1M     | PT0S",
                "10 | 2003-02-10/P1M                  | 2003-02-10T00:00:00 | 2003-02-10T23:59:59 | Z      | true  | P1M     | PT0S",
                "11 | P1M/2003-03-15                  | 2003-03-15T00:00:00 | 2003-03-15T23:59:59 | Z      | false | P1M     | PT0S",
                "12 | 2003-02-10/P1.5M                | 2003-02-10T00:00:00 | 2003-02-10T23:59:59 | Z      | true  | P1M     | PT372H",
                "13 | 2003-12-15T10:00/P1Y2M3DT4H5M6S | 2003-12-15T10:00:00 | 2003-12-15T10:00:59 | Z      | true  | P1Y2M3D | PT4H5M6S",
                "14 | 2004-02-29/P1Y                  | 2004-02-29T00:00:00 | 2004-02-29T23:59:59 | Z      | true  | P1Y     | PT0S",
                "15 | P1Y/2005-02-28                  | 2005-02-28T00:00:00 | 2005-02-28T23:59:59 | Z      | false | P1Y     | PT0S",
                "16 | 2003-01-30T23:00-05:00/P1M      | 2003-01-30T23:00:00 | 2003-01-30T23:00:59 | -05:00 | true  | P1M     | PT0S",
                "17 | 2003-12-15T-:15/PT2H            | 2003-12-15T00:15:00 | 2003-12-15T23:15:59 | Z      | true  | P0D     | PT2H",
                "18 | 2003---15/P1D                   | 2003-01-15T00:00:00 | 2003-12-15T23:59:59 | Z      | true  | P1D     | PT0S",
                "19 | 2003-12-15T10:00+05:30/PT2H     | 2003-12-15T10:00:00 | 2003-12-15T10:00:59 | +05:30 | true  | P0D     | PT2H",
                "20 | 2003-12-15T10:00/PT0S           | 2003-12-15T10:00:00 | 2003-12-15T10:00:59 | Z      | true  | P0D     | PT0S",
                "21 | 2003-12-15T10:00:00/PT0.5S      | 2003-12-15T10:00:00 | 2003-12-15T10:00:00 | Z      | true  | P0D     | PT0.5S",
                "22 | 2003-12-15T10:00:59/PT30.5S     | 2003-12-15T10:00:59 | 2003-12-15T10:00:59 | Z      | true  | P0D     | PT30.5S",
                "23 | PT0.5S/2003-12-15T10:00:00      | 2003-12-15T10:00:00 | 2003-12-15T10:00:00 | Z      | false | P0D     | PT0.5S",
                // T2 fold L3: dur/end with an offset; a masked date half with an offset
                "24 | P1M/2003-03-01T02:00+05:00      | 2003-03-01T02:00:00 | 2003-03-01T02:00:59 | +05:00 | false | P1M     | PT0S",
                "25 | 2003-12--T07:15+05:00/P1M      | 2003-12-01T07:15:00 | 2003-12-31T07:15:59 | +05:00 | true  | P1M     | PT0S"
        })
        void theEngineHullIsTheOracleHull(int row, String value, String first, String last,
                String offset, boolean forward, String period, String duration)
        {
            ZoneOffset zone = ZoneOffset.of(offset);
            Period p = Period.parse(period);
            Duration d = Duration.parse(duration);
            List<LocalDateTime> candidates = candidates(LocalDateTime.parse(first),
                    LocalDateTime.parse(last));
            LocalDateTime lo = null;
            LocalDateTime hi = null;
            for (LocalDateTime c : candidates)
            {
                for (long nanos : new long[]
                {
                        0L, 999_999_999L
                })
                {
                    OffsetDateTime anchor = c.plusNanos(nanos).atOffset(zone);
                    OffsetDateTime moved = forward ? anchor.plus(p).plus(d)
                            : anchor.minus(p).minus(d);
                    LocalDateTime start = utc(forward ? anchor : moved);
                    LocalDateTime end = utc(forward ? moved : anchor);
                    lo = lo == null || start.isBefore(lo) ? start : lo;
                    hi = hi == null || end.isAfter(hi) ? end : hi;
                }
            }
            assertEquals(SECOND.format(lo), IsoDateBounds.lower(value), "lower #" + row);
            assertEquals(SECOND.format(hi), IsoDateBounds.upper(value), "upper #" + row);
        }


        /**
         * T2 fold L2 — an oracle independent of the engine's backward arithmetic: the earliest
         * start a FORWARD search finds whose {@code + period + duration} lands in the end half's
         * candidate range (UTC, minute steps from five days before the naive inverse). The old
         * oracle above subtracts in the engine's own order and was blind to the clamp. The DP-C12
         * rows ({@code PLAN-corej-iso-forms-date-portion} P1b) are the values L2's earlier backward
         * order started a day early.
         */
        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', value =
        {
                "P1MT2H/2003-03-01T01:00 | 2003-03-01T01:00:00 | 2003-03-01T01:00:59 | P1M | PT2H",
                "P1M/2003-03-15          | 2003-03-15T00:00:00 | 2003-03-15T23:59:59 | P1M | PT0S",
                "P1Y/2005-02-28          | 2005-02-28T00:00:00 | 2005-02-28T23:59:59 | P1Y | PT0S",
                // DP-C12: where L2's earlier backward order started a day early
                "P1MT2H/2003-12-31       | 2003-12-31T00:00:00 | 2003-12-31T23:59:59 | P1M | PT2H",
                "P1Y2M3DT4H5M6S/2003-01-31 | 2003-01-31T00:00:00 | 2003-01-31T23:59:59 | P1Y2M3D | PT4H5M6S",
                "P1MT2H/2003-05-31T01:00 | 2003-05-31T01:00:00 | 2003-05-31T01:00:59 | P1M | PT2H"
        })
        void theDurEndLowerIsTheEarliestStartAForwardSearchReaches(String value, String first,
                String last, String period, String duration)
        {
            LocalDateTime lo = LocalDateTime.parse(first);
            LocalDateTime hi = LocalDateTime.parse(last).plusNanos(999_999_999L);
            Period p = Period.parse(period);
            Duration d = Duration.parse(duration);
            LocalDateTime earliest = null;
            for (LocalDateTime t = lo.minus(p).minus(d).minusDays(5); !t.isAfter(hi); t = t
                    .plusMinutes(1))
            {
                LocalDateTime end = t.plus(p).plus(d);
                if (!end.isBefore(lo) && !end.isAfter(hi))
                {
                    earliest = t;
                    break;
                }
            }
            assertNotNull(earliest, "the search found a start");
            assertEquals(SECOND.format(earliest), IsoDateBounds.lower(value), value);
        }


        /** Every second when the range spans at most a day, else each day's first and last. */
        private static List<LocalDateTime> candidates(LocalDateTime first, LocalDateTime last)
        {
            List<LocalDateTime> out = new ArrayList<>();
            if (ChronoUnit.SECONDS.between(first, last) <= 86_400)
            {
                for (LocalDateTime t = first; !t.isAfter(last); t = t.plusSeconds(1))
                {
                    out.add(t);
                }
                return out;
            }
            for (LocalDateTime day = first.toLocalDate().atStartOfDay(); !day
                    .isAfter(last); day = day.plusDays(1))
            {
                LocalDateTime lo = day.isBefore(first) ? first : day;
                LocalDateTime hi = day.plusDays(1).minusSeconds(1);
                out.add(lo);
                out.add(hi.isAfter(last) ? last : hi);
            }
            return out;
        }


        private static LocalDateTime utc(OffsetDateTime t)
        {
            return t.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime()
                    .truncatedTo(ChronoUnit.SECONDS);
        }
    }


    /**
     * D71a over the clipped hulls; {@code fires} clips both operands at the finer tier (F4), so the
     * tier the interval reports (DI-3, the date half's) is what decides against a day operand.
     */
    @Nested
    class Comparisons
    {

        @ParameterizedTest(name = "{0} {1} {2}: {3}")
        @CsvSource(delimiter = '|', value =
        {
                "2003-12-15T10:00/PT2H | <  | 2003-12-15T12:30      | true",
                "2003-12-15T10:00/PT2H | <  | 2003-12-15T12:00      | false",
                "2003-12-15T10:00/PT2H | <= | 2003-12-15T12:00      | true",
                "2003-12-15T10:00/PT2H | >  | 2003-12-15T09:59      | true",
                "2003-12-15T10:00/PT2H | >  | 2003-12-15T10:00      | false",
                "2003-12-15T10:00/PT2H | != | 2003-12-16            | true",
                "2003-12-15T10:00/PT2H | != | 2003-12-15            | false",
                "2003-12-15T10:00/PT2H | == | 2003-12-15            | false",
                "2003-12-15T10:00/PT2H | == | 2003-12-15T10:00/PT2H | false",
                "2003-12-15T10:00/PT2H | <  | 2003-12-15T13:00/PT1H | true",
                "PT2H/2003-12-15T10:00 | <  | 2003-12-15T10:01      | true",
                "2003-12-15/P1D        | != | 2003-12-16            | false",
                "2003-12-15/P1D        | <  | 2003-12-17            | true",
                // DI-2: no year, no hull — keeps saturating (H1b)
                "-----T07:15/PT2H      | != | 2003-12-15            | true",
                "-----T07:15/PT2H      | == | 2003-12-15            | false",
                // T2 fold L1: the end half keeps the minute (hull 02:30-05:29 UTC): not certainly
                // <= 05
                "PT2H/2003-12-15T10+05:30 | <= | 2003-12-15T05     | false",
                "2003-12-15T04:40/2003-12-15T10+05:30 | <= | 2003-12-15T05 | false",
                "PT2H/2003-12-15T10+05:30 | <= | 2003-12-15T06     | true",
                // T2 fold L2: the hull reaches 28 January, so 30 January is not certainly earlier
                "P1MT2H/2003-03-01T01:00  | >  | 2003-01-30        | false",
                "P1MT2H/2003-03-01T01:00  | >  | 2003-01-27        | true",
                // DP-C12: no start before 30 November 22:00 reaches 31 December, so the value is
                // certainly after 29 November (L2's earlier order placed it on the 29th)
                "P1MT2H/2003-12-31        | >  | 2003-11-29        | true",
                "P1MT2H/2003-12-31        | >  | 2003-11-30        | false"
        })
        void d71a(String a, String op, String b, boolean fires)
        {
            assertEquals(fires, fire(a, op, b), a + " " + op + " " + b);
        }


        private static boolean fire(String a, String op, String b)
        {
            return switch (op)
            {
            case "<" -> IsoDateComparison.fires(a, b, -1, false, false);
            case "<=" -> IsoDateComparison.fires(a, b, -1, true, false);
            case ">" -> IsoDateComparison.fires(a, b, 1, false, false);
            case "==" -> IsoDateComparison.fires(a, b, 0, false, false);
            case "!=" -> IsoDateComparison.fires(a, b, 0, false, true);
            default -> throw new IllegalArgumentException(op);
            };
        }


        /** DI-3: the tier is the date half's, so the bound clip keeps the computed minute. */
        @Test
        void theTierIsTheDateHalfs()
        {
            assertEquals("2003-12-15T12:00", IsoDateComparison.bound(A, true));
            assertEquals("2003-12-15T10:00", IsoDateComparison.bound(A, false));
        }
    }


    /**
     * Section 7 items 3 and 6 over {@code IsoDateCorpus.all()}: the one parser (DI-11) —
     * {@code canPosition ⇒ isValidDate}, and a valid duration interval whose date half has a year
     * and a hull is placed unless its computed bound leaves 0000–9999 (DI-5, named); and
     * {@code readOrderBounds} never throws.
     */
    @Nested
    class Corpus
    {

        private static final Set<String> OUT_OF_RANGE = Set.of("9999-12-31/P1D", "P1D/0000-01-01",
                "2003/P99999999999Y");

        @Test
        void onePositionsOnlyIfValidAndEveryValidOneWithAYearIsPlaced()
        {
            int durationIntervals = 0;
            Set<String> placedButInvalid = new TreeSet<>();
            Set<String> validButUnplaced = new TreeSet<>();
            for (String s : IsoDateCorpus.all())
            {
                String[] halves = IsoDateBounds.intervalHalves(s);
                if (halves == null || (halves[0].charAt(0) != 'P' && halves[1].charAt(0) != 'P'))
                {
                    continue;
                }
                durationIntervals++;
                boolean placed = IsoDateBounds.canPosition(s);
                boolean valid = CalendarDates.isValidDate(s);
                if (placed && !valid)
                {
                    placedButInvalid.add(s);
                }
                String date = halves[0].charAt(0) == 'P' ? halves[1] : halves[0];
                if (valid && !placed && Character.isDigit(date.charAt(0))
                        && IsoDateBounds.canPosition(date))
                {
                    validButUnplaced.add(s);
                }
            }
            assertTrue(durationIntervals > 40, "the corpus holds the duration intervals");
            assertEquals(Set.of(), placedButInvalid, "canPosition => isValidDate");
            Set<String> expected = new TreeSet<>(OUT_OF_RANGE);
            expected.retainAll(Set.copyOf(IsoDateCorpus.all()));
            assertEquals(expected, validButUnplaced,
                    "valid, with a year and a placed date half, yet unplaced: only the range cases");
        }


        @Test
        void readOrderBoundsNeverThrows()
        {
            long[] lower = new long[1];
            long[] upper = new long[1];
            byte[] tier = new byte[1];
            int read = 0;
            for (String s : IsoDateCorpus.all())
            {
                read += IsoDateComparison.readOrderBounds(s, lower, upper, tier, 0) ? 1 : 0;
            }
            assertTrue(read > 0);
            // DI-3: the order tier of row 1 is the minute (2: day 0, hour 1, minute 2, second 3)
            assertTrue(IsoDateComparison.readOrderBounds(A, lower, upper, tier, 0));
            assertEquals(2, tier[0], "the date half's tier");
        }
    }


    /** {@code relation="same_or_next_day"}: the day window reads the hull like any value. */
    @Nested
    class DayWindow
    {

        @ParameterizedTest(name = "end {0} start {1}: {2}")
        @CsvSource(delimiter = '|', value =
        {
                "2003-12-14T23:00      | 2003-12-15T10:00/PT2H | true",
                "2003-12-13            | 2003-12-15T10:00/PT2H | false",
                "PT2H/2003-12-16T10:00 | 2003-12-17T10:00      | true"
        })
        void sameOrNextDay(String end, String start, boolean within)
        {
            assertEquals(within, IsoDateComparison.withinDayWindow(end, start));
        }
    }
}
