package net.cumba.corej.core.expr.eval;

import java.util.Locale;

/**
 * A collected-date layout a run declares for its study ({@code PLAN-corej-engine-pack-l-gaps} P6,
 * G-511, EP-Q1 (a), owner 2026-11-07): the order of the day, the month and the year, and the two
 * separators between them — {@code DD.MM.YYYY}, {@code YYYY/MM/DD}, {@code MON/DD/YYYY}. The
 * collected reader reads every declared layout <b>beside</b> the house layout {@link #HOUSE}
 * ({@code DD-MON-YYYY}, CDASHIG's recommendation), and a value two layouts read as two different
 * dates is unreadable ({@link CollectedDates#read}).
 *
 * <p>
 * <b>The vocabulary.</b> A layout is three parts and two separators: {@code DD} (two digits),
 * {@code MM} (two digits, {@code 01}–{@code 12}) or {@code MON} (a month name: an English
 * abbreviation or a name of a table the run declares), {@code YYYY} (four digits) — each of day,
 * month and year exactly once, in any order — and each separator one of {@code -}, {@code /},
 * {@code .}. A space separates the date from its time and {@code :} the time's parts, so neither is
 * a date separator. Any part may hold an unknown-part token of the run
 * ({@link CollectedDateTokens}), as in the house layout.
 * </p>
 *
 * @param spelling
 *            the layout as declared, upper case ({@code DD.MM.YYYY})
 * @param dayAt
 *            the day's position, {@code 0}–{@code 2}
 * @param monthAt
 *            the month's position
 * @param yearAt
 *            the year's position
 * @param monthByName
 *            whether the month is a name ({@code MON}) rather than two digits ({@code MM})
 * @param first
 *            the separator after the first part
 * @param second
 *            the separator after the second part
 */
public record CollectedDateLayout(String spelling, int dayAt, int monthAt, int yearAt,
        boolean monthByName, char first, char second)
{

    /** The separators a layout may use. */
    public static final String SEPARATORS = "-/.";

    /** The house layout, always read ({@code PLAN-corej-engine-cdash-dates-scenarios} DS-Q1). */
    public static final CollectedDateLayout HOUSE = parse("DD-MON-YYYY");

    /**
     * The layout {@code spelling} declares.
     *
     * @param spelling
     *            the declared layout, in any letter case
     * @return the layout
     * @throws IllegalArgumentException
     *             for a spelling outside the vocabulary
     */
    public static CollectedDateLayout parse(String spelling)
    {
        String s = spelling.strip().toUpperCase(Locale.ROOT);
        int[] at =
        {
                -1, -1, -1
        };
        boolean byName = false;
        char[] separators = new char[2];
        int from = 0;
        for (int part = 0; part < 3; part++)
        {
            int to = from;
            while (to < s.length() && SEPARATORS.indexOf(s.charAt(to)) < 0)
            {
                to++;
            }
            String word = s.substring(from, to);
            int kind = switch (word)
            {
            case "DD" -> 0;
            case "MM", "MON" -> 1;
            case "YYYY" -> 2;
            default -> -1;
            };
            if (kind < 0 || at[kind] >= 0)
            {
                throw refused(spelling);
            }
            at[kind] = part;
            byName |= "MON".equals(word);
            if (part < 2)
            {
                if (to >= s.length())
                {
                    throw refused(spelling);
                }
                separators[part] = s.charAt(to);
            }
            else if (to != s.length())
            {
                throw refused(spelling);
            }
            from = to + 1;
        }
        return new CollectedDateLayout(s, at[0], at[1], at[2], byName, separators[0],
                separators[1]);
    }


    /** Whether {@code word} holds a separator of this layout. */
    boolean separates(String word)
    {
        return word.indexOf(first) >= 0 || word.indexOf(second) >= 0;
    }


    private static IllegalArgumentException refused(String spelling)
    {
        return new IllegalArgumentException("unusable collected-date layout '" + spelling
                + "' — a layout is DD, MM or MON, and YYYY, each once in any order, between two"
                + " separators of '-', '/' or '.' (e.g. DD.MM.YYYY, YYYY/MM/DD, MON/DD/YYYY)");
    }

}
