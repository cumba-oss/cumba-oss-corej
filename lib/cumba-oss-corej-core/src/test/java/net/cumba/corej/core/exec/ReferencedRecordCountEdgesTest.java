package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * {@link ReferencedRecordCount#readFilter}: the {@code filter=} reader walks the WHOLE filter —
 * every shape that can hold a {@code $}-binding is reached (a call's positional and keyword
 * arguments, an {@code or}, a {@code not}, a list literal's items) — and a filter given by keyword
 * after every earlier parameter given positionally is the keyword spelling, accepted.
 */
class ReferencedRecordCountEdgesTest
{

    private static final String HEAD = "referenced_record_count(SRCDOM, SRCSEQ,"
            + " key_variable=[\"ASEQ\"], keys=[USUBJID], ";

    private static Expr.Call call(String aSource)
    {
        return (Expr.Call) CheckExpressionParser.parse(aSource);
    }


    /** A binding anywhere in the filter is refused naming the binding. */
    @Test
    void aBindingAnywhereInTheFilterIsRefused()
    {
        for (String filter : List.of("filter=(empty($d)))",
                "filter=(index_of(SPDEVID, values=$d) > 0))",
                "filter=(empty(SPDEVID) or SPDEVID == $d))", "filter=(not (SPDEVID == $d)))",
                "filter=(SPDEVID in [\"A\", $d]))"))
        {
            String message = assertThrows(ExpressionException.class,
                    () -> ReferencedRecordCount.readFilter(call(HEAD + filter)), filter)
                            .getMessage();
            assertTrue(message.contains("admits no binding ($d)"), filter + " -> " + message);
        }
        assertNotNull(
                ReferencedRecordCount
                        .readFilter(call(HEAD + "filter=(SPDEVID in [\"A\", \"B\"]))")),
                "control: a list of literals passes");
    }


    /**
     * Every parameter before {@code filter} given positionally, the filter by keyword: the keyword
     * spelling, read as the filter.
     */
    @Test
    void aKeywordFilterAfterEveryPositionalParameterIsAccepted()
    {
        Expr filter = ReferencedRecordCount.readFilter(call("referenced_record_count(SRCDOM,"
                + " SRCSEQ, [\"ASEQ\"], [USUBJID], filter=(empty(SPDEVID)))"));
        assertNotNull(filter);
        assertEquals("empty(SPDEVID)", net.cumba.corej.core.expr.ExpressionPrinter.print(filter));
    }
}
