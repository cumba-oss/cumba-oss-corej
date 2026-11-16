package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * {@link ReferencedDatasetVariables}: every empty answer — a blank value, a dataset no member
 * carries, a run without a dataset resolver — is the one shared empty instance the class keeps, so
 * a run of such rows folds to one set.
 */
class ReferencedDatasetVariablesEdgesTest
{

    private static IDataTable co()
    {
        return RealTableFixture.of("CO").str("DOMAIN", "CO", "CO", "CO")
                .str("RDOMAIN", "DM", "", "ZZ").build();
    }


    private static List<Object> rows(EvaluationContext ctx)
    {
        Vector v = ExprCompiler.evaluateValueExpression(
                CheckExpressionParser.parse("referenced_dataset_variables(RDOMAIN)"), ctx);
        assertNotNull(v);
        List<Object> out = new ArrayList<>();
        for (int row = 0; row < ctx.rowCount(); row++)
        {
            out.add(v.value(row).present());
        }
        return out;
    }


    /** A dataset no member carries answers the very instance a blank value does. */
    @Test
    void anUnknownDatasetAnswersTheSharedEmptyList()
    {
        IDataTable dm = RealTableFixture.of("DM").str("DOMAIN", "DM").str("USUBJID", "A").build();
        List<Object> rows = rows(EvaluationContext.builder().table(co())
                .datasetResolver(new ReferencedRecordCountTest.Inventory(dm)).build());
        assertEquals(List.of("DOMAIN", "USUBJID"), rows.get(0));
        assertEquals(List.of(), rows.get(1));
        assertSame(rows.get(1), rows.get(2));
    }


    /**
     * A context built without a resolver (its default resolves nothing): every row answers the
     * shared empty list.
     */
    @Test
    void theDefaultResolverAnswersTheSharedEmptyListOnEveryRow()
    {
        List<Object> rows = rows(EvaluationContext.builder().table(co()).build());
        assertEquals(List.of(), rows.get(0));
        assertSame(rows.get(1), rows.get(0));
        assertSame(rows.get(1), rows.get(2));
    }
}
