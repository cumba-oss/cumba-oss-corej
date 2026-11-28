package net.cumba.corej.core.expr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import org.junit.jupiter.api.Test;

/**
 * Runbook W4 MA6 ({@code PLAN-metadata-accessor-default-level} table 2 rows 13-16, D4 / D6, V13;
 * coordinator W4-D10): the 44 metadata aliases of §4.3 and {@code library_variable_label_template}
 * (the 45th, V13) are refused in expressions — a Check level, a binding, a {@code Match_Datasets}
 * Filter — as the RULE's load error with a hint naming the accessor spelling, in the loader's
 * per-rule seam beside the retired call names ({@code var_is_null}): one rule is parked, its
 * package and its siblings load. They stay legal {@code Output_Variables} report columns.
 * {@code PLAN-language-retirements} O1 adds the second roster — {@code variable_name},
 * {@code variable_value} and the fifteen operands the loader lowered — under the same refusal.
 */
class RetiredMetadataAliasTest
{

    /** §4.3's 44 + {@code library_variable_label_template} (V13), written out — not derived. */
    private static final Set<String> ROSTER = Set.of("dataset_class", "dataset_domain",
            "dataset_label", "dataset_name", "define_dataset_class", "define_dataset_label",
            "define_dataset_name", "library_dataset_class", "library_dataset_label",
            "library_dataset_name", "variable_data_type", "variable_format", "variable_label",
            "variable_length", "define_variable_ccode", "define_variable_codelist",
            "define_variable_codelist_coded_codes", "define_variable_codelist_coded_values",
            "define_variable_codelist_extended_values", "define_variable_core",
            "define_variable_data_type", "define_variable_external_dictionary",
            "define_variable_external_dictionary_version", "define_variable_has_codelist",
            "define_variable_has_comment", "define_variable_has_method", "define_variable_label",
            "define_variable_length", "define_variable_name", "define_variable_ordinal",
            "define_variable_origin_type", "define_variable_role", "library_variable_ccode",
            "library_variable_codelist", "library_variable_codelist_coded_codes",
            "library_variable_codelist_coded_values", "library_variable_codelist_extensible",
            "library_variable_core", "library_variable_data_type", "library_variable_label",
            "library_variable_length", "library_variable_name", "library_variable_ordinal",
            "library_variable_role", "library_variable_label_template");

    /**
     * {@code PLAN-language-retirements} O1 (owner 2026-10-24): the second roster — §4.3's other 20
     * operands less the three that stay — with the hint each is written as, written out.
     */
    private static final Map<String, String> BARE = Map.ofEntries(
            Map.entry("variable_name", "varname()"), Map.entry("variable_value", "value()"),
            Map.entry("variable_size", "var_length()"),
            Map.entry("variable_max_size", "max_value_length()"),
            Map.entry("variable_value_length", "vlm_value_length()"),
            Map.entry("record_count", "record_count()"),
            Map.entry("define_vlm_data_type", "vlm_data_type()"),
            Map.entry("define_vlm_length", "vlm_length()"),
            Map.entry("define_vlm_mandatory", "vlm_mandatory()"),
            Map.entry("define_vlm_codelist_coded_values", "vlm_codelist_coded_values()"),
            Map.entry("define_vlm_codelist_coded_codes", "vlm_codelist_coded_codes()"),
            Map.entry("define_vlm_type_conforms", "vlm_type_conforms()"),
            Map.entry("define_vlm_codelist_extensible", "vlm_codelist_extensible()"),
            Map.entry("define_vlm_has_codelist", "vlm_has_codelist()"),
            Map.entry("define_vlm_decode_matches", "vlm_decode_matches()"),
            Map.entry("library_variable_code_pair_matches", "library_variable_code_pair_matches()"),
            Map.entry("define_variable_decode_matches", "define_variable_decode_matches()"));

    /**
     * The operands of §4.3 that stay legal in expressions, and the exact carry-over labels added
     * beside them (owner ruling 2026-11-28, rule round 2026-11-SA: label comparisons are exact).
     */
    private static final List<String> KEPT = List.of("dataset_metadata",
            "library_variable_label_values", "library_variable_published_label_values",
            "library_variable_data_type_values");

    @Test
    void theRosterIsExactlyTheFortyFourAliasesAndTheLabelTemplate()
    {
        assertEquals(45, ROSTER.size());
        assertEquals(new TreeSet<>(ROSTER),
                new TreeSet<>(MetadataOperandMapping.retiredOperands()));
        assertEquals(17, BARE.size());
        assertEquals(new TreeSet<>(BARE.keySet()),
                new TreeSet<>(MetadataOperandMapping.retiredBareOperands()));
        for (String kept : KEPT)
        {
            assertTrue(BuiltinRegistry.isBuiltin(kept), kept);
            assertFalse(MetadataOperandMapping.isRetiredInExpressions(kept), kept);
        }
        // every registered operand is retired (either roster) or kept: the 65 of V13, + 1 (the
        // exact carry-over labels, rule round 2026-11-SA)
        Set<String> all = new TreeSet<>(ROSTER);
        all.addAll(BARE.keySet());
        all.addAll(KEPT);
        assertEquals(new TreeSet<>(BuiltinRegistry.names()), all);
    }


