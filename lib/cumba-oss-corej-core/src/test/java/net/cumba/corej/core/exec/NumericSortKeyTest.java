package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-feature-engine-language} EL1 — {@code num(COL)} as a sort key in the five {@code by=}
 * slots: the numeric order of a text key ({@code "9"} before {@code "10"}), a cell that does not
 * convert ({@code "UNS"}, {@code ""}) with the missings, an equal-number tie by the cell's own text
 * ({@code "5"} before {@code "5.0"}); {@code is_last_in_group} ranks the converted value
 * ({@code "5"} and {@code "5.0"} tie); every malformed {@code num()} key is a load error with the
 * one sentence. Before EL1 every {@code by=num(X)} was a load error (the computed-member reading),
 * so each end-to-end test here was red.
 */
class NumericSortKeyTest
{

    private static String esc(String s)
    {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }


    private static Rule load(String check)
    {
        String json = "{\"rules\":{\"R\":{\"Core\":{\"Id\":\"R\"},\"Check\":{\"expression\":\""
                + esc(check) + "\"},\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":"
                + "[\"USUBJID\"]}}}}";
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


    /**
     * VS: S1 has a mixed text key (file order {@code "10"}, {@code "UNS"}, {@code "9"}, {@code ""})
     * whose numeric order is 9, 10 and text order "", "10", "9", "UNS"; S2 the tie pair
     * {@code "5.0"}, {@code "5"} (file order). {@code ORD} is ascending in the numeric order of
     * S1's key with the unconvertible cells first, and in S2's text order.
     */
    static IDataTable vs()
    {
        return RealTableFixture.of("VS").str("DOMAIN", "VS", "VS", "VS", "VS", "VS", "VS")
                .str("USUBJID", "S1", "S1", "S1", "S1", "S2", "S2")
                .str("VISITNMC", "10", "UNS", "9", "", "5.0", "5")
                .dbl("ORD", 4.0, 1.0, 3.0, 2.0, 2.0, 1.0).str("VAL", "x", "x", "x", "x", "x", "x")
                .build();
    }


    private static List<Long> fired(String check)
    {
        Rule r = load(check);
        assertNull(r.getLoadError(), () -> check + " -> " + r.getLoadError());
        RuleExecutionResult result = RuleRunnerCalls.execute(r, vs(), RealTables.inventoryOf(vs()),
                "VS", null);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(),
                () -> check + " -> " + result.getStatusMessage());
        List<Long> rows = new ArrayList<>();
        result.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        return rows;
    }


    private static String loadError(String check)
    {
        return String.valueOf(load(check).getLoadError());
    }


    @Test
    void isLastInGroupRanksTheConvertedValue()
    {
        // plain key: text order, "UNS" is the maximum of S1 and "5.0" of S2 (D-W1-2a)
        assertEquals(List.of(2L, 5L), fired("is_last_in_group(by=VISITNMC, group=[USUBJID])"));
        // num key: 10 is the maximum of S1 ("UNS" and "" convert to missing, below every
        // number); "5" and "5.0" are one number in S2, both last
        assertEquals(List.of(1L, 5L, 6L),
                fired("is_last_in_group(by=num(VISITNMC), group=[USUBJID])"));
        assertEquals(List.of(1L, 5L, 6L),
                fired("is_last_in_group(by=[asc(num(VISITNMC))], group=[USUBJID])"));
    }


    @Test
    void isSortedByOrdersByTheConvertedValueThenTheCellsOwnText()
    {
        // ORD follows the num() order: S1 "UNS" / "" first (missings, file order), then 9, 10;
        // S2 "5" before "5.0" (an equal-number tie by the cell's own text, as a plain numeric key)
        assertEquals(List.of(), fired("not is_sorted_by(ORD, by=[num(VISITNMC)], within=USUBJID)"));
        // the text order disagrees in S1, so the plain key reports it
        assertTrue(!fired("not is_sorted_by(ORD, by=[VISITNMC], within=USUBJID)").isEmpty(),
                "control: the plain text key is not this order");
        // nulls="last" moves the unconvertible cells after the numbers: no longer sorted
        assertTrue(!fired("not is_sorted_by(ORD, by=[asc(num(VISITNMC), nulls=\"last\")],"
                + " within=USUBJID)").isEmpty(), "nulls=\"last\" moves the missings");
    }


