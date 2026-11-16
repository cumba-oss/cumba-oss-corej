package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.CodetableAnswer;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.report.ReportAssembler.Conformance;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.FindingScope;
import net.cumba.datatable.report.PartnerRowSlab;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.report.SkippedRuleEntry;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationReport;
import org.junit.jupiter.api.Test;

/**
 * {@link ReportAssembler} edges its section tests leave open: the {@code Codetables} header read
 * off skip reasons at their edges (a reason that IS the clause, a parenthesis before the clause, an
 * edition clause without an id, a reason without the clause — each bounded, as the scan is a loop),
 * a header with no report at all, and the merge-partner guards of the v2 {@code Findings} rows (a
 * misaligned partner slab is refused, a row naming no record carries no partners).
 */
class ReportAssemblerEdgesTest
{

    private static final String LEAD = "codetable_terms: ";

    private static Map<String, Object> header(String... aReasons)
    {
        List<SkippedRuleEntry> skipped = new ArrayList<>();
        for (String reason : aReasons)
        {
            skipped.add(SkippedRuleEntry.builder().coreId("CORE-" + skipped.size()).dataset("DD")
                    .reason(reason).build());
        }
        return assertTimeoutPreemptively(Duration.ofSeconds(2), () -> new ReportAssembler()
                .report(ValidationReport.builder().members(List.of()).skippedRules(skipped).build())
                .conformance(Conformance.builder().standard("sdtmig").build()).sections()
                .conformanceDetails());
    }


    /** A reason that starts with the function's lead (offset 0) is read like any other. */
    @Test
    void aReasonThatIsTheClauseItselfIsRead()
    {
        assertEquals(CodetableAnswer.NOT_SEEDED,
                header(LEAD + CodetableAnswer.NOT_SEEDED).get("Codetables"));
    }


    /** Reasons without the lead end the scan at once and give no header (bounded: a loop). */
    @Test
    void reasonsWithoutTheClauseGiveNoHeader()
    {
        assertFalse(header("domain EX not in Scope.Domains.Include [AE]", "Rule skipped")
                .containsKey("Codetables"));
    }


    /**
     * UG-4: the newer-build state is cut at the parenthesis that CLOSES it — one before the clause
     * (here closing an earlier remark) is not its end.
     */
    @Test
    void theNewerBuildStateEndsAtItsOwnParenthesis()
    {
        String reason = "Rule skipped (level ERROR) — " + LEAD + CodetableAnswer.NEWER_READER
                + "3 > 2), which this build cannot read";
        assertEquals(CodetableAnswer.NEWER_READER + "3 > 2)", header(reason).get("Codetables"));
    }


    /** An edition clause whose codetable id is empty names no state; one with an id does. */
    @Test
    void anEditionClauseWithoutAnIdNamesNoState()
    {
        assertFalse(header("Rule skipped — " + LEAD + CodetableAnswer.NO_EDITION + "; next")
                .containsKey("Codetables"));
        assertEquals(CodetableAnswer.NO_EDITION + "DD2",
                header("Rule skipped — " + LEAD + CodetableAnswer.NO_EDITION + "DD2; next")
                        .get("Codetables"));
    }


    /** An assembler with no report has no codetable state: no header key, not an empty one. */
    @Test
    void noReportGivesNoCodetablesKey()
    {
        Map<String, Object> details = new ReportAssembler()
                .conformance(Conformance.builder().standard("sdtmig").build()).sections()
                .conformanceDetails();
        assertFalse(details.containsKey("Codetables"), details::toString);
    }

    // ------------------------------------------------------------------ merge partner guards


