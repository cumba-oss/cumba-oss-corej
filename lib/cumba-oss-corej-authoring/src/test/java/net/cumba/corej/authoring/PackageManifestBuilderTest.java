package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import net.cumba.corej.authoring.PackageAssembler.Triple;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.corej.core.model.RuleIdMapRow;
import net.cumba.corej.core.model.StandardRef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link PackageManifestBuilder} ({@code PLAN-feature-rule-editor-packaging} P1): the entries, the
 * manifest record and its exact text with the three inputs — the licence section (first key), the
 * nullable corpus component (PK-C8: {@code null} ⇒ no key) and the shipped id-map rows (PK-C9: none
 * ⇒ no key, the text as it was; some ⇒ the last key). The record's own serialisation is pinned
 * against {@link RulePackageManifest#writeTo}'s file, so a writer change in the engine reds here.
 */
class PackageManifestBuilderTest
{

    private static final CorpusLicenseText LICENSE = new CorpusLicenseText(
            "Copyright (C) 2030 Example", "MIT");

    private static final RulePackageManifest.Corpus CORPUS = new RulePackageManifest.Corpus(
            "abc123", "1.0.0", "2030-01-01T00:00:00Z", false);

    private static final StandardRef SDTM = new StandardRef("sdtmig/3-4", StandardRef.Role.PRIMARY);

    private static RulePackageManifest.Entry entry(String aFamily, String aVersion, int aCount)
    {
        return PackageManifestBuilder.entry(new Triple(aFamily, "SDTMIG", aVersion), aCount,
                PackageFixtures.standards());
    }


    /**
     * {@link PackageManifestBuilder#json} is byte-for-byte the file {@code writeTo} writes, for
     * every shape a manifest takes: empty, entries with and without declared standards, every
     * corpus component (texts null or not), the record's own {@code ruleIdMap}.
     */
    @Test
    void theRecordsTextIsWhatWriteToWrites(@TempDir Path aDir) throws IOException
    {
        RuleIdMapRow row = new RuleIdMapRow();
        row.setSurvivor("T-0001");
        row.setMapClass("UNION");
        List<RulePackageManifest> shapes = new ArrayList<>();
        shapes.add(new RulePackageManifest(List.of()));
        shapes.add(PackageManifestBuilder.manifest(List.of(entry("CDISC", "3.4", 2),
                new RulePackageManifest.Entry("rules-x-y-1.json", "X", "Y", "1", 0, List.of())),
                null));
        shapes.add(PackageManifestBuilder.manifest(List.of(entry("CDISC", "3.4", 2)), CORPUS));
        shapes.add(new RulePackageManifest("rules-src", List.of())
                .withCorpus(new RulePackageManifest.Corpus(null, null, null, true)));
        shapes.add(new RulePackageManifest("g", List.of(entry("FDA", "3.3", 1)),
                Map.of("T-0002", row), CORPUS));
        int n = 0;
        for (RulePackageManifest m : shapes)
        {
            Path dir = Files.createDirectories(aDir.resolve("m" + n++));
            m.writeTo(dir);
            assertEquals(Files.readString(dir.resolve(RulePackageManifest.FILE_NAME),
                    StandardCharsets.UTF_8), PackageManifestBuilder.json(m), m.toString());
        }
    }


    /**
     * The manifest record: entries sorted by file (stable), generated from {@code rules-src}, the
     * corpus component as given — {@code null} writes no {@code corpus} key; the entries' declared
     * standards from the map, absent for an undeclared standard.
     */
    @Test
    void theManifestSortsItsEntriesAndCarriesTheCorpusComponentAsGiven() throws IOException
    {
        RulePackageManifest.Entry b = entry("FDA", "3.4", 1);
        RulePackageManifest.Entry a = entry("CDISC", "3.4", 2);
        List<RulePackageManifest.Entry> given = new ArrayList<>(List.of(b, a));
        RulePackageManifest without = PackageManifestBuilder.manifest(given, null);
        assertEquals(List.of(b, a), given, "the caller's list is not sorted in place");
        assertEquals(List.of(a, b), without.packages());
        assertEquals("rules-src", without.generatedFrom());
        assertNull(without.corpus());
        assertFalse(PackageManifestBuilder.json(without).contains("\"corpus\""), "no key");
        RulePackageManifest with = PackageManifestBuilder.manifest(given, CORPUS);
        assertEquals(CORPUS, with.corpus());
        assertEquals(List.of(SDTM), a.standards());
        assertEquals(
                new RulePackageManifest.Entry("rules-cdisc-sendig-3-1.json", "CDISC", "SENDIG",
                        "3.1", 4, List.of()),
                PackageManifestBuilder.entry(new Triple("CDISC", "SENDIG", "3.1"), 4,
                        PackageFixtures.standards()));
        assertEquals(
                new RulePackageManifest.Entry("rules-cdisc-sendig-3-1.json", "CDISC", "SENDIG",
                        "3.1", 4, List.of(SDTM)),
                PackageManifestBuilder.entry(new Triple("CDISC", "SENDIG", "3.1"), 4,
                        List.of(SDTM)));
    }


    /**
     * The exact text: the licence first, the record's keys, the corpus component, the id-map rows
     * last — and without rows and corpus exactly the licensed record.
     */
    @Test
    void theTextPutsTheLicenceFirstAndTheIdMapLast() throws IOException
    {
        RulePackageManifest manifest = PackageManifestBuilder
                .manifest(List.of(entry("CDISC", "3.4", 2)), CORPUS);
        SortedMap<String, ObjectNode> rows = new TreeMap<>();
        ObjectNode row = new ObjectMapper().createObjectNode();
        row.put("survivor", "CDISC-ZZ0001");
        row.put("class", "UNION");
        row.putObject("scope").putObject("Domains").putArray("Include").add("CM");
        rows.put("CDISC-ZZ0009", row);
        ObjectNode before = row.deepCopy();
        String text = PackageManifestBuilder.text(manifest, LICENSE, rows);
        assertEquals("""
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
                    "ruleCount" : 2,
                    "standards" : [ {
                      "id" : "sdtmig/3-4",
                      "role" : "primary"
                    } ]
                  } ],
                  "corpus" : {
                    "commit" : "abc123",
                    "version" : "1.0.0",
                    "commitTime" : "2030-01-01T00:00:00Z",
                    "dirty" : false
                  },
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
                  }
                }
                """, text);
        assertEquals(before, row, "the row is copied, never changed");
        RulePackageManifest plain = PackageManifestBuilder
                .manifest(List.of(entry("CDISC", "3.4", 2)), null);
        assertEquals(LICENSE.withLicense(PackageManifestBuilder.json(plain)),
                PackageManifestBuilder.text(plain, LICENSE, new TreeMap<>()),
                "no corpus, no rows: the licensed record, nothing else");
    }
}
