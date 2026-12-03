package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.RulePackageManifest.Corpus;
import net.cumba.corej.core.RulePackageManifest.Entry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The manifest's corpus provenance ({@code PLAN-feature-rule-view-source-docs.md} RSD-C17, section
 * 5.2): written and read back when present; a manifest without it writes no {@code corpus} key
 * ({@code NON_NULL}); the constructors that predate it still compile and yield {@code null}; a
 * reader of the previous shape reads past it.
 */
class RulePackageManifestCorpusTest
{

    private static final Corpus CORPUS = new Corpus("0123456789abcdef0123456789abcdef01234567",
            "0.1.0-SNAPSHOT", "2026-12-03T06:11:01Z", false);

    private static List<Entry> entries()
    {
        return List.of(
                new Entry("rules-cdisc-sdtmig-3-4.json", "CDISC", "SDTMIG", "3.4", 1, List.of()));
    }


    @Test
    void aManifestWithCorpusRoundTrips(@TempDir Path aDir) throws IOException
    {
        new RulePackageManifest("rules-src", entries(), Map.of(), CORPUS).writeTo(aDir);
        String text = Files.readString(aDir.resolve(RulePackageManifest.FILE_NAME));
        assertTrue(text.contains("\"corpus\" : {"), text);
        assertTrue(text.contains("\"dirty\" : false"), text);
        assertEquals(CORPUS, RulePackageManifest.load(aDir).corpus());

        Corpus dirtyNoCommit = new Corpus(null, "0.1.0-SNAPSHOT", null, true);
        new RulePackageManifest("rules-src", entries()).withCorpus(dirtyNoCommit).writeTo(aDir);
        String partial = Files.readString(aDir.resolve(RulePackageManifest.FILE_NAME));
        assertFalse(partial.contains("\"commit\""), "a null text is not written: " + partial);
        assertEquals(dirtyNoCommit, RulePackageManifest.load(aDir).corpus());
    }


    @Test
    void aManifestWithoutCorpusWritesNoKeyAndReadsAsBefore(@TempDir Path aDir) throws IOException
    {
        new RulePackageManifest("rules-src", entries()).writeTo(aDir);
        String text = Files.readString(aDir.resolve(RulePackageManifest.FILE_NAME));
        assertFalse(text.contains("corpus"), "NON_NULL: " + text);
        assertNull(RulePackageManifest.load(aDir).corpus());
    }


    @Test
    void theConstructorsThatPredateTheKeyYieldNoCorpus()
    {
        assertNull(new RulePackageManifest(entries()).corpus());
        assertNull(new RulePackageManifest("rules-src", entries()).corpus());
        assertNull(new RulePackageManifest("rules-src", entries(), Map.of()).corpus());
        assertEquals(CORPUS, new RulePackageManifest(entries()).withCorpus(CORPUS).corpus());
    }

    /** The manifest record as it was before the key: what an older engine reads with. */
    private record PreviousShape(@JsonProperty("generatedFrom") String generatedFrom,
            @JsonProperty("packages") List<Entry> packages)
    {
    }

    @Test
    void aReaderOfThePreviousShapeReadsPastTheKey(@TempDir Path aDir) throws IOException
    {
        new RulePackageManifest("rules-src", entries(), Map.of(), CORPUS).writeTo(aDir);
        ObjectMapper older = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        PreviousShape read = older.readValue(aDir.resolve(RulePackageManifest.FILE_NAME).toFile(),
                PreviousShape.class);
        assertEquals("rules-src", read.generatedFrom());
        assertEquals(1, read.packages().size());
    }
}
