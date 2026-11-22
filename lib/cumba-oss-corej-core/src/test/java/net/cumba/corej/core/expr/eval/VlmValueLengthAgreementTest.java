package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.ODM;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * G-605 (PLAN-engine-gap-vlm-value-length-nonconforming EVL-T3): {@code vlm_value_length} leaves a
 * value unmeasured exactly when the value does not spell its {@code integer} / {@code float} type —
 * judged by an oracle outside the engine ({@link BigInteger} for {@code integer};
 * {@link BigDecimal} without an exponent for {@code float}, the {@code xs:decimal} grammar ODM
 * 1.3.2 §2.13 gives Define-XML's {@code float}) — and agrees with {@code vlm_type_conforms} on
 * every such value. The population is every string of length 0 to 4 over an alphabet of digits,
 * signs, the point, an exponent letter, a comparator and a blank, so each spelling the grammar has
 * to tell apart is reached; the population's size is asserted, so a shrunken alphabet cannot pass
 * vacuously.
 */
class VlmValueLengthAgreementTest
{

    private static final char[] ALPHABET =
    {
            '0', '1', '9', '-', '+', '.', 'e', '<', ' '
    };

    private static final int MAX_LENGTH = 4;

    private static VlmResolver vlm;

    private static List<String> values;

    @BeforeAll
    static void load() throws IOException
    {
        ODM odm;
        try (InputStream in = VlmValueLengthAgreementTest.class
                .getResourceAsStream("/define/define-vlm-length-types.xml"))
        {
            assertNotNull(in, "fixture");
            odm = new DefineXmlParser().parse(in);
        }
        vlm = VlmResolver.from(new OdmDefineXMLProvider(odm).metaDataVersion());
        assertNotNull(vlm, "the fixture carries value-level metadata");
        values = new ArrayList<>();
        List<String> layer = List.of("");
        for (int length = 0; length <= MAX_LENGTH; length++)
        {
            values.addAll(layer);
            List<String> next = new ArrayList<>();
            for (String prefix : layer)
            {
                for (char c : ALPHABET)
                {
                    next.add(prefix + c);
                }
            }
            layer = next;
        }
    }


    /** 1 + 9 + 81 + 729 + 6561 strings. */
    @Test
    void thePopulationIsEveryStringUpToTheMaximumLength()
    {
        assertEquals(7381, values.size());
    }


    @Test
    void anIntegerIsMeasuredExactlyWhenItIsAWholeNumber() throws IOException
    {
        assertAgreement("INT3", VlmValueLengthAgreementTest::isWholeNumber);
    }


    @Test
    void aFloatIsMeasuredExactlyWhenItIsADecimalNumber() throws IOException
    {
        assertAgreement("FLT3", VlmValueLengthAgreementTest::isDecimalNumber);
    }


    /**
     * For every value under the {@code aTestCode} definition: unmeasured ⟺ non-empty and rejected
     * by {@code aOracle}, and unmeasured ⟺ {@code vlm_type_conforms} is false.
     */
    private static void assertAgreement(String aTestCode, Predicate<String> aOracle)
        throws IOException
    {
        IDataTable t = MockTable.of().name("LB")
                .col("LBTESTCD",
                        Collections.nCopies(values.size(), aTestCode).toArray(String[]::new))
                .col("LBSTRESC", values.toArray(String[]::new)).build();
        EvaluationContext ctx = EvaluationContext.builder().table(t).datasetResolver(_ -> null)
                .domainName("LB").vlmResolver(vlm).variables(Map.of("variable_name", "LBSTRESC"))
                .build();
        Vector length = ExprCompiler.evaluateValueExpression(
                CheckExpressionParser.parse("vlm_value_length(varname())"), ctx);
        Vector conforms = ExprCompiler.evaluateValueExpression(
                CheckExpressionParser.parse("vlm_type_conforms(varname())"), ctx);
        assertNotNull(length);
        assertNotNull(conforms);
        List<String> disagreements = new ArrayList<>();
        int unmeasured = 0;
        for (int row = 0; row < values.size(); row++)
        {
            String value = values.get(row);
            boolean expected = !value.isEmpty() && !aOracle.test(value);
            boolean missing = length.isMissing(row);
            unmeasured += missing ? 1 : 0;
            if (missing != expected)
            {
                disagreements
                        .add("'" + value + "' oracle " + (expected ? "unmeasured" : "measured"));
            }
            Object verdict = conforms.value(row).present();
            if (missing != Boolean.FALSE.equals(verdict))
            {
                disagreements.add("'" + value + "' vlm_type_conforms " + verdict);
            }
        }
        assertEquals(List.of(), disagreements, aTestCode);
        // both outcomes are reached: neither side of the equivalence is vacuous
        assertTrue(unmeasured > 0 && unmeasured < values.size() - 1,
                aTestCode + ": unmeasured " + unmeasured);
    }


    /** The oracle of {@code integer}: what {@link BigInteger} reads as a base-10 integer. */
    private static boolean isWholeNumber(String aValue)
    {
        try
        {
            new BigInteger(aValue);
            return true;
        }
        catch (NumberFormatException e)
        {
            return false;
        }
    }


    /**
     * The oracle of {@code float}: what {@link BigDecimal} reads as a number, less an exponent
     * ({@code xs:decimal} has none).
     */
    private static boolean isDecimalNumber(String aValue)
    {
        if (aValue.indexOf('e') >= 0 || aValue.indexOf('E') >= 0)
        {
            return false;
        }
        try
        {
            new BigDecimal(aValue);
            return true;
        }
        catch (NumberFormatException e)
        {
            return false;
        }
    }
}
