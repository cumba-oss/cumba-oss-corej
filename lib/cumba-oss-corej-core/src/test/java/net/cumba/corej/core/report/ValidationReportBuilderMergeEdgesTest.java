package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.FindingKind;
import net.cumba.datatable.report.PartnerRowSlab;
import net.cumba.datatable.report.ValidationFinding;
import org.junit.jupiter.api.Test;

/**
 * {@link ValidationReportBuilder} with a merge (FMV-R4): a finding of MANY flagged rows keeps one
 * partner record per row (past the position buffer's first growth), and partner rows that are not
 * aligned with the execution's violations are refused.
 */
class ValidationReportBuilderMergeEdgesTest
{

    private static Rule mergeRule() throws Exception
    {
        String json = "{\"rules\":{\"X-MERGE\":{\"Core\":{\"Id\":\"X-MERGE\"},"
                + "\"Sensitivity\":\"Record\","
                + "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"]}],"
                + "\"Check\":{\"expression\":\"not empty(DM.ARM)\"},\"Outcome\":{"
                + "\"Message\":\"m\",\"Output_Variables\":[\"AETERM\",\"DM.ARM\"]}}}}";
        Rule rule = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(json)).getRules()
                .get("X-MERGE");
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    /** AE with {@code aRows} records, alternating subjects 01 and 02. */
    private static IDataTable ae(int aRows)
    {
        String[] usubjid = new String[aRows];
        String[] term = new String[aRows];
        for (int i = 0; i < aRows; i++)
        {
            usubjid[i] = i % 2 == 0 ? "01" : "02";
            term[i] = "T" + i;
        }
        return RealTables.of("AE").str("USUBJID", usubjid).str("AETERM", term).build();
    }


    private static IDataTable dm()
    {
        return RealTables.of("DM").str("USUBJID", "02", "01").str("ARM", "B", "A").build();
    }


    private static RuleExecutionResult run(Rule aRule, IDataTable aAe)
    {
        RuleExecutionResult result = RuleRunnerCalls.execute(aRule, aAe,
                RealTables.inventoryOf(aAe, dm()));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), String.valueOf(result));
        return result;
    }


    /** Twenty flagged rows: twenty partner records, each its subject's DM row. */
    @Test
    void aFindingOfManyRowsKeepsOnePartnerPerRow() throws Exception
    {
        Rule rule = mergeRule();
        RuleExecutionResult result = run(rule, ae(20));
        ValidationFinding finding = new ValidationReportBuilder().add("AE", "ae.xpt", rule, result)
                .build().getMembers().get(0).getFindings().get(0);
        PartnerRowSlab partners = finding.getPartnerRows();
        assertNotNull(partners);
        assertEquals(20, partners.occurrenceCount());
        List<Integer> dmRows = new ArrayList<>();
        for (int p = 0; p < partners.occurrenceCount(); p++)
        {
            dmRows.add(partners.rowAt(p, 0));
        }
        for (int p = 0; p < 20; p++)
        {
            assertEquals(p % 2 == 0 ? 1 : 0, dmRows.get(p), () -> "occurrence " + dmRows);
        }
    }


    /**
     * Partner rows recorded for another violation list are refused: the rule reports one
     * ENGINE_ERROR finding naming the misalignment instead of misattributed partners (the refusal
     * is contained per rule × dataset, P2 review MED-1).
     */
    @Test
    void misalignedPartnerRowsAreRefused() throws Exception
    {
        Rule rule = mergeRule();
        RuleExecutionResult four = run(rule, ae(4));
        RuleExecutionResult two = run(rule, ae(2));
        RuleExecutionResult misaligned = four.toBuilder().partnerRows(two.getPartnerRows()).build();
        List<ValidationFinding> findings = new ValidationReportBuilder()
                .add("AE", "ae.xpt", rule, misaligned).build().getMembers().get(0).getFindings();
        assertEquals(1, findings.size(), findings::toString);
        assertEquals(FindingKind.ENGINE_ERROR, findings.get(0).getKind());
        assertTrue(
                findings.get(0).getMessage()
                        .contains("is not aligned with 4 violations of a 1-part merge"),
                findings.get(0).getMessage());
    }
}