    @Test
    void sequenceOrdersEachGroupByTheConvertedValue()
    {
        EvaluationContext ctx = EvaluationContext.builder().table(vs()).build();
        Vector v = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(
                "sequence(VISITNMC, group=[USUBJID], by=[asc(num(VISITNMC), nulls=\"last\")])"),
                ctx);
        assertNotNull(v);
        assertEquals(List.of("9", "10", "UNS", ""), v.value(0).resolved(),
                "numbers by value, then the unconvertible cells (file order), nulls=last");
        assertEquals(List.of("5", "5.0"), v.value(4).resolved(), "the tie by the cell's own text");
        Vector plain = ExprCompiler.evaluateValueExpression(CheckExpressionParser
                .parse("sequence(VISITNMC, group=[USUBJID], by=[asc(VISITNMC)])"), ctx);
        assertNotNull(plain);
        assertEquals(List.of("", "10", "9", "UNS"), plain.value(0).resolved(),
                "control: the plain key of a mixed text column orders as text");
    }


    @Test
    void theSingleKeyReadersOrderByTheConvertedValue()
    {
        // empty_within_except_last_row: VAL is never empty — the ordering only decides which row
        // is last; a blank VAL on S1's text-last row ("UNS") but not on its num-last row ("10")
        IDataTable t = RealTableFixture.of("VS").str("DOMAIN", "VS", "VS", "VS")
                .str("USUBJID", "S1", "S1", "S1").str("VISITNMC", "10", "UNS", "9")
                .str("VAL", "", "x", "x").build();
        Rule r = load("empty_within_except_last_row(VAL, group=USUBJID, by=num(VISITNMC))");
        assertNull(r.getLoadError(), r::getLoadError);
        RuleExecutionResult num = RuleRunnerCalls.execute(r, t, RealTables.inventoryOf(t), "VS",
                null);
        assertEquals(RuleExecutionStatus.EXECUTED, num.getStatus(), num::getStatusMessage);
        assertEquals(List.of(), num.getViolations(),
                "under num() the empty VAL sits on the last row (10): no finding");
        Rule plain = load("empty_within_except_last_row(VAL, group=USUBJID, by=VISITNMC)");
        RuleExecutionResult text = RuleRunnerCalls.execute(plain, t, RealTables.inventoryOf(t),
                "VS", null);
        assertEquals(1, text.getViolations().size(),
                "control: as text \"UNS\" is last, so the empty VAL of \"10\" is reported");
        // has_next_corresponding_record loads with a num() key
        assertNull(load("not has_next_corresponding_record(VAL, VAL, within=USUBJID,"
                + " by=num(VISITNMC))").getLoadError());
    }


    @Test
    void aMalformedNumericKeyIsALoadErrorWithTheOneSentence()
    {
        for (String key : List.of("num(upper(VISITNMC))", "num(\"VISITNMC\")"))
        {
            String error = loadError("not is_sorted_by(ORD, by=[" + key + "], within=USUBJID)");
            assertTrue(error.contains("takes one written column — write num(COL)"),
                    key + ": " + error);
        }
        String wrapped = loadError(
                "not is_sorted_by(ORD, by=[num(asc(VISITNMC))], within=USUBJID)");
        assertTrue(wrapped.contains("write asc(num(COL))"), wrapped);
        // the single-key readers keep O17: one ascending key
        String desc = loadError("is_last_in_group(by=[desc(num(VISITNMC))], group=[USUBJID])");
        assertTrue(desc.contains("not supported for is_last_in_group"), desc);
        // num() outside a by= slot keeps today's per-row refusal
        String group = loadError("is_last_in_group(by=VISITNMC, group=[num(VISITNMC)])");
        assertTrue(!"null".equals(group), "num() in group= is still refused: " + group);
    }


    @Test
    void anAbsentColumnInsideNumOrdersNothing()
    {
        // EL1-Q1 (a), EC-44: exactly an absent plain key — is_last_in_group answers the empty
        // result; is_sorted_by ignores the key (it orders nothing), as for by=[NOSUCH]
        assertEquals(List.of(), fired("is_last_in_group(by=num(NOSUCH), group=[USUBJID])"));
        assertEquals(fired("is_last_in_group(by=NOSUCH, group=[USUBJID])"),
                fired("is_last_in_group(by=num(NOSUCH), group=[USUBJID])"));
        assertEquals(fired("not is_sorted_by(ORD, by=[NOSUCH], within=USUBJID)"),
                fired("not is_sorted_by(ORD, by=[num(NOSUCH)], within=USUBJID)"));
    }
}
