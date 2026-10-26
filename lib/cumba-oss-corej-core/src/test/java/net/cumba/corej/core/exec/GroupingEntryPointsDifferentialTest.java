package net.cumba.corej.core.exec;

import static net.cumba.corej.core.exec.QualifiedNameFixture.check;
import static net.cumba.corej.core.exec.QualifiedNameFixture.exactInventory;
import static net.cumba.corej.core.exec.QualifiedNameFixture.loadClean;
import static net.cumba.corej.core.exec.QualifiedNameFixture.matchJ;
import static net.cumba.corej.core.exec.QualifiedNameFixture.outcome;
import static net.cumba.corej.core.exec.QualifiedNameFixture.ruleJson;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Random;
import net.cumba.corej.core.exec.group.GroupingFixtures;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.GroupKeyPolicy;
import org.junit.jupiter.api.Test;

/**
 * ⭐ The grouping's PRODUCTION entry points against {@link LegacyGrouping}, the old builders
 * verbatim (review RB7b M3: {@code GroupIndexDifferentialTest} compares the index, re-implementing
 * the entry points' include predicate and rendering the new key with the oracle's own
 * {@code keyAt}): {@link IndexHelper#groupByPresent} — every block's
 * {@link IndexHelper.GroupBlock#key} and rows — {@link GroupSemantics#group},
 * {@link GroupSemantics#uniqueSetViolations} and the per-row answer of
 * {@code record_count(group=…)} (and {@code regex=}), over the adversarial tables, the slow reader,
 * a split-domain union whose member lacks a column, and a {@code GroupReadTable} whose key column
 * is a merged {@code Match_Datasets} column.
 */
class GroupingEntryPointsDifferentialTest
{

    private static final List<GroupKeyPolicy> POLICIES = List.of(GroupKeyPolicy.KEEP_MISSING_KEYS,
            GroupKeyPolicy.DROP_MISSING_KEYS, GroupKeyPolicy.FOLD_BLANK_KEYS);

    private static final String DATE = "^\\d{4}-\\d{2}-\\d{2}";

    private static void assertEntryPointsAgree(IDataTable table, List<String> cols)
    {
        for (GroupKeyPolicy policy : POLICIES)
        {
            List<String> legacy = new ArrayList<>();
            for (LegacyGrouping.Group g : LegacyGrouping.groupByPresent(table, cols, policy))
            {
                legacy.add(g.key() + " -> " + g.rows());
            }
            List<String> fresh = new ArrayList<>();
            IndexHelper.Grouping grouping = IndexHelper.groupByPresent(table, cols, "differential",
                    policy);
            for (IndexHelper.GroupBlock block : grouping.blocks())
            {
                fresh.add(block.key() + " -> " + boxed(ExecCalls.rows(block)));
            }
            assertEquals(legacy, fresh, () -> "groupByPresent " + cols + " under " + policy);
            List<List<Integer>> legacyGroups = new ArrayList<>();
            for (int[] rows : LegacyGrouping.group(table, cols, policy))
            {
                legacyGroups.add(boxed(rows));
            }
            List<List<Integer>> freshGroups = new ArrayList<>();
            for (int[] rows : GroupSemantics.group(table, cols, policy))
            {
                freshGroups.add(boxed(rows));
            }
            assertEquals(legacyGroups, freshGroups, () -> "group " + cols + " under " + policy);
            for (String regex : new String[]
            {
                    null, DATE
            })
            {
                List<List<Integer>> partition = LegacyGrouping.uniqueSetPartition(table, cols,
                        regex, policy);
                for (boolean duplicates : new boolean[]
                {
                        true, false
                })
                {
                    assertEquals(violations(partition, duplicates),
                            GroupSemantics.uniqueSetViolations(table, (int) table.getRowCount(),
                                    cols, regex, duplicates, policy),
                            () -> "is_unique_set " + cols + " /" + regex + "/ " + policy);
                }
            }
        }
        assertRecordCountAgrees(table, cols);
    }


    /**
     * {@code record_count} per row (its shipped KEEP_MISSING_KEYS grouping): the size of the row's
     * legacy group; with {@code regex=}, of its legacy folded group.
     */
    private static void assertRecordCountAgrees(IDataTable table, List<String> cols)
    {
        int n = (int) table.getRowCount();
        String group = String.join(", ", cols);
        long[] legacy = new long[n];
        for (LegacyGrouping.Group g : LegacyGrouping.groupByPresent(table, cols,
                GroupKeyPolicy.KEEP_MISSING_KEYS))
        {
            for (int r : g.rows())
            {
                legacy[r] = g.rows().size();
            }
        }
        assertEquals(boxed(legacy), perRow(table, "record_count(group=[" + group + "])"),
                () -> "record_count " + cols);
        long[] folded = new long[n];
        for (List<Integer> g : LegacyGrouping.recordCountRegexPartition(table, cols,
                java.util.regex.Pattern.compile(DATE), GroupKeyPolicy.KEEP_MISSING_KEYS))
        {
            for (int r : g)
            {
                folded[r] = g.size();
            }
        }
        assertEquals(boxed(folded),
                perRow(table, "record_count(group=[" + group + "], regex=\"" + DATE + "\")"),
                () -> "record_count regex " + cols);
    }


