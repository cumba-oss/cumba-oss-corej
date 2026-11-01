package net.cumba.corej.core.exec.group;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.GroupKeyPolicy;
import net.cumba.datatable.view.UnionDataTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-datatable-api-for-engine-mq13} E13: the key path's reader kinds — the FINE log's
 * {@code direct} / {@code union} / {@code slow} per key column — pinned per fixture, read from the
 * log line {@link KeyColumns#of} writes (so the pin does not depend on how the kind is computed).
 *
 * <p>
 * ⚑ One classification (P0 finding, reconciled at E13): the union reader classifies a union by its
 * members' own reader kinds, recursively, where the engine's former walk called a NESTED union
 * member never slow. They agree on every flat union; a nested union whose members all read slowly
 * is now {@code slow} (it was {@code union}). Performance only —
 * {@link #aNestedUnionOfSlowMembersKeysAsItsCellIdentities} shows the keys are the cells'
 * identities on both paths.
 * </p>
 */
class KeyColumnsKindTest
{

    @Test
    void aColumnCachedTableReadsDirect()
    {
        IDataTable t = GroupingFixtures.adversarial(false);
        assertEquals(List.of("S=direct", "D=direct", "L=direct", "T=direct"),
                kinds(t, "S", "D", "L", "T"));
    }


    @Test
    void aTableWithoutAReaderOfItsOwnReadsSlow()
    {
        assertEquals(List.of("K=slow", "S=slow"), kinds(slowA(), "K", "S"));
    }


    @Test
    void aUnionOfFastMembersReadsUnion_evenForAColumnOneMemberLacks()
    {
        IDataTable union = GroupingFixtures.unionWithAbsentMemberColumn();
        assertEquals(List.of("S=union", "D=union", "L=union", "T=union"),
                kinds(union, "S", "D", "L", "T"));
    }


    @Test
    void aUnionOfSlowMembersReadsSlow()
    {
        IDataTable union = new UnionDataTable("X", slowA(), slowB());
        assertEquals(List.of("K=slow", "S=slow"), kinds(union, "K", "S"));
    }


    /** ⚑ The reconciled case: a nested union of slow members is slow at every depth. */
    @Test
    void aNestedUnionOfSlowMembersReadsSlow()
    {
        assertEquals(List.of("K=slow", "S=slow"), kinds(nestedSlow(), "K", "S"));
    }


    @Test
    void aNestedUnionWithAFastMemberReadsUnion()
    {
        IDataTable nested = new UnionDataTable("N", GroupingFixtures.unionWithAbsentMemberColumn(),
                GroupingFixtures.adversarial(false));
        assertEquals(List.of("S=union", "L=union"), kinds(nested, "S", "L"));
    }


    @Test
    void aFoldedColumnNamesItsReaderKind()
    {
        IDataTable t = GroupingFixtures.adversarial(false);
        int s = t.getMetaData().getColumnIndex("S");
        int d = t.getMetaData().getColumnIndex("D");
        assertEquals(List.of("S=direct/folded", "D=direct"), kinds(t, new int[]
        {
                s, d
        }, new Pattern[]
        {
                Pattern.compile("[a-z]"), null
        }));
    }


    /**
     * Answers do not move with the classification: on the reconciled fixture every key column's
     * {@code same} / {@code hash} / {@code blank} equal what the cells' own identities say —
     * {@code KEEP_MISSING_KEYS.keyIdentity} of the boxed value and {@code isBlankKeyComponent} —
     * for every pair of rows and every policy.
     */
    @Test
    void aNestedUnionOfSlowMembersKeysAsItsCellIdentities()
    {
        IDataTable t = nestedSlow();
        int n = (int) t.getRowCount();
        for (String name : List.of("K", "S"))
        {
            int c = t.getMetaData().getColumnIndex(name);
            KeyColumn key = KeyColumns.of(t, n, new int[]
            {
                    c
            }, null, "kind-test")[0];
            for (int a = 0; a < n; a++)
            {
                Object ia = GroupKeyPolicy.KEEP_MISSING_KEYS.keyIdentity(t.getDataValue(a, c));
                for (GroupKeyPolicy policy : List.of(GroupKeyPolicy.KEEP_MISSING_KEYS,
                        GroupKeyPolicy.DROP_MISSING_KEYS, GroupKeyPolicy.FOLD_BLANK_KEYS,
                        GroupKeyPolicy.COALESCE_COMPONENT))
                {
                    assertEquals(policy.isBlankKeyComponent(t.getDataValue(a, c)),
                            key.blank(a, policy), name + " row " + a + " blank under " + policy);
                }
                for (int b = 0; b < n; b++)
                {
                    Object ib = GroupKeyPolicy.KEEP_MISSING_KEYS.keyIdentity(t.getDataValue(b, c));
                    boolean same = Objects.equals(ia, ib);
                    assertEquals(same, key.same(a, b), name + " rows " + a + "/" + b);
                    if (same)
                    {
                        assertEquals(key.hash(a), key.hash(b), name + " hash " + a + "/" + b);
                    }
                }
            }
        }
    }


    private static IDataTable slowA()
    {
        return MockTable.of().name("XA").col("K", "1", "x", "1", "").col("S", "a", "", "b", "a")
                .build();
    }


    private static IDataTable slowB()
    {
        return MockTable.of().name("XB").col("K", "x", "2").col("S", "", "b").build();
    }


    private static IDataTable nestedSlow()
    {
        IDataTable inner = new UnionDataTable("X", slowA(), slowB());
        IDataTable c = MockTable.of().name("XC").col("K", "2", "", "1").col("S", "a", "c", "")
                .build();
        return new UnionDataTable("N", inner, c);
    }


    private static List<String> kinds(IDataTable table, String... names)
    {
        int[] columns = new int[names.length];
        for (int i = 0; i < names.length; i++)
        {
            columns[i] = table.getMetaData().getColumnIndex(names[i]);
            assertTrue(columns[i] >= 0, () -> "no column in fixture");
        }
        return kinds(table, columns, null);
    }


    /** The kinds {@link KeyColumns#of} logs at FINE for the columns. */
    private static List<String> kinds(IDataTable table, int[] columns,
            @Nullable Pattern @Nullable [] patterns)
    {
        List<LogRecord> records = new ArrayList<>();
        Handler handler = new Handler()
        {

            @Override
            public void publish(LogRecord r)
            {
                records.add(r);
            }


            @Override
            public void flush()
            {
                // nothing buffered
            }


            @Override
            public void close()
            {
                // nothing held
            }
        };
        handler.setLevel(Level.ALL);
        Logger juli = Logger.getLogger(KeyColumns.class.getName());
        Level previous = juli.getLevel();
        juli.addHandler(handler);
        juli.setLevel(Level.ALL);
        try
        {
            KeyColumns.of(table, (int) table.getRowCount(), columns, patterns, "kind-test");
        }
        finally
        {
            juli.removeHandler(handler);
            juli.setLevel(previous);
        }
        assertEquals(1, records.size(), () -> "one FINE line per call: " + records.size());
        Object[] params = records.getFirst().getParameters();
        assertTrue(params != null && params.length > 2 && params[2] instanceof List<?>,
                "the third parameter is the kind list");
        List<String> out = new ArrayList<>();
        for (Object k : (List<?>) params[2])
        {
            out.add(String.valueOf(k));
        }
        return out;
    }
}
