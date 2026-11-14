package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import net.cumba.corej.core.expr.eval.CalendarDates;
import net.cumba.corej.core.expr.eval.IsoDatePortion;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-engine-date-parse-hotspots} §8 (b): the date-part readers of {@code dy()},
 * {@code date_diff_days} and {@code is_complete_date_part} allocate nothing per call but the result
 * box. Before the plan {@code dy()} handed both ten-character date parts to
 * {@code LocalDate.parse}, whose formatter machinery allocates several hundred bytes per parse —
 * the largest single allocation item of the sdtm-big R2 run (15.8 %).
 *
 * <p>
 * ⚑ A class of its own, measured in a fresh JVM ({@link Probe}), and excluded from Pitest
 * ({@code pitest.excludedTestClasses}), the shape of {@link GroupIndexAllocationTest}: this
 * module's suite uses Mockito's inline mock maker, which retransforms classes so they allocate, and
 * Pitest's coverage instrumentation allocates inside the measured methods. Planted control C7 of
 * the plan (the decoder reading {@code s.substring(0, 10)}) reds this test and leaves the
 * differential green; it bites only through the inputs longer than ten characters, whose share is
 * asserted here.
 * </p>
 */
class IsoDatePartAllocationTest
{

    /** Calls per subject inside the measured window. */
    static final int CALLS = 1_000_000;

    /** Calls per subject before the measured window (JIT warm-up). */
    static final int WARM_UP = 200_000;

    /** A {@code Long} box: object header and {@code long} value, eight-byte aligned. */
    static final long BOX_BYTES = 24;

    /**
     * The fixed mixed input: complete dates with and without time parts, intervals, partial, masked
     * and malformed values. Against {@link #REFERENCES} every computed study day lies beyond ±127,
     * outside the {@code Long} cache, so a result box is a real allocation.
     */
    static final List<String> DATES = List.of("2012-06-15", "2012-06-15T10:30",
            "2012-06-15T10:30:45", "2012-06-15T10:30:45.123", "2013-02-28T08",
            "2014-12-31T23:59:59+01:00", "2012-06-15/2012-07-01", "2016-02-29T00:00Z",
            "2013-01-01T-:15", "2012-11-30", "2015-07-04T12:00:00", "2012-06", "2012", "2012---15",
            "----06-15T10", "2012-13-45T10:00", "2013-02-29T10:00", "banana", "2012-06-15Tbanana",
            "2014-04-31", "", "2012-6-15T10:30", "2013-09-09T09:09", "2012-02-29T12:00:00.5");

    /** The reference dates (the joined {@code DM.RFSTDTC} shapes). */
    static final List<String> REFERENCES = List.of("2010-01-01", "2010-03-15T08:00",
            "2011-07-31T09:30:00", "2017-01-01", "2009-12-31T23:59");

    private static Map<String, Long> measured;

    /**
     * Runs the probe JVM once; each test asserts one subject.
     *
     * @param dir
     *            a scratch directory for the result and the log
     * @throws Exception
     *             on a failure to start or read the probe
     */
    @BeforeAll
    static void measure(@TempDir Path dir) throws Exception
    {
        Path result = dir.resolve("allocated.txt");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process probe = new ProcessBuilder(java, "-Xmx256m",
                "-Duser.home=" + System.getProperty("user.home"), "-cp",
                System.getProperty("java.class.path"), Probe.class.getName(), result.toString())
                        .redirectErrorStream(true).redirectOutput(dir.resolve("probe.log").toFile())
                        .start();
        assertTrue(probe.waitFor(120, TimeUnit.SECONDS), "the probe JVM finished");
        assertEquals(0, probe.exitValue(), () -> read(dir.resolve("probe.log")));
        Map<String, Long> bytes = new HashMap<>();
        for (String line : Files.readAllLines(result))
        {
            if (line.startsWith("#"))
            {
                continue;
            }
            int space = line.indexOf(' ');
            bytes.put(line.substring(0, space), Long.parseLong(line.substring(space + 1)));
        }
        measured = bytes;
        System.out.println(
                "IsoDatePartAllocationTest measured (bytes in " + CALLS + " calls): " + bytes);
    }


    @Test
    void atLeastHalfOfTheInputIsLongerThanADatePart()
    {
        long longer = DATES.stream().filter(s -> s.length() > 10).count();
        assertTrue(2 * longer >= DATES.size(), () -> longer + " of " + DATES.size()
                + " inputs are longer than ten characters; C7 and the substring arm need half");
        assertTrue(REFERENCES.stream().filter(s -> s.length() > 10).count() >= 2,
                "references with a time part");
    }


    @Test
    void epochDayAllocatesNearlyNothing()
    {
        assertNearlyNothing("epochDay");
    }


    @Test
    void isCompleteAllocatesNearlyNothing()
    {
        assertNearlyNothing("isComplete");
    }


    /**
     * {@code PLAN-corej-iso-forms-date-portion}: the date-portion reader's path for every text not
     * starting with {@code P} — a value, and an interval written from its start — is a
     * {@code charAt} in front of {@link IsoDatePart#epochDay} and allocates nothing either.
     */
    @Test
    void theDatePortionReadersFastPathAllocatesNearlyNothing()
    {
        assertTrue(DATES.stream().noneMatch(s -> s.startsWith("P")), "the fast path only");
        assertNearlyNothing("isoDatePortion");
    }


    @Test
    void studyDayAllocatesAtMostItsResultBoxes()
    {
        assertResultBoxesOnly("studyDay", boxes(IsoDatePartDifferentialTest::headStudyDay));
    }


