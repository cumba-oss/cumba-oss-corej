package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;
import java.util.stream.Stream;
import net.cumba.corej.core.ExprNesting;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@link NameListBinding#firstValueRead} — the loader's twin of stage A's name-list judgement for a
 * tree stage A never walks — finds a name-list binding read as a value wherever it stands, and
 * admits it at a splice slot, a splice slot's list literal included (Pack CJ-2 W1, the WALK
 * survivors of {@code firstRead} and {@code argumentRead}).
 */
class NameListBindingTest
{

    private static final String WHERE = "the binding $v";

    /** {@code $m} holds two column names. */
    private static final Map<String, Expr> NAME_LISTS = Map.of("$m",
            CheckExpressionParser.parse("[AETERM, AEDECOD]"));

    private static String firstValueRead(String text)
    {
        return NameListBinding.firstValueRead(CheckExpressionParser.parse(text), NAME_LISTS, WHERE);
    }


    static Stream<ExprNesting.Placed> valueReadPlacements()
    {
        return ExprNesting.operand("$m", "AETERM", "USUBJID == \"x\"").stream();
    }


    /** A value read of {@code $m} is the same refusal wherever it stands, a list item included. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("valueReadPlacements")
    void aValueReadIsRefusedWhereverItStands(ExprNesting.Placed placed)
    {
        assertEquals(WHERE + ": " + NameListBinding.hint("$m", NAME_LISTS.get("$m")),
                firstValueRead(placed.text()), placed.position());
    }


    /**
     * At a splice slot the reference is the admitted read — written alone and as a member of the
     * slot's list literal — while a computed member of that list is still walked.
     */
    @Test
    void aSpliceSlotsListAdmitsTheReferenceAndWalksTheRest()
    {
        assertNull(firstValueRead("max(AESEQ, group=$m) > 0"));
        assertNull(firstValueRead("max(AESEQ, group=[$m, USUBJID]) > 0"));
        assertEquals(WHERE + ": " + NameListBinding.hint("$m", NAME_LISTS.get("$m")),
                firstValueRead("max(AESEQ, group=[upper($m), USUBJID]) > 0"));
    }
}
