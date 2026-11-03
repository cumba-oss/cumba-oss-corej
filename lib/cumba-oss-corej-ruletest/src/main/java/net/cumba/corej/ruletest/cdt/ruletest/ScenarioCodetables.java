package net.cumba.corej.ruletest.cdt.ruletest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import net.cumba.cdisc.metadata.store.CodetableEdition;
import net.cumba.cdisc.metadata.store.CodetablePairing;
import net.cumba.cdisc.metadata.store.CodetableRole;
import net.cumba.cdisc.metadata.store.CodetableSheet;
import net.cumba.cdisc.metadata.store.StoredCodetables;
import net.cumba.cdisc.metadata.store.seed.codetable.CodetableFolderReader;
import net.cumba.cdisc.metadata.store.seed.codetable.CodetableIds;

/**
 * The {@code #codetable} directive ({@code PLAN-corej-engine-sdtm-increment-gaps} G-350, ENG-D26):
 * one line declares one pairing, and a scenario's lines build a <b>scenario-local</b>
 * {@link StoredCodetables} that the store-backed scenario provider answers from in place of the
 * fixture store's part ({@code StoreMetadataProviderFactory.withCodetables}), so a
 * {@code #library-ref} scenario runs the real {@code MetadataLibraryProvider} path — the edition in
 * force by the bound CT's date, extensibility and whole-codelist terms from the bound fixture CT,
 * roles.
 *
 * <pre>
 * #codetable &lt;ID&gt; edition=&lt;yyyy-MM-dd&gt; domain=&lt;D&gt; key=&lt;VAR&gt;[,&lt;VAR&gt;] value=&lt;v&gt;[,&lt;v&gt;]
 *            codelist=&lt;C-code&gt; terms=&lt;v&gt;[,&lt;v&gt;]|* [role=result|unit|unclassified]
 * </pre>
 *
 * <p>
 * {@code terms=*} pairs the whole codelist; {@code role} defaults to {@code result}. A value
 * holding a space is quoted as every other directive value ({@code value="LONGEST DIAMETER"}); list
 * items are split on {@code ,}, and an item holding a comma is quoted on its own inside the quoted
 * list ({@code terms="\"Q AXIS, LEFT AXIS DEVIATION\",OTHER"}, review REV-A L1). Lines of one (id,
 * edition) form one edition, lines of one (domain, key variables) one sheet. Requires
 * {@code #library-ref} (a hermetic {@code #library} serves no codetables).
 * </p>
 */
public final class ScenarioCodetables
{

    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    private static final Pattern C_CODE = Pattern.compile("C\\d+");

    private static final Pattern VARIABLE = Pattern.compile("[A-Z][A-Z0-9]{0,7}");

    /** The {@code #codetable} keys, in the order the writer emits them. */
    private static final List<String> KEYS = List.of("edition", "domain", "key", "value",
            "codelist", "terms", "role");

    private ScenarioCodetables()
    {
    }

    /**
     * One {@code #codetable} line.
     *
     * @param id
     *            the codetable id, upper case
     * @param edition
     *            the edition date
     * @param domain
     *            the sheet's domain
     * @param keys
     *            the key variables
     * @param values
     *            the key values, one per key variable
     * @param codelist
     *            the paired codelist's C-code
     * @param terms
     *            the listed terms; empty for the whole codelist ({@code terms=*})
     * @param role
     *            the column's role
     */
    public record Line(String id, String edition, String domain, List<String> keys,
            List<String> values, String codelist, List<String> terms, CodetableRole role)
    {

        /** Copies the lists. */
        public Line
        {
            keys = List.copyOf(keys);
            values = List.copyOf(values);
            terms = List.copyOf(terms);
        }
    }

