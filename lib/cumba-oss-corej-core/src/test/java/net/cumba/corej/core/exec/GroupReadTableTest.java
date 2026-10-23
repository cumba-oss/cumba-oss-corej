package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * {@link GroupReadTable#withValues}' value columns (runbook W1b UC1): a per-row VALUE key member
 * read as a column of the reader's table. The loader refuses a list-valued member wherever it can
 * see one; a member whose payload turns out to be a list at run time is the rule's ERROR, naming
 * the 1-based row.
 */
class GroupReadTableTest
{

    /**
     * CJ-2 W4 (MSG): the run-time list refusal names the row as an author counts it — row 2 for
     * index 1 — so the message points at the record that carries the list.
     */
    @Test
    void aValueMemberAnsweringAListIsRefusedNamingTheOneBasedRow()
    {
        IDataTable t = RealTables.of("AE").str("AETERM", "a", "b", "c").build();
        ComputedVector perRow = new ComputedVector(3, DataValueType.STRING,
                row -> row == 1 ? List.of("x", "y") : "v" + row);
        String name = GroupReadTable.valueColumnName(t, 0);
        IDataTable grown = GroupReadTable.withValues(t, List.of(name), List.of(perRow),
                List.of(false));
        int col = grown.getMetaData().getColumnIndex(name);
        assertEquals("v0", grown.getColumn(col).getDataValue(0).getValueAsString(),
                "a scalar payload reads as its cell");
        GroupSplice.GroupSpliceException error = assertThrows(
                GroupSplice.GroupSpliceException.class, () -> grown.getColumn(col).getDataValue(1));
        assertEquals("a value key member answered a list at row 2 — a list is not a key component;"
                + " key on one value per row", error.getMessage());
    }
}
