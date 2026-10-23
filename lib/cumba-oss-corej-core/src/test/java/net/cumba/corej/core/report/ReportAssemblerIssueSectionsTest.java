package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.datatable.report.FindingKind;
import net.cumba.datatable.report.RowFindingSlab;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.report.ValidationReportMember;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * The v1 {@code Issue_Summary} and {@code Issue_Details} sections of {@link ReportAssembler}, the
 * frozen published report contract: which findings make a row, what each row's message, row number
 * and grouping key are, and the documented sort orders — {@code (dataset, core_id)} for the
 * summary, {@code (core_id, dataset)} for the details. The members are supplied OUT of those
 * orders, so a row order that merely follows the input cannot pass.
 */
class ReportAssemblerIssueSectionsTest
{

    private static final List<String> NAMES = List.of("USUBJID");

    private static ValidationFinding finding(String aRuleId, FindingKind aKind,
            @Nullable String aMessage, int... aRowIndices)
    {
        RowFindingSlab.Builder slab = RowFindingSlab.builder(NAMES.size());
        for (int r : aRowIndices)
        {
            slab.addRow(r, new String[]
            {
                    "SUBJ-" + r
            });
        }
        return ValidationFinding.builder().source("cumba.core").ruleId(aRuleId).kind(aKind)
                .severity(Severity.ERROR).message(aMessage).variableNames(NAMES).rows(slab.build())
                .build();
    }


    private static ValidationFinding violation(String aRuleId, @Nullable String aMessage,
            int... aRowIndices)
    {
        return finding(aRuleId, FindingKind.RULE_VIOLATION, aMessage, aRowIndices);
    }


    private static ValidationReportMember member(String aDomain, String aFile,
            ValidationFinding... aFindings)
    {
        return ValidationReportMember.builder().domain(aDomain).fileName(aFile)
                .findings(List.of(aFindings)).build();
    }


    private static Rule rule(String aCoreId)
    {
        Rule r = new Rule();
        RuleCore core = new RuleCore();
        core.setId(aCoreId);
        r.setCore(core);
        return r;
    }


    private static ReportSections sections(List<String> aRuleIds,
            ValidationReportMember... aMembers)
    {
        return new ReportAssembler()
                .report(ValidationReport.builder().members(List.of(aMembers)).build())
                .rules(aRuleIds.stream().map(ReportAssemblerIssueSectionsTest::rule).toList())
                .sections();
    }


    private static Map<String, Object> summaryRow(String aDataset, String aCoreId, String aMessage,
            int aIssues, String aDomain)
    {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dataset", aDataset);
        m.put("core_id", aCoreId);
        m.put("message", aMessage);
        m.put("issues", aIssues);
        m.put("domain", aDomain);
        return m;
    }


    @Test
    void issueSummary_oneRowPerRuleDatasetAndMessage_sortedByDatasetThenRule()
    {
        ReportSections s = sections(List.of("CORE-A", "CORE-B", "CORE-C", "CORE-Z"),
                // DM first, and on DM rule B before rule A: the input order is not the output
                // order. A and B share dataset and message — they are still two rows.
                member("DM", "dm.xpt", violation("CORE-B", "same text", 0),
                        violation("CORE-A", "same text", 1, 2)),
                // A finding with no rows contributes no summary row.
                member("AE", "ae.xpt", violation("CORE-C", "AE text", 3),
                        violation("CORE-Z", "never a row")));

        assertEquals(List.of(summaryRow("ae.xpt", "CORE-C", "AE text", 1, "AE"),
                summaryRow("dm.xpt", "CORE-A", "same text", 2, "DM"),
                summaryRow("dm.xpt", "CORE-B", "same text", 1, "DM")), s.issueSummary());
    }


    /** The identifying cells of an {@code Issue_Details} row. */
    private static List<@Nullable Object> detail(Map<String, Object> aRow)
    {
        return Arrays.asList(aRow.get("core_id"), aRow.get("dataset"), aRow.get("row"),
                aRow.get("message"));
    }


    @Test
    void issueDetails_oneRowPerFindingRow_withItsMessageAndRowNumber_sortedByRuleThenDataset()
    {
        ReportSections s = sections(List.of("CORE-A", "CORE-B", "CORE-E", "CORE-F"),
                member("DM", "dm.xpt",
                        // a row with no record index has no row number
                        violation("CORE-B", "B fired on DM", -1),
                        // a violation without a message keeps it absent
                        violation("CORE-A", null, 2),
                        // an engine error without a message prints the empty message...
                        finding("CORE-E", FindingKind.ENGINE_ERROR, null, 1),
                        // ...and one with a message prints it
                        finding("CORE-F", FindingKind.ENGINE_ERROR, "Boom", 0)),
                member("AE", "ae.xpt", violation("CORE-B", "B fired on AE", 0, 4)));

        List<List<@Nullable Object>> rows = new ArrayList<>();
        s.issueDetails().forEach(r -> rows.add(detail(r)));
        assertEquals(List.of(Arrays.asList("CORE-A", "dm.xpt", 3, null),
                Arrays.asList("CORE-B", "ae.xpt", 1, "B fired on AE"),
                Arrays.asList("CORE-B", "ae.xpt", 5, "B fired on AE"),
                Arrays.asList("CORE-B", "dm.xpt", "", "B fired on DM"),
                Arrays.asList("CORE-E", "dm.xpt", 2, ""),
                Arrays.asList("CORE-F", "dm.xpt", 1, "Boom")), rows);
    }


    @Test
    void rulesReport_anEngineErrorWithoutMessageReportsNoMessage()
    {
        ReportSections s = sections(List.of("CORE-E"),
                member("DM", "dm.xpt", finding("CORE-E", FindingKind.ENGINE_ERROR, null)));

        Map<String, Object> row = s.rulesReport().get(0);
        assertEquals("EXECUTION_ERROR", row.get("status"));
        assertTrue(row.containsKey("message"), row.toString());
        assertEquals(null, row.get("message"), "no error message was recorded, none is invented");
    }
}
