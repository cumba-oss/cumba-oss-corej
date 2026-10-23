package net.cumba.corej.core.model;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import org.junit.jupiter.api.Test;

/**
 * {@link CheckConditionDeserializer}'s own defence for a DIRECT binding of a condition (a tool or a
 * corpus writer binding a {@code Check} subtree to {@link CheckCondition}): a key beside the
 * dispatch key is refused, each stray key named in quotes.
 */
class CheckConditionDeserializerTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void aStrayKeyBesideTheDispatchKeyIsRefusedNamingEachKeyQuoted()
    {
        MismatchedInputException refused = assertThrows(MismatchedInputException.class,
                () -> MAPPER.readValue(
                        "{\"expression\": \"AESEV == 1\", \"Mesage\": \"m\", \"X\": 1}",
                        CheckCondition.class));
        assertTrue(
                refused.getMessage().contains(
                        "unknown key(s) 'Mesage', 'X' beside 'expression' in a condition"),
                refused.getMessage());
    }


    @Test
    void aStrayKeyInsideACompositeMemberIsRefusedToo()
    {
        MismatchedInputException refused = assertThrows(MismatchedInputException.class,
                () -> MAPPER.readValue(
                        "{\"all\": [{\"not\": {\"expression\": \"A == 1\"}, \"Extra\": true}]}",
                        CheckCondition.class));
        assertTrue(refused.getMessage().contains("unknown key(s) 'Extra' beside 'not'"),
                refused.getMessage());
    }
}
