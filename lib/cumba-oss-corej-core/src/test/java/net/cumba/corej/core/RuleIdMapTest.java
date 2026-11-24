package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.DeserializationConfig;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.deser.BeanDeserializerBuilder;
import com.fasterxml.jackson.databind.deser.BeanDeserializerModifier;
import com.fasterxml.jackson.databind.module.SimpleModule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.corej.core.model.RuleIdMapRow;
import net.cumba.corej.core.model.RulePackage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-bugfix-corej-rule-per-domain-copies} 3.9 / 5.5: the rule-id map's shape, its
 * transitive resolution, the load errors, and the refusal by an engine that predates it.
 */
class RuleIdMapTest
{

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @TempDir
    Path tempDir;

    private static RuleIdMapRow row(String aJson) throws IOException
    {
        return JSON.readValue(aJson, RuleIdMapRow.class);
    }


    private static RuleIdMapRow to(String aSurvivor) throws IOException
    {
        return row("{\"survivor\": \"" + aSurvivor + "\", \"class\": \"UNION\","
                + " \"scope\": {\"Domains\": {\"Include\": [\"CL\"]}}}");
    }


    private static Map<String, RuleIdMapRow> rows(Object... aPairs)
    {
        Map<String, RuleIdMapRow> out = new LinkedHashMap<>();
        for (int i = 0; i < aPairs.length; i += 2)
        {
            out.put((String) aPairs[i], (RuleIdMapRow) aPairs[i + 1]);
        }
        return out;
    }


    @Test
    void resolutionIsTransitiveAndFormersAreCollectedAtTheTerminalSurvivor() throws IOException
    {
        RuleIdMap map = RuleIdMap.of(rows("A", to("B"), "B", to("C"), "D", to("C")));

        assertEquals("C", map.survivorOf("A"), "a later merge of the survivor chains");
        assertEquals("C", map.survivorOf("B"));
        assertNull(map.survivorOf("C"), "the survivor is no removed id");
        assertEquals(List.of("A", "B", "D"), map.formersOf("C"));
        assertEquals(List.of(), map.formersOf("B"), "formers are keyed by the TERMINAL survivor");
        assertEquals("B", Objects.requireNonNull(map.rowOf("A")).getSurvivor());
        assertEquals("Domains CL", RuleIdMap.scopeText(Objects.requireNonNull(map.rowOf("A"))));
        assertSame(RuleIdMap.EMPTY, RuleIdMap.of(Map.of()));
    }


    private static RuleIdMapRow to(String aSurvivor, String aClass) throws IOException
    {
        return row("{\"survivor\": \"" + aSurvivor + "\", \"class\": \"" + aClass + "\","
                + " \"scope\": {\"Domains\": {\"Include\": [\"CL\"]}}}");
    }


    @Test
    void aChainIsUnionOnlyWhenEveryHopIs() throws IOException
    {
        // RV-P51T2b L3: A -> B (UNION) then B -> C (GENERALISED): C now runs a check A never ran
        RuleIdMap map = RuleIdMap.of(rows("A", to("B", "UNION"), "B", to("C", "GENERALISED"), "D",
                to("C", "UNION"), "E", to("F", "ALIGN"), "F", to("C", "GENERALISED")));
        assertEquals("GENERALISED", map.chainClassOf("A"), "a non-UNION later hop decides");
        assertEquals("GENERALISED", map.chainClassOf("B"));
        assertEquals("UNION", map.chainClassOf("D"), "every hop UNION");
        assertEquals("ALIGN", map.chainClassOf("E"), "the first non-UNION hop from the former");
        assertNull(map.chainClassOf("C"), "the survivor is no removed id");
    }


    @Test
    void aCycleFails() throws IOException
    {
        IOException e = assertThrows(IOException.class,
                () -> RuleIdMap.of(rows("A", to("B"), "B", to("C"), "C", to("A"))));
        assertTrue(e.getMessage().contains("A -> B -> C -> A"), e.getMessage());
    }


