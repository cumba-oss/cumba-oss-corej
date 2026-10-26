package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import net.cumba.corej.core.expr.CheckExpressionParser;
import org.junit.jupiter.api.Test;

/**
 * {@link ExprCompiler#routingMarker}, the corpus census's view of the comparison routing: a
 * conversion's name, the {@code duration_between} hull operand as {@code duration}, nothing for an
 * unmarked operand.
 */
class RoutingMarkerTest
{

    @Test
    void theMarkersAreTheRoutingOnes()
    {
        assertEquals("num", ExprCompiler.routingMarker(CheckExpressionParser.parse("num(X)")));
        assertEquals("duration",
                ExprCompiler.routingMarker(CheckExpressionParser.parse("duration_between(A, B)")));
        assertNull(ExprCompiler.routingMarker(CheckExpressionParser.parse("X")));
        assertNull(ExprCompiler.routingMarker(CheckExpressionParser.parse("upper(X)")));
    }
}
