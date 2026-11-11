package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.cumba.cdisc.metadata.store.CtSelection;
import net.cumba.cdisc.metadata.store.CtStandardRef;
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
 * {@code PLAN-corej-engine-cdash-metadata} P1 (E-1, E-3, E-4, the TIG library-fallback bug; C-1,
 * C-1b): a run whose standard the metadata store does not serve — a sponsor standard
 * ({@code custom}); and, since P2, a {@code cdashig} run without a store (R2), and since
 * {@code PLAN-engine-tig-standard-runs} P2 a {@code tig} run on its SDTM leg without a store (R2;
 * before, {@code tig} was {@code UNKNOWN}-kind and never served, X1) — fails <b>closed</b>: its
 * library-dependent rules SKIP with the cause named, instead of answering
 * {@code required_variables()} / {@code expected_variables()} /
 * {@code get_column_order_from_library()} from the study's own metadata or the empty set.
 *
 * <p>
 * Driven through {@link StudyValidationService#validate}, the entry point of every surface, on
 * CDASH-shaped AE data (catalog {@code audits/corej-cdash-2026-11-03/PROBE}: no {@code DOMAIN}, no
 * {@code USUBJID}, {@code DD-MON-YYYY} dates). The rules are that probe's 9901 / 9902 (data only,
 * must keep firing) and 9907 / 9908 (the discriminators: they fire exactly when the list lacks
 * {@code STUDYID}, so an empty answer is visible), plus a column-order rule that fires when the
 * list holds {@code AETERM} — the answer the study's own metadata gives (it declares only AETERM).
 * No Mockito: the manager is a small dynamic proxy.
 * </p>
 */
class CdashRunKindTest
{

    private static final String NOT_SERVED = "is not served by the metadata store";

    @TempDir
    Path tempDir;

    // ------------------------------------------------------------------
    // Fixture
    // ------------------------------------------------------------------

