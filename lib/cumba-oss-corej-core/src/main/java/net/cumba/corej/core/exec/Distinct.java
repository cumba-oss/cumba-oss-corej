package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.ArgumentBinder;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.DatasetExpressionCache;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionRegistry;
import net.cumba.corej.core.expr.eval.Parameter;
import net.cumba.corej.core.expr.eval.Primitives;
import net.cumba.corej.core.expr.eval.TypedValue;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.GroupKeyPolicy;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;

/**
 * ⭐ Runbook W7 ({@code PLAN-distinct-function}) — the registry function
 * {@code distinct(name, domain=, filter=, group=, keep_missings=)}, the one KEEP-both callable of
 * the programme (runbook R6): its sole positional target is either a <b>column</b>, answering the
 * set of the column's distinct present values, or a <b>list of columns</b>, answering the set of
 * the distinct row tuples over those columns. One name, two result shapes (the audit's W7 row).
 *
 * <p>
 * The plan is W5's ({@link GroupedAggregate}): the call is read at load by {@link #spec} — its
 * column arguments are <b>names</b>, of the OTHER dataset under {@code domain=} (D10 / D13 Q4 /
 * D14) — and evaluated per execution. The answers are W0's list shape ({@code
 * PLAN-binding-expressions} §4.1, option 2): ungrouped, ONE dataset-level {@code List} inside a
 * {@link ConstVector}; grouped (a column target only), each row of the evaluated dataset its
 * group's {@code List} as the cell of an untyped {@link ComputedVector} — the shape every consumer
 * already reads for a compiled list binding ({@code ExprCompiler.boundMembership},
 * {@code Primitives.substring}'s collection arm, {@code contains_all}, {@code minus},
 * {@code upper}). No per-row result object leaves this function (runbook R2).
 * </p>
 *
 * <p>
 * <b>The value set</b> ({@code SVY OQ7}, owner 2026-10-16;
 * {@code PLAN-value-semantics-ruled-unbuilt} VS2) keeps every value of the kept rows, as the tuple
 * set does: a present character cell as its text ({@code getValueAsString()}), a present numeric
 * cell as its exact value ({@link Primitives.NumberMember}: keyed as a {@code GroupKey} keys it —
 * exact, {@code ±0} one key, rendered as its text; {@code PLAN-in-cell-member-exact-value} P1b,
 * CM-1 (b′), owner 2026-11-03 / 2026-11-05), a blank cell as {@code ""} (a value is a value, D34
 * #1), a missing cell as its {@link Primitives.MissingMember} (D11 / D34 #5-2), in first-seen row
 * order — so one column answers the same whether it is spelled {@code distinct(X)} or
 * {@code distinct([X])}. A rule whose authority counts VALUES declares the exception itself
 * ({@code filter=(not empty(X))}, GMK §4 pt 2). Until 2026-10-25 the set dropped both, the retired
 * executor's {@code evalDistinct} carried verbatim (D-W7-2). <b>The tuple set</b> is the retired
 * {@code evalDistinctTuples}, verbatim (D-W7-3; {@code PLAN-member-set-identity-hardening}): one
 * unmodifiable {@code List} of components per distinct kept row, in list order — a present
 * character cell as its text, a present numeric cell as its {@link Primitives.NumberMember} (its
 * exact value, P1b), a missing cell as its {@link Primitives.MissingMember} (D11 / D34 #5-2, never
 * {@code ""} nor {@code "."}), an ABSENT column as the NVE constant of its type's default
 * ({@code ""} for character, {@code MIS} for a column the rule expects numeric), and an
 * {@code IDVARVAL} component as its SUPP-- / RELREC join token
 * ({@link net.cumba.datatable.merge.JoinToken#normalize}, numeric — review H1 of 2026-08-19; the
 * datatable's one rule since T1 of {@code PLAN-merged-evaluation-table}, the token the merged
 * view's SUPP / RELREC matching compares; a character token whatever the column's type) — exactly
 * the components the {@code tuple(…)} probe side builds, so a row tuple and a reference tuple
 * compare {@link List#equals List-equal}. A numeric probe component never meets the character
 * {@code IDVARVAL} token (char ≠ num, {@code D4-R1}): the rule converts it, {@code str(AESEQ)}
 * (owner 2026-11-05).
 * </p>
 *
 * <p>
 * A set is never missing (EC-45's SET codomain, Q17-a): an absent {@code domain=} dataset, a filter
 * that keeps no row and a row of the evaluated dataset whose key has no group answer the <b>empty
 * list</b> — so {@code X not in $s} fires and {@code X in $s} does not, as the operation always
 * answered. An <b>absent target column</b> is a constant column of its NVE default (TR §E, VS-Q2
 * (b), owner 2026-10-24): over any kept row its one member is {@code ""} for character and the
 * {@code MissingMember} of {@code MIS} for a column the rule expects numeric, exactly as the tuple
 * set's absent component. A target <em>expression</em> the compiler cannot serve (no value vector)
 * contributes no member — an engine limit, not a value. The dataset-level answer and the grouped
 * block map are memoised for the execution under the canonical call text (the aggregate memo, W5;
 * no {@code $} member is admitted in {@code group=}, so the text is the whole key).
 * </p>
 */
