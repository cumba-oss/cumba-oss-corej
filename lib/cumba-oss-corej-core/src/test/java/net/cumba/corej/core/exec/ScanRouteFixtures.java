package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.cumba.corej.core.expr.eval.CaseFold;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.datatable.IColumnReader;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.values.DataValueSupport;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;

/**
 * The shared fixtures of the scan-operator route instruments
 * ({@code PLAN-merged-table-scan-operators} T10): the column contents, the counting column, the
 * contract-checked {@link FakeReader} (lifted from {@code ColumnEmptinessEquivalenceTest}, which
 * uses it unchanged) and the start HEAD's un-hoisted verdicts the instruments compare against
 * (ST-4: the oracle is never the code under test — the SO-2 (b) hoists go into the boxed route too,
 * so a boxed-route oracle would share every hoist defect). Byte-identical in both engine twins, so
 * each runs over its own datatable's buffers and readers.
 */
final class ScanRouteFixtures
{

    private ScanRouteFixtures()
    {
    }

    /** The representative raw cells of {@code ColumnEmptinessEquivalenceTest}. */
    static final List<Object> CELLS = Arrays.asList(null, "", "A", " ", 0L, 7L, 0.0, 1.5,
            Double.NaN, MissingValue.MIS, MissingValue.MIS__, true, List.of(), List.of("x"));

    /** Only the missing carriers: a typed column of them keeps a typed (numeric) buffer. */
    static final List<Object> MISSINGS = Arrays.asList(null, Double.NaN, MissingValue.MIS,
            MissingValue.MIS__, MissingValue.MIS_A);

    /** The special missings section 8 adds, {@code MIS_UNKNOWN} carried included. */
    static final List<Object> SPECIAL_MISSINGS = List.of(MissingValue.MIS_A, MissingValue.MIS_Z,
            MissingValue.MIS_UNKNOWN);

    /** Numeric texts (and a few that are not), each a probe of the textual and numeric arms. */
    static final List<Object> NUMERIC_TEXTS = List.of("1", "1.0", "01", "-0", "1e0", " 1", "0", "5",
            "17", "a", "B", "");

    /**
     * Doubles: a signed zero, an inexact sum, the infinities and the <b>sub-floor</b> values below
     * and at {@code DataValueSupport.EPSILON} (review H1: they render {@code "0"}).
     */
    static final List<Object> DOUBLES = List.of(-0.0, 0.1 + 0.2, Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY, 5e-14, -5e-14, 9.9e-14, 1e-13, 0.0, 1.0, 5.0, 17.0, 0.3);

    /** Longs beyond 2^53 and at the edges. */
    static final List<Object> LONGS = List.of(9_007_199_254_740_993L, Long.MIN_VALUE,
            Long.MAX_VALUE, 0L, 1L, 5L, 17L);

