package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import net.cumba.corej.core.exec.ScalarSemantics;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ⭐ {@code PLAN-in-subfloor-double-membership} BS-4: {@code in} agrees with {@code ==} (D81) under
 * a <b>raised tolerance setting</b>. A DOUBLE renders through the datatable's cleaning, which
 * rounds to 12 significant digits when that moves the value by at most {@code 10^(e-12)}; from
 * {@code corej.numeric.tolerance.digits=14} the tolerance no longer covers that rounding, so
 * {@code 4.9999999999991} renders {@code "5"} but is not {@code == 5} — and the rendering's textual
 * hit made it a member of {@code {"5"}}.
 *
 * <p>
 * The setting is a {@code static final} resolved at class init ({@code NumericToleranceTest}), so
 * the verdicts are taken in a <b>child JVM</b> ({@link Probe}) started with the property, as
 * {@code GroupIndexAllocationTest} does. ⚠ The child runs unmutated and without the JaCoCo agent:
 * it proves the digits case; {@code InLowersIntoEqualityTest} carries the mutants and coverage.
 * </p>
 */
class SubFloorMembershipDigitsTest
{

    /**
     * Values whose cleaned rendering is the member text while the value lies outside the 14-digit
     * tolerance of it: {@code 4.9999999999991} (moved by {@code 9e-13}, tolerance {@code 5e-13})
     * and {@code 123.45678901205} (moved by {@code 5e-11}, tolerance {@code 1.2e-11}); plus the
     * digit-independent sub-floor {@code 5e-14} against {@code "0"}.
     */
    private static final String[] PAIRS =
    {
            "4.9999999999991", "5", "123.45678901205", "123.456789012", "5e-14", "0"
    };

    @Test
    void atFourteenDigitsARenderedHitThatIsNotEqualIsNotAMember(@TempDir Path dir) throws Exception
    {
        List<String[]> lines = runProbe(dir, "14");
        assertEquals(PAIRS.length / 2, lines.size(), "one verdict line per pair");
        for (String[] l : lines)
        {
            String where = String.join(" ", l);
            assertEquals("14", l[0], "the child ran at 14 digits: " + where);
            assertEquals(l[3], l[2], "the rendering is the member, the hit is entered: " + where);
            assertEquals("false", l[4], "== is false at 14 digits: " + where);
            assertEquals(l[4], l[5], "in agrees with ==: " + where);
            assertEquals("false", l[6], "== is false with the value as a member cell: " + where);
            assertEquals(l[6], l[7], "in agrees with == for a member CELL: " + where);
            assertEquals(l[4], l[8], "the vector operator agrees with ==: " + where);
        }
    }


    /**
     * The green control: at 13 digits the tolerance still covers the 12-digit rounding, so the hit
     * is confirmed and {@code 4.9999999999991} is both {@code == "5"} and a member of
     * {@code {"5"}}.
     */
    @Test
    void atThirteenDigitsTheRenderedHitIsConfirmed(@TempDir Path dir) throws Exception
    {
        List<String[]> lines = runProbe(dir, "13");
        String[] first = lines.get(0);
        String where = String.join(" ", first);
        assertEquals("13", first[0], "the child ran at 13 digits: " + where);
        assertEquals("5", first[2], where);
        assertEquals("true", first[4], "== is true at 13 digits: " + where);
        assertEquals("true", first[5], "in agrees with ==: " + where);
        assertEquals("true", first[6], "== is true for the member cell at 13 digits: " + where);
        for (String[] l : lines)
        {
            assertEquals(l[6], l[7], "in agrees with == for a member CELL: " + String.join(" ", l));
            assertEquals(l[4], l[5], "in agrees with ==: " + String.join(" ", l));
            assertEquals(l[4], l[8], "the vector operator agrees with ==: " + String.join(" ", l));
        }
    }


    private static List<String[]> runProbe(Path dir, String digits) throws Exception
    {
        Path result = dir.resolve("verdicts.txt");
        Path log = dir.resolve("probe.log");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process probe = new ProcessBuilder(java, "-Xmx256m",
                "-D" + ScalarSemantics.TOLERANCE_DIGITS_PROPERTY + "=" + digits,
                "-Duser.home=" + System.getProperty("user.home"), "-cp",
                System.getProperty("java.class.path"), Probe.class.getName(), result.toString())
                        .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertTrue(probe.waitFor(120, TimeUnit.SECONDS), "the probe JVM finished");
        assertEquals(0, probe.exitValue(), () -> read(log));
        List<String[]> lines = new ArrayList<>();
        for (String line : Files.readAllLines(result, StandardCharsets.UTF_8))
        {
            lines.add(line.split("\t", -1));
        }
        return lines;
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

    /**
     * The verdicts, in a JVM started with the tolerance property: per pair one line
     * {@code digits, value, rendering, member, ==, in, == cell, in cell, membership}, tab-separated
     * — the last the vector operator {@link Primitives#membership}, the production route of a
     * literal and a {@code $} set (T2 fold L3), so a textual fast path there reds at 14 digits.
     */
    static final class Probe
    {

        private Probe()
        {
        }


        /**
         * Evaluates every pair of {@link #PAIRS}.
         *
         * @param args
         *            the result file
         * @throws IOException
         *             on a failure to write it
         */
        public static void main(String[] args) throws IOException
        {
            int n = PAIRS.length / 2;
            Double[] values = new Double[n];
            for (int i = 0; i < n; i++)
            {
                values[i] = Double.parseDouble(PAIRS[2 * i]);
            }
            IDataTable t = MockTable.of().colDouble("D", values).build();
            Vector col = VectorLayerTest.col(t, "D");
            List<String> out = new ArrayList<>();
            for (int i = 0; i < n; i++)
            {
                String member = PAIRS[2 * i + 1];
                BitSet eq = Primitives.equality(col, ConstVector.of(member), n, false, false, false,
                        false);
                boolean in = Primitives.isMember(col.value(i).cell(), Set.of(member));
                boolean vectorIn = Primitives
                        .membership(col, Primitives.MemberSet.ofStrings(Set.of(member)), n, false)
                        .get(i);
                // the pair reversed (PLAN-in-cell-member-exact-value): the member is the CELL,
                // the probe its rendered text's number — 5.0 in [cell 4.9999999999991]
                IDataTable reversed = MockTable.of().colDouble("P", Double.parseDouble(member))
                        .build();
                Vector probe = VectorLayerTest.col(reversed, "P");
                boolean eqCell = Primitives.equality(probe,
                        ConstVector.ofCell(DataValueType.DOUBLE, col.value(i).cell()), 1, false,
                        false, false, false).get(0);
                boolean inCell = Primitives.isMember(probe.value(0).cell(),
                        Primitives.MemberSet.of(List.of(col.value(i).cell())));
                out.add(ScalarSemantics.toleranceDigits() + "\t" + PAIRS[2 * i] + "\t"
                        + col.value(i).cell().getValueAsString() + "\t" + member + "\t" + eq.get(i)
                        + "\t" + in + "\t" + eqCell + "\t" + inCell + "\t" + vectorIn);
            }
            // one "\n" per line, never the platform separator (EngineLineEndingGuardTest)
            Files.writeString(Path.of(args[0]), String.join("\n", out) + "\n",
                    StandardCharsets.UTF_8);
        }
    }

}
