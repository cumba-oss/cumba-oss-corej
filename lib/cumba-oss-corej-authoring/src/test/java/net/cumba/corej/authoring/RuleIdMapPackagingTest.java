package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.RuleIdMap;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.corej.core.model.RuleIdMapRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link RuleIdMapPackaging}: the register {@code merged-rule-ids.tsv} written into the generated
 * packages and {@code packages.json} ({@code PLAN-bugfix-corej-rule-per-domain-copies} 3.9) — only
 * its rows after the id-map baseline (owner 2026-11-24: no mapping until the first release after
 * the id freeze; the record kept, not shipped), and never a {@code ruleIndex}. Moved from the
 * corpus with the packaging ({@code PLAN-feature-rule-editor-packaging} PK-C9): the class reads the
 * two register TEXTS, so its fixtures are texts; what the real register does not hold yet (a
 * baseline placed, a chain, a package without a survivor) is pinned here, and that the engine reads
 * what is written.
 */
class RuleIdMapPackagingTest
{

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String HEADER = "old_id\tsurvivor_id\tfamily\told_scope\told_legs\tset_key"
            + "\tround\tclass\n";

    private static final String MANIFEST = "{\n  \"license\" : { },\n  \"generatedFrom\" : \"rules-src\",\n"
            + "  \"packages\" : [ ]\n}\n";

    private static String register(String... someRows)
    {
        return HEADER + String.join("\n", someRows) + "\n";
    }


    /** The marker: its header, a {@code baseline} row and one {@code unshipped} row per id. */
    private static String baseline(String aValue, String... someUnshipped)
    {
        StringBuilder text = new StringBuilder("# a comment\nkey\tvalue\nbaseline\t");
        text.append(aValue).append('\n');
        for (String id : someUnshipped)
        {
            text.append("unshipped\t").append(id).append('\n');
        }
        return text.toString();
    }


    private static String row(String anOld, String aSurvivor, String aDomain)
    {
        return anOld + "\t" + aSurvivor + "\tT\t{\"Domains\":{\"Include\":[\"" + aDomain
                + "\"]}}\tSDTMIG 3.4\tT:" + aSurvivor + "\tr\tUNION";
    }


    private static String pkg(String... someIds)
    {
        StringBuilder rules = new StringBuilder();
        for (String id : someIds)
        {
            rules.append(rules.isEmpty() ? "" : ",").append("\"").append(id)
                    .append("\":{\"Core\":{\"Id\":\"").append(id).append("\"}}");
        }
        return "{\"rules\":{" + rules + "},\"standards\":[]}";
    }


    /**
     * Before the baseline release ({@code baseline none}, the state of the corpus today) the record
     * is read whole and NOTHING ships: no package key, the manifest untouched byte for byte (the
     * same String), no {@code ruleIndex}.
     */
    @Test
    void beforeTheBaselineNoRowShips() throws IOException
    {
        RuleIdMapPackaging map = RuleIdMapPackaging.parse(
                register(row("T-0002", "T-0001", "CL"), row("T-0003", "T-0001", "BW")),
                baseline(RuleIdMapPackaging.NO_BASELINE));
        assertTrue(map.isEmpty(), "no row ships before the baseline");
        assertEquals(List.of(), map.oldIds());
        assertEquals(List.of("T-0002", "T-0003"), map.recordedIds(), "the record is read whole");
        assertNull(map.row("T-0002"), "an unshipped row is not handed out");
        JsonNode survivor = JSON.readTree(pkg("T-0001"));
        assertSame(survivor, map.addTo(survivor), "the survivor's package gets no ruleIdMap");
        assertSame(MANIFEST, map.addToManifest(MANIFEST, Map.of("rules-a.json", List.of("T-0001"))),
                "the manifest is left as written: no ruleIdMap, no ruleIndex");
    }


