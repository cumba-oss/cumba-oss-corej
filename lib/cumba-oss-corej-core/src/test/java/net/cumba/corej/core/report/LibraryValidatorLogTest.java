package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.LoggerCapture;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * What {@link LibraryValidator} writes to its logger while it runs: the DEBUG trace of each dataset
 * and rule, the run-level notes on presence-reported and cross-standard datasets, the study-anchor
 * pass's tally, the rule-thread clamp, and the INFO line for a findings cap. The DEBUG lines carry
 * no contract wording, so each is identified by a stable fragment and checked for its level and its
 * arguments — the computed ones (a count, a tally, the clamped thread count) by value.
 */
class LibraryValidatorLogTest
{

    private static final String LOGGER_NAME = LibraryValidator.class.getName();

    private static MetadataProvider providerWithDm()
    {
        IMetadataLibrary lib = TestMetadataFixtures.lib("study")
                .meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4")
                .table(TestMetadataFixtures.table("DM").label("Demographics")
                        .className("Special-Purpose").structure("One record per subject")
                        .column(TestMetadataFixtures.column("STUDYID", 0, DataValueType.STRING)
                                .label("Study Identifier").core("Req").role("Identifier").build())
                        .column(TestMetadataFixtures.column("USUBJID", 1, DataValueType.STRING)
                                .label("Unique Subject Identifier").core("Req").role("Identifier")
                                .build())
                        .build())
                .build();
        return new MetadataLibraryProvider(lib);
    }


    private static IDataTable dm()
    {
        return MockTable.of().name("DM").col("STUDYID", "S1", "S1").col("USUBJID", "U1", "U2")
                .build();
    }


    private static List<Rule> load(String json) throws IOException
    {
        List<Rule> rules = new ArrayList<>(
                RulePackageLoader.loadFromString(json).getRules().values());
        rules.forEach(r -> assertEquals(null, r.getLoadError(), r.getLoadError()));
        return rules;
    }


    /** A dataset rule that fires on every DM row. */
    private static List<Rule> firingDatasetRule() throws IOException
    {
        return load("""
                {"rules": {"LV-FIRE": {
                  "Core": { "Id": "LV-FIRE" }, "Sensitivity": "Record",
                  "Scope": { "Domains": { "Include": ["DM"] } },
                  "Check": { "expression": "not empty(USUBJID)" },
                  "Outcome": { "Message": "fired", "Output_Variables": ["USUBJID"] }
                }}}
                """);
    }


    /** The one record whose message contains the fragment; fails when there is not exactly one. */
    private static LogRecord only(LoggerCapture log, String fragment)
    {
        List<LogRecord> hits = log.records().stream()
                .filter(r -> r.getMessage() != null && r.getMessage().contains(fragment)).toList();
        assertEquals(1, hits.size(), () -> fragment + " in " + log.messages());
        return hits.get(0);
    }


    private static long count(LoggerCapture log, String fragment)
    {
        return log.messages().stream().filter(m -> m != null && m.contains(fragment)).count();
    }


