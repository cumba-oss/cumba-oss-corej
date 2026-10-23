package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import net.cumba.datatable.report.FindingKind;
import net.cumba.datatable.report.RowFindingSlab;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.report.ValidationReportMember;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Both sides of the {@link ReportAssembler} null guards and helpers no other test separates: the
 * runtime-map key for an absent file name or domain, the interleave with a longer second list, the
 * {@code Issue_Details} sort, the {@code --SEQ} fallback of a row's {@code SEQ} cell, and the v2
 * message of an engine error that carries none.
 */
class ReportAssemblerReachTest
{

    private static ValidationFinding finding(String aRuleId, FindingKind aKind,
            @Nullable String aMessage, List<String> aNames, String... aRow)
    {
        return ValidationFinding.builder().source("cumba.core").ruleId(aRuleId)
                .severity(Severity.ERROR).kind(aKind).message(aMessage).variableNames(aNames)
                .rows(RowFindingSlab.builder(aNames.size()).addRow(1, aRow).build()).build();
    }


    private static ValidationFinding violation(String aRuleId, List<String> aNames, String... aRow)
    {
        return finding(aRuleId, FindingKind.RULE_VIOLATION, aRuleId, aNames, aRow);
    }


    private static ValidationReportMember member(String aDomain, ValidationFinding... aFindings)
    {
        return ValidationReportMember.builder().domain(aDomain)
                .fileName(aDomain.toLowerCase(java.util.Locale.ROOT) + ".xpt")
                .findings(List.of(aFindings)).build();
    }


    private static ReportSections sections(ValidationReportMember... aMembers)
    {
        return new ReportAssembler()
                .report(ValidationReport.builder().members(List.of(aMembers)).build()).sections();
    }


    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstRow(Map<String, Object> aCombinedFinding)
    {
        return ((List<Map<String, Object>>) aCombinedFinding.get("rows")).get(0);
    }

    // ------------------------------------------------------------------
    // datasetRuntimeKey
    // ------------------------------------------------------------------


    /** An absent file name or domain contributes an empty part, never the text "null". */
    @Test
    void theRuntimeKeyJoinsFileAndDomainWithAnAbsentPartEmpty()
    {
        assertEquals("ae.xpt\0AE", ReportAssembler.datasetRuntimeKey("ae.xpt", "AE"));
        assertEquals("\0AE", ReportAssembler.datasetRuntimeKey(null, "AE"));
        assertEquals("ae.xpt\0", ReportAssembler.datasetRuntimeKey("ae.xpt", null));
        assertEquals("\0", ReportAssembler.datasetRuntimeKey(null, null));
    }

    // ------------------------------------------------------------------
    // interleaveByEntryOrder
    // ------------------------------------------------------------------


    /**
     * A second list longer than the first merges whole: with no entry naming any element, the first
     * list's elements lead (before everything) and the second's trail (after everything).
     */
    @Test
    void aLongerSecondListIsMergedWhole()
    {
        assertEquals(List.of("A", "B", "C"),
                ReportAssembler.interleaveByEntryOrder(List.of("A"), List.of("B", "C"), List.of()));
    }

    // ------------------------------------------------------------------
    // Issue_Details order
    // ------------------------------------------------------------------


    /**
     * v1 {@code Issue_Details} rows are sorted by {@code (core_id, dataset)}, whatever order the
     * members and their findings arrived in.
     */
    @Test
    void issueDetailsAreSortedByCoreIdThenDataset()
    {
        List<String> names = List.of("AETERM");
        ReportSections s = sections(
                member("DM", violation("CORE-002", names, "a"), violation("CORE-001", names, "b")),
                member("AE", violation("CORE-001", names, "c")));

        assertEquals(List.of("CORE-001/AE", "CORE-001/DM", "CORE-002/DM"), s.issueDetails().stream()
                .map(d -> d.get("core_id") + "/" + d.get("domain")).toList());
    }

    // ------------------------------------------------------------------
    // extractRow: the --SEQ fallback
    // ------------------------------------------------------------------


