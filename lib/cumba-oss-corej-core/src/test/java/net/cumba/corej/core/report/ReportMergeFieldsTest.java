package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.JoinCache;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.exec.Violation;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.impl.databuffer.DataBufferFactory;
import net.cumba.datatable.impl.databuffer.IDataBufferNumeric;
import net.cumba.datatable.impl.view.DataTableViewBuffer;
import net.cumba.datatable.impl.view.ViewDataTable;
import net.cumba.datatable.merge.MergeStandard;
import net.cumba.datatable.report.FindingMerge;
import net.cumba.datatable.report.FindingScope;
import net.cumba.datatable.report.PartnerRowSlab;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationReport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-feature-finding-merge-view} P2 (FMV-T6, FMV-T8): the merge and the partner rows of an
 * execution reach the report model ({@link ValidationReportBuilder}) and the v2 document
 * ({@link ReportAssembler}, {@link ReportSections}) — and nothing of a report without a merge
 * finding moves, its {@code Report_Version "2.0"} included (FMV-R11).
 *
 * <p>
 * Every report here is built from a real rule run, so the alignment that is asserted is the one the
 * engine produces: the partner rows are collected per violation, regrouped per finding and sorted
 * with the finding's rows.
 * </p>
 */
class ReportMergeFieldsTest
{

    private static final ObjectMapper JSON = new ObjectMapper();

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


