package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.cumba.corej.core.expr.CheckExpressionParser;
import org.junit.jupiter.api.Test;

/**
 * {@link RulePackageLoader#isBroadcastVerdictExpr}'s declining arm (UNREACHABLE-AUDIT group 2):
 * since gate R8 only the engine-written availability gate reaches the load-time broadcast flag, so
 * no load reaches the comparison / reference / literal arm — the exhaustive switch over the sealed
 * {@code Expr} requires it, and it must decline: such a precondition is no dataset-constant
 * verdict. Asked directly, alone and under the combinators, against the gate call that is one.
 */
class RulePackageLoaderBroadcastVerdictArmsTest
{

    private static boolean broadcast(String aExpression)
    {
        return RulePackageLoader.isBroadcastVerdictExpr(CheckExpressionParser.parse(aExpression));
    }


    @Test
    void aGateCallIsABroadcastVerdict()
    {
        assertTrue(broadcast("library_available()"), "the control: the engine-written gate");
        assertTrue(broadcast("library_available() and not define_available()"));
    }


    @Test
    void aComparisonAReferenceAndALiteralDecline()
    {
        assertFalse(broadcast("AESEQ == 1"), "a comparison");
        assertFalse(broadcast("AESEQ"), "a bare reference");
        assertFalse(broadcast("\"Y\""), "a literal");
    }


    @Test
    void aComparisonDeclinesUnderEveryCombinator()
    {
        assertFalse(broadcast("library_available() and AESEQ == 1"));
        assertFalse(broadcast("library_available() or AESEQ == 1"));
        assertFalse(broadcast("not AESEQ == 1"));
    }
}
