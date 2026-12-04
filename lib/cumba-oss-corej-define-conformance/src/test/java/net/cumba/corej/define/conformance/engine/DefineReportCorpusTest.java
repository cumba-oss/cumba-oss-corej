package net.cumba.corej.define.conformance.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import net.cumba.corej.define.conformance.rule.DefineRulePackageManifest;
import net.cumba.corej.define.conformance.rule.DefineRulePackageManifest.Corpus;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The Define-XML side of {@code PLAN-feature-rule-view-source-docs.md} RSD-C17: the manifest's
 * {@code corpus} reads back (and a manifest without it reads as before, the 2-argument constructor
 * yields none); a run over a corpus whose manifest carries it records it in the report, and the
 * report's JSON header names {@code rulesCorpusCommit} / {@code rulesCorpusVersion} (and
 * {@code rulesCorpusDirty} only when true) iff it is present.
 */
class DefineReportCorpusTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Corpus CORPUS = new Corpus("0123456789abcdef0123456789abcdef01234567",
            "0.1.0-SNAPSHOT", "2026-12-03T06:11:01Z", false);

    private static final String DEFINE_21 = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3"
                 xmlns:def="http://www.cdisc.org/ns/def/v2.1" FileOID="F1" ODMVersion="1.3.2">
              <Study OID="S1">
                <MetaDataVersion OID="M1" Name="m" def:DefineVersion="2.1.0"/>
              </Study>
            </ODM>
            """;

    /** The manifest as the corpus generator writes it: Jackson, NON_NULL. */
    private static String manifestText(@Nullable Corpus aCorpus) throws IOException
    {
        ObjectMapper writer = JsonMapper
                .builder().defaultPropertyInclusion(JsonInclude.Value
                        .construct(JsonInclude.Include.NON_NULL, JsonInclude.Include.NON_NULL))
                .build();
        return writer
                .writeValueAsString(
                        new DefineRulePackageManifest("test",
                                List.of(new DefineRulePackageManifest.Entry(
                                        "rules-define-cdisc-2-1.json", "CDISC", "2.1", 1)),
                                aCorpus));
    }


    private static Path corpus(Path aDir, @Nullable Corpus aCorpus) throws IOException
    {
        Path dir = Files.createDirectories(aDir.resolve("rules-define"));
        Files.writeString(dir.resolve("rules-define-cdisc-2-1.json"),
                """
                        { "family" : "CDISC", "version" : "2.1", "rules" : { "DEFINE-XML-0001" : {
                          "Rule_Id" : "DEFINE-XML-0001", "Rule_Set" : "CDISC", "Element" : "ODM",
                          "Applicable_Versions" : [ "2.1" ], "Plain_Text_Rule" : "text",
                          "Message" : "message", "Check" : { "kind" : "exists", "target" : "@FileOID" } } } }
                        """,
                StandardCharsets.UTF_8);
        Files.writeString(dir.resolve(DefineRulePackageManifest.FILE_NAME), manifestText(aCorpus),
                StandardCharsets.UTF_8);
        return dir;
    }


    private static DefineConformanceReport run(Path aDir, Path aCorpus) throws IOException
    {
        Path xml = aDir.resolve("d.xml");
        Files.writeString(xml, DEFINE_21, StandardCharsets.UTF_8);
        return new DefineConformanceEngine()
                .validate(DefineConformanceInput.builder(xml).useDefaultSubmissionFolder(false)
                        .rulesDir(aCorpus).families(List.of("CDISC")).build());
    }


    @Test
    void theManifestReadsItsCorpusBackAndWritesNoneWithout(@TempDir Path aDir) throws IOException
    {
        assertEquals(CORPUS, DefineRulePackageManifest.load(corpus(aDir, CORPUS)).corpus());
        assertFalse(manifestText(null).contains("corpus"), manifestText(null));
        assertNull(new DefineRulePackageManifest("x", List.of()).corpus());
    }


    /** Q11 review L1-4: no {@code dirty} key reads as unknown, and is written back as none. */
    @Test
    void anUnknownTreeStateIsNoKeyAndReadsAsUnknown(@TempDir Path aDir) throws IOException
    {
        Path dir = corpus(aDir, CORPUS);
        Files.writeString(dir.resolve(DefineRulePackageManifest.FILE_NAME),
                manifestText(CORPUS).replace(",\"dirty\":false", ""), StandardCharsets.UTF_8);
        Corpus unknown = DefineRulePackageManifest.load(dir).corpus();
        assertNotNull(unknown);
        Object dirty = unknown.dirty();
        assertNull(dirty, "unknown, not false");
        assertFalse(manifestText(unknown).contains("dirty"), manifestText(unknown));
        assertFalse(written(aDir, unknown).has("rulesCorpusDirty"), "unknown is not dirty");
    }


    @Test
    void aRunRecordsTheCorpusItsManifestCarries(@TempDir Path aDir) throws IOException
    {
        assertEquals(CORPUS, run(aDir, corpus(aDir.resolve("a"), CORPUS)).corpus());
        assertNull(run(aDir, corpus(aDir.resolve("b"), null)).corpus());
    }


    private static JsonNode written(Path aDir, @Nullable Corpus aCorpus) throws IOException
    {
        Path out = aDir.resolve("report-" + System.nanoTime() + ".json");
        JsonReportWriter.write(new DefineConformanceReport("/tmp/define.xml", "2.1",
                Instant.parse("2026-07-03T12:00:00Z"), List.of(), List.of(), aCorpus), out);
        return MAPPER.readTree(out.toFile());
    }


    @Test
    void theJsonHeaderNamesTheCorpusIffPresent(@TempDir Path aDir) throws IOException
    {
        JsonNode with = written(aDir, CORPUS);
        assertEquals(CORPUS.commit(), with.get("rulesCorpusCommit").asText());
        assertEquals(CORPUS.version(), with.get("rulesCorpusVersion").asText());
        assertFalse(with.has("rulesCorpusDirty"), "only when dirty");

        assertTrue(written(aDir, new Corpus(null, "v", null, true)).get("rulesCorpusDirty")
                .asBoolean());

        JsonNode without = written(aDir, null);
        assertFalse(without.has("rulesCorpusCommit") || without.has("rulesCorpusVersion"),
                without.toString());
    }
}
