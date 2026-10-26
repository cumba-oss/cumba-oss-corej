package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.cumba.corej.core.model.RulePackage;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@code PLAN-language-retirements} phases 1 and 3b (table 1, the register of section 3.4): every
 * retired spelling fails to load <b>that rule only</b>, with the exact hint naming its replacement
 * — in a Check, a binding and a {@code Match_Datasets} Filter — while a sibling rule of the same
 * package, written in the replacement spelling, loads clean. The texts are written out here, never
 * read from the register, so a changed hint is a red row.
 */
class RetiredSpellingLoadTest
{

    private static final String SAME = " (same meaning)";

    private static final String NO_REPLACEMENT = "there is no same-meaning replacement — ";

    private static final String NUMERIC = " — on a numeric x it read the number's text,"
            + " while =~ refuses a numeric column";

    private static String fn(String name, String hint)
    {
        return "retired function '" + name + "': " + hint;
    }


    private static String renamed(String name, String replacement)
    {
        return fn(name,
                "renamed to " + replacement + " (same semantics) — write " + replacement + "(…)");
    }


    private static String useNot(String name, String positive)
    {
        return fn(name, "write not " + positive + "(…)" + SAME);
    }


    /** Retired spelling, the replacement it names, the exact load error. */
    static Stream<Arguments> retiredFunctions()
    {
        return Stream.of(
                Arguments.of("not_contains_all(AETERM, [\"A\", \"B\"])",
                        "not contains_all(AETERM, [\"A\", \"B\"])",
                        useNot("not_contains_all", "contains_all")),
                Arguments.of("shares_no_elements_with([\"A\", \"B\"], [\"C\"])",
                        "not shares_elements_with([\"A\", \"B\"], [\"C\"])",
                        useNot("shares_no_elements_with", "shares_elements_with")),
                Arguments.of("is_not_ordered_subset_of([\"a\"], [\"a\", \"b\"])",
                        "not is_ordered_subset_of([\"a\"], [\"a\", \"b\"])",
                        useNot("is_not_ordered_subset_of", "is_ordered_subset_of")),
                Arguments.of("is_not_unique_relationship(AETERM, AEDECOD)",
                        "not is_unique_relationship(AETERM, keys=[AEDECOD])",
                        fn("is_not_unique_relationship",
                                "write not is_unique_relationship(X, keys=[Y])" + SAME)),
                Arguments.of("is_not_unique_set([USUBJID, AETERM])",
                        "not is_unique_set([USUBJID, AETERM])",
                        useNot("is_not_unique_set", "is_unique_set")),
                Arguments.of("is_not_unique_value(AETERM)", "not is_unique_set([AETERM])",
                        fn("is_not_unique_value", "write not is_unique_set([X])" + SAME)),
                Arguments.of("is_unique_value(AETERM)", "is_unique_set([AETERM])",
                        fn("is_unique_value", "write is_unique_set([X])" + SAME)),
                Arguments.of("ds_not_exists(\"DM\")", "not ds_exists(\"DM\")",
                        useNot("ds_not_exists", "ds_exists")),
                Arguments.of("var_not_exists(AETERM)", "not var_exists(AETERM)",
                        fn("var_not_exists", "write not var_exists(\u2026) (same meaning for a"
                                + " name written in place) \u2014 over a computed or ${\u2026} name"
                                + " it left a row whose name is missing unset, while"
                                + " not var_exists(\u2026) fires on it; guard the name"
                                + " (not empty(X) and \u2026) for that reading")),
                Arguments.of("does_not_contain(AETERM, \"X\")", "not contains(AETERM, \"X\")",
                        useNot("does_not_contain", "contains")),
                Arguments.of("is_not_integer(AETERM)", "not is_integer(AETERM)",
                        fn("is_not_integer",
                                "write not is_integer(x)" + SAME
                                        + "; over a list, not all(is_integer(L))")),
                Arguments.of("is_not_complete_date_part(AESTDTC)",
                        "not is_complete_date_part(AESTDTC)",
                        fn("is_not_complete_date_part",
                                "write not is_complete_date_part(x)" + SAME
                                        + "; over a list, not all(is_complete_date_part(L))")),
                Arguments.of("is_not_prefix_of(split_by(AETERM, \",\"), [\"a\"])",
                        "not is_prefix_of(split_by(AETERM, \",\"), [\"a\"])",
                        fn("is_not_prefix_of", NO_REPLACEMENT
                                + "it answered false on a missing list both ways, while"
                                + " not is_prefix_of(a, b) fires on one; write the missing case"
                                + " explicitly")),
                Arguments.of("has_equal_length(AETERM, 3)", "len(AETERM) == 3", fn(
                        "has_equal_length",
                        NO_REPLACEMENT + "it read a missing value, and a missing,"
                                + " non-numeric or non-integral length, as 0, while len(x) == n"
                                + " compares the numbers themselves; write len(x) == n and"
                                + " those cases explicitly")),
                Arguments.of("has_not_equal_length(AETERM, 3)", "len(AETERM) != 3", fn(
                        "has_not_equal_length",
                        NO_REPLACEMENT + "it read a missing value, and a missing,"
                                + " non-numeric or non-integral length, as 0, while len(x) != n"
                                + " compares the numbers themselves; write len(x) != n and"
                                + " those cases explicitly")),
                Arguments.of("lowcase(AETERM) == \"a\"", "lower(AETERM) == \"a\"",
                        renamed("lowcase", "lower")),
                Arguments.of("upcase(AETERM) == \"A\"", "upper(AETERM) == \"A\"",
                        renamed("upcase", "upper")),
                Arguments.of("length(AETERM) > 3", "len(AETERM) > 3", renamed("length", "len")),
                Arguments.of("size(split_by(AETERM, \",\")) > 1",
                        "count(split_by(AETERM, \",\")) > 1", renamed("size", "count")),
                Arguments.of("non_empty(AETERM)", "not empty(AETERM)",
                        useNot("non_empty", "empty")),
                Arguments.of("present(AETERM)", "not empty(AETERM)", useNot("present", "empty")),
                Arguments.of("is_present(AETERM)", "not empty(AETERM)",
                        useNot("is_present", "empty")),
                Arguments.of("is_incomplete_date(AESTDTC)", "is_partial_date(AESTDTC)",
                        renamed("is_incomplete_date", "is_partial_date")),
                Arguments.of("imatches(AETERM, /a/)", "AETERM =~ /(?i)a/",
                        fn("imatches",
                                "write x =~ /(?i)re/ (same meaning for a character x)" + NUMERIC)),
                Arguments.of("prefix_matches(AETERM, /ab/, 2)", "prefix(AETERM, 2) =~ /^(?:ab)$/",
                        fn("prefix_matches", "write prefix(x, n) =~ /^(?:re)$/" + SAME
                                + "; without n, x =~ /^(?:re)$/ (the same for a character x)"
                                + NUMERIC)),
                Arguments.of("suffix_matches(AETERM, /ab/, 2)", "suffix(AETERM, 2) =~ /^(?:ab)$/",
                        fn("suffix_matches", "write suffix(x, n) =~ /^(?:re)$/" + SAME
                                + "; without n, x =~ /^(?:re)$/ (the same for a character x)"
                                + NUMERIC)),
                // X1: retired earlier without a hint
                Arguments.of("has_different_values(AETERM)", "not has_same_values(AETERM)",
                        fn("has_different_values", "write not has_same_values(…)")),
                Arguments.of("var_is_null(AETERM)", "var_is_empty(AETERM)",
                        renamed("var_is_null", "var_is_empty")),
                // phase 3b: the rows whose shipped carriers phase 3a respelled
                Arguments.of("invalid_date(AESTDTC)", "not is_valid_date(AESTDTC)",
                        fn("invalid_date",
                                "write not is_valid_date(x) (same meaning; a missing"
                                        + " value is not a valid date); over a list,"
                                        + " not all(is_valid_date(L))")),
                Arguments.of("invalid_duration(AEDUR, negative=false)",
                        "not is_valid_duration(AEDUR, negative=false)",
                        fn("invalid_duration",
                                "write not is_valid_duration(x, negative=B)"
                                        + SAME + " — invalid_duration defaulted to negative=true,"
                                        + " is_valid_duration defaults to negative=false; write"
                                        + " negative= explicitly; over a list,"
                                        + " not all(is_valid_duration(L, negative=B))")),
                Arguments.of("invalid_duration(AEDUR)",
                        "not is_valid_duration(AEDUR, negative=true)",
                        fn("invalid_duration",
                                "write not is_valid_duration(x, negative=B)" + SAME
                                        + " — invalid_duration defaulted to negative=true,"
                                        + " is_valid_duration defaults to negative=false; write"
                                        + " negative= explicitly; over a list,"
                                        + " not all(is_valid_duration(L, negative=B))")));
    }


