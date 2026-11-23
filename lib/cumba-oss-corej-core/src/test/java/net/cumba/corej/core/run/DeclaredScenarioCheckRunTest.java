package net.cumba.corej.core.run;

import static net.cumba.corej.core.run.ProxyFakes.fake;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.stream.Stream;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredDomain;
import net.cumba.cdisc.metadata.store.StoredField;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredScenario;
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
 * {@code PLAN-corej-engine-cdash-scenarios} DS-D5 — every declared CDASHIG scenario that is APPLIED
 * is checked against the bound IG before the run, and only those: the loader places a data set by
 * its member name against the declaration's extension-stripped key, and the check keys the same way
 * (RV-PF MED-1). The member {@code DM} here is read from the file {@code demog.csv}, so the member
 * and the file spellings differ: {@code DM} and {@code dm.csv} are applied and checked,
 * {@code demog} names no member — the loader's warning, neither applied nor checked. A valid
 * declaration is applied (it decides the data set's field reads where inference would pick another
 * scenario); an invalid one aborts with the IG's scenarios named.
 *
 * <p>
 * {@code PLAN-bugfix-declared-scenarios-define-domain} (P68): the check judges the domain the run
 * validates the data set under — {@code cdiscDomainOf(table, resolver)} over the run's Define-XML,
 * as the validator places it — so a member without a {@code DOMAIN} value takes the Define's
 * {@code ItemGroupDef/@Domain} over its alias and its name, and its {@code DOMAIN} cell over both.
 * </p>
 */
class DeclaredScenarioCheckRunTest
{

    private static final String SINGLE = "Birth date collection using a single date field";

    private static final String THREE = "Birth date collection using three date fields";

    /** A scenario no IG here has. */
    private static final String BOGUS = "Birth date collection by guesswork";

    @TempDir
    Path tempDir;

    private static StoredField field(String aName, String aOrdinal)
    {
        return StoredField.builder().name(aName).label(aName).ordinal(aOrdinal).core("HR")
                .simpleDatatype("Char").build();
    }


    /**
     * A CDASHIG 2.3 whose DM has no domain-level field table and two scenarios: a single birth date
     * field ({@code BRTHDAT}, what the fixture's data carries, so inference places it there) or
     * three ({@code BRTHDD} / {@code BRTHMO} / {@code BRTHYY}).
     */
    private Path store() throws IOException
    {
        StoredDomain dm = new StoredDomain("DM", "Demographics", "1", null, List.of());
        StoredScenario single = new StoredScenario(SINGLE, "Demographics", "DM", "1",
                List.of(field("STUDYID", "1"), field("BRTHDAT", "2")));
        StoredScenario three = new StoredScenario(THREE, "Demographics", "DM", "2",
                List.of(field("STUDYID", "1"), field("BRTHDD", "2"), field("BRTHMO", "3"),
                        field("BRTHYY", "4")));
        StoredProduct ig = StoredProduct.builder().key("standards/cdashig/2-3").name("CDASHIG v2.3")
                .version("2-3").modelHref("/mdr/cdash/1-3")
                .classes(List
                        .of(new StoredClass("Special-Purpose", "Special-Purpose", "1", List.of(),
                                List.of(), null, List.of(dm), List.of(single, three), List.of())))
                .build();
        Path file = tempDir.resolve("store.zip");
        new MetadataStoreWriter().addProduct(ig).publishedCtPackages(List.of())
                .productCatalogue(List.of("standards/cdashig/2-3")).write(file);
        return file;
    }


    /** One member, {@code DM}, read from the file {@code aFile} (by default {@code demog.csv}). */
    private static IDataTableManager manager(String aFile)
    {
        return manager("DM", aFile, dm("DM"));
    }


    /** The member {@code aName} (no {@code DOMAIN} column) with the fixture's DM rows. */
    private static IDataTable dm(String aName)
    {
        return MockTable.of().name(aName).col("STUDYID", "S1", "S1").col("SUBJID", "001", "002")
                .col("BRTHDAT", "01-JAN-1970", "02-FEB-1980").build();
    }


