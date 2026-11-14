package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import net.cumba.corej.core.expr.eval.Primitives;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Runbook W1b RO, coordinator D11 / D19, owner O22: {@link CellOrder} — the ONE reusable ordering
 * ({@code sequence}'s sort keys, {@code is_increasing}; {@code is_sorted_by} adopts it in W2 SB2) —
 * classifies a sort key over its cells (numeric iff every present cell is a number, else ISO then
 * text, a four-digit cell a year) and is a <b>total order</b>: the engine's ISO relations are not
 * ({@code ScalarSemantics.compareIso} truncates to the shorter precision, so {@code 2020-01-15}
 * equals both {@code T08:00} and {@code T10:00} — not transitive — and the hull comparison leaves
 * partial vs complete unordered), and {@code TimSort} throws on a group of 32+ rows under such a
 * comparator. Here ISO cells are ordered by (lower bound, text) — owner O23: a value and a finer
 * value starting at the same instant keep text order — the rest as text, a blank and a missing last
 * — one class after another, transitive and antisymmetric over every triple.
 */
class CellOrderTest
{

    /** 40 ISO cells of mixed precision, with masks, intervals, offsets, duplicates and blanks. */
    private static List<Object> mixedPrecision()
    {
        List<Object> cells = new ArrayList<>(List.of("2020-01-15", "2020-01-15T08:00",
                "2020-01-15T10:00", "2020-01", "2020", "2020-01-15T08:00:00", "2020-01-14",
                "2020-01-16", "2020-01-15T23:59:59", "2020-01-15T00:00", "2019-12-31", "2020-02",
                "2020-01-15/2020-01-20", "2020-01-10/2020-01-15", "2020-01--", "2020---15",
                "2020-01-15T08:00:00+02:00", "2020-01-15T08:00:00Z", "2021", "2020-01-15T07:59",
                "2020-01-15T08", "2020-01-1", "UNK", "", "2020-01-15", "2020-01", "NOT DONE",
                "2020-13-45", "2020-01-15T08:00", "2020-06-30", "2020-01-15T12:00:00",
                "2020-01-15T12", "2020-01-15T12:00", "1999-12-31T23:59:59", "2020-01-15/2020-01-15",
                "2020-01/2020-02", "2020-01-15T08:00:01", "2020-01-15T07", "2020-01-02",
                "2020-01-03"));
        assertEquals(40, cells.size(), "the 40-row group");
        return cells;
    }


    /** {@code a} against {@code b} in the key made of {@code cells} plus the two. */
    private static int compare(List<?> cells, Object a, Object b)
    {
        List<Object> all = new ArrayList<>(cells);
        all.add(a);
        all.add(b);
        return CellOrder.key(all).compare(all.size() - 2, all.size() - 1);
    }


    /** {@code a} against {@code b} in the key made of the two alone. */
    private static int compare(Object a, Object b)
    {
        return compare(List.of(), a, b);
    }


    private static void assertTotalOrder(List<Object> cells)
    {
        CellOrder.Key key = CellOrder.key(cells);
        int n = cells.size();
        for (int i = 0; i < n; i++)
        {
            assertEquals(0, key.compare(i, i), "reflexive " + i);
            for (int j = 0; j < n; j++)
            {
                int ij = key.compare(i, j);
                int ji = key.compare(j, i);
                assertEquals(Integer.signum(ij), -Integer.signum(ji),
                        "antisymmetric: " + cells.get(i) + " vs " + cells.get(j));
                for (int k = 0; k < n; k++)
                {
                    int jk = key.compare(j, k);
                    int ik = key.compare(i, k);
                    if (ij <= 0 && jk <= 0)
                    {
                        assertTrue(ik <= 0, "transitive: " + cells.get(i) + " <= " + cells.get(j)
                                + " <= " + cells.get(k) + " but not <= " + cells.get(k));
                    }
                    if (ij == 0 && jk == 0)
                    {
                        assertEquals(0, ik, "equal cells stay equal through a third");
                    }
                }
            }
        }
    }


    @Test
    void aFortyRowMixedPrecisionGroupIsATotalOrderAndSortsStably()
    {
        List<Object> cells = mixedPrecision();
        assertTotalOrder(cells);
        // the stable merge sort of the decorated key (R5 A-M2) over shuffles of the group — the
        // "Comparison method violates its general contract" failure mode of a non-total order
        // (D19) is TimSort's; the order must hold whatever the input order
        Random random = new Random(19L);
        for (int round = 0; round < 25; round++)
        {
            List<Object> shuffled = new ArrayList<>(cells);
            Collections.shuffle(shuffled, random);
            CellOrder.Key key = CellOrder.key(shuffled);
            int[] positions = new int[shuffled.size()];
            for (int i = 0; i < positions.length; i++)
            {
                positions[i] = i;
            }
            SortKeys.stableSort(positions, key::compare);
            for (int i = 1; i < positions.length; i++)
            {
                int c = key.compare(positions[i - 1], positions[i]);
                assertTrue(c < 0 || (c == 0 && positions[i - 1] < positions[i]),
                        shuffled.get(positions[i - 1]) + " before " + shuffled.get(positions[i])
                                + " (a tie keeps the given order)");
            }
        }
    }


    @Test
    void isoCellsOrderByLowerBoundThenText()
    {
        assertTrue(compare("2020-01", "2020-01-15") < 0, "a partial before the complete");
        assertTrue(compare("2020-01-15", "2020-01-15T08:00") < 0,
                "a date (hull from 00:00) before its datetime");
        assertTrue(compare("2020-01-15T08:00", "2020-01-15T10:00") < 0,
                "two datetimes by instant — never equal through the date they share");
        assertTrue(compare("2020-01-15T08:00", "2020-01-15") > 0);
        assertTrue(compare("2020-01-15", "2020-01-15/2020-01-20") < 0, "same lower bound: by text");
        assertTrue(compare("2020-01-15T08:00", "2020-01-15T08:00:00") < 0,
                "same lower bound at two precisions: by text, the coarser first (O23), never"
                        + " equal");
        assertEquals(0, compare("2020-01-15", "2020-01-15"));
        assertTrue(compare("2020-01-15T08:00:00+02:00", "2020-01-15T08:00:00Z") < 0,
                "an offset is applied instant-preserving");
        assertTrue(compare("UNK", "2020-01-15") > 0, "an unpositionable text after dates");
        assertTrue(compare("2020-13-45", "2020-01-15") > 0, "an invalid date is text");
    }


    /**
     * {@code PLAN-corej-iso-forms-date-portion} RV-O23-M L-2: a duration before an end is placed by
     * its hull's lower bound ({@code IsoParts}), so DP-C12 and M-2 (b) move its place. Reachable:
     * the exact earliest start of {@code P1MT2H/2003-12-31} is 30 November 22:00, after
     * {@code 2003-11-30T12:00} (L2's earlier backward order placed it on 29 November 22:00,
     * before). No start reaches {@code P1M/2003-12-31}: it keeps the shipped clamp placement, 30
     * November 00:00, before {@code 2003-11-30T12:00} (P1b had moved it past the gap, to 1
     * December).
     */
    @Test
    void aDurationBeforeAnEndIsPlacedByItsHullsLowerBound()
    {
        assertTrue(compare("P1MT2H/2003-12-31", "2003-11-30T12:00") > 0,
                "the exact earliest start, 30 November 22:00");
        assertTrue(compare("P1MT2H/2003-12-31", "2003-11-30T23:00") < 0);
        assertTrue(compare("P1M/2003-12-31", "2003-11-30T12:00") < 0,
                "the shipped clamp placement, 30 November 00:00");
        assertTrue(compare("P1M/2003-12-31", "2003-11-29T23:00") > 0);
        assertTotalOrder(new ArrayList<>(List.of("P1MT2H/2003-12-31", "P1M/2003-12-31",
                "2003-11-30T12:00", "2003-11-30T23:00", "2003-11-29T23:00", "2003-12-01",
                "P1M/2003-03-30", "2003-02-28", "2003-03-01")));
    }


    @Test
    void aCoarserValueStartingAtTheSameInstantKeepsTextOrder()
    {
        // owner O23 (2026-10-09): (lower bound, text) — the dropped upper-bound tier ordered each
        // of these pairs finer first
        assertTrue(compare("2015", "2015-01") < 0, "the year before its first month");
        assertTrue(compare("2015-01", "2015-01-01") < 0, "the month before its first day");
        assertTrue(compare("2015", "2015-01-01") < 0, "the year before its first day");
        assertTrue(compare("2020-01-15", "2020-01-15T00:00") < 0, "the day before its midnight");
        assertTrue(compare("2020-01-15T00:00", "2020-01-15T00:00:00") < 0);
        assertTrue(compare("T08:00", "T08:00:00") < 0, "a time before its first second");
        assertTrue(compare("2015-01", "2015") > 0);
        // a later lower bound still decides first: the year starts before every later value
        assertTrue(compare("2015", "2015-01-02") < 0);
        assertTrue(compare("2015-12", "2015") > 0);
        // unchanged: a cell no bound places sorts after every dated cell
        for (String unplaceable : List.of("2020-02-30", "2020-01-15 08:00", "2015-UN-UN"))
        {
            assertTrue(compare(unplaceable, "2099") > 0, unplaceable + " after the year 2099");
            assertTrue(compare(unplaceable, "2099-12-31T23:59:59") > 0,
                    unplaceable + " after the latest datetime");
        }
        assertTotalOrder(new ArrayList<>(List.of("2015", "2015-01", "2015-01-01", "2015-01-01T00",
                "2015-01-01T00:00", "2015-01-01T00:00:00", "2015-01--", "2015---01",
                "2015-01-01/2015-01-02", "2015-01-01T00:00:00Z", "2014-12-31T23:00:00-01:00",
                "2015-02", "2014", "2020-02-30", "2020-01-15 08:00", "2015-UN-UN", "T08:00",
                "T08:00:00", "", "UNK")));
    }


    /**
     * Owner O24 (2026-10-09, supersedes O23's (lower bound, text)): ISO values compare PART BY PART
     * - year, month, day, hour, minute, second, millisecond - a MISSING part below every present
     * value of that part; a UTC offset normalises first (where there is a time to shift); ties fall
     * back to the text.
     */
    @Test
    void isoValuesCompareByPartsAMissingPartLowest()
    {
        assertTrue(compare("2012---15", "2012-01-01") < 0, "a masked month is lowest");
        assertTrue(compare("2012-01-01", "2012-12-31") < 0);
        assertTrue(compare("2012", "2012---15") < 0, "a missing month and day before a day");
        assertTrue(compare("2012-06--", "2012-06-01") < 0, "a masked day is lowest");
        String[] chain =
        {
                "2015", "2015-01", "2015-01-01", "2015-01-01T08", "2015-01-01T08:30",
                "2015-01-01T08:30:00", "2015-01-01T08:30:00.5"
        };
        for (int i = 1; i < chain.length; i++)
        {
            assertTrue(compare(chain[i - 1], chain[i]) < 0, chain[i - 1] + " < " + chain[i]);
        }
        for (String dated : List.of("0001-01-01", "2012", "2012---15", "2099-12-31T23:59:59"))
        {
            assertTrue(compare("----06-15", dated) < 0, "a masked year before " + dated);
        }
        assertTrue(compare("--06-15", "----06-16") < 0, "two masked years by month and day");
        assertTrue(compare("2020-01-15T10:00+02:00", "2020-01-15T09:00Z") < 0,
                "UTC first: 08:00Z before 09:00Z");
        assertTrue(compare("2020-01-15T00:30+01:00", "2020-01-14T23:45") < 0,
                "the shift crosses the day: 23:30Z on the 14th, before 23:45");
        assertTrue(compare("2020-01-15+05:00", "2020-01-15") > 0,
                "a date without a time ignores the offset; equal parts fall back to text");
        assertTrue(compare("2020-01-15T08:00:00.250", "2020-01-15T08:00:00.3") < 0,
                "milliseconds compare by value");
        // the invalid and non-ISO cells stay after every dated cell (O23 #2)
        for (String unplaceable : List.of("2020-02-30", "2015-UN-UN", "2020-01-15 08:00",
                "----13-01"))
        {
            assertTrue(compare(unplaceable, "2099-12-31T23:59:59") > 0, unplaceable);
            assertTrue(compare(unplaceable, "----06-15") > 0, unplaceable);
        }
    }


    /** Owner O24 #2: a whitespace-only cell is blank, placed by nulls= like "". */
    @Test
    void aWhitespaceOnlyCellIsBlank()
    {
        CellOrder.Key blanks = CellOrder.key(List.of("2020-01-01", "   ", ""));
        assertTrue(blanks.blankOrMissing(1), "whitespace is blank");
        assertTrue(blanks.compare(0, 1) < 0);
    }


    /** O24: the 40-cell group plus masked dates stays a total order and TimSort-safe. */
    @Test
    void aMaskedDateGroupIsATotalOrder()
    {
        List<Object> cells = mixedPrecision();
        cells.addAll(List.of("----06-15", "--06-15", "2020---01", "2020-01-", "2019-12--",
                "----01-01", "2020-01-15T08:00:00.123", "2020-01-15T08:00:00.123+00:00", "  ",
                "2020-01-15T09:00+01:00", "2020-01-15T07:00-01:00", "2020-02-29", "2021-02-29"));
        assertTotalOrder(cells);
        Random random = new Random(24L);
        for (int round = 0; round < 25; round++)
        {
            List<Object> shuffled = new ArrayList<>(cells);
            Collections.shuffle(shuffled, random);
            CellOrder.Key key = CellOrder.key(shuffled);
            int[] positions = new int[shuffled.size()];
            for (int i = 0; i < positions.length; i++)
            {
                positions[i] = i;
            }
            SortKeys.stableSort(positions, key::compare);
            for (int i = 1; i < positions.length; i++)
            {
                assertTrue(key.compare(positions[i - 1], positions[i]) <= 0);
            }
            List<Integer> boxed = new ArrayList<>();
            for (int i = 0; i < shuffled.size(); i++)
            {
                boxed.add(i);
            }
            boxed.sort(key::compare); // TimSort: throws on a non-total order
            for (int i = 0; i < positions.length; i++)
            {
                assertEquals(0, key.compare(boxed.get(i), positions[i]), "the two sorts agree");
            }
        }
    }


    @Test
    void aYearAmongDatesIsAYearAndAnAllNumberKeyIsNumeric()
    {
        // R5 A-M1, owner O22 (a): the class is the KEY's — judged per cell, "2021" was a number
        // and sorted before every date (the cannot-fail "2019" < "2020-01-01" pinned nothing)
        assertTrue(compare("2021", "2020-06-15") > 0, "the year 2021 after 2020-06-15");
        assertTrue(compare("2020", "2020-06-15") < 0, "the year 2020 spans and starts first");
        assertTrue(compare("2020-06-15", "2021") < 0);
        assertFalse(CellOrder.key(List.of("2021", "2020-06-15")).numeric());
        // an all-number key is numeric — the years too, and "9" before "10"
        CellOrder.Key numbers = CellOrder.key(List.of("9", "10", "2021", "2020"));
        assertTrue(numbers.numeric());
        assertTrue(numbers.compare(0, 1) < 0, "9 before 10");
        assertTrue(numbers.compare(3, 2) < 0, "2020 before 2021 as numbers");
        // a number in a mixed key is text (D11: numeric iff EVERY present cell is a number)
        assertTrue(compare(List.of("UNK"), "9", "10") > 0, "\"9\" after \"10\" as text");
        assertTrue(compare(List.of("UNK"), "2", "UNK") < 0);
        // blanks and missings do not make a key non-numeric
        CellOrder.Key withGaps = CellOrder.key(java.util.Arrays.asList("10", "", null, "9"));
        assertTrue(withGaps.numeric());
        assertTrue(withGaps.compare(3, 0) < 0);
    }


    @Test
    void numbersThenTextThenBlankThenMissing()
    {
        assertTrue(compare("9", "10") < 0, "numeric text orders numerically");
        assertTrue(compare(9.0, "10") < 0, "a numeric cell and numeric text agree");
        assertTrue(compare("2020-01-15", "b") < 0, "a date before plain text");
        assertTrue(compare("a", "b") < 0);
        assertTrue(compare("b", "") < 0, "a blank is last, with the missing");
        assertTrue(compare("b", new Primitives.MissingMember(MissingValue.MIS)) < 0);
        assertTrue(compare("", new Primitives.MissingMember(MissingValue.MIS)) < 0,
                "a blank before a missing marker");
        assertEquals(0, compare(new Primitives.MissingMember(MissingValue.MIS),
                new Primitives.MissingMember(MissingValue.MIS)));
        assertTrue(compare("1.0", "1") > 0, "equal numbers tie-break by text (total)");
        assertTotalOrder(new ArrayList<>(List.of("9", "10", 9.0, 10L, "2", "2020-01-15", "b", "a",
                "", new Primitives.MissingMember(MissingValue.MIS),
                new Primitives.MissingMember(MissingValue.NA), "1.0", "1", "-0", "0", "1e2", "100",
                "x1", "2020")));
        assertTotalOrder(new ArrayList<>(List.of("9", "10", 9.0, 10L, "2", "",
                new Primitives.MissingMember(MissingValue.MIS),
                new Primitives.MissingMember(MissingValue.NA), "1.0", "1", "-0", "0", "1e2")));
    }


    /**
     * CJ-2 W4 (MSG) — {@link CellOrder#compareText}'s missing arm, as its contract states it: a
     * missing after every text, two missings by their marker's declared order (a {@code null}
     * before every marker). ⚠ Reached through the public API only: its one production caller,
     * {@code OrderedLists.isIncreasing}, answers before comparing when any element is missing.
     */
    @Test
    void compareTextPutsAMissingAfterEveryTextAndOrdersTwoMissingsByMarker()
    {
        Object mis = new Primitives.MissingMember(MissingValue.MIS);
        assertEquals(1, CellOrder.compareText(mis, "a"), "a missing after a text");
        assertEquals(-1, CellOrder.compareText("a", mis), "a text before a missing");
        assertEquals(1, CellOrder.compareText(null, "a"), "null is a missing too");
        assertEquals(0, CellOrder.compareText(mis, new Primitives.MissingMember(MissingValue.MIS)),
                "two equal markers tie");
        assertEquals(-1, CellOrder.compareText(null, mis), "a null before every marker");
        assertEquals(1, CellOrder.compareText(mis, null));
        assertEquals(Integer.signum(MissingValue.MIS.compareTo(MissingValue.NA)),
                Integer.signum(
                        CellOrder.compareText(mis, new Primitives.MissingMember(MissingValue.NA))),
                "two markers by their declared order");
    }


    /**
     * CJ-2 W2 (SCAN) — {@code parse}: the intended contract, as the parser's own comment states it,
     * is that a number here is digits, a sign, a point and an exponent, nothing else; every other
     * spelling {@code Double.parseDouble} admits (a type suffix, {@code Infinity}, {@code NaN}, a
     * hex float) is text. CJ-2 C15: a hex float ({@code 0x1p3}, {@code 0x1.8p1}) passed the first /
     * last character guard and read as a number; it is text now, by the one JDK-only-form check
     * {@code ScalarSemantics.isJdkOnlyNumberForm} (GS4 (b)) that {@code is_numeric} and
     * {@code isIntegerString} use too.
     */
    @ParameterizedTest
    @CsvSource(
    {
            "5, true", "-5, true", "+5, true", ".5, true", "5., true", "-.5, true", "+0.5, true",
            "1e3, true", "-1E-3, true", "0, true", "1d, false", "1f, false", "NaN, false",
            "-Infinity, false", "Infinity, false", "e5, false", "-, false", "+, false", "., false",
            "5e, false", "1e999, false", "a5, false", "5a, false", "'', false", "0x1p3, false",
            "0x1.8p1, false", "-0X1P3, false"
    })
    void aTextIsANumberOnlyInTheDigitsSignPointAndExponentSpelling(String text, boolean numeric)
    {
        assertEquals(numeric, CellOrder.isNumeric(text), "'" + text + "'");
    }


    /**
     * CJ-2 W5 (BOOLRET): {@link CellOrder#isNumeric} on a value that is no text — a finite
     * {@link Number} is a number, a non-finite one is not, and a missing (a marker or {@code null})
     * is never one, whatever its encoding.
     */
    @Test
    void aFiniteNumberIsNumericANonFiniteOneAndAMissingAreNot()
    {
        assertTrue(CellOrder.isNumeric(1.5));
        assertTrue(CellOrder.isNumeric(-3L));
        assertFalse(CellOrder.isNumeric(Double.NaN));
        assertFalse(CellOrder.isNumeric(Double.POSITIVE_INFINITY));
        assertFalse(CellOrder.isNumeric(null));
        assertFalse(CellOrder.isNumeric(new Primitives.MissingMember(MissingValue.MIS_A)));
    }


    /**
     * CJ-2 W5 (RETVAL): two missings of a decorated key tie on their packed class and are then
     * ordered by their marker's declared order — the key's own tie-break, not the list order.
     */
    @Test
    void twoMissingsOfAKeyOrderByTheirMarker()
    {
        CellOrder.Key key = CellOrder.key(List.of(new Primitives.MissingMember(MissingValue.MIS_B),
                new Primitives.MissingMember(MissingValue.MIS_A),
                new Primitives.MissingMember(MissingValue.MIS_B)));
        assertEquals(Integer.signum(MissingValue.MIS_B.compareTo(MissingValue.MIS_A)),
                Integer.signum(key.compare(0, 1)));
        assertEquals(Integer.signum(MissingValue.MIS_A.compareTo(MissingValue.MIS_B)),
                Integer.signum(key.compare(1, 0)));
        assertEquals(0, key.compare(0, 2), "one marker ties");
    }


    /**
     * CJ-2 W6 (LOGIC): a numeric cell's comparable value is its number — a {@code LONG} and a
     * {@code DOUBLE} cell alike — and a character cell's is its text.
     */
    @Test
    void aNumericCellComparesAsItsNumber()
    {
        net.cumba.datatable.IDataTable t = RealTables.of("T").lng("N", 5L).dbl("D", 2.5)
                .str("S", "5").build();
        assertEquals(5L, CellOrder.valueOf(t.getDataValue(0, 0)));
        assertEquals(2.5, CellOrder.valueOf(t.getDataValue(0, 1)));
        assertEquals("5", CellOrder.valueOf(t.getDataValue(0, 2)));
    }


    /**
     * CJ-2 W7 (MATH): two missings of a key tie on their class and are ordered by their marker's
     * declared order, which their text order does not follow — {@code ._} precedes {@code .}, while
     * the text {@code "."} precedes {@code "._"}.
     */
    @Test
    void twoMissingsOrderByTheirMarkerNotTheirText()
    {
        Object underscore = new Primitives.MissingMember(MissingValue.MIS__);
        Object dot = new Primitives.MissingMember(MissingValue.MIS);
        assertTrue(underscore.toString().compareTo(dot.toString()) > 0,
                "premise: the text order is the reverse");
        CellOrder.Key key = CellOrder.key(List.of(underscore, dot));
        assertTrue(key.compare(0, 1) < 0, "._ precedes .");
        assertTrue(key.compare(1, 0) > 0);
    }
}
