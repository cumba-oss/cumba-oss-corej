package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.metadata.store.CtStandardRef;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.corej.core.model.Scope;
import net.cumba.corej.core.model.StandardRef;
import net.cumba.corej.core.report.ReportAssembler;
import net.cumba.corej.core.run.StudyValidationService.StandardKind;
import net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider;
import net.cumba.datatable.manager.IDataTableManager;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What {@link StudyValidationService} hands back, asserted as content rather than as size: its
 * package-private selection helpers (exact lists, both outcomes of each filter) and the result of a
 * real run over a Mockito-free manager (the dataset details read off the file and the loaded table,
 * a reference library's datasets, the rules a cleared filter keeps, the dictionary versions).
 */
class StudyValidationServiceResultContentTest
{

    private static final List<String> CUSTOM_PRODUCT = List.of("standards/custom/1-0");

    private static final Instant CONTAINER_MTIME = Instant.parse("2026-04-02T08:30:00Z");

    @TempDir
    Path tempDir;

    @AfterEach
    void clearConfiguredStore()
    {
        System.clearProperty(StoreMetadataProviderFactory.STORE_PROPERTY);
    }

    // ------------------------------------------------------------------
    // Selection helpers
    // ------------------------------------------------------------------


    @Test
    void standardKindIsReadFromTheStandardName()
    {
        assertEquals(StandardKind.UNKNOWN, StandardKind.fromName(null));
        assertEquals(StandardKind.SDTM, StandardKind.fromName("SDTMIG"));
        assertEquals(StandardKind.SDTM, StandardKind.fromName("send"));
        assertEquals(StandardKind.SDTM, StandardKind.fromName("sendig"));
        assertEquals(StandardKind.ADAM, StandardKind.fromName("adamig"));
        assertEquals(StandardKind.UNKNOWN, StandardKind.fromName("custom"));
        assertEquals(StandardKind.UNKNOWN, StandardKind.fromName("sendig-dart"),
                "only send / sendig themselves are SEND names");
    }


    /** The ids of one root, newest first — whatever order they were selected in. */
    @Test
    void ctIdsWithPrefixAreTheRootsIdsNewestFirst()
    {
        assertEquals(List.of("sdtmct-2024-03-29", "sdtmct-2023-12-15"),
                StudyValidationService.ctIdsWithPrefix(
                        List.of("sdtmct-2023-12-15", "adamct-2024-03-29", "sdtmct-2024-03-29"),
                        "sdtmct"));
    }


    @Test
    void consumedRootDeclarationsKeepOnlyTheConsumedRoots()
    {
        CtStandardRef sdtm = CtStandardRef.of("SDTM", "2024-03-29");
        CtStandardRef adam = CtStandardRef.of("ADaM", "2024-03-29");
        CtStandardRef define = CtStandardRef.of("DEFINE-XML", "2024-03-29");

        assertEquals(List.of(sdtm, define), StudyValidationService.consumedRootDeclarations(
                List.of(sdtm, adam, define), List.of("sdtmct", "define")));
    }


    /** A package declaring its primary standard decides the run standard; the products do not. */
    @Test
    void theDeclaredPrimaryIsTheRunStandard()
    {
        RunStandard run = StudyValidationService.runStandardOf(
                List.of(new StandardRef("sdtmig/3-4", StandardRef.Role.PRIMARY)),
                List.of("standards/adam/adamig-1-3"));

        assertEquals(RunStandard.of("sdtmig/3-4"), run);
        assertEquals("sdtmig", run.standard());
        assertEquals("3-4", run.version());
    }


    /**
     * A declared standard with a blank id names nothing: the run keeps exactly its own products.
     */
    @Test
    void aBlankDeclaredIdAddsNoProduct()
    {
        StudyValidationParams params = StudyValidationParams.builder()
                .manager(StudyValidationServiceLogTest.Fake.manager())
                .metadataProducts(CUSTOM_PRODUCT).build();

        assertEquals(CUSTOM_PRODUCT, StudyValidationService.effectiveMetadataProducts(params,
                List.of(new StandardRef("  ", StandardRef.Role.PRIMARY))));
    }


    /**
     * The manifest cache answers for the package's OWN file only: another entry's standards are not
     * borrowed, and a file the manifest does not list declares nothing.
     */
    @Test
    void theManifestCacheAnswersOnlyForThePackagesOwnFile() throws IOException
    {
        RulePackageManifest manifest = new RulePackageManifest(List.of(
                new RulePackageManifest.Entry("rules-first-1-0.json", "CDISC", "first", "1-0", 0,
                        List.of(new StandardRef("adam/adamig-1-3", StandardRef.Role.PRIMARY))),
                new RulePackageManifest.Entry("rules-second-1-0.json", "CDISC", "second", "1-0", 0,
                        List.of(new StandardRef("sdtmig/3-4", StandardRef.Role.PRIMARY)))));
        RulePackage pkg = new RulePackage();

        assertEquals(List.of(new StandardRef("sdtmig/3-4", StandardRef.Role.PRIMARY)),
                StudyValidationService.declaredStandards(tempDir.resolve("rules-second-1-0.json"),
                        pkg, manifest));
        assertEquals(List.of(), StudyValidationService
                .declaredStandards(tempDir.resolve("rules-unlisted-1-0.json"), pkg, manifest));
    }


    /** {@code rules-.json} has no short name, so it is not offered as a package. */
    @Test
    void aPackageFileWithAnEmptyShortNameIsNotListed() throws IOException
    {
        Files.writeString(tempDir.resolve("rules-.json"), "{\"rules\": {}}");
        Files.writeString(tempDir.resolve("rules-sdtmig-3-4.json"), "{\"rules\": {}}");

        assertEquals(List.of("sdtmig-3-4"), StudyValidationService.availableShortNames(tempDir));
    }


    @Test
    void rulesInUseCaseAnswersTheRulesTheUseCaseReaches()
    {
        Rule plain = rule("CORE-1", null);
        Rule indh = rule("CORE-2", "INDH");
        Rule prod = rule("CORE-3", "PROD");
        List<Rule> selection = List.of(plain, indh, prod);

        assertEquals(selection, StudyValidationService.rulesInUseCase(selection, null),
                "no use case: the selection itself");
        assertEquals(List.of(plain, indh),
                StudyValidationService.rulesInUseCase(selection, "INDH"));
    }


    /** The explicit dictionary store is loaded in-process and answers its terms and version. */
    @Test
    void anExplicitDictionaryStoreIsLoaded() throws IOException
    {
        Path store = meddraStore();

        RuntimeDictionaryProvider p = StudyValidationService
                .buildDictionaryProvider(store.toString(), Map.of("meddra", "27.0"));

        assertNotNull(p);
        assertEquals("27.0", p.versionOf("meddra"));
        assertTrue(p.isValidTerm("meddra", "PT", "Headache"));
    }

    // ------------------------------------------------------------------
    // A real run
    // ------------------------------------------------------------------


    /**
     * Dataset_Details: the file's directory, size and modification time, and the label-less loaded
     * table's row and column counts, captured on the validator's load.
     */
    @Test
    void theDatasetDetailsCarryTheFileAndTheLoadedTable() throws IOException
    {
        Path file = Files.write(tempDir.resolve("dm.csv"), new byte[2500]);
        Instant mtime = Instant.parse("2026-03-01T10:15:30Z");
        Files.setLastModifiedTime(file, FileTime.from(mtime));
        IDataTableManager manager = StudyValidationServiceLogTest.Fake.manager(Map.of(),
                "DM=" + file.toUri());

        StudyValidationResult result = run(customRun(manager, customRules()).build());

        ReportAssembler.DatasetInfo dm = result.datasets().get(0);
        assertEquals(1, result.datasets().size());
        assertEquals("dm.csv", dm.filename());
        assertEquals(tempDir.toString(), dm.path());
        assertEquals(LocalDateTime.ofInstant(mtime, ZoneId.systemDefault())
                .format(DateTimeFormatter.ISO_LOCAL_DATE_TIME), dm.modificationDate());
        assertEquals(2.5, dm.sizeKb());
        assertEquals(2L, dm.length());
        assertEquals(1, dm.columns());
        assertEquals("DM", dm.domain());
    }


    /**
     * The members of a single-file library (xlsx sheets, a multi-member XPT or CDT, .rda frames)
     * carry a {@code #fragment}: the run validates every member, and each Dataset_Details row names
     * the container file, its directory, size and modification time.
     */
    @Test
    void aSingleFileLibrarysMembersDetailTheContainerFile() throws IOException
    {
        Path file = containerFile();
        IDataTableManager manager = StudyValidationServiceLogTest.Fake.manager(Map.of(),
                "DM=" + file.toUri() + "#DM", "AE=" + file.toUri() + "#AE");

        StudyValidationResult result = run(customRun(manager, customRules()).build());

        assertContainerDetails(result);
        assertEquals(4, result.findingCount(), "both members validated, two rows each");
    }


    /**
     * A designated define.xml is still skipped as data beside the {@code #fragment} members of a
     * single-file library, which are compared by their container file and validated.
     */
    @Test
    void aDesignatedDefineIsSkippedBesideASingleFileLibrarysMembers() throws IOException
    {
        Path file = containerFile();
        Path define = Files.writeString(tempDir.resolve("define.xml"), "<ODM><unclosed>");
        IDataTableManager manager = StudyValidationServiceLogTest.Fake.manager(Map.of(),
                "DM=" + file.toUri() + "#DM", "DEFINE=" + define.toUri(),
                "AE=" + file.toUri() + "#AE");

        StudyValidationResult result = run(
                customRun(manager, customRules()).defineXmlPath(define.toString()).build());

        assertContainerDetails(result);
    }


    /** The library's container file: 3 000 zero bytes, modified at {@link #CONTAINER_MTIME}. */
    private Path containerFile() throws IOException
    {
        Path file = Files.write(tempDir.resolve("sdtm.xlsx"), new byte[3000]);
        Files.setLastModifiedTime(file, FileTime.from(CONTAINER_MTIME));
        return file;
    }


    private void assertContainerDetails(StudyValidationResult aResult)
    {
        assertEquals(List.of("DM", "AE"),
                aResult.datasets().stream().map(ReportAssembler.DatasetInfo::domain).toList());
        for (ReportAssembler.DatasetInfo d : aResult.datasets())
        {
            assertEquals("sdtm.xlsx", d.filename(), d.domain());
            assertEquals(tempDir.toString(), d.path(), d.domain());
            assertEquals(
                    LocalDateTime.ofInstant(CONTAINER_MTIME, ZoneId.systemDefault())
                            .format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
                    d.modificationDate(), d.domain());
            assertEquals(3.0, d.sizeKb(), d.domain());
            assertEquals(2L, d.length(), d.domain());
        }
    }


    /**
     * Two members whose names differ only in case are one validator target (the later wins), so the
     * earlier one is never loaded by the run; its Dataset_Details row loads it then, and still
     * reports the table's counts.
     */
    @Test
    void aShadowedTargetIsLoadedForItsDatasetDetails() throws IOException
    {
        IDataTableManager manager = StudyValidationServiceLogTest.Fake.manager(Map.of(), "DM",
                "dm");

        StudyValidationResult result = run(customRun(manager, customRules()).build());

        assertEquals(List.of("DM", "dm"),
                result.datasets().stream().map(ReportAssembler.DatasetInfo::domain).toList());
        for (ReportAssembler.DatasetInfo d : result.datasets())
        {
            assertEquals(2L, d.length(), d.domain());
            assertEquals(1, d.columns(), d.domain());
        }
    }


    /**
     * A reference library's datasets join the study's inventory: {@code dataset_names()} sees EX,
     * so the dataset-level check fires — and without the reference library it fires on none.
     */
    @Test
    void aReferenceLibrarysDatasetsAreInTheInventory() throws IOException
    {
        Path refDir = Files.createDirectory(tempDir.resolve("reference"));
        IDataTableManager manager = StudyValidationServiceLogTest.Fake
                .manager(Map.of(refDir, List.of("EX")), "DM");
        Path rules = writeRules("custom", "1-0",
                ruleWithCheck("CORE-INV-1", "\\\"EX\\\" in dataset_names()"));

        StudyValidationResult withReference = run(
                customRun(manager, rules).referenceData(List.of(refDir.toString())).build());
        StudyValidationResult without = run(customRun(manager, rules).build());

        assertEquals(1, withReference.findingCount(), "one dataset-level finding");
        assertEquals(0, without.findingCount(), "control: no reference library, no EX");
    }


    /**
     * An include list set and then cleared leaves the run FILTERED with nothing to filter by: every
     * selected rule still runs.
     */
    @Test
    void aClearedIncludeListKeepsEveryRule() throws IOException
    {
        StudyValidationParams params = customRun(StudyValidationServiceLogTest.Fake.manager(),
                customRules()).includeRules(List.of("CORE-OTHER")).includeRules(List.of()).build();
        assertEquals(StudyValidationParams.RuleSelectionMode.FILTERED, params.ruleSelectionMode());

        StudyValidationResult result = run(params);

        assertEquals(List.of("CORE-CONTENT-1"),
                result.rules().stream().map(Rule::effectiveId).toList());
        assertEquals(2, result.findingCount());
    }


    /**
     * The loaded dictionary's version reaches Conformance_Details; an unloaded type stays absent.
     */
    @Test
    void theLoadedDictionaryVersionIsReported() throws IOException
    {
        StudyValidationParams params = customRun(StudyValidationServiceLogTest.Fake.manager(),
                customRules()).dictionariesDir(meddraStore().toString())
                        .dictionaryVersions(Map.of("meddra", "27.0")).build();

        Map<String, Object> details = run(params).sections().conformanceDetails();

        assertEquals("27.0", details.get("MedDRA_Version"));
        assertFalse(details.containsKey("UNII_Version"), String.valueOf(details));
    }

    // ------------------------------------------------------------------
    // Fixtures
    // ------------------------------------------------------------------


    private static Rule rule(String aId, @Nullable String aUseCase)
    {
        Rule r = new Rule();
        r.setId("uuid-" + aId);
        RuleCore core = new RuleCore();
        core.setId(aId);
        r.setCore(core);
        if (aUseCase != null)
        {
            Scope scope = new Scope();
            scope.setUseCase(aUseCase);
            r.setScope(scope);
        }
        return r;
    }


    private Path meddraStore() throws IOException
    {
        Path root = tempDir.resolve("dictionaries");
        Path versionDir = Files.createDirectories(root.resolve("meddra").resolve("27.0"));
        Files.writeString(versionDir.resolve("meddra.json"),
                "{\"type\":\"meddra\",\"version\":\"27.0\","
                        + "\"levels\":{\"PT\":{\"HEADACHE\":\"Headache\"}}}");
        return root;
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


    private static String ruleWithCheck(String aId, String aEscapedExpression)
    {
        return """
                "%s": {"Core": {"Id": "%s"}, "Sensitivity": "Record",
                  "Check": {"expression": "%s"}}
                """.formatted(aId, aId, aEscapedExpression);
    }


    /** One record rule that fires on every row ({@code USUBJID} is always populated). */
    private Path customRules() throws IOException
    {
        return writeRules("custom", "1-0", ruleWithCheck("CORE-CONTENT-1", "not empty(USUBJID)"));
    }


    private StudyValidationParams.Builder customRun(IDataTableManager aManager, Path aRules)
    {
        return StudyValidationParams.builder().manager(aManager).dataLibrary(tempDir.toString())
                .rulesDir(aRules.toString()).rulesPackages(List.of("custom-1-0"))
                .metadataProducts(CUSTOM_PRODUCT);
    }


    private static StudyValidationResult run(StudyValidationParams aParams) throws IOException
    {
        return new StudyValidationService("0.0.0-test").validate(aParams);
    }
}
