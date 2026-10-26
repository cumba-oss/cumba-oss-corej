package net.cumba.corej.core.exec.group;

import java.util.List;
import java.util.Random;
import net.cumba.corej.core.exec.GroupReadTable;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.DataTableColumnMeta;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.impl.CachedDataTableColumn;
import net.cumba.datatable.impl.ColumnCachedDataTable;
import net.cumba.datatable.impl.view.UnionDataTable;
import net.cumba.datatable.values.DataValueDouble;
import net.cumba.datatable.values.DataValueLong;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.MissingValue;

/**
 * The adversarial grouping inputs both differentials read ({@code GroupIndexDifferentialTest} over
 * the index, {@code GroupingEntryPointsDifferentialTest} over the production entry points): ±0.0,
 * Long beyond 2^53, every MissingValue marker, {@code ""}, whitespace, datetimes, in factor and
 * array encodings, on the fast reader ({@code ColumnCachedDataTable}), a split-domain union whose
 * member lacks a column, and a {@code GroupReadTable} value column.
 */
public final class GroupingFixtures
{

    /** Every missing marker the generators draw from. */
    public static final MissingValue[] MARKERS =
    {
            MissingValue.MIS, MissingValue.MIS_A, MissingValue.MIS_Z, MissingValue.MIS__,
            MissingValue.MIS_UNKNOWN, MissingValue.MIS_ERROR
    };

    private GroupingFixtures()
    {
    }


    /** Strings, doubles, longs and datetimes with every adversarial value, 64 rows. */

    public static IDataTable adversarial(boolean wide)
    {
        int n = 64;
        Object[] s = new Object[n];
        Object[] d = new Object[n];
        Object[] l = new Object[n];
        Object[] t = new Object[n];
        Object[] strings =
        {
                "A", "", " ", "  ", "a", "A", "B", MissingValue.MIS, MissingValue.MIS_A, "A "
        };
        Object[] doubles =
        {
                0.0, -0.0, 2.0, 2.5, 1e-13, MissingValue.MIS, MissingValue.MIS_Z,
                MissingValue.MIS__, 2.0, 7.0
        };
        Object[] longs =
        {
                2L, 9_007_199_254_740_993L, 9_007_199_254_740_992L, -3L, MissingValue.MIS, 2L,
                MissingValue.MIS_UNKNOWN, 0L
        };
        Object[] times =
        {
                "2024-01-02T10:00", "2024-01-02", "2024-01-03T09:00", "2024-01", "not a date", "",
                MissingValue.MIS, "2024-01-02T23:59"
        };
        for (int r = 0; r < n; r++)
        {
            s[r] = wide ? "W" + (r % 40) : strings[r % strings.length];
            d[r] = wide && r % 2 == 0 ? (double) r : doubles[(r * 7) % doubles.length];
            l[r] = longs[(r * 3) % longs.length];
            t[r] = times[(r * 5) % times.length];
        }
        return table("ADV", new String[]
        {
                "S", "D", "L", "T"
        }, new DataValueType[]
        {
                DataValueType.STRING, DataValueType.DOUBLE, DataValueType.LONG, DataValueType.STRING
        }, s, d, l, t);
    }


    /** A random table of {@code n} rows: strings, doubles (±0.0 among them), longs, datetimes. */
    public static IDataTable random(Random random, int n)
    {
        Object[] s = new Object[n];
        Object[] d = new Object[n];
        Object[] l = new Object[n];
        Object[] t = new Object[n];
        int sCard = 1 + random.nextInt(n);
        for (int r = 0; r < n; r++)
        {
            int k = random.nextInt(sCard);
            s[r] = random.nextInt(9) == 0 ? MARKERS[random.nextInt(MARKERS.length)]
                    : random.nextInt(7) == 0 ? "" : "v" + k;
            d[r] = randomDouble(random);
            l[r] = random.nextInt(10) == 0 ? MissingValue.MIS : (long) random.nextInt(6);
            t[r] = random.nextInt(6) == 0 ? ""
                    : "2024-0" + (1 + random.nextInt(3)) + "-1" + random.nextInt(3)
                            + (random.nextBoolean() ? "T0" + random.nextInt(9) + ":00" : "");
        }
        return table("RND", new String[]
        {
                "S", "D", "L", "T"
        }, new DataValueType[]
        {
                DataValueType.STRING, DataValueType.DOUBLE, DataValueType.LONG, DataValueType.STRING
        }, s, d, l, t);
    }


