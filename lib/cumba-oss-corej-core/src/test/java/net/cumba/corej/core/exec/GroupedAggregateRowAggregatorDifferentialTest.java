package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.stream.Stream;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@code PLAN-feature-finding-merge-function-partners} FP-D6, confirmation look CL-P24 LOW-3: the
 * fused {@link GroupedAggregate.RowAggregator}s answer <b>exactly</b> the value their plain
 * {@link GroupedAggregate.Aggregator} answers — the same cell instance — over mixed number / text,
 * missing, tied and filtered blocks, and the row and tie count FP-D4 specifies: the winning cell's
 * row and how many candidate rows carry the winner ({@code max}: an equal number in a numeric
 * block, the same candidate text in a textual one; the date extremes: the same candidate text), no
 * row for a missing answer.
 */
class GroupedAggregateRowAggregatorDifferentialTest
{

    private static IDataValue num(long aValue)
    {
        return RealTables.of("N").lng("N", aValue).build().getDataValue(0, 0);
    }


    private static IDataValue dbl(double aValue)
    {
        return RealTables.of("D").dbl("D", aValue).build().getDataValue(0, 0);
    }


    private static IDataValue str(String aValue)
    {
        return RealTables.of("S").str("S", aValue).build().getDataValue(0, 0);
    }


    private static IDataValue miss()
    {
        return new DataValueMissing(MissingValue.MIS);
    }


    private static @Nullable BitSet drop(int aRows, int... aDropped)
    {
        if (aDropped.length == 0)
        {
            return null;
        }
        BitSet keep = new BitSet();
        keep.set(0, aRows);
        for (int d : aDropped)
        {
            keep.clear(d);
        }
        return keep;
    }


    /**
     * The fused answer is the plain one: the same cell instance when the plain answer is a cell of
     * the block, else the same computed missing (a fresh instance per call, so equal by identity of
     * its missing value).
     */
    private static void assertSameAnswer(IDataValue aPlain, IDataValue aFused, IDataValue[] aCells)
    {
        boolean aCell = java.util.Arrays.stream(aCells).anyMatch(c -> c == aPlain);
        if (aCell)
        {
            assertSame(aPlain, aFused, "the same cell as the plain aggregator");
            return;
        }
        assertEquals(net.cumba.corej.core.expr.eval.TypedValue.missingIdentityOf(aPlain),
                net.cumba.corej.core.expr.eval.TypedValue.missingIdentityOf(aFused),
                "the same computed missing as the plain aggregator");
        assertEquals(aPlain.getClass(), aFused.getClass());
    }


    /** A case: its cells, the dropped rows, the expected row and tie count. */
    private static Arguments maxCase(String aName, IDataValue[] aCells, int[] aDropped, int aRow,
            int aTies)
    {
        return Arguments.of(aName, aCells, aDropped, aRow, aTies);
    }


    static Stream<Arguments> maxCases()
    {
        return Stream.of(maxCase("single top", new IDataValue[]
        {
                num(5), num(9), num(3)
        }, new int[0], 1, 1), maxCase("numeric tie, long and double", new IDataValue[]
        {
                num(9), num(5), dbl(9.0)
        }, new int[0], 0, 2), maxCase("a number before a text ranks by its text", new IDataValue[]
        {
                num(9), str("1")
        }, new int[0], 0, 1), maxCase("textual tie", new IDataValue[]
        {
                str("B"), str("A"), str("B")
        }, new int[0], 0, 2), maxCase("all missing", new IDataValue[]
        {
                miss(), miss()
        }, new int[0], -1, 0), maxCase("the filter drops the top", new IDataValue[]
        {
                num(95), num(9), str("1")
        }, new int[]
        {
                0
        }, 1, 1), maxCase("a blank is no candidate", new IDataValue[]
        {
                str(""), num(3)
        }, new int[0], 1, 1), maxCase("numbers around a text all rank as text", new IDataValue[]
        {
                num(2), str("10"), num(7)
        }, new int[0], 2, 1), maxCase("a missing beside a tie", new IDataValue[]
        {
                num(4), miss(), num(4)
        }, new int[0], 0, 2));
    }


