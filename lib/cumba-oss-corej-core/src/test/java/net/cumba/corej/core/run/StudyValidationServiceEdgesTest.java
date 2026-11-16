package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import net.cumba.cdisc.metadata.store.CtSelection;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider;
import net.cumba.datatable.manager.IDataTableManager;
import net.cumba.datatable.testkit.LoggerCapture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Edges of {@link StudyValidationService} its run and log tests leave open: the dataset → domain
 * alias and declared-scenario narrative (an alias or a declaration naming no member is warned, a
 * matched one never; a supplemental member's alias is ignored with a warning and the member still
 * loads), an aliased in-library reference's precedence over an external one, the run's elapsed
 * time, and the static helpers' {@code null} answers.
 */
class StudyValidationServiceEdgesTest
{

    /** How long the slow manager takes to open a table: a lower bound the run time must reach. */
    private static final long OPEN_MILLIS = 100;

    /**
     * Slack for a millisecond clock of coarse granularity (a Windows tick is about 16 ms): the
     * product measures with {@code currentTimeMillis}, the test with {@code nanoTime}.
     */
    private static final double CLOCK_SLACK_SECONDS = 0.04;

    private static final String LOGGER_NAME = StudyValidationService.class.getName();

    @TempDir
    Path tempDir;

    /** A rules directory with one {@code custom 1-0} package holding one unscoped rule. */
    private Path customRules() throws IOException
    {
        Path dir = Files.createDirectory(tempDir.resolve("rules-" + System.nanoTime()));
        String file = "rules-custom-1-0.json";
        Files.writeString(dir.resolve(file), """
                {"rules": {"CORE-EDGE-1": {"Core": {"Id": "CORE-EDGE-1"},
                  "Check": {"expression": "var_exists(\\"USUBJID\\")"}}}}
                """);
        new RulePackageManifest("test", List
                .of(new RulePackageManifest.Entry(file, "CDISC", "custom", "1-0", 1, List.of())))
                        .writeTo(dir);
        return dir;
    }


    private StudyValidationParams.Builder customRun(IDataTableManager aManager) throws IOException
    {
        return StudyValidationParams.builder().manager(aManager).dataLibrary(tempDir.toString())
                .rulesDir(customRules().toString()).rulesPackages(List.of("custom-1-0"))
                .metadataProducts(List.of("standards/custom/1-0"));
    }


    private static StudyValidationResult run(StudyValidationParams aParams) throws IOException
    {
        return new StudyValidationService("0.0.0-test").validate(aParams);
    }


    private static List<LogRecord> containing(LoggerCapture aLog, String aFragment)
    {
        return aLog.records().stream()
                .filter(r -> r.getMessage() != null && r.getMessage().contains(aFragment)).toList();
    }


    /** The one record whose message contains the fragment, at the level given. */
    private static LogRecord only(LoggerCapture aLog, Level aLevel, String aFragment)
    {
        List<LogRecord> hits = containing(aLog, aFragment);
        assertEquals(1, hits.size(), () -> aFragment + " in " + aLog.messages());
        assertEquals(aLevel, hits.get(0).getLevel(), hits.get(0).getMessage());
        return hits.get(0);
    }


    /** The members the run validated (its execution summaries), by name. */
    private static Set<String> validated(StudyValidationResult aResult)
    {
        return aResult.executionSummaries().stream().map(DatasetExecutionSummary::domain)
                .collect(java.util.stream.Collectors.toSet());
    }


