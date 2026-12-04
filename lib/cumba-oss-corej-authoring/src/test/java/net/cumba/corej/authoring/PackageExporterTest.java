package net.cumba.corej.authoring;

import static net.cumba.corej.authoring.PackageFixtures.check;
import static net.cumba.corej.authoring.PackageFixtures.checks;
import static net.cumba.corej.authoring.PackageFixtures.entry;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import java.util.TreeMap;
import net.cumba.corej.authoring.PackageAssembler.Triple;
import net.cumba.corej.authoring.PackageExporter.Export;
import net.cumba.corej.authoring.PackageExporter.Problem;
import net.cumba.corej.authoring.PackageExporter.Tree;
import net.cumba.corej.authoring.PackageExporter.Trees;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link PackageExporter} ({@code PLAN-feature-rule-editor-packaging} P1): the files of a generated
 * tree, as the corpus build writes them. The exact bytes of a small tree are derived from the moved
 * code (the carry-through conversion, the release trimmer: {@code Source} dropped,
 * {@code Authorities} collapsed to the rule ids; {@code writePackage} with no trailing newline; the
 * manifest's licence first and {@code ruleIdMap} last); the real-corpus byte proof is the corpus
 * driver's ({@code cmp -r} of both trees, PK-C1).
 */
class PackageExporterTest
{

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final CorpusLicenseText LICENSE = new CorpusLicenseText(
            "Copyright (C) 2030 Example", "MIT");

    private static final String SDTM_34 = entry("SDTMIG", "3.4", "CG0001");

    private static final String SDTM_33 = entry("SDTMIG", "3.3", "CG0001");

    private static final String FILE_34 = "rules-cdisc-sdtmig-3-4.json";

    /**
     * The one-rule package of {@code CDISC-ZZ0001} in SDTMIG 3.4, as the release shape writes it.
     */
    private static final String PACKAGE_34 = """
            {
              "standards" : [ {
                "id" : "sdtmig/3-4",
                "role" : "primary"
              } ],
              "rules" : {
                "CDISC-ZZ0001" : {
                  "Authorities" : [ {
                    "Organization" : "CDISC",
                    "Rule_Ids" : [ "CG0001" ]
                  } ],
                  "Core" : {
                    "Id" : "CDISC-ZZ0001",
                    "Version" : "1"
                  },
                  "Executability" : "Fully Executable",
                  "Sensitivity" : "Record",
                  "Scope" : {
                    "Domains" : {
                      "Include" : [ "AE" ]
                    }
                  },
                  "Check" : {
                    "expression" : "empty(AETERM)"
                  },
                  "Outcome" : {
                    "Message" : "m"
                  }
                }
              }%s
            }""";

    private static final String MANIFEST_34 = """
            {
              "license" : {
                "copyright" : "Copyright (C) 2030 Example",
                "spdx" : "MIT",
                "file" : "LICENSE"
              },
              "generatedFrom" : "rules-src",
              "packages" : [ {
                "file" : "rules-cdisc-sdtmig-3-4.json",
                "family" : "CDISC",
                "standard" : "SDTMIG",
                "version" : "3.4",
                "ruleCount" : 1,
                "standards" : [ {
                  "id" : "sdtmig/3-4",
                  "role" : "primary"
                } ]
              } ]%s
            }
            """;

    /** The {@code ruleIdMap} of the one shipped row {@code CDISC-ZZ0009 → CDISC-ZZ0001}. */
    private static final String ID_MAP = """
            ,
              "ruleIdMap" : {
                "CDISC-ZZ0009" : {
                  "survivor" : "CDISC-ZZ0001",
                  "class" : "UNION",
                  "scope" : {
                    "Domains" : {
                      "Include" : [ "CM" ]
                    }
                  }
                }
              }""";

    private static final String REGISTER = "old_id\tsurvivor_id\tfamily\told_scope\told_legs\tset_key"
            + "\tround\tclass\nCDISC-ZZ0009\tCDISC-ZZ0001\tCDISC\t{\"Domains\":{\"Include\":[\"CM\"]}}"
            + "\tSDTMIG 3.4\tk\tr\tUNION\n";

    private static PackageAssembler assembler(String... someChecks)
    {
        return PackageAssembler.of(checks(someChecks), Map.of(), PackageFixtures.standards());
    }


    private static PackageAssembler tolerant(String... someChecks)
    {
        return PackageAssembler.tolerant(checks(someChecks), Map.of(), PackageFixtures.standards());
    }


    private static Export export(PackageAssembler anAssembler, boolean anIncludeUnreleased,
            Triple... someSelected)
        throws IOException
    {
        return PackageExporter.export(anAssembler, List.of(someSelected), anIncludeUnreleased,
                LICENSE, null, RuleIdMapPackaging.empty());
    }


    /** The exact bytes of a one-package tree, without and with a shipped id-map row. */
    @Test
    void aOnePackageTreeIsByteExact() throws IOException
    {
        PackageAssembler a = assembler(check("CDISC-ZZ0001", SDTM_34));
        Trees trees = PackageExporter.corpus(a, LICENSE, null, RuleIdMapPackaging.empty());
        assertEquals(List.of(FILE_34, "packages.json"), List.copyOf(trees.full().files().keySet()));
        assertEquals(PACKAGE_34.formatted(""), trees.full().files().get(FILE_34));
        assertEquals(MANIFEST_34.formatted(""), trees.full().manifestText());
        assertEquals(trees.full().files(), trees.release().files(), "CDISC is released");

        RuleIdMapPackaging idMap = RuleIdMapPackaging.parse(REGISTER,
                "key\tvalue\nbaseline\tv1.0.0\n");
        Trees mapped = PackageExporter.corpus(a, LICENSE, null, idMap);
        assertEquals(PACKAGE_34.formatted(ID_MAP), mapped.full().files().get(FILE_34),
                "the shipped row's survivor is in the package: ruleIdMap after its other keys");
        assertEquals(MANIFEST_34.formatted(ID_MAP), mapped.full().manifestText(),
                "and in packages.json, as its last key");
    }


    /**
     * {@code baseline none} (the corpora today): the register is read, no row ships, and every byte
     * equals the tree of a corpus without a register.
     */
    @Test
    void baselineNoneLeavesEveryByteUnchanged() throws IOException
    {
        PackageAssembler a = assembler(check("CDISC-ZZ0001", SDTM_34 + SDTM_33),
                check("CDISC-ZZ0002", SDTM_34));
        RuleIdMapPackaging none = RuleIdMapPackaging.parse(REGISTER,
                "key\tvalue\nbaseline\tnone\n");
        assertEquals(List.of("CDISC-ZZ0009"), none.recordedIds(), "the record is read");
        Trees without = PackageExporter.corpus(a, LICENSE, null, RuleIdMapPackaging.empty());
        Trees with = PackageExporter.corpus(a, LICENSE, null, none);
        assertEquals(without.full().files(), with.full().files());
        assertEquals(without.release().files(), with.release().files());
    }


    /**
     * The two corpus trees: the release tree is the released families' subset of the full tree —
     * the same package bytes, its own manifest naming only them — and a family in neither roster
     * fails the build (never shipped by default); a tree with no released package fails too.
     */
    @Test
    void theReleaseTreeIsTheReleasedSubset(@TempDir Path aDir) throws IOException
    {
        PackageAssembler a = assembler(check("CDISC-ZZ0001", SDTM_34),
                check("DRAFT-ZZ0001", SDTM_34 + SDTM_33), check("FDA-ZZ0001", SDTM_33));
        RulePackageManifest.Corpus corpus = new RulePackageManifest.Corpus("c0ffee", "9", null,
                true);
        Trees trees = PackageExporter.corpus(a, LICENSE, corpus, RuleIdMapPackaging.empty());
        assertEquals(
                List.of(FILE_34, "rules-draft-sdtmig-3-3.json", "rules-draft-sdtmig-3-4.json",
                        "rules-fda-sdtmig-3-3.json", "packages.json"),
                List.copyOf(trees.full().files().keySet()));
        assertEquals(List.of(FILE_34, "rules-fda-sdtmig-3-3.json", "packages.json"),
                List.copyOf(trees.release().files().keySet()));
        for (String file : List.of(FILE_34, "rules-fda-sdtmig-3-3.json"))
        {
            assertEquals(trees.full().files().get(file), trees.release().files().get(file), file);
        }
        assertEquals(List.of(FILE_34, "rules-fda-sdtmig-3-3.json"),
                files(trees.release().manifest()));
        assertEquals(corpus, RulePackageManifest.load(write(trees.release(), aDir)).corpus(),
                "the corpus component rides on both manifests");
        assertEquals(4, trees.full().report().getTotalLeaves());
        assertEquals(2, trees.release().report().getTotalLeaves());
        assertEquals(2, trees.release().report().getConvertedLeaves());

        IllegalStateException unknown = assertThrows(IllegalStateException.class,
                () -> PackageExporter.corpus(
                        assembler(check("CDISC-ZZ0001", SDTM_34), check("XYZ-ZZ0001", SDTM_34)),
                        LICENSE, null, RuleIdMapPackaging.empty()));
        assertEquals(
                "rule family XYZ of rules-xyz-sdtmig-3-4.json is in neither RuleFamily.RELEASED"
                        + " nor RuleFamily.UNRELEASED: name it in one before it is generated",
                unknown.getMessage());
        assertThrows(IOException.class,
                () -> PackageExporter.corpus(assembler(check("DRAFT-ZZ0001", SDTM_34)), LICENSE,
                        null, RuleIdMapPackaging.empty()));
        assertThrows(IOException.class, () -> PackageExporter.corpus(assembler(), LICENSE, null,
                RuleIdMapPackaging.empty()));
    }


    /**
     * Two packages whose file names coincide ({@code 3.4} and {@code 3-4} both encode as
     * {@code 3-4}) fail the corpus build with the export's {@code FILE_NAME_COLLISION} message —
     * never one file silently holding one triple's rules under a manifest naming it twice.
     */
    @Test
    void theCorpusBuildRefusesAFileNameCollision()
    {
        PackageAssembler a = assembler(check("CDISC-ZZ0001", SDTM_34),
                check("CDISC-ZZ0005", entry("SDTMIG", "3-4", "X")));
        IllegalStateException collision = assertThrows(IllegalStateException.class,
                () -> PackageExporter.corpus(a, LICENSE, null, RuleIdMapPackaging.empty()));
        assertEquals(
                "(SDTMIG, 3.4) and (SDTMIG, 3-4) of family CDISC are both stored as " + FILE_34,
                collision.getMessage());
    }


    /**
     * {@link PackageExporter#tree} is the corpus generator's writer step over given texts: every
     * given package is written; a manifest that is empty or names a package not given is refused.
     */
    @Test
    void theTreeOfGivenPackagesChecksTheManifest() throws IOException
    {
        PackageAssembler a = assembler(check("CDISC-ZZ0001", SDTM_34));
        String canonical = PackageAssembler.serialize(a.assemblePackage("CDISC", "SDTMIG", "3.4"));
        Map<String, String> packages = new LinkedHashMap<>();
        packages.put(FILE_34, canonical);
        packages.put("rules-extra.json", canonical);
        RulePackageManifest manifest = PackageManifestBuilder
                .manifest(List.of(PackageManifestBuilder.entry(new Triple("CDISC", "SDTMIG", "3.4"),
                        1, PackageFixtures.standards())), null);
        Tree tree = PackageExporter.tree(packages, manifest, LICENSE, RuleIdMapPackaging.empty());
        assertEquals(List.of(FILE_34, "rules-extra.json", "packages.json"),
                List.copyOf(tree.files().keySet()),
                "a given package outside the manifest is written");
        assertEquals(PACKAGE_34.formatted(""), tree.files().get(FILE_34));
        assertEquals(MANIFEST_34.formatted(""), tree.manifestText());
        assertThrows(UnsupportedOperationException.class, () -> tree.files().clear());

        IOException missing = assertThrows(IOException.class,
                () -> PackageExporter.tree(Map.of("rules-extra.json", canonical), manifest, LICENSE,
                        RuleIdMapPackaging.empty()));
        assertTrue(missing.getMessage().contains(FILE_34), missing.getMessage());
        assertThrows(IOException.class, () -> PackageExporter.tree(packages,
                new RulePackageManifest(List.of()), LICENSE, RuleIdMapPackaging.empty()));
    }


    /**
     * PK-C6: an export of a subset is one tree whose {@code packages.json} names exactly the
     * selected packages; each package's bytes are the corpus build's for that package.
     */
    @Test
    void aSubsetExportNamesExactlyTheSelectedPackages() throws IOException
    {
        PackageAssembler a = assembler(check("CDISC-ZZ0001", SDTM_34 + SDTM_33),
                check("FDA-ZZ0001", SDTM_34 + SDTM_33));
        Triple fda33 = new Triple("FDA", "SDTMIG", "3.3");
        Triple cdisc34 = new Triple("CDISC", "SDTMIG", "3.4");
        Export export = export(a, false, fda33, cdisc34, fda33);
        assertTrue(export.valid(), export.problems().toString());
        assertEquals(List.of(FILE_34, "rules-fda-sdtmig-3-3.json", "packages.json"),
                List.copyOf(export.tree().files().keySet()), "sorted by file, duplicates ignored");
        assertEquals(List.of(FILE_34, "rules-fda-sdtmig-3-3.json"),
                files(export.tree().manifest()));
        Trees corpus = PackageExporter.corpus(a, LICENSE, null, RuleIdMapPackaging.empty());
        for (String file : List.of(FILE_34, "rules-fda-sdtmig-3-3.json"))
        {
            assertEquals(corpus.full().files().get(file), export.tree().files().get(file), file);
        }
        assertEquals(
                PackageManifestBuilder.text(export.tree().manifest(), LICENSE, new TreeMap<>()),
                export.tree().manifestText());
        assertEquals(List.of(), export.excluded());
        assertTrue(export.parked().isEmpty());
    }


    /**
     * F-P2-1: one rule, one package per standard version, the versions differing only in the leg
     * {@code Scope} — each exported package carries its own version's node.
     */
    @Test
    void eachVersionsPackageCarriesItsOwnLegScope() throws IOException
    {
        PackageAssembler a = assembler(check("COREJ-SDTM-0001", """
                      - Name: "SDTMIG"
                        Version: "3.3"
                        Scope:
                          Domains:
                            Include:
                              - CM
                      - Name: "SDTMIG"
                        Version: "3.4"
                """));
        Export export = export(a, false, new Triple("COREJ", "SDTMIG", "3.3"),
                new Triple("COREJ", "SDTMIG", "3.4"));
        JsonNode v33 = JSON.readTree(export.tree().files().get("rules-corej-sdtmig-3-3.json"))
                .path("rules").path("COREJ-SDTM-0001");
        JsonNode v34 = JSON.readTree(export.tree().files().get("rules-corej-sdtmig-3-4.json"))
                .path("rules").path("COREJ-SDTM-0001");
        assertEquals("[\"CM\"]", v33.path("Scope").path("Domains").path("Include").toString());
        assertEquals("[\"AE\"]", v34.path("Scope").path("Domains").path("Include").toString());
        assertNotEquals(v33, v34);
    }


    /**
     * The release shape leaves an unreleased family's selected package out (listed); the
     * all-families shape keeps it; selecting only such a package in the release shape exports
     * nothing, and so does an empty selection.
     */
    @Test
    void theReleaseShapeExcludesTheUnreleasedFamilies() throws IOException
    {
        PackageAssembler a = assembler(check("CDISC-ZZ0001", SDTM_34),
                check("DRAFT-ZZ0001", SDTM_34));
        Triple draft = new Triple("DRAFT", "SDTMIG", "3.4");
        Triple cdisc = new Triple("CDISC", "SDTMIG", "3.4");
        Export release = export(a, false, draft, cdisc);
        assertTrue(release.valid(), release.problems().toString());
        assertEquals(List.of("rules-draft-sdtmig-3-4.json"), release.excluded());
        assertEquals(List.of(FILE_34), files(release.tree().manifest()));
        Export all = export(a, true, draft, cdisc);
        assertEquals(List.of(FILE_34, "rules-draft-sdtmig-3-4.json"), files(all.tree().manifest()));
        assertEquals(List.of(), all.excluded());

        Export onlyDraft = export(a, false, draft);
        assertEquals(List.of(PackageExporter.NOTHING_TO_EXPORT), codes(onlyDraft));
        assertTrue(onlyDraft.tree().files().isEmpty());
        assertNull(onlyDraft.tree().manifestText());
        assertEquals("no selected package is left to export",
                onlyDraft.problems().get(0).message());
        Export none = export(a, false);
        assertEquals(List.of(PackageExporter.NOTHING_TO_EXPORT), codes(none));
        assertEquals("no package is selected", none.problems().get(0).message());
        assertFalse(none.valid());
    }


    /**
     * Every refusal the corpus build raises comes back as a problem, the export still produced
     * where it can be: an unknown family, a package no rule names, a rule the per-rule assembly
     * refuses (left out of its package), two packages sharing a file name, a {@code Standards}
     * entry that names no package (a rule of a selected family only); and a parked rule naming a
     * selected package is listed.
     */
    @Test
    void theBuildsRefusalsAreCollected() throws IOException
    {
        PackageAssembler a = tolerant(check("CDISC-ZZ0001", SDTM_34),
                check("CDISC-ZZ0002", SDTM_34 + "      - Name: \"SDTMIG\"\n"),
                check("FDA-ZZ0002", SDTM_34 + "      - Version: \"3.4\"\n"),
                check("CDISC-ZZ0003", """
                              - Name: "SDTMIG"
                                Version: "3.4"
                                Scope:
                                  Domains:
                                    Include:
                                      - CM
                              - Name: "SDTMIG"
                                Version: "3.4"
                        """), check("CDISC-ZZ0004", "Not Executable", SDTM_34 + SDTM_33),
                check("XYZ-ZZ0001", SDTM_34), check("CDISC-ZZ0005", entry("SDTMIG", "3-4", "X")));
        Triple cdisc = new Triple("CDISC", "SDTMIG", "3.4");
        Export export = export(a, true, cdisc, new Triple("CDISC", "SDTMIG", "3-4"),
                new Triple("XYZ", "SDTMIG", "3.4"), new Triple("PMDA", "SDTMIG", "3.4"));
        assertFalse(export.valid());
        List<String> seen = new ArrayList<>();
        for (Problem p : export.problems())
        {
            seen.add(p.code() + " " + p.ruleId() + " " + p.file());
        }
        assertEquals(
                List.of("INCOMPLETE_STANDARDS CDISC-ZZ0002 null",
                        "FILE_NAME_COLLISION null rules-cdisc-sdtmig-3-4.json",
                        "UNKNOWN_PACKAGE null rules-pmda-sdtmig-3-4.json",
                        "UNKNOWN_FAMILY null rules-xyz-sdtmig-3-4.json",
                        "RULE_REFUSED CDISC-ZZ0003 rules-cdisc-sdtmig-3-4.json"),
                seen, "FDA-ZZ0002's refused entry is not reported: FDA is no selected family");
        assertTrue(export.problems().get(0).message().startsWith(
                "CDISC-ZZ0002: Standards[0].Standards[1] has Name \"SDTMIG\" and Version (none)"));
        assertTrue(export.problems().get(4).message().contains("CDISC-ZZ0003"),
                export.problems().get(4).message());
        RulePackageManifest manifest = export.tree().manifest();
        assertEquals(List.of(FILE_34, "rules-xyz-sdtmig-3-4.json"), files(manifest),
                "the colliding second package is not exported; the unknown family is (all families)");
        assertEquals(2, manifest.packages().get(0).ruleCount(), "the refused rule is left out");
        assertEquals(List.of("CDISC-ZZ0004"), List.copyOf(export.parked().keySet()));
        assertEquals(List.of(cdisc), export.parked().get("CDISC-ZZ0004"),
                "only the selected packages it names");
        assertEquals(List.of(PackageExporter.UNKNOWN_FAMILY),
                codes(export(tolerant(check("XYZ-ZZ0001", SDTM_34)), false,
                        new Triple("XYZ", "SDTMIG", "3.4"))).subList(0, 1));
    }


    /**
     * Each exported rule node equals the editor's per-rule packaging of the same rule
     * ({@link AuthoredRuleAssembler#packagedRuleNode}), and the written tree loads in the engine:
     * the manifest record, every package, no rule with a load error, the id-map rows.
     */
    @Test
    void theExportedTreeLoadsInTheEngine(@TempDir Path aDir) throws IOException
    {
        PackageAssembler a = assembler(check("CDISC-ZZ0001", SDTM_34 + SDTM_33),
                check("CDISC-ZZ0002", SDTM_34));
        Export export = PackageExporter.export(a, a.discoverPackages(), false, LICENSE, null,
                RuleIdMapPackaging.parse(REGISTER, "key\tvalue\nbaseline\tv1\n"));
        Path dir = write(export.tree(), aDir);
        RulePackageManifest manifest = RulePackageManifest.load(dir);
        assertEquals(export.tree().manifest().packages(), manifest.packages());
        assertEquals(List.of("CDISC-ZZ0009"), List.copyOf(manifest.ruleIdMap().keySet()));
        for (RulePackageManifest.Entry e : manifest.packages())
        {
            RulePackage pkg = RulePackageLoader.load(dir.resolve(e.file()));
            assertEquals(e.ruleCount(), pkg.getRules().size(), e.file());
            for (Map.Entry<String, Rule> rule : pkg.getRules().entrySet())
            {
                assertEquals(List.of(), rule.getValue().getLoadErrors(), rule.getKey());
                JsonNode exported = JSON.readTree(export.tree().files().get(e.file())).path("rules")
                        .path(rule.getKey());
                assertEquals(AuthoredRuleAssembler.packagedRuleNode(
                        AuthoredRuleAssembler.rebuildRule(a.checks().get(rule.getKey()), null,
                                e.standard(), e.version()),
                        rule.getKey()), exported, e.file() + " " + rule.getKey());
            }
            assertEquals(List.of("CDISC-ZZ0009"),
                    List.copyOf(RulePackageLoader.loadRuleIdMap(dir.resolve(e.file())).keySet()),
                    "both packages carry the survivor");
        }
    }


    private static List<String> files(RulePackageManifest aManifest)
    {
        return aManifest.packages().stream().map(RulePackageManifest.Entry::file).toList();
    }


    private static List<String> codes(Export anExport)
    {
        return anExport.problems().stream().map(Problem::code).toList();
    }


    private static Path write(Tree aTree, Path aDir) throws IOException
    {
        for (Map.Entry<String, String> f : aTree.files().entrySet())
        {
            Files.writeString(aDir.resolve(f.getKey()), f.getValue(), StandardCharsets.UTF_8);
        }
        return aDir;
    }

}
