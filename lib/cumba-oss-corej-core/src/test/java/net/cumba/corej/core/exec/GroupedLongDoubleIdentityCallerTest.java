package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * Review RB7b LOW 7 ({@code PLAN-corej-memory-footprint-followups} unit 7): a grouping key column
 * holding {@code Long 2} on some rows and {@code Double 2.0} on others — an untyped ({@code OTHER})
 * column whose object buffer hands back a {@code DataValueLong} and a {@code DataValueDouble} — is
 * ONE group at the callers: {@code record_count} counts four, {@code max} answers the group's
 * maximum, no ERROR, and a rule over it reports its one dataset finding. Before
 * {@code PLAN-corej-memory-footprint} phase 3 the datatable index split such a column into two
 * blocks with one identity key (archived §1.3 item 8); a split gives counts of two and maxima of
 * the halves.
 */
class GroupedLongDoubleIdentityCallerTest
{

    /** Rows: key 2L, 2.0, 3L, 2.0, 2L — V 10, 20, 30, 40, 50. */
    private static IDataTable xx()
    {
        return RealTables.of("XX")
                .typed("N", net.cumba.datatable.values.DataValueType.OTHER, 2L, 2.0, 3L, 2.0, 2L)
                .lng("V", 10L, 20L, 30L, 40L, 50L).build();
    }


    private static List<String> rows(String expression)
    {
        IDataTable t = xx();
        EvaluationContext ctx = EvaluationContext.builder().table(t).build();
        Vector v = java.util.Objects.requireNonNull(
                ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(expression), ctx));
        List<String> out = new ArrayList<>();
        for (int r = 0; r < t.getRowCount(); r++)
        {
            out.add(v.value(r).cell().getValueAsString());
        }
        return out;
    }


    @Test
    void recordCountCountsTheLongAndTheDoubleTwoAsOneGroup()
    {
        assertEquals(List.of("4", "4", "1", "4", "4"), rows("record_count(group=[N])"));
    }


    @Test
    void maxReadsTheWholeGroup()
    {
        assertEquals(List.of("50", "50", "30", "50", "50"), rows("max(V, group=[N])"));
    }


    @Test
    void aRuleOverTheKeyReportsItsOneFinding() throws java.io.IOException
    {
        Rule rule = RulePackageLoader.loadFromString("""
                {"rules":{"T":{"Core":{"Id":"T-LD7"},"Sensitivity":"Dataset",
                  "Scope":{"Domains":{"Include":["XX"]}},
                  "Check":{"expression":"record_count(group=[N]) > 3"},
                  "Outcome":{"Message":"m","Output_Variables":["V"]}}}}
                """).getRules().get("T");
        assertNull(rule.getLoadError(), rule.getLoadError());
        RuleExecutionResult res = RuleRunnerCalls.execute(rule, xx());
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), res.getStatusMessage());
        assertEquals(1, res.getViolations().size(), () -> "violations " + res.getViolations());
    }
}
