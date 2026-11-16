package net.cumba.corej.core.expr.eval;

import static net.cumba.corej.core.NoCheckAssertions.NEUTRAL_CHECK;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import net.cumba.corej.core.ExprNesting;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;

/**
 * {@link ListOperandLevel}'s load-time judgements at their edges: a {@code $}-reference whose
 * binding is undeclared or whose domain is not installed yet, a binding hop chain exactly as long
 * as the binding count, a cyclic binding chain (bounded, never a list), and a set operator's
 * per-call flag written positionally.
 */
class ListOperandLevelEdgesTest
{

    private static final String WHERE = "the Check";

    private static Expr parse(String text)
    {
        return CheckExpressionParser.parse(text);
    }


    /** A rule with the given bindings ({@code name}, {@code expression} pairs). */
    private static Rule rule(String... aBindings) throws IOException
    {
        StringBuilder bindings = new StringBuilder();
        for (int i = 0; i < aBindings.length; i += 2)
        {
            bindings.append(i > 0 ? "," : "").append("{\"name\":\"").append(aBindings[i])
                    .append("\",\"expression\":\"").append(ExprNesting.json(aBindings[i + 1]))
                    .append("\"}");
        }
        String json = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"T-LOLE\"},\"Bindings\":[" + bindings
                + "],\"Check\":{\"expression\":\"" + ExprNesting.json(NEUTRAL_CHECK) + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[]}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("x");
        assertNotNull(rule, "the fixture must bind");
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    /** Strips the rule's installed binding domains (the loader's pre-install state). */
    private static void stripDomains(Rule aRule)
    {
        aRule.setCompiledBindings(aRule.bindingOrder().stream()
                .map(b -> new CompiledBinding(b.name(), b.expression(), b.predecessors(), null))
                .toList());
    }


    /**
     * A {@code $}-reference no binding defines is judged by its expression's scan (a dataset-level
     * name), never by a binding it does not have: neither level predicate needs a cursor for it,
     * and a set function reading it files no refusal.
     */
    @Test
    void anUndeclaredReferenceIsJudgedByTheScan() throws IOException
    {
        Rule rule = rule("$d", "[\"A\"]");
        assertFalse(ListOperandLevel.needsCursor(parse("$nope"), rule));
        assertFalse(ListOperandLevel.readsRowCursor(parse("$nope"), rule));
        assertEquals(List.of(),
                ListOperandLevel.refusals((Expr.Call) parse("minus($nope, [\"B\"])"), rule, WHERE));
    }


    /**
     * A binding whose domain is not installed yet is judged by the domain its expression derives,
     * not by {@link CompiledBinding#needsCursor()}'s conservative {@code true}: a dataset-level
     * list literal is no refusal of {@code minus}, a per-row column read is; and the row-cursor
     * predicate answers the derived domain the same way.
     */
    @Test
    void aBindingWithoutAnInstalledDomainIsJudgedByItsDerivedDomain() throws IOException
    {
        Rule rule = rule("$d", "[\"A\"]", "$p", "FLAG");
        boolean installedD = ListOperandLevel.needsCursor(parse("$d"), rule);
        boolean installedP = ListOperandLevel.needsCursor(parse("$p"), rule);
        assertFalse(installedD);
        assertTrue(installedP);
        stripDomains(rule);
        assertNull(rule.compiledBinding("$d").domain(), "the fixture strips the domain");
        assertTrue(rule.compiledBinding("$d").needsCursor(), "the binding's own answer is TRUE");
        assertEquals(installedD, ListOperandLevel.needsCursor(parse("$d"), rule));
        assertEquals(installedP, ListOperandLevel.needsCursor(parse("$p"), rule));
        assertEquals(List.of(),
                ListOperandLevel.refusals((Expr.Call) parse("minus($d, [\"B\"])"), rule, WHERE));
        assertFalse(ListOperandLevel.readsRowCursor(parse("$d"), rule));
        assertTrue(ListOperandLevel.readsRowCursor(parse("$p"), rule));
    }


