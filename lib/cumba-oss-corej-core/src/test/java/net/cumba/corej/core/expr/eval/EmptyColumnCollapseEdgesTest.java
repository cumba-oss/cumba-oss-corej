package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.datatable.ColumnContent;
import net.cumba.datatable.ColumnContent.Fill;
import net.cumba.datatable.ColumnContent.Uniformity;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@link EmptyColumnCollapse}'s edges: a leaf negated TWICE is polarity-live, the
 * {@code is_missing} constant over an all-{@code ""} column is FALSE (D50), and a table that cannot
 * answer a column's content status fails naming the column and the table (PACK 4 review L4).
 */
class EmptyColumnCollapseEdgesTest
{

    /** A table delegating to {@code base} whose content status answers {@code null}. */
    private static final class Mute implements IDataTable
    {

        private final IDataTable base;

        Mute(IDataTable aBase)
        {
            base = aBase;
        }


        @Override
        public DataTableMeta getMetaData()
        {
            return base.getMetaData();
        }


        @Override
        public long getRowCount()
        {
            return base.getRowCount();
        }


        @Override
        public @Nullable Object getValue(long aRow, int aColumn)
        {
            return base.getValue(aRow, aColumn);
        }


        @Override
        @SuppressWarnings("NullAway")
        public ColumnContent getColumnContent(int aColumn)
        {
            return null;
        }
    }

    /**
     * A {@code Not} flips the polarity of everything below it, so {@code empty(X)} under two
     * {@code Not}s (the second one over an {@code And}) is TRUE over a blank X — a live leaf; X
     * absent decides it, and it is the folded column. Under one {@code Not} it decides nothing.
     */
    @Test
    void aLeafUnderTwoNotsIsPolarityLive()
    {
        IDataTable t = MockTable.of().name("AE").col("AETERM", "x", "y").build();
        EvaluationContext ctx = EvaluationContext.builder().table(t).build();
        assertEquals(Set.of("AEBDSYCD"), EmptyColumnCollapse.foldableColumns(
                CheckExpressionParser.parse("not (not empty(AEBDSYCD) and AETERM == \"x\")"), ctx,
                Set.of()));
        assertEquals(Set.of(),
                EmptyColumnCollapse.foldableColumns(
                        CheckExpressionParser.parse("not (empty(AEBDSYCD) and AETERM == \"x\")"),
                        ctx, Set.of()));
    }


    /**
     * D50: {@code is_missing} is strictly a MissingValue test — over an all-{@code ""} column its
     * constant is FALSE; over an all-missing one TRUE; {@code empty} is TRUE over either. So a
     * present all-{@code ""} column decides an {@code empty} leaf but not an {@code is_missing}
     * one.
     */
    @Test
    void isMissingOverAnAllBlankStringColumnIsFalse()
    {
        ColumnContent blank = new ColumnContent(Fill.EMPTY, Uniformity.SINGLE_VALUE);
        ColumnContent missing = new ColumnContent(Fill.MISSING, Uniformity.SINGLE_VALUE);
        assertFalse(EmptyColumnCollapse.leafConstant("is_missing", blank));
        assertTrue(EmptyColumnCollapse.leafConstant("is_missing", missing));
        assertTrue(EmptyColumnCollapse.leafConstant("empty", blank));
        IDataTable t = MockTable.of().name("AE").col("AEBLANK", "", "").build();
        EvaluationContext ctx = EvaluationContext.builder().table(t).build();
        assertEquals(Set.of(), EmptyColumnCollapse.foldableColumns(
                CheckExpressionParser.parse("is_missing(AEBLANK)"), ctx, Set.of()));
        assertEquals(Set.of("AEBLANK"), EmptyColumnCollapse
                .foldableColumns(CheckExpressionParser.parse("empty(AEBLANK)"), ctx, Set.of()));
    }


    /**
     * A table that answers no content status for a present column fails loudly, naming the column
     * index and the table — a {@code null} never reads as "absent".
     */
    @Test
    void aTableAnsweringNoContentStatusFailsNamingTheColumnAndTheTable()
    {
        IDataTable t = new Mute(
                MockTable.of().name("AE").col("STUDYID", "S1").col("AETERM", "x").build());
        EvaluationContext ctx = EvaluationContext.builder().table(t).build();
        NullPointerException refused = assertThrows(NullPointerException.class,
                () -> EmptyColumnCollapse.foldableColumns(
                        CheckExpressionParser.parse("empty(AETERM)"), ctx, Set.of()));
        assertEquals("getColumnContent(1) answered null on AE — a table must answer the content"
                + " status", refused.getMessage());
    }
}
