package net.cumba.corej.core.exec;

import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * The oracle of {@link NumericTextProbeEquivalenceTest} ({@code PLAN-corej-sdtm-big-hotspots} HS-2,
 * HS-T8): verbatim copies of {@link ScalarSemantics#tryNumericRhs} and
 * {@link ScalarSemantics#comparisonLhsAsDouble} as they stood before the exception-free probe — the
 * plain {@code try { Double.parseDouble } catch}. ⛔ Kept permanently: without it a later edit of
 * {@code ScalarSemantics.cannotBeJavaDouble} that rejects a text the JDK accepts would red nothing.
 */
final class OldNumericParse
{

    private OldNumericParse()
    {
    }


    static @Nullable Double tryNumericRhs(@Nullable Object value)
    {
        if (value instanceof Number n)
        {
            return n.doubleValue();
        }
        if (value instanceof String s)
        {
            try
            {
                return Double.parseDouble(s);
            }
            catch (NumberFormatException _)
            {
                return null;
            }
        }
        return null;
    }


    static @Nullable Double comparisonLhsAsDouble(IDataValue dv)
    {
        if (ScalarSemantics.isMissing(dv))
        {
            return null;
        }
        double d = dv.getValueAsDouble();
        if (!Double.isNaN(d))
        {
            return d;
        }
        try
        {
            return Double.parseDouble(dv.getValueAsString());
        }
        catch (NumberFormatException _)
        {
            return null;
        }
    }
}
