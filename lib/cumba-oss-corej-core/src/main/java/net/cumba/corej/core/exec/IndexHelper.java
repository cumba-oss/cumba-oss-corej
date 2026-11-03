package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntPredicate;
import java.util.regex.Pattern;
import net.cumba.corej.core.exec.group.GroupIndex;
import net.cumba.corej.core.exec.group.GroupingCounters;
import net.cumba.corej.core.exec.group.KeyColumn;
import net.cumba.corej.core.exec.group.KeyColumns;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.GroupKeyPolicy;
import org.jspecify.annotations.Nullable;

/**
 * The engine's grouping entry points ({@code PLAN-corej-memory-footprint} §2.5, sink D): every
 * grouped reader partitions its rows through one {@link GroupIndex} — the identity partition, in
 * first-appearance order, built from primitive arrays — instead of the datatable hash index's
 * per-block views. {@link #groupByPresent} keeps its {@link Grouping} shape for the readers that
 * consume one block per group; {@link #index} hands the index itself to the readers that need no
 * per-group object at all ({@code record_count}, {@code is_unique_set}).
 *
 * <p>
 * ⚑ <b>The per-block key tripwire is retired</b> (§1.3 item 3). It refused a second block with the
 * key of an earlier one — the shape of the defect {@code PLAN-grouping-key-identity} closed,
 * possible only while the datatable index and the key identity could disagree (Long 2 vs Double 2.0
 * formed two blocks with one identity key, and the rule ERRORed). The grouping now IS the identity,
 * so two groups never share a key; {@code GroupIndexTest} is the guard that replaces the tripwire
 * (memory {@code silent-disarming-guards}: retired by name, never left disarmed) — since the old
 * builders' deletion ({@code PLAN-corej-memory-footprint-followups} unit 6) by reader independence
 * and literal partitions.
 * </p>
 */
final class IndexHelper
{

    private static final System.Logger LOGGER = System.getLogger(IndexHelper.class.getName());

    private IndexHelper()
    {
    }

    /**
     * The rows a grouped evaluator reads: a group's absolute row indices, ascending, read in place
     * — a {@link GroupBlock} over its {@link GroupIndex}, or every row of a table ({@link #all}).
     * Never a copied {@code int[]} ({@code PLAN-corej-memory-footprint} §2.5, review RB7b M2).
     */
    interface Rows
    {

        /**
         * The number of rows.
         *
         * @return the size
         */
        int size();


        /**
         * The {@code i}-th row, ascending.
         *
         * @param i
         *            an index below {@link #size}
         * @return the absolute row index
         */
        int row(int i);


        /**
         * Rows {@code 0 .. n-1}: a whole table, with no array behind it.
         *
         * @param n
         *            the row count
         * @return the rows
         */
        static Rows all(int n)
        {
            return new AllRows(n);
        }
    }


    /** Rows {@code 0 .. n-1} ({@link Rows#all}). */
    private record AllRows(int size) implements Rows
    {

        @Override
        public int row(int i)
        {
            return i;
        }
    }


    /**
     * One group produced by {@link #groupByPresent}: a VIEW of group {@code g} of the grouping's
     * {@link GroupIndex} ({@code PLAN-corej-memory-footprint} §2.5, review RB7b M2) — its rows are
     * the index's own, read in place, and its key is derived when asked, never stored: the
     * {@link GroupKeyIdentity#identityKey identity key} of the group's representative (first) row
     * over the <b>full declared</b> column list, so an absent column contributes {@code ""} exactly
     * as it does on the per-row lookup side. The whole-table group of an all-absent declared list
     * views rows {@code 0 .. n-1} the same way, with no index behind it. Instances are never
     * compared or hashed.
     */
    static final class GroupBlock implements Rows
    {

        private final Source source;

        /** The group in {@code source.index}; {@code -1} for the whole-table group. */
        private final int group;

        private GroupBlock(Source aSource, int aGroup)
        {
            source = aSource;
            group = aGroup;
        }


        /**
         * The group key, in the identity encoding every grouped reader shares
         * ({@link GroupKeyIdentity#identityKey}), derived from the representative row on each call.
         */
        Object key()
        {
            GroupIndex index = source.index();
            int representative = index == null ? 0 : index.representative(group);
            return GroupKeyIdentity.identityKey(source.table().getMetaData(), source.table(),
                    source.declared(), representative);
        }


        @Override
        public int size()
        {
            GroupIndex index = source.index();
            return index == null ? source.rowCount() : index.size(group);
        }


        @Override
        public int row(int i)
        {
            GroupIndex index = source.index();
            return index == null ? i : index.rowAt(group, i);
        }
    }


    /**
     * What every block of one grouping views: the table, the full declared column list (the key's
     * columns), the index over the present ones ({@code null}: one whole-table group of
     * {@code rowCount} rows, or none for an empty table).
     */
    private record Source(IDataTable table, List<String> declared, @Nullable GroupIndex index,
            int rowCount)
    {
    }


