package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import net.cumba.corej.core.expr.CheckToExpr;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.model.CheckConditionAll;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@code PLAN-iso-masked-date-bounds} — the IG's masked date-time forms placed on the calendar,
 * measured <b>through {@link RuleRunner}</b> in the shipped leaves' own shapes (EC-45): the guard
 * and duration test of {@code CDISC-CG9709} / {@code CDISC-SEND-9447} (MB7, MB8), a start-after-end
 * date comparison (the {@code COREJ-SDTM-0399} shape, MB6), and the {@code earliest_possible} guard
 * itself. SDTMIG 3.4 &sect;4.4.2 p. 40: row 2 {@code 2003-12-15T-:15} (unknown hour), row 3
 * {@code 2003-12-15T13:-:17} (unknown minute), row 6 {@code -----T07:15} (unknown date) — the IG's
 * <i>"uncertainty intervals"</i>.
 */
class IsoMaskedDateRuleTest
{

    /** {@code CDISC-CG9709}'s check, verbatim with the AE prefix. */
    private static final String CG9709 = "not empty(AEDUR) and is_valid_duration(AEDUR) and "
            + "is_valid_date(AESTDTC) and not empty(earliest_possible(AESTDTC)) and AESTDTC =~ /T/ "
            + "and is_valid_date(AEENDTC) and not empty(earliest_possible(AEENDTC)) and "
            + "AEENDTC =~ /T/ and duration(AEDUR) != duration_between(AESTDTC, AEENDTC)";

    /**
     * MB7 / MB8: {@code duration_between} answers the hull
     * {@code [lower(end) - upper(start), upper(end) - lower(start)]} and {@code !=} is
     * disjointness, so a {@code --DUR} outside every placement's hull is reported and one inside it
     * is not; the unknown date stays unjudged (the guard), and the duration interval is judged by
     * its hull since {@code PLAN-iso-duration-interval-bounds}.
     */
    @ParameterizedTest(name = "{0} -> {1} dur {2}: fires={3}")
    @CsvSource(delimiter = '|', value =
    {
            "2020-03-01T09:15      | 2020-03-01T13:-:17 | PT2H   | true  | row 3 end: the hull is [PT3H44M18S, PT4H44M17S]",
            "2020-03-01T09:15      | 2020-03-01T13:-:17 | PT4H   | false | row 3 end: inside the hull",
            "2020-01-01T08:00:00   | 2020-01-01T13:-:17 | PT3H   | true  | row 3 end (SEND-9447's row): [PT5H17S, PT5H59M17S]",
            "2020-03-01T-:15       | 2020-03-02T11:45   | PT2H   | true  | row 2 start, next day: [PT12H29M1S, PT35H30M59S]",
            "2020-03-01T-:15       | 2020-03-01T11:45   | PT2H   | false | row 2 start: the hull [-PT11H30M59S, PT11H30M59S] holds PT2H",
            "2020-03-01T-:15+01:00 | 2020-03-01T23:45   | PT1H   | true  | row 2 with an offset (MB3): [PT1H29M1S, PT24H30M59S]",
            "-----T07:15           | 2020-03-01T11:45   | PT2H   | false | row 6: no year, not judged (MB2)",
            "2020-03-01T09:15/PT2H | 2020-03-01T11:45   | PT1H   | false | judged: PT1H lies inside [PT29M1S, PT2H30M59S]",
            "2020-03-02T09:15      | 2020-03-02T11:45   | PT2H30M | false | the placeable control: agrees"
    })
    void cg9709Guard(String start, String end, String dur, boolean fires, String why)
    {
        IDataTable table = MockTable.of().name("AE").col("AESTDTC", start.trim())
                .col("AEENDTC", end.trim()).col("AEDUR", dur.trim()).build();
        RuleExecutionResult result = run(table, CG9709);
        assertEquals(fires, result.hasViolations(), () -> why + ": " + result.getViolations());
    }


    /** MB6: a start certainly after its end is reported once both have a hull. */
    @ParameterizedTest(name = "{0} > {1}: fires={2}")
    @CsvSource(delimiter = '|', value =
    {
            "2003-12-15T-:15    | 2003-12-15T10:00 | false | not certainly after (COREJ-SDTM-0399's scenario row 1)",
            "2003-12-16T-:15    | 2003-12-15T10:00 | true  | the next day: certainly after",
            "2003-12-15T13:-:17 | 2003-12-15T12:30 | true  | 13:00:17 at the earliest",
            "2003-12-15T13:-:17 | 2003-12-15T13:30 | false | inside the hour",
            "-----T07:15        | 2003-12-14       | false | row 6 stays unpositionable (MB2)",
            "2003---15T07:15    | 2002-12-31       | true  | a masked date with a time: the year"
    })
    void startAfterEnd(String start, String end, boolean fires, String why)
    {
        IDataTable table = MockTable.of().name("CM").col("CMSTDTC", start.trim())
                .col("CMENDTC", end.trim()).build();
        RuleExecutionResult result = run(table,
                "not empty(CMSTDTC) and not empty(CMENDTC) and " + "date(CMSTDTC) > date(CMENDTC)");
        assertEquals(fires, result.hasViolations(), () -> why + ": " + result.getViolations());
    }


    /**
     * MB6: {@code !=} is disjointness; it used to fire on every masked time (H1b: an unbounded
     * hull), and now fires only where the hulls are disjoint.
     */
    @ParameterizedTest(name = "{0} != {1}: fires={2}")
    @CsvSource(delimiter = '|', value =
    {
            "2003-12-15T-:15 | 2003-12-15 | false", "2003-12-15T-:15 | 2003-12-16 | true",
            "-----T07:15     | 2003-12-15 | true"
    })
    void notEqual(String a, String b, boolean fires)
    {
        IDataTable table = MockTable.of().name("CM").col("CMSTDTC", a.trim())
                .col("CMENDTC", b.trim()).build();
        RuleExecutionResult result = run(table, "date(CMSTDTC) != date(CMENDTC)");
        assertEquals(fires, result.hasViolations(), () -> result.getViolations().toString());
    }


    /** The IV5 guard's own leaf: a masked time with a year has a bound now (MB1). */
    @ParameterizedTest(name = "earliest_possible({0}) empty: {1}")
    @CsvSource(delimiter = '|', value =
    {
            "2003-12-15T-:15    | false", "2003-12-15T13:-:17 | false", "2003---15T07:15 | false",
            "-----T07:15        | true", "--12-15T07:15     | true",
            "2003-12-15T10:00/PT2H | false", "-----T07:15/PT2H  | true"
    })
    void earliestPossible(String value, boolean empty)
    {
        IDataTable table = MockTable.of().name("AE").col("AESTDTC", value.trim()).build();
        RuleExecutionResult result = run(table,
                "not empty(AESTDTC) and empty(earliest_possible(AESTDTC))");
        assertEquals(empty, result.hasViolations(), () -> result.getViolations().toString());
    }


    private static net.cumba.corej.core.model.CheckConditionExpression expr(String source)
    {
        return new net.cumba.corej.core.model.CheckConditionExpression(
                net.cumba.corej.core.expr.CheckExpressionParser.parse(source), source);
    }


    private static RuleExecutionResult run(IDataTable table, String check)
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("MB-MASKED-DATE");
        rule.setCore(core);
        rule.setCheck(new CheckConditionAll(List.of(expr(check))));
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("masked date");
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
