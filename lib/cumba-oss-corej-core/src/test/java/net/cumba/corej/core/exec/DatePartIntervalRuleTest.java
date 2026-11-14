package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * {@code PLAN-corej-iso-forms-date-portion} DP-C5 — the {@code date_part} / {@code time_part}
 * comparisons on the IG's interval forms (SDTMIG 3.4 &sect;4.4.2, &sect;4.4.3.2), measured
 * <b>through {@link RuleRunner}</b>. An interval is read by its start half, normalised alone: the
 * date part of {@code 2003-12-15/PT2H} is {@code 2003-12-15} (it was the text up to the duration's
 * {@code T}), the time part of {@code 2003-12-15T10:00/PT2H} is {@code 10:00} (it was
 * {@code 10:00/PT2H}), and {@code 2003-12-15/2003-12-15T12:00} has no time part (it was the end's
 * {@code 12:00}, a false match — RV-O23 L3). A duration before an end has its computed start's UTC
 * day as its date part and no time part (DP-Q1 (b), owner 2026-11-14), and none when no start
 * reaches its end (RV-O23-M M-1); a text whose first half the calendar does not place
 * ({@code 12/2003}) keeps the whole-text reading (RV-O23-M L-3).
 */
class DatePartIntervalRuleTest
{

    /**
     * {@code date_part(AEDTC) == "<y>"} and {@code !=} report on the one record exactly as the date
     * part of {@code AEDTC} equals {@code y} — a value without one reports on {@code !=} only.
     */
    @ParameterizedTest(name = "date_part({0}) == {1}: {2}")
    @CsvSource(delimiter = '|', value =
    {
            "2003-12-15/2003-12-20                  | 2003-12-15 | true",
            "2003-12-15/2003-12-15T12:00            | 2003-12-15 | true",
            "2003-12-15T10:00/PT2H                  | 2003-12-15 | true",
            "2003-12-15/PT2H                        | 2003-12-15 | true",
            "2003-12-15T23:30-05:00/PT2H            | 2003-12-16 | true",
            "2003-12-15T23:30-05:00/PT2H            | 2003-12-15 | false",
            "2003-12-15T-:15                        | 2003-12-15 | true",
            "2003---15/2003-12-20                   | 2003---15  | true",
            "2003-12-15/2003-12-16/2003-12-17       | 2003-12-15/2003-12-16/2003-12-17 | true",
            "PT2H/2003-12-15T10:00                  | 2003-12-15 | true",
            "PT2H/2003-12-15T10:00                  | P          | false",
            "PT2H/2003-12-15T01:00+05:00            | 2003-12-14 | true",
            "PT2H/2003-12-15                        | 2003-12-15 | false",
            "PT2H/2003-12-15                        | 2003-12-14 | false",
            // RV-O23-M M-1: no start reaches these ends, so there is no date part in UTC either
            // (the inverted bounds landed on one UTC day: 28 February, 1 December)
            "P1M/2003-03-30T10:00+05:00             | 2003-02-28 | false",
            "P1M/2003-12-31T01:00-05:00             | 2003-12-01 | false",
            // RV-O23-M L-3: a first half the calendar does not place is no interval of the IG's —
            // the whole text is the part, as before the start-half reading
            "12/2003                                | 12/2003    | true",
            "12/2003                                | 12/2004    | false"
    })
    void datePart(String x, String y, boolean equal)
    {
        assertEquals(equal, fires(x, "date_part(AEDTC) == \"" + y.trim() + "\""), "==");
        assertEquals(!equal, fires(x, "date_part(AEDTC) != \"" + y.trim() + "\""), "!=");
    }


    /** {@code time_part}: the start half's time; none for a date-only start or a computed one. */
    @ParameterizedTest(name = "time_part({0}) == {1}: {2}")
    @CsvSource(delimiter = '|', value =
    {
            "2003-12-15T10:00/PT2H       | 10:00                 | true",
            "2003-12-15T10:00/PT2H       | 12:00                 | false",
            "2003-12-15/2003-12-15T12:00 | 12:00                 | false",
            "2003-12-15/2003-12-20       | 00:00                 | false",
            "2003-12-15/PT2H             | 2H                    | false",
            "PT2H/2003-12-15T10:00       | 2H/2003-12-15T10:00   | false",
            "PT2H/2003-12-15T10:00       | 08:00                 | false",
            "2003-12-15T-:15             | -:15                  | true",
            "2003-12-15T10:00            | 10:00                 | true"
    })
    void timePart(String x, String y, boolean equal)
    {
        assertEquals(equal, fires(x, "time_part(AEDTC) == \"" + y.trim() + "\""), "==");
        assertEquals(!equal, fires(x, "time_part(AEDTC) != \"" + y.trim() + "\""), "!=");
    }


    /**
     * RV-O23 M3: one interval spelled both ways has one UTC date part — the start half of
     * {@code 2003-12-15T23:00-05:00/PT2H} normalised alone, the computed start of
     * {@code PT2H/2003-12-16T01:00-05:00} in UTC — while {@code dy} keeps the local 15 December
     * ({@code StudyDayTest}).
     */
    @Test
    void oneIntervalSpelledBothWaysHasOneUtcDatePart()
    {
        for (String x : List.of("2003-12-15T23:00-05:00/PT2H", "PT2H/2003-12-16T01:00-05:00"))
        {
            assertTrue(fires(x, "date_part(AEDTC) == \"2003-12-16\""), x);
        }
    }


    /** Two columns: each side is reduced to its date-portion half the same way. */
    @Test
    void theRightOperandIsReadByItsStartHalfToo()
    {
        IDataTable table = MockTable.of().name("AE").col("AESTDTC", "2003-12-15/PT2H")
                .col("AEENDTC", "2003-12-15T08:00/2003-12-16").build();
        assertTrue(run(table, "date_part(AESTDTC) == date_part(AEENDTC)").hasViolations());
        assertFalse(run(table, "date_part(AESTDTC) != date_part(AEENDTC)").hasViolations());
    }


    /** The numeric arm (ADaM {@code *DTM} seconds against {@code *DT} days) is untouched. */
    @Test
    void numericOperandsKeepTheirArm()
    {
        IDataTable table = MockTable.of().name("ADSL").colDouble("ADTM", 86_400.0 * 5 + 3_600)
                .colDouble("ADT", 5.0).colDouble("ATM", 3_600.0).build();
        assertTrue(run(table, "date_part(ADTM) == ADT").hasViolations());
        assertTrue(run(table, "time_part(ADTM) == ATM").hasViolations());
    }


    private static boolean fires(String aedtc, String check)
    {
        IDataTable table = MockTable.of().name("AE").col("AEDTC", aedtc.trim()).build();
        return run(table, check).hasViolations();
    }


    private static RuleExecutionResult run(IDataTable table, String check)
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("DP-DATE-PART");
        rule.setCore(core);
        rule.setCheck(new CheckConditionAll(
                List.of(new CheckConditionExpression(CheckExpressionParser.parse(check), check))));
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("date part");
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
