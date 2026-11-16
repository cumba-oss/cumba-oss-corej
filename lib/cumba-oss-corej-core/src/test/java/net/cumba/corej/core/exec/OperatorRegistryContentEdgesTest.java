package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import net.cumba.datatable.ColumnContent;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@link OperatorRegistry#variableIsEmpty} over a table that cannot answer a column's content
 * status: it fails loudly, naming the column index and the table (PACK 4 review L4) — a
 * {@code null} answer never reads as an all-empty column.
 */
class OperatorRegistryContentEdgesTest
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

    @Test
    void aTableAnsweringNoContentStatusFailsNamingTheColumnAndTheTable()
    {
        IDataTable table = new Mute(
                MockTable.of().name("AE").col("STUDYID", "S1").col("AETERM", "x").build());
        EvaluationContext ctx = EvaluationContext.builder().table(table).build();
        NullPointerException refused = assertThrows(NullPointerException.class,
                () -> OperatorRegistry.variableIsEmpty(ctx, "AETERM"));
        assertEquals("getColumnContent(1) answered null on AE — a table must answer the content"
                + " status", refused.getMessage());
    }
}
