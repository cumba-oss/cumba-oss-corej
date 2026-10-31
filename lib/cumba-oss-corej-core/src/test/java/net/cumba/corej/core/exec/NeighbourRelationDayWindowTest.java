package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.CheckCondition;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * EL4 ({@code PLAN-engine-limits-unowned} §6a, owner EL-Q2 (a)) —
 * {@code relation="same_or_next_day"} on {@code has_next_corresponding_record}: identity, or the
 * next start falls on the end's calendar day or the day after, decided on the two date hulls (D71).
 * Every row of §6a's pair table end to end, from the authored text through
 * {@code installNativeExpr} and {@code RuleRunner}, with the shipped {@code "<="} arm beside it so
 * the movement classes (M1 a complete gap starts firing, M2 a partial pair the hulls leave open
 * stops firing, M3 an overlap or a blank end keeps firing) are asserted, not inferred.
 */
class NeighbourRelationDayWindowTest
{

    private static final String WINDOW = ", relation=\"same_or_next_day\"";

    private static final String AT_MOST = ", relation=\"<=\"";

    private static Rule rule(String relationKwarg)
    {
        String text = "not has_next_corresponding_record(SEENDTC, SESTDTC, keep_missings=false, "
                + "by=SESEQ" + relationKwarg + ", within=USUBJID)";
        CheckCondition check = new CheckConditionExpression(CheckExpressionParser.parse(text),
                text);
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("EL4-" + relationKwarg.replaceAll("[^A-Za-z=<>_]", ""));
        rule.setCore(core);
        rule.setCheck(check);
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("m");
        outcome.setOutputVariables(List.of());
        rule.setOutcome(outcome);
        RulePackageLoader.installNativeExpr(rule);
        return rule;
    }


    /** Two SE rows of one subject: row 1 ends {@code end}, row 2 starts {@code nextStart}. */
    private static IDataTable pair(String end, String nextStart)
    {
        return MockTable.of().name("SE").col("USUBJID", "S-001", "S-001").col("SESEQ", "1", "2")
                .col("SESTDTC", "2019-12-01", nextStart).col("SEENDTC", end, "2020-02-01").build();
    }


