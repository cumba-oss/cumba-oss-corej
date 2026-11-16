package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.logging.LogRecord;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.expr.eval.CollectedDateTokens;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.run.DatasetExecutionSummary;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.testkit.LoggerCapture;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * {@link LibraryValidator} edges its tests leave open: every measured runtime (a rule's, a data
 * set's on its normal, table-open-failure and generation-failure paths) is the elapsed wall time,
 * the run's collected-date convention reaches the rules, a parallel run completes (bounded), and
 * the conditional-presence coverage run reads the run's use case and the data set's class as the
 * main pass does and narrates its decisions at DEBUG.
 */
class LibraryValidatorEdgesTest
{

    /** How long a slow table takes to open: a lower bound every measured runtime must reach. */
    private static final long OPEN_MILLIS = 100;

    /**
     * Slack for a millisecond clock of coarse granularity (a Windows tick is about 16 ms): the
     * product measures with {@code currentTimeMillis}, the test with {@code nanoTime}.
     */
    private static final long CLOCK_SLACK_MILLIS = 40;

    private static final String LOGGER_NAME = LibraryValidator.class.getName();

    private static Rule one(String aJson, String aId) throws Exception
    {
        Rule rule = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(aJson)).getRules()
                .get(aId);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static Rule studyidRule() throws Exception
    {
        return one("""
                {"rules": {"RT-1": {
                  "Core": { "Id": "RT-1", "Status": "Published" },
                  "Sensitivity": "Record",
                  "Check": { "expression": "STUDYID == \\"S1\\"" },
                  "Outcome": { "Message": "m" }
                }}}
                """, "RT-1");
    }


    private static IMetadataLibrary library()
    {
        return TestMetadataFixtures.lib("study").meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4")
                .table(TestMetadataFixtures.table("AE").label("Adverse Events").className("Events")
                        .column(TestMetadataFixtures.column("STUDYID", 0, DataValueType.STRING)
                                .label("Study Identifier").core("Req").role("Identifier").build())
                        .build())
                .build();
    }


    private static MetadataProvider provider()
    {
        return new MetadataLibraryProvider(library());
    }


    /** A provider whose {@code getDeclaredDatasetClass} throws: generation fails on it. */
    private static MetadataProvider throwingProvider()
    {
        MetadataProvider real = provider();
        return (MetadataProvider) Proxy
                .newProxyInstance(LibraryValidatorEdgesTest.class.getClassLoader(), new Class<?>[]
                {
                        MetadataProvider.class
                }, (proxy, method, args) ->
                {
                    if ("getDeclaredDatasetClass".equals(method.getName()))
                    {
                        throw new IllegalStateException("generation exploded on purpose");
                    }
                    try
                    {
                        return method.invoke(real, args);
                    }
                    catch (java.lang.reflect.InvocationTargetException e)
                    {
                        throw e.getCause();
                    }
                });
    }


    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("STUDYID", "S1", "S2").col("AGE", "31", "32").build();
    }


    /** The one summary of {@code aDomain}. */
    private static DatasetExecutionSummary summary(LibraryValidator aValidator, String aDomain)
    {
        List<DatasetExecutionSummary> out = aValidator.getExecutionSummaries().stream()
                .filter(s -> aDomain.equals(s.domain())).toList();
        assertEquals(1, out.size(), out::toString);
        return out.get(0);
    }


    private static void assertWithin(long aMillis, long aWallMillis, String aWhat)
    {
        assertTrue(aMillis >= 0 && aMillis <= aWallMillis,
                () -> aWhat + ": " + aMillis + " ms for a run of " + aWallMillis + " ms");
    }


    /**
     * The milliseconds since {@code aStartNanos} on the monotonic clock, rounded up, plus the slack
     * of the product's millisecond clock ({@link #CLOCK_SLACK_MILLIS}).
     */
    private static long wallMillisSince(long aStartNanos)
    {
        return (System.nanoTime() - aStartNanos + 999_999) / 1_000_000 + CLOCK_SLACK_MILLIS;
    }


    /** Sleeps {@link #OPEN_MILLIS} — the table's open takes at least that long. */
    private static void slowOpen()
    {
        try
        {
            Thread.sleep(OPEN_MILLIS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }


    /**
     * A data set's and a rule's runtime are measured, and never exceed the run's wall time; the
     * data set's includes its table's open (at least {@link #OPEN_MILLIS}).
     */
    @Test
    void theMeasuredRuntimesAreTheElapsedWallTime() throws Exception
    {
        LibraryValidator validator = LibraryValidator.builder().provider(provider())
                .rules(List.of(studyidRule())).targetDataset("AE", "ae.json", () ->
                {
                    slowOpen();
                    return ae();
                }).sequential(true).build();
        long before = System.nanoTime();
        validator.validate();
        long wall = wallMillisSince(before);

        DatasetExecutionSummary ae = summary(validator, "AE");
        assertWithin(ae.runtimeMillis(), wall, "the data set");
        assertTrue(ae.runtimeMillis() >= OPEN_MILLIS - CLOCK_SLACK_MILLIS,
                () -> "the open is measured: " + ae);
        assertEquals(1, ae.ruleExecutions().size(), ae::toString);
        assertWithin(ae.ruleExecutions().get(0).runtimeMillis(), wall, "the rule");
    }


    /** A table that cannot be opened has its (failed) attempt measured, within the wall time. */
    @Test
    void aTableOpenFailureIsMeasured() throws Exception
    {
        LibraryValidator validator = LibraryValidator.builder().provider(provider())
                .rules(List.of(studyidRule())).targetDataset("AE", "ae.json", () ->
                {
                    slowOpen();
                    throw new IllegalStateException("unreadable on purpose");
                }).sequential(true).build();
        long before = System.nanoTime();
        validator.validate();
        long wall = wallMillisSince(before);

        DatasetExecutionSummary ae = summary(validator, "AE");
        assertEquals(1, ae.errors().size(), ae::toString);
        assertWithin(ae.runtimeMillis(), wall, "the table-open failure");
        assertTrue(ae.runtimeMillis() >= OPEN_MILLIS - CLOCK_SLACK_MILLIS,
                () -> "the attempt is measured: " + ae);
    }


    /** A generation failure has its attempt measured, within the wall time (L-03). */
    @Test
    void aGenerationFailureIsMeasured() throws Exception
    {
        LibraryValidator validator = LibraryValidator.builder().provider(throwingProvider())
                .rules(List.of(studyidRule())).targetDataset("AE", "ae.json", ae()).sequential(true)
                .build();
        long before = System.nanoTime();
        validator.validate();
        long wall = wallMillisSince(before);

        DatasetExecutionSummary ae = summary(validator, "AE");
        assertTrue(ae.errors().get(0).message().contains("Rule generation failed"), ae::toString);
        assertWithin(ae.runtimeMillis(), wall, "the generation failure");
    }


    /**
     * G-511: the run's collected-date convention reaches the rules — a strict day convention reads
     * {@code UNK-JAN-2020} as unreadable, the default (also after {@code null}) as partial.
     */
    @Test
    void theRunsCollectedDateConventionReachesTheRules() throws Exception
    {
        Rule partial = one("""
                {"rules": {"CD-1": {
                  "Core": { "Id": "CD-1", "Status": "Published" },
                  "Sensitivity": "Record",
                  "Check": { "expression": "is_partial_date(MBDAT, format=\\"DD-MON-YYYY\\")" },
                  "Outcome": { "Message": "partial" }
                }}}
                """, "CD-1");
        IDataTable mb = MockTable.of().name("MB").col("STUDYID", "S1", "S1")
                .col("MBDAT", "UNK-JAN-2020", "15-JAN-2020").build();
        CollectedDateTokens strictDay = CollectedDateTokens.DEFAULT.with("day", Set.of("UN"));

        assertEquals(0,
                rowsOf(LibraryValidator.builder().provider(provider()).rules(List.of(partial))
                        .targetDataset("MB", "mb.json", mb).collectedDateTokens(strictDay)
                        .sequential(true).build().validate(), "CD-1"));
        assertEquals(1,
                rowsOf(LibraryValidator.builder().provider(provider()).rules(List.of(partial))
                        .targetDataset("MB", "mb.json", mb).collectedDateTokens(null)
                        .sequential(true).build().validate(), "CD-1"));
    }


    private static long rowsOf(ValidationReport aReport, String aId)
    {
        return aReport.getMembers().stream().flatMap(m -> m.getFindings().stream())
                .filter(f -> aId.equals(f.getRuleId())).mapToLong(ValidationFinding::getRowCount)
                .sum();
    }


    /**
     * Data sets AND rules on parallel workers: the run completes, every rule executed. Bounded —
     * the only test here on the parallel path; every other one runs sequentially.
     */
    @Test
    void aParallelRunCompletes() throws Exception
    {
        Rule rule = studyidRule();
        LibraryValidator validator = LibraryValidator.builder().provider(provider())
                .rules(List.of(rule)).targetDataset("AE", "ae.json", ae())
                .targetDataset("CM", "cm.json",
                        MockTable.of().name("CM").col("STUDYID", "S1").build())
                .ruleThreads(2).build();
        ValidationReport report = assertTimeoutPreemptively(Duration.ofSeconds(2),
                validator::validate);
        assertEquals(2, rowsOf(report, "RT-1"), "S1 on AE row 0 and CM row 0");
        for (String domain : List.of("AE", "CM"))
        {
            assertEquals("EXECUTED", summary(validator, domain).ruleExecutions().get(0).status(),
                    domain);
        }
    }


    /** Six rules over shared pure leaves ({@code upper(SEX)}, {@code len(USUBJID)}). */
    private static net.cumba.corej.core.model.RulePackage cacheRules() throws Exception
    {
        String[] checks =
        {
                "upper(SEX) == \\\"M\\\"", "upper(SEX) != \\\"U\\\"", "len(USUBJID) > 7",
                "len(USUBJID) <= 7", "upper(SEX) == \\\"M\\\" and len(USUBJID) > 7",
                "not empty(upper(SEX))"
        };
        StringBuilder json = new StringBuilder("{\"rules\":{");
        for (int i = 0; i < checks.length; i++)
        {
            json.append(i > 0 ? "," : "").append("\"B-").append(i).append("\":{")
                    .append("\"Core\":{\"Id\":\"B-").append(i).append("\"},")
                    .append("\"Check\":{\"expression\":\"").append(checks[i]).append("\"},")
                    .append("\"Outcome\":{\"Message\":\"m\"}}");
        }
        json.append("}}");
        return RulePackageLoader.loadFromString(json.toString());
    }


    /** Forty DM rows. */
    private static IDataTable cacheDm()
    {
        int n = 40;
        List<String> sexes = List.of("m", "F", "u", "M");
        String[] usubjid = java.util.stream.IntStream.range(0, n)
                .mapToObj(i -> i % 3 == 0 ? "S1-" + i : "S1-00" + i).toArray(String[]::new);
        String[] sex = java.util.stream.IntStream.range(0, n).mapToObj(i -> sexes.get(i % 4))
                .toArray(String[]::new);
        return MockTable.of().name("DM").col("USUBJID", usubjid).col("SEX", sex).build();
    }


    /**
     * RB7a L9: a budget handed to the builder is the run's one expression-cache budget — the run
     * charges it (a tight one evicts) and every dataset's bytes leave it again.
     */
    @Test
    @org.junit.jupiter.api.parallel.ResourceLock("corej.exprCache.maxBytes")
    void aSuppliedExprCacheBudgetIsTheRunsBudget() throws Exception
    {
        net.cumba.corej.core.exec.ExpressionResultCache.Budget budget = new net.cumba.corej.core.exec.ExpressionResultCache.Budget(
                400);

        LibraryValidator.builder().provider(provider()).rules(cacheRules())
                .targetDataset("DM", "dm.xpt", cacheDm()).sequential(true).exprCacheBudget(budget)
                .validate();

        assertTrue(budget.evictions() > 0, "the run charged the supplied budget");
        assertEquals(0, budget.totalBytes(), "every dataset's bytes left the budget");
    }


    /**
     * Without a budget given (and the property unset) the run's budget is the default one, not
     * zero: the dataset's expression cache holds the shared leaves, as its DEBUG line says.
     */
    @Test
    @org.junit.jupiter.api.parallel.ResourceLock("corej.exprCache.maxBytes")
    void withoutASuppliedBudgetTheCacheStoresUnderTheDefaultBudget() throws Exception
    {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                System.getProperty(LibraryValidator.EXPR_CACHE_MAX_BYTES_PROPERTY) == null
                        && !Boolean.getBoolean("corej.exprCache.disabled"),
                "the default budget is in force");
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            LibraryValidator.builder().provider(provider()).rules(cacheRules())
                    .targetDataset("DM", "dm.xpt", cacheDm()).sequential(true).validate();
            List<LogRecord> held = log.records().stream()
                    .filter(r -> String.valueOf(r.getMessage()).contains("expression cache held"))
                    .toList();
            assertEquals(1, held.size(), () -> String.valueOf(log.messages()));
            assertTrue(((Number) held.get(0).getParameters()[1]).intValue() > 0,
                    () -> "the cache held nothing: "
                            + java.util.Arrays.toString(held.get(0).getParameters()));
        }
    }

    // ------------------------------------------------------------------ EL7-ADS coverage run


    /** A conditional DM-presence reporter of the given sensitivity and extra scope. */
    private static Rule reporter(String aSensitivity, String aScope) throws Exception
    {
        return one(
                """
                        {"rules": {"REP-9": {
                          "Core": { "Id": "REP-9", "Status": "Published" },
                          "Sensitivity": "%s",
                          "Scope": { %s },
                          "Description": "DM must be present in an interventional study",
                          "Bindings": [ { "name": "$interventional",
                            "expression": "record_count(domain=\\"TS\\", filter=(TSPARMCD == \\"STYPE\\" and TSVAL == \\"INTERVENTIONAL\\"))" } ],
                          "Check": { "expression": "not ds_exists(\\"DM\\") and $interventional >= 1" },
                          "Outcome": { "Message": "DM is not present in an interventional study." }
                        }}}
                        """
                        .formatted(aSensitivity, aScope),
                "REP-9");
    }


    private static Rule dependant() throws Exception
    {
        return one("""
                {"rules": {"DEP-9": {
                  "Core": { "Id": "DEP-9", "Status": "Published" },
                  "Sensitivity": "Record",
                  "Scope": { "Domains": { "Include": ["AE"] } },
                  "Check": { "expression": "not empty(AGE) and AGE != DM.AGE" },
                  "Outcome": { "Message": "AGE does not match DM.AGE", "Output_Variables": ["AGE"] }
                }}}
                """, "DEP-9");
    }


    private static LibraryValidator.Builder interventional(MetadataProvider aProvider,
            List<Rule> aRules)
    {
        IDataTable ts = MockTable.of().name("TS").col("STUDYID", "S1").col("TSPARMCD", "STYPE")
                .col("TSVAL", "INTERVENTIONAL").build();
        return LibraryValidator.builder().provider(aProvider).rules(aRules)
                .targetDataset("AE", "ae.json", ae()).targetDataset("TS", "ts.json", ts)
                .sequential(true);
    }


    /**
     * A reporter outside the run's use case never runs in the main pass, so the coverage run must
     * not run it either: nothing reports DM's absence and the dependant judges it itself.
     */
    @Test
    void theCoverageRunReadsTheRunsUseCase() throws Exception
    {
        ValidationReport report = interventional(provider(),
                List.of(reporter("Dataset",
                        "\"Domains\": {\"Include\": [\"TS\"]}," + " \"Use_Case\": \"INDH\""),
                        dependant())).useCase("NONCLIN").build().validate();
        assertEquals(0, rowsOf(report, "REP-9"), "the main pass never runs the reporter");
        assertEquals(2, rowsOf(report, "DEP-9"), "so the dependant judges DM's absence itself");
    }


    /**
     * A class-scoped reporter runs on the data set of its class in the main pass, so the coverage
     * run places it there too (the data set's class is the generator's): the absence is reported
     * once and the dependant is silenced — narrated at DEBUG.
     */
    @Test
    void theCoverageRunReadsTheDataSetsClass() throws Exception
    {
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            ValidationReport report = interventional(provider(), List.of(
                    reporter("Dataset", "\"Classes\": {\"Include\": [\"EVENTS\"]}"), dependant()))
                            .build().validate();
            assertEquals(1, rowsOf(report, "REP-9"), "the reporter fires on AE (Events)");
            assertEquals(0, rowsOf(report, "DEP-9"), "the dependant is silenced, not flooded");
            List<LogRecord> hits = new ArrayList<>(log.records().stream()
                    .filter(r -> String.valueOf(r.getMessage()).contains("reports the absence of"))
                    .toList());
            assertEquals(1, hits.size(), () -> String.valueOf(log.messages()));
            assertEquals("REP-9", hits.get(0).getParameters()[0]);
            assertEquals("DM", hits.get(0).getParameters()[1]);
        }
    }


    /** A coverage run whose generation fails covers nothing, and says so at DEBUG. */
    @Test
    void aCoverageGenerationFailureIsNarrated() throws Exception
    {
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            interventional(throwingProvider(), List
                    .of(reporter("Dataset", "\"Domains\": {\"Include\": [\"TS\"]}"), dependant()))
                            .build().validate();
            List<LogRecord> hits = log.records().stream()
                    .filter(r -> String.valueOf(r.getMessage()).contains("could not be generated"))
                    .toList();
            assertEquals(1, hits.size(), () -> String.valueOf(log.messages()));
            assertEquals("REP-9", hits.get(0).getParameters()[0]);
            assertEquals("TS", hits.get(0).getParameters()[1]);
        }
    }
}