    @ParameterizedTest(name = "max: {0}")
    @MethodSource("maxCases")
    void maxRowOfAnswersMaxOfsValueAndItsRow(String aName, IDataValue[] aCells, int[] aDropped,
            int aRow, int aTies)
    {
        IndexHelper.Rows rows = IndexHelper.Rows.all(aCells.length);
        BitSet keep = drop(aCells.length, aDropped);
        IDataValue plain = GroupedAggregate.maxOf(r -> aCells[r], rows, keep);
        IDataValue[] out = new IDataValue[1];
        long packed = GroupedAggregate.maxRowOf(r -> aCells[r], rows, keep, out, 0);
        assertSameAnswer(plain, out[0], aCells);
        assertEquals(aRow, (int) (packed >> Integer.SIZE), "the winning row");
        assertEquals(aTies, (int) packed, "the rows tied at the winner");
        assertEquals(aTies == 1 ? aRow : -1, GroupedAggregate.recordedRow(packed),
                "a tie or a missing answer records no row (FP-D4)");
    }


    static Stream<Arguments> dateCases()
    {
        List<Arguments> out = new ArrayList<>();
        Object[][] blocks =
        {
                {
                        "single extreme", new String[]
                        {
                                "2020-01-01", "2020-03-01", "2020-02-01"
                        }, new int[0]
                },
                {
                        "tie", new String[]
                        {
                                "2020-02-01", "2020-01-01", "2020-02-01"
                        }, new int[0]
                },
                {
                        "a missing candidate", new String[]
                        {
                                null, "2020-01-05", "2020-01-04"
                        }, new int[0]
                },
                {
                        "the filter drops the extreme", new String[]
                        {
                                "2020-01-01", "2020-03-01", "2020-02-01"
                        }, new int[]
                        {
                                1
                        }
                },
                {
                        "partial beside complete", new String[]
                        {
                                "2020-02", "2020-02-15", "2020-01-31"
                        }, new int[0]
                },
                {
                        "all missing", new String[]
                        {
                                null, null
                        }, new int[0]
                }
        };
        for (Object[] b : blocks)
        {
            for (boolean findMax : new boolean[]
            {
                    true, false
            })
            {
                for (boolean indeterminate : new boolean[]
                {
                        false, true
                })
                {
                    for (boolean precise : new boolean[]
                    {
                            false, true
                    })
                    {
                        out.add(Arguments.of(b[0], b[1], b[2], findMax, indeterminate, precise));
                    }
                }
            }
        }
        return out.stream();
    }


    @ParameterizedTest(name = "date: {0} max={3} indeterminate={4} precise={5}")
    @MethodSource("dateCases")
    void dateExtremeRowOfAnswersDateExtremeOfsValueAndItsRow(String aName, String[] aTexts,
            int[] aDropped, boolean aFindMax, boolean aIndeterminate, boolean aPrecise)
    {
        IDataValue[] cells = new IDataValue[aTexts.length];
        for (int i = 0; i < cells.length; i++)
        {
            cells[i] = aTexts[i] == null ? miss() : str(aTexts[i]);
        }
        IndexHelper.Rows rows = IndexHelper.Rows.all(cells.length);
        BitSet keep = drop(cells.length, aDropped);
        IDataValue plain = GroupedAggregate.dateExtremeOf(r -> cells[r], rows, keep, aFindMax,
                aIndeterminate, aPrecise);
        IDataValue[] out = new IDataValue[1];
        long packed = GroupedAggregate.dateExtremeRowOf(r -> cells[r], rows, keep, aFindMax,
                aIndeterminate, aPrecise, out, 0);
        assertSameAnswer(plain, out[0], cells);
        // the specification, independently: the first kept row whose candidate text is the
        // answer's, and how many kept rows carry it; none for a missing answer
        String winner = net.cumba.corej.core.expr.eval.TypedValue.missingIdentityOf(plain) != null
                ? null
                : Extremes.extremeCandidate(plain);
        int row = -1;
        int ties = 0;
        for (int r = 0; r < cells.length && winner != null; r++)
        {
            if ((keep == null || keep.get(r)) && winner.equals(Extremes.extremeCandidate(cells[r])))
            {
                row = row < 0 ? r : row;
                ties++;
            }
        }
        assertEquals(row, (int) (packed >> Integer.SIZE), "the winning row");
        assertEquals(ties, (int) packed, "the rows carrying the winning text");
    }
}
