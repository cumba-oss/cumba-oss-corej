package net.cumba.corej.core;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * A rule's <b>content hash</b>: SHA-256 over the canonical JSON of the rule's entry in a released
 * rule package, as lower-case hex ({@code PLAN-feature-rule-view-source-docs.md} RSD-C17).
 *
 * <p>
 * The hash covers the WHOLE entry, which is more than what executes: besides {@code Check},
 * {@code Scope}, {@code Outcome} and {@code Core} it holds the rule's {@code Description},
 * {@code Executability} and {@code Authorities} (the authority rule ids), so a wording edit of the
 * description or a re-cited authority id moves it as a logic change does. What the package does not
 * carry leaves it unchanged: the rule's {@code Source} block and its documentation file (citations,
 * cited guidance), which the corpus generator leaves out of every package. The engine hashes the
 * entry it loads and records the value per rule in the report's {@code Rules_Report}
 * ({@code rule_hash}); the corpus generator hashes the same entry into its source bundle. Both call
 * this class, so a viewer can tell "the rule as run" from "a different rule" by comparing two
 * strings, whatever corpus commit either side names; a difference says the entry changed, not that
 * the logic did (Q11 review L1-1).
 * </p>
 *
 * <p>
 * <b>Canonical form:</b> object keys sorted by {@link String#compareTo} at every depth, array
 * elements in order, no whitespace, scalars as Jackson writes the parsed node, UTF-8. The input is
 * the parsed package, so two byte-different spellings of one value (indentation, key order) hash
 * equal.
 * </p>
 *
 * <p>
 * ⚑ Deliberately <b>not</b> a field of {@code Rule} or of any model type: the value belongs to the
 * package entry, and a model field would be one more property every model census has to account
 * for. It rides beside the loaded rules instead ({@code StudyValidationService}).
 * </p>
 */
public final class RuleContentHash
{

    /** The package key under which a rule package keeps its rules, keyed by rule id. */
    public static final String RULES_KEY = "rules";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final JsonFactory FACTORY = MAPPER.getFactory();

    private RuleContentHash()
    {
    }


    /**
     * The content hash of one package entry.
     *
     * @param aEntry
     *            the rule's entry, as parsed from its package.
     * @return 64 lower-case hex characters.
     */
    public static String of(JsonNode aEntry)
    {
        MessageDigest digest;
        try
        {
            digest = MessageDigest.getInstance("SHA-256");
        }
        catch (NoSuchAlgorithmException e)
        {
            // every Java platform implements SHA-256 (MessageDigest's javadoc)
            throw new IllegalStateException("SHA-256 is not available", e);
        }
        byte[] hash = digest.digest(canonicalJson(aEntry).getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(hash.length * 2);
        for (byte b : hash)
        {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16))
                    .append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }


    /**
     * The canonical JSON text of a node (see the class comment).
     *
     * @param aNode
     *            the node.
     * @return compact JSON with sorted object keys.
     */
    public static String canonicalJson(JsonNode aNode)
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (JsonGenerator gen = FACTORY.createGenerator(out))
        {
            write(gen, aNode);
        }
        catch (IOException e)
        {
            // an in-memory stream does not fail
            throw new UncheckedIOException(e);
        }
        return out.toString(StandardCharsets.UTF_8);
    }


    /**
     * The content hash of every rule of a package, keyed by the id the package files it under, in
     * the package's order. A package without a {@value #RULES_KEY} object yields an empty map.
     *
     * @param aPackage
     *            the parsed package.
     * @return id → hash.
     */
    public static Map<String, String> ofPackage(JsonNode aPackage)
    {
        Map<String, String> out = new LinkedHashMap<>();
        JsonNode rules = aPackage.get(RULES_KEY);
        if (rules != null && rules.isObject())
        {
            for (Map.Entry<String, JsonNode> e : rules.properties())
            {
                out.put(e.getKey(), of(e.getValue()));
            }
        }
        return out;
    }


    /**
     * {@link #ofPackage(JsonNode)} over a package document's bytes.
     *
     * @param aPackageJson
     *            the package document, UTF-8 JSON.
     * @return id → hash.
     * @throws IOException
     *             if the document is not JSON.
     */
    public static Map<String, String> ofPackage(byte[] aPackageJson) throws IOException
    {
        JsonNode tree = MAPPER.readTree(aPackageJson);
        return tree == null ? Map.of() : ofPackage(tree);
    }


    private static void write(JsonGenerator aGen, JsonNode aNode) throws IOException
    {
        if (aNode.isObject())
        {
            TreeMap<String, JsonNode> sorted = new TreeMap<>();
            for (Map.Entry<String, JsonNode> e : aNode.properties())
            {
                sorted.put(e.getKey(), e.getValue());
            }
            aGen.writeStartObject();
            for (Map.Entry<String, JsonNode> e : sorted.entrySet())
            {
                aGen.writeFieldName(e.getKey());
                write(aGen, e.getValue());
            }
            aGen.writeEndObject();
        }
        else if (aNode.isArray())
        {
            aGen.writeStartArray();
            for (JsonNode item : aNode)
            {
                write(aGen, item);
            }
            aGen.writeEndArray();
        }
        else
        {
            aGen.writeTree(aNode);
        }
    }
}
