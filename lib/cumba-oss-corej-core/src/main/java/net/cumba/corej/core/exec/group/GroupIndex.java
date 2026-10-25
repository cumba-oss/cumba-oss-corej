package net.cumba.corej.core.exec.group;

import java.util.Arrays;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;
import org.jspecify.annotations.Nullable;

/**
 * ⭐ <b>The engine's one grouping index</b> ({@code PLAN-corej-memory-footprint} §2.5, sink D): the
 * partition of a table's rows by the identity of their key components, held as primitive arrays
 * only — a group id per row and the rows of each group in compressed-sparse-row form, about 8 B per
 * row and 4 B per group retained. It replaces the per-group objects the old builders made (a
 * datatable index view, a bit buffer and a {@code long[]} per block, then a {@code GroupBlock}, an
 * {@code int[]}, a {@code GroupKey} and its {@code Object[]} per group, a {@code List<KeyPart>} and
 * a map entry per row for {@code is_unique_set}): with a near-unique key such as CDISC-CG0562's on
 * FT, "per group" was "per row", about 300 B a row.
 *
 * <ul>
 * <li><b>Identity.</b> Two rows share a group exactly when every {@link KeyColumn} says
 * {@link KeyColumn#same}: KeyPart identity after the column's fold — so Long 2 and Double 2.0 group
 * together at every caller (§1.3 item 8).</li>
 * <li><b>Order.</b> Groups are numbered in first-appearance order and each group's rows are
 * ascending — the order the datatable hash index's blocks had, so every caller reads its groups in
 * today's order.</li>
 * <li><b>Excluded rows</b> ({@code include} false — a discarding policy's blank key) belong to no
 * group: {@link #groupOf} answers {@code -1}.</li>
 * <li><b>Build.</b> One pass: open addressing over the group ids, keyed by the row's combined hash,
 * a candidate verified against the group's representative (first) row on every column — so a hash
 * collision can never merge two keys. Transient: the slot table and one hash per group.</li>
 * </ul>
 */
public final class GroupIndex
{

    /** The group of each row, {@code -1} for an excluded row. */
    private final int[] groupOfRow;

    /** CSR offsets: the rows of group {@code g} are {@code rows[start[g] .. start[g + 1])}. */
    private final int[] start;

    /** The rows of every group, ascending inside each group. */
    private final int[] rows;

    private GroupIndex(int[] aGroupOfRow, int[] aStart, int[] aRows)
    {
        groupOfRow = aGroupOfRow;
        start = aStart;
        rows = aRows;
    }


    /**
     * Partitions rows {@code 0 .. n-1} by the identity of their components on {@code columns}. No
     * column: every included row is one group.
     *
     * @param n
     *            the number of rows
     * @param columns
     *            the key columns (absent columns already left out: they partition nothing)
     * @param include
     *            which rows take part, or {@code null} for all
     * @return the index
     */
    public static GroupIndex build(int n, KeyColumn[] columns, @Nullable IntPredicate include)
    {
        return build(n, columns, include, GroupIndex::mix, true);
    }


    /**
     * {@link #build(int, KeyColumn[], IntPredicate)} with the hash mix and the representative-row
     * verification exposed — package-private, for {@code GroupIndexDifferentialTest}'s sabotage
     * control (review M3): a mix that forces every row into one hash chain, with the verification
     * skipped, must merge distinct keys and turn the differential red.
     */
    static GroupIndex build(int n, KeyColumn[] columns, @Nullable IntPredicate include,
            IntUnaryOperator aMix, boolean aVerify)
    {
        int[] groupOfRow = new int[n];
        if (columns.length == 0)
        {
            boolean any = false;
            for (int r = 0; r < n; r++)
            {
                boolean in = include == null || include.test(r);
                groupOfRow[r] = in ? 0 : -1;
                any |= in;
            }
            return finish(groupOfRow, any ? 1 : 0);
        }
        int capacity = 16;
        int[] slots = new int[capacity]; // group id + 1; 0 = empty
        int[] rep = new int[16];
        int[] groupHash = new int[16];
        int groups = 0;
        for (int r = 0; r < n; r++)
        {
            if (include != null && !include.test(r))
            {
                groupOfRow[r] = -1;
                continue;
            }
            int h = aMix.applyAsInt(rowHash(columns, r));
            int mask = capacity - 1;
            int i = h & mask;
            for (;;)
            {
                int s = slots[i];
                if (s == 0)
                {
                    if (groups == rep.length)
                    {
                        rep = Arrays.copyOf(rep, groups * 2);
                        groupHash = Arrays.copyOf(groupHash, groups * 2);
                    }
                    rep[groups] = r;
                    groupHash[groups] = h;
                    slots[i] = groups + 1;
                    groupOfRow[r] = groups;
                    groups++;
                    break;
                }
                int g = s - 1;
                if (groupHash[g] == h && (!aVerify || sameRow(columns, rep[g], r)))
                {
                    groupOfRow[r] = g;
                    break;
                }
                i = (i + 1) & mask;
            }
            if (groups * 2 > capacity)
            {
                capacity *= 2;
                slots = rehash(groupHash, groups, capacity);
            }
        }
        return finish(groupOfRow, groups);
    }