    /** A chain a → b → c: both rows go to c's package, the survivor column stays the direct one. */
    @Test
    void aChainEndsInItsTerminalSurvivorsPackages() throws IOException
    {
        RuleIdMapPackaging map = RuleIdMapPackaging.parse(
                register(row("T-0003", "T-0002", "BW"), row("T-0002", "T-0001", "CL")),
                baseline("v1.0.0"));
        assertEquals("T-0001", map.terminal("T-0003"));
        assertEquals("T-0009", map.terminal("T-0009"), "an id no row maps is its own end");
        JsonNode input = JSON.readTree(pkg("T-0001", "T-0009"));
        JsonNode survivorPackage = map.addTo(input);
        List<String> keys = new ArrayList<>(fieldNames(input));
        keys.add(RuleIdMapPackaging.MAP_KEY);
        assertEquals(keys, fieldNames(survivorPackage),
                "the map stands after the package's own keys");
        JsonNode rows = survivorPackage.path("ruleIdMap");
        assertEquals(List.of("T-0002", "T-0003"), fieldNames(rows), "rows in id order");
        assertEquals(
                JSON.readTree("{\"survivor\":\"T-0002\",\"class\":\"UNION\","
                        + "\"scope\":{\"Domains\":{\"Include\":[\"BW\"]}}}"),
                rows.path("T-0003"), "the register row verbatim");
        assertFalse(input.has("ruleIdMap"), "the input package is not mutated");
        JsonNode other = JSON.readTree(pkg("T-0009"));
        assertSame(other, map.addTo(other), "a package carrying no survivor is not touched");
        JsonNode array = JSON.readTree("[]");
        assertSame(array, map.addTo(array), "a node that is no package is not touched");
        map.rowsFor(Set.of("T-0001")).get("T-0003").put("survivor", "T-0666");
        assertEquals(rows, map.addTo(input).path("ruleIdMap"),
                "rowsFor hands out copies: mutating one never reaches the map's rows");
    }


    /** A cycle (a register defect the corpus's drift test reports) ends; the writer never loops. */
    @Test
    void aCycleEndsAtTheFirstIdMetTwice() throws IOException
    {
        RuleIdMapPackaging map = RuleIdMapPackaging.parse(
                register(row("T-0001", "T-0002", "CL"), row("T-0002", "T-0001", "BW")),
                baseline("v2"));
        assertEquals("T-0001", map.terminal("T-0001"));
        assertEquals("T-0002", map.terminal("T-0002"));
    }


    /**
     * A hand fold (record class {@code FOLD}) ships as {@code ALIGN}, a class the engine accepts;
     * every other class ships as written; {@code packagedClasses} reports the packaged class of
     * every recorded row, shipped or not.
     */
    @Test
    void aHandFoldShipsAsAlign() throws IOException
    {
        String fold = "T-0003\tT-0001\tT\t{\"Domains\":{\"Include\":[\"BW\"]}}\tSDTMIG 3.4"
                + "\tFOLD:T-0001\tr\tFOLD";
        RuleIdMapPackaging map = RuleIdMapPackaging
                .parse(register(row("T-0002", "T-0001", "CL"), fold), baseline("v1.0.0"));
        assertEquals(
                RuleIdMapPackaging.FOLD_PACKAGED_AS, map.addTo(JSON.readTree(pkg("T-0001")))
                        .path("ruleIdMap").path("T-0003").path("class").asText(),
                "the hand fold's row carries the engine class");
        assertTrue(RuleIdMap.MAP_CLASSES.contains(RuleIdMapPackaging.FOLD_PACKAGED_AS),
                "the packaged class is one the engine accepts");
        assertFalse(RuleIdMap.MAP_CLASSES.contains(RuleIdMapPackaging.FOLD),
                "FOLD is a record class only: the engine refuses it");
        assertEquals(Map.of("T-0002", "UNION", "T-0003", "ALIGN"), map.packagedClasses());
        RuleIdMapPackaging none = RuleIdMapPackaging.parse(register(fold),
                baseline(RuleIdMapPackaging.NO_BASELINE));
        assertEquals(Map.of("T-0003", "ALIGN"), none.packagedClasses(),
                "an unshipped row's packaged class is reported too");
    }


