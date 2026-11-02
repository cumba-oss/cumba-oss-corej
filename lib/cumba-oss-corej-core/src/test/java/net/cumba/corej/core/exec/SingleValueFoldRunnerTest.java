package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.BroadcastFold;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-feature-engine-language} EL2 — the {@code SINGLE_VALUE} fold ({@code PECF D11}, owner
 * EL2-Q1 (a) / EL2-Q2 (a) / EL2-Q3 (a)): a leaf over a present column holding one value on every
 * row evaluates once (row 0) inside {@code BroadcastFold}. A FALSE answers no finding for every
 * rule; a TRUE reports ONE dataset-level finding under {@code Message_Folded} only for an opted-in
 * rule whose Check an emptiness trigger really decided (EL2-P4) — otherwise the row path, under
 * {@code Message}. The sensitivity arm ({@code PECF D11}): a column that is not
 * {@code SINGLE_VALUE} by value equality never folds.
 */
class SingleValueFoldRunnerTest
{

    private static final String FOLDED = "A is not populated in this dataset";

    private static Rule rule(String check, @Nullable String messageFolded,
            List<String> keepRowFindings)
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("SV-1");
        rule.setCore(core);
        rule.setCheck(new CheckConditionExpression(CheckExpressionParser.parse(check), check));
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("per-row message");
        outcome.setMessageFolded(messageFolded);
        outcome.setKeepRowFindings(keepRowFindings.isEmpty() ? null : keepRowFindings);
        outcome.setOutputVariables(List.of("USUBJID"));
        rule.setOutcome(outcome);
        RulePackageLoader.installNativeExpr(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static RuleExecutionResult run(Rule rule, IDataTable table)
    {
        return RuleRunnerCalls.execute(rule, table, _ -> null, "AE", null, null, null,
                Integer.MAX_VALUE, null, null, null, Set.of(), Set.of());
    }


    /** {@code count@message} of one execution. */
    private static String outcome(String check, @Nullable String messageFolded, IDataTable t)
    {
        RuleExecutionResult r = run(rule(check, messageFolded, List.of()), t);
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        return r.getViolationCount() + "@" + r.getMessage();
    }


    /** Three records: A blank on every one, B the single value "X", C varying. */
    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("USUBJID", "01", "02", "03").col("A", "", "", "")
                .col("B", "X", "X", "X").col("C", "x", "", "y").build();
    }


    @Test
    void anOptedInCheckDecidedTrueByASingleValueWithAnEmptinessTriggerReportsOnce()
    {
        assertEquals("1@" + FOLDED, outcome("empty(A) and B == \"X\"", FOLDED, ae()));
        // not opted in: the row path, one finding per record (the folds are opt-in, Q6)
        assertEquals("3@per-row message", outcome("empty(A) and B == \"X\"", null, ae()));
    }


    @Test
    void aFalseDecisionIsNoFindingForEveryRule()
    {
        assertEquals("0@per-row message", outcome("empty(A) and B == \"Y\"", FOLDED, ae()));
        assertEquals("0@per-row message", outcome("B == \"Y\"", null, ae()));
    }


    @Test
    void aVaryingLiveEmptyLeafKeepsTheRuleOnTheRowPath()
    {
        // C varies: empty(C) is decided per record, the single-valued B does not collapse it
        // (EL2-Q3 (a): only a decision of the WHOLE Check reports once)
        assertEquals("1@per-row message", outcome("empty(C) and B == \"X\"", FOLDED, ae()));
    }


    /**
     * Guards (green before EL2; red only under the EL2-P4 planted control): a TRUE decided by a
     * single-valued column without an emptiness trigger — the CDISC-CG0179 shape — and any 1-row
     * table (every column single-valued, the CDISC-CG0109 shape) take the row path under
     * {@code Message}, never one "not present" finding under {@code Message_Folded}.
     */
    @Test
    void withoutAnEmptinessTriggerASingleValueDecisionTakesTheRowPath()
    {
        assertEquals("3@per-row message", outcome("B == \"X\"", FOLDED, ae()));
        IDataTable oneRow = MockTable.of().name("AE").col("USUBJID", "01").col("B", "X").build();
        assertEquals("1@per-row message", outcome("B == \"X\"", FOLDED, oneRow));
    }


    @Test
    void anAbsentDecidedOptedInRuleStillFoldsAsBefore()
    {
        assertEquals("1@" + FOLDED, outcome("NOSUCH != \"a\"", FOLDED, ae()),
                "the D111 path is unchanged");
    }


