package net.cumba.corej.core.run;

import static net.cumba.corej.core.run.ProxyFakes.fake;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.stream.Stream;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredDataStructure;
import net.cumba.cdisc.metadata.store.StoredDataset;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.StoredVariableSet;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.manager.IDataTableLibraryRef;
import net.cumba.datatable.manager.IDataTableManager;
import net.cumba.datatable.manager.IDataTableRef;
import net.cumba.datatable.manager.ILibraryMemberRef;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.LoggerCapture;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * The run narrative {@link StudyValidationService} writes to its logger: which inputs it uses, what
 * it loads, the degradations it announces (a basis line, a CT mismatch, a skip forecast) and the
 * release of what it acquired. A WARNING that repeats a report field is checked against that field,
 * so the log and the report cannot say different things; an INFO line is identified by a stable
 * fragment and checked for its level and its arguments. Every line that is conditional is also
 * checked ABSENT on a run where its condition does not hold.
 */
class StudyValidationServiceLogTest
{

    private static final String LOGGER_NAME = StudyValidationService.class.getName();

    private static final List<String> CUSTOM_PRODUCT = List.of("standards/custom/1-0");

    @TempDir
    Path tempDir;

    @AfterEach
    void clearConfiguredStore()
    {
        System.clearProperty(StoreMetadataProviderFactory.STORE_PROPERTY);
    }

    // ------------------------------------------------------------------
    // Fixtures
    // ------------------------------------------------------------------


    private static IMetadataLibrary studyMeta()
    {
        return TestMetadataFixtures.lib("study").meta(MetadataKeys.STANDARD_NAME, "custom")
                .meta(MetadataKeys.STANDARD_VERSION, "1-0")
                .table(TestMetadataFixtures.table("DM").label("Demographics")
                        .className("Special-Purpose").structure("One record per subject")
                        .column(TestMetadataFixtures.column("USUBJID", 0, DataValueType.STRING)
                                .label("Unique Subject Identifier").core("Req").role("Identifier")
                                .build())
                        .build())
                .build();
    }


    /** A rules directory with one package {@code rules-<std>-<ver>.json} holding the rules. */
    private Path writeRules(String aStandard, String aVersion, String... aRules) throws IOException
    {
        Path dir = Files.createDirectory(tempDir.resolve("rules-" + System.nanoTime()));
        String file = "rules-" + aStandard + "-" + aVersion + ".json";
        Files.writeString(dir.resolve(file), "{\"rules\": {" + String.join(",", aRules) + "}}");
        new RulePackageManifest("test", List.of(
                new RulePackageManifest.Entry(file, "CDISC", aStandard, aVersion, 1, List.of())))
                        .writeTo(dir);
        return dir;
    }


    private static String plainRule(String aId)
    {
        return """
                "%s": {"Core": {"Id": "%s"},
                  "Check": {"expression": "var_exists(\\"USUBJID\\")"}}
                """.formatted(aId, aId);
    }


    private Path customRules() throws IOException
    {
        return writeRules("custom", "1-0", plainRule("CORE-LOG-1"));
    }


    private StudyValidationParams.Builder customRun(IDataTableManager aManager, Path aRules)
    {
        return StudyValidationParams.builder().manager(aManager).dataLibrary(tempDir.toString())
                .rulesDir(aRules.toString()).rulesPackages(List.of("custom-1-0"))
                .metadataProducts(CUSTOM_PRODUCT);
    }


    private static StudyValidationResult run(LoggerCapture aLog, StudyValidationParams aParams)
        throws IOException
    {
        aLog.clear();
        return new StudyValidationService("0.0.0-test").validate(aParams);
    }


    /** The one record whose message contains the fragment; fails when there is not exactly one. */
    private static LogRecord only(LoggerCapture aLog, String aFragment)
    {
        List<LogRecord> hits = aLog.records().stream()
                .filter(r -> r.getMessage() != null && r.getMessage().contains(aFragment)).toList();
        assertEquals(1, hits.size(), () -> aFragment + " in " + aLog.messages());
        return hits.get(0);
    }


