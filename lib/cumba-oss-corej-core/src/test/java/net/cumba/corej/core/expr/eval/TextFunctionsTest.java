package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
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

    // ------------------------------------------------------------------
    // Pack CJ-2 W4 — the text of a value and printf's per-row missing answer
    // ------------------------------------------------------------------


    @Test
    void theTextOfACarrierlessNumberIsItsCanonicalTextAndAListHasNone()
    {
        assertEquals("3", TextFunctions.text(TypedValue.resolved(DataValueType.DOUBLE, 3.0)));
        assertEquals("2.5", TextFunctions.text(TypedValue.resolved(DataValueType.DOUBLE, 2.5)));
        assertNull(TextFunctions.text(TypedValue.resolved(DataValueType.STRING, List.of("a"))),
                "a list has no scalar text");
        assertEquals("x", TextFunctions.text(TypedValue.resolved(DataValueType.STRING, "x")));
    }


    private static ComputedVector cells(Object... aValues)
    {
        return new ComputedVector(aValues.length, DataValueType.STRING, row -> aValues[row]);
    }


    /** The missing identity of one printf row, read from the cell the row carries. */
    private static MissingValue missingOf(Vector aOut, int aRow)
    {
        IDataValue cell = aOut.value(aRow).sourceCell();
        assertNotNull(cell, "a missing answer is a real (missing) value, never null");
        return TypedValue.missingIdentityOf(cell);
    }


    @Test
    void aMissingArgumentIsTheRowsAnswerAndTwoDistinctMissingsAreMis()
    {
        IDataValue a = DataValues.missing(MissingValue.MIS_A);
        IDataValue b = DataValues.missing(MissingValue.MIS_B);
        Vector out = TextFunctions.printf(3, ConstVector.of("%s-%s"),
                List.of(cells(a, a, "x"), cells(a, b, "y")));
        assertSame(MissingValue.MIS_A, missingOf(out, 0), "one identity, twice: that identity");
        assertSame(MissingValue.MIS, missingOf(out, 1), "two distinct identities: MIS (D86a)");
        assertEquals("x-y", out.asString(2));
    }


    /**
     * A flag Java refuses only for a NUMBER is judged with a number (Pack CJ-2 W5, the RETVAL row
     * of {@code sample}): {@code %+x} and {@code % x} are refused at load, because the scanner
     * probes {@code %x} with a long — a {@code null} probe would format {@code "null"} and pass.
     */
    @ParameterizedTest
    @CsvSource(value =
    {
            "%+x|%+x", "a % x|% x"
    }, delimiter = '|')
    void aFlagRefusedOnlyForANumberIsProbedWithANumber(String format, String conversion)
    {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> TextFunctions.parse(format), format);
        assertTrue(ex.getMessage().startsWith("printf format \"" + format + "\": the conversion "
                + conversion + " is not valid ("), ex.getMessage());
    }


    /**
     * {@code lpad}'s per-row answers (Pack CJ-2 W5, the RETVAL rows of {@code lpad} and
     * {@code integral}): a missing text is that missing, identity kept; a width it cannot use
     * (negative) is the computed missing — both real missing cells, never null; and a width given
     * as a plain long pads to that width.
     */
    @Test
    void lpadKeepsAMissingTextAndAnswersAnUnusableWidthWithTheComputedMissing()
    {
        Vector out = TextFunctions.lpad(3,
                cells(DataValues.missing(MissingValue.MIS_A), "ab", "ab"), cells(5L, -1L, 5L),
                null);
        assertSame(MissingValue.MIS_A, missingOf(out, 0), "the text's own missing");
        assertSame(MissingValue.MIS, missingOf(out, 1), "a negative width");
        assertEquals("   ab", out.asString(2));
        assertEquals("   ab",
                TextFunctions.lpad(1, ConstVector.of("ab"), ConstVector.of(5L), null).asString(0),
                "a constant long width");
    }


    @Test
    void aMissingFormatIsTheComputedMissingOnEveryRow()
    {
        Vector out = TextFunctions.printf(2, ConstVector.computedMissing(), List.of());
        assertSame(MissingValue.MIS, missingOf(out, 0));
        assertSame(MissingValue.MIS, missingOf(out, 1));
    }


    @Test
    void aValueANumericConversionCannotTakeIsTheComputedMissing()
    {
        Vector out = TextFunctions.printf(2, ConstVector.of("n=%d"),
                List.of(cells("abc", DataValues.of(4L))));
        assertSame(MissingValue.MIS, missingOf(out, 0));
        assertEquals("n=4", out.asString(1));
    }


    /**
     * {@code lpad}'s width limits are inclusive and a width it cannot read is no width (Pack CJ-2
     * W6, the NULL / NULLEMPTY rows of {@code lpad} and {@code integral}): a width of 0 leaves the
     * text as it is, a width of exactly {@link TextFunctions#MAX_WIDTH} pads to it, one above is
     * the computed missing, and a missing width is the computed missing too — never "no padding".
     */
    @Test
    void lpadTakesTheWidthBoundsInclusivelyAndAMissingWidthIsMissing()
    {
        Vector out = TextFunctions.lpad(
                4, cells("ab", "ab", "ab", "ab"), cells(0L, (long) TextFunctions.MAX_WIDTH,
                        TextFunctions.MAX_WIDTH + 1L, DataValues.missing(MissingValue.MIS_A)),
                null);
        assertEquals("ab", out.asString(0));
        assertEquals(TextFunctions.MAX_WIDTH, out.asString(1).length());
        assertTrue(out.asString(1).endsWith(" ab"), "padded on the left");
        assertSame(MissingValue.MIS, missingOf(out, 2), "above the widest result");
        assertSame(MissingValue.MIS, missingOf(out, 3), "a missing width");
    }


    /**
     * A per-row {@code fill} that is not exactly one character is the row's computed missing (Pack
     * CJ-2 W6, the NULLEMPTY row of {@code oneChar}) — never an empty fill that leaves the text
     * unpadded; one character pads.
     */
    @Test
    void aPerRowFillOfOtherThanOneCharacterIsTheComputedMissing()
    {
        Vector out = TextFunctions.lpad(4, cells("ab", "ab", "ab", "ab"), ConstVector.of(4L),
                cells("xy", "", "0", DataValues.missing(MissingValue.MIS_A)));
        assertSame(MissingValue.MIS, missingOf(out, 0), "two characters");
        assertSame(MissingValue.MIS, missingOf(out, 1), "no character");
        assertEquals("00ab", out.asString(2));
        assertSame(MissingValue.MIS, missingOf(out, 3), "a missing fill is no character");
    }


    /**
     * The numeric conversions read a value by its TYPE (Pack CJ-2 W6, the rows of {@code argument}
     * and {@code number}): {@code %x} of 0 is "0" (only a negative is refused), {@code %f} of a
     * LONG cell is its number, and a character cell is the computed missing even when its text
     * reads as a number.
     */
    @Test
    void theNumericConversionsReadAValueByItsType()
    {
        Vector hex = TextFunctions.printf(2, ConstVector.of("%x"), List.of(cells(0L, -1L)));
        assertEquals("0", hex.asString(0));
        assertSame(MissingValue.MIS, missingOf(hex, 1), "a negative %x");
        Vector fixed = TextFunctions.printf(2, ConstVector.of("%.1f"),
                List.of(cells(DataValues.of(3L), DataValues.of("2.5"))));
        assertEquals("3.0", fixed.asString(0));
        assertSame(MissingValue.MIS, missingOf(fixed, 1),
                "a character cell, though its text reads as a number");
    }


    /**
     * A literal {@code lpad} width is judged on the closed range {@code [0, MAX_WIDTH]} (Pack CJ-2
     * W7, the BOUND row of {@link TextFunctions#validateLpadCall}): both ends load, one past either
     * end is the load error naming the width.
     */
    @Test
    void aLiteralLpadWidthIsJudgedOnTheClosedRange()
    {
        Expr x = CheckExpressionParser.parse("X");
        TextFunctions
                .validateLpadCall(Arrays.asList(x, new Expr.Lit(Expr.LitKind.NUMBER, 0.0), null));
        TextFunctions.validateLpadCall(Arrays.asList(x,
                new Expr.Lit(Expr.LitKind.NUMBER, (double) TextFunctions.MAX_WIDTH), null));
        for (double width : new double[]
        {
                -1.0, TextFunctions.MAX_WIDTH + 1.0
        })
        {
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> TextFunctions.validateLpadCall(
                            Arrays.asList(x, new Expr.Lit(Expr.LitKind.NUMBER, width), null)),
                    String.valueOf(width));
            assertEquals("argument 'width' of 'lpad' takes an integral number from 0 to "
                    + TextFunctions.MAX_WIDTH + ", not " + width, ex.getMessage());
        }
    }


    /**
     * {@code %d} takes a DOUBLE cell exactly where its whole value is a {@code long} (Pack CJ-2 W7,
     * the BOUND rows of {@code integral}): {@code -2^63} is {@link Long#MIN_VALUE} and prints,
     * while {@code 2^63} is one past {@link Long#MAX_VALUE} and is the computed missing — never the
     * saturated maximum.
     */
    @Test
    void aWholeDoubleIsIntegralExactlyWithinTheLongRange()
    {
        Vector out = TextFunctions.printf(2, ConstVector.of("%d"),
                List.of(cells(DataValues.of(-0x1p63), DataValues.of(0x1p63))));
        assertEquals(String.valueOf(Long.MIN_VALUE), out.asString(0));
        assertSame(MissingValue.MIS, missingOf(out, 1), "2^63 is no long");
        Long lowest = TextFunctions.integral(TypedValue.resolved(DataValueType.DOUBLE, -0x1p63));
        assertNotNull(lowest, "-2^63 is a long");
        assertEquals(Long.MIN_VALUE, lowest.longValue());
        assertNull(TextFunctions.integral(TypedValue.resolved(DataValueType.DOUBLE, 0x1p63)));
    }


    /**
     * T2 fold M2 of {@code PLAN-retire-untyped-resolved-view}: {@code text()} of a missing carrier
     * is refused like {@code present()} — a cell-sourced one too, whose cell branch read the
     * missing cell's marker text silently. Every caller answers the missing case first.
     */
    @Test
    void textRefusesAMissingCarrierCellSourcedOrNot()
    {
        assertThrows(IllegalStateException.class, () -> TextFunctions.text(TypedValue
                .typedCell(DataValueType.STRING, DataValues.missing(MissingValue.MIS_A))));
        assertThrows(IllegalStateException.class,
                () -> TextFunctions.text(TypedValue.typedCell(DataValueType.MISSING,
                        net.cumba.corej.core.exec.ScalarSemantics.computedMissing())));
        assertEquals("abc", TextFunctions.text(TypedValue.column(DataValueType.STRING,
                new net.cumba.datatable.values.DataValueString("abc"))));
        assertEquals("5", TextFunctions.text(TypedValue.resolved(DataValueType.DOUBLE, 5.0)));
    }
}
