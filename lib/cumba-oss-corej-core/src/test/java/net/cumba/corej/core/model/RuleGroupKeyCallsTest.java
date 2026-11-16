package net.cumba.corej.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.datatable.report.Severity;
import org.junit.jupiter.api.Test;

/**
 * {@link Rule#groupKeyCalls()} ({@code PLAN-structural-group-key-check}, QK16 / QK19): every call
 * naming both {@code domain=} and {@code group=} is found wherever it sits — the bindings, the
 * Check, the level expressions, the Precondition, nested in a call's arguments or keywords, in a
 * comparison, an {@code or}, a {@code not} or a list literal — in walk order; the result is
 * memoised while the compiled expressions are the same instances and re-derived when one changes.
 */
class RuleGroupKeyCallsTest
{

    /** A grouped call over dataset {@code aDomain}. */
    private static String grouped(String aDomain)
    {
        return "record_count(domain=\"" + aDomain + "\", group=[USUBJID])";
    }


    private static Expr parse(String aSource)
    {
        return CheckExpressionParser.parse(aSource);
    }


    /** The {@code domain=} of each grouped call, in order. */
    private static List<String> domains(Rule aRule)
    {
        return aRule.groupKeyCalls().stream()
                .map(c -> String.valueOf(((Expr.Lit) c.kwargs().get("domain")).value())).toList();
    }


    private static Rule rule()
    {
        Rule rule = new Rule();
        rule.setCompiledBindings(
                List.of(new CompiledBinding("$b", parse(grouped("B1")), List.of(), null)));
        rule.setCheckExpr(parse("max_of(" + grouped("ARG") + ") > 0 and record_count(domain=\"DM\","
                + " filter=(" + grouped("KW") + " > 1)) > 0 and (AESEQ == 1 or " + grouped("OR")
                + " > 0) and not (" + grouped("NOT") + " > 0) and AETERM in [" + grouped("LIST")
                + ", \"A\"]"));
        Map<Severity, Expr> levels = new LinkedHashMap<>();
        levels.put(Severity.WARNING, parse(grouped("LEVEL") + " > 0"));
        rule.setCheckLevelExprs(levels);
        rule.setPreconditionExpr(parse(grouped("PRE") + " > 0"));
        return rule;
    }


    /** Every place and every nesting shape is walked, in walk order. */
    @Test
    void everyGroupedCallIsFoundInWalkOrder()
    {
        assertEquals(List.of("B1", "ARG", "KW", "OR", "NOT", "LIST", "LEVEL", "PRE"),
                domains(rule()));
    }


    /** A call naming only one of the two keywords is no grouped call. */
    @Test
    void aCallWithoutBothKeywordsIsNotOne()
    {
        Rule rule = new Rule();
        rule.setCheckExpr(parse(
                "record_count(domain=\"DM\") > 0 and record_count(group=[USUBJID])" + " > 0"));
        assertEquals(List.of(), rule.groupKeyCalls());
    }


    /**
     * Memoised while the compiled expressions are the same instances; re-derived when the Check,
     * the levels or the bindings are replaced (a specialised copy's).
     */
    @Test
    void theResultIsMemoisedPerCompiledExpressions()
    {
        Rule rule = rule();
        List<Expr.Call> first = rule.groupKeyCalls();
        assertSame(first, rule.groupKeyCalls(), "memoised");

        rule.setCheckExpr(parse(grouped("NEW") + " > 0"));
        assertEquals(List.of("B1", "NEW", "LEVEL", "PRE"), domains(rule), "a new Check");

        List<Expr.Call> second = rule.groupKeyCalls();
        rule.setCheckLevelExprs(Map.of(Severity.ERROR, parse(grouped("LV2") + " > 0")));
        assertNotSame(second, rule.groupKeyCalls());
        assertEquals(List.of("B1", "NEW", "LV2", "PRE"), domains(rule), "new levels");

        rule.setCompiledBindings(List.of());
        assertEquals(List.of("NEW", "LV2", "PRE"), domains(rule), "new bindings");
    }
}
