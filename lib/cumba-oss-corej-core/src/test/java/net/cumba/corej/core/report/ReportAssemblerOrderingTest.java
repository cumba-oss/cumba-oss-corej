package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
import org.junit.jupiter.api.Test;

/**
 * The content the {@link ReportAssembler} sections carry beyond their size: the documented sort
 * orders of {@code Findings} and {@code Rules_Report}, the {@code "null"} token for a value-less
 * cell, and the entry-order merge of valued and name-only columns.
 */
class ReportAssemblerOrderingTest
{

    private static ValidationFinding finding(String aRuleId, List<String> aNames, String... aRow)
    {
        return ValidationFinding.builder().source("cumba.core").ruleId(aRuleId)
                .severity(Severity.ERROR).kind(FindingKind.RULE_VIOLATION).message(aRuleId)
                .variableNames(aNames)
                .rows(RowFindingSlab.builder(aNames.size()).addRow(0, aRow).build()).build();
    }


    private static ValidationReportMember member(String aDomain, ValidationFinding... aFindings)
    {
        return ValidationReportMember.builder().domain(aDomain)
                .fileName(aDomain.toLowerCase(java.util.Locale.ROOT) + ".xpt")
                .findings(List.of(aFindings)).build();
    }


    private static Rule rule(String aCoreId)
    {
        Rule r = new Rule();
        r.setId("uuid-" + aCoreId);
        RuleCore core = new RuleCore();
        core.setId(aCoreId);
        r.setCore(core);
        return r;
    }


    /**
     * v2 {@code Findings} are sorted by {@code (core_id, dataset)}: by rule first, then by dataset
     * within a rule — whatever order the members and their findings arrived in.
     */
    @Test
    void findingsAreSortedByCoreIdThenDataset()
    {
        List<String> names = List.of("AETERM");
        ValidationReport report = ValidationReport.builder()
                .members(List.of(
                        member("DM", finding("CORE-002", names, "a"),
                                finding("CORE-001", names, "b")),
                        member("AE", finding("CORE-001", names, "c"))))
                .build();

        List<Map<String, Object>> findings = new ReportAssembler().report(report).sections()
                .combinedFindings();

        assertEquals(List.of("CORE-001/AE", "CORE-001/DM", "CORE-002/DM"),
                findings.stream().map(f -> f.get("core_id") + "/" + f.get("domain")).toList());
    }


    /** {@code Rules_Report} is sorted by {@code core_id}, not in the order the rules were given. */
    @Test
    void rulesReportIsSortedByCoreId()
    {
        ValidationReport report = ValidationReport.builder().members(List.of()).build();

        List<Map<String, Object>> rows = new ReportAssembler().report(report)
                .rules(List.of(rule("CORE-003"), rule("CORE-001"), rule("CORE-002"))).rulesReport();

        assertEquals(List.of("CORE-001", "CORE-002", "CORE-003"),
                rows.stream().map(r -> r.get("core_id")).toList());
    }


    /**
     * A blank (fixed-width padding only) or NaN cell has no value, so v1 and v2 print the frozen
     * {@code "null"} token for it; a real value is right-trimmed and kept.
     */
    @Test
    void aBlankOrNanCellPrintsTheNullToken()
    {
        ValidationReport report = ValidationReport.builder().members(List.of(member("AE",
                finding("CORE-001", List.of("AESTDY", "AEENDY", "AESEV"), "   ", "NaN", " 5  "))))
                .build();

        ReportSections s = new ReportAssembler().report(report).sections();

        assertEquals(List.of("null", "null", " 5"), s.issueDetails().get(0).get("values"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) s.combinedFindings().get(0)
                .get("rows");
        assertEquals(List.of("null", "null", " 5"), rows.get(0).get("values"));
    }


    /**
     * A name of the second list that no entry names is a LEADING one of its list, so it goes after
     * everything rather than taking position 0 before an entry-named element of the first list.
     */
    @Test
    void anUnnamedLeadingElementOfTheSecondListGoesLast()
    {
        assertEquals(List.of("B", "X"), ReportAssembler.interleaveByEntryOrder(List.of("B"),
                List.of("X"), List.of("A", "B")));
    }
}