    @Test
    void everyMalformedRowShapeIsNamed() throws IOException
    {
        assertEquals("'A' names no survivor",
                RuleIdMap.rowProblem("A", row("{\"class\": \"UNION\", \"scope\": {}}")));
        assertEquals("'A' maps to itself", RuleIdMap.rowProblem("A", to("A")));
        assertTrue(Objects
                .requireNonNull(RuleIdMap.rowProblem("A",
                        row("{\"survivor\": \"B\", \"class\": \"MERGED\", \"scope\": {}}")))
                .startsWith("'A' has the class MERGED, not one of"));
        assertEquals("'A' carries no scope — the removed rule's own Scope",
                RuleIdMap.rowProblem("A", row("{\"survivor\": \"B\", \"class\": \"ALIGN\"}")));
        assertTrue(Objects.requireNonNull(RuleIdMap.rowProblem("A",
                row("{\"survivor\": \"B\", \"class\": \"UNION\", \"scope\": {}, \"Class\": 1}")))
                .startsWith("'A' carries the unknown key(s) [Class]"));
        String scopeTypo = Objects.requireNonNull(RuleIdMap.rowProblem("A",
                row("{\"survivor\": \"B\", \"class\": \"UNION\", \"scope\": {\"Domians\": {}}}")));
        assertTrue(scopeTypo.contains("unknown key 'Domians' under 'Scope'"), scopeTypo);
        String nested = Objects.requireNonNull(
                RuleIdMap.rowProblem("A", row("{\"survivor\": \"B\", \"class\": \"UNION\","
                        + " \"scope\": {\"Domains\": {\"Inclde\": [\"CL\"]}}}")));
        assertTrue(nested.contains("'Inclde' under 'Scope.Domains'"), nested);
        assertEquals("'A' maps to null — a row is an object {survivor, class, scope}",
                RuleIdMap.rowProblem("A", null));
        assertNull(RuleIdMap.rowProblem("A", to("B")));
        for (String mapClass : RuleIdMap.MAP_CLASSES)
        {
            assertNull(RuleIdMap.rowProblem("A", row("{\"survivor\": \"B\", \"class\": \""
                    + mapClass + "\", \"scope\": {\"Classes\": {\"Include\": [\"FINDINGS\"]}}}")));
        }
    }


    @Test
    void theManifestIsTheWholeMapAndEveryPackageRowMustBeItsRow() throws IOException
    {
        Map<String, RuleIdMapRow> manifest = rows("A", to("B"), "C", to("B"));
        RuleIdMap fromManifest = RuleIdMap.forRun(manifest,
                Map.of("rules-x.json", rows("A", to("B"))));
        assertEquals(List.of("A", "C"), fromManifest.formersOf("B"),
                "the manifest carries what no loaded package carries");

        IOException differs = assertThrows(IOException.class,
                () -> RuleIdMap.forRun(manifest, Map.of("rules-x.json", rows("A", to("Z")))));
        assertTrue(differs.getMessage().contains(
                "the ruleIdMap of rules-x.json maps A otherwise" + " than packages.json does"),
                differs.getMessage());
        IOException extra = assertThrows(IOException.class,
                () -> RuleIdMap.forRun(manifest, Map.of("rules-x.json", rows("Q", to("B")))));
        assertTrue(
                extra.getMessage()
                        .contains("maps Q, which the ruleIdMap of packages.json does" + " not"),
                extra.getMessage());
    }


    @Test
    void withoutAManifestMapThePackagesUnionAndTwoPackagesMustAgree() throws IOException
    {
        Map<String, Map<String, RuleIdMapRow>> packages = new LinkedHashMap<>();
        packages.put("rules-x.json", rows("A", to("B")));
        packages.put("rules-y.json", rows("A", to("B"), "C", to("D")));
        RuleIdMap union = RuleIdMap.forRun(Map.of(), packages);
        assertEquals("B", union.survivorOf("A"));
        assertEquals("D", union.survivorOf("C"));

        packages.put("rules-z.json", rows("C", to("E")));
        IOException e = assertThrows(IOException.class, () -> RuleIdMap.forRun(Map.of(), packages));
        assertTrue(e.getMessage().contains(
                "the ruleIdMap of rules-z.json maps C otherwise than" + " rules-y.json does"),
                e.getMessage());
    }


    @Test
    void thePackageKeyIsModelledAndAMalformedRowFailsThePackageLoad() throws IOException
    {
        assertTrue(BoundRuleKeys.RULE_PACKAGE.contains("ruleIdMap"));
        RulePackage pkg = RulePackageLoader.loadFromString("{\"rules\": {}, \"ruleIdMap\": {\"A\":"
                + " {\"survivor\": \"B\", \"class\": \"UNION\", \"scope\": {}}}}");
        assertEquals("B", Objects.requireNonNull(pkg.getRuleIdMap()).get("A").getSurvivor());
        assertTrue(pkg.getUnknownKeys().isEmpty(), "bound, so the unknown-key arm never sees it");

        IOException e = assertThrows(IOException.class,
                () -> RulePackageLoader.loadFromString(
                        "{\"rules\": {}, \"ruleIdMap\": {\"A\": {\"survivor\": \"A\", \"class\":"
                                + " \"UNION\", \"scope\": {}}}}"));
        assertEquals("rule package declares a malformed ruleIdMap row: 'A' maps to itself",
                e.getMessage());
    }


