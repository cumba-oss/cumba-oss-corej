package net.cumba.corej.core.run;

import static net.cumba.corej.core.run.ProxyFakes.fake;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.cumba.cdisc.metadata.store.CtSelection;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.StoredDataStructure;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.StoredVariableSet;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.corej.core.exec.LibraryAnswerability;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.corej.core.model.StandardRef;
import net.cumba.corej.core.report.ReportAssembler;
import net.cumba.datatable.manager.IDataTableManager;
import net.cumba.datatable.manager.ILibraryMemberRef;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Code of {@link StudyValidationService} no other run test reaches, asserted by what it produces:
 * the public {@code effectiveRulesDir()} the REST layer and the local manager call, a reference
 * library's table actually read by a rule, every member of a reference library joining the
 * inventory, and the file name of a member that carries no URI or an empty path.
 */
class StudyValidationServiceReachTest
{

    private static final List<String> CUSTOM_PRODUCT = List.of("standards/custom/1-0");

    @TempDir
    Path tempDir;

    /** The configured-store property as the test found it, restored after each test. */
    private @Nullable String previousStore;

    @BeforeEach
    void rememberConfiguredStore()
    {
        previousStore = System.getProperty(StoreMetadataProviderFactory.STORE_PROPERTY);
    }


    @AfterEach
    void restoreConfiguredStore()
    {
        restoreProperty(StoreMetadataProviderFactory.STORE_PROPERTY, previousStore);
    }

    // ------------------------------------------------------------------
    // effectiveRulesDir
    // ------------------------------------------------------------------


    /**
     * The no-override rules directory is the environment's resolution: the variable, then the
     * system property, then {@code ./rules} — never an empty path.
     */
    @Test
    void theEffectiveRulesDirIsTheEnvironmentsResolution()
    {
        String expected = StudyValidationService.resolveRulesDir(null,
                System.getenv(StudyValidationService.ENV_RULES_DIR),
                System.getProperty(StudyValidationService.SP_RULES_DIR));

        assertFalse(expected.isEmpty(), "control: the resolution names a directory");
        assertEquals(expected, StudyValidationService.effectiveRulesDir());
    }

    // ------------------------------------------------------------------
    // Reference libraries
    // ------------------------------------------------------------------


    /**
     * A rule that counts EX's records reads the reference library's table: the count is EX's two
     * rows (a dataset-level comparison, so one finding), not three, and without the reference
     * library there is nothing to count.
     */
    @Test
    void aReferenceLibrarysTableIsReadByARule() throws IOException
    {
        Path refDir = Files.createDirectory(tempDir.resolve("reference"));
        IDataTableManager manager = StudyValidationServiceLogTest.Fake
                .manager(Map.of(refDir, List.of("EX")), "DM");
        Path two = writeRules(ruleWithCheck("CORE-REF-1", "record_count(domain=EX) == 2"));
        Path three = writeRules(ruleWithCheck("CORE-REF-1", "record_count(domain=EX) == 3"));

        StudyValidationResult withReference = run(
                customRun(manager, two).referenceData(List.of(refDir.toString())).build());
        StudyValidationResult wrongCount = run(
                customRun(manager, three).referenceData(List.of(refDir.toString())).build());
        StudyValidationResult without = run(customRun(manager, two).build());

        assertEquals(1, withReference.findingCount(), "EX holds two records");
        assertEquals(0, wrongCount.findingCount(), "control: EX does not hold three");
        assertEquals(0, without.findingCount(), "control: no reference library, no EX records");
    }


    /** Every member of a reference library joins the inventory, not only the first. */
    @Test
    void everyReferenceMemberIsInTheInventory() throws IOException
    {
        Path refDir = Files.createDirectory(tempDir.resolve("reference"));
        IDataTableManager manager = StudyValidationServiceLogTest.Fake
                .manager(Map.of(refDir, List.of("EX", "LB")), "DM");
        Path rules = writeRules(ruleWithCheck("CORE-INV-2",
                "\\\"EX\\\" in dataset_names() and \\\"LB\\\" in dataset_names()"));

        StudyValidationResult result = run(
                customRun(manager, rules).referenceData(List.of(refDir.toString())).build());

        assertEquals(1, result.findingCount(), "EX and LB are both known: one dataset finding");
    }

    // ------------------------------------------------------------------
    // fileNameOf
    // ------------------------------------------------------------------


