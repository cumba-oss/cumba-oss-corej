package net.cumba.corej.core;

import static net.cumba.corej.core.NoCheckAssertions.NEUTRAL_CHECK;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The loader's tree collectors and gates find a construct wherever it stands — under the Check
 * tree's {@code all} / {@code any} / {@code not}, an expression's {@code not}, {@code and} /
 * {@code or} parts, a comparison operand, a list item, a call argument, a keyword argument (Pack
 * CJ-2 W1, the WALK / WALKV survivors of {@code collectGateTerms} and {@code walkEmptinessUse} (the
 * injected availability gate), {@code collectDictionaryCalls} (a dictionary call in a
 * {@code Match_Datasets} Filter), {@code collectInlineTypelessDictionaryOps},
 * {@code collectOperandRefs} (a dangling {@code $}), {@code rejectTokenInRegex} with
 * {@code walkCheckExpressions}, and {@code walkCheck} with {@code validateSubstitutionTemplates}).
 * Each test asserts the SAME outcome for every placement ({@link ExprNesting}); the tests before
 * these put the construct at the top level only.
 */
class RulePackageLoaderGateNestingTest
{

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Loads one rule from its body's JSON members (without the braces). */
    private static Rule load(String members) throws IOException
    {
        String json = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"T-GATE-NEST\"}," + members + "}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("x");
        assertNotNull(rule, json);
        return rule;
    }


    private static Rule loadCheck(String check) throws IOException
    {
        return load("\"Check\":" + check);
    }


    private static void assertRefused(Rule rule, String fragment, String position)
    {
        String error = rule.getLoadError();
        assertNotNull(error, position + ": expected a load error naming `" + fragment + "`");
        assertTrue(error.contains(fragment), position + ": " + error);
    }


    /** The Check-tree placements, then every expression placement as a one-leaf Check. */
    private static Stream<ExprNesting.Placed> everywhere(List<ExprNesting.Placed> tree,
            List<ExprNesting.Placed> expressions)
    {
        return Stream.concat(
                tree.stream().map(p -> new ExprNesting.Placed("check/" + p.position(), p.text())),
                expressions.stream().map(p -> new ExprNesting.Placed("expr/" + p.position(),
                        ExprNesting.expression(p.text()))));
    }

    // -----------------------------------------------------------------------
    // injectInlineOperationGates: collectGateTerms and walkEmptinessUse
    // -----------------------------------------------------------------------

    private static final String LIBRARY_CALL = "domain_is_custom() == false";

    private static final String EMPTINESS = "empty(dataset_class_from_library())";

    static Stream<ExprNesting.Placed> libraryCallPlacements()
    {
        List<ExprNesting.Placed> expressions = new ArrayList<>(
                ExprNesting.condition(LIBRARY_CALL, NEUTRAL_CHECK));
        // a list literal's items too (CJ-2 C8, BF-Q1 (a)): collectGateTerms descends into them
        expressions.add(
                new ExprNesting.Placed("list-first", "true in [(" + LIBRARY_CALL + "), false]"));
        expressions.add(
                new ExprNesting.Placed("list-last", "true in [false, (" + LIBRARY_CALL + ")]"));
        return everywhere(ExprNesting.checkTree(LIBRARY_CALL, NEUTRAL_CHECK), expressions);
    }


