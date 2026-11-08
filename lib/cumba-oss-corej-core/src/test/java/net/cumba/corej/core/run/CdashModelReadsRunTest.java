package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredDomain;
import net.cumba.cdisc.metadata.store.StoredField;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.corej.core.model.StandardRef;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.manager.IDataTableLibraryRef;
import net.cumba.datatable.manager.IDataTableManager;
import net.cumba.datatable.manager.IDataTableRef;
import net.cumba.datatable.manager.ILibraryMemberRef;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The CDASH reads of {@code PLAN-corej-engine-pack-l-gaps} through a real CDASHIG run over a
 * written store ({@link StudyValidationService}, the {@code forCdash} factory path):
 * <ul>
 * <li><b>G-517</b> (P2, EP-D4 (1)): {@code get_column_order_from_library(library_domain=…)} on an
 * Associated Persons dataset reads the parallel subject domain's CDASHIG field list;</li>
 * <li><b>G-513</b> (P3, EP-D1 / EP-D2): {@code cdash_model_roots(class=…)} and
 * {@code cdash_model_timing_fields()} read the CDASH Model the IG product's {@code modelHref}
 * names; a store without that Model SKIPs them visibly.</li>
 * </ul>
 */
class CdashModelReadsRunTest
{

    private static final String SDTMCT = "sdtmct-2023-06-30";

    @TempDir
    Path tempDir;

    private static StoredField field(String aName, String aOrdinal, String aCore)
    {
        return StoredField.builder().name(aName).label(aName).ordinal(aOrdinal).core(aCore)
                .simpleDatatype("Char").build();
    }


    /** A CDASHIG 2.3 with MH, AE and FA field tables, built on CDASH Model 1-3. */
    private static StoredProduct cdashig()
    {
        StoredDomain mh = new StoredDomain("MH", "Medical History", "1", null,
                List.of(field("STUDYID", "1", "HR"), field("MHTERM", "2", "HR"),
                        field("MHCAT", "3", "O"), field("MHSTDAT", "4", "R/C")));
        StoredDomain ae = new StoredDomain("AE", "Adverse Events", "2", null,
                List.of(field("STUDYID", "1", "HR"), field("AETERM", "2", "HR"),
                        field("AESTDAT", "3", "R/C")));
        StoredDomain fa = new StoredDomain("FA", "Findings About", "1", null,
                List.of(field("STUDYID", "1", "HR"), field("FAOBJ", "2", "HR"),
                        field("FATESTCD", "3", "HR"), field("FAORRES", "4", "HR")));
        return StoredProduct.builder().key("standards/cdashig/2-3").name("CDASHIG v2.3")
                .version("2-3").modelHref("/mdr/cdash/1-3")
                .classes(List.of(
                        new StoredClass("Events", "Events", "2", List.of(), List.of(), null,
                                List.of(mh, ae), List.of(), List.of()),
                        new StoredClass("Findings About", "Findings About", "4", List.of(),
                                List.of(), null, List.of(fa), List.of(), List.of())))
                .build();
    }


    private static StoredClass modelClass(String aName, String... aFields)
    {
        List<StoredField> fields = new java.util.ArrayList<>();
        for (int i = 0; i < aFields.length; i++)
        {
            fields.add(field(aFields[i], String.valueOf(i + 1), null));
        }
        return new StoredClass(aName, aName, "1", List.of(), List.of(), null, List.of(), List.of(),
                fields);
    }


    /** CDASH Model 1-3 in the stored shape: roots with "--", fixed names without. */
    private static StoredProduct cdashModel()
    {
        return StoredProduct.builder().key("models/cdash/1-3").name("CDASH Model v1.3")
                .version("1-3")
                .classes(List.of(modelClass("Events", "--YN", "--TERM", "--DECOD"),
                        modelClass("Findings", "--YN", "--TESTCD", "--TEST", "--ORRES"),
                        modelClass("Findings About", "--OBJ"),
                        modelClass("Identifiers", "STUDYID", "SUBJID", "--SPID"),
                        modelClass("Timing", "VISITNUM", "VISDAT", "--DAT", "--STDAT", "--ENDAT"),
                        modelClass("Special-Purpose")))
                .build();
    }


    private Path store(boolean aWithModel) throws IOException
    {
        Path file = tempDir.resolve("store-" + aWithModel + ".zip");
        MetadataStoreWriter w = new MetadataStoreWriter().addProduct(cdashig());
        if (aWithModel)
        {
            w.addProduct(cdashModel());
        }
        w.addCtPackage(new StoredCtPackage(SDTMCT, List.of())).publishedCtPackages(List.of(SDTMCT))
                .productCatalogue(aWithModel ? List.of("standards/cdashig/2-3", "models/cdash/1-3")
                        : List.of("standards/cdashig/2-3"))
                .write(file);
        return file;
    }

    // ------------------------------------------------------------------ the study


