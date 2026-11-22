package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.UncheckedIOException;
import java.nio.file.NoSuchFileException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * The absent-scoped-dataset record at the <b>report surface</b>, end to end through
 * {@link LibraryValidator} ({@code PLAN-feature-engine-absent-dataset-record} section 6, C5, C5b,
 * C2b, C6, C6c): one {@code Skipped_Rules} row of the existing three-key shape names the dataset a
 * rule's {@code Scope.Domains.Include} names and the study lacks, it counts in the rule's
 * {@code skipped}, and it turns a run-without-a-target's false {@code SUCCESS} into
 * {@code SKIPPED}.
 */
class AbsentScopedDatasetReportTest
{

    private static final String ID = "T-5000";

    private static final String EX_ROW_REASON = "dataset EX is not in the study;"
            + " Scope.Domains.Include [EX] names it";

    private static Rule rule(String scopeJson) throws Exception
    {
        String json = "{\"rules\":{\"" + ID + "\":{\"Core\":{\"Id\":\"" + ID
                + "\",\"Status\":\"Published\"},\"Sensitivity\":\"Record\",\"Scope\":" + scopeJson
                + ",\"Check\":{\"expression\":\"empty(USUBJID)\"},"
                + "\"Outcome\":{\"Message\":\"USUBJID is empty\"}}}}";
        return RulePackageLoader.loadFromString(json).getRules().get(ID);
    }


    private static MetadataProvider provider()
    {
        IMetadataLibrary lib = TestMetadataFixtures.lib("study")
                .meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4")
                .table(TestMetadataFixtures.table("AE").label("Adverse Events").className("Events")
                        .column(TestMetadataFixtures.column("STUDYID", 0, DataValueType.STRING)
                                .label("Study Identifier").core("Req").role("Identifier").build())
                        .build())
                .build();
        return new MetadataLibraryProvider(lib);
    }


    private static IDataTable table(String name, String domain)
    {
        return MockTable.of().name(name).col("STUDYID", "S1").col("DOMAIN", domain)
                .col("USUBJID", "S1-001").build();
    }


    private static ReportSections sections(ValidationReport report, Rule rule)
    {
        return new ReportAssembler().report(report).rules(List.of(rule)).sections();
    }


    private static List<Map<String, Object>> rowsOf(List<Map<String, Object>> rows)
    {
        return rows.stream().filter(r -> ID.equals(r.get("core_id"))).toList();
    }


    private static Map<String, Object> rulesReportRow(ReportSections s)
    {
        return s.rulesReport().stream().filter(r -> ID.equals(r.get("core_id"))).findFirst()
                .orElseThrow();
    }


    @Test
    void c5ARunWithoutExNamesEx() throws Exception
    {
        Rule r = rule("{\"Domains\":{\"Include\":[\"EX\"]}}");
        ValidationReport report = LibraryValidator.builder().provider(provider()).rules(List.of(r))
                .targetDataset("DM", "dm.json", table("DM", "DM"))
                .targetDataset("AE", "ae.json", table("AE", "AE")).sequential(true).build()
                .validate();
        ReportSections s = sections(report, r);

        List<Map<String, Object>> rows = rowsOf(s.skippedRules());
        assertEquals(3, rows.size(), () -> "two scope rows and one absent row: " + rows);
        assertEquals("domain DM not in Scope.Domains.Include [EX]", rows.get(0).get("reason"));
        assertEquals("domain AE not in Scope.Domains.Include [EX]", rows.get(1).get("reason"));
        assertEquals(Map.of("core_id", ID, "dataset", "EX", "reason", EX_ROW_REASON), rows.get(2),
                "the absent row comes after the dataset rows, in the three-key shape");

        Map<String, Object> rr = rulesReportRow(s);
        assertEquals("SKIPPED", rr.get("status"));
        assertEquals(3, rr.get(ReportSections.RULES_SKIPPED_COUNT), "the row counts as skipped");

        // v1 (frozen schema) and v2 carry the same row with exactly the three keys
        for (Map<String, Object> doc : List.of(s.toExportDocument(), s.toCombinedExportDocument()))
        {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> exported = (List<Map<String, Object>>) doc
                    .get(ReportSections.SKIPPED_RULES);
            assertNotNull(exported);
            Map<String, Object> ex = rowsOf(exported).get(2);
            assertEquals(List.of("core_id", "dataset", "reason"), List.copyOf(ex.keySet()));
            assertEquals("EX", ex.get("dataset"));
        }

        // the engine round trip reads it like any other row
        ReportSections back = ReportSections.fromExportDocument(s.toCombinedExportDocument());
        assertEquals(rows, rowsOf(back.skippedRules()));
    }


