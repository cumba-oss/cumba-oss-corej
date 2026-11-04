package net.cumba.corej.core.exec;

import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.constant;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.invoke;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.type;
import static net.cumba.corej.core.expr.eval.UntypedProjectionPins.unchecked;

import java.util.List;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.DynamicColumnRead;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.NativeExprEvaluator;
import net.cumba.corej.core.expr.eval.TypedValue;
import net.cumba.corej.core.expr.eval.UntypedProjectionPins;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * ⭐ {@code PLAN-retire-untyped-resolved-view} F5 — <b>names and text</b>: a value used as a column
 * NAME ({@code find_vars}, {@code colref}, computed {@code var_exists}, the qualifier flag of
 * {@code referenced_dataset_variables}) or as TEXT (the text functions' reads, interning). The
 * hazard is silent: a missed missing gate before a text read renders the marker ({@code .},
 * {@code .A}) as a present text, and a missing then names a column spelled {@code "."} — so the
 * fixture table HAS a column {@code "."} (and {@code "abc"}, {@code "42"}: a cell-sourced number
 * names the column its text spells). Every site is driven with every shape in both vector forms;
 * roster recorded at {@code cumba-corej} {@code d275606e}. Each of the twelve sites carries its own
 * sensitivity arm (RV-Q1 (c)), recorded in the plan's status file.
 */
class UntypedProjectionF5NamesAndTextPinTest
{

    private static IDataTable table()
    {
        return RealTableFixture.of("T").str("abc", "x").str("42", "y").str(".", "z").str(".A", "w")
                .build();
    }


    private static EvalRun run(IDataTable t)
    {
        return EvalRun.fullRange(EvaluationContext.builder().table(t)
                .datasetResolver(name -> "T".equalsIgnoreCase(name) ? t : null).build());
    }


    @Test
    void theNameAndTextReadersKeepTheirAnswers() throws Exception
    {
        UntypedProjectionPins pins = new UntypedProjectionPins("F5NamesAndText");
        EvalRun one = run(table());
        for (boolean literal : new boolean[]
        {
                false, true
        })
        {
            pins.each("FindVars.evaluate[literal=" + literal + "]",
                    v -> FindVars.evaluate(one, v, literal));
            pins.each("DynamicColumnRead.vector[literal=" + literal + "]",
                    v -> DynamicColumnRead.vector(one, v, false, literal));
        }
        pins.each("ReferencedDatasetVariables.evaluate[flag]",
                v -> ReferencedDatasetVariables.evaluate(one, List.of(constant("T"), v)));
        Class<?> computed = type("net.cumba.corej.core.expr.eval.ComputedVector");
        pins.eachCarrier("ComputedVector.canonical",
                tv -> unchecked(() -> invoke(computed, "canonical", new Class<?>[]
                {
                        TypedValue.class
                }, null, tv)));
        Class<?> intern = type("net.cumba.corej.core.expr.eval.InternKey");
        pins.eachCarrier("InternKey.of",
                tv -> unchecked(() -> String.valueOf(invoke(intern, "of", new Class<?>[]
                {
                        TypedValue.class
                }, null, tv))));
        Class<?> text = type("net.cumba.corej.core.expr.eval.TextFunctions");
        for (String reader : new String[]
        {
                "text", "number", "integral"
        })
        {
            pins.eachCarrier("TextFunctions." + reader,
                    tv -> unchecked(() -> invoke(text, reader, new Class<?>[]
                    {
                            TypedValue.class
                    }, null, tv)));
        }
        // computed var_exists (ExprCompiler.compileComputedExists): the name is a computed value
        // per row — a text cell, a missing cell, a numeric cell, a payload text (the numeric
        // missing is MIS's double, not a raw null: the OSS DOUBLE buffer refuses a raw null)
        IDataTable rows = RealTableFixture.of("T").str("S", "abc", ".", "", null, "42")
                .dbl("N", 42.0, MissingValue.MIS.asDouble(), 123456789012345.0, 0.0, 2020.0)
                .str("abc", "x", "x", "x", "x", "x").str("42", "y", "y", "y", "y", "y")
                .str(".", "z", "z", "z", "z", "z").build();
        EvaluationContext ctx = EvaluationContext.builder().table(rows).build();
        for (String e : new String[]
        {
                "var_exists(colref(\"S\"))", "var_exists(colref(\"N\"))", "var_exists(upper(S))",
                "var_exists(concat(\"\", S))", "not var_exists(colref(\"S\"))"
        })
        {
            pins.line("ExprCompiler.compileComputedExists", e,
                    () -> NativeExprEvaluator.evaluate(CheckExpressionParser.parse(e), ctx));
        }
        pins.assertGolden();
    }
}
