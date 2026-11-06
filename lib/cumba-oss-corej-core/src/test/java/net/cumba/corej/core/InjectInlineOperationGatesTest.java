package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import org.junit.jupiter.api.Test;

/**
 * The loader-injected availability gate for hand-authored native rules
 * ({@code PLAN-classifier-redesign} Phase-0 filed hazard, implemented 2026-07-30): a Check that
 * inlines a library/define/dictionary-dependent operation call without the
 * {@code library_available() and available(<op>)} Precondition silently PASSes (null broadcast, no
 * row fires) where the legacy declaration-keyed path reports SKIPPED. These tests pin the injection
 * shapes against {@code OperationInliner}'s corpus-baked gates, the emptiness exemption,
 * term-presence idempotence, and the unraisable-Precondition bail-out.
 */
class InjectInlineOperationGatesTest
{

    /** Loads a one-rule package through the production loader and returns the rule. */
    private static Rule load(String ruleJson)
    {
        try
        {
            RulePackage pkg = RulePackageLoader
                    .loadFromString("{\"rules\":{\"X-1\":" + ruleJson + "}}");
            return pkg.getRules().get("X-1");
        }
        catch (Exception e)
        {
            throw new IllegalArgumentException("bad test fixture: " + ruleJson, e);
        }
    }


    private static String preconditionText(Rule rule)
    {
        return rule.getPrecondition() instanceof CheckConditionExpression expression
                ? expression.source()
                : String.valueOf(rule.getPrecondition());
    }


    @Test
    void anUngatedLibraryCallGetsTheInlinerGateShape()
    {
        // The CDISC-SEND-0016 shape hand-authored WITHOUT the gate the inliner would have baked.
        Rule rule = load("{\"Core\":{\"Id\":\"X-1\"},"
                + "\"Check\":{\"expression\":\"domain_is_custom() == false\"}}");
        assertNull(rule.getLoadError());
        assertNotNull(rule.getInjectedPreconditionGates());
        assertEquals("library_available() and available(domain_is_custom())",
                preconditionText(rule));
        assertNotNull(rule.getPreconditionExpr(),
                "the injected gate must raise to a broadcast preconditionExpr, or the rule"
                        + " cannot skip natively");
    }


    @Test
    void theShippedGatedFormIsLeftUntouched()
    {
        // Exactly what the inliner ships (CDISC-SEND-0016): no injection, no duplicate terms.
        Rule rule = load("{\"Core\":{\"Id\":\"X-1\"},"
                + "\"Check\":{\"expression\":\"domain_is_custom() == false\"},"
                + "\"Precondition\":{\"expression\":"
                + "\"library_available() and available(domain_is_custom())\"}}");
        assertNull(rule.getInjectedPreconditionGates());
        assertEquals("library_available() and available(domain_is_custom())",
                preconditionText(rule));
    }


    @Test
    void anEmptinessOnlyCheckGetsNoAvailableTerm()
    {
        // The inliner's exemption: available(<op>) would make an emptiness-testing rule
        // unreachable; library_available() alone still restores the provider-absent SKIP.
        Rule rule = load("{\"Core\":{\"Id\":\"X-1\"},"
                + "\"Check\":{\"expression\":\"empty(dataset_class_from_library())\"}}");
        assertEquals("library_available()", preconditionText(rule));
        assertEquals("library_available()", rule.getInjectedPreconditionGates());
    }


    @Test
    void anIsMissingCheckIsNotEmptinessOnlyAndGetsTheAvailableTerm()
    {
        // Register D50 (owner 2026-10-05): is_missing is strict -- true only for a MissingValue.
        // An unavailable provider answer is an EMPTY result, not a MissingValue, so
        // is_missing(<op>) would answer false and the rule would pass silently instead of
        // SKIP. Only `empty` earns the exemption; is_missing(<op>) keeps available(<op>).
        Rule rule = load("{\"Core\":{\"Id\":\"X-1\"},"
                + "\"Check\":{\"expression\":\"is_missing(dataset_class_from_library())\"}}");
        assertEquals("library_available() and available(dataset_class_from_library())",
                preconditionText(rule));
        assertEquals("library_available() and available(dataset_class_from_library())",
                rule.getInjectedPreconditionGates());
    }


    @Test
    void aDictionaryCallGetsItsTypedGate()
    {
        Rule rule = load("{\"Core\":{\"Id\":\"X-1\"},\"Check\":{\"expression\":"
                + "\"valid_external_dictionary_value(AEDECOD, dictionary_term_type=\\\"PT\\\","
                + " external_dictionary_type=\\\"meddra\\\") == false\"}}");
        assertNotNull(rule.getInjectedPreconditionGates());
        assertEquals("dictionary_available(\"meddra\")", preconditionText(rule));
    }


    @Test
    void aNonDependentCallNeedsNoGate()
    {
        Rule rule = load("{\"Core\":{\"Id\":\"X-1\"},"
                + "\"Check\":{\"expression\":\"record_count() == 0\"}}");
        assertNull(rule.getInjectedPreconditionGates());
        assertNull(rule.getPrecondition());
    }