    /** A one-column DOUBLE table whose cells are added as the given Numbers. */
    public static IDataTable objectColumnTable(String name, Object... cells)
    {
        IDataTable base = table("OBJ", new String[]
        {
                name + "_SRC"
        }, new DataValueType[]
        {
                DataValueType.DOUBLE
        }, cells);
        // a value column carrying the raw Long / Double cells (the mixed-type column of a
        // GroupReadTable value member)
        Vector mixed = ComputedVector.typed(cells.length, DataValueType.DOUBLE,
                r -> cells[r] instanceof Long lv ? new DataValueLong(lv)
                        : new DataValueDouble((Double) cells[r]));
        return GroupReadTable.withValues(base, List.of(name), List.of(mixed), List.of(false));
    }


    /** A {@code ColumnCachedDataTable} (the fast reader) of the given columns. */
    public static IDataTable table(String name, String[] names, DataValueType[] types,
            Object[]... data)
    {
        int cols = names.length;
        int rows = data[0].length;
        CachedDataTableColumn[] columns = new CachedDataTableColumn[cols];
        DataTableColumnMeta[] metas = new DataTableColumnMeta[cols];
        for (int c = 0; c < cols; c++)
        {
            columns[c] = new CachedDataTableColumn(c, types[c]);
            metas[c] = DataTableColumnMeta.builder().index(c).name(names[c]).label(names[c])
                    .type(types[c]).build();
            for (int r = 0; r < rows; r++)
            {
                columns[c].addElement(data[c][r]);
            }
            columns[c].complete();
        }
        DataTableMeta meta = DataTableMeta.builder().name(name).label(name).columns(metas)
                .rowCount(rows).totalRowCount(rows).build();
        return new ColumnCachedDataTable(meta, columns);
    }


    /** A random double cell: a marker, a small integer, ±0.0 or a quarter. */
    private static Object randomDouble(Random random)
    {
        if (random.nextInt(8) == 0)
        {
            return MARKERS[random.nextInt(3)];
        }
        if (random.nextBoolean())
        {
            return (double) random.nextInt(5);
        }
        return random.nextInt(4) == 0 ? -0.0 : random.nextInt(50) / 4.0;
    }


    /**
     * A split-domain union of {@link #adversarial} halves: the second member lacks {@code L}, so
     * its rows read the union's absent default through the union, the first member's through its
     * own fast reader.
     */
    public static IDataTable unionWithAbsentMemberColumn()
    {
        IDataTable all = adversarial(false);
        int half = (int) all.getRowCount() / 2;
        Object[][] first = columns(all, 0, half, "S", "D", "L", "T");
        Object[][] second = columns(all, half, (int) all.getRowCount(), "S", "D", "T");
        IDataTable a = table("ADVA", new String[]
        {
                "S", "D", "L", "T"
        }, new DataValueType[]
        {
                DataValueType.STRING, DataValueType.DOUBLE, DataValueType.LONG, DataValueType.STRING
        }, first);
        IDataTable b = table("ADVB", new String[]
        {
                "S", "D", "T"
        }, new DataValueType[]
        {
                DataValueType.STRING, DataValueType.DOUBLE, DataValueType.STRING
        }, second);
        return new UnionDataTable("ADV", a, b);
    }


    private static Object[][] columns(IDataTable t, int from, int to, String... names)
    {
        Object[][] out = new Object[names.length][to - from];
        for (int c = 0; c < names.length; c++)
        {
            int col = t.getMetaData().getColumnIndex(names[c]);
            for (int r = from; r < to; r++)
            {
                Object v = t.getColumn(col).getValue(r);
                out[c][r - from] = v != null ? v : t.getColumn(col).getDataValue(r).getValue();
            }
        }
        return out;
    }

}
