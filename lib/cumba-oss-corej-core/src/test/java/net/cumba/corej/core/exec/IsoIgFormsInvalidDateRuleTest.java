package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@code PLAN-invalid-date-iso-forms} — the ISO 8601 forms the IGs license reach the shipped
 * {@code invalid_date} operator, measured <b>through {@link RuleRunner}</b> in FDA-SD0003's own
 * leaf shape ({@code non_empty ∧ invalid_date} over a {@code --DTC} column; EC-45: a probe that
 * calls {@code CalendarDates.isValidDate} directly proves something about a helper, not about the
 * operator a rule fires). Every row cites the IG that prints or states it.
 *
 * <h2>What the IGs say</h2>
 * <ul>
 * <li><b>IV1 — the interval with a duration half.</b> SDTMIG 3.4 &sect;4.4.3.2 (p. 41; 3.3 p. 42,
 * 3.2 &sect;4.1.4.3.2 p. 43): <i>"the correct ISO 8601 usage to represent this interval is
 * {@code YYYY-MM-DDThh:mm:ss/PnYnMnDTnHnMnS}"</i>, and {@code PnYnMnDTnHnMnS/YYYY-MM-DDThh:mm:ss}
 * for a duration measured before an end. Never two durations, never a third component, never a bare
 * duration (that is a {@code --DUR} value, &sect;4.4.3.1), and the duration half is <b>unsigned</b>
 * (&sect;4.4.3.1: <i>"[n] represents a positive number or zero"</i>).</li>
 * <li><b>IV2 — omitted components.</b> SDTMIG 3.4 &sect;4.4.3 (p. 40; 3.2 p. 41, 3.3 p. 41, SENDIG
 * 3.1 p. 27, 3.1.1 p. 29): <i>"ISO 8601 represents missing intermediate components through the use
 * of a hyphen where the missing component would normally be represented. This may be used in
 * addition to 'appropriate right truncations' … the expected delimiters must still be kept in place
 * and only a single hyphen is to be used to indicate an omitted component."</i> The printed rows: 2
 * {@code 2003-12-15T-:15} <i>"Unknown hour with known minutes"</i>, 3 {@code 2003-12-15T13:-:17}
 * <i>"Unknown minutes with known date, hours, and seconds"</i>, 6 {@code -----T07:15} <i>"Unknown
 * date with known hour and minute"</i>. The rule, not the table, is the authority (IV2 (c)), so the
 * other shapes it admits are rows here too, and its near-misses are rejected.</li>
 * </ul>
 */
class IsoIgFormsInvalidDateRuleTest
{

    private static net.cumba.corej.core.model.CheckConditionExpression expr(String source)
    {
        return new net.cumba.corej.core.model.CheckConditionExpression(
                net.cumba.corej.core.expr.CheckExpressionParser.parse(source), source);
    }


