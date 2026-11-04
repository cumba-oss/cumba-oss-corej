package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Fix #209 — the shared differential corpus for the ISO-8601 structural predicates.
 *
 * <p>
 * Three generators, because random noise alone almost never produces a <i>near-miss</i> of a
 * canonical form and the boundary logic lives exactly there:
 * </p>
 * <ol>
 * <li><b>Exhaustive</b> over every string of length 0–4 from a ten-character alphabet of the
 * characters that can change a verdict.</li>
 * <li><b>Mutations</b> — every single-character substitution, deletion and insertion at every
 * position of every canonical ISO form.</li>
 * <li><b>Decorations</b> — offsets, fractional seconds, intervals, the SDTM masked forms, and
 * (load-bearing) the <b>stacked</b> decorations that are the only inputs on which the pre-Fix-#209
 * {@code CalendarDates.isValidDate} could throw.</li>
 * <li><b>Seeded random noise</b> — 60 000 strings; the seed is fixed so a failure reproduces.</li>
 * </ol>
 */
public final class IsoDateCorpus
{

    /** The canonical right-truncated forms, one per precision tier. */
    public static final List<String> CANONICAL = List.of("2012", "2012-06", "2012-06-15",
            "2012-06-15T10", "2012-06-15T10:30", "2012-06-15T10:30:45");

    /** The four SDTM masked forms plus their near-misses. */
    public static final List<String> MASKED_SHAPES = List.of("2012-06-", "2012-06--", "2012--15",
            "2012---15", "--06-15", "----06-15", "2012-0--15", "2012----15", "2012---5",
            "0000-00--");

    /**
     * {@code PLAN-invalid-date-iso-forms} IV2 — the omitted-component forms the IGs license beyond
     * right truncation and the SDTM masked dates. SDTMIG 3.4 &sect;4.4.3 (p. 40; identical in
     * SDTMIG 3.2 p. 41, 3.3 p. 41, SENDIG 3.1 p. 27, 3.1.1 p. 29) states the rule — <i>"only a
     * single hyphen is to be used to indicate an omitted component"</i>, delimiters kept, <i>"in
     * addition to appropriate right truncations"</i> — and prints rows 2, 3 and 6 of its table as
     * examples: {@code 2003-12-15T-:15}, {@code 2003-12-15T13:-:17}, {@code -----T07:15}. The
     * remaining entries are the other shapes the same rule admits (a second omitted time component,
     * a masked date carrying a time, a day of an unknown month and year).
     */
    public static final List<String> OMITTED_COMPONENT_FORMS = List.of("2003-12-15T-:15",
            "2003-12-15T13:-:17", "-----T07:15", "2003-12-15T-:15:17", "2003-12-15T-:-:17",
            "-----T07", "-----T-:15", "2003---15T07:15", "2003-12--T07:15", "--12-15T07:15",
            "2003----T07", "----15");

    /**
     * The near-misses of that rule: two hyphens for one component, a dropped delimiter, a delimiter
     * with no component before it, a trailing hyphen where a right truncation is the licensed
     * spelling, no component at all, one hyphen too many or too few for the unknown date.
     */
    public static final List<String> OMITTED_COMPONENT_NEAR_MISSES = List.of("2003-12-15T--:15",
            "2003-12-15T-15", "2003-12-15T:-:17", "2003-12-15T13:-", "2003-12-15T-", "-----",
            "-----T-:-", "----T07:15", "------T07:15", "2003-12-15T-:1", "2003-12-15T-:15:-",
            "2003-12-15T-:150", "---15", "-----07:15");

    /**
     * {@code PLAN-invalid-date-iso-forms} IV1 — SDTMIG 3.4 &sect;4.4.3.2 (p. 41) <i>"Interval with
     * Uncertainty"</i>: {@code YYYY-MM-DDThh:mm:ss/PnYnMnDTnHnMnS} and
     * {@code PnYnMnDTnHnMnS/YYYY-MM-DDThh:mm:ss}, <i>"the correct ISO 8601 usage"</i>. The first
     * eight are licensed; the rest are the rejected shapes — two durations, three components, a
     * bare duration (a {@code --DUR} value, &sect;4.4.3.1), a signed half, a malformed duration.
     */
    public static final List<String> DURATION_INTERVALS = List.of("2003-12-15T10:00/PT2H",
            "PT2H/2003-12-15T10:00", "2003-12-15/P1D", "P1D/2003-12-15", "2003/P1Y",
            "2003-12-15T10:00:00/P1DT2H30M", "2003-12-15T10:00/PT0.5H", "2003-12-15T10:00/P4.5W",
            "PT2H/PT2H", "2003-12-15T10:00/PT2H/2003-12-16", "PT2H", "2003-12-15/-P1D",
            "-P1D/2003-12-15", "2003-12-15T10:00/P", "2003-12-15T10:00/PT",
            "2003-12-15T10:00/P1.5Y2M", "2003-12-15T10:00/P1W2D", "2003-12-15T10:00/PT2h");

