package net.cumba.corej.authoring;

import static net.cumba.corej.authoring.PackageFixtures.check;
import static net.cumba.corej.authoring.PackageFixtures.checks;
import static net.cumba.corej.authoring.PackageFixtures.entry;
import static net.cumba.corej.authoring.PackageFixtures.yaml;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.cumba.corej.authoring.AuthoredRuleAssembler.StandardVersion;
import net.cumba.corej.authoring.PackageAssembler.RefusedStandard;
import net.cumba.corej.authoring.PackageAssembler.Triple;
import net.cumba.corej.core.model.StandardRef;
import org.junit.jupiter.api.Test;

/**
 * {@link PackageAssembler} ({@code PLAN-feature-rule-editor-packaging} P1): discovery and assembly
 * moved from the corpus generator's {@code RuleStorageAssembler}, over an in-memory rule map. The
 * expectations are the moved code's behaviour: a package per {@code (family, standard, version)},
 * one node per package (a leg {@code Scope} reaches its own version's package only), parked rules
 * dropped before discovery, a {@code Standards} entry naming no package refused with the corpus
 * build's message.
 */
class PackageAssemblerTest
{

    private static final String SDTM_34 = entry("SDTMIG", "3.4", "CG0001");

    private static final String SDTM_33 = entry("SDTMIG", "3.3", "CG0001");

    private static PackageAssembler assembler(String... someChecks)
    {
        return PackageAssembler.of(checks(someChecks), Map.of(), PackageFixtures.standards());
    }


    private static List<String> ruleIds(JsonNode aPackage)
    {
        List<String> out = new ArrayList<>();
        aPackage.path("rules").fieldNames().forEachRemaining(out::add);
        return out;
    }


    /**
     * The family gates membership and the {@code Standards} pairs select the packages: discovered
     * sorted by file name, each package's rules sorted by id, a rule in every package it names.
     */
    @Test
    void packagesAreFamilyCrossedWithStandardsSortedByFileName()
    {
        PackageAssembler a = assembler(check("FDA-ZZ0001", SDTM_34),
                check("CDISC-ZZ0002", SDTM_34 + SDTM_33), check("CDISC-ZZ0001", SDTM_34),
                check("DRAFT-ZZ0001", entry("SENDIG", "3.1", "X")));
        assertEquals(
                List.of(new Triple("CDISC", "SDTMIG", "3.3"), new Triple("CDISC", "SDTMIG", "3.4"),
                        new Triple("DRAFT", "SENDIG", "3.1"), new Triple("FDA", "SDTMIG", "3.4")),
                a.discoverPackages());
        assertEquals(List.of("CDISC-ZZ0001", "CDISC-ZZ0002"),
                ruleIds(a.assemblePackage("CDISC", "SDTMIG", "3.4")), "sorted by id");
        assertEquals(List.of("CDISC-ZZ0002"), ruleIds(a.assemblePackage("CDISC", "SDTMIG", "3.3")));
        assertEquals(List.of("FDA-ZZ0001"), ruleIds(a.assemblePackage("FDA", "SDTMIG", "3.4")),
                "another family's package of the same standard");
        assertEquals(List.of(), ruleIds(a.assemblePackage("PMDA", "SDTMIG", "3.4")),
                "a package nothing names has no rule");
    }


    /**
     * The declaration comes first, then the rules; a standard the map does not declare has no
     * {@code standards} key; the rule node is the per-rule assembly of that package.
     */
    @Test
    void theDeclaredStandardsComeBeforeTheRules()
    {
        PackageAssembler a = assembler(check("CDISC-ZZ0001", SDTM_34),
                check("CDISC-ZZ0003", entry("SENDIG", "3.1", "X")));
        ObjectNode sdtm = a.assemblePackage("CDISC", "SDTMIG", "3.4");
        assertEquals(List.of("standards", "rules"), fieldNames(sdtm));
        assertEquals("[{\"id\":\"sdtmig/3-4\",\"role\":\"primary\"}]",
                sdtm.path("standards").toString());
        assertEquals(List.of(new StandardRef("sdtmig/3-4", StandardRef.Role.PRIMARY)),
                a.declaredStandards("SDTMIG", "3.4"));
        assertEquals(List.of("rules"), fieldNames(a.assemblePackage("CDISC", "SENDIG", "3.1")),
                "an undeclared standard");
        JsonNode check = a.checks().get("CDISC-ZZ0001");
        assertEquals(AuthoredRuleAssembler.rebuildRule(check, null, "SDTMIG", "3.4"),
                sdtm.path("rules").path("CDISC-ZZ0001"));
    }


