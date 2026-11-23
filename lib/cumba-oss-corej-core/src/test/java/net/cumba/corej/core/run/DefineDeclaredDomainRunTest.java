package net.cumba.corej.core.run;

import static net.cumba.corej.core.run.ProxyFakes.fake;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.stream.Stream;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredDataset;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.corej.core.model.StandardRef;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.manager.IDataTableLibraryRef;
import net.cumba.datatable.manager.IDataTableManager;
import net.cumba.datatable.manager.IDataTableRef;
import net.cumba.datatable.manager.ILibraryMemberRef;
import net.cumba.datatable.testkit.LoggerCapture;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-bugfix-define-declared-domain-reads} (P70) end to end through
 * {@link StudyValidationService#validate}: with a Define-XML, a data set without a usable
 * {@code DOMAIN} cell is read as the domain the Define declares by every check — the one-argument
 * domain reads ({@code --}, {@code get_column_order_from_library()}, {@code domain_is_custom()},
 * {@code required_variables()}) as well as the scope — exactly as a {@code --dataset-domain} alias
 * is ({@code DatasetDomainAliasRunTest}, whose shape this follows, the Define in place of the
 * alias). Hermetic: a synthetic SDTMIG 3.4 store (AE, FA), a proxy manager (no Mockito), a
 * Define-XML 2.1 under {@code @TempDir} declaring no CT package.
 */
class DefineDeclaredDomainRunTest
{

    @TempDir
    Path tempDir;

    /** A CDASH-shaped export: three subjects, no DOMAIN. */
    private static IDataTable aeExport()
    {
        return MockTable.of().name("AE_EXPORT").col("STUDYID", "S1", "S1", "S1")
                .col("SUBJID", "001", "002", "003").col("AETERM", "HEADACHE", "NAUSEA", "FEVER")
                .build();
    }


    /** The same export carrying a row-0 DOMAIN cell that names CM. */
    private static IDataTable aeExportSayingCm()
    {
        return MockTable.of().name("AE_EXPORT").col("STUDYID", "S1", "S1", "S1")
                .col("DOMAIN", "CM", "CM", "CM").col("SUBJID", "001", "002", "003")
                .col("AETERM", "HEADACHE", "NAUSEA", "FEVER").build();
    }


    /**
     * A letter split of FA with rows and a blank {@code DOMAIN} on every row (the S-BLANK shape,
     * RV-P70 LOW-2: a zero-row table would let a row-reading probe pass before the fix).
     */
    private static IDataTable faceBlank()
    {
        return MockTable.of().name("FACE").col("STUDYID", "S1", "S1", "S1")
                .col("DOMAIN", "", "", "").col("USUBJID", "S1-001", "S1-002", "S1-003")
                .col("FATESTCD", "SEV", "SEV", "OCCUR").build();
    }


    private static IDataTable aeReference()
    {
        return MockTable.of().name("AE").col("STUDYID", "S1").col("DOMAIN", "AE")
                .col("USUBJID", "S1-001").col("AETERM", "COUGH").build();
    }


    /**
     * A split member with its own {@code DOMAIN} cell (the S-SPLIT shape, {@code LBCH} with
     * {@code DOMAIN=LB}, on AE so the fixture's store and probes apply).
     */
    private static IDataTable aeSplitSayingAe()
    {
        return MockTable.of().name("AECH").col("STUDYID", "S1", "S1").col("DOMAIN", "AE", "AE")
                .col("USUBJID", "S1-001", "S1-002").col("AETERM", "HEADACHE", "NAUSEA").build();
    }

    private record Member(String name, IDataTable table)
    {
    }

    /**
     * The study library holding {@code aPrimary} and, when {@code aReference} is given, a reference
     * library (the directory {@code ref}) holding it.
     */
    private IDataTableManager manager(Member aPrimary, @Nullable Member aReference)
        throws IOException
    {
        Path refDir = Files.createDirectories(tempDir.resolve("ref"));
        IDataTableLibraryRef lib = fake(IDataTableLibraryRef.class,
                (m, a) -> "getUri".equals(m.getName()) ? "file:///study"
                        : ProxyFakes.emptyAnswer(m.getReturnType()));
        IDataTableLibraryRef refLib = fake(IDataTableLibraryRef.class,
                (m, a) -> "getUri".equals(m.getName()) ? refDir.toUri().toString()
                        : ProxyFakes.emptyAnswer(m.getReturnType()));
        Map<ILibraryMemberRef, IDataTable> tables = new java.util.HashMap<>();
        ILibraryMemberRef primary = member(aPrimary.name(), "file:///study/", tables,
                aPrimary.table());
        ILibraryMemberRef reference = aReference == null ? null
                : member(aReference.name(), refDir.toUri().toString(), tables, aReference.table());
        Map<IDataTableRef, IDataTable> byRef = new java.util.HashMap<>();
        return fake(IDataTableManager.class, (m, a) -> switch (m.getName())
        {
        case "getLibraryRef" -> refDir.toUri().equals(a[0]) ? refLib : lib;
        case "getLibraryMembers" -> a[0] == refLib
                ? (reference == null ? Stream.empty() : Stream.of(reference))
                : Stream.of(primary);
        case "getDataTableRef" ->
        {
            IDataTableRef ref = fake(IDataTableRef.class,
                    (mm, aa) -> ProxyFakes.emptyAnswer(mm.getReturnType()));
            byRef.put(ref, tables.get(a[0]));
            yield ref;
        }
        case "getDataTable" -> byRef.get(a[0]);
        case "getMetadataLibrary" -> TestMetadataFixtures.lib("study").build();
        default -> ProxyFakes.emptyAnswer(m.getReturnType());
        });
    }


    private static ILibraryMemberRef member(String aName, String aDir,
            Map<ILibraryMemberRef, IDataTable> aTables, IDataTable aTable)
    {
        ILibraryMemberRef member = fake(ILibraryMemberRef.class, (m, a) -> switch (m.getName())
        {
        case "getName" -> aName;
        case "getUri" -> aDir + aName.toLowerCase(java.util.Locale.ROOT) + ".csv";
        default -> ProxyFakes.emptyAnswer(m.getReturnType());
        });
        aTables.put(member, aTable);
        return member;
    }


    private static String rule(String id, String include, String aBinding, String expression)
    {
        String bindings = aBinding.isEmpty() ? ""
                : "\"Bindings\": [{\"name\": \"$list\", \"expression\": \"" + aBinding + "\"}],";
        return """
                "%s": {
                  "Core": {"Id": "%s"},
                  "Scope": {"Domains": {"Include": ["%s"]}},
                  %s
                  "Check": {"expression": "%s"},
                  "Outcome": {"Message": "%s fired"}
                }""".formatted(id, id, include, bindings, expression.replace("\"", "\\\""), id);
    }

    /** Scoped to AE: runs only on a data set whose domain is AE. */
    private static final String SCOPE = "P70-SCOPE";

    /** {@code --TERM}: AETERM when the domain is AE, a missing column otherwise. */
    private static final String DASH = "P70-DASH";

    /** The library's AE column order, read through a binding. */
    private static final String ORDER = "P70-ORDER";

    /** Flags a data set whose domain the IG does not define (a constant, so one finding). */
    private static final String CUSTOM = "P70-CUSTOM";

    /** Flags every row whose library Req list lacks FATESTCD (FA's own list has it). */
    private static final String REQ = "P70-REQ";

    /** Flags every row of a run whose inventory lists a data set named AE. */
    private static final String REF = "P70-REF";

    private Path rulesDir() throws IOException
    {
        Path dir = Files.createDirectory(tempDir.resolve("rules-" + System.nanoTime()));
        String fileName = "rules-p70-define.json";
        String rules = String.join(",\n", rule(SCOPE, "AE", "", "AETERM == \"NAUSEA\""),
                rule(DASH, "ALL", "", "--TERM == \"NAUSEA\""),
                rule(ORDER, "ALL", "get_column_order_from_library()",
                        "contains_all(upper($list), [\"STUDYID\", \"DOMAIN\", \"USUBJID\","
                                + " \"AESEQ\", \"AETERM\"]) and AETERM == \"NAUSEA\""),
                rule(CUSTOM, "ALL", "", "domain_is_custom() == true"),
                rule(REQ, "ALL", "required_variables()", "not (\"FATESTCD\" in $list)"),
                rule(REF, "ALL", "dataset_names()", "\"AE\" in $list"));
        Files.writeString(dir.resolve(fileName), "{ \"rules\": {\n" + rules + "\n} }");
        new RulePackageManifest("test",
                List.of(new RulePackageManifest.Entry(fileName, "COREJ", "SDTMIG", "3.4", 6,
                        List.of(new StandardRef("sdtmig/3-4", StandardRef.Role.PRIMARY)))))
                                .writeTo(dir);
        return dir;
    }


    /** One SDTMIG 3.4 product holding AE and FA, their variables in IG order, all Req. */
    private Path store() throws IOException
    {
        Path file = tempDir.resolve("store-" + System.nanoTime() + ".zip");
        List<StoredVariable> ae = List.of(variable("STUDYID", "1"), variable("DOMAIN", "2"),
                variable("USUBJID", "3"), variable("AESEQ", "4"), variable("AETERM", "5"));
        List<StoredVariable> fa = List.of(variable("STUDYID", "1"), variable("DOMAIN", "2"),
                variable("USUBJID", "3"), variable("FASEQ", "4"), variable("FATESTCD", "5"));
        StoredProduct ig = StoredProduct.builder().key("standards/sdtmig/3-4").version("3-4")
                .classes(List.of(
                        new StoredClass("Events", null, "1", List.of(),
                                List.of(new StoredDataset("AE", "Adverse Events", "1", null, ae,
                                        null, null)),
                                null, List.of(), List.of(), List.of()),
                        new StoredClass("Findings About", null, "2", List.of(),
                                List.of(new StoredDataset("FA", "Findings About", "1", null, fa,
                                        null, null)),
                                null, List.of(), List.of(), List.of())))
                .build();
        new MetadataStoreWriter().addProduct(ig).publishedCtPackages(List.of())
                .productCatalogue(List.of("standards/sdtmig/3-4")).write(file);
        return file;
    }


    private static StoredVariable variable(String name, String ordinal)
    {
        return StoredVariable.builder().name(name).ordinal(ordinal).core("Req")
                .simpleDatatype("Char").build();
    }


    /**
     * A Define-XML 2.1 declaring the one data set {@code aName} with {@code Domain="aDomain"}; no
     * CT package (the store publishes none, D3).
     */
    private Path define(String aName, String aDomain) throws IOException
    {
        return Files.writeString(tempDir.resolve("define-" + System.nanoTime() + ".xml"),
                """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3" xmlns:def="http://www.cdisc.org/ns/def/v2.1"
                             ODMVersion="1.3.2" FileType="Snapshot" FileOID="DEF.P70"
                             CreationDateTime="2026-01-01T00:00:00">
                          <Study OID="S1">
                            <MetaDataVersion OID="MDV.1" Name="P70" def:DefineVersion="2.1.0">
                              <ItemGroupDef OID="IG.%1$s" Name="%1$s" Domain="%2$s" Repeating="No"
                                            Purpose="Tabulation" SASDatasetName="%1$s">
                                <ItemRef ItemOID="IT.%1$s.STUDYID" OrderNumber="1" Mandatory="Yes"/>
                              </ItemGroupDef>
                              <ItemDef OID="IT.%1$s.STUDYID" Name="STUDYID" DataType="text" Length="20"/>
                            </MetaDataVersion>
                          </Study>
                        </ODM>
                        """
                        .formatted(aName, aDomain));
    }


    private StudyValidationResult run(Member aPrimary, @Nullable Member aReference,
            @Nullable Path aDefine)
        throws IOException
    {
        return run(aPrimary, aReference, aDefine, Map.of());
    }


    private StudyValidationResult run(Member aPrimary, @Nullable Member aReference,
            @Nullable Path aDefine, Map<String, String> aAliases)
        throws IOException
    {
        IDataTableManager manager = manager(aPrimary, aReference);
        return new StudyValidationService("0.0.0-test").validate(StudyValidationParams.builder()
                .manager(manager).dataLibrary(tempDir.toString()).rulesDir(rulesDir().toString())
                .datasetDomainAliases(aAliases).rulesPackages(List.of("p70-define"))
                .metadataStore(store().toString())
                .defineXmlPath(aDefine != null ? aDefine.toString() : null)
                .referenceData(
                        aReference != null ? List.of(tempDir.resolve("ref").toString()) : List.of())
                .build());
    }


    private StudyValidationResult run(IDataTable aPrimary, @Nullable Path aDefine)
        throws IOException
    {
        return run(new Member(aPrimary.getMetaData().getName(), aPrimary), null, aDefine);
    }


    private static long findings(StudyValidationResult result, String coreId)
    {
        return result.sections().issueDetails().stream()
                .filter(row -> coreId.equals(row.get("core_id"))).count();
    }


    private static List<DatasetExecutionSummary.RuleExecution> executions(
            StudyValidationResult result, String dataset, String coreId)
    {
        return result.executionSummaries().stream().filter(s -> dataset.equals(s.domain()))
                .flatMap(s -> s.ruleExecutions().stream()).filter(e -> coreId.equals(e.coreId()))
                .toList();
    }


    /** The rule EXECUTED on {@code dataset} (neither SKIPPED nor ERROR) with {@code n} findings. */
    private static void assertExecutes(StudyValidationResult result, String dataset, String coreId,
            long n)
    {
        List<DatasetExecutionSummary.RuleExecution> runs = executions(result, dataset, coreId);
        assertEquals(1, runs.size(), () -> coreId + " on " + dataset + ": " + runs);
        assertEquals("EXECUTED", runs.get(0).status(), () -> coreId + ": " + runs.get(0));
        assertEquals(n, findings(result, coreId), () -> coreId + ": " + runs);
    }


    /** The rule ran on {@code dataset} but SKIPPED, with no finding. */
    private static void assertSkips(StudyValidationResult result, String dataset, String coreId)
    {
        List<DatasetExecutionSummary.RuleExecution> runs = executions(result, dataset, coreId);
        assertEquals(1, runs.size(), () -> coreId + " on " + dataset + ": " + runs);
        assertEquals("SKIPPED", runs.get(0).status(), () -> coreId + ": " + runs.get(0));
        assertEquals(0, findings(result, coreId), () -> coreId + ": " + runs);
    }


    /**
     * DDR-T2: a CDASH export {@code AE_EXPORT} (no {@code DOMAIN}, no alias) the Define declares
     * {@code AE} runs AE's rules, resolves {@code --} to {@code AE} and reads AE's library order.
     * Red before P70: the library read SKIPPED (the scope and the run's {@code --} prefix already
     * read the two-argument domain, so those two rows pin today's behaviour).
     */
    @Test
    void aDefineDeclaredExport_resolvesDashes_andReadsItsLibraryOrder() throws IOException
    {
        StudyValidationResult result = run(aeExport(), define("AE_EXPORT", "AE"));

        assertExecutes(result, "AE_EXPORT", SCOPE, 1);
        assertExecutes(result, "AE_EXPORT", DASH, 1);
        assertExecutes(result, "AE_EXPORT", ORDER, 1);
    }


    /** DDR-T4 control: without a Define the export is what its name says. */
    @Test
    void withoutADefine_theExportIsWhatItsNameSays() throws IOException
    {
        StudyValidationResult result = run(aeExport(), null);

        assertSkips(result, "AE_EXPORT", SCOPE);
        assertSkips(result, "AE_EXPORT", ORDER);
        assertEquals(0, findings(result, DASH));
    }


    /** DDR-T4 control: a row-0 {@code DOMAIN} cell wins over the Define, in every read. */
    @Test
    void aRowZeroDomainCellWinsOverTheDefine() throws IOException
    {
        StudyValidationResult result = run(aeExportSayingCm(), define("AE_EXPORT", "AE"));

        assertSkips(result, "AE_EXPORT", SCOPE);
        assertEquals(0, findings(result, DASH));
    }


    /**
     * DDR-T3: a split {@code FACE} with rows and a blank {@code DOMAIN} the Define declares
     * {@code FA} is FA: not a custom domain. Red before P70: custom.
     */
    @Test
    void aBlankDomainSplitTheDefineDeclaresIsItsDomain() throws IOException
    {
        StudyValidationResult result = run(faceBlank(), define("FACE", "FA"));

        assertExecutes(result, "FACE", CUSTOM, 0);
    }


    /**
     * DDR-T3, its own test (RV-P70T2b LOW-1: behind the CUSTOM assertion it was never evaluated
     * red): the same {@code FACE} reads FA's Req list ({@code required_variables()}, the
     * FDA/PMDA-SD0002 case). Red before P70: the sniffed list lacks {@code FATESTCD} on every row.
     */
    @Test
    void aBlankDomainSplitTheDefineDeclaresReadsItsDomainsReqList() throws IOException
    {
        StudyValidationResult result = run(faceBlank(), define("FACE", "FA"));

        assertExecutes(result, "FACE", REQ, 0);
    }


    /** DDR-T4 control: without a Define, {@code FACE} stays a custom domain (today's answer). */
    @Test
    void withoutADefine_theBlankDomainSplitIsCustom() throws IOException
    {
        StudyValidationResult result = run(faceBlank(), null);

        assertExecutes(result, "FACE", CUSTOM, 1);
    }


    /**
     * DDR-T9 (DDR-D15, RV-P70 LOW-1): a reference {@code AE} beside a primary {@code AE_EXPORT} the
     * Define declares {@code AE} is skipped, as it is beside an alias {@code AE_EXPORT=AE}. Red
     * before P70: the reference {@code AE} was registered.
     */
    @Test
    void aReferenceTheDefineDeclarationShadowsIsSkipped() throws IOException
    {
        try (LoggerCapture log = LoggerCapture.attach(StudyValidationService.class.getName()))
        {
            StudyValidationResult result = run(new Member("AE_EXPORT", aeExport()),
                    new Member("AE", aeReference()), define("AE_EXPORT", "AE"));
            assertEquals(0, findings(result, REF), "the run lists no data set AE");
            List<String> skipped = new ArrayList<>();
            log.records().stream()
                    .filter(r -> r.getLevel() == Level.INFO && r.getMessage() != null
                            && r.getMessage().contains("declared by the Define-XML"))
                    .forEach(r -> skipped.add(String.valueOf(r.getParameters()[0])));
            assertEquals(List.of("AE"), skipped, () -> String.valueOf(log.messages()));
        }
    }


    /**
     * DDR-T9 (RV-P70T2a LOW-2): a split primary with its own {@code DOMAIN} cell ({@code AECH},
     * {@code DOMAIN=AE}, the S-SPLIT shape) the Define declares {@code AE} also drops a reference
     * {@code AE} — DDR-D15 reads the Define, not the cell, as the alias path reads the alias, and
     * the class's contract is that targets take precedence. Without a Define the reference stays
     * (the alias path's scope). Red before P70: the reference {@code AE} was registered.
     */
    @Test
    void aReferenceASplitPrimaryWithItsOwnDomainCellShadowsIsSkipped() throws IOException
    {
        StudyValidationResult declared = run(new Member("AECH", aeSplitSayingAe()),
                new Member("AE", aeReference()), define("AECH", "AE"));
        assertEquals(0, findings(declared, REF), "the run lists no data set AE");

        StudyValidationResult noDefine = run(new Member("AECH", aeSplitSayingAe()),
                new Member("AE", aeReference()), null);
        assertTrue(findings(noDefine, REF) > 0,
                "premise: without a Define the reference AE is listed");
    }


    /**
     * DDR-D15 (RV-P70T2a NIT-2): a dropped reference that an alias names — the reference loader
     * applied and counted the alias before the Define was parsed — is warned about, so the
     * declaration is never dropped silently. Red before P70: the reference was not dropped.
     */
    @Test
    void aDroppedReferenceAnAliasNamesIsWarnedAbout() throws IOException
    {
        try (LoggerCapture log = LoggerCapture.attach(StudyValidationService.class.getName()))
        {
            StudyValidationResult result = run(new Member("AE_EXPORT", aeExport()),
                    new Member("AE", aeReference()), define("AE_EXPORT", "AE"), Map.of("AE", "AE"));
            assertEquals(0, findings(result, REF), "the run lists no data set AE");
            List<String> warned = new ArrayList<>();
            log.records().stream()
                    .filter(r -> r.getLevel() == Level.WARNING && r.getMessage() != null
                            && r.getMessage().contains("is not applied"))
                    .forEach(r -> warned.add(String.valueOf(r.getParameters()[0])));
            assertEquals(List.of("AE"), warned, () -> String.valueOf(log.messages()));
        }
    }


    /** DDR-T9 controls: without a Define, or beside a supplemental primary, the reference stays. */
    @Test
    void aReferenceIsKeptWithoutADefineOrBesideASupplementalPrimary() throws IOException
    {
        StudyValidationResult noDefine = run(new Member("AE_EXPORT", aeExport()),
                new Member("AE", aeReference()), null);
        assertTrue(findings(noDefine, REF) > 0, "premise: the reference AE is listed");

        IDataTable suppae = MockTable.of().name("SUPPAE").col("STUDYID", "S1").col("RDOMAIN", "AE")
                .col("USUBJID", "S1-001").col("QNAM", "AESOSP").build();
        StudyValidationResult supp = run(new Member("SUPPAE", suppae),
                new Member("AE", aeReference()), define("SUPPAE", "AE"));
        assertTrue(findings(supp, REF) > 0, "a supplemental data set declares no domain");
    }

}
