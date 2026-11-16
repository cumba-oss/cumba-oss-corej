package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.logging.LogRecord;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.ColumnContent;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.testkit.LoggerCapture;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * The EL7-ADS coverage run generates a conditional presence reporter exactly as the main pass's
 * generator does (engine-language terminal review A MED-2): with the run's dataset resolver, so a
 * qualified {@code Requirements.Variables} entry is decided against the other data sets. Where the
 * reporter fires, DM's absence is reported once and the dependant is silenced; were the entry left
 * undecidable (no resolver), the reporter would be skipped there and the dependant would judge the
 * absence on each of its rows. A coverage run that fails withholds the coverage and says so at
 * DEBUG.
 */
class LibraryValidatorCoverageGeneratorTest
{

    private static Rule one(String aJson, String aId) throws Exception
    {
        Rule rule = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(aJson)).getRules()
                .get(aId);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    /** A conditional DM-presence reporter with the given scope, requirements and condition. */
    private static Rule reporter(String aScopeAndRequirements, String aCondition) throws Exception
    {
        return one(
                """
                        {"rules": {"REP-8": {
                          "Core": { "Id": "REP-8", "Status": "Published" },
                          "Sensitivity": "Dataset",
                          %s,
                          "Description": "DM must be present",
                          "Bindings": [ { "name": "$interventional",
                            "expression": "record_count(domain=\\"TS\\", filter=(TSPARMCD == \\"STYPE\\" and TSVAL == \\"INTERVENTIONAL\\"))" } ],
                          "Check": { "expression": "not ds_exists(\\"DM\\") and %s" },
                          "Outcome": { "Message": "DM is not present." }
                        }}}
                        """
                        .formatted(aScopeAndRequirements, aCondition),
                "REP-8");
    }


    /** Two AE rows, each comparing its AGE with the absent DM's. */
    private static Rule dependant() throws Exception
    {
        return one("""
                {"rules": {"DEP-8": {
                  "Core": { "Id": "DEP-8", "Status": "Published" },
                  "Sensitivity": "Record",
                  "Scope": { "Domains": { "Include": ["AE"] } },
                  "Check": { "expression": "not empty(AGE) and AGE != DM.AGE" },
                  "Outcome": { "Message": "AGE does not match DM.AGE", "Output_Variables": ["AGE"] }
                }}}
                """, "DEP-8");
    }


    private static MetadataLibraryProvider provider()
    {
        return new MetadataLibraryProvider(
                TestMetadataFixtures.lib("study").meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                        .meta(MetadataKeys.STANDARD_VERSION, "3-4").build());
    }


    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("STUDYID", "S1", "S2").col("AGE", "31", "32").build();
    }


    private static long rowsOf(ValidationReport aReport, String aId)
    {
        return aReport.getMembers().stream().flatMap(m -> m.getFindings().stream())
                .filter(f -> aId.equals(f.getRuleId())).mapToLong(ValidationFinding::getRowCount)
                .sum();
    }


    /**
     * A reporter on TS that requires {@code AE.STUDYID}: the coverage run decides that qualified
     * entry with the run's resolver (AE is present and carries STUDYID), so the reporter runs and
     * covers DM — the dependant is silenced.
     */
    @Test
    void theCoverageRunDecidesAQualifiedRequirementWithTheRunsResolver() throws Exception
    {
        IDataTable ts = MockTable.of().name("TS").col("STUDYID", "S1").col("TSPARMCD", "STYPE")
                .col("TSVAL", "INTERVENTIONAL").build();
        ValidationReport report = LibraryValidator.builder().provider(provider())
                .rules(List.of(reporter(
                        "\"Scope\": {\"Domains\": {\"Include\": [\"TS\"]}},"
                                + " \"Requirements\": {\"Variables\": {\"All\": [\"AE.STUDYID\"]}}",
                        "$interventional >= 1"), dependant()))
                .targetDataset("TS", "ts.json", ts).targetDataset("AE", "ae.json", ae())
                .sequential(true).build().validate();
        assertEquals(1, rowsOf(report, "REP-8"), "the reporter fires on TS");
        assertEquals(0, rowsOf(report, "DEP-8"), "the dependant is silenced");
    }

    /** A table delegating to {@code base} whose every cell read fails. */
    private static final class Unreadable implements IDataTable
    {

        private final IDataTable base;

        Unreadable(IDataTable aBase)
        {
            base = aBase;
        }


        @Override
        public DataTableMeta getMetaData()
        {
            return base.getMetaData();
        }


        @Override
        public long getRowCount()
        {
            return base.getRowCount();
        }


        @Override
        public @Nullable Object getValue(long aRow, int aColumn)
        {
            throw new IllegalStateException("TA cannot be read on purpose");
        }


        @Override
        public ColumnContent getColumnContent(int aColumn)
        {
            return base.getColumnContent(aColumn);
        }
    }

    /**
     * A reporter whose join cannot be built (its joined TA fails every cell read) fails its
     * coverage run: no coverage, the dependant judges DM's absence itself, and the failure is
     * narrated at DEBUG naming the reporter.
     */
    @Test
    void aFailingCoverageRunIsNarrated() throws Exception
    {
        IDataTable ts = MockTable.of().name("TS").col("STUDYID", "S1").col("TSPARMCD", "STYPE")
                .col("TSVAL", "INTERVENTIONAL").build();
        IDataTable ta = new Unreadable(
                MockTable.of().name("TA").col("STUDYID", "S1").col("ARMCD", "A").build());
        try (LoggerCapture log = LoggerCapture.attach(LibraryValidator.class.getName()))
        {
            ValidationReport report = LibraryValidator.builder().provider(provider())
                    .rules(List.of(reporter("\"Scope\": {\"Domains\": {\"Include\": [\"TS\"]}},"
                            + " \"Match_Datasets\": [{\"Name\": \"TA\", \"Keys\": [\"STUDYID\"]}]",
                            "$interventional >= 1"), dependant()))
                    .targetDataset("TS", "ts.json", ts).targetDataset("AE", "ae.json", ae())
                    .referenceDataset("TA", ta).sequential(true).build().validate();
            assertEquals(2, rowsOf(report, "DEP-8"), "no coverage: the dependant judges DM");
            List<LogRecord> hits = log.records().stream().filter(
                    r -> String.valueOf(r.getMessage()).contains("could not decide its coverage"))
                    .toList();
            assertEquals(1, hits.size(), () -> String.valueOf(log.messages()));
            assertEquals("REP-8", hits.get(0).getParameters()[0]);
        }
    }
}
