package net.cumba.corej.core.expr.eval;

import java.util.Objects;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.values.DataValueSupport;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * Zero-copy {@link Vector} over a resolved {@link IDataTableColumn}. Reads go straight through
 * {@link IDataTableColumn#getDataValue(long)} — the datatable's own per-cell access: the row loop
 * of the scalar predicates takes that cell as it is ({@link #cell(int)}, no carrier per row), and
 * {@code Primitives.empty} ({@code PLAN-feature-merged-table-performance} P2) and
 * {@code Primitives.equality} against a constant, {@code membership} and {@code regexFind}
 * ({@code PLAN-merged-table-scan-operators} T1 / T3 / T4) read the column's
 * {@link IDataTableColumn#reader()} instead where it is a {@code DIRECT} reader of a typed read.
 * The kernels that need a row's cell and its missing identity only ({@code upper} / {@code lower},
 * {@code len}, {@code dy}, {@code date_diff_days}) read {@link #cell(int)} too, because this vector
 * {@linkplain #carriesCells() carries cells} ({@code PLAN-engine-operand-carrier-allocation} CC-2).
 *
 * <p>
 * The carrier keeps the cell verbatim and decodes its missing identity ({@link TypedValue#column});
 * the legacy blank contract — a blank cell resolves to {@code null}, with the {@code ""} of a
 * populated character cell staying a value — was the retired projection {@code resolved()}'s
 * cell-sourced rule (a missing carrier now answers {@link TypedValue#isMissing()}), byte-identical
 * to the retired {@code ScalarSemantics.resolvedString} route this class used to take.
 * </p>
 *
 * @param name
 *            the resolved column name this vector was built for, or {@code null} when the read is
 *            not an authored column reference (the {@code value()} cursor of a per-variable rule).
 *            {@link ColumnTypeGate} gates only <em>named</em> column vectors (§10 F9), and uses the
 *            name in its mismatch message
 * @param column
 *            the resolved primary-table column
 * @param declaredType
 *            the column's declared value type (from {@code DataTableMeta}), used for the
 *            compile-time operand-homogeneity check, the polymorphic date dispatch and the
 *            column-type mismatch gate
 */
public record ColumnVector(@Nullable String name, IDataTableColumn column,
        DataValueType declaredType, BlankMemo blankMemo) implements Vector
{

    /**
     * A column vector with a fresh, empty {@link BlankMemo}.
     *
     * @param name
     *            the resolved column name, or {@code null} for a read that is not an authored
     *            column reference
     * @param column
     *            the resolved primary-table column
     * @param declaredType
     *            the column's declared value type
     */
    public ColumnVector(@Nullable String name, IDataTableColumn column, DataValueType declaredType)
    {
        this(name, column, declaredType, new BlankMemo());
    }

    /**
     * The memoised answer of {@link #isBlank()} — a record cannot carry mutable state, so the one
     * mutable cell is a component created per vector (B5 review MED-1: every gate site of one
     * compiled vector asks once, and the column is walked once).
     */
    public static final class BlankMemo
    {

        private static final byte UNKNOWN = 0;

        private static final byte BLANK = 1;

        private static final byte FILLED = 2;

        private byte state = UNKNOWN;

        /**
         * The memoised answer, computing it once with {@code scan}.
         *
         * @param scan
         *            the column walk that decides the answer
         * @return whether the column is blank
         */
        boolean blank(java.util.function.BooleanSupplier scan)
        {
            if (state == UNKNOWN)
            {
                state = scan.getAsBoolean() ? BLANK : FILLED;
            }
            return state == BLANK;
        }
    }

    @Override
    public TypedValue value(int row)
    {
        return TypedValue.column(declaredType, column.getDataValue(row));
    }


    /**
     * {@inheritDoc} The column's own cell, unchanged — the very object {@link #value(int)}'s
     * carrier holds and hands back from {@code cell()}, without the carrier: no {@link TypedValue}
     * and no missing-identity decode per row (MP-T5 (a); 27.5 % of an sdtm-big run's allocation was
     * that carrier, 84 % of it the scan's wrap and unwrap). Building the carrier had no other
     * effect: its decode only reads the cell, and none of the datatable's value classes throws
     * there. A {@code null} cell — a column breaking its contract — throws
     * {@link NullPointerException} here as the carrier's decode did.
     */
    @Override
    public IDataValue cell(int row)
    {
        return Objects.requireNonNull(column.getDataValue(row), "a column's cell is never null");
    }


    /**
     * {@inheritDoc} {@code true}: every carrier is {@link TypedValue#column}, which keeps the cell
     * verbatim and decodes its missing identity from it.
     */
    @Override
    public boolean carriesCells()
    {
        return true;
    }


    /** {@inheritDoc} J7: a resolved primary column is gated under its authored name. */
    @Override
    public @Nullable String gatedName()
    {
        return name;
    }


    /**
     * {@inheritDoc} One early-exit scan of the resolved column under the datatable's own blank test
     * ({@link IDataTableColumn#isEmptyOrMissing(long)}, the allocation-free form of
     * {@link DataValueSupport#isEmptyOrMissing} — the cell predicate {@code ColumnContentScan}
     * folds into {@code ColumnContent.isBlank()}; this vector holds the column, not its table), so
     * the answer agrees with every other reader of that status; a 0-row column is vacuously blank,
     * as {@code ColumnContent.NO_ROWS} is. Memoised in {@link #blankMemo} (B5 review MED-1): the
     * gate asks once per gate site of a compiled vector, and a vector may meet several, so the
     * column is walked once however often it is asked.
     */
    @Override
    public boolean isBlank()
    {
        return blankMemo.blank(this::scanBlank);
    }


    private boolean scanBlank()
    {
        long rows = column.getRowCount();
        for (long r = 0; r < rows; r++)
        {
            if (!column.isEmptyOrMissing(r))
            {
                return false; // a value: FILLED, decided
            }
        }
        return true;
    }

}