    /**
     * ⚠⚠ <b>This arm is UNREACHABLE from the loader since gate R8, and is labelled rather than
     * deleted.</b> Owner ruling Q3 ({@code plans/done/PLAN-scope-requirements-split.md} &#167;4.2)
     * made an authored {@code Precondition} a load error unless it is an availability gate, so no
     * cleanly-loading rule can arrive at {@code injectInlineOperationGates} carrying a
     * <em>foreign</em> precondition — the composition branch cannot fire through {@code finishLoad}
     * any more, for any provenance.
     *
     * <p>
     * The branch is kept because the tier is not: {@code Precondition} is still written by four
     * engine writers and evaluated at {@code RuleRunner} phase 2e, so a rule can still acquire a
     * foreign term through {@link RulePackageLoader#installEngineInternalPrecondition} and then be
     * re-gated. This test therefore drives the pass <b>directly</b> instead of through the loader,
     * which is an honest statement of what it now proves: the composition works; no shipped rule
     * exercises it. Deleting the test while keeping the branch would leave green tests over code
     * nothing reaches — the outcome to avoid — and deleting the branch is a semantic change ruling
     * Q3 did not authorise.
     * </p>
     */
    @Test
    void anExistingForeignPreconditionIsAndComposed() throws Exception
    {
        Rule rule = load("{\"Core\":{\"Id\":\"X-1\"},"
                + "\"Check\":{\"expression\":\"domain_is_custom() == false\"}}");
        assertNotNull(rule.getInjectedPreconditionGates(),
                "control: the inlined library call is gated on the normal load path");
        RulePackageLoader.installEngineInternalPrecondition(rule,
                new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                        "{\"expression\":\"var_exists(\\\"DOMAIN\\\")\"}",
                        net.cumba.corej.core.model.CheckCondition.class));
        rule.setInjectedPreconditionGates(null);
        RulePackageLoader.injectInlineOperationGates(rule);
        assertNotNull(rule.getInjectedPreconditionGates());
        String text = preconditionText(rule);
        assertTrue(text.contains("library_available()")
                && text.contains("available(domain_is_custom())")
                && text.contains("var_exists(\"DOMAIN\")"), text);
    }


    @Test
    void aKwargNestedEmptinessOnlyCallGetsTheExemptionToo()
    {
        // F-corej-L2-04: collectGateTerms walks args AND kwargs, but walkEmptinessUse walked args
        // only, so an operation call reached only through a kwarg could never earn the emptiness
        // exemption: the gate collector found it, the suppression walker did not, and
        // available(<op>) was injected -- which per the exemption's own javadoc makes an
        // emptiness-testing rule unreachable. The two walkers must see the same tree.
        // PACK I E6: a Check that does not compile is a load error, so the wrapper is a real
        // function whose kwarg takes an expression — shares_no_elements_with's value= over a
        // dataset-level $-list (its name operand may not read a per-row column)
        Rule rule = load("{\"Core\":{\"Id\":\"X-1\"},"
                + "\"Bindings\":[{\"name\":\"$a\",\"expression\":\"[\\\"x\\\"]\"}],"
                + "\"Check\":{\"expression\":"
                + "\"not shares_elements_with($a, value=empty(dataset_class_from_library()))\"}}");
        assertNull(rule.getLoadError());
        assertEquals("library_available()", preconditionText(rule),
                "the emptiness exemption must apply through a kwarg exactly as through an arg");
        assertEquals("library_available()", rule.getInjectedPreconditionGates());
    }


    @Test
    void aPerRowLibraryCallGetsNoAvailableTermItAnswersPerRecord()
    {
        // PLAN-corej-engine-sdtm-increment-gaps G-415 (ENG-D31): available(<call>) reads ROW 0 of
        // its argument, so for a call that answers PER RECORD it read the first record's answer
        // as the rule's availability, and a first FA record naming no qualifier (a MissingValue,
        // an answer) SKIPped the whole rule. A per-row call decides "unservable" itself (the
        // function raises before any row is read); library_available() alone stays the
        // provider-absent gate.
        Rule rule = load("{\"Core\":{\"Id\":\"X-1\"}," + "\"Check\":{\"expression\":"
                + "\"not empty(model_qualifier_label(FATESTCD)) and FATEST != model_qualifier_label(FATESTCD)\"}}");
        assertNull(rule.getLoadError());
        assertEquals("library_available()", preconditionText(rule));
        assertEquals("library_available()", rule.getInjectedPreconditionGates());
        // PLAN-engine-model-qualifier-fragment FQ-D9: its reverse inherits the same gate
        Rule converse = load("{\"Core\":{\"Id\":\"X-1\"}," + "\"Check\":{\"expression\":"
                + "\"not empty(model_qualifier_name(FATEST)) and FATESTCD != model_qualifier_name(FATEST)\"}}");
        assertNull(converse.getLoadError());
        assertEquals("library_available()", preconditionText(converse));
        assertEquals("library_available()", converse.getInjectedPreconditionGates());
        // the control: a dataset-level library call in the same position keeps its term
        Rule dataset = load("{\"Core\":{\"Id\":\"X-1\"},"
                + "\"Check\":{\"expression\":\"DOMAIN != dataset_class_from_library()\"}}");
        assertEquals("library_available() and available(dataset_class_from_library())",
                preconditionText(dataset));
    }


    @Test
    void declaredOperationsStayWithTheEagerGatesNotThisOne()
    {
        // A $-ref goes through RuleRunner's declaration-keyed SKIP gates — no injection here.
        Rule rule = load("{\"Core\":{\"Id\":\"X-1\"},"
                + "\"Bindings\":[{\"name\": \"$codes\", \"expression\": \"codelist_terms(codelists=[SDOMAIN], level=\\\"term\\\", returntype=\\\"value\\\")\"}],"
                + "\"Check\":{\"expression\":\"DOMAIN not in $codes\"}}");
        assertNull(rule.getInjectedPreconditionGates());
        assertNull(rule.getPrecondition());
    }
}
