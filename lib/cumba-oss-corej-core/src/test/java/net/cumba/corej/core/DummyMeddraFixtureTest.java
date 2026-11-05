package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import net.cumba.datatable.dictionary.convert.MedDraConverter;
import net.cumba.datatable.dictionary.house.ValueMapDictionary;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-meddra-code-term-pairs}: the engine's dummy {@code dictionaries/meddra.json} is the
 * {@link MedDraConverter} output of the synthetic distribution under
 * {@code src/test/resources/net/cumba/corej/core/dictionaries/meddra-dummy/} (with the installer's
 * {@code type} and {@code house_format} 3 header fields — the LLT level, each LLT under its one PT,
 * PLAN-engine-corpus-unowned-gaps UG-5), never hand-written: until the plan it was a hand-written
 * house-format-1 file in shapes the converter never writes (a PT without an HLT, an HLT without a
 * code, no code levels in {@code hierarchy_by_level}). Run with
 * {@code -Dcorej.regenerateDummyMeddra=true} to rewrite the fixture from the distribution.
 */
class DummyMeddraFixtureTest
{

    private static final Path DISTRIBUTION = Paths
            .get("src/test/resources/net/cumba/corej/core/dictionaries/meddra-dummy");

    private static final Path FIXTURE = Paths.get("dictionaries/meddra.json");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void theDummyMeddraIsTheConverterOutputOfTheSyntheticDistribution() throws IOException
    {
        ObjectNode expected = MAPPER.createObjectNode();
        expected.put("type", "meddra");
        expected.put(ValueMapDictionary.HOUSE_FORMAT, ValueMapDictionary.HOUSE_FORMAT_3);
        expected.setAll(new MedDraConverter().convert(DISTRIBUTION));
        if (Boolean.getBoolean("corej.regenerateDummyMeddra"))
        {
            Files.writeString(FIXTURE,
                    MAPPER.copy().enable(SerializationFeature.INDENT_OUTPUT)
                            .setDefaultPrettyPrinter(LfJson.prettyPrinter())
                            .writeValueAsString(expected) + "\n",
                    StandardCharsets.UTF_8);
        }
        JsonNode actual = MAPPER.readTree(FIXTURE.toFile());
        assertEquals(expected, actual, "dictionaries/meddra.json is not the converter output of "
                + DISTRIBUTION + " — regenerate it (see the README there)");
        assertFalse(actual.at("/decodes/PTCD").isEmpty(), "the pair level carries decodes");
        assertEquals("Headache",
                actual.at("/hierarchy_by_level/LLT/Tension headache/PT/0").asText(),
                "a non-self LLT names its PT (UG-5): an LLT written under itself is told apart");
        assertEquals("Nausea", actual.at("/hierarchy_by_level/LLT/Upset stomach/PT/0").asText(),
                "the cross-level name: the LLT Upset stomach is not the PT Upset stomach");
        assertTrue(actual.at("/pairs").isMissingNode(),
                "MedDRA pairs live in decodes, never in pairs (the cross-level hazard)");
    }
}
