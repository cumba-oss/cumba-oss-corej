package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.corej.core.ShallowStackExtension;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * {@code PLAN-corej-sdtm-big-hotspots} HS-2: the exception-free numeric probe
 * ({@code ScalarSemantics.parseDoubleOrNull} behind {@code cannotBeJavaDouble}) answers exactly as
 * the plain parse it replaced — {@link ScalarSemantics#tryNumericRhs} and
 * {@link ScalarSemantics#comparisonLhsAsDouble} against their verbatim copies in
 * {@link OldNumericParse} (the permanent oracle, HS-T8), compared on
 * {@link Double#doubleToRawLongBits} so {@code -0.0}, {@code NaN} and {@code Infinity} count.
 * Input: every string of length ≤ 4 over a 25-character grammar alphabet, seeded random strings,
 * every ISO 8601 shape of the corpus fixtures and of the ISO comparison tests' literals, and the
 * JDK edge forms. The sensitivity controls run the same comparison with the reject predicate broken
 * three ways (no {@code e/E} exemption, no {@code p/P} exemption, no trim) and require each to be
 * caught. The ISO comparison tests' literals are read from this module's test sources.
 */
@ExtendWith(ShallowStackExtension.class)
class NumericTextProbeEquivalenceTest
{

    /** The grammar alphabet: digits, signs, the point, exponent / hex / suffix / word letters. */
    private static final String ALPHABET = "019+-.eEpPxXfdDINa:/T \t\u0000Z";

    /**
     * Seeded random strings of length 1–24; {@code -Dhs2.randomStrings=…} overrides (the plan's
     * 10^7 for a deep run). The default is 10^6 (T2 review B, LOW-2): random text almost never
     * parses, so a tenfold run buys a few hundred accepted strings at ~70 s of exception creation
     * in the oracle; the grammar-directed arm below targets the false-reject risk instead.
     */
    private static final int RANDOM_STRINGS = Integer.getInteger("hs2.randomStrings", 1_000_000);

    /** Bodies the JDK accepts, for the grammar-directed arm. */
    private static final List<String> BODIES = List.of("0", "1", "12", "1.", ".5", "1.5", "1e5",
            "1E-5", "1.5e+10", ".5e-3", "NaN", "Infinity", "0x1p3", "0X1P-3", "0x1.8p1", "0x.8p+1",
            "0xe.ep+e", "0x1ep-1", "0xAbCp0");

    /** Edits applied to grammar-valid forms: each one character inserted, replaced or dropped. */
    private static final String MUTATIONS = "0+-.eEpPxXfdDN:/T Z\t";

    private static final List<String> JDK_EDGE_FORMS = List.of("NaN", "-NaN", "+NaN", "Infinity",
            "-Infinity", "+Infinity", "0x1p-3", "0X1P+3", "-0x1.8p1", "0x1p3f", "0x.8p1", "1e-5",
            "1E+5", "-1e-5d", "1.", ".5", "-.5", "+.5e-1", "5f", "5F", "5d", "5D", " 5", "5 ",
            "\t5\t", "5\u0000", "\u00005", " -1e-5 ", "-0", "-0.0", "+0", "1e", "1e-", "e5", ".",
            "-", "+", "0x", "0x1", "0x1p", "1.5e3.2", "1-2", "1+2", "1e+-2", "1ee2", "", " ", "\t",
            "\u0000", "2020-01-01", "2020-01-01T10:20", "2020-01", "P1Y2M", "-P1D", "2020/2021",
            "12:30", "--12-25", "---15", "1e5:", "1/2", "\u0661\u0662\u0663");

    @Test
    void anIsoDate_cannotBeAJavaDouble()
    {
        assertTrue(ScalarSemantics.cannotBeJavaDouble("2020-01-01"),
                "an ISO date certainly fails Double.parseDouble");
        assertTrue(ScalarSemantics.cannotBeJavaDouble("2020-01-01T10:20:30"));
        assertTrue(ScalarSemantics.cannotBeJavaDouble("2020/2021"));
        assertTrue(ScalarSemantics.cannotBeJavaDouble("  "));
        assertFalse(ScalarSemantics.cannotBeJavaDouble("1e-5"), "a sign after an exponent mark");
        assertFalse(ScalarSemantics.cannotBeJavaDouble("0x1p-3"), "a sign after a hex exponent");
        assertFalse(ScalarSemantics.cannotBeJavaDouble(" -5 "), "a leading sign after the trim");
    }


    @Test
    void exhaustiveShortStrings_answerAsThePlainParse()
    {
        List<String> all = new ArrayList<>();
        exhaustive("", 4, all);
        assertEquals(1 + 25 + 625 + 15_625 + 390_625, all.size());
        assertNoMismatch("length <= 4", all);
    }


    @Test
    void randomStrings_answerAsThePlainParse()
    {
        Random rnd = new Random(0x4502L);
        List<String> batch = new ArrayList<>(100_000);
        for (int i = 0; i < RANDOM_STRINGS; i++)
        {
            batch.add(randomString(rnd));
            if (batch.size() == 100_000)
            {
                assertNoMismatch("random batch ending at " + i, batch);
                batch.clear();
            }
        }
        assertNoMismatch("random tail", batch);
    }


    /**
     * Grammar-directed (T2 review B, LOW-2): every accepted body × sign × suffix × surrounding
     * whitespace, and every single-character mutation of each — the inputs where a false reject
     * would show.
     */
    @Test
    void grammarDirectedForms_answerAsThePlainParse()
    {
        List<String> forms = new ArrayList<>();
        for (String body : BODIES)
        {
            for (String sign : List.of("", "-", "+"))
            {
                for (String suffix : List.of("", "f", "D"))
                {
                    for (String pad : List.of("", " ", "\t", "\u0000"))
                    {
                        forms.add(pad + sign + body + suffix + pad);
                    }
                }
            }
        }
        List<String> inputs = new ArrayList<>(forms);
        for (String form : forms)
        {
            for (int i = 0; i <= form.length(); i++)
            {
                if (i < form.length())
                {
                    inputs.add(form.substring(0, i) + form.substring(i + 1));
                }
                for (int m = 0; m < MUTATIONS.length(); m++)
                {
                    char c = MUTATIONS.charAt(m);
                    inputs.add(form.substring(0, i) + c + form.substring(i));
                    if (i < form.length())
                    {
                        inputs.add(form.substring(0, i) + c + form.substring(i + 1));
                    }
                }
            }
        }
        long accepted = inputs.stream().filter(s -> OldNumericParse.tryNumericRhs(s) != null)
                .count();
        assertTrue(accepted > 10_000, "accepted grammar forms: " + accepted);
        assertNoMismatch("grammar-directed", inputs);
    }


    @Test
    void isoShapesAndEdgeForms_answerAsThePlainParse() throws IOException
    {
        Set<String> inputs = new LinkedHashSet<>(JDK_EDGE_FORMS);
        inputs.addAll(corpusShapes());
        inputs.addAll(testLiterals("expr/eval/IsoDateBoundsTest.java"));
        inputs.addAll(testLiterals("expr/eval/IsoDateComparisonTest.java"));
        assertTrue(inputs.size() > 900, "inputs: " + inputs.size());
        List<String> padded = new ArrayList<>();
        for (String s : inputs)
        {
            padded.add(s);
            padded.add(" " + s);
            padded.add(s + " ");
            padded.add("-" + s);
            padded.add(s + "e-1");
        }
        assertNoMismatch("ISO shapes and edge forms", padded);
        for (String s : padded)
        {
            // the boxed LHS path too: a real cell, whose own double read parses first
            assertBitsEqual("boxed LHS", s,
                    OldNumericParse
                            .comparisonLhsAsDouble(net.cumba.corej.core.expr.eval.DataValues.of(s)),
                    ScalarSemantics.comparisonLhsAsDouble(
                            net.cumba.corej.core.expr.eval.DataValues.of(s)));
        }
    }


    /**
     * The sensitivity controls (HS-2 sabotage arms, kept as tests): the comparison catches a reject
     * predicate without the {@code e/E} exemption ({@code 1e-5}), without the {@code p/P} exemption
     * ({@code 0x1p-3}), and without the trim ({@code " -1"}).
     */
    @Test
    void brokenRejectPredicates_areCaught()
    {
        List<String> inputs = new ArrayList<>(JDK_EDGE_FORMS);
        exhaustive("", 3, inputs);
        assertTrue(mismatches(s -> broken(s, false, true, true), inputs).contains("1e-5"),
                "dropping the e/E exemption must red on 1e-5");
        assertTrue(mismatches(s -> broken(s, true, false, true), inputs).contains("0x1p-3"),
                "dropping the p/P exemption must red on 0x1p-3");
        // without the trim a padded number still parses (" 5"), but a padded SIGNED one is a
        // false reject: the sign then follows a blank instead of standing first
        assertTrue(mismatches(s -> broken(s, true, true, false), inputs).contains(" -1"),
                "dropping the trim must red on \" -1\"");
        assertEquals(List.of(), mismatches(s -> broken(s, true, true, true), inputs),
                "the unbroken copy is sound on the same inputs");
        for (String s : inputs)
        {
            // T2 review B, LOW-1: the controls break THIS predicate, not a stale copy of it
            assertEquals(ScalarSemantics.cannotBeJavaDouble(s), broken(s, true, true, true),
                    "the unbroken copy answers as the real predicate on " + escape(s));
        }
    }


    private static void assertNoMismatch(String aWhat, List<String> aInputs)
    {
        for (String s : aInputs)
        {
            assertBitsEqual(aWhat, s, OldNumericParse.tryNumericRhs(s),
                    ScalarSemantics.tryNumericRhs(s));
            IDataValue cell = nanCell(s);
            assertBitsEqual(aWhat, s, OldNumericParse.comparisonLhsAsDouble(cell),
                    ScalarSemantics.comparisonLhsAsDouble(cell));
        }
    }


    private static void assertBitsEqual(String aWhat, String aInput, @Nullable Double aExpected,
            @Nullable Double aActual)
    {
        if (!Objects.equals(bits(aExpected), bits(aActual)))
        {
            assertEquals(aExpected, aActual, aWhat + ": input " + escape(aInput));
        }
    }


    private static @Nullable Long bits(@Nullable Double aValue)
    {
        return aValue == null ? null : Double.doubleToRawLongBits(aValue);
    }


    /** The inputs where a reject predicate in front of the parse answers unlike the plain parse. */
    private static List<String> mismatches(Predicate<String> aReject, List<String> aInputs)
    {
        List<String> out = new ArrayList<>();
        for (String s : aInputs)
        {
            Double expected = OldNumericParse.tryNumericRhs(s);
            Double actual = aReject.test(s) ? null : OldNumericParse.tryNumericRhs(s);
            if (!Objects.equals(bits(expected), bits(actual)))
            {
                out.add(s);
            }
        }
        return out;
    }


    /**
     * A copy of the reject predicate with each of its three guards switchable, for the controls.
     */
    private static boolean broken(String s, boolean aExponentE, boolean aExponentP, boolean aTrim)
    {
        int from = 0;
        int to = s.length();
        if (aTrim)
        {
            while (from < to && s.charAt(from) <= ' ')
            {
                from++;
            }
            while (to > from && s.charAt(to - 1) <= ' ')
            {
                to--;
            }
        }
        if (from == to)
        {
            return true;
        }
        for (int i = from + 1; i < to; i++)
        {
            char c = s.charAt(i);
            if (c == ':' || c == '/')
            {
                return true;
            }
            char prev = s.charAt(i - 1);
            boolean exempt = (aExponentE && (prev == 'e' || prev == 'E'))
                    || (aExponentP && (prev == 'p' || prev == 'P'));
            if ((c == '-' || c == '+') && !exempt)
            {
                return true;
            }
        }
        return false;
    }


    /** A present STRING cell whose own double read declines, so the text parse decides. */
    private static IDataValue nanCell(String aText)
    {
        return new IDataValue()
        {

            @Override
            public Object getValue()
            {
                return aText;
            }


            @Override
            public DataValueType getType()
            {
                return DataValueType.STRING;
            }


            @Override
            public boolean isMissingOrInvalid()
            {
                return false;
            }


            @Override
            public String getValueAsString()
            {
                return aText;
            }


            @Override
            public double getValueAsDouble()
            {
                return Double.NaN;
            }
        };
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


    private static String randomString(Random aRnd)
    {
        int length = 1 + aRnd.nextInt(24);
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++)
        {
            int roll = aRnd.nextInt(20);
            if (roll < 17)
            {
                sb.append(ALPHABET.charAt(aRnd.nextInt(ALPHABET.length())));
            }
            else if (roll < 19)
            {
                sb.append((char) (0x20 + aRnd.nextInt(0x5F)));
            }
            else
            {
                sb.append((char) aRnd.nextInt(0x10000));
            }
        }
        return sb.toString();
    }


    private static List<String> corpusShapes() throws IOException
    {
        try (InputStream in = NumericTextProbeEquivalenceTest.class
                .getResourceAsStream("iso-shapes-corpus.txt"))
        {
            String text = new String(
                    Objects.requireNonNull(in, "iso-shapes-corpus.txt").readAllBytes(),
                    StandardCharsets.UTF_8);
            List<String> out = new ArrayList<>();
            for (String line : text.split("\n", -1))
            {
                if (!line.isEmpty() && !line.startsWith("#"))
                {
                    out.add(line);
                }
            }
            assertTrue(out.size() > 600, "corpus shapes: " + out.size());
            return out;
        }
    }


    /** Every string literal of a test source of this module (its ISO operands among them). */
    private static List<String> testLiterals(String aRelative) throws IOException
    {
        Path source = Path.of("src/test/java/net/cumba/corej/core").resolve(aRelative);
        String text = Files.readString(source);
        Matcher m = Pattern.compile("\"((?:[^\"\\\\\\n]|\\\\.)*)\"").matcher(text);
        List<String> out = new ArrayList<>();
        while (m.find())
        {
            out.add(m.group(1).replace("\\t", "\t").replace("\\\"", "\"").replace("\\\\", "\\"));
        }
        assertTrue(out.size() > 50, aRelative + ": " + out.size() + " literals");
        return out;
    }


    private static String escape(String aText)
    {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < aText.length(); i++)
        {
            char c = aText.charAt(i);
            sb.append(c < ' ' || c > '~' ? String.format("\\u%04x", (int) c) : String.valueOf(c));
        }
        return sb.append('"').toString();
    }
}
