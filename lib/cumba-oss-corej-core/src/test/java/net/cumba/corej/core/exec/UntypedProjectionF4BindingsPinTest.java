package net.cumba.corej.core.exec;

import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.invoke;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.rows;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.unchecked;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.UntypedProjectionPins;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.datatable.values.DataValueDouble;
import net.cumba.datatable.values.DataValueString;
import org.junit.jupiter.api.Test;

/**
 * ⭐ {@code PLAN-retire-untyped-resolved-view} F4 — <b>bindings and {@code $} values</b>: the
 * uniformity check of a dataset-level binding ({@code BindingValue.requireUniform}), its hand-over
 * value ({@code BindingValue.firstValue}, residue (4) of NF §1 — a missing hands over {@code null},
 * RV-Q3 (ii)) and {@code RuleRunner}'s substituted operand cell. Roster recorded at
 * {@code cumba-corej} {@code d275606e}.
 *
 * <p>
 * {@code requireUniform} is pinned over row PAIRS, the hazards of section 2.1 among them: a
 * computed (payload) vector over two equal rows (a derived cell has identity {@code equals}), two
 * DOUBLE cells whose cleaned text is equal but whose raw doubles differ ({@code DataValueDouble}
 * compares the raw double — the equal text is asserted first), a missing row against a present row
 * spelling the marker {@code "."} (a gate-less text compare reads them uniform), missing rows of
 * the same and of different kinds, and payloads of different Java types with equal text. ⚑ Not
 * reached at unit level: {@code ExprCompiler.boundConditionPlan} and {@code datasetLevelFlagPlan}
 * (a compiled plan's own lambdas) — their evidence is their suites and the findings snapshot.
 * </p>
 */
class UntypedProjectionF4BindingsPinTest
{

    private static final Map<String, Object> SHAPES = UntypedProjectionPins.shapes();

    private static final DataValueDouble NEAR_42 = new DataValueDouble(42.000000000001);

    @Test
    void theNearDoublePairHasEqualTextAndDifferentRawDoubles()
    {
        assertEquals("42", NEAR_42.getValueAsString());
        assertNotEquals(new DataValueDouble(42.0), NEAR_42,
                "DataValueDouble compares the raw double");
    }


    @Test
    void theBindingReadersKeepTheirAnswers() throws Exception
    {
        UntypedProjectionPins pins = new UntypedProjectionPins("F4Bindings");
        BindingValue binding = new BindingValue(
                new CompiledBinding("b", CheckExpressionParser.parse("1"), List.of(), null));
        Object[][] pairs =
        {
                {
                        "s:abc", "s:abc"
                },
                {
                        "n:42.0", "n:42.0"
                },
                {
                        "l:[a, b]", "l:[a, b]"
                },
                {
                        "b:true", "b:true"
                },
                {
                        "cD:42", "cD:42"
                },
                {
                        "cD:42", NEAR_42
                },
                {
                        "MIS", "cS:."
                },
                {
                        "cS:.", "MIS"
                },
                {
                        "MIS", "MIS"
                },
                {
                        ".A", "MIS"
                },
                {
                        ".A", ".A"
                },
                {
                        "NaN", ".A"
                },
                {
                        "cD:42", "n:42.0"
                },
                {
                        "cS:abc", "s:abc"
                },
                {
                        "b:true", "cB:true"
                },
                {
                        "cL:2020", "n:2020L"
                },
                {
                        "s:.", "cS:."
                },
                {
                        "n:42.0", "s:abc"
                },
                {
                        "cS:", "MIS"
                }
        };
        for (Object[] pair : pairs)
        {
            Object a = shape(pair[0]);
            Object b = shape(pair[1]);
            Vector v = rows(a, b);
            pins.line("BindingValue.requireUniform", label(pair[0]) + " , " + label(pair[1]),
                    () -> unchecked(() ->
                    {
                        invoke(BindingValue.class, "requireUniform", new Class<?>[]
                        {
                                Vector.class, int.class
                        }, binding, v, 2);
                        return "uniform";
                    }));
        }
        pins.each("BindingValue.firstValue", v -> BindingValue.firstValue(v, 1));
        pins.line("BindingValue.firstValue", "zero-row:s:abc",
                () -> BindingValue.firstValue(rows("abc"), 0));
        pins.each("RuleRunner.operandCell",
                v -> unchecked(() -> invoke(RuleRunner.class, "operandCell", new Class<?>[]
                {
                        String.class, Vector.class, long.class, int.class
                }, null, "AETERM", v, 0L, 1)));
        pins.line("RuleRunner.operandCell", "row:cS:abc,two rows",
                () -> unchecked(() -> invoke(RuleRunner.class, "operandCell", new Class<?>[]
                {
                        String.class, Vector.class, long.class, int.class
                }, null, "AETERM", rows(new DataValueString("abc"), new DataValueString("d")), 1L,
                        2)));
        pins.assertGolden();
    }


    private static Object shape(Object key)
    {
        return key instanceof String name ? SHAPES.get(name) : key;
    }


    private static String label(Object key)
    {
        return key instanceof String name ? name : "cD:42.000000000001";
    }
}