    /** A member with no URI, or with an empty path, has no file name in Dataset_Details. */
    @Test
    void aMemberWithoutAUriOrPathHasNoFileName() throws IOException
    {
        IDataTableManager noUri = withoutUris(StudyValidationServiceLogTest.Fake.manager());
        IDataTableManager emptyPath = StudyValidationServiceLogTest.Fake.manager(Map.of(), "DM=");

        ReportAssembler.DatasetInfo a = run(customRun(noUri, customRules()).build()).datasets()
                .get(0);
        ReportAssembler.DatasetInfo b = run(customRun(emptyPath, customRules()).build()).datasets()
                .get(0);

        assertEquals("DM", a.domain());
        assertNull(a.filename());
        assertEquals("DM", b.domain());
        assertNull(b.filename());
    }


    /**
     * CJ-2 W7 (lane F): a member file directly under the filesystem root ({@code file:///dm.csv},
     * its only slash in first position) is named by what follows that slash.
     */
    @Test
    void aMemberAtTheFilesystemRootIsNamedWithoutTheSlash() throws IOException
    {
        IDataTableManager atRoot = StudyValidationServiceLogTest.Fake.manager(Map.of(),
                "DM=file:///dm.csv");

        ReportAssembler.DatasetInfo dm = run(customRun(atRoot, customRules()).build()).datasets()
                .get(0);

        assertEquals("DM", dm.domain());
        assertEquals("dm.csv", dm.filename());
    }


    /**
     * CJ-2 C140: a directory member (a URI path ending in {@code /}) is named by its last non-empty
     * segment — Dataset_Details reported the whole absolute path.
     */
    @Test
    void aDirectoryMemberIsNamedByItsLastSegment() throws IOException
    {
        IDataTableManager dir = StudyValidationServiceLogTest.Fake.manager(Map.of(),
                "DM=file:///data/study/dm.parquet/");

        ReportAssembler.DatasetInfo dm = run(customRun(dir, customRules()).build()).datasets()
                .get(0);

        assertEquals("dm.parquet", dm.filename());
    }


    /**
     * A member whose URI path names no segment ({@code file:///}) has no file name — as a member
     * without a URI, the readers name it by its domain; the root's {@code "/"} is no file name.
     */
    @Test
    void aMemberAtTheRootHasNoFileName() throws IOException
    {
        IDataTableManager root = StudyValidationServiceLogTest.Fake.manager(Map.of(),
                "DM=file:///");

        ReportAssembler.DatasetInfo dm = run(customRun(root, customRules()).build()).datasets()
                .get(0);

        assertNull(dm.filename());
    }


    /**
     * CJ-2 W7 (lane F): the filter key of a name that is only an extension ({@code .xpt}) is empty
     * — the part before the last dot, as {@code FolderMember} names such a file.
     */
    @Test
    void anExtensionOnlyNameHasAnEmptyFilterKey()
    {
        assertEquals("", StudyValidationService.stripExtUpper(".xpt"));
        assertEquals("DM", StudyValidationService.stripExtUpper("dm."));
    }

    // ------------------------------------------------------------------
    // tigLegOfLoose: a blank metadata product names no leg
    // ------------------------------------------------------------------


    /**
     * A blank {@code -mp} entry names no TIG leg, so a multi-leg declaration still asks for one; a
     * named leg among blanks resolves it.
     */
    @Test
    void aBlankMetadataProductDoesNotDisambiguateATigLeg()
    {
        List<StandardRef> twoLegs = List.of(
                new StandardRef("tig/1-0/adam", StandardRef.Role.PRIMARY),
                new StandardRef("tig/1-0/sdtm", StandardRef.Role.PRIMARY));

        StudyValidationException e = assertThrows(StudyValidationException.class,
                () -> StudyValidationService.requireDisambiguatedTigLeg(List.of("", " "), twoLegs));
        assertTrue(e.getMessage().contains("more than one TIG leg"), e.getMessage());
        // the named leg governs: no exception, and it is the run's leg
        assertEquals("sdtm", StudyValidationService
                .requireDisambiguatedTigLeg(List.of("", "tig/1-0/sdtm"), twoLegs));
    }

    // ------------------------------------------------------------------
    // validateWith: the define provider, the Define-XML version, the library basis
    // ------------------------------------------------------------------


    /**
     * A Define-XML that does not parse leaves the define rules to the datatable conversion of the
     * study's metadata: a rule reading {@code define_dataset_names()} executes and sees DM.
     */
    @Test
    void anUnparseableDefineLeavesDefineRulesToTheDatatableConversion() throws IOException
    {
        Path define = Files.writeString(tempDir.resolve("define.xml"), "<ODM><unclosed>");
        Path rules = writeRules("""
                "CORE-DEF-1": {"Core": {"Id": "CORE-DEF-1"},
                  "Bindings": [{"name": "$defined", "expression": "define_dataset_names()"}],
                  "Check": {"expression": "\\"DM\\" in $defined"}}
                """);

        StudyValidationResult result = run(
                customRun(StudyValidationServiceLogTest.Fake.manager(), rules)
                        .defineXmlPath(define.toString()).build());

        // `"DM" in $defined` reads only the Define's dataset list — a study-level fact, so the
        // rule runs once for the study (CJ-2 C25: the left-hand literal "DM" no longer reads as a
        // per-record column, which used to place the rule on each dataset); its one finding is
        // the converted define listing DM
        assertEquals(1, result.findingCount(), "the converted define lists DM");
    }


