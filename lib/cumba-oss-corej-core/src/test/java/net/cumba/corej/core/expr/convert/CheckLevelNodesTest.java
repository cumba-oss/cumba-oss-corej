package net.cumba.corej.core.expr.convert;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import org.junit.jupiter.api.Test;

/**
 * {@link CheckLevelNodes#isLevelMap}: the offline pipeline's two-way {@code Check:} dispatch — a
 * level map is a non-empty object whose keys are ALL authorable ladder levels; everything else is
 * the plain branch. Called by the authoring converter and the corpus tools, not only by
 * {@code RulePackageExpressionJson}.
 */
class CheckLevelNodesTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode json(String text) throws IOException
    {
        return MAPPER.readTree(text);
    }


    @Test
    void aNonEmptyObjectOfLadderLevelsIsALevelMap() throws IOException
    {
        assertTrue(CheckLevelNodes.isLevelMap(json("{\"ERROR\": {\"expression\": \"A == 1\"}}")));
        assertTrue(
                CheckLevelNodes.isLevelMap(json(
                        "{\"REJECT\": {}, \"ERROR\": {}," + " \"WARNING\": {}, \"INFO\": {}}")),
                "every authorable level, strictest first");
    }


    @Test
    void anythingElseIsThePlainBranch() throws IOException
    {
        assertFalse(CheckLevelNodes.isLevelMap(null), "no node");
        assertFalse(CheckLevelNodes.isLevelMap(json("[{\"ERROR\": {}}]")), "not an object");
        assertFalse(CheckLevelNodes.isLevelMap(json("\"ERROR\"")), "a scalar");
        assertFalse(CheckLevelNodes.isLevelMap(json("{}")), "an empty object");
        assertFalse(CheckLevelNodes.isLevelMap(json("{\"expression\": \"A == 1\"}")),
                "a plain condition");
        assertFalse(CheckLevelNodes.isLevelMap(json("{\"ERROR\": {}, \"all\": []}")),
                "a mixed map: a level beside a condition key");
        assertFalse(CheckLevelNodes.isLevelMap(json("{\"all\": [], \"ERROR\": {}}")),
                "a mixed map, the level last");
        assertFalse(CheckLevelNodes.isLevelMap(json("{\"NOTICE\": {}}")),
                "the report-only NOTICE is no authorable level");
        assertFalse(CheckLevelNodes.isLevelMap(json("{\"error\": {}}")),
                "level names are the ladder's spelling");
    }
}
