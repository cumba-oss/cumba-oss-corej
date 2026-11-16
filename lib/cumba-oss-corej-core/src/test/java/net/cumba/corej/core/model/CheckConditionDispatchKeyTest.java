package net.cumba.corej.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

/**
 * {@link CheckConditionDeserializer#dispatchKey}: the condition keyword a node dispatches on, and
 * {@code null} — never an empty key — for a node that is no object or carries none.
 */
class CheckConditionDispatchKeyTest
{

    @Test
    void aNodeThatIsNoObjectHasNoDispatchKey() throws Exception
    {
        assertNull(CheckConditionDeserializer.dispatchKey(null));
        assertNull(CheckConditionDeserializer.dispatchKey(JsonNodeFactory.instance.textNode("x")));
        assertNull(CheckConditionDeserializer.dispatchKey(JsonNodeFactory.instance.arrayNode()));
        assertNull(CheckConditionDeserializer
                .dispatchKey(new ObjectMapper().readTree("{\"expresion\": \"A == 1\"}")));
        assertEquals("expression", CheckConditionDeserializer
                .dispatchKey(new ObjectMapper().readTree("{\"expression\": \"A == 1\"}")));
    }
}
