package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.typed.ExprType;
import org.junit.jupiter.api.Test;

/**
 * {@link FunctionDescriptor#perRowWhenBound} and {@link FunctionDescriptor#aggregateAt}
 * ({@code PLAN-corej-engine-sdtm-increment-gaps} ENG-D11): an aggregate that turns per-row when its
 * declared optional parameter is bound, by name or by position, and only then; the declaration is
 * refused on anything but an aggregate's optional, non-collector parameter, and every copy keeps
 * it.
 */
class FunctionDescriptorPerRowWhenBoundTest
{

    private static final EvalFunction FN = (run, args) -> ConstVector.of("x");

    private static final FunctionDescriptor AGG = new FunctionDescriptor("f",
            List.of(Parameter.required("a", ExprType.Primitive.STRING),
                    Parameter.optional("b", ExprType.Primitive.STRING),
                    Parameter.optional("row", ExprType.Primitive.COLUMN_REFERENCE)),
            FunctionKind.VALUE, FN).aggregating();

    @Test
    void theCallIsAnAggregateUnlessTheRowParameterIsBound()
    {
        FunctionDescriptor d = AGG.perRowWhenBound("row");
        assertEquals("row", d.rowParameter());
        assertTrue(d.aggregate());
        assertTrue(d.aggregateAt(call(1, Map.of())), "unbound");
        assertTrue(d.aggregateAt(call(2, Map.of())), "another optional bound by position");
        assertTrue(d.aggregateAt(call(1, Map.of("b", lit()))), "another optional bound by name");
        assertFalse(d.aggregateAt(call(1, Map.of("row", lit()))), "bound by name");
        assertFalse(d.aggregateAt(call(3, Map.of())), "bound by position");
    }


    @Test
    void withoutARowParameterTheFlagDecidesAlone()
    {
        assertNull(AGG.rowParameter());
        assertTrue(AGG.aggregateAt(call(3, Map.of())));
        FunctionDescriptor plain = new FunctionDescriptor("g", AGG.parameters(), FunctionKind.VALUE,
                FN);
        assertFalse(plain.aggregateAt(call(1, Map.of())));
    }


    @Test
    void everyCopyKeepsTheRowParameter()
    {
        FunctionDescriptor d = AGG.perRowWhenBound("row").withProvider(ProviderNeed.LIBRARY);
        assertEquals("row", d.rowParameter());
        assertEquals(ProviderNeed.LIBRARY, d.provider());
        assertFalse(d.aggregateAt(call(1, Map.of("row", lit()))));
    }


    @Test
    void onlyAnAggregatesOptionalNonCollectorParameterQualifies()
    {
        FunctionDescriptor plain = new FunctionDescriptor("g", AGG.parameters(), FunctionKind.VALUE,
                FN);
        assertThrows(IllegalArgumentException.class, () -> plain.perRowWhenBound("row"),
                "not an aggregate");
        assertThrows(IllegalArgumentException.class, () -> AGG.perRowWhenBound("a"), "required");
        assertThrows(IllegalArgumentException.class, () -> AGG.perRowWhenBound("nope"), "unknown");
        FunctionDescriptor collecting = new FunctionDescriptor("h",
                List.of(Parameter.collector("xs", new ExprType.ListOf(ExprType.Primitive.STRING))),
                FunctionKind.VALUE, FN).aggregating();
        assertThrows(IllegalArgumentException.class, () -> collecting.perRowWhenBound("xs"),
                "a collector");
        // the canonical constructor holds the same line
        assertThrows(
                IllegalArgumentException.class, () -> new FunctionDescriptor("f", AGG.parameters(),
                        FunctionKind.VALUE, FN, null, true, false, false, false, "nope"),
                "an undeclared row parameter");
        assertThrows(
                IllegalArgumentException.class, () -> new FunctionDescriptor("f", AGG.parameters(),
                        FunctionKind.VALUE, FN, null, true, false, false, false, "a"),
                "a required row parameter");
    }


    private static Expr lit()
    {
        return new Expr.Lit(Expr.LitKind.STRING, "v");
    }


    private static Expr.Call call(int aPositionals, Map<String, Expr> aNamed)
    {
        List<Expr> args = java.util.stream.IntStream.range(0, aPositionals).mapToObj(_ -> lit())
                .toList();
        return new Expr.Call("f", args, aNamed);
    }
}
