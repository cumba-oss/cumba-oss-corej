package net.cumba.corej.core.expr.eval;

import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import net.cumba.datatable.values.NumberText;
import org.jspecify.annotations.Nullable;

/**
 * Factory for ad-hoc {@link IDataValue} wrappers around plain Java objects (broadcast literals,
 * {@code $}-operation results, joined-dataset string values, computed values).
 *
 * <p>
 * The wrapping semantics are (which now delegates here): {@code null} → missing; a {@link Number}
 * reports {@link DataValueType#DOUBLE} and a numeric double; anything else reports
 * {@link DataValueType#STRING} with the value's {@code toString()}. Keeping this in one place means
 * every non-column value is boxed the same way, so comparisons against them behave identically.
 * </p>
 */
public final class DataValues
{

    private DataValues()
    {
    }


    /**
     * A computed number as a <b>typed</b> list member (runbook W2 fold, R5 B-MED-2): a
     * {@link DataValueType#DOUBLE} cell whose text is the number's canonical form
     * ({@link ExprCompiler#canonicalNumberText}: {@code 10}, never {@code 10.0}) — what a
     * dataset-level number renders, and what a member set keys a numeric cell by. A lifted
     * function's numeric answers are carried in a list as these, whichever lift case built the list
     * ({@code ElementwiseLift}, {@code ListVector}).
     *
     * @param value
     *            the number, never {@code null}
     * @return the cell
     */
    public static IDataValue number(Number value)
    {
        return new NumberCell(value, ExprCompiler.canonicalNumberText(value));
    }


    /**
     * A number with the text it rendered as — a distinct member's cell for a reader that computes
     * on its exact value ({@code Primitives.NumberMember}, T2 fold L4 of
     * {@code PLAN-in-cell-member-exact-value}), its text kept as the member rendered it.
     *
     * @param value
     *            the exact number
     * @param text
     *            its rendering
     * @return the cell
     */
    static IDataValue rendered(Number value, String text)
    {
        return new NumberCell(value, text);
    }

    /**
     * {@link #number}'s cell. ⚠ Equal by its canonical text — a list of them is compared by value
     * wherever lists are (a dataset-level binding's uniformity proof, set operations, memo keys),
     * as the boxed numbers they replace were; {@code 3L} and {@code 3.0} are one number.
     */
    private static final class NumberCell implements IDataValue
    {

        private final Number value;

        private final String text;

        NumberCell(Number aValue, String aText)
        {
            value = aValue;
            text = aText;
        }


        @Override
        public Object getValue()
        {
            return value;
        }


        @Override
        public boolean isMissingOrInvalid()
        {
            return false;
        }


        @Override
        public String getValueAsString()
        {
            return text;
        }


        @Override
        public double getValueAsDouble()
        {
            return value.doubleValue();
        }


        @Override
        public DataValueType getType()
        {
            return DataValueType.DOUBLE;
        }


        @Override
        public boolean equals(@Nullable Object other)
        {
            return other instanceof NumberCell cell && text.equals(cell.text);
        }


        @Override
        public int hashCode()
        {
            return text.hashCode();
        }


        @Override
        public String toString()
        {
            return text;
        }
    }

    /**
     * The cell of the missing value {@code identity} — a {@link DataValueMissing}: type
     * {@link DataValueType#MISSING}, {@code isMissingOrInvalid()} {@code true}, its notation as its
     * text, {@code TypedValue.missingIdentityOf} {@code identity}; {@code missing(MIS)} equals
     * {@code ScalarSemantics.computedMissing()}. ⭐ The one spelling of a missing value as a cell
     * ({@code PLAN-bugfix-datavalues-missing-contract} DM-D1 / DM-D2): {@link #of} refuses a
     * {@code MissingValue}, whose wrapper used to answer "not missing" over it.
     *
     * @param identity
     *            the missing value, never {@code null}
     * @return the cell
     */
    public static IDataValue missing(MissingValue identity)
    {
        return new DataValueMissing(identity);
    }


    /**
     * Wraps a <b>present</b> {@code value} as an {@link IDataValue} — its text is
     * {@code toString()}, its type DOUBLE for a {@link Number}, else STRING.
     *
     * <p>
     * ⭐ NF §1 ({@code PLAN-feature-null-free-value-channel-target} E3, NV5): never {@code null} — a
     * missing value is a cell already ({@code ScalarSemantics.computedMissing()}, or the input's
     * own cell), so the old {@code null ⇒ missing} arms are gone — and never a cell, which this
     * wrapper would box as a present text. Both refused at run time; NullAway rejects a nullable
     * argument at compile time. ⚠ Nor a {@link MissingValue} ({@code
     * PLAN-bugfix-datavalues-missing-contract} DM-D1): its wrapper answered
     * {@code isMissingOrInvalid()} {@code false} over a missing value, so a reader that asks the
     * cell took it for its notation text ({@code ".A"}); refused at run time — the cell of a
     * missing value is {@link #missing}.
     * </p>
     *
     * @param value
     *            the present value
     * @return the cell
     */
    public static IDataValue of(Object value)
    {
        TypedValue.requirePayload(value, "DataValues.of");
        return new IDataValue()
        {

            @Override
            public Object getValue()
            {
                return value;
            }


            // false by construction: requirePayload admits no MissingValue, so this wrapper
            // keeps IDataValue's obligation (IsMissingOrInvalidOverrideRosterTest)
            @Override
            public boolean isMissingOrInvalid()
            {
                return false;
            }


            @Override
            public String getValueAsString()
            {
                return value.toString();
            }


            @Override
            public double getValueAsDouble()
            {
                if (value instanceof Number n)
                {
                    return n.doubleValue();
                }
                if (value instanceof String s)
                {
                    // the parse, or NaN where it throws -- exact: the reject answer is NaN either
                    // way, and "NaN" parses to the same NaN
                    return NumberText.parseDoubleOr(s, Double.NaN);
                }
                return Double.NaN;
            }


            @Override
            public DataValueType getType()
            {
                if (value instanceof Number)
                {
                    return DataValueType.DOUBLE;
                }
                return DataValueType.STRING;
            }


            // The value's own text — what Primitives.MemberSet keys a present member by
            // (PLAN-dynamic-column-functions §2.7: a colref(list) member must build the same text
            // member the ${*} collector's getValueAsString() does). The identity default
            // (DataValues$1@…) matched nothing.
            @Override
            public String toString()
            {
                return getValueAsString();
            }
        };
    }

}
