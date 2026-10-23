package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * {@link StrictColumnSlots}' positional lookup (Pack CJ-2 W6, the EMPTY survivor of
 * {@code parameterAt}): a positional past the declared parameters belongs to a trailing collector,
 * and to nothing for a function without parameters — the binding inliner asks it for every
 * positional of every call it walks, a zero-parameter call written with an argument included.
 */
class StrictColumnSlotsTest
{

    private static Expr.Call call(String text)
    {
        return (Expr.Call) CheckExpressionParser.parse(text);
    }


    @Test
    void anExcessPositionalBelongsToTheTrailingCollector()
    {
        Expr.Call printf = call("printf(\"%s %s\", AETERM, AEDECOD)");
        assertEquals("format", StrictColumnSlots.parameterName(printf, 0));
        assertEquals("args", StrictColumnSlots.parameterName(printf, 1));
        assertEquals("args", StrictColumnSlots.parameterName(printf, 2));
        assertFalse(StrictColumnSlots.isStrictColumnSlot(printf, 2), "a collector is no name slot");
    }


    @Test
    void aFunctionWithoutParametersHasNoSlotAtAnyPosition()
    {
        Expr.Call varname = call("varname(AETERM)");
        assertNull(StrictColumnSlots.parameterName(varname, 0));
        assertFalse(StrictColumnSlots.isStrictColumnSlot(varname, 0));
        assertNull(StrictColumnSlots.parameterName(call("upper(AETERM, AEDECOD)"), 1),
                "a function without a collector has no slot past its parameters");
        assertTrue(StrictColumnSlots
                .isStrictColumnSlot(call("has_mixed_emptiness_within_group(AETERM)"), 0));
    }
}