    @Test
    void c5bARunWithNoTargetReportsSkippedNotSuccess() throws Exception
    {
        // a reference dataset only: no target gives the rule a scope row, so before the record it
        // reported SUCCESS — "checked, nothing found" where nothing was checked (D-AR-6)
        Rule r = rule("{\"Domains\":{\"Include\":[\"EX\"]}}");
        ValidationReport report = LibraryValidator.builder().provider(provider()).rules(List.of(r))
                .referenceDataset("DM", table("DM", "DM")).sequential(true).build().validate();
        ReportSections s = sections(report, r);
        assertEquals(List.of(Map.of("core_id", ID, "dataset", "EX", "reason", EX_ROW_REASON)),
                rowsOf(s.skippedRules()));
        assertEquals("SKIPPED", rulesReportRow(s).get("status"));
    }


    @Test
    void c2bASplitStudyRunsTheRuleAndRecordsNothing() throws Exception
    {
        // QS split into QS1 + QS2: the rule runs on both through its scope; a row saying QS is not
        // in the study would contradict the report's own executions
        Rule r = rule("{\"Domains\":{\"Include\":[\"QS\"]}}");
        ValidationReport report = LibraryValidator.builder().provider(provider()).rules(List.of(r))
                .targetDataset("QS1", "qs1.json", table("QS1", "QS"))
                .targetDataset("QS2", "qs2.json", table("QS2", "QS")).sequential(true).build()
                .validate();
        ReportSections s = sections(report, r);
        assertEquals(List.of(), rowsOf(s.skippedRules()));
        Map<String, Object> rr = rulesReportRow(s);
        assertEquals("SUCCESS", rr.get("status"));
        assertEquals(2, rr.get(ReportSections.RULES_EXECUTED_COUNT));
    }


    @Test
    void c6AUseCaseExcludedRuleKeepsExactlyItsUseCaseRows() throws Exception
    {
        Rule r = rule("{\"Use_Case\":\"NONCLIN\",\"Domains\":{\"Include\":[\"EX\"]}}");
        ValidationReport report = LibraryValidator.builder().provider(provider()).rules(List.of(r))
                .useCase("INDH").targetDataset("DM", "dm.json", table("DM", "DM"))
                .targetDataset("AE", "ae.json", table("AE", "AE")).sequential(true).build()
                .validate();
        List<Map<String, Object>> rows = rowsOf(sections(report, r).skippedRules());
        assertEquals(2, rows.size(), () -> "one use-case row per target dataset: " + rows);
        assertTrue(rows.stream().allMatch(
                row -> String.valueOf(row.get("reason")).startsWith("use case INDH not in")),
                rows::toString);
    }


    @Test
    void c6cALoadErrorRuleKeepsItsErrorAndGetsNoRow() throws Exception
    {
        Rule r = rule("{\"Domains\":{\"Include\":[\"EX\",\"/[/\"]}}");
        assertNotNull(r.getLoadError(), "the premise: the rule did not load");
        ValidationReport report = LibraryValidator.builder().provider(provider()).rules(List.of(r))
                .targetDataset("DM", "dm.json", table("DM", "DM")).sequential(true).build()
                .validate();
        ReportSections s = sections(report, r);
        assertEquals(List.of(), rowsOf(s.skippedRules()));
        Map<String, Object> rr = rulesReportRow(s);
        assertEquals("EXECUTION_ERROR", rr.get("status"));
        assertEquals(0, rr.get(ReportSections.RULES_SKIPPED_COUNT));
    }

    // ---- RV-T2b P23 fold: a dataset that fails to load keeps its warning and the report


    private static Supplier<IDataTable> failing(RuntimeException e)
    {
        return () ->
        {
            throw e;
        };
    }


