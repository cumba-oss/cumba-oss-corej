package net.cumba.corej.core.expr.convert;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Map;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * {@link BindingInliner#inlineNameSlotBinding}'s sort-key arm (EL4) moves a sort-key-list binding
 * into a {@code by=} argument only where the function declares {@code by} a sort-key slot: the same
 * {@code by=$order} written at a function without such a parameter keeps its reference.
 */
class BindingInlinerSortKeySlotTest
{

    private static final Map<String, Expr> BOUND = Map.of("$order",
            CheckExpressionParser.parse("[asc(AESEQ), desc(AESTDTC)]"));

    private static Expr.Call call(String text)
    {
        return (Expr.Call) CheckExpressionParser.parse(text);
    }


    /** The control: {@code is_last_in_group}'s {@code by=} takes the binding written in place. */
    @Test
    void aSortKeySlotTakesTheBindingInPlace()
    {
        Expr.Call inlined = BindingInliner
                .inlineNameSlotBinding(call("is_last_in_group(group=[USUBJID], by=$order)"), BOUND);
        assertEquals(BOUND.get("$order"), inlined.kwargs().get("by"));
    }


    /**
     * A {@code by=} at a registered function without a sort-key {@code by} parameter, and at an
     * unregistered name, is no sort-key slot: the call is handed back unchanged.
     */
    @Test
    void aByKeywordElsewhereIsNoSortKeySlot()
    {
        Expr.Call upper = call("upper(AETERM, by=$order)");
        assertSame(upper, BindingInliner.inlineNameSlotBinding(upper, BOUND));
        Expr.Call unknown = call("no_such_function(AETERM, by=$order)");
        assertSame(unknown, BindingInliner.inlineNameSlotBinding(unknown, BOUND));
    }
}
