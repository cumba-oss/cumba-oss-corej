package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@link RuleContentHash} ({@code PLAN-feature-rule-view-source-docs.md} RSD-C17, section 5.2): the
 * hash is SHA-256 over the canonical JSON of a package entry — key order and whitespace do not move
 * it, a value does; the per-package map is keyed by the entry's id, whole.
 */
class RuleContentHashTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode json(String aText) throws IOException
    {
        return MAPPER.readTree(aText);
    }


    private static String sha256(String aText) throws NoSuchAlgorithmException
    {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(aText.getBytes(StandardCharsets.UTF_8)));
    }


    @Test
    void theCanonicalFormSortsKeysAtEveryDepthAndDropsWhitespace() throws IOException
    {
        JsonNode node = json("""
                { "b" : [ 2, {"z": true, "a": null} ], "a" : { "y": "é\\"", "x": 1.5 } }""");
        assertEquals("{\"a\":{\"x\":1.5,\"y\":\"é\\\"\"},\"b\":[2,{\"a\":null,\"z\":true}]}",
                RuleContentHash.canonicalJson(node));
    }


    @Test
    void theHashIsSha256OfTheCanonicalUtf8Text() throws Exception
    {
        JsonNode node = json("{\"Core\": {\"Id\": \"X-1\"}, \"Check\": {\"expression\": \"a\"}}");
        String hash = RuleContentHash.of(node);
        assertEquals(sha256("{\"Check\":{\"expression\":\"a\"},\"Core\":{\"Id\":\"X-1\"}}"), hash);
        assertTrue(hash.matches("[0-9a-f]{64}"), hash);
    }


    @Test
    void keyOrderAndIndentationDoNotMoveTheHashAValueDoes() throws IOException
    {
        String one = RuleContentHash.of(json("{\"a\": 1, \"b\": [\"x\", \"y\"]}"));
        String two = RuleContentHash.of(json("{\n  \"b\" : [ \"x\", \"y\" ],\n  \"a\" : 1\n}"));
        assertEquals(one, two);
        assertNotEquals(one, RuleContentHash.of(json("{\"a\": 2, \"b\": [\"x\", \"y\"]}")));
        assertNotEquals(one, RuleContentHash.of(json("{\"a\": 1, \"b\": [\"y\", \"x\"]}")),
                "array order is content");
    }


    @Test
    void aPackageHashesEachRuleUnderItsOwnWholeId() throws IOException
    {
        byte[] pkg = """
                {"standards": [], "rules": {
                  "CDISC-AD0040": {"Core": {"Id": "CDISC-AD0040"}, "Check": {"expression": "a"}},
                  "CDISC-AD0040-A": {"Core": {"Id": "CDISC-AD0040-A"}, "Check": {"expression": "a"}}
                }}""".getBytes(StandardCharsets.UTF_8);
        Map<String, String> hashes = RuleContentHash.ofPackage(pkg);
        assertEquals(List.of("CDISC-AD0040", "CDISC-AD0040-A"), List.copyOf(hashes.keySet()));
        assertEquals(RuleContentHash.of(json(
                "{\"Core\": {\"Id\": \"CDISC-AD0040-A\"}, \"Check\": {\"expression\": \"a\"}}")),
                hashes.get("CDISC-AD0040-A"));
        assertNotEquals(hashes.get("CDISC-AD0040"), hashes.get("CDISC-AD0040-A"),
                "the sibling hashes its own entry");
        assertEquals(Map.of(),
                RuleContentHash.ofPackage("{\"standards\": []}".getBytes(StandardCharsets.UTF_8)));
    }
}
