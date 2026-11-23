package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import net.cumba.corej.core.exec.DateDiffDays;
import net.cumba.corej.core.exec.ExecCalls;
import net.cumba.corej.core.exec.JoinLookup;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.exec.ScalarSemantics;
import net.cumba.corej.core.exec.StudyDay;
import net.cumba.corej.core.expr.eval.spi.BuiltinFunctions;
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
 * {@code PLAN-engine-operand-carrier-allocation} §8 (a) — the semantic proof of the carrier-free
 * cell channel: CC-1 (a joined dotted reference, {@link ComputedVector#typedLookup}, hands the scan
 * its producer's cell without a carrier) and CC-2 ({@code upper} / {@code lower}, {@code len},
 * {@code dy} and {@code date_diff_days} read a cell and its missing identity instead of a carrier).
 * Neither may move a verdict, so every arm compares the production against the <b>start HEAD's</b>
 * path, never against the code under test (OC-T7): for CC-1 {@code value(row).cell()} and the same
 * operand wrapped {@link ComputedVector#carried(int, DataValueType, ComputedVector.CarrierProducer)
 * carried}; for CC-2 hand copies of the start HEAD's row bodies ({@code cumba-corej}
 * {@code 3ac8d571}: {@code BuiltinFunctions.foldValue}, {@code len}'s row lambda,
 * {@code StudyDay.evaluate}'s and {@code DateDiffDays.evaluate}'s row lambdas with the
 * {@code ArithmeticSemantics} selection they call).
 *
 * <p>
 * The operand population is every kind the sealed {@link Vector} has (F10), built from real tables
 * (no Mockito) valid over both datatables: columns of STRING / DOUBLE / LONG in both layouts and of
 * pre-built cells of every value class; typed lookups over a real merged view (unmatched rows
 * answer the type default) and over pre-built cells; a memoised typed vector; untyped computed
 * vectors of {@code String}, {@code Long}, {@code Double}, {@code Boolean}, list and cell payloads
 * (the computed missing, a missing input's own cell, the {@link DataValues#missing} cell);
 * remapped, carried and stored frozen forms; constants; the list kinds. A bare {@code MissingValue}
 * payload is no operand: the producer refuses it ({@code PLAN-bugfix-datavalues-missing-contract}
 * DM-D1, {@code DataValuesMissingContractTest}). Seeded, {@value #ROWS} rows per operand. Every
 * comparison collects its disagreements and asserts the list empty; the population is floored, not
 * trusted.
 * </p>
 */
class OperandCellChannelDifferentialTest
{

    static final int ROWS = 4096;

    private static final long SEED = 0x0C15_2026_1106L;

    private static final String[] TEXTS =
    {
            "2012-06-15", "2012-06-15T10:30", "2013-02-28", "2016-02-29T00:00", "2012-06", "2012",
            "", " ", "banana", "abc", "ABC", "Straße", "ǅx", "İi", "ß", "2014-04-31",
            "2012-06-15/2012-07-01", "2012-07-01", "2012-05-20T23:59", "2011-12-31"
    };

    private static final MissingValue[] MISSINGS =
    {
            MissingValue.MIS, MissingValue.MIS__, MissingValue.MIS_A, MissingValue.MIS_B,
            MissingValue.MIS_Z
    };

    private static final EvalFunction UPPER = fn("upper");

    private static final EvalFunction LOWER = fn("lower");

    private static final EvalFunction LEN = fn("len");

    private static EvalFunction fn(String name)
    {
        return Objects
                .requireNonNull(Objects.requireNonNull(FunctionRegistry.descriptor(name)).fn());
    }

    /**
     * One operand: a fresh vector per call (a computed vector's memo / freeze is per evaluation).
     */
    record Operand(String name, Supplier<Vector> make)
    {
    }

    // ------------------------------------------------------------------ the population

    /** A pre-built cell of every value class, a fresh instance per call. */
    private static IDataValue prebuiltCell(Random rnd)
    {
        int k = rnd.nextInt(20);
        return switch (k)
        {
        case 0, 1 -> new DataValueMissing(MISSINGS[rnd.nextInt(MISSINGS.length)]);
        case 2 -> new DataValueMissing(MissingValue.MIS_ERROR);
        case 3 -> new DataValueDouble(MISSINGS[rnd.nextInt(MISSINGS.length)].asDouble());
        case 4 -> new DataValueDouble(Double.NaN);
        case 5 -> new DataValueDouble(rnd.nextBoolean() ? 1.5 : -0.0);
        case 6 -> new DataValueLong(rnd.nextBoolean() ? 7L : Long.MIN_VALUE);
        case 7 -> new DataValueBoolean(rnd.nextBoolean());
        case 8 -> new DataValueOther(List.of());
        case 9 -> DataValues.of(rnd.nextBoolean() ? "x" : (Object) 5L);
        default -> new DataValueString(TEXTS[rnd.nextInt(TEXTS.length)]);
        };
    }


    private static IDataValue[] prebuiltCells(long salt)
    {
        Random rnd = new Random(SEED + salt);
        IDataValue[] out = new IDataValue[ROWS];
        for (int r = 0; r < ROWS; r++)
        {
            out[r] = prebuiltCell(rnd);
        }
        return out;
    }


    /** A raw value for a STRING column: a text, a missing, or {@code null}. */
    private static Object[] stringContent(long salt, int distinct)
    {
        Random rnd = new Random(SEED + salt);
        Object[] out = new Object[ROWS];
        for (int r = 0; r < ROWS; r++)
        {
            int k = rnd.nextInt(10);
            out[r] = k < 2 ? MISSINGS[rnd.nextInt(MISSINGS.length)]
                    : k == 2 ? null
                            : distinct > TEXTS.length ? "v" + rnd.nextInt(distinct)
                                    : TEXTS[rnd.nextInt(TEXTS.length)];
        }
        return out;
    }


    private static Object[] doubleContent(long salt)
    {
        Random rnd = new Random(SEED + salt);
        Object[] out = new Object[ROWS];
        for (int r = 0; r < ROWS; r++)
        {
            int k = rnd.nextInt(10);
            out[r] = k == 0 ? MISSINGS[rnd.nextInt(MISSINGS.length)]
                    : k == 1 ? MISSINGS[rnd.nextInt(MISSINGS.length)].asDouble()
                            : k == 2 ? Double.NaN : k == 3 ? -0.0 : rnd.nextInt(40) / 4.0;
        }
        return out;
    }


    private static Object[] longContent(long salt)
    {
        Random rnd = new Random(SEED + salt);
        Object[] out = new Object[ROWS];
        for (int r = 0; r < ROWS; r++)
        {
            out[r] = rnd.nextInt(8) == 0 ? MISSINGS[rnd.nextInt(MISSINGS.length)]
                    : (long) rnd.nextInt(300) - 150;
        }
        return out;
    }


    /** A column over pre-built cells: each read hands the same cell instance. */
    static IDataTableColumn prebuiltColumn(IDataValue[] cells)
    {
        return new IDataTableColumn()
        {

            @Override
            public long getRowCount()
            {
                return cells.length;
            }


            @Override
            public Object getValue(long aRow)
            {
                return cells[Math.toIntExact(aRow)].getValue();
            }


            @Override
            public IDataValue getDataValue(long aRow)
            {
                return cells[Math.toIntExact(aRow)];
            }
        };
    }


    /** The real column of one content, or {@code null} when this twin's datatable refuses it. */
    private static @Nullable IDataTableColumn realColumn(DataValueType type, Object[] content,
            boolean raw)
    {
        try
        {
            RealTables b = RealTables.of("T").typed("C", type, content);
            return (raw ? b.buildRaw() : b.build()).getColumn(0);
        }
        catch (RuntimeException refused)
        {
            return null;
        }
    }


    /**
     * The merged view of a primary over a DM partner (unmatched subjects read the type default).
     */
    private static JoinLookup mergedView(IDataTable primary)
    {
        Random rnd = new Random(SEED + 77);
        int subjects = 120;
        String[] usubjid = new String[subjects];
        Object[] rfstdtc = new Object[subjects];
        Object[] age = new Object[subjects];
        Object[] weight = new Object[subjects];
        for (int i = 0; i < subjects; i++)
        {
            usubjid[i] = "S" + i;
            int k = rnd.nextInt(8);
            rfstdtc[i] = k == 0 ? MISSINGS[rnd.nextInt(MISSINGS.length)]
                    : TEXTS[rnd.nextInt(TEXTS.length)];
            age[i] = k == 1 ? MissingValue.MIS_A : (long) rnd.nextInt(90);
            weight[i] = k == 2 ? MissingValue.MIS_B.asDouble() : rnd.nextInt(400) / 4.0;
        }
        IDataTable dm = RealTables.of("DM").str("USUBJID", usubjid)
                .typed("RFSTDTC", DataValueType.STRING, rfstdtc)
                .typed("AGE", DataValueType.LONG, age).typed("WEIGHT", DataValueType.DOUBLE, weight)
                .build();
        return ExecCalls.viewLookup(primary, "DM", dm, List.of("USUBJID"));
    }


    private static IDataTable primary()
    {
        Random rnd = new Random(SEED + 78);
        String[] ids = new String[ROWS];
        for (int r = 0; r < ROWS; r++)
        {
            // 150 subjects, 120 with a DM record: a fifth of the rows unmatched
            ids[r] = "S" + rnd.nextInt(150);
        }
        return RealTables.of("AE").str("USUBJID", ids).build();
    }


    private static Supplier<Vector> lookupOver(IDataTable primary, JoinLookup lk, String col,
            boolean numeric)
    {
        return () ->
        {
            java.util.function.LongFunction<IDataValue> read = lk.columnReader(primary, col,
                    numeric);
            return ComputedVector.typedLookup(ROWS, lk.declaredTypeOf(col), read::apply,
                    "DM." + col, () -> false);
        };
    }


    /** Untyped payloads: texts, numbers, booleans, cells (a missing input's own, computed). */
    private static Object[] mixedPayloads(long salt, boolean withLists)
    {
        Random rnd = new Random(SEED + salt);
        Object[] out = new Object[ROWS];
        for (int r = 0; r < ROWS; r++)
        {
            int k = rnd.nextInt(withLists ? 13 : 12);
            out[r] = switch (k)
            {
            case 0 -> (long) rnd.nextInt(20);
            case 1 -> rnd.nextBoolean() ? Double.NaN : rnd.nextBoolean() ? -0.0 : 2.5;
            case 2 -> rnd.nextBoolean();
            case 3 -> new DataValueMissing(MISSINGS[rnd.nextInt(MISSINGS.length)]);
            case 4 -> ScalarSemantics.computedMissing();
            // the missing cell's one spelling (DM-D1: a bare MissingValue payload is refused at
            // the producer); the same draw as before, so every other row is unchanged
            case 5 -> DataValues.missing(MISSINGS[rnd.nextInt(MISSINGS.length)]);
            case 12 -> List.of("a", TEXTS[rnd.nextInt(TEXTS.length)]);
            default -> TEXTS[rnd.nextInt(TEXTS.length)];
            };
        }
        return out;
    }


    /** Untyped date payloads: date texts and missing cells (a missing input's own, computed). */
    private static Object[] datePayloads(long salt)
    {
        Random rnd = new Random(SEED + salt);
        Object[] out = new Object[ROWS];
        for (int r = 0; r < ROWS; r++)
        {
            int k = rnd.nextInt(8);
            out[r] = k == 0 ? new DataValueMissing(MISSINGS[rnd.nextInt(MISSINGS.length)])
                    : k == 1 ? ScalarSemantics.computedMissing() : TEXTS[rnd.nextInt(TEXTS.length)];
        }
        return out;
    }


    /**
     * The scalar operands (no row holds a list): every kind the CC-2 kernels and the scan read as
     * one value per row. Each supplier builds a fresh vector over fixed content.
     */
    static List<Operand> scalarOperands()
    {
        List<Operand> out = new ArrayList<>();
        long salt = 0;
        for (DataValueType type : List.of(DataValueType.STRING, DataValueType.DOUBLE,
                DataValueType.LONG))
        {
            for (int distinct : new int[]
            {
                    TEXTS.length, 3000
            })
            {
                Object[] content = switch (type)
                {
                case DOUBLE -> doubleContent(++salt);
                case LONG -> longContent(++salt);
                default -> stringContent(++salt, distinct);
                };
                for (boolean raw : new boolean[]
                {
                        false, true
                })
                {
                    IDataTableColumn c = realColumn(type, content, raw);
                    if (c != null)
                    {
                        out.add(new Operand(
                                "column " + type + "/" + distinct + "/" + (raw ? "raw" : "buffer"),
                                () -> new ColumnVector("C", c, type)));
                    }
                }
            }
        }
        IDataValue[] colCells = prebuiltCells(++salt);
        out.add(new Operand("column of pre-built cells",
                () -> new ColumnVector("C", prebuiltColumn(colCells), DataValueType.STRING)));
        IDataTable primary = primary();
        JoinLookup lk = mergedView(primary);
        out.add(new Operand("typedLookup merged DM.RFSTDTC",
                lookupOver(primary, lk, "RFSTDTC", false)));
        out.add(new Operand("typedLookup merged DM.AGE", lookupOver(primary, lk, "AGE", true)));
        out.add(new Operand("typedLookup merged DM.WEIGHT",
                lookupOver(primary, lk, "WEIGHT", true)));
        IDataValue[] lookupCells = prebuiltCells(++salt);
        out.add(new Operand("typedLookup of pre-built cells", () -> ComputedVector.typedLookup(ROWS,
                DataValueType.STRING, r -> lookupCells[r], "DM.X", () -> false)));
        IDataValue[] typedCells = prebuiltCells(++salt);
        out.add(new Operand("typed (memoised) of pre-built cells",
                () -> ComputedVector.typed(ROWS, DataValueType.STRING, r -> typedCells[r])));
        Object[] mixed = mixedPayloads(++salt, false);
        out.add(new Operand("untyped mixed payloads",
                () -> new ComputedVector(ROWS, DataValueType.STRING, r -> mixed[r])));
        Object[] datesUntyped = datePayloads(++salt);
        out.add(new Operand("untyped date payloads",
                () -> new ComputedVector(ROWS, DataValueType.STRING, r -> datesUntyped[r])));
        IDataValue[] remapCells = prebuiltCells(++salt);
        out.add(new Operand("remapped column",
                () -> ComputedVector.remapped(
                        new ColumnVector("C", prebuiltColumn(remapCells), DataValueType.STRING),
                        ROWS, r -> ROWS - 1 - r)));
        IDataValue[] carriedCells = prebuiltCells(++salt);
        out.add(new Operand("carried typed lookup", () ->
        {
            ComputedVector inner = ComputedVector.typedLookup(ROWS, DataValueType.STRING,
                    r -> carriedCells[r], "DM.X", () -> false);
            return ComputedVector.carried(ROWS, DataValueType.STRING, inner::value);
        }));
        Object[] lowCard = datePayloads(++salt);
        out.add(new Operand("stored frozen untyped",
                () -> ComputedVector
                        .storeForm(new ComputedVector(ROWS, DataValueType.STRING, r -> lowCard[r]))
                        .vector()));
        IDataValue[] storedTyped = prebuiltCells(++salt);
        out.add(new Operand("stored form of a typed vector",
                () -> ComputedVector.storeForm(
                        ComputedVector.typed(ROWS, DataValueType.STRING, r -> storedTyped[r]))
                        .vector()));
        out.add(frozenTyped(++salt));
        out.add(new Operand("const date", () -> ConstVector.of("2012-06-15")));
        out.add(new Operand("const long", () -> ConstVector.of(5L)));
        out.add(new Operand("const missing cell", () -> ConstVector.ofCell(DataValueType.STRING,
                new DataValueMissing(MissingValue.MIS_A))));
        out.add(new Operand("const computed missing", ConstVector::computedMissing));
        return out;
    }


    /**
     * A typed vector of {@code 2 × FULL_SCAN_FREEZE_MIN_ROWS} rows FROZEN by a full scan
     * ({@link ComputedVector#prepareFullScan}, then every row read in order): its carriers are the
     * frozen levels' {@code typedCell}s, so it still {@linkplain Vector#carriesCells() carries
     * cells} and the CC-2 kernels read it through {@code cell(row)} — the frozen-level route (pack
     * review lane 1 L2). Cells interned by the freeze only: strings (incl. {@code ""}) and
     * missings. The supplier refuses a vector whose freeze did not publish, so the operand cannot
     * silently fall back to the memoised form.
     */
    private static Operand frozenTyped(long salt)
    {
        int n = 2 * ComputedVector.FULL_SCAN_FREEZE_MIN_ROWS;
        Random rnd = new Random(SEED + salt);
        IDataValue[] cells = new IDataValue[ROWS];
        for (int r = 0; r < ROWS; r++)
        {
            int k = rnd.nextInt(8);
            cells[r] = k == 0 ? new DataValueMissing(MISSINGS[rnd.nextInt(MISSINGS.length)])
                    : k == 1 ? new DataValueDouble(
                            MISSINGS[rnd.nextInt(MISSINGS.length)].asDouble())
                            : new DataValueString(TEXTS[rnd.nextInt(TEXTS.length)]);
        }
        return new Operand("typed frozen by a full scan", () ->
        {
            ComputedVector v = ComputedVector.typed(n, DataValueType.STRING, r -> cells[r % ROWS]);
            ComputedVector.prepareFullScan(v, n);
            for (int r = 0; r < n; r++)
            {
                v.value(r);
            }
            if (v.scanForm() == null || !v.carriesCells())
            {
                throw new IllegalStateException("the full scan did not freeze the typed operand");
            }
            return v;
        });
    }


    /** The list kinds and a list-payload vector: arm 1 (and arm 3) only. */
    static List<Operand> listOperands()
    {
        List<Operand> out = new ArrayList<>();
        IDataValue[] cells = prebuiltCells(901);
        out.add(new Operand("ListVector",
                () -> ListVector.unmemoised(ROWS, List.of(ConstVector.of("a"),
                        new ColumnVector("C", prebuiltColumn(cells), DataValueType.STRING)))));
        BitSet a = new BitSet();
        BitSet b = new BitSet();
        Random rnd = new Random(SEED + 902);
        for (int r = 0; r < ROWS; r++)
        {
            a.set(r, rnd.nextBoolean());
            b.set(r, rnd.nextBoolean());
        }
        out.add(new Operand("BoolListVector", () -> BoolListVector.ofColumns(ROWS, List.of(a, b))));
        Object[] withLists = mixedPayloads(903, true);
        out.add(new Operand("untyped with list payloads",
                () -> new ComputedVector(ROWS, DataValueType.STRING, r -> withLists[r])));
        return out;
    }

    // ------------------------------------------------------------------ fingerprints


    private static String spell(@Nullable Object raw)
    {
        if (raw instanceof Double d)
        {
            return "Double(" + Long.toHexString(Double.doubleToRawLongBits(d)) + ")";
        }
        return raw == null ? "null" : raw.getClass().getName() + "(" + raw + ")";
    }


    /** Every channel a reader can ask of a cell, and the identity the carrier decodes from it. */
    static String fingerprint(IDataValue cell)
    {
        MissingValue identity = TypedValue.missingIdentityOf(cell);
        return cell.getClass().getName() + "|" + cell.getType() + "|" + spell(cell.getValue()) + "|"
                + cell.isMissingOrInvalid() + "|" + cell.getValueAsString() + "|"
                + Long.toHexString(Double.doubleToRawLongBits(cell.getValueAsDouble())) + "|"
                + (identity == null ? "null" : identity.name());
    }


    private static String read(Supplier<IDataValue> read)
    {
        try
        {
            return fingerprint(read.get());
        }
        catch (RuntimeException e)
        {
            return "threw " + e.getClass().getName() + ": " + e.getMessage();
        }
    }

    // ------------------------------------------------------------------ arm 1: CC-1


    /**
     * Arm 1: {@code cell(row)} is {@code value(row).cell()} — channel for channel — for every
     * operand kind and row; the pre-built-cell typed lookup hands the producer's very cell.
     */
    @Test
    void arm1CellIsTheCarriersCellForEveryOperandAndRow()
    {
        List<String> disagreements = new ArrayList<>();
        Set<String> identities = new TreeSet<>();
        Set<String> kinds = new TreeSet<>();
        int compared = 0;
        List<Operand> all = new ArrayList<>(scalarOperands());
        all.addAll(listOperands());
        for (Operand op : all)
        {
            Vector v = op.make().get();
            kinds.add(v.getClass().getSimpleName());
            for (int r = 0; r < ROWS; r++)
            {
                int row = r;
                String viaCell = read(() -> v.cell(row));
                String viaCarrier = read(() -> v.value(row).cell());
                identities.add(viaCarrier.substring(viaCarrier.lastIndexOf('|') + 1));
                compared++;
                if (!viaCell.equals(viaCarrier))
                {
                    disagreements.add(op.name() + " / row " + r + " / production " + viaCell
                            + " / oracle " + viaCarrier);
                }
            }
        }
        assertEquals(List.of(), disagreements.subList(0, Math.min(20, disagreements.size())),
                disagreements.size() + " disagreements");
        Set<String> permitted = new TreeSet<>();
        for (Class<?> kind : Vector.class.getPermittedSubclasses())
        {
            permitted.add(kind.getSimpleName());
        }
        assertEquals(permitted, kinds, "every Vector kind is compared");
        int total = compared;
        assertTrue(total >= 25 * ROWS, () -> "rows compared: " + total);
        assertTrue(
                identities
                        .containsAll(Set.of("MIS", "MIS__", "MIS_A", "MIS_B", "MIS_ERROR", "null")),
                () -> "identities read: " + identities);
    }


    /** Arm 1: the typed lookup over pre-built cells answers the producer's very cell. */
    @Test
    void arm1TheTypedLookupHandsItsProducersOwnCell()
    {
        IDataValue[] cells = prebuiltCells(501);
        ComputedVector v = ComputedVector.typedLookup(ROWS, DataValueType.STRING, r -> cells[r],
                "DM.X", () -> false);
        for (int r = 0; r < ROWS; r++)
        {
            assertSame(cells[r], v.cell(r), "row " + r);
            assertSame(cells[r], v.value(r).cell(), "row " + r);
        }
    }


    @SuppressWarnings("NullAway") // a producer breaking its contract: the backstop's case
    private static IDataValue broken(IDataValue[] cells, int r)
    {
        return r == 7 ? null : cells[r];
    }


    /** Arm 1: a producer answering {@code null} throws the same exception through both reads. */
    @Test
    void arm1ANullFromTheProducerThrowsTheSameThroughBothReads()
    {
        IDataValue[] cells = prebuiltCells(502);
        ComputedVector v = ComputedVector.typedLookup(ROWS, DataValueType.STRING,
                r -> broken(cells, r), "DM.X", () -> false);
        IllegalStateException viaCell = assertThrows(IllegalStateException.class, () -> v.cell(7));
        IllegalStateException viaCarrier = assertThrows(IllegalStateException.class,
                () -> v.value(7).cell());
        assertEquals(viaCarrier.getMessage(), viaCell.getMessage());
        assertTrue(viaCell.getMessage().contains("answered null at row 7"), viaCell.getMessage());
        assertSame(cells[6], v.cell(6), "the rows around it read as before");
    }


    /**
     * Arm 1: a MEMOISED typed vector keeps its memo — a scan and then a {@code value} read of every
     * row call the producer exactly once per row, below and above the freeze threshold.
     */
    @Test
    void arm1AMemoisedTypedVectorProducesEachRowOnce()
    {
        IDataValue[] cells = prebuiltCells(503);
        for (int n : new int[]
        {
                ROWS, ComputedVector.FULL_SCAN_FREEZE_MIN_ROWS + 4464
        })
        {
            int[] produced = new int[n];
            ComputedVector v = ComputedVector.typed(n, DataValueType.STRING, r ->
            {
                produced[r]++;
                return cells[r % ROWS];
            });
            BitSet empty = Primitives.empty(v, n);
            int nonEmpty = 0;
            for (int r = 0; r < n; r++)
            {
                if (!v.value(r).isMissing())
                {
                    nonEmpty++;
                }
                assertSame(cells[r % ROWS].getClass(), v.cell(r).getClass(), "row " + r);
            }
            for (int r = 0; r < n; r++)
            {
                assertEquals(1, produced[r], n + " rows: row " + r + " produced once");
            }
            assertTrue(nonEmpty > 0 && empty.cardinality() > 0, "both kinds of rows read");
        }
    }


    /** Every scan predicate's verdict over {@code v}, or what it threw. */
    private static Map<String, String> scanVerdicts(Supplier<Vector> make)
    {
        Map<String, String> out = new TreeMap<>();
        Map<String, Function<Vector, BitSet>> predicates = new TreeMap<>();
        predicates.put("isCompleteDatePart", v -> Primitives.isCompleteDatePart(v, ROWS));
        predicates.put("empty", v -> Primitives.empty(v, ROWS));
        predicates.put("collectedDatePredicate", v -> Primitives.collectedDatePredicate(v, ROWS,
                s -> s.startsWith("2012"), c -> c.toString().length() % 2 == 0));
        predicates.put("comparison > date",
                v -> Primitives.comparison(v, ConstVector.of("2012-06-15"), ROWS, 1, false));
        predicates.put("comparison <= 5",
                v -> Primitives.comparison(v, ConstVector.of(5L), ROWS, -1, true));
        predicates.put("equality == date", v -> Primitives.equality(v, ConstVector.of("2012-06-15"),
                ROWS, false, false, false, false));
        predicates
                .put("equality != vector ci",
                        v -> Primitives.equality(v,
                                new ComputedVector(ROWS, DataValueType.STRING,
                                        r -> TEXTS[r % TEXTS.length]),
                                ROWS, true, true, false, false));
        predicates.put("membership", v -> Primitives.membership(v,
                Primitives.MemberSet.of(List.of("2012-06-15", "", "ABC", "7")), ROWS, false));
        predicates.put("regexFind",
                v -> Primitives.regexFind(v, Pattern.compile("^20\\d\\d"), ROWS, false));
        predicates.put("contains", v -> Primitives.contains(v, ConstVector.of("-"), ROWS, false));
        predicates.put("starts_with ci",
                v -> Primitives.startsWith(v, ConstVector.of("ab"), ROWS, true));
        predicates.put("ends_with", v -> Primitives.endsWith(v, ConstVector.of("15"), ROWS, false));
        for (Map.Entry<String, Function<Vector, BitSet>> p : predicates.entrySet())
        {
            String verdict;
            try
            {
                verdict = "fires " + p.getValue().apply(make.get());
            }
            catch (RuntimeException e)
            {
                verdict = "threw " + e.getClass().getName() + ": " + e.getMessage();
            }
            out.put(p.getKey(), verdict);
        }
        return out;
    }


    /**
     * Arm 1: every scan predicate over a typed lookup answers what it answers over the same
     * producer wrapped {@code carried} — the start HEAD's {@code value(row).cell()} path verbatim.
     */
    @Test
    void arm1EveryScanPredicateOverATypedLookupAnswersAsTheCarriedPath()
    {
        List<String> disagreements = new ArrayList<>();
        int lookups = 0;
        int firing = 0;
        for (Operand op : scalarOperands())
        {
            if (!op.name().startsWith("typedLookup"))
            {
                continue;
            }
            lookups++;
            Map<String, String> production = scanVerdicts(op.make());
            Map<String, String> oracle = scanVerdicts(() ->
            {
                Vector inner = op.make().get();
                return ComputedVector.carried(ROWS, inner.declaredType(), inner::value);
            });
            for (String p : production.keySet())
            {
                if (!production.get(p).equals(oracle.get(p)))
                {
                    disagreements.add(op.name() + " / " + p + " / production " + production.get(p)
                            + " / oracle " + oracle.get(p));
                }
                if (!"fires {}".equals(production.get(p)))
                {
                    firing++;
                }
            }
        }
        assertEquals(List.of(), disagreements);
        assertEquals(4, lookups, "the typed lookups of the population");
        int fired = firing;
        assertTrue(fired >= 30, () -> fired + " (lookup, predicate) verdicts fire somewhere");
    }

    // ------------------------------------------------------------------ arm 3: CC-3


    /**
     * An untyped operand whose list rows tell membership from the rendered text for the needle
     * {@code "a"}: {@code ["ab", "c"]} renders {@code "[ab, c]"}, which contains {@code "a"}, but
     * holds no element {@code "a"}; {@code ["a", "x"]} holds it.
     */
    static Operand listMembership()
    {
        Object[] payloads = new Object[ROWS];
        for (int r = 0; r < ROWS; r++)
        {
            payloads[r] = switch (r % 4)
            {
            case 0, 1 -> List.of("ab", "c");
            case 2 -> List.of("a", "x");
            default -> "zaz";
            };
        }
        return new Operand("untyped list membership",
                () -> new ComputedVector(ROWS, DataValueType.STRING, r -> payloads[r]));
    }


    /** Every substring probe's verdict over a fresh operand, or what it threw. */
    private static Map<String, String> substringVerdicts(Supplier<Vector> make)
    {
        Map<String, Supplier<Vector>> needles = new TreeMap<>();
        needles.put("a", () -> ConstVector.of("a"));
        needles.put("-", () -> ConstVector.of("-"));
        needles.put("2012", () -> ConstVector.of("2012"));
        needles.put("15 (number)", () -> ConstVector.of(15L));
        needles.put("missing", () -> ConstVector.ofCell(DataValueType.STRING,
                new DataValueMissing(MissingValue.MIS_A)));
        needles.put("per row", () -> new ComputedVector(ROWS, DataValueType.STRING,
                r -> r % 3 == 0 ? "a" : TEXTS[r % TEXTS.length]));
        needles.put("a list", () -> ConstVector.of(List.of("a", "b")));
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<String, Supplier<Vector>> needle : needles.entrySet())
        {
            for (boolean ci : new boolean[]
            {
                    false, true
            })
            {
                Map<String, Function<Vector, BitSet>> probes = Map.of("contains",
                        v -> Primitives.contains(v, needle.getValue().get(), ROWS, ci),
                        "starts_with",
                        v -> Primitives.startsWith(v, needle.getValue().get(), ROWS, ci),
                        "ends_with",
                        v -> Primitives.endsWith(v, needle.getValue().get(), ROWS, ci));
                for (Map.Entry<String, Function<Vector, BitSet>> probe : probes.entrySet())
                {
                    String verdict;
                    try
                    {
                        verdict = "fires " + probe.getValue().apply(make.get());
                    }
                    catch (RuntimeException e)
                    {
                        verdict = "threw " + e.getClass().getName() + ": " + e.getMessage();
                    }
                    out.put(probe.getKey() + (ci ? " ci" : "") + " / " + needle.getKey(), verdict);
                }
            }
        }
        return out;
    }


    /**
     * Arm 3: {@code contains} / {@code starts_with} / {@code ends_with}, case-sensitive and not,
     * over every operand kind answer what they answer over the same operand wrapped {@code carried}
     * — the start HEAD's per-row {@code membershipOperand} read verbatim (a carried vector carries
     * no cells). A list row still takes the membership branch, and a list needle throws the same
     * through both.
     */
    @Test
    void arm3SubstringProbesAnswerAsTheCarriedPath()
    {
        List<String> disagreements = new ArrayList<>();
        List<Operand> all = new ArrayList<>(scalarOperands());
        all.addAll(listOperands());
        all.add(listMembership());
        int listNeedleThrows = 0;
        for (Operand op : all)
        {
            Map<String, String> production = substringVerdicts(op.make());
            Map<String, String> oracle = substringVerdicts(() ->
            {
                Vector inner = op.make().get();
                return ComputedVector.carried(ROWS, inner.declaredType(), inner::value);
            });
            for (String p : production.keySet())
            {
                if (!production.get(p).equals(oracle.get(p)))
                {
                    disagreements.add(op.name() + " / " + p + " / production " + production.get(p)
                            + " / oracle " + oracle.get(p));
                }
                if (p.startsWith("contains") && p.endsWith("/ a list")
                        && production.get(p).contains("RuleDefinitionException"))
                {
                    listNeedleThrows++;
                }
            }
        }
        assertEquals(List.of(), disagreements.subList(0, Math.min(20, disagreements.size())),
                disagreements.size() + " disagreements");
        int thrown = listNeedleThrows;
        assertTrue(thrown >= 20, () -> "a list needle refused in " + thrown + " contains probes");
        // the membership branch still fires for the list rows: where membership and the rendered
        // text disagree, contains answers membership
        Vector v = listMembership().make().get();
        BitSet fired = Primitives.contains(v, ConstVector.of("a"), ROWS, false);
        int decided = 0;
        for (int r = 0; r < ROWS; r++)
        {
            if (v.value(r).present() instanceof List<?> items)
            {
                boolean member = items.contains("a");
                boolean text = items.toString().contains("a");
                if (member != text)
                {
                    assertEquals(member, fired.get(r), "row " + r);
                    decided++;
                }
            }
        }
        int membershipRows = decided;
        assertTrue(membershipRows >= 1_000,
                () -> membershipRows + " rows where membership, not the text, decided");
    }

    // ------------------------------------------------------------------ arm 4: carriesCells()


    /**
     * Arm 4: {@code carriesCells()} answers {@code true} only where every row's carrier is a cell
     * carrier — a source cell ({@link TypedValue#sourceCell()}), and {@code value(r).missing()} the
     * identity decoded from {@code cell(r)}. A soundness check only: which kinds answer
     * {@code true} is a performance property, the allocation test's (§8 (c); planted control C7
     * turns the columns' answer off and must leave this arm green). Floored both ways so it is not
     * vacuous.
     */
    @Test
    void arm4CarriesCellsOnlyWhereEveryRowsCarrierIsACellCarrier()
    {
        List<String> wrong = new ArrayList<>();
        Map<String, Boolean> answers = new TreeMap<>();
        List<Operand> all = new ArrayList<>(scalarOperands());
        all.addAll(listOperands());
        for (Operand op : all)
        {
            Vector v = op.make().get();
            boolean claims = v.carriesCells();
            answers.put(op.name(), claims);
            if (!claims)
            {
                continue;
            }
            for (int r = 0; r < ROWS; r++)
            {
                TypedValue tv = v.value(r);
                if (tv.sourceCell() == null)
                {
                    wrong.add(op.name() + " row " + r + ": a resolved carrier");
                    break;
                }
                if (tv.missing() != TypedValue.missingIdentityOf(v.cell(r)))
                {
                    wrong.add(op.name() + " row " + r + ": missing() " + tv.missing()
                            + " but the cell decodes " + TypedValue.missingIdentityOf(v.cell(r)));
                    break;
                }
            }
        }
        assertEquals(List.of(), wrong);
        long yes = answers.values().stream().filter(b -> b).count();
        assertTrue(yes >= 3 && answers.size() - yes >= 3, () -> "answers: " + answers);
    }

    // ------------------------------------------------------------------ arm 2: CC-2 (oracles)


    /**
     * Hand copy of the start HEAD's {@code BuiltinFunctions.foldValue(TypedValue, boolean)}
     * ({@code cumba-corej} {@code 3ac8d571}, {@code spi/BuiltinFunctions.java:1602-1614}).
     */
    private static Object startHeadFoldValue(TypedValue tv, boolean toLower)
    {
        if (tv.missing() != null)
        {
            return tv.cell();
        }
        String s = tv.cell().getValueAsString();
        return toLower ? s.toLowerCase(Locale.ROOT) : s.toUpperCase(Locale.ROOT);
    }


    /**
     * Hand copy of the start HEAD's {@code len} row lambda ({@code 3ac8d571},
     * {@code spi/BuiltinFunctions.java:177-186}).
     */
    private static Object startHeadLen(TypedValue tv, @Nullable Charset charset)
    {
        if (tv.missing() != null)
        {
            return tv.cell();
        }
        String text = tv.cell().getValueAsString();
        return charset == null ? (long) text.codePointCount(0, text.length())
                : (long) text.getBytes(charset).length;
    }


    /** Hand copy of {@code ArithmeticSemantics.combineIdentities} ({@code 3ac8d571}). */
    private static @Nullable MissingValue startHeadCombine(@Nullable MissingValue left,
            @Nullable MissingValue right)
    {
        if (left == null)
        {
            return right;
        }
        if (right == null)
        {
            return left;
        }
        return left == right ? left : MissingValue.MIS;
    }


    /**
     * Hand copy of the start HEAD's {@code StudyDay.evaluate} / {@code DateDiffDays.evaluate} row
     * lambda ({@code 3ac8d571}, {@code StudyDay.java:72-81} / {@code DateDiffDays.java:72-81}) with
     * the {@code ArithmeticSemantics.combinedMissing} / {@code carrierCell} selection it calls
     * ({@code ArithmeticSemantics.java:142-147} / {@code :167-179}) and the day arithmetic of
     * {@code studyDay} / {@code daysBetween} ({@code :101-113} / {@code :101-112}).
     */
    private static Object startHeadDayKernel(TypedValue td, TypedValue tr, boolean studyDay)
    {
        MissingValue missing = startHeadCombine(td.missing(), tr.missing());
        if (missing != null)
        {
            if (td.missing() == missing)
            {
                return td.cell();
            }
            if (tr.missing() == missing)
            {
                return tr.cell();
            }
            return ScalarSemantics.computedMissing();
        }
        long date = net.cumba.corej.core.exec.IsoDatePart.epochDay(td.cell().getValueAsString());
        long ref = net.cumba.corej.core.exec.IsoDatePart.epochDay(tr.cell().getValueAsString());
        if (date == net.cumba.corej.core.exec.IsoDatePart.NOT_A_DATE
                || ref == net.cumba.corej.core.exec.IsoDatePart.NOT_A_DATE)
        {
            return ScalarSemantics.computedMissing();
        }
        long days = date - ref;
        long day = days >= 0 ? days + 1 : days;
        return studyDay ? day : days;
    }


    /** Whether {@code v}'s row reads hand the same cell instance each time (identity testable). */
    private static boolean stable(Vector v, int r)
    {
        IDataValue first = v.value(r).cell();
        IDataValue second = v.value(r).cell();
        return first == second;
    }


    /**
     * The CC-2 row category of an input carrier: {@code "missing"}, {@code "present empty"} (a
     * present {@code ""}, D34 #1: folded and measured, never handed through as a missing — pack
     * review lane 1 L1) or {@code "present"}.
     */
    private static String presence(TypedValue in)
    {
        if (in.missing() != null)
        {
            return "missing";
        }
        return in.cell().getValueAsString().isEmpty() ? "present empty" : "present";
    }

    /** What a CC-2 comparison saw, per category. */
    static final class Tally
    {

        final Map<String, Integer> rows = new TreeMap<>();

        final Map<String, Integer> identityChecked = new TreeMap<>();

        final List<String> disagreements = new ArrayList<>();

        void count(String category, boolean identity)
        {
            rows.merge(category, 1, Integer::sum);
            if (identity)
            {
                identityChecked.merge(category, 1, Integer::sum);
            }
        }


        /**
         * Compares one production row with the oracle's answer: a cell answer — the same object
         * where the input's cells are stable, every channel equal otherwise — or an equal present
         * payload of the same class.
         */
        void compare(String where, TypedValue out, Object oracle, boolean identity)
        {
            String problem = null;
            if (oracle instanceof IDataValue oc)
            {
                if (out.missing() != TypedValue.missingIdentityOf(oc))
                {
                    problem = "identity " + out.missing() + " vs "
                            + TypedValue.missingIdentityOf(oc);
                }
                else if (identity && out.cell() != oc)
                {
                    problem = "not the same cell object: " + fingerprint(out.cell()) + " vs "
                            + fingerprint(oc);
                }
                else if (out.cell() != oc && !fingerprint(out.cell()).equals(fingerprint(oc)))
                {
                    problem = "cell " + fingerprint(out.cell()) + " vs " + fingerprint(oc);
                }
            }
            else if (out.missing() != null)
            {
                problem = "missing " + out.missing() + " vs present " + spell(oracle);
            }
            else if (!out.present().equals(oracle) || out.present().getClass() != oracle.getClass())
            {
                problem = "present " + spell(out.present()) + " vs " + spell(oracle);
            }
            if (problem != null)
            {
                disagreements.add(where + " / " + problem);
            }
        }


        void assertClean()
        {
            assertEquals(List.of(), disagreements.subList(0, Math.min(20, disagreements.size())),
                    disagreements.size() + " disagreements");
        }
    }

    /**
     * Arm 2: {@code upper} / {@code lower} per row answer the start HEAD's {@code foldValue} — a
     * missing row the very input cell (D85c), a present row the equal folded text.
     */
    @Test
    void arm2CaseFoldsAnswerTheStartHeadFold()
    {
        Tally t = new Tally();
        for (Operand op : scalarOperands())
        {
            for (boolean toLower : new boolean[]
            {
                    false, true
            })
            {
                Vector x = op.make().get();
                Vector folded = (Vector) (toLower ? LOWER : UPPER).apply(EvalRun.ofRowCount(ROWS),
                        List.of(x));
                for (int r = 0; r < ROWS; r++)
                {
                    TypedValue out = folded.value(r);
                    TypedValue in = x.value(r);
                    boolean identity = in.missing() != null && stable(x, r);
                    t.count(presence(in), identity);
                    t.compare(op.name() + (toLower ? " lower" : " upper") + " / row " + r, out,
                            startHeadFoldValue(in, toLower), identity);
                }
            }
        }
        t.assertClean();
        assertTrue(t.rows.getOrDefault("missing", 0) >= 10_000, () -> "rows: " + t.rows);
        assertTrue(t.rows.getOrDefault("present", 0) >= 10_000, () -> "rows: " + t.rows);
        assertTrue(t.rows.getOrDefault("present empty", 0) >= 100, () -> "rows: " + t.rows);
        assertTrue(t.identityChecked.getOrDefault("missing", 0) >= 5_000,
                () -> "identity-checked: " + t.identityChecked);
    }


    /**
     * Arm 2: {@code len} — characters, and bytes in two charsets — per row answers the start HEAD's
     * row lambda: a missing row the very input cell, a present row the equal {@code Long}.
     */
    @Test
    void arm2LenAnswersTheStartHeadLambda()
    {
        Tally t = new Tally();
        List<Charset> charsets = new ArrayList<>();
        charsets.add(null);
        charsets.add(StandardCharsets.UTF_8);
        charsets.add(StandardCharsets.ISO_8859_1);
        for (Operand op : scalarOperands())
        {
            for (Charset charset : charsets)
            {
                Vector x = op.make().get();
                List<Vector> args = charset == null ? List.of(x)
                        : List.of(x, ConstVector.of(BuiltinFunctions.UNIT_BYTES),
                                ConstVector.of(charset.name()));
                Vector len = (Vector) LEN.apply(EvalRun.ofRowCount(ROWS), args);
                for (int r = 0; r < ROWS; r++)
                {
                    TypedValue out = len.value(r);
                    TypedValue in = x.value(r);
                    boolean identity = in.missing() != null && stable(x, r);
                    t.count(presence(in), identity);
                    t.compare(op.name() + " len " + charset + " / row " + r, out,
                            startHeadLen(in, charset), identity);
                }
            }
        }
        t.assertClean();
        assertTrue(t.rows.getOrDefault("missing", 0) >= 10_000, () -> "rows: " + t.rows);
        assertTrue(t.rows.getOrDefault("present", 0) >= 10_000, () -> "rows: " + t.rows);
        assertTrue(t.rows.getOrDefault("present empty", 0) >= 100, () -> "rows: " + t.rows);
        assertTrue(t.identityChecked.getOrDefault("missing", 0) >= 5_000,
                () -> "identity-checked: " + t.identityChecked);
    }


    private static String category(TypedValue td, TypedValue tr)
    {
        MissingValue md = td.missing();
        MissingValue mr = tr.missing();
        if (md == null && mr == null)
        {
            return "both present";
        }
        if (mr == null)
        {
            return "date-side missing";
        }
        if (md == null)
        {
            return "reference-side missing";
        }
        return md == mr ? "same identity" : "distinct identities";
    }


    /**
     * Arm 2: {@code dy} and {@code date_diff_days} over every (date, reference) operand pair per
     * row answer the start HEAD's row lambda — one missing side that very cell, two distinct
     * identities {@code MIS}, the same identity the date side's cell, else the day count or the
     * computed missing — with at least 1 000 rows in each category.
     */
    @Test
    void arm2DateKernelsAnswerTheStartHeadLambdaOverEveryOperandPair()
    {
        for (boolean studyDay : new boolean[]
        {
                true, false
        })
        {
            Tally t = new Tally();
            List<Operand> operands = scalarOperands();
            for (Operand date : operands)
            {
                for (Operand reference : operands)
                {
                    Vector d = date.make().get();
                    Vector ref = reference.make().get();
                    List<Vector> args = List.of(d, ref);
                    Vector out = studyDay ? StudyDay.evaluate(EvalRun.ofRowCount(ROWS), args)
                            : DateDiffDays.evaluate(EvalRun.ofRowCount(ROWS), args);
                    for (int r = 0; r < ROWS; r++)
                    {
                        TypedValue answer = out.value(r);
                        TypedValue td = d.value(r);
                        TypedValue tr = ref.value(r);
                        Object oracle = startHeadDayKernel(td, tr, studyDay);
                        boolean identity = oracle instanceof IDataValue oc
                                && ((oc == td.cell() && stable(d, r))
                                        || (oc == tr.cell() && stable(ref, r)));
                        t.count(category(td, tr), identity);
                        t.compare(
                                (studyDay ? "dy(" : "date_diff_days(") + date.name() + ", "
                                        + reference.name() + ") / row " + r,
                                answer, oracle, identity);
                    }
                }
            }
            t.assertClean();
            for (String category : List.of("both present", "date-side missing",
                    "reference-side missing", "same identity", "distinct identities"))
            {
                assertTrue(t.rows.getOrDefault(category, 0) >= 1_000,
                        () -> category + ": " + t.rows);
            }
            for (String category : List.of("date-side missing", "reference-side missing",
                    "same identity"))
            {
                assertTrue(t.identityChecked.getOrDefault(category, 0) >= 1_000,
                        () -> category + " identity-checked: " + t.identityChecked);
            }
        }
    }
}