    /** Retired parameter spellings (P1-P3, P5, X1's min_count=). */
    static Stream<Arguments> retiredParameters()
    {
        return Stream.of(
                Arguments.of("contains_all(AETERM, keys=[\"A\"])", "contains_all(AETERM, [\"A\"])",
                        "keys= on contains_all is retired — write the values as the required"
                                + " operand or required=[…]" + SAME),
                Arguments.of("shares_elements_with([\"A\", \"B\"], keys=[\"A\"])",
                        "shares_elements_with([\"A\", \"B\"], [\"A\"])",
                        "keys= on shares_elements_with is retired — write the values as its"
                                + " value list: shares_elements_with(x, [\"A\", …])" + SAME),
                Arguments.of("is_inconsistent_across_dataset(AETERM, USUBJID)",
                        "is_inconsistent_across_dataset(AETERM, keys=[USUBJID])",
                        "the positional key of is_inconsistent_across_dataset is retired —"
                                + " write is_inconsistent_across_dataset(N, keys=[K])" + SAME),
                Arguments.of("is_unique_relationship(AETERM, AEDECOD)",
                        "is_unique_relationship(AETERM, keys=[AEDECOD])",
                        "the positional value of is_unique_relationship is retired — write"
                                + " is_unique_relationship(X, keys=[Y])" + SAME),
                Arguments.of("not is_unique_relationship(AETERM, AEDECOD)",
                        "not is_unique_relationship(AETERM, keys=[AEDECOD])",
                        "the positional value of is_unique_relationship is retired — write"
                                + " is_unique_relationship(X, keys=[Y])" + SAME),
                Arguments.of("is_unique_relationship(AETERM, value=AEDECOD)",
                        "is_unique_relationship(AETERM, keys=[AEDECOD])",
                        "the positional value of is_unique_relationship is retired — write"
                                + " is_unique_relationship(X, keys=[Y])" + SAME),
                Arguments.of("is_last_in_group(AESEQ, group=[USUBJID])",
                        "is_last_in_group(by=AESEQ, group=[USUBJID])",
                        "is_last_in_group takes its sort key by keyword — write by=AESEQ"),
                Arguments.of("present_on_multiple_rows_within(AETERM, within=USUBJID, min_count=2)",
                        "present_on_multiple_rows_within(AETERM, within=USUBJID)",
                        "min_count= on present_on_multiple_rows_within is retired with no"
                                + " replacement — the function fires on more than one"
                                + " occurrence; remove the argument"));
    }


