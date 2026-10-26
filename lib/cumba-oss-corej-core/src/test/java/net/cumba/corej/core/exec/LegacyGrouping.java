package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.index.DataTableIndexFactory;
import net.cumba.datatable.index.IDataTableIndex;
import net.cumba.datatable.values.GroupKey;
import net.cumba.datatable.values.GroupKeyPolicy;
import net.cumba.datatable.values.GroupKeyPolicy.KeyPart;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.view.IDataTableView;
import org.jspecify.annotations.Nullable;

/**
 * ⚑ <b>The test-scope oracle of {@code PLAN-corej-memory-footprint} phase 3</b> (§1.3 items 2, 7):
 * the engine's grouping BUILDERS as they were before {@code GroupIndex} replaced them, copied
 * verbatim from {@code cumba-corej} {@code 01b63268} — {@code IndexHelper.groupByPresent}'s block
 * construction over the datatable hash index, {@code GroupSemantics.group}, and the per-row
 * regex-folded keys of {@code is_unique_set} ({@code GroupSemantics.uniqueSetViolations} /
 * {@code foldedKey}) and of {@code record_count(regex=)} ({@code RecordCount.normalisedKey}) — so
 * {@code GroupIndexDifferentialTest} compares the two PARTITIONS (ordered row sets + keys). Only
 * the builders: the evaluators are not copied, verdicts are the moved tests' and the corpus
 * snapshot's (item 7 (b)). Self-contained: no call into the replaced code.
 *
 * <p>
 * ⛔ Deleted in a follow-up once the plan is archived and the differential has been green in CI for
 * one release (item 2) — a deleted oracle would make the differential impossible to re-run.
 * </p>
 */
public final class LegacyGrouping
{

    private static final GroupKeyPolicy KEY_POLICY = GroupKeyPolicy.KEEP_MISSING_KEYS;

    private LegacyGrouping()
    {
    }

    /** One legacy group: its identity key (over the full declared list) and its rows. */
    public record Group(Object key, List<Integer> rows)
    {
    }

    /** {@code IndexHelper.groupByPresent}'s groups, verbatim (minus the logging). */
    public static List<Group> groupByPresent(IDataTable table, List<String> groupCols,
            GroupKeyPolicy policy)
    {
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
        List<Group> out = new ArrayList<>();
        if (present.isEmpty())
        {
            if (rowCountL > 0)
            {
                out.add(new Group(GroupKeyIdentity.identityKey(meta, table, groupCols, 0),
                        boxed(allRows(rowCountL))));
            }
            return out;
        }
        IDataTableIndex index = DataTableIndexFactory.createInstance().createIndex(table,
                present.toArray(String[]::new));
        int[] presentIdx = new int[present.size()];
        for (int i = 0; i < present.size(); i++)
        {
            presentIdx[i] = meta.getColumnIndex(present.get(i));
        }
        long blockCount = index.getBlockCount();
        for (long b = 0; b < blockCount; b++)
        {
            IDataTableView block = index.getBlock(b);
            if (!policy.keepMissings() && isBlockKeyMissing(block, table, presentIdx, policy))
            {
                continue;
            }
            out.add(new Group(GroupKeyIdentity.identityKey(meta, table, groupCols,
                    block.getRealRow(table, 0)), boxed(blockRows(block, table))));
        }
        return out;
    }


    /** {@code GroupSemantics.group}, verbatim (minus the logging). */
    public static List<int[]> group(IDataTable table, List<String> keyCols, GroupKeyPolicy policy)
    {
        DataTableMeta meta = table.getMetaData();
        List<String> present = new ArrayList<>(keyCols.size());
        for (String col : keyCols)
        {
            if (col != null && meta.getColumnIndex(col) >= 0)
            {
                present.add(col);
            }
        }
        long rowCount = table.getRowCount();
        if (present.isEmpty())
        {
            return rowCount == 0 ? List.of() : List.of(allRows(rowCount));
        }
        int[] keyIdx = new int[present.size()];
        for (int i = 0; i < present.size(); i++)
        {
            keyIdx[i] = meta.getColumnIndex(present.get(i));
        }
        IDataTableIndex index = DataTableIndexFactory.createInstance().createIndex(table,
                present.toArray(String[]::new));
        List<int[]> groups = new ArrayList<>();
        long blockCount = index.getBlockCount();
        for (long b = 0; b < blockCount; b++)
        {
            IDataTableView block = index.getBlock(b);
            if (!policy.keepMissings() && isBlockKeyMissing(block, table, keyIdx, policy))
            {
                continue;
            }
            groups.add(blockRows(block, table));
        }
        return groups;
    }


