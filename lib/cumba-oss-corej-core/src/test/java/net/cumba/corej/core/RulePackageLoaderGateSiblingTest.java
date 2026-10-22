package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.cumba.corej.core.model.Rule;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The loader's call-shape and authoring gates refuse exactly the node kinds and functions they
 * name, and each refusal is the loader's own sentence (Pack CJ-2 W3, the KIND / VALCALL survivors
 * of {@code RulePackageLoader}): every gate meets a <b>sibling table</b> — the targeted function
 * beside its nearest sibling and an unrelated one, the targeted literal kind beside another — so
 * that a gate widened to every call, or narrowed to none, changes an answer here. A refusal that a
 * later gate (stage A, the compiler) would also raise is asserted as the loader's exact text, which
 * the later twin does not produce.
 */
class RulePackageLoaderGateSiblingTest
{

    private static final ObjectMapper JSON = new ObjectMapper();

    private static Rule load(Map<String, Object> members) throws IOException
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "T-SIBLING"));
        rule.putAll(members);
        rule.putIfAbsent("Outcome", Map.of("Message", "m"));
        String json = JSON.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        Rule loaded = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(json)).getRules()
                .get("x");
        assertNotNull(loaded, json);
        return loaded;
    }


    private static Map<String, Object> check(String expression)
    {
        Map<String, Object> members = new LinkedHashMap<>();
        members.put("Check", Map.of("expression", expression));
        return members;
    }


    private static @Nullable String loadError(String expression) throws IOException
    {
        return load(check(expression)).getLoadError();
    }

    // -----------------------------------------------------------------------
    // validateInlineCallShapes: the duration(…) marker gate of the next-record pair
    // -----------------------------------------------------------------------

    private static final String NEXT_RECORD_TAIL = ", by=TDORDER, within=TDANCVAR)";

    private static String durationRefusal(String function)
    {
        return "`" + function + "` compares durations only when both operands carry the"
                + " duration(…) marker — write duration(…) on both, or on neither";
    }


    static Stream<Arguments> durationMarkerSiblings()
    {
        return Stream.of(
                Arguments.of(
                        "not has_next_corresponding_record(duration(TDSTOFF), TDSTOFF"
                                + NEXT_RECORD_TAIL,
                        durationRefusal("has_next_corresponding_record")),
                Arguments.of(
                        "not does_not_have_next_corresponding_record(duration(TDSTOFF),"
                                + " TDSTOFF" + NEXT_RECORD_TAIL,
                        durationRefusal("does_not_have_next_corresponding_record")),
                Arguments.of(
                        "does_not_have_next_corresponding_record(TDSTOFF, duration(TDSTOFF)"
                                + NEXT_RECORD_TAIL,
                        durationRefusal("does_not_have_next_corresponding_record")),
                // the siblings: a two-argument call with one marked operand is no next-record
                // comparison, so the marker gate does not judge it
                Arguments.of("coalesce(duration(TDSTOFF), TDSTOFF) == \"P1D\"", null),
                Arguments.of("not is_unique_set([duration(TDSTOFF), TDSTOFF])", null));
    }


    /**
     * The one-sided {@code duration(…)} marker is the loader's refusal on both next-record
     * functions, and on no other call.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("durationMarkerSiblings")
    void theDurationMarkerGateJudgesTheNextRecordPairOnly(String expression,
            @Nullable String expected)
        throws IOException
    {
        assertEquals(expected, loadError(expression), expression);
    }

    // -----------------------------------------------------------------------
    // validateInlineCallShapes / validateInlineMissingValues: the loader's own refusals
    // -----------------------------------------------------------------------


    /**
     * {@code keep_missings=} without {@code within=} is the loader's refusal, as the bare compiler
     * sentence — the compiler's twin (ExprCompiler) would only reach the rule as a compile failure.
     */
    @Test
    void keepMissingsWithoutWithinIsTheLoadersRefusal() throws IOException
    {
        for (String function : List.of("has_multiple_values_for", "is_sorted_by"))
        {
            assertEquals(
                    "`keep_missings` on " + function + " requires `within=`; with no grouping"
                            + " key it would have no effect",
                    loadError(function + "(AETERM, keep_missings=false)"), function);
        }
    }


    /** A retired function name is refused naming its replacement, before any other seam. */
    @Test
    void aRetiredFunctionNameIsRefusedWithItsReplacement() throws IOException
    {
        assertEquals(
                "retired function 'var_is_null': var_is_null was renamed to var_is_empty"
                        + " (same semantics) — spell var_is_empty(…)",
                loadError("var_is_null(AETERM)"));
    }


    /**
     * A per-variable call nested inside a binding's expression is refused like an inline one; as
     * the binding's whole expression it is the cursor and loads.
     */
    @Test
    void aPerVariableCallNestedInABindingIsRefused() throws IOException
    {
        String call = "cross_dataset_variable_metadata(\"label\", domain=\"ADSL\")";
        Map<String, Object> nested = check("$b == \"x\"");
        nested.put("Bindings", List.of(Map.of("name", "$b", "expression", call + " == \"x\"")));
        assertEquals("cross_dataset_variable_metadata answers one value per variable and is read"
                + " only through a binding: that binding is the rule's variable cursor (the rule"
                + " runs once per variable, $x is that variable's value), so the inline call — the"
                + " whole map, not one value — cannot stand for it; make it a binding's whole"
                + " expression and read the binding ($x)", load(nested).getLoadError());
        Map<String, Object> root = check("$b == \"x\"");
        root.put("Bindings", List.of(Map.of("name", "$b", "expression", call)));
        assertNull(load(root).getLoadError());
    }

    // -----------------------------------------------------------------------
    // The Match_Datasets Filter: varname() beside a bare word, and the ~ pattern seam
    // -----------------------------------------------------------------------


    private static @Nullable String filterError(String filter) throws IOException
    {
        Map<String, Object> members = check("not AE._matched_");
        members.put("Sensitivity", "Record");
        members.put("Match_Datasets", List.of(Map.of("Name", "AE", "Keys", List.of("USUBJID"),
                "Join_Type", "left", "Filter", filter)));
        members.put("Outcome", Map.of("Message", "m", "Output_Variables", List.of("USUBJID")));
        return load(members).getLoadError();
    }


    static Stream<Arguments> filterSiblings()
    {
        return Stream.of(
                Arguments.of("varname() == AETERM",
                        "the comparison varname() == AETERM reads the variable's name as text, and"
                                + " a bare word names a column, never text: write varname() =="
                                + " \"AETERM\""),
                Arguments.of("varname() == \"AETERM\"", null),
                // a ~ substitution's pattern is the loader's to judge in a Filter (stage A never
                // walks one) — and only a ~: an == whose right side is no regular expression
                // either is a plain comparison
                Arguments.of("AETERM ~ /(/x/ == \"y\"",
                        "the pattern of ~ is not a valid regular expression: Unclosed group"),
                Arguments.of("AETERM ~ /A/x/ == \"y\"", null),
                Arguments.of("AETERM == \"(x\"", null));
    }


    /** The Filter seams refuse their own construct and pass its siblings. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("filterSiblings")
    void theFilterSeamsJudgeTheirOwnConstruct(String filter, @Nullable String expected)
        throws IOException
    {
        assertEquals(expected, filterError(filter), filter);
    }


    /**
     * In a Check level the {@code ~} pattern is stage A's to judge (the loader's seam stands down
     * there): the refusal is stage A's finding, never the seam's bare sentence.
     */
    @Test
    void aCheckLevelSubstitutionPatternIsStageAsToJudge() throws IOException
    {
        assertEquals(
                "stage A: PARAMETER_TYPE: Check (ERROR): the pattern of ~ is not a valid"
                        + " regular expression: Unclosed group (AETERM ~ /(/x/)",
                loadError("AETERM ~ /(/x/ == \"y\""));
    }

    // -----------------------------------------------------------------------
    // validateSubstitutionTemplates: the exists family's string-literal name
    // -----------------------------------------------------------------------


    private static String templateParseError(String function)
    {
        return "[T-SIBLING] Check parse error: name=`${`, operator=`" + function
                + "`: unterminated `${` placeholder in operand `${`";
    }


    static Stream<Arguments> templateSiblings()
    {
        return Stream.of(
                // the exists family judges a template in its string-literal name …
                Arguments.of("var_exists(\"${\")", templateParseError("var_exists")),
                Arguments.of("var_not_exists(\"${\")", templateParseError("var_not_exists")),
                Arguments.of("ds_exists(\"${\")", templateParseError("ds_exists")),
                Arguments.of("ds_not_exists(\"${\")", templateParseError("ds_not_exists")),
                // … and at the NAME position under its own operator: ${*} is list-aware there
                Arguments.of("var_exists(\"PH${*}SDT\")", null),
                Arguments.of("var_exists(PH${*}SDT)", null),
                Arguments.of("ds_exists(\"AE${*}\")",
                        "[T-SIBLING] Check operator mismatch: name=`AE${*}`, operator=`ds_exists`:"
                                + " operator `ds_exists` is not allowed for `${*}` in name"
                                + " position; only `exists` / `not_exists` / `var_exists` /"
                                + " `var_not_exists` are list-aware in this position"),
                // a later argument is a VALUE position under the enclosing operator
                Arguments.of("coalesce(AETERM, PH${*}SDT) == \"x\"",
                        "[T-SIBLING] Check operator mismatch: value=`PH${*}SDT`,"
                                + " operator=`equal_to`: operator `equal_to` is not allowed for"
                                + " `${*}` in value position; only list-aware operators"
                                + " (is_contained_by, is_not_contained_by,"
                                + " is_contained_by_case_insensitive,"
                                + " is_not_contained_by_case_insensitive) accept a wildcard list"),
                // the siblings: any other function's string literal is text, never a template
                Arguments.of("var_label(\"${\") == \"x\"", null),
                Arguments.of("var_label(\"PH${*}SDT\") == \"x\"", null));
    }


    /**
     * A malformed or misplaced operand-substitution template is refused where the exists family
     * names it, under the operator and position it stands in — and a string literal of any other
     * function is not read as a template.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("templateSiblings")
    void theTemplateGateReadsTheExistsFamilysLiteralNameOnly(String expression,
            @Nullable String expected)
        throws IOException
    {
        assertEquals(expected, loadError(expression), expression);
    }

    // -----------------------------------------------------------------------
    // validateDomainScopeEntries / validateScopePatternEntries: every scope list is judged
    // -----------------------------------------------------------------------


    static Stream<Arguments> scopeLists()
    {
        return Stream.of(
                Arguments.of(Map.of("Datasets", Map.of("Exclude", List.of(""))),
                        "[T-SIBLING] Scope.Datasets.Exclude contains an empty/null entry — an empty"
                                + " entry is not a dataset name and matches nothing; remove it or"
                                + " replace it with a dataset name."),
                Arguments.of(Map.of("Datasets", Map.of("Exclude", List.of("/[AE/"))),
                        "[T-SIBLING] Scope.Datasets.Exclude entry '/[AE/' is not a valid pattern:"),
                Arguments.of(Map.of("Data_Structures", Map.of("Exclude", List.of("BOGUS"))),
                        "[T-SIBLING] Scope.Data_Structures.Exclude entry 'BOGUS' is not an exact"
                                + " known token (known: [ADAM OTHER,"),
                Arguments.of(Map.of("Subclasses", Map.of("Include", List.of("BOGUS"))),
                        "[T-SIBLING] Scope.Subclasses.Include entry 'BOGUS' is not an exact known"
                                + " token (known: [ADVERSE EVENT,"));
    }


    /** Each scope list meets its entry check: an Exclude list as much as an Include list. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("scopeLists")
    void everyScopeListIsJudged(Map<String, Object> scope, String expectedStart) throws IOException
    {
        Map<String, Object> members = check("AESEV == \"x\"");
        members.put("Scope", scope);
        String error = load(members).getLoadError();
        assertNotNull(error, scope::toString);
        assertTrue(error.startsWith(expectedStart), error);
    }

    // -----------------------------------------------------------------------
    // validateWildcardPairDirectives: either anchor serves the catalogue
    // -----------------------------------------------------------------------


    static Stream<Arguments> pairCatalogues()
    {
        return Stream.of(Arguments.of("var_exists(*N) and var_not_exists(*)", null),
                Arguments.of("var_exists(*C) and var_not_exists(*)", null),
                Arguments.of("var_not_exists(*)",
                        "wildcardPairCatalogue requires a bare '*' primary leaf and a '*N'/'*C'"
                                + " secondary leaf (present: [*])"));
    }


    /** A {@code *N} or a {@code *C} leaf alone anchors the pair catalogue; neither is refused. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("pairCatalogues")
    void eitherAnchorServesThePairCatalogue(String expression, @Nullable String expected)
        throws IOException
    {
        Map<String, Object> members = check(expression);
        members.put("wildcardPairCatalogue", true);
        assertEquals(expected, load(members).getLoadError(), expression);
    }
}