    /**
     * F-P2-1: a rule with one package per standard version, the versions differing only in
     * {@code Scope} — a {@code Standards} entry's own {@code Scope} is the rule's {@code Scope} in
     * that version's package and nowhere else. Assembly is per package, never one node reused.
     */
    @Test
    void aLegScopeReachesItsOwnVersionsPackageOnly()
    {
        PackageAssembler a = assembler(check("COREJ-SDTM-0001", """
                      - Name: "SDTMIG"
                        Version: "3.2"
                        Scope:
                          Domains:
                            Include:
                              - AE
                              - CM
                      - Name: "SDTMIG"
                        Version: "3.3"
                """));
        assertEquals(
                List.of(new Triple("COREJ", "SDTMIG", "3.2"), new Triple("COREJ", "SDTMIG", "3.3")),
                a.discoverPackages());
        JsonNode v32 = a.assemblePackage("COREJ", "SDTMIG", "3.2").path("rules")
                .path("COREJ-SDTM-0001");
        JsonNode v33 = a.assemblePackage("COREJ", "SDTMIG", "3.3").path("rules")
                .path("COREJ-SDTM-0001");
        assertEquals("[\"AE\",\"CM\"]",
                v32.path("Scope").path("Domains").path("Include").toString());
        assertEquals("[\"AE\"]", v33.path("Scope").path("Domains").path("Include").toString());
        assertTrue(v32.path("Authorities").findValues("Scope").isEmpty(),
                "a leg Scope never travels into Authorities");
        ObjectNode without32 = v32.deepCopy();
        without32.remove("Scope");
        ObjectNode without33 = v33.deepCopy();
        without33.remove("Scope");
        assertEquals(without32, without33, "only the Scope differs per package");
    }


