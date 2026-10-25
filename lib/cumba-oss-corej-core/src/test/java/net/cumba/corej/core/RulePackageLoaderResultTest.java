package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.util.List;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.Domain;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * What the loader leaves on a rule, asserted whole (CJ-2 W5): the compiled bindings' re-derived
 * domain, the Precondition tier {@link RulePackageLoader#installEngineInternalPrecondition} writes
 * (which gates become a broadcast verdict, which are refused, and clearing it), the expansion ×
 * cursor gate standing down for an injected availability gate, and the type-suffix gate on the
 * {@code Any} facet.
 */
class RulePackageLoaderResultTest
{

    private static final String ID = "T-RESULT";

    /** A hand-built rule carrying only its id, {@code check} and a message. */
    private static Rule bare(String check)
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId(ID);
        rule.setCore(core);
        rule.setCheck(new CheckConditionExpression(CheckExpressionParser.parse(check), check));
        Outcome outcome = new Outcome();
        outcome.setMessage("m");
        rule.setOutcome(outcome);
        return rule;
    }


    private static Rule load(String members) throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString("{\"rules\":{\"x\":{" + members + "}}}")
                .getRules().get("x");
        assertNotNull(rule);
        return rule;
    }

    // ------------------------------------------------------------------
    // installCompiledBindings
    // ------------------------------------------------------------------


    /**
     * A compiled binding's domain is re-derived from the expression it carries now, never kept from
     * what it carried before (an expanded or re-installed rule): {@code AESEQ} reads a row.
     */
    @Test
    void aCompiledBindingsDomainIsRederivedFromItsExpression()
    {
        Rule rule = bare("$x == 1");
        rule.setCompiledBindings(List.of(new CompiledBinding("$x",
                CheckExpressionParser.parse("AESEQ"), List.of(), Domain.DATASET)));
        RulePackageLoader.installNativeExpr(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        List<CompiledBinding> installed = rule.getCompiledBindings();
        assertNotNull(installed);
        assertEquals(List.of("$x"), installed.stream().map(CompiledBinding::name).toList());
        assertEquals(Domain.ROW, installed.get(0).domain());
    }

    // ------------------------------------------------------------------
    // installEngineInternalPrecondition / raisePrecondition
    // ------------------------------------------------------------------


    /** A loaded rule with {@code precondition} installed on the engine-internal tier. */
    private static Rule withPrecondition(@Nullable String precondition)
    {
        Rule rule = bare("AESEQ > 0");
        RulePackageLoader.installNativeExpr(rule);
        assertNull(rule.getLoadError(), "fixture: " + rule.getLoadError());
        RulePackageLoader.installEngineInternalPrecondition(rule,
                precondition == null ? null
                        : new CheckConditionExpression(CheckExpressionParser.parse(precondition),
                                precondition));
        return rule;
    }


    private static @Nullable String nativePrecondition(Rule rule)
    {
        Expr expr = rule.getPreconditionExpr();
        return expr == null ? null : ExpressionPrinter.print(expr);
    }


    /**
     * CJ-2 C20: a comparison is no broadcast gate — not of two dataset facts, not of a verdict and
     * a BOOL literal, not of a verdict and a per-row condition. Since gate R8 the only Precondition
     * a loaded rule carries is the engine-written availability gate (an AND of
     * {@code library_available()} / {@code dictionary_available(t)} / {@code available(<call>)}),
     * so the former comparison arms of {@code isBroadcastVerdictExpr} served only this seam; the
     * gate shapes themselves stay native ({@link #anAvailabilityGateIsInstalledNatively}).
     */
    @Test
    void aComparisonIsNoBroadcastGate()
    {
        for (String comparison : List.of("record_count() > 0", "var_exists(AETERM) == true",
                "var_exists(AETERM) != false", "(AESEQ > 1) == var_exists(AETERM)"))
        {
            Rule rule = withPrecondition(comparison);
            assertNull(rule.getLoadError(), comparison + ": " + rule.getLoadError());
            assertNull(nativePrecondition(rule), comparison);
        }
    }


    /** The engine-written gate shape is a broadcast verdict, installed natively. */
    @Test
    void anAvailabilityGateIsInstalledNatively()
    {
        assertEquals("library_available() and var_exists(AETERM)",
                nativePrecondition(withPrecondition("library_available() and var_exists(AETERM)")));
    }


    /**
     * {@code raisePrecondition}: a definitionally invalid Precondition (the retired generic
     * {@code exists}) is the rule's load error, never a propagating throw.
     */
    @Test
    void aDefinitionallyInvalidPreconditionIsALoadError()
    {
        Rule rule = withPrecondition("exists(AESEQ)");
        assertEquals("the generic presence operator 'exists' was retired — spell the fact the rule"
                + " means: var_exists(X) / var_not_exists(X) for column presence, ds_exists(X) /"
                + " ds_not_exists(X) for dataset presence", rule.getLoadError());
        assertNull(nativePrecondition(rule));
    }


    /** Installing {@code null} clears the tier — the native form included. */
    @Test
    void installingNoPreconditionClearsTheNativeForm()
    {
        Rule rule = withPrecondition("var_exists(AETERM)");
        assertEquals("var_exists(AETERM)", nativePrecondition(rule));
        RulePackageLoader.installEngineInternalPrecondition(rule, null);
        assertNull(rule.getPrecondition());
        assertNull(nativePrecondition(rule));
    }

    // ------------------------------------------------------------------
    // checkExpansionAndCursorAreExclusive / preconditionReadsCursor
    // ------------------------------------------------------------------


    /**
     * An {@code all_variables} expansion over a Check without the cursor loads, even when the
     * loader injected an availability gate into its Precondition: the gate reads no cursor.
     */
    @Test
    void anInjectedGateDoesNotMakeAnExpansionACursorRule() throws IOException
    {
        Rule rule = load("\"Core\":{\"Id\":\"" + ID + "\"},\"Outcome\":{\"Message\":\"m\"},"
                + "\"Expansion\":[{\"token\":\"&V&\",\"over\":\"all_variables\"}],"
                + "\"Check\":{\"expression\":\"domain_is_custom() == false and not empty(&V&)\"}");
        assertNull(rule.getLoadError(), rule.getLoadError());
        CheckConditionExpression gate = (CheckConditionExpression) rule.getPrecondition();
        assertNotNull(gate, "the loader injects the availability gate");
        assertEquals("library_available() and available(domain_is_custom())", gate.source());
    }

    // ------------------------------------------------------------------
    // checkTypeSuffixes
    // ------------------------------------------------------------------


    /** A malformed type suffix is refused in an {@code Any} group as in {@code All}. */
    @Test
    void aMalformedTypeSuffixInAnAnyGroupIsALoadError() throws IOException
    {
        Rule rule = load("\"Core\":{\"Id\":\"" + ID + "\"},\"Sensitivity\":\"Record\","
                + "\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]},"
                + "\"Requirements\":{\"Variables\":{\"Any\":[[\"AESEQ:Q\",\"AETERM\"]]}},"
                + "\"Check\":{\"expression\":\"not empty(USUBJID)\"}");
        assertEquals("[" + ID + "] Requirements.Variables.Any entry 'AESEQ:Q' has a malformed type"
                + " suffix — the legal tags are N, C, Num, Char (case-insensitive), as a single"
                + " trailing ':' tag", rule.getLoadError());
    }
}
