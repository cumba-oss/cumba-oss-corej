package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
import net.cumba.cdisc.metadata.store.StoredCodelist;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredDomain;
import net.cumba.cdisc.metadata.store.StoredField;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredScenario;
import net.cumba.cdisc.metadata.store.StoredTerm;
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
 * {@code PLAN-corej-engine-cdash-metadata} P2 (E-2, E-5, E-10; C-1, C-6, C-7, C-8, C-8b) — a
 * CDASHIG run whose store holds its IG is <b>served</b> from the store's CDASH view, driven through
 * {@link StudyValidationService#validate} on CDASH-shaped AE (no {@code SITEID}, an {@code HR}
 * field) and DM (a scenario-only domain at 2.3) data:
 * <ul>
 * <li>the IG's field order and {@code core=[…]} answer — an absent {@code HR} field is listed — and
 * {@code var_codelist("LIBRARY")} answers the IG's short name;</li>
 * <li>CT membership (probe 9905) resolves with an explicit {@code cdashct} + {@code sdtmct}
 * selection;</li>
 * <li>{@code required_variables()} / {@code expected_variables()} (probes 9908 / 9907), the model
 * walks and every field read on the scenario-only DM SKIP <b>per call</b>, each with its own
 * reason, while the provider answers every other read in the same run (C-8b);</li>
 * <li>the data-only probe 9901 keeps firing.</li>
 * </ul>
 * Before P2 the store never served a CDASH run: every library rule here SKIPPED as <em>"not served
 * by the metadata store"</em> (P1's fail-closed arm). The rules sit in a package that declares no
 * standard of its own (the manifest does), so the CE-Q1 load gate — a COREJ-CDASH package's own
 * {@code required_variables()} is a load error — does not pre-empt the run-time refusal tested here
 * ({@code CdashLibraryCoreLoadTest} covers the gate). The store's CDASH product is built here from
 * the store's records, so this test reads the start HEAD's store API only.
 */
class CdashStoreRunTest
{

    private static final String CDASHCT = "cdashct-2026-12-19";

    private static final String SDTMCT = "sdtmct-2023-06-30";

    private static final String CORE_REFUSED = "states no Req / Exp core";

    @TempDir
    Path tempDir;

    // ------------------------------------------------------------------
    // Fixture: the store
    // ------------------------------------------------------------------

    private static StoredField field(String aName, String aOrdinal, String aCore)
    {
        return StoredField.builder().name(aName).label(aName).ordinal(aOrdinal).core(aCore)
                .simpleDatatype("Char").build();
    }


    /**
     * A CDASHIG 2.3 in the stored shape of the real one: AE's fields listed out of ordinal order
     * (SITEID an {@code HR} field the data lacks; AEYN's codelist by short name and C-code), DM
     * with no domain-level field and one scenario.
     */
    private static StoredProduct cdashig()
    {
        StoredField aeyn = StoredField.builder().name("AEYN").label("Any Adverse Event")
                .ordinal("4").core("O").simpleDatatype("Char")
                .codelistSubmissionValues(List.of("NY")).codelistIds(List.of("C66742")).build();
        StoredDomain ae = new StoredDomain("AE", "Adverse Events", "1", null,
                List.of(field("AESEV", "6", "R/C"), field("AETERM", "5", "HR"), aeyn,
                        field("SUBJID", "3", "HR"), field("SITEID", "2", "HR"),
                        field("STUDYID", "1", "HR")));
        StoredDomain dm = new StoredDomain("DM", "Demographics", "2", null, List.of());
        StoredScenario single = new StoredScenario(
                "Birth date collection using a single date field", "Demographics", "DM", "1",
                List.of(field("STUDYID", "1", "HR"), field("BRTHDAT", "2", "R/C")));
        return StoredProduct.builder().key("standards/cdashig/2-3").name("CDASHIG v2.3")
                .version("2-3").modelHref("/mdr/cdash/1-3")
                .classes(List.of(
                        new StoredClass("Events", "Events", "2", List.of(), List.of(), null,
                                List.of(ae), List.of(), List.of()),
                        new StoredClass("Special-Purpose", "Special-Purpose", "5", List.of(),
                                List.of(), null, List.of(dm), List.of(single), List.of())))
                .build();
    }


