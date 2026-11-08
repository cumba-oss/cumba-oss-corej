package net.cumba.corej.core.expr.eval;

import java.util.Set;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;

/**
 * ⭐ The collected-date reader of the {@code format=} keyword ({@code PLAN-corej-engine-cdash-dates-
 * scenarios} P1 / P2, G-505): a CDASH collected value — {@code DD-MON-YYYY}, optionally followed by
 * a space and a time, or a time alone — read into the engine's ISO-8601 carrier.
 *
 * <p>
 * <b>The vocabulary is per function</b> (DS-Q1 (a)): {@code date} and the three date predicates
 * take {@link #DATE_FORMATS}, {@code time} takes {@link #TIME_FORMATS}; anything else is the rule's
 * load error. English month abbreviations are read case-insensitively; each part may be an
 * unknown-part token of the run ({@link CollectedDateTokens}).
 * </p>
 *
 * <p>
 * ⭐ <b>The study's declared convention</b> ({@code PLAN-corej-engine-pack-l-gaps} P6, G-511, EP-Q1
 * (a)): the month tables the run declares are read beside the English abbreviations (by
 * {@code date_from_parts} too), and the layouts it declares ({@link CollectedDateLayout}) beside
 * the house layout {@code DD-MON-YYYY} — the date part of every {@code format=} word. A value two
 * of the run's layouts read as two different dates (June 8 or August 6) is unreadable: the reader
 * never guesses. Undeclared, the reader is exactly the house reader.
 * </p>
 *
 * <p>
 * <b>What a value becomes</b> (DS-D1):
 * </p>
 * <ul>
 * <li>a readable value → ISO text, an unknown part written as SDTMIG §4.4.2 writes an omitted
 * component (IV2: one hyphen, delimiters kept, a trailing run truncated unless a time follows):
 * {@code 15-JAN-2020} → {@code 2020-01-15}, {@code UN-JAN-2020} → {@code 2020-01},
 * {@code 15-UNK-2020} → {@code 2020---15}, {@code 15-JAN-UNKN} → {@code --01-15},
 * {@code UN-JAN-UNKN} → {@code --01}, {@code 15-UNK-UNKN} → {@code ----15},
 * {@code UN-JAN-2020 10:30} → {@code 2020-01--T10:30}, {@code UN-UNK-UNKN 10:30} →
 * {@code -----T10:30}. Calendar validity is the ISO reader's ({@link CalendarDates}): the scanner
 * reads shapes only, so {@code 30-FEB-2020} becomes {@code 2020-02-30} and answers exactly as that
 * ISO value does;</li>
 * <li>a blank value → {@code ""} (D34 #1); with a date + time format a blank <b>date</b> part is
 * blank whatever the time (DS-D18), and a blank <b>time</b> part reads the date alone;</li>
 * <li>an unreadable value — off-format, ISO text included (DS-Q4 (i-a)) — and a date-only value
 * whose every part is unknown (DS-Q4 (ii-a)) → a {@link CollectedDate} value object;</li>
 * <li>a genuine {@code MissingValue} → that missing, its own cell, unchanged (D34 #5, D85c).</li>
 * </ul>
 *
 * <p>
 * Performance and memory first (DS-D7): a fixed-part scan by separator, each part compared in place
 * against its token set or the month table — no regex and no part substring per row; the only
 * allocation is the ISO text itself and, for the rare unreadable or fully unknown cell, its value
 * object.
 * </p>
 */
public final class CollectedDates
{

    /** The keyword of every collected-date reader. */
    public static final String FORMAT_PARAMETER = "format";

    /** The collected date of three fields ({@link #fromParts}). */
    public static final String DATE_FROM_PARTS = "date_from_parts";

    /** The date formats of {@code date} and the date predicates (DS-Q1 (a)). */
    public static final Set<String> DATE_FORMATS = Set.of("DD-MON-YYYY", "DD-MON-YYYY HH",
            "DD-MON-YYYY HH:MM", "DD-MON-YYYY HH:MM:SS");

    /** The time formats of {@code time} (DS-Q1 (a)). */
    public static final Set<String> TIME_FORMATS = Set.of("HH", "HH:MM", "HH:MM:SS");

    /** The width of the widest rendering, {@code YYYY-MM-DDTHH:MM:SS}. */
    private static final int ISO_WIDTH = 19;

    private CollectedDates()
    {
    }

