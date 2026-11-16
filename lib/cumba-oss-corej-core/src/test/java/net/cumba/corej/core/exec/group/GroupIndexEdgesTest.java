package net.cumba.corej.core.exec.group;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.function.IntUnaryOperator;
import net.cumba.datatable.values.GroupKeyPolicy;
import org.junit.jupiter.api.Test;

/**
 * Edges of {@link GroupIndex} the reader-independence tests of {@code GroupIndexTest} cannot see:
 * the no-column build with an exclusion, a table that grows the slot table several times (bounded:
 * a broken growth or probe loops forever), the representative of a group not yet created after a
 * growth, and the hash itself — the finaliser's spread of high bits and the combined row hash's
 * cover of every column (observable through the package-private unverified build, the hook
 * {@code GroupIndexTest}'s sabotage control uses).
 */
class GroupIndexEdgesTest
{

    /** A key column over plain ints: hash and identity of the int, never blank. */
    private static final class IntColumn implements KeyColumn
    {

        private final int[] values;

        private final IntUnaryOperator hashOf;

        IntColumn(int[] aValues, IntUnaryOperator aHashOf)
        {
            values = aValues.clone();
            hashOf = aHashOf;
        }


        IntColumn(int... aValues)
        {
            this(aValues, Integer::hashCode);
        }


        @Override
        public int hash(int row)
        {
            return hashOf.applyAsInt(values[row]);
        }


        @Override
        public boolean same(int a, int b)
        {
            return values[a] == values[b];
        }


        @Override
        public boolean blank(int row, GroupKeyPolicy policy)
        {
            return false;
        }
    }

    /**
     * No key column: the included rows are one group and an excluded row joins none; nothing
     * included is no group at all.
     */
    @Test
    void aNoColumnIndexHoldsOnlyTheIncludedRows()
    {
        GroupIndex index = GroupIndex.build(4, new KeyColumn[0], r -> r != 1);
        assertEquals(1, index.groupCount());
        assertArrayEquals(new int[]
        {
                0, 2, 3
        }, index.rowsOf(0));
        assertEquals(-1, index.groupOf(1), "the excluded row is in no group");
        assertEquals(0, index.groupOf(2));
        assertEquals(0, GroupIndex.build(3, new KeyColumn[0], _ -> false).groupCount(),
                "nothing included: no group");
    }


    /**
     * 300 distinct keys, each seen twice and interleaved, grow the slot table from 16 to 1024
     * slots; every key is its own group in first-seen order holding its two rows. Bounded: a slot
     * table that stops growing, shrinks, or a probe that never finds a free slot, loops forever.
     */
    @Test
    void manyKeysGrowTheSlotTableAndKeepTheirOwnGroups()
    {
        int keys = 300;
        int[] values = new int[2 * keys];
        for (int r = 0; r < keys; r++)
        {
            values[r] = r * 7919;
            values[keys + r] = r * 7919;
        }
        GroupIndex index = assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> GroupIndex.build(values.length, new KeyColumn[]
                {
                        new IntColumn(values)
                }, null));
        assertEquals(keys, index.groupCount());
        for (int g = 0; g < keys; g++)
        {
            assertArrayEquals(new int[]
            {
                    g, keys + g
            }, index.rowsOf(g), "group " + g);
            assertEquals(g, index.groupOf(keys + g));
        }
    }


    /**
     * After the slot table grows, a new key whose (equal) hash chain passes every existing group
     * still opens a NEW group — even when its key equals an EXCLUDED row 0's (the default
     * representative of a group that does not exist yet). Every row hashes to 0 here (the column
     * hash -31 cancels the row hash's seed: 31 * 1 - 31), so all groups share one chain.
     */
    @Test
    void aNewKeyAfterAGrowthOpensItsOwnGroup()
    {
        int[] values =
        {
                100, 1, 2, 3, 4, 5, 6, 7, 8, 9, 100
        };
        KeyColumn[] columns =
        {
                new IntColumn(values, _ -> -31)
        };
        GroupIndex index = assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> GroupIndex.build(values.length, columns, r -> r != 0));
        assertEquals(10, index.groupCount(), "nine keys, then key 100 of row 10");
        assertEquals(-1, index.groupOf(0));
        assertEquals(9, index.groupOf(10));
        assertArrayEquals(new int[]
        {
                10
        }, index.rowsOf(9));
    }


    /**
     * The finaliser spreads hashes that differ only in their HIGH bits over the low bits the slot
     * table masks with: 1024 such hashes fill each of 16 slots exactly 64 times.
     */
    @Test
    void theMixSpreadsHighBitsOverTheLowBits()
    {
        int[] buckets = new int[16];
        for (int k = 0; k < 1024; k++)
        {
            buckets[GroupIndex.mix(k << 16) & 15]++;
        }
        for (int b = 0; b < 16; b++)
        {
            assertEquals(64, buckets[b], "slot " + b);
        }
    }


    /**
     * The combined row hash covers every key column, in order: without the verification and with an
     * identity mix (the sabotage hook), keys differing only in their FIRST column still land in
     * distinct groups, so the hash, not only the verification, separates them.
     */
    @Test
    void theRowHashCoversEveryColumn()
    {
        KeyColumn[] columns =
        {
                new IntColumn(0, 1, 2, 0), new IntColumn(5, 5, 5, 5)
        };
        GroupIndex index = GroupIndex.build(4, columns, null, h -> h, false);
        assertEquals(3, index.groupCount());
        assertArrayEquals(new int[]
        {
                0, 1, 2, 0
        }, new int[]
        {
                index.groupOf(0), index.groupOf(1), index.groupOf(2), index.groupOf(3)
        });
    }

}
