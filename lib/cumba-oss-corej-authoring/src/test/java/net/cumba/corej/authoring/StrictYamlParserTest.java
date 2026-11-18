package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.io.ContentReference;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link StrictYamlParser}: the duplicate-key and alias refusals on the token stream, where they
 * are raised, and that no {@code next…} route of the parser bypasses them
 * ({@code PLAN-feature-rule-editor-extras} RX3).
 */
class StrictYamlParserTest
{

    private static final YAMLFactory FACTORY = new YAMLFactory();

    private static StrictYamlParser parser(String aYaml) throws IOException
    {
        return new StrictYamlParser(FACTORY.createParser(aYaml), aYaml);
    }


    /** Reads every token through {@link StrictYamlParser#nextToken}; answers how many it read. */
    private static int drain(String aYaml) throws IOException
    {
        int tokens = 0;
        try (StrictYamlParser p = parser(aYaml))
        {
            while (p.nextToken() != null)
            {
                tokens++;
            }
        }
        return tokens;
    }


    private static YamlStrictnessException refusal(String aYaml)
    {
        return assertThrows(YamlStrictnessException.class, () -> drain(aYaml));
    }


    @Test
    void aNestedDuplicateKeyIsRefusedAtTheSecondKey()
    {
        YamlStrictnessException e = refusal("a: 1\nb:\n  c: 2\n  c: 3\n");
        assertEquals(AuthoredRuleAssembler.DUPLICATE_KEY, e.code());
        assertEquals(List.of("b", "c"), e.path());
        assertEquals(4, e.getLocation().getLineNr());
        assertEquals(3, e.getLocation().getColumnNr());
        assertEquals(1, e.length());
        assertEquals("duplicate key 'c' under /b (the YAML reader would keep only the last value)",
                e.getOriginalMessage());
    }


    @Test
    void aTopLevelDuplicateIsNamedAsSuch()
    {
        YamlStrictnessException e = refusal("Check: 1\nOther: 2\nCheck: 3\n");
        assertEquals(List.of("Check"), e.path());
        assertEquals(3, e.getLocation().getLineNr());
        assertEquals(5, e.length());
        assertTrue(e.getOriginalMessage().contains("'Check' at the top level"),
                e.getOriginalMessage());
    }


    @Test
    void aDuplicateInsideASequenceItemCarriesTheIndex()
    {
        YamlStrictnessException e = refusal("list:\n- x: 1\n- y: 1\n  y: 2\n");
        assertEquals(List.of("list", "1", "y"), e.path());
        YamlStrictnessException flow = refusal("a: {k: 1, k: 2}\n");
        assertEquals(List.of("a", "k"), flow.path());
        assertEquals(11, flow.getLocation().getColumnNr());
    }


    @Test
    void theSameKeyInSiblingMappingsIsNoDuplicate() throws IOException
    {
        assertEquals(25, drain("a:\n  k: 1\nb:\n  k: 2\nlist:\n- k: 1\n- k: 2\nk: 3\n"));
        // a key reused after its mapping closed, at an outer level
        assertEquals(12, drain("outer:\n  inner:\n    k: 1\n  k: 2\n"));
    }


    @Test
    void anAliasIsRefusedWhereverItStands()
    {
        YamlStrictnessException e = refusal("x: &q 1\ny: *q\n");
        assertEquals(AuthoredRuleAssembler.ALIAS_UNSUPPORTED, e.code());
        assertEquals(List.of("y"), e.path());
        assertEquals(2, e.getLocation().getLineNr());
        assertEquals(4, e.getLocation().getColumnNr(), "the '*'");
        assertEquals(2, e.length(), "'*q'");
        assertEquals("YAML alias '*q' at /y: aliases are not supported (the reader would take the"
                + " anchor's name \"q\" as the value)", e.getOriginalMessage());

        YamlStrictnessException item = refusal("base: &b {k: 1}\nlist:\n- *b\n");
        assertEquals(List.of("list", "0"), item.path());
    }


    @Test
    void anAnchorNoAliasUsesIsInert() throws IOException
    {
        assertEquals(14, drain("x: &q 1\ny: &m {k: 1}\nz: &s [1, 2]\n"));
    }