public final class Distinct
{

    /** The function name. */
    public static final String NAME = "distinct";

    /** The empty answer — one instance, so a run of rows without a group folds to one set. */
    private static final List<Object> EMPTY = List.of();

    /** The column whose contract is the SUPP-- / RELREC join-token contract. */
    private static final String JOIN_TOKEN_COLUMN = "IDVARVAL";

    private Distinct()
    {
    }


    /**
     * Whether {@code c} is a grouped {@code distinct} call — one that authors {@code group=} (an
     * ungrouped call answers one dataset-level list). An empty {@code group=[]} is no third case:
     * the reader refuses it at load ({@code GroupedAggregate.readGroup}, "must name at least one
     * column"), so a rule carrying one never runs.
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
     * A {@code distinct} call as authored, read at load.
     *
     * @param target
     *            the column target — a column reference or a VALUE expression over the target table
     *            — or {@code null} for the tuple shape
     * @param tupleColumns
     *            the tuple shape's column names, or {@code null} for the column shape
     * @param dataset
     *            the {@code domain=} dataset, or {@code null} for the evaluated dataset
     * @param filter
     *            the boolean filter over the target table's own columns, or {@code null}
     * @param members
     *            the {@code group=} members: plain names, and the {@code $} or computed members
     *            spliced at evaluation ({@link GroupSplice.Member}, W1a BS2b); empty for an
     *            ungrouped call
     * @param policy
     *            the missing-key policy
     * @param canonical
     *            the canonical call text (the memo key)
     */
    public record Spec(@Nullable Expr target, @Nullable List<String> tupleColumns,
            @Nullable String dataset, @Nullable Expr filter, List<GroupSplice.Member> members,
            GroupKeyPolicy policy, String canonical)
    {

        public Spec
        {
            members = List.copyOf(members);
            tupleColumns = tupleColumns == null ? null : List.copyOf(tupleColumns);
        }


        /** Whether this is the tuple shape (a list target). */
        public boolean isTuple()
        {
            return tupleColumns != null;
        }


        /**
         * Evaluates the call for this run.
         *
         * @param run
         *            the evaluation run
         * @return the list vector — a {@link ConstVector} when ungrouped, a per-row vector of lists
         *         when grouped
         */
        public Vector evaluate(EvalRun run)
        {
            return Distinct.evaluate(this, run);
        }
    }

    // -----------------------------------------------------------------------
    // The strict reader (load time)
    // -----------------------------------------------------------------------