    /**
     * One {@code --DTC} value per row through the shipped leaf: {@code fires} is what
     * {@code invalid_date} must answer, {@code source} names the IG text the row rests on.
     */
    @ParameterizedTest(name = "{0} -> fires={1} ({2})")
    @CsvSource(delimiter = '|', value =
    {
            // ---- IV1: the interval with a duration half — SDTMIG 3.4 §4.4.3.2 p. 41 ----------
            "2003-12-15T10:00/PT2H       | false | SDTMIG 3.4 §4.4.3.2 p.41 start/duration",
            "PT2H/2003-12-15T10:00       | false | SDTMIG 3.4 §4.4.3.2 p.41 duration/end",
            "2003-12-15/P1D              | false | §4.4.3.2 with a right-truncated start",
            "2003/P1Y                    | false | §4.4.3.2 with a year-precision start",
            "2003-12-15T10:00/PT0.5H     | false | §4.4.3.1 decimal in the lowest-order component",
            "2003-12-15T10:00/P4.5W      | false | §4.4.3.1 PnW form",
            "2003-12-15T10:00+01:00/PT2H | false | an offset on the date half",
            "PT2H/PT2H                   | true  | IV1: never two durations",
            "2003-12-15T10:00/PT2H/2003-12-16 | true | D6: exactly two components",
            "PT2H                        | true  | IV1: a bare duration is a --DUR value (§4.4.3.1)",
            "2003-12-15/-P1D             | true  | IV1: the duration half is unsigned",
            "-P1D/2003-12-15             | true  | IV1: the duration half is unsigned",
            "2003-12-15T10:00/P          | true  | a malformed duration",
            "2003-12-15T10:00/P1W2D      | true  | §4.4.3.1: weeks cannot be mixed",
            "2003-12-15T10:00/PT2h       | true  | a malformed duration (lowercase designator)",
            "2003-12-15T10:00/2003-12-15T10:30 | false | §4.4.2 the date/date interval, unchanged",
            "2003-12-15T10:30/2003-12-15T10:00 | true  | Fix #212: a backwards date/date interval",
            // ---- IV2: omitted components — SDTMIG 3.4 §4.4.3 p. 40 --------------------------
            "2003-12-15T-:15             | false | SDTMIG 3.4 §4.4.3 p.40 row 2",
            "2003-12-15T13:-:17          | false | SDTMIG 3.4 §4.4.3 p.40 row 3",
            "-----T07:15                 | false | SDTMIG 3.4 §4.4.3 p.40 row 6",
            "2003---15                   | false | SDTMIG 3.4 §4.4.3 p.40 row 4 (unchanged)",
            "--12-15                     | false | SDTMIG 3.4 §4.4.3 p.40 row 5 (unchanged)",
            "2003-12-15T-:15:17          | false | prose rule: unknown hour, known minute and second",
            "2003-12-15T-:-:17           | false | prose rule: two omitted intermediate components",
            "-----T07                    | false | prose rule: unknown date, right-truncated time",
            "2003---15T07:15             | false | prose rule: a masked date carrying a time",
            "----15                      | false | prose rule: a day of an unknown month and year",
            "2003-12-15T-:15+05:30       | false | row 2 with an offset",
            "2003-12-15T-:15/2003-12-16  | false | row 2 as the start of a §4.4.2 interval",
            "2003-12-15T-:60             | true  | a carried component is still calendar-checked",
            "2003-12-15T13:-:60          | true  | a carried component is still calendar-checked",
            "2003-13-15T-:15             | true  | a carried component is still calendar-checked",
            "2003-12-15T--:15            | true  | near-miss: two hyphens for one component",
            "2003-12-15T-15              | true  | near-miss: a dropped delimiter",
            "2003-12-15T:-:17            | true  | near-miss: a delimiter with no component",
            "2003-12-15T13:-             | true  | near-miss: a trailing omitted component is a truncation",
            "-----                       | true  | near-miss: no component at all",
            "----T07:15                  | true  | near-miss: four hyphens for the unknown date",
            "------T07:15                | true  | near-miss: six hyphens for the unknown date",
            "2003-12-15T-:1              | true  | near-miss: a one-digit component"
    })
    void invalidDateOnTheIgForms(String value, boolean fires, String source)
    {
        IDataTable table = MockTable.of().name("AE").col("AESTDTC", value.trim()).build();
        RuleExecutionResult result = run(table);
        assertEquals(fires, result.hasViolations(), () -> "not is_valid_date(" + value.trim()
                + ") — " + source.trim() + ": " + result.getViolations());
    }


