package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.cumba.corej.core.expr.eval.ColumnVector;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * {@link SizeEstimate}: a column vector is a view over a table the cache does not own — the entry
 * overhead only, never a per-row cost, however long the column.
 */
class SizeEstimateColumnVectorTest
{

    @Test
    void aColumnVectorIsTheOverheadOnly()
    {
        IDataTable t = RealTables.of("AE").str("AETERM", "a", "b", "c").build();
        ColumnVector column = new ColumnVector("AETERM", t.getColumn("AETERM"),
                DataValueType.STRING);
        assertEquals(SizeEstimate.ENTRY_OVERHEAD, SizeEstimate.of(column));
    }
}
