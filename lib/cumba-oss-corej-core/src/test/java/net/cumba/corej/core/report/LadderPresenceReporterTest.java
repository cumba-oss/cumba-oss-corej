package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertAll;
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
 * Owner ruling 2026-11-02 ({@code FDA-SD1109} / {@code PMDA-SD1109}): a multi-severity "EX dataset
 * not present" reporter in {@code FDA-SD0058}'s level-map shape — the full severity where
 * {@code TS.STYPE = 'INTERVENTIONAL'} or EC is present, a lower one where there is no STYPE signal,
 * nothing for a non-interventional study. A level map was excluded from the conditional presence
 * shape ({@link AbsentDatasetSkip#conditionalPresenceDataset}), so the ladder stopped counting as
 * EX's absence reporter and EX's dependants flooded where EX is absent. Now a level map in which
 * EVERY level is a presence conjunction on the SAME dataset is a conditional reporter: its coverage
 * follows the existing rule (executed once, it covers EX iff it fires — on a study where any
 * level's condition holds). A ladder mixing datasets, or with a level that is no presence
 * assertion, stays excluded; the bare (unconditional) shape stays single-level only.
 */
class LadderPresenceReporterTest
{

    private static final String BINDINGS = """
            "Bindings": [ { "name": "$interventional",
              "expression": "record_count(domain=\\"TS\\", filter=(TSPARMCD == \\"STYPE\\" and TSVAL == \\"INTERVENTIONAL\\"))" },
              { "name": "$stype",
              "expression": "record_count(domain=\\"TS\\", filter=(TSPARMCD == \\"STYPE\\"))" } ],
            """;

    private static final String FULL = "not ds_exists(\\\"EX\\\") and ($interventional >= 1 or ds_exists(\\\"EC\\\"))";

    private static Rule ladder(String id, String error, String warning) throws Exception
    {
        return one(
                """
                        {"rules": {"%s": {
                          "Core": { "Id": "%s", "Status": "Published" },
                          "Sensitivity": "Study",
                          "Description": "EX must be present",
                          %s
                          "Check": { "ERROR": { "expression": "%s" },
                                     "WARNING": { "expression": "%s",
                                                  "Message": "EX is not present (possibly overreporting)" } },
                          "Outcome": { "Message": "EX is not present in an interventional study." }
                        }}}
                        """
                        .formatted(id, id, BINDINGS, error, warning),
                id);
    }


    /** {@code FDA-SD1109}'s ruled shape. */
    private static Rule sd1109() throws Exception
    {
        return ladder("LAD-1", FULL, "not ds_exists(\\\"EX\\\") and $stype == 0");
    }


    private static Rule exDependentRule() throws Exception
    {
        return one("""
                {"rules": {"DEP-1": {
                  "Core": { "Id": "DEP-1", "Status": "Published" },
                  "Sensitivity": "Record",
                  "Scope": { "Domains": { "Include": ["AE"] } },
                  "Description": "AGE must match EX.AGE",
                  "Check": { "expression": "not empty(AGE) and AGE != EX.AGE" },
                  "Outcome": { "Message": "AGE does not match EX.AGE",
                               "Output_Variables": ["AGE"] }
                }}}
                """, "DEP-1");
    }


    private static Rule one(String json, String id) throws Exception
    {
        Rule rule = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(json)).getRules()
                .get(id);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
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


    /** A study of AE plus, when {@code studyType} is not {@code null}, TS with that STYPE. */
    private static ValidationReport validate(List<Rule> rules, String studyType)
    {
        IDataTable ae = MockTable.of().name("AE").col("STUDYID", "S1", "S1").col("AGE", "31", "32")
                .build();
        LibraryValidator.Builder b = LibraryValidator.builder().provider(provider()).rules(rules)
                .targetDataset("AE", "ae.json", ae);
        if (studyType != null)
        {
            b.targetDataset("TS", "ts.json", MockTable.of().name("TS").col("STUDYID", "S1")
                    .col("TSPARMCD", "STYPE").col("TSVAL", studyType).build());
        }
        return b.build().validate();
    }


    private static List<String> findings(ValidationReport report)
    {
        List<String> ids = new ArrayList<>();
        report.getMembers()
                .forEach(m -> m.getFindings().stream()
                        .filter(f -> "DEP-1".equals(f.getRuleId()) || "LAD-1".equals(f.getRuleId()))
                        .forEach(f -> ids.add(f.getRuleId() + "#" + f.getSeverity())));
        return ids;
    }


    private static List<Map<String, Object>> skipped(ValidationReport report, List<Rule> rules)
    {
        Map<String, Object> export = new ReportAssembler().report(report).rules(rules).sections()
                .toExportDocument();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) export.get("Skipped_Rules");
        return rows == null ? List.of()
                : rows.stream().filter(r -> "DEP-1".equals(r.get("core_id")))
                        .filter(r -> "AE".equals(r.get("dataset"))).toList();
    }


    @Test
    void aLadderWhoseEveryLevelIsAnAbsenceOfOneDatasetIsItsConditionalReporter() throws Exception
    {
        Rule withBareRung = ladder("LAD-2", FULL, "not ds_exists(\\\"EX\\\")");
        assertAll(() -> assertEquals("EX", AbsentDatasetSkip.conditionalPresenceDataset(sd1109())),
                () -> assertEquals("EX", AbsentDatasetSkip.conditionalPresenceDataset(withBareRung),
                        "a bare rung is an absence of the same dataset"),
                () -> assertNull(AbsentDatasetSkip.barePresenceDataset(withBareRung),
                        "a ladder is never the UNCONDITIONAL reporter: its rung may sit below the"
                                + " run's severity threshold, so only its run decides"));
    }


    @Test
    void aLadderMixingDatasetsOrWithANonPresenceLevelIsNoReporter() throws Exception
    {
        Rule mixed = ladder("LAD-3", FULL, "not ds_exists(\\\"EC\\\") and $stype == 0");
        Rule nonPresence = ladder("LAD-4", FULL, "$stype == 0");
        Rule rowLevel = ladder("LAD-5", FULL, "not ds_exists(\\\"EX\\\") and AGE == \\\"31\\\"");
        Rule twoAbsences = ladder("LAD-6", FULL,
                "not ds_exists(\\\"EX\\\") and not ds_exists(\\\"EC\\\")");
        assertAll(() -> assertNull(AbsentDatasetSkip.conditionalPresenceDataset(mixed), "mixed"),
                () -> assertNull(AbsentDatasetSkip.conditionalPresenceDataset(nonPresence),
                        "a level that asserts no absence"),
                () -> assertNull(AbsentDatasetSkip.conditionalPresenceDataset(rowLevel),
                        "a level with a row-level condition"),
                () -> assertNull(AbsentDatasetSkip.conditionalPresenceDataset(twoAbsences),
                        "a level asserting two absences"));
    }


    @Test
    void onAnInterventionalStudyTheFullRungFiresAndTheDependantIsSkipped() throws Exception
    {
        List<Rule> rules = List.of(sd1109(), exDependentRule());
        ValidationReport report = validate(rules, "INTERVENTIONAL");
        assertEquals(List.of("LAD-1#ERROR"), findings(report), "EX's absence reported once");
        List<Map<String, Object>> dep = skipped(report, rules);
        assertEquals(1, dep.size(), "the dependant is visibly SKIPPED");
        assertTrue(String.valueOf(dep.get(0).get("reason")).contains("EX"), dep.toString());
    }


    @Test
    void withNoStypeSignalTheLowerRungFiresAndTheDependantIsSkipped() throws Exception
    {
        List<Rule> rules = List.of(sd1109(), exDependentRule());
        ValidationReport report = validate(rules, null);
        assertEquals(List.of("LAD-1#WARNING"), findings(report), "the possibly-overreporting rung");
        assertEquals(1, skipped(report, rules).size(), "the dependant is visibly SKIPPED");
    }


    @Test
    void onANonInterventionalStudyNothingFiresAndTheDependantJudgesTheAbsence() throws Exception
    {
        List<Rule> rules = List.of(sd1109(), exDependentRule());
        ValidationReport report = validate(rules, "OBSERVATIONAL");
        assertEquals(List.of("DEP-1#ERROR"), findings(report),
                "no report of EX's absence, so no skip: never a skip without a finding");
        assertTrue(skipped(report, rules).isEmpty());
    }
}
