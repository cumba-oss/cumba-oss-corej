package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.CheckToExpr;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.model.CheckConditionAll;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@code PLAN-iso-duration-interval-bounds} — the duration interval (SDTMIG 3.4 &sect;4.4.3.2 p.
 * 41) placed on the calendar, measured <b>through {@link RuleRunner}</b> in the shipped leaves' own
 * shapes: {@code COREJ-SDTM-1193}'s check (the IV5 guard admits a duration interval with a
 * year-bearing date half, DI-9) with today's textual time legs {@code =~ /T/} and with DI-10's
 * {@code =~ /[\d-]T[\d-]/}; {@code duration_between}'s hull (MB7); a {@code date(…) != date(…)}
 * leaf; the {@code is_increasing_by_date} sweep (DI-3); and the cell-order and date-extreme reads
 * the hull reaches (DI-8).
 */
class IsoDurationIntervalRuleTest
{

    /**
     * {@code COREJ-SDTM-1193}'s check at {@code cumba-corej-rules} {@code 353667cad}, AE prefix.
     */
    private static final String CHECK_1193 = "not empty(AEDUR) and is_valid_duration(AEDUR) and "
            + "is_valid_date(AESTDTC) and not empty(earliest_possible(AESTDTC)) and AESTDTC =~ /T/ "
            + "and is_valid_date(AEENDTC) and not empty(earliest_possible(AEENDTC)) and "
            + "AEENDTC =~ /T/ and duration(AEDUR) != duration_between(AESTDTC, AEENDTC)";

    /** The same check with DI-10's time legs (a {@code T} between a digit or hyphen and one). */
    private static final String CHECK_1193_DI10 = CHECK_1193.replace("=~ /T/",
            "=~ /[\\\\d-]T[\\\\d-]/");

    /**
     * {@code duration_between} answers {@code [lower(end) − upper(start), upper(end) −
     * lower(start)]} and {@code !=} is disjointness: a {@code --DUR} outside every placement's hull
     * is reported, one inside it is not; a date half without a year stays unjudged (the guard).
     */
    @ParameterizedTest(name = "{0} -> {1} dur {2}: /T/ {3}, DI-10 {4}")
    @CsvSource(delimiter = '|', value =
    {
            "2020-03-01T09:15/PT2H | 2020-03-01T11:45      | PT5H  | true  | true  | outside [PT29M1S, PT2H30M59S]",
            "2020-03-01T09:15/PT2H | 2020-03-01T11:45      | PT1H  | false | false | inside [PT29M1S, PT2H30M59S]",
            "2020-03-01T09:15      | PT30M/2020-03-01T11:45 | PT3H | true  | true  | outside [PT1H59M1S, PT2H30M59S]",
            "2020-03-01T09:15/P1D  | 2020-03-02T11:45      | PT12H | false | false | inside [PT2H29M1S, P1DT2H30M59S]",
            "2020-01-01T08:00:00/PT2H | 2020-01-01T10:00:00 | PT3H | true  | true  | outside [PT0S, PT2H] (3603's restored row 2)",
            "2020-03-01/PT2H       | 2020-03-02T11:45      | PT1H  | true  | false | outside [PT9H45M1S, P1DT11H45M59S]; its only T is PT2H's (DI-10)",
            "-----T07:15/PT2H      | 2020-03-01T11:45      | PT2H  | false | false | no year, no hull (DI-2)",
            "-----T07:15           | 2020-03-01T11:45      | PT2H  | false | false | the unknown date (MB2)",
            "--12-15T07:15         | 2020-03-01T11:45      | PT2H  | false | false | no year (MB2)",
            "2020-03-02T09:15      | 2020-03-02T11:45      | PT2H30M | false | false | the placeable control"
    })
    void check1193(String start, String end, String dur, boolean firesToday, boolean firesDi10,
            String why)
    {
        IDataTable table = MockTable.of().name("AE").col("AESTDTC", start.trim())
                .col("AEENDTC", end.trim()).col("AEDUR", dur.trim()).build();
        RuleExecutionResult today = run(table, CHECK_1193);
        assertEquals(firesToday, today.hasViolations(), () -> why + ": " + today.getViolations());
        RuleExecutionResult di10 = run(table, CHECK_1193_DI10);
        assertEquals(firesDi10, di10.hasViolations(), () -> why + ": " + di10.getViolations());
    }


