package net.cumba.corej.core.expr.convert;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * {@link BindingInliner#inlineNameSlotBindings}: a binding holding the LIST form of a name slot (a
 * non-empty list literal of string literals, S4 {@code colref([…])}) moves into the slot; any other
 * list stays a binding reference (Pack CJ-2 W1, the survivors of {@code isNameList}).
 */
class BindingInlinerNameSlotTest
{

    private static String inlined(String text, Expr held)
    {
        return ExpressionPrinter.print(BindingInliner
                .inlineNameSlotBindings(CheckExpressionParser.parse(text), Map.of("$c", held)));
    }


    @Test
    void aListOfQuotedNamesMovesIntoTheNameSlot()
    {
        assertEquals("colref([\"AETERM\", \"AEDECOD\"]) == \"x\"", inlined("colref($c) == \"x\"",
                CheckExpressionParser.parse("[\"AETERM\", \"AEDECOD\"]")));
    }


    @Test
    void anEmptyListOrAListOfColumnsStaysTheBindingReference()
    {
        assertEquals("colref($c) == \"x\"",
                inlined("colref($c) == \"x\"", new Expr.Lit(Expr.LitKind.LIST, List.of())));
        assertEquals("colref($c) == \"x\"",
                inlined("colref($c) == \"x\"", CheckExpressionParser.parse("[AETERM, AEDECOD]")));
    }


    /**
     * A name-slot binding read only inside a keyword argument's call moves too: the outer call is
     * rebuilt although its positional arguments are unchanged (CJ-2 W6).
     */
    @Test
    void aNameSlotBindingUnderAKeywordArgumentMoves()
    {
        assertEquals("is_unique(AETERM, by=colref([\"AETERM\", \"AEDECOD\"]))",
                inlined("is_unique(AETERM, by=colref($c))",
                        CheckExpressionParser.parse("[\"AETERM\", \"AEDECOD\"]")));
    }
}
