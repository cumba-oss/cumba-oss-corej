package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * {@link ListArgument#holdsList} over every vector shape (Pack CJ-2 W5, the NC BOOLRET row of the
 * list-vector arm): the two list vectors always carry a list, a constant when its value is a
 * collection, a per-row vector when some row resolves to one, and a column vector or an absent
 * optional never.
 */
class ListArgumentTest
{

    @Test
    void theListVectorsAlwaysCarryAList()
    {
        assertTrue(ListArgument.holdsList(new ListVector(2, List.of(ConstVector.of("a"))), 2));
        assertTrue(ListArgument.holdsList(BoolListVector.broadcast(2, 1, new BitSet()), 2));
    }


    @Test
    void aConstantOrAPerRowVectorCarriesAListOnlyWhereAValueIsOne()
    {
        assertTrue(ListArgument.holdsList(ConstVector.of(List.of("a", "b")), 1));
        assertFalse(ListArgument.holdsList(ConstVector.of("a"), 1));
        assertTrue(ListArgument.holdsList(
                new ComputedVector(2, DataValueType.STRING, row -> row == 1 ? List.of("a") : "b"),
                2));
        assertFalse(ListArgument
                .holdsList(new ComputedVector(2, DataValueType.STRING, row -> "b" + row), 2));
    }


    @Test
    void aColumnOrAnAbsentOptionalNeverCarriesAList()
    {
        IDataTable table = MockTable.of().col("X", "a", "b").build();
        assertFalse(ListArgument
                .holdsList(new ColumnVector("X", table.getColumn(0), DataValueType.STRING), 2));
        assertFalse(ListArgument.holdsList(null, 2));
    }
}