    /**
     * A collected format of the vocabulary: whether it carries a date, and how many time parts
     * ({@code 0} for a date alone, {@code 1} {@code HH}, {@code 2} {@code HH:MM}, {@code 3}
     * {@code HH:MM:SS}).
     *
     * @param date
     *            whether the format starts with {@code DD-MON-YYYY}
     * @param timeParts
     *            the time parts it carries
     */
    public record Format(boolean date, int timeParts)
    {

        /**
         * The format {@code spelling} for {@code function}, or {@code null} when it is no word of
         * that function's vocabulary.
         *
         * @param function
         *            {@code time}, or a date reader ({@code date}, a date predicate)
         * @param spelling
         *            the literal written
         * @return the format, or {@code null}
         */
        public static @Nullable Format of(String function, String spelling)
        {
            boolean time = "time".equals(function);
            if (!(time ? TIME_FORMATS : DATE_FORMATS).contains(spelling))
            {
                return null;
            }
            String clock = time ? spelling
                    : spelling.length() > "DD-MON-YYYY".length()
                            ? spelling.substring("DD-MON-YYYY ".length())
                            : "";
            return new Format(!time, clock.isEmpty() ? 0 : (clock.length() + 1) / 3);
        }
    }

    /** The vocabulary of {@code function}'s {@code format=}, for the load-time messages. */
    public static Set<String> vocabulary(String function)
    {
        return "time".equals(function) ? TIME_FORMATS : DATE_FORMATS;
    }


    /**
     * The format literal of a reader's {@code format=} — the rule's load error when it is no string
     * literal of {@code function}'s vocabulary.
     *
     * @param function
     *            the reader's name
     * @param spelling
     *            the literal's text, or {@code null} when the argument is no string literal
     * @return the format
     * @throws RuleDefinitionException
     *             for a non-literal or a word outside the vocabulary
     */
    public static Format requireFormat(String function, @Nullable String spelling)
    {
        Format f = spelling == null ? null : Format.of(function, spelling);
        if (f == null)
        {
            throw new RuleDefinitionException(function + "(…, format=…) takes a string literal of "
                    + new java.util.TreeSet<>(vocabulary(function)) + ", not "
                    + (spelling == null ? "a computed value" : "\"" + spelling + "\"")
                    + " — the collected-date reader reads the CDASH house convention (DS-Q1)");
        }
        return f;
    }


    /**
     * Converts every row of {@code v} (DS-D1). A literal is converted once.
     *
     * @param v
     *            the collected text
     * @param format
     *            the declared format
     * @param tokens
     *            the run's unknown-part tokens
     * @param rowCount
     *            the evaluation's row count
     * @param function
     *            the reader's name, for a refused list
     * @return the converted vector: ISO text, {@code ""}, a {@link CollectedDate} or the missing
     */
    public static Vector convert(Vector v, Format format, CollectedDateTokens tokens, int rowCount,
            String function)
    {
        if (ListArgument.holdsList(v, rowCount))
        {
            // DS-D17: no rule needs a converted list, and an element-wise reading would hand the
            // value objects to the list consumers, which read text
            throw new RuleDefinitionException(listRefusal(function));
        }
        if (v instanceof ConstVector c)
        {
            TypedValue tv = c.typed();
            return tv.missing() != null ? c
                    : ConstVector.of(read(tv.cell().getValueAsString(), format, tokens));
        }
        return new ComputedVector(rowCount, DataValueType.STRING, row ->
        {
            TypedValue tv = v.value(row);
            if (tv.missing() != null)
            {
                return tv.cell();
            }
            return read(tv.cell().getValueAsString(), format, tokens);
        });
    }


    /** The DS-D17 refusal of a list operand. */
    public static String listRefusal(String function)
    {
        return function + "(…, format=…) reads one collected value — a list is not converted"
                + " element by element (DS-D17); compare the elements one by one";
    }


