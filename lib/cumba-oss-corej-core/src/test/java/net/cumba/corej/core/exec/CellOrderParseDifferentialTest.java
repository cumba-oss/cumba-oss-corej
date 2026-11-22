package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import net.cumba.corej.core.ShallowStackExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * {@code CellOrder.parse} (EX-A2) answers as its verbatim HEAD copy {@link OldCellOrderParse}
 * (PLAN-engine-exceptions-as-control-flow section 4.6): the probe in front of the kept parse may
 * only turn a certain throw into the {@code NaN} the catch answered. The parse is private; its
 * answers are observed through {@link CellOrder#isNumeric(Object)} (a finite number or not) and
 * {@link CellOrder#compareNumeric(Object, Object)} against a few numbers (the value's order), which
 * together decide every answer the probe could change. Inputs: every string of length &le; 3 (&le;
 * 4 with {@code -Dex.exhaustiveDepth=4}) over the plan's grammar alphabet, seeded random strings
 * ({@code -Dex.randomStrings}, default 10^5), ISO date / time shapes as sort keys, and the JDK edge
 * forms. Its oracle throws on every refused input, so it runs on a shallow stack (EX-C4) and is in
 * the module's {@code pitest.excludedTestClasses}.
 */
@ExtendWith(ShallowStackExtension.class)
class CellOrderParseDifferentialTest
{

    /** The plan's grammar alphabet (section 4.6). */
    private static final String ALPHABET = "019+-.eEpPxXfFdDaANIinty Z\t\n\u0000\u001F "
            + "١１_,:/T";

    private static final int DEPTH = Integer.getInteger("ex.exhaustiveDepth", 3);

    private static final int RANDOM = Integer.getInteger("ex.randomStrings", 100_000);

    private static final List<String> EDGE_FORMS = List.of("1e3", "+1", "1.", ".5", ".", "-0",
            "NaN", "-NaN", "nan", "1e3f", "1d", "1.5E-3D", "0x1p3", "0x10", " 1", "1 ", "1_000",
            "1,000", "١٢٣", "1e400", "-1e400", "1e-400", "4.9e-324", "e5", "1e", "1e+", "0x", "-",
            "", "2012-01-01", "2012-01-01T10:20", "2012-01", "10:20", "1-2", "1.2.3", "Infinity",
            "-Infinity", "12", "-12.5", "+.5e-1");

    private static final double[] REFERENCES =
    {
            Double.NEGATIVE_INFINITY, -1.0, -0.0, 0.0, 1.0, 1e300
    };

    @Test
    void everyInputAnswersAsTheHeadParse()
    {
        List<String> inputs = new ArrayList<>(EDGE_FORMS);
        exhaustive("", DEPTH, inputs);
        SplittableRandom random = new SplittableRandom(20261121L);
        for (int i = 0; i < RANDOM; i++)
        {
            StringBuilder b = new StringBuilder();
            int length = 1 + random.nextInt(24);
            for (int k = 0; k < length; k++)
            {
                b.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
            }
            inputs.add(b.toString());
        }
        for (int y = 1999; y <= 2001; y++)
        {
            for (int m = 0; m <= 13; m++)
            {
                inputs.add(String.format(java.util.Locale.ROOT, "%04d-%02d-15", y, m));
                inputs.add(String.format(java.util.Locale.ROOT, "%04d-%02d", y, m));
            }
        }
        int checked = 0;
        for (String s : inputs)
        {
            double old = OldCellOrderParse.parse(s);
            assertEquals(!Double.isNaN(old), CellOrder.isNumeric(s), () -> "isNumeric " + esc(s));
            for (double ref : REFERENCES)
            {
                // where the oracle's number equals the reference both versions break the tie on
                // the same texts; elsewhere the number alone orders the pair
                int expected = Double.compare(old, ref);
                if (expected != 0)
                {
                    assertEquals(Integer.signum(expected),
                            Integer.signum(CellOrder.compareNumeric(s, ref)),
                            () -> "compareNumeric " + esc(s) + " vs " + ref);
                }
            }
            checked++;
        }
        assertEquals(inputs.size(), checked);
    }


    private static void exhaustive(String aPrefix, int aDepth, List<String> aOut)
    {
        aOut.add(aPrefix);
        if (aDepth == 0)
        {
            return;
        }
        for (int i = 0; i < ALPHABET.length(); i++)
        {
            exhaustive(aPrefix + ALPHABET.charAt(i), aDepth - 1, aOut);
        }
    }


    private static String esc(String aText)
    {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < aText.length(); i++)
        {
            char c = aText.charAt(i);
            b.append(c < ' ' || c > '~' ? String.format("\\u%04X", (int) c) : String.valueOf(c));
        }
        return b.append('"').toString();
    }
}
