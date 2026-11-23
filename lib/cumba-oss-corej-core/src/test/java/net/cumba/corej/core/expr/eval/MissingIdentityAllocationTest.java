package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.cumba.datatable.values.DataValueDouble;
import net.cumba.datatable.values.DataValueLong;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueString;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-bugfix-datavalues-missing-contract} T5 (B4, DM-D6, DM-D8):
 * {@link TypedValue#missingIdentityOf} allocates <b>nothing</b> for a present numeric cell. Before
 * B4 it read {@code getValue()} first, which boxes a present {@code DataValueDouble}'s value (a
 * {@code Double}, 24 B) and a {@code DataValueLong}'s outside the {@code Long} cache — on every
 * cell carrier, equality, comparison, membership and grouping read of the engine. It now asks
 * {@code isMissingOrInvalid()} first, which both cells answer without boxing
 * ({@code DataValueDouble} by {@code Double.isNaN}, {@code DataValueLong} by its own override).
 *
 * <p>
 * ⚑ <b>The shape is guarded, not the JIT</b> (the owner's option (c) in
 * {@code VlmReaderAllocationTest}: relying on escape analysis to scalar-replace a box is "not
 * guardable"): the subject is measured in a fresh JVM ({@link Probe}) in the interpreter
 * ({@code -Xint}) and in C2 without escape analysis ({@code -XX:-DoEscapeAnalysis}), through a call
 * site fed five cell classes (megamorphic), as the difference to a twin loop that reads the same
 * cells without the call. Default C2 is printed, not asserted. Excluded from Pitest
 * ({@code pitest.excludedTestClasses}): coverage instrumentation allocates inside the measured
 * method.
 * </p>
 *
 * <p>
 * Planted control: the value-first order reds both arms under both configurations.
 * </p>
 */
class MissingIdentityAllocationTest
{

    /** Cells per arm; one call per cell per pass. */
    static final int CELLS = 20_000;

    /** The bytes beyond the twin allowed per call, on average. */
    static final double ALLOWANCE_PER_CALL = 1.0;

    /** The configurations the bound holds in, and the one only recorded. */
    private static final String[] ASSERTED =
    {
            "-Xint", "-XX:-DoEscapeAnalysis"
    };

    private static Map<String, long[]> measured = Map.of();

    @BeforeAll
    static void measure(@TempDir Path dir) throws Exception
    {
        Map<String, long[]> bytes = new HashMap<>();
        for (String jit : ASSERTED)
        {
            probe(dir, jit, bytes);
        }
        probe(dir, "-XX:+DoEscapeAnalysis", bytes);
        measured = bytes;
        for (Map.Entry<String, long[]> e : new java.util.TreeMap<>(bytes).entrySet())
        {
            if (e.getValue()[1] == 0)
            {
                continue;
            }
            System.out.printf(
                    "MissingIdentityAllocationTest %s: %d B over %d calls (%.2f B/call)%n",
                    e.getKey(), e.getValue()[0], e.getValue()[1],
                    e.getValue()[0] / (double) e.getValue()[1]);
        }
    }


    private static void probe(Path aDir, String aJit, Map<String, long[]> aBytes) throws Exception
    {
        String tag = tag(aJit);
        Path result = aDir.resolve(tag + ".txt");
        Path log = aDir.resolve(tag + ".log");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process p = new ProcessBuilder(java, "-Xmx256m", aJit,
                "-Duser.home=" + System.getProperty("user.home"), "-cp",
                System.getProperty("java.class.path"), Probe.class.getName(), result.toString())
                        .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertTrue(p.waitFor(300, TimeUnit.SECONDS), "the probe JVM finished");
        assertEquals(0, p.exitValue(), () -> read(log));
        for (String line : Files.readAllLines(result))
        {
            String[] parts = line.split(" ", -1);
            aBytes.put(tag + "/" + parts[0], new long[]
            {
                    Long.parseLong(parts[1]), Long.parseLong(parts[2])
            });
        }
    }


    /** A configuration's short name: {@code xint}, {@code noEA}, {@code c2}. */
    private static String tag(String aJit)
    {
        return switch (aJit)
        {
        case "-Xint" -> "xint";
        case "-XX:-DoEscapeAnalysis" -> "noEA";
        default -> "c2";
        };
    }


    private static String read(Path aLog)
    {
        try
        {
            return Files.readString(aLog, StandardCharsets.UTF_8);
        }
        catch (IOException e)
        {
            return "(no log: " + e + ")";
        }
    }


    private static void assertNothingBeyondTheTwin(String aArm)
    {
        for (String jit : ASSERTED)
        {
            String tag = tag(jit);
            long[] subject = measured.get(tag + "/" + aArm);
            long[] twin = measured.get(tag + "/" + aArm + "Twin");
            assertEquals(subject[1], twin[1], "the same calls");
            long beyond = subject[0] - twin[0];
            assertTrue(beyond < ALLOWANCE_PER_CALL * subject[1],
                    () -> String.format(
                            "%s %s: missingIdentityOf over present cells allocated %d B"
                                    + " beyond the twin over %d calls (%.2f B/call)",
                            aArm, jit, beyond, subject[1], beyond / (double) subject[1]));
        }
    }


    @Test
    void aPresentDoubleCellAllocatesNothing()
    {
        assertNothingBeyondTheTwin("double");
    }


    @Test
    void aPresentLongCellAllocatesNothing()
    {
        assertNothingBeyondTheTwin("long");
    }


    /** The premise: every measured cell is present, so both loops answer null throughout. */
    @Test
    void everyMeasuredCellIsPresent()
    {
        for (String jit : ASSERTED)
        {
            String tag = tag(jit);
            assertEquals(0, measured.get(tag + "/presentCheck")[0], "no identity found");
        }
    }

    /** The measurement, in its own JVM. */
    static final class Probe
    {

        private static int sink;

        private Probe()
        {
        }


        /** The twin of the call: the same cell read, no decode. */
        private static @Nullable MissingValue twin(IDataValue aCell)
        {
            return aCell == null ? MissingValue.MIS : null;
        }


        private static long pass(com.sun.management.ThreadMXBean aMx, IDataValue[] aCells,
                boolean aSubject)
        {
            long least = Long.MAX_VALUE;
            for (int rep = 0; rep < 3; rep++)
            {
                int n = 0;
                long before = aMx.getCurrentThreadAllocatedBytes();
                for (IDataValue c : aCells)
                {
                    MissingValue m = aSubject ? TypedValue.missingIdentityOf(c) : twin(c);
                    if (m != null)
                    {
                        n++;
                    }
                }
                least = Math.min(least, aMx.getCurrentThreadAllocatedBytes() - before);
                sink += n;
            }
            return least;
        }


        /**
         * Warms the call site with five cell classes, then writes the least allocation of three
         * passes per arm and its twin.
         *
         * @param args
         *            the result file
         * @throws Exception
         *             on a failure to write the result
         */
        public static void main(String[] args) throws Exception
        {
            com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory
                    .getThreadMXBean();
            if (!mx.isThreadAllocatedMemorySupported() || !mx.isThreadAllocatedMemoryEnabled())
            {
                throw new IllegalStateException("this JVM cannot measure per-thread allocation");
            }
            IDataValue[] doubles = new IDataValue[CELLS];
            IDataValue[] longs = new IDataValue[CELLS];
            for (int i = 0; i < CELLS; i++)
            {
                doubles[i] = new DataValueDouble(1000.5 + i);
                longs[i] = new DataValueLong(1000L + i);
            }
            IDataValue[] mix =
            {
                    new DataValueDouble(1.5), new DataValueLong(5L), new DataValueString("x"),
                    new DataValueMissing(MissingValue.MIS_A), DataValues.number(2L)
            };
            boolean interpreted = ManagementFactory.getRuntimeMXBean().getInputArguments()
                    .contains("-Xint");
            int warm = interpreted ? 1_000 : 300_000;
            for (int w = 0; w < warm; w++)
            {
                if (TypedValue.missingIdentityOf(mix[w % mix.length]) != null)
                {
                    sink++;
                }
            }
            int present = 0;
            for (IDataValue c : doubles)
            {
                present += TypedValue.missingIdentityOf(c) != null ? 1 : 0;
            }
            for (IDataValue c : longs)
            {
                present += TypedValue.missingIdentityOf(c) != null ? 1 : 0;
            }
            for (int w = 0; w < (interpreted ? 1 : 20); w++)
            {
                pass(mx, doubles, true);
                pass(mx, doubles, false);
                pass(mx, longs, true);
                pass(mx, longs, false);
            }
            long d = pass(mx, doubles, true);
            long dt = pass(mx, doubles, false);
            long l = pass(mx, longs, true);
            long lt = pass(mx, longs, false);
            Files.writeString(Path.of(args[0]),
                    "double " + d + " " + CELLS + "\ndoubleTwin " + dt + " " + CELLS + "\nlong " + l
                            + " " + CELLS + "\nlongTwin " + lt + " " + CELLS + "\npresentCheck "
                            + present + " 0\nsink " + sink + " 0\n");
        }
    }
}
