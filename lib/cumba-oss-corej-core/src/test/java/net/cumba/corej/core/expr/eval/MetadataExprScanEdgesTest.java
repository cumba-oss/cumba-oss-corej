package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * Edge pins for {@link MetadataExprScan}: the {@code variable_name} anchor is found wherever it
 * sits in a Check, and a bare {@code define_*} operand reads the DEFINE provider itself.
 */
class MetadataExprScanEdgesTest
{

    /** The anchor under a negation and inside a comparison is found; a data column is none. */
    @Test
    void variableNameAnchorIsFoundAnywhere()
    {
        assertTrue(MetadataExprScan.containsVariableNameAnchor(
                CheckExpressionParser.parse("not (variable_name == \"AETERM\")")));
        assertTrue(MetadataExprScan
                .containsVariableNameAnchor(new Expr.Ref("variable_name", OperandKind.COLUMN)));
        assertFalse(MetadataExprScan
                .containsVariableNameAnchor(CheckExpressionParser.parse("AETERM == \"X\"")));
    }


    /** A {@code define_*} reference reads the DEFINE provider; any other does not. */
    @Test
    void defineReferenceReadsDefineItself()
    {
        assertTrue(MetadataExprScan
                .readsDefineItself(new Expr.Ref("define_variable_name", OperandKind.COLUMN)));
        assertFalse(MetadataExprScan.readsDefineItself(new Expr.Ref("AETERM", OperandKind.COLUMN)));
    }
}
