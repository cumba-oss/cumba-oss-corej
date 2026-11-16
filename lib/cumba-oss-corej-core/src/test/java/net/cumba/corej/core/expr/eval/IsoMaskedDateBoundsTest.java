package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.IsoDateCorpus;
import net.cumba.corej.core.exec.ScalarSemantics;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@code PLAN-iso-masked-date-bounds} — the IG's masked date-time forms get the hull of their
 * possible instants, the engine's one partial-date rule (EC-46: {@code 2012---15} is bounded by
 * January 15 and December 15). SDTMIG 3.4 &sect;4.4.2 p. 40 (3.3 &sect;4.4.2, 3.2 &sect;4.1.4.2,
 * SENDIG 3.1 / 3.1.1 &sect;4.4.2) also expresses uncertainty by leaving out the unknown components
 * of a date — row 2 {@code 2003-12-15T-:15} (hour unknown), row 3 {@code 2003-12-15T13:-:17}
 * (minute unknown), row 6 {@code -----T07:15} (date unknown).
 *
 * <p>
 * Decisions (the plan's table 1): MB1 every unknown component, omitted or right-truncated, at its
 * minimum / maximum; MB2 no year, no hull (D26); MB3 an offset shifts both ends (D25, EB1); MB4 the
 * precision is the finest present component; MB5 determined iff the date part is a complete day
 * (PI-Q4 (ii)); MB6 the D71a hull comparison unchanged; MB10 a certainly-backwards interval with a
 * masked half is invalid (Fix #212). The oracle below enumerates every candidate instant of each IG
 * form — it does not share the production walk.
 * </p>
 */
class IsoMaskedDateBoundsTest
{

    private static final DateTimeFormatter SECOND = DateTimeFormatter
            .ofPattern("uuuu-MM-dd'T'HH:mm:ss");

    /**
     * Every {@link IsoDateCorpus#OMITTED_COMPONENT_FORMS} entry with the components it carries
     * written out by hand ({@code null} = unknown) — year, month, day, hour, minute, second.
     */
    private static final Map<String, Integer[]> KNOWN = Map.ofEntries(
            Map.entry("2003-12-15T-:15", c(2003, 12, 15, null, 15, null)),
            Map.entry("2003-12-15T13:-:17", c(2003, 12, 15, 13, null, 17)),
            Map.entry("-----T07:15", c(null, null, null, 7, 15, null)),
            Map.entry("2003-12-15T-:15:17", c(2003, 12, 15, null, 15, 17)),
            Map.entry("2003-12-15T-:-:17", c(2003, 12, 15, null, null, 17)),
            Map.entry("-----T07", c(null, null, null, 7, null, null)),
            Map.entry("-----T-:15", c(null, null, null, null, 15, null)),
            Map.entry("2003---15T07:15", c(2003, null, 15, 7, 15, null)),
            Map.entry("2003-12--T07:15", c(2003, 12, null, 7, 15, null)),
            Map.entry("--12-15T07:15", c(null, 12, 15, 7, 15, null)),
            Map.entry("2003----T07", c(2003, null, null, 7, null, null)),
            Map.entry("----15", c(null, null, 15, null, null, null)));

    /** Decorations: an offset in each spelling, Z, a fraction, and the malformed ones. */
    private static final List<String> TAILS = List.of("", "Z", "+05:30", "-0100", "+05", "-03:45",
            ".5", "ZZ", "+01:00+01:00", "-99:99", "+01:60", ".");

    private static Integer[] c(@Nullable Integer y, @Nullable Integer mo, @Nullable Integer d,
            @Nullable Integer h, @Nullable Integer mi, @Nullable Integer s)
    {
        return new Integer[]
        {
                y, mo, d, h, mi, s
        };
    }

    @Nested
    @DisplayName("the hull is exactly the span of the candidate instants (brute force)")
    class Oracle
    {

        @Test
        void theTableCoversTheWholeCorpusList()
        {
            assertEquals(new java.util.TreeSet<>(IsoDateCorpus.OMITTED_COMPONENT_FORMS),
                    new java.util.TreeSet<>(KNOWN.keySet()),
                    "every IG omitted-component form in the corpus has a hand-written row");
        }


        @Test
        void everyFormEveryTail()
        {
            int placed = 0;
            int unplaced = 0;
            List<String> wrong = new ArrayList<>();
            for (String form : IsoDateCorpus.OMITTED_COMPONENT_FORMS)
            {
                LocalDateTime @Nullable [] local = span(KNOWN.get(form));
                for (String tail : TAILS)
                {
                    String s = form + tail;
                    String lo = IsoDateBounds.lower(s);
                    String hi = IsoDateBounds.upper(s);
                    IsoDateBounds.Hull hull = IsoDateBounds.hullOf(s);
                    String expectLo = null;
                    String expectHi = null;
                    if (local != null && CalendarDates.isValidDate(s))
                    {
                        int shift = offsetMinutes(tail);
                        expectLo = SECOND.format(local[0].minusMinutes(shift));
                        expectHi = SECOND.format(local[1].minusMinutes(shift));
                    }
                    if (!java.util.Objects.equals(expectLo, lo)
                            || !java.util.Objects.equals(expectHi, hi))
                    {
                        wrong.add(s + " -> [" + lo + ", " + hi + "], oracle [" + expectLo + ", "
                                + expectHi + "]");
                    }
                    if (expectLo == null)
                    {
                        unplaced++;
                        assertNull(hull, "hullOf(" + s + ")");
                        assertFalse(IsoDateBounds.canPosition(s), "canPosition(" + s + ")");
                        assertFalse(IsoDateBounds.isDetermined(s), "isDetermined(" + s + ")");
                        assertNull(IsoDateComparison.bound(s, false), "earliest(" + s + ")");
                    }
                    else
                    {
                        placed++;
                        assertNotNull(hull, "hullOf(" + s + ")");
                        assertEquals(expectLo, hull.lower(), "hullOf(" + s + ").lower");
                        assertEquals(expectHi, hull.upper(), "hullOf(" + s + ").upper");
                        assertTrue(IsoDateBounds.canPosition(s), "canPosition(" + s + ")");
                        // MB5: determined iff the date part is a complete calendar day
                        boolean day = KNOWN.get(form)[1] != null && KNOWN.get(form)[2] != null;
                        assertEquals(day, IsoDateBounds.isDetermined(s), "isDetermined(" + s + ")");
                        assertEquals(day, hull.determined(), "hullOf(" + s + ").determined");
                        String early = IsoDateComparison.bound(s, false);
                        String late = IsoDateComparison.bound(s, true);
                        assertNotNull(early, "earliest(" + s + ")");
                        assertNotNull(late, "latest(" + s + ")");
                        assertTrue(expectLo.startsWith(early) && expectHi.startsWith(late),
                                s + ": earliest/latest are the bounds at the value's precision: "
                                        + early + " / " + late);
                    }
                    // validity is this plan's non-goal: unchanged, and every placed value is valid
                    assertTrue(expectLo == null || CalendarDates.isPartialDate(s), "partial: " + s);
                }
            }
            assertEquals(List.of(), wrong, "the hull differs from the candidate span");
            assertTrue(placed > 20 && unplaced > 20, placed + " placed / " + unplaced + " not");
        }


        /** The earliest and latest local candidate of a component spec, or null without a year. */
        private static LocalDateTime @Nullable [] span(Integer[] k)
        {
            if (k[0] == null)
            {
                return null;
            }
            LocalDateTime min = null;
            LocalDateTime max = null;
            int y = k[0];
            for (int mo = 1; mo <= 12; mo++)
            {
                if (k[1] != null && k[1] != mo)
                {
                    continue;
                }
                int days = YearMonth.of(y, mo).lengthOfMonth();
                for (int d = 1; d <= days; d++)
                {
                    if (k[2] != null && k[2] != d)
                    {
                        continue;
                    }
                    for (int h = 0; h < 24; h++)
                    {
                        if (k[3] != null && k[3] != h)
                        {
                            continue;
                        }
                        for (int mi = 0; mi < 60; mi++)
                        {
                            if (k[4] != null && k[4] != mi)
                            {
                                continue;
                            }
                            for (int s = 0; s < 60; s++)
                            {
                                if (k[5] != null && k[5] != s)
                                {
                                    continue;
                                }
                                LocalDateTime t = LocalDateTime.of(y, mo, d, h, mi, s);
                                if (min == null || t.isBefore(min))
                                {
                                    min = t;
                                }
                                if (max == null || t.isAfter(max))
                                {
                                    max = t;
                                }
                            }
                        }
                    }
                }
            }
            return min == null ? null : new LocalDateTime[]
            {
                    min, max
            };
        }


        /** The offset a well-formed tail carries, in minutes east of UTC (0 for none / Z). */
        private static int offsetMinutes(String tail)
        {
            if (tail.length() < 3 || (tail.charAt(0) != '+' && tail.charAt(0) != '-'))
            {
                return 0;
            }
            String digits = tail.substring(1).replace(":", "");
            int hours = Integer.parseInt(digits.substring(0, 2));
            int minutes = digits.length() >= 4 ? Integer.parseInt(digits.substring(2, 4)) : 0;
            return (tail.charAt(0) == '+' ? 1 : -1) * (hours * 60 + minutes);
        }
    }


    @Nested
    @DisplayName("the semantics table (plan §2)")
    class Table
    {

        @ParameterizedTest(name = "{0} -> [{1}, {2}] earliest {3} latest {4}")
        @CsvSource(delimiter = '|', value =
        {
                "2003-12-15T-:15       | 2003-12-15T00:15:00 | 2003-12-15T23:15:59 | 2003-12-15T00:15    | 2003-12-15T23:15    | true",
                "2003-12-15T13:-:17    | 2003-12-15T13:00:17 | 2003-12-15T13:59:17 | 2003-12-15T13:00:17 | 2003-12-15T13:59:17 | true",
                "2003-12-15T-:15:17    | 2003-12-15T00:15:17 | 2003-12-15T23:15:17 | 2003-12-15T00:15:17 | 2003-12-15T23:15:17 | true",
                "2003-12-15T-:-:17     | 2003-12-15T00:00:17 | 2003-12-15T23:59:17 | 2003-12-15T00:00:17 | 2003-12-15T23:59:17 | true",
                "2003-12--T07:15       | 2003-12-01T07:15:00 | 2003-12-31T07:15:59 | 2003-12-01T07:15    | 2003-12-31T07:15    | false",
                "2004-02--T07:15       | 2004-02-01T07:15:00 | 2004-02-29T07:15:59 | 2004-02-01T07:15    | 2004-02-29T07:15    | false",
                "2003---15T07:15       | 2003-01-15T07:15:00 | 2003-12-15T07:15:59 | 2003-01-15T07:15    | 2003-12-15T07:15    | false",
                "2003---31T07:15       | 2003-01-31T07:15:00 | 2003-12-31T07:15:59 | 2003-01-31T07:15    | 2003-12-31T07:15    | false",
                "2003----T07           | 2003-01-01T07:00:00 | 2003-12-31T07:59:59 | 2003-01-01T07       | 2003-12-31T07       | false",
                "2003----T-:15         | 2003-01-01T00:15:00 | 2003-12-31T23:15:59 | 2003-01-01T00:15    | 2003-12-31T23:15    | false",
                "2003-12-15T-:15+05:30 | 2003-12-14T18:45:00 | 2003-12-15T17:45:59 | 2003-12-14T18:45    | 2003-12-15T17:45    | true",
                "2003-12-15T-:15Z      | 2003-12-15T00:15:00 | 2003-12-15T23:15:59 | 2003-12-15T00:15    | 2003-12-15T23:15    | true",
                "2003-12-15T-:15-0100  | 2003-12-15T01:15:00 | 2003-12-16T00:15:59 | 2003-12-15T01:15    | 2003-12-16T00:15    | true",
                "2003-12-15T13:-:17.5  | 2003-12-15T13:00:17 | 2003-12-15T13:59:17 | 2003-12-15T13:00:17 | 2003-12-15T13:59:17 | true",
                "2003----T07+05:30     | 2003-01-01T01:30:00 | 2003-12-31T02:29:59 | 2003-01-01T01:30    | 2003-12-31T02:29    | false",
                "2003----T07+05        | 2003-01-01T02:00:00 | 2003-12-31T02:59:59 | 2003-01-01T02       | 2003-12-31T02       | false",
                "'2003-12-15T-:15 '    | 2003-12-15T00:15:00 | 2003-12-15T23:15:59 | 2003-12-15T00:15    | 2003-12-15T23:15    | true"
        })
        void placed(String s, String lower, String upper, String earliest, String latest,
                boolean determined)
        {
            assertEquals(lower, IsoDateBounds.lower(s), "lower");
            assertEquals(upper, IsoDateBounds.upper(s), "upper");
            assertEquals(earliest, IsoDateComparison.bound(s, false), "earliest_possible");
            assertEquals(latest, IsoDateComparison.bound(s, true), "latest_possible");
            assertTrue(IsoDateBounds.canPosition(s), "canPosition");
            assertEquals(determined, IsoDateBounds.isDetermined(s), "isDetermined");
            assertTrue(CalendarDates.isValidDate(s.trim()), "valid (unchanged)");
            // the bounds trim (IsoDateBounds.core); the shape check does not (GS4 (b))
            assertTrue(ScalarSemantics.isMaskedDate(s.trim()), "masked (unchanged)");
            assertEquals(s.equals(s.trim()), ScalarSemantics.isMaskedDate(s), "padded: not masked");
        }


        @ParameterizedTest(name = "{0} has no hull")
        @CsvSource(delimiter = '|', value =
        {
                "-----T07:15           | MB2: row 6, the unknown date",
                "-----T07              | MB2", "-----T-:15            | MB2",
                "--12-15T07:15         | MB2: no year (D26)", "----15                | MB2",
                "--09                  | MB2", "-----T07:15+05:30     | MB2 with an offset",
                "2003-02-30T-:15       | an impossible day",
                "2003-12-15T-:60       | an impossible minute",
                "2003-12-15T24:-:17    | an impossible hour",
                "2003-13--T07:15       | an impossible month",
                "2003-12-15T-:15ZZ     | a stacked decoration (the core is read as written)",
                "2003-12-15T-:15+01:00+01:00 | a stacked offset",
                "2003-12-15T-:15-99:99 | an out-of-range offset (C13)",
                "9999-12-31T-:15-05:00 | a shift past year 9999 (review H1): both ends null",
                "0000-01-01T-:15+05:30 | a shift before year 0000 (review H1): both ends null",
                "-----T07:15/PT2H      | a duration interval without a year (MB2; MB9 was retired by PLAN-iso-duration-interval-bounds)",
                "' 2003-12-15T-:15'    | a leading blank: no ISO 8601 shape (GS4 (b), PF-cumba-corej round 3)"
        })
        void unplaced(String s, String why)
        {
            assertNull(IsoDateBounds.lower(s), why);
            assertNull(IsoDateBounds.upper(s), why);
            assertNull(IsoDateBounds.hullOf(s), why);
            assertFalse(IsoDateBounds.canPosition(s), why);
            assertFalse(IsoDateBounds.isDetermined(s), why);
            assertNull(IsoDateComparison.bound(s, false), why);
            assertNull(IsoDateComparison.bound(s, true), why);
        }


        @Test
        void theSdtmMaskedDatesAreUnchanged()
        {
            // the regex arms of maskedBound answer first; MB4 gives them the day tier as before
            assertEquals("2012-06-01T00:00:00", IsoDateBounds.lower("2012-06--"));
            assertEquals("2012-06-30T23:59:59", IsoDateBounds.upper("2012-06-"));
            assertEquals("2012-01-15T00:00:00", IsoDateBounds.lower("2012---15"));
            assertEquals("2012-12-15T23:59:59", IsoDateBounds.upper("2012--15"));
            assertEquals("2012-06-01", IsoDateComparison.bound("2012-06--", false));
            assertEquals("2012-12-15", IsoDateComparison.bound("2012---15", true));
            assertNull(IsoDateBounds.lower("----06-15"));
            assertFalse(IsoDateBounds.isDetermined("2012---15"));
        }
    }


    @Nested
    @DisplayName("comparisons take the D71a hull path (MB6) at the finest present component (MB4)")
    class Comparisons
    {

        @ParameterizedTest(name = "{0} {1} {2} -> {3}")
        @CsvSource(delimiter = '|', value =
        {
                "2003-12-15T-:15       | <  | 2003-12-16          | true",
                "2003-12-15T-:15       | >  | 2003-12-14          | true",
                "2003-12-15T-:15       | <  | 2003-12-15T23:30    | true",
                "2003-12-15T-:15       | <= | 2003-12-15T23:15    | true",
                "2003-12-15T-:15       | <  | 2003-12-15T23:15    | false",
                "2003-12-15T-:15       | >  | 2003-12-15T00:10    | true",
                "2003-12-15T-:15       | >= | 2003-12-15T00:15    | true",
                "2003-12-15T-:15       | >  | 2003-12-15T00:15    | false",
                "2003-12-15T-:15       | != | 2003-12-16          | true",
                "2003-12-15T-:15       | != | 2003-12-15          | false",
                "2003-12-15T-:15       | == | 2003-12-15          | false",
                "2003-12-15T-:15       | == | 2003-12-15T-:15     | false",
                "2003-12-15T-:15       | != | 2003-12-15T-:15     | false",
                "2003-12-16            | >  | 2003-12-15T-:15     | true",
                "2003-12-15            | != | 2003-12-15T-:15     | false",
                "2003-12-15T-:45       | <= | 2003-12-15T23       | false",
                "2003-12-15T-:45       | >= | 2003-12-15T00       | false",
                "2003-12-15T13:-:17    | <  | 2003-12-15T14:00    | true",
                "2003-12-15T13:-:17    | >  | 2003-12-15T12:59:59 | true",
                "2003-12-15T13:-:17    | >  | 2003-12-15T13:00:16 | true",
                "2003-12-15T13:-:17    | >  | 2003-12-15T13:00:17 | false",
                "2003-12-15T13:-:17    | == | 2003-12-15T13       | false",
                "2003-12-15T13:-:17    | != | 2003-12-15T13       | false",
                "2003-12-15T-:15+05:30 | <  | 2003-12-15T18:00    | true",
                "2003-12-15T-:15+05:30 | >  | 2003-12-14T18:44    | true",
                "2003-12-15T-:15+05:30 | >  | 2003-12-14          | false",
                "2003---15T07:15       | <  | 2004-01-01          | true",
                "2003---15T07:15       | >  | 2003-01-15T07:14    | true",
                "2003---15T07:15       | != | 2003-06-15T07:15    | false",
                "-----T07:15           | != | 2003-12-15          | true",
                "-----T07:15           | <  | 2003-12-15          | false",
                "2003-12-15            | != | -----T07:15         | true",
                "2003-12-15T10:00/PT2H | != | 2003-12-15          | false",
                "-----T07:15/PT2H      | != | 2003-12-15          | true"
        })
        void hullRule(String a, String op, String b, boolean expected)
        {
            int direction = switch (op)
            {
            case "<", "<=" -> -1;
            case ">", ">=" -> 1;
            default -> 0;
            };
            boolean orEqual = op.length() == 2 && op.charAt(1) == '=' && !"==".equals(op)
                    && !"!=".equals(op);
            boolean negate = "!=".equals(op);
            assertEquals(expected, IsoDateComparison.fires(a, b, direction, orEqual, negate),
                    a + " " + op + " " + b);
        }
    }


    @Nested
    @DisplayName("an interval with a masked-time half takes the Fix #212 ordering (MB10)")
    class Intervals
    {

        @ParameterizedTest(name = "{0} valid={1}")
        @CsvSource(
        {
                "2003-12-15T13:-:17/2003-12-15T12:30, false", "2003-12-16T-:15/2003-12-15, false",
                "2003-12-15T-:15/2003-12-15T10:00, true", "2003-12-15/2003-12-15T-:15, true",
                "2003-12-15T-:15/2003-12-16, true", "-----T07:15/2003-12-15, true"
        })
        void validity(String s, boolean valid)
        {
            assertEquals(valid, CalendarDates.isValidDate(s), s);
        }


        @Test
        void aForwardIntervalIsTheUnionOfItsHalves()
        {
            assertEquals("2003-12-14T00:00:00", IsoDateBounds.lower("2003-12-14/2003-12-15T-:15"));
            assertEquals("2003-12-15T23:15:59", IsoDateBounds.upper("2003-12-14/2003-12-15T-:15"));
            assertFalse(IsoDateBounds.isDetermined("2003-12-14/2003-12-15T-:15"), "D5");
            // an unplaceable half still makes both bounds null (D7)
            assertNull(IsoDateBounds.lower("-----T07:15/2003-12-15"));
        }
    }
}
