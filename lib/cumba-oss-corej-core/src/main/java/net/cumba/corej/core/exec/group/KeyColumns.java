package net.cumba.corej.core.exec.group;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.corej.core.exec.GroupReadTable;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.impl.merge.KeyCellReader;
import net.cumba.datatable.values.DataValueDouble;
import net.cumba.datatable.values.DataValueLong;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueString;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.GroupKeyPolicy;
import net.cumba.datatable.values.GroupKeyPolicy.KeyPart;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;

/**
 * The {@link KeyColumn}s of a grouping ({@code PLAN-corej-memory-footprint} §2.5): a column read
 * through datatable's {@link KeyCellReader} — resolved <b>once per column</b>, never per row, on
 * the base table under any {@link GroupReadTable} wrapper (the recursive unwrap, review MED-2 /
 * MED-5) — and, for a {@code regex=}-gated column, its folded form.
 *
 * <p>
 * ⚠ The engine's import of {@code cumba-datatable-impl} grows by {@code KeyCellReader} here (review
 * LOW-8): {@code PLAN-datatable-api-for-engine-mq13}'s census must list this site.
 * </p>
 */
public final class KeyColumns
{

    private static final System.Logger LOGGER = System.getLogger(KeyColumns.class.getName());

    private KeyColumns()
    {
    }


    /**
     * The key columns of {@code columns} on {@code table}: one per PRESENT column (an index below
     * zero is an absent column, which partitions nothing and is left out), folded by its pattern
     * where {@code patterns} gives one.
     *
     * @param table
     *            the table the grouping reads
     * @param n
     *            the number of rows the grouping reads (a folded column folds that many)
     * @param columns
     *            column indices of {@code table}, {@code -1} for an absent column
     * @param patterns
     *            the regex fold per column ({@code null} entries: no fold), or {@code null} for
     *            none
     * @param context
     *            a label for the FINE reader-kind log (the function, the rule)
     * @return the key columns, in column order
     */
    public static KeyColumn[] of(IDataTable table, int n, int[] columns,
            @Nullable Pattern @Nullable [] patterns, @Nullable String context)
    {
        List<KeyColumn> out = new ArrayList<>(columns.length);
        List<String> kinds = LOGGER.isLoggable(System.Logger.Level.DEBUG) ? new ArrayList<>()
                : null;
        for (int i = 0; i < columns.length; i++)
        {
            if (columns[i] < 0)
            {
                continue;
            }
            KeyCellReader reader = reader(table, columns[i]);
            Pattern p = patterns == null ? null : patterns[i];
            out.add(p == null ? new ReaderColumn(reader) : folded(reader, n, p));
            if (kinds != null)
            {
                kinds.add(table.getMetaData().getColumn(columns[i]).getName() + "=" + kindOf(reader)
                        + (p == null ? "" : "/folded"));
            }
        }
        if (kinds != null)
        {
            LOGGER.log(System.Logger.Level.DEBUG,
                    "[{0}] group index over {1} rows: {2} (table {3})", context, n, kinds,
                    table.getClass().getSimpleName());
        }
        return out.toArray(KeyColumn[]::new);
    }


    /**
     * Whether a key component of {@code row} is blank under {@code policy} — the existence question
     * a discarding policy asks before a row joins any group.
     *
     * @param columns
     *            the key columns
     * @param row
     *            the row
     * @param policy
     *            the policy
     * @return {@code true} when some component is blank
     */
    public static boolean anyBlank(KeyColumn[] columns, int row, GroupKeyPolicy policy)
    {
        for (KeyColumn c : columns)
        {
            if (c.blank(row, policy))
            {
                return true;
            }
        }
        return false;
    }


    /**
     * The reader of {@code column}, resolved on the base table under any {@link GroupReadTable}
     * wrapper whose column it is — so a wrapped base column still gets the fast reader.
     */
    static KeyCellReader reader(IDataTable table, int column)
    {
        IDataTable t = table;
        while (t instanceof GroupReadTable g)
        {
            IDataTable base = g.baseFor(column);
            if (base == null)
            {
                break;
            }
            t = base;
        }
        return KeyCellReader.of(t, column);
    }


    private static String kindOf(KeyCellReader r)
    {
        return r instanceof KeyCellReader.Direct ? "direct"
                : r instanceof KeyCellReader.Union ? "union" : "slow";
    }


    /** The data value that reads as {@code identity} — for the blankness question only. */
    static IDataValue cellOf(Object identity)
    {
        return switch (identity)
        {
        case MissingValue m -> new DataValueMissing(m);
        case String s -> new DataValueString(s);
        case Long l -> new DataValueLong(l);
        case Double d -> new DataValueDouble(d);
        default -> throw new IllegalStateException("not a key identity: " + identity.getClass());
        };
    }


