package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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


    /** A table whose row 1 of its first column is the not-supplied marker of a merged view. */
    private static IDataTable withAnUnsuppliedCell()
    {
        return new net.cumba.datatable.impl.support.OverlayDataTable(
                RealTables.of("AE").str("AETERM", "a", "b").str("AESEQ", "1", "2").build())
        {

            @Override
            public boolean isSupplied(long aRow, int aColumn)
            {
                return !(aRow == 1 && aColumn == 0);
            }
        };
    }


    private static IDataTable grownByOneValue(IDataTable base)
    {
        String name = GroupReadTable.valueColumnName(base, 0);
        return GroupReadTable.withValues(base, List.of(name),
                List.of(new ComputedVector(Math.toIntExact(base.getRowCount()),
                        DataValueType.STRING, row -> "v" + row)),
                List.of(false));
    }


    /**
     * CJ-2 W5 (BOOLRET / RETVAL): the grown table answers the base's own cell facts for a base
     * column — supplied or not, and the base's real row — and a value column is always supplied.
     */
    @Test
    void aBaseColumnKeepsTheBasesSuppliedMarkerAndRealRow()
    {
        IDataTable grown = grownByOneValue(withAnUnsuppliedCell());
        int value = grown.getMetaData().getColumnCount() - 1;
        assertFalse(grown.isSupplied(1, 0), "the base's marker");
        assertTrue(grown.isSupplied(0, 0));
        assertTrue(grown.isSupplied(1, value), "a value column has a value on every row");
        assertEquals(1L, grown.getRealRowIndex(1));
    }


    /**
     * CJ-2 W5 (RETVAL): the grown table's content generation follows its base, so a column content
     * cached above an edit below goes stale.
     */
    @Test
    void anEditBelowMovesTheGrownTablesContentGeneration()
    {
        net.cumba.datatable.impl.support.OverlayDataTable base = new net.cumba.datatable.impl.support.OverlayDataTable(
                RealTables.of("AE").str("AETERM", "a", "b").build());
        IDataTable grown = grownByOneValue(base);
        long before = grown.contentGeneration();
        base.setValue(0, 0, "changed");
        assertNotEquals(before, grown.contentGeneration());
    }


    private static EvaluationContext suppContext()
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1").str("AESEQ", "1").build();
        IDataTable suppae = RealTables.of("SUPPAE").str("RDOMAIN", "AE").str("USUBJID", "S1")
                .str("IDVAR", "AESEQ").str("IDVARVAL", "1").str("QNAM", "AETRTEM").str("QVAL", "Y")
                .build();
        return ExecCalls.viewContext(new net.cumba.corej.core.model.Rule(), ae,
                name -> "SUPPAE".equalsIgnoreCase(name) ? suppae
                        : "AE".equalsIgnoreCase(name) ? ae : null,
                "AE").build();
    }


    /**
     * CJ-2 W5 (BOOLRET / RETVAL): a SUPP-delivered qualifier is a merged column — a name list
     * reading it does not read only the table's own columns, and the reader's table carries it
     * under the view's declared type with the record's qualifier value.
     */
    @Test
    void aSuppQualifierIsAMergedColumnOfItsDeclaredType()
    {
        EvaluationContext ctx = suppContext();
        assertTrue(ctx.getTable().getMetaData().getColumnIndex("AETRTEM") < 0,
                "premise: the qualifier is no column of the evaluated table");
        assertFalse(GroupReadTable.readsOnlyItsOwnColumns(ctx, List.of("USUBJID", "AETRTEM")));
        assertTrue(GroupReadTable.readsOnlyItsOwnColumns(ctx, List.of("USUBJID", "AENOSUCH")),
                "an own column and a name resolving nowhere");
        IDataTable read = GroupReadTable.of(ctx, List.of("AETRTEM"));
        int col = read.getMetaData().getColumnIndex("AETRTEM");
        assertEquals(DataValueType.STRING, read.getMetaData().getColumn(col).getType());
        assertEquals("Y", read.getDataValue(0, col).getValueAsString());
    }


    /** CJ-2 W5 (RETVAL): no base name, no family — the evaluated table itself. */
    @Test
    void noEnumeratedBaseIsTheEvaluatedTable()
    {
        EvaluationContext ctx = suppContext();
        assertSame(ctx.getTable(), GroupReadTable.ofEnumerated(ctx, null));
    }
}
