package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-feature-engine-language} EL4 (O16 #1; owner 2026-10-31 "build it if it fits") — a
 * sort-key-list binding {@code $order: [asc(USUBJID), desc(ORD)]}: legal only in a {@code by=}
 * slot, as the whole value or as a member of a {@code by=} list (flattened), inlined at load so the
 * readers see written keys; any other read is the load error naming the one legal place. Before EL4
 * such a binding was refused at load ("a list binding holds plain literals only"), so each test
 * here was red.
 */
class SortKeyListBindingTest
{

    private static String esc(String s)
    {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }


    private static Rule load(String check, String binding, String outputs)
    {
        String json = "{\"rules\":{\"R\":{\"Core\":{\"Id\":\"R\"},\"Bindings\":[{\"name\":\"$order\","
                + "\"expression\":\"" + esc(binding) + "\"}],\"Check\":{\"expression\":\""
                + esc(check) + "\"},\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[" + outputs
                + "]}}}}";
        try
        {
            Rule r = RulePackageLoader.loadFromString(json).getRules().get("R");
            assertNotNull(r);
            return r;
        }
        catch (java.io.IOException e)
        {
            throw new java.io.UncheckedIOException(e);
        }
    }


    private static List<Long> fired(Rule r)
    {
        assertNull(r.getLoadError(), r::getLoadError);
        RuleExecutionResult result = RuleRunnerCalls.execute(r, NumericSortKeyTest.vs(),
                RealTables.inventoryOf(NumericSortKeyTest.vs()), "VS", null);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result::getStatusMessage);
        List<Long> rows = new ArrayList<>();
        result.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        return rows;
    }


    private static List<Long> written(String check)
    {
        return fired(load(check, "1", "\"USUBJID\""));
    }


    @Test
    void aSortKeyListBindingAnswersAsItsKeysWrittenInPlace()
    {
        String keys = "[asc(USUBJID), desc(ORD)]";
        List<Long> inPlace = written("not is_sorted_by(ORD, by=" + keys + ", within=USUBJID)");
        assertFalse(inPlace.isEmpty(), "premise: the written keys report the order");
        assertEquals(inPlace, fired(
                load("not is_sorted_by(ORD, by=$order, within=USUBJID)", keys, "\"USUBJID\"")),
                "by=$order");
        assertEquals(
                written("not is_sorted_by(ORD, by=[asc(USUBJID), desc(ORD), asc(VISITNMC)],"
                        + " within=USUBJID)"),
                fired(load("not is_sorted_by(ORD, by=[$order, asc(VISITNMC)], within=USUBJID)",
                        keys, "\"USUBJID\"")),
                "a member of a by= list is flattened in place");
        assertEquals(written("is_last_in_group(by=[asc(num(VISITNMC))], group=[USUBJID])"),
                fired(load("is_last_in_group(by=$order, group=[USUBJID])", "[asc(num(VISITNMC))]",
                        "\"USUBJID\"")),
                "a num() key inside the binding");
    }


    @Test
    void readAnywhereElseItIsTheLoadErrorNamingTheOneLegalPlace()
    {
        String sentence = "`$order` is a sort-key list: legal only in a by= slot";
        String keys = "[asc(USUBJID), desc(ORD)]";
        for (String check : List.of("$order == \"x\"", "is_last_in_group(by=ORD, group=$order)",
                "not is_sorted_by(ORD, by=$order, within=USUBJID) and $order == \"x\""))
        {
            String error = String.valueOf(load(check, keys, "\"USUBJID\"").getLoadError());
            assertTrue(error.contains(sentence), check + ": " + error);
        }
        String output = String.valueOf(load("not is_sorted_by(ORD, by=$order, within=USUBJID)",
                keys, "\"USUBJID\", \"$order\"").getLoadError());
        assertTrue(output.contains(sentence), "Output_Variables: " + output);
    }


    @Test
    void aListOfBareColumnsStaysTheShippedNameList()
    {
        assertFalse(SortKeys.isSortKeyList(CheckExpressionParser.parse("[USUBJID, ORD]")),
                "no descriptor, no num(): the name list (E2)");
        assertTrue(SortKeys.isSortKeyList(CheckExpressionParser.parse("[asc(USUBJID), ORD]")));
        assertTrue(SortKeys.isSortKeyList(CheckExpressionParser.parse("[num(VISITNMC)]")));
        assertFalse(SortKeys.isSortKeyList(CheckExpressionParser.parse("[asc(upper(USUBJID))]")),
                "a member that is no sort key");
        assertNull(load("not is_sorted_by(ORD, by=$order, within=USUBJID)", "[USUBJID, ORD]",
                "\"USUBJID\"").getLoadError(), "by=$keys (a name list) loads as shipped");
    }


    /**
     * Engine-language terminal review A L3: a POSITIONAL {@code by} slot takes the sort-key-list
     * binding exactly as the keyword does, so it meets the reader's own refusal — every reader with
     * a {@code by=} takes its keys by keyword, and
     * {@code is_last_in_group($order, group=[USUBJID])} now loads with the error the written keys
     * get, naming the keyword. Before, it kept the reference and loaded with "legal only in a by=
     * slot", naming the slot it stood in.
     */
    @Test
    void aPositionalBySlotMeetsTheReadersOwnRefusal()
    {
        String keys = "[asc(VISITNMC)]";
        String refusal = "is_last_in_group takes its sort key by keyword \u2014 write by=" + keys;
        String written = String
                .valueOf(load("is_last_in_group(" + keys + ", group=[USUBJID])", "1", "\"USUBJID\"")
                        .getLoadError());
        assertTrue(written.contains(refusal), "premise: the written keys are refused " + written);
        String bound = String
                .valueOf(load("is_last_in_group($order, group=[USUBJID])", keys, "\"USUBJID\"")
                        .getLoadError());
        assertTrue(bound.contains(refusal), "positional $order: " + bound);
        assertFalse(bound.contains("legal only in a by= slot"), bound);
    }
}
