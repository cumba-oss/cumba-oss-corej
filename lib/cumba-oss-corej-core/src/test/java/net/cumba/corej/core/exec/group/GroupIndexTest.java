package net.cumba.corej.core.exec.group;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;
import java.util.regex.Pattern;
import net.cumba.corej.core.exec.GroupReadTable;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.impl.CachedDataTableColumn;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.GroupKeyPolicy;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * ⭐ {@link GroupIndex} — the identity partition of {@code PLAN-corej-memory-footprint} phase 3 —
 * asserted WITHOUT an oracle ({@code PLAN-corej-memory-footprint-followups} unit 6, MF-Q3: the old
 * builders it was proven against, {@code LegacyGrouping}, are deleted). Every claim the
 * differential carried stays, in one of two oracle-free forms:
 * <ul>
 * <li><b>Reader independence</b> — the same cells partition alike through every reader: a
 * {@code ColumnCachedDataTable} in its factor and its array encodings (the direct primitive
 * reader), a split-domain union (the union reader), a {@code GroupReadTable} (the recursive unwrap)
 * and a forwarding view of the very same cells ({@link #slowView}: the slow, boxing reader), under
 * every policy, with and without a {@code regex=} fold. The slow reader keys a cell by
 * {@code GroupKeyPolicy.keyIdentity} of its boxed value — the definition of the identity — so this
 * comparison is the old differential's claim with the definition as the reference.</li>
 * <li><b>Literal partitions</b> written from the grouping rules — equal values group in first-seen
 * order; {@code Long 2} and {@code Double 2.0} are one value; a {@code Long} beyond 2^53 stays
 * exact; every missing kind is its own group under {@code KEEP_MISSING_KEYS}; a row with a blank
 * (missing or empty) key component joins no group under {@code DROP_MISSING_KEYS}; a member lacking
 * a column reads the union's absent default ({@code MIS} for a number).</li>
 * </ul>
 * ⛔ The two sabotage controls ({@link #theSabotagedIndexIsCaught},
 * {@link #aWeakMixIsHarmlessWithTheVerificationAndCaughtWithout}) compare against the verified
 * index.
 */
@Timeout(value = 3, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class GroupIndexTest
{

    private static final List<GroupKeyPolicy> POLICIES = List.of(GroupKeyPolicy.KEEP_MISSING_KEYS,
            GroupKeyPolicy.DROP_MISSING_KEYS, GroupKeyPolicy.FOLD_BLANK_KEYS);

    private static final List<@Nullable String> FOLDS = java.util.Arrays.asList(null,
            "^\\d{4}-\\d{2}-\\d{2}", "\\d");

    // -----------------------------------------------------------------------
    // the partition
    // -----------------------------------------------------------------------

    /** The ordered row sets of the index over {@code cols} (absent names partition nothing). */
    private static List<List<Integer>> partition(IDataTable table, List<String> cols,
            GroupKeyPolicy policy, @Nullable String fold)
    {
        return partition(table, cols, policy, fold, GroupIndex::mix, true);
    }


    private static List<List<Integer>> partition(IDataTable table, List<String> cols,
            GroupKeyPolicy policy, @Nullable String fold, IntUnaryOperator mix, boolean verify)
    {
        int n = (int) table.getRowCount();
        int[] present = present(table, cols);
        if (present.length == 0)
        {
            // the documented whole-table group of an all-absent list: every row, one group
            List<Integer> all = new ArrayList<>(n);
            for (int r = 0; r < n; r++)
            {
                all.add(r);
            }
            return n == 0 ? List.of() : List.of(all);
        }
        Pattern[] patterns = null;
        if (fold != null)
        {
            patterns = new Pattern[present.length];
            java.util.Arrays.fill(patterns, Pattern.compile(fold));
        }
        KeyColumn[] keys = KeyColumns.of(table, n, present, patterns, "test");
        IntPredicate include = policy.keepMissings() ? null
                : r -> !KeyColumns.anyBlank(keys, r, policy);
        GroupIndex index = GroupIndex.build(n, keys, include, mix, verify);
        List<List<Integer>> out = new ArrayList<>();
        for (int g = 0; g < index.groupCount(); g++)
        {
            out.add(boxed(index.rowsOf(g)));
        }
        return out;
    }


    /** Every reader gives {@code table}'s partition the slow view of its very cells gives. */
    private static void assertReaderIndependent(IDataTable table, List<String> cols)
    {
        IDataTable slow = slowView(table);
        for (GroupKeyPolicy policy : POLICIES)
        {
            for (String fold : FOLDS)
            {
                assertEquals(partition(slow, cols, policy, fold),
                        partition(table, cols, policy, fold), () -> table.getClass().getSimpleName()
                                + " " + cols + " under " + policy + " fold " + fold);
            }
        }
    }


    /**
     * A view of {@code base}'s cells that is no table class the engine reads directly: its
     * {@code reader(int)} is the {@code IDataTable} default, the slow boxing reader, over the very
     * cells {@code base} holds — every missing kind, {@code -0.0} and every encoding included.
     */
    static IDataTable slowView(IDataTable base)
    {
        return new IDataTable()
        {

            @Override
            public DataTableMeta getMetaData()
            {
                return base.getMetaData();
            }


            @Override
            public long getRowCount()
            {
                return base.getRowCount();
            }


            @Override
            public @Nullable Object getValue(long aRow, int aColumn)
            {
                return base.getValue(aRow, aColumn);
            }


            @Override
            public IDataValue getDataValue(long aRow, int aColumn)
            {
                return base.getDataValue(aRow, aColumn);
            }
        };
    }

    // -----------------------------------------------------------------------
    // the tests
    // -----------------------------------------------------------------------


    @Test
    void theFactorAndTheArrayEncodingPartitionAsTheirCellsDo()
    {
        for (boolean wide : new boolean[]
        {
                false, true
        })
        {
            IDataTable t = GroupingFixtures.adversarial(wide);
            assertReaderIndependent(t, List.of("S"));
            assertReaderIndependent(t, List.of("D"));
            assertReaderIndependent(t, List.of("L"));
            assertReaderIndependent(t, List.of("T"));
            assertReaderIndependent(t, List.of("S", "D"));
            assertReaderIndependent(t, List.of("T", "S", "L"));
            assertReaderIndependent(t, List.of("S", "D", "L", "T", "ABSENT"));
            assertReaderIndependent(t, List.of("ABSENT", "S"));
        }
        // the loop ran the DIRECT reader; where the twin's loader encodes a low-cardinality column
        // as a factor (the internal one does, the OSS twin stores every column as an array), the
        // wide fixture is the other, array encoding — so both encodings were partitioned
        for (String column : List.of("S", "D"))
        {
            IDataTable narrow = GroupingFixtures.adversarial(false);
            IDataTable wide = GroupingFixtures.adversarial(true);
            int c = narrow.getMetaData().getColumnIndex(column);
            assertEquals("direct", KeyColumns.kindOf(narrow.reader(c)), column);
            assertEquals("direct", KeyColumns.kindOf(wide.reader(c)), column);
            if (bufferOf(narrow, column).contains("Factor"))
            {
                assertNotEquals(bufferOf(narrow, column), bufferOf(wide, column),
                        column + ": factor vs array");
            }
        }
    }


    /**
     * The literal anchor of the identity on {@code adversarial(false)}'s {@code L} — row {@code r}
     * holds {@code [2, -3, MIS_UNKNOWN, 2^53 + 1, MIS, 0, 2^53, 2][r % 8]}: equal values group in
     * first-seen order, the two longs beyond 2^53 stay apart, each missing kind is its own group,
     * and under {@code DROP_MISSING_KEYS} the missing rows join none.
     */
    @Test
    void theIdentityOfALongColumnIsExactAndEachMissingKindIsItsOwnGroup()
    {
        IDataTable t = GroupingFixtures.adversarial(false);
        List<List<Integer>> keep = List.of(rows(64, r -> r % 8 == 0 || r % 8 == 7),
                rows(64, r -> r % 8 == 1), rows(64, r -> r % 8 == 2), rows(64, r -> r % 8 == 3),
                rows(64, r -> r % 8 == 4), rows(64, r -> r % 8 == 5), rows(64, r -> r % 8 == 6));
        assertEquals(keep, partition(t, List.of("L"), GroupKeyPolicy.KEEP_MISSING_KEYS, null));
        assertEquals(keep, partition(t, List.of("L"), GroupKeyPolicy.FOLD_BLANK_KEYS, null));
        assertEquals(List.of(keep.get(0), keep.get(1), keep.get(3), keep.get(5), keep.get(6)),
                partition(t, List.of("L"), GroupKeyPolicy.DROP_MISSING_KEYS, null));
        // a list of absent names only: the whole table, one group
        assertEquals(List.of(rows(64, _ -> true)),
                partition(t, List.of("ABSENT"), GroupKeyPolicy.KEEP_MISSING_KEYS, null));
    }


    @Test
    void randomTablesPartitionAlikeThroughEveryReader()
    {
        Random random = new Random(20261025L);
        for (int round = 0; round < 40; round++)
        {
            IDataTable t = GroupingFixtures.random(random, 30 + random.nextInt(170));
            assertReaderIndependent(t, List.of("S"));
            assertReaderIndependent(t, List.of("S", "D"));
            assertReaderIndependent(t, List.of("D", "T", "L"));
            assertReaderIndependent(t, List.of("T", "ABSENT", "S"));
        }
    }


    @Test
    void theSlowReaderAgreesWithItsCopyIntoTheFastTable()
    {
        String[] s =
        {
                "a", "", "a", "b", "", "b", "a"
        };
        String[] t =
        {
                "2024-01-02T10:00", "2024-01-02", "x", "2024-01-02T11:00", "", "x", "y"
        };
        IDataTable mock = MockTable.of().name("M").col("S", s).col("T", t).build();
        IDataTable copy = GroupingFixtures.table("M", new String[]
        {
                "S", "T"
        }, new DataValueType[]
        {
                DataValueType.STRING, DataValueType.STRING
        }, s, t);
        for (List<String> cols : List.of(List.of("S"), List.of("S", "T"), List.of("T")))
        {
            for (GroupKeyPolicy policy : POLICIES)
            {
                for (String fold : FOLDS)
                {
                    assertEquals(partition(mock, cols, policy, fold),
                            partition(copy, cols, policy, fold), () -> cols + " " + policy);
                }
            }
        }
        assertEquals(List.of(List.of(0, 2, 6), List.of(1, 4), List.of(3, 5)),
                partition(mock, List.of("S"), GroupKeyPolicy.KEEP_MISSING_KEYS, null));
        assertEquals(List.of(List.of(0, 2, 6), List.of(3, 5)),
                partition(mock, List.of("S"), GroupKeyPolicy.DROP_MISSING_KEYS, null),
                "the empty string is a blank key component: dropped");
    }


    @Test
    void aGroupReadTableIsUnwrappedAndItsValueColumnIsRead()
    {
        IDataTable base = GroupingFixtures.adversarial(false);
        int n = (int) base.getRowCount();
        Vector value = ComputedVector.typed(n, DataValueType.STRING,
                r -> new net.cumba.datatable.values.DataValueString(r % 3 == 0 ? "x" : "y"));
        IDataTable wrapped = GroupReadTable.withValues(base, List.of("VALUE0"), List.of(value),
                List.of(false));
        for (GroupKeyPolicy policy : POLICIES)
        {
            for (String fold : FOLDS)
            {
                assertEquals(partition(base, List.of("D", "S"), policy, fold),
                        partition(wrapped, List.of("D", "S"), policy, fold),
                        "the base columns read through the wrapper as from the base");
            }
        }
        int s = wrapped.getMetaData().getColumnIndex("S");
        assertEquals("direct", KeyColumns.kindOf(KeyColumns.base(wrapped, s).reader(s)),
                "a base column is unwrapped to the base's direct reader");
        assertEquals(List.of(rows(n, r -> r % 3 == 0), rows(n, r -> r % 3 != 0)),
                partition(wrapped, List.of("VALUE0"), GroupKeyPolicy.KEEP_MISSING_KEYS, null),
                "the value column is read: x on every third row, y elsewhere");
        assertReaderIndependent(wrapped, List.of("S", "VALUE0"));
    }


    /**
     * §1.3 item 8: Long 2 and Double 2.0 in one column are one group by identity (the old index
     * split them into two blocks with ONE identity key, which tripped BlockResults).
     */
    @Test
    void long2AndDouble2AreOneGroupByIdentity()
    {
        IDataTable t = GroupingFixtures.objectColumnTable("N", 2L, 2.0, 3L, 2.0, 2L);
        assertEquals(List.of(List.of(0, 1, 3, 4), List.of(2)),
                partition(t, List.of("N"), GroupKeyPolicy.KEEP_MISSING_KEYS, null));
    }


    /**
     * The narrow plant (review RB7b L6): a WEAK mix — four hash chains, so distinct keys collide
     * constantly — is harmless while the representative-row verification runs (the partition still
     * equals the verified index's under the full mix), and is caught as soon as the verification is
     * skipped.
     */
    @Test
    void aWeakMixIsHarmlessWithTheVerificationAndCaughtWithout()
    {
        IntUnaryOperator weak = h -> h & 3;
        for (IDataTable t : List.of(GroupingFixtures.adversarial(false),
                GroupingFixtures.adversarial(true), GroupingFixtures.random(new Random(7L), 120)))
        {
            for (List<String> cols : List.of(List.of("S"), List.of("S", "D"), List.of("L", "T")))
            {
                assertEquals(partition(t, cols, GroupKeyPolicy.KEEP_MISSING_KEYS, null),
                        partition(t, cols, GroupKeyPolicy.KEEP_MISSING_KEYS, null, weak, true),
                        () -> "weak mix, verified " + cols);
            }
        }
        IDataTable t = GroupingFixtures.adversarial(false);
        assertNotEquals(partition(t, List.of("S"), GroupKeyPolicy.KEEP_MISSING_KEYS, null),
                partition(t, List.of("S"), GroupKeyPolicy.KEEP_MISSING_KEYS, null, weak, false),
                "a weak mix without the verification merges keys sharing a chain");
    }


    /**
     * Review RB7b L5: a split-domain union whose second member lacks {@code L} — the first member's
     * rows read through its own fast reader, the second's the union's absent default, {@code MIS},
     * so they join the first member's {@code MIS} rows (row {@code r < 32}, {@code r % 8 == 4}).
     */
    @Test
    void aUnionWithAMemberLackingAColumnReadsItsAbsentDefault()
    {
        IDataTable union = GroupingFixtures.unionWithAbsentMemberColumn();
        int n = (int) union.getRowCount();
        List<List<Integer>> keep = List.of(rows(n, r -> r < 32 && (r % 8 == 0 || r % 8 == 7)),
                rows(n, r -> r < 32 && r % 8 == 1), rows(n, r -> r < 32 && r % 8 == 2),
                rows(n, r -> r < 32 && r % 8 == 3), rows(n, r -> (r < 32 && r % 8 == 4) || r >= 32),
                rows(n, r -> r < 32 && r % 8 == 5), rows(n, r -> r < 32 && r % 8 == 6));
        assertEquals(keep, partition(union, List.of("L"), GroupKeyPolicy.KEEP_MISSING_KEYS, null));
        assertEquals(List.of(keep.get(0), keep.get(1), keep.get(3), keep.get(5), keep.get(6)),
                partition(union, List.of("L"), GroupKeyPolicy.DROP_MISSING_KEYS, null),
                "the absent default is a missing key component: dropped");
        assertReaderIndependent(union, List.of("L"));
        assertReaderIndependent(union, List.of("S", "L"));
        assertReaderIndependent(union, List.of("D", "T"));
    }


    /**
     * Review RB1 L9 / RB7b L10: a split-domain union whose every member reads its cells the slow
     * way is a slow column — it groups through {@code read}, one data value per cell. A union with
     * one fast member keeps the primitive path. Performance only: the classification is the claim,
     * the partitions stated as literals.
     */
    @Test
    void aUnionOfSlowMembersIsASlowColumn()
    {
        IDataTable a = MockTable.of().name("XA").col("K", "1", "x", "1").col("S", "a", "", "b")
                .build();
        IDataTable b = MockTable.of().name("XB").col("K", "x", "2").build();
        IDataTable slow = new net.cumba.datatable.view.UnionDataTable("X", a, b);
        // rows: (1, a) (x, "") (1, b) (x, absent "") (2, absent "")
        assertEquals(List.of(List.of(0, 2), List.of(1, 3), List.of(4)),
                partition(slow, List.of("K"), GroupKeyPolicy.KEEP_MISSING_KEYS, null));
        assertEquals(List.of(List.of(0), List.of(1, 3), List.of(2), List.of(4)),
                partition(slow, List.of("K", "S"), GroupKeyPolicy.KEEP_MISSING_KEYS, null));
        assertEquals(List.of(List.of(0), List.of(2)),
                partition(slow, List.of("K", "S"), GroupKeyPolicy.DROP_MISSING_KEYS, null),
                "an empty S, the absent default included, drops its row");
        int k = slow.getMetaData().getColumnIndex("K");
        assertEquals("slow", KeyColumns.kindOf(slow.reader(k)), "every member reads the slow way");
        IDataTable mixed = GroupingFixtures.unionWithAbsentMemberColumn();
        int d = mixed.getMetaData().getColumnIndex("D");
        assertEquals("union", KeyColumns.kindOf(mixed.reader(d)),
                "fast members keep the primitive path");
    }


    /**
     * ⛔ The sabotage control (review M3): every row in one hash chain and the representative-row
     * verification skipped — distinct keys merge, and the verified index disagrees.
     */
    @Test
    void theSabotagedIndexIsCaught()
    {
        IDataTable t = GroupingFixtures.adversarial(false);
        List<String> cols = List.of("S", "D");
        assertNotEquals(partition(t, cols, GroupKeyPolicy.KEEP_MISSING_KEYS, null),
                partition(t, cols, GroupKeyPolicy.KEEP_MISSING_KEYS, null, _ -> 0, false),
                "a sabotaged index must disagree with the verified one");
    }

    // -----------------------------------------------------------------------
    // helpers
    // -----------------------------------------------------------------------


    private static String bufferOf(IDataTable t, String column)
    {
        int c = t.getMetaData().getColumnIndex(column);
        return ((CachedDataTableColumn) t.getColumn(c)).getDataBuffer().getClass().getSimpleName();
    }


    private static List<Integer> rows(int n, IntPredicate in)
    {
        List<Integer> out = new ArrayList<>();
        for (int r = 0; r < n; r++)
        {
            if (in.test(r))
            {
                out.add(r);
            }
        }
        return out;
    }


    private static int[] present(IDataTable table, List<String> cols)
    {
        return cols.stream().mapToInt(c -> table.getMetaData().getColumnIndex(c))
                .filter(i -> i >= 0).toArray();
    }


    private static List<Integer> boxed(int[] rows)
    {
        List<Integer> out = new ArrayList<>(rows.length);
        for (int r : rows)
        {
            out.add(r);
        }
        return out;
    }

}
