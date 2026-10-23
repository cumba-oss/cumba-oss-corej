package net.cumba.corej.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@link MatchDataset#malformedKeyElementOf}: the first key element that is neither a column name
 * nor a usable {@code {left, right}} pair, described exactly as the load error states it.
 */
class MatchDatasetMalformedKeyElementTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static @Nullable String malformed(String json) throws IOException
    {
        return MatchDataset.malformedKeyElementOf(MAPPER.readTree(json));
    }


    @Test
    void aWellFormedListHasNoMalformedElement() throws IOException
    {
        assertNull(malformed("[\"USUBJID\", {\"left\": \"AESEQ\", \"right\": \"CMSEQ\"}]"));
        assertNull(malformed("[]"));
        assertNull(malformed("\"USUBJID\""), "not a list: the loader's other gates judge it");
        assertNull(MatchDataset.malformedKeyElementOf(null));
    }


    @Test
    void aScalarOrListElementIsNeitherANameNorAPair() throws IOException
    {
        assertEquals("element 1 is neither a column name nor a {left, right} pair",
                malformed("[\"USUBJID\", 1]"));
        assertEquals("element [\"A\"] is neither a column name nor a {left, right} pair",
                malformed("[[\"A\"]]"));
    }


    @Test
    void aPairMissingOrMistypingASideMustDeclareBoth() throws IOException
    {
        assertEquals("element {\"left\":\"A\"} must declare BOTH \"left\" and \"right\" as strings",
                malformed("[\"USUBJID\", {\"left\": \"A\"}]"));
        assertEquals("element {\"left\":\"A\",\"right\":2} must declare BOTH \"left\" and \"right\""
                + " as strings", malformed("[{\"left\": \"A\", \"right\": 2}]"));
    }
}
