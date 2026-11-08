package net.cumba.corej.core.expr.eval;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The collected-date convention of a validation run: the unknown-part tokens of its collected dates
 * — one set per part, matched case-insensitively ({@code PLAN-corej-engine-cdash-dates-
 * scenarios} DS-Q1 (a), owner 2026-11-04) — and the study's declared month names and collected
 * layouts ({@code PLAN-corej-engine-pack-l-gaps} P6, G-511, EP-Q1 (a), owner 2026-11-07).
 *
 * <p>
 * ⭐ <b>A house convention, documented as such.</b> CDASHIG 2.3 p. 23 item 9 leaves the recording of
 * a partial date to a sponsor convention; {@code UN} / {@code UNK} appear in no CDASHIG text. The
 * defaults are therefore lenient — day {@code {UN, UNK}}, month {@code {UN, UNK}}, year
 * {@code {UNK, UNKN}} — and a run states its own sponsor convention through
 * {@code StudyValidationParams.collectedDateTokens} (the CLI's {@code --date-unknown-token}).
 * </p>
 *
 * <p>
 * ⭐ <b>The study's declared convention (G-511).</b> CDASHIG admits a month <i>"in the local
 * language"</i> and a <i>"similarly unambiguous format"</i>, but names no language and no layout. A
 * run therefore <b>declares</b> them — never a built-in table that guesses for the study (EP-Q1
 * (a)): {@link #monthNames()}, tables of twelve names, January first, read beside the English
 * abbreviations, and {@link #layouts()}, collected layouts read beside the house layout
 * {@code DD-MON-YYYY} (the CLI's {@code --date-month-names} / {@code --date-layout}, the REST
 * request's {@code collectedDates}). Both are empty by default, and the reader is then exactly the
 * house reader. A declaration that could make the reader guess is refused here: a name that names
 * two months (across the tables and the English abbreviations), a name that is also an unknown
 * month token, a token or a name holding a declared layout's separator.
 * </p>
 *
 * <p>
 * ⛔ <b>A per-run fact, read at evaluation.</b> The compiled plans are memoised JVM-wide by their
 * expression ({@code NativeExprEvaluator.CACHE}), so the sets are never compiled into a plan and
 * never held in a static: the reader takes them from {@code run.ctx().getCollectedDateTokens()},
 * and every fresh {@code EvaluationContext} a run builds copies them (DS-D13).
 * </p>
 *
 * @param day
 *            the day tokens, upper case
 * @param month
 *            the month tokens, upper case
 * @param year
 *            the year tokens, upper case
 * @param monthNames
 *            the declared month-name tables, each twelve names, January first, upper case
 * @param layouts
 *            the declared collected layouts, the house layout never among them
 */
public record CollectedDateTokens(Set<String> day, Set<String> month, Set<String> year,
        List<List<String>> monthNames, List<CollectedDateLayout> layouts)
{

    /**
     * The English month abbreviations, January first — always read (declared before
     * {@link #DEFAULT}, whose construction reads it).
     */
    static final List<String> ENGLISH = List.of("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL",
            "AUG", "SEP", "OCT", "NOV", "DEC");

    /** The characters a declared month name never holds. */
    private static final String NAME_DELIMITERS = " :" + CollectedDateLayout.SEPARATORS;

    /** The lenient defaults of DS-Q1 (a). */
    public static final CollectedDateTokens DEFAULT = new CollectedDateTokens(Set.of("UN", "UNK"),
            Set.of("UN", "UNK"), Set.of("UNK", "UNKN"));

    /** The parts a token belongs to, as the CLI and the parameters spell them. */
    public static final List<String> PARTS = List.of("day", "month", "year");

    /**
     * @param day
     *            the day tokens
     * @param month
     *            the month tokens
     * @param year
     *            the year tokens
     * @param monthNames
     *            the declared month-name tables
     * @param layouts
     *            the declared collected layouts
     * @throws IllegalArgumentException
     *             for an unusable token, name or table, or a declaration that could make the reader
     *             guess
     */
    public CollectedDateTokens
    {
        day = normalised("day", day);
        month = normalised("month", month);
        year = normalised("year", year);
        monthNames = tables(monthNames, month);
        layouts = declaredLayouts(layouts);
        for (CollectedDateLayout layout : layouts)
        {
            for (Set<String> tokens : List.of(day, month, year))
            {
                for (String token : tokens)
                {
                    if (layout.separates(token))
                    {
                        throw new IllegalArgumentException("unknown-part token '" + token
                                + "' holds a separator of the declared layout " + layout.spelling()
                                + " — it could not be delimited");
                    }
                }
            }
        }
    }


    /**
     * The unknown-part tokens alone, no month names and no layout declared.
     *
     * @param day
     *            the day tokens
     * @param month
     *            the month tokens
     * @param year
     *            the year tokens
     */
    public CollectedDateTokens(Set<String> day, Set<String> month, Set<String> year)
    {
        this(day, month, year, List.of(), List.of());
    }


    /**
     * These tokens with one part's set replaced.
     *
     * @param part
     *            {@code day}, {@code month} or {@code year}
     * @param tokens
     *            the part's tokens
     * @return the new token sets
     * @throws IllegalArgumentException
     *             for another part name or an unusable token
     */
    public CollectedDateTokens with(String part, Set<String> tokens)
    {
        return switch (part.toLowerCase(Locale.ROOT))
        {
        case "day" -> new CollectedDateTokens(tokens, month, year, monthNames, layouts);
        case "month" -> new CollectedDateTokens(day, tokens, year, monthNames, layouts);
        case "year" -> new CollectedDateTokens(day, month, tokens, monthNames, layouts);
        default -> throw new IllegalArgumentException(
                "unknown date part '" + part + "' — one of " + PARTS);
        };
    }


    /**
     * These tokens with one more declared month-name table (G-511): twelve names, January first,
     * read beside the English abbreviations in any letter case. A table already declared changes
     * nothing.
     *
     * @param names
     *            the twelve names
     * @return the new convention
     * @throws IllegalArgumentException
     *             for a table of another size, an unusable name, or a name that names another month
     *             elsewhere or is an unknown month token
     */
    public CollectedDateTokens withMonthNames(List<String> names)
    {
        List<List<String>> tables = new ArrayList<>(monthNames);
        tables.add(names);
        return new CollectedDateTokens(day, month, year, tables, layouts);
    }


    /**
     * These tokens with one more declared collected layout (G-511), read beside the house layout
     * {@code DD-MON-YYYY}. The house layout itself, or a layout already declared, changes nothing.
     *
     * @param spelling
     *            the layout ({@link CollectedDateLayout#parse})
     * @return the new convention
     * @throws IllegalArgumentException
     *             for a spelling outside the vocabulary, or a separator a token or a name holds
     */
    public CollectedDateTokens withLayout(String spelling)
    {
        List<CollectedDateLayout> declared = new ArrayList<>(layouts);
        declared.add(CollectedDateLayout.parse(spelling));
        return new CollectedDateTokens(day, month, year, monthNames, declared);
    }


    /**
     * The month {@code 1}–{@code 12} the name {@code s[from, to)} spells — an English abbreviation
     * or a declared name, in any letter case — or {@code 0}; without allocating.
     *
     * @param s
     *            the text
     * @param from
     *            the first index
     * @param to
     *            the end index (exclusive)
     * @return the month, or {@code 0}
     */
    int monthOf(String s, int from, int to)
    {
        int m = monthIn(ENGLISH, s, from, to);
        for (int t = 0; m == 0 && t < monthNames.size(); t++)
        {
            m = monthIn(monthNames.get(t), s, from, to);
        }
        return m;
    }


    private static int monthIn(List<String> table, String s, int from, int to)
    {
        int len = to - from;
        for (int m = 0; m < table.size(); m++)
        {
            String name = table.get(m);
            if (name.length() == len && s.regionMatches(true, from, name, 0, len))
            {
                return m + 1;
            }
        }
        return 0;
    }


    /**
     * The declared tables, each twelve usable names, upper case, deduplicated — refusing a name
     * that names two months (the English abbreviations included) or is an unknown month token.
     */
    private static List<List<String>> tables(List<List<String>> declared, Set<String> monthTokens)
    {
        Map<String, Integer> monthByName = new HashMap<>();
        for (int m = 0; m < ENGLISH.size(); m++)
        {
            monthByName.put(ENGLISH.get(m), m + 1);
        }
        List<List<String>> out = new ArrayList<>();
        for (List<String> table : declared)
        {
            if (table.size() != ENGLISH.size())
            {
                throw new IllegalArgumentException("a month-name table holds 12 names, January"
                        + " first — got " + table.size() + ": " + table);
            }
            List<String> names = new ArrayList<>(ENGLISH.size());
            for (int m = 0; m < table.size(); m++)
            {
                String name = monthName(table.get(m));
                Integer known = monthByName.putIfAbsent(name, m + 1);
                if (known != null && known != m + 1)
                {
                    throw new IllegalArgumentException(
                            "month name '" + name + "' names month " + (m + 1) + " and month "
                                    + known + " — a name the reader would have to guess");
                }
                if (monthTokens.contains(name))
                {
                    throw new IllegalArgumentException(
                            "month name '" + name + "' is also an unknown-month token of the run");
                }
                names.add(name);
            }
            List<String> frozen = List.copyOf(names);
            if (!out.contains(frozen))
            {
                out.add(frozen);
            }
        }
        return List.copyOf(out);
    }


    /** One declared month name: upper case, a non-blank word without a digit or a delimiter. */
    private static String monthName(String raw)
    {
        String name = raw.strip();
        for (int i = 0; i < name.length(); i++)
        {
            char c = name.charAt(i);
            if (Character.isDigit(c) || NAME_DELIMITERS.indexOf(c) >= 0)
            {
                throw unusableName(raw);
            }
        }
        if (name.isEmpty())
        {
            throw unusableName(raw);
        }
        return name.toUpperCase(Locale.ROOT);
    }


    private static IllegalArgumentException unusableName(String raw)
    {
        return new IllegalArgumentException("unusable month name '" + raw
                + "' — a name is a non-blank word without a digit, ' ', ':', '-', '/' or '.'");
    }


    /** The declared layouts, deduplicated, the house layout dropped (it is always read). */
    private static List<CollectedDateLayout> declaredLayouts(List<CollectedDateLayout> declared)
    {
        List<CollectedDateLayout> out = new ArrayList<>();
        for (CollectedDateLayout layout : declared)
        {
            if (!layout.equals(CollectedDateLayout.HOUSE) && !out.contains(layout))
            {
                out.add(layout);
            }
        }
        return List.copyOf(out);
    }


    /**
     * A part's tokens: upper case, and each a word the scanner can delimit — never blank, never
     * holding a separator of the collected format ({@code -}, a space, {@code :}). An empty set is
     * allowed: that part then has no unknown token.
     */
    private static Set<String> normalised(String part, Set<String> tokens)
    {
        Set<String> out = new LinkedHashSet<>();
        for (String t : tokens)
        {
            String token = t.strip();
            if (token.isEmpty() || token.indexOf('-') >= 0 || token.indexOf(' ') >= 0
                    || token.indexOf(':') >= 0)
            {
                throw new IllegalArgumentException("unusable " + part + " token '" + t
                        + "' — a token is a non-blank word without '-', ' ' or ':'");
            }
            out.add(token.toUpperCase(Locale.ROOT));
        }
        return Set.copyOf(out);
    }


    /**
     * Whether {@code s[from, to)} is one of {@code tokens}, case-insensitively, without allocating.
     */
    static boolean matches(Set<String> tokens, String s, int from, int to)
    {
        int len = to - from;
        for (String token : tokens)
        {
            if (token.length() == len && s.regionMatches(true, from, token, 0, len))
            {
                return true;
            }
        }
        return false;
    }

}
