package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-corej-engine-cdash-metadata} P5 (E-7, CE-Q3 (a), C-11): the run's dataset → domain
 * alias map ({@link StudyValidationParams#datasetDomainAliases()}) end to end through
 * {@link StudyValidationService#validate}, the entry point of every surface. A CDASH collection
 * export {@code AE_EXPORT} (no {@code DOMAIN} column, no Define) aliased to {@code AE}:
 * <ul>
 * <li>a {@code Scope.Domains: [AE]} rule <b>executes</b> on it (review B-H4: an alias read only in
 * {@code domainPrefix} would never select it);</li>
 * <li>{@code --} resolves to {@code AE} ({@code --TERM} is {@code AETERM});</li>
 * <li>{@code get_column_order_from_library()} — a one-argument domain read (look N4) — answers from
 * the store's AE (its exact order is pinned at the function,
 * {@code DatasetDomainAliasReadsTest});</li>
 * <li>a row-0 {@code DOMAIN} cell wins over the alias (the Define's precedence is pinned at the
 * validator, {@code DatasetDomainAliasReadsTest}).</li>
 * </ul>
 * Hermetic: a synthetic store with one SDTMIG 3.4 AE, a proxy manager (no Mockito).
 */
class DatasetDomainAliasRunTest
{

    @TempDir
    Path tempDir;

    /** A CDASH-shaped export: three subjects, no DOMAIN, no USUBJID. */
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


    private static IDataTableManager manager(IDataTable table)
    {
        IDataTableLibraryRef lib = proxy(IDataTableLibraryRef.class,
                Map.of("getUri", "file:///study"));
        ILibraryMemberRef member = proxy(ILibraryMemberRef.class,
                Map.of("getName", "AE_EXPORT", "getUri", "file:///study/ae_export.csv"));
        IDataTableRef ref = proxy(IDataTableRef.class, Map.of());
        return (IDataTableManager) Proxy
                .newProxyInstance(DatasetDomainAliasRunTest.class.getClassLoader(), new Class<?>[]
                {
                        IDataTableManager.class
                }, (p, method, args) -> switch (method.getName())
                {
                case "getLibraryRef" -> lib;
                case "getLibraryMembers" -> Stream.of(member);
                case "getDataTableRef" -> ref;
                case "getDataTable" -> table;
                case "hashCode" -> System.identityHashCode(p);
                case "equals" -> p == args[0];
                case "toString" -> "DatasetDomainAliasRunTest manager";
                default -> empty(method.getReturnType());
                });
    }


    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, Map<String, Object> answers)
    {
        return (T) Proxy.newProxyInstance(DatasetDomainAliasRunTest.class.getClassLoader(),
                new Class<?>[]
                {
                        type
                }, (p, method, args) -> switch (method.getName())
                {
                case "hashCode" -> System.identityHashCode(p);
                case "equals" -> p == args[0];
                case "toString" -> type.getSimpleName();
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
    private static final String SCOPE = "P5-SCOPE";

    /** {@code --TERM}: AETERM when the domain is AE, a missing column otherwise. */
    private static final String DASH = "P5-DASH";

    /** The library's AE column order, read through a binding (the corpus's shape). */
    private static final String ORDER = "P5-ORDER";

    private Path rulesDir() throws IOException
    {
        Path dir = Files.createDirectory(tempDir.resolve("rules-" + System.nanoTime()));
        String fileName = "rules-p5-alias.json";
        String rules = String.join(",\n", rule(SCOPE, "AE", "", "AETERM == \"NAUSEA\""),
                rule(DASH, "ALL", "", "--TERM == \"NAUSEA\""),
                rule(ORDER, "ALL", "get_column_order_from_library()",
                        "contains_all(upper($list), [\"STUDYID\", \"DOMAIN\", \"USUBJID\","
                                + " \"AESEQ\", \"AETERM\"]) and AETERM == \"NAUSEA\""));
        Files.writeString(dir.resolve(fileName), "{ \"rules\": {\n" + rules + "\n} }");
        new RulePackageManifest("test",
                List.of(new RulePackageManifest.Entry(fileName, "COREJ", "SDTMIG", "3.4", 3,
                        List.of(new StandardRef("sdtmig/3-4", StandardRef.Role.PRIMARY)))))
                                .writeTo(dir);
        return dir;
    }


    /** One SDTMIG 3.4 product holding AE, its variables in IG order. */
    private Path store() throws IOException
    {
        Path file = tempDir.resolve("store-" + System.nanoTime() + ".zip");
        List<StoredVariable> vars = List.of(variable("STUDYID", "1"), variable("DOMAIN", "2"),
                variable("USUBJID", "3"), variable("AESEQ", "4"), variable("AETERM", "5"));
        StoredProduct ig = StoredProduct.builder().key("standards/sdtmig/3-4").version("3-4")
                .classes(
                        List.of(new StoredClass("Events", null, "1", List.of(),
                                List.of(new StoredDataset("AE", "Adverse Events", "1", null, vars,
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


    private StudyValidationResult run(IDataTable table, Map<String, String> aliases)
        throws IOException
    {
        return new StudyValidationService("0.0.0-test").validate(StudyValidationParams.builder()
                .manager(manager(table)).dataLibrary(tempDir.toString())
                .rulesDir(rulesDir().toString()).rulesPackages(List.of("p5-alias"))
                .metadataStore(store().toString()).datasetDomainAliases(aliases).build());
    }


    private static long findings(StudyValidationResult result, String coreId)
    {
        return result.sections().issueDetails().stream()
                .filter(row -> coreId.equals(row.get("core_id"))).count();
    }


    private static List<DatasetExecutionSummary.RuleExecution> executions(
            StudyValidationResult result, String coreId)
    {
        return result.executionSummaries().stream().filter(s -> "AE_EXPORT".equals(s.domain()))
                .flatMap(s -> s.ruleExecutions().stream()).filter(e -> coreId.equals(e.coreId()))
                .toList();
    }


    /** The rule ran on AE_EXPORT (not SKIPPED) and flagged exactly the NAUSEA row. */
    private static void assertExecutesAndFlagsOneRow(StudyValidationResult result, String coreId)
    {
        List<DatasetExecutionSummary.RuleExecution> runs = executions(result, coreId);
        assertEquals(1, runs.size(), () -> coreId + " on AE_EXPORT: " + runs);
        assertNotEquals("SKIPPED", runs.get(0).status(), () -> coreId + ": " + runs.get(0));
        assertEquals(1, findings(result, coreId), () -> coreId + ": the NAUSEA row, " + runs);
    }


    /** The rule ran on AE_EXPORT but SKIPPED, with no finding (its name is not a domain). */
    private static void assertSkipsWithoutFinding(StudyValidationResult result, String coreId)
    {
        List<DatasetExecutionSummary.RuleExecution> runs = executions(result, coreId);
        assertEquals(0, findings(result, coreId), () -> coreId + ": " + runs);
        assertEquals(1, runs.size(), () -> coreId + " on AE_EXPORT: " + runs);
        assertEquals("SKIPPED", runs.get(0).status(), () -> coreId + ": " + runs.get(0));
    }


    /**
     * The rule ran on AE_EXPORT and found nothing: {@code --TERM} named no column of it (the name
     * {@code AE_EXPORTTERM} is an evaluation ERROR, an absent {@code CMTERM} a constant missing).
     */
    private static void assertNoFinding(StudyValidationResult result, String coreId)
    {
        List<DatasetExecutionSummary.RuleExecution> runs = executions(result, coreId);
        assertEquals(1, runs.size(), () -> coreId + " on AE_EXPORT: " + runs);
        assertEquals(0, findings(result, coreId), () -> coreId + ": " + runs);
    }


    /** The scope gate refused the rule on AE_EXPORT: SKIPPED, no finding. */
    private static void assertOutOfScope(StudyValidationResult result, String coreId)
    {
        assertSkipsWithoutFinding(result, coreId);
        String reason = String.valueOf(executions(result, coreId).get(0).notExecutedReason());
        assertTrue(reason.contains("not in Scope.Domains.Include"), reason);
    }

    // ------------------------------------------------------------------
    // C-11 red-first rows
    // ------------------------------------------------------------------


    @Test
    void anAliasedExport_runsItsDomainsRules_resolvesDashes_andReadsItsLibraryOrder()
        throws IOException
    {
        StudyValidationResult result = run(aeExport(), Map.of("AE_EXPORT", "AE"));

        assertExecutesAndFlagsOneRow(result, SCOPE);
        assertExecutesAndFlagsOneRow(result, DASH);
        assertExecutesAndFlagsOneRow(result, ORDER);
    }


    @Test
    void withoutTheAlias_theExportIsWhatItsNameSays() throws IOException
    {
        StudyValidationResult result = run(aeExport(), Map.of());

        assertOutOfScope(result, SCOPE);
        assertNoFinding(result, DASH);
        assertSkipsWithoutFinding(result, ORDER);
    }


    @Test
    void theAliasKeyMatchesTheMemberCaseAndExtensionBlind() throws IOException
    {
        StudyValidationResult result = run(aeExport(), Map.of("ae_export.csv", "ae"));

        assertExecutesAndFlagsOneRow(result, SCOPE);
        assertExecutesAndFlagsOneRow(result, DASH);
    }


    @Test
    void aRowZeroDomainCellWinsOverTheAlias() throws IOException
    {
        StudyValidationResult result = run(aeExportSayingCm(), Map.of("AE_EXPORT", "AE"));

        assertOutOfScope(result, SCOPE);
        assertNoFinding(result, DASH);
    }

    // ------------------------------------------------------------------
    // The parameter
    // ------------------------------------------------------------------


    @Test
    void theAliasMapIsUpperCasedOnceAndImmutable()
    {
        Map<String, String> given = new LinkedHashMap<>();
        given.put(" ae_export ", " ae ");
        StudyValidationParams params = StudyValidationParams.builder().manager(manager(aeExport()))
                .datasetDomainAliases(given).build();
        assertEquals(Map.of("AE_EXPORT", "AE"), params.datasetDomainAliases());
        assertThrows(UnsupportedOperationException.class,
                () -> params.datasetDomainAliases().put("X", "Y"));
        assertEquals(Map.of(), StudyValidationParams.builder().manager(manager(aeExport()))
                .datasetDomainAliases(null).build().datasetDomainAliases());
    }


    @Test
    void aBlankOrAmbiguousAliasIsRefused()
    {
        assertThrows(IllegalArgumentException.class, () -> StudyValidationParams.builder()
                .datasetDomainAliases(Map.of("AE_EXPORT", " ")));
        assertThrows(IllegalArgumentException.class,
                () -> StudyValidationParams.builder().datasetDomainAliases(Map.of(" ", "AE")));
        assertThrows(IllegalArgumentException.class, () -> StudyValidationParams.builder()
                .datasetDomainAliases(Map.of("AE_EXPORT", "A E")));
        Map<String, String> twoDomains = new LinkedHashMap<>();
        twoDomains.put("ae_export", "AE");
        twoDomains.put("AE_EXPORT", "CM");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> StudyValidationParams.builder().datasetDomainAliases(twoDomains));
        assertTrue(e.getMessage().contains("AE_EXPORT"), e.getMessage());
        // E9 T2 review L3: a key's file extension is ignored when matched, so two spellings of one
        // member are one key — the run kept the first and dropped CM silently
        Map<String, String> extension = new LinkedHashMap<>();
        extension.put("AE_EXPORT.xpt", "AE");
        extension.put("ae_export", "CM");
        IllegalArgumentException ext = assertThrows(IllegalArgumentException.class,
                () -> StudyValidationParams.builder().datasetDomainAliases(extension));
        assertTrue(ext.getMessage().contains("AE_EXPORT") && ext.getMessage().contains("CM"),
                ext.getMessage());
        // the declared-scenario map is matched the same way (its twin)
        Map<String, String> scenarios = new LinkedHashMap<>();
        scenarios.put("dm.xpt", "DM:Birth date collection using a single date field");
        scenarios.put("DM", "DM:Birth date collection using three date fields");
        IllegalArgumentException sc = assertThrows(IllegalArgumentException.class,
                () -> StudyValidationParams.builder().datasetCdashScenarios(scenarios));
        assertTrue(sc.getMessage().contains("two CDASH scenarios"), sc.getMessage());
        // the same alias twice is no conflict
        Map<String, String> same = new LinkedHashMap<>();
        same.put("ae_export", "ae");
        same.put("AE_EXPORT", "AE");
        assertEquals(Map.of("AE_EXPORT", "AE"),
                StudyValidationParams.builder().manager(manager(aeExport()))
                        .datasetDomainAliases(same).build().datasetDomainAliases());
    }
}