    /**
     * With no {@code SEQ} column the row's {@code SEQ} cell reads the domain's {@code --SEQ}
     * ({@code AESEQ} on AE); with neither it is empty — in v1 and in v2 alike.
     */
    @Test
    void theSeqCellFallsBackToTheDomainsSeqColumnOrStaysEmpty()
    {
        ReportSections withSeq = sections(
                member("AE", violation("CORE-001", List.of("AESEQ", "AETERM"), "7", "HEADACHE")));
        ReportSections withoutSeq = sections(
                member("AE", violation("CORE-001", List.of("AETERM"), "HEADACHE")));

        assertEquals("7", withSeq.issueDetails().get(0).get("SEQ"));
        assertEquals("7", firstRow(withSeq.combinedFindings().get(0)).get("SEQ"));
        assertEquals("", withoutSeq.issueDetails().get(0).get("SEQ"));
        assertEquals("", firstRow(withoutSeq.combinedFindings().get(0)).get("SEQ"));
    }

    // ------------------------------------------------------------------
    // buildCombinedFinding: the message
    // ------------------------------------------------------------------


    /**
     * An engine error without a message prints an empty message in v2; an engine error with one
     * keeps it, and a rule violation without one keeps the absence.
     */
    @Test
    void onlyAMessagelessEngineErrorPrintsAnEmptyMessage()
    {
        List<String> names = List.of("AETERM");
        ReportSections s = sections(
                member("AE", finding("CORE-001", FindingKind.ENGINE_ERROR, null, names, "x"),
                        finding("CORE-002", FindingKind.ENGINE_ERROR, "evaluation failed", names,
                                "x"),
                        finding("CORE-003", FindingKind.RULE_VIOLATION, null, names, "x")));

        List<Map<String, Object>> findings = s.combinedFindings();
        assertEquals(List.of("CORE-001", "CORE-002", "CORE-003"),
                findings.stream().map(f -> f.get("core_id")).toList());
        assertEquals("", findings.get(0).get("message"));
        assertEquals("evaluation failed", findings.get(1).get("message"));
        assertNull(findings.get(2).get("message"));
    }

    // ------------------------------------------------------------------
    // CJ-2 W7 (lane F): the row number and the interleave tie
    // ------------------------------------------------------------------


    /**
     * A slab row with no data row (row index {@code -1}, e.g. a column-level site) prints an empty
     * {@code row} in v1 and v2; the first data row (index 0) prints row 1.
     */
    @Test
    void aRowlessSlabRowPrintsAnEmptyRowAndTheFirstDataRowPrintsOne()
    {
        List<String> names = List.of("AETERM");
        ValidationFinding rowless = ValidationFinding.builder().source("cumba.core")
                .ruleId("CORE-001").severity(Severity.ERROR).kind(FindingKind.RULE_VIOLATION)
                .message("m").variableNames(names)
                .rows(RowFindingSlab.builder(1).addRow(-1, new String[]
                {
                        "x"
                }).build()).build();
        ValidationFinding first = ValidationFinding.builder().source("cumba.core")
                .ruleId("CORE-002").severity(Severity.ERROR).kind(FindingKind.RULE_VIOLATION)
                .message("m").variableNames(names)
                .rows(RowFindingSlab.builder(1).addRow(0, new String[]
                {
                        "y"
                }).build()).build();

        ReportSections s = sections(member("AE", rowless, first));

        assertEquals(List.of("CORE-001/", "CORE-002/1"),
                s.issueDetails().stream().map(d -> d.get("core_id") + "/" + d.get("row")).toList());
        assertEquals(List.of("", 1),
                s.combinedFindings().stream().map(f -> firstRow(f).get("row")).toList());
    }


    /** Two elements at the same entry position: the first list's element goes first. */
    @Test
    void onAnEqualEntryPositionTheFirstListWins()
    {
        assertEquals(List.of("AEDTC", "LBDTC"), ReportAssembler
                .interleaveByEntryOrder(List.of("AEDTC"), List.of("LBDTC"), List.of("--DTC")));
        assertEquals(List.of("LBDTC", "AEDTC"), ReportAssembler
                .interleaveByEntryOrder(List.of("LBDTC"), List.of("AEDTC"), List.of("--DTC")));
    }
}
