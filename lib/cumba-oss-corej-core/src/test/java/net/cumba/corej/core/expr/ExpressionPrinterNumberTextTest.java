package net.cumba.corej.core.expr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-landing-engine-gaps} fold 1 (review R-ENG L3) and fold 2 (LOW-1):
 * {@link ExpressionPrinter} prints an integral number through {@code Long.toString} only while it
 * fits a {@code long}; beyond that it prints the plain decimal digits (never E-notation, which
 * {@code ExpressionLexer.scanNumber} cannot lex) — so {@code parse(print(e))} is {@code e} for
 * every number, and two different literals never print alike ({@code referenced_record_count} keys
 * its shared pointer index on the printed filter text). Red-first (fold 1): {@code 1e19} and
 * {@code 2e19} both printed {@code 9223372036854775807}; (fold 2): {@code 1e19} printed
 * {@code 1.0E19}, which does not parse back.
 */
class ExpressionPrinterNumberTextTest
{

    private static Expr expr(double value)
    {
        return new Expr.Binary(Expr.BinOp.EQ, new Expr.Ref("X", OperandKind.COLUMN),
                new Expr.Lit(Expr.LitKind.NUMBER, value));
    }


    private static String printed(double value)
    {
        return ExpressionPrinter.print(expr(value));
    }


    private static void roundTrips(double value)
    {
        String text = printed(value);
        assertEquals(expr(value), CheckExpressionParser.parse(text), text);
    }


    @Test
    void anIntegralNumberBeyondLongRoundTripsAndKeepsItsIdentity()
    {
        assertNotEquals(printed(1e19), printed(1e20), "two filter texts, two index keys");
        assertNotEquals(printed(1e19), printed(2e19));
        assertNotEquals(printed(-1e19), printed(-2e19));
        for (double value : new double[]
        {
                1e19, 2e19, 1e20, -1e19, 0x1p63, -0x1p63, 1e300
        })
        {
            roundTrips(value);
        }
        assertEquals("X == 10000000000000000000", printed(1e19), "plain digits, never E-notation");
    }


    @Test
    void anIntegralNumberWithinLongPrintsAsAnInteger()
    {
        assertEquals("X == 3", printed(3.0));
        assertEquals("X == -42", printed(-42.0));
        assertEquals("X == 1.5", printed(1.5));
        assertEquals("X == 9223372036854774784", printed(0x1p63 - 1024d),
                "the largest integral double below 2^63 still takes the long path");
        assertEquals("X == -9223372036854775808", printed(-0x1p63), "-2^63 is a long");
        for (double value : new double[]
        {
                3.0, -42.0, 1.5, 0x1p63 - 1024d, 0.25
        })
        {
            roundTrips(value);
        }
    }


    /**
     * Fold 3 (LOW-B): a non-integral number prints as plain decimal digits too —
     * {@code Double.toString} switches to E-notation below {@code 1e-3} and at or above
     * {@code 1e7}, and {@code ExpressionLexer.scanNumber} lexes no exponent. {@code 1.5} /
     * {@code 0.25} print as before. Red-first: {@code 1e-4} printed {@code 1.0E-4}, which does not
     * parse back.
     */
    @Test
    void aNonIntegralNumberPrintsAsPlainDigitsAndRoundTrips()
    {
        assertEquals("X == 0.0001", printed(1e-4));
        assertEquals("X == 12345678.5", printed(12345678.5));
        assertEquals("X == 1.5", printed(1.5));
        for (double value : new double[]
        {
                1e-4, 12345678.5, 1.0E-10, 0.1, -2.5e8, 123456789.123
        })
        {
            roundTrips(value);
        }
    }
}