    /**
     * Reads the call at load time, refusing every shape the plan cannot mean (the messages name the
     * spelling the author must use): no target or a second positional (the binder); a string
     * literal target (R1); a list target holding anything but column references; a {@code group=}
     * beside a list target (the operation ignored it silently — P-Q8); {@code keep_missings}
     * without {@code group=}; a {@code --} reference under {@code domain=}; a {@code $} reference
     * anywhere but as a spliced {@code group=} member (W1a BS2b,
     * {@code GroupedAggregate.readGroup}), and under {@code domain=D} a dotted reference whose
     * qualifier is not {@code D} (W3c: without {@code domain=} a dotted name is a merged column of
     * the one evaluation table, under {@code domain=D} a {@code D.X} is D's own {@code X}); the
     * retired {@code filter(K="v")} call form; an unknown keyword (D19a).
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
        // W5/W6 M1's shape on distinct: a positional domain= would bind (D9) while every load-time
        // reader reads the keyword only.
        GroupedAggregate.rejectPositionalAfterTarget(NAME, c,
                "domain=, filter=, group= and keep_missings=");
        List<@Nullable Expr> bound = ArgumentBinder.bind(descriptor, c);
        List<Parameter> params = descriptor.parameters();
        Expr targetArg = GroupedAggregate.slot(bound, params, GroupedAggregate.NAME_PARAMETER);
        String dataset = GroupedAggregate.readDataset(NAME,
                GroupedAggregate.slot(bound, params, GroupedAggregate.DOMAIN_PARAMETER));
        boolean foreign = dataset != null;
        Expr target = null;
        List<String> tupleColumns = null;
        if (targetArg == null)
        {
            throw new ExpressionException(NAME
                    + " requires its target: the column whose distinct values are collected, or a"
                    + " list of columns whose distinct row tuples are");
        }
        if (targetArg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
        {
            tupleColumns = readTupleColumns(lit, dataset);
        }
        else
        {
            target = GroupedAggregate
                    .stripQualifier(GroupedAggregate.readTarget(NAME, targetArg, dataset), dataset);
        }
        Expr filter = GroupedAggregate.readFilter(NAME,
                GroupedAggregate.slot(bound, params, GroupedAggregate.FILTER_PARAMETER), dataset);
        filter = filter == null ? null : GroupedAggregate.stripQualifier(filter, dataset);
        List<GroupSplice.Member> members = GroupedAggregate.readGroup(NAME,
                GroupedAggregate.slot(bound, params, GroupedAggregate.GROUP_PARAMETER), dataset,
                false);
        if (tupleColumns != null && !members.isEmpty())
        {
            throw new ExpressionException(NAME + "([…]) answers the distinct row tuples of the"
                    + " whole " + (foreign ? "domain" : "dataset")
                    + " and takes no group=: collect one column per group, or add the group"
                    + " columns to the list");
        }
        Expr keepMissings = GroupedAggregate.slot(bound, params,
                GroupedAggregate.KEEP_MISSINGS_PARAMETER);
        if (keepMissings != null && members.isEmpty())
        {
            throw new ExpressionException("`" + GroupedAggregate.KEEP_MISSINGS_PARAMETER + "` on `"
                    + NAME + "` requires a non-empty `" + GroupedAggregate.GROUP_PARAMETER
                    + "=`; with no grouping key it would have no effect");
        }
        GroupKeyPolicy policy = GroupedAggregate.readPolicy(NAME, keepMissings);
        return new Spec(target, tupleColumns, dataset, filter, members, policy,
                ExpressionPrinter.print(c));
    }


    /** The tuple shape's columns: a non-empty list of bare column references. */
    private static List<String> readTupleColumns(Expr.Lit lit, @Nullable String dataset)
    {
        List<String> out = new ArrayList<>();
        if (lit.value() instanceof List<?> items)
        {
            for (Object item : items)
            {
                if (!(item instanceof Expr e))
                {
                    throw new ExpressionException("argument '" + GroupedAggregate.NAME_PARAMETER
                            + "' of '" + NAME + "' must be a list of column references");
                }
                out.add(GroupedAggregate.columnName(NAME, GroupedAggregate.NAME_PARAMETER, e,
                        dataset));
            }
        }
        if (out.isEmpty())
        {
            throw new ExpressionException(NAME + "([]) names no column: list the columns whose"
                    + " distinct row tuples are collected");
        }
        return out;
    }

    // -----------------------------------------------------------------------
    // Evaluation
    // -----------------------------------------------------------------------


