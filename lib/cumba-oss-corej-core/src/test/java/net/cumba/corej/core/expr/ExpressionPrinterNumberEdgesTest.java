package net.cumba.corej.core.expr;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * {@link ExpressionPrinter}'s number text at the ends of its domain: the lowest {@code long},
 * -2^63, is integral within the range and prints as its exact digits; an infinity or a NaN prints
 * as itself.
 */
class ExpressionPrinterNumberEdgesTest
{

    private static String print(double aValue)
    {
        return ExpressionPrinter.print(new Expr.Lit(Expr.LitKind.NUMBER, aValue));
    }


    /** -2^63, the lowest {@code long}, is within the range: its exact digits. */
    @Test
    void theLowestLongPrintsAsItsExactDigits()
    {
        assertEquals("-9223372036854775808", print(-0x1p63));
    }


    /**
     * 2^63 is integral but past the {@code long} range: it prints as its shortest plain decimal,
     * never as the saturated {@code Long.MAX_VALUE}.
     */
    @Test
    void twoToTheSixtyThirdIsPastTheLongRange()
    {
        assertEquals("9223372036854776000", print(0x1p63));
    }


    /** An infinity or a NaN prints as {@code Double.toString} does. */
    @Test
    void aNonFiniteNumberPrintsAsItself()
    {
        assertEquals("Infinity", print(Double.POSITIVE_INFINITY));
        assertEquals("-Infinity", print(Double.NEGATIVE_INFINITY));
        assertEquals("NaN", print(Double.NaN));
    }

}
