package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-feature-engine-language} EL3 — {@code put(x, format)} and {@code putn(x, format)}
 * (owner 2026-10-31: the SAS names; printf's vocabulary for now; {@code Locale.ROOT}): one
 * conversion and no other text, checked at load; per row {@code printf(format, x)} — a missing
 * {@code x} keeps its identity, a value the conversion cannot take is the computed {@code MIS};
 * {@code putn} takes a numeric conversion and no string literal value. Before EL3 neither name
 * existed (an unknown element at load), so each test here was red.
 */
class PutFunctionsTest
{

    /** NUM 5 / 1.005 / 1.5 / missing .A; CHAR "3" / "abc" / "x" / "y". */
    private static IDataTable t()
    {
        return MockTable.of().name("DM").colDouble("NUM", 5.0, 1.005, 1.5, null)
                .col("CHAR", "3", "abc", "x", "y").build();
    }


    private static Vector eval(String expression)
    {
        EvaluationContext ctx = EvaluationContext.builder().table(t()).build();
        Vector v = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(expression),
                ctx);
        assertNotNull(v, expression);
        return v;
    }


    private static boolean isMis(Vector v, int row)
    {
        IDataValue cell = v.value(row).sourceCell();
        return cell != null && TypedValue.missingIdentityOf(cell) == MissingValue.MIS;
    }


    private static String loadError(String check)
    {
        String json = "{\"rules\":{\"R\":{\"Core\":{\"Id\":\"R\"},\"Check\":{\"expression\":\""
                + check.replace("\\", "\\\\").replace("\"", "\\\"")
                + "\"},\"Outcome\":{\"Message\":\"m\"}}}}";
        try
        {
            Rule r = RulePackageLoader.loadFromString(json).getRules().get("R");
            assertNotNull(r);
            return String.valueOf(r.getLoadError());
        }
        catch (java.io.IOException e)
        {
            throw new java.io.UncheckedIOException(e);
        }
    }


    @Test
    void putFormatsOneValueAsPrintfDoes()
    {
        Vector padded = eval("put(NUM, \"%05.1f\")");
        assertEquals("005.0", padded.asString(0));
        assertEquals("001.0", padded.asString(1), "the raw 1.005 under %.1f (Locale.ROOT)");
        Vector integral = eval("put(NUM, \"%03d\")");
        assertEquals("005", integral.asString(0));
        assertTrue(isMis(integral, 2), "1.5 at %d: no truncation — the computed MIS");
        assertSame(MissingValue.MIS,
                TypedValue.missingIdentityOf(
                        java.util.Objects.requireNonNull(integral.value(3).sourceCell())),
                "a missing value keeps its own identity (a null DOUBLE cell is MIS)");
        Vector special = TextFunctions.put(1,
                new ComputedVector(1, net.cumba.datatable.values.DataValueType.STRING,
                        _ -> DataValues.missing(MissingValue.MIS_A)),
                ConstVector.of("%d"));
        assertSame(MissingValue.MIS_A,
                TypedValue.missingIdentityOf(
                        java.util.Objects.requireNonNull(special.value(0).sourceCell())),
                ".A stays .A (D36 / D85c)");
        assertEquals("abc", eval("put(CHAR, \"%s\")").asString(1), "the cell's own text");
        assertTrue(isMis(eval("put(CHAR, \"%d\")"), 0), "a text \"3\" at %d: MIS (printf's rule)");
    }


    @Test
    void putnTakesNumbersOnly()
    {
        assertEquals("5", eval("putn(NUM, \"%d\")").asString(0));
        Vector text = eval("putn(CHAR, \"%d\")");
        assertTrue(isMis(text, 0), "putn over a text cell, even numeric text: MIS");
        assertEquals("3", eval("putn(num(CHAR), \"%d\")").asString(0), "the advised spelling");
    }


    @Test
    void theLoadErrorsNameTheRule()
    {
        assertTrue(loadError("put(CHAR, CHAR) == \"a\"").contains("takes a string literal"),
                "a computed format");
        for (String format : List.of("Visit %d", "%d%%", "%d%d", ""))
        {
            String error = loadError("put(NUM, \"" + format + "\") == \"a\"");
            assertTrue(error.contains("must be exactly one conversion — compose text with printf"),
                    format + ": " + error);
        }
        assertTrue(loadError("put(NUM, \"%n\") == \"a\"").contains("unsupported conversion"));
        assertTrue(loadError("putn(NUM, \"%s\") == \"a\"")
                .contains("putn takes a numeric format (%d %f %e %x) — for text use put"));
        assertTrue(loadError("putn(\"3\", \"%d\") == \"a\"")
                .contains("putn takes a numeric value, not the string literal"));
        assertTrue(loadError("put(1.5, \"%d\") == \"a\"").contains("takes an integral number"),
                "printf's literal rule");
        assertNull(nullIfNone(loadError("put(NUM, \"%-8.2f\") == \"a\"")), "a clean call loads");
        assertTrue(!"null".equals(loadError("char(NUM, \"%d\") == \"a\"")),
                "char(x, fmt) stays an arity load error");
    }


    private static String nullIfNone(String error)
    {
        return "null".equals(error) ? null : error;
    }
}
