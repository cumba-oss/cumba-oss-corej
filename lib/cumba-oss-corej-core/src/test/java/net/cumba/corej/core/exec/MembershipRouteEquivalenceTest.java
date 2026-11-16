package net.cumba.corej.core.exec;

import static net.cumba.corej.core.exec.ScanRouteFixtures.CountingColumn;
import static net.cumba.corej.core.exec.ScanRouteFixtures.FakeReader;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import net.cumba.corej.core.ShallowStackExtension;
import net.cumba.corej.core.expr.eval.ColumnVector;
import net.cumba.corej.core.expr.eval.Primitives;
import net.cumba.corej.core.expr.eval.Primitives.MemberSet;
import net.cumba.datatable.IColumnReader;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.testkit.ColumnReaderContract;
import net.cumba.datatable.values.DataValueBoolean;
import net.cumba.datatable.values.DataValueDouble;
import net.cumba.datatable.values.DataValueLong;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueOther;
import net.cumba.datatable.values.DataValueString;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * {@code PLAN-merged-table-scan-operators} T8 — the proof of T3. {@link Primitives#membership}
 * prepares its members once per call (the numeric arm's texts parsed once into a {@code double[]})
 * and, over a column whose reader is {@code DIRECT} with a typed read, reads the rows without a
 * value box. The oracle is the public {@link Primitives#isMember(IDataValue, MemberSet)} called per
 * row on the column's box — its body (and {@code isMember(IDataValue, Set)}'s) byte-unchanged from
 * the start HEAD (ST-4) — never the operator's own boxed route, which carries the hoist. Every
 * row's verdict and every row's box reads are compared, the latter against the rows the design
 * sends to the box, computed independently of the engine. Byte-identical in both engine twins.
 */
@ExtendWith(ShallowStackExtension.class)
class MembershipRouteEquivalenceTest
{

    /** The member sets of section 8 (b). */
    private static List<MemberSet> sets()
    {
        return List.of(MemberSet.ofStrings(Set.of()), MemberSet.ofStrings(Set.of("A", "a")),
                MemberSet.ofStrings(Set.of("0")), MemberSet.ofStrings(Set.of("")),
                MemberSet.ofStrings(Set.of("", "Y", "N")),
                MemberSet.ofStrings(Set.of("1", "1.0", "01")),
                MemberSet.ofStrings(Set.of("0", "5", "17")),
                MemberSet.ofStrings(Set.of("-0", "1e0", " 1")),
                MemberSet.ofStrings(Set.of("1e-13", "5.0E-14", "0.3")),
                MemberSet.ofStrings(Set.of("9007199254740993", "-9223372036854775808")),
                MemberSet.ofStrings(Set.of("Infinity", "-Infinity", "NaN")),
                MemberSet.ofStrings(Set.of("x", "B", "abc")),
                MemberSet.ofStrings(Set.of("0", "ABC", "")),
                // the Step C tolerance boundary: 4.9999999999991 renders "5" and is not 5
                MemberSet.ofStrings(Set.of("4.9999999999991", "5.000000000001")),
                MemberSet.of(List.of("A", MissingValue.MIS)),
                MemberSet.of(List.of(MissingValue.MIS_A, "0", "")),
                MemberSet.of(List.of(MissingValue.MIS_UNKNOWN, MissingValue.MIS_Z)),
                MemberSet.of(List.of(new DataValueDouble(5e-14), new DataValueDouble(0.0), "ABC")),
                MemberSet.of(List.of(new DataValueLong(5L), new DataValueString("0"), "5", "x")),
                MemberSet.of(List.of(new DataValueDouble(1.5), MissingValue.MIS, "17")));
    }

    /**
     * The (column, kind, set, negate) calls compared over real tables, exactly per twin (review M2)
     * — 40 per (column, kind): 768 of them over the internal datatable, 512 over the OSS one.
     */
    private static final int CALLS = ScanRouteFixtures.perTwin(30_720, 20_480);

    /** What one sweep saw. */
    private static final class Tally
    {

        final TreeSet<String> verdicts = new TreeSet<>();

        final TreeSet<String> routes = new TreeSet<>();

        final Set<String> typedLayouts = new TreeSet<>();

        final ScanRouteFixtures.Builds builds = new ScanRouteFixtures.Builds();

        int calls;
    }

    @Test
    void membershipAnswersTheStartHeadVerdictAndRouteOnEveryRowOfEveryColumn()
    {
        Tally tally = new Tally();
        for (DataValueType type : DataValueType.values())
        {
            List<Object[]> contents = ScanRouteFixtures.scanContents(type);
            for (int k = 0; k < contents.size(); k++)
            {
                for (boolean raw : new boolean[]
                {
                        false, true
                })
                {
                    String layout = raw ? "raw" : "buffer";
                    IDataTable table = ScanRouteFixtures.tableOf(tally.builds, type,
                            contents.get(k), raw);
                    if (table == null)
                    {
                        continue; // a typed buffer refuses this content, by name: no column
                    }
                    IDataTableColumn real = table.getColumn(0);
                    IColumnReader readerOf = real.reader();
                    String where = type + "/" + layout + "/content " + k;
                    sweep(tally, new CountingColumn(real, readerOf, null), type, where, layout);
                    if (readerOf.kind() == IColumnReader.Kind.DIRECT)
                    {
                        // the same cells behind a SLOW reader: the hoisted boxed route
                        sweep(tally, new CountingColumn(real, readerOf, IColumnReader.Kind.SLOW),
                                type, where + "/as-SLOW", layout + "-as-SLOW");
                    }
                }
            }
        }
        assertEquals(List.of(), List.copyOf(tally.verdicts),
                "membership vs the start HEAD's verdict (" + tally.calls + " calls)");
        assertEquals(List.of(), List.copyOf(tally.routes), "membership's route per row");
        assertTrue(
                tally.typedLayouts
                        .containsAll(Set.of("STRING/buffer", "DOUBLE/buffer", "LONG/buffer")),
                "the reader route ran for " + tally.typedLayouts);
        tally.builds.assertAccounted();
        assertEquals(CALLS, tally.calls, "calls compared");
    }


    private static void sweep(Tally tally, CountingColumn column, DataValueType declared,
            String where, String layout)
    {
        IColumnReader reader = column.reader();
        boolean typed = ScanRouteFixtures.membershipReadsTyped(reader.kind(), reader.type());
        // one call after another over different sets: a prepared member list kept across calls
        // (ST-11) answers the previous set
        for (MemberSet set : sets())
        {
            for (boolean negate : new boolean[]
            {
                    false, true
            })
            {
                compare(tally, column, declared, set, negate, typed,
                        where + " " + set + " negate=" + negate);
                tally.calls++;
                if (typed && !layout.contains("SLOW"))
                {
                    tally.typedLayouts.add(reader.type() + "/" + layout);
                }
            }
        }
    }


    private static void compare(Tally tally, CountingColumn column, DataValueType declared,
            MemberSet set, boolean negate, boolean typed, String at)
    {
        int rows = Math.toIntExact(column.getRowCount());
        BitSet expected = new BitSet(rows);
        int[] expectedBoxes = new int[rows];
        RuntimeException oracleFailure = null;
        try
        {
            for (int r = 0; r < rows; r++)
            {
                IDataValue box = column.getDataValue(r); // the oracle's reads are reset below
                if (negate != Primitives.isMember(box, set))
                {
                    expected.set(r);
                }
                expectedBoxes[r] = typed ? ScanRouteFixtures.membershipTypedBoxReads(box,
                        column.reader().type(), !set.missing().isEmpty()) : 1;
            }
        }
        catch (RuntimeException e)
        {
            oracleFailure = e;
        }
        column.reset();
        BitSet actual;
        try
        {
            actual = Primitives.membership(new ColumnVector("C", column, declared), set, rows,
                    negate);
        }
        catch (RuntimeException e)
        {
            if (oracleFailure == null || oracleFailure.getClass() != e.getClass())
            {
                tally.verdicts.add(at + " threw " + e + ", the oracle " + oracleFailure);
            }
            return;
        }
        if (oracleFailure != null)
        {
            tally.verdicts.add(at + " the oracle threw " + oracleFailure + ", membership answered");
            return;
        }
        if (!expected.equals(actual))
        {
            BitSet diff = (BitSet) expected.clone();
            diff.xor(actual);
            tally.verdicts.add(at + " rows " + diff + " differ (expected " + expected + ")");
        }
        int[] counted = column.boxReads();
        if (!Arrays.equals(expectedBoxes, counted))
        {
            List<Integer> off = new ArrayList<>();
            for (int r = 0; r < rows; r++)
            {
                if (expectedBoxes[r] != counted[r])
                {
                    off.add(r);
                }
            }
            tally.routes.add(at + " typed=" + typed + " box reads differ on rows " + off
                    + " (first: expected " + expectedBoxes[off.get(0)] + ", read "
                    + counted[off.get(0)] + ")");
        }
    }


    private static BitSet oracle(List<IDataValue> boxes, MemberSet set)
    {
        BitSet expected = new BitSet(boxes.size());
        for (int r = 0; r < boxes.size(); r++)
        {
            if (Primitives.isMember(boxes.get(r), set))
            {
                expected.set(r);
            }
        }
        return expected;
    }


    private static List<IDataValue> ordinary(DataValueType type)
    {
        return switch (type)
        {
        case STRING -> List.of(new DataValueString(""), new DataValueString("a"),
                new DataValueString("0"), new DataValueString(" "),
                new DataValueMissing(MissingValue.MIS), new DataValueMissing(MissingValue.MIS_A),
                new DataValueMissing(MissingValue.MIS_ERROR));
        case DOUBLE -> List.of(new DataValueDouble(0.0), new DataValueDouble(-0.0),
                new DataValueDouble(5.0), new DataValueDouble(5e-14),
                new DataValueDouble(Double.NaN), new DataValueMissing(MissingValue.MIS),
                new DataValueMissing(MissingValue.MIS_A));
        default -> List.of(new DataValueLong(0L), new DataValueLong(5L),
                new DataValueLong(Long.MIN_VALUE), new DataValueLong(9_007_199_254_740_993L),
                new DataValueMissing(MissingValue.MIS), new DataValueMissing(MissingValue.MIS_Z));
        };
    }


    @Test
    void aDirectReaderOfATypedReadAnswersWithoutABoxPerRow()
    {
        int calls = 0;
        for (DataValueType type : List.of(DataValueType.STRING, DataValueType.DOUBLE,
                DataValueType.LONG))
        {
            List<IDataValue> boxes = ordinary(type);
            ColumnReaderContract.check(
                    new FakeReader(boxes, type, IColumnReader.Kind.DIRECT, false),
                    r -> boxes.get(Math.toIntExact(r)), boxes.size(), type + " fake");
            for (MemberSet set : sets())
            {
                IColumnReader reader = new FakeReader(boxes, type, IColumnReader.Kind.DIRECT, true);
                // the declared type of the vector is not the reader's: the route, as the boxed
                // path, judges the column's own cells
                BitSet actual = Primitives
                        .membership(
                                new ColumnVector("C",
                                        ScanRouteFixtures.column(boxes, reader, true,
                                                new AtomicInteger()),
                                        DataValueType.OTHER),
                                set, boxes.size(), false);
                assertEquals(oracle(boxes, set), actual,
                        type + " " + set + ": the verdict without a box");
                calls++;
            }
        }
        assertTrue(calls >= 60, calls + " box-free calls");
    }


    @Test
    void aBoxThatContradictsTheReadersTypeIsJudgedFromItsBoxAndOnlyThatRowIsBoxed()
    {
        List<IDataValue> doubles = List.of(new DataValueString(""), new DataValueString("5"),
                new DataValueDouble(5.0), new DataValueMissing(MissingValue.MIS),
                new DataValueOther(List.of()), new DataValueLong(0L));
        List<IDataValue> strings = List.of(new DataValueOther(List.of()),
                new DataValueOther(List.of("x")), new DataValueString(""), new DataValueLong(0L),
                new DataValueString("A"), new DataValueDouble(5.0));
        List<IDataValue> longs = List.of(new DataValueString(""), new DataValueLong(5L),
                new DataValueDouble(0.0), new DataValueBoolean(false),
                new DataValueMissing(MissingValue.MIS_B));
        int boxed = 0;
        for (List<IDataValue> boxes : List.of(doubles, strings, longs))
        {
            DataValueType type = boxes == doubles ? DataValueType.DOUBLE
                    : boxes == strings ? DataValueType.STRING : DataValueType.LONG;
            FakeReader fake = new FakeReader(boxes, type, IColumnReader.Kind.DIRECT, false);
            ColumnReaderContract.check(fake, r -> boxes.get(Math.toIntExact(r)), boxes.size(),
                    type + " contradicting fake");
            for (MemberSet set : sets())
            {
                CountingColumn column = new CountingColumn(
                        ScanRouteFixtures.column(boxes, fake, false, new AtomicInteger()), fake,
                        null);
                BitSet actual = Primitives.membership(new ColumnVector("C", column, type), set,
                        boxes.size(), false);
                String where = type + " " + set;
                assertEquals(oracle(boxes, set), actual, where + ": a contradicting box");
                int[] expectedBoxes = new int[boxes.size()];
                for (int r = 0; r < boxes.size(); r++)
                {
                    expectedBoxes[r] = ScanRouteFixtures.membershipTypedBoxReads(boxes.get(r), type,
                            !set.missing().isEmpty());
                    boxed += expectedBoxes[r];
                }
                assertEquals(Arrays.toString(expectedBoxes), Arrays.toString(column.boxReads()),
                        where + ": only the contradicting rows read their box");
            }
        }
        assertTrue(boxed > 0, "the contradiction arm fired");
    }


    @Test
    void aMarkerlessMissingBoxIsDecodedFromItsBoxWhenTheSetHoldsAMissing()
    {
        // F6 / ST-3: the reader answers MIS_UNKNOWN for a missing box with no marker and no NaN,
        // where the engine's identity decode answers MIS - a box no real value class produces
        int markerlessBoxed = 0;
        for (DataValueType type : List.of(DataValueType.STRING, DataValueType.DOUBLE,
                DataValueType.LONG))
        {
            List<IDataValue> boxes = List.of(ScanRouteFixtures.markerlessMissing(type),
                    new DataValueMissing(MissingValue.MIS),
                    new DataValueMissing(MissingValue.MIS_UNKNOWN),
                    ScanRouteFixtures.markerlessMissing(type));
            FakeReader fake = new FakeReader(boxes, type, IColumnReader.Kind.DIRECT, false);
            ColumnReaderContract.check(fake, r -> boxes.get(Math.toIntExact(r)), boxes.size(),
                    type + " markerless fake");
            for (MemberSet set : List.of(MemberSet.of(List.of(MissingValue.MIS, "A")),
                    MemberSet.of(List.of(MissingValue.MIS_UNKNOWN)),
                    MemberSet.ofStrings(Set.of("?", ""))))
            {
                CountingColumn column = new CountingColumn(
                        ScanRouteFixtures.column(boxes, fake, false, new AtomicInteger()), fake,
                        null);
                for (boolean negate : new boolean[]
                {
                        false, true
                })
                {
                    column.reset();
                    BitSet actual = Primitives.membership(new ColumnVector("C", column, type), set,
                            boxes.size(), negate);
                    BitSet expected = oracle(boxes, set);
                    if (negate)
                    {
                        expected.flip(0, boxes.size());
                    }
                    String where = type + " " + set + " negate=" + negate;
                    assertEquals(expected, actual, where);
                    int[] expectedBoxes = new int[boxes.size()];
                    for (int r = 0; r < boxes.size(); r++)
                    {
                        expectedBoxes[r] = ScanRouteFixtures.membershipTypedBoxReads(boxes.get(r),
                                type, !set.missing().isEmpty());
                        markerlessBoxed += expectedBoxes[r];
                    }
                    assertEquals(Arrays.toString(expectedBoxes), Arrays.toString(column.boxReads()),
                            where + ": box reads");
                }
            }
            BitSet ofMis = Primitives
                    .membership(
                            new ColumnVector("C",
                                    ScanRouteFixtures.column(boxes, fake, false,
                                            new AtomicInteger()),
                                    type),
                            MemberSet.of(List.of(MissingValue.MIS)), boxes.size(), false);
            assertEquals(BitSet.valueOf(new long[]
            {
                    0b1011L
            }), ofMis, type
                    + ": the markerless missing is a member of {MIS}, as the engine decodes it");
        }
        assertTrue(markerlessBoxed > 0, "the MIS_UNKNOWN arm fired on a typed call");
    }


    @Test
    void aSecondCallOverAnotherSetAnswersThatSet()
    {
        // ST-11: the prepared members are local to one call
        IDataTable table = RealTables.of("T").lng("L", 0L, 5L, 17L, 3L).build();
        ColumnVector col = new ColumnVector("L", table.getColumn(0), DataValueType.LONG);
        assertEquals(BitSet.valueOf(new long[]
        {
                0b0010L
        }), Primitives.membership(col, MemberSet.ofStrings(Set.of("5")), 4, false));
        assertEquals(BitSet.valueOf(new long[]
        {
                0b0101L
        }), Primitives.membership(col, MemberSet.ofStrings(Set.of("0", "17")), 4, false));
        assertEquals(BitSet.valueOf(new long[]
        {
                0b1000L
        }), Primitives.membership(
                new ColumnVector("L",
                        new CountingColumn(table.getColumn(0), table.getColumn(0).reader(),
                                IColumnReader.Kind.SLOW),
                        DataValueType.LONG),
                MemberSet.ofStrings(Set.of("3.0")), 4, false));
    }


    @Test
    void anyOtherReaderLeavesTheBoxedScanReadingOneBoxPerRow()
    {
        List<IDataValue> strings = ordinary(DataValueType.STRING);
        List<IDataValue> booleans = List.of(new DataValueBoolean(true),
                new DataValueMissing(MissingValue.MIS), new DataValueString(""));
        for (FakeReader reader : List.of(
                new FakeReader(strings, DataValueType.STRING, IColumnReader.Kind.SLOW, false),
                new FakeReader(strings, DataValueType.STRING, IColumnReader.Kind.UNION, false),
                new FakeReader(booleans, DataValueType.BOOLEAN, IColumnReader.Kind.DIRECT, false),
                new FakeReader(booleans, DataValueType.OTHER, IColumnReader.Kind.DIRECT, false)))
        {
            List<IDataValue> boxes = reader.type() == DataValueType.STRING ? strings : booleans;
            AtomicInteger boxReads = new AtomicInteger();
            MemberSet set = MemberSet.of(List.of("a", MissingValue.MIS));
            BitSet actual = Primitives.membership(new ColumnVector("C",
                    ScanRouteFixtures.column(boxes, reader, false, boxReads), reader.type()), set,
                    boxes.size(), false);
            String where = reader.kind() + " " + reader.type();
            assertEquals(oracle(boxes, set), actual, where);
            assertEquals(boxes.size(), boxReads.get(), where + ": one box per row");
            assertEquals(0, reader.reads.get(), where + ": the reader is not read");
        }
    }
}