    /**
     * Unit IV7 — C13 (owner 2026-10-23: an out-of-range UTC offset is an <b>invalid value</b>, "the
     * same path as any other malformed one"), EB1 and C14 (a decimal sign with no digit is
     * malformed, by the C13 precedent), through the same leaf. The ISO 8601 limits — offset minutes
     * {@code 00–59}, offset magnitude at most {@code 18:00}, at least one digit after the decimal
     * sign — are the rows' authority; {@code IsoParts.offsetMinutes} and its fraction scan already
     * drew the same lines for {@code CellOrder}.
     */
    @ParameterizedTest(name = "{0} -> fires={1} ({2})")
    @CsvSource(delimiter = '|', value =
    {
            "2012-06-15T10:30+01:60      | true  | C13: offset minutes past 59",
            "2012-06-15T10:30+18:01      | true  | C13: offset past 18 hours",
            "2012-06-15T10:30-18:01      | true  | C13: offset past 18 hours, negative",
            "2012-06-15T10:30-99:99      | true  | C13: the corpus's out-of-range offset",
            "2012-06-15T10:30+0160       | true  | C13: compact form, minutes past 59",
            "2012-06-15T10+01:60         | true  | C13: hour precision",
            "2012-06-15+01:60            | true  | C13: a date with a bad offset is malformed too",
            "2012-06-15T10:30+18:00      | false | ISO 8601 upper limit stays an offset",
            "2012-06-15T10:30-18:00      | false | ISO 8601 lower limit stays an offset",
            "2012-06-15T10:30+00:59      | false | offset minutes 59 are in range",
            "2003-12-15T08+05:30         | false | EB1: a half-hour offset at hour precision is valid",
            "2003-12-15T08+0530          | false | EB1: compact form",
            "2012-06-15T10:30:45.        | true  | C14: a decimal sign with no digit",
            "2012-06-15T10:30.           | true  | C14: a decimal sign with no digit at minute precision",
            "2012-06-15T10:30:45.Z       | true  | C14: the sign stays once the Z is stripped",
            "2012-06-15T10:30:45.5       | false | one digit after the sign is a fraction",
            "2012-06-15T10:30:45.500Z    | false | a fraction then Z",
            "2012-06-15T10:30:45,5       | true  | the comma fraction was never accepted here (unchanged)",
            // ---- J-a fold R1 LOWs: the ±hh offset, a fraction only after a time field ---------
            "2012-06-15T10:30+05         | false | ±hh: an offset ISO 8601 admits (C13's line; IsoParts read it already)",
            "2012-06-15T10-05            | false | ±hh at hour precision",
            "2012-06-15T10:30+19         | true  | ±hh past 18 hours is malformed (C13)",
            "2012-06-15+05               | true  | ±hh after a bare date is no offset: ISO 8601 puts it after a time",
            "2012-06-15.5                | true  | a fraction on a date component is not ISO 8601 (used to pass)",
            "2012-06.000                 | true  | a fraction on a month",
            "2012-06-15T10.5             | false | a fractional hour (unchanged)"
    })
    void invalidDateOnOffsetsAndFractions(String value, boolean fires, String source)
    {
        IDataTable table = MockTable.of().name("AE").col("AESTDTC", value.trim()).build();
        RuleExecutionResult result = run(table);
        assertEquals(fires, result.hasViolations(), () -> "not is_valid_date(" + value.trim()
                + ") — " + source.trim() + ": " + result.getViolations());
    }


    @Test
    @DisplayName("a column mixing every licensed form stays silent; the rejected ones fire by row")
    void theWholeTableThroughOneColumn()
    {
        IDataTable silent = MockTable.of().name("AE")
                .col("AESTDTC", "2003-12-15T10:00/PT2H", "PT2H/2003-12-15T10:00", "2003-12-15T-:15",
                        "2003-12-15T13:-:17", "-----T07:15", "2003-01-01/2003-02-15", "2003-12-15",
                        "2003")
                .build();
        assertFalse(run(silent).hasViolations(), "an IG-licensed value was reported invalid");

        IDataTable mixed = MockTable.of().name("AE").col("AESTDTC", "2003-12-15T-:15", "PT2H/PT2H",
                "2003-12-15T10:00/PT2H", "2003-12-15T--:15", "-----T07:15", "2003-12-15/-P1D")
                .build();
        RuleExecutionResult result = run(mixed);
        assertTrue(result.hasViolations());
        assertEquals(3, result.getViolationCount(), () -> result.getViolations().toString());
        assertEquals(List.of("PT2H/PT2H", "2003-12-15T--:15", "2003-12-15/-P1D"),
                result.getViolations().stream().map(v -> v.getValues().get("AESTDTC")).toList());
    }


    /** The leaf, raised and executed exactly as FDA-SD0003 is. */
    private static RuleExecutionResult run(IDataTable table)
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("IV-INVALID-DATE");
        rule.setCore(core);
        rule.setCheck(new CheckConditionAll(
                List.of(expr("not empty(AESTDTC)"), expr("not is_valid_date(AESTDTC)"))));
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("Invalid ISO 8601 value for a Date/Time (DTC) variable.");
        outcome.setOutputVariables(List.of("AESTDTC"));
        rule.setOutcome(outcome);
        try
        {
            rule.setCheckExpr(CheckToExpr.toExpr(rule.getCheck()));
        }
        catch (ExpressionException e)
        {
            throw new AssertionError("invalid_date must raise to the native IR", e);
        }
        return RuleRunnerCalls.execute(rule, table);
    }

}