    /** The level calculus itself, on the fold with and without the single-value arm. */
    @Test
    void theSingleValueArmDecidesOnlyAColumnEqualOnEveryRow()
    {
        BroadcastFold.Verdict on = fold("B == \"X\"", ae(), Set.of());
        assertEquals(BroadcastFold.Verdict.TRUE, on);
        assertEquals(BroadcastFold.Verdict.FALSE, fold("B == \"Z\"", ae(), Set.of()));
        assertEquals(BroadcastFold.Verdict.UNKNOWN, fold("B == \"X\"", ae(), null), "arm off");
        assertEquals(BroadcastFold.Verdict.UNKNOWN, fold("B == \"X\"", ae(), Set.of("B")),
                "a Keep_Row_Findings column never single-value-decides (D9)");
        IDataTable empty = MockTable.of().name("AE").col("USUBJID").col("B").build();
        assertEquals(BroadcastFold.Verdict.UNKNOWN, fold("B == \"X\"", empty, Set.of()),
                "0 rows never decide (C5)");
        assertEquals(BroadcastFold.Verdict.UNKNOWN,
                fold("max(B, group=[USUBJID]) == \"X\"", ae(), Set.of()),
                "a grouped call over a single-valued column stays per row");
        // a compiler-dispatched call reads more than its operand — inconsistent_enumerated_columns
        // reads TSVAL1, TSVAL2… per row whatever TSVAL holds (the CDISC-CG0262 rulespec, found by
        // the L2: the arm decided it on row 0 and lost row 1's gap)
        IDataTable ts = MockTable.of().name("TS").col("USUBJID", "001", "002")
                .col("TSVAL", "A", "A").col("TSVAL1", "B", "").col("TSVAL2", "C", "C").build();
        assertEquals(BroadcastFold.Verdict.UNKNOWN,
                fold("inconsistent_enumerated_columns(TSVAL)", ts, Set.of()),
                "a call that is no function of its operands stays per row");
    }


