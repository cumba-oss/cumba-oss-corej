package net.cumba.corej.core.run;

import static net.cumba.corej.core.run.ProxyFakes.fake;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
        IDataTable dm = MockTable.of().name("DM").col("STUDYID", "S1", "S1")
                .col("SUBJID", "001", "002").col("BRTHDAT", "01-JAN-1970", "02-FEB-1980").build();
        ILibraryMemberRef member = fake(ILibraryMemberRef.class, (m, a) -> switch (m.getName())
        {
        case "getName" -> "DM";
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
        case "getDataTable" -> dm;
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
        Path dir = Files.createDirectory(tempDir.resolve("rules-" + System.nanoTime()));
        String fileName = "rules-corej-cdashig-2-3.json";
        Files.writeString(dir.resolve(fileName), """
                { "rules": { "P-DM-ORDER": {
                  "Core": {"Id": "P-DM-ORDER"},
                  "Scope": {"Domains": {"Include": ["DM"]}},
                  "Bindings": [{"name": "$list", "expression": "get_column_order_from_library()"}],
                  "Check": {"expression": "not (\\"BRTHDD\\" in $list)"},
                  "Outcome": {"Message": "P-DM-ORDER fired"}
                } } }""");
        new RulePackageManifest("test",
                List.of(new RulePackageManifest.Entry(fileName, "COREJ", "CDASHIG", "2.3", 1,
                        List.of(new StandardRef("cdashig/2-3", StandardRef.Role.PRIMARY)))))
                                .writeTo(dir);
        return new StudyValidationService("0.0.0-test").validate(StudyValidationParams.builder()
                .manager(manager(aFile)).dataLibrary(tempDir.toString()).rulesDir(dir.toString())
                .rulesPackages(List.of("corej-cdashig-2-3")).metadataStore(store().toString())
                .datasetCdashScenarios(aScenarios).build());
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
        assertEquals(1, probeViolations(run(Map.of())),
                "premise: undeclared, inference places DM in the single-field scenario");
        for (String key : List.of("DM", "dm.csv"))
        {
            assertEquals(0, probeViolations(run(Map.of(key, "DM:" + THREE))), key);
        }
    }
}
