package net.cumba.corej.core.exec;

/**
 * The permanent oracle of {@code CellOrderParseDifferentialTest} (PLAN-engine-exceptions-as-
 * control-flow EX-C5, HS-T8 precedent): {@code CellOrder.parse} copied verbatim from
 * {@code cumba-corej} {@code 243f2777}, before the {@code NumberText} probe went in front of its
 * parse. Never edited: a later change of the real method keeps a differential that reds.
 */
final class OldCellOrderParse
{

    private OldCellOrderParse()
    {
    }


    /** The finite number {@code s} spells, or {@code NaN} when it spells none. */
    static double parse(String s)
    {
        if (s.isEmpty())
        {
            return Double.NaN;
        }
        char first = s.charAt(0);
        char last = s.charAt(s.length() - 1);
        // Double.parseDouble trims whitespace and admits type suffixes ("1d", "0x1p3", "NaN",
        // "Infinity"): a number here is digits, a sign, a point and an exponent, nothing else. The
        // first / last character guard alone let a hex float through ("0x1p3" ends in a digit):
        // the JDK-only forms are refused by the one check is_numeric and isIntegerString use too
        // (ScalarSemantics.isJdkOnlyNumberForm, GS4 (b); CJ-2 C15)
        if (!(Character.isDigit(first) || first == '-' || first == '+' || first == '.')
                || !(Character.isDigit(last) || last == '.')
                || ScalarSemantics.isJdkOnlyNumberForm(s))
        {
            return Double.NaN;
        }
        try
        {
            double d = Double.parseDouble(s);
            return Double.isFinite(d) ? d : Double.NaN;
        }
        catch (NumberFormatException _)
        {
            return Double.NaN;
        }
    }
}
