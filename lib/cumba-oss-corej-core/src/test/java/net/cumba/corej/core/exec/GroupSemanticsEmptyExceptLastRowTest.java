package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.BitSet;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * The public text-ordered overload of {@link GroupSemantics#flagEmptyExceptLastRow}: it orders the
 * group by the order column and flags every row but the last whose checked cell is blank.
 */
class GroupSemanticsEmptyExceptLastRowTest
{

    /**
     * Rows 0..3 ordered by ORD (B, A, D, C): the order is 1, 0, 3, 2. Rows 0 and 3 are blank and
     * not last, so they are flagged; row 2 is last in order and blank, so it is not; row 1 holds a
     * value.
     */
    @Test
    void everyBlankRowButTheLastInOrderIsFlagged()
    {
        IDataTable t = MockTable.of().name("XX").col("NAME", "", "x", "", "")
                .col("ORD", "B", "A", "D", "C").build();
        int[] rows =
        {
                0, 1, 2, 3
        };
        BitSet result = new BitSet();
        GroupSemantics.flagEmptyExceptLastRow(t.getColumn(0), t.getColumn(1), rows, result);
        BitSet expected = new BitSet();
        expected.set(0);
        expected.set(3);
        assertEquals(expected, result);
    }
}
