package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * {@link GroupSplice#spliceSlots}: a {@code by=} sort-key slot hands the seams the COLUMN each
 * member orders by — the descriptor's ({@code asc(X)} / {@code desc(X)}) and the numeric key's
 * ({@code num(X)}, engine-language EL1) — never the wrapper; and the two members the printed form
 * of a message reads ({@link GroupSplice.Name}, {@link GroupSplice.Sided}) print as authored.
 */
class GroupSpliceSlotOperandsTest
{

    private static List<String> operands(String call, String parameter)
    {
        Expr.Call c = (Expr.Call) CheckExpressionParser.parse(call);
        for (GroupSplice.Slot slot : GroupSplice.spliceSlots(c))
        {
            if (slot.parameter().equals(parameter))
            {
                return slot.operands().stream().map(ExpressionPrinter::print).toList();
            }
        }
        throw new AssertionError("no slot " + parameter + " on " + call);
    }


    /** A descriptor and a numeric key are unwrapped to the column they order by. */
    @Test
    void aSortKeySlotHandsTheColumnsTheKeysOrderBy()
    {
        assertEquals(List.of("AESTDTC", "AESEQ", "AETERM", "AEDECOD"),
                operands("is_sorted_by(AESTDTC, by=[asc(AESTDTC), num(AESEQ), AETERM,"
                        + " desc(num(AEDECOD))])", SortKeys.PARAMETER));
    }


    /**
     * Only the one-argument {@code num(X)} is unwrapped: a malformed {@code num(X, Y)} stays as
     * written ({@code SortKeys.read} refuses it).
     */
    @Test
    void aMalformedNumericKeyStaysAsWritten()
    {
        assertEquals(List.of("num(AESEQ, AETERM)"),
                operands("is_sorted_by(AESTDTC, by=[num(AESEQ, AETERM)])", SortKeys.PARAMETER));
    }


    /** A group slot is not a sort-key slot: its members pass through as written. */
    @Test
    void aGroupSlotKeepsItsMembersAsWritten()
    {
        assertEquals(List.of("USUBJID", "asc(AESEQ)"),
                operands("record_count(group=[USUBJID, asc(AESEQ)])", "group"));
    }


    /** A plain name prints as itself; a sided member prints its two sides. */
    @Test
    void theNameAndSidedMembersPrintAsAuthored()
    {
        assertEquals("USUBJID", new GroupSplice.Name("USUBJID").printed());
        assertEquals("{left: RSUBJID, right: USUBJID}",
                new GroupSplice.Sided("RSUBJID", "USUBJID").printed());
    }
}
