package net.cumba.corej.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.typed.ExprType;
import net.cumba.datatable.report.Severity;
import org.junit.jupiter.api.Test;

/**
 * {@link Rule#operandForms()} and {@link Rule#staticBindingTypes()} are memoised on the IDENTITY of
 * what they derive from: a read after that input was replaced re-derives, it never answers the
 * stale memo; an unchanged input answers the memo itself.
 */
class RuleMemoTest
{

    private static String unitOf(Rule rule)
    {
        Expr.Call form = (Expr.Call) rule.operandForms().get("variable_max_size");
        return String.valueOf(((Expr.Lit) form.kwargs().get("unit")).value());
    }


    @Test
    void theOperandFormsFollowReplacedCheckLevels()
    {
        Rule rule = new Rule();
        rule.setCheckExpr(
                CheckExpressionParser.parse("max_value_length(variable_name, unit=\"bytes\") > 4"));
        assertEquals("bytes", unitOf(rule));
        assertSame(rule.operandForms(), rule.operandForms(), "an unchanged Check reads the memo");
        rule.setCheckLevelExprs(Map.of(Severity.ERROR, CheckExpressionParser
                .parse("max_value_length(variable_name, unit=\"chars\") > 4")));
        assertEquals("chars", unitOf(rule), "the level expressions replaced: re-derived");
        rule.setCheckLevelExprs(Map.of(Severity.ERROR, CheckExpressionParser
                .parse("max_value_length(variable_name, unit=\"bytes\") > 9")));
        assertEquals("bytes", unitOf(rule), "replaced again: re-derived again");
    }


    @Test
    void theStaticBindingTypesFollowReplacedBindings()
    {
        Rule rule = new Rule();
        rule.setCompiledBindings(List
                .of(new CompiledBinding("$x", CheckExpressionParser.parse("1"), List.of(), null)));
        assertEquals(ExprType.Primitive.NUMBER, rule.staticBindingTypes().get("$x"));
        assertSame(rule.staticBindingTypes(), rule.staticBindingTypes(),
                "unchanged bindings read the memo");
        rule.setCompiledBindings(List.of(
                new CompiledBinding("$x", CheckExpressionParser.parse("\"a\""), List.of(), null)));
        assertEquals(ExprType.Primitive.STRING, rule.staticBindingTypes().get("$x"),
                "the bindings replaced: re-derived");
    }
}