    /**
     * A bare word is a column read (F14), judged by the scan even where a binding carries the same
     * name behind its {@code $} (a binding name is always a {@code $}-variable, PF-cumba-corej
     * round 4): only a {@code $}-reference reads a binding's installed domain. The binding
     * {@code $FLAG} holds a dataset-level list; the column {@code FLAG} is read per row.
     */
    @Test
    void aBareColumnIsNoBindingReadEvenUnderABindingsName() throws IOException
    {
        Rule rule = rule("$FLAG", "[\"A\"]");
        assertNotNull(rule.compiledBinding("$FLAG"));
        assertFalse(rule.compiledBinding("$FLAG").needsCursor(), "the binding is dataset level");
        assertTrue(ListOperandLevel.needsCursor(parse("FLAG"), rule), "the column is per row");
        assertTrue(ListOperandLevel.readsRowCursor(parse("FLAG"), rule));
    }


    /**
     * A list binding one hop away in a rule with exactly ONE binding is a list by shape: the hop
     * count equals the binding count and is still followed, so the per-row list member of
     * {@code is_unique_set} is the list refusal.
     */
    @Test
    void aListBindingAsTheOnlyBindingIsAListMember() throws IOException
    {
        Rule rule = rule("$l", "split_by(FLAG, \",\")");
        assertEquals(1, rule.getCompiledBindings().size());
        assertEquals(
                ListOperandLevel.valueMemberListRefusal("is_unique_set", "members", WHERE,
                        parse("$l")),
                ListOperandLevel.firstRefusal(parse("is_unique_set([USUBJID, $l])"), rule, WHERE));
    }


    /**
     * A cyclic binding chain ({@code $a → $b → $a}, a shape the loader refuses elsewhere) is
     * bounded by the binding count and judged no list: the per-row value member is admitted, no
     * refusal, and the walk ends. Bounded.
     */
    @Test
    void aCyclicBindingChainIsBoundedAndNoList() throws IOException
    {
        Rule rule = rule("$p", "FLAG");
        var perRow = rule.compiledBinding("$p").domain();
        assertNotNull(perRow);
        rule.setCompiledBindings(List.of(new CompiledBinding("$a", parse("$b"), List.of(), perRow),
                new CompiledBinding("$b", parse("$a"), List.of(), perRow)));
        assertTrue(ListOperandLevel.readsRowCursor(parse("$a"), rule));
        String refusal = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> ListOperandLevel
                .firstRefusal(parse("is_unique_set([USUBJID, $a])"), rule, WHERE));
        assertNull(refusal, "a cycle never reaches a list");
    }


    /**
     * A set operator's per-call flag ({@code contains_all}'s {@code case_sensitive}) written
     * POSITIONALLY is judged like the keyword: a per-row value there is the parameter refusal.
     */
    @Test
    void aPerRowFlagOfASetOperatorIsRefusedPositionally() throws IOException
    {
        Rule rule = rule("$p", "FLAG");
        List<Parameter> params = FunctionRegistry.descriptor("contains_all").parameters();
        int flag = -1;
        for (int i = 0; i < params.size(); i++)
        {
            if (CaseFold.CASE_SENSITIVE_PARAMETER.equals(params.get(i).name()))
            {
                flag = i;
            }
        }
        assertEquals(2, flag, params::toString);
        Expr perRow = parse("$p");
        List<String> positional = ListOperandLevel
                .refusals((Expr.Call) parse("contains_all(AETERM, [\"a\"], $p)"), rule, WHERE);
        assertEquals(List.of(ListOperandLevel.parameterRefusal("contains_all",
                CaseFold.CASE_SENSITIVE_PARAMETER, WHERE, perRow)), positional);
        assertEquals(positional,
                ListOperandLevel.refusals(
                        (Expr.Call) parse("contains_all(AETERM, [\"a\"], case_sensitive=$p)"), rule,
                        WHERE));
    }
}
