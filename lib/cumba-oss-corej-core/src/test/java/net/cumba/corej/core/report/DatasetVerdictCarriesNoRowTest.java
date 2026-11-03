package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.exec.Violation;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.FindingScope;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-engine-sdtm-increment-gaps} D-ROW0 (U2-28, owner 2026-11-03 <i>"agree to the
 * engine fix regarding using -1 instead of 0"</i>): a dataset verdict carries <b>no</b> row. The
 * two producing sites — {@code RuleRunner.evaluateBroadcast}'s dataset arm and
 * {@code datasetBroadcastResult} — emitted {@code new Violation(0, …)}, so the report slab held row
 * 0, the report printed "row 1" and the data browser's "Filter With Issues" kept the first record.
 * Downstream already reads −1 as "no row" ({@code ValidationFinding.hasRows},
 * {@code ReportAssembler}). The projection still reads row 0's frame (review L4), which this test
 * does not pin.
 */
class DatasetVerdictCarriesNoRowTest
{

    private static final IDataTable AE = MockTable.of().name("AE").col("USUBJID", "01", "02")
            .col("AEBODSYS", "Cardiac", "Renal").build();

    private static Rule load(String aRuleBody) throws Exception
    {
        Rule rule = RulePackageLoader.loadFromString("{\"rules\":{\"T\":" + aRuleBody + "}}")
                .getRules().get("T");
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static ValidationFinding onlyFinding(Rule aRule, RuleExecutionResult aResult)
    {
        ValidationReport report = new ValidationReportBuilder().add("AE", "ae.xpt", aRule, aResult)
                .build();
        List<ValidationFinding> findings = report.getMembers().get(0).getFindings();
        assertEquals(1, findings.size(), findings.toString());
        return findings.get(0);
    }


    @Test
    void aDollarOnlyVerdictCarriesNoRow() throws Exception
    {
        // the CDISC-CG0016 shape: a $-only Check, evaluation domain {}
        Rule rule = load("{\"Core\":{\"Id\":\"ROW0-DS\"},"
                + "\"Bindings\":[{\"name\":\"$cols\",\"expression\":\"get_column_order_from_dataset()\"}],"
                + "\"Check\":{\"expression\":\"\\\"AESER\\\" not in $cols\"},"
                + "\"Outcome\":{\"Message\":\"AESER is expected\"}}");
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, AE);
        assertEquals(1, result.getViolationCount(), result.toString());
        Violation v = result.getViolations().get(0);
        assertEquals(-1L, v.getRow(), "a dataset verdict names no row (Violation.NO_ROW)");
        ValidationFinding finding = onlyFinding(rule, result);
        assertFalse(finding.hasRows(), "the finding has no member row");
        assertEquals(-1, finding.getRows().rowIndexAt(0));
    }


    @Test
    void aRecordRuleDecidedByTheMissingColumnFoldCarriesNoRow() throws Exception
    {
        // the Record-domain twin (reproduced red first): AEBDSYCD absent, the fold decides the
        // Record rule's Check for the whole dataset — scopeOf labels it RECORD, so a row-0 anchor
        // made MemberFindingReport count record 1 as an issue row
        Rule rule = load("{\"Core\":{\"Id\":\"ROW0-FOLD\"},\"Sensitivity\":\"Record\","
                + "\"Check\":{\"expression\":\"empty(AEBDSYCD)\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Message_Folded\":\"folded\","
                + "\"Output_Variables\":[\"AEBDSYCD\"]}}");
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, AE);
        assertEquals(1, result.getViolationCount(), result.toString());
        Violation v = result.getViolations().get(0);
        assertEquals(-1L, v.getRow());
        ValidationFinding finding = onlyFinding(rule, result);
        assertFalse(finding.hasRows(), "a folded verdict has no member row");
        assertEquals("folded", finding.getMessage());
        // ENG2 relay (ENG2-DT): a RECORD-scoped finding with no row is in neither the member's
        // row index nor its none-row list (MemberFindingReport.getNoneRowFindings filters by
        // scope) — a verdict about the whole dataset is DATASET-scoped, whatever the rule's
        // evaluation domain
        assertEquals(FindingScope.DATASET, finding.getScope());
        assertEquals(List.of(), finding.getLocation().getVariableNames(),
                "a DATASET finding locates no column (FindingLocations.columnsFor)");
    }
}