    /**
     * The reported Define-XML version is the caller's when given, else the one the study's metadata
     * declares.
     */
    @Test
    void theDefineVersionIsTheCallersElseTheMetadatas() throws IOException
    {
        IDataTableManager plain = StudyValidationServiceLogTest.Fake.manager();
        IDataTableManager declaring = withMetadataLibrary(plain, studyMetaDeclaringDefine("2.0.0"));

        Map<String, Object> explicit = run(
                customRun(plain, customRules()).defineVersion("2.1.0").build()).sections()
                        .conformanceDetails();
        Map<String, Object> fromMetadata = run(customRun(declaring, customRules()).build())
                .sections().conformanceDetails();

        assertEquals("2.1.0", explicit.get("Define_XML_Version"));
        assertEquals("2.0.0", fromMetadata.get("Define_XML_Version"));
    }


    /**
     * A store-less SDTM run reports its library basis as unavailable; with the degraded-define
     * fallback switched on and a define version in the study metadata it reports the sponsor
     * declarations instead.
     */
    @Test
    void theLibraryBasisNamesTheDefineFallbackOnlyWhenItIsAnswerable() throws IOException
    {
        Path rules = writePackage("sdtmig", "3-4", """
                "CORE-SDTM-1": {"Core": {"Id": "CORE-SDTM-1"},
                  "Check": {"expression": "var_exists(\\"USUBJID\\")"}}
                """);
        IDataTableManager declaring = withMetadataLibrary(
                StudyValidationServiceLogTest.Fake.manager(), studyMetaDeclaringDefine("2.1.0"));

        Object unavailable = run(sdtmRun(declaring, rules)).sections().conformanceDetails()
                .get("Library_Metadata_Basis");
        Object fallback;
        String previousFallback = System
                .getProperty(LibraryAnswerability.DEGRADED_DEFINE_FALLBACK_PROPERTY);
        System.setProperty(LibraryAnswerability.DEGRADED_DEFINE_FALLBACK_PROPERTY, "true");
        try
        {
            fallback = run(sdtmRun(declaring, rules)).sections().conformanceDetails()
                    .get("Library_Metadata_Basis");
        }
        finally
        {
            restoreProperty(LibraryAnswerability.DEGRADED_DEFINE_FALLBACK_PROPERTY,
                    previousFallback);
        }

        assertTrue(
                String.valueOf(unavailable)
                        .startsWith("unavailable — no metadata store is configured"),
                String.valueOf(unavailable));
        assertTrue(String.valueOf(fallback).startsWith("Define-XML (sponsor declarations)"),
                String.valueOf(fallback));
    }

    // ------------------------------------------------------------------
    // tryStoreProvider: a TIG ADaM run is of the ADaM family
    // ------------------------------------------------------------------


    /**
     * A run whose standard is neither SDTM nor ADaM by name is served by the configured store when
     * it declares the TIG ADaM leg, and is not when it declares nothing.
     */
    @Test
    void aTigAdamRunIsServedByTheStoreAndAnUndeclaredOtherStandardIsNot() throws IOException
    {
        Path store = tempDir.resolve("store.zip");
        writeAdamStore(store);
        System.setProperty(StoreMetadataProviderFactory.STORE_PROPERTY, store.toString());
        List<String> tigAdam = List.of("standards/tig/1-0/adam", "standards/adam/adamig-1-3");
        StudyValidationParams params = StudyValidationParams.builder()
                .manager(StudyValidationServiceLogTest.Fake.manager()).dataLibrary("x")
                .metadataProducts(tigAdam).build();
        RunStandard adamig = RunStandard.of("standards/adam/adamig-1-3");
        CtSelection noCt = CtSelection.resolve(List.of(), List.of());

        MetadataProvider served = StudyValidationService.tryStoreProvider(params,
                StudyValidationService.StandardKind.UNKNOWN, tigAdam, adamig, null, noCt);
        MetadataProvider other = StudyValidationService.tryStoreProvider(params,
                StudyValidationService.StandardKind.UNKNOWN, List.of(), adamig, null, noCt);

        assertNotNull(served, "the TIG ADaM leg makes the run an ADaM-family run");
        assertTrue(served.supportsStructureKeyedVariables(), "served as ADaM");
        assertNull(other, "no SDTM, no ADaM, no TIG ADaM leg: the store does not serve it");
    }