    @Test
    void theHintIsTheAccessorSpellingWithTheAnchorAndTheDataLevelElided()
    {
        assertEquals("ds_name()", MetadataOperandMapping.retiredOperandHint("dataset_name"));
        assertEquals("ds_domain()", MetadataOperandMapping.retiredOperandHint("dataset_domain"));
        assertEquals("var_label()", MetadataOperandMapping.retiredOperandHint("variable_label"));
        assertEquals("var_type()", MetadataOperandMapping.retiredOperandHint("variable_data_type"));
        assertEquals("ds_class(\"LIBRARY\")",
                MetadataOperandMapping.retiredOperandHint("library_dataset_class"));
        assertEquals("var_codelist_coded_codes(\"DEFINE\")",
                MetadataOperandMapping.retiredOperandHint("define_variable_codelist_coded_codes"));
        assertEquals("var_codelist_coded_values(\"LIBRARY\")", MetadataOperandMapping
                .retiredOperandHint("library_variable_codelist_coded_values"));
        assertEquals("label_template(\"LIBRARY\")",
                MetadataOperandMapping.retiredOperandHint("library_variable_label_template"));
        for (String alias : ROSTER)
        {
            String hint = MetadataOperandMapping.retiredOperandHint(alias);
            assertNotNull(hint, alias);
            assertFalse(hint.contains("variable_name") || hint.contains("\"DATA\""),
                    alias + " -> " + hint);
            // the hint is itself a legal expression
            assertNotNull(CheckExpressionParser.parse(hint), hint);
        }
        for (String kept : KEPT)
        {
            assertNull(MetadataOperandMapping.retiredOperandHint(kept), "kept operand " + kept);
        }
    }


    @Test
    void theBareOperandHintsAreTheWrittenReplacements()
    {
        BARE.forEach((operand, hint) -> assertEquals(hint,
                MetadataOperandMapping.retiredOperandHint(operand), operand));
    }


    /** O1: the same per-rule refusal, in a Check, a binding and a Filter, with the same text. */
    @Test
    void eachBareOperandIsTheRulesLoadErrorWithItsHintInACheckABindingAndAFilter()
        throws IOException
    {
        for (String operand : BARE.keySet())
        {
            RulePackage pkg = loadPair(rule("not empty(" + operand + ")", null, null));
            assertRetired(operand, pkg.getRules().get("x").getLoadError());
            assertNull(pkg.getRules().get("ok").getLoadError(), "the sibling loads");
            assertRetired(operand, loadPair(rule("$b == \"X\"", "len(" + operand + ")", null))
                    .getRules().get("x").getLoadError());
            assertRetired(operand, loadPair(rule("not empty(ARM)", null, operand + " == \"DM\""))
                    .getRules().get("x").getLoadError());
        }
        assertRetired("variable_name", loadPair(rule("var_is_empty(variable_name)", null, null))
                .getRules().get("x").getLoadError());
    }


    @Test
    void theBareOperandReplacementsLoad() throws IOException
    {
        for (String hint : BARE.values())
        {
            String error = loadPair(rule("not empty(" + hint + ")", null, null)).getRules().get("x")
                    .getLoadError();
            assertNull(error, hint + " -> " + error);
        }
    }