    static String spell(@Nullable Object cell)
    {
        return cell == null ? "null"
                : cell instanceof Double d && d.isNaN() ? "NaN"
                        : cell.getClass().getSimpleName() + "(" + cell + ")";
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


    /**
     * {@code ColumnEmptinessEquivalenceTest}'s contents per type: each representative cell alone,
     * all of them, and one-row / high- / low-cardinality spreads — each buffer {@code complete()}
     * picks for them.
     */
    static List<Object[]> baseContents(DataValueType type)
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


    /**
     * The scan operators' contents (section 8): {@link #baseContents} plus each of section 8's
     * lists alone (a pure numeric list keeps a numeric buffer), with every missing, and spread over
     * a low-cardinality column.
     */
    static List<Object[]> scanContents(DataValueType type)
    {
        List<Object[]> out = baseContents(type);
        for (List<Object> extra : List.of(SPECIAL_MISSINGS, NUMERIC_TEXTS, DOUBLES, LONGS))
        {
            out.add(extra.toArray());
            List<Object> withMissings = new ArrayList<>(extra);
            withMissings.addAll(MISSINGS);
            withMissings.addAll(SPECIAL_MISSINGS);
            out.add(withMissings.toArray());
            out.add(spread(type, 400, 3, extra));
        }
        return out;
    }


    /**
     * The expected figure of the twin this runs over, told by its {@link DataValueType} roster —
     * eight constants in the internal datatable, six in the OSS one (no {@code COMPLEX}, no
     * {@code VARIABLE}) — so a byte-identical instrument pins its population <b>exactly</b> per
     * twin (review M2: a floor with slack let the population shrink silently).
     *
     * @param internal
     *            the figure over the internal datatable
     * @param oss
     *            the figure over the OSS datatable
     * @return the running twin's figure
     */
    static int perTwin(int internal, int oss)
    {
        int types = DataValueType.values().length;
        if (types == 8)
        {
            return internal;
        }
        if (types == 6)
        {
            return oss;
        }
        throw new AssertionError(types + " DataValueType constants: neither twin's roster,"
                + " re-derive the pinned figures");
    }

    /** What a sweep's table builds came to: each (type, content, layout) built or refused. */
    static final class Builds
    {

        int total;

        int built;

        int refused;

        /**
         * Every build accounted for, and the refusals exactly the twin's: 12 of 528 internal (a
         * DOUBLE buffer refuses a String, Boolean or List cell), 41 of 396 OSS (its DOUBLE / LONG
         * buffers also refuse a raw null, the other numeric class and a LONG's NaN).
         */
        void assertAccounted()
        {
            assertEquals(total, built + refused,
                    "builds: " + built + " built + " + refused + " refused of " + total);
            assertEquals(perTwin(528, 396), total, "table builds attempted");
            assertEquals(perTwin(12, 41), refused, "contents the typed buffers refuse");
        }
    }

    /**
     * The real table of one (type, content, layout) of the sweeps, or {@code null} when — and only
     * when — the datatable names the content a typed buffer cannot store (review M2: the catch was
     * every {@code RuntimeException}, so any build defect shrank the population in silence). The
     * raw layout refuses nothing; a buffer refusal is admitted only as an
     * {@link IllegalArgumentException} thrown by a {@code net.cumba.datatable.impl.databuffer}
     * class for a DOUBLE or LONG column whose content holds a cell of another class
     * ({@link #isBufferRefusal}). Anything else is rethrown.
     *
     * @param builds
     *            the tally
     * @param type
     *            the declared type
     * @param content
     *            the cells
     * @param raw
     *            the raw (overlay) layout instead of the buffer one
     * @return the table, or {@code null} for a named refusal
     */
    static @Nullable IDataTable tableOf(Builds builds, DataValueType type, Object[] content,
            boolean raw)
    {
        builds.total++;
        RealTables b = RealTables.of("T").typed("C", type, content);
        IDataTable table;
        if (raw)
        {
            table = b.buildRaw();
        }
        else
        {
            try
            {
                table = b.build();
            }
            catch (IllegalArgumentException refusal)
            {
                if (!isBufferRefusal(type, content, refusal))
                {
                    throw refusal;
                }
                builds.refused++;
                return null;
            }
        }
        builds.built++;
        return table;
    }


    /**
     * The named refusal: a numeric buffer ({@code net.cumba.datatable.impl.databuffer}, both twins)
     * refusing a DOUBLE / LONG column whose content holds a cell that is neither a
     * {@link MissingValue} nor the type's own class — a raw {@code null}, a text, a boolean, a
     * list, the other numeric class.
     */
    static boolean isBufferRefusal(DataValueType type, Object[] content,
            IllegalArgumentException refusal)
    {
        StackTraceElement[] at = refusal.getStackTrace();
        return (type == DataValueType.DOUBLE || type == DataValueType.LONG) && at.length > 0
                && at[0].getClassName().startsWith("net.cumba.datatable.impl.databuffer.")
                && Arrays.stream(content)
                        .anyMatch(cell -> !(cell instanceof MissingValue)
                                && !(type == DataValueType.DOUBLE ? cell instanceof Double
                                        : cell instanceof Long));
    }


    /** The types an {@link IColumnReader} reads present cells of without a box. */
    static boolean hasTypedRead(DataValueType type)
    {
        return type == DataValueType.STRING || type == DataValueType.DOUBLE
                || type == DataValueType.LONG;
    }


    /** The marker a missing box carries, as {@link IColumnReader#missingValue} defines it. */
    static MissingValue readerMarker(IDataValue box)
    {
        if (box.getValue() instanceof MissingValue mv)
        {
            return mv;
        }
        double d = box.getValueAsDouble();
        return Double.isNaN(d) ? MissingValue.forNaN(d) : MissingValue.MIS_UNKNOWN;
    }


    /**
     * Whether a present box's raw value is what a typed read of {@code type} answers without
     * refusing it — a {@code String} / {@code Long}, a {@code Double} that is not NaN (a present
     * NaN no value class holds is judged from its box, as a contradicting box is).
     */
    static boolean typedReadAnswers(IDataValue box, DataValueType type)
    {
        Object raw = box.getValue();
        return switch (type)
        {
        case STRING -> raw instanceof String;
        case DOUBLE -> raw instanceof Double d && !d.isNaN();
        default -> raw instanceof Long;
        };
    }

    // -------------------------------------------------------------------------
    // The counting column
    // -------------------------------------------------------------------------

    /**
     * A <b>delegating</b> column over a real one that counts the box reads of every row — its own
     * {@link #getDataValue} and its reader's {@link IColumnReader#value} — with a reader of its own
     * that wraps the real column's (or a fake) and answers the real kind or the one given. ⚠ Never
     * a {@code CachedDataTableColumn} subclass: that class answers a {@code SLOW} reader for any
     * subclass (an exact-class check), which would make every route assertion vacuous.
     */
    static final class CountingColumn implements IDataTableColumn
    {

        private final IDataTableColumn real;

        private final int[] boxReads;

        private final CountingReader reader;

        /**
         * @param real
         *            the column read
         * @param readerOf
         *            the reader to wrap ({@code real.reader()} or a fake)
         * @param kind
         *            the kind the wrapper answers, or {@code null} for the wrapped reader's
         */
        CountingColumn(IDataTableColumn real, IColumnReader readerOf,
                IColumnReader.@Nullable Kind kind)
        {
            this.real = real;
            this.boxReads = new int[Math.toIntExact(real.getRowCount())];
            this.reader = new CountingReader(readerOf, kind != null ? kind : readerOf.kind());
        }


        /** The box reads of each row since the last {@link #reset()}. */
        int[] boxReads()
        {
            return boxReads.clone();
        }


        void reset()
        {
            Arrays.fill(boxReads, 0);
        }


        @Override
        public long getRowCount()
        {
            return real.getRowCount();
        }


        @Override
        public Object getValue(long aRow)
        {
            return real.getValue(aRow);
        }


        @Override
        public IDataValue getDataValue(long aRow)
        {
            IDataValue box = real.getDataValue(aRow);
            boxReads[Math.toIntExact(aRow)]++;
            return box;
        }


        @Override
        public IColumnReader reader()
        {
            return reader;
        }

        /** The counting wrapper: every answer the wrapped reader's, {@link #value} counted. */
        private final class CountingReader implements IColumnReader
        {

            private final IColumnReader wrapped;

            private final Kind kind;

            CountingReader(IColumnReader wrapped, Kind kind)
            {
                this.wrapped = wrapped;
                this.kind = kind;
            }


            @Override
            public DataValueType type()
            {
                return wrapped.type();
            }


            @Override
            public boolean isMissing(long aRow)
            {
                return wrapped.isMissing(aRow);
            }


            @Override
            public MissingValue missingValue(long aRow)
            {
                return wrapped.missingValue(aRow);
            }


            @Override
            public double doubleValue(long aRow)
            {
                return wrapped.doubleValue(aRow);
            }


            @Override
            public long longValue(long aRow)
            {
                return wrapped.longValue(aRow);
            }


            @Override
            public String stringValue(long aRow)
            {
                return wrapped.stringValue(aRow);
            }


            @Override
            public IDataValue value(long aRow)
            {
                IDataValue box = wrapped.value(aRow);
                boxReads[Math.toIntExact(aRow)]++;
                return box;
            }


            @Override
            public Kind kind()
            {
                return kind;
            }
        }
    }


    /**
     * A contract-conforming reader over hand-made boxes ({@code ColumnReaderContract} checks it),
     * of any kind and type: the typed read of a present cell answers the box's raw value, or throws
     * where the box contradicts the reader's type. With {@code boxForbidden} its
     * {@link #value(long)} fails the test. Lifted from {@code ColumnEmptinessEquivalenceTest}
     * ({@code PLAN-merged-table-scan-operators} T10).
     */
    static final class FakeReader implements IColumnReader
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
            return readerMarker(box);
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
                throw new AssertionError("the operator boxed row " + aRow + " through the reader");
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
    static IDataTableColumn column(List<IDataValue> boxes, IColumnReader reader,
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
                    throw new AssertionError(
                            "the operator asked the column for the box of row " + aRow);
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


    /**
     * A box no real value class produces (F6, review M3): missing or invalid, yet carrying no
     * {@link MissingValue} and no NaN — the reader answers {@code MIS_UNKNOWN} for it, the engine's
     * {@code TypedValue.missingIdentityOf} {@code MIS}.
     */
    static IDataValue markerlessMissing(DataValueType type)
    {
        return new IDataValue()
        {

            @Override
            public Object getValue()
            {
                return "?";
            }


            @Override
            public DataValueType getType()
            {
                return type;
            }


            @Override
            public double getValueAsDouble()
            {
                return 0.0;
            }


            @Override
            public boolean isMissingOrInvalid()
            {
                return true;
            }


            @Override
            public String toString()
            {
                return "markerless-missing";
            }
        };
    }

    // -------------------------------------------------------------------------
    // The start HEAD's equality verdict (ST-4), hand-copied
    // -------------------------------------------------------------------------

    /**
     * A comparison target: the {@link ConstVector} the operator gets, and the test's own account of
     * it — its missing identity, its cell (a cell-backed target) or its payload (a literal) — so
     * the oracle never reads the engine's decode.
     *
     * @param name
     *            how a failure names it
     * @param vector
     *            the operand
     * @param missing
     *            its missing identity, or {@code null}
     * @param cell
     *            its cell, for a cell-backed target
     * @param payload
     *            its payload, for a literal
     */
    record Target(String name, ConstVector vector, @Nullable MissingValue missing,
            @Nullable IDataValue cell, @Nullable Object payload)
    {

        /** A literal target ({@code ConstVector.of}). */
        static Target literal(Object payload)
        {
            return new Target("literal " + spell(payload), ConstVector.of(payload), null, null,
                    payload);
        }


        /** A cell-backed target ({@code ConstVector.ofCell}), missing or present. */
        static Target cell(DataValueType type, IDataValue cell)
        {
            return new Target("cell " + type + " " + cell, ConstVector.ofCell(type, cell),
                    headMissingIdentityOf(cell), cell, null);
        }
    }

    /** {@code TypedValue.missingIdentityOf} at the start HEAD ({@code d2a53d2d}). */
    static @Nullable MissingValue headMissingIdentityOf(IDataValue cell)
    {
        if (cell.getValue() instanceof MissingValue m)
        {
            return m;
        }
        if (cell.isMissingOrInvalid())
        {
            double d = cell.getValueAsDouble();
            return Double.isNaN(d) ? MissingValue.forNaN(d) : MissingValue.MIS;
        }
        return null;
    }


    /** {@code Primitives.equalsWithMissing} at the start HEAD (D34 #5 / #5-1). */
    static boolean headEqualsWithMissing(@Nullable MissingValue lhs, @Nullable MissingValue rhs)
    {
        if (lhs != null && rhs != null)
        {
            return lhs.getValue() == rhs.getValue();
        }
        return false;
    }


    private static boolean headIsNumberPayload(Target t)
    {
        return t.missing() == null && t.cell() == null && t.payload() instanceof Number;
    }


    private static @Nullable Double headParseOrNull(String text)
    {
        try
        {
            return Double.parseDouble(text);
        }
        catch (NumberFormatException _)
        {
            return null;
        }
    }


    /** {@code Primitives.targetAsDouble} at the start HEAD, over the test's account. */
    static @Nullable Double headTargetAsDouble(Target t)
    {
        if (t.missing() != null)
        {
            return null;
        }
        IDataValue cell = t.cell();
        if (cell != null)
        {
            double d = cell.getValueAsDouble();
            if (!Double.isNaN(d))
            {
                return d;
            }
            return headParseOrNull(cell.getValueAsString());
        }
        Object payload = java.util.Objects.requireNonNull(t.payload());
        if (payload instanceof Number n)
        {
            return n.doubleValue();
        }
        return headParseOrNull(payload.toString());
    }


    /** {@code Primitives.targetString} at the start HEAD, over the test's account. */
    static String headTargetString(Target t)
    {
        if (t.missing() != null)
        {
            return "";
        }
        IDataValue cell = t.cell();
        if (cell != null)
        {
            return cell.getValueAsString();
        }
        Object payload = java.util.Objects.requireNonNull(t.payload());
        if (payload instanceof Number n)
        {
            // ExprCompiler.canonicalNumberText
            if (n instanceof Long || n instanceof Integer || n instanceof Short
                    || n instanceof Byte)
            {
                return Long.toString(n.longValue());
            }
            if (n instanceof java.math.BigInteger)
            {
                return n.toString();
            }
            return DataValueSupport.toPlainNumberText(n.doubleValue());
        }
        return payload.toString();
    }


    /**
     * The start HEAD's per-row verdict of {@code Primitives.equality} — a hand copy of
     * {@code equalsTypedAware} with its per-row target decode, the lambda's
     * {@code ScalarSemantics.isMissing} included (ST-4; diffed against {@code d2a53d2d} in the
     * review).
     */
    static boolean headEquals(IDataValue dv, Target t, boolean caseInsensitive,
            boolean typeInsensitive, boolean forceNumeric)
    {
        boolean dvMissing = DataValueSupport.isEmptyOrMissing(dv);
        MissingValue dvIdentity = headMissingIdentityOf(dv);
        MissingValue targetIdentity = t.missing();
        if (dvIdentity != null || targetIdentity != null)
        {
            return headEqualsWithMissing(dvIdentity, targetIdentity);
        }
        if (!caseInsensitive && !typeInsensitive && !dvMissing
                && (forceNumeric || dv.getType() == DataValueType.LONG
                        || dv.getType() == DataValueType.DOUBLE || headIsNumberPayload(t)))
        {
            double lhsD = dv.getValueAsDouble();
            Double rhsD = headTargetAsDouble(t);
            if (!Double.isNaN(lhsD) && rhsD != null)
            {
                return ScalarSemantics.numericEquals(lhsD, rhsD);
            }
        }
        String a = dvMissing ? "" : dv.getValueAsString();
        String b = headTargetString(t);
        return caseInsensitive ? CaseFold.equalsFolded(a, b, true) : a.equals(b);
    }


    /**
     * T1's design, written out independently of the engine: whether an
     * {@link net.cumba.corej.core.expr.eval.Primitives#equality} call against {@code t} reads a
     * reader of this kind and type without a box (ST-3, decided once per call). A DOUBLE / LONG
     * reader is read in plain mode (neither case- nor type-insensitive) whether or not the target
     * has a double (review L2: without one, every present row is unequal — a number's rendering
     * parses, the target's text does not); a case- or type-insensitive call over it stays boxed.
     */
    static boolean equalityReadsTyped(IColumnReader.Kind kind, DataValueType type, Target t,
            boolean caseInsensitive, boolean typeInsensitive, boolean forceNumeric)
    {
        if (kind != IColumnReader.Kind.DIRECT || !hasTypedRead(type))
        {
            return false;
        }
        if (t.missing() != null)
        {
            return true;
        }
        boolean numericMode = !caseInsensitive && !typeInsensitive;
        if (type == DataValueType.STRING)
        {
            return !(numericMode && (forceNumeric || headIsNumberPayload(t)));
        }
        return numericMode;
    }


    /**
     * T1's per-row route on a typed call: the box reads the design spends on a row — one for a
     * present box the typed read does not answer (a contradiction, a present NaN), one for a
     * missing box the reader marks {@code MIS_UNKNOWN} when the target is missing (the identity is
     * needed, F6), else none.
     */
    static int equalityTypedBoxReads(IDataValue box, DataValueType type, Target t)
    {
        if (box.isMissingOrInvalid())
        {
            return t.missing() != null && readerMarker(box) == MissingValue.MIS_UNKNOWN ? 1 : 0;
        }
        return typedReadAnswers(box, type) ? 0 : 1;
    }

    // -------------------------------------------------------------------------
    // Membership (T3): the oracle is the public isMember(IDataValue, MemberSet), byte-unchanged
    // -------------------------------------------------------------------------


    /**
     * T3's design, written out independently of the engine: a membership call reads a reader of
     * this kind and type without a box when it is {@code DIRECT} with a typed read (no mode).
     */
    static boolean membershipReadsTyped(IColumnReader.Kind kind, DataValueType type)
    {
        return kind == IColumnReader.Kind.DIRECT && hasTypedRead(type);
    }


    /**
     * T3's per-row route on a typed call: one box read for a present box the typed read does not
     * answer, one for a missing box the reader marks {@code MIS_UNKNOWN} when the set holds a
     * missing member (the identity is needed, F6), else none.
     */
    static int membershipTypedBoxReads(IDataValue box, DataValueType type, boolean setHoldsMissing)
    {
        if (box.isMissingOrInvalid())
        {
            return setHoldsMissing && readerMarker(box) == MissingValue.MIS_UNKNOWN ? 1 : 0;
        }
        return typedReadAnswers(box, type) ? 0 : 1;
    }

    // -------------------------------------------------------------------------
    // regexFind (T4): the oracle is a fresh Matcher per row, D13 written out
    // -------------------------------------------------------------------------


    /**
     * The start HEAD's per-row verdict of {@code Primitives.regexFind}, written out here (ST-4): a
     * cell with a missing identity matches no pattern ({@code /^$/} included, D13), any other cell
     * is searched in its text ({@code ""} for an empty one) by a <b>fresh</b> {@code Matcher}.
     */
    static boolean headRegexFires(IDataValue dv, java.util.regex.Pattern pattern, boolean negate)
    {
        if (headMissingIdentityOf(dv) != null)
        {
            return negate;
        }
        String s = DataValueSupport.isEmptyOrMissing(dv) ? "" : dv.getValueAsString();
        return negate != pattern.matcher(s).find();
    }


    /**
     * T4's design, written out independently of the engine: a {@code regexFind} call reads a
     * {@code DIRECT} reader with a typed read; on such a call a missing row reads no box, a present
     * STRING row whose typed read answers reads none, every other present row reads its box.
     */
    static int regexTypedBoxReads(IDataValue box, DataValueType type)
    {
        if (box.isMissingOrInvalid())
        {
            return 0;
        }
        return type == DataValueType.STRING && typedReadAnswers(box, type) ? 0 : 1;
    }
}
