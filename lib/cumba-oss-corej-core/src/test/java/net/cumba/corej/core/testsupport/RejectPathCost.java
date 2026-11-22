package net.cumba.corej.core.testsupport;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.util.function.LongSupplier;

/**
 * Test support for the reject-path pins of PLAN-engine-exceptions-as-control-flow (section 4.7,
 * table 2: "one pin per site that the reject path is taken"): whether a site answers a text the
 * {@code NumberText} probe refuses <b>without</b> reaching its JDK parse and catch. The answer is
 * the same either way, so the path is observed by its cost: a thrown {@link NumberFormatException}
 * allocates its object, its message and its stack trace (several hundred bytes on any stack), while
 * the probe allocates nothing.
 *
 * <p>
 * The pin compares two texts on the same path, measured per thread
 * ({@code getCurrentThreadAllocatedBytes}): one the probe refuses, and one of the same length that
 * only the JDK refuses &mdash; the positive control, which proves the instrument sees a throw on
 * that path. Whatever the path allocates besides the throw is the same in both arms and cancels;
 * the least of several alternating passes, after a warm-up, keeps a one-off JIT or class-loading
 * event out. Without the probe both arms throw and the gap is about zero, so a pin is red-first.
 * </p>
 *
 * <p>
 * ⚑ A copy of {@code cumba-datatable}'s test-support class of the same name (the package differs;
 * the datatable modules' copies are byte-identical among themselves): this module has no test-jar
 * dependency on them.
 * </p>
 */
public final class RejectPathCost
{

    /**
     * The least gap, in bytes per refused text, that counts as "the control threw and the probe did
     * not" (a throw costs 800 bytes and more, measured on JDK 25 on a shallow stack).
     */
    public static final long MIN_GAP_BYTES = 200;

    private static final int WARM_UP_RUNS = 3;

    private static final int PASSES = 5;

    private RejectPathCost()
    {
    }


    /**
     * Asserts that a site answers the probe-refused texts without a throw, counting what the
     * calling thread allocates.
     *
     * @param aSite
     *            the site, for the message.
     * @param aRejectsPerRun
     *            how many refused texts one run of either arm feeds the site.
     * @param aProbeRefused
     *            one run over texts the probe refuses.
     * @param aJdkOnlyRefused
     *            one run over as many texts of the same lengths that pass the probe and that the
     *            JDK refuses (the control).
     */
    public static void assertProbeRefusesWithoutThrow(String aSite, int aRejectsPerRun,
            Runnable aProbeRefused, Runnable aJdkOnlyRefused)
    {
        com.sun.management.ThreadMXBean mx = threadBean();
        assertGap(aSite, aRejectsPerRun, aProbeRefused, aJdkOnlyRefused,
                mx::getCurrentThreadAllocatedBytes);
    }


    /**
     * As {@link #assertProbeRefusesWithoutThrow}, counting what every thread allocates: for a site
     * a reader runs on a worker thread (the calling thread never sees its throw). The other threads
     * of the JVM add a little noise to both arms, which the least of the passes keeps out.
     *
     * @param aSite
     *            the site, for the message.
     * @param aRejectsPerRun
     *            how many refused texts one run of either arm feeds the site.
     * @param aProbeRefused
     *            one run over texts the probe refuses.
     * @param aJdkOnlyRefused
     *            one run over as many texts of the same lengths that pass the probe and that the
     *            JDK refuses (the control).
     */
    public static void assertProbeRefusesWithoutThrowOnAnyThread(String aSite, int aRejectsPerRun,
            Runnable aProbeRefused, Runnable aJdkOnlyRefused)
    {
        com.sun.management.ThreadMXBean mx = threadBean();
        assertGap(aSite, aRejectsPerRun, aProbeRefused, aJdkOnlyRefused,
                mx::getTotalThreadAllocatedBytes);
    }


    private static com.sun.management.ThreadMXBean threadBean()
    {
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory
                .getThreadMXBean();
        assertTrue(mx.isThreadAllocatedMemorySupported() && mx.isThreadAllocatedMemoryEnabled(),
                "this JVM cannot measure per-thread allocation: the pin would prove nothing");
        return mx;
    }


    private static void assertGap(String aSite, int aRejectsPerRun, Runnable aProbeRefused,
            Runnable aJdkOnlyRefused, LongSupplier aAllocatedBytes)
    {
        for (int i = 0; i < WARM_UP_RUNS; i++)
        {
            aProbeRefused.run();
            aJdkOnlyRefused.run();
        }
        long refused = Long.MAX_VALUE;
        long control = Long.MAX_VALUE;
        for (int pass = 0; pass < PASSES; pass++)
        {
            refused = Math.min(refused,
                    bytesPerReject(aAllocatedBytes, aProbeRefused, aRejectsPerRun));
            control = Math.min(control,
                    bytesPerReject(aAllocatedBytes, aJdkOnlyRefused, aRejectsPerRun));
        }
        long gap = control - refused;
        assertTrue(gap >= MIN_GAP_BYTES,
                aSite + ": a text the probe refuses costs " + refused
                        + " B, a text only the JDK refuses " + control + " B per text; a gap under "
                        + MIN_GAP_BYTES
                        + " B means the probe-refused text still reached the parse and its catch");
    }


    private static long bytesPerReject(LongSupplier aAllocatedBytes, Runnable aRun,
            int aRejectsPerRun)
    {
        long before = aAllocatedBytes.getAsLong();
        aRun.run();
        return (aAllocatedBytes.getAsLong() - before) / aRejectsPerRun;
    }
}
