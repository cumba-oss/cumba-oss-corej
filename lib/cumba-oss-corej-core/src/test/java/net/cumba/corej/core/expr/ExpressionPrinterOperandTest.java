package net.cumba.corej.core.expr;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * {@link ExpressionPrinter#operand}: a name that re-lexes as one bare identifier is printed as it
 * is, any other is backtick-quoted (Pack CJ-2 W5, the NC BOOLRET row of {@code isBareOperand}: a
 * name the lexer refuses outright — an unterminated string — is quoted too, never printed raw).
 */
class ExpressionPrinterOperandTest
{

    @Test
    void onlyABareIdentifierIsPrintedUnquoted()
    {
        assertEquals("AETERM", ExpressionPrinter.operand("AETERM"));
        assertEquals("`A B`", ExpressionPrinter.operand("A B"));
        assertEquals("`\"x`", ExpressionPrinter.operand("\"x"), "the lexer refuses it");
        assertEquals("`a\\`b`", ExpressionPrinter.operand("a`b"));
    }
}