    @Test
    void thePackageMapIsReadWithoutLoadingThePackage() throws IOException
    {
        // RV-P51T2b M1: the map of a package is read without loading the package — the same rows
        // and the same row check as a full load, the rules never bound. A package whose rules part
        // a full load refuses (an unknown key, a rule body that is no object) still yields its map
        String map = "\"ruleIdMap\": {\"A\": {\"survivor\": \"B\", \"class\": \"UNION\","
                + " \"scope\": {\"Domains\": {\"Include\": [\"CL\"]}}}}";
        Path whole = Files.writeString(tempDir.resolve("rules-a.json"),
                "{\"standards\": [], \"rules\": {\"x\": {\"Core\": {\"Id\": \"B\"}}}, " + map
                        + "}");
        assertEquals(RulePackageLoader.load(whole).getRuleIdMap(),
                RulePackageLoader.loadRuleIdMap(whole), "the rows a full load binds");

        Path refused = Files.writeString(tempDir.resolve("rules-b.json"),
                "{\"rules\": {\"x\": 7}, \"bogus\": {\"y\": [1]}, " + map + "}");
        assertThrows(IOException.class, () -> RulePackageLoader.load(refused));
        assertEquals("B", Objects.requireNonNull(RulePackageLoader.loadRuleIdMap(refused).get("A"))
                .getSurvivor(), "the rules part is skipped unread");

        Path none = Files.writeString(tempDir.resolve("rules-c.json"), "{\"rules\": {}}");
        assertEquals(Map.of(), RulePackageLoader.loadRuleIdMap(none));
        Path nullMap = Files.writeString(tempDir.resolve("rules-d.json"),
                "{\"rules\": {}, \"ruleIdMap\": null}");
        assertEquals(Map.of(), RulePackageLoader.loadRuleIdMap(nullMap));

        Path malformed = Files.writeString(tempDir.resolve("rules-e.json"),
                "{\"ruleIdMap\": {\"A\": {\"survivor\": \"A\", \"class\": \"UNION\","
                        + " \"scope\": {}}}, \"rules\": {}}");
        IOException e = assertThrows(IOException.class,
                () -> RulePackageLoader.loadRuleIdMap(malformed));
        assertEquals("rule package declares a malformed ruleIdMap row: 'A' maps to itself",
                e.getMessage());
        Path notAnObject = Files.writeString(tempDir.resolve("rules-f.json"), "[]");
        assertThrows(IOException.class, () -> RulePackageLoader.loadRuleIdMap(notAnObject));
    }


    /**
     * The refusal that makes the hard condition mechanical (3.9): an engine whose model does not
     * bind {@code ruleIdMap} — every engine from T1-6 until this unit — fails the package load on
     * the unknown-key arm. Simulated on THIS engine by binding the package with the property
     * removed from the deserializer, so the key reaches the arm exactly as it does on a pre-B1
     * model.
     */
    @Test
    void anEngineThatDoesNotBindTheKeyRefusesThePackage() throws IOException
    {
        ObjectMapper preB1 = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false).registerModule(
                        new SimpleModule().setDeserializerModifier(new BeanDeserializerModifier()
                        {

                            @Override
                            public BeanDeserializerBuilder updateBuilder(
                                    DeserializationConfig aConfig, BeanDescription aBean,
                                    BeanDeserializerBuilder aBuilder)
                            {
                                if (aBean.getBeanClass() == RulePackage.class)
                                {
                                    aBuilder.removeProperty(
                                            new com.fasterxml.jackson.databind.PropertyName(
                                                    "ruleIdMap"));
                                }
                                return aBuilder;
                            }
                        }));
        Path file = Files.writeString(tempDir.resolve("rules-x.json"),
                "{\"rules\": {}, \"ruleIdMap\": {\"A\": {\"survivor\": \"B\","
                        + " \"class\": \"UNION\", \"scope\": {}}}}");
        RulePackage pkg = preB1.readValue(file.toFile(), RulePackage.class);
        assertEquals(List.of("ruleIdMap"), List.copyOf(pkg.getUnknownKeys()));
        IOException e = assertThrows(IOException.class,
                () -> RulePackageLoader.validateNoPackageSeverityThreshold(pkg));
        assertTrue(e.getMessage().startsWith("rule package declares unknown key 'ruleIdMap'"),
                e.getMessage());
    }


    @Test
    void theManifestCarriesTheMapAStaleIndexIsIgnoredAndAnOldManifestReadsEmpty() throws IOException
    {
        // owner 2026-11-24: the manifest's `ruleIndex` is dropped; a manifest written before
        // (the A2 corpus branch before its fold) still loads, the key read past and never written
        Files.writeString(tempDir.resolve("packages.json"), "{\"generatedFrom\": \"t\","
                + " \"packages\": [], \"ruleIdMap\": {\"A\": {\"survivor\": \"B\", \"class\":"
                + " \"UNION\", \"scope\": {}}}, \"ruleIndex\": {\"B\": [\"rules-x.json\"]}}");
        RulePackageManifest manifest = RulePackageManifest.load(tempDir);
        assertEquals("B", manifest.ruleIdMap().get("A").getSurvivor());
        manifest.writeTo(tempDir);
        String rewritten = Files.readString(tempDir.resolve("packages.json"));
        assertTrue(rewritten.contains("ruleIdMap"), rewritten);
        assertTrue(!rewritten.contains("ruleIndex"), "the index is no part of the manifest");

        new RulePackageManifest("t", List.of()).writeTo(tempDir);
        RulePackageManifest old = RulePackageManifest.load(tempDir);
        assertTrue(old.ruleIdMap().isEmpty());
        assertTrue(!Files.readString(tempDir.resolve("packages.json")).contains("ruleIdMap"),
                "an empty map is not written: the generated manifests stay byte-identical");
    }
}
