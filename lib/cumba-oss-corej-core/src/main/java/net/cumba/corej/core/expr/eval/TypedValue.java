package net.cumba.corej.core.expr.eval;

import java.util.Objects;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;

/**
 * The uniform typed value carrier of the native evaluator — one row's operand as
 * {@code (type, value-or-missing)} (SPEC §1.1, phase 3 of {@code PLAN-typed-expression-engine}).
 *
 * <p>
 * Before this type, {@link Vector} exposed a cell <em>positionally</em>: {@code dataValue(row)}
 * where the legacy engine read the LHS "name" column and {@code resolvedObject(row)} where it
 * resolved the RHS "value" operand — the plan's oldest named defect, <i>"positional asymmetry
 * inside the value layer"</i>. A {@code column-reference} is a <b>type</b>, not a position (SPEC
 * §1.1), so both sides of any operator now resolve to this one carrier and ask it questions.
 * </p>
 *
 * <p>
 * ⭐ <b>Nothing is destroyed on the way in (D84b).</b> The carrier keeps the cell's own
 * {@link IDataValue} — the exact number, never a text round-trip (D84) — and, when the cell is
 * missing, decodes <b>which</b> {@link MissingValue} it was ({@link #missing()}), where the old
 * {@code @Nullable Object} resolution flattened every missing to {@code null} (§4.2, D12).
 * </p>
 *
 * <p>
 * ⚠⚠ <b>D85a — the carrier boundary.</b> A numeric {@code MissingValue} travels the datatable as a
 * quiet {@code NaN} whose mantissa bits {@code [50:43]} hold the marker byte, and
 * {@link #missingIdentityOf(IDataValue)} is where that encoding is decoded into the
 * {@code MissingValue} it names. "The engine has no {@code NaN} values" (D85) means {@code NaN}
 * never denotes a numeric <em>result</em>; it remains the on-the-wire encoding below this boundary,
 * so a raw read such as {@link IDataValue#getValueAsDouble()} on a missing cell still answers the
 * payload {@code NaN} — callers above the boundary go through {@link #isMissing()} /
 * {@link #missing()} instead of testing {@code NaN}.
 * </p>
 *
 * <p>
 * <b>Phase 3d closed the D99a residue.</b> The per-position comparison derivation
 * ({@code comparisonOperand()}, with its {@code COLUMN}/{@code TYPED_CELL}/{@code RESOLVED} source
 * enum) is gone: the scalar comparison primitives ({@code Primitives.equality} /
 * {@code Primitives.comparison}) read this carrier's typed channels directly —
 * {@link #sourceCell()} for a cell-backed operand (the exact value, never a text round-trip, D84)
 * and {@link #present()} only for a resolved literal / untyped computed payload. What remains of
 * the legacy shape is {@link #present()} itself — the untyped transport the SPI surface, the
 * collection paths (SPEC §1.5 types phase 6b introduces descriptors for) and the temporal families'
 * deliberate string reads (3b: a temporal value's runtime carrier is its ISO-8601 string; the type
 * lives in the compiler's routing, D102) still consume. It retires with the typed descriptor model
 * (phases 6b/7), not before.
 * </p>
 *
 * <p>
 * Not thread-safe beyond its construction: {@link #cell()} memoises a derived wrapper for
 * non-cell-sourced values, matching the evaluation-scoped, single-threaded contract of
 * {@link ComputedVector}.
 * </p>
 */
public final class TypedValue
{

    private final DataValueType type;

    /** The verbatim cell for a cell-sourced value; {@code null} for a resolved literal/computed. */
    private final @Nullable IDataValue sourceCell;

    /**
     * The resolved payload for a literal / untyped computed value; {@code null} when missing or
     * cell-sourced.
     */
    private final @Nullable Object payload;

    /** The missing identity; non-{@code null} iff this value is missing. */
    private final @Nullable MissingValue missing;

    /** Lazily-derived {@link DataValues#of} wrapper for non-cell-sourced values. */
    private @Nullable IDataValue derivedCell;

