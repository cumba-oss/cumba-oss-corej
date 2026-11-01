package net.cumba.corej.core.expr.eval;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.IntUnaryOperator;
import net.cumba.datatable.INumericBuffer;
import net.cumba.datatable.help.CDT;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * A lazily-materialised {@link Vector} for value functions such as {@code lower(X)}, {@code len(X)}
 * or {@code date(X)}. Each row's value is produced on first access and memoised for the rest of the
 * evaluation, so a sub-expression referenced twice is computed once (within-evaluation common
 * sub-expression reuse — decision #8). The cache is per-instance and therefore scoped to one
 * evaluation / chunk; a fresh {@code ComputedVector} is built per evaluation.
 *
 * <p>
 * Not thread-safe: a single {@code ComputedVector} must not be shared across the rule threads. The
 * native evaluator builds them inside the per-evaluation run state, never caching them across runs
 * — except in the two <b>store forms</b> the cross-rule per-dataset cache keeps
 * ({@link #storeForm}, {@code PLAN-corej-memory-footprint} §2.4, sink C), which are immutable:
 * </p>
 * <ul>
 * <li><b>frozen</b> — the distinct carriers once ({@code levels}, a string payload canonicalised
 * through {@link CDT#intern}) plus one bit-packed code per row ({@link INumericBuffer#forRange}); a
 * row read allocates nothing;</li>
 * <li><b>materialised</b> (the high-cardinality fallback) — every row's carrier, a string payload
 * canonicalised the same way.</li>
 * </ul>
 * <p>
 * Both drop all three producers and replace the blankness supplier by the one answer it gave at
 * store time, so a stored vector pins none of the vectors it was computed from (MO2: the soft
 * reference of the cache entry is then the only thing keeping it).
 * </p>
 */
public final class ComputedVector implements Vector
{

    /**
     * The largest dictionary a frozen form keeps: beyond it (or beyond half the rows, the datatable
     * implementation's own factor-buffer threshold) the dictionary would not pay for itself and the
     * vector is stored materialised (§1.3 item 4).
     */
    static final int MAX_LEVELS = 500_000;

    private final DataValueType declaredType;

    private final Producer producer;

    /**
     * The row function of an <b>untyped</b> computed vector — a row's present value
     * ({@link String}, {@link Number}, {@link Boolean}, a list) or a cell ({@link IDataValue}: a
     * computed missing, an input's own cell, a column's cell).
     *
     * <p>
     * ⭐ NF §1 ({@code PLAN-feature-null-free-value-channel-target} E4): its return is
     * <b>non-null</b>, and NullAway (ERROR under {@code -Werror}, JSpecify mode) enforces it on
     * every producer lambda in the main sources — which it could not while this was the JDK's
     * generic {@code IntFunction<Object>}, whose lambda returns NullAway does not check. A producer
     * with no value hands back {@code ScalarSemantics.computedMissing()}; one that must carry an
     * input's identity hands back that input's cell. A {@code null} that still arrives (a producer
     * outside NullAway's reach) is refused at the row read, naming the producer — never folded to a
     * missing.
     * </p>
     */
    @FunctionalInterface
    public interface Producer
    {

        /**
         * The value of a 0-based row.
         *
         * @param row
         *            the row
         * @return its value or cell; never {@code null}
         */
        Object apply(int row);
    }


    /**
     * The TYPED producer ({@link #typed}, {@link #typedOfKind}, {@link #ofColumnName}'s shape): one
     * row's cell, which keeps its own type and its missing identity. A dedicated interface — not
     * the JDK's {@code IntFunction<IDataValue>}, whose lambda returns NullAway does not check — so
     * a {@code row -> null} producer is a compile error in the main sources (null-free terminal
     * review M2, as E4 did for {@link Producer}); a {@code null} from a producer outside NullAway's
     * reach is refused at the row read, naming the producer.
     */
    @FunctionalInterface
    public interface CellProducer
    {

        /**
         * The cell of a 0-based row.
         *
         * @param row
         *            the row
         * @return its cell; never {@code null} — a missing value is a cell
         */
        IDataValue apply(int row);
    }


    /**
     * The CARRIER producer ({@link #remapped}, {@link #carried}): one row's carrier, handed through
     * with every channel kept. Dedicated for the same reason as {@link CellProducer}.
     */
    @FunctionalInterface
    public interface CarrierProducer
    {

        /**
         * The carrier of a 0-based row.
         *
         * @param row
         *            the row
         * @return its carrier; never {@code null}
         */
        TypedValue apply(int row);
    }

    /**
     * Optional typed producer ({@code null} for an ordinary computed vector). When present the row
     * is produced as an {@link IDataValue} that keeps its own type, and the carrier's resolved
     * channel is derived from it as text rather than the other way round.
     *
     * <p>
     * Step B of {@code PLAN-joined-column-typing}. A dotted joined reference used to publish
     * {@code STRING} and resolve through the join lookup's text form (the since-removed
     * {@code JoinLookup.lookup}), which routed a numeric value through {@code getAsDoubleCleaned}'s
     * noise folding; it reads the typed cell of {@code JoinLookup.lookupValue} now.
     * </p>
     */
    private final @Nullable CellProducer typedProducer;

    /**
     * Optional carrier producer ({@code null} for every vector but a {@link #remapped} one): hands
     * another vector's carrier through unchanged, every channel kept.
     */
    private final @Nullable CarrierProducer carrierProducer;

    /** J7: the authored name this vector stands for, when it is a gated column reference. */
    private final @Nullable String gatedName;

    /**
     * B5 S12 (T14): whether the authored column this vector stands for is blank in every row —
     * {@code null} for a computed value (never exempt, {@link Vector#isBlank()}'s default); the
     * joined vector's supplier asks the SOURCE column, a remapped vector's its inner vector.
     */
    private final @Nullable BooleanSupplier blank;

    /**
     * TN-2/TN-3 of {@code PLAN-corej-typed-number-carriers}: the kind every present row has
     * ({@link Vector#definiteKind()}), {@code null} when the producer states none. F8: final and
     * constructor-set, like {@link #gatedName} — it decides whether the vector is checked at all.
     */
    private final ColumnTypeGate.@Nullable Kind definiteKind;

    /** The number of rows the vector spans. */
    private final int rowCount;

    /** Whether this is a store form ({@link #storeForm}): frozen or materialised, producer-free. */
    private final boolean stored;

    /**
     * Per-row memo of the produced carrier — one producer call per row, however many channels of
     * the {@link TypedValue} are read (F9: produce ONCE, derive every view from the result).
     * Allocated on the first {@link #value} (§2.4 item 1: a vector consumed only by
     * {@link #storeForm} never builds it); complete in the materialised store form; unused in the
     * frozen form.
     */
    private @Nullable TypedValue @Nullable [] rowCache;

    /** The frozen form's distinct carriers, {@code null} otherwise. */
    private final TypedValue @Nullable [] levels;

    /** The frozen form's per-row index into {@link #levels}, {@code null} otherwise. */
    private final @Nullable INumericBuffer codes;

    /**
     * @param rowCount
     *            the number of rows the vector spans
     * @param declaredType
     *            the statically-declared result type (for operand-homogeneity checks)
     * @param producer
     *            computes the value for a given 0-based row index. A row that returns an
     *            {@link IDataValue} is carried as {@link TypedValue#typedCell} — the cell's own
     *            missing identity survives ({@code .A} stays {@code .A}, D85c/D86a), which is how a
     *            string producer hands a missing input's cell through (register D36,
     *            {@code PLAN-case-fold-missing-d36}); every other payload ({@link String},
     *            {@link Number}, {@link Boolean}, a list) goes through
     *            {@link TypedValue#resolved(DataValueType, Object)} unchanged.
     *            <p>
     *            ⭐ <b>A row value is a real value or a
     *            {@link net.cumba.datatable.values.MissingValue}, never {@code null} — enforced</b>
     *            (NF §1, {@code PLAN-feature-null-free-value-channel-target} E4): the producer is a
     *            {@link Producer}, whose non-null return NullAway checks on every lambda in the
     *            main sources (it could not while this was the JDK's {@code IntFunction<Object>});
     *            a {@code null} from a producer outside its reach is refused at the row read,
     *            naming the producer, where it used to be folded to {@code MissingValue.MIS}. A
     *            producer with no result hands back
     *            {@link net.cumba.corej.core.exec.ScalarSemantics#computedMissing()} — an
     *            {@code IDataValue}, so it takes the typed-cell branch above — or, to carry an
     *            input's identity, that input's own {@code TypedValue.cell()}.
     *            </p>
     */
    public ComputedVector(int rowCount, DataValueType declaredType, Producer producer)
    {
        this(rowCount, declaredType, producer, null, null, null, null, null);
    }


    private ComputedVector(int rowCount, DataValueType declaredType, Producer producer,
            @Nullable CellProducer typedProducer, @Nullable String gatedName,
            @Nullable CarrierProducer carrierProducer, @Nullable BooleanSupplier blank,
            ColumnTypeGate.@Nullable Kind definiteKind)
    {
        this.declaredType = declaredType;
        this.producer = producer;
        this.typedProducer = typedProducer;
        this.carrierProducer = carrierProducer;
        // F8: final and constructor-set. This field decides whether the vector is gated at all, so
        // an unsafely-published instance reading null would silently exit the column-type gate.
        this.gatedName = gatedName;
        this.blank = blank;
        this.definiteKind = definiteKind;
        this.rowCount = rowCount;
        this.stored = false;
        this.rowCache = null;
        this.levels = null;
        this.codes = null;
    }


    /** A store form: frozen ({@code aCodes != null}) or materialised ({@code aRows} complete). */
    private ComputedVector(int aRowCount, DataValueType aDeclaredType, @Nullable String aGatedName,
            ColumnTypeGate.@Nullable Kind aDefiniteKind, boolean aBlank,
            TypedValue @Nullable [] aLevels, @Nullable INumericBuffer aCodes,
            @Nullable TypedValue @Nullable [] aRows)
    {
        this.declaredType = aDeclaredType;
        // a static method reference captures nothing: a store form pins no vector it came from
        this.producer = ComputedVector::neverProduces;
        this.typedProducer = null;
        this.carrierProducer = null;
        this.gatedName = aGatedName;
        this.definiteKind = aDefiniteKind;
        this.blank = aBlank ? ComputedVector::blankAtStoreTime : null;
        this.rowCount = aRowCount;
        this.stored = true;
        this.rowCache = aRows;
        this.levels = aLevels;
        this.codes = aCodes;
    }


    /**
     * A vector whose rows are produced as <b>typed</b> {@link IDataValue}s.
     *
     * <p>
     * ⭐ The carrier's resolved channel derives from the produced cell's {@code getValueAsString()},
     * so every textual consumer — membership needles, {@code str()} surfaces, report text — sees
     * exactly the text the untyped vector produced. Only the cell channel (and the typed reads the
     * comparison primitives take from it since phase 3d) exposes the type
     * ({@link TypedValue#typedCell}). That containment is deliberate: roughly thirty call sites
     * consume the resolved channel and the textual ones fold via {@code toString()}, which quotes
     * on {@code DataValueString}. ({@code DataValues.of}'s {@code toString()} is its text since
     * {@code PLAN-dynamic-column-functions} §2.7 — a {@code colref(<list>)} member must key a
     * member set by its text; census of review round 1, lane C F8: no other consumer met a
     * {@code DataValues.of} instance through {@code toString()}.)
     * </p>
     *
     * @param rowCount
     *            the number of rows the vector spans
     * @param declaredType
     *            the joined column's declared type
     * @param typedProducer
     *            computes the row's typed value. ⭐ <b>Never {@code null}</b> — and, unlike the
     *            untyped constructor above, that is <b>enforced</b>: the {@code @Nullable} is gone
     *            from this type argument, so NullAway (ERROR, JSpecify mode, main sources) rejects
     *            a {@code null}-returning producer at compile time. A producer with no result hands
     *            back {@link net.cumba.corej.core.exec.ScalarSemantics#computedMissing()}; one
     *            carrying a specific missing identity hands the identity-bearing cell through; an
     *            absent column hands back its type-derived constant
     * @return the typed vector
     */
    public static ComputedVector typed(int rowCount, DataValueType declaredType,
            CellProducer typedProducer)
    {
        return typedInternal(rowCount, declaredType, typedProducer, null, null);
    }


    /**
     * {@link #typed(int, DataValueType, CellProducer)} with a <b>gated name</b> (J7), so the
     * column-type gate can check this vector and name it in a mismatch message.
     *
     * @param rowCount
     *            the number of rows the vector spans
     * @param declaredType
     *            the joined column's declared type
     * @param typedProducer
     *            computes the row's typed value; never {@code null} (see
     *            {@link #typed(int, DataValueType, CellProducer)})
     * @param gatedName
     *            the authored name, or {@code null} to stay outside the gate
     * @return the typed vector
     */
    public static ComputedVector typed(int rowCount, DataValueType declaredType,
            CellProducer typedProducer, @Nullable String gatedName)
    {
        return typedInternal(rowCount, declaredType, typedProducer, gatedName, null);
    }


    /**
     * {@link #typed(int, DataValueType, CellProducer, String)} with the gated column's
     * <b>blankness</b> (B5 S12 / T14): {@code blank} answers whether the authored column holds no
     * value in any row, asked by the column-type gate only at its throw point — for a joined column
     * it is {@code JoinLookup.sourceColumnIsBlank}, the SOURCE column's content (never the merged
     * cells, D72a-1).
     *
     * @param rowCount
     *            the number of rows the vector spans
     * @param declaredType
     *            the joined column's declared type
     * @param typedProducer
     *            computes the row's typed value; never {@code null}
     * @param gatedName
     *            the authored name, or {@code null} to stay outside the gate
     * @param blank
     *            whether the authored column is blank in every row
     * @return the typed vector
     */
    public static ComputedVector typed(int rowCount, DataValueType declaredType,
            CellProducer typedProducer, @Nullable String gatedName, BooleanSupplier blank)
    {
        return typedInternal(rowCount, declaredType, typedProducer, gatedName, blank);
    }


    /**
     * A vector producing its rows' <b>carriers</b> directly: the producer answers the
     * {@link TypedValue} of a row, every channel its own — a row handed through from another vector
     * unchanged, or a list payload built per row — memoised as every row of this class is. The
     * element-wise lift ({@link ElementwiseLift}) regroups a kernel's results with it: a scalar row
     * is the kernel's carrier itself, a list row a {@link TypedValue#resolved} list.
     *
     * @param rowCount
     *            the number of rows the vector spans
     * @param declaredType
     *            the statically-declared result type
     * @param carrierProducer
     *            computes the carrier of a 0-based row
     * @return the vector
     */
    static ComputedVector carried(int rowCount, DataValueType declaredType,
            CarrierProducer carrierProducer)
    {
        return new ComputedVector(rowCount, declaredType, _ ->
        {
            throw new IllegalStateException(
                    "a carried ComputedVector must produce through its carrier producer");
        }, null, null, carrierProducer, null, null);
    }


    /**
     * A vector whose row {@code row} is {@code inner}'s row {@code rowMap(row)}, the carrier handed
     * through as it is — the real-row hand-back of an aggregate evaluated once per primary record
     * ({@code PLAN-merged-evaluation-table} W3e, OD-6): every merged row of a record reads that
     * record's answer. The gated name, the blankness and the declared type are {@code inner}'s.
     *
     * @param inner
     *            the per-record vector
     * @param rowCount
     *            the number of rows the vector spans
     * @param rowMap
     *            merged row → the row of {@code inner} that answers for it
     * @return the mapped vector
     */
    static ComputedVector remapped(Vector inner, int rowCount, IntUnaryOperator rowMap)
    {
        return new ComputedVector(rowCount, inner.declaredType(), _ ->
        {
            throw new IllegalStateException(
                    "a remapped ComputedVector must produce through its carrier producer");
        }, null, inner.gatedName(), row -> inner.value(rowMap.applyAsInt(row)), inner::isBlank,
                inner.definiteKind());
    }


    private static ComputedVector typedInternal(int rowCount, DataValueType declaredType,
            CellProducer typedProducer, @Nullable String gatedName, @Nullable BooleanSupplier blank)
    {
        return typedInternal(rowCount, declaredType, typedProducer, gatedName, blank, null);
    }


    private static ComputedVector typedInternal(int rowCount, DataValueType declaredType,
            CellProducer typedProducer, @Nullable String gatedName, @Nullable BooleanSupplier blank,
            ColumnTypeGate.@Nullable Kind definiteKind)
    {
        // ⚑ The untyped producer is never invoked for a typed vector (value() branches on
        // typedProducer), so it is a guard rather than a code path: if the branching is ever
        // removed, this throws loudly instead of silently producing a second, divergent value.
        return new ComputedVector(rowCount, declaredType, _ ->
        {
            throw new IllegalStateException(
                    "a typed ComputedVector must produce through its typed producer");
        }, typedProducer, gatedName, null, blank, definiteKind);
    }


    /**
     * {@link #typed(int, DataValueType, CellProducer)} with a <b>definite kind</b>
     * ({@link Vector#definiteKind()}, {@code PLAN-corej-typed-number-carriers} TN-2): a selector
     * that hands back a cell of a column whose kind is known for the evaluation — a grouped
     * {@code max} / {@code read_value} over its target column.
     *
     * @param rowCount
     *            the number of rows the vector spans
     * @param declaredType
     *            the produced cells' declared type
     * @param definiteKind
     *            the kind every present row has, or {@code null} for none
     * @param typedProducer
     *            computes the row's typed value; never {@code null}
     * @return the typed vector
     */
    public static ComputedVector typedOfKind(int rowCount, DataValueType declaredType,
            ColumnTypeGate.@Nullable Kind definiteKind, CellProducer typedProducer)
    {
        return typedInternal(rowCount, declaredType, typedProducer, null, null, definiteKind);
    }


    /**
     * {@link #typedOfKind(int, DataValueType, ColumnTypeGate.Kind, CellProducer)} with the
     * selector's <b>blankness</b> ({@code ECT-Q5} ⓐ, typed-number terminal review M2):
     * {@code blank} answers whether the vector holds no value in any row — the target column of a
     * grouped {@code max} / {@code read_value} is blank, every {@code row_max} candidate column is,
     * both operands of {@code earliest_date} are — so a comparison of the selector with a number is
     * exempt exactly where the same comparison of the column is. Asked by the column-type gate only
     * at its throw point.
     *
     * @param rowCount
     *            the number of rows the vector spans
     * @param declaredType
     *            the produced cells' declared type
     * @param definiteKind
     *            the kind every present row has, or {@code null} for none
     * @param blank
     *            whether the vector is blank in every row
     * @param typedProducer
     *            computes the row's typed value; never {@code null}
     * @return the typed vector
     */
    public static ComputedVector typedOfKind(int rowCount, DataValueType declaredType,
            ColumnTypeGate.@Nullable Kind definiteKind, BooleanSupplier blank,
            CellProducer typedProducer)
    {
        return typedInternal(rowCount, declaredType, typedProducer, null, blank, definiteKind);
    }


    /**
     * The untyped-producer vector ({@link #ComputedVector(int, DataValueType, Producer)}) with a
     * <b>definite kind</b> and a <b>blankness</b> ({@code PLAN-corej-typed-number-carriers}
     * TN-2/T4b): a selector that hands back its selected operand's own cell ({@code coalesce}), or
     * a literal-name {@code colref("X")} that reads one column for the whole evaluation.
     *
     * @param rowCount
     *            the number of rows the vector spans
     * @param declaredType
     *            the statically-declared result type
     * @param definiteKind
     *            the kind every present row has, or {@code null} for none
     * @param blank
     *            whether every row is blank ({@code ECT-Q5} ⓐ, asked by the column-type gate only
     *            at its throw point), or {@code null} for never blank
     * @param producer
     *            computes the value of a 0-based row, as the untyped constructor's producer
     * @return the vector
     */
    public static ComputedVector ofKind(int rowCount, DataValueType declaredType,
            ColumnTypeGate.@Nullable Kind definiteKind, @Nullable BooleanSupplier blank,
            Producer producer)
    {
        return new ComputedVector(rowCount, declaredType, producer, null, null, null, blank,
                definiteKind);
    }


    /**
     * {@link #ofKind} for a vector that stands for an <b>authored column name</b> — a
     * {@code colref} over a literal name (typed-number terminal review LOW-3): the gated name makes
     * the column-type gate judge it exactly as the bare name
     * ({@link ColumnTypeGate#requireAgreedEquality}, {@code requireNumericRead},
     * {@code requireCharacterRead}), blankness included.
     *
     * @param rowCount
     *            the number of rows the vector spans
     * @param declaredType
     *            the named column's declared type
     * @param definiteKind
     *            the column's kind, or {@code null}
     * @param gatedName
     *            the authored column name
     * @param blank
     *            whether the named column is blank in every row
     * @param producer
     *            computes the row's value (the named column's cell)
     * @return the vector
     */
    public static ComputedVector ofColumnName(int rowCount, DataValueType declaredType,
            ColumnTypeGate.@Nullable Kind definiteKind, String gatedName, BooleanSupplier blank,
            Producer producer)
    {
        return new ComputedVector(rowCount, declaredType, producer, null, gatedName, null, blank,
                definiteKind);
    }


    @Override
    public TypedValue value(int row)
    {
        INumericBuffer frozen = codes;
        if (frozen != null)
        {
            // an explicit bounds check: the codes buffer may hold spare capacity past the last row
            Objects.checkIndex(row, rowCount);
            return Objects.requireNonNull(levels)[(int) frozen.getValueAsLong(row)];
        }
        @Nullable
        TypedValue[] cache = rowCache;
        if (cache == null)
        {
            cache = new TypedValue[rowCount];
            rowCache = cache;
        }
        TypedValue tv = cache[row];
        if (tv == null)
        {
            tv = produce(row);
            cache[row] = tv;
        }
        return tv;
    }


    /** The row's carrier: the memo's when present, else produced — never memoised here. */
    private TypedValue peek(int row)
    {
        @Nullable
        TypedValue[] cache = rowCache;
        TypedValue tv = cache != null ? cache[row] : null;
        return tv != null ? tv : produce(row);
    }


    /** One production, un-memoised (§2.4: compaction reads every row once, building no memo). */
    private TypedValue produce(int row)
    {
        if (carrierProducer != null)
        {
            return requireRow(carrierProducer, carrierProducer.apply(row), row);
        }
        return typedProducer != null
                ? TypedValue.typedCell(declaredType,
                        requireRow(typedProducer, typedProducer.apply(row), row))
                : carrier(declaredType, requireRowValue(producer, producer.apply(row), row));
    }


    /**
     * The typed and carrier producers' backstop (null-free terminal review M2): as
     * {@link #requireRowValue}, a {@code null} from a producer outside NullAway's reach is an
     * engine defect, raised here naming the producer.
     */
    private <T> T requireRow(Object aProducer, @Nullable T value, int row)
    {
        if (value == null)
        {
            throw new IllegalStateException("the computed value producer "
                    + producerClassName(aProducer) + " answered null at row " + row + " (declared "
                    + declaredType + ") — a value channel never carries null (NF §1): a producer"
                    + " hands back a cell or ScalarSemantics.computedMissing()");
        }
        return value;
    }


    /**
     * E4's backstop (NV5 (3)): a row value is never {@code null} — NullAway enforces the
     * {@link Producer} contract on the main sources; a producer outside its reach (a test fixture,
     * a method reference into unannotated code) that still answers {@code null} is an engine defect
     * and raises it here, naming the producer, instead of being folded to a missing as it was
     * ({@code ScalarSemantics.computedMissing()} warns: a throw is the backstop, never the answer).
     */
    private Object requireRowValue(Producer aProducer, @Nullable Object value, int row)
    {
        if (value == null)
        {
            throw new IllegalStateException("the computed value producer " + producerName(aProducer)
                    + " answered null at row " + row + " (declared " + declaredType
                    + ") — a value channel never carries null (NF §1): a producer hands back a"
                    + " value, a cell or ScalarSemantics.computedMissing()");
        }
        return value;
    }


    /** The producer's defining class (a lambda's enclosing class), for the backstop's message. */
    static String producerName(Producer aProducer)
    {
        return producerClassName(aProducer);
    }


    /** Any producer's defining class (a lambda's enclosing class). */
    private static String producerClassName(Object aProducer)
    {
        String name = aProducer.getClass().getName();
        int lambda = name.indexOf("$$Lambda");
        return lambda >= 0 ? name.substring(0, lambda) + " (a lambda)" : name;
    }


    /** The number of rows the vector spans. */
    public int rowCount()
    {
        return rowCount;
    }


    /** Whether this is the frozen store form (levels + codes). */
    public boolean isFrozen()
    {
        return codes != null;
    }


    /**
     * Whether this is a store form ({@link #storeForm}): frozen or materialised — immutable, with
     * no producer and no blankness supplier left.
     */
    public boolean isStored()
    {
        return stored;
    }


    /** A store form's producer: never invoked — every row is answered by its levels or its memo. */
    private static Object neverProduces(int row)
    {
        throw new IllegalStateException("a stored ComputedVector never produces (row " + row + ")");
    }


    /** A store form's blankness when the vector was blank at store time. */
    private static boolean blankAtStoreTime()
    {
        return true;
    }


    /**
     * The size estimate of this vector for the cross-rule cache's byte budget
     * ({@code SizeEstimate}, §2.3): a frozen form its codes plus its levels; any other form
     * {@code rows × 110} (the top of the measured 52–110 B per row), plus {@code 80} per row for a
     * STRING vector's interner entries (§2.4 item 8).
     *
     * @return the estimated retained bytes
     */
    public long estimatedBytes()
    {
        INumericBuffer frozen = codes;
        if (frozen != null)
        {
            return frozen.getEstimatedMemoryBytes() + Objects.requireNonNull(levels).length * 96L
                    + 64;
        }
        return materialisedBytes();
    }


    /** The per-row estimate of a vector that is not frozen ({@link #estimatedBytes}). */
    private long materialisedBytes()
    {
        return rowCount * (declaredType == DataValueType.STRING ? 190L : 110L) + 64;
    }

    /** {@code SizeEstimate.ENTRY_OVERHEAD}: what a cache entry costs beside its vector. */
    private static final long STORE_ENTRY_OVERHEAD = 64;

    /**
     * The form the cross-rule cache stores a vector in, and why ({@link #storeForm}).
     *
     * @param vector
     *            the vector to store
     * @param form
     *            {@code "compacted"}, {@code "as-is"} (a vector that is not computed), or the
     *            reason a computed vector was kept materialised
     */
    public record Stored(Vector vector, String form)
    {
    }

    /**
     * The form the cross-rule per-dataset cache stores {@code v} in
     * ({@code PLAN-corej-memory-footprint} §2.4): a {@link ComputedVector} is compacted
     * ({@link #compacted}); a {@link ListVector} is rebuilt over its compacted elements and without
     * a row memo (item 5: no shared mutable state); any other vector is stored as it is.
     *
     * @param v
     *            the computed result
     * @return the store form and how it was formed
     */
    public static Stored storeForm(Vector v)
    {
        return storeForm(v, Long.MAX_VALUE);
    }


    /**
     * {@link #storeForm(Vector)} for a cache that stores nothing estimated above {@code limit} (the
     * cache's {@code storeLimit()}, in {@code SizeEstimate} bytes — the vector's
     * {@link #estimatedBytes} plus the 64 B entry overhead): a computed vector whose MATERIALISED
     * fallback would exceed it is handed back as it is, lazy, with the form
     * {@code "uncached:<reason>"} — its materialised form would intern every row and force every
     * cell only to be returned uncached (review RB7a L2). The lazy vector is then confined to the
     * computing thread, as every uncached result is; a list with such an element is handed back as
     * it is too.
     *
     * @param v
     *            the computed result
     * @param limit
     *            the largest estimate the cache stores
     * @return the store form and how it was formed
     */
    public static Stored storeForm(Vector v, long limit)
    {
        if (v instanceof ComputedVector cv)
        {
            return cv.isStored() ? new Stored(cv, "as-is") : cv.compacted(limit);
        }
        if (v instanceof ListVector list)
        {
            List<Vector> elements = new ArrayList<>(list.size());
            String form = "list";
            for (Vector element : list.elements())
            {
                Stored stored = storeForm(element, limit);
                if (stored.form().startsWith(UNCACHED))
                {
                    return new Stored(list, "list:" + stored.form());
                }
                elements.add(stored.vector());
                if (!"compacted".equals(stored.form()) && !"as-is".equals(stored.form()))
                {
                    form = "list:" + stored.form();
                }
            }
            return new Stored(ListVector.unmemoised(list.rowCount(), elements), form);
        }
        return new Stored(v, "as-is");
    }

    /** The form prefix of a vector handed back lazy because its store form would not be stored. */
    private static final String UNCACHED = "uncached:";

    /**
     * This vector in its frozen store form, or — when a row is not internable ({@link InternKey})
     * or the dictionary would not pay off — in its materialised one (§2.4 items 2, 3, 7, 8, 9).
     * Every row is produced once (the memo's carrier when the row was already read); the rows
     * produced before a fallback is decided are taken from the levels, so none is produced twice.
     */
    Stored compacted(long limit)
    {
        int rows = rowCount;
        int cap = Math.min(MAX_LEVELS, rows / 2);
        HashMap<InternKey, Integer> dict = new HashMap<>();
        List<TypedValue> levelList = new ArrayList<>();
        int[] scratch = new int[rows];
        String reason = null;
        // the row that decided the fallback, produced once and reused (review RB7a L8)
        TypedValue trigger = null;
        int r = 0;
        for (; r < rows; r++)
        {
            TypedValue tv = peek(r);
            InternKey key = InternKey.of(tv);
            if (key == null)
            {
                reason = "fallback:not-internable";
                trigger = tv;
                break;
            }
            Integer code = dict.get(key);
            if (code == null)
            {
                if (levelList.size() + 1 > cap)
                {
                    reason = "fallback:cardinality";
                    trigger = tv;
                    break;
                }
                code = levelList.size();
                levelList.add(canonical(tv));
                dict.put(key, code);
            }
            scratch[r] = code;
        }
        boolean blankNow = isBlank();
        if (reason == null)
        {
            TypedValue[] lv = levelList.toArray(TypedValue[]::new);
            INumericBuffer c = INumericBuffer.forRange(0, Math.max(0, lv.length - 1L));
            c.setExpectedSize(rows);
            for (int i = 0; i < rows; i++)
            {
                c.addValue((long) scratch[i]);
            }
            return new Stored(new ComputedVector(rows, declaredType, gatedName, definiteKind,
                    blankNow, lv, c, null), "compacted");
        }
        if (materialisedBytes() + STORE_ENTRY_OVERHEAD > limit)
        {
            // the materialised form would not be stored: hand this vector back as it is
            return new Stored(this, UNCACHED + reason);
        }
        // the materialised fallback: producer-free too (MED-1 of the confirmation look), so an
        // outer entry never pins a cached inner one through its producer
        TypedValue[] all = new TypedValue[rows];
        for (int i = 0; i < r; i++)
        {
            all[i] = levelList.get(scratch[i]);
        }
        all[r] = canonical(Objects.requireNonNull(trigger));
        for (int i = r + 1; i < rows; i++)
        {
            all[i] = canonical(peek(i));
        }
        return new Stored(new ComputedVector(rows, declaredType, gatedName, definiteKind, blankNow,
                null, null, all), reason);
    }


    /**
     * The stored carrier of a row: a resolved {@code String} payload canonicalised through the
     * application-global interner ({@link CDT#intern}, weakly held — MO1), so a computed value
     * equal to a loaded string, or to another stored vector's level, is the same instance; any
     * other carrier as it is. The derived cell is forced, so the stored carrier is never mutated
     * after publication.
     */
    // the identity test is the point: a string that already IS the interned instance keeps its
    // carrier (no allocation); an equal copy is replaced by the interned one
    @SuppressWarnings("PMD.UseEqualsToCompareStrings")
    private static TypedValue canonical(TypedValue tv)
    {
        TypedValue out = tv;
        if (tv.sourceCell() == null && tv.resolved() instanceof String s)
        {
            String interned = CDT.intern(s);
            if (interned != null && interned != s)
            {
                out = TypedValue.resolved(tv.type(), interned);
            }
        }
        out.cell();
        return out;
    }


    /**
     * The carrier for one untyped-producer row: an {@link IDataValue} payload is a cell handed
     * through by the producer — a missing input's own cell (identity kept) or the computed
     * {@code MIS} of {@code ScalarSemantics.computedMissing()} — and is carried as a typed cell;
     * anything else is the resolved payload it always was. {@link TypedValue#resolved} would have
     * marked an {@code IDataValue} payload <em>present</em> on {@link TypedValue#missing()} while
     * {@link TypedValue#cell()} wrapped it as a missing, and the two sides of
     * {@code Primitives.equality} would have disagreed on one value.
     */
    private static TypedValue carrier(DataValueType declaredType, Object payload)
    {
        return payload instanceof IDataValue cell ? TypedValue.typedCell(declaredType, cell)
                : TypedValue.resolved(declaredType, payload);
    }


    @Override
    public DataValueType declaredType()
    {
        return declaredType;
    }


    @Override
    public @Nullable String gatedName()
    {
        return gatedName;
    }


    @Override
    public ColumnTypeGate.@Nullable Kind definiteKind()
    {
        return definiteKind;
    }


    /** {@inheritDoc} The supplier's answer, or {@code false} for a computed value. */
    @Override
    public boolean isBlank()
    {
        return blank != null && blank.getAsBoolean();
    }

}
