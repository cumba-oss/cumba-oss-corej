package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import net.cumba.corej.core.model.CheckConditionAll;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.corej.core.model.TestGrouping;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RuleRunnerEdgeCaseTest
{

    private static net.cumba.corej.core.model.CheckConditionExpression expr(String source)
    {
        return new net.cumba.corej.core.model.CheckConditionExpression(
                net.cumba.corej.core.expr.CheckExpressionParser.parse(source), source);
    }


    @Test
    void testExecute_nullCheck_returnsEmptyResult()
    {
        IDataTable table = MockTable.of().col("X", "1", "2").build();

        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("CORE-NULL");
        rule.setCore(core);
        // rule.setCheck is NOT called → check is null

        installExpr(rule);

        RuleExecutionResult result = RuleRunnerCalls.execute(rule, table);

        assertEquals("CORE-NULL", result.getRuleId());
        assertFalse(result.hasViolations());
        assertEquals(2, result.getTotalRows());
    }


    @Test
    void testExecute_datasetSensitivity_treatedAsDatasetLevel()
    {
        IDataTable table = MockTable.of().col("SEX", "M", "U", "X").build();

        // Dataset-sensitivity rule → treated as dataset-level (single violation max)
        net.cumba.corej.core.model.CheckConditionExpression leaf = expr(
                "SEX not in [\"M\", \"F\"]");

        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("CORE-NOTYPE");
        rule.setCore(core);
        rule.setCheck(new CheckConditionAll(List.of(leaf)));

        installExpr(rule);

        RuleExecutionResult result = RuleRunnerCalls.execute(rule, table);

        // Non-row-based: at most 1 violation even though 2 rows match
        assertTrue(result.hasViolations());
        assertEquals(1, result.getViolationCount());
    }


    @Test
    void testExecute_rowBasedRule_multipleViolations()
    {
        IDataTable table = MockTable.of().col("SEX", "M", "U", "X").build();

        net.cumba.corej.core.model.CheckConditionExpression leaf = expr(
                "SEX not in [\"M\", \"F\"]");

        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("CORE-ROWBASED");
        rule.setCore(core);
        rule.setCheck(new CheckConditionAll(List.of(leaf)));
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("Bad SEX value");
        outcome.setOutputVariables(List.of("SEX"));
        rule.setOutcome(outcome);

        installExpr(rule);

        RuleExecutionResult result = RuleRunnerCalls.execute(rule, table);

        assertEquals(2, result.getViolationCount()); // rows 1 (U) and 2 (X)
        assertEquals("U", result.getViolations().get(0).getValues().get("SEX"));
        assertEquals("X", result.getViolations().get(1).getValues().get("SEX"));
    }


    @Test
    void testExecute_noCoreId_fallsBackToRuleId()
    {
        IDataTable table = MockTable.of().col("X", "1").build();

        Rule rule = new Rule();
        rule.setId("fallback-uuid");
        // core is null
        rule.setCheck(expr("var_exists(\"X\")"));

        installExpr(rule);

        RuleExecutionResult result = RuleRunnerCalls.execute(rule, table);

        assertEquals("fallback-uuid", result.getRuleId());
    }


    @Test
    void testExecute_noOutcome_messageIsNull()
    {
        IDataTable table = MockTable.of().col("X", "1").build();

        Rule rule = new Rule();
        rule.setId("test");
        rule.setCheck(expr("not empty(X)"));
        // outcome is null

        installExpr(rule);

        RuleExecutionResult result = RuleRunnerCalls.execute(rule, table);

        assertNull(result.getMessage());
    }

    // ---- Variable Metadata Check rule type ----


    /**
     * {@code NV11} (owner, 2026-11-02): {@code $variable_name} is supplied only by a per-variable
     * context; a Dataset-sensitivity rule binds no such variable, so the operand does not exist and
     * the rule is in error — never an answer that depends on the operand's position. (Through the
     * loader this is a load error; a hand-built rule reaches the run and is refused there, naming
     * the operand.)
     */
    @Test
    void testExecute_variableMetadataCheck_unboundVariableNameIsTheRulesError()
    {
        IDataTable table = MockTable.of().col("STUDYID", "S001").col("CUSTOM", "X").build();

        net.cumba.corej.core.model.CheckConditionExpression leaf = expr(
                "$variable_name == \"STUDYID\"");

        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("CORE-VARMETA");
        rule.setCore(core);
        rule.setCheck(leaf);
        rule.setSensitivity(Sensitivity.DATASET);

        installExpr(rule);

        net.cumba.corej.core.expr.RuleDefinitionException ex = assertThrows(
                net.cumba.corej.core.expr.RuleDefinitionException.class,
                () -> RuleRunnerCalls.execute(rule, table));
        assertTrue(String.valueOf(ex.getMessage()).contains("$variable_name"), ex::getMessage);
    }

    // ---- Error handling ----


    @Test
    void testExecute_errorStatus()
    {
        IDataTable table = MockTable.of().col("X", "1").build();

        // A rule whose Check never acquired a native form must not crash. (Pre-phase-7 this
        // fixture was an unknown OPERATOR leaf, which the raise rejected, leaving checkExpr null;
        // the equivalent end state now is simply a rule with no compiled expression.)
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("CORE-BADOP");
        rule.setCore(core);
        rule.setCheck(expr("completely_unknown_op_xyz(X, 1)"));

        RuleExecutionResult result = RuleRunnerCalls.execute(rule, table);

        // Unknown operator returns empty BitSet → no violations, not an error crash
        assertEquals("CORE-BADOP", result.getRuleId());
        assertFalse(result.hasViolations());
    }

    // ---- Cross-domain execution with DatasetResolver ----


    @Test
    void testExecute_withDatasetResolver_operationOnOtherDomain()
    {
        // Phase 3 (column-type gate): AGE is compared numerically below, so it is declared Num.
        IDataTable dm = MockTable.of().name("DM").col("USUBJID", "S01", "S02")
                .colLong("AGE", 25L, 30L).build();
        IDataTable ae = MockTable.of().name("AE").col("USUBJID", "S01", "S01")
                .col("AETERM", "Headache", "Nausea").build();

        DatasetResolver resolver = domain -> switch (domain)
        {
        case "DM" -> dm;
        case "AE" -> ae;
        default -> null;
        };

        // A simple rule on DM with no cross-domain check
        net.cumba.corej.core.model.CheckConditionExpression leaf = expr("AGE > 26");

        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("CORE-CROSS");
        rule.setCore(core);
        rule.setCheck(leaf);
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("AGE > 26");
        outcome.setOutputVariables(List.of("AGE"));
        rule.setOutcome(outcome);

        installExpr(rule);

        RuleExecutionResult result = RuleRunnerCalls.execute(rule, dm, resolver);

        assertEquals(1, result.getViolationCount()); // only S02 (AGE=30)
        assertEquals("30", result.getViolations().getFirst().getValues().get("AGE"));
    }

    // ---- explicit literal values ----


    @Test
    void testExecute_explicitLiteralValue()
    {
        IDataTable table = MockTable.of().col("AESTDTC", "2024-01-01", "2024-06-15").build();

        net.cumba.corej.core.model.CheckConditionExpression leaf = expr(
                "AESTDTC == \"2024-01-01\"");

        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("CORE-LITFB");
        rule.setCore(core);
        rule.setCheck(leaf);
        rule.setSensitivity(Sensitivity.RECORD);

        installExpr(rule);

        RuleExecutionResult result = RuleRunnerCalls.execute(rule, table);

        assertEquals(1, result.getViolationCount()); // only row 0
    }

    // ---- GROUP sensitivity ----


    @Test
    void testExecute_groupSensitivity_withGroupingVariables()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S01", "S01", "S02", "S02")
                .col("AETERM", "Headache", "Nausea", "Headache", "Headache").build();

        // A simple check
        net.cumba.corej.core.model.CheckConditionExpression leaf = expr("AETERM == \"Headache\"");

        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("CORE-GROUP");
        rule.setCore(core);
        rule.setCheck(leaf);
        rule.setSensitivity(Sensitivity.RECORD);
        rule.setGrouping(TestGrouping.of(List.of("USUBJID")));
        Outcome outcome = new Outcome();
        outcome.setMessage("Test");
        outcome.setOutputVariables(List.of("AETERM"));
        rule.setOutcome(outcome);

        installExpr(rule);

        RuleExecutionResult result = RuleRunnerCalls.execute(rule, table);

        // Rows 0, 2, 3 have AETERM=Headache
        assertTrue(result.hasViolations());
    }


    /**
     * The retired legacy engine evaluated hand-built Checks directly; the native engine needs the
     * load-time compile. Mirrors {@code RulePackageLoader.installNativeExpr} for the simple fixture
     * shapes here (incl. hand-built rules).
     */
    private static void installExpr(Rule rule)
    {
        if (rule.getCheck() != null && rule.getCheckExpr() == null)
        {
            try
            {
                rule.setCheckExpr(net.cumba.corej.core.expr.CheckToExpr.toExpr(rule.getCheck()));
            }
            catch (net.cumba.corej.core.expr.ExpressionException ignored)
            {
                // Unraisable Check: leave checkExpr null so the runner reports the
                // no-native-form ERROR.
            }
        }
    }
}