    private static Vector evaluate(Spec spec, EvalRun run)
    {
        EvaluationContext ctx = run.ctx();
        IDataTable primary = ctx.getTable();
        if (!keyed(spec))
        {
            Object memo = ctx.getAggregateMemo().computeIfAbsent(
                    DatasetExpressionCache.keyOf(primary, spec.canonical(), ctx.getDomainPrefix()),
                    () -> datasetLevel(ctx, spec));
            return (Vector) java.util.Objects.requireNonNull(memo, "the memo never stores null");
        }
        // W1a BS2b: a spliced group= resolves its names on this context and keys the memo on them
        // (D-W6-8), as record_count does.
        List<String> names = GroupedAggregate.groupNames(NAME, spec.members(), ctx,
                spec.dataset() != null);
        String memoKey = GroupedAggregate.memoKey(spec.canonical(), spec.members(), names);
        Object memo = ctx.getAggregateMemo().computeIfAbsent(
                DatasetExpressionCache.keyOf(primary, memoKey, ctx.getDomainPrefix()),
                () -> perGroup(ctx, spec, names, memoKey));
        GroupedAggregate.KeyedLists lists = (GroupedAggregate.KeyedLists) java.util.Objects
                .requireNonNull(memo, "the memo never stores null");
        Map<Object, List<Object>> byKey = lists.byKey();
        // Under domain= the grouping decided its SidedKey (REG-Q3 / QK14 / QK16) inside the memo,
        // before forming any group, and carries the record side's keyer.
        GroupedAggregate.RowKey keyer = lists.keyer();
        if (byKey.isEmpty())
        {
            // One answer for every row (XCUT PERF 2): the constant, not a per-row carrier.
            return ConstVector.of(EMPTY, () -> NAME);
        }
        // The one key derivation both sides use (GroupKeyIdentity.identityKey): the block side
        // keyed the target table's groups by it, the evaluated dataset's rows read theirs by it —
        // over the key columns resolved once, never per row (XCUT PERF 3).
        if (keyer != null)
        {
            DataTableMeta meta = primary.getMetaData();
            return new ComputedVector(run.rowCount(), DataValueType.STRING,
                    row -> byKey.getOrDefault(keyer.of(meta, primary, row), EMPTY));
        }
        // Without domain= the row's key is read on the evaluated rows' one table, where a merged
        // member (a qualified J.X, a SUPP qualifier) is a column too (W3c) — the very table the
        // blocks were keyed on.
        IDataTable keyTable = GroupReadTable.of(ctx, names);
        int[] keyColumns = GroupKeyIdentity.columnIndices(keyTable.getMetaData(), names);
        return new ComputedVector(run.rowCount(), DataValueType.STRING, row -> byKey
                .getOrDefault(GroupKeyIdentity.identityKey(keyTable, keyColumns, row), EMPTY));
    }


    /** The ungrouped answer: the value set or the tuple set over the whole target table. */
    private static Vector datasetLevel(EvaluationContext ctx, Spec spec)
    {
        boolean foreign = spec.dataset() != null;
        List<String> columns = spec.isTuple()
                ? GroupedAggregate
                        .resolvePrefixes(java.util.Objects.requireNonNull(spec.tupleColumns()), ctx)
                : List.of();
        IDataTable table = GroupedAggregate.resolveTarget(ctx, spec.dataset(),
                spec.isTuple() ? columns : GroupedAggregate.targetNames(spec.target(), List.of()));
        if (table == null)
        {
            return ConstVector.of(EMPTY, () -> NAME); // Q17-a: an absent dataset matched nothing
        }
        BitSet keep = GroupedAggregate.filterMask(ctx, table, spec.filter(), foreign);
        int rowCount = (int) Math.min(Integer.MAX_VALUE, table.getRowCount());
        if (spec.isTuple())
        {
            return ConstVector.of(
                    tupleSet(table, columns, keep, rowCount, ctx.getNumericExpectedColumns()),
                    () -> NAME);
        }
        IntFunction<Object> memberAt = targetMembers(ctx, table,
                java.util.Objects.requireNonNull(spec.target()), foreign);
        return ConstVector.of(valueSet(memberAt, IndexHelper.Rows.all(rowCount), keep), () -> NAME);
    }


    /**
     * The member the target contributes at each absolute row of the target table — never
     * {@code null}: a direct column read for a bare column (every corpus site), a compiled VALUE
     * expression over the table's own context otherwise (D14 / D119c). An absent column is the
     * constant of its NVE default (VS-Q2 (b): {@code ""}, or the {@code MissingMember} of
     * {@code MIS} where the rule expects the column numeric — the tuple set's absent component); an
     * operand that does not exist inside the expression is the rule's error ({@code NV11}), never
     * an empty set. An absent column READ BY an expression is the value plan's own NVE fold
     * ({@code ""} / {@code MIS}), so {@code distinct(upper(ABSENT))} answers {@code [""]} as
     * {@code distinct(ABSENT)} does.
     */
    private static IntFunction<Object> targetMembers(EvaluationContext ctx, IDataTable table,
            Expr target, boolean foreign)
    {
        DataTableMeta meta = table.getMetaData();
        if (target instanceof Expr.Ref ref
                && ref.kind() != net.cumba.corej.core.expr.OperandKind.OPERATION_REF)
        {
            // a $-binding target (W1b DT) is a computed target, pre-resolved — never a column
            // named `$x`
            String name = GroupedAggregate.resolvePrefix(ref.name(), ctx);
            int colIdx = meta.getColumnIndex(name);
            if (colIdx < 0)
            {
                Object constant = ctx.getNumericExpectedColumns().contains(name)
                        ? new Primitives.MissingMember(MissingValue.MIS)
                        : "";
                return ignored -> constant;
            }
            IDataTableColumn column = table.getColumn(colIdx);
            return row -> member(column.getDataValue(row));
        }
        Vector v = ExprCompiler.evaluateValueExpression(target,
                GroupedAggregate.targetContext(ctx, table, foreign, List.of(target)));
        return row -> member(v.value(row).cell());
    }