    private static Rule load(String aId, String aBody)
    {
        String json = "{\"rules\":{\"" + aId + "\":{\"Core\":{\"Id\":\"" + aId
                + "\"},\"Sensitivity\":\"Record\"," + aBody + "}}}";
        try
        {
            Rule rule = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(json))
                    .getRules().get(aId);
            assertNotNull(rule);
            assertNull(rule.getLoadError(), "fixture must load: " + rule.getLoadError());
            return rule;
        }
        catch (Exception e)
        {
            throw new IllegalArgumentException("bad test fixture: " + json, e);
        }
    }


    private static IDataTable ae()
    {
        return RealTables.of("AE").str("USUBJID", "03", "01", "02", "01")
                .str("AETERM", "COUGH", "RASH", "FEVER", "NAUSEA").build();
    }


    private static IDataTable dm()
    {
        return RealTables.of("DM").str("USUBJID", "03", "02", "01").str("ARM", "C", "B", "A")
                .build();
    }


    /** AE merged with DM: an ERROR dataset verdict and a WARNING finding on rows 1 and 3. */
    private static ValidationReport mergeReport()
    {
        Rule rule = load("X-LEVELS",
                "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"]}],"
                        + "\"Check\":{\"ERROR\":{\"expression\":\"record_count() > 0\"},"
                        + "\"WARNING\":{\"expression\":\"DM.ARM == \\\"A\\\"\"}},\"Outcome\":{"
                        + "\"Message\":\"m\",\"Output_Variables\":[\"AETERM\",\"DM.ARM\"]}");
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, ae(),
                RealTables.inventoryOf(ae(), dm()), "AE", null, null, null, Integer.MAX_VALUE, null,
                null, null, Set.of(), Set.of(), Severity.INFO);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), String.valueOf(result));
        return new ValidationReportBuilder().add("AE", "ae.xpt", rule, result).build();
    }


    /** {@code aReport} with its one member's findings replaced. */
    private static ValidationReport withFindings(ValidationReport aReport,
            List<ValidationFinding> aFindings)
    {
        return aReport.toBuilder()
                .members(List
                        .of(aReport.getMembers().get(0).toBuilder().findings(aFindings).build()))
                .build();
    }


    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rowsOf(Map<String, Object> aFinding)
    {
        return (List<Map<String, Object>>) aFinding.get("rows");
    }


    /** FMV-R4: partner rows not aligned 1:1 with the finding's rows are refused, never written. */
    @Test
    void aMisalignedPartnerSlabIsRefused()
    {
        ValidationReport report = mergeReport();
        ValidationFinding records = report.getMembers().get(0).getFindings().get(1);
        assertNotNull(records.getPartnerRows(), "premise: the record finding holds partner rows");
        assertEquals(2, records.getRows().rowCount(), "premise: two flagged rows");
        ValidationFinding misaligned = records.toBuilder()
                .partnerRows(new PartnerRowSlab(1, new int[]
                {
                        2
                })).build();

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new ReportAssembler().report(withFindings(report, List.of(misaligned)))
                        .sections());
        assertTrue(e.getMessage().contains("is not aligned with 2 rows of a 1-part merge"),
                e.getMessage());
    }


    /**
     * FMV-R5: partners are written only on a row that names a record — a dataset verdict's row
     * names none, so even with (aligned) partner rows it carries no {@code partners} field.
     */
    @Test
    void aRowNamingNoRecordCarriesNoPartners()
    {
        ValidationReport report = mergeReport();
        ValidationFinding verdict = report.getMembers().get(0).getFindings().get(0);
        assertEquals(FindingScope.DATASET, verdict.getScope(), "premise: the dataset verdict");
        int rows = verdict.getRows().rowCount();
        assertTrue(rows > 0, "premise: the verdict has a row object");
        int[] partners = new int[rows];
        ValidationFinding withPartners = verdict.toBuilder()
                .partnerRows(new PartnerRowSlab(1, partners)).build();

        Map<String, Object> finding = new ReportAssembler()
                .report(withFindings(report, List.of(withPartners))).sections().combinedFindings()
                .get(0);
        for (Map<String, Object> row : rowsOf(finding))
        {
            assertEquals("", row.get("row"), "premise: the row names no record");
            assertFalse(row.containsKey("partners"), row::toString);
        }
    }
}
