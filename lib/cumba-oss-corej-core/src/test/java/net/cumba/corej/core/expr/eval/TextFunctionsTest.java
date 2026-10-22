package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@link TextFunctions#parse} — the load-time scanner of a {@code printf} format (CJ-2 W2, SCAN):
 * the literal pieces and the conversions it reads, {@code %%} as a literal percent, the flags
 * {@code 0 - + space}, a width and a precision; and the exact refusal of a format that ends inside
 * a conversion, at every position of the conversion it ends in.
 */
class TextFunctionsTest
{

    private static List<String> split(String joined)
    {
        return Arrays.asList(joined.split(",", -1));
    }


    /**
     * A valid format: its literal pieces (one more than the conversions, {@code ,}-joined here) and
     * its conversion specs ({@code ,}-joined, empty when none).
     */
    @ParameterizedTest
    @CsvSource(value =
    {
            "abc|abc|", "100%%|100%|", "%%|%|", "%%%s|%,|%s", "a%sb|a,b|%s", "%s%%|,%|%s",
            "%05d|,|%05d", "%0+5d|,|%0+5d", "%-5s;|,;|%-5s", "% d|,|% d", "%+d|,|%+d",
            "%12.3f|,|%12.3f", "%.2e%x|,,|%.2e,%x", "%5s%%|,%|%5s", "x%dy%fz|x,y,z|%d,%f"
    }, delimiter = '|')
    void aValidFormatSplitsIntoItsLiteralsAndConversions(String format, String literals,
            String specs)
    {
        TextFunctions.Format parsed = TextFunctions.parse(format);
        assertEquals(split(literals), parsed.literals(), format);
        assertEquals(specs == null ? List.of() : split(specs),
                parsed.conversions().stream().map(TextFunctions.Conversion::spec).toList(), format);
        assertEquals(parsed.conversions().size() + 1, parsed.literals().size(), format);
    }


    /**
     * A format that ends inside a conversion — after the {@code %}, a flag, a width, a precision.
     */
    @ParameterizedTest
    @CsvSource(value =
    {
            "abc%|%", "%|%", "%-|%-", "%0|%0", "%0-|%0-", "%5|%5", "%05|%05", "%12|%12",
            "%5.2|%5.2", "%.25|%.25", "a%sb%+|%+"
    }, delimiter = '|')
    void aFormatEndingInsideAConversionIsRefusedNamingIt(String format, String conversion)
    {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> TextFunctions.parse(format), format);
        assertEquals("printf format \"" + format + "\" ends inside the conversion " + conversion,
                ex.getMessage());
    }


    /** A precision point with no digit behind it, at the end and before the letter. */
    @ParameterizedTest
    @CsvSource(value =
    {
            "%5.|%5.", "%.|%.", "%.f|%.f", "%-8.s|%-8.s"
    }, delimiter = '|')
    void aPrecisionWithoutDigitsIsRefusedNamingIt(String format, String conversion)
    {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> TextFunctions.parse(format), format);
        assertEquals("printf format \"" + format + "\": a precision needs digits after the '.' in "
                + conversion, ex.getMessage());
    }


    /**
     * The flag scan reads {@code 0} as a flag, not as the first width digit: {@code %0-5d} is the
     * conversion Java refuses (both {@code -} and {@code 0}), never an unsupported {@code %0-}.
     */
    @ParameterizedTest
    @CsvSource(value =
    {
            "%0-5d|%0-5d", "%-05d|%-05d", "%.2d|%.2d"
    }, delimiter = '|')
    void aFlagCombinationJavaRefusesIsTheWholeConversion(String format, String conversion)
    {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> TextFunctions.parse(format), format);
        assertTrue(ex.getMessage().startsWith("printf format \"" + format + "\": the conversion "
                + conversion + " is not valid ("), ex.getMessage());
    }


    @ParameterizedTest
    @CsvSource(value =
    {
            "%q|%q", "%5n|%5n", "a%%%t|%t", "%-+ 07.1z|%-+ 07.1z"
    }, delimiter = '|')
    void anUnsupportedLetterIsRefusedNamingTheConversion(String format, String conversion)
    {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> TextFunctions.parse(format), format);
        assertTrue(ex.getMessage().startsWith(
                "printf format \"" + format + "\": unsupported conversion " + conversion + " — "),
                ex.getMessage());
    }


    /**
     * {@link TextFunctions#validateLpadCall}'s fill judgement (Pack CJ-2 W3, the KIND row of the
     * fill's literal kind): a STRING and a NUMBER fill are both judged by the text they pad with —
     * one character passes, two are refused — and a fill of another literal kind is not this
     * validator's to judge.
     */
    @Test
    void anLpadFillOfEitherWrittenKindIsJudgedByItsText()
    {
        Expr x = CheckExpressionParser.parse("X");
        Expr width = new Expr.Lit(Expr.LitKind.NUMBER, 3.0);
        IllegalArgumentException text = assertThrows(IllegalArgumentException.class,
                () -> TextFunctions.validateLpadCall(
                        List.of(x, width, new Expr.Lit(Expr.LitKind.STRING, "ab"))));
        assertEquals("argument 'fill' of 'lpad' takes exactly one character, not \"ab\"",
                text.getMessage());
        IllegalArgumentException number = assertThrows(IllegalArgumentException.class,
                () -> TextFunctions.validateLpadCall(
                        List.of(x, width, new Expr.Lit(Expr.LitKind.NUMBER, 12.0))));
        assertEquals("argument 'fill' of 'lpad' takes exactly one character, not \"12\"",
                number.getMessage());
        // one character of either kind, and a boolean literal (stage A's PARAMETER_TYPE, not
        // this validator's), pass: returning normally is the contract for each
        TextFunctions.validateLpadCall(List.of(x, width, new Expr.Lit(Expr.LitKind.NUMBER, 0.0)));
        TextFunctions.validateLpadCall(List.of(x, width, new Expr.Lit(Expr.LitKind.BOOL, true)));
    }
}