    private static IDataTable apmh()
    {
        return MockTable.of().name("APMH").col("STUDYID", "S1").col("APID", "P1")
                .col("MHTERM", "ASTHMA").build();
    }


    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("STUDYID", "S1").col("SUBJID", "001")
                .col("AETERM", "HEADACHE").col("AESTDAT", "15-JAN-2020").build();
    }


    private static IDataTable fa()
    {
        return MockTable.of().name("FA").col("STUDYID", "S1").col("SUBJID", "001")
                .col("FAOBJ", "HEADACHE").col("FATESTCD", "SEV").col("FAORRES", "MILD").build();
    }


    /** A manager over APMH, AE and FA; every other method answers its empty value. */
    private static IDataTableManager manager()
    {
        Map<Object, IDataTable> tables = new HashMap<>();
        Map<Object, IDataTableRef> refs = new HashMap<>();
        List<ILibraryMemberRef> members = new java.util.ArrayList<>();
        for (IDataTable table : List.of(apmh(), ae(), fa()))
        {
            String name = table.getMetaData().getName();
            ILibraryMemberRef member = proxy(ILibraryMemberRef.class, Map.of("getName", name,
                    "getUri", "file:///study/" + name.toLowerCase(java.util.Locale.ROOT) + ".csv"));
            IDataTableRef ref = proxy(IDataTableRef.class, Map.of());
            members.add(member);
            refs.put(member, ref);
            tables.put(ref, table);
        }
        IDataTableLibraryRef lib = proxy(IDataTableLibraryRef.class,
                Map.of("getUri", "file:///study"));
        IMetadataLibrary meta = TestMetadataFixtures.lib("study").build();
        return (IDataTableManager) Proxy
                .newProxyInstance(CdashModelReadsRunTest.class.getClassLoader(), new Class<?>[]
                {
                        IDataTableManager.class
                }, (p, method, args) -> switch (method.getName())
                {
                case "getLibraryRef" -> lib;
                case "getLibraryMembers" -> members.stream();
                case "getDataTableRef" -> refs.get(args[0]);
                case "getDataTable" -> tables.get(args[0]);
                case "getMetadataLibrary" -> meta;
                case "hashCode" -> System.identityHashCode(p);
                case "equals" -> p == args[0];
                case "toString" -> "CdashModelReadsRunTest manager";
                default -> empty(method.getReturnType());
                });
    }


    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, Map<String, Object> answers)
    {
        return (T) Proxy.newProxyInstance(CdashModelReadsRunTest.class.getClassLoader(),
                new Class<?>[]
                {
                        type
                }, (p, method, args) -> switch (method.getName())
                {
                case "hashCode" -> System.identityHashCode(p);
                case "equals" -> p == args[0];
                case "toString" -> type.getSimpleName() + answers;
                default -> answers.containsKey(method.getName()) ? answers.get(method.getName())
                        : empty(method.getReturnType());
                });
    }


    private static @Nullable Object empty(Class<?> type)
    {
        if (type == boolean.class)
        {
            return false;
        }
        if (type == int.class)
        {
            return 0;
        }
        if (type == long.class)
        {
            return 0L;
        }
        if (type == Stream.class)
        {
            return Stream.empty();
        }
        if (type == List.class)
        {
            return List.of();
        }
        if (type == java.util.Optional.class)
        {
            return java.util.Optional.empty();
        }
        return null;
    }

    // ------------------------------------------------------------------ the rules


    private static String rule(String id, String domain, String binding, String expression)
    {
        return """
                "%s": {
                  "Core": {"Id": "%s"},
                  "Sensitivity": "Dataset",
                  "Scope": {"Domains": {"Include": ["%s"]}},
                  "Bindings": [{"name": "$list", "expression": "%s"}],
                  "Check": {"expression": "%s"},
                  "Outcome": {"Message": "%s fired"}
                }""".formatted(id, id, domain, binding.replace("\"", "\\\""),
                expression.replace("\"", "\\\""), id);
    }


    private static String rules()
    {
        return String.join(",\n",
                // G-517: the parallel subject domain's CDASHIG fields, literal and computed
                rule("G517-LIT", "APMH", "get_column_order_from_library(library_domain=\"MH\")",
                        "contains_all($list, [\"STUDYID\", \"MHTERM\", \"MHCAT\", \"MHSTDAT\"])"
                                + " and count($list) == 4"),
                rule("G517-EXPR", "APMH",
                        "get_column_order_from_library(library_domain=substring(ds_domain(), 3),"
                                + " core=[\"HR\"])",
                        "contains_all($list, [\"STUDYID\", \"MHTERM\"]) and count($list) == 2"),
                // G-513: the timing set with the dataset's prefix, the fixed names kept
                rule("G513-TIMING", "AE", "cdash_model_timing_fields()",
                        "contains_all($list, [\"VISITNUM\", \"VISDAT\", \"AEDAT\", \"AESTDAT\","
                                + " \"AEENDAT\"]) and count($list) == 5"),
                // 4035's form: the dataset carries a timing field
                rule("G513-4035", "AE", "cdash_model_timing_fields()",
                        "shares_elements_with(get_column_order_from_dataset(), $list)"),
                // G-513: a class's roots, the dashes removed; fixed names are no roots
                rule("G513-ROOTS", "FA", "cdash_model_roots(class=\"Findings\")",
                        "contains_all($list, [\"YN\", \"TESTCD\", \"TEST\", \"ORRES\"])"
                                + " and count($list) == 4"),
                rule("G513-FAROOTS", "FA", "cdash_model_roots(class=\"Findings About\")",
                        "count($list) == 1 and \"OBJ\" in $list"),
                rule("G513-IDROOTS", "FA", "cdash_model_roots(class=\"Identifiers\")",
                        "count($list) == 1 and \"SPID\" in $list"),
                // a class the Model holds with no root: SKIP, never an empty list
                rule("G513-EMPTY", "FA", "cdash_model_roots(class=\"Special-Purpose\")",
                        "count($list) >= 0"));
    }


    private StudyValidationResult run(Path aStore) throws IOException
    {
        Path dir = Files.createDirectory(tempDir.resolve("rules-" + System.nanoTime()));
        String fileName = "rules-corej-cdashig-2-3.json";
        Files.writeString(dir.resolve(fileName), "{ \"rules\": {\n" + rules() + "\n} }");
        new RulePackageManifest("test",
                List.of(new RulePackageManifest.Entry(fileName, "COREJ", "CDASHIG", "2.3", 8,
                        List.of(new StandardRef("cdashig/2-3", StandardRef.Role.PRIMARY)))))
                                .writeTo(dir);
        StudyValidationParams params = StudyValidationParams.builder().manager(manager())
                .dataLibrary(tempDir.toString()).rulesDir(dir.toString())
                .rulesPackages(List.of("corej-cdashig-2-3"))
                .controlledTerminologyPackages(List.of(SDTMCT)).metadataStore(aStore.toString())
                .build();
        return new StudyValidationService("0.0.0-test").validate(params);
    }


    private static DatasetExecutionSummary.RuleExecution on(StudyValidationResult result,
            String domain, String coreId)
    {
        List<DatasetExecutionSummary.RuleExecution> out = result.executionSummaries().stream()
                .filter(s -> domain.equals(s.domain())).flatMap(s -> s.ruleExecutions().stream())
                .filter(e -> coreId.equals(e.coreId())).toList();
        assertEquals(1, out.size(), () -> coreId + " on " + domain + ": " + out);
        return out.get(0);
    }


    private static long findings(StudyValidationResult result, String coreId)
    {
        return result.sections().issueDetails().stream()
                .filter(row -> coreId.equals(row.get("core_id"))).count();
    }


    private static void assertFires(StudyValidationResult result, String domain, String coreId)
    {
        DatasetExecutionSummary.RuleExecution e = on(result, domain, coreId);
        assertNotEquals("SKIPPED", e.status(), () -> coreId + " must run: " + e);
        assertEquals(1, findings(result, coreId), () -> coreId + " findings: " + e);
    }


    private static void assertSkips(StudyValidationResult result, String domain, String coreId,
            String aReason)
    {
        DatasetExecutionSummary.RuleExecution e = on(result, domain, coreId);
        assertEquals("SKIPPED", e.status(), () -> coreId + " must SKIP: " + e);
        assertEquals(0, findings(result, coreId));
        String reason = String.valueOf(e.notExecutedReason());
        assertTrue(reason.contains(aReason), () -> coreId + ": the reason, got: " + reason);
    }

    // ------------------------------------------------------------------ the tests


    @Test
    void anApDatasetReadsItsParallelDomainsCdashigFieldList() throws IOException
    {
        StudyValidationResult result = run(store(true));
        assertFires(result, "APMH", "G517-LIT");
        assertFires(result, "APMH", "G517-EXPR");
    }


    @Test
    void theCdashModelOfTheIgsModelHrefIsServed() throws IOException
    {
        StudyValidationResult result = run(store(true));
        assertFires(result, "AE", "G513-TIMING");
        assertFires(result, "AE", "G513-4035");
        assertFires(result, "FA", "G513-ROOTS");
        assertFires(result, "FA", "G513-FAROOTS");
        assertFires(result, "FA", "G513-IDROOTS");
        assertSkips(result, "FA", "G513-EMPTY", "Special-Purpose");
    }


    @Test
    void aStoreWithoutTheIgsCdashModelSkipsTheModelReadsVisibly() throws IOException
    {
        StudyValidationResult result = run(store(false));
        assertSkips(result, "AE", "G513-TIMING", "CDASH Model");
        assertSkips(result, "FA", "G513-ROOTS", "CDASH Model");
        // the IG's own reads are unaffected
        assertFires(result, "APMH", "G517-LIT");
        assertFalse(findings(result, "G513-4035") > 0);
    }
}