    /** The text a regex is matched against: the identity's {@code KeyPart.reportingForm()}. */
    static String reportingForm(Object identity)
    {
        return switch (identity)
        {
        case String s -> new KeyPart.Present(s).reportingForm();
        case Long l -> new KeyPart.PresentExactLong(l).reportingForm();
        case Double d -> new KeyPart.PresentNumber(d).reportingForm();
        default -> throw new IllegalStateException(
                "not a present identity: " + identity.getClass());
        };
    }


    /**
     * A {@code regex=}-gated column ({@code record_count} / {@code is_unique_set}): a present
     * cell's component is the regex's first match in its reporting form ({@code ""} when none — a
     * DERIVED text identity, D64g), a blank cell keeps its own identity; folded once per row into a
     * dense id, the folded identities interned per column (the fold collapses: few distinct).
     */
    static KeyColumn folded(KeyCellReader reader, int n, Pattern pattern)
    {
        int[] ids = new int[n];
        Map<Object, Integer> dict = new HashMap<>();
        for (int r = 0; r < n; r++)
        {
            Object raw = reader.read(r);
            Object folded;
            if (raw instanceof MissingValue || "".equals(raw))
            {
                folded = raw;
            }
            else
            {
                Matcher m = pattern.matcher(reportingForm(raw));
                folded = m.find() ? m.group() : "";
            }
            Integer id = dict.get(folded);
            if (id == null)
            {
                id = dict.size();
                dict.put(folded, id);
            }
            ids[r] = id;
        }
        return new FoldedColumn(ids, reader);
    }

    /**
     * A column read through its reader: the component is the cell's key identity. ⭐ MO6 (b) (owner
     * 2026-10-21): on the fast readers (a {@code ColumnCachedDataTable}'s cached column, a
     * {@code UnionDataTable}'s members) a STRING, DOUBLE or LONG component is hashed and compared
     * through the reader's PRIMITIVE read — {@code isMissing(row) ? getMissingValue(row) :
     * getString / getDouble / getLong(row)} — so a grouping pass allocates nothing per cell: no
     * data value, no {@code KeyPart}, no boxed number. Equal primitives are equal identities: a
     * missing keys as its constant, a string as itself ({@code ""} included), a double as
     * {@code numberKeyIdentity} (−0.0 folds to 0.0, a NaN is never present), a long exactly. Any
     * other declared type, and the slow reader (whose primitive reads would each build a data
     * value), compare {@link KeyCellReader#read} identities.
     */
    private static final class ReaderColumn implements KeyColumn
    {

        private final KeyCellReader reader;

        /** The declared type when the primitive path applies, else {@code null}. */
        private final @Nullable DataValueType primitive;

        ReaderColumn(KeyCellReader aReader)
        {
            reader = aReader;
            // the slow reader is never asked its type: it answers every read the allocating way
            DataValueType t = aReader instanceof KeyCellReader.Slow ? null : aReader.type();
            primitive = t == DataValueType.STRING || t == DataValueType.DOUBLE
                    || t == DataValueType.LONG ? t : null;
        }


        @Override
        public int hash(int row)
        {
            DataValueType t = primitive;
            if (t == null)
            {
                return reader.read(row).hashCode();
            }
            if (reader.isMissing(row))
            {
                return reader.getMissingValue(row).hashCode();
            }
            return switch (t)
            {
            case STRING -> reader.getString(row).hashCode();
            case DOUBLE -> Double.hashCode(canonical(reader.getDouble(row)));
            default -> Long.hashCode(reader.getLong(row));
            };
        }


        @Override
        public boolean same(int a, int b)
        {
            DataValueType t = primitive;
            if (t == null)
            {
                return Objects.equals(reader.read(a), reader.read(b));
            }
            boolean ma = reader.isMissing(a);
            if (ma != reader.isMissing(b))
            {
                return false;
            }
            if (ma)
            {
                return reader.getMissingValue(a) == reader.getMissingValue(b);
            }
            return switch (t)
            {
            case STRING -> reader.getString(a).equals(reader.getString(b));
            case DOUBLE -> canonical(reader.getDouble(a)) == canonical(reader.getDouble(b));
            default -> reader.getLong(a) == reader.getLong(b);
            };
        }


        @Override
        public boolean blank(int row, GroupKeyPolicy policy)
        {
            return policy.isBlankKeyComponent(cellOf(reader.read(row)));
        }


        /** {@code numberKeyIdentity}'s fold: −0.0 is 0.0. */
        private static double canonical(double v)
        {
            return v == 0.0 ? 0.0 : v;
        }
    }


    /** A folded column: a dense id per row; blankness asked of the raw cell. */
    private static final class FoldedColumn implements KeyColumn
    {

        private final int[] ids;

        private final KeyCellReader reader;

        FoldedColumn(int[] aIds, KeyCellReader aReader)
        {
            ids = aIds;
            reader = aReader;
        }


        @Override
        public int hash(int row)
        {
            return ids[row];
        }


        @Override
        public boolean same(int a, int b)
        {
            return ids[a] == ids[b];
        }


        @Override
        public boolean blank(int row, GroupKeyPolicy policy)
        {
            return policy.isBlankKeyComponent(cellOf(reader.read(row)));
        }
    }

}
