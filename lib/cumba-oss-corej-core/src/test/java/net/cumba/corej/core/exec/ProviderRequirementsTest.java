package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.stream.Stream;
import net.cumba.corej.core.ExprNesting;
import net.cumba.corej.core.NoCheckAssertions;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@link ProviderRequirements} — the DERIVED {@code Library} / {@code Define} / {@code Dictionary}
 * dependencies behind loader gate R5 ({@code plans/done/PLAN-scope-requirements-split.md}
 * &#167;4.5).
 *
 * <p>
 * ⚠⚠ The single most likely way to get &#167;4.5 wrong is to read <b>one</b> surface. Each provider
 * has more than one, and a derivation that misses one <em>reds rules that are correct</em>. This
 * class drives each surface separately, and then the union, so a regression on any one of them is
 * attributable.
 * </p>
 */
class ProviderRequirementsTest
{

    private static Rule load(String ruleBody) throws IOException
    {
        Rule rule = RulePackageLoader
                .loadFromString(
                        "{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"TEST-PR\"}," + ruleBody + "}}}")
                .getRules().get("R1");
        assertNotNull(rule);
        return rule;
    }


    private static ProviderRequirements of(String ruleBody) throws IOException
    {
        return ProviderRequirements.of(load(ruleBody));
    }


    @Test
    @DisplayName("a rule needing nothing derives all three false")
    void noProviderNeeded() throws IOException
    {
        ProviderRequirements derived = of(
                "\"Check\":{\"all\":[{\"expression\": \"var_exists(\\\"AESEV\\\")\"}]}");
        assertEquals(new ProviderRequirements(false, false, false), derived);
    }


    @Test
    @DisplayName("surface 1 — a declared library / define / dictionary Operation")
    void declaredOperations() throws IOException
    {
        assertTrue(of("\"Bindings\":[{\"name\": \"$r\", \"expression\": \"required_variables()\"}],"
                + "\"Check\":{\"all\":[{\"expression\": \"empty($r)\"}]}").library());
        assertTrue(
                of("\"Bindings\":[{\"name\": \"$d\", \"expression\": \"define_variable_names()\"}],"
                        + "\"Check\":{\"all\":[{\"expression\": \"empty($d)\"}]}").define());
        assertTrue(of(
                "\"Bindings\":[{\"name\": \"$x\", \"expression\": \"valid_external_dictionary_code(AEDECOD, external_dictionary_type=\\\"meddra\\\")\"}],"
                        + "\"Check\":{\"all\":[{\"expression\": \"$x == false\"}]}").dictionary());
    }


    /**
     * ⚠ {@code dictionary_available(<type>)} is the availability <b>gate</b>, not a dependency: it
     * returns a well-defined {@code false} with no dictionary loaded. Since wave 1 it is the
     * registry builtin only (its operation twin, {@code DICTIONARY_AVAILABLE}, is deleted), and a
     * registry function declares a need only through its provider capability, which the gate does
     * not carry. Counting it would make every gated rule declare a dependency it does not have.
     */
    @Test
    @DisplayName("⚠ dictionary_available is the GATE, never a dependency")
    void dictionaryAvailableIsNotADependency() throws IOException
    {
        Rule rule = load(
                "\"Bindings\":[{\"name\": \"$a\", \"expression\": \"dictionary_available(\\\"meddra\\\")\"}],"
                        + "\"Check\":{\"all\":[{\"expression\": \"$a == true\"}]}");
        assertFalse(ProviderRequirements.of(rule).dictionary());
    }


    @Test
    @DisplayName("surface 2 — a bare library_* / define_* operand with NO Operations entry")
    void operandPrefixSurface() throws IOException
    {
        assertTrue(
                of("\"Check\":{\"all\":[{\"expression\": \"var_role(\\\"LIBRARY\\\") == Topic\"}]}")
                        .library(),
                "CDISC-CG0010's shape: the dependency exists with no Operations entry at all");
        assertTrue(of(
                "\"Check\":{\"all\":[{\"expression\": \"not empty(var_name(\\\"DEFINE\\\"))\"}]}")
                        .define());
    }


    /**
     * Surface 2b — a metadata <b>accessor call</b> naming its level, {@code var_*(…, "LIBRARY")} /
     * {@code var_*(…, "DEFINE")} — the corpus's dominant operand form, and the one this derivation
     * was blind to until {@code plans/PLAN-metadata-cache-unification.md} P0b.
     *
     * <p>
     * ⚠⚠ The three fixtures are the <b>literal Check expressions</b> of shipped rules that derived
     * {@code Library}/{@code Define} = <b>false</b> before P0b: {@code CDISC-SEND-0014}
     * ({@code var_core("LIBRARY")} beside {@code var_*("DEFINE")}), {@code FDA-CT2003}
     * ({@code library_variable_code_pair_matches}) and {@code FDA-SD1228} ({@code vlm_*}). Measured
     * over the shipped corpus on 2026-09-08: <b>6</b> rules gained {@code library} and <b>18</b>
     * gained {@code define}. Copy the expressions rather than simplifying them — a reduced fixture
     * would still pass through the {@code library_*}-prefix arm and stop discriminating.
     * </p>
     */
    @Test
    @DisplayName("surface 2b — a var_*(\"LIBRARY\") / vlm_* accessor CALL (P0b)")
    void metadataAccessorCallSurface() throws IOException
    {
        // CDISC-SEND-0014, verbatim.
        ProviderRequirements send0014 = of("\"Variable_Universe\":\"Define\","
                + "\"Check\":{\"expression\":\"not empty(var_name(\\\"DEFINE\\\")) and "
                + "var_core(\\\"LIBRARY\\\") == \\\"Exp\\\" and "
                + "max_value_length(variable_name) == 0 and "
                + "var_has_comment(\\\"DEFINE\\\") == false\"}");
        assertTrue(send0014.library(),
                "var_core(\"LIBRARY\") reads the CDISC Library — CDISC-SEND-0014");
        assertTrue(send0014.define(), "var_name(\"DEFINE\") reads the sponsor Define-XML");
        assertFalse(send0014.dictionary());

        // FDA-CT2003 / PMDA-CT2003, verbatim — the E9 paired code/decode call.
        ProviderRequirements ct2003 = of("\"Check\":{\"expression\":\"not empty(value()) and "
                + "library_variable_code_pair_matches(variable_name) == false\"}");
        assertTrue(ct2003.library(), "the paired code/decode match reads library codelists");

        // FDA-SD1228, verbatim — value-level metadata is Define-XML.
        ProviderRequirements sd1228 = of("\"Check\":{\"expression\":\"not empty(value()) and "
                + "vlm_has_codelist(variable_name) == true and "
                + "value() not in vlm_codelist_coded_values(variable_name)\"}");
        assertTrue(sd1228.define(), "vlm_* reads Define-XML value-level metadata");
        assertFalse(sd1228.library());
    }


    /**
     * Surface 3 — an <b>inlined</b> operation call in the Check expression, which the loader gates
     * with an injected {@code Precondition} rather than an {@code Operations} entry.
     *
     * <p>
     * ⚠ This surface has <b>zero carriers in the shipped corpus</b>
     * ({@code CrossCorpusDerivationTest} asserts zero injected gates corpus-wide), so it can only
     * ever be exercised by a hand-authored fixture. It is implemented and tested anyway because
     * gate R5 compares an authored declaration against this derivation: a rule that inlines a
     * library call and honestly declares {@code Library: true} must not be rejected.
     * </p>
     */
    @Test
    @DisplayName("surface 3 — an INLINED operation call")
    void inlinedCallSurface() throws IOException
    {
        ProviderRequirements lib = of("\"Check\":{\"expression\":\"domain_is_custom() == false\"}");
        assertTrue(lib.library(), "domain_is_custom is library-dependent and is inlined here");

        ProviderRequirements dict = of("\"Check\":{\"expression\":"
                + "\"valid_external_dictionary_value(AEDECOD, dictionary_term_type=\\\"PT\\\","
                + " external_dictionary_type=\\\"meddra\\\") == false\"}");
        assertTrue(dict.dictionary());
        assertFalse(dict.library());
    }


    @Test
    @DisplayName("the walk reaches nested positions — and, or, not, comparison operands")
    void theWalkReachesNestedPositions() throws IOException
    {
        assertTrue(
                of("\"Check\":{\"expression\":"
                        + "\"not (empty(AETERM) or domain_is_custom() == false)\"}").library(),
                "a call under not(or(...)) must still be seen");
        assertTrue(of("\"Check\":{\"expression\":"
                + "\"empty(AETERM) and (domain_is_custom() == false)\"}").library());
    }


    @Test
    @DisplayName("a non-dependent inline call needs nothing")
    void nonDependentInlineCall() throws IOException
    {
        assertEquals(new ProviderRequirements(false, false, false),
                of("\"Check\":{\"expression\":\"record_count() == 0\"}"));
    }


    @Test
    @DisplayName("the surfaces UNION — one rule can need two providers by two routes")
    void surfacesUnion() throws IOException
    {
        ProviderRequirements derived = of(
                "\"Bindings\":[{\"name\": \"$d\", \"expression\": \"define_variable_names()\"}],"
                        + "\"Check\":{\"all\":[{\"expression\": \"var_role(\\\"LIBRARY\\\") == $d\"}]}");
        assertTrue(derived.define(), "from the declared Operation");
        assertTrue(derived.library(), "from the bare operand prefix");
        assertFalse(derived.dictionary());
    }


    @Test
    @DisplayName("a Check with no expression surface derives from the Operations alone")
    void unraisableCheckStillDerivesFromOperations() throws IOException
    {
        Rule rule = load(
                "\"Bindings\":[{\"name\": \"$r\", \"expression\": \"required_variables()\"}],"
                        + "\"Check\":{\"all\":[{\"expression\": \"empty($r)\"}]}");
        rule.setCheckExpr(null);
        assertTrue(ProviderRequirements.of(rule).library());
    }


    /** Overrides the fixture's shared {@code Core.Id} so a forecast can name individual rules. */
    private static void id(Rule rule, String coreId)
    {
        assertNotNull(rule.getCore());
        rule.getCore().setId(coreId);
        assertEquals(coreId, rule.effectiveId());
    }


    /**
     * &#167;6.1 gap 2 — the skip decided <b>up front</b>. The counts are what a run reports (<em>"N
     * rules skipped: no metadata cache"</em>) before it validates anything.
     */
    @Test
    @DisplayName("the forecast counts dependents and names only what will actually skip")
    void skipForecast() throws IOException
    {
        // ⚑ This fixture carried a stray `Id` beside `expression` until 2026-09-26; the condition
        // grammar discarded it. PLAN-rule-unknown-keys-gate makes it a load error (the condition
        // is dropped), which is what turned this test red and found the typo.
        Rule libraryOnly = load(
                "\"Check\":{\"expression\":" + "\"var_core(\\\"LIBRARY\\\") == \\\"Exp\\\"\"}");
        id(libraryOnly, "R-LIB");
        Rule defineOnly = load(
                "\"Check\":{\"expression\":" + "\"var_has_comment(\\\"DEFINE\\\") == false\"}");
        id(defineOnly, "R-DEF");
        Rule both = load("\"Check\":{\"expression\":\"var_core(\\\"LIBRARY\\\") == "
                + "var_core(\\\"DEFINE\\\")\"}");
        id(both, "R-BOTH");
        Rule neither = load("\"Check\":{\"expression\":\"record_count() == 0\"}");
        id(neither, "R-NONE");
        // EB4 (EB-Q1 (c)): a Define read behind define_available() is define-dependent, but the
        // rule runs its no-Define arm — it is not forecast as skipped
        Rule guarded = load("\"Check\":{\"expression\":\"define_available() and "
                + "var_has_comment(\\\"DEFINE\\\") == false\"}");
        id(guarded, "R-GUARD");
        java.util.List<Rule> rules = java.util.List.of(libraryOnly, defineOnly, both, neither,
                guarded);

        ProviderRequirements.SkipForecast nothingAvailable = ProviderRequirements.forecast(rules,
                false, false, DefinePresence.ABSENT);
        assertEquals(2, nothingAvailable.libraryDependent());
        assertEquals(3, nothingAvailable.defineDependent(), "the guarded reader reads the Define");
        assertEquals(java.util.List.of("R-BOTH", "R-LIB"), nothingAvailable.library());
        assertEquals(java.util.List.of("R-BOTH", "R-DEF"), nothingAvailable.define(),
                "the guarded reader runs its no-Define arm: not forecast");
        assertEquals(3, nothingAvailable.skippedRuleCount(),
                "R-BOTH needs two providers but is ONE skipped rule");

        ProviderRequirements.SkipForecast libraryOk = ProviderRequirements.forecast(rules, true,
                false, DefinePresence.ABSENT);
        assertEquals(2, libraryOk.libraryDependent(),
                "the dependent count is provider-independent");
        assertTrue(libraryOk.library().isEmpty(), "an answerable library skips nothing");
        assertEquals(2, libraryOk.skippedRuleCount());

        // a Define was supplied but yielded no provider: define_available() is true, so the
        // guarded read would run against nothing — it skips with the unguarded ones
        ProviderRequirements.SkipForecast unparseable = ProviderRequirements.forecast(rules, true,
                false, DefinePresence.UNPARSEABLE);
        assertEquals(java.util.List.of("R-BOTH", "R-DEF", "R-GUARD"), unparseable.define());

        ProviderRequirements.SkipForecast allOk = ProviderRequirements.forecast(rules, true, true,
                DefinePresence.PARSED);
        assertEquals(0, allOk.skippedRuleCount(), "a fully provisioned run forecasts no skip");
    }


    @Test
    @DisplayName("a rule with no Check and no Operations at all is handled")
    void emptyRule()
    {
        assertEquals(new ProviderRequirements(false, false, false),
                ProviderRequirements.of(new Rule()));
    }


    static Stream<ExprNesting.Placed> inlineLibraryCallPlacements()
    {
        // The list-item positions are left out: surface 3 (like the loader's collectGateTerms it
        // mirrors) does not walk a list literal's items, where ProviderNeeds.collect does — a
        // suspected main-code gap reported to the coordinator (CJ-2 W1 lane C), not pinned here.
        return ExprNesting
                .operandAndCall("domain_is_custom()", "\"x\"", NoCheckAssertions.NEUTRAL_CHECK)
                .filter(p -> !p.position().startsWith("list-"));
    }


    /**
     * CJ-2 W1: surface 3 walks every composite position, a call's positional and keyword arguments
     * included — an inline LIBRARY call nested anywhere in the Check needs the Library. Built
     * without the loader (the outer calls are syntactic carriers, not compiled), so no other
     * surface (an injected gate, a binding) can answer for the walk.
     */
    @ParameterizedTest
    @MethodSource("inlineLibraryCallPlacements")
    void anInlinedCallIsSeenAtEveryPosition(ExprNesting.Placed placed)
    {
        Rule rule = new Rule();
        rule.setCheck(new CheckConditionExpression(CheckExpressionParser.parse(placed.text()),
                placed.text()));
        assertEquals(new ProviderRequirements(true, false, false), ProviderRequirements.of(rule),
                placed.text());
    }


    /**
     * CJ-2 W7 (MATH, the {@code |=} folds of surface 3): a capability once seen stays — an inline
     * Define-reading call followed by a call that needs nothing still derives {@code define}.
     */
    @Test
    void anInlineDefineNeedSurvivesALaterCallThatNeedsNothing() throws IOException
    {
        ProviderRequirements derived = of("\"Check\":{\"expression\":"
                + "\"not empty(define_variable_names()) and record_count() == 0\"}");
        assertTrue(derived.define(), "define_variable_names() reads the sponsor Define-XML");
        assertFalse(derived.library());
    }
}