    @ParameterizedTest
    @MethodSource(
    {
            "retiredFunctions", "retiredParameters"
    })
    void inACheckTheRuleAloneFailsWithTheHint(String retired, String replacement, String error)
        throws IOException
    {
        RulePackage pkg = loadPair(rule(retired, null, null), rule(replacement, null, null));
        assertNull(pkg.getRules().get("ok").getLoadError(),
                "the sibling, in the replacement spelling, loads: " + replacement);
        assertEquals(error, pkg.getRules().get("x").getLoadError(), retired);
    }


    @ParameterizedTest
    @MethodSource(
    {
            "retiredFunctions", "retiredParameters"
    })
    void inABindingTheRuleAloneFailsWithTheHint(String retired, String replacement, String error)
        throws IOException
    {
        RulePackage pkg = loadPair(rule("$b", retired, null), rule("$b", replacement, null));
        assertNull(pkg.getRules().get("ok").getLoadError(), replacement);
        assertEquals(error, pkg.getRules().get("x").getLoadError(), retired);
    }


    @ParameterizedTest
    @MethodSource("retiredFunctions")
    void inAMatchDatasetsFilterTheRuleAloneFailsWithTheHint(String retired, String replacement,
            String error)
        throws IOException
    {
        RulePackage pkg = loadPair(rule("not empty(AETERM)", null, retired),
                rule("not empty(AETERM)", null, "not empty(ARM)"));
        assertNull(pkg.getRules().get("ok").getLoadError());
        assertEquals(error, pkg.getRules().get("x").getLoadError(), retired);
    }