    /** Two entries naming one package with different scopes fail the assembly naming the rule. */
    @Test
    void twoEntriesNamingOnePackageWithDifferentScopesFailTheAssembly()
    {
        PackageAssembler a = assembler(check("CDISC-ZZ0001", """
                      - Name: "SDTMIG"
                        Version: "3.4"
                        Scope:
                          Domains:
                            Include:
                              - CM
                      - Name: "SDTMIG"
                        Version: "3.4"
                """), check("CDISC-ZZ0002", SDTM_34));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> a.assemblePackage("CDISC", "SDTMIG", "3.4"));
        assertTrue(e.getMessage().contains("CDISC-ZZ0001"), e.getMessage());
        List<String> refused = new ArrayList<>();
        ObjectNode pkg = a.assemblePackage("CDISC", "SDTMIG", "3.4",
                (id, x) -> refused.add(id + " " + x.getClass().getSimpleName()));
        assertEquals(List.of("CDISC-ZZ0001 IllegalStateException"), refused,
                "the tolerant form hands the refusal over");
        assertEquals(List.of("CDISC-ZZ0002"), ruleIds(pkg), "and leaves the rule out");
    }


    /** TX-D7 / TX-G6: TIG rules of two legs land in disjoint per-leg packages. */
    @Test
    void tigRulesOfTwoLegsLandInDisjointPerLegPackages()
    {
        PackageAssembler a = assembler(check("CDISC-ZZ0001", """
                      - Name: "TIG"
                        Substandard: "SDTM"
                        Version: "1.0"
                """), check("CDISC-ZZ0002", """
                      - Name: "TIG"
                        Substandard: "SEND"
                        Version: "1.0"
                """));
        assertEquals(List.of(new Triple("CDISC", "TIG-SDTM", "1.0"),
                new Triple("CDISC", "TIG-SEND", "1.0")), a.discoverPackages());
        assertEquals("rules-cdisc-tig-sdtm-1-0.json",
                new Triple("CDISC", "TIG-SDTM", "1.0").fileName());
        assertEquals(List.of("CDISC-ZZ0001"),
                ruleIds(a.assemblePackage("CDISC", "TIG-SDTM", "1.0")));
        assertEquals(List.of("CDISC-ZZ0002"),
                ruleIds(a.assemblePackage("CDISC", "TIG-SEND", "1.0")));
    }


    /**
     * A parked rule ({@code Not Executable}) reaches no package — a package only it names is never
     * discovered — and is listed with the packages it names; every other executability value is
     * assembled; a parked rule's incomplete entry is not refused (it is dropped first).
     */
    @Test
    void aParkedRuleReachesNoPackage()
    {
        PackageAssembler a = assembler(check("CDISC-ZZ0001", "Not Executable", SDTM_34 + SDTM_33),
                check("CDISC-ZZ0002", "Partially Executable", SDTM_34),
                check("CDISC-ZZ0003", "Not Executable", "      - Name: \"SDTMIG\"\n"));
        assertEquals(List.of(new Triple("CDISC", "SDTMIG", "3.4")), a.discoverPackages(),
                "the package only the parked rule names is not discovered");
        assertEquals(List.of("CDISC-ZZ0002"), ruleIds(a.assemblePackage("CDISC", "SDTMIG", "3.4")));
        assertEquals(List.of("CDISC-ZZ0001", "CDISC-ZZ0003"),
                List.copyOf(a.parkedRules().keySet()));
        assertEquals(
                List.of(new Triple("CDISC", "SDTMIG", "3.4"), new Triple("CDISC", "SDTMIG", "3.3")),
                a.parkedRules().get("CDISC-ZZ0001"));
        assertFalse(a.checks().containsKey("CDISC-ZZ0001"), "the checks exclude a parked rule");
        assertThrows(UnsupportedOperationException.class, () -> a.checks().clear());
    }


    /**
     * G-4 (ruling R2): {@link PackageAssembler#of} refuses an entry that names no package with the
     * corpus build's message, every entry in id order; {@link PackageAssembler#tolerant} keeps the
     * refusals and the rule's complete packages.
     */
    @Test
    void anEntryNamingNoPackageIsRefused()
    {
        String half = check("CDISC-ZZ0002", SDTM_34 + "      - Name: \"SDTMIG\"\n");
        String tig = check("CDISC-ZZ0001", "      - Name: \"TIG\"\n        Version: \"1.0\"\n");
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> assembler(half, tig));
        assertEquals("a Standards entry needs both Name and Version, and a TIG entry its leg in"
                + " Substandard — it names no package otherwise and the rule would silently"
                + " leave it: CDISC-ZZ0001: Standards[0].Standards[0] has Name \"TIG\" and Version"
                + " \"1.0\" but no TIG leg in its Substandard (SDTM, SEND, CDASH or ADaM);"
                + " CDISC-ZZ0002: Standards[0].Standards[1] has Name \"SDTMIG\" and Version (none)",
                e.getMessage());
        assertEquals(e.getMessage(),
                assertThrows(IllegalStateException.class,
                        () -> PackageAssembler.requireCompleteStandards(checks(half, tig)))
                                .getMessage(),
                "the static check refuses alike");
        Map<String, JsonNode> fine = checks(check("CDISC-ZZ0003", SDTM_34));
        assertEquals(fine, PackageAssembler.requireCompleteStandards(fine));

        PackageAssembler t = PackageAssembler.tolerant(checks(half, tig), Map.of(),
                PackageFixtures.standards());
        assertEquals(List.of(
                new RefusedStandard("CDISC-ZZ0001", "Standards[0].Standards[0] has Name \"TIG\""
                        + " and Version \"1.0\" but no TIG leg in its Substandard (SDTM, SEND,"
                        + " CDASH or ADaM)"),
                new RefusedStandard("CDISC-ZZ0002",
                        "Standards[0].Standards[1] has Name \"SDTMIG\" and Version (none)")),
                t.refusedStandards());
        assertEquals(List.of(new Triple("CDISC", "SDTMIG", "3.4")), t.discoverPackages(),
                "the rule keeps the package its complete entry names");
        assertEquals("CDISC-ZZ0002: Standards[0].Standards[1] has Name \"SDTMIG\" and Version"
                + " (none)", t.refusedStandards().get(1).message());
        assertEquals(List.of(), assembler(check("CDISC-ZZ0003", SDTM_34)).refusedStandards());
    }


    /**
     * The docs sidecar is joined: a reference's {@code Citations} reach the canonical node's
     * {@code Authorities} only through the docs map, keyed by the rule id.
     */
    @Test
    void theDocsSidecarIsJoinedIntoTheAuthorities()
    {
        Map<String, JsonNode> checks = checks(check("CDISC-ZZ0001", SDTM_34));
        JsonNode doc = yaml("""
                Core: "CDISC-ZZ0001"
                Citations:
                  "CDISC|SDTMIG|3.4||CG0001|":
                    - Document: "the IG"
                """);
        assertEquals("CDISC-ZZ0001", PackageAssembler.docKey(doc));
        PackageAssembler with = PackageAssembler.of(checks, Map.of("CDISC-ZZ0001", doc),
                PackageFixtures.standards());
        JsonNode reference = with.assemblePackage("CDISC", "SDTMIG", "3.4").path("rules")
                .path("CDISC-ZZ0001").path("Authorities").path(0).path("Standards").path(0)
                .path("References").path(0);
        assertEquals("[{\"Document\":\"the IG\"}]", reference.path("Citations").toString());
        assertNotEquals(with.assemblePackage("CDISC", "SDTMIG", "3.4"),
                assembler(check("CDISC-ZZ0001", SDTM_34)).assemblePackage("CDISC", "SDTMIG", "3.4"),
                "without the sidecar the reference carries no Citations");
    }


    /**
     * The member index answers what the moved scan answered: for every candidate package, the rules
     * of its family whose {@code Standards} name it ({@link AuthoredRuleAssembler#belongs}), by id
     * — over a map where one rule names a package twice and another names three versions.
     */
    @Test
    void theMemberIndexEqualsTheMovedScan()
    {
        Map<String, JsonNode> map = checks(check("CDISC-ZZ0003", SDTM_34 + SDTM_34),
                check("CDISC-ZZ0001", SDTM_33 + SDTM_34 + entry("SDTMIG", "3.2", "CG0002")),
                check("FDA-ZZ0001", SDTM_34 + entry("SENDIG", "3.1", "X")),
                check("CDISC-ZZ0002", entry("SENDIG", "3.1", "X")),
                check("PMDA-ZZ0001", "Not Executable", SDTM_34));
        PackageAssembler a = PackageAssembler.of(map, Map.of(), PackageFixtures.standards());
        // the moved discovery: (family × Standards) in encounter order, sorted by file name
        Set<Triple> scanned = new LinkedHashSet<>();
        map.forEach((id, check) ->
        {
            if (!AuthoredRuleAssembler.isParked(check))
            {
                for (StandardVersion sv : AuthoredRuleAssembler.standardsOf(check))
                {
                    scanned.add(new Triple(RuleFamily.of(id), sv.name(), sv.version()));
                }
            }
        });
        List<Triple> expected = new ArrayList<>(scanned);
        expected.sort(Comparator.comparing(Triple::fileName));
        assertEquals(expected, a.discoverPackages());
        List<Triple> candidates = new ArrayList<>(expected);
        candidates.add(new Triple("PMDA", "SDTMIG", "3.4"));
        candidates.add(new Triple("CDISC", "SDTMIG", "9.9"));
        for (Triple t : candidates)
        {
            // the moved assembly: every non-parked check, family and belongs, a TreeMap by id
            TreeMap<String, JsonNode> selected = new TreeMap<>();
            map.forEach((id, check) ->
            {
                if (!AuthoredRuleAssembler.isParked(check) && RuleFamily.of(id).equals(t.family())
                        && AuthoredRuleAssembler.belongs(check, t.standard(), t.version()))
                {
                    selected.put(id, AuthoredRuleAssembler.rebuildRule(check, null, t.standard(),
                            t.version()));
                }
            });
            assertEquals(List.copyOf(selected.keySet()),
                    ruleIds(a.assemblePackage(t.family(), t.standard(), t.version())),
                    t.toString());
            assertEquals(List.copyOf(selected.values()),
                    elements(
                            a.assemblePackage(t.family(), t.standard(), t.version()).path("rules")),
                    t.toString());
        }
    }


    @Test
    void namesAndKeys() throws IOException
    {
        assertEquals("rules-cdisc-sendig-dart-1-2.json",
                PackageAssembler.packageFileName("CDISC", "SENDIG-DART", "1.2"));
        assertEquals("rules-fda-sdtm-ig-3-1-2.json",
                PackageAssembler.packageFileName("FDA", "SDTM IG", "3.1.2"));
        ObjectNode pkg = assembler(check("CDISC-ZZ0001", SDTM_34)).assemblePackage("CDISC",
                "SDTMIG", "3.4");
        assertEquals(AuthoredRuleAssembler.serialize(pkg), PackageAssembler.serialize(pkg));
        assertTrue(PackageAssembler.serialize(pkg).endsWith("}\n"));
        assertEquals("CDISC-ZZ0001",
                PackageAssembler.checkKey(yaml(check("CDISC-ZZ0001", SDTM_34))));
        assertThrows(IllegalArgumentException.class,
                () -> PackageAssembler.checkKey(yaml("Core:\n  Version: \"1\"\n")));
        assertThrows(IllegalArgumentException.class,
                () -> PackageAssembler.checkKey(yaml("Core:\n  Id: null\n")));
        assertThrows(IllegalArgumentException.class,
                () -> PackageAssembler.docKey(yaml("Citations: {}\n")));
    }


    private static List<String> fieldNames(JsonNode aNode)
    {
        List<String> out = new ArrayList<>();
        aNode.fieldNames().forEachRemaining(out::add);
        return out;
    }


    private static List<JsonNode> elements(JsonNode anObject)
    {
        List<JsonNode> out = new ArrayList<>();
        anObject.properties().forEach(e -> out.add(e.getValue()));
        return out;
    }
}
