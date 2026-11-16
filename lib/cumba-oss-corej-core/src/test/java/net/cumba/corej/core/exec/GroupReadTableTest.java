package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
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
     * {@link GroupReadTable#valueColumnName}, bounded: its padding loop runs while the name is
     * taken, so a name it could never free would hang the test instead of failing it.
     */
    private static String boundedName(IDataTable table, int index)
    {
        return assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> GroupReadTable.valueColumnName(table, index));
    }


    /** A table carrying no value column name takes the reserved name unpadded. */
    @Test
    void aFreeReservedNameIsTakenUnpadded()
    {
        assertEquals("#value0", boundedName(RealTables.of("AE").str("AETERM", "a").build(), 0));
        assertEquals("#value3", boundedName(RealTables.of("AE").str("AETERM", "a").build(), 3));
    }


    /**
     * A value column and a merged ({@code J.S}) column answer the evaluated table's row count, and
     * a value member's missing cell is handed through as that very cell (its identity kept).
     */
    @Test
    void theAppendedColumnsAnswerTheTablesRowsAndAMissingValueCellIsHandedThrough()
    {
        IDataTable t = RealTables.of("AE").str("AETERM", "a", "b", "c").build();
        IDataValue missing = net.cumba.datatable.values.DataValueSupport.getAsDataValue(null,
                DataValueType.STRING);
        ComputedVector perRow = new ComputedVector(3, DataValueType.STRING,
                row -> row == 1 ? missing : "v" + row);
        String name = boundedName(t, 0);
        IDataTable grown = GroupReadTable.withValues(t, List.of(name), List.of(perRow),
                List.of(false));
        int col = grown.getMetaData().getColumnIndex(name);
        assertEquals(3L, grown.getColumn(col).getRowCount());
        IDataValue cell = grown.getColumn(col).getDataValue(1);
        assertSame(missing, cell, "the missing cell itself, its identity kept");
        assertEquals("v2", grown.getColumn(col).getDataValue(2).getValueAsString());
    }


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
        String name = boundedName(t, 0);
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
        return new net.cumba.datatable.view.OverlayDataTable(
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
        String name = boundedName(base, 0);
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
        net.cumba.datatable.view.OverlayDataTable base = new net.cumba.datatable.view.OverlayDataTable(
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


    /** A joined dataset {@code name} carrying {@code columns} (each cell its column name). */
    private static JoinLookup joinCarrying(String name, String... columns)
    {
        List<String> carried = List.of(columns);
        return new JoinLookup()
        {

            @Override
            public IDataValue lookupValue(IDataTable primaryTable, long row, String columnName,
                    boolean numericExpected)
            {
                return TextJoinLookups.cell(carried.contains(columnName) ? columnName + row : null);
            }


            @Override
            public String getDatasetName()
            {
                return name;
            }


            @Override
            public boolean lacksColumnOnEveryRow(String columnName)
            {
                return !carried.contains(columnName);
            }
        };
    }


    private static EvaluationContext joined(IDataTable primary, JoinLookup dm)
    {
        return EvaluationContext.builder().table(primary)
                .mergedView(ExecCalls.joinsView(java.util.Map.of("DM", dm))).build();
    }


    private static List<String> columnNames(IDataTable t)
    {
        List<String> out = new java.util.ArrayList<>();
        for (int c = 0; c < t.getMetaData().getColumnCount(); c++)
        {
            out.add(t.getMetaData().getColumn(c).getName());
        }
        return out;
    }


    /**
     * CJ-2 W6 (NULL / LOGIC): every distinct merged name is added once, in order — two of them
     * both, a repeated one once; a name the table carries itself (its FIRST column included) is the
     * table's own, never re-read through the join; and a merged column spans the primary's rows.
     */
    @Test
    void everyMergedNameIsAddedOnceAndAnOwnColumnStaysOwn()
    {
        IDataTable ae = RealTables.of("AE").str("DM.ARM", "own0", "own1").str("USUBJID", "S1", "S2")
                .build();
        EvaluationContext ctx = joined(ae, joinCarrying("DM", "ARM", "AGE", "SEX"));
        IDataTable read = GroupReadTable.of(ctx, "DM.AGE", "DM.SEX", "DM.AGE", "DM.ARM");
        assertEquals(List.of("DM.ARM", "USUBJID", "DM.AGE", "DM.SEX"), columnNames(read));
        assertEquals("AGE1", read.getDataValue(1, 2).getValueAsString());
        assertEquals("SEX0", read.getDataValue(0, 3).getValueAsString());
        assertEquals(2L, read.getColumn(2).getRowCount());
        assertEquals("AGE0", read.getColumn(2).getValue(0));
        assertSame(ae, GroupReadTable.of(ctx, "DM.ARM"), "the table's own first column");
        assertTrue(GroupReadTable.readsOnlyItsOwnColumns(ctx, List.of("DM.ARM", "USUBJID")));
        assertFalse(GroupReadTable.readsOnlyItsOwnColumns(ctx, List.of("DM.ARM", "DM.AGE")));
    }


    /**
     * CJ-2 W6 (NULL / LOGIC): an enumerated family {@code DM.X, DM.X1, …} reads the base and every
     * consecutive member the table or the join carries — the table's own member (at its first
     * column) passes the walk on — and stops at the first gap.
     */
    @Test
    void anEnumeratedFamilyStopsAtItsFirstGap()
    {
        IDataTable ae = RealTables.of("AE").str("DM.X1", "own").str("USUBJID", "S1").build();
        EvaluationContext ctx = joined(ae, joinCarrying("DM", "X", "X2", "X4"));
        assertEquals(List.of("DM.X1", "USUBJID", "DM.X", "DM.X2"),
                columnNames(GroupReadTable.ofEnumerated(ctx, "DM.X")));
    }


    /**
     * CJ-2 W6 (LOGIC / NC-METHOD): a value column takes its vector's declared type — a {@code LONG}
     * stays {@code LONG}, an untyped ({@code MISSING}) vector is read as {@code STRING} — and spans
     * the base table's rows.
     */
    @Test
    void aValueColumnTakesItsVectorsType()
    {
        IDataTable t = RealTables.of("AE").str("AETERM", "a", "b").build();
        String first = boundedName(t, 0);
        String second = boundedName(t, 1);
        IDataTable grown = GroupReadTable.withValues(t, List.of(first, second),
                List.of(new ComputedVector(2, DataValueType.LONG, row -> (long) row),
                        new ComputedVector(2, DataValueType.MISSING, row -> "v" + row)),
                List.of(false, false));
        assertEquals(DataValueType.LONG,
                grown.getMetaData().getColumn(grown.getMetaData().getColumnIndex(first)).getType());
        assertEquals(DataValueType.STRING, grown.getMetaData()
                .getColumn(grown.getMetaData().getColumnIndex(second)).getType());
        net.cumba.datatable.IDataTableColumn value = grown
                .getColumn(grown.getMetaData().getColumnIndex(second));
        assertEquals(2L, value.getRowCount());
        assertEquals("v1", value.getValue(1));
    }


    /**
     * CJ-2 W6 (NULL): a SUPP qualifier keeps the type its view column declares — the source
     * {@code QVAL}'s, here a numeric one — rather than being read as text.
     */
    @Test
    void aSuppQualifierKeepsItsViewColumnsType()
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1").str("AESEQ", "1").build();
        IDataTable suppae = RealTables.of("SUPPAE").str("RDOMAIN", "AE").str("USUBJID", "S1")
                .str("IDVAR", "AESEQ").str("IDVARVAL", "1").str("QNAM", "AEDOSE").lng("QVAL", 5L)
                .build();
        EvaluationContext ctx = ExecCalls.viewContext(new net.cumba.corej.core.model.Rule(), ae,
                name -> "SUPPAE".equalsIgnoreCase(name) ? suppae
                        : "AE".equalsIgnoreCase(name) ? ae : null,
                "AE").build();
        IDataTable read = GroupReadTable.of(ctx, List.of("AEDOSE"));
        int col = read.getMetaData().getColumnIndex("AEDOSE");
        assertEquals(DataValueType.LONG, read.getMetaData().getColumn(col).getType());
    }


    /**
     * CJ-2 W7 (IDX): a value column's reserved name is padded past a column the table already
     * carries under it — at the table's first position too.
     */
    @Test
    void aReservedNameTakenByTheFirstColumnIsPadded()
    {
        IDataTable free = RealTables.of("AE").str("AETERM", "a").build();
        String name = boundedName(free, 1);
        IDataTable taken = RealTables.of("AE").str(name, "a").str("AETERM", "b").build();
        assertEquals(name + "#", boundedName(taken, 1));
    }


    /**
     * CJ-2 W7 (IDX): a value column named like one of the table's own columns is refused — the
     * table's first column included.
     */
    @Test
    void aValueColumnCollidingWithTheFirstColumnIsRefused()
    {
        IDataTable t = RealTables.of("AE").str("AETERM", "a").str("AESEQ", "1").build();
        GroupSplice.GroupSpliceException refused = assertThrows(
                GroupSplice.GroupSpliceException.class,
                () -> GroupReadTable.withValues(t, List.of("AETERM"),
                        List.of(new ComputedVector(1, DataValueType.STRING, row -> "v")),
                        List.of(false)));
        assertEquals("the value key column AETERM collides with a column of the table — a reserved"
                + " name must be free", refused.getMessage());
    }


    /**
     * CJ-2 W7 (BOUND): an enumerated family reads up to its 99th member, {@code DM.X99} included.
     */
    @Test
    void anEnumeratedFamilyReadsItsNinetyNinthMember()
    {
        String[] carried = new String[100];
        carried[0] = "X";
        for (int num = 1; num <= 99; num++)
        {
            carried[num] = "X" + num;
        }
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1").build();
        EvaluationContext ctx = joined(ae, joinCarrying("DM", carried));
        List<String> names = columnNames(GroupReadTable.ofEnumerated(ctx, "DM.X"));
        assertEquals(101, names.size(), names::toString);
        assertEquals("DM.X99", names.get(100));
    }


    /**
     * CJ-2 W7 (BOUND): a value column is supplied on every row, whatever the base answers — the
     * first value column of a base whose row is unsupplied on every column included.
     */
    @Test
    void aValueColumnIsSuppliedOnARowTheBaseLeavesUnsupplied()
    {
        IDataTable base = new net.cumba.datatable.view.OverlayDataTable(
                RealTables.of("AE").str("AETERM", "a", "b").build())
        {

            @Override
            public boolean isSupplied(long aRow, int aColumn)
            {
                return aRow != 1;
            }
        };
        IDataTable grown = grownByOneValue(base);
        int value = grown.getMetaData().getColumnCount() - 1;
        assertEquals(1, value, "premise: the value column is the first past the base's");
        assertFalse(grown.isSupplied(1, 0), "the base's marker");
        assertTrue(grown.isSupplied(1, value));
    }


    /**
     * Review RB7b L5, moved from the deleted {@code GroupingEntryPointsDifferentialTest}
     * ({@code PLAN-corej-memory-footprint-followups} unit 6) and re-anchored on literals: a key
     * column that is a merged {@code Match_Datasets} column ({@code J.S} of a left join, read
     * through {@link GroupReadTable}) beside a column of the evaluated table groups by its JOINED
     * value; the unmatched row ({@code k3}) reads the absent default {@code ""}, a blank key
     * component, so {@code DROP_MISSING_KEYS} drops it.
     */
    @Test
    void aMergedKeyColumnGroupsByItsJoinedValue()
    {
        IDataTable p = RealTables.of("P").str("K", "k1", "k2", "k3", "k4")
                .str("G", "g", "g", "h", "g").build();
        IDataTable j = RealTables.of("J").str("K", "k1", "k2", "k4").str("S", "a", "b", "a")
                .build();
        net.cumba.corej.core.model.Rule rule = QualifiedNameFixture
                .loadClean(QualifiedNameFixture.ruleJson("Record",
                        QualifiedNameFixture.matchJ("") + ","
                                + QualifiedNameFixture.check("K == J.K") + ","
                                + QualifiedNameFixture.outcome("K")),
                        true);
        EvaluationContext ctx = ExecCalls
                .viewContext(rule, p, QualifiedNameFixture.exactInventory(p, j), null).build();
        IDataTable table = GroupReadTable.of(ctx, List.of("J.S", "G"));
        org.junit.jupiter.api.Assertions.assertInstanceOf(GroupReadTable.class, table,
                "J.S is a merged column");
        assertEquals(4L, table.getColumn(table.getMetaData().getColumnIndex("J.S")).getRowCount(),
                "the merged column answers the evaluated table's rows");
        // rows: (a, g) (b, g) ("", h) (a, g)
        assertEquals(List.of(List.of(0, 3), List.of(1), List.of(2)),
                blocks(table, net.cumba.datatable.values.GroupKeyPolicy.KEEP_MISSING_KEYS));
        assertEquals(List.of(List.of(0, 3), List.of(1), List.of(2)),
                blocks(table, net.cumba.datatable.values.GroupKeyPolicy.FOLD_BLANK_KEYS));
        assertEquals(List.of(List.of(0, 3), List.of(1)),
                blocks(table, net.cumba.datatable.values.GroupKeyPolicy.DROP_MISSING_KEYS));
    }


    private static List<List<Integer>> blocks(IDataTable table,
            net.cumba.datatable.values.GroupKeyPolicy policy)
    {
        List<List<Integer>> out = new java.util.ArrayList<>();
        for (IndexHelper.GroupBlock block : IndexHelper
                .groupByPresent(table, List.of("J.S", "G"), "test", policy).blocks())
        {
            List<Integer> rows = new java.util.ArrayList<>();
            for (int r : ExecCalls.rows(block))
            {
                rows.add(r);
            }
            out.add(rows);
        }
        return out;
    }
}