    /** One member {@code aMember}, the table {@code aTable}, read from the file {@code aFile}. */
    private static IDataTableManager manager(String aMember, String aFile, IDataTable aTable)
    {
        ILibraryMemberRef member = fake(ILibraryMemberRef.class, (m, a) -> switch (m.getName())
        {
        case "getName" -> aMember;
        case "getUri" -> "file:///study/" + aFile;
        default -> ProxyFakes.emptyAnswer(m.getReturnType());
        });
        IDataTableRef ref = fake(IDataTableRef.class,
                (m, a) -> ProxyFakes.emptyAnswer(m.getReturnType()));
        IDataTableLibraryRef lib = fake(IDataTableLibraryRef.class,
                (m, a) -> "getUri".equals(m.getName()) ? "file:///study"
                        : ProxyFakes.emptyAnswer(m.getReturnType()));
        return fake(IDataTableManager.class, (m, a) -> switch (m.getName())
        {
        case "getLibraryRef" -> lib;
        case "getLibraryMembers" -> Stream.of(member);
        case "getDataTableRef" -> ref;
        case "getDataTable" -> aTable;
        case "getMetadataLibrary" -> TestMetadataFixtures.lib("study").build();
        default -> ProxyFakes.emptyAnswer(m.getReturnType());
        });
    }


    private StudyValidationResult run(Map<String, String> aScenarios) throws IOException
    {
        return run("demog.csv", aScenarios);
    }


    private StudyValidationResult run(String aFile, Map<String, String> aScenarios)
        throws IOException
    {
        return run(manager(aFile), aScenarios, null, Map.of());
    }


    private StudyValidationResult run(IDataTableManager aManager, Map<String, String> aScenarios,
            @Nullable Path aDefine, Map<String, String> aAliases)
        throws IOException
    {
        Path dir = Files.createDirectory(tempDir.resolve("rules-" + System.nanoTime()));
        String fileName = "rules-corej-cdashig-2-3.json";
        Files.writeString(dir.resolve(fileName), """
                { "rules": { "P-DM-ORDER": {
                  "Core": {"Id": "P-DM-ORDER"},
                  "Scope": {"Domains": {"Include": ["DM"]}},
                  "Bindings": [{"name": "$list", "expression": "get_column_order_from_library()"}],
                  "Check": {"expression": "not (\\"BRTHDD\\" in $list)"},
                  "Outcome": {"Message": "P-DM-ORDER fired"}
                }, "P-DM-THREE": {
                  "Core": {"Id": "P-DM-THREE"},
                  "Scope": {"Domains": {"Include": ["DM"]},
                            "Scenarios": [{"Domain": "DM", "Scenario": "%s"}]},
                  "Check": {"expression": "empty(STUDYID)"},
                  "Outcome": {"Message": "P-DM-THREE fired"}
                } } }""".formatted(THREE));
        new RulePackageManifest("test",
                List.of(new RulePackageManifest.Entry(fileName, "COREJ", "CDASHIG", "2.3", 1,
                        List.of(new StandardRef("cdashig/2-3", StandardRef.Role.PRIMARY)))))
                                .writeTo(dir);
        return new StudyValidationService("0.0.0-test").validate(StudyValidationParams.builder()
                .manager(aManager).dataLibrary(tempDir.toString()).rulesDir(dir.toString())
                .rulesPackages(List.of("corej-cdashig-2-3")).metadataStore(store().toString())
                .defineXmlPath(aDefine != null ? aDefine.toString() : null)
                .datasetDomainAliases(aAliases).datasetCdashScenarios(aScenarios).build());
    }