    /** AE joined with DM by USUBJID, reporting the DM arm. */
    private static Rule mergeRule(String aCheck)
    {
        return load("X-MERGE",
                "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"]}],"
                        + "\"Check\":{\"expression\":\"" + aCheck + "\"},\"Outcome\":{"
                        + "\"Message\":\"m\",\"Output_Variables\":[\"AETERM\",\"DM.ARM\"]}");
    }


    private static Rule plainRule()
    {
        return load("X-PLAIN", "\"Check\":{\"expression\":\"AETERM == \\\"RASH\\\"\"},"
                + "\"Outcome\":{\"Message\":\"p\",\"Output_Variables\":[\"AETERM\"]}");
    }


    /** AE: subjects 03, 01, 02, 01 — DM pairs them with its records 0, 2, 1, 2. */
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


    /** {@code aBase}'s rows in reverse order: a sorted view. */
    private static IDataTable reversed(IDataTable aBase)
    {
        int n = Math.toIntExact(aBase.getRowCount());
        IDataBufferNumeric map = DataBufferFactory.get().createForRange(0, Math.max(0, n - 1L));
        map.setExpectedSize(n);
        for (int i = n - 1; i >= 0; i--)
        {
            map.addValue(i);
        }
        return new ViewDataTable(aBase, new DataTableViewBuffer(map), null);
    }


    private static RuleExecutionResult run(Rule aRule, IDataTable aPrimary)
    {
        RuleExecutionResult result = RuleRunnerCalls.execute(aRule, aPrimary,
                RealTables.inventoryOf(ae(), dm()));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), String.valueOf(result));
        return result;
    }


    private static ValidationReport report(Rule aRule, RuleExecutionResult aResult)
    {
        return new ValidationReportBuilder().add("AE", "ae.xpt", aRule, aResult).build();
    }


    private static List<ValidationFinding> findings(ValidationReport aReport)
    {
        return aReport.getMembers().get(0).getFindings();
    }


    /** A finding's occurrences as {@code row->partner of each part}, in slab order. */
    private static List<String> occurrences(ValidationFinding aFinding)
    {
        PartnerRowSlab partners = aFinding.getPartnerRows();
        assertNotNull(partners, "a record-level finding of a merge holds partner rows");
        assertEquals(aFinding.getRows().rowCount(), partners.occurrenceCount(),
                "aligned 1:1 with the finding's rows");
        List<String> out = new ArrayList<>();
        for (int p = 0; p < partners.occurrenceCount(); p++)
        {
            StringBuilder sb = new StringBuilder().append(aFinding.getRows().rowIndexAt(p))
                    .append("->");
            for (int part = 0; part < partners.partCount(); part++)
            {
                sb.append(part == 0 ? "" : ",").append(partners.rowAt(p, part));
            }
            out.add(sb.toString());
        }
        return out;
    }

    // ------------------------------------------------------------------ the report model


    @Test
    @DisplayName("FMV-T6: the finding carries the execution's merge and its partner rows, sorted with its rows")
    void theFindingCarriesTheMergeAndItsSortedPartnerRows()
    {
        // a reversed AE: the violations arrive in the order of the real rows 3, 2, 1, 0, and the
        // finding's slab sorts them — the partner rows must be sorted along
        IDataTable reversed = reversed(ae());
        Rule rule = mergeRule("not empty(DM.ARM)");
        RuleExecutionResult result = run(rule, reversed);
        assertEquals(List.of(3L, 2L, 1L, 0L),
                result.getViolations().stream().map(Violation::getRow).toList(),
                "the fixture's violations are not in row order");

        List<ValidationFinding> findings = findings(report(rule, result));
        assertEquals(1, findings.size());
        ValidationFinding finding = findings.get(0);
        assertEquals(result.getMerge(), finding.getMerge());
        assertNotNull(finding.getMerge());
        assertEquals(List.of("0->0", "1->2", "2->1", "3->2"), occurrences(finding));
    }


    @Test
    @DisplayName("FMV-D5: a dataset verdict's finding carries the merge, a record finding beside it the rows")
    void aDatasetFindingCarriesTheMergeWithoutPartnerRows()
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

        List<ValidationFinding> findings = findings(report(rule, result));
        assertEquals(2, findings.size(), "one finding per level: " + findings);
        ValidationFinding verdict = findings.get(0);
        assertEquals(Severity.ERROR, verdict.getSeverity());
        assertEquals(FindingScope.DATASET, verdict.getScope());
        assertNotNull(verdict.getMerge(), "the rule ran on the merged view");
        assertNull(verdict.getPartnerRows(), "a dataset verdict names no partner record");
        ValidationFinding records = findings.get(1);
        assertEquals(Severity.WARNING, records.getSeverity());
        assertEquals(verdict.getMerge(), records.getMerge());
        assertEquals(List.of("1->2", "3->2"), occurrences(records));
    }


    @Test
    @DisplayName("a per-(variable, row) rule on a merge gives each variable's finding its own partner rows")
    void eachVariablesFindingKeepsItsOwnPartnerRows()
    {
        // value() walks the columns: AETERM fires on row 1 (RASH), AESEV on rows 0 and 3 (RASH
        // again, as a severity) — two findings, grouped by the variable
        IDataTable aeSev = RealTables.of("AE").str("USUBJID", "03", "01", "02", "01")
                .str("AETERM", "COUGH", "RASH", "FEVER", "NAUSEA")
                .str("AESEV", "RASH", "MILD", "MILD", "RASH").build();
        Rule rule = load("X-VALUE", "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"]}],"
                + "\"Check\":{\"expression\":\"value() == \\\"RASH\\\" and not empty(DM.ARM)\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"variable_name\","
                + "\"variable_value\",\"DM.ARM\"]}");
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, aeSev,
                RealTables.inventoryOf(aeSev, dm()));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), String.valueOf(result));

        Map<String, List<String>> byVariable = new LinkedHashMap<>();
        for (ValidationFinding finding : findings(report(rule, result)))
        {
            byVariable.put(String.join(",", finding.getLocation().getVariableNames()),
                    occurrences(finding));
        }
        assertEquals(Map.of("AETERM", List.of("1->2"), "AESEV", List.of("0->0", "3->2")),
                byVariable);
    }

    // ------------------------------------------------------------------ the v2 document


    private static Map<String, Object> document(ValidationReport aReport)
    {
        return new ReportAssembler().report(aReport).sections().toCombinedExportDocument();
    }


    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> documentFindings(Map<String, Object> aDocument)
    {
        return (List<Map<String, Object>>) aDocument.get("Findings");
    }


    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rowsOf(Map<String, Object> aFinding)
    {
        return (List<Map<String, Object>>) aFinding.get("rows");
    }


    @Test
    @DisplayName("FMV-T8: a report without a merge finding stays 2.0 and carries neither field")
    void aReportWithoutAMergeFindingStaysVersion20()
    {
        Rule rule = plainRule();
        Map<String, Object> document = document(report(rule, run(rule, ae())));
        assertEquals("2.0", document.get("Report_Version"),
                "every released reader reads a report without a merge finding (FMV-R11)");
        Map<String, Object> finding = documentFindings(document).get(0);
        assertEquals(
                List.of("core_id", "message", "executability", "dataset", "domain", "location",
                        "variables", "rows"),
                List.copyOf(finding.keySet()), "the finding object of a non-merge rule is today's");
        assertEquals(List.of("row", "USUBJID", "SEQ", "values"),
                List.copyOf(rowsOf(finding).get(0).keySet()), "and so is its row object");
    }


    @Test
    @DisplayName("FMV-T8: a merge finding makes the report 2.1 and leaves every other finding object as it was")
    void aMergeFindingMakesTheReportVersion21()
    {
        Rule plain = plainRule();
        Rule merge = mergeRule("not empty(DM.ARM)");
        RuleExecutionResult plainResult = run(plain, ae());
        RuleExecutionResult mergeResult = run(merge, ae());
        Map<String, Object> alone = document(report(plain, plainResult));
        Map<String, Object> both = document(
                new ValidationReportBuilder().add("AE", "ae.xpt", plain, plainResult)
                        .add("AE", "ae.xpt", merge, mergeResult).build());

        assertEquals("2.1", both.get("Report_Version"));
        Map<String, Object> merged = documentFindings(both).get(0);
        assertEquals("X-MERGE", merged.get("core_id"));
        assertEquals(documentFindings(alone).get(0), documentFindings(both).get(1),
                "the non-merge finding's object does not move beside a merge finding");

        // merge: the descriptor's own JSON form, as a plain tree
        FindingMerge descriptor = mergeResult.getMerge();
        assertNotNull(descriptor);
        assertEquals(JSON.convertValue(descriptor, LinkedHashMap.class), merged.get("merge"));
        assertEquals(descriptor, JSON.convertValue(merged.get("merge"), FindingMerge.class),
                "and it reads back into the same descriptor");
        // partners: positional with the merge's parts, 1-based
        List<Object> partners = new ArrayList<>();
        for (Map<String, Object> row : rowsOf(merged))
        {
            assertEquals(List.of("row", "USUBJID", "SEQ", "values", "partners"),
                    List.copyOf(row.keySet()));
            partners.add(row.get("row") + "->" + row.get("partners"));
        }
        assertEquals(List.of("1->[1]", "2->[3]", "3->[2]", "4->[3]"), partners);
    }


    @Test
    @DisplayName("a record without a partner prints an empty string, a dataset verdict no partners at all")
    void anUnmatchedRecordPrintsAnEmptyPartner()
    {
        Rule rule = load("X-LEFT",
                "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"],"
                        + "\"Join_Type\":\"left\"}],"
                        + "\"Check\":{\"expression\":\"not DM._matched_\"},\"Outcome\":{"
                        + "\"Message\":\"m\",\"Output_Variables\":[\"AETERM\",\"DM.ARM\"]}");
        IDataTable lonely = RealTables.of("AE").str("USUBJID", "09").str("AETERM", "RASH").build();
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, lonely,
                RealTables.inventoryOf(lonely, dm()));
        Map<String, Object> finding = documentFindings(document(report(rule, result))).get(0);
        assertEquals(List.of(""), rowsOf(finding).get(0).get("partners"));

        Rule dataset = mergeRule("not empty(DM.ARM)");
        dataset.setSensitivity(net.cumba.corej.core.model.Sensitivity.DATASET);
        Map<String, Object> verdict = documentFindings(
                document(report(dataset, run(dataset, ae())))).get(0);
        assertTrue(verdict.containsKey("merge"), "the verdict names the merge it ran on");
        for (Map<String, Object> row : rowsOf(verdict))
        {
            assertFalse(row.containsKey("partners"), "but no partner record: " + row);
        }
    }


    /** AE reading the subject's DM arm through a keyed read_value (a function partner). */
    private static Rule functionRule()
    {
        return load("X-FUNCTION",
                "\"Bindings\":[{\"name\":\"$arm\",\"expression\":"
                        + "\"read_value(ARM, domain=DM, group=[USUBJID], mode=\\\"FIRST\\\")\"}],"
                        + "\"Check\":{\"expression\":\"not empty($arm)\"},\"Outcome\":{"
                        + "\"Message\":\"f\",\"Output_Variables\":[\"AETERM\",\"$arm\"]}");
    }


    @Test
    @DisplayName("T9 (FP-D8): a function partner's finding makes the report 2.2, the other findings "
            + "stay as they were")
    void aFunctionPartFindingMakesTheReportVersion22()
    {
        Rule plain = plainRule();
        Rule merge = mergeRule("not empty(DM.ARM)");
        Rule function = functionRule();
        RuleExecutionResult plainResult = run(plain, ae());
        RuleExecutionResult mergeResult = run(merge, ae());
        RuleExecutionResult functionResult = run(function, ae());
        Map<String, Object> without = document(
                new ValidationReportBuilder().add("AE", "ae.xpt", plain, plainResult)
                        .add("AE", "ae.xpt", merge, mergeResult).build());
        Map<String, Object> with = document(new ValidationReportBuilder()
                .add("AE", "ae.xpt", plain, plainResult).add("AE", "ae.xpt", merge, mergeResult)
                .add("AE", "ae.xpt", function, functionResult).build());

        assertEquals("2.1", without.get("Report_Version"), "no function part: 2.1 as before");
        assertEquals("2.2", with.get("Report_Version"));
        List<Map<String, Object>> others = new ArrayList<>(documentFindings(with));
        Map<String, Object> finding = others.stream()
                .filter(f -> "X-FUNCTION".equals(f.get("core_id"))).findFirst().orElseThrow();
        others.remove(finding);
        assertEquals(documentFindings(without), others,
                "the other findings' objects do not move beside a function partner's");
        FindingMerge descriptor = functionResult.getMerge();
        assertNotNull(descriptor);
        assertTrue(descriptor.hasFunctionPart());
        assertEquals(JSON.convertValue(descriptor, LinkedHashMap.class), finding.get("merge"));
        assertEquals(descriptor, JSON.convertValue(finding.get("merge"), FindingMerge.class),
                "every function field reads back");
        @SuppressWarnings("unchecked")
        Map<String, Object> part = ((List<List<Map<String, Object>>>) ((Map<String, Object>) finding
                .get("merge")).get("stages")).get(0).get(0);
        assertEquals("read_value", part.get("function"));
        assertEquals("RECORD", part.get("selects"));
        assertEquals("ARM", part.get("target"));
        assertEquals(List.of("$arm"), part.get("via"));
        assertFalse(part.containsKey("filtered"), "filtered is written only when true");
        List<Object> partners = new ArrayList<>();
        for (Map<String, Object> row : rowsOf(finding))
        {
            partners.add(row.get("row") + "->" + row.get("partners"));
        }
        assertEquals(List.of("1->[1]", "2->[3]", "3->[2]", "4->[3]"), partners,
                "each AE record's subject's DM record, 1-based");
    }


    @Test
    @DisplayName("T9: a 2.2 report read back from its export stays 2.2")
    void theVersion22SurvivesTheExportRoundTrip()
    {
        Rule function = functionRule();
        Map<String, Object> document = document(report(function, run(function, ae())));
        assertEquals("2.2", document.get("Report_Version"));
        Map<String, Object> again = ReportSections.fromExportDocument(document)
                .toCombinedExportDocument();
        assertEquals(document, again);
    }


    @Test
    @DisplayName("the version follows the document: a 2.1 report read back from its export stays 2.1")
    void theVersionSurvivesTheExportRoundTrip()
    {
        Rule merge = mergeRule("not empty(DM.ARM)");
        Map<String, Object> document = document(report(merge, run(merge, ae())));
        Map<String, Object> again = ReportSections.fromExportDocument(document)
                .toCombinedExportDocument();
        assertEquals(document, again);
        assertEquals("2.1", again.get("Report_Version"));

        Rule plain = plainRule();
        Map<String, Object> plainDocument = document(report(plain, run(plain, ae())));
        assertEquals("2.0", ReportSections.fromExportDocument(plainDocument)
                .toCombinedExportDocument().get("Report_Version"));
    }

    // ------------------------------------------------------------------
    // EG-CG-W5R-1 / RV-RELREC MED-2: SENDIG 3.0 merges
    // ------------------------------------------------------------------


    /** PP reading its related PC specimen through RELREC. */
    private static Rule relrecRule()
    {
        return load("X-RELREC", "\"Requirements\":{\"Variables\":{\"All\":[\"PPSPEC\"]}},"
                + "\"Match_Datasets\":[{\"Name\":\"RELREC\"}],"
                + "\"Check\":{\"expression\":\"PC._matched_ and PPSPEC != PC.PCSPEC\"},"
                + "\"Outcome\":{\"Message\":\"r\",\"Output_Variables\":[\"PPSPEC\",\"PC.PCSPEC\"]}");
    }


    /** One animal: its PP record (SERUM) related to its PC record (URINE): one finding. */
    private static ValidationReport relrecReport(MergeStandard aStandard)
    {
        IDataTable pp = RealTables.of("PP").str("STUDYID", "S1").str("USUBJID", "A1")
                .str("POOLID", "").lng("PPSEQ", 1L).str("PPSPEC", "SERUM").build();
        IDataTable pc = RealTables.of("PC").str("STUDYID", "S1").str("USUBJID", "A1")
                .str("POOLID", "").lng("PCSEQ", 1L).str("PCSPEC", "URINE").build();
        IDataTable rr = RealTables.of("RELREC").str("STUDYID", "S1", "S1")
                .str("RDOMAIN", "PP", "PC").str("USUBJID", "A1", "A1").str("POOLID", "", "")
                .str("IDVAR", "PPSEQ", "PCSEQ").str("IDVARVAL", "1", "1").str("RELID", "1", "1")
                .build();
        Rule rule = relrecRule();
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, pp,
                RealTables.inventoryOf(pp, pc, rr), "PP", null, new JoinCache(null, aStandard));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), String.valueOf(result));
        return new ValidationReportBuilder().add("PP", "pp.xpt", rule, result).build();
    }


    @Test
    @DisplayName("RV-RELREC MED-2 (a): a RELREC merge read under SENDIG 3.0 makes the report 2.3;"
            + " under SENDIG 3.1.1 it stays 2.1")
    void aSendig30RelrecMergeMakesTheReportVersion23()
    {
        Map<String, Object> v30 = document(relrecReport(MergeStandard.SEND_3_0));
        assertEquals("2.3", v30.get("Report_Version"));
        assertEquals("SEND_3_0",
                ((Map<?, ?>) documentFindings(v30).get(0).get("merge")).get("standard"));
        Map<String, Object> v311 = document(relrecReport(MergeStandard.SEND));
        assertEquals("2.1", v311.get("Report_Version"));
        assertEquals("SEND",
                ((Map<?, ?>) documentFindings(v311).get(0).get("merge")).get("standard"));
        assertEquals(v30, ReportSections.fromExportDocument(v30).toCombinedExportDocument(),
                "a 2.3 report read back from its export stays 2.3");
    }


    @Test
    @DisplayName("RV-RELREC MED-2 (b): a SENDIG 3.0 run's merge without a RELREC part records SEND,"
            + " so its report stays 2.1")
    void aSendig30MergeWithoutRelrecRecordsSend()
    {
        Rule merge = mergeRule("not empty(DM.ARM)");
        RuleExecutionResult result = RuleRunnerCalls.execute(merge, ae(),
                RealTables.inventoryOf(ae(), dm()), null, null,
                new JoinCache(null, MergeStandard.SEND_3_0));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), String.valueOf(result));
        FindingMerge recorded = result.getMerge();
        assertNotNull(recorded);
        assertEquals(MergeStandard.SEND, recorded.getStandard());
        assertEquals("2.1", document(report(merge, result)).get("Report_Version"));
    }
}