    @Test
    void theBareOperandsStayLegalOutputVariables() throws IOException
    {
        Map<String, Object> rule = rule("not empty(AETERM)", null, null);
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables",
                List.copyOf(new TreeSet<>(BARE.keySet()))));
        Rule loaded = loadPair(rule).getRules().get("x");
        assertNull(loaded.getLoadError(), loaded.getLoadError());
    }


    @Test
    void eachAliasInACheckIsTheRulesLoadErrorWithItsHint() throws IOException
    {
        for (String alias : ROSTER)
        {
            RulePackage pkg = loadPair(rule(alias + " == \"X\"", null, null));
            assertRetired(alias, pkg.getRules().get("x").getLoadError());
            assertNull(pkg.getRules().get("ok").getLoadError(),
                    "a sibling rule of the same package loads clean: the per-rule channel");
        }
    }


    @Test
    void eachAliasInABindingIsTheRulesLoadErrorWithItsHint() throws IOException
    {
        for (String alias : ROSTER)
        {
            // a Check-ed rule reading the binding, and a Check-less rule
            assertRetired(alias, loadPair(rule("$b == \"X\"", "len(" + alias + ")", null))
                    .getRules().get("x").getLoadError());
            Map<String, Object> checkless = rule(null, alias, null);
            assertRetired(alias, loadPair(checkless).getRules().get("x").getLoadError());
        }
    }


    @Test
    void eachAliasInAMatchDatasetsFilterIsTheRulesLoadErrorWithItsHint() throws IOException
    {
        for (String alias : ROSTER)
        {
            assertRetired(alias, loadPair(rule("not empty(ARM)", null, alias + " == \"DM\""))
                    .getRules().get("x").getLoadError());
        }
        assertNull(loadPair(rule("not empty(ARM)", null, "ds_name() == \"DM\"")).getRules().get("x")
                .getLoadError(), "the accessor spelling in a Filter loads");
    }


    @Test
    void anAliasNestedDeepInACheckIsRefusedToo() throws IOException
    {
        assertRetired("variable_label",
                loadPair(rule("not empty(AETERM) and (len(upper(variable_label)) > 40"
                        + " or AETERM in [variable_label])", null, null)).getRules().get("x")
                                .getLoadError());
    }


    /**
     * Every hint is a spelling that LOADS — read through a type-neutral probe
     * ({@code not empty(<hint>)}), so a hint whose accessor returns a number, a boolean or a list
     * is judged too, and ANY load error fails the row, not only the retired-operand one (W4 fold,
     * R5 P3-L1: {@code len(<hint>) > 0} could fail on the probe's type, and the old assertion
     * admitted every other error).
     */
    @Test
    void theAccessorSpellingsLoad() throws IOException
    {
        for (String alias : ROSTER)
        {
            String hint = MetadataOperandMapping.retiredOperandHint(alias);
            String error = loadPair(rule("not empty(" + hint + ")", null, null)).getRules().get("x")
                    .getLoadError();
            assertNull(error, alias + ": " + hint + " -> " + error);
        }
    }


    @Test
    void theKeptOperandsAreNeverTheRetiredOperandError() throws IOException
    {
        for (String kept : KEPT)
        {
            String error = loadPair(rule("len(" + kept + ") > 0", null, null)).getRules().get("x")
                    .getLoadError();
            assertFalse(error != null && error.contains("retired operand"), kept + " -> " + error);
        }
    }


    @Test
    void theAliasesStayLegalOutputVariables() throws IOException
    {
        for (String alias : ROSTER)
        {
            assertTrue(BuiltinRegistry.isBuiltin(alias), alias);
            assertNotNull(MetadataOperandMapping.forwardOperand(alias), alias);
        }
        Map<String, Object> rule = rule("not empty(AETERM)", null, null);
        rule.put("Outcome",
                Map.of("Message", "m", "Output_Variables",
                        List.of("AETERM", "dataset_name", "variable_label",
                                "library_variable_label_template",
                                "define_variable_codelist_coded_codes")));
        Rule loaded = loadPair(rule).getRules().get("x");
        assertNull(loaded.getLoadError(), loaded.getLoadError());
    }

    // ------------------------------------------------------------------ helpers


    private static void assertRetired(String alias, String error)
    {
        assertNotNull(error, alias + ": no load error");
        assertTrue(error.contains("retired operand '" + alias + "': the bare metadata operands were"
                + " retired in expressions"), error);
        String meaning = "variable_value".equals(alias)
                ? "(the current variable's row value \u2014 the bare operand read a missing value"
                        + " in an expression, on every row)"
                : "(same value)";
        assertTrue(error.contains(
                "write " + MetadataOperandMapping.retiredOperandHint(alias) + " " + meaning),
                error);
        assertTrue(error.contains("stays valid as an Output_Variables report column"), error);
    }


    /** A rule {@code x}; a null Check makes it Check-less, a binding is {@code $b}. */
    private static Map<String, Object> rule(String check, String binding, String filter)
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "T-MA6"));
        if (binding != null)
        {
            rule.put("Bindings", List.of(Map.of("name", "$b", "expression", binding)));
        }
        if (check != null)
        {
            rule.put("Check", Map.of("expression", check));
        }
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


    /** {@code x} beside a clean sibling {@code ok}. */
    private static RulePackage loadPair(Map<String, Object> x) throws IOException
    {
        Map<String, Object> ok = rule("not empty(AETERM)", null, null);
        ok.put("Core", Map.of("Id", "T-MA6-OK"));
        Map<String, Object> rules = new LinkedHashMap<>();
        rules.put("x", x);
        rules.put("ok", ok);
        return RulePackageLoader
                .loadFromString(new ObjectMapper().writeValueAsString(Map.of("rules", rules)));
    }
}