    /**
     * {@link com.fasterxml.jackson.core.util.JsonParserDelegate} forwards {@code nextValue} and
     * {@code skipChildren} straight to the YAML parser; both are routed through the checks here.
     */
    @Test
    void noNextRouteBypassesTheChecks() throws IOException
    {
        assertThrows(YamlStrictnessException.class, () ->
        {
            try (StrictYamlParser p = parser("a: 1\na: 2\n"))
            {
                assertEquals(JsonToken.START_OBJECT, p.nextValue());
                assertEquals(JsonToken.VALUE_NUMBER_INT, p.nextValue(), "skips the key 'a'");
                p.nextValue();
            }
        });
        assertThrows(YamlStrictnessException.class, () ->
        {
            try (StrictYamlParser p = parser("a:\n  k: 1\n  k: 2\n"))
            {
                assertEquals(JsonToken.START_OBJECT, p.nextToken());
                p.skipChildren();
            }
        });
        assertThrows(YamlStrictnessException.class, () ->
        {
            try (StrictYamlParser p = parser("a: 1\nb: *x\n"))
            {
                assertEquals(JsonToken.START_OBJECT, p.nextToken());
                assertEquals("a", p.nextFieldName());
                assertEquals(JsonToken.VALUE_NUMBER_INT, p.nextToken());
                assertEquals("b", p.nextFieldName());
                p.nextTextValue();
            }
        });
        try (StrictYamlParser p = parser("a: [1, {b: 2}]\nc: 3\n"))
        {
            p.nextToken();
            p.nextToken();
            p.nextToken();
            assertEquals(JsonToken.START_ARRAY, p.currentToken());
            assertSame(p, p.skipChildren(), "skipping a sequence answers the parser itself");
            assertEquals(JsonToken.END_ARRAY, p.currentToken());
            assertEquals(JsonToken.FIELD_NAME, p.nextToken());
            assertEquals("c", p.currentName());
            assertEquals(JsonToken.VALUE_NUMBER_INT, p.nextToken());
            assertEquals(p, p.skipChildren(), "a scalar has no children");
        }
    }


    /**
     * RV-O12-M-A L3: a quoted key's range spans the key as written, quotes and escapes included.
     */
    @Test
    void aQuotedDuplicateKeyIsRangedAsWritten()
    {
        assertEquals(7, refusal("\"Check\": 1\n\"Check\": 2\n").length());
        assertEquals(6, refusal("'a''b': 1\n'a''b': 2\n").length(), "'a''b'");
        assertEquals(6, refusal("\"a\\\"b\": 1\n\"a\\\"b\": 2\n").length(), "\"a\\\"b\"");
        YamlStrictnessException flow = refusal("m: {\"k\": 1, \"k\": 2}\n");
        assertEquals(3, flow.length());
        assertEquals(List.of("m", "k"), flow.path());
        assertEquals(1, refusal("a: 1\na: 2\n").length(), "a plain key is its text");
    }


    /**
     * An explicit key ({@code ? }) may end its line on its closing quote, or not close on its line
     * at all: the first is ranged as written, the second (a multi-line key) falls back to its text.
     */
    @Test
    void anExplicitQuotedKeyIsRangedOnItsOwnLine()
    {
        assertEquals(3, refusal("? 'a'\n: 1\n? 'a'\n: 2\n").length(),
                "a single-quoted key closing at the line's end");
        assertEquals(3, refusal("? \"a\"\n: 1\n? \"a\"\n: 2\n").length(),
                "a double-quoted key closing at the line's end");
        YamlStrictnessException e = refusal("? \"a\n  b\"\n: 1\n? \"a\n  b\"\n: 2\n");
        assertEquals(List.of("a b"), e.path());
        assertEquals(3, e.length(), "a key that does not close on its line is its text");
        assertEquals(3, refusal("? 'a\n  b'\n: 1\n? 'a\n  b'\n: 2\n").length(),
                "single-quoted, over two lines");
    }


    /**
     * {@link StrictYamlParser#keyLength}'s range guard (UNREACHABLE-AUDIT group 2): the parser's
     * own locations always lie inside the text, so a location outside it is a broken promise of the
     * YAML reader — answered with the key's text length, never an index error. Each bound is probed
     * at its edge; the in-range control reads the quoted key as written.
     */
    @Test
    void aKeyLocationOutsideTheTextFallsBackToTheKeyText() throws IOException
    {
        String yaml = "\"ab\": 1\n";
        try (StrictYamlParser p = parser(yaml))
        {
            assertEquals(4, p.keyLength(at(1, 1), "ab"), "in range: the quoted key as written");
            assertEquals(2, p.keyLength(at(0, 1), "ab"), "a line before the first");
            assertEquals(2, p.keyLength(at(3, 1), "ab"), "a line past the last");
            assertEquals(2, p.keyLength(at(1, 0), "ab"), "a column before the first");
            assertEquals(2, p.keyLength(at(1, 8), "ab"), "a column at the line's end");
        }
    }


    private static JsonLocation at(int aLine, int aColumn)
    {
        return new JsonLocation(ContentReference.unknown(), -1L, aLine, aColumn);
    }
}