    /**
     * The partition {@code GroupSemantics.uniqueSetViolations} forms — rows keyed by
     * {@code foldedKey}, in first-seen order, a discarded row in no group — verbatim key logic.
     */
    public static List<List<Integer>> uniqueSetPartition(IDataTable table,
            List<? extends @Nullable String> keyCols, @Nullable String regex, GroupKeyPolicy policy)
    {
        int rowCount = (int) table.getRowCount();
        int[] keyColIds = keyColumnIds(table, keyCols);
        @Nullable
        Pattern[] colPattern = regexColumnPatterns(table, keyColIds, rowCount, regex);
        Map<List<KeyPart>, List<Integer>> groups = new LinkedHashMap<>();
        for (int r = 0; r < rowCount; r++)
        {
            if (rowKeyDiscarded(table, keyColIds, r, policy))
            {
                continue;
            }
            groups.computeIfAbsent(foldedKey(table, keyColIds, colPattern, r, policy),
                    _ -> new ArrayList<>()).add(r);
        }
        return new ArrayList<>(groups.values());
    }


    /**
     * The partition {@code record_count(regex=)} counts over — every row keyed by
     * {@code RecordCount.normalisedKey} (a {@code NO_GROUP} row in no group), in first-seen order —
     * with the per-column gate of {@code RecordCount.columnPatterns}.
     */
    public static List<List<Integer>> recordCountRegexPartition(IDataTable table,
            List<String> names, Pattern regex, GroupKeyPolicy policy)
    {
        int rowCount = (int) table.getRowCount();
        int[] columns = GroupKeyIdentity.columnIndices(table.getMetaData(), names);
        @Nullable
        Pattern[] patterns = columnPatterns(table, names, regex);
        Map<Object, List<Integer>> groups = new LinkedHashMap<>();
        for (int r = 0; r < rowCount; r++)
        {
            Object key = normalisedKey(table, columns, patterns, policy, r);
            if (key != NO_GROUP)
            {
                groups.computeIfAbsent(key, _ -> new ArrayList<>()).add(r);
            }
        }
        return new ArrayList<>(groups.values());
    }


    /**
     * The identity key of {@code row} over the full declared list — the derivation both sides of
     * the differential name a group by (a bridge to the package-private
     * {@code GroupKeyIdentity.identityKey} for the test in {@code exec.group}).
     */
    public static Object keyAt(IDataTable table, List<String> groupCols, int row)
    {
        return GroupKeyIdentity.identityKey(table.getMetaData(), table, groupCols, row);
    }


    /** The per-column {@code regex=} gate {@code record_count} applies, verbatim. */
    public static @Nullable Pattern[] recordCountPatterns(IDataTable table, List<String> names,
            Pattern regex)
    {
        return columnPatterns(table, names, regex);
    }

    // -----------------------------------------------------------------------
    // verbatim helpers
    // -----------------------------------------------------------------------

    private static final Object NO_GROUP = new Object();

    private static List<Integer> boxed(int[] rows)
    {
        List<Integer> out = new ArrayList<>(rows.length);
        for (int r : rows)
        {
            out.add(r);
        }
        return out;
    }


    private static int[] allRows(long rowCount)
    {
        int n = Math.toIntExact(rowCount);
        int[] rows = new int[n];
        for (int i = 0; i < n; i++)
        {
            rows[i] = i;
        }
        return rows;
    }


    private static int[] blockRows(IDataTableView block, IDataTable table)
    {
        int count = (int) block.getRowCount(table);
        int[] rows = new int[count];
        for (int i = 0; i < count; i++)
        {
            rows[i] = (int) block.getRealRow(table, i);
        }
        return rows;
    }


    private static boolean isBlockKeyMissing(IDataTableView block, IDataTable table,
            int[] keyColIndices, GroupKeyPolicy policy)
    {
        long firstRow = block.getRealRow(table, 0);
        for (int colIdx : keyColIndices)
        {
            IDataValue dv = table.getColumn(colIdx).getDataValue(firstRow);
            if (policy.isBlankKeyComponent(dv))
            {
                return true;
            }
        }
        return false;
    }


    private static int[] keyColumnIds(IDataTable table, List<? extends @Nullable String> keyCols)
    {
        DataTableMeta meta = table.getMetaData();
        int[] keyColIds = new int[keyCols.size()];
        int n = 0;
        for (String col : keyCols)
        {
            int idx = col == null ? -1 : meta.getColumnIndex(col);
            if (idx >= 0)
            {
                keyColIds[n++] = idx;
            }
        }
        return n < keyColIds.length ? java.util.Arrays.copyOf(keyColIds, n) : keyColIds;
    }