    /**
     * Engine-language terminal review A L4: the single-value arm decides {@code DOMAIN == "XX"}
     * FALSE on a single-valued DOMAIN, which short-circuits the conjunction — but the row path
     * raises the column-type ERROR of the other conjunct ({@code AESEQ == "1"} over a Num AESEQ),
     * and the arm must not swallow it; a FALSE without a type mismatch stays a FALSE.
     */
    @Test
    void aSingleValueFalseKeepsTheTypeErrorOfAnotherConjunct()
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "01", "02").lng("AESEQ", 1L, 2L)
                .str("DOMAIN", "AE", "AE").build();
        RuleExecutionResult r = run(rule("AESEQ == \"1\" and DOMAIN == \"XX\"", null, List.of()),
                ae);
        assertEquals(RuleExecutionStatus.ERROR, r.getStatus(), r.getStatusMessage());
        assertEquals("0@per-row message", outcome("AESEQ == 1 and DOMAIN == \"XX\"", null, ae),
                "control: no mismatch, the arm's FALSE stands");
    }


    /**
     * Engine-language terminal review A MED-1 (+ the L-Q6 question beside it): with the base column
     * ABSENT, {@code CDISC-CG0262}'s {@code inconsistent_enumerated_columns(TSVAL)} still reads
     * {@code TSVAL1}, {@code TSVAL2}… on every row, so the absent arm (D111) must not decide it on
     * row 0 — it handed row 0's FALSE to a dataset whose row 1 has the gap. Both arms leave it
     * UNKNOWN (the full fold with the single-value arm on, and the absent-only fold
     * {@code RuleRunner} asks), so the rule takes the record path and reports the gap row; the same
     * for a registered row reader ({@code colref}) over an absent operand.
     */
    @Test
    void theAbsentArmLeavesACallThatReadsTheRowPerRow()
    {
        IDataTable ts = MockTable.of().name("TS").col("USUBJID", "001", "002").col("TSVAL1", "", "")
                .col("TSVAL2", "", "C").build();
        String check = "inconsistent_enumerated_columns(TSVAL)";
        assertEquals(BroadcastFold.Verdict.UNKNOWN, fold(check, ts, null), "the absent arm alone");
        assertEquals(BroadcastFold.Verdict.UNKNOWN, fold(check, ts, Set.of()),
                "the full fold, both arms on");
        assertEquals("1@per-row message", outcome(check, null, ts),
                "row 1's gap (TSVAL1 empty, TSVAL2 populated) is reported, row 0 is not");
        assertEquals("1@per-row message", outcome(check, FOLDED, ts),
                "an opted-in rule does not fold it either");
        IDataTable vals = MockTable.of().name("AE").col("USUBJID", "01", "02", "03")
                .col("VAL1", "x", "y", "x").build();
        String colref = "colref(concat(NOSUCH, \"VAL1\")) == \"x\"";
        assertEquals(BroadcastFold.Verdict.UNKNOWN, fold(colref, vals, null),
                "a row reader over an absent operand reads the row");
        assertEquals("2@per-row message", outcome(colref, null, vals));
    }


    /**
     * The L-Q6 question beside review A MED-1, pinned: the single-value arm declines a call that is
     * not operand-pure ({@code is_inconsistent_across_dataset}, compiler-dispatched), yet the full
     * fold keeps the absent arm's decision of it — {@code BroadcastFold.foldLeaf} decides the
     * absent arm (D111) with the single-value arm OFF before it consults that arm — so the full
     * fold is monotone over the absent-only one, and {@code RuleRunner}'s "a full UNKNOWN is
     * UNKNOWN absent-only" holds: the opted-in rule folds once. (Also {@code is_unique_set} over
     * absent keys, decided by its own arm before either.)
     */
    @Test
    void theSingleValueArmKeepsTheAbsentArmsDecisionOfACallItDeclines()
    {
        for (String decided : List.of("not is_inconsistent_across_dataset(NOSUCH, keys=[NOSUCH2])",
                "not is_unique_set([NOSUCH2])"))
        {
            String check = "empty(NOSUCH) and " + decided;
            assertEquals(BroadcastFold.Verdict.TRUE, fold(check, ae(), null),
                    decided + ": the absent arm alone");
            assertEquals(BroadcastFold.Verdict.TRUE, fold(check, ae(), Set.of()),
                    decided + ": the full fold, both arms on — monotone");
            assertEquals("1@" + FOLDED, outcome(check, FOLDED, ae()),
                    decided + ": the absence folds once");
            assertEquals("3@per-row message", outcome(check, null, ae()),
                    decided + ": control, not opted in — one finding per record");
        }
    }


    /**
     * The sensitivity arm ({@code PECF D11}): shapes that look single-valued but are not, under
     * value equality — each stays UNKNOWN; and each control that IS single-valued decides.
     */
    @Test
    void theSensitivityArmKeepsEveryNotQuiteSingleColumnPerRow()
    {
        record Shape(String what, IDataTable table, String check)
        {
        }
        List<Shape> notSingle = List.of(
                new Shape("the last row differs",
                        MockTable.of().name("AE").col("USUBJID", "01", "02", "03")
                                .col("X", "A", "A", "B").build(),
                        "X == \"A\""),
                new Shape("\"\" beside a missing",
                        MockTable.of().name("AE").col("USUBJID", "01", "02").col("X", "", null)
                                .build(),
                        "X == \"A\""),
                new Shape(".A beside ._",
                        RealTables.of("AE").str("USUBJID", "01", "02")
                                .dbl("X", MissingValue.MIS_A.asDouble(),
                                        MissingValue.MIS__.asDouble())
                                .build(),
                        "X == 1"),
                new Shape("\"5\" beside \"5.0\"", MockTable.of().name("AE")
                        .col("USUBJID", "01", "02").col("X", "5", "5.0").build(), "X == \"5\""));
        for (Shape shape : notSingle)
        {
            assertEquals(BroadcastFold.Verdict.UNKNOWN,
                    fold(shape.check(), shape.table(), Set.of()),
                    "not single-valued: " + shape.what());
        }
        // -0.0 beside 0.0 in a DOUBLE column: the buffer stores one zero (as a DOUBLE 5.0 / 5 pair
        // is one stored value, the plan's M4), so the column is single-valued and the fold answers
        // exactly what the row path answers on every row (both rows equal 0) — never a divergence
        BroadcastFold.Verdict zeros = fold("X == 0",
                RealTables.of("AE").str("USUBJID", "01", "02").dbl("X", -0.0, 0.0).build(),
                Set.of());
        // review A L5: the one answer, not either — the stored column is SINGLE_VALUE, so the arm
        // decides it, TRUE as the row path answers on both rows
        assertEquals(BroadcastFold.Verdict.TRUE, zeros, "the row path's own answer");
        assertEquals(BroadcastFold.Verdict.TRUE,
                fold("empty(X)",
                        MockTable.of().name("AE").col("USUBJID", "01", "02").col("X", "", "")
                                .build(),
                        Set.of()),
                "control: an all-blank column is single-valued");
    }


    private static BroadcastFold.Verdict fold(String check, IDataTable t,
            @Nullable Set<String> singleValueKeep)
    {
        return BroadcastFold.fold(CheckExpressionParser.parse(check),
                EvaluationContext.builder().table(t).build(), false, false, singleValueKeep);
    }
}
