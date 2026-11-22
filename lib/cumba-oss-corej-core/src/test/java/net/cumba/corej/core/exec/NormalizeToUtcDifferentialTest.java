package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TimeZone;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import net.cumba.corej.core.ShallowStackExtension;
import net.cumba.corej.core.expr.eval.CalendarDates;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * The offset predicates in front of {@code normalizeToUtc}'s two parses
 * (PLAN-engine-exceptions-as-control-flow EX-A7, section 4.6) change no answer:
 * <ol>
 * <li><b>Sameness</b> &mdash; {@link ScalarSemantics#normalizeToUtc} answers as its verbatim HEAD
 * copy {@link OldNormalizeToUtc} (the same string, or the same exception class) on the ISO corpora
 * ({@link IsoDateCorpus}, {@code iso-shapes-corpus.txt}), a date grid and a time grid around every
 * field's bounds, single-character mutations of canonical values and seeded random edits of them,
 * each with every offset of {@link #OFFSETS}.</li>
 * <li><b>Soundness</b> &mdash; on (date-time, offset) and (time, offset) pairs taken as they come,
 * not through {@code normalizeToUtc}'s offset reading: a predicate that claims a throw meets a JDK
 * parse that throws ({@code ISO_OFFSET_DATE_TIME}, {@code OffsetTime.parse}); every character of
 * the Basic Multilingual Plane at each literal position of the frame, and a reduced set at every
 * position.</li>
 * <li><b>Exactness</b> &mdash; the bare-time predicate on every pair, the date-time one on every
 * pair whose year is unsigned, claims exactly the throws; so no such text reaches its parse only to
 * be refused. The census residual of the PM window ({@link #CENSUS_RESIDUAL}, the texts that still
 * reached the date-time parse at the unit's first build point) joins every population and is
 * claimed.</li>
 * <li>A locale / time-zone arm (en, de, ar &times; UTC, Europe/Berlin) on the grids.</li>
 * <li><b>Sabotage</b> &mdash; a mirror of the date-time predicate with one soundness rule broken at
 * a time must be caught by the population, and the unbroken mirror answers as the real
 * predicate.</li>
 * </ol>
 * Sizes are property-scalable ({@code -Dex.randomStrings}, default 10^5). Its oracles throw on
 * every refused text, so it runs on a shallow stack ({@link ShallowStackExtension}, EX-C4) and is
 * in the module's {@code pitest.excludedTestClasses} ({@code IsoOffsetPredicatePinsTest} kills the
 * predicates' mutants).
 */
@ExtendWith(ShallowStackExtension.class)
class NormalizeToUtcDifferentialTest
{

    private static final int RANDOM = Integer.getInteger("ex.randomStrings", 100_000);

    /** Offsets as written: the ones the reader accepts, its near misses and the JDK's own pins. */
    private static final List<String> OFFSETS = List.of("", "Z", "z", "+05:30", "-05:30", "+0530",
            "+05", "-00:00", "+18:00", "-18:00", "+18:01", "-18:01", "+05:60", "+24:00", "ZZ",
            "+01:00+01:00", " Z", "+05:30:15", "+5:30", "1", "Z+01:00", "ZZZ", "zz", "-99:99+01:00",
            "+05:30:60", "+05:", "+18:00:01", "+17:59:59", "+05Z");

    /**
     * The texts that still reached {@code normalizeToUtc}'s date-time parse and threw at the U7
     * build point (ba104320) in the PM census of {@code IsoDateComparisonDayGapTest}
     * (jdk.JavaExceptionThrow messages, 2026-11-21): stacked offsets, stacked {@code Z}, an
     * interval's second half, a fraction on the minute.
     */
    static final List<String> CENSUS_RESIDUAL = List.of("2012-06-15T10:30:45+01:00+01:00",
            "2012-06-15T10:30+01:00+01:00", "2003-12-15T10:00+01:00+01:00",
            "2012-06-15T10:30:45Z+01:00", "2012-06-15T10:30Z+01:00", "2003-12-15T10:00Z+01:00",
            "2012-06-15T10:30:45.000ZZ", "2012-06-15T10:30.000ZZ", "2003-12-15T10:00.000ZZ",
            "2012-06-15T10:30:45ZZ", "2012-06-15T10:30:45ZZZ", "2012-06-15T10:30ZZ",
            "2012-06-15T10:30ZZZ", "2003-12-15T10:00ZZ", "2003-12-15T10:00ZZZ",
            "2012-06-15T10:30:45-99:99+01:00", "2012-06-15T10:30-99:99+01:00",
            "2003-12-15T10:00-99:99+01:00", "2012-06-15T10:30:45/2012-06-15T10:30:45+05:30",
            "2012-06-15T10:30:45/2012-06-15T10:30:45-05:00",
            "2012-06-15T10:30:45/2012-06-15T10:30:45+01:00",
            "2012-06-15T10:30:45/2012-06-15T10:30:45.000Z",
            "2012-06-15T10:30:45/2012-06-15T10:30:45Z", "2012-06-15T10:30/2012-06-15T10:30+01:00",
            "2012-06-15T10:30/2012-06-15T10:30-05:00", "2012-06-15T10:30/2012-06-15T10:30+05:30",
            "2012-06-15T10:30/2012-06-15T10:30.000Z", "2012-06-15T10:30/2012-06-15T10:30Z");

    private static final List<String> YEARS = List.of("0000", "0001", "1900", "2000", "2023",
            "2024", "9999", "-2020", "-0000", "+12020", "20x0", "12020", "-202", "--");

    private static final List<String> MONTHS = List.of("00", "01", "02", "04", "12", "13", "1x",
            "١1");

    private static final List<String> DAYS = List.of("00", "01", "28", "29", "30", "31", "32");

    private static final List<String> SEPARATORS = List.of("T", "t", " ");

    private static final List<String> HOURS = List.of("00", "09", "23", "24", "-", "1x");

    private static final List<String> MINUTES = List.of("00", "59", "60");

    private static final List<String> SECONDS = List.of("", ":00", ":59", ":60", ":5", ":");

    private static final List<String> FRACTIONS = List.of("", ".", ".5", ".123", ".123456789",
            ".1234567890", ".5x", ",5");

    private static final List<String> BASES = List.of("2024-02-29T23:59:59.123456789+05:30",
            "2023-12-31T00:00Z", "2003-12-15T10:15:30-18:00", "12:30:45.123+01:00", "T10:30Z",
            "2020-01-01T10+05", "2003-12-15T-:15+05:30");

    private static final String EDIT_ALPHABET = "0123456789-:T+tZz.x/١ \u0000";

    private static final Pattern CANONICAL_DATE_TIME = Pattern
            .compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}(:[0-9]{2}(\\.[0-9]{0,9})?)?");

    private static final Pattern CANONICAL_TIME = Pattern
            .compile("[0-9]{2}:[0-9]{2}(:[0-9]{2}(\\.[0-9]{0,9})?)?");

    private static final Pattern CANONICAL_OFFSET = Pattern.compile("Z|[+-][0-9]{2}:[0-9]{2}");

    @Test
    void normalizeToUtcAnswersAsTheHeadCopy()
    {
        List<String> texts = new ArrayList<>();
        for (String core : corpusCores())
        {
            OFFSETS.forEach(o -> texts.add(core + o));
        }
        dateGrid((c, o) -> texts.add(c + o));
        timeGrid((c, o) -> texts.add(c + o));
        BASES.forEach(b -> mutations(b, texts::add));
        texts.addAll(CENSUS_RESIDUAL);
        CENSUS_RESIDUAL.forEach(r -> mutations(r, texts::add));
        SplittableRandom random = new SplittableRandom(20_261_121L);
        for (int i = 0; i < RANDOM; i++)
        {
            texts.add(randomEdit(random));
        }
        texts.add(null);
        texts.add("");
        List<String> mismatches = new ArrayList<>();
        for (String s : texts)
        {
            String now = outcome(() -> ScalarSemantics.normalizeToUtc(s));
            String head = outcome(() -> OldNormalizeToUtc.normalizeToUtc(s));
            if (!now.equals(head) && mismatches.size() < 10)
            {
                mismatches.add(show(s) + ": " + now + " vs HEAD " + head);
            }
        }
        assertEquals(List.of(), mismatches);
        assertTrue(texts.size() > 100_000 + RANDOM / 2, "the population: " + texts.size());
    }


    /**
     * Every census residual text, split where {@code normalizeToUtc} splits it (at
     * {@link ScalarSemantics#offsetStart}: none is at hour precision and every offset is {@code Z}
     * or {@code +-HH:MM}, so that is what the predicate is handed), is refused by the JDK and
     * claimed by the predicate, and {@code normalizeToUtc} answers it as its HEAD copy did.
     */
    @Test
    void theCensusResidualIsClaimed()
    {
        List<String> left = new ArrayList<>();
        for (String r : CENSUS_RESIDUAL)
        {
            int at = ScalarSemantics.offsetStart(r);
            String core = r.substring(0, at);
            String offset = r.substring(at);
            assertTrue(
                    ScalarSemantics.detectIsoPrecision(core) > 13
                            && (offset.equals("Z") || offset.length() == 6),
                    "the split premise: " + r);
            assertTrue(IsoOffsetPredicatePinsTest.dateTimeThrows(core, offset), "the JDK: " + r);
            if (!ScalarSemantics.cannotBeIsoOffsetDateTime(core, offset))
            {
                left.add(r);
            }
            assertEquals(outcome(() -> OldNormalizeToUtc.normalizeToUtc(r)),
                    outcome(() -> ScalarSemantics.normalizeToUtc(r)), r);
        }
        assertEquals(List.of(), left, "census residual left to the parse");
        assertEquals(28, CENSUS_RESIDUAL.size(), "the census residual population");
    }


    @Test
    void predicatesAreSound_andExactOnAnUnsignedYear()
    {
        Census census = new Census();
        dateGrid(census::dateTime);
        for (String core : corpusCores())
        {
            OFFSETS.forEach(o -> census.dateTime(core, o));
        }
        timeGrid((c, o) ->
        {
            census.dateTime(c, o);
            int t = c.indexOf('T') >= 0 ? c.indexOf('T') + 1 : c.indexOf('t') + 1;
            census.time(c.substring(t), o);
        });
        for (String base : BASES)
        {
            int at = ScalarSemantics.offsetStart(base);
            String core = at < 0 ? base : base.substring(0, at);
            String offset = at < 0 ? "" : base.substring(at);
            mutations(core, m -> census.dateTime(m, offset));
            mutations(offset, m -> census.dateTime(core, m));
            if (core.length() > 10 && core.charAt(0) != 'T')
            {
                mutations(core.substring(11), m -> census.time(m, offset));
            }
        }
        for (String r : CENSUS_RESIDUAL)
        {
            int at = ScalarSemantics.offsetStart(r);
            mutations(r.substring(0, at), m -> census.dateTime(m, r.substring(at)));
            mutations(r.substring(at), m -> census.dateTime(r.substring(0, at), m));
            census.time(r.substring(11, at), r.substring(at));
        }
        census.assertClean();
        assertTrue(census.claimed > 1_000_000 && census.parsed > 5_000,
                "both answers must be well represented: " + census);
        assertTrue(census.canonicalThrows > 5_000, "the exactness arm must meet throws: " + census);
        assertTrue(census.exactThrows > 1_000_000,
                "the exactness arm must meet throws off the canonical shape: " + census);
    }


    /**
     * Every character of the Basic Multilingual Plane at each literal position of the frame (the
     * formatters compare literals case-insensitively, so this proves which characters stand for
     * {@code -}, {@code T}, {@code :}, {@code .} and {@code Z}), and a reduced set at every
     * position.
     */
    @Test
    void predicatesAreSound_everyCharacterAtEveryPosition()
    {
        Census census = new Census();
        String dateTime = "2024-02-29T23:59:59.5";
        String time = "23:59:59.5";
        for (int c = 0; c <= Character.MAX_VALUE; c++)
        {
            String ch = String.valueOf((char) c);
            for (int at : new int[]
            {
                    4, 7, 10, 13, 16, 19
            })
            {
                census.dateTime(dateTime.substring(0, at) + ch + dateTime.substring(at + 1), "Z");
            }
            for (int at : new int[]
            {
                    2, 5, 8
            })
            {
                census.time(time.substring(0, at) + ch + time.substring(at + 1), "+01:00");
            }
            census.dateTime(dateTime, ch);
            census.time(time, ch);
            if (c < 0x300 || c % 97 == 0 || Character.isDigit(c))
            {
                for (int at = 0; at < dateTime.length(); at++)
                {
                    census.dateTime(dateTime.substring(0, at) + ch + dateTime.substring(at + 1),
                            "+05:30");
                }
                for (int at = 0; at < time.length(); at++)
                {
                    census.time(time.substring(0, at) + ch + time.substring(at + 1), "Z");
                }
            }
        }
        census.assertClean();
    }


    @Test
    void underOtherLocalesAndZones()
    {
        Locale locale = Locale.getDefault();
        TimeZone zone = TimeZone.getDefault();
        try
        {
            for (String tag : List.of("en", "de", "ar"))
            {
                for (String id : List.of("UTC", "Europe/Berlin"))
                {
                    Locale.setDefault(Locale.forLanguageTag(tag));
                    TimeZone.setDefault(TimeZone.getTimeZone(id));
                    Census census = new Census();
                    List<String> mismatches = new ArrayList<>();
                    BiConsumer<String, String> both = (c, o) ->
                    {
                        census.dateTime(c, o);
                        String now = outcome(() -> ScalarSemantics.normalizeToUtc(c + o));
                        String head = outcome(() -> OldNormalizeToUtc.normalizeToUtc(c + o));
                        if (!now.equals(head) && mismatches.size() < 10)
                        {
                            mismatches.add(tag + "/" + id + " " + show(c + o) + ": " + now
                                    + " vs HEAD " + head);
                        }
                    };
                    timeGrid(both);
                    census.assertClean();
                    assertEquals(List.of(), mismatches);
                }
            }
        }
        finally
        {
            Locale.setDefault(locale);
            TimeZone.setDefault(zone);
        }
    }


    /** The unbroken mirror answers as the real predicate, and each broken rule is caught. */
    @Test
    void sabotageIsCaught()
    {
        Mirror unbroken = new Mirror(EnumSet.noneOf(Break.class));
        Map<Break, Mirror> broken = new EnumMap<>(Break.class);
        Map<Break, String> caught = new EnumMap<>(Break.class);
        for (Break b : Break.values())
        {
            broken.put(b, new Mirror(EnumSet.of(b)));
        }
        List<String> drift = new ArrayList<>();
        BiConsumer<String, String> probe = (c, o) ->
        {
            boolean real = ScalarSemantics.cannotBeIsoOffsetDateTime(c, o);
            if (unbroken.cannotBe(c, o) != real && drift.size() < 10)
            {
                drift.add(show(c + o));
            }
            boolean jdkThrows = IsoOffsetPredicatePinsTest.dateTimeThrows(c, o);
            for (Map.Entry<Break, Mirror> e : broken.entrySet())
            {
                boolean claim = e.getValue().cannotBe(c, o);
                // unsound anywhere, or inexact where the real predicate is exact
                if (!caught.containsKey(e.getKey()) && claim != jdkThrows
                        && (claim || !signedYear(c + o)))
                {
                    caught.put(e.getKey(), c + o);
                }
            }
        };
        dateGrid(probe);
        timeGrid(probe);
        for (String r : CENSUS_RESIDUAL)
        {
            int at = ScalarSemantics.offsetStart(r);
            probe.accept(r.substring(0, at), r.substring(at));
        }
        assertEquals(List.of(), drift, "the unbroken mirror drifted from the predicate");
        assertEquals(EnumSet.allOf(Break.class), caught.keySet(), "caught: " + caught);
    }


    /** Whether a text opens with a signed year (ISO 8601's expanded form). */
    static boolean signedYear(String aText)
    {
        return !aText.isEmpty() && (aText.charAt(0) == '+' || aText.charAt(0) == '-');
    }


    /** Each date-time core of the two ISO corpora. */
    private static List<String> corpusCores()
    {
        List<String> cores = new ArrayList<>(IsoDateCorpus.all());
        try (InputStream in = NormalizeToUtcDifferentialTest.class
                .getResourceAsStream("iso-shapes-corpus.txt"))
        {
            String text = new String(
                    Objects.requireNonNull(in, "iso-shapes-corpus.txt").readAllBytes(),
                    StandardCharsets.UTF_8);
            for (String line : text.split("\n", -1))
            {
                if (!line.isEmpty() && !line.startsWith("#"))
                {
                    cores.add(line);
                }
            }
        }
        catch (IOException e)
        {
            throw new IllegalStateException(e);
        }
        return cores;
    }


    /** Year &times; month &times; day around their bounds, at {@code T10:00}, with every offset. */
    private static void dateGrid(BiConsumer<String, String> aSink)
    {
        for (String y : YEARS)
        {
            for (String m : MONTHS)
            {
                for (String d : DAYS)
                {
                    for (String o : OFFSETS)
                    {
                        aSink.accept(y + "-" + m + "-" + d + "T10:00", o);
                    }
                }
            }
        }
    }


    /** Every time shape around its bounds on a leap day, with every offset. */
    private static void timeGrid(BiConsumer<String, String> aSink)
    {
        for (String sep : SEPARATORS)
        {
            for (String h : HOURS)
            {
                for (String min : MINUTES)
                {
                    for (String sec : SECONDS)
                    {
                        for (String f : sec.length() == 3 ? FRACTIONS : List.of(""))
                        {
                            for (String o : OFFSETS)
                            {
                                aSink.accept("2024-02-29" + sep + h + ":" + min + sec + f, o);
                            }
                        }
                    }
                }
            }
        }
    }


    /** Every single-character substitution, deletion and insertion of {@code aText}. */
    private static void mutations(String aText, java.util.function.Consumer<String> aSink)
    {
        for (int at = 0; at <= aText.length(); at++)
        {
            for (int k = 0; k < EDIT_ALPHABET.length(); k++)
            {
                char c = EDIT_ALPHABET.charAt(k);
                aSink.accept(aText.substring(0, at) + c + aText.substring(at));
                if (at < aText.length())
                {
                    aSink.accept(aText.substring(0, at) + c + aText.substring(at + 1));
                }
            }
            if (at < aText.length())
            {
                aSink.accept(aText.substring(0, at) + aText.substring(at + 1));
            }
        }
    }


    /** One to three random edits of a base value. */
    private static String randomEdit(SplittableRandom aRandom)
    {
        StringBuilder b = new StringBuilder(BASES.get(aRandom.nextInt(BASES.size())));
        int edits = 1 + aRandom.nextInt(3);
        for (int e = 0; e < edits; e++)
        {
            int at = aRandom.nextInt(b.length() + 1);
            char c = EDIT_ALPHABET.charAt(aRandom.nextInt(EDIT_ALPHABET.length()));
            switch (aRandom.nextInt(3))
            {
            case 0 -> b.insert(at, c);
            case 1 -> b.replace(at, Math.min(at + 1, b.length()), String.valueOf(c));
            default -> b.deleteCharAt(Math.min(at, b.length() - 1));
            }
        }
        return b.toString();
    }


    private static String outcome(java.util.function.Supplier<String> aCall)
    {
        try
        {
            return "returned " + show(aCall.get());
        }
        catch (RuntimeException e)
        {
            return "threw " + e.getClass().getName();
        }
    }


    private static String show(String aText)
    {
        if (aText == null)
        {
            return "null";
        }
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < aText.length(); i++)
        {
            char c = aText.charAt(i);
            b.append(c < ' ' || c > '~' ? String.format(Locale.ROOT, "\\u%04X", (int) c)
                    : String.valueOf(c));
        }
        return b.append('"').toString();
    }

    /** Soundness and canonical-shape exactness over a stream of pairs, with the counts. */
    private static final class Census
    {

        private final List<String> failures = new ArrayList<>();

        private long claimed;

        private long parsed;

        private long canonicalThrows;

        private long exactThrows;

        void dateTime(String aCore, String aOffset)
        {
            boolean claim = ScalarSemantics.cannotBeIsoOffsetDateTime(aCore, aOffset);
            boolean jdkThrows = IsoOffsetPredicatePinsTest.dateTimeThrows(aCore, aOffset);
            boolean canonical = CANONICAL_DATE_TIME.matcher(aCore).matches()
                    && CANONICAL_OFFSET.matcher(aOffset).matches();
            record("date-time", aCore, aOffset, claim, jdkThrows, canonical,
                    !signedYear(aCore + aOffset));
        }


        void time(String aTime, String aOffset)
        {
            boolean claim = ScalarSemantics.cannotBeIsoOffsetTime(aTime, aOffset);
            boolean jdkThrows = IsoOffsetPredicatePinsTest.timeThrows(aTime, aOffset);
            boolean canonical = CANONICAL_TIME.matcher(aTime).matches()
                    && CANONICAL_OFFSET.matcher(aOffset).matches();
            record("time", aTime, aOffset, claim, jdkThrows, canonical, true);
        }


        private void record(String aWhich, String aCore, String aOffset, boolean aClaim,
                boolean aJdkThrows, boolean aCanonical, boolean aExact)
        {
            if (aClaim && !aJdkThrows && failures.size() < 10)
            {
                failures.add(aWhich + " unsound on " + show(aCore + aOffset));
            }
            if (aExact && aJdkThrows && !aClaim && failures.size() < 10)
            {
                failures.add(aWhich + " incomplete where it is exact " + show(aCore + aOffset)
                        + (aCanonical ? " (the canonical shape)" : ""));
            }
            claimed += aClaim ? 1 : 0;
            parsed += aJdkThrows ? 0 : 1;
            canonicalThrows += aCanonical && aJdkThrows ? 1 : 0;
            exactThrows += aExact && aJdkThrows ? 1 : 0;
        }


        void assertClean()
        {
            assertEquals(List.of(), failures);
        }


        @Override
        public String toString()
        {
            return "claimed " + claimed + ", parsed " + parsed + ", canonical throws "
                    + canonicalThrows + ", throws where exact " + exactThrows;
        }
    }


    /** The soundness rules a sabotage arm breaks, one at a time. */
    enum Break
    {
        /** {@code t} is not a {@code T} ({@code 2024-02-29t10:00z}) */
        LOWER_T_CLAIMED,
        /** a signed year is claimed ({@code -2020-…}) */
        SIGNED_YEAR_CLAIMED,
        /** a {@code '.'} without a digit is claimed ({@code :59.Z}) */
        EMPTY_FRACTION_CLAIMED,
        /** nine fraction digits are claimed */
        NINTH_DIGIT_CLAIMED,
        /** {@code +-18:00} is claimed */
        OFFSET_BOUND_CLAIMED,
        /** February 29 is claimed in every year */
        LEAP_DAY_CLAIMED,
        /** the hours-only offset {@code +05} is claimed */
        HOURS_ONLY_OFFSET_CLAIMED,
        /** a lower-case {@code z} is not a {@code Z} */
        LOWER_Z_CLAIMED,
        /** an offset's seconds group is not read ({@code +05:30:15}) */
        OFFSET_SECONDS_CLAIMED,
        /** text after a complete offset is left to the parse ({@code +01:00+01:00}) */
        STACKED_TAIL_LEFT,
        /** text after a {@code Z} is left to the parse ({@code ZZ}) */
        Z_TAIL_LEFT,
        /** a tail that opens with no offset character is left to the parse ({@code " Z"}) */
        NON_OFFSET_LEFT
    }


    /** A mirror of {@link ScalarSemantics#cannotBeIsoOffsetDateTime} with switchable breaks. */
    private static final class Mirror
    {

        private final Set<Break> breaks;

        Mirror(Set<Break> aBreaks)
        {
            breaks = aBreaks;
        }


        boolean cannotBe(String aCore, String aOffset)
        {
            String t = aCore + aOffset;
            if (at(t, 0) == '+' || at(t, 0) == '-')
            {
                return breaks.contains(Break.SIGNED_YEAR_CLAIMED) || !digits(t, 1, 5);
            }
            if (!digits(t, 0, 4) || at(t, 4) != '-' || !digits(t, 5, 7) || at(t, 7) != '-'
                    || !digits(t, 8, 10))
            {
                return true;
            }
            int sep = at(t, 10);
            if (sep != 'T' && (sep != 't' || breaks.contains(Break.LOWER_T_CLAIMED)))
            {
                return true;
            }
            int month = number(t, 5, 7);
            int day = number(t, 8, 10);
            if (!CalendarDates.isValidIsoDate(number(t, 0, 4), month, day)
                    || (breaks.contains(Break.LEAP_DAY_CLAIMED) && month == 2 && day == 29))
            {
                return true;
            }
            if (!digits(t, 11, 13) || at(t, 13) != ':' || !digits(t, 14, 16))
            {
                return true;
            }
            int second = 0;
            int end = 16;
            if (at(t, end) == ':')
            {
                if (!digits(t, 17, 19))
                {
                    return true;
                }
                second = number(t, 17, 19);
                end = 19;
                if (at(t, end) == '.')
                {
                    int n = 0;
                    while (n < 10 && digits(t, end + 1 + n, end + 2 + n))
                    {
                        n++;
                    }
                    int most = breaks.contains(Break.NINTH_DIGIT_CLAIMED) ? 9 : 10;
                    if (n >= most || (n == 0 && breaks.contains(Break.EMPTY_FRACTION_CLAIMED)))
                    {
                        return true;
                    }
                    end += 1 + n;
                }
            }
            if (number(t, 11, 13) > 23 || number(t, 14, 16) > 59 || second > 59)
            {
                return true;
            }
            return tailFails(t.substring(end));
        }


        /** The lenient offset of {@code ISO_OFFSET_DATE_TIME}, then the end of the text. */
        private boolean tailFails(String aTail)
        {
            if (aTail.isEmpty())
            {
                return true;
            }
            char first = aTail.charAt(0);
            if (first == 'Z' || (first == 'z' && !breaks.contains(Break.LOWER_Z_CLAIMED)))
            {
                return aTail.length() > 1 && !breaks.contains(Break.Z_TAIL_LEFT);
            }
            if (first != '+' && first != '-')
            {
                return first == 'z' || !breaks.contains(Break.NON_OFFSET_LEFT);
            }
            if (!digits(aTail, 1, 3))
            {
                return true;
            }
            int end = 3;
            int minutes = 0;
            int seconds = 0;
            if (group(aTail, 3) >= 0)
            {
                minutes = group(aTail, 3);
                end = 6;
                if (group(aTail, 6) >= 0 && !breaks.contains(Break.OFFSET_SECONDS_CLAIMED))
                {
                    seconds = group(aTail, 6);
                    end = 9;
                }
            }
            else if (breaks.contains(Break.HOURS_ONLY_OFFSET_CLAIMED))
            {
                return true;
            }
            if (end != aTail.length())
            {
                return !breaks.contains(Break.STACKED_TAIL_LEFT);
            }
            int hours = number(aTail, 1, 3);
            int total = (hours * 60 + minutes) * 60 + seconds;
            return hours > 23 || total > 18 * 3600
                    || (breaks.contains(Break.OFFSET_BOUND_CLAIMED) && total == 18 * 3600);
        }


        /** A {@code :dd} group of at most 59 at {@code aAt}, else {@code -1}. */
        private static int group(String aText, int aAt)
        {
            if (at(aText, aAt) != ':' || !digits(aText, aAt + 1, aAt + 3))
            {
                return -1;
            }
            int value = number(aText, aAt + 1, aAt + 3);
            return value <= 59 ? value : -1;
        }


        private static int at(String aText, int aIndex)
        {
            return aIndex < aText.length() ? aText.charAt(aIndex) : -1;
        }


        private static boolean digits(String aText, int aFrom, int aTo)
        {
            for (int i = aFrom; i < aTo; i++)
            {
                int c = at(aText, i);
                if (c < '0' || c > '9')
                {
                    return false;
                }
            }
            return true;
        }


        private static int number(String aText, int aFrom, int aTo)
        {
            return Integer.parseInt(aText.substring(aFrom, aTo));
        }
    }
}
