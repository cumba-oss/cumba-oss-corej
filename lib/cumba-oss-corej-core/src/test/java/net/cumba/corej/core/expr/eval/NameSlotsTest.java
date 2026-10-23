package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * The slot predicates of {@link NameSlots} and {@link StrictColumnSlots} as truth tables (Pack CJ-2
 * W5, the BOOLRET / RETVAL rows): a metadata accessor the registry does not know names a dataset
 * only at a VARIABLE-scope accessor's {@code dataset=} keyword, the registry lookup answers as the
 * static predicate does, a name argument that is neither a literal nor a reference is spelled
 * {@code <name>}, and a list slot is a declared list parameter of a registered function only.
 */
class NameSlotsTest
{

    private static Expr.Call call(String text)
    {
        return (Expr.Call) CheckExpressionParser.parse(text);
    }


    @Test
    void anUnregisteredAccessorNamesADatasetOnlyAtAVariableAccessorsDatasetKeyword()
    {
        Expr.Call variable = call("var_label(\"AETERM\", dataset=\"AE\")");
        assertTrue(NameSlots.isNameSlot(variable, "dataset"));
        assertTrue(NameSlots.REGISTRY.isNameSlot(variable, "dataset"), "the registry lookup");
        assertFalse(NameSlots.isNameSlot(variable, "level"), "another keyword");
        assertFalse(NameSlots.REGISTRY.isNameSlot(variable, "level"));
        assertFalse(NameSlots.isNameSlot(call("ds_label(dataset=\"AE\")"), "dataset"),
                "a dataset-scope accessor");
        assertFalse(NameSlots.isNameSlot(call("no_such_function(dataset=\"AE\")"), "dataset"),
                "a call nothing knows");
    }


    @Test
    void aNameArgumentIsSpelledAsWrittenOrAsAPlaceholder()
    {
        assertEquals("\"AETERM\"",
                NameSlots.spelledName(CheckExpressionParser.parse("\"AETERM\"")));
        assertEquals("\"AETERM\"", NameSlots.spelledName(CheckExpressionParser.parse("AETERM")));
        assertEquals("$n", NameSlots.spelledName(CheckExpressionParser.parse("$n")));
        assertEquals("<name>", NameSlots.spelledName(CheckExpressionParser.parse("upper(AETERM)")));
    }


    @Test
    void aListSlotIsADeclaredListParameterOfARegisteredFunction()
    {
        Expr.Call sorted = call("is_sorted_by(SESEQ, by=[SESTDTC], within=USUBJID)");
        assertTrue(StrictColumnSlots.isListSlot(sorted, "by"));
        assertFalse(StrictColumnSlots.isListSlot(sorted, "target"), "a single-column slot");
        assertFalse(StrictColumnSlots.isListSlot(sorted, "no_such_parameter"));
        assertFalse(StrictColumnSlots.isListSlot(call("no_such_function(by=[X])"), "by"));
    }


    /**
     * The parameter a positional binds to (Pack CJ-2 W6, the W0-undecided row of
     * {@code parameterAt}): an excess positional belongs to a trailing collector, and to no
     * parameter of a descriptor without one — never to its last parameter.
     */
    @Test
    void anExcessPositionalBindsToACollectorOnly()
    {
        FunctionDescriptor printf = java.util.Objects
                .requireNonNull(FunctionRegistry.descriptor("printf"));
        assertEquals("args",
                java.util.Objects.requireNonNull(NameSlots.parameterAt(printf, 3)).name());
        FunctionDescriptor upper = java.util.Objects
                .requireNonNull(FunctionRegistry.descriptor("upper"));
        assertEquals("x", java.util.Objects.requireNonNull(NameSlots.parameterAt(upper, 0)).name());
        org.junit.jupiter.api.Assertions.assertNull(NameSlots.parameterAt(upper, 1));
    }
}
