package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SplittableRandom;
import net.cumba.cdisc.define.CheckValue;
import net.cumba.cdisc.define.ItemDef;
import net.cumba.cdisc.define.ItemGroupDef;
import net.cumba.cdisc.define.ItemRef;
import net.cumba.cdisc.define.MetaDataVersion;
import net.cumba.cdisc.define.RangeCheck;
import net.cumba.cdisc.define.ValueListDef;
import net.cumba.cdisc.define.ValueListRef;
import net.cumba.cdisc.define.WhereClauseDef;
import net.cumba.cdisc.define.WhereClauseRef;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@code vlm_type_conforms} under a {@code float} value-level definition
 * (PLAN-bugfix-vlm-type-conforms-float-grammar, VTF-T1 to VTF-T3): a character value conforms only
 * when it spells a decimal number — an optional sign, digits with at most one point, nothing else.
 * Define-XML's {@code DataType} is ODM's, and ODM 1.3.2 §2.13 defines {@code float} as XML Schema's
 * {@code xs:decimal} (Define-XML 2.0 §4.2.1 / 2.1 §4.3.1: "the set of all the decimal numbers"). An
 * exponent, the JVM's number literals ({@code NaN}, {@code Infinity}, a type suffix, a hexadecimal
 * float) and a padded value do not. Every case runs through the accessor on a table, the way a rule
 * reads it.
 */
class VlmTypeConformsFloatTest
{

    private static final Expr NOT_CONFORMING = CheckExpressionParser
            .parse("vlm_type_conforms(varname()) == false");

