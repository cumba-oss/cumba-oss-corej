package net.cumba.corej.core.exec;

import static net.cumba.corej.core.exec.ScanRouteFixtures.CountingColumn;
import static net.cumba.corej.core.exec.ScanRouteFixtures.FakeReader;
import static net.cumba.corej.core.exec.ScanRouteFixtures.Target;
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
 * {@code PLAN-merged-table-scan-operators} T7 — the proof of T1. {@link Primitives#equality}
 * against a constant decodes the constant once per call and, over a column whose reader is
 * {@code DIRECT} with a typed read the call's mode covers, reads the rows without a value box. The
 * oracle is the start HEAD's un-hoisted verdict ({@link ScanRouteFixtures#headEquals}, a hand copy
 * of {@code equalsTypedAware} and its per-row target decode — ST-4), never the operator's own boxed
 * route, which carries the hoist. Every row's verdict is compared, and every row's <b>route</b>:
 * the column counts its box reads per row against the rows the design sends to the box, computed
 * here independently of the engine ({@link ScanRouteFixtures#equalityReadsTyped},
 * {@link ScanRouteFixtures#equalityTypedBoxReads}). Byte-identical in both engine twins.
 */
@ExtendWith(ShallowStackExtension.class)
class EqualityRouteEquivalenceTest
{

    /**
     * The targets of section 8 (a): literals, number payloads, cell-backed values, missings — and
     * (review L2) texts without a double that a number's rendering folds equal to under the case
     * fold ({@code "INFINITY"}, {@code "infinity"} against {@code +Infinity}'s {@code "Infinity"}).
     */
    private static List<Target> targets()
    {
        return List.of(Target.literal(""), Target.literal("A"), Target.literal("a"),
                Target.literal("INFINITY"), Target.literal("infinity"), Target.literal("0"),
                Target.literal("1"), Target.literal("1.0"), Target.literal(0L), Target.literal(1L),
                Target.literal(1.0), Target.literal(-0.0), Target.literal(9_007_199_254_740_993L),
                Target.literal(5e-14), Target.cell(DataValueType.DOUBLE, new DataValueDouble(1.5)),
                Target.cell(DataValueType.STRING, new DataValueString("A")),
                Target.cell(DataValueType.LONG, new DataValueLong(5L)),
                Target.cell(DataValueType.MISSING, new DataValueMissing(MissingValue.MIS)),
                Target.cell(DataValueType.STRING, new DataValueMissing(MissingValue.MIS_A)),
                Target.cell(DataValueType.DOUBLE, new DataValueMissing(MissingValue.MIS_UNKNOWN)));
    }

    /** The flags: case-insensitive, type-insensitive, forceNumeric — every combination. */
    private static final boolean[][] FLAGS =
    {
            {
                    false, false, false
            },
            {
                    true, false, false
            },
            {
                    false, true, false
            },
            {
                    false, false, true
            },
            {
                    true, true, false
            },
            {
                    true, false, true
            },
            {
                    false, true, true
            },
            {
                    true, true, true
            }
    };

    /**
     * The (column, kind, target, flags, negate) calls compared over real tables, exactly per twin
     * (review M2) — 320 per (column, kind): 768 of them over the internal datatable, 512 over the
     * OSS one (two fewer types, more contents refused).
     */
    private static final int CALLS = ScanRouteFixtures.perTwin(245_760, 163_840);

    /** What one sweep saw: disagreements and the routes / arms that ran. */
    private static final class Tally
    {

        final TreeSet<String> verdicts = new TreeSet<>();

        final TreeSet<String> routes = new TreeSet<>();

        final Set<String> typedLayouts = new TreeSet<>();

        final Set<String> arms = new TreeSet<>();

        final ScanRouteFixtures.Builds builds = new ScanRouteFixtures.Builds();

        int calls;
    }

    @Test
    void equalityAnswersTheStartHeadVerdictAndRouteOnEveryRowOfEveryColumn()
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
                "equality vs the start HEAD's verdict (" + tally.calls + " calls)");
        assertEquals(List.of(), List.copyOf(tally.routes), "equality's route per row");
        // non-vacuous: the reader route ran over each typed buffer layout, the boxed scan stayed
        // for a call its mode does not cover, and the sweep compared what it says it compared
        assertTrue(
                tally.typedLayouts
                        .containsAll(Set.of("STRING/buffer", "DOUBLE/buffer", "LONG/buffer")),
                "the reader route ran for " + tally.typedLayouts);
        assertTrue(tally.arms.contains("call-boxed DIRECT DOUBLE"),
                "a DIRECT column kept the boxed scan for a mode the route does not cover: "
                        + tally.arms);
        assertTrue(tally.arms.contains("call-boxed DIRECT STRING"),
                "a DIRECT STRING column kept the boxed scan under numeric mode: " + tally.arms);
        assertTrue(
                tally.arms.containsAll(
                        Set.of("no-double typed DOUBLE/buffer", "no-double typed LONG/buffer")),
                "the reader route answered a target without a double (review L2): " + tally.arms);
        tally.builds.assertAccounted();
        assertEquals(CALLS, tally.calls, "calls compared");
    }


    private static void sweep(Tally tally, CountingColumn column, DataValueType declared,
            String where, String layout)
    {
        IColumnReader reader = column.reader();
        for (Target t : targets())
        {
            for (boolean[] f : FLAGS)
            {
                for (boolean negate : new boolean[]
                {
                        false, true
                })
                {
                    String at = where + " " + t.name() + " ci=" + f[0] + " ti=" + f[1] + " fn="
                            + f[2] + " negate=" + negate;
                    boolean typed = ScanRouteFixtures.equalityReadsTyped(reader.kind(),
                            reader.type(), t, f[0], f[1], f[2]);
                    compare(tally, column, declared, t, f, negate, typed, at);
                    tally.calls++;
                    if (typed && !layout.contains("SLOW"))
                    {
                        tally.typedLayouts.add(reader.type() + "/" + layout);
                        if (reader.type() != DataValueType.STRING && t.missing() == null
                                && ScanRouteFixtures.headTargetAsDouble(t) == null)
                        {
                            tally.arms.add("no-double typed " + reader.type() + "/" + layout);
                        }
                    }
                    if (!typed && reader.kind() == IColumnReader.Kind.DIRECT
                            && ScanRouteFixtures.hasTypedRead(reader.type()))
                    {
                        tally.arms.add("call-boxed DIRECT " + reader.type());
                    }
                }
            }
        }
    }


    /**
     * One call: every row's verdict against the oracle and every row's box reads against the
     * design; a thrown exception must be the oracle's class.
     */
    private static void compare(Tally tally, CountingColumn column, DataValueType declared,
            Target t, boolean[] f, boolean negate, boolean typed, String at)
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
                if (negate != ScanRouteFixtures.headEquals(box, t, f[0], f[1], f[2]))
                {
                    expected.set(r);
                }
                expectedBoxes[r] = typed
                        ? ScanRouteFixtures.equalityTypedBoxReads(box, column.reader().type(), t)
                        : 1;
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
            actual = Primitives.equality(new ColumnVector("C", column, declared), t.vector(), rows,
                    negate, f[0], f[1], f[2]);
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
            tally.verdicts.add(at + " the oracle threw " + oracleFailure + ", equality answered");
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


    @Test
    void theCountingColumnAnswersADirectReaderOverABufferColumn()
    {
        IDataTable table = RealTables.of("T").str("C", "a", "b", "a").build();
        IDataTableColumn real = table.getColumn(0);
        CountingColumn counting = new CountingColumn(real, real.reader(), null);
        assertEquals(IColumnReader.Kind.DIRECT, counting.reader().kind(),
                "a route assertion over a SLOW counting reader would be vacuous");
        ColumnReaderContract.checkColumn(counting);
        counting.reset();
        counting.getDataValue(1);
        counting.reader().value(1);
        assertEquals(List.of(0, 2, 0), Arrays.stream(counting.boxReads()).boxed().toList(),
                "both box reads of row 1 are counted, no other");
    }


    private static List<IDataValue> ordinary(DataValueType type)
    {
        return switch (type)
        {
        case STRING -> List.of(new DataValueString(""), new DataValueString("a"),
                new DataValueString("A"), new DataValueString(" "),
                new DataValueMissing(MissingValue.MIS), new DataValueMissing(MissingValue.MIS_A),
                new DataValueMissing(MissingValue.MIS_ERROR));
        case DOUBLE -> List.of(new DataValueDouble(0.0), new DataValueDouble(-0.0),
                new DataValueDouble(1.5), new DataValueDouble(5e-14),
                new DataValueDouble(Double.NaN), new DataValueMissing(MissingValue.MIS),
                new DataValueMissing(MissingValue.MIS_A));
        default -> List.of(new DataValueLong(0L), new DataValueLong(1L),
                new DataValueLong(Long.MIN_VALUE), new DataValueLong(9_007_199_254_740_993L),
                new DataValueMissing(MissingValue.MIS), new DataValueMissing(MissingValue.MIS_Z));
        };
    }


    /** Targets every typed reader admits without a box under plain {@code ==}. */
    private static List<Target> boxFreeTargets(DataValueType type)
    {
        List<Target> out = new ArrayList<>(List.of(
                Target.cell(DataValueType.STRING, new DataValueMissing(MissingValue.MIS)),
                Target.cell(DataValueType.DOUBLE, new DataValueMissing(MissingValue.MIS_A))));
        if (type == DataValueType.STRING)
        {
            out.addAll(List.of(Target.literal("a"), Target.literal(""), Target.literal("1")));
        }
        else
        {
            out.addAll(List.of(Target.literal(0L), Target.literal(1.5), Target.literal("0"),
                    Target.literal(9_007_199_254_740_993L), Target.literal("A"), Target.literal(""),
                    Target.literal("INFINITY"), Target.literal("infinity")));
        }
        return out;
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
            for (Target t : boxFreeTargets(type))
            {
                for (boolean ci : new boolean[]
                {
                        false, true
                })
                {
                    if (!ScanRouteFixtures.equalityReadsTyped(IColumnReader.Kind.DIRECT, type, t,
                            ci, false, false))
                    {
                        continue;
                    }
                    IColumnReader reader = new FakeReader(boxes, type, IColumnReader.Kind.DIRECT,
                            true);
                    // the declared type of the vector is not the reader's: the route, as the
                    // boxed path, judges the column's own cells
                    BitSet actual = Primitives.equality(
                            new ColumnVector("C",
                                    ScanRouteFixtures.column(boxes, reader, true,
                                            new AtomicInteger()),
                                    DataValueType.OTHER),
                            t.vector(), boxes.size(), false, ci, false, false);
                    assertEquals(oracle(boxes, t, ci), actual,
                            type + " " + t.name() + " ci=" + ci + ": the verdict without a box");
                    calls++;
                }
            }
        }
        assertTrue(calls >= 20, calls + " box-free calls");
    }


    private static BitSet oracle(List<IDataValue> boxes, Target t, boolean ci)
    {
        BitSet expected = new BitSet(boxes.size());
        for (int r = 0; r < boxes.size(); r++)
        {
            if (ScanRouteFixtures.headEquals(boxes.get(r), t, ci, false, false))
            {
                expected.set(r);
            }
        }
        return expected;
    }


    @Test
    void aBoxThatContradictsTheReadersTypeIsJudgedFromItsBoxAndOnlyThatRowIsBoxed()
    {
        // contract-legal: a DIRECT reader may meet a box of another type (the datatable's boxing
        // arm over a buffer that ignores the declared type); its typed read then throws
        List<IDataValue> doubles = List.of(new DataValueString(""), new DataValueString("1.5"),
                new DataValueDouble(1.5), new DataValueMissing(MissingValue.MIS),
                new DataValueOther(List.of()), new DataValueLong(0L));
        List<IDataValue> strings = List.of(new DataValueOther(List.of()),
                new DataValueOther(List.of("x")), new DataValueString(""), new DataValueLong(0L),
                new DataValueString("a"), new DataValueDouble(1.5));
        List<IDataValue> longs = List.of(new DataValueString(""), new DataValueLong(3L),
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
            for (Target t : List.of(Target.literal(0L), Target.literal("1.5"), Target.literal("a"),
                    Target.literal(1.5),
                    Target.cell(DataValueType.LONG, new DataValueMissing(MissingValue.MIS_B))))
            {
                if (!ScanRouteFixtures.equalityReadsTyped(IColumnReader.Kind.DIRECT, type, t, false,
                        false, false))
                {
                    continue;
                }
                AtomicInteger columnReads = new AtomicInteger();
                CountingColumn column = new CountingColumn(
                        ScanRouteFixtures.column(boxes, fake, false, columnReads), fake, null);
                BitSet actual = Primitives.equality(new ColumnVector("C", column, type), t.vector(),
                        boxes.size(), false, false, false, false);
                String where = type + " " + t.name();
                assertEquals(oracle(boxes, t, false), actual, where + ": a contradicting box");
                int[] expectedBoxes = new int[boxes.size()];
                for (int r = 0; r < boxes.size(); r++)
                {
                    expectedBoxes[r] = ScanRouteFixtures.equalityTypedBoxReads(boxes.get(r), type,
                            t);
                    boxed += expectedBoxes[r];
                }
                assertEquals(Arrays.toString(expectedBoxes), Arrays.toString(column.boxReads()),
                        where + ": only the contradicting rows read their box");
            }
        }
        assertTrue(boxed > 0, "the contradiction arm fired");
    }


    @Test
    void aMarkerlessMissingBoxIsDecodedFromItsBoxWhenTheTargetIsMissing()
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
            for (Target t : List
                    .of(Target.cell(DataValueType.STRING, new DataValueMissing(MissingValue.MIS)),
                            Target.cell(DataValueType.STRING,
                                    new DataValueMissing(MissingValue.MIS_UNKNOWN)),
                            Target.literal("?")))
            {
                AtomicInteger columnReads = new AtomicInteger();
                CountingColumn column = new CountingColumn(
                        ScanRouteFixtures.column(boxes, fake, false, columnReads), fake, null);
                for (boolean negate : new boolean[]
                {
                        false, true
                })
                {
                    column.reset();
                    BitSet actual = Primitives.equality(new ColumnVector("C", column, type),
                            t.vector(), boxes.size(), negate, false, false, false);
                    BitSet expected = oracle(boxes, t, false);
                    if (negate)
                    {
                        expected.flip(0, boxes.size());
                    }
                    String where = type + " " + t.name() + " negate=" + negate;
                    assertEquals(expected, actual, where);
                    boolean typed = ScanRouteFixtures.equalityReadsTyped(IColumnReader.Kind.DIRECT,
                            type, t, false, false, false);
                    int[] expectedBoxes = new int[boxes.size()];
                    for (int r = 0; r < boxes.size(); r++)
                    {
                        expectedBoxes[r] = typed
                                ? ScanRouteFixtures.equalityTypedBoxReads(boxes.get(r), type, t)
                                : 1;
                        markerlessBoxed += typed ? expectedBoxes[r] : 0;
                    }
                    assertEquals(Arrays.toString(expectedBoxes), Arrays.toString(column.boxReads()),
                            where + ": box reads");
                }
            }
            // non-vacuous: against the missing MIS target the markerless rows are members of MIS
            BitSet againstMis = Primitives.equality(new ColumnVector("C",
                    ScanRouteFixtures.column(boxes, fake, false, new AtomicInteger()), type),
                    Target.cell(DataValueType.STRING, new DataValueMissing(MissingValue.MIS))
                            .vector(),
                    boxes.size(), false, false, false, false);
            assertEquals(BitSet.valueOf(new long[]
            {
                    0b1011L
            }), againstMis, type + ": the markerless missing is MIS, as the engine decodes it");
        }
        assertTrue(markerlessBoxed > 0, "the MIS_UNKNOWN arm fired on a typed call");
    }


    @Test
    void anyOtherReaderOrOperandKeepsTheBoxedScanReadingOneBoxPerRow()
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
            Target t = Target.literal("a");
            BitSet actual = Primitives.equality(new ColumnVector("C",
                    ScanRouteFixtures.column(boxes, reader, false, boxReads), reader.type()),
                    t.vector(), boxes.size(), false, false, false, false);
            String where = reader.kind() + " " + reader.type();
            assertEquals(oracle(boxes, t, false), actual, where);
            assertEquals(boxes.size(), boxReads.get(), where + ": one box per row");
            assertEquals(0, reader.reads.get(), where + ": the reader is not read");
        }
    }
}
