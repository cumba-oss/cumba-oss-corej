package net.cumba.corej.core.expr.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.datatable.report.Severity;
import org.junit.jupiter.api.Test;

/**
 * Stage A's boundaries and index arithmetic (Pack CJ-2 W7, the BOUND / IDX rows of
 * {@link StageAChecker}): the locating text's length limit, the alias chain's hop bound, the
 * walked-child index of a keyword argument and a matched dataset's own name as a reference. Each is
 * asserted on both sides of its bound. (A leading-dot name is owner ruling C128's load error, not
 * yet built, so its boundaries stay unpinned.)
 */
class StageACheckerBoundaryTest
{

    private static final String ID = "T-STAGEA-W7";

    private static Rule rule()
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId(ID);
        rule.setCore(core);
        rule.setId(ID);
        return rule;
    }


    private static StageAReport check(Rule rule, String expression)
    {
        SequencedMap<Severity, Expr> levels = new LinkedHashMap<>();
        levels.put(Severity.ERROR, CheckExpressionParser.parse(expression));
        return StageAChecker.check(rule, levels);
    }


    private static List<String> messagesOf(StageAReport report, StageAErrorKind kind)
    {
        return report.findings().stream().filter(f -> f.kind() == kind).map(StageAFinding::message)
                .toList();
    }


    private static Rule joining(String name)
    {
        Rule rule = rule();
        MatchDataset match = new MatchDataset();
        match.setName(name);
        match.setKeys(List.of("USUBJID"));
        match.setJoinType("left");
        rule.setMatchDatasets(List.of(match));
        return rule;
    }

    // ------------------------------------------------------------------
    // at(): the locating text is cut only PAST 120 characters
    // ------------------------------------------------------------------


    /**
     * The accessor call {@code var_label("<name>", "DATA", dataset=5)} printed at {@code length}.
     */
    private static String accessorOfPrintedLength(int length)
    {
        String shell = "var_label(\"\", \"DATA\", dataset=5)";
        Expr probe = CheckExpressionParser.parse(shell + " == \"L\"");
        int base = ExpressionPrinter.print(((Expr.Binary) probe).left()).length();
        return "var_label(\"" + "N".repeat(length - base) + "\", \"DATA\", dataset=5)";
    }


    @Test
    void aLocatingTextOfExactly120CharactersIsQuotedWhole()
    {
        String call = accessorOfPrintedLength(120);
        assertEquals(120, call.length(), "the printer spells the call as written");
        List<String> messages = messagesOf(check(rule(), call + " == \"L\""),
                StageAErrorKind.PARAMETER_TYPE);
        assertEquals(1, messages.size(), messages::toString);
        assertEquals(" (" + call + ")",
                messages.get(0).substring(messages.get(0).length() - call.length() - 3));

        String longer = accessorOfPrintedLength(121);
        List<String> cut = messagesOf(check(rule(), longer + " == \"L\""),
                StageAErrorKind.PARAMETER_TYPE);
        assertEquals(1, cut.size(), cut::toString);
        String expected = " (" + longer.substring(0, 117) + "...)";
        assertEquals(expected, cut.get(0).substring(cut.get(0).length() - expected.length()));
    }

    // ------------------------------------------------------------------
    // liftedTypeSource: an alias chain is followed for at most bindingCount hops
    // ------------------------------------------------------------------


    @Test
    void anAliasChainIsFollowedForAtMostTheBindingCount()
    {
        Map<String, Expr> bindings = Map.of("$b", CheckExpressionParser.parse("$a"), "$a",
                CheckExpressionParser.parse("trim(AETERM)"));
        Expr root = CheckExpressionParser.parse("$b");
        ExprType direct = StageAChecker.liftedTypeSource(bindings.get("$a"), bindings::get, 0);
        assertNotNull(direct, "the chain's root call has a type source");
        assertEquals(direct, StageAChecker.liftedTypeSource(root, bindings::get, 2),
                "two hops under a bound of two reach the root");
        assertNull(StageAChecker.liftedTypeSource(root, bindings::get, 1),
                "a chain longer than the bound ends as no type source");
    }

    // ------------------------------------------------------------------
    // the walked child of a keyword argument is the one at ITS position
    // ------------------------------------------------------------------


    /**
     * {@code computedAccessorOperands}: behind another keyword argument, {@code dataset=} is still
     * judged on its own walked child — a number there is refused even after {@code stem=}.
     */
    @Test
    void aDatasetOperandBehindAnotherKeywordIsJudgedOnItsOwnChild()
    {
        List<String> messages = messagesOf(
                check(rule(), "var_label(\"AESEV\", \"DATA\", stem=\"*DT\", dataset=5) == \"L\""),
                StageAErrorKind.PARAMETER_TYPE);
        // the call is walked in its authored keyword order (Expr.Call keeps it); the locating
        // text prints the keywords sorted
        assertEquals(List.of(
                "Check (ERROR): var_label takes no stem= argument: only label_template selects a"
                        + " stem",
                "Check (ERROR): var_label dataset= must be a string (a literal, or an expression"
                        + " answering one), not number (var_label(\"AESEV\", \"DATA\", dataset=5,"
                        + " stem=\"*DT\"))"),
                messages);
    }


    /**
     * {@code judgeSetOperatorFixedSlots}: with every operand given by keyword, the second keyword's
     * operand is judged on its own walked child.
     */
    @Test
    void aSetOperatorsSecondKeywordOperandIsJudgedOnItsOwnChild()
    {
        List<String> messages = messagesOf(
                check(rule(), "is_ordered_subset_of(name=AETERM, value=upper(\"x\"))"),
                StageAErrorKind.PARAMETER_TYPE);
        assertEquals(List.of("Check (ERROR): is_ordered_subset_of's value operand must be a list,"
                + " not string" + " (is_ordered_subset_of(name=AETERM, value=upper(\"x\")))"),
                messages);
    }

    // ------------------------------------------------------------------
    // checkMatchDatasets: a reference LONGER than the entry name is the merged-column suspect
    // ------------------------------------------------------------------


    @Test
    void aReferenceSpellingExactlyTheEntryNameIsNoMergedColumnSuspect()
    {
        Rule rule = joining("TA");
        assertEquals(List.of(),
                messagesOf(check(rule, "TA == \"x\""), StageAErrorKind.MERGED_COLUMN_UNQUALIFIED));
        assertEquals(
                List.of("'TAX' looks like an unqualified reference to a column of matched"
                        + " dataset 'TA' (D62: a merged column is always qualified)"),
                messagesOf(check(rule, "TAX == \"x\""), StageAErrorKind.MERGED_COLUMN_UNQUALIFIED));
    }
}