    private static int[] rehash(int[] groupHash, int groups, int capacity)
    {
        int[] slots = new int[capacity];
        int mask = capacity - 1;
        for (int g = 0; g < groups; g++)
        {
            int i = groupHash[g] & mask;
            while (slots[i] != 0)
            {
                i = (i + 1) & mask;
            }
            slots[i] = g + 1;
        }
        return slots;
    }


    private static int rowHash(KeyColumn[] columns, int row)
    {
        int h = 1;
        for (KeyColumn c : columns)
        {
            h = h * 31 + c.hash(row);
        }
        return h;
    }


    private static boolean sameRow(KeyColumn[] columns, int a, int b)
    {
        for (KeyColumn c : columns)
        {
            if (!c.same(a, b))
            {
                return false;
            }
        }
        return true;
    }


    /** A murmur-style finaliser: spreads the combined hash over the slot table's low bits. */
    static int mix(int h)
    {
        int x = h * 0x9E3779B9;
        return x ^ (x >>> 16);
    }


    /** The CSR form of a group-per-row assignment (groups numbered in first-appearance order). */
    private static GroupIndex finish(int[] groupOfRow, int groups)
    {
        int[] start = new int[groups + 1];
        for (int g : groupOfRow)
        {
            if (g >= 0)
            {
                start[g + 1]++;
            }
        }
        for (int g = 0; g < groups; g++)
        {
            start[g + 1] += start[g];
        }
        int[] rows = new int[start[groups]];
        int[] fill = Arrays.copyOf(start, groups);
        for (int r = 0; r < groupOfRow.length; r++)
        {
            int g = groupOfRow[r];
            if (g >= 0)
            {
                rows[fill[g]++] = r;
            }
        }
        return new GroupIndex(groupOfRow, start, rows);
    }


    /** The number of groups. */
    public int groupCount()
    {
        return start.length - 1;
    }


    /**
     * The group of {@code row}.
     *
     * @param row
     *            a row
     * @return the group id, or {@code -1} when the row is in no group
     */
    public int groupOf(int row)
    {
        return groupOfRow[row];
    }


    /**
     * The number of rows of group {@code g}.
     *
     * @param g
     *            a group
     * @return its size
     */
    public int size(int g)
    {
        return start[g + 1] - start[g];
    }


    /**
     * The {@code i}-th row of group {@code g}, ascending.
     *
     * @param g
     *            a group
     * @param i
     *            an index below {@link #size}
     * @return the row
     */
    public int rowAt(int g, int i)
    {
        return rows[start[g] + i];
    }


    /**
     * The representative row of group {@code g}: its first row.
     *
     * @param g
     *            a group
     * @return the row
     */
    public int representative(int g)
    {
        return rows[start[g]];
    }


    /**
     * The rows of group {@code g} as a fresh array, ascending — the adapter for a caller that needs
     * the {@code int[]} form; the index itself never builds one per group.
     *
     * @param g
     *            a group
     * @return a copy of the group's rows
     */
    public int[] rowsOf(int g)
    {
        return Arrays.copyOfRange(rows, start[g], start[g + 1]);
    }

}