    private static Set<Long> firedRows(Rule rule, IDataTable table)
    {
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, table);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(),
                () -> String.valueOf(result.getStatusMessage()));
        return result.getViolations().stream().map(Violation::getRowNumber)
                .collect(Collectors.toSet());
    }


    /** The §6a red-first table: end / next start / window fires / {@code "<="} fires / class. */
    @ParameterizedTest(name = "{0} -> {1}: window fires={2}, <= fires={3} ({4})")
    @CsvSource(
    {
            "2020-01-01, 2020-01-02, false, false, adjacent days",
            "2020-01-01T10:00, 2020-01-01T10:00, false, false, same instant - identity",
            "2020-01-01, 2020-01-01, false, false, same day",
            "2020-01-01, 2020-01-03, true, false, M1 a 2-day gap",
            "2019-12-01, 2020-01-15, true, false, M1 a six-week gap",
            "2020-01, 2020-03-05, true, false, M1 partial end with a certain gap",
            "2020-01, 2020-01-15, false, true, M2 a partial pair the hulls leave open",
            "2020-01-05, 2020-01-03, true, true, M3 a certain overlap",
            "2020-01-01T08:00, 2020-01-02T20:00, false, false, 36 h apart but the next day",
            "2020-01-01T08:00, 2020-01-01T07:00, true, true, M3 an overlap within the day",
            "2020-01, 2020-01, false, false, the same month value - identity",
            "2019-12-31, 2020-01, false, false, partial start that may be the next day",
    })
    void thePairTable(String end, String nextStart, boolean windowFires, boolean atMostFires,
            String label)
    {
        IDataTable t = pair(end, nextStart);
        assertEquals(windowFires ? Set.of(1L) : Set.of(), firedRows(rule(WINDOW), t), label);
        assertEquals(atMostFires ? Set.of(1L) : Set.of(), firedRows(rule(AT_MOST), t),
                "the \"<=\" arm beside it: " + label);
    }


    /**
     * R5 / EC-87 D-3: a blank, {@code UNKNOWN} or unpositionable end keeps its identity disposition
     * — the window answers {@code false} on it, so a blank {@code SEENDTC} on a non-last element
     * keeps firing (SENDIG SE Assumption 1); the last element is never judged.
     */
    @Test
    void aBlankOrUnpositionableEndKeepsFiringAndTheLastElementIsNeverJudged()
    {
        for (String end : List.of("", "UNKNOWN", "----01-02", "2020-02-30"))
        {
            assertEquals(Set.of(1L), firedRows(rule(WINDOW), pair(end, "2020-01-02")),
                    "end `" + end + "`");
        }
        // identity still holds for two equal unpositionable cells
        assertEquals(Set.of(), firedRows(rule(WINDOW), pair("UNKNOWN", "UNKNOWN")));
    }


    /** R7 / D35: a numeric pair has no calendar day — the rule's ERROR, naming both columns. */
    @Test
    void aNumericPairIsTheRulesError()
    {
        IDataTable numNum = MockTable.of().name("SE").col("USUBJID", "S-001", "S-001")
                .col("SESEQ", "1", "2").colLong("SESTDTC", 1L, 2L).colLong("SEENDTC", 1L, 9L)
                .build();
        RuleExecutionResult res = RuleRunnerCalls.execute(rule(WINDOW), numNum);
        assertEquals(RuleExecutionStatus.ERROR, res.getStatus());
        String msg = String.valueOf(res.getStatusMessage());
        assertTrue(msg.contains("SEENDTC and SESTDTC are declared Num")
                && msg.contains("relation=\"same_or_next_day\"")
                && msg.contains("a number has no calendar day"), msg);
    }


    /** A Num/Char pair is the shipped mismatch ERROR, as under the order relations. */
    @Test
    void aNumericCharacterPairIsTheShippedMismatchError()
    {
        IDataTable numChar = MockTable.of().name("SE").col("USUBJID", "S-001", "S-001")
                .col("SESEQ", "1", "2").col("SESTDTC", "2019-12-01", "2020-01-02")
                .colLong("SEENDTC", 5L, 9L).build();
        RuleExecutionResult res = RuleRunnerCalls.execute(rule(WINDOW), numChar);
        assertEquals(RuleExecutionStatus.ERROR, res.getStatus());
        String msg = String.valueOf(res.getStatusMessage());
        assertTrue(msg.contains("SEENDTC is declared Num and SESTDTC is declared Char"), msg);
    }


    /**
     * T5, always for this spelling and before any ERROR: an all-blank end typed Num (the XLSX
     * artefact) takes no part, so the Char start decides the arm — no ERROR, and a missing end
     * fires by identity (D-3). Two all-blank columns of different kinds take identity alone.
     */
    @Test
    void anAllBlankSideTakesNoPartBeforeAnyError()
    {
        IDataTable blankNumEnd = MockTable.of().name("SE").col("USUBJID", "S-001", "S-001")
                .col("SESEQ", "1", "2").col("SESTDTC", "2019-12-01", "2020-01-15")
                .colLong("SEENDTC", null, null).build();
        assertEquals(Set.of(1L), firedRows(rule(WINDOW), blankNumEnd));
        IDataTable blankNumBoth = MockTable.of().name("SE").col("USUBJID", "S-001", "S-001")
                .col("SESEQ", "1", "2").colLong("SESTDTC", null, null)
                .colLong("SEENDTC", null, null).build();
        assertEquals(firedRows(rule(""), blankNumBoth), firedRows(rule(WINDOW), blankNumBoth),
                "no kinded side left: identity alone");
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private static @Nullable String loadError(String check) throws IOException
    {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("Core", Map.of("Id", "EL4-LOAD"));
        body.put("Sensitivity", "Record");
        body.put("Check", Map.of("expression", check));
        body.put("Outcome", Map.of("Message", "m"));
        Rule rule = RulePackageLoader
                .loadFromString(JSON.writeValueAsString(Map.of("rules", Map.of("x", body))))
                .getRules().get("x");
        assertNotNull(rule);
        return rule.getLoadError();
    }


    /** §6a load errors: the duration marker beside the spelling; the four spellings listed. */
    @Test
    void theLoadErrorsOfTheSpelling() throws IOException
    {
        String duration = loadError("not has_next_corresponding_record(duration(SEENDTC),"
                + " duration(SESTDTC), within=USUBJID, by=SESEQ, relation=\"same_or_next_day\")");
        assertNotNull(duration);
        assertTrue(duration.contains("same_or_next_day\" compares dates; a duration has no calendar"
                + " day — drop duration(…) or use \"<=\" / \">=\""), duration);
        String unknown = loadError("not has_next_corresponding_record(SEENDTC, SESTDTC,"
                + " within=USUBJID, by=SESEQ, relation=\"next_day\")");
        assertNotNull(unknown);
        assertTrue(unknown.contains("[==, <=, >=, same_or_next_day]"), unknown);
        assertEquals(null, loadError("not has_next_corresponding_record(SEENDTC, SESTDTC,"
                + " within=USUBJID, by=SESEQ, relation=\"same_or_next_day\")"));
    }
}
