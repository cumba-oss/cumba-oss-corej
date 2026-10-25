package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 C29, BF-Q8 (a) (owner 2026-10-24): the evaluator refuses a {@code $} reference as a list
 * literal's member outside a splice slot — it read a binding NAME as the text {@code "$x"} member.
 * Stage A refuses the shape first (HETEROGENEOUS_LIST); this drives the stage-A-bypassing seam, the
 * native evaluator on its own.
 */
class DollarListMemberRefusalTest
{

    @Test
    void aDollarBindingIsNeverAListMember()
    {
        IDataTable ae = RealTables.of("AE").str("AETERM", "A", "$x").build();
        EvaluationContext ctx = EvaluationContext.builder().table(ae).domainName("AE")
                .variables(Map.of("$x", "B")).build();
        RuntimeException refused = assertThrows(RuntimeException.class, () -> NativeExprEvaluator
                .evaluate(CheckExpressionParser.parse("AETERM in [\"A\", $x]"), ctx));
        assertTrue(String.valueOf(refused.getMessage()).contains("is never a list member"),
                String.valueOf(refused.getMessage()));
    }
}
