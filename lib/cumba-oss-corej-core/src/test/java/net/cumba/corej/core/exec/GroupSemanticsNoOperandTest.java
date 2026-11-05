package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.BitSet;
import java.util.List;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.GroupKeyPolicy;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W5 (RETVAL): the grouped verdicts with no operand to judge — an unresolved name, no sort
 * key, an empty table, an unresolvable list — flag no row, and answer an empty set (never
 * {@code null}); and {@code is_not_sorted_by}'s target comparison falls back to text order when a
 * target value is no number.
 */
class GroupSemanticsNoOperandTest
{

    private static final BitSet NONE = new BitSet();

    private static IDataTable ae()
    {
        return RealTables.of("AE").str("USUBJID", "01", "01").str("AESEQ", "1", "1")
                .str("AETERM", "a", "b").build();
    }


    @Test
    void noOperandFlagsNoRow()
    {
        IDataTable ae = ae();
        assertEquals(NONE,
                GroupSemantics.targetIsNotSortedByViolations(ae, 2, null,
                        List.of(new SortKeys.ResolvedKey("AESEQ", false)), List.of(),
                        GroupKeyPolicy.FOLD_BLANK_KEYS),
                "no target");
        assertEquals(NONE, GroupSemantics.targetIsNotSortedByViolations(ae, 2, "AESEQ", List.of(),
                List.of(), GroupKeyPolicy.FOLD_BLANK_KEYS), "no sort key");
        assertEquals(NONE,
                GroupSemantics.relationshipNotUniqueViolations(ae, 2, null, List.of("AETERM")));
        assertEquals(NONE,
                GroupSemantics.relationshipNotUniqueViolations(ae, 0, "AESEQ", List.of("AETERM")),
                "no row");
        assertEquals(NONE, GroupSemantics.notUniqueMemberSetViolations(ae, 0,
                List.of("USUBJID", "AESEQ"), List.of(), GroupKeyPolicy.KEEP_MISSING_KEYS));
        assertEquals(NONE, GroupSemantics.inconsistentAcrossDatasetViolations(ae, null,
                List.of("USUBJID"), 2, false, GroupKeyPolicy.KEEP_MISSING_KEYS));
        assertEquals(NONE, GroupSemantics.inconsistentEnumeratedColumnsViolations(ae, null, 2));
        assertEquals(NONE, GroupSemantics.hasSameValuesViolations(ae, null, 2));
        assertEquals(NONE, GroupSemantics.isNotOrderedSubsetVerdict(null, List.of("A"), 2));
        assertEquals(NONE, GroupSemantics.isNotOrderedSubsetVerdict(List.of("A"), null, 2));
    }


    /**
     * The target compares numerically when both values are numbers ({@code "10"} after
     * {@code "9"}), as text otherwise ({@code "b"} after {@code "a"}): a text target that falls
     * along the key order flags the group.
     */
    @Test
    void aTextTargetComparesAsText()
    {
        IDataTable descending = RealTables.of("AE").str("AESTDTC", "2020-01-01", "2020-01-02")
                .str("AESPID", "b", "a").build();
        IDataTable ascending = RealTables.of("AE").str("AESTDTC", "2020-01-01", "2020-01-02")
                .str("AESPID", "a", "b").build();
        IDataTable numeric = RealTables.of("AE").str("AESTDTC", "2020-01-01", "2020-01-02")
                .str("AESPID", "9", "10").build();
        BitSet both = new BitSet();
        both.set(0, 2);
        assertEquals(both, GroupSemanticsCalls.targetIsNotSortedByViolations(descending, 2,
                "AESPID", List.of("AESTDTC"), null));
        assertEquals(NONE, GroupSemanticsCalls.targetIsNotSortedByViolations(ascending, 2, "AESPID",
                List.of("AESTDTC"), null));
        assertEquals(NONE, GroupSemanticsCalls.targetIsNotSortedByViolations(numeric, 2, "AESPID",
                List.of("AESTDTC"), null), "9 before 10 as numbers");
    }
}