    /**
     * R1 / R2: the rule-file keys. {@code Grouping_Variables:} (a restructure into the
     * {@code Grouping:} block) and the spaced {@code Scope.Data Structures} (a silent alias until
     * then) fail to load that rule naming the spelling to write; the sibling in the new spelling
     * loads.
     */
    @org.junit.jupiter.api.Test
    void theRetiredRuleFileKeysAreTheRulesLoadErrorWithTheirHint() throws IOException
    {
        Map<String, Object> flat = rule("not empty(AETERM)", null, null);
        flat.put("Sensitivity", "Group");
        flat.put("Grouping_Variables", List.of("USUBJID"));
        Map<String, Object> block = rule("not empty(AETERM)", null, null);
        block.put("Sensitivity", "Group");
        block.put("Grouping", Map.of("Variables", List.of("USUBJID")));
        RulePackage grouping = loadPair(flat, block);
        assertNull(grouping.getRules().get("ok").getLoadError());
        assertContains(grouping.getRules().get("x").getLoadError(),
                "retired rule field 'Grouping_Variables': write the block"
                        + " Grouping: {Variables: [\u2026]} (the same grouping key)");

        Map<String, Object> spaced = rule("not empty(AETERM)", null, null);
        spaced.put("Scope",
                Map.of("Data Structures", Map.of("Include", List.of("BASIC DATA STRUCTURE"))));
        Map<String, Object> underscored = rule("not empty(AETERM)", null, null);
        underscored.put("Scope",
                Map.of("Data_Structures", Map.of("Include", List.of("BASIC DATA STRUCTURE"))));
        RulePackage scope = loadPair(spaced, underscored);
        assertNull(scope.getRules().get("ok").getLoadError());
        assertContains(scope.getRules().get("x").getLoadError(),
                "retired field 'Scope.Data Structures': rename it to 'Scope.Data_Structures'"
                        + " (the same scope)");
    }


    private static void assertContains(@Nullable String error, String expected)
    {
        org.junit.jupiter.api.Assertions.assertTrue(error != null && error.contains(expected),
                () -> "expected the load error to name '" + expected + "', was: " + error);
    }

    // ------------------------------------------------------------------ helpers


    /** A rule; a binding is {@code $b}, a Filter sits on a {@code DM} join. */
    private static Map<String, Object> rule(String check, @Nullable String binding,
            @Nullable String filter)
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "T-RETIRED"));
        if (binding != null)
        {
            rule.put("Bindings", List.of(Map.of("name", "$b", "expression", binding)));
        }
        rule.put("Check", Map.of("expression", check));
        rule.put("Outcome", Map.of("Message", "m"));
        if (filter != null)
        {
            rule.put("Requirements", Map.of("Variables", Map.of("All", List.of("USUBJID"),
                    "All_Or_None", List.of(List.of("USUBJID", "DM.USUBJID")))));
            rule.put("Match_Datasets", List.of(Map.of("Name", "DM", "Keys", List.of("USUBJID"),
                    "Join_Type", "left", "Filter", filter)));
        }
        return rule;
    }


    private static RulePackage loadPair(Map<String, Object> x, Map<String, Object> ok)
        throws IOException
    {
        ok.put("Core", Map.of("Id", "T-RETIRED-OK"));
        Map<String, Object> rules = new LinkedHashMap<>();
        rules.put("x", x);
        rules.put("ok", ok);
        return RulePackageLoader
                .loadFromString(new ObjectMapper().writeValueAsString(Map.of("rules", rules)));
    }
}
