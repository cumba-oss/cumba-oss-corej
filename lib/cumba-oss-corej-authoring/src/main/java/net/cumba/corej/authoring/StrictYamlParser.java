package net.cumba.corej.authoring;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonStreamContext;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.util.JsonParserDelegate;
import com.fasterxml.jackson.dataformat.yaml.YAMLParser;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The token stream of the shared YAML reader, refusing what Jackson would otherwise read wrong
 * without a word ({@code PLAN-feature-rule-editor-extras} RX3, calls C2 / C3 / C9):
 * <ul>
 * <li>a <b>duplicate mapping key</b> — Jackson keeps the last value; here the second key throws
 * {@link AuthoredRuleAssembler#DUPLICATE_KEY};</li>
 * <li>an <b>alias</b> ({@code *a}) — Jackson 2.22's {@code YAMLParser} returns it as a
 * {@code VALUE_STRING} whose text is the anchor's <em>name</em>, never the anchored node; here it
 * throws {@link AuthoredRuleAssembler#ALIAS_UNSUPPORTED}. An anchor no alias uses is inert and
 * passes. An alias used as a mapping key never reaches this class: the YAML parser already refuses
 * it as a syntax error.</li>
 * </ul>
 *
 * <p>
 * The duplicate check is this class's own stack of key sets, one per open mapping, rather than
 * Jackson's {@code STRICT_DUPLICATE_DETECTION}: that feature throws a plain parse exception without
 * a code or path, so mapping it to {@code DUPLICATE_KEY} would mean sniffing message text (C9).
 * Every {@code next…} method of {@link JsonParser} that the delegate would forward straight to the
 * YAML parser ({@link #nextValue}, {@link #skipChildren}) is routed through {@link #nextToken}
 * here, so no token bypasses the checks.
 * </p>
 */
final class StrictYamlParser extends JsonParserDelegate
{

    /** One key set per open mapping, innermost first. */
    private final Deque<Set<String>> keys = new ArrayDeque<>();

    private final YAMLParser yaml;

    /** The source text, for the length of a quoted key as written (RV-O12-M-A L3). */
    private final String source;

    /** The source's lines, split on first use (only a refusal needs them). */
    private String @Nullable [] lines;

    StrictYamlParser(YAMLParser aParser, String aSource)
    {
        super(aParser);
        this.yaml = aParser;
        this.source = aSource;
    }


    @Override
    public @Nullable JsonToken nextToken() throws IOException
    {
        JsonToken t = super.nextToken();
        if (t == null)
        {
            return null;
        }
        switch (t)
        {
        case START_OBJECT -> keys.push(new HashSet<>());
        case END_OBJECT -> keys.pop();
        case FIELD_NAME -> checkKey();
        case VALUE_STRING -> checkAlias();
        default ->
        {
            // scalars, sequences: nothing to check
        }
        }
        return t;
    }


    @Override
    public @Nullable JsonToken nextValue() throws IOException
    {
        JsonToken t = nextToken();
        return t == JsonToken.FIELD_NAME ? nextToken() : t;
    }


    @Override
    public JsonParser skipChildren() throws IOException
    {
        JsonToken t = currentToken();
        if (t != JsonToken.START_OBJECT && t != JsonToken.START_ARRAY)
        {
            return this;
        }
        int depth = 1;
        while (depth > 0)
        {
            JsonToken next = nextToken();
            if (next == null)
            {
                return this;
            }
            if (next.isStructStart())
            {
                depth++;
            }
            else if (next.isStructEnd())
            {
                depth--;
            }
        }
        return this;
    }


    private void checkKey() throws IOException
    {
        String name = currentName();
        Set<String> open = keys.peek();
        if (open != null && !open.add(name))
        {
            List<String> parent = path(getParsingContext().getParent());
            String where = parent.isEmpty() ? "at the top level"
                    : "under /" + String.join("/", parent);
            List<String> at = new ArrayList<>(parent);
            at.add(name);
            JsonLocation loc = currentTokenLocation();
            throw new YamlStrictnessException(this, AuthoredRuleAssembler.DUPLICATE_KEY,
                    "duplicate key '" + name + "' " + where
                            + " (the YAML reader would keep only the last value)",
                    loc, at, keyLength(loc, name));
        }
    }


    private void checkAlias() throws IOException
    {
        if (!yaml.isCurrentAlias())
        {
            return;
        }
        String anchor = getText();
        List<String> at = path(getParsingContext());
        throw new YamlStrictnessException(this, AuthoredRuleAssembler.ALIAS_UNSUPPORTED,
                "YAML alias '*" + anchor + "' at /" + String.join("/", at)
                        + ": aliases are not supported (the reader would take the anchor's name \""
                        + anchor + "\" as the value)",
                currentTokenLocation(), at, anchor.length() + 1);
    }


    /**
     * The length of a key as written at {@code aAt}: a quoted key spans its quotes and escapes
     * ({@code "a\"b"}, {@code 'it''s'}), a plain one is its text. Falls back to the text's length
     * when the location does not point at a quote.
     */
    private int keyLength(JsonLocation aAt, String aName)
    {
        String[] all = lines;
        if (all == null)
        {
            all = source.split("\\R", -1);
            lines = all;
        }
        int line = aAt.getLineNr() - 1;
        int col = aAt.getColumnNr() - 1;
        if (line < 0 || line >= all.length || col < 0 || col >= all[line].length())
        {
            return aName.length();
        }
        String text = all[line];
        char quote = text.charAt(col);
        if (quote != '"' && quote != '\'')
        {
            return aName.length();
        }
        int i = col + 1;
        while (i < text.length())
        {
            char c = text.charAt(i);
            boolean doubledQuote = quote == '\'' && c == '\'' && i + 1 < text.length()
                    && text.charAt(i + 1) == '\'';
            if ((quote == '"' && c == '\\') || doubledQuote)
            {
                i += 2; // an escape, or '' inside a single-quoted key
            }
            else if (c == quote)
            {
                return i - col + 1;
            }
            else
            {
                i++;
            }
        }
        return aName.length();
    }


    /** The YAML path of a parsing context: a key per mapping, an index per sequence. */
    private static List<String> path(JsonStreamContext aContext)
    {
        List<String> segments = new ArrayList<>();
        for (JsonStreamContext c = aContext; c != null && !c.inRoot(); c = c.getParent())
        {
            if (c.inObject())
            {
                segments.add(String.valueOf(c.getCurrentName()));
            }
            else
            {
                segments.add(String.valueOf(c.getCurrentIndex()));
            }
        }
        Collections.reverse(segments);
        return segments;
    }
}
