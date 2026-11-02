package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.AbsentDatasetSkip;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-feature-engine-language} EL7-ADS (owner G7.1: <i>"agreed, add it"</i>) — a
 * CONDITIONAL presence rule ({@code not ds_exists("D") and <dataset-level condition>}, the
 * {@code CDISC-CG0407} shape) serves as the reporter of D's absence for the absent-dataset skip
 * (Fix #222) <b>on a run where its condition holds</b>: it fires, the absence is reported once by
 * it, and D's dependants are SKIPPED rather than flooding. Where the condition does not hold it
 * reports nothing, so the dependants are not skipped — they run and judge the absence themselves;
 * never a skip without a finding. Before EL7-ADS only a bare, unconditional
 * {@code not ds_exists("D")} rule counted (the CG9668 shape), so the interventional run below
 * flooded.
 */
class ConditionalPresenceReporterTest
{

    /** {@code CDISC-CG0407}'s shape: DM absent, reported only on an interventional study. */
    private static Rule conditionalReporter() throws Exception
    {
        return one(
                """
                        {"rules": {"REP-1": {
                          "Core": { "Id": "REP-1", "Status": "Published" },
                          "Sensitivity": "Study",
                          "Description": "DM must be present in an interventional study",
                          "Bindings": [ { "name": "$interventional",
                            "expression": "record_count(domain=\\"TS\\", filter=(TSPARMCD == \\"STYPE\\" and TSVAL == \\"INTERVENTIONAL\\"))" } ],
                          "Check": { "expression": "not ds_exists(\\"DM\\") and $interventional >= 1" },
                          "Outcome": { "Message": "DM is not present in an interventional study." }
                        }}}
                        """,
                "REP-1");
    }


    /**
     * The flooding dependant of {@code AbsentDatasetSkipReportTest}: one finding per row on an
     * absent DM.
     */
    private static Rule dmDependentRule() throws Exception
    {
        return one("""
                {"rules": {"DEP-1": {
                  "Core": { "Id": "DEP-1", "Status": "Published" },
                  "Sensitivity": "Record",
                  "Scope": { "Domains": { "Include": ["AE"] } },
                  "Description": "AGE must match DM.AGE",
                  "Check": { "expression": "not empty(AGE) and AGE != DM.AGE" },
                  "Outcome": { "Message": "AGE does not match DM.AGE",
                               "Output_Variables": ["AGE"] }
                }}}
                """, "DEP-1");
    }


    private static Rule one(String json, String id) throws Exception
    {
        return RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(json)).getRules()
                .get(id);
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


    private static ValidationReport validate(List<Rule> rules, String studyType) throws Exception
    {
        IDataTable ae = MockTable.of().name("AE").col("STUDYID", "S1", "S1").col("AGE", "31", "32")
                .build();
        IDataTable ts = MockTable.of().name("TS").col("STUDYID", "S1").col("TSPARMCD", "STYPE")
                .col("TSVAL", studyType).build();
        return LibraryValidator.builder().provider(provider()).rules(rules)
                .targetDataset("AE", "ae.json", ae).targetDataset("TS", "ts.json", ts).build()
                .validate();
    }


    private static List<String> findings(ValidationReport report)
    {
        List<String> ids = new ArrayList<>();
        report.getMembers()
                .forEach(m -> m.getFindings().stream()
                        .filter(f -> "DEP-1".equals(f.getRuleId()) || "REP-1".equals(f.getRuleId()))
                        .forEach(f -> ids.add(f.getRuleId() + "#" + f.getRowCount())));
        return ids;
    }


    private static List<Map<String, Object>> skipped(ValidationReport report, List<Rule> rules,
            String id)
    {
        Map<String, Object> export = new ReportAssembler().report(report).rules(rules).sections()
                .toExportDocument();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) export.get("Skipped_Rules");
        // the AE rows only: the dependant is scoped to AE (its TS row is the scope skip)
        return rows == null ? List.of()
                : rows.stream().filter(r -> id.equals(r.get("core_id"))).filter(
                        r -> "AE".equals(r.get("dataset")) || "STUDY".equals(r.get("dataset")))
                        .toList();
    }


    @Test
    void whereTheConditionHoldsTheReporterFiresAndTheDependantIsSkipped() throws Exception
    {
        List<Rule> rules = List.of(conditionalReporter(), dmDependentRule());
        ValidationReport report = validate(rules, "INTERVENTIONAL");
        assertEquals(List.of("REP-1#1"), findings(report),
                "the absence reported once, by the conditional reporter — no flood");
        List<Map<String, Object>> dep = skipped(report, rules, "DEP-1");
        assertEquals(1, dep.size(), "the dependant is visibly SKIPPED");
        assertTrue(String.valueOf(dep.get(0).get("reason")).contains("DM"), dep.toString());
        assertTrue(skipped(report, rules, "REP-1").isEmpty(), "the reporter itself runs");
    }


    /**
     * The coverage decision is no execution of the run: a runtime listener sees the reporter run
     * exactly as often as without EL7-ADS (once, in the study-anchor pass) — the pre-evaluation
     * goes straight to the runner.
     */
    @Test
    void theCoverageDecisionIsInvisibleToTheRuntimeListener() throws Exception
    {
        List<Rule> rules = List.of(conditionalReporter(), dmDependentRule());
        IDataTable ae = MockTable.of().name("AE").col("STUDYID", "S1", "S1").col("AGE", "31", "32")
                .build();
        IDataTable ts = MockTable.of().name("TS").col("STUDYID", "S1").col("TSPARMCD", "STYPE")
                .col("TSVAL", "INTERVENTIONAL").build();
        List<String> executed = new ArrayList<>();
        LibraryValidator.builder().provider(provider()).rules(rules)
                .targetDataset("AE", "ae.json", ae).targetDataset("TS", "ts.json", ts)
                .runtimeListener(entry -> executed.add(String.valueOf(entry.coreId()))).build()
                .validate();
        assertEquals(1, executed.stream().filter("REP-1"::equals).count(), executed.toString());
    }


    @Test
    void whereTheConditionDoesNotHoldTheDependantRunsAndJudgesTheAbsenceItself() throws Exception
    {
        List<Rule> rules = List.of(conditionalReporter(), dmDependentRule());
        ValidationReport report = validate(rules, "OBSERVATIONAL");
        assertEquals(List.of("DEP-1#2"), findings(report),
                "no report of DM's absence on this run, so no skip: the dependant judges it");
        assertTrue(skipped(report, rules, "DEP-1").isEmpty(), "never a skip without a finding");
    }


    @Test
    void onlyAConjunctionOfOneAbsenceAndDatasetLevelConditionsIsAConditionalReporter()
        throws Exception
    {
        assertEquals("DM", AbsentDatasetSkip.conditionalPresenceDataset(conditionalReporter()));
        assertNull(AbsentDatasetSkip.conditionalPresenceDataset(dmDependentRule()));
        Rule rowLevel = one("""
                {"rules": {"R-2": { "Core": { "Id": "R-2", "Status": "Published" },
                  "Check": { "expression": "not ds_exists(\\"DM\\") and AGE == \\"31\\"" },
                  "Outcome": { "Message": "m" } }}}
                """, "R-2");
        assertNull(AbsentDatasetSkip.conditionalPresenceDataset(rowLevel),
                "a row-level condition is no report of DM's absence");
        Rule bare = one("""
                {"rules": {"R-3": { "Core": { "Id": "R-3", "Status": "Published" },
                  "Check": { "expression": "not ds_exists(\\"DM\\")" },
                  "Outcome": { "Message": "m" } }}}
                """, "R-3");
        assertNull(AbsentDatasetSkip.conditionalPresenceDataset(bare),
                "the bare shape is the unconditional reporter (barePresenceDataset)");
        assertEquals("DM", AbsentDatasetSkip.barePresenceDataset(bare));
    }
}