    /**
     * LB define where LBSTRESC has one value-level condition, {@code LBTESTCD EQ GLUC}, of data
     * type {@code float} (the {@code VlmAccessorNativeTest} fixture shape).
     */
    private static VlmResolver floatResolver()
    {
        ItemDef lbtestcd = ItemDef.builder().oid("IT.LBTESTCD").name("LBTESTCD").dataType("text")
                .build();
        ItemDef lbstresc = ItemDef.builder().oid("IT.LBSTRESC").name("LBSTRESC").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.LBSTRESC").build()).build();
        ItemDef vlGluc = ItemDef.builder().oid("IT.LBSTRESC.GLUC").name("SET_GLUC")
                .dataType("float").build();
        CheckValue gluc = new CheckValue();
        gluc.setValue("GLUC");
        WhereClauseDef wc = WhereClauseDef.builder().oid("WC.GLUC")
                .rangeChecks(List.of(RangeCheck.builder().comparator("EQ").itemOID("IT.LBTESTCD")
                        .checkValues(List.of(gluc)).build()))
                .build();
        ValueListDef vl = ValueListDef.builder().oid("VL.LBSTRESC")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.LBSTRESC.GLUC").orderNumber(1)
                        .whereClauseRefs(
                                List.of(WhereClauseRef.builder().whereClauseOID("WC.GLUC").build()))
                        .build()))
                .build();
        ItemGroupDef lb = ItemGroupDef.builder().oid("IG.LB").name("LB").domain("LB")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.LBSTRESC").build(),
                        ItemRef.builder().itemOID("IT.LBTESTCD").build()))
                .build();
        MetaDataVersion mdv = MetaDataVersion.builder().itemGroupDefs(List.of(lb))
                .itemDefs(List.of(lbstresc, lbtestcd, vlGluc)).valueListDefs(List.of(vl))
                .whereClauseDefs(List.of(wc)).build();
        return Objects.requireNonNull(VlmResolver.from(mdv));
    }


    /** The rows of {@code aTable} whose LBSTRESC does not conform to its {@code float} entry. */
    private static BitSet notConforming(IDataTable aTable)
    {
        EvaluationContext ctx = EvaluationContext.builder().table(aTable).datasetResolver(_ -> null)
                .domainName("LB").vlmResolver(floatResolver())
                .variables(Map.of("variable_name", "LBSTRESC")).build();
        return NativeExprEvaluator.evaluate(NOT_CONFORMING, ctx);
    }


    /** One GLUC row per value, so every value meets the {@code float} entry. */
    private static IDataTable glucRows(List<String> aValues)
    {
        String[] codes = new String[aValues.size()];
        java.util.Arrays.fill(codes, "GLUC");
        return MockTable.of().col("LBTESTCD", codes).col("LBSTRESC", aValues.toArray(String[]::new))
                .build();
    }


    /** Asserts each value's verdict, naming every value that got the other one. */
    private static void assertVerdicts(List<String> aValues, boolean aConforms)
    {
        BitSet refused = notConforming(glucRows(aValues));
        List<String> wrong = new ArrayList<>();
        for (int i = 0; i < aValues.size(); i++)
        {
            if (refused.get(i) == aConforms)
            {
                wrong.add("'" + aValues.get(i) + "'");
            }
        }
        assertEquals(List.of(), wrong,
                aConforms ? "decimal numbers that do not conform" : "non-decimals that conform");
    }


    /** VTF-T1, section 2: the decimal spellings conform. */
    @Test
    void aDecimalNumberConforms()
    {
        assertVerdicts(List.of("36.6", "-1", "+0.5", ".5", "5.", "007", "0", "-0.0", "+.5",
                "123456789012345678901234567890.5"), true);
    }


    /**
     * RV-P39 (coordinator ruling (a)): {@code xs:decimal} has no exponent, so an E-notation does
     * not spell a {@code float} value, however exactly it denotes one.
     */
    @Test
    void anExponentDoesNotConform()
    {
        assertVerdicts(List.of("1e3", "1.5E-3", "1E+5", "+.5e-0", "1e99999999999", "2E0"), false);
    }


    /** VTF-T1, section 2: the JVM's literal words do not spell a decimal number. */
    @Test
    void notANumberAndInfinityDoNotConform()
    {
        assertVerdicts(List.of("NaN", "Infinity", "-Infinity", "+NaN"), false);
    }


    /** VTF-T1, section 2: a Java type suffix is not part of a decimal number. */
    @Test
    void aTypeSuffixDoesNotConform()
    {
        assertVerdicts(List.of("1.5f", "2d", "3D", "4F", "1e3d"), false);
    }


    /** VTF-T1, section 2: a hexadecimal float is not a decimal number. */
    @Test
    void aHexadecimalFloatDoesNotConform()
    {
        assertVerdicts(List.of("0x1p3", "0X1.8P1", "0x1.0p0d"), false);
    }


    /**
     * VTF-T1 / VTF-D2: a blank around the value is not part of a decimal number. Only the leading
     * blank reaches the accessor from real data (loaded strings arrive right-trimmed); both are
     * refused.
     */
    @Test
    void aPaddedValueDoesNotConform()
    {
        assertVerdicts(List.of(" 36.6", "36.6 ", "\t1", "1\n", " "), false);
    }


    /** VTF-T1, section 2: what did not conform before still does not. */
    @Test
    void aMalformedValueStillDoesNotConform()
    {
        assertVerdicts(List.of("36,6", "1.2.3", "e3", "1e", ".", "+", "-", "1e+", "abc", "1 000",
                "\u0661\u0662" /* Arabic-Indic digits: ASCII grammar (VTF-D1) */), false);
    }


    /**
     * VTF-T1, section 2: an empty value, and a row no value-level entry matches, stay as they were.
     */
    @Test
    void anEmptyValueAndAnUnmatchedRowAreNotJudged()
    {
        IDataTable t = MockTable.of().col("LBTESTCD", "GLUC", "HGB", "GLUC")
                .col("LBSTRESC", "", "NaN", null).build();
        assertEquals(new BitSet(), notConforming(t),
                "empty (conforms), unmatched HGB (computed missing), missing cell (conforms)");
    }


    /**
     * VTF-T2: over the alphabet {@code 0-9 . + - e E x p f d N a I n} and a blank, the accessor
     * accepts exactly what the oracle accepts — {@code new BigDecimal(s)} reads it and it holds no
     * {@code e} / {@code E} ({@code xs:decimal} is {@code BigDecimal}'s grammar without the
     * exponent, over ASCII digits) — exhaustively for lengths 1 to 4, then 200 000 seeded strings
     * of lengths 5 to 8. The one place the accessor and the oracle part is asserted by name in
     * {@link #anEmptyValueIsTheOneDivergenceFromTheOracle} rather than filtered out of this
     * population.
     */
    @Test
    void theGrammarIsXsDecimalOverTheAsciiAlphabet()
    {
        char[] alphabet = "0123456789.+-eExpfdNaIn ".toCharArray();
        List<String> population = new ArrayList<>();
        exhaustive(alphabet, "", 4, population);
        SplittableRandom random = new SplittableRandom(20261122L);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200_000; i++)
        {
            sb.setLength(0);
            int length = 5 + random.nextInt(4);
            for (int c = 0; c < length; c++)
            {
                sb.append(alphabet[random.nextInt(alphabet.length)]);
            }
            population.add(sb.toString());
        }
        BitSet refused = notConforming(glucRows(population));
        List<String> divergent = new ArrayList<>();
        int accepted = 0;
        for (int i = 0; i < population.size(); i++)
        {
            boolean oracle = xsDecimal(population.get(i));
            accepted += oracle ? 1 : 0;
            if (oracle == refused.get(i) && divergent.size() < 20)
            {
                divergent.add("'" + population.get(i) + "' oracle=" + oracle);
            }
        }
        assertEquals(List.of(), divergent);
        // the population must hold both verdicts in number, or the comparison checks nothing
        assertTrue(accepted > 10_000, "decimal spellings in the population: " + accepted);
        assertTrue(population.size() - accepted > 100_000,
                "refused spellings in the population: " + (population.size() - accepted));
    }


    /**
     * VTF-T2's named divergence: an empty value is not judged by the accessor (populated-ness is
     * another rule's concern) and is refused by the oracle.
     */
    @Test
    void anEmptyValueIsTheOneDivergenceFromTheOracle()
    {
        assertFalse(xsDecimal(""));
        assertVerdicts(List.of(""), true);
    }


    /**
     * VTF-T3 / VTF-D3 (VTF-M1): a {@code float} entry on a numeric column. The cell's text is the
     * plain decimal rendering (never an exponent), which the grammar accepts; a {@code NaN} cell is
     * a missing value and is not judged.
     */
    @Test
    void aNumericColumnUnderAFloatEntryConforms()
    {
        IDataTable t = RealTables.of("LB")
                .str("LBTESTCD", "GLUC", "GLUC", "GLUC", "GLUC", "GLUC", "GLUC", "GLUC")
                .dbl("LBSTRESC", 5.0, 0.25, -36.6, 1.0e12, 123_456_789_012_345.0, 1.0e-7,
                        Double.NaN)
                .build();
        assertEquals(new BitSet(), notConforming(t));
    }


    private static void exhaustive(char[] aAlphabet, String aPrefix, int aDepth, List<String> aOut)
    {
        if (!aPrefix.isEmpty())
        {
            aOut.add(aPrefix);
        }
        if (aDepth == 0)
        {
            return;
        }
        for (char c : aAlphabet)
        {
            exhaustive(aAlphabet, aPrefix + c, aDepth - 1, aOut);
        }
    }


    /** The oracle: {@code xs:decimal} = what {@code BigDecimal} reads, without an exponent. */
    private static boolean xsDecimal(String aText)
    {
        return aText.indexOf('e') < 0 && aText.indexOf('E') < 0 && bigDecimalReads(aText);
    }


    private static boolean bigDecimalReads(String aText)
    {
        try
        {
            new BigDecimal(aText);
            return true;
        }
        catch (NumberFormatException e)
        {
            return false;
        }
    }
}
