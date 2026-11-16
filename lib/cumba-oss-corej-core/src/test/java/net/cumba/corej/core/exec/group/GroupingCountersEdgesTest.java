package net.cumba.corej.core.exec.group;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.datatable.IColumnReader;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * The timing and reader-kind arithmetic of {@link GroupingCounters}: build times are measured from
 * a {@code start} the test sets SECONDS in the past, so the recorded nanoseconds are known to
 * within the test's own run time and the sums, the repeat share and the summary's milliseconds can
 * be asserted as numbers.
 */
class GroupingCountersEdgesTest
{

    private static final long SECOND = 1_000_000_000L;

    /** A tolerance far above the test's own run time and far below any mutated figure. */
    private static final long SLACK = 3 * SECOND;

    private static final Pattern MS = Pattern.compile("\\((\\d+) ms of (\\d+) ms\\)");

    private static void assertAbout(long expected, long actual, String what)
    {
        assertTrue(actual >= expected && actual < expected + SLACK,
                what + ": " + actual + " ns, expected about " + expected);
    }


    /** Records one build of {@code table} on column 0 that started {@code seconds} ago. */
    private static void built(IDataTable table, long seconds)
    {
        GroupingCounters.built(System.nanoTime() - seconds * SECOND, table, new int[]
        {
                0
        }, null, "keep");
    }


    /**
     * Three identical builds of 10, 20 and 30 s and one other of 5 s: 65 s of builds, of which the
     * repeats are two thirds of the identical key's 60 s — 40 s; the summary shows both in ms.
     */
    @Test
    void buildAndRepeatTimesAreTheMeasuredSpans()
    {
        GroupingCounters counters = new GroupingCounters();
        IDataTable t = MockTable.of().name("T").col("S", "a", "b").build();
        IDataTable other = MockTable.of().name("O").col("S", "a").build();
        try (var _ = GroupingCounters.bind(counters))
        {
            built(t, 10);
            built(t, 20);
            built(t, 30);
            built(other, 5);
        }
        assertEquals(4, counters.builds());
        assertEquals(2, counters.repeats());
        assertAbout(65 * SECOND, counters.buildNanos(), "build time");
        assertAbout(40 * SECOND, counters.repeatNanos(), "repeat time");
        Matcher m = MS.matcher(counters.summary());
        assertTrue(m.find(), counters.summary());
        long repeatMs = Long.parseLong(m.group(1));
        long buildMs = Long.parseLong(m.group(2));
        assertTrue(repeatMs >= 40_000 && repeatMs < 43_000, counters.summary());
        assertTrue(buildMs >= 65_000 && buildMs < 68_000, counters.summary());
    }


    /** A build never repeated adds nothing to the repeat time. */
    @Test
    void aSingleBuildHasNoRepeatTime()
    {
        GroupingCounters counters = new GroupingCounters();
        IDataTable t = MockTable.of().name("T").col("S", "a").build();
        try (var _ = GroupingCounters.bind(counters))
        {
            built(t, 10);
        }
        assertEquals(0, counters.repeatNanos());
        assertAbout(10 * SECOND, counters.buildNanos(), "build time");
    }


    /** {@code current()} is the bound instance while bound and nothing after the scope closes. */
    @Test
    void currentIsTheBoundInstance()
    {
        GroupingCounters counters = new GroupingCounters();
        // no premise on the state before binding: a mutant that leaves a binding behind on a
        // reused Pitest thread must not fail a later mutant here (RV-PF LOW-5)
        try (var _ = GroupingCounters.bind(counters))
        {
            assertSame(counters, GroupingCounters.current());
        }
        assertNull(GroupingCounters.current());
    }


    /** Every reader kind is counted under its own name; a folded column also as regex-folded. */
    @Test
    void eachReaderKindIsCountedUnderItsName()
    {
        GroupingCounters counters = new GroupingCounters();
        try (var _ = GroupingCounters.bind(counters))
        {
            GroupingCounters.column(IColumnReader.Kind.UNION, true, 4);
            GroupingCounters.column(IColumnReader.Kind.UNION, false, 4);
            GroupingCounters.column(IColumnReader.Kind.DIRECT, false, 4);
            GroupingCounters.column(IColumnReader.Kind.SLOW, false, 7);
        }
        String s = counters.summary();
        assertTrue(s.contains("direct 1 / union 2 / slow 1 (7 slow cells) / regex-folded 1"), s);
        assertEquals(7, counters.slowCells());
    }

}