    /**
     * After the baseline only the rows the register gained since ship (the first move after the
     * baseline release); the manifest carries them as {@code ruleIdMap}, after every other key, and
     * never a {@code ruleIndex}; a re-run gives the same bytes.
     */
    @Test
    void afterTheBaselineOnlyTheLaterRowsShip(@TempDir Path aDir) throws IOException
    {
        RuleIdMapPackaging map = RuleIdMapPackaging.parse(register(row("T-0002", "T-0001", "CL"),
                row("T-0005", "T-0004", "LB"), row("T-0007", "T-0001", "VS")),
                baseline("v1.0.0", "T-0002"));
        assertEquals(List.of("T-0005", "T-0007"), map.oldIds(), "the rows after the baseline");
        assertEquals(List.of("T-0002", "T-0005", "T-0007"), map.recordedIds());
        assertEquals(List.of("T-0007"),
                fieldNames(map.addTo(JSON.readTree(pkg("T-0001"))).path("ruleIdMap")),
                "the unshipped T-0002 stays out of its survivor's package");
        Map<String, List<String>> files = new LinkedHashMap<>();
        files.put("rules-b.json", List.of("T-0001", "T-0009"));
        files.put("rules-a.json", List.of("T-0001"));
        String once = map.addToManifest(MANIFEST, files);
        assertEquals("""
                {
                  "license" : { },
                  "generatedFrom" : "rules-src",
                  "packages" : [ ],
                  "ruleIdMap" : {
                    "T-0007" : {
                      "survivor" : "T-0001",
                      "class" : "UNION",
                      "scope" : {
                        "Domains" : {
                          "Include" : [ "VS" ]
                        }
                      }
                    }
                  }
                }
                """, once,
                "T-0005's survivor is in no package of this tree, T-0002 is unshipped; no ruleIndex");
        assertEquals(once, map.addToManifest(once, files), "idempotent: the map is replaced");
        Path manifest = aDir.resolve(RulePackageManifest.FILE_NAME);
        Files.writeString(manifest, once, StandardCharsets.UTF_8);
        RulePackageManifest read = RulePackageManifest.load(aDir);
        assertEquals("T-0001", read.ruleIdMap().get("T-0007").getSurvivor(),
                "the engine's manifest record reads the row");
        assertEquals("{\"Domains\":{\"Include\":[\"VS\"]}}",
                map.row("T-0007").path("scope").toString());
        assertTrue(map.rowsFor(Set.of("T-0004")).containsKey("T-0005"),
                "a Set input is read as is");
        assertThrows(IOException.class, () -> map.addToManifest("[ ]", files),
                "a manifest that is no JSON object");
    }


    /**
     * What the writer puts into a package the engine loads, and the package row equals the manifest
     * row ({@code RuleIdMap.forRun}'s check), so a merged tree runs.
     */
    @Test
    void theEngineLoadsTheWrittenRows(@TempDir Path aDir) throws IOException
    {
        RuleIdMapPackaging map = RuleIdMapPackaging.parse(register(row("T-0002", "T-0001", "CL")),
                baseline("v1.0.0"));
        Path pkgFile = aDir.resolve("rules-t.json");
        Files.writeString(pkgFile, JSON.writeValueAsString(map.addTo(JSON.readTree(pkg("T-0001")))),
                StandardCharsets.UTF_8);
        Map<String, RuleIdMapRow> rows = RulePackageLoader.loadRuleIdMap(pkgFile);
        assertEquals(List.of("T-0002"), List.copyOf(rows.keySet()));
        RuleIdMapRow packaged = rows.get("T-0002");
        assertEquals("UNION", packaged.getMapClass());
        assertEquals("Domains CL", RuleIdMap.scopeText(packaged), "the scope the engine reads");
        RuleIdMap run = RuleIdMap.forRun(rows, Map.of(pkgFile.getFileName().toString(), rows));
        assertEquals("T-0001", run.survivorOf("T-0002"));
    }


