package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * {@link ExprCompiler#literalText} on a reference (UNREACHABLE-AUDIT group 2). Every reference
 * member of a membership list is refused before a set term is read ({@code BareWordAdvice},
 * {@code memberReadAsText}), so no load reaches this arm; it guards that promise. Owner, BW
 * (2026-10-21): <i>"A bare word should never be treated as text"</i> — so the arm refuses, as the
 * {@code $} arm does (BF-Q8 (a)), and never answers the reference's name as the member's text.
 */
class ExprCompilerLiteralTextTest
{

    @Test
    void aBareWordIsNeverText()
    {
        ExpressionException e = assertThrows(ExpressionException.class,
                () -> ExprCompiler.literalText(new Expr.Ref("AESEV", OperandKind.COLUMN)));
        assertTrue(e.getMessage().contains("AESEV"), e.getMessage());
        assertTrue(e.getMessage().contains("never text"), e.getMessage());
    }


    @Test
    void aBindingIsNeverAListMember()
    {
        ExpressionException e = assertThrows(ExpressionException.class,
                () -> ExprCompiler.literalText(new Expr.Ref("$v", OperandKind.OPERATION_REF)));
        assertTrue(e.getMessage().contains("is never a list member"), e.getMessage());
    }


    @Test
    void aLiteralIsItsText()
    {
        assertEquals("MILD", ExprCompiler.literalText(new Expr.Lit(Expr.LitKind.STRING, "MILD")));
        assertEquals("1", ExprCompiler.literalText(new Expr.Lit(Expr.LitKind.NUMBER, 1.0)));
    }
}