    /** An inline library call gets the inliner's full gate wherever it stands. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("libraryCallPlacements")
    void anInlineLibraryCallIsGatedWhereverItStands(ExprNesting.Placed placed) throws IOException
    {
        assertEquals("library_available() and available(domain_is_custom())",
                loadCheck(placed.text()).getInjectedPreconditionGates(), placed.position());
    }


    static Stream<ExprNesting.Placed> emptinessPlacements()
    {
        List<ExprNesting.Placed> expressions = new ArrayList<>(
                ExprNesting.condition(EMPTINESS, NEUTRAL_CHECK));
        // the emptiness test as either operand of a comparison, and as a list literal's item
        // (CJ-2 C8, BF-Q1 (a): the gate collector and walkEmptinessUse descend into one)
        expressions.add(new ExprNesting.Placed("operand-left", "(" + EMPTINESS + ") == true"));
        expressions.add(new ExprNesting.Placed("operand-right", "true == (" + EMPTINESS + ")"));
        expressions
                .add(new ExprNesting.Placed("list-item", "true in [(" + EMPTINESS + "), false]"));
        return everywhere(ExprNesting.checkTree(EMPTINESS, NEUTRAL_CHECK), expressions);
    }


    /**
     * A library call whose every use is an {@code empty()} operand earns the emptiness exemption
     * wherever the {@code empty()} stands: {@code library_available()} alone, no
     * {@code available(<call>)}, which would make the rule unreachable.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("emptinessPlacements")
    void anEmptinessOnlyUseEarnsTheExemptionWhereverItStands(ExprNesting.Placed placed)
        throws IOException
    {
        assertEquals("library_available()", loadCheck(placed.text()).getInjectedPreconditionGates(),
                placed.position());
    }

    // -----------------------------------------------------------------------
    // collectDictionaryCalls — a dictionary call in a Match_Datasets Filter
    // -----------------------------------------------------------------------

    private static final String DICTIONARY_CALL = "dictionary_has_decode(AEDECOD,"
            + " external_dictionary_type=\"meddra\")";

    static Stream<ExprNesting.Placed> filterDictionaryPlacements()
    {
        List<ExprNesting.Placed> placed = new ArrayList<>(
                ExprNesting.condition(DICTIONARY_CALL, NEUTRAL_CHECK));
        placed.add(new ExprNesting.Placed("operand-left", "(" + DICTIONARY_CALL + ") == true"));
        placed.add(new ExprNesting.Placed("operand-right", "true == (" + DICTIONARY_CALL + ")"));
        placed.add(
                new ExprNesting.Placed("list-first", "true in [(" + DICTIONARY_CALL + "), false]"));
        placed.add(
                new ExprNesting.Placed("list-last", "true in [false, (" + DICTIONARY_CALL + ")]"));
        placed.add(new ExprNesting.Placed("call-arg", "not empty((" + DICTIONARY_CALL + "))"));
        placed.add(new ExprNesting.Placed("kwarg",
                "record_count(filter=(" + DICTIONARY_CALL + ")) > 0"));
        return placed.stream();
    }


    private static Rule withFilter(String filter) throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "CFX-DICT-NEST"));
        rule.put("Check", Map.of("expression", "not empty(AE.AETERM)"));
        rule.put("Outcome", Map.of("Message", "m"));
        rule.put("Requirements", Map.of("Variables", Map.of("All", List.of("USUBJID"),
                "All_Or_None", List.of(List.of("USUBJID", "AE.USUBJID")))));
        rule.put("Match_Datasets", List.of(Map.of("Name", "AE", "Keys", List.of("USUBJID"),
                "Join_Type", "left", "Filter", filter)));
        String json = JSON.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        Rule loaded = RulePackageLoader.loadFromString(json).getRules().get("x");
        assertNotNull(loaded, json);
        return loaded;
    }


    /** A dictionary call is refused in a Filter wherever it stands in the Filter's expression. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("filterDictionaryPlacements")
    void aDictionaryCallInAFilterIsRefusedWhereverItStands(ExprNesting.Placed placed)
        throws Exception
    {
        assertRefused(withFilter(placed.text()), "the Filter calls dictionary_has_decode(…)",
                placed.position());
    }

    // -----------------------------------------------------------------------
    // collectInlineTypelessDictionaryOps and collectOperandRefs (the Check tree)
    // -----------------------------------------------------------------------

    private static final String TYPELESS = "valid_external_dictionary_value(AEDECOD,"
            + " external_dictionary_type=AETERM, dictionary_term_type=\"PT\") == false";

    static Stream<ExprNesting.Placed> typelessPlacements()
    {
        return ExprNesting.checkTree(TYPELESS, NEUTRAL_CHECK).stream();
    }


    /** A typeless inline dictionary call is refused under every Check-tree composite. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("typelessPlacements")
    void aTypelessInlineDictionaryCallIsRefusedUnderEveryCheckComposite(ExprNesting.Placed placed)
        throws IOException
    {
        Rule rule = loadCheck(placed.text());
        assertRefused(rule, "inline function valid_external_dictionary_value", placed.position());
        assertRefused(rule, "binds external_dictionary_type to the column reference AETERM, not a"
                + " static string literal", placed.position());
    }


    static Stream<ExprNesting.Placed> danglingPlacements()
    {
        return ExprNesting.checkTree("not empty($never_defined)", NEUTRAL_CHECK).stream();
    }


    /** A {@code $} no binding defines is refused under every Check-tree composite. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("danglingPlacements")
    void aDanglingReferenceIsRefusedUnderEveryCheckComposite(ExprNesting.Placed placed)
        throws IOException
    {
        Rule rule = loadCheck(placed.text());
        assertRefused(rule, "$never_defined", placed.position());
        assertRefused(rule, "which no binding defines", placed.position());
    }

    // -----------------------------------------------------------------------
    // validateNoExpansionTokenInRegex: walkCheckExpressions and rejectTokenInRegex
    // -----------------------------------------------------------------------

    private static final String TOKEN_IN_REGEX = "&VAR& =~ /^&VAR&$/";

    static Stream<ExprNesting.Placed> regexTokenPlacements()
    {
        List<ExprNesting.Placed> expressions = new ArrayList<>(
                ExprNesting.condition(TOKEN_IN_REGEX, NEUTRAL_CHECK));
        expressions.add(new ExprNesting.Placed("operand-left", "(" + TOKEN_IN_REGEX + ") == true"));
        expressions
                .add(new ExprNesting.Placed("operand-right", "true == (" + TOKEN_IN_REGEX + ")"));
        expressions.add(
                new ExprNesting.Placed("list-item", "true in [(" + TOKEN_IN_REGEX + "), false]"));
        expressions.add(new ExprNesting.Placed("call-arg", "not empty((" + TOKEN_IN_REGEX + "))"));
        return everywhere(ExprNesting.checkTree(TOKEN_IN_REGEX, NEUTRAL_CHECK), expressions);
    }


    /** A declared expansion token inside a regex literal is refused wherever the literal stands. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("regexTokenPlacements")
    void anExpansionTokenInARegexLiteralIsRefusedWhereverItStands(ExprNesting.Placed placed)
        throws IOException
    {
        Rule rule = load("\"Expansion\":[{\"token\":\"&VAR&\",\"over\":\"shared_variables\","
                + "\"with\":\"ADSL\"}],\"Check\":" + placed.text());
        assertRefused(rule, "expansion token '&VAR&' inside the regex literal /^&VAR&$/ in Check"
                + " (a regex literal is never substituted)", placed.position());
    }

    // -----------------------------------------------------------------------
    // walkCheck and validateSubstitutionTemplates
    // -----------------------------------------------------------------------

    private static final String BAD_TEMPLATE = "var_exists(${*}${*}SDT)";

    private static final String TEMPLATE_REFUSAL = "parse error: name=`${*}${*}SDT`,"
            + " operator=`var_exists`";

    static Stream<ExprNesting.Placed> templatePlacements()
    {
        List<ExprNesting.Placed> expressions = new ArrayList<>(
                ExprNesting.condition(BAD_TEMPLATE, NEUTRAL_CHECK));
        // the exists family's string-literal spelling of the name, and a keyword argument
        expressions.add(new ExprNesting.Placed("string-literal", "var_exists(\"${*}${*}SDT\")"));
        expressions.add(
                new ExprNesting.Placed("kwarg", "record_count(filter=(" + BAD_TEMPLATE + ")) > 0"));
        return everywhere(ExprNesting.checkTree(BAD_TEMPLATE, NEUTRAL_CHECK), expressions);
    }


    /** A malformed operand-substitution template is refused wherever it stands. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("templatePlacements")
    void aMalformedSubstitutionTemplateIsRefusedWhereverItStands(ExprNesting.Placed placed)
        throws IOException
    {
        assertRefused(loadCheck(placed.text()), TEMPLATE_REFUSAL, placed.position());
    }
}