    /**
     * {@code PLAN-corej-memory-footprint-followups} unit 5a: at DEBUG ({@code FINE}) each dataset
     * writes one grouping-instrument line — its index builds, the repeats among them and the key
     * columns' readers.
     */
    @Test
    void theGroupingInstrumentWritesOneLinePerDatasetAtDebug() throws IOException
    {
        List<Rule> rules = load("""
                {"rules": {"LV-UNIQ": {
                  "Core": { "Id": "LV-UNIQ" }, "Sensitivity": "Record",
                  "Scope": { "Domains": { "Include": ["DM"] } },
                  "Check": { "expression": "not is_unique_set([STUDYID])" },
                  "Outcome": { "Message": "duplicate", "Output_Variables": ["STUDYID"] }
                }}}
                """);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            LibraryValidator.builder().provider(providerWithDm()).rules(rules)
                    .targetDataset("DM", "dm.xpt", dm()).validate();
            LogRecord grouping = only(log, "Dataset {0}: grouping");
            assertEquals(Level.FINE, grouping.getLevel());
            assertEquals("DM", grouping.getParameters()[0]);
            String summary = String.valueOf(grouping.getParameters()[1]);
            assertTrue(summary.startsWith("1 index build(s) over 1 distinct key(s), 0 repeated"),
                    summary);
            // DM is a MockTable: its one key column is read the slow way, one cell per row
            assertTrue(summary.contains("slow 1 (2 slow cells)"), summary);
        }
    }


    @Test
    void eachRuleAndEachDatasetIsTracedAtDebugWithItsNames() throws IOException
    {
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            LibraryValidator.builder().provider(providerWithDm()).rules(firingDatasetRule())
                    .targetDataset("DM", "dm.xpt", dm()).validate();

            LogRecord will = only(log, "Will execute rule");
            assertEquals(Level.FINE, will.getLevel());
            assertArrayEquals(new Object[]
            {
                    "LV-FIRE", "DM"
            }, will.getParameters());

            LogRecord executed = only(log, "Executed rule");
            assertEquals(Level.FINE, executed.getLevel());
            assertEquals("LV-FIRE", executed.getParameters()[0]);
            assertEquals("DM", executed.getParameters()[1]);
            assertInstanceOf(Long.class, executed.getParameters()[2], "the rule's runtime");

            LogRecord cache = only(log, "expression cache held");
            assertEquals(Level.FINE, cache.getLevel());
            assertEquals("DM", cache.getParameters()[0]);
            assertInstanceOf(Integer.class, cache.getParameters()[1], "the cache's size");

            LogRecord dataset = only(log, "Validated data set");
            assertEquals(Level.FINE, dataset.getLevel());
            assertEquals("DM", dataset.getParameters()[0]);
            assertInstanceOf(Long.class, dataset.getParameters()[1], "the dataset's runtime");

            // No cap was reached, no presence or cross-standard dataset is known: none of those
            // lines is written.
            assertEquals(0, count(log, "findings capped"));
            assertEquals(0, count(log, "Fix #222"));
            assertEquals(0, count(log, "Fix #218"));
        }
    }


    @Test
    void aCappedRuleIsReportedAtInfoWithKeptAndTrueTotals() throws IOException
    {
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            LibraryValidator.builder().provider(providerWithDm()).rules(firingDatasetRule())
                    .maxErrorsPerRule(1).targetDataset("DM", "dm.xpt", dm()).validate();

            LogRecord capped = only(log, "findings capped");
            assertEquals(Level.INFO, capped.getLevel());
            assertArrayEquals(new Object[]
            {
                    "LV-FIRE", 1, 2, "DM"
            }, capped.getParameters(), "kept 1 of the 2 findings on DM");
        }
    }


    @Test
    void presenceReportedDatasetsAreNamedAtDebug() throws IOException
    {
        // Two bare presence rules (the whole Check is "dataset D is absent"): the run reports the
        // absence of AE and TS, so their dependants are silenced instead of flooded.
        List<Rule> rules = load("""
                {"rules": {
                  "P-TS": { "Core": { "Id": "P-TS" }, "Sensitivity": "Study",
                    "Scope": { "Domains": { "Include": ["ALL"] } },
                    "Check": { "expression": "not ds_exists(\\"TS\\")" },
                    "Outcome": { "Message": "TS missing" } },
                  "P-AE": { "Core": { "Id": "P-AE" }, "Sensitivity": "Study",
                    "Scope": { "Domains": { "Include": ["ALL"] } },
                    "Check": { "expression": "not ds_exists(\\"AE\\")" },
                    "Outcome": { "Message": "AE missing" } }
                }}
                """);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            LibraryValidator.builder().provider(providerWithDm()).rules(rules)
                    .targetDataset("DM", "dm.xpt", dm()).build();

            LogRecord presence = only(log, "Fix #222");
            assertEquals(Level.FINE, presence.getLevel());
            assertEquals(Set.of("AE", "TS"), presence.getParameters()[0]);
        }
    }


    @Test
    void crossStandardDatasetsAreCountedAtDebug() throws IOException
    {
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            LibraryValidator.builder().provider(providerWithDm()).rules(firingDatasetRule())
                    .crossStandardDatasets(List.of("dm", "AE", " ex "))
                    .targetDataset("DM", "dm.xpt", dm()).build();

            LogRecord cross = only(log, "Fix #218");
            assertEquals(Level.FINE, cross.getLevel());
            assertEquals(3, cross.getParameters()[0], "three distinct cross-standard names");
        }
    }


    @Test
    void theStudyAnchorPassTalliesExecutedAgainstReported() throws IOException
    {
        // Two copies of one study rule (two packages carrying the same Core.Id) execute twice and
        // are reported once.
        String rule = """
                {"rules": {"S-DUP": { "Core": { "Id": "S-DUP" }, "Sensitivity": "Study",
                  "Scope": { "Domains": { "Include": ["ALL"] } },
                  "Check": { "expression": "not ds_exists(\\"TS\\")" },
                  "Outcome": { "Message": "TS missing" } }}}
                """;
        List<Rule> rules = new ArrayList<>(load(rule));
        rules.addAll(load(rule));
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            LibraryValidator.builder().provider(providerWithDm()).rules(rules)
                    .targetDataset("DM", "dm.xpt", dm()).validate();

            LogRecord anchor = only(log, "Study-anchor pass executed");
            assertEquals(Level.FINE, anchor.getLevel());
            assertArrayEquals(new Object[]
            {
                    2, 1
            }, anchor.getParameters(), "executed twice, reported once");
        }
    }


    @Test
    void ruleThreadsAboveTheProcessorCountAreClampedAndSaySo()
    {
        int max = Runtime.getRuntime().availableProcessors();
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            LibraryValidator.builder().ruleThreads(max);
            assertEquals(0, count(log, "clamped"), "a count within the processors is kept");

            LibraryValidator.builder().ruleThreads(max + 3);
            LogRecord clamp = only(log, "clamped to availableProcessors");
            assertEquals(Level.FINE, clamp.getLevel());
            assertArrayEquals(new Object[]
            {
                    max + 3, max
            }, clamp.getParameters());
        }
    }
}