    private TypedValue(DataValueType type, @Nullable IDataValue sourceCell,
            @Nullable Object payload, @Nullable MissingValue missing)
    {
        // NF §1 (PLAN-feature-null-free-value-channel-target E1): a carrier holds a cell or a
        // present payload — never neither, so a missing value always travels as a cell
        if (sourceCell == null && payload == null)
        {
            throw new IllegalStateException(
                    "a TypedValue carries a cell or a payload, never neither");
        }
        this.type = type;
        this.sourceCell = sourceCell;
        this.payload = payload;
        this.missing = missing;
    }


    /**
     * A resolved primary-table cell ({@link ColumnVector}).
     *
     * @param declaredType
     *            the column's declared type, from its {@code DataTableColumnMeta}
     * @param cell
     *            the cell, kept verbatim
     * @return the carrier
     */
    public static TypedValue column(DataValueType declaredType, IDataValue cell)
    {
        return new TypedValue(declaredType, cell, null, missingIdentityOf(cell));
    }


    /**
     * A typed-producer cell ({@code ComputedVector.typed} — dotted joined references,
     * {@code ${…}}-substituted operands, arithmetic results).
     *
     * @param declaredType
     *            the producer's declared type
     * @param cell
     *            the produced cell. ⭐⭐ <b>Never {@code null}</b> — see
     *            {@link net.cumba.corej.core.exec.ScalarSemantics#computedMissing()} for the rule
     *            and for which of the three non-values a producer owes. A producer with no result
     *            hands back {@code computedMissing()} ({@link MissingValue#MIS}, D36 #8); one that
     *            must <em>carry</em> a specific missing identity (D85c/D86a propagation) hands the
     *            identity-bearing cell through; an absent column hands back its type-derived
     *            constant. This parameter used to be {@code @Nullable} and this method used to mint
     *            the {@code MIS} sentinel itself, which is exactly what let eleven producers return
     *            {@code null} unnoticed — the nullability is gone so NullAway rejects the next one
     *            at compile time
     * @return the carrier
     */
    public static TypedValue typedCell(DataValueType declaredType, IDataValue cell)
    {
        return new TypedValue(declaredType, cell, null, missingIdentityOf(cell));
    }


    /**
     * A literal or untyped computed <b>present</b> value ({@link ConstVector}, plain
     * {@link ComputedVector}).
     *
     * <p>
     * ⭐ <b>NF §1 — a value is a real value or a {@code MissingValue}, never {@code null}</b>
     * ({@code PLAN-feature-null-free-value-channel-target} E1, NV5): the payload is non-null —
     * NullAway (ERROR under {@code -Werror}) rejects a nullable argument at compile time, and this
     * method rejects one at run time for a caller outside its reach. A missing value is a CELL and
     * travels through {@link #typedCell} ({@code ScalarSemantics.computedMissing()} for a computed
     * missing, the input's own cell to carry an identity); this method used to fold a {@code null}
     * payload to {@link MissingValue#MIS}, which is what let a {@code null} pass for a value. ⚠ A
     * cell is no payload either: handed in here it would be boxed as a PRESENT value
     * ({@link #present()} answers its {@code toString()}), turning a missing into a present text —
     * so an {@link IDataValue} payload is refused too (pre-go review H2). ⚠ And a
     * {@link MissingValue} is no payload: it would be a PRESENT carrier ({@link #missing()}
     * {@code null}) over a missing value — the cell of a missing value is
     * {@code DataValues.missing(m)}, or the input's own cell ({@code
     * PLAN-bugfix-datavalues-missing-contract} DM-D1).
     * </p>
     *
     * @param declaredType
     *            the statically-declared type
     * @param payload
     *            the resolved payload — a {@link String}, {@link Number}, {@link Boolean} or a
     *            list; never {@code null}, never an {@link IDataValue}, never a
     *            {@link MissingValue}
     * @return the carrier
     * @throws IllegalArgumentException
     *             for a {@code null}, a cell, a {@code MissingValue} or a {@code MissingMember}
     *             payload — an engine defect, never a data condition
     */
    public static TypedValue resolved(DataValueType declaredType, Object payload)
    {
        return new TypedValue(declaredType, null, requirePayload(payload, "TypedValue.resolved"),
                null);
    }