    private static void absent(LoggerCapture aLog, String aFragment)
    {
        assertEquals(-1, aLog.indexOfMessageContaining(aFragment),
                () -> aFragment + " must not be logged: " + aLog.messages());
    }


    /**
     * The build user is root when a file it creates is owned by uid 0 (also under
     * {@code unshare -r}); a file system without the {@code unix} view has no uid to ask.
     */
    private static boolean runsAsRoot(Path aDir) throws IOException
    {
        if (!aDir.getFileSystem().supportedFileAttributeViews().contains("unix"))
        {
            return false;
        }
        Path probe = Files.createTempFile(aDir, "uid", ".probe");
        try
        {
            return ((Number) Files.getAttribute(probe, "unix:uid")).intValue() == 0;
        }
        finally
        {
            Files.delete(probe);
        }
    }


    /**
     * Skips unless the file system stores the flag: a probe file in {@code aDir}, given the test's
     * own {@code File} call, reads it back. The skip asks the file system only, never the test's
     * own lock.
     */
    private static void assumeReadLockStored(Path aDir) throws IOException
    {
        Path probe = Files.createTempFile(aDir, "mode", ".probe");
        try
        {
            assertTrue(probe.toFile().setReadable(false, false),
                    "premise: a probe file can be made unreadable");
            assumeTrue(readBitsCleared(probe),
                    "the file system keeps no mode bits (a probe file does not read them back)");
        }
        finally
        {
            assertTrue(probe.toFile().setReadable(true, false));
            Files.delete(probe);
        }
    }


    /** The read bits read back as cleared (a file system without POSIX bits keeps none). */
    private static boolean readBitsCleared(Path aPath) throws IOException
    {
        if (!aPath.getFileSystem().supportedFileAttributeViews().contains("posix"))
        {
            return false;
        }
        Set<PosixFilePermission> modes = Files.getPosixFilePermissions(aPath);
        return !modes.contains(PosixFilePermission.OWNER_READ)
                && !modes.contains(PosixFilePermission.GROUP_READ)
                && !modes.contains(PosixFilePermission.OTHERS_READ);
    }


    private static LogRecord at(Level aLevel, LogRecord aRecord)
    {
        assertEquals(aLevel, aRecord.getLevel(), aRecord.getMessage());
        return aRecord;
    }

    // ------------------------------------------------------------------
    // The plain run
    // ------------------------------------------------------------------


