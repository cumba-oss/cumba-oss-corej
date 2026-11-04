package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.datatable.values.DataValueBoolean;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * Review RB6 L5: {@code is_valid_duration}'s {@code negative=} flag is read as
 * {@code case_sensitive=} is — once per call through {@code Minus.operandValue}: a value of another
 * type is the rule's ERROR (D35), never a silent {@code false}, and a zero-row table reads the flag
 * as absent instead of reading row 0. Red-first: at {@code ad2ddcaf} the number {@code 1.0}
 * answered as {@code negative=false}, silently, and the zero-row flag threw
 * {@code ArrayIndexOutOfBoundsException}.
 */
class IsValidDurationNegativeFlagTest
{

    private static Object call(int rows, Vector x, Vector negative)
    {
        FunctionDescriptor d = java.util.Objects
                .requireNonNull(FunctionRegistry.descriptor("is_valid_duration"));
        return java.util.Objects.requireNonNull(d.fn()).apply(EvalRun.ofRowCount(rows),
                java.util.Arrays.asList(x, negative));
    }


    @Test
    void aNonBooleanFlagIsTheRulesError()
    {
        RuleDefinitionException e = assertThrows(RuleDefinitionException.class,
                () -> call(1, ConstVector.of("-P1D"), ConstVector.of(1.0)));
        assertTrue(e.getMessage().contains("argument 'negative' takes a boolean"), e.getMessage());
    }


    @Test
    void theFlagIsReadOncePerCallAndAZeroRowTableReadsItAbsent()
    {
        assertEquals(bits(0), call(1, ConstVector.of("-P1D"), ConstVector.of(true)));
        assertEquals(bits(), call(1, ConstVector.of("-P1D"), ConstVector.of(false)));
        Vector noRows = ComputedVector.typed(0, DataValueType.BOOLEAN,
                _ -> new DataValueBoolean(true));
        assertEquals(bits(), call(0, ConstVector.of("-P1D"), noRows));
    }


    private static BitSet bits(int... set)
    {
        BitSet b = new BitSet();
        for (int i : set)
        {
            b.set(i);
        }
        return b;
    }
}
