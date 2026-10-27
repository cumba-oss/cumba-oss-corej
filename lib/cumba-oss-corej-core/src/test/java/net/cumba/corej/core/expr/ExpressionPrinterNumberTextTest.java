package net.cumba.corej.core.expr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * Fold 1 of {@code PLAN-corej-landing-engine-gaps} (review R-ENG L3): {@link ExpressionPrinter}
 * prints an integral number through {@code Long.toString} only while it fits a {@code long} — a
 * magnitude of {@code 2^63} or more used to saturate at {@code Long.MAX_VALUE}, so two different
 * literals printed alike, and {@code referenced_record_count} keys its shared pointer index on the
 * printed filter text. Red-first: before the fold {@code 1e19} and {@code 2e19} both printed
 * {@code 9223372036854775807}.
 */
class ExpressionPrinterNumberTextTest
{

    private static String printed(double value)
    {
        return ExpressionPrinter.print(new Expr.Binary(Expr.BinOp.EQ,
                new Expr.Ref("X", OperandKind.COLUMN), new Expr.Lit(Expr.LitKind.NUMBER, value)));
    }


    @Test
    void anIntegralNumberBeyondLongIsNotClampedToLongMax()
    {
        assertNotEquals(printed(1e19), printed(2e19), "two filter texts, two index keys");
        assertNotEquals(printed(-1e19), printed(-2e19));
        assertEquals("X == 1.0E19", printed(1e19));
        assertEquals("X == 9.223372036854776E18", printed(0x1p63),
                "2^63 itself is not below the long range: printed as a double");
    }


    @Test
    void anIntegralNumberWithinLongPrintsAsAnInteger()
    {
        assertEquals("X == 3", printed(3.0));
        assertEquals("X == -42", printed(-42.0));
        assertEquals("X == 1.5", printed(1.5));
        assertEquals("X == 9223372036854774784", printed(0x1p63 - 1024d),
                "the largest integral double below 2^63 still takes the long path");
    }
}
