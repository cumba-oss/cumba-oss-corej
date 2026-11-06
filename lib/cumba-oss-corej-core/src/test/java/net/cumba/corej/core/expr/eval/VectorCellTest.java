package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.values.DataValueBoolean;
import net.cumba.datatable.values.DataValueDouble;
import net.cumba.datatable.values.DataValueLong;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueOther;
import net.cumba.datatable.values.DataValueString;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-feature-merged-table-performance} P2, MP-T5 (a) (owner 2026-11-02):
 * {@link Primitives#scan} reads {@link Vector#cell(int)} instead of {@code value(row).cell()}, so a
 * {@link ColumnVector} hands its column's cell to the row test without a {@link TypedValue} carrier
 * per row. The proof: for every {@link Vector} kind (the sealed {@code permits} list, each one
 * built here) and every column kind, {@code cell(row)} is {@code value(row).cell()} — the cell's
 * class, type, raw value (a double bit for bit), missing-or-invalid verdict, text and decoded
 * missing identity ({@link TypedValue#missingIdentityOf}) — over the missing identities, invalid
 * cells (a foreign cell a typed buffer decodes to {@code MIS_ERROR}), both layouts of this twin's
 * datatable (byte-identical in both engine twins, so each runs it over its own buffers) and the
 * cells no buffer makes; a {@code null} cell throws {@link NullPointerException} on both reads.
 */
class VectorCellTest
{

    private static final List<Object> CELLS = Arrays.asList(null, "", "A", " ", 0L, 7L, 0.0, -0.0,
            1.5, Double.NaN, MissingValue.MIS, MissingValue.MIS__, MissingValue.MIS_A, true,
            List.of(), List.of("x"));

    private static String spell(@Nullable Object raw)
    {
        if (raw instanceof Double d)
        {
            return "Double(" + Long.toHexString(Double.doubleToRawLongBits(d)) + ")";
        }
        return raw == null ? "null" : raw.getClass().getName() + "(" + raw + ")";
    }


    /** Everything a row test can ask of a cell, and the identity the carrier decodes from it. */
    private static String fingerprint(IDataValue cell)
    {
        return cell.getClass().getName() + "|" + cell.getType() + "|" + spell(cell.getValue()) + "|"
                + cell.isMissingOrInvalid() + "|" + cell.getValueAsString() + "|"
                + Long.toHexString(Double.doubleToRawLongBits(cell.getValueAsDouble())) + "|"
                + identity(TypedValue.missingIdentityOf(cell));
    }


    private static String identity(@Nullable MissingValue missing)
    {
        return missing == null ? "null" : missing.name();
    }


    /** The fingerprint of a read, or the class of what it threw. */
    private static String read(java.util.function.Supplier<IDataValue> read)
    {
        try
        {
            return fingerprint(read.get());
        }
        catch (RuntimeException e)
        {
            return "threw " + e.getClass().getName();
        }
    }


    /**
     * Compares {@code cell(row)} with {@code value(row).cell()} over every row, collecting the
     * fingerprints read into {@code seen}; answers the disagreements.
     */
    private static List<String> compare(Vector v, int rows, String where, Set<String> seen)
    {
        List<String> disagreements = new ArrayList<>();
        for (int r = 0; r < rows; r++)
        {
            int row = r;
            String viaCarrier = read(() -> v.value(row).cell());
            String viaCell = read(() -> v.cell(row));
            seen.add(viaCarrier);
            if (!viaCarrier.equals(viaCell))
            {
                disagreements.add(where + " row " + r + ": value(row).cell() " + viaCarrier
                        + ", cell(row) " + viaCell);
            }
        }
        return disagreements;
    }


    private static Object[] spread(DataValueType type, int rows, int distinct)
    {
        Object[] values = new Object[rows];
        for (int r = 0; r < rows; r++)
        {
            values[r] = r % 7 == 3 ? CELLS.get(r / 7 % CELLS.size()) : switch (type)
            {
            case LONG -> (long) (r % distinct);
            case DOUBLE -> r % distinct + 0.5;
            case BOOLEAN -> r % 2 == 0;
            default -> "v" + r % distinct;
            };
        }
        return values;
    }


    @Test
    void aColumnVectorAnswersItsColumnsCellUnchangedOverEveryTypeCellBufferAndLayout()
    {
        List<String> disagreements = new ArrayList<>();
        Set<String> seen = new TreeSet<>();
        int columns = 0;
        for (DataValueType type : DataValueType.values())
        {
            List<Object[]> contents = new ArrayList<>();
            for (Object cell : CELLS)
            {
                contents.add(new Object[]
                {
                        cell
                });
            }
            contents.add(CELLS.toArray());
            contents.add(spread(type, 300, 300));
            contents.add(spread(type, 300, 3));
            for (Object[] content : contents)
            {
                for (boolean raw : new boolean[]
                {
                        false, true
                })
                {
                    IDataTable table;
                    try
                    {
                        RealTables b = RealTables.of("T").typed("C", type, content);
                        table = raw ? b.buildRaw() : b.build();
                    }
                    catch (RuntimeException refusedContent)
                    {
                        continue; // the datatable refuses this content: no column to read
                    }
                    IDataTableColumn column = table.getColumn(0);
                    String where = type + "/" + (raw ? "raw" : "buffer") + "/" + content.length;
                    // the carrier's declared type never reaches the cell: the column's, and another
                    for (DataValueType declared : List.of(type, DataValueType.OTHER))
                    {
                        disagreements.addAll(compare(new ColumnVector("C", column, declared),
                                Math.toIntExact(column.getRowCount()), where, seen));
                    }
                    columns++;
                }
            }
        }
        assertEquals(List.of(), disagreements, columns + " columns compared");
        // non-vacuous: the missing identities, an invalid (foreign) cell and present cells were
        // read
        for (String identity : List.of("|MIS", "|MIS__", "|MIS_A", "|MIS_ERROR", "|null"))
        {
            assertTrue(seen.stream().anyMatch(f -> f.endsWith(identity)),
                    "a cell decoding to " + identity + " was read");
        }
    }


    /** A column over hand-made cells; {@code null} answers a {@code null} cell. */
    private static IDataTableColumn column(List<@Nullable IDataValue> cells)
    {
        return new IDataTableColumn()
        {

            @Override
            public long getRowCount()
            {
                return cells.size();
            }


            @Override
            public @Nullable Object getValue(long aRow)
            {
                IDataValue cell = cells.get(Math.toIntExact(aRow));
                return cell == null ? null : cell.getValue();
            }


            @Override
            @SuppressWarnings("NullAway") // a column breaking its contract: the null-cell case
            public IDataValue getDataValue(long aRow)
            {
                return cells.get(Math.toIntExact(aRow));
            }
        };
    }


    @Test
    void aColumnVectorAnswersEveryValueClassCellAsTheCarrierDoesAndANullCellThrowsOnBoth()
    {
        List<IDataValue> cells = List.of(new DataValueDouble(Double.NaN),
                new DataValueDouble(MissingValue.MIS_B.asDouble()), new DataValueDouble(-0.0),
                new DataValueMissing(MissingValue.MIS_ERROR),
                new DataValueMissing(MissingValue.MIS_UNKNOWN), new DataValueBoolean(true),
                new DataValueOther(List.of()), new DataValueOther(Double.NaN),
                new DataValueLong(Long.MIN_VALUE), new DataValueString(""));
        Set<String> seen = new TreeSet<>();
        assertEquals(List.of(),
                compare(new ColumnVector("C", column(new ArrayList<>(cells)), DataValueType.STRING),
                        cells.size(), "hand-made", seen));
        assertEquals(cells.size(), seen.size(), "every hand-made cell read: " + seen);
        List<@Nullable IDataValue> withNull = new ArrayList<>();
        withNull.add(null);
        ColumnVector broken = new ColumnVector("C", column(withNull), DataValueType.STRING);
        assertThrows(NullPointerException.class, () -> broken.value(0).cell());
        assertThrows(NullPointerException.class, () -> broken.cell(0));
        // the row past the column throws as the carrier's read does
        assertEquals(read(() -> broken.value(1).cell()), read(() -> broken.cell(1)));
    }


    @Test
    void everyOtherVectorKindAnswersValueRowCell()
    {
        int rows = 3;
        IDataTableColumn column = RealTables.of("T")
                .typed("C", DataValueType.DOUBLE, 1.5, MissingValue.MIS__, Double.NaN).build()
                .getColumn(0);
        ColumnVector columnVector = new ColumnVector("C", column, DataValueType.DOUBLE);
        IDataValue[] produced =
        {
                new DataValueString("p"), new DataValueMissing(MissingValue.MIS_C),
                new DataValueDouble(2.0)
        };
        BitSet a = new BitSet();
        a.set(0);
        BitSet b = new BitSet();
        b.set(2);
        List<Vector> vectors = List.of(columnVector, ConstVector.of("x"), ConstVector.of(1.5),
                ConstVector.of(true), ConstVector.of(List.of("a", "b")),
                ConstVector.ofCell(DataValueType.STRING, new DataValueMissing(MissingValue.MIS_B)),
                ConstVector.computedMissing(),
                ComputedVector.typed(rows, DataValueType.STRING, r -> produced[r]),
                ComputedVector.typedLookup(rows, DataValueType.STRING, r -> produced[r], "DM.X",
                        () -> false),
                ComputedVector.ofKind(rows, DataValueType.STRING, null, null, r -> "c" + r),
                ComputedVector.remapped(columnVector, rows, r -> rows - 1 - r),
                ListVector.unmemoised(rows, List.of(ConstVector.of("a"), columnVector)),
                BoolListVector.ofColumns(rows, List.of(a, b)));
        Set<String> kinds = new TreeSet<>();
        List<String> disagreements = new ArrayList<>();
        for (Vector v : vectors)
        {
            kinds.add(v.getClass().getName());
            disagreements.addAll(compare(v, rows, v.getClass().getSimpleName(), new TreeSet<>()));
        }
        assertEquals(List.of(), disagreements);
        // PLAN-engine-operand-carrier-allocation CC-1: a joined dotted reference (typedLookup)
        // hands its producer's very cell over without a carrier; a memoised typed vector its
        // memo's carrier's cell, which is that same cell
        ComputedVector lookup = ComputedVector.typedLookup(rows, DataValueType.STRING,
                r -> produced[r], "DM.X", () -> false);
        ComputedVector typed = ComputedVector.typed(rows, DataValueType.STRING, r -> produced[r]);
        for (int r = 0; r < rows; r++)
        {
            assertSame(produced[r], lookup.cell(r), "typed lookup row " + r);
            assertSame(produced[r], typed.cell(r), "memoised typed row " + r);
        }
        Set<String> permitted = new TreeSet<>();
        for (Class<?> kind : Vector.class.getPermittedSubclasses())
        {
            permitted.add(kind.getName());
        }
        assertEquals(permitted, kinds, "every Vector kind is compared");
    }

    /** A cell that counts what is asked of it. */
    private static final class CountingCell implements IDataValue
    {

        final AtomicInteger asked = new AtomicInteger();

        @Override
        public Object getValue()
        {
            asked.incrementAndGet();
            return "v";
        }


        @Override
        public DataValueType getType()
        {
            asked.incrementAndGet();
            return DataValueType.STRING;
        }


        @Override
        public boolean isMissingOrInvalid()
        {
            asked.incrementAndGet();
            return false;
        }
    }

    @Test
    void theScanHandsAColumnsCellToTheRowTestWithoutDecodingACarrier()
    {
        List<@Nullable IDataValue> cells = new ArrayList<>();
        List<CountingCell> counting = new ArrayList<>();
        for (int r = 0; r < 4; r++)
        {
            CountingCell cell = new CountingCell();
            counting.add(cell);
            cells.add(cell);
        }
        List<IDataValue> handed = new ArrayList<>();
        BitSet fired = Primitives.scan(new ColumnVector("C", column(cells), DataValueType.STRING),
                cells.size(), (dv, r) ->
                {
                    handed.add(dv);
                    return r % 2 == 0;
                });
        assertEquals(List.copyOf(counting), handed, "each row's own cell, in row order");
        assertEquals(BitSet.valueOf(new long[]
        {
                0b0101L
        }), fired);
        for (CountingCell cell : counting)
        {
            // value(row).cell() decoded each cell's missing identity before the test saw it
            assertEquals(0, cell.asked.get(), "the scan asked the cell nothing itself");
        }
    }
}