    /**
     * A sponsor-standard run: its data library, rules and threads, and — since
     * {@code PLAN-corej-engine-cdash-metadata} CE-D1 — the one degradation such a run always has:
     * the metadata store never serves standard {@code custom}, so the provider says so (its WARNING
     * line) and the report's basis line names that cause. Until CE-D1 the run took the study-only
     * provider, logged "not supported for metadata enrichment" and answered library lists from the
     * study's own metadata without a SKIP.
     */
    @Test
    void aPlainRunNamesItsDataLibraryRulesAndThreadsAndItsUnservedStandard() throws IOException
    {
        Path rules = customRules();
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME);
                LoggerCapture companionLog = LoggerCapture
                        .attach(CompanionSdtmDefaults.class.getName());
                LoggerCapture providerLog = LoggerCapture.attach(
                        net.cumba.corej.core.metadata.MetadataLibraryProvider.class.getName()))
        {
            StudyValidationResult result = run(log,
                    customRun(Fake.manager(), rules).ruleThreads(1).build());

            assertArrayEquals(new Object[]
            {
                    tempDir.toString()
            }, at(Level.INFO, only(log, "Using data library")).getParameters());
            Object[] loaded = at(Level.INFO, only(log, "rule(s) from")).getParameters();
            assertEquals(1, loaded[0], "one rule in the package");
            // real paths on both sides: on macOS the temp folder's /var is a link to /private/var,
            // and the log names the file the loader resolved
            assertEquals(rules.resolve("rules-custom-1-0.json").toRealPath(),
                    Path.of(String.valueOf(loaded[1])).toRealPath());
            assertArrayEquals(new Object[]
            {
                    1, " (sequential)"
            }, at(Level.INFO, only(log, "Rule worker threads per dataset")).getParameters());
            assertArrayEquals(new Object[]
            {
                    "custom 1-0"
            }, at(Level.WARNING, only(providerLog, "is not served by the metadata store"))
                    .getParameters());
            Object basis = result.sections().conformanceDetails().get("Library_Metadata_Basis");
            assertNotNull(basis, "the report names the unserved standard");
            assertTrue(basis.toString()
                    .startsWith("unavailable — standard custom 1-0 is not served by the metadata"
                            + " store for this run;"),
                    basis.toString());
            assertArrayEquals(new Object[]
            {
                    basis
            }, at(Level.WARNING, only(log, "Library metadata basis")).getParameters());
            absent(log, "not supported for metadata enrichment");

            // Otherwise a plain run over a single library: none of the conditional lines.
            absent(log, "Using metadata overlay");
            absent(log, "Using define.xml as both");
            absent(log, "Define metadata basis");
            absent(log, "CT declaration mismatch");
            absent(log, "CT Packages is blank");
            absent(log, "Cross-standard datasets known");
            absent(log, "Dictionary basis");
            absent(log, "will be SKIPPED for want of metadata");
            absent(log, "Could not release library");
            absent(log, "[reference");
            absent(log, "[skipped]");
            absent(log, "Rules file");
            // the wrap's own logger since D11 (9f655cb2): asserted where it would be logged
            absent(companionLog, "No companion SDTM product");
        }
    }


    @Test
    void parallelRuleThreadsAreNamedWithoutTheSequentialNote() throws IOException
    {
        Path rules = customRules();
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            run(log, customRun(Fake.manager(), rules).ruleThreads(2).build());

            assertArrayEquals(new Object[]
            {
                    2, ""
            }, at(Level.INFO, only(log, "Rule worker threads per dataset")).getParameters());
        }
    }


    @Test
    void aCallersCtResolutionNoteIsWarnedAsTheReportsMismatchLine() throws IOException
    {
        Path rules = customRules();
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log, customRun(Fake.manager(), rules)
                    .ctResolutionNote("<recent> resolved to sdtmct-2024-09-27").build());

            assertEquals("<recent> resolved to sdtmct-2024-09-27",
                    result.conformance().ctDeclarationMismatch(), "premise");
            assertArrayEquals(new Object[]
            {
                    result.conformance().ctDeclarationMismatch()
            }, at(Level.WARNING, only(log, "CT declaration mismatch")).getParameters());
        }
    }

    // ------------------------------------------------------------------
    // Define-XML inputs
    // ------------------------------------------------------------------


    @Test
    void anUnparseableDefineOverlayIsNamedAndItsDegradedBasisWarned() throws IOException
    {
        Path rules = customRules();
        Path define = Files.writeString(tempDir.resolve("define.xml"), "<ODM><unclosed>");
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log,
                    customRun(Fake.manager(), rules).defineXmlPath(define.toString()).build());

            assertArrayEquals(new Object[]
            {
                    define
            }, at(Level.INFO, only(log, "Using metadata overlay (define.xml)")).getParameters());
            Object[] parse = at(Level.WARNING, only(log, "Direct Define-XML parse failed"))
                    .getParameters();
            assertEquals(define.toString(), parse[0]);
            assertInstanceOf(Exception.class, parse[1], "the parse failure travels as the cause");
            Object basis = result.sections().conformanceDetails().get("Define_Metadata_Basis");
            assertNotNull(basis, "premise: the report carries the degraded basis");
            assertArrayEquals(new Object[]
            {
                    basis
            }, at(Level.WARNING, only(log, "Define metadata basis")).getParameters());
        }
    }


    @Test
    void aDefineStandingInForTheDataIsNamedAndItsVlmStructureWarningsReported() throws IOException
    {
        Path rules = customRules();
        Path define = Files.writeString(tempDir.resolve("define-vlm.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <ODM xmlns:def="http://www.cdisc.org/ns/def/v2.1" ODMVersion="1.3.2"
                     FileType="Snapshot" FileOID="DEF.LOG" CreationDateTime="2026-01-01T00:00:00">
                  <Study OID="S1">
                    <MetaDataVersion OID="MDV.1" Name="Log" DefineVersion="2.1.0">
                      <ItemGroupDef OID="IG.DM" Name="DM" Domain="DM" Repeating="No"
                                    Purpose="Tabulation" SASDatasetName="DM">
                        <ItemRef ItemOID="IT.DM.USUBJID" OrderNumber="1" Mandatory="Yes"/>
                      </ItemGroupDef>
                      <ItemDef OID="IT.DM.USUBJID" Name="USUBJID" DataType="text" Length="20">
                        <def:ValueListRef ValueListOID="VL.DM.USUBJID"/>
                      </ItemDef>
                      <ItemDef OID="IT.DM.USUBJID.X" Name="USUBJID_X" DataType="text" Length="20"/>
                      <def:ValueListDef OID="VL.DM.USUBJID">
                        <ItemRef ItemOID="IT.DM.USUBJID.X" OrderNumber="1" Mandatory="No"/>
                      </def:ValueListDef>
                    </MetaDataVersion>
                  </Study>
                </ODM>
                """);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            run(log, customRun(Fake.manager(), rules).dataLibrary(null)
                    .defineXmlPath(define.toString()).build());

            assertArrayEquals(new Object[]
            {
                    define
            }, at(Level.INFO, only(log, "Using define.xml as both data + metadata"))
                    .getParameters());
            assertArrayEquals(new Object[]
            {
                    "no WhereClauseRef on 1 ItemRef; such an ItemRef can never match a record:"
                            + " ValueListDef VL.DM.USUBJID ItemRef IT.DM.USUBJID.X"
            }, at(Level.WARNING, only(log, "Define-XML value-level metadata")).getParameters());
            absent(log, "Using data library");
            absent(log, "Direct Define-XML parse failed");
            absent(log, "Define metadata basis");
        }
    }

    // ------------------------------------------------------------------
    // Skip forecast, basis lines
    // ------------------------------------------------------------------


    @Test
    void aDefineDependentRuleWithoutADefineIsForecastAsSkipped() throws IOException
    {
        Path rules = writeRules("custom", "1-0", plainRule("CORE-LOG-1"), """
                "CORE-LOG-DEF": {"Core": {"Id": "CORE-LOG-DEF"},
                  "Bindings": [{"name": "$defined", "expression": "define_dataset_names()"}],
                  "Check": {"expression": "\\"DM\\" not in $defined"}}
                """);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            run(log, customRun(Fake.manager(), rules).build());

            assertArrayEquals(new Object[]
            {
                    1, 0, 0, 1, 1
            }, at(Level.INFO, only(log, "will be SKIPPED for want of metadata")).getParameters(),
                    "one rule skips: none of no library-dependent, one of one define-dependent");
            assertArrayEquals(new Object[]
            {
                    List.of()
            }, at(Level.FINE, only(log, "library-dependent, skipped")).getParameters());
            assertArrayEquals(new Object[]
            {
                    List.of("CORE-LOG-DEF")
            }, at(Level.FINE, only(log, "define-dependent, skipped")).getParameters());
        }
    }


    @Test
    void anSdtmRunWithoutAStoreWarnsTheReportsLibraryBasis() throws IOException
    {
        Path rules = writeRules("sdtmig", "3-4", plainRule("CORE-LOG-SDTM"));
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log,
                    customRun(Fake.manager(), rules).rulesPackages(List.of("sdtmig-3-4"))
                            .metadataProducts(List.of("standards/sdtmig/3-4")).build());

            Object basis = result.sections().conformanceDetails().get("Library_Metadata_Basis");
            assertNotNull(basis, "premise: a store-less SDTM run is degraded and says so");
            assertArrayEquals(new Object[]
            {
                    basis
            }, at(Level.WARNING, only(log, "Library metadata basis")).getParameters());
            absent(log, "not supported for metadata enrichment");
        }
    }


    @Test
    void aDictionaryRuleWithoutItsDictionaryWarnsTheReportsDictionaryBasis() throws IOException
    {
        Path rules = writeRules("custom", "1-0",
                """
                        "CORE-LOG-DICT": {"Core": {"Id": "CORE-LOG-DICT"},
                          "Executability": "Fully Executable",
                          "Bindings": [{"name": "$terms", "expression":
                              "valid_external_dictionary_value(USUBJID, external_dictionary_type=\\"meddra\\", dictionary_term_type=\\"PT\\")"}],
                          "Check": {"all": [{"expression": "not empty($terms)"}]}}
                        """);
        Path noDictionaries = Files.createDirectory(tempDir.resolve("no-dictionaries"));
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log, customRun(Fake.manager(), rules)
                    .dictionariesDir(noDictionaries.toString()).build());

            Object basis = result.sections().conformanceDetails().get("Dictionary_Basis");
            assertNotNull(basis, "premise: the meddra rule cannot be answered");
            assertArrayEquals(new Object[]
            {
                    basis
            }, at(Level.WARNING, only(log, "Dictionary basis")).getParameters());
        }
    }


    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "File.setReadable(false) cannot revoke read"
            + " access on Windows, so the IOException branch is unreachable there")
    void anUnloadableDictionaryDirectoryIsWarnedNamingIt() throws IOException
    {
        assumeFalse(runsAsRoot(tempDir),
                "runs as root, which reads an unreadable folder; CI runs as uid 1000");
        assumeReadLockStored(tempDir);
        Path unreadable = Files.createDirectory(tempDir.resolve("unreadable-dictionaries"));
        java.io.File dir = unreadable.toFile();
        assertTrue(dir.setReadable(false, false), "premise: the directory can be made unreadable");
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            assertTrue(readBitsCleared(unreadable),
                    "the lock took effect (its bits read back as set)");
            assertFalse(Files.isReadable(unreadable),
                    "a non-root user must be refused an unreadable folder");
            assertEquals(null,
                    StudyValidationService.buildDictionaryProvider(unreadable.toString(), Map.of()),
                    "an unloadable store yields no provider, so every dictionary rule SKIPs");

            Object[] warned = at(Level.WARNING,
                    only(log, "Could not load external dictionaries from")).getParameters();
            assertEquals(unreadable, warned[0]);
            assertNotNull(warned[1], "the load failure's message");
        }
        finally
        {
            assertTrue(dir.setReadable(true, false));
        }
    }


    /**
     * No dictionary directory configured or present: no provider, so every dictionary rule SKIPs,
     * and the run says so at INFO, naming the three ways to configure a store.
     */
    @Test
    void aMissingDictionaryDirectoryIsNarratedAtInfo()
    {
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            assertEquals(null,
                    StudyValidationService.dictionaryProviderFrom(java.util.Optional.empty(),
                            Map.of()),
                    "no directory yields no provider, so every dictionary rule SKIPs");
            String told = at(Level.INFO, only(log, "No dictionary directory configured or present"))
                    .getMessage();
            assertTrue(told.contains("dictionary rules will SKIP"), told);
            assertTrue(told.contains("--dictionaries-dir"), told);
            assertTrue(told.contains("COREJ_DICTIONARIES_DIR"), told);
            assertTrue(told.contains("-Dcorej.dictionariesDir"), told);
        }
    }

    // ------------------------------------------------------------------
    // Library members, reference libraries, rule files
    // ------------------------------------------------------------------


    @Test
    void membersOutsideTheFilterAndReferenceLibrariesAreListed() throws IOException
    {
        Path rules = customRules();
        Path refDir = Files.createDirectory(tempDir.resolve("reference"));
        IDataTableManager manager = Fake.manager(Map.of(refDir, List.of("DM", "EX")), "DM", "TS");
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            run(log, customRun(manager, rules).datasetFilter(Set.of("DM"))
                    .referenceData(List.of(refDir.toString())).build());

            assertArrayEquals(new Object[]
            {
                    "TS"
            }, at(Level.INFO, only(log, "  [reference] ")).getParameters());
            assertArrayEquals(new Object[]
            {
                    refDir.toString()
            }, at(Level.INFO, only(log, "Loading reference library")).getParameters());
            assertArrayEquals(new Object[]
            {
                    "DM"
            }, at(Level.INFO, only(log, "domain already loaded from primary library"))
                    .getParameters());
            assertArrayEquals(new Object[]
            {
                    "EX"
            }, at(Level.INFO, only(log, "  [reference-data] {0} (loaded only if needed)"))
                    .getParameters());
        }
    }


    /**
     * E9 T2 review L2: a target aliased to a domain ({@code --dataset-domain AE_EXPORT=AE}) is that
     * domain for the reference library's precedence too — the reference {@code AE} is skipped, as a
     * target named {@code AE} would skip it. Loaded, it would shadow the target: a cross-dataset
     * read of {@code AE} resolves the exact name first ({@code SplitDomainResolution.byName}).
     */
    @Test
    void anAliasedTargetsDomainTakesPrecedenceOverAReferenceOfThatName() throws IOException
    {
        Path rules = customRules();
        Path refDir = Files.createDirectory(tempDir.resolve("reference-aliased"));
        IDataTableManager manager = Fake.manager(Map.of(refDir, List.of("AE", "EX")), "AE_EXPORT");
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            run(log, customRun(manager, rules).datasetDomainAliases(Map.of("AE_EXPORT", "AE"))
                    .referenceData(List.of(refDir.toString())).build());

            assertArrayEquals(new Object[]
            {
                    "AE"
            }, at(Level.INFO, only(log, "domain already loaded from primary library"))
                    .getParameters());
            assertArrayEquals(new Object[]
            {
                    "EX"
            }, at(Level.INFO, only(log, "  [reference-data] {0} (loaded only if needed)"))
                    .getParameters());
        }
    }


    @Test
    void designatedRuleFilesAreSkippedAsDataAndTheirSelectionNarrated() throws IOException
    {
        Path rules = customRules();
        Path pkgFile = rules.resolve("rules-custom-1-0.json");
        Path missing = tempDir.resolve("no-such-rules.json");
        // The rules package lives where the data library lists it as a member.
        IDataTableManager manager = Fake.manager(Map.of(), "DM", "RULES=" + pkgFile.toUri());
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log, customRun(manager, rules)
                    .rulesFiles(List.of(pkgFile.toString(), missing.toString())).build());

            assertEquals(List.of("DM"),
                    result.datasets().stream().map(d -> String.valueOf(d.domain())).toList(),
                    "the rules file is not validated as a dataset");
            assertArrayEquals(new Object[]
            {
                    "RULES"
            }, at(Level.INFO, only(log, "designated define.xml/rules file")).getParameters());
            assertArrayEquals(new Object[]
            {
                    missing
            }, at(Level.WARNING, only(log, "Rules file not found")).getParameters());
            assertArrayEquals(new Object[]
            {
                    pkgFile
            }, at(Level.INFO, only(log, "is already selected by --rules-package")).getParameters());
        }
    }


    /**
     * RV-P16b M1: a caller may name a rules file by its REAL path - the data browser's runner does
     * - while the library lists it through a link; it is still skipped as data, not validated as a
     * table.
     */
    @Test
    void aRulesFileNamedByItsRealPathIsSkippedAsDataThoughTheLibraryListsItThroughALink()
        throws IOException
    {
        Path rules = customRules();
        Path pkgFile = rules.resolve("rules-custom-1-0.json");
        Path alias = tempDir.resolve("alias-" + System.nanoTime());
        try
        {
            Files.createSymbolicLink(alias, rules);
        }
        catch (UnsupportedOperationException | IOException ex)
        {
            assumeTrue(false, "no symbolic links here: " + ex);
        }
        IDataTableManager manager = Fake.manager(Map.of(), "DM",
                "RULES=" + alias.resolve("rules-custom-1-0.json").toUri());
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log, customRun(manager, rules)
                    .rulesFiles(List.of(pkgFile.toRealPath().toString())).build());

            assertEquals(List.of("DM"),
                    result.datasets().stream().map(d -> String.valueOf(d.domain())).toList(),
                    "the rules file is not validated as a dataset");
        }
    }


    @Test
    void aReleaseThatFailsIsWarnedAndTheRunStillCompletes() throws IOException
    {
        Path rules = customRules();
        Fake fake = new Fake(Map.of(), List.of("DM"));
        fake.releaseFailure = new IllegalStateException("release refused");
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log, customRun(fake.proxy(), rules).build());

            assertNotNull(result);
            Object[] warned = at(Level.WARNING, only(log, "Could not release library"))
                    .getParameters();
            assertEquals(fake.acquired.get(0), warned[0], "the data library is named");
            assertEquals("java.lang.IllegalStateException: release refused", warned[1]);
        }
    }

    // ------------------------------------------------------------------
    // An ADaM run with its companion served from the store
    // ------------------------------------------------------------------


    @Test
    void anAdamRunNamesItsStoreItsCompanionAndItsCrossStandardDatasets() throws IOException
    {
        Path store = tempDir.resolve("store.zip");
        StoredVariable usubjid = StoredVariable.builder().name("USUBJID").ordinal("1").core("Req")
                .simpleDatatype("Char").build();
        StoredProduct sdtm = StoredProduct.builder().key("standards/sdtmig/3-4").version("3-4")
                .classes(List.of(new StoredClass("SpecialPurpose", null, "1", List.of(),
                        List.of(new StoredDataset("DM", "Demographics", "1", null, List.of(usubjid),
                                null, null),
                                new StoredDataset("EX", "Exposure", "2", null, List.of(usubjid),
                                        null, null)),
                        null, List.of(), List.of(), List.of())))
                .build();
        StoredProduct adam = StoredProduct.builder().key("standards/adam/adamig-1-3").version("1-3")
                .dataStructures(
                        List.of(new StoredDataStructure("ADSL", null, "1",
                                "SUBJECT LEVEL ANALYSIS DATASET", null,
                                List.of(new StoredVariableSet("Identifier", null, "1",
                                        List.of(StoredVariable.builder().name("USUBJID")
                                                .ordinal("1").core("Req").build()),
                                        null)),
                                null)))
                .build();
        new MetadataStoreWriter().addProduct(sdtm).addProduct(adam).publishedCtPackages(List.of())
                .productCatalogue(List.of("standards/sdtmig/3-4", "standards/adam/adamig-1-3"))
                .write(store);
        Path rules = customRules();
        List<String> products = List.of("standards/adam/adamig-1-3", "standards/sdtmig/3-4");
        // The companion line is CompanionSdtmDefaults.wrap's since PLAN-corej-engine-followups-0e
        // D11 (9f655cb2 moved the wrap and its logging out of this service so the .cdt harness
        // shares it); it is captured on that class's logger (J-a fold: the assertion was red
        // against the service's logger alone).
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME);
                LoggerCapture companionLog = LoggerCapture
                        .attach(CompanionSdtmDefaults.class.getName()))
        {
            run(log, customRun(Fake.manager(), rules).metadataProducts(products)
                    .metadataStore(store.toString()).build());

            Object[] used = at(Level.INFO, only(log, "Using unified metadata store at"))
                    .getParameters();
            assertEquals(store.toString(), String.valueOf(used[0]));
            RunStandard adamig = RunStandard.of("standards/adam/adamig-1-3");
            assertEquals(adamig.standard(), used[1]);
            assertEquals(adamig.version(), used[2]);
            assertEquals(products, used[3]);
            assertArrayEquals(new Object[]
            {
                    java.util.Objects.requireNonNull(CompanionSdtmDefaults.resolve(products))
                            .display()
            }, at(Level.INFO, only(companionLog, "Companion SDTM domains for standard_domains"))
                    .getParameters());
            assertArrayEquals(new Object[]
            {
                    2
            }, at(Level.INFO, only(log, "Cross-standard datasets known to this run"))
                    .getParameters(), "DM and EX, from the companion's catalogue");
        }
    }

    // ------------------------------------------------------------------
    // A Mockito-free manager: libraries by path, members by name
    // ------------------------------------------------------------------

    /**
     * A fake {@link IDataTableManager}: any library URI opens a reference; a library whose path is
     * a key of the member map lists those members, every other library lists the primary members. A
     * member is a name ({@code DM}), or {@code NAME=uri} to give it a URI of its own; its table is
     * a two-row table of that name with a {@code USUBJID} column.
     */
    static final class Fake
    {

        private final Map<Path, List<String>> membersByLibrary;

        private final List<String> primary;

        final List<IDataTableLibraryRef> acquired = new ArrayList<>();

        @Nullable
        RuntimeException releaseFailure;

        private final Map<Object, String> tableOfRef = new LinkedHashMap<>();

        Fake(Map<Path, List<String>> aMembersByLibrary, List<String> aPrimary)
        {
            membersByLibrary = aMembersByLibrary;
            primary = aPrimary;
        }


        static IDataTableManager manager()
        {
            return new Fake(Map.of(), List.of("DM")).proxy();
        }


        static IDataTableManager manager(Map<Path, List<String>> aMembersByLibrary,
                String... aPrimary)
        {
            return new Fake(aMembersByLibrary, List.of(aPrimary)).proxy();
        }


        IDataTableManager proxy()
        {
            return fake(IDataTableManager.class, this::answer);
        }


        private @Nullable Object answer(Method aMethod, Object[] aArgs)
        {
            return switch (aMethod.getName())
            {
            case "getLibraryRef" -> aArgs[0] instanceof URI uri ? open(uri) : null;
            case "getLibraryMembers" -> members((IDataTableLibraryRef) aArgs[0]);
            case "getDataTableRef" -> tableRef((ILibraryMemberRef) aArgs[0]);
            case "getDataTable" -> table(tableOfRef.get(aArgs[0]));
            case "getMetadataLibrary" -> studyMeta();
            case "releaseLibraryRef" -> release();
            default -> null;
            };
        }


        private @Nullable Object release()
        {
            if (releaseFailure != null)
            {
                throw releaseFailure;
            }
            return null;
        }


        private IDataTableLibraryRef open(URI aUri)
        {
            IDataTableLibraryRef ref = fake(IDataTableLibraryRef.class,
                    (m, a) -> switch (m.getName())
                    {
                    case "getUri" -> aUri.toString();
                    case "toString" -> "library " + aUri;
                    default -> null;
                    });
            acquired.add(ref);
            return ref;
        }


        private Stream<ILibraryMemberRef> members(IDataTableLibraryRef aLibrary)
        {
            URI uri = URI.create(aLibrary.getUri());
            List<String> names = "file".equals(uri.getScheme())
                    ? membersByLibrary.getOrDefault(Path.of(uri).normalize(), primary)
                    : primary;
            return names.stream().map(Fake::member);
        }


        private static ILibraryMemberRef member(String aSpec)
        {
            int eq = aSpec.indexOf('=');
            String name = eq < 0 ? aSpec : aSpec.substring(0, eq);
            String uri = eq < 0
                    ? "file:///study/" + name.toLowerCase(java.util.Locale.ROOT) + ".csv"
                    : aSpec.substring(eq + 1);
            return fake(ILibraryMemberRef.class, (m, a) -> switch (m.getName())
            {
            case "getName" -> name;
            case "getUri" -> uri;
            default -> null;
            });
        }


        private IDataTableRef tableRef(ILibraryMemberRef aMember)
        {
            IDataTableRef ref = fake(IDataTableRef.class, (m, a) -> null);
            tableOfRef.put(ref, aMember.getName());
            return ref;
        }


        private static IDataTable table(@Nullable String aName)
        {
            return MockTable.of().name(String.valueOf(aName)).col("USUBJID", "SUBJ-001", "SUBJ-002")
                    .build();
        }
    }
}
