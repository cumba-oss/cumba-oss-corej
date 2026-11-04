package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-lf-output} LE2 / LE7: the {@code \n} printer keeps Jackson's default shape.
 */
class LfJsonTest
{

    @Test
    void theIndenterEndsLinesWithLf()
    {
        assertEquals("\n", LfJson.EOL);
        assertEquals("\n", LfJson.INDENTER.getEol());
        assertNotSame(LfJson.prettyPrinter(), LfJson.prettyPrinter(), "a fresh printer per call");
    }


    @Test
    void aNestedMapKeepsTheDefaultShapeWithLfLineEnds() throws JsonProcessingException
    {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("a", Map.of("b", 1));
        value.put("c", List.of(1, 2));
        assertEquals("{\n  \"a\" : {\n    \"b\" : 1\n  },\n  \"c\" : [ 1, 2 ]\n}",
                new ObjectMapper().writer(LfJson.prettyPrinter()).writeValueAsString(value));
        assertEquals("{\n  \"a\" : {\n    \"b\" : 1\n  },\n  \"c\" : [ 1, 2 ]\n}",
                new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT)
                        .setDefaultPrettyPrinter(LfJson.prettyPrinter()).writeValueAsString(value),
                "the INDENT_OUTPUT form the guard accepts gives the same bytes");
    }
}
