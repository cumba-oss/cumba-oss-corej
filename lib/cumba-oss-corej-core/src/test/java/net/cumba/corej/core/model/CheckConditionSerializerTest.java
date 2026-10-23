package net.cumba.corej.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.StringWriter;
import org.junit.jupiter.api.Test;

/**
 * {@link CheckConditionSerializer}: the exact JSON a condition tree writes. Each composite closes
 * its own object — a composite that left its object open would only show when a sibling follows it,
 * so every composite here stands before one.
 */
class CheckConditionSerializerTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void everyCompositeWritesAndClosesItsOwnObject() throws IOException
    {
        String json = "{\"all\":[{\"any\":[{\"expression\":\"A == 1\"},{\"not\":{\"expression\":"
                + "\"B == 2\"}}]},{\"all\":[{\"expression\":\"C == 3\"}]},{\"not\":{\"any\":"
                + "[{\"expression\":\"D == 4\"}]}},{\"expression\":\"E == 5\"}]}";
        CheckCondition condition = MAPPER.readValue(json, CheckCondition.class);
        assertEquals(json, MAPPER.writeValueAsString(condition));
    }


    /** A {@code null} condition (an absent member) writes a JSON null. */
    @Test
    void aNullConditionWritesNull() throws IOException
    {
        StringWriter out = new StringWriter();
        try (JsonGenerator gen = MAPPER.getFactory().createGenerator(out))
        {
            gen.writeStartArray();
            new CheckConditionSerializer().serialize(null, gen, MAPPER.getSerializerProvider());
            gen.writeString("next");
            gen.writeEndArray();
        }
        assertEquals("[null,\"next\"]", out.toString());
    }
}
