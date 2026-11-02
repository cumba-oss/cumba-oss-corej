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
        // review A L1: a domain-less record_count counts the dataset under evaluation — the old
        // walk
        // exempted every record_count as "another table"
        Rule domainLess = one("""
                {"rules": {"R-4": { "Core": { "Id": "R-4", "Status": "Published" },
                  "Check": { "expression": "not ds_exists(\\"DM\\") and record_count() > 1" },
                  "Outcome": { "Message": "m" } }}}
                """, "R-4");
        assertNull(domainLess.getLoadError(), domainLess.getLoadError());
        assertNull(AbsentDatasetSkip.conditionalPresenceDataset(domainLess),
                "a domain-less record_count reads the evaluated dataset");
        Rule bare = one("""
                {"rules": {"R-3": { "Core": { "Id": "R-3", "Status": "Published" },
                  "Check": { "expression": "not ds_exists(\\"DM\\")" },
                  "Outcome": { "Message": "m" } }}}
                """, "R-3");
        assertNull(AbsentDatasetSkip.conditionalPresenceDataset(bare),
                "the bare shape is the unconditional reporter (barePresenceDataset)");
        assertEquals("DM", AbsentDatasetSkip.barePresenceDataset(bare));
    }


    /**
     * Engine-language terminal review A MED-2 — {@code CDISC-CG0407}'s shape, live in every SDTMIG
     * package: a conditional reporter scoped to {@code TA} reports EX's absence. When TA is only a
     * REFERENCE dataset (a {@code --dataset AE} run) the main pass, over the targets, never runs
     * it, so it reports nothing and EX's dependants must run — the coverage run used to resolve TA
     * over the reference datasets too, fire, and SKIP them citing a finding that never existed.
     * With TA a target (the control) it fires there and the dependant is skipped.
     */
    @Test
    void aScopedReporterTheMainPassNeverRunsCoversNothing() throws Exception
    {
        Rule reporter = one(
                """
                        {"rules": {"REP-2": {
                          "Core": { "Id": "REP-2", "Status": "Published" },
                          "Sensitivity": "Dataset",
                          "Scope": { "Domains": { "Include": ["TA"] } },
                          "Description": "EX must be present in an interventional study with TA",
                          "Bindings": [ { "name": "$interventional",
                            "expression": "record_count(domain=\\"TS\\", filter=(TSPARMCD == \\"STYPE\\" and TSVAL == \\"INTERVENTIONAL\\"))" } ],
                          "Check": { "expression": "ds_exists(\\"TA\\") and not ds_exists(\\"EX\\") and $interventional >= 1" },
                          "Outcome": { "Message": "EX is not present in an interventional study." }
                        }}}
                        """,
                "REP-2");
        Rule dependant = one("""
                {"rules": {"DEP-2": {
                  "Core": { "Id": "DEP-2", "Status": "Published" },
                  "Sensitivity": "Record",
                  "Scope": { "Domains": { "Include": ["AE"] } },
                  "Description": "AGE must match EX.AGE",
                  "Check": { "expression": "not empty(AGE) and AGE != EX.AGE" },
                  "Outcome": { "Message": "AGE does not match EX.AGE",
                               "Output_Variables": ["AGE"] }
                }}}
                """, "DEP-2");
        assertNull(reporter.getLoadError(), reporter.getLoadError());
        assertEquals("EX", AbsentDatasetSkip.conditionalPresenceDataset(reporter),
                String.valueOf(reporter.getCheckExpr()));
        List<Rule> rules = List.of(reporter, dependant);
        IDataTable ae = MockTable.of().name("AE").col("STUDYID", "S1", "S1").col("AGE", "31", "32")
                .build();
        IDataTable ts = MockTable.of().name("TS").col("STUDYID", "S1").col("TSPARMCD", "STYPE")
                .col("TSVAL", "INTERVENTIONAL").build();
        IDataTable ta = MockTable.of().name("TA").col("STUDYID", "S1").col("ARMCD", "A").build();

        ValidationReport reference = LibraryValidator.builder().provider(provider()).rules(rules)
                .targetDataset("AE", "ae.json", ae).targetDataset("TS", "ts.json", ts)
                .referenceDataset("TA", ta).build().validate();
        assertEquals(List.of(), ids(reference, "REP-2"), "the main pass never runs REP-2");
        assertEquals(List.of("DEP-2#2"), ids(reference, "DEP-2"),
                "so nothing reported EX's absence and the dependant judges it itself");
        assertTrue(skipped(reference, rules, "DEP-2").isEmpty(), "never a skip without a finding");

        ValidationReport target = LibraryValidator.builder().provider(provider()).rules(rules)
                .targetDataset("AE", "ae.json", ae).targetDataset("TS", "ts.json", ts)
                .targetDataset("TA", "ta.json", ta).build().validate();
        assertEquals(List.of("REP-2#1"), ids(target, "REP-2"), "control: REP-2 runs on TA");
        assertEquals(List.of(), ids(target, "DEP-2"));
        assertEquals(1, skipped(target, rules, "DEP-2").size(), "and the dependant is skipped");
    }


    /**
     * Engine-language terminal review A L6: the coverage run follows the main pass's OWN reading of
     * the scope. A Study rule scoped {@code [" all "]} is anchor eligible (the classifier trims and
     * ignores case) and the anchor pass reports DM's absence — the old ALL test, exact beside that,
     * resolved a dataset named {@code " all "} and covered nothing, so the dependant flooded beside
     * the reporter's finding; a glob {@code ["T?"]} is the matcher's, and the main pass runs the
     * rule on TS — the old literal resolve found no table {@code "T?"}. A Dataset rule under
     * {@code ALL} runs on every target dataset, and covers DM there.
     */
    @Test
    void theCoverageRunReadsTheScopeAsTheMainPassDoes() throws Exception
    {
        for (String[] shape : List.of(new String[]
        {
                "Study", "\" all \"", "REP-1#1"
        }, new String[]
        {
                "Dataset", "\"T?\"", "REP-1#1"
        }, new String[]
        {
                "Dataset", "\"ALL\"", "REP-1#1, REP-1#1"
        }))
        {
            Rule reporter = one(
                    """
                            {"rules": {"REP-1": {
                              "Core": { "Id": "REP-1", "Status": "Published" },
                              "Sensitivity": "%s",
                              "Scope": { "Domains": { "Include": [%s] } },
                              "Description": "DM must be present in an interventional study",
                              "Bindings": [ { "name": "$interventional",
                                "expression": "record_count(domain=\\"TS\\", filter=(TSPARMCD == \\"STYPE\\" and TSVAL == \\"INTERVENTIONAL\\"))" } ],
                              "Check": { "expression": "not ds_exists(\\"DM\\") and $interventional >= 1" },
                              "Outcome": { "Message": "DM is not present in an interventional study." }
                            }}}
                            """
                            .formatted(shape[0], shape[1]),
                    "REP-1");
            String what = shape[0] + " " + shape[1];
            assertNull(reporter.getLoadError(), what + ": " + reporter.getLoadError());
            List<Rule> rules = List.of(reporter, dmDependentRule());
            ValidationReport report = validate(rules, "INTERVENTIONAL");
            assertEquals(shape[2], String.join(", ", ids(report, "REP-1")),
                    what + ": the main pass reports DM's absence");
            assertEquals(List.of(), ids(report, "DEP-1"),
                    what + ": so the dependant does not flood");
            assertEquals(1, skipped(report, rules, "DEP-1").size(), what + ": it is skipped");
        }
    }


    private static List<String> ids(ValidationReport report, String id)
    {
        List<String> out = new ArrayList<>();
        report.getMembers()
                .forEach(m -> m.getFindings().stream().filter(f -> id.equals(f.getRuleId()))
                        .forEach(f -> out.add(f.getRuleId() + "#" + f.getRowCount())));
        return out;
    }
}
