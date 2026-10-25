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


    /**
     * CB1 (CJ-2 B1, PLAN-bugfix-corej-test-strength-findings): a CHECK-LEVEL map bound straight to
     * {@link CheckCondition} — a direct binding (a tool, a round-trip writer's {@code treeToValue})
     * or an authored {@code Precondition} level map ({@code PreconditionDeserializer} hands its
     * node to the same binder) — is refused, naming the levels, and never binds as an all-null
     * leaf. Kills the {@code RuleCheckDeserializer.levelNames} survivors: an always-empty
     * {@code levelNames} lets the map fall through to "no condition key" instead.
     */
    @Test
    void aLevelMapBoundAsAConditionIsRefusedNamingItsLevels()
    {
        MismatchedInputException refused = assertThrows(MismatchedInputException.class,
                () -> MAPPER.readValue(
                        "{\"ERROR\": {\"expression\": \"A == 1\"},"
                                + " \"WARNING\": {\"expression\": \"B == 1\"}}",
                        CheckCondition.class));
        assertTrue(
                refused.getMessage()
                        .contains("check level(s) [ERROR, WARNING] cannot bind as a condition"),
                refused.getMessage());
    }
}
