package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.BitSet;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.RuleDefinitionException;
import org.junit.jupiter.api.Test;

/**
 * The node-kind and function-name gates of {@link ExprCompiler} seen through their answers, each
 * against its nearest sibling (Pack CJ-2 W3, the KIND survivors): the gate's target answers one
 * way, the sibling the other, so a gate that stops telling them apart changes a verdict. Compiled
 * directly ({@link NativeExprEvaluator#evaluate}) over a two-row table.
 */
class ExprCompilerKindSiblingsTest
{

    /**
     * Row 0 is the row the siblings disagree on: X / Z cut to the day {@code 2020-05-01} that D's
     * midnight datetime contains, F the day E's datetime falls on, P a numeric text.
     */
    private static EvaluationContext ctx()
    {
        return EvaluationContext.builder().table(RealTables.of("AE").str("USUBJID", "S1", "S2")
                .str("X", "2020-05-01T10:00", "2021-01-01T10:00")
                .str("Z", "ab2020-05-01", "ab2021-01-01").str("W", "2020-05-01", "2021-01-01")
                .str("D", "2020-05-01T00:00", "2022-01-01T00:00")
                .str("E", "2020-05-01T09:15", "2020-05-01T09:15")
                .str("F", "2020-05-01", "2020-05-02").str("P", "10.0", "x").str("Q", "y", "z")
                .build()).variables(Map.of("$l", List.of("P1D", "P2D"), "$p", List.of("10.0", "x")))
                .build();
    }


    private static BitSet eval(String text)
    {
        return NativeExprEvaluator.evaluate(CheckExpressionParser.parse(text), ctx());
    }


    private static BitSet bits(int... set)
    {
        BitSet b = new BitSet();
        for (int i : set)
        {
            b.set(i);
        }
        return b;
    }


    /**
     * {@code isAffixCall}: an affix {@code !=} is the plain (string) comparison whatever the right
     * operand's tag, so {@code prefix} / {@code suffix} cut to {@code 2020-05-01} differ from D's
     * text on row 0; any other two-argument call ({@code coalesce}) takes the right operand's date
     * family, where the day and its midnight are one date.
     */
    @Test
    void anAffixInequalityIsTextualAndItsSiblingTakesTheDateFamily()
    {
        assertEquals(bits(0, 1), eval("prefix(X, 10) != date(D)"), "prefix: text");
        assertEquals(bits(0, 1), eval("suffix(Z, 10) != date(D)"), "suffix: text");
        assertEquals(bits(1), eval("coalesce(W, \"x\") != date(D)"), "coalesce: a date");
    }


    /**
     * {@code isListValuedFunctionCall}'s element-wise arm: a lifted call over a list LITERAL is a
     * list probe — any element a member — never the list's rendering compared as one value.
     */
    @Test
    void aLiftOverAListLiteralIsAListProbe()
    {
        assertEquals(bits(0, 1), eval("upper([\"a\", \"z\"]) in [\"A\"]"));
        assertEquals(bits(), eval("upper([\"b\", \"z\"]) in [\"A\"]"));
    }


    /**
     * {@code isNumberValued}: a {@code num()}-marked list probe compares each element NUMERICALLY
     * ({@code "10.0"} is the member 10), and so does a lifted call whose scalar result is a number
     * ({@code abs}); a lifted call whose scalar result is a string compares the elements as text
     * ({@code "10.0"} is not {@code "10"}).
     */
    @Test
    void aNumberValuedListProbeIsNumericAndAStringValuedOneIsText()
    {
        assertEquals(bits(0), eval("num(values([P, Q])) in [10]"), "num(): numeric");
        assertEquals(bits(), eval("upper(values([P, Q])) in [10]"), "upper(): text");
        assertEquals(bits(0), eval("abs(num(values([P, Q]))) in [10]"), "abs(): numeric");
        // a $ list probe is no call: its elements are compared as text unless num() marks it
        assertEquals(bits(), eval("$p in [10]"), "$p: text");
        assertEquals(bits(0, 1), eval("num($p) in [10]"), "num($p): numeric");
    }


    /**
     * {@code isValueReadMemberSource}'s substitution arm: a temporal probe against a {@code ~}
     * member source is compared by the hull rule — the day {@code 2020-05-01} is a member of
     * {@code {2020-05-01T09:15}} — never as text.
     */
    @Test
    void aTemporalProbeAgainstASubstitutionIsReadByTheHullRule()
    {
        assertEquals(bits(0), eval("date(F) in (E ~ /^(.*)$/$1/)"));
        assertEquals(bits(1), eval("date(F) not in (E ~ /^(.*)$/$1/)"));
    }


    /**
     * {@code operandPlan}'s duration arm: only a literal or a bare COLUMN is scalar by shape and
     * skips the guard; a {@code $} holding a list is the rule's ERROR, never its text compared per
     * row.
     */
    @Test
    void aDurationOverABindingHoldingAListIsTheNotElementwiseError()
    {
        RuleDefinitionException error = assertThrows(RuleDefinitionException.class,
                () -> eval("duration($l) != \"P1D\""));
        assertEquals(ListArgument.notElementwise("duration", "x"), error.getMessage());
        assertEquals(bits(0, 1), eval("duration(X) != \"P1D\""), "a column: one value per row");
    }


    /**
     * {@code isStaticallyScalar}'s substitution arm: a {@code ~} has its subject's shape, so a
     * lifted call over a substitution of a LIST is lifted element by element (a list of lengths),
     * and over a substitution of a column it is the plain per-row call.
     */
    @Test
    void aLiftedCallOverASubstitutionTakesItsSubjectsShape()
    {
        EvaluationContext two = EvaluationContext.builder()
                .table(RealTables.of("AE").str("A", "a", "q").str("Y", "x", "yy").build()).build();
        Vector overList = java.util.Objects.requireNonNull(ExprCompiler.evaluateValueExpression(
                CheckExpressionParser.parse("len(values([A, Y]) ~ /^(.*)$/$1/)"), two));
        assertEquals("[1, 1]", String.valueOf(overList.value(0).resolved()));
        assertEquals("[1, 2]", String.valueOf(overList.value(1).resolved()));
        Vector overColumn = java.util.Objects.requireNonNull(ExprCompiler
                .evaluateValueExpression(CheckExpressionParser.parse("len(Y ~ /^(.*)$/$1/)"), two));
        assertEquals("2", String.valueOf(overColumn.value(1).resolved()));
    }
}
