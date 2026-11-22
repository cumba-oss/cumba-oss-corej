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
 * PLAN-engine-exceptions-as-control-flow item 4 (owner ruling 2026-11-22, option (a)):
 * {@link ScalarSemantics#normalizeToUtc} renders a UTC shift across year 9999 or 0000 with the ISO
 * 8601 expanded year in full, at the input's tier counted from the year's end &mdash; it cut the
 * rendering mid-field before ({@code 9999-12-31T23:00-05:00} gave {@code +10000-01-01T04:}).
 * Placement is unchanged (such a value has no hull, so a comparison answers as before), and
 * {@code date_part} / {@code time_part} read the true UTC parts, measured through
 * {@link RuleRunner}.
 */
class NormalizeToUtcYearEdgeTest
{

    /** The rendering, at every tier, across both edges, and the exact non-crossing boundaries. */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', value =
    {
            // the two ruled examples
            "9999-12-31T23:00-05:00          | +10000-01-01T04:00",
            "0000-01-01T00:00+05:00          | -0001-12-31T19:00",
            // hour, second and millisecond tiers; an hour with a half-hour offset is a minute (EB1)
            "9999-12-31T23-05:00             | +10000-01-01T04",
            "9999-12-31T23-05:30             | +10000-01-01T04:30",
            "9999-12-31T23:30:15-05:00       | +10000-01-01T04:30:15",
            "9999-12-31T23:30:15.123-05:00   | +10000-01-01T04:30:15.123",
            "9999-12-31T23:30:15.123-0500    | +10000-01-01T04:30:15.123",
            "0000-01-01T00-05:00             | 0000-01-01T05",
            "0000-01-01T00+05                | -0001-12-31T19",
            "0000-01-01T00:00:00.250+05:30   | -0001-12-31T18:30:00.250",
            "0000-01-01T00:00:00.5+05:00     | -0001-12-31T19:00:00",
            // one second either side of each edge
            "9999-12-31T18:59:59-05:00       | 9999-12-31T23:59:59",
            "9999-12-31T19:00:00-05:00       | +10000-01-01T00:00:00",
            "0000-01-01T05:00:00+05:00       | 0000-01-01T00:00:00",
            "0000-01-01T04:59:59+05:00       | -0001-12-31T23:59:59",
            // the exact boundaries, which cross nothing
            "9999-12-31T23:59:59Z            | 9999-12-31T23:59:59",
            "0000-01-01T00:00:00Z            | 0000-01-01T00:00:00",
            "9999-12-31T23:59:59.999Z        | 9999-12-31T23:59:59.999",
            "0000-01-01T00:00:00.000-00:00   | 0000-01-01T00:00:00.000",
            // a signed expanded input year keeps the tier it was written at
            "+12020-06-15T10:30+05:00        | +12020-06-15T05:30",
            "-2020-01-01T00:00+05:00         | -2021-12-31T19:00",
            "+12020-01-01T00:00:00.1+05:00   | +12019-12-31T19:00:00",
            "+1202000-01-01T00+05:00         | +1201999-12-31T19"
    })
    void rendersTheExpandedYearInFull(String in, String utc)
    {
        assertEquals(utc.trim(), ScalarSemantics.normalizeToUtc(in.trim()));
    }


    /** Unsigned years and texts without a signed year keep no extra width. */
    @Test
    void expandedYearExtraCountsOnlyASignedYear()
    {
        assertEquals(0, ScalarSemantics.expandedYearExtra("9999-12-31T23:59:59.999"));
        assertEquals(1, ScalarSemantics.expandedYearExtra("-0001-12-31T19:00:00.000"));
        assertEquals(2, ScalarSemantics.expandedYearExtra("+10000-01-01T04:00:00.000"));
        assertEquals(4, ScalarSemantics.expandedYearExtra("+1202000-01-01"));
        assertEquals(0, ScalarSemantics.expandedYearExtra("12020-01-01"));
        assertEquals(0, ScalarSemantics.expandedYearExtra("-12:30"));
        assertEquals(0, ScalarSemantics.expandedYearExtra("-202-01-01"));
        assertEquals(0, ScalarSemantics.expandedYearExtra("+2020"));
        assertEquals(0, ScalarSemantics.expandedYearExtra("-"));
        assertEquals(0, ScalarSemantics.expandedYearExtra(""));
    }


    /** {@code date_part} / {@code time_part} answer the true UTC parts of a crossing value. */
    @Test
    void datePartAndTimePartReadTheTrueUtcParts()
    {
        assertTrue(fires("9999-12-31T23:00-05:00", "date_part(AEDTC) == \"+10000-01-01\""));
        assertTrue(fires("9999-12-31T23:00-05:00", "time_part(AEDTC) == \"04:00\""));
        assertFalse(fires("9999-12-31T23:00-05:00", "time_part(AEDTC) != \"04:00\""));
        assertTrue(fires("0000-01-01T00:00+05:00", "date_part(AEDTC) == \"-0001-12-31\""));
        assertTrue(fires("0000-01-01T00:00+05:00", "time_part(AEDTC) == \"19:00\""));
        assertTrue(fires("9999-12-31T23:30:15.123-05:00", "time_part(AEDTC) == \"04:30:15.123\""));
    }


    /**
     * Placement is unchanged: a crossing value still has no hull, so an ordering comparison has no
     * answer and reports in every direction, as it did with the cut rendering (measured against
     * {@code cumba-corej} {@code 1746f616}); the same cell equals itself.
     */
    @Test
    void placementIsUnchanged()
    {
        for (String x : List.of("9999-12-31T23:00-05:00", "0000-01-01T00:00+05:00"))
        {
            for (String op : List.of(">", "<", ">=", "<="))
            {
                assertTrue(fires(x, "AEDTC " + op + " \"2020-01-01\""), x + " " + op);
            }
            assertTrue(fires(x, "AEDTC == AEDTC"), x);
            assertFalse(fires(x, "AEDTC != AEDTC"), x);
        }
    }


    private static boolean fires(String aedtc, String check)
    {
        IDataTable table = MockTable.of().name("AE").col("AEDTC", aedtc).build();
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("P10-YEAR-EDGE");
        rule.setCore(core);
        rule.setCheck(new CheckConditionAll(
                List.of(new CheckConditionExpression(CheckExpressionParser.parse(check), check))));
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("year edge");
        rule.setOutcome(outcome);
        try
        {
            rule.setCheckExpr(CheckToExpr.toExpr(rule.getCheck()));
        }
        catch (ExpressionException e)
        {
            throw new AssertionError("the leaf must raise to the native IR", e);
        }
        return RuleRunnerCalls.execute(rule, table).hasViolations();
    }
}