    /**
     * The payload contract of {@link #resolved(DataValueType, Object)}, {@code ConstVector.of} and
     * {@code DataValues.of} (NF §1, NV5): a present value — never {@code null} (a missing value is
     * a cell), never an {@link IDataValue} (a cell would be boxed as a present value), never a
     * {@link MissingValue} (it would be a present carrier, or a {@code DataValues.of} wrapper that
     * answers {@code isMissingOrInvalid()} false over a missing value — {@code
     * PLAN-bugfix-datavalues-missing-contract} DM-D1), nor its member wrapper
     * {@link Primitives.MissingMember} (it prints as the notation, so it would be the present text
     * {@code ".A"}).
     *
     * @param payload
     *            the payload
     * @param where
     *            names the entry point for the message
     * @return {@code payload}
     */
    static Object requirePayload(@Nullable Object payload, String where)
    {
        if (payload == null)
        {
            throw new IllegalArgumentException(where + " was handed null — a value channel never"
                    + " carries null (NF §1): a missing value is a cell (computedMissing(), or the"
                    + " input's own cell to keep its identity)");
        }
        if (payload instanceof IDataValue)
        {
            throw new IllegalArgumentException(
                    where + " was handed a cell (" + payload.getClass().getSimpleName()
                            + ") — a cell is carried as a cell (TypedValue.typedCell /"
                            + " ConstVector.ofCell), never boxed as a present payload");
        }
        if (payload instanceof MissingValue m)
        {
            throw new IllegalArgumentException(where + " was handed the missing value " + m.name()
                    + " — a missing value is a cell (DataValues.missing(m), or the input's own"
                    + " cell to keep its identity), never a present payload (NF §1)");
        }
        if (payload instanceof Primitives.MissingMember mm)
        {
            // RV-P61T2a NIT-1: the member wrapper of a missing (distinct / tuple components)
            // prints as the notation - boxed as a payload it would be the present STRING ".A"
            throw new IllegalArgumentException(where + " was handed the missing member "
                    + mm.marker().name() + " — a missing value is a cell (DataValues.missing(m),"
                    + " or the input's own cell to keep its identity), never a present payload"
                    + " (NF §1)");
        }
        return payload;
    }


    /**
     * ⭐ <b>D85a — the decode side of the carrier boundary</b>: which {@link MissingValue} a cell
     * carries, or {@code null} for a present value.
     *
     * <p>
     * Two encodings arrive here: a cell whose stored value <em>is</em> the {@code MissingValue}
     * object, and a numeric cell whose double is a quiet {@code NaN} with the marker byte in its
     * mantissa (bits {@code [50:43]}). A {@code NaN} decodes by {@link MissingValue#forNaN} —
     * ruling {@code BNM N1}: a bare {@code NaN} is the generic {@link MissingValue#MIS}, a payload
     * no marker encodes is {@link MissingValue#MIS_UNKNOWN} (an unexpected state, not an ordinary
     * missing), the disposition {@code GroupKeyPolicy} rules for the keying path.
     * </p>
     *
     * <p>
     * ⭐ <b>Asks the cell first</b> ({@code PLAN-bugfix-datavalues-missing-contract} B4, DM-D6): a
     * cell that answers {@code isMissingOrInvalid()} {@code false} is present, and its value is
     * never read — {@code getValue()} boxes a present double ({@code Double}) or long
     * ({@code Long}) cell's value, on the engine's hottest typed paths. Exact by
     * {@code IDataValue.isMissingOrInvalid()}'s obligation (a value whose {@code getValue()} is a
     * {@code MissingValue} answers {@code true}), which every implementation the engine reads keeps
     * ({@code IsMissingOrInvalidOverrideRosterTest}, the datatable's
     * {@code IDataValueMissingContractTest}); {@code MissingIdentityDifferentialTest} proves the
     * answer equal to the old value-first order for every encoding.
     * </p>
     *
     * @param cell
     *            the cell to decode
     * @return the missing identity, or {@code null} when the cell holds a value
     */
    public static @Nullable MissingValue missingIdentityOf(IDataValue cell)
    {
        if (!cell.isMissingOrInvalid())
        {
            // a present cell: no getValue(), no box (B4)
            return null;
        }
        if (cell.getValue() instanceof MissingValue m)
        {
            return m;
        }
        double d = cell.getValueAsDouble();
        return Double.isNaN(d) ? MissingValue.forNaN(d) : MissingValue.MIS;
    }


