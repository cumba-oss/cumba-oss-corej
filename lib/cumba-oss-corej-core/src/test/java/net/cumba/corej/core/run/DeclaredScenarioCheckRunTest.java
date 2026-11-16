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
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-corej-engine-cdash-scenarios} DS-D5 — every declared CDASHIG scenario is checked
 * against the bound IG before the run, whichever spelling of the data set the declaration uses: its
 * member name ({@code DM}), its file name without the extension ({@code demog}) or with it
 * ({@code demog.csv}, as the CLI's {@code --cdash-scenario} takes it). The member {@code DM} here
 * is read from the file {@code demog.csv}, so the member and the file spellings differ. A valid
 * declaration runs; an invalid one aborts with the IG's scenarios named.
 */
class DeclaredScenarioCheckRunTest
{

    private static final String SINGLE = "Birth date collection using a single date field";

    private static final String THREE = "Birth date collection using three date fields";

    @TempDir
    Path tempDir;

    private static StoredField field(String aName, String aOrdinal)
    {
        return StoredField.builder().name(aName).label(aName).ordinal(aOrdinal).core("HR")
                .simpleDatatype("Char").build();
    }


    /** A CDASHIG 2.3 whose DM has no domain-level field table and one scenario. */
    private Path store() throws IOException
    {
        StoredDomain dm = new StoredDomain("DM", "Demographics", "1", null, List.of());
        StoredScenario single = new StoredScenario(SINGLE, "Demographics", "DM", "1",
                List.of(field("STUDYID", "1"), field("BRTHDAT", "2")));
        StoredProduct ig = StoredProduct.builder().key("standards/cdashig/2-3").name("CDASHIG v2.3")
                .version("2-3").modelHref("/mdr/cdash/1-3")
                .classes(List.of(new StoredClass("Special-Purpose", "Special-Purpose", "1",
                        List.of(), List.of(), null, List.of(dm), List.of(single), List.of())))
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
                  "Check": {"expression": "count($list) > 0"},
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
                () -> run(Map.of(aKey, "DM:" + THREE)), aKey);
        assertTrue(e.getMessage().contains("CDASHIG 2-3 has no DM scenario \"" + THREE
                + "\" (its scenarios: [" + SINGLE + "]"), e.getMessage());
    }


    /** A declaration by the file name without its extension is checked: an invalid one aborts. */
    @Test
    void aDeclarationByFileNameIsChecked() throws IOException
    {
        assertAborts("demog");
    }


    /** A declaration by the member name is checked: an invalid one aborts. */
    @Test
    void aDeclarationByMemberNameIsChecked() throws IOException
    {
        assertAborts("DM");
    }


    /** A valid declaration, by any spelling, runs: the data set's field reads answer. */
    @Test
    void aValidDeclarationRuns() throws IOException
    {
        for (String key : List.of("DM", "demog", "demog.csv"))
        {
            StudyValidationResult result = run(Map.of(key, "DM:" + SINGLE));
            List<DatasetExecutionSummary.RuleExecution> runs = result.executionSummaries().stream()
                    .flatMap(s -> s.ruleExecutions().stream())
                    .filter(e -> "P-DM-ORDER".equals(e.coreId())).toList();
            assertEquals(1, runs.size(), () -> key + ": " + runs);
            assertEquals("EXECUTED", runs.get(0).status(), () -> key + ": " + runs.get(0));
        }
    }
}
