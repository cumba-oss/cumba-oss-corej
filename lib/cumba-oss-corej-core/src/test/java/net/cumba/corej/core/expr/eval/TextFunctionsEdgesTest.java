package net.cumba.corej.core.expr.eval;

import static net.cumba.corej.core.expr.eval.VectorLayerTest.col;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * Edge pins for {@link TextFunctions}: {@code lpad}'s load-time validation of a call without a fill
 * (and of one missing its width, which the arity check reports, not this one), and the integral
 * read of a width — a LONG payload as itself, a fractional DOUBLE cell as no integer.
 */
class TextFunctionsEdgesTest
{

    private static final Expr X = new Expr.Ref("X", OperandKind.COLUMN);

    /**
     * {@code lpad(X, 3)} — no fill — validates; {@code lpad(X, -1)} is refused; a call missing its
     * width is left to the arity check.
     */
    @Test
    void lpadValidationReadsOnlyTheArgumentsWritten()
    {
        TextFunctions.validateLpadCall(List.of(X, new Expr.Lit(Expr.LitKind.NUMBER, 3L)));
        TextFunctions.validateLpadCall(List.of(X));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> TextFunctions
                        .validateLpadCall(List.of(X, new Expr.Lit(Expr.LitKind.NUMBER, -1L))));
        assertTrue(e.getMessage().startsWith("argument 'width' of 'lpad'"), e.getMessage());
    }


    /** A LONG payload is its own integer; a DOUBLE cell holding 3.5 is no integer. */
    @Test
    void integralReadsPayloadsAndRejectsFractionalCells()
    {
        assertEquals(4L, TextFunctions.integral(TypedValue.resolved(DataValueType.LONG, 4L)));
        IDataTable t = MockTable.of().colDouble("D", 3.5, 3.0).build();
        ColumnVector d = col(t, "D");
        assertNull(TextFunctions.integral(d.value(0)));
        assertEquals(3L, TextFunctions.integral(d.value(1)));
    }
}
