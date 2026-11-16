package net.cumba.corej.core.run;

import static net.cumba.corej.core.run.ProxyFakes.fake;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-corej-engine-cdash-scenarios} DS-D5 on the spellings and places a declaration meets:
 * the check judges exactly the declarations the loader applies — by member name, the declaration's
 * extension stripped (RV-PF MED-1) — on every data set it applies them to, references included
 * (RV-PF LOW-1). Red before PF-cumba-corej round 2: {@code dm.csv=DM:…} on member DM was never
 * checked (c54de086); then the file-name keying judged a workbook's {@code SUPPDM} sheet under
 * {@code dm.xlsx=DM:…} and aborted a valid run; a reference data set was never checked at all.
 */
class DeclaredScenarioExtensionKeyTest
{

    private static final String SINGLE = "Birth date collection using a single date field";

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


    private static IDataTable dm()
    {
        return MockTable.of().name("DM").col("STUDYID", "S1", "S1").col("SUBJID", "001", "002")
                .col("BRTHDAT", "01-JAN-1970", "02-FEB-1980").build();
    }


    /** A SUPP data set: no DOMAIN column, so its CDISC domain is its own name. */
    private static IDataTable suppdm()
    {
        return MockTable.of().name("SUPPDM").col("STUDYID", "S1").col("RDOMAIN", "DM")
                .col("USUBJID", "S1-001").col("QNAM", "X").col("QVAL", "Y").build();
    }


    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("STUDYID", "S1").col("DOMAIN", "AE")
                .col("USUBJID", "S1-001").col("AETERM", "HEADACHE").build();
    }


    /** A library of the given members (name → URI, table), in order. */
    private static IDataTableManager manager(Map<String, Map.Entry<String, IDataTable>> aMembers)
    {
        Map<ILibraryMemberRef, IDataTableRef> refs = new LinkedHashMap<>();
        Map<IDataTableRef, IDataTable> tables = new LinkedHashMap<>();
        aMembers.forEach((name, uriAndTable) ->
        {
            ILibraryMemberRef member = fake(ILibraryMemberRef.class, (m, a) -> switch (m.getName())
            {
            case "getName" -> name;
            case "getUri" -> uriAndTable.getKey();
            default -> ProxyFakes.emptyAnswer(m.getReturnType());
            });
            IDataTableRef ref = fake(IDataTableRef.class,
                    (m, a) -> ProxyFakes.emptyAnswer(m.getReturnType()));
            refs.put(member, ref);
            tables.put(ref, uriAndTable.getValue());
        });
        IDataTableLibraryRef lib = fake(IDataTableLibraryRef.class,
                (m, a) -> "getUri".equals(m.getName()) ? "file:///study"
                        : ProxyFakes.emptyAnswer(m.getReturnType()));
        return fake(IDataTableManager.class, (m, a) -> switch (m.getName())
        {
        case "getLibraryRef" -> lib;
        case "getLibraryMembers" -> refs.keySet().stream();
        case "getDataTableRef" -> refs.get(a[0]);
        case "getDataTable" -> tables.get(a[0]);
        case "getMetadataLibrary" -> TestMetadataFixtures.lib("study").build();
        default -> ProxyFakes.emptyAnswer(m.getReturnType());
        });
    }


    private StudyValidationResult run(IDataTableManager aManager, Map<String, String> aScenarios,
            @Nullable Set<String> aFilter)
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
        StudyValidationParams.Builder params = StudyValidationParams.builder().manager(aManager)
                .dataLibrary(tempDir.toString()).rulesDir(dir.toString())
                .rulesPackages(List.of("corej-cdashig-2-3")).metadataStore(store().toString())
                .datasetCdashScenarios(aScenarios);
        if (aFilter != null)
        {
            params.datasetFilter(aFilter);
        }
        return new StudyValidationService("0.0.0-test").validate(params.build());
    }


    /** DM read from {@code dm.csv}, declared as {@code dm.csv=DM:…} — applied, so checked. */
    @Test
    void aDeclarationOfTheMembersOwnFileIsChecked() throws IOException
    {
        IDataTableManager csv = manager(Map.of("DM", Map.entry("file:///study/dm.csv", dm())));
        StudyValidationException e = assertThrows(StudyValidationException.class,
                () -> run(csv, Map.of("dm.csv", "DM:Birth date collection by guesswork"), null));
        assertTrue(e.getMessage().contains("CDASHIG 2-3 has no DM scenario"), e.getMessage());
    }


    /**
     * A workbook {@code dm.xlsx} with the sheets DM and SUPPDM, declared {@code dm.xlsx=DM:…}
     * (valid): the declaration places the sheet DM only, so the SUPPDM sheet — of the same file —
     * is not judged against it, and the run proceeds.
     */
    @Test
    void aWorkbookDeclarationJudgesOnlyTheSheetItPlaces() throws IOException
    {
        Map<String, Map.Entry<String, IDataTable>> members = new LinkedHashMap<>();
        members.put("DM", Map.entry("file:///study/dm.xlsx#DM", dm()));
        members.put("SUPPDM", Map.entry("file:///study/dm.xlsx#SUPPDM", suppdm()));
        StudyValidationResult result = run(manager(members), Map.of("dm.xlsx", "DM:" + SINGLE),
                null);
        assertEquals(1, result.executionSummaries().stream()
                .flatMap(s -> s.ruleExecutions().stream())
                .filter(r -> "P-DM-ORDER".equals(r.coreId()) && "EXECUTED".equals(r.status()))
                .count(), () -> String.valueOf(result.executionSummaries()));
    }


    /**
     * A declaration applied to a REFERENCE data set (DM, outside the {@code --dataset AE} filter,
     * loaded only for cross-dataset reads) is checked like a target's: an invalid one aborts.
     */
    @Test
    void aReferenceDataSetsDeclarationIsChecked() throws IOException
    {
        Map<String, Map.Entry<String, IDataTable>> members = new LinkedHashMap<>();
        members.put("AE", Map.entry("file:///study/ae.csv", ae()));
        members.put("DM", Map.entry("file:///study/dm.csv", dm()));
        StudyValidationException e = assertThrows(StudyValidationException.class,
                () -> run(manager(members), Map.of("dm", "DM:Birth date collection by guesswork"),
                        Set.of("AE")));
        assertTrue(e.getMessage().contains("--cdash-scenario DM=DM:Birth date collection by"
                + " guesswork: CDASHIG 2-3 has no DM scenario"), e.getMessage());
    }
}