    /** The blocks of a grouping as a list of views, one built per {@link #get}. */
    private static final class Blocks extends java.util.AbstractList<GroupBlock>
            implements
            java.util.RandomAccess
    {

        private final Source source;

        private final int size;

        Blocks(Source aSource)
        {
            source = aSource;
            GroupIndex index = aSource.index();
            size = index != null ? index.groupCount() : aSource.rowCount() == 0 ? 0 : 1;
        }


        @Override
        public GroupBlock get(int b)
        {
            java.util.Objects.checkIndex(b, size);
            return new GroupBlock(source, source.index() == null ? -1 : b);
        }


        @Override
        public int size()
        {
            return size;
        }
    }


    /**
     * The outcome of {@link #groupByPresent}: which of the declared group columns actually exist on
     * the table, and the resulting groups.
     *
     * @param declared
     *            the group columns the operation asked for
     * @param present
     *            the subset that exists on the table — the columns the index was built over
     * @param blocks
     *            the groups in first-appearance order, each a view of its group in the index (a
     *            single whole-table group when {@code present} is empty); a block is built on each
     *            {@code get}, so a caller reads a block once per pass
     */
    record Grouping(List<String> declared, List<String> present, List<GroupBlock> blocks)
    {

        /**
         * The declared columns that are absent from the table and were therefore ignored.
         */
        List<String> dropped()
        {
            if (present.size() == declared.size())
            {
                return List.of();
            }
            List<String> out = new ArrayList<>(declared);
            out.removeAll(present);
            return out;
        }
    }

    /**
     * EC-44 — partition {@code table} by {@code groupCols}, <b>ignoring the columns that are absent
     * from the table</b>.
     *
     * <p>
     * The contract: <em>an absent column cannot differentiate any row from any other, so every row
     * is homogeneous with respect to that key and it partitions nothing.</em> Dropping it is
     * therefore exact, not an approximation — and when <b>no</b> declared column is present the
     * whole table is one group, mirroring {@code RuleRunner.executeGrouped} (a pandas
     * {@code groupby} of an empty key list) and the fork's {@code actions.py} fallback. The
     * alternative — the pre-EC-44 all-or-nothing {@code createIndex} — silently produced a
     * {@code null} operation result, and the rule then reported SUCCESS with no findings on every
     * study that simply did not collect an optional grouping variable.
     * </p>
     *
     * <p>
     * <b>Missingness is not absence</b> and is deliberately untouched: a <em>missing value</em> in
     * a column that <em>exists</em> is a key that is unknown relative to known peers, and the
     * callers' existing handling of that (a {@code ""} key here, a discarding policy's blank key
     * component in no group, {@link #index}) still applies to the surviving columns.
     * </p>
     *
     * <p>
     * Keys are built over the <b>full declared</b> {@code groupCols} by the one derivation the
     * lookup uses ({@link GroupKeyIdentity#identityKey}), so they stay compatible with the per-row
     * lookups of the grouped functions: both sides key an absent column as {@code ""}.
     * </p>
     *
     * <p>
     * <b>Not every unknown name is an absent column.</b> An entry still carrying the {@code $}
     * sigil is a binding reference that the group splice could not expand into column names — a
     * resolution failure in the rule's operation chain, not a fact about the study's data. Silently
     * widening the grouping there would let a broken chain produce dataset-wide aggregates, so this
     * returns {@code null} and the caller degrades exactly as it did before EC-44.
     * </p>
     *
     * <p>
     * Under {@link GroupKeyPolicy#KEEP_MISSING_KEYS} — the shipped behaviour of every
     * {@code Operations[].group:} evaluator (the one operator that discarded a blank key,
     * {@code is_last_in_group}, is a registry function since wave 1 and still does, through
     * {@code GroupSemantics.group} in {@code GroupedPredicates}) — a blank key component keys under
     * its own identity ({@code ""} for an empty cell, the {@code MissingValue} constant for a
     * genuine missing — {@code W38-A1} / Fix #249) and the group is still formed. With
     * {@link GroupKeyPolicy#keepMissings()} {@code false} a row whose key carries a blank component
     * joins no group instead, which is what lets the {@code group:} surface answer an authored
     * {@code keep_missings: false} — the half of the fold/discard asymmetry that lives here.
     * </p>
     *
     * @param table
     *            the dataset to partition
     * @param groupCols
     *            the declared group columns (already {@code --}-resolved and {@code $}-expanded by
     *            the grouped functions). May be <b>empty</b> (EC-45 §1.3(3)): a grouping with no
     *            {@code group:} at all is the dataset-wide reading, which falls into the same
     *            "nothing survives" branch as an all-absent list and yields one whole-table block
     * @param context
     *            an optional label for the INFO log emitted when columns are dropped (the operation
     *            id, prefixed with the rule id when known)
     * @param policy
     *            the grouping-key policy
     * @return the grouping, empty only for an empty table
     * @throws IllegalStateException
     *             when a group entry is an unexpanded {@code $}-reference: every reader splices or
     *             refuses those before grouping, so reaching it is an engine defect (CJ-2 C50)
     */
    static Grouping groupByPresent(IDataTable table, List<String> groupCols,
            @Nullable String context, GroupKeyPolicy policy)
    {
        for (String col : groupCols)
        {
            if (col != null && col.startsWith("$"))
            {
                throw new IllegalStateException(
                        "unexpanded $-reference " + col + " in a group list reached the grouper");
            }
        }
        DataTableMeta meta = table.getMetaData();
        List<String> present = new ArrayList<>(groupCols.size());
        for (String col : groupCols)
        {
            if (col != null && meta.getColumnIndex(col) >= 0)
            {
                present.add(col);
            }
        }
        long rowCountL = table.getRowCount();
        Grouping grouping;
        if (present.isEmpty())
        {
            // Every declared column is absent ⇒ no row is distinguishable from any other ⇒ one
            // group over the whole table. Its key is exactly what the lookup computes for any row
            // of a table carrying none of the columns — the same derivation, so it cannot differ:
            // one "" component per declared column, i.e. GroupKey.of("" ×k). ⚠ H1 of
            // PLAN-grouping-key-identity: this branch used to build the TEXT key "\0" separately;
            // with the lookup keyed by identity that key would miss every row once k >= 2
            // (record_count reading 0 instead of N), so it goes through the one derivation.
            List<String> declared = List.copyOf(groupCols);
            grouping = new Grouping(declared, List.of(),
                    new Blocks(new Source(table, declared, null, Math.toIntExact(rowCountL))));
        }
        else
        {
            int[] presentIdx = new int[present.size()];
            for (int i = 0; i < present.size(); i++)
            {
                presentIdx[i] = meta.getColumnIndex(present.get(i));
            }
            GroupIndex index = index(table, presentIdx, null, policy, context);
            // Each block views its group in the index and names it by its representative (first)
            // row's key over the FULL declared list (an absent column contributes ""): the
            // derivation the per-row lookups apply — derived when a caller asks, never stored
            List<String> declared = List.copyOf(groupCols);
            grouping = new Grouping(declared, List.copyOf(present),
                    new Blocks(new Source(table, declared, index, Math.toIntExact(rowCountL))));
        }
        logDropped(grouping, context);
        return grouping;
    }


