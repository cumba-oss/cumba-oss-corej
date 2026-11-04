package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import net.cumba.corej.core.exec.FindingKeyMode;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.DomainScope;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.Scope;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.corej.core.run.DatasetExecutionSummary;
import net.cumba.corej.core.run.StudyValidationResult;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.report.ValidationReportMember;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * The engine half of {@code PLAN-feature-finding-review-status} (P1): the three facts a finding
 * review needs from a coreJ run, driven through a real {@link LibraryValidator} run (no mocks).
 *
 * <ul>
 * <li><b>RV-6 / RD-27</b> — the run's own record-key mode
 * ({@link LibraryValidator.Builder#findingKeyMode}, fed by
 * {@code StudyValidationParams.findingKeyMode}) beats the JVM-global {@code corej.findingKeys}
 * property in both directions, and {@code null} still follows the property.</li>
 * <li><b>RV-7</b> — {@code Rules_Report.version} is the rule's {@code Core.Version} in v2
 * <em>and</em> v1 ({@code "1"} when undeclared, {@code ""} on an orphan row).</li>
 * <li><b>RV-15 / RD-6</b> — the v2-only {@code executed_datasets} / {@code capped_datasets}: per
 * rule the data sets it ran on and the ones its findings cap cut; stripped from v1; omitted (not
 * {@code []}) without execution summaries and on an orphan row; in the findings'
 * {@code location.dataset} form.</li>
 * <li><b>RD-29</b> — equal key values of different findings rows share one instance.</li>
 * </ul>
 */
class ReviewRunFactsTest
{

    private static final String ALL = "RV-ALL";

    private static final String AE_ONLY = "RV-AE";

    private static final String QVAL = "RV-QVAL";

    private static final String EXECUTED = "executed_datasets";

    private static final String CAPPED = "capped_datasets";

    private static final String RULES_REPORT = "Rules_Report";

    // ------------------------------------------------------------------
    // Fixture
    // ------------------------------------------------------------------

    private static net.cumba.corej.core.model.CheckConditionExpression expr(String source)
    {
        return new net.cumba.corej.core.model.CheckConditionExpression(
                net.cumba.corej.core.expr.CheckExpressionParser.parse(source), source);
    }


    private static MetadataProvider provider()
    {
        IMetadataLibrary lib = TestMetadataFixtures.lib("study")
                .meta(net.cumba.corej.core.metadata.MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(net.cumba.corej.core.metadata.MetadataKeys.STANDARD_VERSION, "3-4")
                .table(TestMetadataFixtures.table("DM").label("Demographics")
                        .className("Special-Purpose").structure("One record per subject")
                        .column(TestMetadataFixtures.column("USUBJID", 0, DataValueType.STRING)
                                .label("Unique Subject Identifier").core("Req").role("Identifier")
                                .build())
                        .build())
                .build();
        return new MetadataLibraryProvider(lib);
    }


    /** Two subjects: the {@link #ALL} rule fires twice here, so a cap of 1 cuts it. */
    private static IDataTable dm()
    {
        return MockTable.of().name("DM").col("STUDYID", "S", "S")
                .col("USUBJID", "SUBJ-001", "SUBJ-002").build();
    }


    /** One subject: the {@link #ALL} rule fires once, which a cap of 1 does not cut. */
    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("STUDYID", "S").col("USUBJID", "SUBJ-001").build();
    }


    /**
     * SUPPAE with no sequence variable, so the STRUCTURAL tier keys its rows under {@code DEFINE} /
     * {@code FULL}. Both QVALs are empty, so {@link #QVAL} fires on both rows. Every key cell is a
     * <b>distinct</b> {@code String} instance (never a shared literal), so the RD-29 test measures
     * the report builder's pooling, not the fixture's.
     */
    private static IDataTable suppae()
    {
        return MockTable.of().name("SUPPAE").col("STUDYID", "S", "S")
                .col("RDOMAIN", fresh("AE"), fresh("AE")).col("USUBJID", "SUBJ-001", "SUBJ-002")
                .col("IDVAR", fresh("AESEQ"), fresh("AESEQ"))
                .col("IDVARVAL", fresh("3"), fresh("7"))
                .col("QNAM", fresh("AESOSP"), fresh("AESOSP")).col("QVAL", "", "").build();
    }


    /** A new {@code String} instance equal to {@code aText} — never the shared literal. */
    private static String fresh(String aText)
    {
        return String.valueOf(aText.toCharArray());
    }


    private static Rule rule(String coreId, String check, List<String> outputVars,
            List<String> includeDomains, String version)
    {
        Rule rule = new Rule();
        rule.setId("uuid-" + coreId);
        RuleCore core = new RuleCore();
        core.setId(coreId);
        core.setVersion(version);
        rule.setCore(core);
        rule.setSensitivity(Sensitivity.RECORD);
        rule.setCheck(expr(check));
        Outcome outcome = new Outcome();
        outcome.setMessage(coreId + " fired");
        outcome.setOutputVariables(outputVars);
        rule.setOutcome(outcome);
        if (!includeDomains.isEmpty())
        {
            Scope scope = new Scope();
            DomainScope domains = new DomainScope();
            domains.setInclude(includeDomains);
            scope.setDomains(domains);
            rule.setScope(scope);
        }
        return rule;
    }


    /** The three fixture rules: every data set, AE only (at version 2), SUPPAE's empty QVAL. */
    private static List<Rule> rules()
    {
        return List.of(rule(ALL, "not empty(USUBJID)", List.of("USUBJID"), List.of(), "1"),
                rule(AE_ONLY, "not empty(USUBJID)", List.of("USUBJID"), List.of("AE"), "2"),
                rule(QVAL, "empty(QVAL)", List.of("QVAL"), List.of("SUPPAE"), null));
    }

    /** One finished run of the fixture: its report, rules and execution summaries. */
    private record Run(ValidationReport report, List<Rule> rules,
            List<DatasetExecutionSummary> summaries)
    {

        List<Map<String, Object>> v2Rows()
        {
            return rows(new ReportAssembler().report(report).rules(rules)
                    .executionSummaries(summaries).sections().toCombinedExportDocument());
        }


        Map<String, Object> v2Row(String coreId)
        {
            return rowOf(v2Rows(), coreId);
        }


        List<ValidationFinding> findings(String coreId)
        {
            List<ValidationFinding> out = new ArrayList<>();
            for (ValidationReportMember m : report.getMembers())
            {
                for (ValidationFinding f : m.getFindings())
                {
                    if (coreId.equals(f.getRuleId()))
                    {
                        out.add(f);
                    }
                }
            }
            return out;
        }
    }

    private static Run run(Integer maxErrorsPerRule, FindingKeyMode runMode)
    {
        return run(rules(), maxErrorsPerRule, runMode);
    }


    private static Run run(List<Rule> rules, Integer maxErrorsPerRule, FindingKeyMode runMode)
    {
        LibraryValidator validator = LibraryValidator.builder().provider(provider()).rules(rules)
                .maxErrorsPerRule(maxErrorsPerRule).findingKeyMode(runMode)
                .targetDataset("DM", "dm.xpt", dm()).targetDataset("AE", "ae.xpt", ae())
                .targetDataset("SUPPAE", "suppae.xpt", suppae()).build();
        ValidationReport report = validator.validate();
        return new Run(report, rules, validator.getExecutionSummaries());
    }


    /**
     * Runs {@code aBody} with {@code corej.findingKeys} set to {@code aProperty}, then restores it.
     */
    private static <T> T withProperty(String aProperty, Supplier<T> aBody)
    {
        String previous = System.getProperty("corej.findingKeys");
        try
        {
            if (aProperty == null)
            {
                System.clearProperty("corej.findingKeys");
            }
            else
            {
                System.setProperty("corej.findingKeys", aProperty);
            }
            return aBody.get();
        }
        finally
        {
            if (previous != null)
            {
                System.setProperty("corej.findingKeys", previous);
            }
            else
            {
                System.clearProperty("corej.findingKeys");
            }
        }
    }


    private static List<Map<String, Object>> rows(Map<String, Object> document)
    {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) document.get(RULES_REPORT);
        return rows;
    }


    private static Map<String, Object> rowOf(List<Map<String, Object>> rows, String coreId)
    {
        for (Map<String, Object> row : rows)
        {
            if (coreId.equals(row.get("core_id")))
            {
                return row;
            }
        }
        throw new AssertionError("no Rules_Report row for " + coreId + " in " + rows);
    }


    private static List<String> keyNames(Run aRun)
    {
        List<ValidationFinding> findings = aRun.findings(QVAL);
        assertFalse(findings.isEmpty(),
                "the QVAL rule must fire on SUPPAE, or this measures nothing");
        return findings.get(0).getLocation().getKeyVariableNames();
    }

    // ------------------------------------------------------------------
    // RV-6 / RD-27: the per-run key mode
    // ------------------------------------------------------------------


    @Test
    void aRunNamingDefineKeysItsFindingsWhileThePropertySaysOff()
    {
        Run keyed = withProperty("off", () -> run(null, FindingKeyMode.DEFINE));
        assertEquals(List.of("RDOMAIN", "IDVAR", "IDVARVAL", "QNAM"), keyNames(keyed));
        assertEquals("STRUCTURAL", keyed.findings(QVAL).get(0).getLocation().getKeySource());
    }


    @Test
    void aRunNamingOffKeysNothingWhileThePropertySaysDefine()
    {
        Run plain = withProperty("define", () -> run(null, FindingKeyMode.OFF));
        assertEquals(List.of(), keyNames(plain));
    }


    @Test
    void aRunNamingNoModeStillFollowsTheProperty()
    {
        // the control of the two above: without a run mode the JVM-global knob is unchanged
        assertEquals(List.of("RDOMAIN", "IDVAR", "IDVARVAL", "QNAM"),
                keyNames(withProperty("define", () -> run(null, null))));
        assertEquals(List.of(), keyNames(withProperty("off", () -> run(null, null))));
    }

    // ------------------------------------------------------------------
    // RD-29: the key slab shares one instance per distinct value
    // ------------------------------------------------------------------


    @Test
    void equalKeyValuesOfDifferentRowsAreOneInstance()
    {
        Run keyed = withProperty("off", () -> run(null, FindingKeyMode.DEFINE));
        ValidationFinding finding = keyed.findings(QVAL).get(0);
        @org.jspecify.annotations.Nullable
        String[] cells = finding.getKeyRows().flatValues();
        int width = finding.getLocation().getKeyVariableNames().size();
        assertEquals(2 * width, cells.length, "both SUPPAE rows fire under one finding");
        // RDOMAIN (column 0) and QNAM (column 3) repeat across the two rows; the fixture's cells
        // are distinct instances, so only pooling makes them one
        assertSame(cells[0], cells[width], "RDOMAIN \"AE\" of row 1 and row 2");
        assertSame(cells[3], cells[width + 3], "QNAM \"AESOSP\" of row 1 and row 2");
        assertSame(finding.getLocation().getKeyVariableNames().get(0),
                net.cumba.datatable.help.CDT.intern(fresh("RDOMAIN")),
                "the key-variable name is the pool's instance");
    }

    // ------------------------------------------------------------------
    // RV-15 / RD-6: executed_datasets / capped_datasets
    // ------------------------------------------------------------------


    @Test
    void eachRuleStatesTheDataSetsItRanOnAndTheOnesItsCapCut()
    {
        Run capped = run(1, null);

        Map<String, Object> all = capped.v2Row(ALL);
        assertEquals(List.of("AE", "DM", "SUPPAE"), all.get(EXECUTED), () -> "row " + all);
        // DM and SUPPAE fire twice under a cap of 1; AE fires once, which the cap does not cut
        assertEquals(List.of("DM", "SUPPAE"), all.get(CAPPED), () -> "row " + all);

        Map<String, Object> aeOnly = capped.v2Row(AE_ONLY);
        assertEquals(List.of("AE"), aeOnly.get(EXECUTED), "out of scope on DM and SUPPAE");
        assertEquals(List.of(), aeOnly.get(CAPPED));
    }


    @Test
    void withoutACapNothingIsCapped()
    {
        Map<String, Object> all = run(null, null).v2Row(ALL);
        assertEquals(List.of("AE", "DM", "SUPPAE"), all.get(EXECUTED));
        assertEquals(List.of(), all.get(CAPPED));
    }


    @Test
    void theDataSetNamesAreTheFindingsLocationForm()
    {
        // RD-6 compares a vanished finding's location.dataset with executed_datasets, so the two
        // must be one spelling for every finding of the run
        Run r = run(null, null);
        for (String coreId : List.of(ALL, AE_ONLY, QVAL))
        {
            @SuppressWarnings("unchecked")
            List<String> executed = (List<String>) r.v2Row(coreId).get(EXECUTED);
            List<ValidationFinding> findings = r.findings(coreId);
            assertFalse(findings.isEmpty(), coreId + " must fire, or this measures nothing");
            for (ValidationFinding f : findings)
            {
                assertTrue(executed.contains(f.getLocation().getDataset()),
                        () -> coreId + ": " + f.getLocation().getDataset() + " not in " + executed);
            }
        }
    }


    @Test
    void aRuleTheRunDidNotSelectHasNoRowAndASelectedRuleThatNeverRanStatesNoDataSet()
    {
        // Use Rules / Exclude Rules drop a rule before the run: it reaches neither the validator
        // nor the assembler, so Rules_Report has no row for it (RD-6 case 1). A rule the assembler
        // is given but the run never executed states [] — executed nowhere, not unknown.
        List<Rule> selected = rules().stream().filter(x -> !QVAL.equals(x.effectiveId())).toList();
        Run r = run(selected, null, null);
        assertTrue(r.v2Rows().stream().noneMatch(row -> QVAL.equals(row.get("core_id"))),
                "an unselected rule has no Rules_Report row");
        Rule neverRan = rule("RV-NEVER", "not empty(USUBJID)", List.of("USUBJID"), List.of(), "1");
        List<Rule> withNeverRan = new ArrayList<>(r.rules());
        withNeverRan.add(neverRan);
        List<Map<String, Object>> v2 = rows(
                new ReportAssembler().report(r.report()).rules(withNeverRan)
                        .executionSummaries(r.summaries()).sections().toCombinedExportDocument());
        assertEquals(List.of(), rowOf(v2, "RV-NEVER").get(EXECUTED));
        assertEquals(List.of(), rowOf(v2, "RV-NEVER").get(CAPPED));
    }


    @Test
    void withoutExecutionSummariesBothKeysAreOmittedNotEmpty()
    {
        // the .cdt harness path (ScenarioReports) supplies no summaries: unknown, never []
        Run r = run(1, null);
        Map<String, Object> row = rowOf(rows(new ReportAssembler().report(r.report())
                .rules(r.rules()).sections().toCombinedExportDocument()), ALL);
        assertFalse(row.containsKey(EXECUTED), () -> "row " + row);
        assertFalse(row.containsKey(CAPPED), () -> "row " + row);
    }


    @Test
    void anOrphanRowOmitsBothKeysAndHasAnEmptyVersion()
    {
        // the report names a rule the assembler was not given (an orphan finding)
        Run r = run(null, null);
        List<Rule> withoutAll = r.rules().stream().filter(x -> !ALL.equals(x.effectiveId()))
                .toList();
        Map<String, Object> orphan = rowOf(
                rows(new ReportAssembler().report(r.report()).rules(withoutAll)
                        .executionSummaries(r.summaries()).sections().toCombinedExportDocument()),
                ALL);
        assertFalse(orphan.containsKey(EXECUTED), () -> "row " + orphan);
        assertFalse(orphan.containsKey(CAPPED), () -> "row " + orphan);
        assertEquals("", orphan.get("version"));
    }


    @Test
    void theRecheckKeysAreV2OnlyAlsoAfterARoundTrip()
    {
        Run r = run(1, null);
        ReportSections sections = new ReportAssembler().report(r.report()).rules(r.rules())
                .executionSummaries(r.summaries()).sections();
        Map<String, Object> v2 = sections.toCombinedExportDocument();
        assertTrue(rowOf(rows(v2), ALL).containsKey(EXECUTED), "the v2 document carries them");
        for (Map<String, Object> v1 : List.of(sections.toExportDocument(),
                ReportSections.fromExportDocument(v2).toExportDocument()))
        {
            for (Map<String, Object> row : rows(v1))
            {
                assertFalse(row.containsKey(EXECUTED), () -> "v1 is frozen: " + row);
                assertFalse(row.containsKey(CAPPED), () -> "v1 is frozen: " + row);
            }
        }
    }


    @Test
    void aStudyValidationResultWiresItsExecutionSummaries()
    {
        // confirmation look M-A: the result's own assembler must be given the summaries
        Run r = run(1, null);
        StudyValidationResult result = new StudyValidationResult(r.report(),
                ReportAssembler.Conformance.builder().build(), List.of(), r.rules(), 0, 0.0,
                r.summaries(), Map.of(), Set.of());
        Map<String, Object> row = rowOf(result.rulesReport(), ALL);
        assertEquals(List.of("AE", "DM", "SUPPAE"), row.get(EXECUTED));
        assertEquals(List.of("DM", "SUPPAE"), row.get(CAPPED));
    }

    // ------------------------------------------------------------------
    // RV-7: the rule version
    // ------------------------------------------------------------------


    @Test
    void theRuleVersionIsReportedInV2AndV1()
    {
        Run r = run(null, null);
        ReportSections sections = new ReportAssembler().report(r.report()).rules(r.rules())
                .executionSummaries(r.summaries()).sections();
        for (Map<String, Object> doc : List.of(sections.toCombinedExportDocument(),
                sections.toExportDocument()))
        {
            List<Map<String, Object>> rows = rows(doc);
            assertEquals("2", rowOf(rows, AE_ONLY).get("version"), "Core.Version 2");
            assertEquals("1", rowOf(rows, ALL).get("version"), "Core.Version 1");
            assertEquals("1", rowOf(rows, QVAL).get("version"), "no Core.Version: the default");
        }
    }

}
