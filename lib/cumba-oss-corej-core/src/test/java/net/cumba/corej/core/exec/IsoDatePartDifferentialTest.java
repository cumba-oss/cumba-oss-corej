package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.SplittableRandom;
import java.util.TreeSet;
import java.util.function.Consumer;
import net.cumba.corej.core.expr.eval.CalendarDates;
import net.cumba.corej.core.expr.eval.IsoDatePortion;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-date-parse-hotspots} §8 (a): the semantic proof that the date-part readers of
 * {@code dy()} ({@link StudyDay#studyDay}), {@code date_diff_days}
 * ({@link DateDiffDays#daysBetween}) and {@code is_complete_date_part}
 * ({@link CalendarDates#isCompleteDatePart}) answer exactly what they answered before the plan.
 *
 * <p>
 * The oracles are the start HEAD's verdicts, never the code under test (plan DP-T4): for
 * {@code studyDay} / {@code daysBetween} a hand copy of the start HEAD bodies
 * ({@code LocalDate.parse} of the ten-character prefix and {@code ChronoUnit.DAYS.between}); for
 * {@code isCompleteDatePart} the public, unchanged {@link CalendarDates#isCompleteDate} of the
 * prefix; for the epoch day the JDK's {@code LocalDate.parse(…).toEpochDay()}. The population is
 * generated from a fixed seed: every date {@code 0000-01-01} … {@code 9999-12-31}, every calendar
 * boundary of every year, single-character mutations of five canonical dates (non-ASCII digits
 * included), decorated dates, the shared {@link IsoDateCorpus} and seeded random strings; and 200
 * 000 date pairs with per-category floors. Every disagreement is collected and the list must be
 * empty; floors on the population keep the comparison from passing vacuously.
 * </p>
 * <p>
 * &#9873; <b>A guard against the start HEAD's answers — except where a plan moved them on
 * purpose</b> ({@code PLAN-corej-iso-forms-date-portion}, RV-O23 M2): {@code is_complete_date_part}
 * reads a duration before an end ({@code PT2H/2003-12-15T10:00}) through {@link IsoDatePortion}
 * since DP-Q1 (b), so its arm against the start HEAD verdict runs on every input <b>not</b>
 * starting with {@code P}, and a {@code P} arm checks the rest against the new reader (whose
 * correctness is {@code IsoDatePortionTest}'s brute-force oracle). Only {@link IsoDateCorpus} feeds
 * a {@code P}: the mutation and random alphabet holds none, so the {@code studyDay} /
 * {@code daysBetween} pair arms — decorated dates and a fixed rejected list — never see one and
 * keep the start HEAD oracle whole. A generator that starts producing {@code P} must restrict them
 * too.
 * </p>
 */
class IsoDatePartDifferentialTest
{

    private static final long SEED = 0x1D5_2026_1105L;

    /** The mutation and random-string alphabet: ASCII, then two non-ASCII digits. */
    private static final String ALPHABET = "0129-+T: Z/.\ta٣２";

    private static final String NON_ASCII_DIGITS = "٣２";

    private static final List<String> CANONICAL = List.of("2012-06-15", "2000-02-29", "1900-02-28",
            "0000-01-01", "9999-12-31");

    private static final List<String> TAILS = List.of("", "T", "T10", "T10:30", "T10:30:45",
            "T10:30:45.123", "Z", "+01:00", "/2013-01-01", " ", "  x", "-", "T-:15", "banana");

    private static final List<String> PREFIXES = List.of(" ", "+", "-");

    private static final String[] MONTHS =
    {
            "00", "01", "02", "03", "04", "06", "09", "11", "12", "13", "19", "20", "99"
    };

    private static final String[] DAYS =
    {
            "00", "01", "28", "29", "30", "31", "32", "39", "40", "99"
    };

    private static final int RANDOM_STRINGS = 500_000;

    /** The size of input (1): the days of 0000-01-01 … 9999-12-31. */
    private static final long EVERY_DATE = 3_652_425L;

    /** The size of the whole single-input population (1)–(5), measured and pinned. */
    private static final long TOTAL_INPUTS = 5_531_401L;

    /**
     * The inputs starting with {@code P} — all from {@link IsoDateCorpus} — that the {@code P} arm
     * of {@code is_complete_date_part} reads, measured and pinned.
     */
    private static final long P_INPUTS = 27L;

    private static final int PAIRS = 200_000;

    private static final int FIRST_EPOCH_DAY = (int) LocalDate.of(0, 1, 1).toEpochDay();

    private static final int LAST_EPOCH_DAY = (int) LocalDate.of(9999, 12, 31).toEpochDay();

    private static Singles singles;

    private static Pairs pairs;

    /**
     * The whole differential: one pass over the population, then every arm.
     *
     * <p>
     * One test, not one per arm: the pass used to run in a class-level {@code @BeforeAll}, which a
     * mutation tester runs again for every test it runs on its own and counts in no test's measured
     * time — so each arm's time limit, derived from a few milliseconds, cut the pass (seconds)
     * short on every mutant that reached it, and each such mutant was recorded as timed out without
     * the comparison ever being made. Here the pass is part of the measured test.
     * </p>
     *
     * @throws InterruptedException
     *             if interrupted while waiting for the pass
     */
    @Test
    void everyArmAnswersTheStartHeadVerdict() throws InterruptedException
    {
        compare();
        assertAll(this::theTwoStartHeadOraclesAgreeOnEveryInput, this::epochDayAnswersTheJdkParser,
                this::isCompleteAnswersTheStartHeadVerdict,
                this::isCompleteDatePartAnswersTheStartHeadVerdict,
                this::isCompleteDatePartOfAPReadsTheDatePortion,
                this::theSingleInputPopulationIsNotVacuous,
                this::studyDayAnswersTheStartHeadVerdict,
                this::daysBetweenAnswersTheStartHeadVerdict,
                this::thePairPopulationMeetsItsCategoryFloors);
    }


    /**
     * One pass over the population, on a thread of its own: the oracle {@code LocalDate.parse}
     * throws for each of about a million rejected inputs, and an exception's cost grows with the
     * stack it records — under the test runner's stack the pass took twice as long.
     *
     * @throws InterruptedException
     *             if interrupted while waiting for the pass
     */
    private static void compare() throws InterruptedException
    {
        Throwable[] failure = new Throwable[1];
        Thread pass = new Thread(() ->
        {
            try
            {
                Singles s = new Singles();
                s.everyDate = inputs(s);
                Pairs p = new Pairs();
                p.run();
                singles = s;
                pairs = p;
            }
            catch (RuntimeException | Error e)
            {
                failure[0] = e;
            }
        }, "iso-date-part-differential");
        pass.start();
        pass.join();
        if (failure[0] != null)
        {
            throw new AssertionError("the differential pass failed", failure[0]);
        }
    }

    // ---------------------------------------------------------------- the single-input arms


    private void theTwoStartHeadOraclesAgreeOnEveryInput()
    {
        // plan F4: CalendarDates.isCompleteDatePart's language is exactly LocalDate.parse's over
        // the ten-character prefix — the premise that lets one decoder replace both
        assertEmpty("F4 (isCompleteDatePart oracle vs LocalDate.parse oracle)", singles.f4);
    }


    private void epochDayAnswersTheJdkParser()
    {
        assertEmpty("IsoDatePart.epochDay", singles.epochDay);
    }


    private void isCompleteAnswersTheStartHeadVerdict()
    {
        assertEmpty("IsoDatePart.isComplete", singles.isComplete);
    }


    private void isCompleteDatePartAnswersTheStartHeadVerdict()
    {
        assertEmpty("CalendarDates.isCompleteDatePart", singles.completeDatePart);
    }


    private void isCompleteDatePartOfAPReadsTheDatePortion()
    {
        assertEmpty("CalendarDates.isCompleteDatePart, P arm", singles.completeDatePartOfP);
        assertEquals(P_INPUTS, singles.pInputs, "inputs starting with P");
        // both answers among them: a determined computed start, and none
        assertTrue(singles.pPortions >= 1 && singles.pPortions < singles.pInputs,
                () -> singles.pPortions + " of " + singles.pInputs + " have a date portion");
    }


    private void theSingleInputPopulationIsNotVacuous()
    {
        // the accepted floor alone cannot see a shrunken (1): (2) and (5) feed accepted dates too
        assertEquals(EVERY_DATE, singles.everyDate,
                "input (1): every date 0000-01-01 … 9999-12-31");
        assertTrue(singles.accepted >= EVERY_DATE,
                () -> "accepted inputs: " + singles.accepted + " < " + EVERY_DATE);
        assertTrue(singles.rejectedAtLeastTen >= 100_000L,
                () -> "rejected inputs of length >= 10: " + singles.rejectedAtLeastTen);
        for (int k = 0; k < NON_ASCII_DIGITS.length(); k++)
        {
            char c = NON_ASCII_DIGITS.charAt(k);
            assertTrue(singles.nonAsciiDigitRows[k] >= 10, () -> "rows with the non-ASCII digit U+"
                    + Integer.toHexString(c) + " in a digit position");
        }
        // the generators are deterministic, so the population is pinned exactly: (1) 3 652 425,
        // (2) 1 300 000, (3), (4), the shared IsoDateCorpus and (5)'s random strings; a change to
        // a generator or to IsoDateCorpus moves this figure and must re-pin it on purpose
        assertEquals(TOTAL_INPUTS, singles.total, "inputs (1)–(5)");
    }

    // ---------------------------------------------------------------- the pair arms


    private void studyDayAnswersTheStartHeadVerdict()
    {
        assertEmpty("StudyDay.studyDay", pairs.studyDay);
    }


    private void daysBetweenAnswersTheStartHeadVerdict()
    {
        assertEmpty("DateDiffDays.daysBetween", pairs.daysBetween);
    }


    private void thePairPopulationMeetsItsCategoryFloors()
    {
        assertTrue(pairs.sameDay >= 1_000, () -> "same day (study day 1): " + pairs.sameDay);
        assertTrue(pairs.dayBefore >= 1_000,
                () -> "a day before (study day -1): " + pairs.dayBefore);
        assertTrue(pairs.dayAfter >= 1_000, () -> "a day after (study day 2): " + pairs.dayAfter);
        assertTrue(pairs.referenceAfter >= 1_000,
                () -> "reference after the date (negative): " + pairs.referenceAfter);
        assertTrue(pairs.spansLeapDay >= 1_000,
                () -> "spanning a 29 February: " + pairs.spansLeapDay);
        assertTrue(pairs.nullAnswers >= 1_000, () -> "null answers: " + pairs.nullAnswers);
        assertTrue(pairs.valueAnswers >= 1_000, () -> "value answers: " + pairs.valueAnswers);
    }

    // ---------------------------------------------------------------- oracles (start HEAD)


    /** {@code LocalDate.parse} of the ten-character prefix, {@code null} when it is not a date. */
    static @Nullable Long oracleEpochDay(String s)
    {
        if (s.length() < 10)
        {
            return null;
        }
        try
        {
            return LocalDate.parse(s.substring(0, 10)).toEpochDay();
        }
        catch (DateTimeParseException _)
        {
            return null;
        }
    }


    /** The start HEAD's {@code CalendarDates.isCompleteDatePart}, over the unchanged public API. */
    static boolean oracleIsCompleteDatePart(@Nullable String s)
    {
        return s != null && s.length() >= 10 && CalendarDates.isCompleteDate(s.substring(0, 10));
    }


    /** Hand copy of {@code StudyDay.studyDay} at the start HEAD ({@code cumba-corej a86d768d}). */
    static @Nullable Long headStudyDay(String aDate, String aReference)
    {
        if (aDate.length() < 10 || aReference.length() < 10)
        {
            return null;
        }
        try
        {
            LocalDate date = LocalDate.parse(aDate.substring(0, 10));
            LocalDate ref = LocalDate.parse(aReference.substring(0, 10));
            long days = ChronoUnit.DAYS.between(ref, date);
            return days >= 0 ? days + 1 : days;
        }
        catch (DateTimeParseException _)
        {
            return null;
        }
    }


    /** Hand copy of {@code DateDiffDays.daysBetween} at the start HEAD ({@code a86d768d}). */
    static @Nullable Long headDaysBetween(String aReference, String aDate)
    {
        if (aDate.length() < 10 || aReference.length() < 10)
        {
            return null;
        }
        try
        {
            LocalDate ref = LocalDate.parse(aReference.substring(0, 10));
            LocalDate date = LocalDate.parse(aDate.substring(0, 10));
            return ChronoUnit.DAYS.between(ref, date);
        }
        catch (DateTimeParseException _)
        {
            return null;
        }
    }

    // ---------------------------------------------------------------- the population


    /**
     * Feeds §8 (a) inputs (1)–(5) to {@code sink}.
     *
     * @param sink
     *            the consumer of every input
     * @return the number of inputs (1) fed, every date {@code 0000-01-01} … {@code 9999-12-31}
     */
    static long inputs(Consumer<String> sink)
    {
        // (1) every date 0000-01-01 … 9999-12-31
        long everyDate = 0;
        for (int y = 0; y <= 9999; y++)
        {
            for (int m = 1; m <= 12; m++)
            {
                int length = YearMonth.of(y, m).lengthOfMonth();
                for (int d = 1; d <= length; d++)
                {
                    sink.accept(date(y, m, d));
                    everyDate++;
                }
            }
        }
        // (2) every calendar boundary of every year
        for (int y = 0; y <= 9999; y++)
        {
            String year = pad4(y);
            for (String m : MONTHS)
            {
                for (String d : DAYS)
                {
                    sink.accept(year + "-" + m + "-" + d);
                }
            }
        }
        // (3) single-character mutations, with and without a time tail
        for (String base : CANONICAL)
        {
            for (String s : List.of(base, base + "T10:30"))
            {
                mutations(s, sink);
            }
        }
        // (4) decorations, and every truncation to lengths 0–12
        for (String base : CANONICAL)
        {
            List<String> decorated = new ArrayList<>();
            for (String tail : TAILS)
            {
                decorated.add(base + tail);
            }
            for (String prefix : PREFIXES)
            {
                decorated.add(prefix + base);
            }
            for (String s : decorated)
            {
                sink.accept(s);
                for (int n = 0; n <= Math.min(12, s.length()); n++)
                {
                    sink.accept(s.substring(0, n));
                }
            }
        }
        // (5) the shared ISO corpus and seeded random strings of length 8–13
        IsoDateCorpus.all().forEach(sink);
        SplittableRandom random = new SplittableRandom(SEED);
        char[] buffer = new char[13];
        for (int i = 0; i < RANDOM_STRINGS; i++)
        {
            int n = 8 + random.nextInt(6);
            for (int k = 0; k < n; k++)
            {
                buffer[k] = ALPHABET.charAt(random.nextInt(ALPHABET.length()));
            }
            sink.accept(new String(buffer, 0, n));
        }
        return everyDate;
    }


    private static void mutations(String s, Consumer<String> sink)
    {
        for (int pos = 0; pos <= s.length(); pos++)
        {
            for (int k = 0; k < ALPHABET.length(); k++)
            {
                char c = ALPHABET.charAt(k);
                if (pos < s.length() && s.charAt(pos) != c)
                {
                    sink.accept(s.substring(0, pos) + c + s.substring(pos + 1));
                }
                sink.accept(s.substring(0, pos) + c + s.substring(pos));
            }
            if (pos < s.length())
            {
                sink.accept(s.substring(0, pos) + s.substring(pos + 1));
            }
        }
    }


    static String date(int y, int m, int d)
    {
        return pad4(y) + (m < 10 ? "-0" : "-") + m + (d < 10 ? "-0" : "-") + d;
    }


    private static String pad4(int y)
    {
        String s = Integer.toString(y);
        return "0000".substring(s.length()) + s;
    }


    private static void assertEmpty(String arm, Disagreements found)
    {
        assertTrue(found.count == 0,
                () -> arm + ": " + found.count
                        + " disagreements (input / production / oracle), first "
                        + found.first.size() + ":\n  " + String.join("\n  ", found.first));
    }

    /** Disagreements of one arm: the count and the first ones, sorted. */
    static final class Disagreements
    {

        long count;

        final TreeSet<String> first = new TreeSet<>();

        void check(String input, @Nullable Object production, @Nullable Object oracle)
        {
            if (!Objects.equals(production, oracle))
            {
                add(input, String.valueOf(production), String.valueOf(oracle));
            }
        }


        void add(String input, String production, String oracle)
        {
            count++;
            if (first.size() < 40)
            {
                first.add("'" + escape(input) + "' / " + production + " / " + oracle);
            }
        }


        private static String escape(String s)
        {
            StringBuilder b = new StringBuilder();
            for (int k = 0; k < s.length(); k++)
            {
                char c = s.charAt(k);
                b.append(c >= 0x20 && c < 0x7f ? String.valueOf(c)
                        : String.format("\\u%04x", (int) c));
            }
            return b.toString();
        }
    }


    /** The single-input arms, one pass over the population. */
    static final class Singles implements Consumer<String>
    {

        long total;

        long everyDate;

        long accepted;

        long rejectedAtLeastTen;

        final long[] nonAsciiDigitRows = new long[NON_ASCII_DIGITS.length()];

        final Disagreements f4 = new Disagreements();

        final Disagreements completeDatePart = new Disagreements();

        final Disagreements completeDatePartOfP = new Disagreements();

        long pInputs;

        long pPortions;

        final Disagreements epochDay = new Disagreements();

        final Disagreements isComplete = new Disagreements();

        @Override
        public void accept(String s)
        {
            total++;
            Long epoch = oracleEpochDay(s);
            boolean complete = oracleIsCompleteDatePart(s);
            if (epoch != null)
            {
                accepted++;
            }
            else if (s.length() >= 10)
            {
                rejectedAtLeastTen++;
            }
            countNonAsciiDigits(s);
            f4.check(s, complete, epoch != null);
            long expected = epoch == null ? IsoDatePart.NOT_A_DATE : epoch;
            try
            {
                long production = IsoDatePart.epochDay(s);
                if (production != expected)
                {
                    epochDay.add(s, Long.toString(production), Long.toString(expected));
                }
            }
            catch (RuntimeException e)
            {
                epochDay.add(s, "threw " + e, Long.toString(expected));
            }
            try
            {
                isComplete.check(s, IsoDatePart.isComplete(s), complete);
            }
            catch (RuntimeException e)
            {
                isComplete.add(s, "threw " + e, String.valueOf(complete));
            }
            if (!s.isEmpty() && s.charAt(0) == 'P')
            {
                pInputs++;
                boolean portion = IsoDatePortion.epochDay(s) != IsoDatePart.NOT_A_DATE;
                pPortions += portion ? 1 : 0;
                try
                {
                    completeDatePartOfP.check(s, CalendarDates.isCompleteDatePart(s), portion);
                }
                catch (RuntimeException e)
                {
                    completeDatePartOfP.add(s, "threw " + e, String.valueOf(portion));
                }
                return;
            }
            try
            {
                completeDatePart.check(s, CalendarDates.isCompleteDatePart(s), complete);
            }
            catch (RuntimeException e)
            {
                completeDatePart.add(s, "threw " + e, String.valueOf(complete));
            }
        }


        private void countNonAsciiDigits(String s)
        {
            if (s.length() < 10)
            {
                return;
            }
            for (int i : new int[]
            {
                    0, 1, 2, 3, 5, 6, 8, 9
            })
            {
                int k = NON_ASCII_DIGITS.indexOf(s.charAt(i));
                if (k >= 0)
                {
                    nonAsciiDigitRows[k]++;
                }
            }
        }
    }


    /** The pair arms: {@code studyDay} and {@code daysBetween} over 200 000 seeded pairs. */
    static final class Pairs
    {

        final Disagreements studyDay = new Disagreements();

        final Disagreements daysBetween = new Disagreements();

        long sameDay;

        long dayBefore;

        long dayAfter;

        long referenceAfter;

        long spansLeapDay;

        long nullAnswers;

        long valueAnswers;

        private final SplittableRandom random = new SplittableRandom(SEED ^ 0x5EED);

        private final List<String> rejected = new ArrayList<>();

        void run()
        {
            for (String base : CANONICAL)
            {
                mutations(base + "T10:30", s ->
                {
                    if (oracleEpochDay(s) == null)
                    {
                        rejected.add(s);
                    }
                });
            }
            rejected.addAll(List.of("", "2012", "2012-06", "2012---15", "----06-15T10", "banana",
                    "2012-02-30", "2013-02-29T10:00", "2012-6-15T10:30"));
            for (int i = 0; i < PAIRS; i++)
            {
                LocalDate ref = randomDate();
                String date;
                String reference = decorate(ref);
                switch (i % 8)
                {
                case 0 -> date = decorate(ref);
                case 1 -> date = decorate(ref.minusDays(1));
                case 2 -> date = decorate(ref.plusDays(1));
                case 3 -> date = decorate(ref.minusDays(1 + random.nextInt(4_000)));
                case 4 ->
                {
                    int y = 4 * random.nextInt(2_500);
                    LocalDate leapRef = LocalDate.of(y, 2, 1 + random.nextInt(28));
                    reference = decorate(leapRef);
                    date = decorate(LocalDate.of(y, 3, 1 + random.nextInt(31)));
                }
                case 5 ->
                {
                    int y = random.nextInt(9_999);
                    reference = decorate(LocalDate.of(y, 12, 31 - random.nextInt(3)));
                    date = decorate(LocalDate.of(y + 1, 1, 1 + random.nextInt(3)));
                }
                case 6 ->
                {
                    date = rejected.get(random.nextInt(rejected.size()));
                    if (random.nextBoolean())
                    {
                        String swap = date;
                        date = reference;
                        reference = swap;
                    }
                }
                default -> date = decorate(randomDate());
                }
                compare(date, reference);
            }
        }


        private void compare(String date, String reference)
        {
            Long head = headStudyDay(date, reference);
            String input = date + " | " + reference;
            try
            {
                studyDay.check(input, StudyDay.studyDay(date, reference), head);
            }
            catch (RuntimeException e)
            {
                studyDay.add(input, "threw " + e, String.valueOf(head));
            }
            Long headDiff = headDaysBetween(reference, date);
            try
            {
                daysBetween.check(input, DateDiffDays.daysBetween(reference, date), headDiff);
            }
            catch (RuntimeException e)
            {
                daysBetween.add(input, "threw " + e, String.valueOf(headDiff));
            }
            if (head == null)
            {
                nullAnswers++;
                return;
            }
            valueAnswers++;
            long day = head;
            sameDay += day == 1 ? 1 : 0;
            dayBefore += day == -1 ? 1 : 0;
            dayAfter += day == 2 ? 1 : 0;
            referenceAfter += day < 0 ? 1 : 0;
            LocalDate d = LocalDate.parse(date.substring(0, 10));
            LocalDate r = LocalDate.parse(reference.substring(0, 10));
            spansLeapDay += containsLeapDay(d.isBefore(r) ? d : r, d.isBefore(r) ? r : d) ? 1 : 0;
        }


        private LocalDate randomDate()
        {
            return LocalDate
                    .ofEpochDay(FIRST_EPOCH_DAY + random.nextInt(LAST_EPOCH_DAY - FIRST_EPOCH_DAY));
        }


        private String decorate(LocalDate d)
        {
            if (d.getYear() < 0 || d.getYear() > 9999)
            {
                return "banana";
            }
            String text = date(d.getYear(), d.getMonthValue(), d.getDayOfMonth());
            return text + TAILS.get(random.nextInt(TAILS.size()));
        }


        /** {@code true} iff a 29 February lies in {@code [lo, hi]}. */
        private static boolean containsLeapDay(LocalDate lo, LocalDate hi)
        {
            for (int y = lo.getYear(); y <= hi.getYear() && y <= lo.getYear() + 8; y++)
            {
                if (YearMonth.of(y, 2).isValidDay(29))
                {
                    LocalDate leap = LocalDate.of(y, 2, 29);
                    if (!leap.isBefore(lo))
                    {
                        return !leap.isAfter(hi);
                    }
                }
            }
            return false;
        }
    }
}
