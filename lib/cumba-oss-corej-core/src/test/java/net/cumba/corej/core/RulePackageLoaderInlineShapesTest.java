package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import net.cumba.corej.core.model.Rule;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Load-time shape refusals of {@link RulePackageLoader} read at every place a rule can write the
 * refused shape: a sort-key-list binding read outside a {@code by=} slot (EL4), and the loader's
 * own wording of the duration day-window refusal (EL4 / runbook W1b DO).
 */
class RulePackageLoaderInlineShapesTest
{

    private static String esc(String aText)
    {
        return aText.replace("\\", "\\\\").replace("\"", "\\\"");
    }


    /** A rule with the given bindings ({@code name}, {@code expression} pairs) and Check. */
    private static @Nullable String loadError(String aCheck, String... aBindings) throws IOException
    {
        StringBuilder bindings = new StringBuilder();
        for (int i = 0; i < aBindings.length; i += 2)
        {
            bindings.append(i == 0 ? "" : ",").append("{\"name\":\"").append(aBindings[i])
                    .append("\",\"expression\":\"").append(esc(aBindings[i + 1])).append("\"}");
        }
        String json = "{\"rules\":{\"R\":{\"Core\":{\"Id\":\"R\"},\"Sensitivity\":\"Record\","
                + "\"Bindings\":[" + bindings + "],\"Check\":{\"expression\":\"" + esc(aCheck)
                + "\"},\"Outcome\":{\"Message\":\"m\"}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("R");
        assertNotNull(rule);
        return rule.getLoadError();
    }


    /**
     * EL4: a sort-key-list binding read anywhere but a {@code by=} slot is the load error naming
     * the one legal place — on the right of a comparison, under {@code or} / {@code not}, as a list
     * element, as a call's positional argument, and in another binding.
     */
    @Test
    void aSortKeyListReadOutsideBySlotsIsRefusedWhereverItStands() throws IOException
    {
        String sentence = "`$order` is a sort-key list: legal only in a by= slot";
        String keys = "[asc(USUBJID), desc(ORD)]";
        for (String check : List.of("\"x\" == $order", "not empty(USUBJID) or $order == \"x\"",
                "not ($order == \"x\")", "USUBJID in [$order]", "count($order) > 0"))
        {
            String error = loadError(check, "$order", keys);
            assertNotNull(error, check);
            assertTrue(error.contains(sentence), () -> check + ": " + error);
        }
        String inBinding = loadError("$n > 0", "$order", keys, "$n", "count($order)");
        assertNotNull(inBinding);
        assertTrue(inBinding.contains(sentence), inBinding);
    }


    /**
     * The legal place beside other terms: inlined into its {@code by=} slot, the binding leaves no
     * read behind in the Check's other {@code and} terms.
     */
    @Test
    void aSortKeyListInItsBySlotBesideOtherTermsLoads() throws IOException
    {
        assertNull(loadError(
                "not is_sorted_by(ORD, by=$order, within=USUBJID) and" + " not empty(USUBJID)",
                "$order", "[asc(USUBJID), desc(ORD)]"));
        assertNull(loadError(
                "not is_sorted_by(ORD, by=$order, within=USUBJID) or" + " not empty(USUBJID)",
                "$order", "[asc(USUBJID), desc(ORD)]"));
    }


    /** A rule whose Check is the given JSON tree ({@code all} / {@code any} / {@code not}). */
    private static @Nullable String treeLoadError(String aCheckJson) throws IOException
    {
        String json = "{\"rules\":{\"R\":{\"Core\":{\"Id\":\"R\"},\"Sensitivity\":\"Record\","
                + "\"Check\":" + aCheckJson + ",\"Outcome\":{\"Message\":\"m\"}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("R");
        assertNotNull(rule);
        return rule.getLoadError();
    }


    private static String leaf(String aExpression)
    {
        return "{\"expression\":\"" + esc(aExpression) + "\"}";
    }


    /**
     * A dot-ended column name is refused wherever the rule names it: in a binding's expression and
     * in a Match_Datasets {@code Filter}, not only in the Check.
     */
    @Test
    void aDotEndedNameInABindingOrAFilterIsRefused() throws IOException
    {
        String named = "'AE.', which ends with a dot";
        String inBinding = loadError("$x == \"a\"", "$x", "colref(\"AE.\")");
        assertNotNull(inBinding);
        assertTrue(inBinding.contains(named), inBinding);
        String json = "{\"rules\":{\"R\":{\"Core\":{\"Id\":\"R\"},\"Sensitivity\":\"Record\","
                + "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"],"
                + "\"Filter\":\"colref(\\\"AE.\\\") == \\\"x\\\"\"}],"
                + "\"Check\":{\"expression\":\"AETERM == DM.ARM\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("R");
        assertNotNull(rule);
        String inFilter = rule.getLoadError();
        assertNotNull(inFilter);
        assertTrue(inFilter.contains(named), inFilter);
    }


    /**
     * EC-51: an inline {@code missing_values=} is validated in every level of an {@code all} /
     * {@code not} Check tree — the polarity of its consumer and its value.
     */
    @Test
    void inlineMissingValuesAreValidatedInEveryLevelOfACheckTree() throws IOException
    {
        assertEquals("`missing_values: indeterminate` on `min_date(…) inline` is consumed by the"
                + " positive-polarity leaf `greater_than`, which reads an undeterminable extreme as"
                + " \"no violation\" and would silence the check instead of reporting it",
                treeLoadError("{\"all\":[" + leaf("not empty(EXSTDTC)") + "," + leaf(
                        "min_date(EXSTDTC, group=[USUBJID], missing_values=\"indeterminate\")"
                                + " > EXSTDTC")
                        + "]}"));
        assertEquals("`missing_values` must be `skip` or `indeterminate`, got `nope`",
                treeLoadError("{\"not\":" + leaf(
                        "min_date(EXSTDTC, group=[USUBJID], missing_values=\"nope\") != EXSTDTC")
                        + "}"));
    }


    /**
     * The duration day window is refused at load in the loader's own words (the compiler's refusal
     * of the same call is the defence in depth behind it).
     */
    @Test
    void aDurationDayWindowIsTheLoadersRefusal() throws IOException
    {
        assertEquals("`has_next_corresponding_record` relation=\"same_or_next_day\" compares dates;"
                + " a duration has no calendar day — drop duration(…) or use \"<=\" / \">=\"",
                loadError("not has_next_corresponding_record(duration(SEENDTC), duration(SESTDTC),"
                        + " within=USUBJID, by=SESEQ, relation=\"same_or_next_day\")"));
    }
}