    /** The {@code duration_between} hulls of the plan's section 4, at both their edges. */
    @ParameterizedTest(name = "{0} -> {1}: {2} != hull is {3}")
    @CsvSource(delimiter = '|', value =
    {
            "2020-03-01T09:15/PT2H    | 2020-03-01T11:45       | PT29M1S    | false",
            "2020-03-01T09:15/PT2H    | 2020-03-01T11:45       | PT2H30M59S | false",
            "2020-03-01T09:15/PT2H    | 2020-03-01T11:45       | PT29M      | true",
            "2020-03-01T09:15/PT2H    | 2020-03-01T11:45       | PT2H31M    | true",
            "2020-03-01T09:15         | PT30M/2020-03-01T11:45 | PT1H59M1S  | false",
            "2020-03-01T09:15         | PT30M/2020-03-01T11:45 | PT1H59M    | true",
            "2020-01-01T08:00:00/PT2H | 2020-01-01T10:00:00    | PT0S       | false",
            "2020-01-01T08:00:00/PT2H | 2020-01-01T10:00:00    | PT2H       | false",
            "2020-01-01T08:00:00/PT2H | 2020-01-01T10:00:00    | PT2H1S     | true"
    })
    void durationBetween(String start, String end, String dur, boolean fires)
    {
        IDataTable table = MockTable.of().name("AE").col("AESTDTC", start.trim())
                .col("AEENDTC", end.trim()).col("AEDUR", dur.trim()).build();
        RuleExecutionResult result = run(table,
                "duration(AEDUR) != duration_between(AESTDTC, AEENDTC)");
        assertEquals(fires, result.hasViolations(), () -> result.getViolations().toString());
    }


    /** {@code !=} is disjointness; it fired on the unbounded hull (H1b) and now reads the hull. */
    @ParameterizedTest(name = "{0} != {1}: {2}")
    @CsvSource(delimiter = '|', value =
    {
            "2003-12-15T10:00/PT2H | 2003-12-15 | false",
            "2003-12-15T10:00/PT2H | 2003-12-16 | true", "-----T07:15/PT2H      | 2003-12-15 | true"
    })
    void notEqual(String a, String b, boolean fires)
    {
        IDataTable table = MockTable.of().name("CM").col("CMSTDTC", a.trim())
                .col("CMENDTC", b.trim()).build();
        RuleExecutionResult result = run(table, "date(CMSTDTC) != date(CMENDTC)");
        assertEquals(fires, result.hasViolations(), () -> result.getViolations().toString());
    }


    /**
     * DI-3: key 2's date is certainly earlier than key 1's — silent while the intervals had no hull
     * and silent again if their tier were the day (both clip to one point).
     */
    @Test
    void anOrderSweepJudgesTwoDurationIntervalsAtTheirMinute()
    {
        IDataTable t = MockTable.of().name("XX").col("K", "1", "2")
                .col("DT", "2003-12-15T13:00/PT1H", "2003-12-15T10:00/PT2H").build();
        RuleExecutionResult result = run(t, "not is_increasing_by_date(K, date=DT)");
        assertTrue(result.hasViolations(), () -> result.getViolations().toString());
        IDataTable ordered = MockTable.of().name("XX").col("K", "1", "2")
                .col("DT", "2003-12-15T10:00/PT2H", "2003-12-15T13:00/PT1H").build();
        RuleExecutionResult silent = run(ordered, "not is_increasing_by_date(K, date=DT)");
        assertEquals(false, silent.hasViolations(), () -> silent.getViolations().toString());
    }


    /** DI-8: an interval never wins an extreme (D5) but now bounds it instead of blocking it. */
    @Test
    void aDurationIntervalBoundsADateExtreme()
    {
        Extremes.DateExtreme bounded = new Extremes.DateExtreme(true, false, false);
        bounded.add("2003-12-15T10:00/PT2H");
        bounded.add("2003-12-20");
        assertEquals("2003-12-20", bounded.result(), "the interval ends 2003-12-15T12:00:59");
        Extremes.DateExtreme open = new Extremes.DateExtreme(true, false, false);
        open.add("2003-12-15T10:00/P10D");
        open.add("2003-12-20");
        assertNull(open.result(), "the interval may end 2003-12-25T10:00:59: indeterminate");
    }


