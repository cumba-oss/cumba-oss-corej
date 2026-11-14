package net.cumba.corej.authoring;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonParser;
import java.util.List;

/**
 * Authored YAML that parses, but that the shared reader would read wrong without a word: a
 * duplicate mapping key (the last value would win) or an alias (Jackson's YAML parser reads
 * {@code *a} as the string {@code "a"}, the anchor's name, never as the anchored node). Thrown by
 * the shared reader of {@link AuthoredRuleAssembler}; {@link AuthoredRuleAssembler#assemble} turns
 * it into a {@link RuleDiagnostic} carrying {@link #code()}, ranged on the offending token.
 */
public final class YamlStrictnessException extends JsonParseException
{

    private static final long serialVersionUID = 1L;

    /**
     * The diagnostic code, {@link AuthoredRuleAssembler#DUPLICATE_KEY} or
     * {@code ALIAS_UNSUPPORTED}.
     */
    private final String code;

    /** The authored YAML path of the offending key or value, from the document root down. */
    private final String[] path;

    /** The length of the offending token in the source (the key, or {@code *name}). */
    private final int length;

    YamlStrictnessException(JsonParser aParser, String aCode, String aMessage,
            JsonLocation aLocation, List<String> aPath, int aLength)
    {
        super(aParser, aMessage, aLocation);
        this.code = aCode;
        this.path = aPath.toArray(String[]::new);
        this.length = aLength;
    }


    /**
     * Returns the diagnostic code.
     *
     * @return {@link AuthoredRuleAssembler#DUPLICATE_KEY} or
     *         {@link AuthoredRuleAssembler#ALIAS_UNSUPPORTED}
     */
    public String code()
    {
        return code;
    }


    /**
     * Returns the YAML path of the offending key or value.
     *
     * @return one segment per key or index, from the document root down
     */
    public List<String> path()
    {
        return List.of(path);
    }


    /**
     * Returns the length of the offending token in the source.
     *
     * @return the key's length, or the alias's including its {@code *}
     */
    public int length()
    {
        return length;
    }
}
