package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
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
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * {@code relation="same_or_next_day"} (EL4, SVY OQ9): an all-blank side takes no part in the kind
 * decision, so the OTHER side's kind decides — and a numeric side is the rule's ERROR (a number has
 * no calendar day, R7 / D35), whichever of the two operands is the blank one.
 */
class DayWindowBlankSideKindTest
{

    private static Rule rule()
    {
        String text = "not has_next_corresponding_record(SEENDTC, SESTDTC, keep_missings=false, "
                + "by=SESEQ, relation=\"same_or_next_day\", within=USUBJID)";
        CheckCondition check = new CheckConditionExpression(CheckExpressionParser.parse(text),
                text);
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("EL4-blank-side");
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


    /**
     * The NAME operand ({@code SEENDTC}) all blank Char, the value operand ({@code SESTDTC}) a
     * populated Num: the Num side decides, and a Num side is the ERROR naming both columns.
     */
    @Test
    void aBlankNameSideLeavesTheNumericValueSideToDecide()
    {
        IDataTable t = MockTable.of().name("SE").col("USUBJID", "S-001", "S-001")
                .col("SESEQ", "1", "2").colLong("SESTDTC", 1L, 2L).col("SEENDTC", "", "").build();
        RuleExecutionResult res = RuleRunnerCalls.execute(rule(), t);
        assertEquals(RuleExecutionStatus.ERROR, res.getStatus(),
                () -> String.valueOf(res.getStatusMessage()));
        String msg = String.valueOf(res.getStatusMessage());
        assertTrue(msg.contains("a number has no calendar day"), msg);
    }


    /**
     * A kindless side (a {@code BOOLEAN} column — an all-{@code NA} R logical) is neither a numeric
     * nor a character pair: the window does not widen, the pair corresponds by identity alone, and
     * the rule runs.
     */
    @Test
    void aKindlessSideCorrespondsByIdentityAlone()
    {
        IDataTable t = RealTables.of("SE").str("USUBJID", "S-001", "S-001").str("SESEQ", "1", "2")
                .str("SESTDTC", "2020-01-01", "2020-01-02")
                .typed("SEENDTC", DataValueType.BOOLEAN, true, false).build();
        RuleExecutionResult res = RuleRunnerCalls.execute(rule(), t);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(),
                () -> String.valueOf(res.getStatusMessage()));
        assertEquals(Set.of(1L), res.getViolations().stream().map(Violation::getRowNumber)
                .collect(Collectors.toSet()), "no identity: the non-last record fires");
    }

}