    private static void logDropped(Grouping grouping, @Nullable String context)
    {
        List<String> dropped = grouping.dropped();
        if (dropped.isEmpty() || !LOGGER.isLoggable(System.Logger.Level.INFO))
        {
            return;
        }
        LOGGER.log(System.Logger.Level.INFO,
                "[{0}] group column(s) {1} absent from the dataset — ignored for grouping; "
                        + "grouping by {2}",
                context != null ? context : "?", dropped,
                grouping.present().isEmpty() ? "the whole dataset (one group)"
                        : grouping.present());
    }


    /**
     * The grouping index of {@code table} over {@code columns} ({@code PLAN-corej-memory-footprint}
     * §2.5): the identity partition of its rows, a discarding policy's rows with a blank key
     * component in no group. ⚑ <b>Existence vs naming:</b> a row is excluded on the blankness of
     * its RAW cells under {@code policy} (the question {@code isBlockKeyMissing} asked of a block's
     * first row — exact per row, because blankness is a function of the component's identity); a
     * kept group is NAMED by its representative row's identity key elsewhere
     * ({@link GroupKeyIdentity#identityKey}).
     *
     * @param table
     *            the table to partition
     * @param columns
     *            column indices of {@code table}, {@code -1} for an absent column (it partitions
     *            nothing)
     * @param patterns
     *            the {@code regex=} fold per column ({@code null} entries: none), or {@code null}
     * @param policy
     *            the caller's policy: only {@link GroupKeyPolicy#keepMissings()} and its blankness
     *            are read
     * @param context
     *            a label for the FINE reader log
     * @return the index
     */
    static GroupIndex index(IDataTable table, int[] columns,
            @Nullable Pattern @Nullable [] patterns, GroupKeyPolicy policy,
            @Nullable String context)
    {
        int n = Math.toIntExact(table.getRowCount());
        long start = GroupingCounters.start();
        KeyColumn[] keys = KeyColumns.of(table, n, columns, patterns, context);
        IntPredicate include = policy.keepMissings() ? null
                : r -> !KeyColumns.anyBlank(keys, r, policy);
        GroupIndex index = GroupIndex.build(n, keys, include);
        if (start != 0)
        {
            // only when the instrument is on: the policy label is a string concatenation, and this
            // is the engine's hot path (no allocation while the instrument is off)
            GroupingCounters.built(start, table, columns, patterns,
                    policy.keepMissings() + "/" + policy.blankness());
        }
        return index;
    }


    /**
     * Resolve column names to column indices. Returns {@code null} if any column is not found in
     * the table metadata.
     */
    static int @Nullable [] resolveColumnIndices(DataTableMeta meta, List<String> colNames)
    {
        int[] indices = new int[colNames.size()];
        for (int i = 0; i < colNames.size(); i++)
        {
            int idx = meta.getColumnIndex(colNames.get(i));
            if (idx < 0)
            {
                return null;
            }
            indices[i] = idx;
        }
        return indices;
    }
}
