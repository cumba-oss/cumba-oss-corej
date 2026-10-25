package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.DatasetExpressionCache;
import net.cumba.corej.core.expr.eval.Domain;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.merge.MergeRequest;
import net.cumba.datatable.merge.MergedTables;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.IDataValue;
import org.junit.jupiter.api.Test;

/**
 * {@link DatasetExpressionCache#cacheableAt}'s rule 5 on the dataset's SHARED merged view (Pack
 * CJ-2 W5, the BOOLRET survivors of {@code refResolvesLocally} / {@code mergedRefOnSharedView}): a
 * merged reference is cacheable only on the shared view, only for a part the view joins, and —
 * unless it is the join-match flag — only while that part has the column on some row. Off the
 * shared view a merged reference is never cacheable. Lives in {@code exec} for the view's
 * package-private constructor.
 */
class DatasetExpressionCacheSharedViewTest
{

    private static final IDataTable AE = MockTable.of().name("AE").col("VAR1", "a", "b").build();

    /** A DM part of the view whose column {@code GONE} is absent on every row. */
    private static final JoinLookup DM = new JoinLookup()
    {

        @Override
        public IDataValue lookupValue(IDataTable primaryTable, long row, String columnName,
                boolean numericExpected)
        {
            return TextJoinLookups.cell("");
        }


        @Override
        public String getDatasetName()
        {
            return "DM";
        }


        @Override
        public boolean lacksColumnOnEveryRow(String columnName)
        {
            return "GONE".equals(columnName);
        }
    };

    private static EvaluationContext onView(boolean shared)
    {
        MergedEvaluation.Built view = new MergedEvaluation.Built(
                MergedTables.build(MergeRequest.builder().primary(AE).resolver(_ -> null).build()),
                AE, new LinkedHashMap<>(Map.of("DM", DM)), List.of(), Set.of(), Map.of(), false,
                shared, false, false);
        return EvaluationContext.builder().table(AE).mergedView(view).domainPrefix("AE")
                .evaluationDomain(Domain.ROW).build();
    }


    private static boolean cacheable(String text, EvaluationContext ctx)
    {
        return DatasetExpressionCache.cacheableAt(CheckExpressionParser.parse(text), ctx);
    }


    @Test
    void aMergedReferenceIsCacheableOnTheSharedViewWhileItsPartHasTheColumn()
    {
        EvaluationContext shared = onView(true);
        assertTrue(cacheable("DM.AGE == \"x\"", shared));
        assertTrue(cacheable("not DM._matched_", shared), "the flag needs no column");
        assertFalse(cacheable("DM.GONE == \"x\"", shared), "the part lacks it on every row");
        assertFalse(cacheable("EX.AGE == \"x\"", shared), "the view joins no EX");
    }


    @Test
    void aMergedReferenceIsNeverCacheableOffTheSharedView()
    {
        EvaluationContext unjoined = EvaluationContext.builder().table(AE).domainPrefix("AE")
                .evaluationDomain(Domain.ROW).build();
        assertTrue(cacheable("VAR1 == \"x\"", unjoined), "the control: a local read is");
        assertFalse(cacheable("DM.AGE == \"x\"", unjoined));
        assertFalse(cacheable("DM.AGE == \"x\"", onView(false)),
                "a view that is not the shared one");
    }
}
