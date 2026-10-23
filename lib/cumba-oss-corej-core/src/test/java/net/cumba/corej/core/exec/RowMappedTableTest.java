package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import net.cumba.datatable.impl.databuffer.DataBufferFactory;
import net.cumba.datatable.impl.databuffer.IDataBufferNumeric;
import net.cumba.datatable.impl.support.OverlayDataTable;
import org.junit.jupiter.api.Test;

/**
 * {@link RowMappedTable} — a row-mapped view serves its base table's cells, so its content
 * generation must follow the base's ({@code IDataTable#contentGeneration}: a table serving another
 * table's cells folds the source's generation in, or its cached column content outlives an edit
 * made below it).
 */
class RowMappedTableTest
{

    /** CJ-2 W5 (RETVAL): an edit of the base table moves the view's content generation with it. */
    @Test
    void theContentGenerationFollowsTheBaseTable()
    {
        // an editable (overlay) base: every setValue bumps its own generation
        OverlayDataTable base = (OverlayDataTable) RealTables.of("AE").str("AETERM", "A", "B")
                .buildRaw();
        IDataBufferNumeric rowMap = DataBufferFactory.get().createForRange(0, 1);
        rowMap.addValue(1);
        rowMap.addValue(0);
        rowMap.addValue(1);
        RowMappedTable view = new RowMappedTable(base, rowMap);

        long before = view.contentGeneration();
        assertEquals(base.contentGeneration(), before, "the view owns no edits of its own");

        base.setValue(0, 0, "C");

        assertNotEquals(before, view.contentGeneration(), "the base's edit is visible");
        assertEquals(base.contentGeneration(), view.contentGeneration());
        assertEquals("C", view.getValue(1, 0), "and so is the edited cell, through the row map");
    }
}
