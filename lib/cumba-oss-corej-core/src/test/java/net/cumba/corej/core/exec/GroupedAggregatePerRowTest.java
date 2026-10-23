package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.IDataValue;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W7 (BOUND): the per-row answers of a grouping formed over the evaluated dataset itself —
 * each row its block's value, a row in no block the no-group answer, and so is a row past the
 * table.
 */
class GroupedAggregatePerRowTest
{

    @Test
    void aRowInNoBlockAndARowPastTheTableReadTheNoGroupAnswer()
    {
        IDataTable t = RealTables.of("T").str("V", "block", "absent").build();
        IDataValue value = t.getDataValue(0, 0);
        IDataValue absent = t.getDataValue(1, 0);
        GroupedAggregate.RowAnswers answers = GroupedAggregate.Grouped.perRow(3, absent,
                List.of(new IndexHelper.GroupBlock("k", new int[]
                {
                        0, 2
                })), b -> value);
        assertSame(value, answers.at(0));
        assertSame(absent, answers.at(1), "a row in no block");
        assertSame(value, answers.at(2), "the last row");
        assertSame(absent, answers.at(3), "a row past the table");
    }
}