    /** The run's {@code CUMBA-DATASET-LOAD} finding messages on {@code domain}. */
    private static List<String> loadErrorsOn(ValidationReport report, String domain)
    {
        return report.getMembers().stream().filter(m -> domain.equals(m.getDomain()))
                .flatMap(m -> m.getFindings().stream())
                .filter(f -> ValidationReportBuilder.DATASET_LOAD_ERROR_RULE_ID
                        .equals(f.getRuleId()))
                .map(ValidationFinding::getMessage).toList();
    }


    /** A truncated AE beside DM, a rule {@code Include [AE]}: the report as before P23. */
    private static void assertUnreadableAeKeepsTheReport(RuntimeException loadFailure)
        throws Exception
    {
        Rule r = rule("{\"Domains\":{\"Include\":[\"AE\"]}}");
        ValidationReport report = LibraryValidator.builder().provider(provider()).rules(List.of(r))
                .targetDataset("DM", "dm.json", table("DM", "DM"))
                .targetDataset("AE", "ae.xpt", failing(loadFailure)).sequential(true).build()
                .validate();
        List<String> warnings = loadErrorsOn(report, "AE");
        assertEquals(1, warnings.size(), () -> "AE's one dataset warning: " + warnings);
        assertTrue(warnings.get(0).startsWith("Dataset 'AE' could not be opened as a table: "),
                warnings.get(0));
        // AE is listed, so it is in the study: no absence row beside its load warning
        assertEquals(
                List.of(Map.of("core_id", ID, "dataset", "DM", "reason",
                        "domain DM not in Scope.Domains.Include [AE]")),
                rowsOf(sections(report, r).skippedRules()));
    }


    @Test
    void c17AnUnreadableDatasetKeepsItsWarningAndTheReport() throws Exception
    {
        // HIGH-1: before the fold the record pass resolved AE through its supplier after the
        // per-dataset loop, outside any try — the exception lost the whole report
        assertUnreadableAeKeepsTheReport(new IllegalStateException("ae.xpt is truncated"));
    }


    @Test
    void c17bADatasetDeletedBetweenListingAndLoadKeepsTheReport() throws Exception
    {
        assertUnreadableAeKeepsTheReport(
                new UncheckedIOException(new NoSuchFileException("ae.xpt")));
    }


    @Test
    void c17cAnUnreadableReferenceKeepsTheReport() throws Exception
    {
        // a filtered run: AE is an unselected reference; references are never iterated, so before
        // P23 nothing touched it — after the fold the record does not either
        Rule r = rule("{\"Domains\":{\"Include\":[\"AE\"]}}");
        ValidationReport report = LibraryValidator.builder().provider(provider()).rules(List.of(r))
                .targetDataset("DM", "dm.json", table("DM", "DM"))
                .referenceDataset("AE", failing(new IllegalStateException("ae.xpt is truncated")))
                .sequential(true).build().validate();
        assertEquals(
                List.of(Map.of("core_id", ID, "dataset", "DM", "reason",
                        "domain DM not in Scope.Domains.Include [AE]")),
                rowsOf(sections(report, r).skippedRules()));
    }


    /** A reference supplier that counts its calls. */
    private static Supplier<IDataTable> counted(AtomicInteger calls, IDataTable table)
    {
        return () ->
        {
            calls.incrementAndGet();
            return table;
        };
    }


    @Test
    void c18AFilteredRunNeverLoadsTheUnselectedMembersAnIncludeNames() throws Exception
    {
        // MED-1: checking DM alone, LB and AE are references "loaded only if needed"; a rule naming
        // them must not load them just to learn that they exist
        AtomicInteger lb = new AtomicInteger();
        AtomicInteger ae = new AtomicInteger();
        Rule r = rule("{\"Domains\":{\"Include\":[\"LB\",\"AE\"]}}");
        ValidationReport report = LibraryValidator.builder().provider(provider()).rules(List.of(r))
                .targetDataset("DM", "dm.json", table("DM", "DM"))
                .referenceDataset("LB", counted(lb, table("LB", "LB")))
                .referenceDataset("AE", counted(ae, table("AE", "AE"))).sequential(true).build()
                .validate();
        assertEquals(
                List.of(Map.of("core_id", ID, "dataset", "DM", "reason",
                        "domain DM not in Scope.Domains.Include [LB, AE]")),
                rowsOf(sections(report, r).skippedRules()));
        assertEquals(0, lb.get(), "LB loads");
        assertEquals(0, ae.get(), "AE loads");
    }
}
