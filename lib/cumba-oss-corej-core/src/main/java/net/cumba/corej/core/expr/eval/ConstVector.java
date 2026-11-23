package net.cumba.corej.core.expr.eval;

import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * A broadcast {@link Vector}: the same resolved value for every row. Used for literals,
 * run-constant lists, and pre-resolved {@code $}-operation scalar results. The wrapping
 * {@link TypedValue} is computed once at construction (the value is row-independent), so per-row
 * reads allocate nothing.
 *
 * @param declaredType
 *            the statically-declared type for operand-homogeneity checks
 * @param typed
 *            the cached {@link TypedValue} carrier for {@code value}
 * @param definiteKind
 *            the vector's definite kind ({@link Vector#definiteKind()}) — set only where the
 *            producer census classifies the constant ({@code PLAN-corej-typed-number-carriers}
 *            TN-2): a broadcast {@link Number} ({@link #of}) is {@code NUMERIC}, a dataset-level
 *            answer read from a column ({@code GroupedAggregate.constantCell}) the column's kind;
 *            every other constant — a string, a {@code null} broadcast, an absent-column default —
 *            is {@code null} and never checked
 */
public record ConstVector(DataValueType declaredType, TypedValue typed,
        ColumnTypeGate.@Nullable Kind definiteKind) implements Vector
{

    /**
     * A constant with no definite kind — the record form every unclassified constant producer
     * builds.
     *
     * @param declaredType
     *            the statically-declared type
     * @param typed
     *            the cached carrier of the broadcast value
     */
    public ConstVector(DataValueType declaredType, TypedValue typed)
    {
        this(declaredType, typed, null);
    }


    /**
     * Builds a {@code ConstVector} for {@code value}, deriving its declared type.
     *
     * <p>
     * ⭐ A list value holds no {@code null} element (register {@code NNL §1}): when {@code value} is
     * a {@link java.util.Collection} it passes the {@link net.cumba.corej.core.exec.ListValueGuard}
     * here, once per construction — the birth site of every literal list binding,
     * {@code variableVector} over an operation result, the list accessors
     * ({@code DefineMetadataListCodec.decode}), {@code CodelistAttributes}, the injected
     * {@code library_variable_*_values} and every compile-time constant fold. Per-row reads of the
     * cached {@link TypedValue} never rescan it.
     * </p>
     * <p>
     * ⭐ <b>NF §1: the value is never {@code null}, never a cell, never a {@code MissingValue}</b>
     * ({@code PLAN-feature-null-free-value-channel-target} E2, NV5;
     * {@code PLAN-bugfix-datavalues-missing-contract} DM-D1) — NullAway rejects a nullable
     * argument, {@link TypedValue#resolved(DataValueType, Object)} refuses one at run time. A
     * missing broadcast is {@link #computedMissing()} (a computed non-result) or {@link #ofCell} (a
     * cell's own identity, a column's answer).
     * </p>
     */
    public static ConstVector of(Object value)
    {
        return of(value, () -> "a constant list value (ConstVector.of)");
    }


    /**
     * As {@link #of(Object)}, naming the <b>producer</b> of a list value for the
     * {@link net.cumba.corej.core.exec.ListValueGuard}'s message — the list accessor, the variable,
     * the function — so a rule that ERRORs on a {@code null} element says where the list was born
     * ({@code PLAN-no-null-list-elements} review round 1, LOW-1). The one-argument form names only
     * <i>"a constant list value"</i>; a birth site that knows its producer uses this one.
     *
     * @param value
     *            the broadcast value
     * @param producer
     *            names the producer — evaluated only when a {@code null} element is found
     * @return the vector
     */
    public static ConstVector of(Object value, java.util.function.Supplier<String> producer)
    {
        TypedValue.requirePayload(value, "ConstVector.of");
        if (value instanceof java.util.Collection<?>)
        {
            net.cumba.corej.core.exec.ListValueGuard.requireNoNullElement(value, producer);
        }
        DataValueType type = typeOf(value);
        // TN-2: a broadcast number is a computed number — its kind is definite (NUMERIC); a
        // string, a list, a boolean or a null broadcast states none
        return new ConstVector(type, TypedValue.resolved(type, value),
                value instanceof Number ? ColumnTypeGate.Kind.NUMERIC : null);
    }


    /**
     * A broadcast <b>cell</b> — the carrier is the cell itself ({@link TypedValue#typedCell}), its
     * missing identity kept ({@code .A} stays {@code .A}, D85c). A dataset-level hand-over reads a
     * numeric cell's number from it ({@code BindingValue.firstValue}); the untyped {@code value}
     * projection the record carried for that is retired ({@code PLAN-retire-untyped-resolved-view}
     * P7). Promoted from {@code GroupedAggregate.constantCell}
     * ({@code PLAN-feature-null-free-value-channel-target} NV5 (2)): every former {@code null}
     * broadcast hands a cell here, never to {@link #of}, which would box the cell as a present
     * value (pre-go review H2).
     *
     * @param type
     *            the declared type — a former {@code ConstVector.of(null)} site keeps
     *            {@link DataValueType#MISSING}, a column answer the column's type
     * @param cell
     *            the cell
     * @return the constant vector, with no definite kind
     */
    public static ConstVector ofCell(DataValueType type, IDataValue cell)
    {
        return ofCell(type, cell, null);
    }


    /**
     * {@link #ofCell(DataValueType, IDataValue)} with a definite kind
     * ({@code PLAN-corej-typed-number-carriers} TN-2): a dataset-level answer read from a column
     * ({@code max}, {@code read_value}) carries the column's kind; an absent-column default or a
     * computed missing carries none.
     *
     * @param type
     *            the declared type
     * @param cell
     *            the cell
     * @param definiteKind
     *            the kind, or {@code null}
     * @return the constant vector
     */
    public static ConstVector ofCell(DataValueType type, IDataValue cell,
            ColumnTypeGate.@Nullable Kind definiteKind)
    {
        return new ConstVector(type, TypedValue.typedCell(type, cell), definiteKind);
    }


    /**
     * The <b>computed missing</b> broadcast — {@code MissingValue.MIS}, declared
     * {@link DataValueType#MISSING}, no definite kind: what every former
     * {@code ConstVector.of(null)} site answers
     * ({@code PLAN-feature-null-free-value-channel-target} E2 — a computed non-result, an
     * unanswerable provider call (NV1 (a)), a numeric absent column's {@code D34 #4} default). A
     * fresh instance per call, as {@code of(null)} was: callers that test a shared sentinel by
     * identity ({@code ColumnTypedAbsence.ABSENT_CURSOR_COLUMN}) keep their own.
     *
     * @return the broadcast
     */
    public static ConstVector computedMissing()
    {
        return ofCell(DataValueType.MISSING,
                net.cumba.corej.core.exec.ScalarSemantics.computedMissing());
    }


    private static DataValueType typeOf(Object value)
    {
        if (value instanceof Long || value instanceof Integer)
        {
            return DataValueType.LONG;
        }
        if (value instanceof Number)
        {
            return DataValueType.DOUBLE;
        }
        if (value instanceof Boolean)
        {
            return DataValueType.BOOLEAN;
        }
        return DataValueType.STRING;
    }


    @Override
    public TypedValue value(int row)
    {
        return typed;
    }


    /**
     * {@inheritDoc} A constant is blank when its one value is missing or {@code ""} — the
     * {@code ECT-Q5} ⓐ notion the column-type gate applies to a blank column, asked by
     * {@link ColumnTypeGate#requireAgreedComputedKind} of a computed constant with a definite kind
     * ({@code PLAN-corej-typed-number-carriers} T4a; the interface default throws).
     */
    @Override
    public boolean isBlank()
    {
        return typed.isMissing() || (typed.present() instanceof String s && s.isEmpty());
    }

}
