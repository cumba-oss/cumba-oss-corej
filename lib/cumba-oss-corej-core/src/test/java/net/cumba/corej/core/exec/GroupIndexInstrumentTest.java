package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.regex.Pattern;
import net.cumba.corej.core.exec.group.GroupingCounters;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.GroupKeyPolicy;
import org.junit.jupiter.api.Test;

/**
 * The grouping instrument ({@code PLAN-corej-memory-footprint-followups} unit 5a): a bound
 * {@link GroupingCounters} counts every index build, a repeat of an identical build (same table,
 * key columns, {@code regex=} folds and policy), and the key columns' readers — a slow table's
 * cells as slow cells. Unbound, nothing is recorded.
 */
class GroupIndexInstrumentTest
{

    private static final int ROWS = 5;

    private static IDataTable fast()
    {
        return RealTables.of("FA").str("S", "a", "b", "a", "", "c")
                .str("T", "x", "x", "y", "y", "x").build();
    }


    private static IDataTable slow()
    {
        return MockTable.of().name("SL").col("S", "a", "b", "a", "", "c").build();
    }


    @Test
    void theSameGroupingBuiltTwiceCountsOneRepeat()
    {
        GroupingCounters counters = new GroupingCounters();
        IDataTable t = fast();
        try (var _ = GroupingCounters.bind(counters))
        {
            IndexHelper.index(t, new int[]
            {
                    0
            }, null, GroupKeyPolicy.KEEP_MISSING_KEYS, "test");
            IndexHelper.index(t, new int[]
            {
                    0
            }, null, GroupKeyPolicy.KEEP_MISSING_KEYS, "test");
            // a different policy, column list, fold or table is a different grouping
            IndexHelper.index(t, new int[]
            {
                    0
            }, null, GroupKeyPolicy.DROP_MISSING_KEYS, "test");
            IndexHelper.index(t, new int[]
            {
                    0, 1
            }, null, GroupKeyPolicy.KEEP_MISSING_KEYS, "test");
            IndexHelper.index(t, new int[]
            {
                    0
            }, new Pattern[]
            {
                    Pattern.compile("[ab]")
            }, GroupKeyPolicy.KEEP_MISSING_KEYS, "test");
            IndexHelper.index(fast(), new int[]
            {
                    0
            }, null, GroupKeyPolicy.KEEP_MISSING_KEYS, "test");
        }
        assertEquals(6, counters.builds());
        assertEquals(1, counters.repeats(), counters.summary());
        assertEquals(0, counters.slowCells(), "a ColumnCachedDataTable reads directly");
        assertTrue(
                counters.summary().contains("6 index build(s) over 5 distinct key(s), 1 repeated"),
                counters.summary());
        assertTrue(counters.summary().contains("regex-folded 1"), counters.summary());
    }


    @Test
    void aSlowTableMovesTheSlowCellCounter()
    {
        GroupingCounters counters = new GroupingCounters();
        try (var _ = GroupingCounters.bind(counters))
        {
            IndexHelper.index(slow(), new int[]
            {
                    0
            }, null, GroupKeyPolicy.KEEP_MISSING_KEYS, "test");
        }
        assertEquals(ROWS, counters.slowCells(), counters.summary());
        assertTrue(counters.summary().contains("slow 1 (" + ROWS + " slow cells)"),
                counters.summary());
    }


    @Test
    void unboundNothingIsRecordedAndTheBindingIsRestored()
    {
        GroupingCounters outer = new GroupingCounters();
        GroupingCounters inner = new GroupingCounters();
        assertEquals(0, GroupingCounters.start(), "off: no clock read");
        IndexHelper.index(fast(), new int[]
        {
                0
        }, null, GroupKeyPolicy.KEEP_MISSING_KEYS, "test");
        try (var _ = GroupingCounters.bind(outer))
        {
            try (var _ = GroupingCounters.bind(inner))
            {
                IndexHelper.index(fast(), new int[]
                {
                        0
                }, null, GroupKeyPolicy.KEEP_MISSING_KEYS, "test");
            }
            IndexHelper.index(fast(), new int[]
            {
                    0
            }, null, GroupKeyPolicy.KEEP_MISSING_KEYS, "test");
            try (var _ = GroupingCounters.bind(null))
            {
                IndexHelper.index(fast(), new int[]
                {
                        0
                }, null, GroupKeyPolicy.KEEP_MISSING_KEYS, "test");
            }
        }
        assertEquals(1, inner.builds(), "the inner binding saw its one build");
        assertEquals(2, outer.builds(), "the outer binding came back after the inner closed");
        assertEquals(0, GroupingCounters.start(), "every binding closed");
    }
}
