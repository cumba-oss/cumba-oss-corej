package net.cumba.corej.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The edges of the {@code Check:} / {@code Precondition:} grammar that a rule file reaches only
 * through odd YAML: a JSON null, a scalar where a condition object belongs, a level holding a
 * scalar, a non-text {@code Message}. Each answers a carried grammar error (or the empty plain form
 * for a null), never an exception — asserted on the exact {@link RuleCheck} the dispatch returns,
 * through the parser-free {@link RuleCheckDeserializer#bind} and the
 * {@link PreconditionDeserializer} over a parser positioned on the value.
 */
class RuleCheckGrammarEdgesTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final RuleCheck ABSENT = new RuleCheck(null, null, null);

    private static DeserializationContext ctxt()
    {
        return MAPPER.getDeserializationContext();
    }


    private static RuleCheck bind(String json) throws IOException
    {
        return RuleCheckDeserializer.bind(MAPPER.readTree(json), ctxt());
    }


    private static RuleCheck invalid(String message)
    {
        return new RuleCheck(null, null, message);
    }


    @Test
    void aNullCheckIsThePlainAbsentForm() throws IOException
    {
        assertEquals(ABSENT, RuleCheckDeserializer.bind(NullNode.getInstance(), ctxt()));
        assertEquals(ABSENT, RuleCheckDeserializer.bind(null, ctxt()));
    }


    @Test
    void aScalarCheckIsAGrammarErrorNamingItsType() throws IOException
    {
        assertEquals(invalid(
                "Check must be an object (a condition, or a map of check levels), got" + " string"),
                bind("\"A == 1\""));
        assertEquals(invalid(
                "Check must be an object (a condition, or a map of check levels), got" + " array"),
                bind("[]"));
    }


    @Test
    void aLevelHoldingAScalarIsAGrammarError() throws IOException
    {
        assertEquals(invalid("Check level ERROR must hold a condition object (optionally carrying a"
                + " Message)"), bind("{\"ERROR\": \"A == 1\"}"));
    }


    @Test
    void aNonTextLevelMessageIsAGrammarError() throws IOException
    {
        assertEquals(invalid("Check level WARNING: Message must be a string"),
                bind("{\"WARNING\": {\"expression\": \"A == 1\", \"Message\": 5}}"));
    }


    /**
     * {@code levelNames}: the canonical authorable level keys of an object, in encounter order —
     * {@code NOTICE} (report-only), a non-canonical spelling and a plain key are none; a non-object
     * has none.
     */
    @Test
    void levelNamesAreTheCanonicalLevelKeysInOrder() throws IOException
    {
        assertEquals(List.of("WARNING", "ERROR", "INFO", "REJECT"),
                RuleCheckDeserializer.levelNames(MAPPER.readTree("{\"WARNING\": {}, \"expression\":"
                        + " \"x\", \"ERROR\": {}, \"NOTICE\": {}, \"Error\": {}, \"INFO\": {},"
                        + " \"REJECT\": {}}")));
        assertEquals(List.of(), RuleCheckDeserializer.levelNames(MAPPER.readTree("[\"ERROR\"]")));
        assertEquals(List.of(), RuleCheckDeserializer.levelNames(null));
    }


    private static RuleCheck precondition(String json) throws IOException
    {
        try (JsonParser p = MAPPER.createParser(json))
        {
            p.nextToken();
            return new PreconditionDeserializer().deserialize(p, ctxt());
        }
    }


    @Test
    void aNullPreconditionIsThePlainAbsentForm() throws IOException
    {
        assertEquals(ABSENT, precondition("null"));
    }


    @Test
    void aScalarPreconditionIsAGrammarErrorNamingItsType() throws IOException
    {
        assertEquals(invalid("Precondition must be a condition object, got string"),
                precondition("\"library_available()\""));
        assertEquals(invalid("Precondition must be a condition object, got number"),
                precondition("1"));
    }


    /** The control: a well-formed Precondition binds to its condition, no grammar error. */
    @Test
    void aConditionPreconditionBindsItsCondition() throws IOException
    {
        RuleCheck bound = precondition("{\"expression\": \"A == 1\"}");
        assertNull(bound.grammarError());
        assertEquals("A == 1", ((CheckConditionExpression) bound.single()).source());
    }
}
