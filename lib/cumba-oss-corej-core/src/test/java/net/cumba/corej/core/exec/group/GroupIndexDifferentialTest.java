package net.cumba.corej.core.exec.group;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.IntPredicate;
import java.util.regex.Pattern;
import net.cumba.corej.core.exec.GroupReadTable;
import net.cumba.corej.core.exec.LegacyGrouping;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.GroupKeyPolicy;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * ⭐ <b>The proof of {@code PLAN-corej-memory-footprint} phase 3</b> (§2.5 "Proof of equivalence",
 * §1.3 items 7, 8, 11): {@link GroupIndex} against {@link LegacyGrouping} — the old builders,
 * verbatim — on the PARTITION: the ordered list of row sets and the rendered group keys, for
 * {@code groupByPresent}, {@code GroupSemantics.group}, and the regex-folded keys of
 * {@code is_unique_set} and {@code record_count(regex=)}. Over hand-built and random adversarial
 * tables: ±0.0, Long beyond 2^53, every MissingValue marker, {@code ""}, whitespace, datetime and
 * non-matching text under a regex, numerics under a regex, each in factor and array encodings, real
 * ({@code ColumnCachedDataTable}, the fast reader), mock (the slow reader) and
 * {@code GroupReadTable} (the recursive unwrap, a value column). Long 2 / Double 2.0 in one column
 * is asserted SEPARATELY: the old index split them, the identity groups them (§1.3 item 8).
 *
 * <p>
 * ⛔ <b>Sabotage control</b> (review M3): a mix that forces every row into one hash chain, with the
 * representative-row verification skipped, merges distinct keys — the differential must go red
 * ({@link #theSabotagedIndexIsCaught}).
 * </p>
 */
class GroupIndexDifferentialTest
{

    private static final List<GroupKeyPolicy> POLICIES = List.of(GroupKeyPolicy.KEEP_MISSING_KEYS,
            GroupKeyPolicy.DROP_MISSING_KEYS, GroupKeyPolicy.FOLD_BLANK_KEYS);

    // -----------------------------------------------------------------------
    // the comparisons
    // -----------------------------------------------------------------------

    /** {@code groupByPresent}: ordered (key, rows) pairs, under every policy. */
    private static void assertGroupByPresentEqual(IDataTable table, List<String> cols)
    {
        for (GroupKeyPolicy policy : POLICIES)
        {
            assertEquals(legacyGroups(table, cols, policy), newGroups(table, cols, policy, true),
                    () -> "groupByPresent " + cols + " under " + policy);
        }
    }


    private static List<String> legacyGroups(IDataTable table, List<String> cols,
            GroupKeyPolicy policy)
    {
        List<String> out = new ArrayList<>();
        for (LegacyGrouping.Group g : LegacyGrouping.groupByPresent(table, cols, policy))
        {
            out.add(g.key() + " -> " + g.rows());
        }
        return out;
    }


    private static List<String> newGroups(IDataTable table, List<String> cols,
            GroupKeyPolicy policy, boolean verify)
    {
        int n = (int) table.getRowCount();
        int[] present = present(table, cols);
        List<String> out = new ArrayList<>();
        if (present.length == 0)
        {
            // the whole-table group of an all-absent list stays groupByPresent's own branch
            return legacyGroups(table, cols, policy);
        }
        KeyColumn[] keys = KeyColumns.of(table, n, present, null, "differential");
        GroupIndex index = build(n, keys, policy, verify);
        for (int g = 0; g < index.groupCount(); g++)
        {
            List<Integer> rows = new ArrayList<>();
            for (int i = 0; i < index.size(g); i++)
            {
                rows.add(index.rowAt(g, i));
            }
            out.add(LegacyGrouping.keyAt(table, cols, index.representative(g)) + " -> " + rows);
        }
        return out;
    }


    private static GroupIndex build(int n, KeyColumn[] keys, GroupKeyPolicy policy, boolean verify)
    {
        IntPredicate include = policy.keepMissings() ? null
                : r -> !KeyColumns.anyBlank(keys, r, policy);
        return verify ? GroupIndex.build(n, keys, include)
                : GroupIndex.build(n, keys, include, _ -> 0, false);
    }


    /** {@code groupByPresent}'s groups built with the hash mix {@code mix}. */
    private static List<String> groupsWithMix(IDataTable table, List<String> cols,
            java.util.function.IntUnaryOperator mix, boolean verify)
    {
        int n = (int) table.getRowCount();
        KeyColumn[] keys = KeyColumns.of(table, n, present(table, cols), null, "differential");
        GroupIndex index = GroupIndex.build(n, keys, null, mix, verify);
        List<String> out = new ArrayList<>();
        for (int g = 0; g < index.groupCount(); g++)
        {
            List<Integer> rows = new ArrayList<>();
            for (int i = 0; i < index.size(g); i++)
            {
                rows.add(index.rowAt(g, i));
            }
            out.add(LegacyGrouping.keyAt(table, cols, index.representative(g)) + " -> " + rows);
        }
        return out;
    }


    /** {@code GroupSemantics.group}: the ordered row sets. */
    private static void assertGroupEqual(IDataTable table, List<String> cols)
    {
        for (GroupKeyPolicy policy : POLICIES)
        {
            List<List<Integer>> legacy = new ArrayList<>();
            for (int[] rows : LegacyGrouping.group(table, cols, policy))
            {
                legacy.add(boxed(rows));
            }
            int[] present = present(table, cols);
            if (present.length == 0)
            {
                continue; // group()'s whole-table branch is its own, unchanged
            }
            int n = (int) table.getRowCount();
            GroupIndex index = build(n, KeyColumns.of(table, n, present, null, "differential"),
                    policy, true);
            List<List<Integer>> fresh = new ArrayList<>();
            for (int g = 0; g < index.groupCount(); g++)
            {
                fresh.add(boxed(index.rowsOf(g)));
            }
            assertEquals(legacy, fresh, () -> "group " + cols + " under " + policy);
        }
    }


    /** {@code is_unique_set}'s folded partition, with and without a regex. */
    private static void assertUniqueSetEqual(IDataTable table, List<String> cols,
            @Nullable String regex)
    {
        for (GroupKeyPolicy policy : POLICIES)
        {
            int n = (int) table.getRowCount();
            int[] present = present(table, cols);
            Pattern[] patterns = LegacyGrouping.regexColumnPatterns(table, present, n, regex);
            GroupIndex index = build(n, KeyColumns.of(table, n, present, patterns, "differential"),
                    policy, true);
            assertEquals(LegacyGrouping.uniqueSetPartition(table, cols, regex, policy),
                    partition(index), () -> "is_unique_set " + cols + " /" + regex + "/ " + policy);
        }
    }


    /** {@code record_count(regex=)}'s folded partition. */
    private static void assertRecordCountRegexEqual(IDataTable table, List<String> cols,
            String regex)
    {
        Pattern p = Pattern.compile(regex);
        for (GroupKeyPolicy policy : POLICIES)
        {
            int n = (int) table.getRowCount();
            int[] columns = new int[cols.size()];
            for (int i = 0; i < columns.length; i++)
            {
                columns[i] = table.getMetaData().getColumnIndex(cols.get(i));
            }
            Pattern[] patterns = LegacyGrouping.recordCountPatterns(table, cols, p);
            GroupIndex index = build(n, KeyColumns.of(table, n, columns, patterns, "differential"),
                    policy, true);
            assertEquals(LegacyGrouping.recordCountRegexPartition(table, cols, p, policy),
                    partition(index), () -> "record_count " + cols + " /" + regex + "/ " + policy);
        }
    }


    private static void assertAll(IDataTable table, List<String> cols)
    {
        assertGroupByPresentEqual(table, cols);
        assertGroupEqual(table, cols);
        assertUniqueSetEqual(table, cols, null);
        assertUniqueSetEqual(table, cols, "^\\d{4}-\\d{2}-\\d{2}");
        assertRecordCountRegexEqual(table, cols, "^\\d{4}-\\d{2}-\\d{2}");
        assertRecordCountRegexEqual(table, cols, "\\d");
    }

    // -----------------------------------------------------------------------
    // the inputs
    // -----------------------------------------------------------------------


    @Test
    void handBuiltAdversarialValuesInFactorAndArrayEncodings()
    {
        for (boolean wide : new boolean[]
        {
                false, true
        })
        {
            IDataTable t = GroupingFixtures.adversarial(wide);
            List<String> c = List.of("S", "D", "L", "T", "ABSENT");
            assertAll(t, List.of("S"));
            assertAll(t, List.of("D"));
            assertAll(t, List.of("L"));
            assertAll(t, List.of("T"));
            assertAll(t, List.of("S", "D"));
            assertAll(t, List.of("T", "S", "L"));
            assertAll(t, c);
            assertAll(t, List.of("ABSENT", "S"));
        }
    }


    @Test
    void randomTablesAgreeOnEveryPartition()
    {
        Random random = new Random(20261025L);
        for (int round = 0; round < 40; round++)
        {
            IDataTable t = GroupingFixtures.random(random, 30 + random.nextInt(170));
            assertAll(t, List.of("S"));
            assertAll(t, List.of("S", "D"));
            assertAll(t, List.of("D", "T", "L"));
            assertAll(t, List.of("T", "ABSENT", "S"));
        }
    }


    @Test
    void theSlowReaderAgreesToo()
    {
        IDataTable mock = MockTable.of().name("M").col("S", "a", "", "a", "b", "", "b", "a")
                .col("T", "2024-01-02T10:00", "2024-01-02", "x", "2024-01-02T11:00", "", "x", "y")
                .build();
        assertAll(mock, List.of("S"));
        assertAll(mock, List.of("S", "T"));
        assertAll(mock, List.of("T"));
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
        assertAll(wrapped, List.of("S", "VALUE0"));
        assertAll(wrapped, List.of("VALUE0"));
        assertAll(wrapped, List.of("D", "S"));
    }


    /**
     * §1.3 item 8: Long 2 and Double 2.0 in one column — the old index split them into two blocks
     * with ONE identity key (what tripped BlockResults); the identity groups them, at every caller.
     * Asserted on its own, never as "partition equal".
     */
    @Test
    void long2AndDouble2AreOneGroupByIdentity()
    {
        IDataTable t = GroupingFixtures.objectColumnTable("N", 2L, 2.0, 3L, 2.0, 2L);
        List<LegacyGrouping.Group> legacy = LegacyGrouping.groupByPresent(t, List.of("N"),
                GroupKeyPolicy.KEEP_MISSING_KEYS);
        List<String> fresh = newGroups(t, List.of("N"), GroupKeyPolicy.KEEP_MISSING_KEYS, true);
        assertEquals(List.of("2.0 -> [0, 1, 3, 4]", "3.0 -> [2]"), fresh);
        assertNotEquals(fresh.size(), legacy.size(),
                "the old index's split is the documented difference: " + legacy);
    }


    /**
     * ⛔ The sabotage control (review M3): every row in one hash chain and the representative-row
     * verification skipped — distinct keys merge, and the comparison the tests above make goes red.
     * Recorded in the plan's status file at the first green run.
     */
    /**
     * The narrow plant (review RB7b L6): a WEAK mix — four hash chains, so distinct keys collide
     * constantly — is harmless while the representative-row verification runs (the partition still
     * equals the oracle's), and is caught as soon as the verification is skipped. The coarse
     * control below forces ONE chain; this one leaves most rows apart and fails only where two keys
     * share a chain.
     */
    @Test
    void aWeakMixIsHarmlessWithTheVerificationAndCaughtWithout()
    {
        java.util.function.IntUnaryOperator weak = h -> h & 3;
        for (IDataTable t : List.of(GroupingFixtures.adversarial(false),
                GroupingFixtures.adversarial(true), GroupingFixtures.random(new Random(7L), 120)))
        {
            for (List<String> cols : List.of(List.of("S"), List.of("S", "D"), List.of("L", "T")))
            {
                assertEquals(legacyGroups(t, cols, GroupKeyPolicy.KEEP_MISSING_KEYS),
                        groupsWithMix(t, cols, weak, true), () -> "weak mix, verified " + cols);
            }
        }
        IDataTable t = GroupingFixtures.adversarial(false);
        assertNotEquals(legacyGroups(t, List.of("S"), GroupKeyPolicy.KEEP_MISSING_KEYS),
                groupsWithMix(t, List.of("S"), weak, false),
                "a weak mix without the verification merges keys sharing a chain");
    }


    /**
     * Review RB7b L5: a split-domain union whose second member lacks {@code L} — the union reader
     * reads the first member's rows through its own fast reader and the second's through the
     * union's absent default.
     */
    @Test
    void aUnionWithAMemberLackingAColumnAgrees()
    {
        IDataTable union = GroupingFixtures.unionWithAbsentMemberColumn();
        assertAll(union, List.of("L"));
        assertAll(union, List.of("S", "L"));
        assertAll(union, List.of("D", "T"));
    }


    /**
     * Review RB1 L9 / RB7b L10: a split-domain union whose every member reads its cells the slow
     * way is a slow column — it groups through {@code read}, one data value per cell, instead of
     * {@code isMissing} plus a typed getter, two (and a typed getter would refuse a cell whose
     * identity contradicts the declared type where {@code read} keys it). A union with one fast
     * member keeps the primitive path. Performance only: no answer moves, so the claim is the
     * classification, and the partition still equals the oracle's.
     */
    @Test
    void aUnionOfSlowMembersIsASlowColumn()
    {
        IDataTable a = MockTable.of().name("XA").col("K", "1", "x", "1").col("S", "a", "", "b")
                .build();
        IDataTable b = MockTable.of().name("XB").col("K", "x", "2").build();
        IDataTable slow = new net.cumba.datatable.impl.view.UnionDataTable("X", a, b);
        assertAll(slow, List.of("K"));
        assertAll(slow, List.of("K", "S"));
        int k = slow.getMetaData().getColumnIndex("K");
        assertTrue(KeyColumns.isSlow(net.cumba.datatable.impl.merge.KeyCellReader.of(slow, k), slow,
                k), "every member reads the slow way");
        IDataTable mixed = GroupingFixtures.unionWithAbsentMemberColumn();
        int d = mixed.getMetaData().getColumnIndex("D");
        assertFalse(KeyColumns.isSlow(net.cumba.datatable.impl.merge.KeyCellReader.of(mixed, d),
                mixed, d), "fast members keep the primitive path");
    }


    @Test
    void theSabotagedIndexIsCaught()
    {
        IDataTable t = GroupingFixtures.adversarial(false);
        List<String> cols = List.of("S", "D");
        assertNotEquals(legacyGroups(t, cols, GroupKeyPolicy.KEEP_MISSING_KEYS),
                newGroups(t, cols, GroupKeyPolicy.KEEP_MISSING_KEYS, false),
                "a sabotaged index must disagree with the oracle");
    }


    private static int[] present(IDataTable table, List<String> cols)
    {
        return cols.stream().mapToInt(c -> table.getMetaData().getColumnIndex(c))
                .filter(i -> i >= 0).toArray();
    }


    private static List<List<Integer>> partition(GroupIndex index)
    {
        List<List<Integer>> out = new ArrayList<>();
        for (int g = 0; g < index.groupCount(); g++)
        {
            out.add(boxed(index.rowsOf(g)));
        }
        return out;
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
