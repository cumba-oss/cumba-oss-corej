package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

/** {@link ReleaseShapeTrimmer}: the released shape of a package node, input untouched. */
class ReleaseShapeTrimmerTest
{

    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode json(String aText) throws Exception
    {
        return JSON.readTree(aText.replace('\'', '"'));
    }


    @Test
    void aNodeWithoutRulesIsCopiedAsIs() throws Exception
    {
        assertNull(ReleaseShapeTrimmer.trim(null));
        for (String text : new String[]
        {
                "['x']", "{'a': 1}", "{'rules': [1]}", "{'rules': null}"
        })
        {
            JsonNode in = json(text);
            JsonNode out = ReleaseShapeTrimmer.trim(in);
            assertEquals(in, out, text);
            assertNotSame(in, out, text);
        }
    }


    @Test
    void authoritiesCollapseToTheirRuleIdsAndAuthoringKeysAreDropped() throws Exception
    {
        JsonNode in = json("""
                {'other': 1, 'rules': {
                  'R1': {'Source': 's', 'Source_Proposed': 'p', 'Keep': 1, 'Authorities': [
                    {'Organization': 'CDISC', 'Standards': [
                      {'Name': 'SDTMIG', 'References': [
                        {'Rule_Identifier': {'Id': 'CG0001'}},
                        {'Rule_Identifier': {'Id': 'CG0002'}},
                        {'Rule_Identifier': {'Id': 7}},
                        {'Rule_Identifier': {}},
                        {'Origin': 'no identifier'}]},
                      {'Name': 'no references'},
                      {'Name': 'references not a list', 'References': 'x'},
                      {'References': [{'Rule_Identifier': {'Id': 'CG0001'}}]}]},
                    {'Standards': 'not a list'},
                    'not an object']
                  },
                  'R2': {'Authorities': {'not': 'a list'}},
                  'R3': 'not a rule'
                }}
                """);
        JsonNode before = in.deepCopy();
        assertEquals(json("""
                {'other': 1, 'rules': {
                  'R1': {'Keep': 1, 'Authorities': [
                    {'Organization': 'CDISC', 'Rule_Ids': ['CG0001', 'CG0002']},
                    {'Organization': null, 'Rule_Ids': []},
                    'not an object']},
                  'R2': {'Authorities': {'not': 'a list'}},
                  'R3': 'not a rule'
                }}
                """), ReleaseShapeTrimmer.trim(in));
        assertEquals(before, in, "the input is not mutated");
    }


    /** A released package trims to itself: flat ids are kept, a non-text one dropped. */
    @Test
    void trimmingTheReleasedShapeAgainIsIdempotent() throws Exception
    {
        JsonNode released = json("""
                {'rules': {'R1': {'Authorities': [
                  {'Organization': 'FDA', 'Rule_Ids': ['FDA0001', 3, 'FDA0001', 'FDA0002']},
                  {'Organization': 'PMDA', 'Rule_Ids': 'not a list'}]}}}
                """);
        assertEquals(json("""
                {'rules': {'R1': {'Authorities': [
                  {'Organization': 'FDA', 'Rule_Ids': ['FDA0001', 'FDA0002']},
                  {'Organization': 'PMDA', 'Rule_Ids': []}]}}}
                """), ReleaseShapeTrimmer.trim(released));
    }
}