    /**
     * A cell as a value-set member: a missing cell is its {@link Primitives.MissingMember} (its
     * identity, exactly as the tuple set and {@code BuiltinFunctions.tupleKey} build it), a present
     * numeric cell its {@link Primitives.NumberMember} (its exact value, P1b), any other cell its
     * text — {@code ""} for a blank.
     */
    private static Object member(IDataValue dv)
    {
        MissingValue missing = TypedValue.missingIdentityOf(dv);
        if (missing != null)
        {
            return new Primitives.MissingMember(missing);
        }
        Primitives.NumberMember number = Primitives.NumberMember.of(dv);
        if (number != null)
        {
            return number;
        }
        String val = dv.getValueAsString();
        return val == null ? "" : val;
    }


    /**
     * The distinct values of the target over {@code rows} (those the filter keeps), each as its
     * member ({@link #member}: text, a {@code NumberMember}, {@code ""} or a
     * {@code MissingMember}), in first-seen order — distinct by the member's identity, so two
     * numbers that render alike are two members (register {@code D64h}).
     */
    private static List<Object> valueSet(IntFunction<Object> memberAt, IndexHelper.Rows rows,
            @Nullable BitSet keep)
    {
        Set<Object> seen = new LinkedHashSet<>();
        int n = rows.size();
        for (int i = 0; i < n; i++)
        {
            int r = rows.row(i);
            if (keep != null && !keep.get(r))
            {
                continue;
            }
            seen.add(memberAt.apply(r));
        }
        return seen.isEmpty() ? EMPTY : List.copyOf(seen);
    }


    /**
     * The distinct row tuples of {@code columns} over the kept rows of {@code table}, each an
     * unmodifiable list of key components (see the class comment), in first-seen order.
     */
    private static List<Object> tupleSet(IDataTable table, List<String> columns,
            @Nullable BitSet keep, int rowCount, Set<String> numericExpectedColumns)
    {
        DataTableMeta meta = table.getMetaData();
        int n = columns.size();
        int[] idx = new int[n];
        boolean[] joinToken = new boolean[n];
        for (int c = 0; c < n; c++)
        {
            idx[c] = meta.getColumnIndex(columns.get(c));
            joinToken[c] = JOIN_TOKEN_COLUMN.equals(columns.get(c));
        }
        Set<List<Object>> seen = new LinkedHashSet<>();
        for (int r = 0; r < rowCount; r++)
        {
            if (keep != null && !keep.get(r))
            {
                continue;
            }
            List<Object> tuple = new ArrayList<>(n);
            for (int c = 0; c < n; c++)
            {
                int col = idx[c];
                if (col < 0)
                {
                    // NVE: an absent column is a CONSTANT column of its type's default — the same
                    // rule the tuple(…) probe side's operand plan applies ("" for character, MIS
                    // for a numeric expectation), so the two sides agree.
                    tuple.add(numericExpectedColumns.contains(columns.get(c))
                            ? new Primitives.MissingMember(MissingValue.MIS)
                            : "");
                    continue;
                }
                IDataValue dv = table.getColumn(col).getDataValue(r);
                // A MissingValue component keeps its identity (D11 / D34 #5-2 / NVE §4.4) as a
                // MissingMember, exactly as BuiltinFunctions.tupleKey builds the probe side —
                // never "" (the present blank's key) and never normalised as a join token.
                MissingValue missing = TypedValue.missingIdentityOf(dv);
                if (missing != null)
                {
                    tuple.add(new Primitives.MissingMember(missing));
                    continue;
                }
                // P1b (CM-1 (b′)): a numeric component is its exact value, as the probe side's
                // numeric component is; the IDVARVAL join token stays a character token
                Primitives.NumberMember number = joinToken[c] ? null
                        : Primitives.NumberMember.of(dv);
                if (number != null)
                {
                    tuple.add(number);
                    continue;
                }
                String cell = dv.getValueAsString();
                tuple.add(
                        joinToken[c]
                                ? java.util.Objects.requireNonNull(
                                        net.cumba.datatable.merge.JoinToken.normalize(cell, true))
                                : cell);
            }
            seen.add(java.util.Collections.unmodifiableList(tuple));
        }
        return seen.isEmpty() ? EMPTY : new ArrayList<>(seen);
    }