    @Test
    void daysBetweenAllocatesAtMostItsResultBoxes()
    {
        assertResultBoxesOnly("daysBetween",
                boxes((d, r) -> IsoDatePartDifferentialTest.headDaysBetween(r, d)));
    }


    @Test
    void theResultBoxCountIsNotVacuous()
    {
        // both outcomes in the measured window: boxes, and calls that answer null (the reject
        // path a planted allocation would hide in under a flat per-call bound)
        long boxes = boxes(IsoDatePartDifferentialTest::headStudyDay);
        assertTrue(boxes >= CALLS / 4 && boxes <= CALLS - CALLS / 4,
                () -> boxes + " result boxes in " + CALLS + " calls");
    }


    @Test
    void isCompleteDatePartAllocatesNearlyNothing()
    {
        assertNearlyNothing("isCompleteDatePart");
    }


    /**
     * The result boxes {@link Probe#run} allocates in its measured window: the calls whose answer,
     * by the start HEAD oracle (never the code under test), is a value outside the {@code Long}
     * cache. {@code run} pairs {@code DATES[i % size]} with {@code REFERENCES[i % size]}.
     */
    private static long boxes(BiFunction<String, String, @Nullable Long> oracle)
    {
        boolean[][] boxed = new boolean[DATES.size()][REFERENCES.size()];
        for (int d = 0; d < DATES.size(); d++)
        {
            for (int r = 0; r < REFERENCES.size(); r++)
            {
                Long v = oracle.apply(DATES.get(d), REFERENCES.get(r));
                boxed[d][r] = v != null && (v < Byte.MIN_VALUE || v > Byte.MAX_VALUE);
            }
        }
        long boxes = 0;
        for (int i = 0; i < CALLS; i++)
        {
            boxes += boxed[i % DATES.size()][i % REFERENCES.size()] ? 1 : 0;
        }
        return boxes;
    }


    private static void assertResultBoxesOnly(String subject, long boxes)
    {
        long bytes = measured.get(subject);
        long allowed = boxes * BOX_BYTES + 1024;
        assertTrue(bytes <= allowed,
                () -> subject + " allocated " + bytes + " B in " + CALLS + " calls; at most "
                        + allowed + " B (" + boxes + " result boxes of " + BOX_BYTES
                        + " B, plus 1 KB) is allowed");
    }


    private static void assertNearlyNothing(String subject)
    {
        long bytes = measured.get(subject);
        assertTrue(bytes < 1024, () -> subject + " allocated " + bytes + " B in " + CALLS
                + " calls (" + bytes / CALLS + " B per call; under 1 KB in total is allowed)");
    }


    private static String read(Path p)
    {
        try
        {
            return Files.readString(p);
        }
        catch (IOException e)
        {
            return e.toString();
        }
    }

    /** The measurement, in its own JVM: one line {@code subject bytes} per subject. */
    static final class Probe
    {

        private static long sink;

        /**
         * The last result box, kept so it escapes: without it C2 may scalar-replace an inlined
         * call's box, the measured bytes fall below the box count and hide an allocation elsewhere
         * on the path (measured: a planted 16 B on the reject path lowered the total).
         */
        private static @Nullable Long kept;

        private Probe()
        {
        }


        /**
         * Measures each subject after a warm-up.
         *
         * @param args
         *            the result file
         * @throws Exception
         *             on a failure to write it
         */
        public static void main(String[] args) throws Exception
        {
            com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory
                    .getThreadMXBean();
            if (!mx.isThreadAllocatedMemorySupported() || !mx.isThreadAllocatedMemoryEnabled())
            {
                throw new IllegalStateException("this JVM cannot measure per-thread allocation");
            }
            String[] dates = DATES.toArray(new String[0]);
            String[] refs = REFERENCES.toArray(new String[0]);
            StringBuilder out = new StringBuilder();
            for (String subject : List.of("epochDay", "isComplete", "studyDay", "daysBetween",
                    "isCompleteDatePart", "isoDatePortion"))
            {
                run(subject, dates, refs, WARM_UP);
                long before = mx.getCurrentThreadAllocatedBytes();
                run(subject, dates, refs, CALLS);
                long allocated = mx.getCurrentThreadAllocatedBytes() - before;
                out.append(subject).append(' ').append(allocated).append('\n');
            }
            Files.writeString(Path.of(args[0]),
                    out.toString() + "# sink " + sink + " " + kept + "\n");
        }


        private static void run(String subject, String[] dates, String[] refs, int calls)
        {
            long acc = 0;
            for (int i = 0; i < calls; i++)
            {
                String d = dates[i % dates.length];
                String r = refs[i % refs.length];
                switch (subject)
                {
                case "epochDay" -> acc += IsoDatePart.epochDay(d) + IsoDatePart.epochDay(r);
                case "isComplete" -> acc += IsoDatePart.isComplete(d) ? 1 : 0;
                case "studyDay" ->
                {
                    Long v = StudyDay.studyDay(d, r);
                    kept = v;
                    acc += v == null ? 7 : v;
                }
                case "daysBetween" ->
                {
                    Long v = DateDiffDays.daysBetween(r, d);
                    kept = v;
                    acc += v == null ? 7 : v;
                }
                case "isCompleteDatePart" -> acc += CalendarDates.isCompleteDatePart(d) ? 1 : 0;
                case "isoDatePortion" -> acc += IsoDatePortion.epochDay(d)
                        + IsoDatePortion.epochDay(r);
                default -> throw new IllegalArgumentException(subject);
                }
            }
            sink += acc;
        }
    }
}
