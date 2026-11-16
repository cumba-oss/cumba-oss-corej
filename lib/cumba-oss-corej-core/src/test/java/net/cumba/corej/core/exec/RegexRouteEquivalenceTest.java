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
import java.util.regex.Pattern;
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
 * {@code PLAN-merged-table-scan-operators} T9 — the proof of T4. {@link Primitives#regexFind}
 * reuses one {@code Matcher} per call and, over a column whose reader is {@code DIRECT} with a
 * typed read, reads missing and STRING rows without a value box. The oracle is the start HEAD's
 * verdict written out here with a <b>fresh</b> {@code Matcher} per row
 * ({@link ScanRouteFixtures#headRegexFires}, ST-4), never the operator's own boxed route, which
 * reuses the matcher. Every row's verdict and every row's box reads are compared, the latter
 * against the rows the design sends to the box. Byte-identical in both engine twins.
 */
@ExtendWith(ShallowStackExtension.class)
class RegexRouteEquivalenceTest
{

    /** The patterns of section 8 (c): empty-matching ones, plain, whitespace, groups. */
    private static final List<Pattern> PATTERNS = List.of(Pattern.compile("^$"),
            Pattern.compile("^\\d*\\.?\\d*$"), Pattern.compile("A"), Pattern.compile("^\\s+$"),
            Pattern.compile("^(\\d+)(\\.(\\d+))?$"), Pattern.compile("(?i)^a"),
            Pattern.compile("E-?\\d"));

    /**
     * The (column, kind, pattern, negate) calls compared over real tables, exactly per twin (review
     * M2) — 14 per (column, kind): 768 of them over the internal datatable, 512 over the OSS one.
     */
    private static final int CALLS = ScanRouteFixtures.perTwin(10_752, 7_168);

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
    void regexFindAnswersTheStartHeadVerdictAndRouteOnEveryRowOfEveryColumn()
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
                        sweep(tally, new CountingColumn(real, readerOf, IColumnReader.Kind.SLOW),
                                type, where + "/as-SLOW", layout + "-as-SLOW");
                    }
                }
            }
        }
        assertEquals(List.of(), List.copyOf(tally.verdicts),
                "regexFind vs the start HEAD's verdict (" + tally.calls + " calls)");
        assertEquals(List.of(), List.copyOf(tally.routes), "regexFind's route per row");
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
        boolean typed = reader.kind() == IColumnReader.Kind.DIRECT
                && ScanRouteFixtures.hasTypedRead(reader.type());
        for (Pattern pattern : PATTERNS)
        {
            for (boolean negate : new boolean[]
            {
                    false, true
            })
            {
                compare(tally, column, declared, pattern, negate, typed,
                        where + " /" + pattern + "/ negate=" + negate);
                tally.calls++;
                if (typed && !layout.contains("SLOW"))
                {
                    tally.typedLayouts.add(reader.type() + "/" + layout);
                }
            }
        }
    }


    private static void compare(Tally tally, CountingColumn column, DataValueType declared,
            Pattern pattern, boolean negate, boolean typed, String at)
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
                if (ScanRouteFixtures.headRegexFires(box, pattern, negate))
                {
                    expected.set(r);
                }
                expectedBoxes[r] = typed
                        ? ScanRouteFixtures.regexTypedBoxReads(box, column.reader().type())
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
            actual = Primitives.regexFind(new ColumnVector("C", column, declared), pattern, rows,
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
            tally.verdicts.add(at + " the oracle threw " + oracleFailure + ", regexFind answered");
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


    private static BitSet oracle(List<IDataValue> boxes, Pattern pattern, boolean negate)
    {
        BitSet expected = new BitSet(boxes.size());
        for (int r = 0; r < boxes.size(); r++)
        {
            if (ScanRouteFixtures.headRegexFires(boxes.get(r), pattern, negate))
            {
                expected.set(r);
            }
        }
        return expected;
    }


    @Test
    void aDirectStringReaderAnswersWithoutABoxPerRow()
    {
        List<IDataValue> boxes = List.of(new DataValueString(""), new DataValueString("A"),
                new DataValueString("12.5"), new DataValueString("  "),
                new DataValueMissing(MissingValue.MIS), new DataValueMissing(MissingValue.MIS_A),
                new DataValueString("a"));
        ColumnReaderContract.check(
                new FakeReader(boxes, DataValueType.STRING, IColumnReader.Kind.DIRECT, false),
                r -> boxes.get(Math.toIntExact(r)), boxes.size(), "STRING fake");
        for (Pattern pattern : PATTERNS)
        {
            for (boolean negate : new boolean[]
            {
                    false, true
            })
            {
                IColumnReader reader = new FakeReader(boxes, DataValueType.STRING,
                        IColumnReader.Kind.DIRECT, true);
                BitSet actual = Primitives
                        .regexFind(
                                new ColumnVector("C",
                                        ScanRouteFixtures.column(boxes, reader, true,
                                                new AtomicInteger()),
                                        DataValueType.OTHER),
                                pattern, boxes.size(), negate);
                assertEquals(oracle(boxes, pattern, negate), actual,
                        "/" + pattern + "/ negate=" + negate + ": the verdict without a box");
            }
        }
        // a blank DOUBLE column passes requireCharacterRead: all missing, no box either
        List<IDataValue> blank = List.of(new DataValueMissing(MissingValue.MIS),
                new DataValueDouble(Double.NaN), new DataValueMissing(MissingValue.MIS_Z));
        IColumnReader reader = new FakeReader(blank, DataValueType.DOUBLE,
                IColumnReader.Kind.DIRECT, true);
        assertEquals(oracle(blank, PATTERNS.get(0), false),
                Primitives
                        .regexFind(
                                new ColumnVector("C",
                                        ScanRouteFixtures.column(blank, reader, true,
                                                new AtomicInteger()),
                                        DataValueType.DOUBLE),
                                PATTERNS.get(0), blank.size(), false),
                "a blank DOUBLE column: /^$/ matches no missing");
    }


    @Test
    void aBoxThatContradictsTheReadersTypeOrIsANumberIsJudgedFromItsBox()
    {
        List<IDataValue> strings = List.of(new DataValueOther(List.of()),
                new DataValueOther(List.of("x")), new DataValueString(""), new DataValueLong(0L),
                new DataValueString("A"), new DataValueDouble(1.5),
                new DataValueMissing(MissingValue.MIS));
        List<IDataValue> doubles = List.of(new DataValueDouble(1.5), new DataValueString("A"),
                new DataValueMissing(MissingValue.MIS), new DataValueDouble(0.0));
        List<IDataValue> longs = List.of(new DataValueLong(12L), new DataValueBoolean(true),
                new DataValueMissing(MissingValue.MIS_B));
        int boxed = 0;
        for (List<IDataValue> boxes : List.of(strings, doubles, longs))
        {
            DataValueType type = boxes == doubles ? DataValueType.DOUBLE
                    : boxes == strings ? DataValueType.STRING : DataValueType.LONG;
            FakeReader fake = new FakeReader(boxes, type, IColumnReader.Kind.DIRECT, false);
            ColumnReaderContract.check(fake, r -> boxes.get(Math.toIntExact(r)), boxes.size(),
                    type + " contradicting fake");
            for (Pattern pattern : PATTERNS)
            {
                CountingColumn column = new CountingColumn(
                        ScanRouteFixtures.column(boxes, fake, false, new AtomicInteger()), fake,
                        null);
                BitSet actual = Primitives.regexFind(new ColumnVector("C", column, type), pattern,
                        boxes.size(), false);
                String where = type + " /" + pattern + "/";
                assertEquals(oracle(boxes, pattern, false), actual, where);
                int[] expectedBoxes = new int[boxes.size()];
                for (int r = 0; r < boxes.size(); r++)
                {
                    expectedBoxes[r] = ScanRouteFixtures.regexTypedBoxReads(boxes.get(r), type);
                    boxed += expectedBoxes[r];
                }
                assertEquals(Arrays.toString(expectedBoxes), Arrays.toString(column.boxReads()),
                        where + ": box reads");
            }
        }
        assertTrue(boxed > 0, "the contradiction / present-number arm fired");
    }


    @Test
    void anyOtherReaderLeavesTheBoxedScanReadingOneBoxPerRow()
    {
        List<IDataValue> strings = List.of(new DataValueString(""), new DataValueString("A"),
                new DataValueMissing(MissingValue.MIS));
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
            BitSet actual = Primitives.regexFind(new ColumnVector("C",
                    ScanRouteFixtures.column(boxes, reader, false, boxReads), reader.type()),
                    PATTERNS.get(0), boxes.size(), false);
            String where = reader.kind() + " " + reader.type();
            assertEquals(oracle(boxes, PATTERNS.get(0), false), actual, where);
            assertEquals(boxes.size(), boxReads.get(), where + ": one box per row");
            assertEquals(0, reader.reads.get(), where + ": the reader is not read");
        }
    }
}
