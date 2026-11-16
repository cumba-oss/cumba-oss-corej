package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import net.cumba.corej.core.exec.group.GroupingCounters;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * {@link GroupSemantics#relationshipNotUniqueViolations} edges: an absent value column takes no
 * part (the present ones still decide), a row whose name is blank is no partner of the values it
 * carries, and the grouping instrument records the one index build over the name and value columns
 * together.
 */
class GroupSemanticsRelationshipEdgesTest
{

    private static BitSet flags(IDataTable aTable, List<String> aValues)
    {
        return GroupSemantics.relationshipNotUniqueViolations(aTable,
                Math.toIntExact(aTable.getRowCount()), "NAME", aValues);
    }


    /** An absent value column is dropped: the present value column alone decides. */
    @Test
    void anAbsentValueColumnTakesNoPart()
    {
        IDataTable t = RealTables.of("XX").str("NAME", "N1", "N2").str("VAL", "V1", "V1").build();
        BitSet expected = new BitSet();
        expected.set(0, 2);
        assertEquals(expected, flags(t, List.of("NOSUCH", "VAL")),
                "V1 under two names: both rows, the absent column ignored");
        assertEquals(new BitSet(), flags(t, List.of("NOSUCH")), "no present value column");
    }


    /**
     * A row whose name is blank takes no part on either side: it is no second name of the value it
     * carries.
     */
    @Test
    void aBlankNameIsNoPartnerOfItsValue()
    {
        IDataTable t = RealTables.of("XX").str("NAME", "N1", "").str("VAL", "V1", "V1").build();
        assertEquals(new BitSet(), flags(t, List.of("VAL")));
    }


    /**
     * With the grouping instrument bound, the call records exactly one index build keyed on the
     * name and EVERY value column — two calls over different value columns are two distinct keys.
     */
    @Test
    void theInstrumentRecordsOneBuildPerCallOverAllKeyColumns()
    {
        IDataTable t = RealTables.of("XX").str("NAME", "N1", "N2").str("VAL", "V1", "V2")
                .str("VAL2", "W1", "W2").build();
        GroupingCounters counters = new GroupingCounters();
        try (var _ = GroupingCounters.bind(counters))
        {
            flags(t, List.of("VAL"));
            flags(t, List.of("VAL2"));
        }
        assertEquals(2, counters.builds(), counters.summary());
        assertTrue(
                counters.summary().contains("2 index build(s) over 2 distinct key(s), 0 repeated"),
                counters.summary());
    }
}
