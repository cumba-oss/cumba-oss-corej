package net.cumba.corej.core.expr.eval;

import net.cumba.corej.core.exec.ScalarSemantics;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * The value layer of the native evaluator: a column-wide, row-addressable operand.
 *
 * <p>
 * A {@code Vector} resolves a row to <b>one</b> {@link TypedValue} — {@code (type,
 * value-or-missing)} — whichever side of an operator it stands on. The former split into a
 * {@code dataValue} (LHS "name" position) and a {@code resolvedObject} (RHS "value" position,
 * {@code @Nullable Object}) is gone: a {@code column-reference} is a <b>type</b>, not a position
 * (SPEC §1.1). Phase 3d retired the last per-position derivation
 * ({@code TypedValue.comparisonOperand()}) — the scalar comparison primitives read the carrier's
 * typed channels directly; {@link TypedValue#present()} remains as the untyped transport of the
 * SPI/collection/temporal surfaces until the typed descriptor model (phases 6b/7).
 * </p>
 *
 * <p>
 * Implementations are pure with respect to the underlying table and may be shared across threads
 * only insofar as the table is; {@link ComputedVector} memoises within a single evaluation and is
 * therefore single-thread / one-chunk scoped.
 * </p>
 */
public sealed interface Vector
        permits
        ColumnVector,
        ConstVector,
        ComputedVector,
        ListVector,
        BoolListVector
{

    /** The row's operand as the uniform typed carrier. Never {@code null}. */
    TypedValue value(int row);


    /**
     * The row's cell — exactly {@code value(row).cell()}: the cell's class, type, raw value,
     * missing-or-invalid verdict and text, and so the missing identity the carrier would decode
     * from it. The row loop of the scalar predicates ({@code Primitives.scan}) reads it, so a
     * vector that holds its cells needs no carrier per row to hand one over: {@link ColumnVector}
     * answers its column's cell unchanged ({@code PLAN-feature-merged-table-
     * performance} MP-T5 (a), owner 2026-11-02). Every other vector reads its carrier.
     *
     * @param row
     *            the row
     * @return the row's cell, never {@code null}
     */
    default IDataValue cell(int row)
    {
        return value(row).cell();
    }


    /**
     * Whether every row's carrier is a <b>cell carrier</b>: {@code value(row).cell()} is the cell
     * the row was read or produced as, and {@code value(row).missing()} is
     * {@link TypedValue#missingIdentityOf}{@code (cell(row))} — so a reader that needs a row's cell
     * and its missing identity only may read {@link #cell(int)} and decode the identity itself,
     * building no carrier per row ({@code PLAN-engine-operand-carrier-allocation} CC-2: the case
     * folds, {@code len}, {@code dy} and {@code date_diff_days}).
     *
     * <p>
     * {@link ColumnVector} answers {@code true} (its carrier is {@link TypedValue#column}), and so
     * does a typed {@link ComputedVector} (its carrier is {@link TypedValue#typedCell}, memoised or
     * not; a frozen level of it is such a carrier too). Every other vector answers {@code false},
     * which is always correct, merely not optimised: a resolved payload's derived cell need not
     * decode the identity its carrier reports (a raw {@code MissingValue} payload is present on
     * {@link TypedValue#missing()} and missing on its derived cell), and a list's present payload
     * is the collection, not a cell's text.
     * </p>
     *
     * @return {@code true} only when every row's carrier is a cell carrier
     */
    default boolean carriesCells()
    {
        return false;
    }


    /**
     * The authored column name this vector stands for, or {@code null} when it is not an authored
     * column reference.
     *
     * <p>
     * <b>J7</b> of {@code PLAN-joined-column-typing}: {@link ColumnTypeGate} used to gate only a
     * named {@link ColumnVector}, so a dotted joined reference — a {@link ComputedVector} — was
     * never type-checked however wrong its type was. The gate needs exactly two things, a name for
     * its message and a declared type to check, and both live on {@link Vector}. Exposing the name
     * here widens eligibility without a {@code NamedTypedVector} abstraction or an edit to this
     * interface's {@code permits} clause.
     * </p>
     *
     * <p>
     * ⛔ Returning {@code null} keeps a vector OUT of the gate, and several do so deliberately: the
     * {@code value()} cursor of a per-variable rule (an unnamed {@link ColumnVector}), an absent
     * column folded to an all-missing constant, and a {@code ${…}}-substituted operand, whose
     * column name resolves per row so no single declared type is correct.
     * </p>
     *
     * @return the authored name, or {@code null} when this vector is not gated.
     */
    default @Nullable String gatedName()
    {
        return null;
    }


    /**
     * Whether this vector stands for an authored column that holds <b>no value in any row</b> —
     * every cell missing or {@code ""} ({@link net.cumba.datatable.ColumnContent#isBlank()}). The
     * column-type gate exempts such a column from its three checks ({@code ECT-Q5} ⓐ, owner
     * 2026-10-16; B5 S12 / T14): its declared type is the provider's guess (CSV types an all-blank
     * column Char, XLSX Num), a property of the transport, not of the data, and the ERROR it raised
     * hid the (rule, dataset)'s other findings.
     *
     * <p>
     * The default is {@code false} — a computed value is never exempt. {@link ColumnVector} scans
     * its column; the joined {@link ComputedVector} answers from the SOURCE column through
     * {@code JoinLookup.sourceColumnIsBlank} (never from the merged cells, D72a-1); a remapped
     * vector delegates to its inner vector, as it delegates {@link #gatedName()}. The gate asks
     * only at its throw point, after the kinds disagree, so the common path costs nothing.
     * </p>
     *
     * @return {@code true} only for an authored column known to be blank in every row
     * @throws UnsupportedOperationException
     *             on a vector with no {@link #gatedName()}: the gate asks only a gated vector, and
     *             every vector with a gated name answers it (CJ-2 C77)
     */
    default boolean isBlank()
    {
        throw new UnsupportedOperationException("isBlank is asked only of a gated vector");
    }


    /**
     * The kind every present value of this vector has, when its producer can state it once for the
     * whole evaluation — a <b>definite kind</b> ({@code PLAN-corej-typed-number-carriers}
     * TN-2/TN-3, C86). A computing producer with a numeric result ({@code max_value_length}, a
     * broadcast number) is {@link ColumnTypeGate.Kind#NUMERIC}; a selector ({@code coalesce},
     * {@code max}, {@code read_value}) the kind its operands agree on; a literal-name
     * {@code colref("X")} the named column's kind. The column-type gate judges a computed operand
     * by it, once per (rule, dataset) ({@code D35}), never by a cell
     * ({@link ColumnTypeGate#requireAgreedComputedKind}).
     *
     * <p>
     * ⚑ The default is {@code null} — <i>no definite kind</i>, so the vector is never checked. A
     * vector reports one only where the producer census classified it; mixed selector operands
     * ({@code coalesce(NUMCOL, CHARCOL)}) and a per-row {@code colref} name report none.
     * </p>
     *
     * @return the definite kind, or {@code null} when this vector has none
     */
    default ColumnTypeGate.@Nullable Kind definiteKind()
    {
        return null;
    }


    /**
     * The statically-declared type of this vector, used by the compiler's operand-homogeneity check
     * (decision #15) and by callers that need a type hint without reading a cell.
     */
    DataValueType declaredType();


    /**
     * Missing per F3: {@code null}, invalid, or empty string. ⚠ Deliberately wider than
     * {@link TypedValue#isMissing()} — the F3 fold treats {@code ""} as blank, which D34 #1 keeps
     * apart from a genuine {@link net.cumba.datatable.values.MissingValue}. Phase 3d moved the
     * scalar comparisons onto the typed carrier but deliberately kept their <em>verdicts</em> on
     * this fold; the D34 #5 total order (a missing low operand fires {@code <}/{@code <=}) is a
     * ruled change no phase row owns yet — see the phase-3d report.
     */
    default boolean isMissing(int row)
    {
        return ScalarSemantics.isMissing(value(row).cell());
    }


    /** The string form of the cell at {@code row}. */
    default String asString(int row)
    {
        return value(row).cell().getValueAsString();
    }


    /**
     * The double form of the cell at {@code row}. ⚠ A raw read <b>below</b> the D85a carrier
     * boundary: a missing or non-numeric cell answers the carrier {@code NaN}, which never leaves
     * the guarded call sites as a result — callers test {@link #isMissing(int)} /
     * {@link TypedValue#isMissing()} first.
     */
    default double asDouble(int row)
    {
        return value(row).cell().getValueAsDouble();
    }

}