    /**
     * Reads one present collected text.
     *
     * @param s
     *            the text
     * @param format
     *            the declared format
     * @param tokens
     *            the run's unknown-part tokens
     * @return ISO text, {@code ""} or a {@link CollectedDate}
     */
    public static Object read(String s, Format format, CollectedDateTokens tokens)
    {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == ' ')
        {
            end--;
        }
        if (end == 0)
        {
            return "";
        }
        if (!format.date())
        {
            return clockShape(s, 0, end, format.timeParts())
                    ? (end == s.length() ? s : s.substring(0, end))
                    : unreadable(s);
        }
        int dateEnd = end;
        int timeFrom = -1;
        if (format.timeParts() > 0)
        {
            int space = s.indexOf(' ');
            if (space >= 0 && space < end)
            {
                dateEnd = space;
                timeFrom = space + 1;
            }
        }
        if (dateEnd == 0)
        {
            // DS-D18: the date is the value, the time refines it — a blank date part is blank
            return "";
        }
        if (timeFrom >= 0 && !clockShape(s, timeFrom, end, format.timeParts()))
        {
            return unreadable(s);
        }
        Object date = readDate(s, dateEnd, timeFrom, end, CollectedDateLayout.HOUSE, tokens);
        for (CollectedDateLayout layout : tokens.layouts())
        {
            // G-511: every declared layout beside the house one; two layouts that read the value
            // as two different dates leave it unreadable — the reader never guesses (EP-Q1 (a))
            Object other = readDate(s, dateEnd, timeFrom, end, layout, tokens);
            if (date == null)
            {
                date = other;
            }
            else if (other != null && !other.equals(date))
            {
                return unreadable(s);
            }
        }
        return date != null ? date : unreadable(s);
    }


    /**
     * The date part {@code s[0, dateEnd)} read in {@code layout} — ISO text with the time
     * {@code s[timeFrom, end)} appended when {@code timeFrom >= 0}, or a fully unknown
     * {@link CollectedDate} — or {@code null} when the layout cannot read it.
     */
    private static @Nullable Object readDate(String s, int dateEnd, int timeFrom, int end,
            CollectedDateLayout layout, CollectedDateTokens tokens)
    {
        int d1 = s.indexOf(layout.first());
        int d2 = d1 < 0 ? -1 : s.indexOf(layout.second(), d1 + 1);
        int d3 = d2 < 0 ? -1 : s.indexOf(layout.second(), d2 + 1);
        if (d1 < 0 || d2 < 0 || d2 >= dateEnd || (d3 >= 0 && d3 < dateEnd))
        {
            return null;
        }
        // DS-D7: the part bounds by position, no array and no substring per row
        int dayFrom = partFrom(layout.dayAt(), d1, d2);
        int dayTo = partTo(layout.dayAt(), d1, d2, dateEnd);
        int monthFrom = partFrom(layout.monthAt(), d1, d2);
        int monthTo = partTo(layout.monthAt(), d1, d2, dateEnd);
        int yearFrom = partFrom(layout.yearAt(), d1, d2);
        int yearTo = partTo(layout.yearAt(), d1, d2, dateEnd);
        boolean dayUnknown = CollectedDateTokens.matches(tokens.day(), s, dayFrom, dayTo);
        boolean monthUnknown = CollectedDateTokens.matches(tokens.month(), s, monthFrom, monthTo);
        boolean yearUnknown = CollectedDateTokens.matches(tokens.year(), s, yearFrom, yearTo);
        int month = monthUnknown ? 0
                : layout.monthByName() ? tokens.monthOf(s, monthFrom, monthTo)
                        : numericMonth(s, monthFrom, monthTo);
        if ((!dayUnknown && !digits(s, dayFrom, dayTo, 2)) || (!monthUnknown && month == 0)
                || (!yearUnknown && !digits(s, yearFrom, yearTo, 4)))
        {
            return null;
        }
        boolean timeFollows = timeFrom >= 0;
        if (dayUnknown && monthUnknown && yearUnknown && !timeFollows)
        {
            // DS-Q4 (ii-a): valid, partial, unpositionable — and no ISO text exists for it
            return new CollectedDate(s, CollectedDate.State.FULLY_UNKNOWN);
        }
        StringBuilder iso = iso(yearUnknown ? UNKNOWN : number(s, yearFrom, yearTo),
                monthUnknown ? UNKNOWN : month, dayUnknown ? UNKNOWN : number(s, dayFrom, dayTo),
                timeFollows);
        if (timeFollows)
        {
            iso.append('T').append(s, timeFrom, end);
        }
        return iso.toString();
    }


    /** The first index of the part at position {@code at}, the separators at {@code d1, d2}. */
    private static int partFrom(int at, int d1, int d2)
    {
        return at == 0 ? 0 : at == 1 ? d1 + 1 : d2 + 1;
    }


    /** The end index of the part at position {@code at}. */
    private static int partTo(int at, int d1, int d2, int dateEnd)
    {
        return at == 0 ? d1 : at == 1 ? d2 : dateEnd;
    }


    /** The month of the two digits {@code s[from, to)}, {@code 01}–{@code 12}, or {@code 0}. */
    private static int numericMonth(String s, int from, int to)
    {
        if (!digits(s, from, to, 2))
        {
            return 0;
        }
        int m = number(s, from, to);
        return m >= 1 && m <= 12 ? m : 0;
    }

    /** A part with no value: an unknown-part token, or (for {@link #fromParts}) not collected. */
    private static final int UNKNOWN = -1;

    /** A {@link #fromParts} part that is no value of its kind. */
    private static final int UNREADABLE = -2;

    /**
     * The ISO date text of the parts — each a number, or {@link #UNKNOWN} — written as SDTMIG
     * §4.4.2 writes an omitted component (IV2): one hyphen, the delimiters kept, a trailing run of
     * omitted components truncated unless a time follows, which makes every date component
     * intermediate. Shared by {@link #read} and {@link #fromParts}, so the two cannot drift.
     */
    private static StringBuilder iso(int year, int month, int day, boolean timeFollows)
    {
        int last = timeFollows || day != UNKNOWN ? 2 : month != UNKNOWN ? 1 : 0;
        StringBuilder iso = new StringBuilder(ISO_WIDTH);
        if (year == UNKNOWN)
        {
            iso.append('-');
        }
        else
        {
            iso.append((char) ('0' + year / 1000)).append((char) ('0' + year / 100 % 10))
                    .append((char) ('0' + year / 10 % 10)).append((char) ('0' + year % 10));
        }
        if (last >= 1)
        {
            iso.append('-');
            appendPart(iso, month);
        }
        if (last == 2)
        {
            iso.append('-');
            appendPart(iso, day);
        }
        return iso;
    }


    /** A two-digit part, or the one hyphen of an omitted one. */
    private static void appendPart(StringBuilder iso, int part)
    {
        if (part == UNKNOWN)
        {
            iso.append('-');
        }
        else
        {
            iso.append((char) ('0' + part / 10)).append((char) ('0' + part % 10));
        }
    }


    /** The decimal value of the digits {@code s[from, to)} (the caller checked their shape). */
    private static int number(String s, int from, int to)
    {
        int n = 0;
        for (int i = from; i < to; i++)
        {
            n = n * 10 + s.charAt(i) - '0';
        }
        return n;
    }


    /**
     * ⭐ {@code date_from_parts(year, month, day)} over every row ({@code PLAN-corej-engine-cdash-
     * dates-scenarios} P2, DS-Q1 (a)): the date a CDASH design collects in three fields
     * ({@code BRTHYY}, {@code BRTHMO}, {@code BRTHDD}) as one value of the collected reader's
     * carrier ({@link #fromParts(TypedValue, TypedValue, TypedValue, CollectedDateTokens)}).
     *
     * @param year
     *            the year
     * @param month
     *            the month
     * @param day
     *            the day
     * @param tokens
     *            the run's unknown-part tokens
     * @param rowCount
     *            the row count
     * @return ISO text, {@code ""}, a {@link CollectedDate} or a missing cell, per row
     */
    public static Vector fromParts(Vector year, Vector month, Vector day,
            CollectedDateTokens tokens, int rowCount)
    {
        return new ComputedVector(rowCount, DataValueType.STRING,
                row -> fromParts(year.value(row), month.value(row), day.value(row), tokens));
    }


    /**
     * One row of {@code date_from_parts} (DS-Q1 (a)): each part Num or Char — the year four digits,
     * the month an English abbreviation or a declared name (any case) or a number 1–12, the day one
     * or two digits — or an unknown-part token of the run; the function <b>never imputes</b>
     * (CDASHIG 2.3 p. 17): a part that is blank, a token or a {@code MissingValue} (a Num field not
     * collected) is omitted, so a blank day gives the year-month, a blank year a year-masked value,
     * a blank month with a day a month-masked one. A part of another shape makes the date
     * unreadable ({@link CollectedDate.State#UNREADABLE}); a date whose parts are all tokens is
     * fully unknown; one whose parts are all blank is blank ({@code ""}), or the first part's
     * missing when one is a {@code MissingValue}. Calendar validity is the ISO reader's ({@code 31}
     * / {@code FEB} → {@code …-02-31}, invalid).
     */
    static Object fromParts(TypedValue year, TypedValue month, TypedValue day,
            CollectedDateTokens tokens)
    {
        int y = part(year, tokens.year(), 0, tokens);
        int m = part(month, tokens.month(), 1, tokens);
        int d = part(day, tokens.day(), 2, tokens);
        if (y == UNREADABLE || m == UNREADABLE || d == UNREADABLE)
        {
            return new CollectedDate(text(day) + "-" + text(month) + "-" + text(year),
                    CollectedDate.State.UNREADABLE);
        }
        if (y == UNKNOWN && m == UNKNOWN && d == UNKNOWN)
        {
            if (isToken(year, tokens.year()) || isToken(month, tokens.month())
                    || isToken(day, tokens.day()))
            {
                return new CollectedDate(text(day) + "-" + text(month) + "-" + text(year),
                        CollectedDate.State.FULLY_UNKNOWN);
            }
            for (TypedValue part : new TypedValue[]
            {
                    year, month, day
            })
            {
                if (part.missing() != null)
                {
                    return part.cell();
                }
            }
            return "";
        }
        return iso(y, m, d, false).toString();
    }


    /**
     * One part's number, {@link #UNKNOWN} for a part not collected or a token, or
     * {@link #UNREADABLE}: {@code kind} 0 the year, 1 the month, 2 the day.
     */
    private static int part(TypedValue tv, Set<String> tokens, int kind,
            CollectedDateTokens convention)
    {
        if (tv.missing() != null)
        {
            return UNKNOWN;
        }
        if (tv.cell().getValue() instanceof Number n)
        {
            double v = n.doubleValue();
            if (Double.compare(v, Math.rint(v)) != 0)
            {
                return UNREADABLE;
            }
            return inRange((long) v, kind) ? (int) v : UNREADABLE;
        }
        String s = tv.cell().getValueAsString().strip();
        if (s.isEmpty() || CollectedDateTokens.matches(tokens, s, 0, s.length()))
        {
            return UNKNOWN;
        }
        if (kind == 1)
        {
            int abbreviated = convention.monthOf(s, 0, s.length());
            if (abbreviated != 0)
            {
                return abbreviated;
            }
        }
        boolean digits = kind == 0 ? digits(s, 0, s.length(), 4)
                : digits(s, 0, s.length(), 1) || digits(s, 0, s.length(), 2);
        if (!digits)
        {
            return UNREADABLE;
        }
        int v = number(s, 0, s.length());
        return inRange(v, kind) ? v : UNREADABLE;
    }


    /**
     * The year 1000–9999 (four digits), the month 1–12, the day 0–99 (two digits; the calendar
     * decides).
     */
    private static boolean inRange(long v, int kind)
    {
        return switch (kind)
        {
        case 0 -> v >= 1000 && v <= 9999;
        case 1 -> v >= 1 && v <= 12;
        default -> v >= 0 && v <= 99;
        };
    }


    /** Whether a present text part is one of {@code tokens}. */
    private static boolean isToken(TypedValue tv, Set<String> tokens)
    {
        if (tv.missing() != null || tv.cell().getValue() instanceof Number)
        {
            return false;
        }
        String s = tv.cell().getValueAsString().strip();
        return !s.isEmpty() && CollectedDateTokens.matches(tokens, s, 0, s.length());
    }


    /** A part's text for the value object: {@code ""} for a missing part. */
    private static String text(TypedValue tv)
    {
        return tv.missing() != null ? "" : tv.cell().getValueAsString();
    }


    /** Whether {@code s[from, to)} is exactly {@code width} ASCII digits. */
    static boolean digits(String s, int from, int to, int width)
    {
        if (to - from != width)
        {
            return false;
        }
        for (int i = from; i < to; i++)
        {
            char c = s.charAt(i);
            if (c < '0' || c > '9')
            {
                return false;
            }
        }
        return true;
    }


    /** Whether {@code s[from, to)} is a clock of exactly {@code parts} two-digit parts. */
    private static boolean clockShape(String s, int from, int to, int parts)
    {
        if (to - from != parts * 3 - 1)
        {
            return false;
        }
        for (int p = 0; p < parts; p++)
        {
            int at = from + p * 3;
            if (!digits(s, at, at + 2, 2) || (p > 0 && s.charAt(at - 1) != ':'))
            {
                return false;
            }
        }
        return true;
    }


    private static CollectedDate unreadable(String s)
    {
        return new CollectedDate(s, CollectedDate.State.UNREADABLE);
    }

}