    /**
     * T2 fold L3 (section 7 item 4): {@code date_contains} and {@code date_overlaps} read a
     * duration interval's hull ({@code TemporalPredicates} over {@code IsoDateBounds}) — through
     * the rule, on either side; L2's row reads the earliest start that reaches the end (the hull
     * reaches 28 January), and the DP-C12 row ({@code PLAN-corej-iso-forms-date-portion} P1b) its
     * exact inverse: no start before 30 November 22:00 reaches 31 December, so the hull no longer
     * reaches 29 November (L2's earlier backward order placed it there).
     */
    @ParameterizedTest(name = "{0}({1}, {2}): {3}")
    @CsvSource(delimiter = '|', value =
    {
            "date_contains | 2003-12-15T10:00/PT2H   | 2003-12-15T11:00 | true",
            "date_contains | 2003-12-15T10:00/PT2H   | 2003-12-15       | false",
            "date_contains | 2003-12-15              | 2003-12-15T10:00/PT2H | true",
            "date_contains | PT2H/2003-12-15T10:00   | 2003-12-15T08:30 | true",
            "date_overlaps | 2003-12-15T10:00/PT2H   | 2003-12-15T12:00 | true",
            "date_overlaps | 2003-12-15T10:00/PT2H   | 2003-12-15T13:00 | false",
            "date_overlaps | P1MT2H/2003-03-01T01:00 | 2003-01-29       | true",
            "date_overlaps | P1MT2H/2003-12-31       | 2003-11-29       | false",
            "date_overlaps | P1MT2H/2003-12-31       | 2003-11-30       | true"
    })
    void containmentAndOverlapReadTheHull(String fn, String a, String b, boolean fires)
    {
        IDataTable table = MockTable.of().name("CM").col("CMSTDTC", a.trim())
                .col("CMENDTC", b.trim()).build();
        RuleExecutionResult result = run(table, fn.trim() + "(CMSTDTC, CMENDTC)");
        assertEquals(fires, result.hasViolations(), () -> result.getViolations().toString());
    }


    /**
     * T2 fold L3 (T2 of the plan): {@code max_date} through a rule leaf, not
     * {@code Extremes.DateExtreme} directly — a duration interval bounds the extreme (DI-8), and
     * one that may end after every other value leaves it indeterminate (a missing).
     */
    @Test
    void maxDateBoundsADurationIntervalThroughTheRule()
    {
        IDataTable bounded = MockTable.of().name("CM").col("USUBJID", "S1", "S1")
                .col("CMSTDTC", "2003-12-15T10:00/PT2H", "2003-12-20").build();
        RuleExecutionResult placed = run(bounded, "empty(max_date(CMSTDTC, group=[USUBJID]))");
        assertEquals(false, placed.hasViolations(), () -> placed.getViolations().toString());
        IDataTable open = MockTable.of().name("CM").col("USUBJID", "S1", "S1")
                .col("CMSTDTC", "2003-12-15T10:00/P10D", "2003-12-20").build();
        RuleExecutionResult indeterminate = run(open, "empty(max_date(CMSTDTC, group=[USUBJID]))");
        assertEquals(2, indeterminate.getViolations().size(),
                () -> indeterminate.getViolations().toString());
    }


    /** DI-8 / O24: {@code start/dur} by its start half, {@code dur/end} by its lower bound. */
    @Test
    void cellOrderPlacesADurationInterval()
    {
        assertEquals(IsoParts.pack("2003-12-15T10:00"), IsoParts.pack("2003-12-15T10:00/PT2H"));
        assertEquals(IsoParts.pack("2003-12-15T08:00:00"), IsoParts.pack("PT2H/2003-12-15T10:00"));
        assertEquals(IsoParts.NONE, IsoParts.pack("-----T07:15/PT2H"), "no year (DI-2)");
    }


    private static RuleExecutionResult run(IDataTable table, String check)
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("DI-DURATION-INTERVAL");
        rule.setCore(core);
        rule.setCheck(new CheckConditionAll(
                List.of(new CheckConditionExpression(CheckExpressionParser.parse(check), check))));
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("duration interval");
        rule.setOutcome(outcome);
        try
        {
            rule.setCheckExpr(CheckToExpr.toExpr(rule.getCheck()));
        }
        catch (ExpressionException e)
        {
            throw new AssertionError("the leaf must raise to the native IR", e);
        }
        return RuleRunnerCalls.execute(rule, table);
    }
}