    /** The statically-declared type this value was produced under. */
    public DataValueType type()
    {
        return type;
    }


    /**
     * Whether this value is a genuine missing. ⚠ This is <b>not</b> {@code Vector.isMissing}'s F3
     * notion — an empty string is a present value here (D34 #1); the F3 missing-or-empty fold stays
     * with the consumers that rule it.
     */
    public boolean isMissing()
    {
        return missing != null;
    }


    /**
     * <b>Which</b> missing this value is (D11/D12 — identities are distinct values), or
     * {@code null} for a present value. A <em>carried</em> missing keeps its identity; a
     * <em>computed</em> one is always {@link MissingValue#MIS} (D36 #8).
     */
    public @Nullable MissingValue missing()
    {
        return missing;
    }


    /**
     * The verbatim cell this value was produced from, or {@code null} for a resolved literal /
     * untyped computed value. The typed read path of the comparison primitives (phase 3d): a
     * cell-backed operand is consumed as its {@link IDataValue} — exact number, decoded missing —
     * never through a text round-trip (D84).
     */
    @Nullable
    IDataValue sourceCell()
    {
        return sourceCell;
    }


    /**
     * The typed cell — the legacy {@code Vector.dataValue} channel. Never {@code null}: a
     * non-cell-sourced value derives (and memoises) a {@link DataValues#of} wrapper, exactly as the
     * vectors used to.
     */
    public IDataValue cell()
    {
        if (sourceCell != null)
        {
            return sourceCell;
        }
        IDataValue c = derivedCell;
        if (c == null)
        {
            // a carrier without a cell holds a present payload (the constructor's invariant)
            c = DataValues.of(Objects.requireNonNull(payload));
            derivedCell = c;
        }
        return c;
    }


    /**
     * The <b>present</b> value's untyped payload — the cell's string form for a cell-sourced value,
     * the payload ({@link String}, {@link Number}, {@link Boolean} or a list) for a literal /
     * computed one — exactly what the retired untyped projection {@code resolved()} answered for a
     * present carrier.
     *
     * <p>
     * ⭐ {@code PLAN-retire-untyped-resolved-view} (RV-Q1 (c), owner 2026-11-03): the non-null
     * successor of the untyped projection for the consumers that test or pass on the payload's Java
     * type (a collection, a number, a boolean). ⛔ It is <b>not</b> a projection of a missing value:
     * a carrier holding a {@code MissingValue} is refused loudly, so a consumer must read
     * {@link #missing()} first and write its missing answer out. A consumer that reads the value's
     * text reads {@link #cell()} instead. Its readers are counted by
     * {@code UntypedProjectionConsumerCensusTest} (an exact roster).
     * </p>
     *
     * @return the present payload, never {@code null}
     * @throws IllegalStateException
     *             for a missing carrier — read {@link #missing()} first
     */
    public Object present()
    {
        if (missing != null)
        {
            throw new IllegalStateException("present() of a missing value (" + missing
                    + ") — read missing() first and answer the missing case explicitly");
        }
        if (sourceCell != null)
        {
            return sourceCell.getValueAsString();
        }
        // a carrier without a cell holds a present payload (the constructor's invariant)
        return Objects.requireNonNull(payload);
    }

}