    /**
     * Parses one directive's tokens (the first is {@code codetable}).
     *
     * @param aTokens
     *            the directive tokens, quotes already removed
     * @return the line
     * @throws IllegalArgumentException
     *             naming what is wrong
     */
    public static Line parse(List<String> aTokens)
    {
        if (aTokens.size() < 2 || aTokens.get(1).contains("="))
        {
            throw new IllegalArgumentException("#codetable expects the codetable id first, e.g."
                    + " '#codetable DD edition=2023-06-30 domain=DD key=DDTESTCD value=AUTOPIND"
                    + " codelist=C66742 terms=N,U,Y'");
        }
        String id = aTokens.get(1).toUpperCase(Locale.ROOT);
        if (!CodetableIds.KNOWN.contains(id))
        {
            // review REV-A H1: codetable_terms refuses an unknown id at load, so a line naming
            // one could never be read — refused here instead of pairing nothing silently
            throw new IllegalArgumentException("#codetable: " + id
                    + " is not a known codetable id (expected one of " + CodetableIds.KNOWN + ")");
        }
        Map<String, String> kv = new LinkedHashMap<>();
        for (String token : aTokens.subList(2, aTokens.size()))
        {
            int eq = token.indexOf('=');
            if (eq <= 0)
            {
                throw new IllegalArgumentException(
                        "#codetable: expected key=value, got '" + token + "'");
            }
            String k = token.substring(0, eq);
            if (!KEYS.contains(k))
            {
                throw new IllegalArgumentException(
                        "#codetable: unknown key '" + k + "' (expected one of " + KEYS + ")");
            }
            if (kv.put(k, token.substring(eq + 1)) != null)
            {
                throw new IllegalArgumentException("#codetable: duplicate key '" + k + "'");
            }
        }
        String edition = required(kv, "edition");
        if (!DATE.matcher(edition).matches())
        {
            throw new IllegalArgumentException(
                    "#codetable: edition=" + edition + " is not a yyyy-MM-dd date");
        }
        String domain = required(kv, "domain").toUpperCase(Locale.ROOT);
        List<String> keys = items(required(kv, "key")).stream().map(k -> k.toUpperCase(Locale.ROOT))
                .toList();
        for (String key : keys)
        {
            if (!VARIABLE.matcher(key).matches())
            {
                throw new IllegalArgumentException(
                        "#codetable: key " + key + " is not a variable name");
            }
        }
        List<String> values = items(required(kv, "value"));
        if (values.size() != keys.size())
        {
            throw new IllegalArgumentException("#codetable: " + keys.size()
                    + " key variable(s) but " + values.size() + " value(s)");
        }
        String codelist = required(kv, "codelist");
        if (!C_CODE.matcher(codelist).matches())
        {
            throw new IllegalArgumentException(
                    "#codetable: codelist=" + codelist + " is not a C-code");
        }
        String termsSpelling = required(kv, "terms");
        List<String> terms = "*".equals(termsSpelling) ? List.of() : items(termsSpelling);
        String role = kv.getOrDefault("role", "result");
        CodetableRole parsedRole = switch (role)
        {
        case "result" -> CodetableRole.RESULT;
        case "unit" -> CodetableRole.UNIT;
        case "unclassified" -> CodetableRole.UNCLASSIFIED;
        default -> throw new IllegalArgumentException(
                "#codetable: role=" + role + " (expected result, unit or unclassified)");
        };
        return new Line(id, edition, domain, keys, values, codelist, terms, parsedRole);
    }


    /**
     * The scenario-local part the lines declare.
     *
     * @param aLines
     *            the scenario's {@code #codetable} lines, non-empty
     * @return a seeded part at this build's reader revision
     */
    public static StoredCodetables.Seeded toPart(List<Line> aLines)
    {
        Map<List<String>, Map<List<Object>, List<CodetablePairing>>> editions = new LinkedHashMap<>();
        for (Line line : aLines)
        {
            List<CodetablePairing> pairings = editions
                    .computeIfAbsent(List.of(line.id(), line.edition()), _ -> new LinkedHashMap<>())
                    .computeIfAbsent(List.of(line.domain(), line.keys()), _ -> new ArrayList<>());
            if (line.terms().isEmpty())
            {
                pairings.add(new CodetablePairing(line.values(), line.codelist(), null, null, null,
                        line.role()));
            }
            for (String term : line.terms())
            {
                pairings.add(new CodetablePairing(line.values(), line.codelist(), null, null, term,
                        line.role()));
            }
        }
        List<CodetableEdition> out = new ArrayList<>();
        for (Map.Entry<List<String>, Map<List<Object>, List<CodetablePairing>>> e : editions
                .entrySet())
        {
            List<CodetableSheet> sheets = new ArrayList<>();
            for (Map.Entry<List<Object>, List<CodetablePairing>> s : e.getValue().entrySet())
            {
                String domain = (String) s.getKey().get(0);
                @SuppressWarnings("unchecked")
                List<String> keys = (List<String>) s.getKey().get(1);
                sheets.add(new CodetableSheet(domain + " " + String.join("+", keys), domain, keys,
                        null, s.getValue()));
            }
            out.add(new CodetableEdition(e.getKey().get(0), e.getKey().get(1), sheets));
        }
        return new StoredCodetables.Seeded(CodetableFolderReader.REVISION, out, List.of());
    }


