package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.BitSet;
import java.util.List;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.GroupKeyPolicy;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W7 (BOUND / IDX): {@link GroupSemantics}' column lookups and enumeration bounds — a column
 * at the table's first position is found like any other, and an enumerated family reads up to its
 * 99th member.
 */
class GroupSemanticsBoundaryTest
{

    private static BitSet rows(int... set)
    {
        BitSet out = new BitSet();
        for (int r : set)
        {
            out.set(r);
        }
        return out;
    }


    /**
     * A blank {@code within} key at the table's first position still drops its rows under a
     * discarding policy — they chain to no group, so their order is no violation; kept, they are
     * one group whose order is.
     */
    @Test
    void aBlankWithinKeyAtTheFirstPositionDropsItsRowsUnderADiscardingPolicy()
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", null, null).str("AESEQ", "2", "1")
                .str("AESTDTC", "2020-01-01", "2020-01-02").build();
        List<SortKeys.ResolvedKey> byDate = List
                .of(new SortKeys.ResolvedKey("AESTDTC", false, null));
        assertEquals(new BitSet(), GroupSemantics.targetIsNotSortedByViolations(ae, 2, "AESEQ",
                byDate, List.of("USUBJID"), GroupKeyPolicy.DROP_MISSING_KEYS));
        assertEquals(rows(0, 1),
                GroupSemantics.targetIsNotSortedByViolations(ae, 2, "AESEQ", byDate,
                        List.of("USUBJID"), GroupKeyPolicy.KEEP_MISSING_KEYS),
                "the control: kept, a violation");
    }


    /**
     * {@code is_not_unique_set} over member sets: a member column and a group column at the table's
     * first position are read like any other — two groups with different member sets are no
     * violation, two with the same set are.
     */
    @Test
    void aMemberOrGroupColumnAtTheFirstPositionIsRead()
    {
        IDataTable memberFirst = RealTables.of("AE").str("AETERM", "a", "b")
                .str("USUBJID", "S1", "S2").build();
        assertEquals(new BitSet(), GroupSemantics.notUniqueMemberSetViolations(memberFirst, 2,
                List.of("AETERM"), List.of("USUBJID"), GroupKeyPolicy.KEEP_MISSING_KEYS));
        IDataTable groupFirst = RealTables.of("AE").str("USUBJID", "S1", "S2")
                .str("AETERM", "a", "a").build();
        assertEquals(rows(0, 1), GroupSemantics.notUniqueMemberSetViolations(groupFirst, 2,
                List.of("AETERM"), List.of("USUBJID"), GroupKeyPolicy.KEEP_MISSING_KEYS));
    }


    /**
     * {@code inconsistent_enumerated_columns}: a numbered variant at the table's first position is
     * part of the family — a populated {@code X2} after a missing {@code X1} is a gap.
     */
    @Test
    void aVariantAtTheFirstPositionIsPartOfTheFamily()
    {
        IDataTable t = RealTables.of("T").str("X1", (String) null).str("X", "a").str("X2", "c")
                .build();
        assertEquals(rows(0), GroupSemantics.inconsistentEnumeratedColumnsViolations(t, "X", 1));
    }


    /**
     * {@code inconsistent_enumerated_columns} reads the family up to its 99th member: a populated
     * {@code X99} after a missing {@code X98} is a gap.
     */
    @Test
    void theNinetyNinthVariantIsPartOfTheFamily()
    {
        RealTables b = RealTables.of("T").str("X", "a");
        for (int num = 1; num <= 99; num++)
        {
            b.str("X" + num, num == 98 ? null : "v");
        }
        assertEquals(rows(0),
                GroupSemantics.inconsistentEnumeratedColumnsViolations(b.build(), "X", 1));
    }


    /**
     * The {@code regex=} gate samples a column's first present value; a column with none leaves the
     * column verbatim (no pattern), its rows read and nothing past them.
     */
    @Test
    void aColumnWithNoPresentValueHasNoPattern()
    {
        IDataTable t = RealTables.of("AE").str("AESTDTC", null, null).build();
        assertNull(GroupSemantics.regexColumnPatterns(t, new int[]
        {
                0
        }, 2, "\\d{4}")[0]);
    }
}
