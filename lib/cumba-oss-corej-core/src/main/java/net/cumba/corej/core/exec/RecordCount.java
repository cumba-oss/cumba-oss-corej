package net.cumba.corej.core.exec;

import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import net.cumba.corej.core.exec.group.GroupIndex;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.ArgumentBinder;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.DatasetExpressionCache;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionRegistry;
import net.cumba.corej.core.expr.eval.Parameter;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueLong;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.GroupKey;
import net.cumba.datatable.values.GroupKeyPolicy;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * ⭐ Runbook W6 ({@code PLAN-record-count-function}) — the registry function
 * {@code record_count(domain=, filter=, group=, keep_missings=, regex=)}: how many rows of the
 * target table the filter keeps, per group and broadcast per row of the evaluated dataset (runbook
 * R2) when {@code group=} names columns, one dataset-level count otherwise. The retired
 * {@code RECORD_COUNT} operation and the registry's bare {@code record_count()} fast path are ONE
 * function now (P-Q2): the bare call is the ungrouped, unfiltered branch.
 *
 * <p>
 * The plan is W5's ({@link GroupedAggregate}): the call is read at load by {@link #spec} — its
 * column arguments are <b>names</b>, of the OTHER dataset under {@code domain=} (D10 / D13 Q4 /
 * D14) — and evaluated per execution. It declares <b>no target</b> (runbook R6, RETIRE-both: the
 * operation never read the one 40 corpus sites authored). A count is never missing: a group with no
 * kept row, a row of the evaluated dataset whose key has no group, and an absent {@code domain=}
 * dataset all answer {@code 0} — the retired operation's declared COUNT codomain (Q17-a:
 * <i>"record_count over a dataset that is not in the study counted ZERO"</i>).
 * </p>
 *
 * <p>
 * <b>The ungrouped path forms no groups</b> (D-W6-2, owner: performance first — 247 corpus sites
 * count whole tables): the answer is the row count, or the filter mask's cardinality, as a
 * dataset-level {@link ConstVector} — exactly EC-45 §1.3(3)'s one whole-table block, without the
 * per-row key.
 * </p>
 *
 * <p>
 * <b>The {@code $}-list splice</b> (D-W6-7, the retired executor's {@code expandGroupRefs}): a
 * {@code group=} member such as {@code $TIMING_VARIABLES} resolves at evaluation to the list a
 * dataset-level binding holds and is spliced element by element as column names
 * ({@link ListValueGuard#elements}: the list was born at a guard site, register NNL §1; a blank or
 * absent name partitions nothing, EC-44); a {@code String} is one name; anything else — a scalar, a
 * per-row binding, an unresolvable name — ERRORs the rule instead of silently answering nothing.
 * Because the derived contexts of one execution share the aggregate memo while their variables maps
 * may differ, a spliced call is memoised under the call text PLUS the expanded names (D-W6-8).
 * </p>
 *
 * <p>
 * <b>{@code regex=}</b> (D1, owner 2026-09-28 — declared by the operation and never read):
 * {@code is_unique_set}'s normalisation, verbatim ({@link GroupSemantics#regexColumnPatterns}): a
 * group column whose FIRST non-blank value matches the pattern is grouped by each present value's
 * first match, a non-matching present value by the empty key (the bucket a blank cell occupies), a
 * missing value by its own identity; a column whose sample does not match is left verbatim. The
 * blocks of {@link IndexHelper#groupByPresent} are merged by their normalised key, and the
 * evaluated dataset's rows derive their key the same way, so the two sides agree by construction
 * (CG0562: the binding and the Check's {@code is_unique_set} group the timing window at one
 * granularity).
 * </p>
 */
public final class RecordCount
{

    /** The function name. */
    public static final String NAME = "record_count";

    /** {@code regex=} — the key normalisation pattern (a string literal). */
    public static final String REGEX_PARAMETER = "regex";

    private static final GroupKeyPolicy KEY_POLICY = GroupKeyPolicy.KEEP_MISSING_KEYS;

    private static final IDataValue ZERO = new DataValueLong(0L);

    /**
     * The key a row of the evaluated dataset reads under a dropping {@code keep_missings=false}
     * policy when one of its key components is blank: no block ever carries it (the grouping drops
     * every block with a blank component), so the row finds no group and counts {@code 0}.
     */
    private static final Object NO_GROUP = new Object();

    private RecordCount()
    {
    }


    /**
     * Whether {@code c} is a grouped {@code record_count} call — one that authors {@code group=}
     * (an ungrouped call answers one dataset-level value). An empty {@code group=[]} is no third
     * case: the reader refuses it at load ({@code GroupedAggregate.readGroup}, "must name at least
     * one column"), so a rule carrying one never runs.
     *
     * @param c
     *            a call
     * @return {@code true} for a grouped call
     */
    public static boolean isGrouped(Expr.Call c)
    {
        return c.kwargs().get(GroupedAggregate.GROUP_PARAMETER) != null;
    }

    /**
     * A {@code record_count} call as authored, read at load.
     *
     * @param dataset
     *            the {@code domain=} dataset, or {@code null} for the evaluated dataset
     * @param filter
     *            the boolean filter over the target table's own columns, or {@code null}
     * @param members
     *            the group members — plain column names, and the {@code $} references and computed
     *            expressions spliced at evaluation ({@link GroupSplice.Member})
     * @param policy
     *            the missing-key policy
     * @param regex
     *            the compiled {@code regex=}, or {@code null}
     * @param canonical
     *            the canonical call text (the memo key, plus the expanded names when spliced)
     */
    public record Spec(@Nullable String dataset, @Nullable Expr filter,
            List<GroupSplice.Member> members, GroupKeyPolicy policy, @Nullable Pattern regex,
            String canonical)
    {

        public Spec
        {
            members = List.copyOf(members);
        }


        /**
         * Evaluates the call for this run.
         *
         * @param run
         *            the evaluation run
         * @return the count vector — a {@link ConstVector} when ungrouped, a broadcast per row when
         *         grouped
         */
        public Vector evaluate(EvalRun run)
        {
            return RecordCount.evaluate(this, run);
        }
    }

    // -----------------------------------------------------------------------
    // The strict reader (load time)
    // -----------------------------------------------------------------------

    /**
     * Reads the call at load time, refusing every shape the plan cannot mean (the messages name the
     * spelling the author must use): a positional argument (the binder — the function declares no
     * target), a {@code --} reference under {@code domain=}, a {@code $} reference in
     * {@code filter=} (and under {@code domain=D} a dotted one not qualified by {@code D} — W3c),
     * the retired {@code filter(K="v")} call form, a {@code group=} that is not a list of column /
     * {@code $} references, a non-boolean {@code keep_missings}, a {@code regex=} that is not a
     * string literal or does not compile, an unknown keyword (D19a).
     *
     * @param c
     *            the authored call
     * @return the read
     * @throws ExpressionException
     *             when the call is malformed — the rule's load error, with the reader's own message
     */
    public static Spec spec(Expr.Call c)
    {
        if (!NAME.equals(c.name()))
        {
            throw new ExpressionException("not " + NAME + ": '" + c.name() + "'");
        }
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(NAME);
        if (descriptor == null)
        {
            throw new ExpressionException("no registry function '" + NAME + "'");
        }
        if (!c.args().isEmpty())
        {
            throw new ExpressionException(NAME + " takes no positional argument — it counts rows,"
                    + " never a column: name the column in filter=(…) or group=[…] instead");
        }
        List<@Nullable Expr> bound = ArgumentBinder.bind(descriptor, c);
        List<Parameter> params = descriptor.parameters();
        String dataset = GroupedAggregate.readDataset(NAME,
                GroupedAggregate.slot(bound, params, GroupedAggregate.DOMAIN_PARAMETER));
        Expr filter = GroupedAggregate.readFilter(NAME,
                GroupedAggregate.slot(bound, params, GroupedAggregate.FILTER_PARAMETER), dataset);
        filter = filter == null ? null : GroupedAggregate.stripQualifier(filter, dataset);
        List<GroupSplice.Member> members = GroupedAggregate.readGroup(NAME,
                GroupedAggregate.slot(bound, params, GroupedAggregate.GROUP_PARAMETER), dataset,
                false);
        GroupKeyPolicy policy = GroupedAggregate.readPolicy(NAME,
                GroupedAggregate.slot(bound, params, GroupedAggregate.KEEP_MISSINGS_PARAMETER));
        // regex= with a qualified group= member: the regex normalises VALUES, not columns, so the
        // record side's merged cell is normalised by the pattern its grouped column takes
        // (REG-Q4 QK11, owner 2026-10-09 — it used to be refused at load, D-REGEX).
        Pattern regex = readRegex(GroupedAggregate.slot(bound, params, REGEX_PARAMETER));
        return new Spec(dataset, filter, members, policy, regex, ExpressionPrinter.print(c));
    }


    private static @Nullable Pattern readRegex(@Nullable Expr regex)
    {
        if (regex == null)
        {
            return null;
        }
        if (!(regex instanceof Expr.Lit lit)
                || (lit.kind() != Expr.LitKind.STRING && lit.kind() != Expr.LitKind.REGEX))
        {
            throw new ExpressionException(
                    "`" + REGEX_PARAMETER + "` on `" + NAME + "` must be a string literal");
        }
        String text = String.valueOf(lit.value());
        if (text.isEmpty())
        {
            return null;
        }
        try
        {
            return Pattern.compile(text);
        }
        catch (PatternSyntaxException ex)
        {
            ExpressionException invalid = new ExpressionException("`" + REGEX_PARAMETER + "` on `"
                    + NAME + "` is not a valid regular expression: " + ex.getDescription());
            invalid.initCause(ex);
            throw invalid;
        }
    }

    // -----------------------------------------------------------------------
    // Evaluation
    // -----------------------------------------------------------------------


    private static Vector evaluate(Spec spec, EvalRun run)
    {
        EvaluationContext ctx = run.ctx();
        List<String> names = GroupedAggregate.groupNames(NAME, spec.members(), ctx,
                spec.dataset() != null);
        // D-W6-8: a spliced call keys its memo on the expanded names too — the derived contexts of
        // one execution share the memo, and their variables maps may resolve the $-list
        // differently.
        String memoKey = GroupedAggregate.memoKey(spec.canonical(), spec.members(), names);
        if (names.isEmpty())
        {
            Object memo = ctx.getAggregateMemo().computeIfAbsent(
                    DatasetExpressionCache.keyOf(ctx.getTable(), memoKey, ctx.getDomainPrefix()),
                    () -> countAll(ctx, spec));
            return (Vector) java.util.Objects.requireNonNull(memo, "the memo never stores null");
        }
        return GroupedAggregate.broadcast(run, memoKey,
                () -> countPerGroup(ctx, spec, names, memoKey), _ -> ZERO);
    }


    /**
     * The key inputs of a {@code domain=} grouped {@code record_count} call for
     * {@link GroupKeyPrepass}, or {@code null} when it keys nothing: names that splice to none
     * count the whole table ({@code countAll}), an absent dataset counts nothing (Q17-a) — the
     * exits of {@code evaluate} and {@code countPerGroup}.
     */
    static GroupedAggregate.@Nullable KeyInputs keyInputs(EvaluationContext ctx, Expr.Call c)
    {
        Spec spec = spec(c);
        if (spec.dataset() == null || spec.members().isEmpty())
        {
            return null;
        }
        List<String> names = GroupedAggregate.groupNames(NAME, spec.members(), ctx, true);
        IDataTable table = names.isEmpty() ? null : keyedTable(ctx, spec, names);
        return table == null ? null
                : new GroupedAggregate.KeyInputs(NAME, table, names,
                        GroupedAggregate.memoKey(spec.canonical(), spec.members(), names));
    }


    /** The ungrouped count: the whole target table, or the rows the filter keeps. */
    private static Vector countAll(EvaluationContext ctx, Spec spec)
    {
        IDataTable table = GroupedAggregate.resolveTarget(ctx, spec.dataset());
        if (table == null)
        {
            return ConstVector.of(0L); // Q17-a: an absent dataset counted zero records
        }
        BitSet keep = GroupedAggregate.filterMask(ctx, table, spec.filter(),
                spec.dataset() != null);
        long count = keep == null ? table.getRowCount() : keep.cardinality();
        return ConstVector.of(count);
    }


    /**
     * The structural prelude of the grouped count, shared by {@code countPerGroup} and
     * {@link GroupKeyPrepass}: the target table, or {@code null} for an absent dataset (Q17-a).
     */
    private static @Nullable IDataTable keyedTable(EvaluationContext ctx, Spec spec,
            List<String> names)
    {
        return GroupedAggregate.resolveTarget(ctx, spec.dataset(), names);
    }


    /** The grouped count over the target table: one value per group key. */
    private static GroupedAggregate.Grouped countPerGroup(EvaluationContext ctx, Spec spec,
            List<String> names, String memoKey)
    {
        boolean foreign = spec.dataset() != null;
        IDataTable table = keyedTable(ctx, spec, names);
        if (table == null)
        {
            return new GroupedAggregate.Grouped(Map.of(), DataValueType.LONG, null);
        }
        BitSet keep = GroupedAggregate.filterMask(ctx, table, spec.filter(), foreign);
        // Under domain= the key is the members both sides carry (GroupedAggregate.SidedKey:
        // REG-Q3 / QK14 / QK16); without it every member is a column of the one evaluation table
        // (W3c), read on `table` (GroupReadTable) like any other member.
        GroupedAggregate.SidedKey sided = foreign
                ? GroupedAggregate.decidedSidedKey(ctx, NAME, table, names, memoKey,
                        GroupedAggregate.LOG_WARNING)
                : null;
        List<String> groupedNames = sided != null ? sided.groupedNames() : names;
        if (sided == null)
        {
            return countOwnRows(ctx, spec, table, groupedNames, keep);
        }
        IndexHelper.Grouping grouping = IndexHelper.groupByPresent(table, groupedNames,
                GroupedAggregate.logContext(ctx, NAME), spec.policy());
        Pattern regex = spec.regex();
        boolean normalise = regex != null;
        @Nullable
        Pattern[] patterns = regex != null ? columnPatterns(table, groupedNames, regex)
                : new Pattern[0];
        List<IndexHelper.GroupBlock> blocks = grouping.blocks();
        Map<Object, IDataValue> byKey = new LinkedHashMap<>(Math.max(16, blocks.size() * 2));
        GroupKeyPolicy policy = spec.policy();
        // The key columns resolved once per side, never per row (XCUT PERF 3).
        int[] targetColumns = GroupKeyIdentity.columnIndices(table.getMetaData(), groupedNames);
        Map<Object, long[]> merged = new LinkedHashMap<>();
        IDataValue[] blockCounts = new IDataValue[blocks.size()];
        for (int b = 0; b < blockCounts.length; b++)
        {
            IndexHelper.GroupBlock block = blocks.get(b);
            long count = keep == null ? block.size() : kept(block, keep);
            // One cell per block — no boxed Long beside it (W5/W6 L2).
            blockCounts[b] = new DataValueLong(count);
            if (!normalise)
            {
                Object key = block.key();
                if (byKey.put(key, blockCounts[b]) != null)
                {
                    throw GroupedAggregate.sharedKey(NAME, key);
                }
            }
            else if (block.size() > 0)
            {
                Object key = normalisedKey(table, targetColumns, patterns, policy, block.row(0));
                merged.computeIfAbsent(key, _ -> new long[1])[0] += count;
            }
        }
        GroupedAggregate.RowKey keyer;
        if (normalise)
        {
            merged.forEach((key, count) ->
            {
                if (byKey.put(key, new DataValueLong(count[0])) != null)
                {
                    throw GroupedAggregate.sharedKey(NAME, key);
                }
            });
            // The record side's kept members on its own table (a qualified member's merged
            // column), each normalised by the pattern its grouped column takes (QK11).
            IDataTable recordTable = sided.recordTable();
            int[] recordColumns = sided.recordColumns();
            keyer = (_, _, row) -> normalisedKey(recordTable, recordColumns, patterns, policy, row);
        }
        else
        {
            keyer = sided.keyer();
        }
        // GKI Q2: a Char/Num key pair between the counted table and the evaluated one ERRORs the
        // rule instead of silently matching no row. Once per evaluation, never per row.
        sided.requireCompatible(table);
        return new GroupedAggregate.Grouped(byKey, DataValueType.LONG, keyer);
    }


    /**
     * {@code record_count} over the evaluated dataset's OWN rows (no {@code domain=}) —
     * {@code PLAN-corej-memory-footprint} §2.5, sink D. One {@link GroupIndex} over the group
     * members (absent members partition nothing), folded by {@code regex=} where a member's column
     * is gated: the rows of a group ARE the rows that share the (folded) key, so each row's count
     * is its group's, read by row — no per-group block, key or map entry, no per-row key. Before, a
     * near-unique key (CDISC-CG0562 on FT) built a block, an {@code int[]}, a {@code GroupKey} and
     * two map entries per row, and the regex path re-derived a key per row to look its count up. A
     * discarding policy's row with a blank member, and a row past the counted table, reads
     * {@link #ZERO} as before. Equal counts share one cell.
     */
    private static GroupedAggregate.Grouped countOwnRows(EvaluationContext ctx, Spec spec,
            IDataTable table, List<String> names, @Nullable BitSet keep)
    {
        Pattern regex = spec.regex();
        @Nullable
        Pattern[] patterns = regex != null ? columnPatterns(table, names, regex) : null;
        int[] columns = GroupKeyIdentity.columnIndices(table.getMetaData(), names);
        GroupIndex index = IndexHelper.index(table, columns, patterns, spec.policy(),
                GroupedAggregate.logContext(ctx, NAME));
        int groups = index.groupCount();
        IDataValue[] cellOfGroup = new IDataValue[groups];
        Map<Long, IDataValue> cells = new HashMap<>();
        for (int g = 0; g < groups; g++)
        {
            long count = 0;
            if (keep == null)
            {
                count = index.size(g);
            }
            else
            {
                for (int i = 0, n = index.size(g); i < n; i++)
                {
                    if (keep.get(index.rowAt(g, i)))
                    {
                        count++;
                    }
                }
            }
            cellOfGroup[g] = cells.computeIfAbsent(count, DataValueLong::new);
        }
        int rows = Math.toIntExact(table.getRowCount());
        return GroupedAggregate.Grouped.direct(DataValueType.LONG, groups > 0, row ->
        {
            int g = row < rows ? index.groupOf(row) : -1;
            return g < 0 ? ZERO : cellOfGroup[g];
        });
    }


    private static long kept(IndexHelper.Rows rows, BitSet keep)
    {
        long count = 0;
        int n = rows.size();
        for (int i = 0; i < n; i++)
        {
            if (keep.get(rows.row(i)))
            {
                count++;
            }
        }
        return count;
    }


    /**
     * The per-column normalisation patterns, parallel to {@code names}: {@code is_unique_set}'s
     * gate ({@link GroupSemantics#regexColumnPatterns}) over the columns the table carries, an
     * absent column left {@code null}.
     */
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
        Pattern[] gated = GroupSemantics.regexColumnPatterns(table, ids,
                (int) Math.min(Integer.MAX_VALUE, table.getRowCount()), regex.pattern());
        @Nullable
        Pattern[] out = new Pattern[names.size()];
        for (int i = 0; i < n; i++)
        {
            out[presentAt[i]] = gated[i];
        }
        return out;
    }


    /**
     * A row's key over {@code names} with the per-column normalisation applied: the identity of
     * each component ({@link GroupKeyIdentity#identityKey}'s derivation — an absent column is
     * {@code ""}), except that a component of a normalised column is its first regex match, or the
     * empty key when the present value does not match. A blank or missing component is never
     * normalised (the question is about a value) and keeps its identity — except under a dropping
     * policy ({@code keep_missings=false}), where a blank component makes the whole key
     * {@link #NO_GROUP}: the grouping dropped every block with a blank component, and the empty key
     * a blank cell would take is the bucket a NON-matching present value occupies, so the blank row
     * read that bucket's count (combined review of runbook W2–W8, W5/W6 L1).
     */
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
            // A regex-extracted key is a DERIVED text identity, for numeric components too (the
            // is_unique_set contract, D64g).
            Matcher m = p.matcher(KEY_POLICY.keyPart(cell).reportingForm());
            parts[i] = m.find() ? m.group() : "";
        }
        return n == 1 ? parts[0] : GroupKey.of(parts);
    }
}