    /**
     * The directive spelling of one line (the writer's).
     *
     * @param aLine
     *            the line
     * @return {@code #codetable …} without the line break
     */
    public static String spell(Line aLine)
    {
        StringBuilder sb = new StringBuilder("#codetable ").append(aLine.id());
        sb.append(" edition=").append(aLine.edition());
        sb.append(" domain=").append(aLine.domain());
        sb.append(" key=").append(String.join(",", aLine.keys()));
        sb.append(" value=").append(quoted(itemList(aLine.values())));
        sb.append(" codelist=").append(aLine.codelist());
        sb.append(" terms=")
                .append(aLine.terms().isEmpty() ? "*" : quoted(itemList(aLine.terms())));
        if (aLine.role() != CodetableRole.RESULT)
        {
            sb.append(" role=").append(aLine.role().name().toLowerCase(Locale.ROOT));
        }
        return sb.toString();
    }


    private static String quoted(String aValue)
    {
        return aValue.isEmpty() || aValue.chars()
                .anyMatch(ch -> Character.isWhitespace(ch) || ch == '"' || ch == '\\' || ch == '='
                        || ch == '\'')
                                ? "\"" + aValue.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
                                : aValue;
    }


    private static String required(Map<String, String> aKv, String aKey)
    {
        String v = aKv.get(aKey);
        if (v == null || v.isEmpty())
        {
            throw new IllegalArgumentException("#codetable: missing required " + aKey + "=");
        }
        return v;
    }


    /**
     * The items of a list value, after the directive tokenizer removed the outer quotes: split on
     * {@code ,}, quote-aware (review REV-A L1) — an item that starts with {@code "} runs to its
     * closing quote (a quote or a backslash escaped by a backslash inside), so a term holding a
     * comma is one item: {@code terms="\"Q AXIS, LEFT AXIS DEVIATION\",OTHER"} in the file. An
     * unquoted item keeps no space beside a comma: that is the shape of a comma-holding term
     * written without its own quotes ({@code terms="Q AXIS, LEFT AXIS DEVIATION"}), which would
     * otherwise split silently.
     */
    private static List<String> items(String aList)
    {
        List<String> out = new ArrayList<>();
        int i = 0;
        int n = aList.length();
        while (true)
        {
            String item;
            if (i < n && aList.charAt(i) == '"')
            {
                StringBuilder sb = new StringBuilder();
                int j = i + 1;
                while (j < n && aList.charAt(j) != '"')
                {
                    char c = aList.charAt(j);
                    if (c == '\\' && j + 1 < n)
                    {
                        c = aList.charAt(++j);
                    }
                    sb.append(c);
                    j++;
                }
                if (j >= n)
                {
                    throw new IllegalArgumentException(
                            "#codetable: an unterminated quoted item in '" + aList + "'");
                }
                j++;
                if (j < n && aList.charAt(j) != ',')
                {
                    throw new IllegalArgumentException("#codetable: text after the quoted item \""
                            + sb + "\" in '" + aList + "'");
                }
                item = sb.toString();
                i = j;
            }
            else
            {
                int comma = aList.indexOf(',', i);
                int end = comma < 0 ? n : comma;
                item = aList.substring(i, end);
                if (!item.equals(item.strip()))
                {
                    throw new IllegalArgumentException("#codetable: '" + item + "' in '" + aList
                            + "' has a space beside a comma; a term holding a comma is quoted on"
                            + " its own inside the quoted list, e.g."
                            + " terms=\"\\\"Q AXIS, LEFT AXIS DEVIATION\\\",OTHER\"");
                }
                if (item.indexOf('"') >= 0)
                {
                    throw new IllegalArgumentException("#codetable: a quote inside the item '"
                            + item + "' in '" + aList + "'; quote the whole item");
                }
                i = end;
            }
            if (item.isEmpty())
            {
                throw new IllegalArgumentException("#codetable: an empty item in '" + aList + "'");
            }
            out.add(item);
            if (i >= n)
            {
                return out;
            }
            i++; // the comma
        }
    }


    /**
     * The writer's spelling of a list: items joined by {@code ,}, an item holding a comma, a quote,
     * a backslash or a leading / trailing space quoted on its own (the inverse of {@link #items}).
     */
    private static String itemList(List<String> aItems)
    {
        List<String> spelled = new ArrayList<>(aItems.size());
        for (String item : aItems)
        {
            boolean own = item.indexOf(',') >= 0 || item.indexOf('"') >= 0
                    || item.indexOf('\\') >= 0 || !item.equals(item.strip());
            spelled.add(
                    own ? "\"" + item.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" : item);
        }
        return String.join(",", spelled);
    }
}