    /**
     * P5 / C-11: an alias naming a member declares its domain (INFO, the member and the domain), an
     * alias naming no member is warned once — and only that one, never a matched alias.
     */
    @Test
    void anAliasIsNarratedAndOnlyAnUnmatchedOneIsWarned() throws IOException
    {
        IDataTableManager manager = StudyValidationServiceLogTest.Fake.manager(Map.of(), "DM",
                "AE_EXPORT");
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(customRun(manager)
                    .datasetDomainAliases(Map.of("AE_EXPORT", "AE", "NOPE", "CM")).build());

            assertEquals(Set.of("DM", "AE_EXPORT"), validated(result));
            assertArrayEquals(new Object[]
            {
                    "AE_EXPORT", "AE"
            }, only(log, Level.INFO, "  [alias] {0} declares domain {1}").getParameters());
            assertArrayEquals(new Object[]
            {
                    "NOPE", "CM"
            }, only(log, Level.WARNING, "did not match any library member").getParameters());
        }
    }


    /**
     * A supplemental member's alias is ignored with a WARNING naming it, and the member still loads
     * and is validated as itself.
     */
    @Test
    void aSupplementalMembersAliasIsWarnedAndTheMemberStillLoads() throws IOException
    {
        IDataTableManager manager = StudyValidationServiceLogTest.Fake.manager(Map.of(), "DM",
                "SUPPDM");
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(
                    customRun(manager).datasetDomainAliases(Map.of("SUPPDM", "DM")).build());

            assertArrayEquals(new Object[]
            {
                    "SUPPDM", "DM"
            }, only(log, Level.WARNING, "names a supplemental / relationship dataset")
                    .getParameters());
            assertTrue(containing(log, "  [alias] ").isEmpty(),
                    () -> String.valueOf(log.messages()));
            assertTrue(containing(log, "did not match any library member").isEmpty(),
                    "the alias named a member: it matched");
            assertEquals(Set.of("DM", "SUPPDM"), validated(result));
            for (DatasetExecutionSummary s : result.executionSummaries())
            {
                assertEquals(1, s.ruleExecutions().size(), s::toString);
                assertEquals("EXECUTED", s.ruleExecutions().get(0).status(), s::toString);
            }
        }
    }


    /**
     * DS-D5: a declared scenario is narrated as its member loads (INFO, the member and the
     * scenario) — a run that binds no CDASHIG then aborts on it — and a declaration naming no
     * member is warned, not aborted.
     */
    @Test
    void aDeclaredScenarioIsNarratedAndAnUnmatchedOneIsWarned() throws IOException
    {
        IDataTableManager manager = StudyValidationServiceLogTest.Fake.manager();
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationException e = assertThrows(StudyValidationException.class,
                    () -> run(customRun(manager)
                            .datasetCdashScenarios(Map.of("DM", "DM:Single date field")).build()));
            assertTrue(e.getMessage().contains("the run binds no CDASHIG"), e.getMessage());
            assertArrayEquals(new Object[]
            {
                    "DM", "Single date field"
            }, only(log, Level.INFO, "  [cdash-scenario] {0} declares scenario").getParameters());

            log.clear();
            StudyValidationResult result = run(customRun(manager)
                    .datasetCdashScenarios(Map.of("NOPE", "DM:Single date field")).build());
            assertEquals(Set.of("DM"), validated(result));
            assertArrayEquals(new Object[]
            {
                    "NOPE"
            }, only(log, Level.WARNING, "declared CDASH scenario for {0} did not match")
                    .getParameters());
            assertTrue(containing(log, "[cdash-scenario]").isEmpty(),
                    () -> String.valueOf(log.messages()));
        }
    }


    /**
     * E9 T2 review L2, for an IN-LIBRARY reference: a primary-library member outside the dataset
     * filter that is aliased to AE counts as AE, so an external reference AE is skipped (it would
     * shadow it).
     */
    @Test
    void anAliasedInLibraryReferenceTakesPrecedenceOverAnExternalOne() throws IOException
    {
        Path refDir = Files.createDirectory(tempDir.resolve("reference"));
        IDataTableManager manager = StudyValidationServiceLogTest.Fake
                .manager(Map.of(refDir, List.of("AE", "EX")), "DM", "AE_EXPORT");
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            run(customRun(manager).datasetFilter(Set.of("DM"))
                    .datasetDomainAliases(Map.of("AE_EXPORT", "AE"))
                    .referenceData(List.of(refDir.toString())).build());

            assertArrayEquals(new Object[]
            {
                    "AE"
            }, only(log, Level.INFO, "domain already loaded from primary library").getParameters());
            assertArrayEquals(new Object[]
            {
                    "EX"
            }, only(log, Level.INFO, "  [reference-data] {0} (loaded only if needed)")
                    .getParameters());
        }
    }


    /** {@code aManager}, opening every table {@link #OPEN_MILLIS} late. */
    private static IDataTableManager slowOpening(IDataTableManager aManager)
    {
        return (IDataTableManager) java.lang.reflect.Proxy
                .newProxyInstance(IDataTableManager.class.getClassLoader(), new Class<?>[]
                {
                        IDataTableManager.class
                }, (proxy, method, args) ->
                {
                    if ("getDataTable".equals(method.getName()))
                    {
                        Thread.sleep(OPEN_MILLIS);
                    }
                    try
                    {
                        return method.invoke(aManager, args);
                    }
                    catch (java.lang.reflect.InvocationTargetException e)
                    {
                        throw e.getCause();
                    }
                });
    }


    /**
     * The reported run time is the run's wall time in seconds: measured — it holds a table open
     * that takes {@link #OPEN_MILLIS} — and never more than the wall time, robust to a coarse
     * millisecond clock ({@link #CLOCK_SLACK_SECONDS}).
     */
    @Test
    void theReportedRunTimeIsTheRunsWallTimeInSeconds() throws IOException
    {
        StudyValidationParams params = customRun(
                slowOpening(StudyValidationServiceLogTest.Fake.manager())).build();
        long before = System.nanoTime();
        StudyValidationResult result = run(params);
        double wall = (System.nanoTime() - before) / 1e9;

        double reported = result.totalRuntimeSeconds();
        assertTrue(
                reported >= OPEN_MILLIS / 1000.0 - CLOCK_SLACK_SECONDS
                        && reported <= wall + CLOCK_SLACK_SECONDS,
                () -> "reported " + reported + " s for a run of " + wall + " s");
        assertEquals(String.format(java.util.Locale.ROOT, "%.2f seconds", reported),
                result.sections().conformanceDetails().get("Total_Runtime"),
                "the report's header carries the same figure");
    }


    /**
     * E9 T2 review L1: a store that resolves to an existing file has no R2 cause — {@code null},
     * the generic clause — while a named store that is no file has its own.
     */
    @Test
    void anExistingStoreHasNoR2Cause() throws IOException
    {
        Path store = tempDir.resolve("store.zip");
        new MetadataStoreWriter().publishedCtPackages(List.of()).write(store);
        IDataTableManager manager = StudyValidationServiceLogTest.Fake.manager();
        assertNull(StudyValidationService.r2Cause(StudyValidationParams.builder().manager(manager)
                .metadataStore(store.toString()).build()));
        assertEquals(net.cumba.corej.core.exec.LibraryAnswerability.STORE_NOT_A_FILE,
                StudyValidationService.r2Cause(StudyValidationParams.builder().manager(manager)
                        .metadataStore(tempDir.resolve("absent.zip").toString()).build()));
    }


    /** A selection that read no Trial Summary adds no note: {@code null}, never "". */
    @Test
    void aSelectionWithoutTrialSummaryEvidenceHasNoNote()
    {
        assertNull(StudyValidationService
                .trialSummaryNote(new CtSelection(CtSelection.Source.USER, List.of("sdtmct-x"))));
        assertNull(StudyValidationService
                .trialSummaryNote(new CtSelection(CtSelection.Source.NONE, List.of())));
    }


    /**
     * UG-D3: a hierarchy rule reading at the LLT CODE level of a MedDRA file below house format 3
     * names the re-install remedy too (the gap is {@code LLTCD}, not {@code LLT}).
     */
    @Test
    void anLltCodeGapOfAnOldMeddraFileNamesTheReinstall() throws IOException
    {
        Files.writeString(tempDir.resolve("meddra.json"), "{\"type\":\"meddra\","
                + "\"version\":\"27.0\",\"levels\":{\"PT\":{\"HEADACHE\":\"Headache\"},\"HLT\":"
                + "{\"HEADACHES NEC\":\"Headaches NEC\"},\"SOC\":{\"NERVOUS SYSTEM DISORDERS\":"
                + "\"Nervous system disorders\"}},\"hierarchy_by_level\":{\"HLT\":{\"Headaches"
                + " NEC\":{\"SOC\":[\"Nervous system disorders\"]}}}}");
        RuntimeDictionaryProvider dict = RuntimeDictionaryProvider.loadDirectory(tempDir);
        Rule rule = RulePackageLoader
                .loadFromString(
                        """
                                {"rules": {"R-LLTCD": {
                                  "Core": {"Id": "R-LLTCD"},
                                  "Executability": "Fully Executable",
                                  "Bindings": [{"name": "$p", "expression":
                                      "valid_external_dictionary_hierarchy(AELLTCD, AESOCCD, external_dictionary_type=\\"meddra\\")"}],
                                  "Check": {"all": [{"expression": "$p == false"}]}
                                }}}
                                """)
                .getRules().values().iterator().next();

        String basis = StudyValidationService.dictionaryBasis(dict, List.of(rule));

        assertNotNull(basis);
        assertTrue(basis.contains("(no LLTCD level in hierarchy_by_level: installed before house"
                + " format 3 — re-install the MedDRA dictionary)"), basis);
    }
}