    /**
     * Whether the call keys by group at all: a tuple target or no member is dataset-level, never
     * keyed — the exit {@link GroupKeyPrepass} mirrors.
     */
    private static boolean keyed(Spec spec)
    {
        return !spec.isTuple() && !spec.members().isEmpty();
    }


    /**
     * The structural prelude of the grouped read, shared by {@code perGroup} and
     * {@link GroupKeyPrepass}: the target table, or {@code null} for an absent dataset. An absent
     * column target has no exit — it is a constant ({@code targetMembers}) and reaches the key.
     */
    private static @Nullable IDataTable keyedTable(EvaluationContext ctx, Spec spec,
            List<String> names)
    {
        return GroupedAggregate.resolveTarget(ctx, spec.dataset(),
                GroupedAggregate.targetNames(spec.target(), names));
    }


    /**
     * The key inputs of a {@code domain=} grouped {@code distinct} call for
     * {@link GroupKeyPrepass}, or {@code null} when it keys nothing.
     */
    static GroupedAggregate.@Nullable KeyInputs keyInputs(EvaluationContext ctx, Expr.Call c)
    {
        Spec spec = spec(c);
        if (spec.dataset() == null || !keyed(spec))
        {
            return null;
        }
        List<String> names = GroupedAggregate.groupNames(NAME, spec.members(), ctx, true);
        IDataTable table = names.isEmpty() ? null : keyedTable(ctx, spec, names);
        return table == null ? null
                : new GroupedAggregate.KeyInputs(NAME, table, names,
                        GroupedAggregate.memoKey(spec.canonical(), spec.members(), names));
    }


    /** The grouped value sets over the target table: one list per group key. */
    private static GroupedAggregate.KeyedLists perGroup(EvaluationContext ctx, Spec spec,
            List<String> names, String memoKey)
    {
        boolean foreign = spec.dataset() != null;
        IDataTable table = keyedTable(ctx, spec, names);
        if (table == null)
        {
            return GroupedAggregate.KeyedLists.NONE;
        }
        IntFunction<Object> memberAt = targetMembers(ctx, table,
                java.util.Objects.requireNonNull(spec.target()), foreign);
        BitSet keep = GroupedAggregate.filterMask(ctx, table, spec.filter(), foreign);
        // EC-44: absent group columns are ignored; all absent ⇒ the dataset is one group. Under
        // domain= the key is the members both sides carry (GroupedAggregate.SidedKey: REG-Q3 /
        // QK14 / QK16 — a member on one side only is dropped with a WARNING, none left after
        // such a drop is a rule ERROR); without it every member is a column of the one
        // evaluation table (W3c).
        GroupedAggregate.SidedKey sided = foreign
                ? GroupedAggregate.decidedSidedKey(ctx, NAME, table, names, memoKey,
                        GroupedAggregate.LOG_WARNING)
                : null;
        IndexHelper.Grouping grouping = IndexHelper.groupByPresent(table,
                sided != null ? sided.groupedNames() : names,
                GroupedAggregate.logContext(ctx, NAME), spec.policy());
        // Every block writes its key with a value (never skip): a row of the block always reads
        // its own block's answer.
        // The groups ARE the identity partition (GroupIndex), so two blocks never share a key:
        // the per-block key tripwire is retired (PLAN-corej-memory-footprint §1.3 item 3).
        Map<Object, List<Object>> byKey = new LinkedHashMap<>();
        for (IndexHelper.GroupBlock block : grouping.blocks())
        {
            List<Object> values = valueSet(memberAt, block, keep);
            Object key = block.key();
            // Register NNL §1 — the birth site of a per-row list value.
            ListValueGuard.requireNoNullElement(values, () -> NAME + " group " + key);
            if (byKey.put(key, values) != null)
            {
                throw GroupedAggregate.sharedKey(NAME, key);
            }
        }
        if (sided != null)
        {
            // GKI Q2: a Char/Num key pair between the grouped table and the evaluated one ERRORs
            // the rule instead of silently matching no row. Once per evaluation, never per row.
            sided.requireCompatible(table);
        }
        return new GroupedAggregate.KeyedLists(byKey, sided != null ? sided.keyer() : null);
    }
}