    /**
     * A Define-XML 2.1 declaring the one data set {@code aName} with {@code Domain="aDomain"}. It
     * declares no CT package ({@code def:Standards} absent): the test store publishes none, and a
     * declared package the store lacks would abort the run before the scenario check (D3).
     */
    private Path define(String aName, String aDomain) throws IOException
    {
        return Files.writeString(tempDir.resolve("define-" + System.nanoTime() + ".xml"),
                """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3" xmlns:def="http://www.cdisc.org/ns/def/v2.1"
                             ODMVersion="1.3.2" FileType="Snapshot" FileOID="DEF.P68"
                             CreationDateTime="2026-01-01T00:00:00">
                          <Study OID="S1">
                            <MetaDataVersion OID="MDV.1" Name="P68" def:DefineVersion="2.1.0">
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


    private void assertAborts(String aKey) throws IOException
    {
        StudyValidationException e = assertThrows(StudyValidationException.class,
                () -> run(Map.of(aKey, "DM:" + BOGUS)), aKey);
        assertTrue(e.getMessage()
                .contains("--cdash-scenario DM=DM:" + BOGUS + ": CDASHIG 2-3 has"
                        + " no DM scenario \"" + BOGUS + "\" (its scenarios: [" + SINGLE + ", "
                        + THREE + "]"),
                e.getMessage());
    }


    /**
     * The probe rule's finding count: 1 when the placement's fields lack BRTHDD (a dataset-level
     * check).
     */
    private static int probeViolations(StudyValidationResult aResult)
    {
        List<DatasetExecutionSummary.RuleExecution> runs = aResult.executionSummaries().stream()
                .flatMap(s -> s.ruleExecutions().stream())
                .filter(e -> "P-DM-ORDER".equals(e.coreId())).toList();
        assertEquals(1, runs.size(), runs::toString);
        assertEquals("EXECUTED", runs.get(0).status(), () -> runs.get(0).toString());
        return runs.get(0).violations();
    }


    /**
     * Whether the scenario probe rule ({@code Scope.Scenarios} = DM's three-field scenario) ran:
     * the product's placement put the data set in that scenario under {@code DM}
     * ({@code DatasetRuleResolver}'s {@code declaredBase}, the Define-declared domain).
     */
    private static boolean placedInThree(StudyValidationResult aResult)
    {
        List<DatasetExecutionSummary.RuleExecution> runs = aResult.executionSummaries().stream()
                .flatMap(s -> s.ruleExecutions().stream())
                .filter(e -> "P-DM-THREE".equals(e.coreId())).toList();
        assertTrue(runs.size() <= 1, runs::toString);
        boolean executed = !runs.isEmpty() && "EXECUTED".equals(runs.get(0).status());
        if (executed)
        {
            assertEquals(0, runs.get(0).violations(), () -> runs.get(0).toString());
        }
        return executed;
    }


    /** A declaration by the member name is checked: an invalid one aborts. */
    @Test
    void aDeclarationByMemberNameIsChecked() throws IOException
    {
        assertAborts("DM");
    }


    /** The member name with an extension strips to it, so it is applied and checked. */
    @Test
    void aDeclarationByMemberNameWithAnExtensionIsChecked() throws IOException
    {
        assertAborts("dm.csv");
    }


    /**
     * A key naming no member — the file stem {@code demog} of member {@code DM} — is neither
     * applied nor checked: the loader warns that it matched no member, and the run proceeds with
     * the data set placed by inference.
     */
    @Test
    void aDeclarationNamingNoMemberIsWarnedNeitherAppliedNorChecked() throws IOException
    {
        try (LoggerCapture log = LoggerCapture.attach(StudyValidationService.class.getName()))
        {
            StudyValidationResult result = run(Map.of("demog", "DM:" + BOGUS));
            assertEquals(1, probeViolations(result), "placed by inference: the single field");
            assertEquals(1, log.records().stream()
                    .filter(r -> r.getLevel() == Level.WARNING && r.getMessage() != null
                            && r.getMessage().contains("did not match any library member"))
                    .count(), () -> String.valueOf(log.messages()));
        }
    }


    /**
     * A valid declaration is APPLIED, by either spelling of the member: it places the data set in
     * the declared scenario although inference picks the other one (the data carries BRTHDAT).
     */
    @Test
    void aValidDeclarationIsApplied() throws IOException
    {
        StudyValidationResult undeclared = run(Map.of());
        assertEquals(1, probeViolations(undeclared),
                "premise: undeclared, inference places DM in the single-field scenario");
        assertFalse(placedInThree(undeclared), "the scenario probe agrees");
        for (String key : List.of("DM", "dm.csv"))
        {
            StudyValidationResult declared = run(Map.of(key, "DM:" + THREE));
            assertEquals(0, probeViolations(declared), key);
            assertTrue(placedInThree(declared), key);
        }
    }

    // ------------------------------------------------------------------
    // P68 (PLAN-bugfix-declared-scenarios-define-domain): the check reads the domain the run
    // places the member under — the Define-declared one for a member without a DOMAIN value
    // ------------------------------------------------------------------

    // The DEMOG cases observe the placement through the scenario-scoped probe (placedInThree);
    // since
    // P70 (PLAN-bugfix-define-declared-domain-reads) the column-order probe reads the
    // Define-declared
    // domain too (DDR-T1, DDR-T5 below).


    /** The data set {@code DEMOG}, file {@code demog.csv}, no {@code DOMAIN} column. */
    private static IDataTableManager demog()
    {
        return manager("DEMOG", "demog.csv", dm("DEMOG"));
    }


    private void assertAbortsWith(IDataTableManager aManager, Map<String, String> aScenarios,
            @Nullable Path aDefine, Map<String, String> aAliases, String aExpected)
    {
        StudyValidationException e = assertThrows(StudyValidationException.class,
                () -> run(aManager, aScenarios, aDefine, aAliases));
        assertTrue(e.getMessage().contains(aExpected), e.getMessage());
    }


    /**
     * DSD-T1: a {@code DOMAIN}-less member the Define declares {@code DM} carries a declaration for
     * {@code DM} — the domain the run validates it under — and the declared scenario is applied
     * there (red before P68: "the data set's domain is DEMOG, not DM").
     */
    @Test
    void aDefineDeclaredDomainCarriesTheDeclaredScenario() throws IOException
    {
        Path define = define("DEMOG", "DM");
        assertFalse(placedInThree(run(demog(), Map.of(), define, Map.of())),
                "premise: undeclared, inference places DEMOG in the single-field scenario");
        assertTrue(placedInThree(run(demog(), Map.of("DEMOG", "DM:" + THREE), define, Map.of())),
                "the declaration is applied under the Define's DM");
    }


    /**
     * DSD-T2: a declaration naming the member's own name while the Define declares another domain
     * aborts with the Define's domain (red before P68: the roster's "has no DEMOG scenario").
     */
    @Test
    void aDeclarationNamingTheMemberNotItsDefineDomainAborts() throws IOException
    {
        assertAbortsWith(demog(), Map.of("DEMOG", "DEMOG:" + THREE), define("DEMOG", "DM"),
                Map.of(), "--cdash-scenario DEMOG=DEMOG:" + THREE
                        + ": the data set's domain is DM, not DEMOG.");
    }


    /** DSD-T3 control: without a Define the member is what its name says — today's abort. */
    @Test
    void withoutADefineTheMemberNameIsTheDomain()
    {
        assertAbortsWith(demog(), Map.of("DEMOG", "DM:" + THREE), null, Map.of(),
                "--cdash-scenario DEMOG=DM:" + THREE + ": the data set's domain is DEMOG, not DM.");
    }


    /** DSD-T3 control (DSD-D3): the row-0 {@code DOMAIN} cell wins over the Define. */
    @Test
    void theDomainCellWinsOverTheDefine() throws IOException
    {
        IDataTable demogDm = MockTable.of().name("DEMOG").col("STUDYID", "S1", "S1")
                .col("DOMAIN", "DM", "DM").col("SUBJID", "001", "002")
                .col("BRTHDAT", "01-JAN-1970", "02-FEB-1980").build();
        StudyValidationResult result = run(manager("DEMOG", "demog.csv", demogDm),
                Map.of("DEMOG", "DM:" + THREE), define("DEMOG", "VS"), Map.of());
        assertEquals(0, probeViolations(result));
        assertTrue(placedInThree(result));
    }


    /**
     * DSD-T3, the reverse direction (RV-P6768 LOW-2): a member {@code DM} without a {@code DOMAIN}
     * column that the Define declares {@code DS} is validated under {@code DS}, so a declaration
     * for {@code DM} would place nothing — it aborts up front (red before P68: the run proceeded).
     */
    @Test
    void aDeclarationContradictingTheDefineAborts() throws IOException
    {
        assertAbortsWith(manager("DM", "dm.csv", dm("DM")), Map.of("DM", "DM:" + THREE),
                define("DM", "DS"), Map.of(),
                "--cdash-scenario DM=DM:" + THREE + ": the data set's domain is DS, not DM.");
    }


    /**
     * DSD-T4: the Define's domain wins over the run's alias, as the validator reads it (red before
     * P68: "the data set's domain is LB, not DM").
     */
    @Test
    void theDefineWinsOverTheAlias() throws IOException
    {
        assertTrue(placedInThree(run(demog(), Map.of("DEMOG", "DM:" + THREE), define("DEMOG", "DM"),
                Map.of("DEMOG", "LB"))));
    }

    // ------------------------------------------------------------------
    // P70 (PLAN-bugfix-define-declared-domain-reads): the library reads of a member without a
    // DOMAIN value read the Define-declared domain, as the run's scope and placement do
    // ------------------------------------------------------------------


    /**
     * DDR-T1: {@code get_column_order_from_library()} on {@code DEMOG} the Define declares
     * {@code DM} reads DM's fields — the inferred single-field scenario undeclared (BRTHDD absent:
     * one violation), the declared three-field scenario declared (none). Red before P70: SKIPPED,
     * "CDASHIG 2-3 defines no domain DEMOG".
     */
    @Test
    void theLibraryReadsOfADefineDeclaredMemberReadItsDefineDomain() throws IOException
    {
        Path define = define("DEMOG", "DM");
        assertEquals(1, probeViolations(run(demog(), Map.of(), define, Map.of())),
                "undeclared: inference places DEMOG in DM's single-field scenario");
        assertEquals(0,
                probeViolations(run(demog(), Map.of("DEMOG", "DM:" + THREE), define, Map.of())),
                "declared: DM's three-field scenario");
    }


    /**
     * DDR-T5: the Define's domain wins over the alias in the library reads too, and the declared
     * scenario survives the re-declaration. Red before P70: the read took the alias {@code LB},
     * which this CDASHIG does not define (SKIPPED).
     */
    @Test
    void theLibraryReadsTakeTheDefineOverTheAlias() throws IOException
    {
        Path define = define("DEMOG", "DM");
        assertEquals(1, probeViolations(run(demog(), Map.of(), define, Map.of("DEMOG", "LB"))));
        assertEquals(0, probeViolations(
                run(demog(), Map.of("DEMOG", "DM:" + THREE), define, Map.of("DEMOG", "LB"))));
    }


    /** DDR-T4 control: without a Define the library read of {@code DEMOG} still SKIPs. */
    @Test
    void withoutADefineTheLibraryReadOfDemogSkips() throws IOException
    {
        List<DatasetExecutionSummary.RuleExecution> runs = run(demog(), Map.of(), null, Map.of())
                .executionSummaries().stream().flatMap(s -> s.ruleExecutions().stream())
                .filter(e -> "P-DM-ORDER".equals(e.coreId())).toList();
        assertEquals(1, runs.size(), runs::toString);
        assertEquals("SKIPPED", runs.get(0).status(), () -> runs.get(0).toString());
    }

}