    private static List<Long> perRow(IDataTable table, String call)
    {
        Vector v = java.util.Objects.requireNonNull(
                ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(call),
                        EvaluationContext.builder().table(table).build()),
                call);
        List<Long> out = new ArrayList<>();
        for (int r = 0; r < table.getRowCount(); r++)
        {
            out.add(((Number) java.util.Objects.requireNonNull(v.value(r).cell().getValue()))
                    .longValue());
        }
        return out;
    }


    private static BitSet violations(List<List<Integer>> partition, boolean duplicates)
    {
        BitSet out = new BitSet();
        for (List<Integer> g : partition)
        {
            boolean duplicated = g.size() > 1;
            if (duplicated == duplicates)
            {
                g.forEach(out::set);
            }
        }
        return out;
    }


    @Test
    void theAdversarialTablesAgreeAtEveryEntryPoint()
    {
        for (boolean wide : new boolean[]
        {
                false, true
        })
        {
            IDataTable t = GroupingFixtures.adversarial(wide);
            assertEntryPointsAgree(t, List.of("S"));
            assertEntryPointsAgree(t, List.of("D"));
            assertEntryPointsAgree(t, List.of("L"));
            assertEntryPointsAgree(t, List.of("T"));
            assertEntryPointsAgree(t, List.of("S", "D", "L", "T"));
            assertEntryPointsAgree(t, List.of("ABSENT", "S"));
        }
    }


    @Test
    void randomTablesAgreeAtEveryEntryPoint()
    {
        Random random = new Random(20261026L);
        for (int round = 0; round < 12; round++)
        {
            IDataTable t = GroupingFixtures.random(random, 30 + random.nextInt(120));
            assertEntryPointsAgree(t, List.of("S", "D"));
            assertEntryPointsAgree(t, List.of("D", "T", "L"));
        }
    }


    @Test
    void theSlowReaderAndAUnionAgree()
    {
        IDataTable mock = MockTable.of().name("M").col("S", "a", "", "a", "b", "", "b", "a")
                .col("T", "2024-01-02T10:00", "2024-01-02", "x", "2024-01-02T11:00", "", "x", "y")
                .build();
        assertEntryPointsAgree(mock, List.of("S"));
        assertEntryPointsAgree(mock, List.of("S", "T"));
        IDataTable union = GroupingFixtures.unionWithAbsentMemberColumn();
        assertEntryPointsAgree(union, List.of("L"));
        assertEntryPointsAgree(union, List.of("S", "L", "T"));
    }


    /**
     * Review RB7b L5: a key column that is a merged {@code Match_Datasets} column ({@code J.S} of a
     * left join, read through {@link GroupReadTable}) beside a column of the evaluated table.
     */
    @Test
    void aMergedGroupReadColumnAgrees()
    {
        IDataTable p = RealTables.of("P").str("K", "k1", "k2", "k3", "k4")
                .str("G", "g", "g", "h", "g").build();
        IDataTable j = RealTables.of("J").str("K", "k1", "k2", "k4").str("S", "a", "b", "a")
                .build();
        Rule rule = loadClean(
                ruleJson("Record", matchJ("") + "," + check("K == J.K") + "," + outcome("K")),
                true);
        EvaluationContext ctx = ExecCalls.viewContext(rule, p, exactInventory(p, j), null).build();
        IDataTable table = GroupReadTable.of(ctx, List.of("J.S", "G"));
        assertInstanceOf(GroupReadTable.class, table, "J.S is a merged column");
        for (GroupKeyPolicy policy : POLICIES)
        {
            List<String> legacy = new ArrayList<>();
            for (LegacyGrouping.Group g : LegacyGrouping.groupByPresent(table, List.of("J.S", "G"),
                    policy))
            {
                legacy.add(g.key() + " -> " + g.rows());
            }
            List<String> fresh = new ArrayList<>();
            for (IndexHelper.GroupBlock block : IndexHelper
                    .groupByPresent(table, List.of("J.S", "G"), "differential", policy).blocks())
            {
                fresh.add(block.key() + " -> " + boxed(ExecCalls.rows(block)));
            }
            assertEquals(legacy, fresh, () -> "merged J.S under " + policy);
        }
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


    private static List<Long> boxed(long[] values)
    {
        List<Long> out = new ArrayList<>(values.length);
        for (long v : values)
        {
            out.add(v);
        }
        return out;
    }
}
