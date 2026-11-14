package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * Fix #157 — the shipped end-to-end contract of the {@code is_complete_date_part} /
 * {@code is_not_complete_date_part} operator pair, measured through {@link RuleRunner} rather than
 * at the {@code Primitives} layer (a probe below {@code RuleRunner} can reach verdicts the shipped
 * pipeline never produces).
 *
 * <p>
 * The value set is the truth table confirmed for {@code PMDA-SD2247A} in
 * {@code plans/done/PLAN-incomplete-date-rule-review.md} §3b. The second test is the point of the
 * effort: it runs the SAME eight values through today's {@code is_partial_date} (then also spelled
 * {@code is_incomplete_date}) and shows exactly which rows move — the empty and malformed values it
 * silently passes, and the date-complete/time-truncated value it wrongly reports.
 * </p>
 *
 * <p>
 * ⚠ This is an <b>engine-only</b> lane. No shipped rule uses the new operator yet; the corpus
 * migration is a separate, later effort.
 * </p>
 */
class CompleteDatePartRuleTest
{

    private static net.cumba.corej.core.model.CheckConditionExpression expr(String source)
    {
        return new net.cumba.corej.core.model.CheckConditionExpression(
                net.cumba.corej.core.expr.CheckExpressionParser.parse(source), source);
    }

    /** The confirmed truth table's values, in row order. */
    private static final List<String> VALUES = List.of("", "banana", "2020-13-45", "2020",
            "2020-01", "2020-01-15", "2020-01-15T10", "2020-01-15T10:30:00");

    private static Rule oneLeafRule(String operator)
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("CORE-FIX157-" + operator);
        rule.setCore(core);
        rule.setCheck(expr(
                "is_not_complete_date_part".equals(operator) ? "not is_complete_date_part(TSVAL)"
                        : operator + "(TSVAL)"));
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("date part is not complete");
        // Q6 (PLAN-message-folded-corpus-alignment): the absent-column fold is opt-in; the key
        // is inert while TSVAL is present (the per-row cases) and folds the absent case once.
        outcome.setMessageFolded("date part is not complete (TSVAL absent)");
        outcome.setOutputVariables(List.of("TSVAL"));
        rule.setOutcome(outcome);
        RulePackageLoader.installNativeExpr(rule);
        return rule;
    }


    private static IDataTable ts()
    {
        return MockTable.of().name("TS").col("TSVAL", VALUES.toArray(new String[0])).build();
    }


    /** The 0-based row indices the rule reports, in ascending order. */
    private static List<Long> firedRows(String operator, IDataTable table)
    {
        return RuleRunnerCalls.execute(oneLeafRule(operator), table).getViolations().stream()
                .map(Violation::getRow).sorted().toList();
    }


    @Test
    void notCompleteDatePartFiresOnEveryValueWhoseDatePortionIsNotComplete()
    {
        // Rows 0-4: blank, malformed-structural, malformed-calendar, year-only, year-month.
        // Rows 5-7 all carry a complete YYYY-MM-DD date portion and must NOT fire — including
        // row 6, "2020-01-15T10", whose TIME is truncated. That row is the fix.
        assertEquals(List.of(0L, 1L, 2L, 3L, 4L), firedRows("is_not_complete_date_part", ts()));
    }


    @Test
    void positiveFormFiresOnExactlyTheComplement()
    {
        assertEquals(List.of(5L, 6L, 7L), firedRows("is_complete_date_part", ts()));
    }


    /**
     * The reason the operator exists. {@code is_partial_date} means <i>valid but truncated</i>, so
     * it misses the blank and both malformed values (under-report) and fires on the
     * date-complete/time-truncated one (over-report). Four of the eight rows disagree.
     */
    @Test
    void differsFromIsPartialDateOnExactlyTheFourContestedRows()
    {
        assertEquals(List.of(3L, 4L, 6L), firedRows("is_partial_date", ts()));
        assertEquals(List.of(0L, 1L, 2L, 3L, 4L), firedRows("is_not_complete_date_part", ts()));
        // and is_complete_date is not the answer either — it also rejects row 6.
        assertEquals(List.of(5L, 7L), firedRows("is_complete_date", ts()));
    }


    /**
     * {@code PLAN-corej-iso-forms-date-portion}: {@code CDISC-CG0007}'s check (<i>"--DY is
     * populated when the date portion of --DTC … is incomplete"</i>), the reference read from the
     * record's own table. A duration before an end whose every start falls on one day
     * ({@code PT2H/2003-12-15T10:00}, SDTMIG 3.4 &sect;4.4.3.2) has a complete date portion, so a
     * populated {@code AEDY} is silent (DP-Q1 (b), owner 2026-11-14; reported before); a masked
     * month and a start that spans two days are still reported.
     */
    @Test
    void cg0007IsSilentOnADurationBeforeAnEndWithADeterminedStart()
    {
        String check = "(not is_complete_date_part(AEDTC) or not is_complete_date_part(RFSTDTC))"
                + " and not empty(AEDY)";
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("CG0007-SHAPE");
        rule.setCore(core);
        rule.setCheck(expr(check));
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("--DY populated without a complete date portion");
        rule.setOutcome(outcome);
        RulePackageLoader.installNativeExpr(rule);
        IDataTable ae = MockTable.of().name("AE")
                .col("AEDTC", "PT2H/2003-12-15T10:00", "2003---15T07:15", "PT2H/2003-12-15",
                        "2003-12-15T10:00/PT2H")
                .col("RFSTDTC", "2003-12-01", "2003-12-01", "2003-12-01", "2003-12-01")
                .col("AEDY", "15", "15", "15", "15").build();
        assertEquals(List.of(1L, 2L), RuleRunnerCalls.execute(rule, ae).getViolations().stream()
                .map(Violation::getRow).sorted().toList());
    }


    /**
     * EC-43 / D111 — an absent column is an all-missing column, so the negative form FIRES and the
     * positive form does not; that is why {@code is_not_complete_date_part} is a guard-matrix
     * class-V <em>negative</em> leaf despite its positive-looking spelling. Since D111
     * (typed-expression plan, phase 7) the two states report at different granularity on purpose:
     * blankness is a data fact (per row), absence a schema fact decided before a row is read (one
     * dataset-level finding). This test used to assert identical per-row firing for both — that was
     * EC-43's reporting equivalence, retired knowingly by D111.
     */
    @Test
    void absentColumnFiresOnceAtDatasetLevel_blankColumnPerRow()
    {
        IDataTable absent = MockTable.of().name("TS").col("TSPARMCD", "A", "B", "C").build();
        IDataTable blank = MockTable.of().name("TS").col("TSPARMCD", "A", "B", "C")
                .col("TSVAL", "", "", "").build();

        assertEquals(List.of(0L, 1L, 2L), firedRows("is_not_complete_date_part", blank));
        assertEquals(List.of(Violation.NO_ROW), firedRows("is_not_complete_date_part", absent),
                "one dataset-level finding (no row, D-ROW0), not one per row (D111)");
        assertEquals(List.of(), firedRows("is_complete_date_part", absent));
    }

}