    /**
     * {@code PLAN-iso-duration-interval-bounds} section 4 — the hull rows not already in the
     * corpus: calendar months and the month-end clamp (DI-Q1 (a)), a leap day, a month added in the
     * date half's own offset (DI-6), a masked date half (DI-2), outward rounding of a fractional
     * second (DI-4), a zero duration (DI-7), a date half without a year or no date half at all
     * (DI-2) and a computed bound outside 0000–9999 (DI-5).
     */
    public static final List<String> DURATION_INTERVAL_HULLS = List.of("2003-01-31/P1M",
            "2003-02-10/P1M", "P1M/2003-03-15", "2003-02-10/P1.5M",
            "2003-12-15T10:00/P1Y2M3DT4H5M6S", "2004-02-29/P1Y", "P1Y/2005-02-28",
            "2003-01-30T23:00-05:00/P1M", "2003-12-15T-:15/PT2H", "2003---15/P1D",
            "2003-12-15T10:00/PT0S", "2003-12-15T10:00:00/PT0.5S", "2003-12-15T10:00:59/PT30.5S",
            "PT0.5S/2003-12-15T10:00:00", "-----T07:15/PT2H", "--12-15/P1D", "R5/PT2H",
            "9999-12-31/P1D", "P1D/0000-01-01", "2003/P99999999999Y");

    private static final char[] ALPHABET =
    {
            '0', '9', '-', ':', 'T', 'Z', '+', '.', '/', 'x'
    };

    /**
     * The decorations. {@code -99:99} was the only out-of-range offset until unit IV7 of
     * {@code PLAN-invalid-date-iso-forms} (C13: an out-of-range offset is an invalid value) added
     * the two boundary cases {@code +01:60} (minutes past 59) and {@code +18:01} (one minute past
     * the ISO 8601 maximum), the half-hour offset {@code +05:30} (EB1: it must survive hour
     * precision) and the digitless decimal sign {@code .} (C14).
     */
    private static final String[] TAILS =
    {
            "", "Z", "ZZ", "ZZZ", "+01:00", "-05:00", "+0100", ".000", ".5", "Z+01:00",
            "+01:00+01:00", "-99:99", "-99:99+01:00", ".000Z", ".000ZZ", "+01:60", "+18:01",
            "+05:30", "."
    };

    private static List<String> cached;

    private IsoDateCorpus()
    {
    }


    /** The whole corpus, built once per JVM. */
    public static synchronized List<String> all()
    {
        if (cached == null)
        {
            List<String> out = new ArrayList<>();
            exhaustiveUpToLength(out, 4);
            mutations(out);
            decorations(out);
            randomNoise(out);
            cached = List.copyOf(out);
        }
        return cached;
    }


    private static void exhaustiveUpToLength(List<String> out, int maxLen)
    {
        out.add("");
        List<String> level = List.of("");
        for (int len = 1; len <= maxLen; len++)
        {
            List<String> next = new ArrayList<>();
            for (String prefix : level)
            {
                for (char c : ALPHABET)
                {
                    next.add(prefix + c);
                }
            }
            out.addAll(next);
            level = next;
        }
    }


    private static void mutations(List<String> out)
    {
        for (String base : CANONICAL)
        {
            out.add(base);
            for (int i = 0; i < base.length(); i++)
            {
                out.add(base.substring(0, i) + base.substring(i + 1));
                for (char c : ALPHABET)
                {
                    out.add(base.substring(0, i) + c + base.substring(i + 1));
                    out.add(base.substring(0, i) + c + base.substring(i));
                }
            }
            for (char c : ALPHABET)
            {
                out.add(base + c);
            }
        }
    }


    private static void decorations(List<String> out)
    {
        for (String base : CANONICAL)
        {
            for (String tail : TAILS)
            {
                out.add(base + tail);
                out.add(base + tail + "/" + base);
                out.add(base + "/" + base + tail);
            }
        }
        for (String masked : MASKED_SHAPES)
        {
            out.add(masked);
            for (String tail : TAILS)
            {
                out.add(masked + tail);
            }
        }
        // PLAN-invalid-date-iso-forms: the IG's omitted-component forms, decorated like the
        // masked shapes; their near-misses undecorated; the duration intervals undecorated plus
        // the licensed two with every tail on the DATE half (an offset on the duration half is
        // no shape at all).
        for (String form : OMITTED_COMPONENT_FORMS)
        {
            out.add(form);
            for (String tail : TAILS)
            {
                out.add(form + tail);
            }
        }
        out.addAll(OMITTED_COMPONENT_NEAR_MISSES);
        out.addAll(DURATION_INTERVALS);
        out.addAll(DURATION_INTERVAL_HULLS);
        for (String tail : TAILS)
        {
            out.add("2003-12-15T10:00" + tail + "/PT2H");
            out.add("PT2H/2003-12-15T10:00" + tail);
        }
    }


    private static void randomNoise(List<String> out)
    {
        Random rnd = new Random(20_260_810L);
        for (int i = 0; i < 60_000; i++)
        {
            int len = rnd.nextInt(24);
            StringBuilder sb = new StringBuilder(len);
            for (int j = 0; j < len; j++)
            {
                sb.append(ALPHABET[rnd.nextInt(ALPHABET.length)]);
            }
            out.add(sb.toString());
        }
    }

}
