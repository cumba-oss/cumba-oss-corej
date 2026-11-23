package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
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
 * {@code PLAN-bugfix-corej-rule-per-domain-copies} MD-22, RV-P51T2a LOW-1: the run-level readers of
 * a rule loaded with a {@code Scope} per package ({@code Rule.getScopeVariants()}) read the UNION
 * of the variants' scopes — the absent-dataset record names every variant's absent dataset, and the
 * conditional presence coverage runs the rule where a variant admits a target dataset.
 */
class ScopeVariantRunTest
{

    private static final String INTERVENTIONAL = """

            "Bindings": [ { "name": "$interventional",
              "expression": "record_count(domain=\\"TS\\", filter=(TSPARMCD == \\"STYPE\\" and TSVAL == \\"INTERVENTIONAL\\"))" } ],""";

    private static Rule one(String json, String id) throws Exception
    {
        Rule rule = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(json)).getRules()
                .get(id);
        assertNotNull(rule);
        return rule;
    }


    private static Rule scoped(String aId, String aDomains, String aCheck, String aSensitivity)
        throws Exception
    {
        return one("""
                {"rules": {"%s": {
                  "Core": { "Id": "%s", "Status": "Published" },
                  "Sensitivity": "%s",
                  "Scope": { "Domains": { "Include": [%s] } },%s
                  "Check": { "expression": "%s" },
                  "Outcome": { "Message": "m" }
                }}}
                """.formatted(aId, aId, aSensitivity, aDomains,
                aCheck.contains("$interventional") ? INTERVENTIONAL : "", aCheck), aId);
    }


    /** A rule with a Scope per package: the primary's, and one variant's. */
    private static Rule withVariant(String aId, String aPrimary, String aVariant, String aCheck,
            String aSensitivity)
        throws Exception
    {
        Rule primary = scoped(aId, aPrimary, aCheck, aSensitivity);
        primary.setScopeVariants(List.of(scoped(aId, aVariant, aCheck, aSensitivity)));
        return primary;
    }


    private static Rule dmDependentRule() throws Exception
    {
        return one("""
                {"rules": {"DEP-1": {
                  "Core": { "Id": "DEP-1", "Status": "Published" },
                  "Sensitivity": "Record",
                  "Scope": { "Domains": { "Include": ["AE"] } },
                  "Check": { "expression": "not empty(AGE) and AGE != DM.AGE" },
                  "Outcome": { "Message": "AGE does not match DM.AGE",
                               "Output_Variables": ["AGE"] }
                }}}
                """, "DEP-1");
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


    private static ValidationReport validate(List<Rule> rules) throws Exception
    {
        IDataTable ae = MockTable.of().name("AE").col("STUDYID", "S1", "S1").col("AGE", "31", "32")
                .build();
        IDataTable ts = MockTable.of().name("TS").col("STUDYID", "S1").col("TSPARMCD", "STYPE")
                .col("TSVAL", "INTERVENTIONAL").build();
        return LibraryValidator.builder().provider(provider()).rules(rules)
                .targetDataset("AE", "ae.json", ae).targetDataset("TS", "ts.json", ts).build()
                .validate();
    }


    private static List<String> skippedDatasets(ValidationReport report, List<Rule> rules,
            String id)
    {
        Map<String, Object> export = new ReportAssembler().report(report).rules(rules).sections()
                .toExportDocument();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) export.get("Skipped_Rules");
        List<String> out = new ArrayList<>();
        if (rows != null)
        {
            rows.stream().filter(r -> id.equals(r.get("core_id")))
                    .forEach(r -> out.add(String.valueOf(r.get("dataset"))));
        }
        return out;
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


    @Test
    void theAbsentDatasetRecordNamesEveryVariantsAbsentDatasetOnce() throws Exception
    {
        Rule rule = withVariant("R-1", "\"AE\", \"XA\"", "\"AE\", \"XB\", \"XA\"",
                "not empty(STUDYID)", "Record");
        List<Rule> rules = List.of(rule);
        List<String> skipped = skippedDatasets(validate(rules), rules, "R-1");
        assertEquals(1, skipped.stream().filter("XA"::equals).count(), skipped::toString);
        assertEquals(1, skipped.stream().filter("XB"::equals).count(),
                () -> "the variant's absent dataset is named too: " + skipped);
    }


    @Test
    void theConditionalCoverageRunsTheVariantThatAdmitsATargetDataset() throws Exception
    {
        // the primary's scope (LB) admits no target dataset; the variant's (TS) does — the
        // coverage must run the rule there, as the main pass does, or DM's dependants flood
        Rule reporter = withVariant("REP-1", "\"LB\"", "\"TS\"",
                "not ds_exists(\\\"DM\\\") and $interventional >= 1", "Dataset");
        List<Rule> rules = List.of(reporter, dmDependentRule());
        ValidationReport report = validate(rules);
        assertEquals(List.of("REP-1#1"), findings(report),
                "the absence is reported once, by the variant on TS — no flood");
        assertEquals(1,
                skippedDatasets(report, rules, "DEP-1").stream().filter("AE"::equals).count(),
                "the dependant is visibly SKIPPED on AE");
    }
}