    /** The CDASH-shaped AE of probe E2: three subjects, one bad AEYN, one "N" with a term. */
    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("STUDYID", "S1", "S1", "S1")
                .col("SITEID", "01", "01", "01").col("SUBJID", "001", "002", "003")
                .col("AEYN", "Y", "X", "N").col("AETERM", "HEADACHE", "NAUSEA", "FEVER")
                .col("AESTDAT", "15-JAN-2020", "UN-JAN-2020", "02-FEB-2020")
                .col("AESEV", "MILD", "MILD", "SEVERE").build();
    }


    /**
     * The study's own metadata: AE declares only AETERM, core {@code Req} — the answer a run that
     * falls back to the study library gives for {@code required_variables()},
     * {@code expected_variables()} and {@code get_column_order_from_library()} (the wrong source;
     * the IG's lists hold STUDYID).
     */
    private static IMetadataLibrary studyMeta()
    {
        return TestMetadataFixtures.lib("study").table(TestMetadataFixtures.table("AE")
                .label("Adverse Events")
                .column(TestMetadataFixtures
                        .column("AETERM", 0, net.cumba.datatable.values.DataValueType.STRING)
                        .label("Reported Term for the Adverse Event").core("Req").build())
                .build()).build();
    }


    /** A one-member manager (member {@code AE}); every other method answers its empty value. */
    private static IDataTableManager manager()
    {
        IDataTable table = ae();
        IMetadataLibrary meta = studyMeta();
        IDataTableLibraryRef lib = proxy(IDataTableLibraryRef.class,
                Map.of("getUri", "file:///study"));
        ILibraryMemberRef member = proxy(ILibraryMemberRef.class,
                Map.of("getName", "AE", "getUri", "file:///study/ae.csv"));
        IDataTableRef ref = proxy(IDataTableRef.class, Map.of());
        return (IDataTableManager) Proxy.newProxyInstance(CdashRunKindTest.class.getClassLoader(),
                new Class<?>[]
                {
                        IDataTableManager.class
                }, (p, method, args) -> switch (method.getName())
                {
                case "getLibraryRef" -> lib;
                case "getLibraryMembers" -> Stream.of(member);
                case "getDataTableRef" -> ref;
                case "getDataTable" -> table;
                case "getMetadataLibrary" -> meta;
                case "hashCode" -> System.identityHashCode(p);
                case "equals" -> p == args[0];
                case "toString" -> "CdashRunKindTest manager";
                default -> empty(method.getReturnType());
                });
    }


    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, Map<String, Object> answers)
    {
        return (T) Proxy.newProxyInstance(CdashRunKindTest.class.getClassLoader(), new Class<?>[]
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


    private static String rule(String id, String expression)
    {
        return rule(id, "", expression);
    }


    /**
     * A rule with one binding {@code $list} ({@code aBinding}) — the shape of probes 9907 / 9908,
     * which read the library list through a binding, never inline.
     */
    private static String rule(String id, String aBinding, String expression)
    {
        String bindings = aBinding.isEmpty() ? ""
                : "\"Bindings\": [{\"name\": \"$list\", \"expression\": \"" + aBinding + "\"}],";
        return """
                "%s": {
                  "Core": {"Id": "%s"},
                  "Scope": {"Domains": {"Include": ["AE"]}},
                  %s
                  "Check": {"expression": "%s"},
                  "Outcome": {"Message": "%s fired"}
                }""".formatted(id, id, bindings, expression.replace("\"", "\\\""), id);
    }

    /** Probe 9901 (i): a value list the IG prints, no library. */
    private static final String P9901 = "not empty(AEYN) and AEYN not in [\"Y\", \"N\"]";

    /** Probe 9902 (ii): cross-record by the CDASH key SUBJID, no library. */
    private static final String P9902 = "AEYN == \"N\" and record_count(filter=(not empty(AETERM)),"
            + " group=[SUBJID]) > 0";

    /** Probe 9907 (vii): fires when expected_variables() lacks STUDYID. */
    private static final String P9907 = "not contains_all(upper($list), [\"STUDYID\"])";

    /** Probe 9908 (viii): fires when required_variables() lacks STUDYID. */
    private static final String P9908 = P9907;

    /**
     * Fires when the column order holds AETERM — the study metadata's answer (the wrong source).
     */
    private static final String COLUMN_ORDER = "contains_all(upper($list), [\"AETERM\"])";

    /**
     * The same read inline: the loader gates it with a {@code library_available() and
     * available(<call>)} precondition, and on a degraded provider the SKIP names the cause as the
     * binding's does ({@code PLAN-corej-engine-cdash-metadata} X-1; it read "precondition not met",
     * the gate's words, on every degraded run, R2 included).
     */
    private static final String COLUMN_ORDER_INLINE = "contains_all(upper("
            + "get_column_order_from_library()), [\"AETERM\"])";

    private static String sixRules()
    {
        return String.join(",\n", rule("P-9901", P9901), rule("P-9902", P9902),
                rule("P-9907", "expected_variables()", P9907),
                rule("P-9908", "required_variables()", P9908),
                rule("P-ORDER", "get_column_order_from_library()", COLUMN_ORDER),
                rule("P-ORDER-INLINE", COLUMN_ORDER_INLINE));
    }


    /** Writes one package {@code rules-<id>.json} + its manifest, declaring {@code aDeclared}. */
    private Path rulesDir(String aPackageId, String aStandard, String aVersion,
            List<StandardRef> aDeclared)
        throws IOException
    {
        Path dir = Files.createDirectory(tempDir.resolve("rules-" + System.nanoTime()));
        String fileName = "rules-" + aPackageId + ".json";
        Files.writeString(dir.resolve(fileName), "{ \"rules\": {\n" + sixRules() + "\n} }");
        new RulePackageManifest("test", List.of(new RulePackageManifest.Entry(fileName, "COREJ",
                aStandard, aVersion, 6, aDeclared))).writeTo(dir);
        return dir;
    }


    private StudyValidationResult runPackage(String aPackageId, String aStandard, String aVersion,
            List<StandardRef> aDeclared, List<String> aProducts)
        throws IOException
    {
        return new StudyValidationService("0.0.0-test").validate(
                StudyValidationParams.builder().manager(manager()).dataLibrary(tempDir.toString())
                        .rulesDir(rulesDir(aPackageId, aStandard, aVersion, aDeclared).toString())
                        .rulesPackages(List.of(aPackageId)).metadataProducts(aProducts).build());
    }


    /** A CDASHIG 2.3 package selection: run standard {@code cdashig}. */
    private StudyValidationResult cdashRun() throws IOException
    {
        return runPackage("corej-cdashig-2-3", "CDASHIG", "2.3",
                List.of(new StandardRef("cdashig/2-3", StandardRef.Role.PRIMARY)), List.of());
    }


    /**
     * A TIG SDTM-leg package selection (CE-D2; per-leg package,
     * {@code PLAN-engine-tig-standard-runs} PN-C11): run standard {@code tig}, SDTM-kind by its leg
     * since that plan's P2.
     */
    private StudyValidationResult tigRun() throws IOException
    {
        return runPackage("draft-tig-sdtm-1-0", "TIG-SDTM", "1.0",
                List.of(new StandardRef("tig/1-0/sdtm", StandardRef.Role.PRIMARY)), List.of());
    }


    /** A sponsor package that declares nothing, run against {@code -mp custom/1-0}. */
    private StudyValidationResult customRun() throws IOException
    {
        return runPackage("custom-1-0", "custom", "1-0", List.of(),
                List.of("standards/custom/1-0"));
    }

    // ------------------------------------------------------------------
    // Report accessors
    // ------------------------------------------------------------------


    private static long findings(StudyValidationResult result, String coreId)
    {
        return result.sections().issueDetails().stream()
                .filter(row -> coreId.equals(row.get("core_id"))).count();
    }


    private static DatasetExecutionSummary.RuleExecution onAe(StudyValidationResult result,
            String coreId)
    {
        List<DatasetExecutionSummary.RuleExecution> out = result.executionSummaries().stream()
                .filter(s -> "AE".equals(s.domain())).flatMap(s -> s.ruleExecutions().stream())
                .filter(e -> coreId.equals(e.coreId())).toList();
        assertEquals(1, out.size(), () -> coreId + " on AE: " + out);
        return out.get(0);
    }


    private static void assertFires(StudyValidationResult result, String coreId)
    {
        assertTrue(findings(result, coreId) > 0,
                () -> coreId + " must fire: " + onAe(result, coreId));
        assertNotEquals("SKIPPED", onAe(result, coreId).status(), coreId);
    }


    /** SKIPPED on AE, no finding, the reason naming the unserved standard. */
    private static void assertSkipsNotServed(StudyValidationResult result, String coreId,
            String aStandard)
    {
        DatasetExecutionSummary.RuleExecution e = onAe(result, coreId);
        assertEquals("SKIPPED", e.status(), () -> coreId + " must SKIP: " + e);
        assertEquals(0, findings(result, coreId), coreId + " must produce no finding");
        String reason = String.valueOf(e.notExecutedReason());
        assertTrue(reason.contains("standard " + aStandard) && reason.contains(NOT_SERVED),
                () -> coreId + ": the reason names the cause, got: " + reason);
        assertFalse(reason.contains("could not be consulted"),
                () -> coreId + ": not the R2 wording, got: " + reason);
    }


    private static void assertBasisNamesTheStandard(StudyValidationResult result, String aStandard)
    {
        Object basis = result.sections().conformanceDetails().get("Library_Metadata_Basis");
        assertTrue(
                basis != null && basis.toString().contains("standard " + aStandard)
                        && basis.toString().contains(NOT_SERVED),
                () -> "the report says why the library rules SKIP, got: " + basis);
    }

    // ------------------------------------------------------------------
    // E-1 / E-4 — a cdashig run fails closed
    // ------------------------------------------------------------------


    /**
     * A CDASHIG run with no store configured. P1 pinned it "not served" (the store did not serve
     * CDASH yet); since P2 the store serves a CDASH run ({@code forCdash}), so without a store it
     * is the R2 degraded run every served kind takes — fail-closed all the same, with R2's cause.
     * The served run is {@code CdashStoreRunTest}'s.
     */
    @Test
    void cdashigRunWithoutAStore_libraryListsSkipAsR2_dataOnlyRulesStillFire() throws IOException
    {
        StudyValidationResult result = cdashRun();

        // probes 9907 / 9908: FIRED on the P1 start HEAD (the empty set, no SKIP)
        assertSkipsR2(result, "P-9907");
        assertSkipsR2(result, "P-9908");
        // the column order was answered from the study's own metadata (STUDYID)
        assertSkipsR2(result, "P-ORDER");
        assertSkipsR2(result, "P-ORDER-INLINE");
        // kept green: the data-only probes 9901 / 9902
        assertFires(result, "P-9901");
        assertFires(result, "P-9902");
        assertEquals(1, findings(result, "P-9901"), "AEYN = X on subject 002 only");
        assertEquals(1, findings(result, "P-9902"), "AEYN = N with a term on subject 003 only");
    }


    /**
     * SKIPPED on AE, no finding, R2's reason: the store that serves this kind is absent — named
     * since the E9 T2 review L1 ("no metadata store is configured"), no longer the generic "could
     * not be consulted" a configured store that cannot serve the run keeps.
     */
    private static void assertSkipsR2(StudyValidationResult result, String coreId)
    {
        DatasetExecutionSummary.RuleExecution e = onAe(result, coreId);
        assertEquals("SKIPPED", e.status(), () -> coreId + " must SKIP: " + e);
        assertEquals(0, findings(result, coreId), coreId + " must produce no finding");
        String reason = String.valueOf(e.notExecutedReason());
        assertTrue(reason.contains("no metadata store is configured")
                && !reason.contains("could not be consulted") && !reason.contains(NOT_SERVED),
                () -> coreId + ": R2's reason, got: " + reason);
    }

    // ------------------------------------------------------------------
    // CE-D2 — the TIG library-fallback bug
    // ------------------------------------------------------------------


    /**
     * Re-pinned by {@code PLAN-engine-tig-standard-runs} P2 (X-19b): a TIG SDTM-leg run is
     * SDTM-kind, a kind the store serves, so without a store it is the R2 degraded run every served
     * kind takes — still fail-closed, now with R2's cause (it was <em>"not served"</em> while
     * {@code tig} was {@code UNKNOWN}-kind, X1). The served run, answering from
     * {@code standards/tig/1-0/sdtm}, is {@code TigLegRunKindTest}'s.
     */
    @Test
    void tigSdtmLegWithoutAStore_libraryListsSkipAsR2_dataOnlyRulesStillFire() throws IOException
    {
        StudyValidationResult result = tigRun();

        assertSkipsR2(result, "P-9908");
        assertSkipsR2(result, "P-9907");
        assertSkipsR2(result, "P-ORDER");
        assertSkipsR2(result, "P-ORDER-INLINE");
        assertFires(result, "P-9901");
        assertFires(result, "P-9902");
    }

    // ------------------------------------------------------------------
    // CE-D1 — every UNKNOWN-kind run: the one non-degraded fallback is gone
    // ------------------------------------------------------------------


    @Test
    void sponsorStandardRun_libraryListsSkip_dataOnlyRulesStillFire() throws IOException
    {
        StudyValidationResult result = customRun();

        // probe 9906 (vi): the data-only check on a run declaring no CDISC standard
        assertFires(result, "P-9901");
        assertFires(result, "P-9902");
        assertSkipsNotServed(result, "P-9908", "custom 1-0");
        assertSkipsNotServed(result, "P-ORDER", "custom 1-0");
        assertSkipsNotServed(result, "P-ORDER-INLINE", "custom 1-0");
        assertBasisNamesTheStandard(result, "custom 1-0");
    }

    // ------------------------------------------------------------------
    // E-3 — the CT roots of a CDASH run (CE-D4)
    // ------------------------------------------------------------------


    @Test
    void cdashigIsItsOwnKind_andATigRunTakesItsLegsKind()
    {
        assertEquals("CDASH", StudyValidationService.StandardKind.fromName("cdashig").name());
        assertEquals("CDASH", StudyValidationService.StandardKind.fromName("CDASHIG").name());
        // the standard name tig alone is no kind (there is no TIG kind, TX-Q2 (a))…
        assertEquals("UNKNOWN", StudyValidationService.StandardKind.fromName("tig").name());
        assertEquals("UNKNOWN", StudyValidationService.StandardKind.fromName("custom").name());
        // …a tig run takes its leg's (PLAN-engine-tig-standard-runs X-10; X1 closed)
        RunStandard tig = RunStandard.of("tig/1-0/cdash");
        assertEquals("CDASH", StudyValidationService.StandardKind.of(tig, "cdash").name());
        assertEquals("SDTM", StudyValidationService.StandardKind.of(tig, "sdtm").name());
        assertEquals("SDTM", StudyValidationService.StandardKind.of(tig, "send").name());
        assertEquals("ADAM", StudyValidationService.StandardKind.of(tig, "adam").name());
        assertEquals("UNKNOWN", StudyValidationService.StandardKind.of(tig, null).name());
        assertEquals("UNKNOWN", StudyValidationService.StandardKind.of(tig, "other").name());
        // the leg is read only for a tig run
        assertEquals("CDASH", StudyValidationService.StandardKind
                .of(RunStandard.of("cdashig/2-3"), "adam").name());
    }


    @Test
    void cdashRun_consumesCdashctThenSdtmct_andNoTrialSummaryRoot()
    {
        StudyValidationService.CtRoots roots = StudyValidationService.ctRootsOf(
                StudyValidationService.StandardKind.fromName("cdashig"),
                RunStandard.of("cdashig/2-3"), null, List.of("standards/cdashig/2-3"));
        assertEquals(List.of("cdashct", "sdtmct"), roots.consumed());
        assertNull(roots.trialSummaryRoot(), "CDASH collects no Trial Summary: no TS root");
    }


    @Test
    void cdashRun_bindsOnlyTheDeclaredCt()
    {
        List<String> consumed = StudyValidationService
                .ctRootsOf(StudyValidationService.StandardKind.fromName("cdashig"),
                        RunStandard.of("cdashig/2-3"), null, List.of("standards/cdashig/2-3"))
                .consumed();
        // ⚑ A pin, not a red-first row: CtSelection adopts any declaration when nothing outranks
        // it, and a CDASH run has no Trial Summary root that could (so this held on the start HEAD
        // too); the roots decide what P2's store provider loads. What this pins is CE-D4's
        // bound-CT-only rule on the CDASH roots: a define declaring either root is the run's CT.
        CtSelection declared = CtSelection.resolve(List.of(),
                List.of(new CtStandardRef("cdashct-2024-03-29")), consumed, null);
        assertEquals(CtSelection.Source.DEFINE, declared.source());
        assertEquals(List.of("cdashct-2024-03-29"), declared.packageIds());
        CtSelection sdtmOnly = CtSelection.resolve(List.of(),
                List.of(new CtStandardRef("sdtmct-2024-09-27")), consumed, null);
        assertEquals(CtSelection.Source.DEFINE, sdtmOnly.source(),
                "sdtmct is a CDASH run's second root (420 of 455 CDASHIG 2.3 codelist refs)");
        // bound CT only: no declaration, no user selection, no TS root ⇒ no CT, never a pick
        assertEquals(CtSelection.Source.NONE,
                CtSelection.resolve(List.of(), List.of(), consumed, null).source());
    }
}