    private Path store() throws IOException
    {
        Path file = tempDir.resolve("store.zip");
        StoredCodelist ny = new StoredCodelist("NY", "C66742", "No Yes Response", null, null, null,
                Boolean.FALSE, List.of(new StoredTerm("N", "C49487", "No", null, List.of("No")),
                        new StoredTerm("Y", "C49488", "Yes", null, List.of("Yes", "YES"))));
        StoredCodelist cdashOnly = new StoredCodelist("CDASHONLY", "C900100", null, null, null,
                null, Boolean.FALSE, List.of(new StoredTerm("ALPHA", "C900101", null, null, null)));
        new MetadataStoreWriter().addProduct(cdashig())
                .addCtPackage(new StoredCtPackage(SDTMCT, List.of(ny)))
                .addCtPackage(new StoredCtPackage(CDASHCT, List.of(cdashOnly)))
                .publishedCtPackages(List.of(SDTMCT, CDASHCT))
                .productCatalogue(List.of("standards/cdashig/2-3")).write(file);
        return file;
    }

    // ------------------------------------------------------------------
    // Fixture: the study
    // ------------------------------------------------------------------


    /** CDASH-shaped AE: no DOMAIN, no USUBJID, no SITEID; AEYN X on subject 002. */
    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("STUDYID", "S1", "S1", "S1")
                .col("SUBJID", "001", "002", "003").col("AEYN", "Y", "X", "N")
                .col("AETERM", "HEADACHE", "NAUSEA", "FEVER")
                .col("AESTDAT", "15-JAN-2020", "UN-JAN-2020", "02-FEB-2020")
                .col("AESEV", "MILD", "MILD", "SEVERE").build();
    }


    private static IDataTable dm()
    {
        return MockTable.of().name("DM").col("STUDYID", "S1", "S1").col("SUBJID", "001", "002")
                .col("BRTHDAT", "01-JAN-1970", "UN-UNK-1980").build();
    }


    private static IMetadataLibrary studyMeta()
    {
        return TestMetadataFixtures.lib("study").build();
    }


    /** A manager over the two members AE and DM; every other method answers its empty value. */
    private static IDataTableManager manager()
    {
        Map<Object, IDataTable> tables = new HashMap<>();
        Map<Object, IDataTableRef> refs = new HashMap<>();
        List<ILibraryMemberRef> members = new java.util.ArrayList<>();
        for (IDataTable table : List.of(ae(), dm()))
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
        IMetadataLibrary meta = studyMeta();
        return (IDataTableManager) Proxy.newProxyInstance(CdashStoreRunTest.class.getClassLoader(),
                new Class<?>[]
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
                case "toString" -> "CdashStoreRunTest manager";
                default -> empty(method.getReturnType());
                });
    }


    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, Map<String, Object> answers)
    {
        return (T) Proxy.newProxyInstance(CdashStoreRunTest.class.getClassLoader(), new Class<?>[]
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

    // ------------------------------------------------------------------
    // Fixture: the rules
    // ------------------------------------------------------------------


    private static String rule(String id, String domain, String binding, String expression)
    {
        String bindings = binding.isEmpty() ? ""
                : "\"Bindings\": [{\"name\": \"$list\", \"expression\": \""
                        + binding.replace("\"", "\\\"") + "\"}],";
        return """
                "%s": {
                  "Core": {"Id": "%s"},
                  "Scope": {"Domains": {"Include": ["%s"]}},
                  %s
                  "Check": {"expression": "%s"},
                  "Outcome": {"Message": "%s fired"}
                }""".formatted(id, id, domain, bindings, expression.replace("\"", "\\\""), id);
    }


    private static String rules()
    {
        return String.join(",\n",
                // probe 9901: data only
                rule("P-9901", "AE", "", "not empty(AEYN) and AEYN not in [\"Y\", \"N\"]"),
                // probes 9908 / 9907: fire when the list lacks STUDYID — refused on CDASH
                rule("P-9908", "AE", "required_variables()",
                        "not contains_all(upper($list), [\"STUDYID\"])"),
                rule("P-9907", "AE", "expected_variables()",
                        "not contains_all(upper($list), [\"STUDYID\"])"),
                // the IG's field order: SITEID listed (absent from the data), AESTDAT not (no IG
                // field of the fixture)
                rule("P-ORDER", "AE", "get_column_order_from_library()",
                        "contains_all(upper($list), [\"STUDYID\", \"SITEID\", \"AESEV\"]) and"
                                + " \"AESTDAT\" not in upper($list)"),
                // CE-Q1: the HR fields, absent SITEID included, no O / R/C field
                rule("P-CORE-HR", "AE", "get_column_order_from_library(core=[\"HR\"])",
                        "contains_all($list, [\"STUDYID\", \"SITEID\", \"SUBJID\", \"AETERM\"])"
                                + " and \"AEYN\" not in $list and \"AESEV\" not in $list"),
                // var_codelist("LIBRARY") on AE answers in the same run as the refusals
                rule("P-CODELIST", "AE", "",
                        "var_name() == \"AEYN\" and var_codelist(\"LIBRARY\") == \"NY\""),
                // probe 9905: CT membership through the bound sdtmct
                rule("P-9905", "AE", "",
                        "not empty(AEYN) and AEYN not in codelist_terms(codelists=[\"NY\"],"
                                + " level=\"term\", returntype=\"value\")"),
                // G-514 (PLAN-corej-engine-cdash-codelist-synonyms T6): the field's codelist's term
                // synonyms and preferred terms, served from the bound sdtmct on a CDASH run
                rule("P-SYN", "AE", "",
                        "var_name() == \"AEYN\" and value() == \"Y\""
                                + " and \"YES\" in var_codelist_term_synonyms(\"LIBRARY\")"),
                rule("P-PT", "AE", "",
                        "var_name() == \"AEYN\" and value() == \"N\""
                                + " and \"No\" in var_codelist_term_pref_terms(\"LIBRARY\")"),
                // section 4 row 18 / 2.4: the extensibility flag is served on a CDASH run (a pin)
                rule("P-EXT", "AE", "",
                        "var_name() == \"AEYN\" and value() == \"X\""
                                + " and var_codelist_extensible(\"LIBRARY\") == false"),
                // a model walk: no SDTM model on a CDASH run
                rule("P-MODEL", "AE", "get_model_column_order()", "count($list) > 0"),
                // PLAN-engine-model-qualifier-fragment FQ-D6: the per-row model qualifier
                // lookup refuses with the same CDASH reason
                rule("P-QLABEL", "AE", "", "not empty(model_qualifier_label(AETERM))"),
                rule("P-QNAME", "AE", "", "not empty(model_qualifier_name(AETERM))"),
                // DM 2.3 has no domain-level field table: the field reads SKIP
                rule("P-DM-ORDER", "DM", "get_column_order_from_library()", "count($list) > 0"),
                rule("P-DM-LIB", "DM", "",
                        "var_name() == \"BRTHDAT\" and empty(var_label(\"LIBRARY\"))"),
                // the same field read inline, behind the loader's available(<call>) gate: the
                // refusal's reason, not the gate's "precondition not met"
                rule("P-DM-INLINE", "DM", "", "count(get_column_order_from_library()) > 0"),
                rule("P-9908-INLINE", "AE", "",
                        "not contains_all(upper(required_variables()), [\"STUDYID\"])"));
    }


    private StudyValidationResult run(@Nullable Path aStore, List<String> aCt) throws IOException
    {
        return run(aStore, aCt, Map.of());
    }


    private StudyValidationResult run(@Nullable Path aStore, List<String> aCt,
            Map<String, String> aScenarios)
        throws IOException
    {
        Path dir = Files.createDirectory(tempDir.resolve("rules-" + System.nanoTime()));
        String fileName = "rules-corej-cdashig-2-3.json";
        Files.writeString(dir.resolve(fileName), "{ \"rules\": {\n" + rules() + "\n} }");
        new RulePackageManifest("test",
                List.of(new RulePackageManifest.Entry(fileName, "COREJ", "CDASHIG", "2.3", 14,
                        List.of(new StandardRef("cdashig/2-3", StandardRef.Role.PRIMARY)))))
                                .writeTo(dir);
        StudyValidationParams.Builder params = StudyValidationParams.builder().manager(manager())
                .dataLibrary(tempDir.toString()).rulesDir(dir.toString())
                .rulesPackages(List.of("corej-cdashig-2-3")).controlledTerminologyPackages(aCt)
                .datasetCdashScenarios(aScenarios);
        if (aStore != null)
        {
            params.metadataStore(aStore.toString());
        }
        return new StudyValidationService("0.0.0-test").validate(params.build());
    }

    // ------------------------------------------------------------------
    // Report accessors
    // ------------------------------------------------------------------


    private static long findings(StudyValidationResult result, String coreId)
    {
        return result.sections().issueDetails().stream()
                .filter(row -> coreId.equals(row.get("core_id"))).count();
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


    private static void assertFires(StudyValidationResult result, String coreId, long expected)
    {
        assertNotEquals("SKIPPED", on(result, "AE", coreId).status(),
                () -> coreId + " must run: " + on(result, "AE", coreId));
        assertEquals(expected, findings(result, coreId), () -> coreId + " findings");
    }


    private static void assertSkips(StudyValidationResult result, String domain, String coreId,
            String aReason)
    {
        DatasetExecutionSummary.RuleExecution e = on(result, domain, coreId);
        assertEquals("SKIPPED", e.status(), () -> coreId + " must SKIP: " + e);
        assertEquals(0, findings(result, coreId), coreId + " must produce no finding");
        String reason = String.valueOf(e.notExecutedReason());
        assertTrue(reason.contains(aReason),
                () -> coreId + ": the reason names the refusal, got: " + reason);
    }

    // ------------------------------------------------------------------
    // The tests
    // ------------------------------------------------------------------


    @Test
    void aCdashRunIsServedFromTheStore_fieldOrderCoreAndCodelistAnswer() throws IOException
    {
        StudyValidationResult result = run(store(), List.of(CDASHCT, SDTMCT));
        assertFires(result, "P-ORDER", 1);
        assertFires(result, "P-CORE-HR", 1);
        assertFires(result, "P-CODELIST", 1);
        // probe 9905: AEYN X is no NY term of the bound sdtmct
        assertFires(result, "P-9905", 1);
        // kept: the data-only probe
        assertFires(result, "P-9901", 1);
        // G-514: the term lists and the flag of AEYN's NY, one finding each
        assertFires(result, "P-SYN", 1);
        assertFires(result, "P-PT", 1);
        assertFires(result, "P-EXT", 1);
        Object basis = result.sections().conformanceDetails().get("Library_Metadata_Basis");
        assertFalse(String.valueOf(basis).contains("not served"),
                () -> "a served CDASH run states no not-served cause, got: " + basis);
    }


    @Test
    void theCoreObligationsAndTheModelAreRefusedPerCall_withTheirOwnReasons() throws IOException
    {
        StudyValidationResult result = run(store(), List.of(CDASHCT, SDTMCT));
        // probes 9908 / 9907: FIRED through the SDTM-bound route of the start HEAD's harness, SKIP
        // "not served" in a production run of the start HEAD; now a per-call refusal
        assertSkips(result, "AE", "P-9908", CORE_REFUSED);
        assertSkips(result, "AE", "P-9907", CORE_REFUSED);
        assertSkips(result, "AE", "P-MODEL", "binds no SDTM model");
        assertSkips(result, "AE", "P-QLABEL", "binds no SDTM model");
        assertSkips(result, "AE", "P-QNAME", "binds no SDTM model");
        // … while the same provider answers the field order in the same run
        assertFires(result, "P-ORDER", 1);
    }


    /**
     * Re-pinned by {@code PLAN-corej-engine-cdash-scenarios} DS-D14: DM's one scenario here is
     * <i>single date field</i> {STUDYID, BRTHDAT}, which the fixture DM carries whole, so the data
     * set is placed in it (DS-Q2 (c)) and its field reads answer from the scenario — where E9 C-8b
     * had to SKIP them (the unplaced SKIP is {@code CdashScenarioReadsTest}'s). The core obligation
     * stays refused.
     */
    @Test
    void aScenarioOnlyDomainPlacedInItsScenario_answersItsFieldReads() throws IOException
    {
        StudyValidationResult result = run(store(), List.of(CDASHCT, SDTMCT));
        assertEquals("EXECUTED", on(result, "DM", "P-DM-ORDER").status(),
                () -> String.valueOf(on(result, "DM", "P-DM-ORDER")));
        assertEquals(1, findings(result, "P-DM-ORDER"), "count($list) > 0: one dataset finding");
        assertEquals("EXECUTED", on(result, "DM", "P-DM-LIB").status());
        assertEquals(0, findings(result, "P-DM-LIB"), "BRTHDAT's library label answers");
        assertEquals(1, findings(result, "P-DM-INLINE"));
        assertSkips(result, "AE", "P-9908-INLINE", CORE_REFUSED);
    }


    /** DS-D2: {@code NAME=DOMAIN:SCENARIO} splits at the FIRST colon; a malformed value fails. */
    @Test
    void aDeclaredValueSplitsAtTheFirstColon()
    {
        StudyValidationParams p = StudyValidationParams.builder().manager(manager())
                .datasetCdashScenarios(Map.of("vs_export.csv",
                        "vs:VS - Implementation Options: HorizontalGeneric"))
                .build();
        assertEquals(
                new StudyValidationParams.DeclaredScenario("VS",
                        "VS - Implementation Options: HorizontalGeneric"),
                p.datasetCdashScenarios().get("VS_EXPORT.CSV"));
        for (String bad : List.of("Central Processing", "LB:", ":Central Processing",
                "L B:Central Processing"))
        {
            assertThrows(IllegalArgumentException.class,
                    () -> StudyValidationParams.builder().datasetCdashScenarios(Map.of("LB", bad)),
                    bad);
        }
    }


    /** DS-D5: a declaration places the data set as inference does, and is checked first. */
    @Test
    void aDeclaredScenarioPlacesTheDataSet_andABadOneAbortsTheRun() throws IOException
    {
        StudyValidationResult declared = run(store(), List.of(CDASHCT, SDTMCT),
                Map.of("dm.csv", "DM:Birth date collection using a single date field"));
        assertEquals(1, findings(declared, "P-DM-ORDER"));
        StudyValidationException lacked = assertThrows(StudyValidationException.class,
                () -> run(store(), List.of(CDASHCT, SDTMCT),
                        Map.of("DM", "DM:Birth date collection using three date fields")));
        assertTrue(lacked.getMessage().contains("CDASHIG 2-3 has no DM scenario \"Birth date"
                + " collection using three date fields\" (its scenarios: [Birth date collection"
                + " using a single date field]"), lacked.getMessage());
        StudyValidationException otherDomain = assertThrows(StudyValidationException.class,
                () -> run(store(), List.of(CDASHCT, SDTMCT),
                        Map.of("DM", "AE:Birth date collection using a single date field")));
        assertTrue(otherDomain.getMessage().contains("the data set's domain is DM, not AE"),
                otherDomain.getMessage());
        StudyValidationException noCdash = assertThrows(StudyValidationException.class,
                () -> run(null, List.of(),
                        Map.of("DM", "DM:Birth date collection using a single date field")));
        assertTrue(noCdash.getMessage().contains("the run binds no CDASHIG"), noCdash.getMessage());
    }


    @Test
    void aCdashRunWithoutAStoreDegrades_theR2Cause() throws IOException
    {
        // P2: a CDASH run is one the store serves, so without a store it is R2 — named "no
        // metadata store is configured" since the E9 T2 review L1 (it was the generic "could not
        // be consulted") — no longer P1's "not served" (CdashRunKindTest re-pinned the same way)
        StudyValidationResult result = run(null, List.of());
        assertSkips(result, "AE", "P-ORDER", "no metadata store is configured");
        assertSkips(result, "AE", "P-9908", "no metadata store is configured");
        // a store named but missing is its own named cause, and a store that opens but lacks the
        // run's CDASH IG keeps the generic clause
        StudyValidationResult missing = run(tempDir.resolve("no-such-store.zip"), List.of());
        assertSkips(missing, "AE", "P-ORDER",
                "the configured metadata store is not an existing file");
        Path noCdash = tempDir.resolve("no-cdash-store.zip");
        new MetadataStoreWriter().addCtPackage(new StoredCtPackage(SDTMCT, List.of()))
                .publishedCtPackages(List.of(SDTMCT)).write(noCdash);
        StudyValidationResult lacking = run(noCdash, List.of());
        assertSkips(lacking, "AE", "P-ORDER", "could not be consulted");
        assertFires(result, "P-9901", 1);
    }
}
