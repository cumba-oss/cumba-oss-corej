package net.cumba.corej.core.run;

import static net.cumba.corej.core.run.ProxyFakes.fake;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.cumba.corej.core.RuleContentHash;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.manager.IDataTableLibraryRef;
import net.cumba.datatable.manager.IDataTableManager;
import net.cumba.datatable.manager.IDataTableRef;
import net.cumba.datatable.manager.ILibraryMemberRef;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-feature-rule-view-source-docs.md} RSD-C17 end to end through
 * {@link StudyValidationService#validate}, on a synthetic two-package corpus over a DM study:
 * <ul>
 * <li>{@code Rules_Corpus_Commit} and {@code Rules_Corpus_Version} are in the v2
 * {@code Conformance_Details} iff the manifest carries {@code corpus} ({@code Rules_Corpus_Dirty}
 * only when it says so); the frozen v1 projection never carries them;</li>
 * <li>every {@code Rules_Report} row's {@code rule_hash} is {@link RuleContentHash} of the package
 * entry the rule was loaded from — computed here independently from the package file — stable
 * across two runs, the {@code -A} sibling its own; v1 carries none.</li>
 * </ul>
 */
class RuleProvenanceRunTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String MAIN = "rules-corej-custom-1-0.json";

    private static final String OTHER = "rules-corej-other-1-0.json";

    private static final RulePackageManifest.Corpus CORPUS = new RulePackageManifest.Corpus(
            "0123456789abcdef0123456789abcdef01234567", "0.1.0-SNAPSHOT", "2026-12-03T06:11:01Z",
            false);

    @TempDir
    Path tempDir;

    private static String rule(String aId, String aCheck)
    {
        return """
                "%s": {"Core": {"Id": "%s", "Version": "2"}, "Scope": {"Domains": {"Include": ["DM"]}},
                  "Check": {"expression": "%s"}, "Outcome": {"Message": "%s fired"}}"""
                .formatted(aId, aId, aCheck, aId);
    }


    private Path corpus(RulePackageManifest.@Nullable Corpus aCorpus) throws IOException
    {
        Path dir = Files.createDirectory(tempDir.resolve("rules-" + System.nanoTime()));
        Files.writeString(dir.resolve(MAIN),
                "{\"rules\": {" + rule("COREJ-X-0001", "not empty(USUBJID)") + ",\n"
                        + rule("COREJ-X-0001-A", "empty(USUBJID)") + "}}");
        Files.writeString(dir.resolve(OTHER),
                "{\"rules\": {" + rule("COREJ-Y-0001", "not empty(USUBJID)") + "}}");
        List<RulePackageManifest.Entry> entries = List.of(
                new RulePackageManifest.Entry(MAIN, "COREJ", "custom", "1-0", 2, List.of()),
                new RulePackageManifest.Entry(OTHER, "COREJ", "other", "1-0", 1, List.of()));
        new RulePackageManifest("test", entries, Map.of(), aCorpus).writeTo(dir);
        return dir;
    }


    private StudyValidationResult run(Path aRules) throws IOException
    {
        StudyValidationParams params = StudyValidationParams.builder().manager(Study.manager())
                .dataLibrary(tempDir.toString()).rulesDir(aRules.toString())
                .rulesPackages(List.of("corej-custom-1-0", "corej-other-1-0"))
                .metadataProducts(List.of("standards/custom/1-0")).build();
        return new StudyValidationService("0.0.0-test").validate(params);
    }


    @SuppressWarnings("unchecked")
    private static Map<String, Object> details(Map<String, Object> aDocument)
    {
        return (Map<String, Object>) aDocument.get("Conformance_Details");
    }


    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rulesReport(Map<String, Object> aDocument)
    {
        return (List<Map<String, Object>>) aDocument.get("Rules_Report");
    }


    @Test
    void theV2ReportRecordsTheCorpusIffTheManifestDoes() throws IOException
    {
        Map<String, Object> with = run(corpus(CORPUS)).sections().toCombinedExportDocument();
        assertEquals(CORPUS.commit(), details(with).get("Rules_Corpus_Commit"));
        assertEquals(CORPUS.version(), details(with).get("Rules_Corpus_Version"));
        assertFalse(details(with).containsKey("Rules_Corpus_Dirty"), "only when dirty");

        Map<String, Object> dirty = run(corpus(new RulePackageManifest.Corpus(CORPUS.commit(),
                CORPUS.version(), CORPUS.commitTime(), true))).sections()
                        .toCombinedExportDocument();
        assertEquals(true, details(dirty).get("Rules_Corpus_Dirty"));

        Map<String, Object> without = run(corpus(null)).sections().toCombinedExportDocument();
        assertFalse(details(without).keySet().stream().anyMatch(k -> k.startsWith("Rules_Corpus")),
                "a manifest without provenance: no key - " + details(without).keySet());
    }


    @Test
    void theFrozenV1ReportCarriesNeitherTheCorpusNorTheHash() throws IOException
    {
        Map<String, Object> v1 = run(corpus(CORPUS)).sections().toExportDocument();
        assertFalse(details(v1).keySet().stream().anyMatch(k -> k.startsWith("Rules_Corpus")),
                String.valueOf(details(v1).keySet()));
        assertTrue(rulesReport(v1).stream().noneMatch(r -> r.containsKey("rule_hash")),
                String.valueOf(rulesReport(v1)));
    }


    @Test
    void everyRuleRecordsTheHashOfTheEntryItWasLoadedFrom() throws IOException
    {
        Path rules = corpus(CORPUS);
        Map<String, String> expected = new LinkedHashMap<>();
        for (String file : List.of(MAIN, OTHER))
        {
            JsonNode pkg = MAPPER.readTree(rules.resolve(file).toFile());
            pkg.get("rules").properties()
                    .forEach(e -> expected.put(e.getKey(), RuleContentHash.of(e.getValue())));
        }
        assertEquals(3, expected.size());

        StudyValidationResult first = run(rules);
        Map<String, Object> hashes = new LinkedHashMap<>();
        for (Map<String, Object> row : rulesReport(first.sections().toCombinedExportDocument()))
        {
            hashes.put(String.valueOf(row.get("core_id")), row.get("rule_hash"));
        }
        assertEquals(expected, hashes);
        assertEquals(expected, first.ruleHashes());
        assertTrue(!hashes.get("COREJ-X-0001").equals(hashes.get("COREJ-X-0001-A")),
                "the -A sibling records its own entry");

        assertEquals(first.ruleHashes(), run(rules).ruleHashes(), "stable across two loads");
    }

    /** A manager serving a two-subject DM. */
    private static final class Study
    {

        private final Map<Object, String> tableOfRef = new LinkedHashMap<>();

        static IDataTableManager manager()
        {
            Study s = new Study();
            return fake(IDataTableManager.class, s::answer);
        }


        private @Nullable Object answer(Method aMethod, Object[] aArgs)
        {
            return switch (aMethod.getName())
            {
            case "getLibraryRef" -> aArgs[0] instanceof URI uri ? library(uri) : null;
            case "getLibraryMembers" -> Stream.of("DM").map(Study::member);
            case "getDataTableRef" -> tableRef((ILibraryMemberRef) aArgs[0]);
            case "getDataTable" -> table();
            case "getMetadataLibrary" -> meta();
            default -> null;
            };
        }


        private static IDataTableLibraryRef library(URI aUri)
        {
            return fake(IDataTableLibraryRef.class, (m, a) -> switch (m.getName())
            {
            case "getUri" -> aUri.toString();
            default -> null;
            });
        }


        private static ILibraryMemberRef member(String aName)
        {
            String uri = "file:///study/" + aName.toLowerCase(java.util.Locale.ROOT) + ".csv";
            return fake(ILibraryMemberRef.class, (m, a) -> switch (m.getName())
            {
            case "getName" -> aName;
            case "getUri" -> uri;
            default -> null;
            });
        }


        private IDataTableRef tableRef(ILibraryMemberRef aMember)
        {
            IDataTableRef ref = fake(IDataTableRef.class, (m, a) -> null);
            tableOfRef.put(ref, aMember.getName());
            return ref;
        }


        private static IDataTable table()
        {
            return MockTable.of().name("DM").col("DOMAIN", "DM", "DM").col("USUBJID", "S1", "S2")
                    .build();
        }


        private static IMetadataLibrary meta()
        {
            return TestMetadataFixtures.lib("study").meta(MetadataKeys.STANDARD_NAME, "custom")
                    .meta(MetadataKeys.STANDARD_VERSION, "1-0")
                    .table(TestMetadataFixtures.table("DM").label("Demographics")
                            .className("Special-Purpose").structure("One record per subject")
                            .column(TestMetadataFixtures.column("USUBJID", 0, DataValueType.STRING)
                                    .label("Unique Subject Identifier").core("Req")
                                    .role("Identifier").build())
                            .build())
                    .build();
        }
    }
}