    private static boolean rowKeyDiscarded(IDataTable table, int[] keyColIds, long r,
            GroupKeyPolicy policy)
    {
        if (policy.keepMissings())
        {
            return false;
        }
        for (int cid : keyColIds)
        {
            if (policy.isBlankKeyComponent(table.getColumn(cid).getDataValue(r)))
            {
                return true;
            }
        }
        return false;
    }


    private static List<KeyPart> foldedKey(IDataTable table, int[] keyColIds,
            @Nullable Pattern[] colPattern, long r, GroupKeyPolicy policy)
    {
        List<KeyPart> parts = new ArrayList<>(keyColIds.length);
        for (int i = 0; i < keyColIds.length; i++)
        {
            KeyPart v = policy.keyPart(table.getColumn(keyColIds[i]).getDataValue(r));
            Pattern p = colPattern[i];
            if (p != null && v.present())
            {
                Matcher m = p.matcher(v.reportingForm());
                String g = m.find() ? m.group() : "";
                v = g.isEmpty() ? KeyPart.EMPTY : new KeyPart.Present(g);
            }
            parts.add(v);
        }
        return parts;
    }


    /**
     * {@code GroupSemantics.regexColumnPatterns}, verbatim: the regex fold each key column takes,
     * decided on its first non-missing value.
     *
     * @param table
     *            the table
     * @param keyColIds
     *            the key column indices
     * @param rowCount
     *            the rows read
     * @param regex
     *            the {@code regex=} pattern, or {@code null}
     * @return the pattern per column ({@code null}: no fold)
     */
    public static @Nullable Pattern[] regexColumnPatterns(IDataTable table, int[] keyColIds,
            int rowCount, @Nullable String regex)
    {
        Pattern[] out = new Pattern[keyColIds.length];
        if (regex == null || regex.isEmpty())
        {
            return out;
        }
        Pattern p;
        try
        {
            p = Pattern.compile(regex);
        }
        catch (PatternSyntaxException _)
        {
            return out;
        }
        for (int i = 0; i < keyColIds.length; i++)
        {
            IDataTableColumn col = table.getColumn(keyColIds[i]);
            for (int r = 0; r < rowCount; r++)
            {
                KeyPart part = KEY_POLICY.keyPart(col.getDataValue(r));
                if (part.present())
                {
                    if (p.matcher(part.reportingForm()).find())
                    {
                        out[i] = p;
                    }
                    break;
                }
            }
        }
        return out;
    }


    private static @Nullable Pattern[] columnPatterns(IDataTable table, List<String> names,
            Pattern regex)
    {
        DataTableMeta meta = table.getMetaData();
        int[] presentIds = new int[names.size()];
        int[] presentAt = new int[names.size()];
        int n = 0;
        for (int i = 0; i < names.size(); i++)
        {
            int idx = meta.getColumnIndex(names.get(i));
            if (idx >= 0)
            {
                presentIds[n] = idx;
                presentAt[n] = i;
                n++;
            }
        }
        int[] ids = java.util.Arrays.copyOf(presentIds, n);
        @Nullable
        Pattern[] gated = regexColumnPatterns(table, ids,
                (int) Math.min(Integer.MAX_VALUE, table.getRowCount()), regex.pattern());
        @Nullable
        Pattern[] out = new Pattern[names.size()];
        for (int i = 0; i < n; i++)
        {
            out[presentAt[i]] = gated[i];
        }
        return out;
    }


    private static Object normalisedKey(IDataTable table, int[] columns,
            @Nullable Pattern[] patterns, GroupKeyPolicy policy, long row)
    {
        int n = columns.length;
        Object[] parts = new Object[n];
        for (int i = 0; i < n; i++)
        {
            int idx = columns[i];
            if (idx < 0)
            {
                parts[i] = "";
                continue;
            }
            IDataValue cell = table.getColumn(idx).getDataValue(row);
            if (!policy.keepMissings() && policy.isBlankKeyComponent(cell))
            {
                return NO_GROUP;
            }
            Pattern p = patterns[i];
            if (p == null || KEY_POLICY.isBlankKeyComponent(cell))
            {
                parts[i] = KEY_POLICY.keyIdentity(cell);
                continue;
            }
            Matcher m = p.matcher(KEY_POLICY.keyPart(cell).reportingForm());
            parts[i] = m.find() ? m.group() : "";
        }
        return n == 1 ? parts[0] : GroupKey.of(parts);
    }

}
