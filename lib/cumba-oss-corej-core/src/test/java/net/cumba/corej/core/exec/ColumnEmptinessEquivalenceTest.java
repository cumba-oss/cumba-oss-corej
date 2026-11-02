package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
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
import net.cumba.datatable.values.DataValueSupport;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-feature-merged-table-performance} P2, the {@code empty()} site — the proof of the
 * switch. {@link Primitives#empty} answered from {@code ColumnVector.value(row).cell()} (one box
 * and one carrier per row); over a column whose {@link IDataTableColumn#reader()} is
 * {@link IColumnReader.Kind#DIRECT} and of a STRING, DOUBLE or LONG type it now reads that reader.
 * The oracle is the boxed verdict it answered before ({@link #boxedVerdict}), over every declared
 * type, every representative raw cell (a NaN, the missing identities, an empty and a non-empty
 * collection), one-row, mixed, high- and low-cardinality columns (the buffers {@code complete()}
 * picks for them) and both layouts a table of this datatable holds: the buffer-backed cached column
 * ({@code build()}) and the raw overlay ({@code buildRaw()}). Byte-identical in both engine twins,
 * so each runs it over its own datatable's buffers and readers.
 *
 * <p>
 * The first test keeps L-E15's roster of the other candidate, the column read
 * {@link IDataTableColumn#isEmptyOrMissing(long)}: it equals the engine's verdict over STRING
 * columns only, which is why the switch takes the reader instead.
 * </p>
 */
class ColumnEmptinessEquivalenceTest
{

    private static final List<Object> CELLS = Arrays.asList(null, "", "A", " ", 0L, 7L, 0.0, 1.5,
            Double.NaN, MissingValue.MIS, MissingValue.MIS__, true, List.of(), List.of("x"));

    /** Only the missing carriers: a typed column of them keeps a typed (numeric) buffer. */
    private static final List<Object> MISSINGS = Arrays.asList(null, Double.NaN, MissingValue.MIS,
            MissingValue.MIS__, MissingValue.MIS_A);

    private static String spell(Object cell)
    {
        return cell == null ? "null"
                : cell instanceof Double d && d.isNaN() ? "NaN"
                        : cell.getClass().getSimpleName() + "(" + cell + ")";
    }


    /**
     * The boxed verdict {@code empty()} answered before the reader route — the engine's
     * {@code Primitives.isEmptyValue} over the column's own boxed read: a collection is empty iff
     * it has no elements, any other cell iff it is missing, invalid or {@code ""}.
     */
    private static boolean boxedVerdict(IDataValue dv)
    {
        if (dv.getValue() instanceof Collection<?> collection)
        {
            return collection.isEmpty();
        }
        return DataValueSupport.isEmptyOrMissing(dv);
    }


    @Test
    void theColumnEmptinessReadAgreesWithTheEngineVerdictExactlyWhereThisRosterSays()
    {
        TreeSet<String> engineVsColumn = new TreeSet<>();
        TreeSet<String> engineVsSupport = new TreeSet<>();
        List<String> refused = new ArrayList<>();
        int compared = 0;
        for (DataValueType type : DataValueType.values())
        {
            for (Object cell : CELLS)
            {
                for (boolean raw : new boolean[]
                {
                        false, true
                })
                {
                    String where = type + "/" + (raw ? "raw" : "buffer") + "/" + spell(cell);
                    IDataTable table;
                    try
                    {
                        RealTables b = RealTables.of("T").typed("C", type, cell);
                        table = raw ? b.buildRaw() : b.build();
                        table.getColumn(0).getDataValue(0);
                    }
                    catch (RuntimeException refusedCell)
                    {
                        refused.add(where);
                        continue;
                    }
                    IDataTableColumn column = table.getColumn(0);
                    boolean engine = Primitives.empty(new ColumnVector("C", column, type), 1)
                            .get(0);
                    if (engine != column.isEmptyOrMissing(0))
                    {
                        engineVsColumn.add(where + " engine=" + engine);
                    }
                    if (engine != DataValueSupport.isEmptyOrMissing(column.getDataValue(0)))
                    {
                        engineVsSupport.add(where + " engine=" + engine);
                    }
                    compared++;
                }
            }
        }
        // The column read's domain: a STRING-declared column, either layout, every cell. Outside
        // it the column read is NOT the engine's verdict (measured 2026-11-02 over the internal
        // datatable: an empty collection anywhere, a NaN in a raw DOUBLE column - the interface
        // default has no NaN arm -, a "" stored in a LONG buffer, a BOOLEAN / COMPLEX buffer
        // decoding a foreign cell to missing, a raw MISSING-typed column holding a number), so a
        // site may not take it there.
        assertEquals(List.of(),
                engineVsColumn.stream().filter(m -> m.startsWith("STRING/")).toList(),
                "engine empty() vs column.isEmptyOrMissing over STRING columns (compared "
                        + compared + ", refused " + refused + ", all disagreements "
                        + engineVsColumn + ")");
        assertEquals(List.of(),
                engineVsSupport.stream().filter(m -> m.startsWith("STRING/")).toList(),
                "engine empty() vs DataValueSupport.isEmptyOrMissing over STRING columns (all "
                        + engineVsSupport + ")");
    }


    /** The value of the type a column of {@code type} naturally holds, the {@code i}-th one. */
    private static Object natural(DataValueType type, int i)
    {
        return switch (type)
        {
        case LONG -> (long) i;
        case DOUBLE -> i + 0.5;
        case BOOLEAN -> i % 2 == 0;
        default -> "v" + i;
        };
    }


    /**
     * {@code rows} values of {@code distinct} natural values, every seventh row one of
     * {@code specials} in turn (none when it is empty).
     */
    private static Object[] spread(DataValueType type, int rows, int distinct,
            List<Object> specials)
    {
        Object[] values = new Object[rows];
        for (int r = 0; r < rows; r++)
        {
            values[r] = !specials.isEmpty() && r % 7 == 3 ? specials.get(r / 7 % specials.size())
                    : natural(type, r % distinct);
        }
        return values;
    }


    /** The column contents compared per type: each buffer {@code complete()} picks for them. */
    private static List<Object[]> contents(DataValueType type)
    {
        List<Object[]> out = new ArrayList<>();
        for (Object cell : CELLS)
        {
            out.add(new Object[]
            {
                    cell
            });
        }
        out.add(CELLS.toArray());
        for (List<Object> specials : List.of(List.<Object> of(), MISSINGS, CELLS))
        {
            out.add(spread(type, 400, 400, specials));
            out.add(spread(type, 400, 3, specials));
        }
        return out;
    }


    private static boolean hasTypedRead(DataValueType type)
    {
        return type == DataValueType.STRING || type == DataValueType.DOUBLE
                || type == DataValueType.LONG;
    }


    @Test
    void emptyAnswersTheBoxedVerdictOnEveryRowOfEveryColumnLayoutAndBuffer()
    {
        TreeSet<String> disagreements = new TreeSet<>();
        Set<String> routed = new TreeSet<>();
        int columns = 0;
        for (DataValueType type : DataValueType.values())
        {
            List<Object[]> contents = contents(type);
            for (int k = 0; k < contents.size(); k++)
            {
                for (boolean raw : new boolean[]
                {
                        false, true
                })
                {
                    String layout = raw ? "raw" : "buffer";
                    String where = type + "/" + layout + "/content " + k;
                    IDataTable table;
                    try
                    {
                        RealTables b = RealTables.of("T").typed("C", type, contents.get(k));
                        table = raw ? b.buildRaw() : b.build();
                    }
                    catch (RuntimeException refusedContent)
                    {
                        continue; // the datatable refuses this content: no column to read
                    }
                    IDataTableColumn column = table.getColumn(0);
                    String disagreement = compare(column, type, where);
                    if (disagreement != null)
                    {
                        disagreements.add(disagreement);
                    }
                    IColumnReader reader = column.reader();
                    if (reader.kind() == IColumnReader.Kind.DIRECT && hasTypedRead(reader.type()))
                    {
                        routed.add(type + "/" + layout);
                    }
                    columns++;
                }
            }
        }
        assertEquals(List.of(), List.copyOf(disagreements),
                "empty() vs the boxed verdict (" + columns + " columns compared)");
        // non-vacuous: every typed-read type takes the reader route over its buffer layout
        assertTrue(routed.containsAll(Set.of("STRING/buffer", "DOUBLE/buffer", "LONG/buffer")),
                "the reader route ran for " + routed);
    }


    /** {@code null} when {@code empty()} answers the boxed verdict on every row, else why not. */
    private static String compare(IDataTableColumn column, DataValueType type, String where)
    {
        int rows = Math.toIntExact(column.getRowCount());
        BitSet expected = new BitSet(rows);
        RuntimeException boxedFailure = null;
        try
        {
            for (int r = 0; r < rows; r++)
            {
                if (boxedVerdict(column.getDataValue(r)))
                {
                    expected.set(r);
                }
            }
        }
        catch (RuntimeException e)
        {
            boxedFailure = e;
        }
        BitSet actual;
        try
        {
            actual = Primitives.empty(new ColumnVector("C", column, type), rows);
        }
        catch (RuntimeException e)
        {
            return boxedFailure != null && boxedFailure.getClass() == e.getClass() ? null
                    : where + " empty() threw " + e + ", the boxed read " + boxedFailure;
        }
        if (boxedFailure != null)
        {
            return where + " the boxed read threw " + boxedFailure + ", empty() answered";
        }
        return expected.equals(actual) ? null
                : where + " expected " + expected + ", empty() answered " + actual;
    }

    /**
     * A contract-conforming reader over hand-made boxes ({@link ColumnReaderContract} checks it),
     * of any kind and type: the typed read of a present cell answers the box's raw value, or throws
     * where the box contradicts the reader's type. With {@code boxForbidden} its
     * {@link #value(long)} fails the test.
     */
    private static final class FakeReader implements IColumnReader
    {

        private final List<IDataValue> boxes;

        private final DataValueType type;

        private final Kind kind;

        private final boolean boxForbidden;

        final AtomicInteger reads = new AtomicInteger();

        FakeReader(List<IDataValue> aBoxes, DataValueType aType, Kind aKind, boolean aBoxForbidden)
        {
            boxes = aBoxes;
            type = aType;
            kind = aKind;
            boxForbidden = aBoxForbidden;
        }


        private IDataValue box(long aRow)
        {
            reads.incrementAndGet();
            return boxes.get(Math.toIntExact(aRow));
        }


        private Object present(long aRow, DataValueType aAsked, Class<?> aRaw)
        {
            IDataValue box = box(aRow);
            if (type != aAsked)
            {
                throw new IllegalStateException("a " + aAsked + " read on a " + type + " reader");
            }
            if (box.isMissingOrInvalid())
            {
                throw new IllegalStateException("row " + aRow + " is missing");
            }
            if (!aRaw.isInstance(box.getValue()))
            {
                throw new IllegalStateException("row " + aRow + " contradicts the reader's type");
            }
            return box.getValue();
        }


        @Override
        public DataValueType type()
        {
            return type;
        }


        @Override
        public boolean isMissing(long aRow)
        {
            return box(aRow).isMissingOrInvalid();
        }


        @Override
        public MissingValue missingValue(long aRow)
        {
            IDataValue box = box(aRow);
            if (!box.isMissingOrInvalid())
            {
                throw new IllegalStateException("row " + aRow + " is present");
            }
            if (box.getValue() instanceof MissingValue mv)
            {
                return mv;
            }
            double d = box.getValueAsDouble();
            return Double.isNaN(d) ? MissingValue.forNaN(d) : MissingValue.MIS_UNKNOWN;
        }


        @Override
        public double doubleValue(long aRow)
        {
            return (Double) present(aRow, DataValueType.DOUBLE, Double.class);
        }


        @Override
        public long longValue(long aRow)
        {
            return (Long) present(aRow, DataValueType.LONG, Long.class);
        }


        @Override
        public String stringValue(long aRow)
        {
            return (String) present(aRow, DataValueType.STRING, String.class);
        }


        @Override
        public IDataValue value(long aRow)
        {
            if (boxForbidden)
            {
                throw new AssertionError("empty() boxed row " + aRow + " through the reader");
            }
            return box(aRow);
        }


        @Override
        public Kind kind()
        {
            return kind;
        }
    }

    /**
     * A column over {@code boxes} whose reader is {@code reader}; with {@code boxForbidden} its
     * boxed read fails the test, else {@code boxReads} counts it.
     */
    private static IDataTableColumn column(List<IDataValue> boxes, IColumnReader reader,
            boolean boxForbidden, AtomicInteger boxReads)
    {
        return new IDataTableColumn()
        {

            @Override
            public long getRowCount()
            {
                return boxes.size();
            }


            @Override
            public Object getValue(long aRow)
            {
                return boxes.get(Math.toIntExact(aRow)).getValue();
            }


            @Override
            public IDataValue getDataValue(long aRow)
            {
                if (boxForbidden)
                {
                    throw new AssertionError("empty() asked the column for the box of row " + aRow);
                }
                boxReads.incrementAndGet();
                return boxes.get(Math.toIntExact(aRow));
            }


            @Override
            public IColumnReader reader()
            {
                return reader;
            }
        };
    }


    private static BitSet expected(List<IDataValue> boxes)
    {
        BitSet expected = new BitSet(boxes.size());
        for (int r = 0; r < boxes.size(); r++)
        {
            if (boxedVerdict(boxes.get(r)))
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
                new DataValueString(" "), new DataValueMissing(MissingValue.MIS),
                new DataValueMissing(MissingValue.MIS__),
                new DataValueMissing(MissingValue.MIS_ERROR));
        case DOUBLE -> List.of(new DataValueDouble(0.0), new DataValueDouble(-0.0),
                new DataValueDouble(1.5), new DataValueDouble(Double.NaN),
                new DataValueMissing(MissingValue.MIS), new DataValueMissing(MissingValue.MIS_A));
        default -> List.of(new DataValueLong(0L), new DataValueLong(Long.MIN_VALUE),
                new DataValueMissing(MissingValue.MIS), new DataValueMissing(MissingValue.MIS_Z));
        };
    }


    @Test
    void aDirectReaderOfATypedReadAnswersWithoutABoxPerRow()
    {
        for (DataValueType type : List.of(DataValueType.STRING, DataValueType.DOUBLE,
                DataValueType.LONG))
        {
            List<IDataValue> boxes = ordinary(type);
            ColumnReaderContract.check(
                    new FakeReader(boxes, type, IColumnReader.Kind.DIRECT, false),
                    r -> boxes.get(Math.toIntExact(r)), boxes.size(), type + " fake");
            IColumnReader reader = new FakeReader(boxes, type, IColumnReader.Kind.DIRECT, true);
            // the declared type of the vector is not the reader's: the route, as the boxed path,
            // judges the column's own cells
            BitSet actual = Primitives.empty(new ColumnVector("C",
                    column(boxes, reader, true, new AtomicInteger()), DataValueType.OTHER),
                    boxes.size());
            assertEquals(expected(boxes), actual, type + ": the boxed verdict without a box");
        }
    }


    @Test
    void aBoxThatContradictsTheReadersTypeIsJudgedAsTheBoxedPathJudgesIt()
    {
        // contract-legal: a DIRECT reader may meet a box of another type (the datatable's boxing
        // arm over a buffer that ignores the declared type); its typed read then throws
        List<IDataValue> doubles = List.of(new DataValueString(""), new DataValueString("x"),
                new DataValueDouble(1.5), new DataValueMissing(MissingValue.MIS),
                new DataValueOther(List.of()));
        List<IDataValue> strings = List.of(new DataValueOther(List.of()),
                new DataValueOther(List.of("x")), new DataValueString(""), new DataValueLong(0L),
                new DataValueString("a"));
        List<IDataValue> longs = List.of(new DataValueString(""), new DataValueLong(3L),
                new DataValueDouble(2.0), new DataValueBoolean(false),
                new DataValueMissing(MissingValue.MIS_B));
        for (List<IDataValue> boxes : List.of(doubles, strings, longs))
        {
            DataValueType type = boxes == doubles ? DataValueType.DOUBLE
                    : boxes == strings ? DataValueType.STRING : DataValueType.LONG;
            FakeReader reader = new FakeReader(boxes, type, IColumnReader.Kind.DIRECT, false);
            ColumnReaderContract.check(reader, r -> boxes.get(Math.toIntExact(r)), boxes.size(),
                    type + " contradicting fake");
            BitSet actual = Primitives.empty(
                    new ColumnVector("C", column(boxes, reader, true, new AtomicInteger()), type),
                    boxes.size());
            assertEquals(expected(boxes), actual, type + ": a contradicting box");
        }
    }


    @Test
    void anyOtherReaderLeavesTheBoxedPathReadingOneBoxPerRow()
    {
        List<IDataValue> strings = ordinary(DataValueType.STRING);
        List<IDataValue> booleans = List.of(new DataValueBoolean(true),
                new DataValueMissing(MissingValue.MIS), new DataValueString(""));
        // a SLOW reader of a typed read boxes on every read, a DIRECT reader of a type without
        // one would box per present cell: both stay on the boxed path, which reads each box once
        for (FakeReader reader : List.of(
                new FakeReader(strings, DataValueType.STRING, IColumnReader.Kind.SLOW, false),
                new FakeReader(strings, DataValueType.STRING, IColumnReader.Kind.UNION, false),
                new FakeReader(booleans, DataValueType.BOOLEAN, IColumnReader.Kind.DIRECT, false),
                new FakeReader(booleans, DataValueType.OTHER, IColumnReader.Kind.DIRECT, false)))
        {
            List<IDataValue> boxes = reader.type() == DataValueType.STRING ? strings : booleans;
            AtomicInteger boxReads = new AtomicInteger();
            BitSet actual = Primitives.empty(
                    new ColumnVector("C", column(boxes, reader, false, boxReads), reader.type()),
                    boxes.size());
            String where = reader.kind() + " " + reader.type();
            assertEquals(expected(boxes), actual, where);
            assertEquals(boxes.size(), boxReads.get(), where + ": one box per row");
            assertEquals(0, reader.reads.get(), where + ": the reader is not read");
        }
    }
}
