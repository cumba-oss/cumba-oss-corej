package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * ⚑ <b>PINS OF AN OPEN OWNER QUESTION ({@code NV11}) — today's behaviour, not a ruling.</b> The
 * null-free terminal review (H1) found that an operand that does not exist at all — a {@code $}
 * name that is no key of the context, an engine-meta bareword that is no column (NV6 class (iii)) —
 * answers by its POSITION: on the left of a comparison it is compiled through
 * {@code operandPlan(…, true)} → {@code nameRefPlan}, which answers no vector, and the operator
 * answers no row; on the right it is compiled through {@code valuePlan} → {@code valueRefPlan},
 * which answers the computed missing, and the operator judges that value. So {@code $sev != AESEV}
 * fires on no row while {@code AESEV != $sev} fires on every row; {@code not} flips through
 * {@code invert}, and {@code empty} fires on every row ({@code FIRES_ON_ABSENT_COLUMN}).
 *
 * <p>
 * These pins exist so the owner's answer moves them deliberately: when {@code NV11} is ruled, the
 * expected sets below change with the fix, red first. Until then a change that moves any of them is
 * a behaviour change no one decided.
 * </p>
 */
class AbsentOperandPositionPinsTest
{

    private static final IDataTable T = MockTable.of().name("AE").col("USUBJID", "S1", "S2")
            .col("AESEV", "MILD", "").build();

    private static final BitSet NONE = new BitSet();

    private static final BitSet EVERY = every();

    private static BitSet every()
    {
        BitSet b = new BitSet();
        b.set(0, 2);
        return b;
    }


    private static BitSet evaluate(String expression)
    {
        // no variables at all: $sev is no key of the context ("Variable not in context")
        return ExprCompiler.compile(CheckExpressionParser.parse(expression))
                .evaluate(EvalRun.fullRange(EvaluationContext.builder().table(T)
                        .variables(new LinkedHashMap<>()).evaluationDomain(Domain.ROW).build()));
    }


    @Test
    void anAbsentDollarOperandAnswersByItsPosition()
    {
        List<Object[]> pins = List.of(new Object[]
        {
                "$sev != AESEV", NONE
        }, new Object[]
        {
                "AESEV != $sev", EVERY
        }, new Object[]
        {
                "$sev == AESEV", NONE
        }, new Object[]
        {
                "AESEV == $sev", NONE
        }, new Object[]
        {
                "not ($sev == AESEV)", EVERY
        }, new Object[]
        {
                "not (AESEV == $sev)", EVERY
        }, new Object[]
        {
                "$sev in [\"MILD\"]", NONE
        }, new Object[]
        {
                "$sev not in [\"MILD\"]", NONE
        }, new Object[]
        {
                "AESEV in $sev", NONE
        }, new Object[]
        {
                "AESEV not in $sev", EVERY
        }, new Object[]
        {
                "$sev > 1", NONE
        }, new Object[]
        {
                "empty($sev)", EVERY
        }, new Object[]
        {
                "not empty($sev)", NONE
        });
        assertAll(pins.stream().map(p -> (Executable) () -> assertEquals(p[1],
                evaluate((String) p[0]), "NV11 pin: " + p[0])));
    }


    /** The engine-meta bareword (EC-43) takes the same split. */
    @Test
    void anEngineMetaBarewordAnswersByItsPosition()
    {
        assertEquals(NONE, evaluate("library_variable_label_values != AESEV"), "NV11 pin: left");
        assertEquals(EVERY, evaluate("AESEV != library_variable_label_values"), "NV11 pin: right");
    }
}