    /** A register row the writer cannot carry fails the parse, it is never skipped. */
    @Test
    void aMalformedRegisterFailsTheParse() throws IOException
    {
        String none = baseline(RuleIdMapPackaging.NO_BASELINE);
        String twice = register(row("T-0002", "T-0001", "CL"), row("T-0002", "T-0003", "BW"));
        assertTrue(assertThrows(IOException.class, () -> RuleIdMapPackaging.parse(twice, none))
                .getMessage().contains("mapped twice"));
        String notObject = register("T-0002\tT-0001\tT\t[\"CL\"]\tSDTMIG 3.4\tk\tr\tUNION");
        assertTrue(assertThrows(IOException.class, () -> RuleIdMapPackaging.parse(notObject, none))
                .getMessage().contains("no JSON object"));
        String shortRow = register("T-0002\tT-0001");
        assertTrue(assertThrows(IOException.class, () -> RuleIdMapPackaging.parse(shortRow, none))
                .getMessage().contains("a row of 2 cells under a 8-column header"));
        String noClass = "old_id\tsurvivor_id\told_scope\nT-0002\tT-0001\t{}\n";
        assertTrue(assertThrows(IOException.class, () -> RuleIdMapPackaging.parse(noClass, none))
                .getMessage().contains("has no column class"));
        assertTrue(RuleIdMapPackaging.parse(null, null).isEmpty(),
                "a tree without a register (a fixture, the OSS twin) has an empty map");
        assertSame(RuleIdMapPackaging.empty(), RuleIdMapPackaging.parse(null, baseline("v1")),
                "without a register the marker is not read");
        assertTrue(RuleIdMapPackaging.parse(HEADER, null).isEmpty(),
                "a register without rows needs no marker");
        assertFalse(RuleIdMapPackaging
                .parse(register(row("T-0002", "T-0001", "CL")), baseline("v1.0.0")).isEmpty());
    }


    /**
     * The baseline marker is never defaulted: missing, malformed or inconsistent fails the parse.
     */
    @Test
    void aMalformedBaselineFailsTheParse()
    {
        String reg = register(row("T-0002", "T-0001", "CL"), row("T-0005", "T-0001", "LB"));
        assertTrue(parses(reg, baseline("v1", "T-0002")), "the control: a placed baseline");
        assertTrue(parses(reg, baseline(RuleIdMapPackaging.NO_BASELINE)),
                "the control: no baseline yet");
        Map<String, String> refused = new LinkedHashMap<>();
        refused.put("missing", null);
        refused.put("no header", "baseline\tnone\n");
        refused.put("a header of three cells", "key\tvalue\tmore\nbaseline\tnone\n");
        refused.put("no baseline row", "key\tvalue\n");
        refused.put("two baseline rows", "key\tvalue\nbaseline\tv1\nbaseline\tv2\n");
        refused.put("none lists ids", "key\tvalue\nbaseline\tnone\nunshipped\tT-0002\n");
        refused.put("an id not recorded", "key\tvalue\nbaseline\tv1\nunshipped\tT-0099\n");
        refused.put("an id listed twice",
                "key\tvalue\nbaseline\tv1\nunshipped\tT-0002\nunshipped\tT-0002\n");
        refused.put("an unknown key", "key\tvalue\nbaseline\tv1\nshipped\tT-0002\n");
        refused.put("an empty value", "key\tvalue\nbaseline\t\n");
        refused.put("a row of one cell", "key\tvalue\nbaseline\n");
        refused.put("none with a trailing space", "key\tvalue\nbaseline\tnone \n");
        refused.put("a tag with a leading space", "key\tvalue\nbaseline\t v1\n");
        refused.put("a key with a leading space", "key\tvalue\n baseline\tv1\n");
        refused.put("a value that is no tag", "key\tvalue\nbaseline\trelease-1\n");
        refused.put("a tag without its v", "key\tvalue\nbaseline\t1.0.0\n");
        refused.put("an unshipped id with a trailing space",
                "key\tvalue\nbaseline\tv1\nunshipped\tT-0002 \n");
        List<String> accepted = new ArrayList<>();
        for (Map.Entry<String, String> e : refused.entrySet())
        {
            if (parses(reg, e.getValue()))
            {
                accepted.add(e.getKey());
            }
        }
        assertEquals(List.of(), accepted, "malformed baseline markers the parse accepted");
        String chain = register(row("T-0002", "T-0001", "CL"), row("T-0005", "T-0002", "LB"));
        assertTrue(
                assertThrows(IOException.class,
                        () -> RuleIdMapPackaging.parse(chain, baseline("v1", "T-0002")))
                                .getMessage().contains("removed before the baseline"),
                "a shipped row cannot name an id removed before the baseline");
    }


    private static boolean parses(String aRegister, String aBaseline)
    {
        try
        {
            RuleIdMapPackaging.parse(aRegister, aBaseline);
            return true;
        }
        catch (IOException x)
        {
            return false;
        }
    }


    private static List<String> fieldNames(JsonNode aNode)
    {
        List<String> out = new ArrayList<>();
        aNode.fieldNames().forEachRemaining(out::add);
        return out;
    }

}