    // ------------------------------------------------------------------
    // Local fixtures (the rules-directory helpers follow StudyValidationServiceResultContentTest)
    // ------------------------------------------------------------------


    /** Puts a system property back as it was: its old value, or unset when it had none. */
    private static void restoreProperty(String aKey, @Nullable String aPrevious)
    {
        if (aPrevious == null)
        {
            System.clearProperty(aKey);
        }
        else
        {
            System.setProperty(aKey, aPrevious);
        }
    }


    /** The manager with every library member's URI removed; everything else is delegated. */
    private static IDataTableManager withoutUris(IDataTableManager aDelegate)
    {
        return fake(IDataTableManager.class, (m, a) ->
        {
            Object answer = invoke(aDelegate, m, a);
            if ("getLibraryMembers".equals(m.getName()) && answer instanceof Stream<?> members)
            {
                return members.map(ILibraryMemberRef.class::cast)
                        .map(StudyValidationServiceReachTest::uriLess);
            }
            return answer;
        });
    }


    /** The manager with {@code getMetadataLibrary} answering {@code aLibrary}. */
    private static IDataTableManager withMetadataLibrary(IDataTableManager aDelegate,
            IMetadataLibrary aLibrary)
    {
        return fake(IDataTableManager.class,
                (m, a) -> "getMetadataLibrary".equals(m.getName()) ? aLibrary
                        : invoke(aDelegate, m, a));
    }


    /** The fake's DM metadata, declaring a Define-XML version. */
    private static IMetadataLibrary studyMetaDeclaringDefine(String aVersion)
    {
        return TestMetadataFixtures.lib("study").meta(MetadataKeys.STANDARD_NAME, "custom")
                .meta(MetadataKeys.STANDARD_VERSION, "1-0")
                .meta(IMetadataLibrary.META_KEY_DEFINE_VERSION, aVersion)
                .table(TestMetadataFixtures.table("DM").label("Demographics")
                        .className("Special-Purpose").structure("One record per subject")
                        .column(TestMetadataFixtures.column("USUBJID", 0, DataValueType.STRING)
                                .label("Unique Subject Identifier").core("Req").role("Identifier")
                                .build())
                        .build())
                .build();
    }


    private StudyValidationParams sdtmRun(IDataTableManager aManager, Path aRules)
    {
        return customRun(aManager, aRules).rulesPackages(List.of("sdtmig-3-4"))
                .metadataProducts(List.of("standards/sdtmig/3-4")).build();
    }


    /** A store holding the ADaMIG product and the TIG ADaM leg (ADSL each), no CT. */
    private static void writeAdamStore(Path aFile) throws IOException
    {
        new MetadataStoreWriter().addProduct(adslProduct("standards/adam/adamig-1-3", "1-3"))
                .addProduct(adslProduct("standards/tig/1-0/adam", "1-0"))
                .publishedCtPackages(List.of())
                .productCatalogue(List.of("standards/adam/adamig-1-3", "standards/tig/1-0/adam"))
                .write(aFile);
    }


    private static StoredProduct adslProduct(String aKey, String aVersion)
    {
        return StoredProduct.builder().key(aKey).version(aVersion)
                .dataStructures(
                        List.of(new StoredDataStructure("ADSL", null, "1",
                                "SUBJECT LEVEL ANALYSIS DATASET", null,
                                List.of(new StoredVariableSet("Identifier", null, "1",
                                        List.of(StoredVariable.builder().name("USUBJID")
                                                .ordinal("1").core("Req").build()),
                                        null)),
                                null)))
                .build();
    }


    private static ILibraryMemberRef uriLess(ILibraryMemberRef aMember)
    {
        String name = aMember.getName();
        return fake(ILibraryMemberRef.class, (m, a) -> "getName".equals(m.getName()) ? name : null);
    }


    private static Object invoke(Object aTarget, java.lang.reflect.Method aMethod, Object[] aArgs)
    {
        try
        {
            return aMethod.invoke(aTarget, aArgs);
        }
        catch (IllegalAccessException e)
        {
            throw new IllegalStateException(e);
        }
        catch (InvocationTargetException e)
        {
            throw e.getCause() instanceof RuntimeException r ? r : new IllegalStateException(e);
        }
    }


    private Path writeRules(String... aRules) throws IOException
    {
        return writePackage("custom", "1-0", aRules);
    }


    /** A rules directory with one package {@code rules-<std>-<ver>.json} holding the rules. */
    private Path writePackage(String aStandard, String aVersion, String... aRules)
        throws IOException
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


    private Path customRules() throws IOException
    {
        return writeRules(ruleWithCheck("CORE-CONTENT-1", "not empty(USUBJID)"));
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
