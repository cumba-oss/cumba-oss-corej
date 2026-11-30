package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.ArgumentBinder;
import net.cumba.corej.core.expr.eval.ColumnTypeGate;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.DatasetExpressionCache;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionRegistry;
import net.cumba.corej.core.expr.eval.NativeExprEvaluator;
import net.cumba.corej.core.expr.eval.Parameter;
import net.cumba.corej.core.expr.eval.TypedValue;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.expr.typed.TypeExpectations;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.merge.KeyDropWarning;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.GroupKeyPolicy;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;

/**
 * ⭐ The grouped, cross-dataset, name-based aggregate plan of runbook W5
 * ({@code PLAN-grouped-aggregate-functions} §2.2) — the registry functions {@code max},
 * {@code max_date} and {@code min_date}, and the mechanism {@code read_value}'s {@code group=}
 * (D14) and the later waves reuse ({@link RecordCount}, W6; {@link Distinct}, W7).
 *
 * <p>
 * A call is read at load by {@link #spec} — its column arguments are <b>names</b> (EC-44 is defined
 * over names), never vectors of the primary, because under {@code domain=} every one of them names
 * a column of the OTHER dataset (owner D13 Q4 / D14 / D10; inside a <em>nested</em> grouped call in
 * the target, that call's target and filter columns are its own {@code domain=}'s, its
 * {@code group=} columns are read on both its {@code domain=} and the target table — the broadcast
 * key — and a nested call without {@code domain=} reads the target table itself, see
 * {@link #readTarget}) — and evaluated per execution by {@link #broadcast}: the target table is
 * resolved ({@code domain=} through {@link SplitDomainResolution}, as {@code read_value}), the
 * target cells and the {@code filter=} mask are evaluated on a table-scoped context, the groups are
 * formed by the engine's one grouper ({@link IndexHelper#groupByPresent}: absent group columns
 * partition nothing, plan 16's {@code GroupKey} identity — since PLAN-corej-memory-footprint the
 * identity partition of one {@code GroupIndex} —, the {@code keep_missings} policies), each block's
 * value is computed by the function's {@link Aggregator}, and the values are returned <b>already
 * broadcast per row of the primary</b> (runbook R2): one identity key per primary row through the
 * ONE derivation both sides use ({@link GroupKeyIdentity#identityKey}), the cross-table key-type
 * check run once per evaluation (GKI Q2 — a Char/Num key pair between the two tables ERRORs the
 * rule). No per-row result object leaves a ported callable.
 * </p>
 *
 * <p>
 * <b>Answers</b> (the runbook's ⚑ on a VALUE function answering a missing, D85c / D86a, W3's
 * {@code RowMax} precedent): a block whose inputs are ALL missing answers their combined missing
 * identity (the first carrier cell, {@code MIS} when the identities differ); a block with present
 * input but no result (blank-only cells, an indeterminate date extreme — EC-46 — or a filter that
 * keeps no row) answers {@link ScalarSemantics#computedMissing()} for the extremes, and for
 * {@code read_value} {@code X}'s type default — D13's "no qualifying row", group by group; a
 * primary row whose key has no group answers the function's no-group default
 * ({@code computedMissing()} for the extremes — the retired operations' declared MISSING codomain —
 * and {@code X}'s type default for {@code read_value}, D13); never {@code null}. The declared type
 * of the vector is the target's.
 * </p>
 *
 * <p>
 * ⭐ <b>An absent target column, or an absent {@code domain=} dataset, of a column target</b> —
 * {@code max(X, …)} and {@code read_value(X, …, group=)} — answers the absent column's
 * <b>use-derived default</b> for every row ({@code PLAN-column-typed-function-absent-type} A1):
 * {@code MIS} where the call site (or, through a binding, its use — A2) stands in a
 * numeric-expected position, {@code ""} otherwise, as {@code X} read directly would
 * ({@link ColumnTypedAbsence}). The memoised grouping only knows that the column is absent
 * ({@code Grouped.absentColumn}); the kind is the evaluating call's and is applied after the memo,
 * once per evaluation. Until 2026-10-05 the arms answered the no-group default typed
 * {@code STRING}: {@code MIS} for {@code max} in every position, {@code ""} for {@code read_value}
 * in every position. A computed target keeps the no-group answer: its type is the expression's, not
 * a column's.
 * </p>
 *
 * <p>
 * <b>{@code max} ranks candidates by their own type</b> (owner D-W1-2a, {@code D-W3-5}): a numeric
 * target numerically ({@code Long} exact, else {@code Double} with {@code ±0} one value), a textual
 * one through the shared string branch ({@link Extremes#genericStringExtreme}: plain text order —
 * owner K3, 2026-09-30, "text is text"; date-looking text gets no date rule, which belongs to
 * {@code max_date} / {@code min_date}); the winning <em>cell</em> is answered, the first in row
 * order on a tie. Measured at W5's go: the retired {@code evalMaxGrouped} already ranked every real
 * character column as text (its numeric branch needed a finite {@code getValueAsDouble()}, which
 * {@code DataValueString} never gives), so this is the shipped order, not a movement.
 * </p>
 *
 * <p>
 * The block map is memoised for the execution ({@code EvaluationContext.getAggregateMemo()}, keyed
 * by the primary table and the canonical call text), so a binding read by several contexts of one
 * execution groups once. A call whose {@code group=} splices — a {@code $} member or a computed one
 * ({@link RecordCount}, runbook W6 D-W6-8; since W1a BS2b the three aggregates, {@code read_value}
 * and {@code distinct} too, {@link #memoKey}) — keys on the call text PLUS the expanded names,
 * because the derived contexts of one execution share the memo while their variables maps may
 * differ. A {@code $} inside {@code filter=} (W1a BS3) holds one dataset-level value, handed in
 * pre-resolved, so it never splits the key.
 * </p>
 */
public final class GroupedAggregate
{

    private static final System.Logger LOGGER = System.getLogger(GroupedAggregate.class.getName());

    /** {@code max(name, domain=, filter=, group=, keep_missings=)}. */
    public static final String MAX = "max";

    /**
     * {@code max_date(name, domain=, filter=, group=, keep_missings=, missing_values=, ties=)}.
     */
    public static final String MAX_DATE = "max_date";

    /**
     * {@code min_date(name, domain=, filter=, group=, keep_missings=, missing_values=, ties=)}.
     */
    public static final String MIN_DATE = "min_date";

    /** The three grouped aggregate functions this class implements. */
    public static final Set<String> FUNCTION_NAMES = Set.of(MAX, MAX_DATE, MIN_DATE);

    /** The target parameter — the only one the three read (runbook R6: KEEP-name). */
    public static final String NAME_PARAMETER = "name";

    /** The dataset parameter (D10: a bare or a quoted dataset name). */
    public static final String DOMAIN_PARAMETER = "domain";

    /** The row filter — a boolean expression over the target table's own columns (D9). */
    public static final String FILTER_PARAMETER = "filter";

    /** The grouping key — a list of column references of the target table. */
    public static final String GROUP_PARAMETER = "group";

    /** The missing-key disposition (a boolean literal). */
    public static final String KEEP_MISSINGS_PARAMETER = "keep_missings";

    /** EC-51 Half B — the missing-candidate disposition of the two date extremes. */
    public static final String MISSING_VALUES_PARAMETER = "missing_values";

    /** {@link #MISSING_VALUES_PARAMETER}: a missing candidate is not a candidate (the default). */
    public static final String MISSING_VALUES_SKIP = "skip";

    /** {@link #MISSING_VALUES_PARAMETER}: a missing candidate makes the extreme undeterminable. */
    public static final String MISSING_VALUES_INDETERMINATE = "indeterminate";

    /**
     * {@code PLAN-date-extreme-precision-tie} DT4 (b) — the tie-break mode of the date extremes
     * ({@code max_date} / {@code min_date} here, {@code earliest_date} / {@code latest_date} in
     * {@link ScalarDateExtremes}).
     */
    public static final String TIES_PARAMETER = "ties";

    /**
     * {@link #TIES_PARAMETER}: the hull order — the wider hull of same-day values (the default).
     */
    public static final String TIES_HULL = "hull";

    /** {@link #TIES_PARAMETER}: the more precise of same-day values (DT1 (a)). */
    public static final String TIES_PRECISE = "precise";

    /** The closed vocabulary of {@link #TIES_PARAMETER}. */
    public static final Set<String> TIES = Set.of(TIES_HULL, TIES_PRECISE);

    private GroupedAggregate()
    {
    }


    /**
     * Whether {@code name} is one of the three grouped aggregate functions.
     *
     * @param name
     *            a call name
     * @return {@code true} for {@code max}, {@code max_date} and {@code min_date}
     */
    public static boolean isFunction(String name)
    {
        return FUNCTION_NAMES.contains(name);
    }

    /**
     * What a function computes for one block: over the block's rows (those the filter keeps —
     * {@code keep} is {@code null} when there is no filter), reading the target cell by row.
     */
    @FunctionalInterface
    interface Aggregator
    {

        /**
         * Computes the block's value.
         *
         * @param cellAt
         *            the target cell of an absolute row of the target table
         * @param rows
         *            the block's absolute row indices
         * @param keep
         *            the filter mask over the target table, or {@code null} for every row
         * @param type
         *            the target's declared type (a function whose "no qualifying row" answer is the
         *            type default reads it — {@code read_value}, D13)
         * @return the block's value — a cell, a carried missing, the computed missing or the
         *         target's type default; never {@code null}
         */
        IDataValue aggregate(IntFunction<IDataValue> cellAt, IndexHelper.Rows rows,
                @Nullable BitSet keep, DataValueType type);
    }


    /**
     * The {@link Aggregator} of a {@code RECORD} function fused with the row its answer was read
     * from ({@code PLAN-feature-finding-merge-function-partners} FP-D4, FP-D6): asked instead of
     * {@link Aggregator#aggregate} — never beside it — only while a recordable call site's
     * {@link FunctionPartners.Recording} is built, so recording costs no pass over the block beyond
     * the ones the value itself takes. The value it writes is exactly the one
     * {@link Aggregator#aggregate} answers for the same block.
     */
    @FunctionalInterface
    interface RowAggregator
    {

        /**
         * Computes the block's value into {@code out[at]} and answers the row it was read from with
         * the number of rows tied at it, {@link #packRow packed}.
         *
         * @param cellAt
         *            the target cell of an absolute row of the target table
         * @param rows
         *            the block's absolute row indices
         * @param keep
         *            the filter mask over the target table, or {@code null} for every row
         * @param type
         *            the target's declared type
         * @param out
         *            receives the block's value at {@code at} — never {@code null}
         * @param at
         *            the block's index in {@code out}
         * @return the selected absolute row and its tie count ({@link #packRow}); {@link #NO_ROW}
         *         when no row was read (a missing answer, an empty block)
         */
        long aggregateRow(IntFunction<IDataValue> cellAt, IndexHelper.Rows rows,
                @Nullable BitSet keep, DataValueType type, IDataValue[] out, int at);
    }

    /** {@link RowAggregator}'s answer when no row was read. */
    static final long NO_ROW = packRow(-1, 0);

    /**
     * Packs a selected row and the number of rows tied at it into one {@code long} (no box, no
     * holder object per block).
     *
     * @param row
     *            the absolute row, or {@code -1}
     * @param ties
     *            how many rows carry the answer ({@code 0} when no row was read)
     * @return the packed pair
     */
    static long packRow(int row, int ties)
    {
        return ((long) row << Integer.SIZE) | (ties & 0xFFFF_FFFFL);
    }


    /**
     * The row a block's answer names as its partner (FP-D4): the selected row when exactly one row
     * carries the answer, else {@code -1} — no row read, or several rows tie (no single record;
     * inventing one would be a fabricated identity).
     *
     * @param packed
     *            a {@link RowAggregator}'s answer
     * @return the recorded row, or {@code -1}
     */
    static int recordedRow(long packed)
    {
        return (int) packed == 1 ? (int) (packed >> Integer.SIZE) : -1;
    }

    /**
     * A grouped aggregate call as authored, read at load (D-W2-1's strict-reader shape).
     *
     * @param function
     *            the function name
     * @param target
     *            the target — a bare column reference (the fast path) or any VALUE expression over
     *            the target table (D14 / D119c); a nested grouped call inside it is evaluated on
     *            its own {@code domain=} and broadcast to the target table's rows
     * @param dataset
     *            the {@code domain=} dataset, or {@code null} for the primary
     * @param filter
     *            the boolean filter over the target table's own columns, or {@code null}
     * @param members
     *            the {@code group=} members (non-empty): plain names, and the {@code $} or computed
     *            members spliced at evaluation ({@link GroupSplice.Member}, W1a BS2b)
     * @param policy
     *            the missing-key policy
     * @param missingIsIndeterminate
     *            EC-51 Half B — {@code true} for {@code missing_values="indeterminate"}
     * @param precise
     *            DT4 (b) — {@code true} for {@code ties="precise"} ({@code max_date} /
     *            {@code min_date} only)
     * @param canonical
     *            the canonical call text (the memo key)
     */
    public record Spec(String function, Expr target, @Nullable String dataset,
            @Nullable Expr filter, List<GroupSplice.Member> members, GroupKeyPolicy policy,
            boolean missingIsIndeterminate, boolean precise, String canonical)
    {

        public Spec
        {
            members = List.copyOf(members);
        }


        /**
         * Evaluates the call for this run at its call site: the per-group values broadcast to every
         * row of the evaluated dataset; an absent column target answers the site's use-derived
         * default (A1).
         *
         * @param run
         *            the evaluation run
         * @param site
         *            the authored call, or {@code null} — then an absent column keeps the
         *            function's no-group answer
         * @return the broadcast vector
         */
        public Vector evaluate(EvalRun run, Expr.@Nullable Call site)
        {
            Aggregator aggregator = switch (function)
            {
            case MAX -> (cellAt, rows, keep, _) -> maxOf(cellAt, rows, keep);
            case MAX_DATE -> (cellAt, rows, keep, _) -> dateExtremeOf(cellAt, rows, keep, true,
                    missingIsIndeterminate, precise);
            case MIN_DATE -> (cellAt, rows, keep, _) -> dateExtremeOf(cellAt, rows, keep, false,
                    missingIsIndeterminate, precise);
            default -> throw new IllegalStateException("not a grouped aggregate: " + function);
            };
            // Only max is column-typed (its result is its target column's type); max_date /
            // min_date answer a date, so an absent column keeps their no-group missing.
            return broadcast(run, function, target, dataset, filter, members, policy, canonical,
                    aggregator, rowAggregator(), _ -> ScalarSemantics.computedMissing(),
                    MAX.equals(function) ? site : null);
        }


        /** The fused value and row of this call's function ({@link RowAggregator}). */
        private RowAggregator rowAggregator()
        {
            return switch (function)
            {
            case MAX -> (cellAt, rows, keep, _, out, at) -> maxRowOf(cellAt, rows, keep, out, at);
            case MAX_DATE -> (cellAt, rows, keep, _, out, at) -> dateExtremeRowOf(cellAt, rows,
                    keep, true, missingIsIndeterminate, precise, out, at);
            case MIN_DATE -> (cellAt, rows, keep, _, out, at) -> dateExtremeRowOf(cellAt, rows,
                    keep, false, missingIsIndeterminate, precise, out, at);
            default -> throw new IllegalStateException("not a grouped aggregate: " + function);
            };
        }
    }

    // -----------------------------------------------------------------------
    // The strict reader (load time)
    // -----------------------------------------------------------------------

    /**
     * Reads the call at load time, refusing every shape the plan cannot mean (the messages name the
     * spelling the author must use).
     *
     * @param c
     *            the authored call
     * @return the read
     * @throws ExpressionException
     *             when the call is malformed — the rule's load error, with the reader's own message
     */
    public static Spec spec(Expr.Call c)
    {
        String fn = c.name();
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(fn);
        if (descriptor == null || !isFunction(fn))
        {
            throw new ExpressionException("no grouped aggregate function '" + fn + "'");
        }
        rejectPositionalAfterTarget(fn, c);
        // D9: one binding for the keyword spellings; ArgumentBinder raises the unknown-keyword
        // errors (D19a) — `missing_values` on max is one of them.
        List<@Nullable Expr> bound = ArgumentBinder.bind(descriptor, c);
        List<Parameter> params = descriptor.parameters();
        Expr targetExpr = slot(bound, params, NAME_PARAMETER);
        String dataset = readDataset(fn, slot(bound, params, DOMAIN_PARAMETER));
        Expr target = stripQualifier(readTarget(fn, targetExpr, dataset), dataset);
        Expr filter = readFilter(fn, slot(bound, params, FILTER_PARAMETER), dataset);
        filter = filter == null ? null : stripQualifier(filter, dataset);
        List<GroupSplice.Member> members = readGroup(fn, slot(bound, params, GROUP_PARAMETER),
                dataset, true);
        GroupKeyPolicy policy = readPolicy(fn, slot(bound, params, KEEP_MISSINGS_PARAMETER));
        boolean indeterminate = readMissingValues(fn,
                slot(bound, params, MISSING_VALUES_PARAMETER));
        boolean precise = readTies(fn, slot(bound, params, TIES_PARAMETER));
        return new Spec(fn, target, dataset, filter, members, policy, indeterminate, precise,
                ExpressionPrinter.print(c));
    }


    private static void rejectPositionalAfterTarget(String fn, Expr.Call c)
    {
        rejectPositionalAfterTarget(fn, c, "domain=, filter=, group=, keep_missings="
                + (MAX.equals(fn) ? "" : ", missing_values= and ties="));
    }


    /**
     * The target is the only positional argument (combined review of runbook W2–W8, W5/W6 M1): the
     * binder would bind a second positional to {@code domain}, a third to {@code filter} and so on
     * (D9), but every load-time reader of the call — the absent-dataset skip, the classifiers, the
     * stage-A typer, the output-variable deriver — reads the keywords only, so
     * {@code max_date(DSSTDTC, DS, group=[USUBJID])} on a study with no DS ran instead of skipping
     * and passed silently. The reader refuses the shape and names the keyword spelling, as
     * {@code record_count} and {@code read_value} already do.
     *
     * @param fn
     *            the function name
     * @param c
     *            the authored call
     * @param keywords
     *            the keyword spellings the message names
     * @throws ExpressionException
     *             for a second positional argument — the rule's load error
     */
    static void rejectPositionalAfterTarget(String fn, Expr.Call c, String keywords)
    {
        if (c.args().size() > 1)
        {
            throw new ExpressionException(fn + " takes one positional argument, its target; got "
                    + c.args().size() + " — write the others as keywords: " + keywords);
        }
    }


    static @Nullable Expr slot(List<@Nullable Expr> bound, List<Parameter> params, String name)
    {
        for (int i = 0; i < params.size(); i++)
        {
            if (params.get(i).name().equals(name))
            {
                return i < bound.size() ? bound.get(i) : null;
            }
        }
        return null;
    }


    /**
     * The target: a bare column of the target table, a {@code --}-prefix column (primary only — the
     * prefix resolves against the primary's domain — or under {@code domain="--"}, the primary's
     * own family, whose members share the prefix: SDF-D8), or any VALUE expression over the target
     * table's own columns. A quoted name is a string, never a column (R1); a {@code $} reference
     * names a dataset-level binding of the rule, pre-resolved as inside {@code filter=} (W1b DT — a
     * per-row one is refused at load); a dotted one is a merged column of the one evaluation table
     * without {@code domain=}, and under {@code domain=D} names D's own column when qualified by
     * {@code D} (refused otherwise — W3c, N5 lifted per MQ8). ⚠ Every reference <em>outside</em> a
     * nested grouped call is a column of the target table. Inside a nested call
     * ({@code min_date(min_date(EXSTDTC, domain="EX", group=[POOLID], …), domain="POOLDEF",
     * group=[USUBJID])} — the pool's first dose per POOLDEF row, {@code PLAN-scalar-date-extremes})
     * the call's target and filter columns are its own {@code domain=}'s; its {@code group=}
     * columns are read on both its {@code domain=} and the target table (the broadcast key); a
     * nested call without {@code domain=} reads the target table itself. {@link #checkRefs} checks
     * only their shape.
     */
    static Expr readTarget(String fn, @Nullable Expr target, @Nullable String dataset)
    {
        if (target == null)
        {
            throw new ExpressionException(fn + " requires its target, the column to aggregate");
        }
        if (target instanceof Expr.Lit lit)
        {
            throw new ExpressionException("argument '" + NAME_PARAMETER + "' of '" + fn
                    + "' takes a column reference, not the literal "
                    + ExprCompiler.literalSpelling(lit)
                    + " — a quoted name is a string, never a column");
        }
        if (target instanceof Expr.Ref ref && ref.kind() != OperandKind.OPERATION_REF)
        {
            columnName(fn, NAME_PARAMETER, ref, dataset);
            return target;
        }
        // Runbook W1b DT (PLAN-binding-substitutability G1; coordinator D21): a $-binding as the
        // target — bare, or inside a computed target — is admitted like the expression it holds
        // written inline, pre-resolved against the rule's dataset as a $ inside filter= is (BS3,
        // broadcastBindings); its level is judged at load (ListOperandLevel: a per-row binding
        // is refused, a binding holding a string literal keeps the literal refusal — the target
        // is not a name slot).
        // D14 / D119c: an expression target — every reference outside a nested grouped call is a
        // column of the target table (the same rule as the filter). A nested call's target and
        // filter columns are its own domain='s; its group= columns are read on both its domain=
        // and the target table (the broadcast key); a nested call without domain= reads the
        // target table itself. Only their shape is checked here.
        checkRefs(fn, NAME_PARAMETER, target, dataset);
        return target;
    }


    /**
     * A bare column reference of the target table, as a name.
     *
     * @throws ExpressionException
     *             for anything else
     */
    static String columnName(String fn, String parameter, Expr e, @Nullable String dataset)
    {
        boolean foreign = dataset != null;
        if (e instanceof Expr.Ref ref)
        {
            return switch (ref.kind())
            {
            case COLUMN -> ref.name();
            case WILDCARD_COLUMN ->
            {
                // A `--` domain prefix resolves against the PRIMARY's domain (the per-dataset
                // specialisation, D77), so under a literal domain= it would name the wrong
                // dataset's column: refused, as read_value refuses it. Under domain="--" (the
                // evaluated dataset's own family, PLAN-engine-gap-split-domain-family-seq SDF-D8)
                // the primary's prefix IS every member's (SDTMIG Splitting Domains rule 2):
                // admitted. Any other wildcard (an ADaM template such as AyIND, expanded per rule
                // by WildcardExpander before the expansion is compiled) is accepted as the name
                // it will become.
                if (foreign && !isOwnFamily(dataset) && isDomainPrefixWildcard(ref.name()))
                {
                    throw new ExpressionException(fn + " does not resolve `--` (" + ref.name()
                            + ") under domain=: name the column of the dataset explicitly");
                }
                yield ref.name();
            }
            case DOTTED_REF -> qualifiedColumnName(fn, parameter, ref.name(), dataset);
            default -> throw new ExpressionException("argument '" + parameter + "' of '" + fn
                    + "' must be a plain column reference; " + ref.name() + " is not one");
            };
        }
        if (e instanceof Expr.Lit lit)
        {
            throw new ExpressionException("argument '" + parameter + "' of '" + fn
                    + "' takes a column reference, not the literal "
                    + ExprCompiler.literalSpelling(lit)
                    + " — a quoted name is a string, never a column");
        }
        throw new ExpressionException(
                "argument '" + parameter + "' of '" + fn + "' must be a plain column reference");
    }


    /**
     * A qualified column reference in a name position (W3c, N5 lifted per MQ8): without
     * {@code domain=} the name as written — a merged column of the rule's one evaluation table
     * ({@link GroupReadTable}); under {@code domain=D} a qualifier that names {@code D} itself
     * names {@code D}'s own column, so the bare name is answered (and {@link #stripQualifier}
     * rewrites the expression to it); any other qualifier names no column of {@code D} — refused.
     */
    private static String qualifiedColumnName(String fn, String parameter, String name,
            @Nullable String dataset)
    {
        String qualifier = Objects.requireNonNull(MatchDataset.qualifierOf(name));
        String bare = name.substring(qualifier.length() + 1);
        if (dataset == null)
        {
            return name;
        }
        // A dataset name matches ignoring letter case (MET #6 / CIT §1; plan §5 Q14: `ts.X` under
        // domain=TS names TS's own X — it was refused while compared case-sensitively).
        if (qualifier.equalsIgnoreCase(dataset))
        {
            return bare;
        }
        throw new ExpressionException("argument '" + parameter + "' of '" + fn + "' names " + name
                + " under domain=" + dataset + ", which reads the columns of " + dataset
                + " only — write it bare (" + bare + ") or qualified by " + dataset);
    }


    /**
     * Under {@code domain=D}, every {@code D.X} reference of {@code e} rewritten to the bare
     * {@code X} it names ({@link #qualifiedColumnName}); a nested call that names its own
     * {@code domain=} is left alone (its own reader judges its references). Without {@code domain=}
     * — or with no such reference — {@code e} itself.
     *
     * @param e
     *            the target or filter
     * @param dataset
     *            the {@code domain=} dataset, or {@code null}
     * @return the rewritten expression
     */
    static Expr stripQualifier(Expr e, @Nullable String dataset)
    {
        if (dataset == null)
        {
            return e;
        }
        Expr out = strip(e, dataset);
        return out.equals(e) ? e : out;
    }


    private static Expr strip(Expr e, String dataset)
    {
        return switch (e)
        {
        case Expr.Ref ref when ref.kind() == OperandKind.DOTTED_REF
                && dataset.equalsIgnoreCase(MatchDataset.qualifierOf(ref.name())) -> new Expr.Ref(
                        ref.name().substring(ref.name().indexOf('.') + 1), OperandKind.COLUMN);
        case Expr.Call call when !call.kwargs().containsKey(DOMAIN_PARAMETER) ->
        {
            List<Expr> args = new ArrayList<>(call.args().size());
            call.args().forEach(a -> args.add(strip(a, dataset)));
            Map<String, Expr> kwargs = new java.util.LinkedHashMap<>();
            call.kwargs().forEach((k, v) -> kwargs.put(k, strip(v, dataset)));
            yield new Expr.Call(call.name(), args, kwargs);
        }
        case Expr.Binary binary -> new Expr.Binary(binary.op(), strip(binary.left(), dataset),
                strip(binary.right(), dataset));
        case Expr.And and -> new Expr.And(
                and.parts().stream().map(p -> strip(p, dataset)).toList());
        case Expr.Or or -> new Expr.Or(or.parts().stream().map(p -> strip(p, dataset)).toList());
        case Expr.Not not -> new Expr.Not(strip(not.inner(), dataset));
        case Expr.Lit lit when lit.kind() == Expr.LitKind.LIST
                && lit.value() instanceof List<?> items -> new Expr.Lit(Expr.LitKind.LIST,
                        items.stream().map(i -> i instanceof Expr inner ? strip(inner, dataset) : i)
                                .toList());
        case Expr.Ref _,Expr.Call _,Expr.Lit _ -> e;
        };
    }


    static boolean isDomainPrefixWildcard(String name)
    {
        return name.startsWith("--") && name.indexOf('.') < 0;
    }


    static @Nullable String readDataset(String fn, @Nullable Expr domain)
    {
        if (domain == null)
        {
            return null;
        }
        return switch (domain)
        {
        case Expr.Ref ref when ref.kind() == OperandKind.COLUMN -> ref.name();
        case Expr.Lit lit when lit.kind() == Expr.LitKind.STRING -> (String) lit.value();
        default -> throw new ExpressionException(
                fn + "'s domain= takes a dataset reference — DS or \"DS\"");
        };
    }


    /**
     * {@code filter=(<boolean over the target table>)} (D9 / D12's sketch): the retired
     * {@code filter(K="v")} call form is refused with the spelling named, and every reference
     * inside is a bare column of the target table — or, since W1a BS3
     * ({@code PLAN-binding-substitutability} C16, ruled Q6), a {@code $}-binding of the rule, which
     * is one dataset-level value of the rule's own dataset handed into the filter as a constant
     * ({@link #broadcastBindings}); a per-row binding there is the level load error
     * ({@code ListOperandLevel.filterRefusal}, filed by stage A and the loader's seam pass).
     */
    static @Nullable Expr readFilter(String fn, @Nullable Expr filter, @Nullable String dataset)
    {
        boolean foreign = dataset != null;
        if (filter == null)
        {
            return null;
        }
        if (filter instanceof Expr.Call call && FILTER_PARAMETER.equals(call.name()))
        {
            throw new ExpressionException(fn + "'s filter= is a boolean expression over the "
                    + (foreign ? "domain" : "dataset")
                    + "'s columns, written filter=(COLUMN == \"value\"), not filter(COLUMN=\"value\")");
        }
        if (filter instanceof Expr.Lit || filter instanceof Expr.Ref)
        {
            throw new ExpressionException(
                    fn + "'s filter= is a boolean expression, e.g. filter=(COLUMN == \"value\")");
        }
        checkRefs(fn, FILTER_PARAMETER, filter, dataset);
        return filter;
    }


    /**
     * Every reference inside {@code e} is a bare column — of the target table, or, inside a nested
     * grouped call, a target or filter column of that call's own {@code domain=} (a nested call's
     * {@code group=} columns are read on both its {@code domain=} and the target table, the
     * broadcast key; a nested call without {@code domain=} reads the target table itself). The
     * shape is what is checked; the column's home is resolved when the nested call is evaluated.
     * Inside {@code filter=} a {@code $}-binding is admitted (C16): its LEVEL is not this reader's
     * business — {@code ListOperandLevel} judges it where the rule is walked.
     */
    private static void checkRefs(String fn, String parameter, Expr e, @Nullable String dataset)
    {
        switch (e)
        {
        case Expr.Ref ref when ref.kind() == OperandKind.OPERATION_REF
                && (FILTER_PARAMETER.equals(parameter) || NAME_PARAMETER.equals(parameter)) ->
        {
            // W1a BS3: the rule's own binding, one dataset-level value — resolved before the
            // filter runs and handed in as a constant (broadcastBindings), never a column of the
            // target table. Since W1b DT the target (NAME_PARAMETER) reads a $ the same way.
        }
        case Expr.Ref ref -> columnName(fn, parameter, ref, dataset);
        case Expr.Call call ->
        {
            call.args().forEach(a -> checkRefs(fn, parameter, a, dataset));
            call.kwargs().values().forEach(a -> checkRefs(fn, parameter, a, dataset));
        }
        case Expr.Binary binary ->
        {
            checkRefs(fn, parameter, binary.left(), dataset);
            checkRefs(fn, parameter, binary.right(), dataset);
        }
        case Expr.And and -> and.parts().forEach(p -> checkRefs(fn, parameter, p, dataset));
        case Expr.Or or -> or.parts().forEach(p -> checkRefs(fn, parameter, p, dataset));
        case Expr.Not not -> checkRefs(fn, parameter, not.inner(), dataset);
        case Expr.Lit lit ->
        {
            if (lit.kind() == Expr.LitKind.LIST && lit.value() instanceof List<?> items)
            {
                for (Object item : items)
                {
                    if (item instanceof Expr inner)
                    {
                        checkRefs(fn, parameter, inner, dataset);
                    }
                }
            }
        }
        }
    }


    /**
     * {@code group=[…]} — the group members of the target table; a single reference is a one-column
     * key. Required and non-empty when {@code required} (D-W5-1: the three extremes), optional for
     * {@code read_value}, {@code distinct} and {@code record_count} (an empty result means
     * "ungrouped"). Every reader behind it <b>splices</b> (runbook W6 for {@link RecordCount}; W1a
     * BS2b — {@code PLAN-binding-substitutability} C6, ruled Q2 — for {@code max} /
     * {@code max_date} / {@code min_date}, {@code read_value} and {@code distinct}): a member that
     * is a {@code $} reference or a computed expression ({@link GroupSplice#spliced}) is kept as a
     * {@link GroupSplice.Member} and spliced at evaluation into the column names it holds
     * ({@code group=[USUBJID, --TESTCD, $TIMING_VARIABLES]}, the retired executor's
     * {@code expandGroupRefs}; since W1a BS2 — C4 / C5 — the expression such a binding holds,
     * written in place, and the bare {@code group=$names} / {@code group=<expression>} as the
     * one-member list); every other member is a plain name, read strictly ({@link #columnName}).
     * The level of a spliced member is judged at load, for both spellings (stage A's G3 arm, the
     * loader's {@code ListOperandLevel.spliceRefusals}).
     *
     * @param fn
     *            the function name, for the message
     * @param group
     *            the {@code group=} argument, or {@code null} when absent
     * @param dataset
     *            the {@code domain=} dataset, or {@code null}
     * @param required
     *            whether an absent or empty {@code group=} is the reader's load error
     * @return the members (empty when absent and not required)
     */
    static List<GroupSplice.Member> readGroup(String fn, @Nullable Expr group,
            @Nullable String dataset, boolean required)
    {
        if (group == null)
        {
            if (required)
            {
                throw new ExpressionException(fn
                        + " requires group=[…], the columns whose combined value defines a group");
            }
            return List.of();
        }
        List<GroupSplice.Member> out = new ArrayList<>();
        GroupSplice.Member bare = group instanceof Expr.Lit ? null : GroupSplice.spliced(group);
        if (bare != null)
        {
            return List.of(bare);
        }
        for (Expr item : groupItems(fn, group))
        {
            if (item instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.SIDED)
            {
                out.add(sidedMember(fn, (Expr.SidedKey) lit.value(), dataset));
                continue;
            }
            GroupSplice.Member spliced = GroupSplice.spliced(item);
            out.add(spliced != null ? spliced
                    : new GroupSplice.Name(groupMember(fn, item, dataset)));
        }
        if (out.isEmpty())
        {
            throw new ExpressionException(fn + "'s group= must name at least one column");
        }
        return List.copyOf(out);
    }


    /**
     * The splice of a {@code group=} at evaluation: every {@code $} member replaced by the column
     * names its binding holds, every computed member by the names its value holds (W1a BS2 / BS2b)
     * — {@link GroupSplice}, the one implementation every {@code group=} reader and
     * {@code is_(not_)unique_set} share (QNU N15 / N29).
     *
     * @param fn
     *            the function name, for the message
     * @param members
     *            the members as authored
     * @param ctx
     *            the evaluation context
     * @param dataset
     *            the call's {@code domain=} literal, or {@code null}: a literal {@code domain=} — a
     *            spliced {@code --} name would then resolve against the evaluated dataset's prefix
     *            and be looked up in the OTHER table, silently partitioning nothing (combined
     *            review of runbook W2–W8, W5/W6 L6), so it ERRORs the rule as the reader refuses an
     *            authored one at load. A spliced qualified member splices through like an authored
     *            one (REG-Q4: no policy gate is left to judge it — D-SRC's kind / join-type refusal
     *            is withdrawn for group members and D-REGEX aligned) and keys the record side
     *            through the one evaluation table, under {@code domain=} or not (W3c).
     * @return the spliced names
     * @throws GroupSplice.GroupSpliceException
     *             for a member that does not hold a list of names, splices a {@code --} name under
     *             {@code domain=}, or splices a qualified name under it — the rule ERRORs (D-W6-7)
     *             on {@code RuleRunner}'s sentinel channel
     */
    static List<String> spliceGroup(String fn, List<GroupSplice.Member> members,
            EvaluationContext ctx, @Nullable String dataset)
    {
        // SDF-D8: under domain="--" a spliced bare `--` name is the evaluated family's column
        return GroupSplice.splice(fn, "group= member", members, ctx, dataset != null,
                isOwnFamily(dataset), null);
    }


    /**
     * The {@code group=} names a call reads for this run: the spliced names when any member splices
     * ({@link #spliceGroup}), else the authored names; prefixes resolved either way.
     *
     * @param fn
     *            the function name
     * @param members
     *            the members as authored
     * @param ctx
     *            the evaluation context
     * @param dataset
     *            the call's {@code domain=} literal, or {@code null} without one
     * @return the group column names, prefixes resolved
     */
    static List<String> groupNames(String fn, List<GroupSplice.Member> members,
            EvaluationContext ctx, @Nullable String dataset)
    {
        return resolvePrefixes(GroupSplice.splices(members) ? spliceGroup(fn, members, ctx, dataset)
                : GroupSplice.names(members), ctx);
    }


    /**
     * The memo key of a grouped call for this run: the canonical call text, plus the spliced names
     * when any member splices (D-W6-8: the derived contexts of one execution share the memo, and
     * their variables maps may resolve a {@code $} list differently).
     *
     * @param canonical
     *            the canonical call text
     * @param members
     *            the members as authored
     * @param groupNames
     *            the names of this run ({@link #groupNames})
     * @return the memo key
     */
    static String memoKey(String canonical, List<GroupSplice.Member> members,
            List<String> groupNames)
    {
        return GroupSplice.splices(members) ? canonical + " group=" + groupNames : canonical;
    }


    /**
     * The authored members of a {@code group=} argument: a list literal's items, or the one
     * reference.
     */
    private static List<Expr> groupItems(String fn, Expr group)
    {
        if (group instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
        {
            @SuppressWarnings("unchecked")
            List<Expr> items = (List<Expr>) lit.value();
            return items;
        }
        if (group instanceof Expr.Ref)
        {
            return List.of(group);
        }
        throw new ExpressionException("argument '" + GROUP_PARAMETER + "' of '" + fn
                + "' takes a list of column references");
    }


    /**
     * The sided member {@code {left: X, right: Y}} (runbook W1b RO, R3; coordinator D9): legal
     * under {@code domain=} only — without it the two sides would name the same table. The right
     * side is a plain column of the {@code domain=} table; the left side a plain column of this
     * row's table or a qualified {@code J.X} of a declared {@code Match_Datasets} entry, read from
     * the row's bound {@code J} record exactly as a bare qualified member is ({@code RPR C2}, QK6;
     * {@code PLAN-engine-two-hop-sided-group-key} SK-D1: {@code {left: RELSPEC.PARENT, right:
     * BEREFID}} keys this row's parent, taken from its joined RELSPEC record, against the
     * {@code domain=} table's own {@code BEREFID}). No side is {@code --}, {@code $}, a list or a
     * call, and no column name carries a stray dot (SK-D7). A qualified left naming the right
     * side's own column is the bare qualified member's one spelling, never a sided one (SK-D3).
     */
    private static GroupSplice.Member sidedMember(String fn, Expr.SidedKey key,
            @Nullable String dataset)
    {
        String printed = ExpressionPrinter.print(new Expr.Lit(Expr.LitKind.SIDED, key));
        if (dataset == null)
        {
            throw new ExpressionException("argument '" + GROUP_PARAMETER + "' of '" + fn
                    + "' holds the sided member " + printed + " without domain= — a sided key"
                    + " names this row's column on the left and the domain= table's on the"
                    + " right; without domain= write the one column");
        }
        String left = sidedColumn(fn, printed, key.left(), true);
        String right = sidedColumn(fn, printed, key.right(), false);
        String qualifier = MatchDataset.qualifierOf(left);
        if (qualifier != null)
        {
            String bare = left.substring(qualifier.length() + 1);
            // SK-D3 (RPR C2, owner 2026-09-29: "I don't want this group=[{left: DM.RPATHCD,
            // right: RPATHCD}, RPHASE] but only a single group=[DM.RPATHCD, RPHASE]"): one
            // spelling per meaning. Letter case is ignored, as the column lookup ignores it.
            if (bare.equalsIgnoreCase(right))
            {
                throw new ExpressionException("argument '" + GROUP_PARAMETER + "' of '" + fn
                        + "': the sided member " + printed + " names " + bare
                        + " on both sides — write the qualified member " + left
                        + " bare: its grouped side is " + bare
                        + " (a qualified member has no sided spelling)");
            }
        }
        return new GroupSplice.Sided(left, right);
    }


    private static String sidedColumn(String fn, String printed, Expr side, boolean left)
    {
        if (side instanceof Expr.Ref ref)
        {
            // a COLUMN may still carry a dot (`AE.`, `A.B.C`: the lexer admits it, the DOTTED
            // classification wants exactly one with text on both sides) — never a column name
            // (CJ-2 C128 / C129, SK-D7)
            if (ref.kind() == OperandKind.COLUMN && ref.name().indexOf('.') < 0)
            {
                return ref.name();
            }
            if (left && ref.kind() == OperandKind.DOTTED_REF)
            {
                return ref.name();
            }
        }
        throw new ExpressionException("argument '" + GROUP_PARAMETER + "' of '" + fn + "': the "
                + (left ? "left side of " + printed
                        + " must be a plain column or a qualified J.X of a declared"
                        + " Match_Datasets entry, not " + ExpressionPrinter.print(side)
                        + " — the left side is read on this row's table, never spliced or"
                        + " prefixed"
                        : "right side of " + printed + " must be a plain column, not "
                                + ExpressionPrinter.print(side) + " — the right side is read on"
                                + " the domain= table, never spliced, prefixed or qualified"));
    }


    private static String groupMember(String fn, Expr item, @Nullable String dataset)
    {
        if (item instanceof Expr.Ref ref && ref.kind() == OperandKind.DOTTED_REF)
        {
            // ⭐ Under domain=, C2 of PLAN-rprfdy-offset-tp-join (owner 2026-09-29: "use
            // qualified variables in a group key … group=[DM.RPATHCD, RPHASE] as it is clear that
            // DM.RPATHCD joins to RPATHCD"): a qualified member names where the RECORD-side value
            // comes from — the rule's own Match_Datasets entry DM, read at the row's bound DM
            // record — and the unqualified RPATHCD is the same column of the grouped dataset.
            // ⭐ Without domain= (N5 lifted, MQ8, PLAN-merged-evaluation-table W3c) the grouped
            // dataset IS the evaluated one and DM.RPATHCD is a column of its one evaluation
            // table: the member groups the evaluated rows by the row's DM.RPATHCD
            // (GroupReadTable), exactly as the rule-level Grouping does (C3) — no other side.
            return ref.name();
        }
        if (item instanceof Expr.Ref ref && ref.kind() == OperandKind.WILDCARD_COLUMN
                && ref.name().indexOf('.') > 0)
        {
            // DM.--SEQ: a `--` inside a qualified member would resolve against different
            // datasets on the two sides — refused, as the join key refuses it.
            throw new ExpressionException("argument '" + GROUP_PARAMETER + "' of '" + fn
                    + "' names the qualified " + ref.name() + " with a `--` wildcard — the two"
                    + " sides of a qualified group member resolve against different datasets,"
                    + " so name the column explicitly");
        }
        return columnName(fn, GROUP_PARAMETER, item, dataset);
    }

    /**
     * The key of a {@code domain=} grouped call: a {@code group=} member keys TWO datasets — the
     * evaluated rows (the record side) and the {@code domain=} dataset (the grouped side) — exactly
     * like a join key, so it follows the join's rule ({@code REG-Q3}; owner 2026-10-09, QK14 (b):
     * <i>"only join on variables available in both data sets"</i>), bare and qualified alike:
     *
     * <ul>
     * <li>a member both sides carry keys both;</li>
     * <li>a member present on ONE side only leaves the key on both sides, with the
     * {@link KeyDropWarning} WARNING naming the rule (it used to key {@code ""} on the absent side,
     * so nothing matched; a qualified one was a rule ERROR, D-ABSENT — QK3);</li>
     * <li>a member absent from both sides stays in the key as {@code ""} on both — {@code EC-44}'s
     * "an absent group column partitions nothing", unchanged and silent (QK5 (a));</li>
     * <li>no member left on both sides while one was dropped for being on one side only is a rule
     * ERROR ({@link DegenerateGroupKeyException}; QK16 (b), owner 2026-10-11: <i>"B the rule
     * errors."</i> — never a silent aggregate over the whole {@code domain=} dataset).</li>
     * </ul>
     *
     * <p>
     * The record side reads a member on the evaluated rows' one table ({@link GroupReadTable}): a
     * bare name the primary's column (or the SUPP qualifier it delivers), a qualified {@code J.X}
     * the merged column of entry {@code J} (an unmatched row its type default, {@code D72a-1}; an
     * unresolvable name is simply absent), a sided {@code {left, right}} member its left column
     * (QK6) — a qualified left {@code J.X} the merged column of its entry
     * ({@code PLAN-engine-two-hop-sided-group-key}). The grouped side reads the unqualified name
     * ({@code X}), a sided member's right column. Decided once per evaluation, inside the
     * per-execution memo, so the WARNING is logged once per rule, dataset and call.
     * </p>
     */
    static final class SidedKey
    {

        private final List<String> groupedNames;

        private final IDataTable recordTable;

        private final List<String> recordNames;

        private final int[] recordColumns;

        private final List<@Nullable String> qualifiers;

        private final List<@Nullable DataValueType> sourceTypes;

        /**
         * Per qualified member, the lookup that answers its SOURCE column's content ({@code null}
         * for a bare member) — asked lazily by {@link #requireCompatible}, only when the kinds
         * disagree ({@code SVY OQ11}, B5 T7).
         */
        private final List<@Nullable JoinLookup> sourceLookups;

        private SidedKey(List<String> aGroupedNames, IDataTable aRecordTable,
                List<String> aRecordNames, List<@Nullable String> aQualifiers,
                List<@Nullable DataValueType> aSourceTypes,
                List<@Nullable JoinLookup> aSourceLookups)
        {
            groupedNames = List.copyOf(aGroupedNames);
            recordTable = aRecordTable;
            recordNames = List.copyOf(aRecordNames);
            qualifiers = java.util.Collections.unmodifiableList(new ArrayList<>(aQualifiers));
            sourceTypes = java.util.Collections.unmodifiableList(new ArrayList<>(aSourceTypes));
            sourceLookups = java.util.Collections.unmodifiableList(new ArrayList<>(aSourceLookups));
            recordColumns = GroupKeyIdentity.columnIndices(aRecordTable.getMetaData(), recordNames);
        }


        /**
         * The names to group the {@code domain=} dataset by — the members that stay in the key.
         *
         * @return the grouped side's names, position-wise with the record side's names
         */
        List<String> groupedNames()
        {
            return groupedNames;
        }


        /**
         * The names the record side reads, position-wise with {@link #groupedNames()} — a bare
         * member's name, a qualified {@code J.X}, a sided member's left column.
         *
         * @return the record side's names
         */
        List<String> recordNames()
        {
            return recordNames;
        }


        /**
         * The table the record side's names are read on — the evaluated table, grown by the merged
         * columns a qualified member needs (its rows are the evaluated table's, one for one).
         *
         * @return the record table
         */
        IDataTable recordTable()
        {
            return recordTable;
        }


        /**
         * The record side's key columns on {@link #recordTable()}, resolved once ({@code -1} for a
         * member both sides lack, which keys {@code ""} on both).
         *
         * @return the column indices
         */
        int[] recordColumns()
        {
            return recordColumns.clone();
        }


        /**
         * The record side's keyer: {@link GroupKeyIdentity#identityKey} over the kept members on
         * the record table — the derivation the grouped side's blocks were keyed by.
         *
         * @return the keyer
         */
        RowKey keyer()
        {
            IDataTable table = recordTable;
            int[] columns = recordColumns;
            return (_, _, row) -> GroupKeyIdentity.identityKey(table, columns, row);
        }


        /**
         * GKI Q2 over the kept members (owner 2026-09-27): a Char/Num pair between the grouped
         * column and the record column ERRORs the rule; a qualified member is judged against its
         * SOURCE column's declared type, read from its entry's lookup (the merged column maps
         * {@code MISSING}, which is no kind, to {@code STRING}), and named by its source entry
         * (C2); a member both sides lack is not judged.
         *
         * @param grouped
         *            the grouped dataset
         */
        void requireCompatible(IDataTable grouped)
        {
            DataTableMeta recordMeta = recordTable.getMetaData();
            for (int i = 0; i < groupedNames.size(); i++)
            {
                String qualifier = qualifiers.get(i);
                if (qualifier == null || recordColumns[i] < 0)
                {
                    GroupKeyIdentity.requireCompatibleKeyColumns(grouped,
                            List.of(groupedNames.get(i)), recordTable, List.of(recordNames.get(i)));
                    continue;
                }
                // the source column's DECLARED type: the joined column the group read appends
                // (GroupReadTable.resolve) maps MISSING (unknown, no kind — D4-R6a) to STRING,
                // which would judge a Char/Num pair no column has.
                // SVY OQ11 (B5 T7 / M2): the blankness too is the SOURCE column's, asked of the
                // entry's lookup — the merged column reads blank wherever no row matched (D72a-1)
                DataValueType declared = sourceTypes.get(i);
                JoinLookup lookup = sourceLookups.get(i);
                String sourceColumn = recordNames.get(i).substring(qualifier.length() + 1);
                GroupKeyIdentity.requireCompatibleKeyColumn(grouped, groupedNames.get(i), qualifier,
                        declared != null ? declared
                                : recordMeta.getColumn(recordColumns[i]).getType(),
                        lookup != null && lookup.sourceColumnIsBlank(sourceColumn));
            }
        }
    }


    /**
     * The per-group lists a {@code distinct} / {@code sequence} grouping memoises, with the record
     * side's keyer of a {@code domain=} grouping ({@link SidedKey#keyer()}; {@code null} without
     * {@code domain=}, where every row keys itself on the evaluated rows' one table).
     *
     * @param byKey
     *            one list per group key
     * @param keyer
     *            the record side's keyer, or {@code null}
     */
    record KeyedLists(Map<Object, List<Object>> byKey, @Nullable RowKey keyer)
    {

        /** No group: an absent target dataset, or an unexpanded {@code $}-reference. */
        static final KeyedLists NONE = new KeyedLists(Map.of(), null);
    }

    /** The WARNING sink of a read: {@code GroupedAggregate}'s own logger. */
    static final Consumer<String> LOG_WARNING = w -> LOGGER.log(System.Logger.Level.WARNING, w);

    /**
     * The inputs of a {@code domain=} grouped call's key decision, read by the call family's own
     * structural prelude ({@code keyInputs}): the {@code domain=} dataset as the call resolves it,
     * the members of this run (spliced, prefixes resolved) and the call's memo key
     * ({@link #memoKey}).
     *
     * @param fn
     *            the function name
     * @param grouped
     *            the {@code domain=} dataset
     * @param groupNames
     *            the members of this run
     * @param memoKey
     *            the call's memo key
     */
    record KeyInputs(String fn, IDataTable grouped, List<String> groupNames, String memoKey)
    {
    }

    /**
     * The {@link SidedKey} of a {@code domain=} grouped call, decided once per (rule, dataset,
     * call): memoised in the execution's aggregate memo under {@code "sidedKey:" + memoKey}, so
     * {@link GroupKeyPrepass} (which decides it before any row, {@code
     * PLAN-structural-group-key-check}) and the call's own read share one decision and one WARNING
     * per one-side member. A {@link DegenerateGroupKeyException} stores nothing.
     *
     * @param ctx
     *            the evaluation context (the record side)
     * @param fn
     *            the function name, for the WARNING and the ERROR
     * @param grouped
     *            the {@code domain=} dataset
     * @param groupNames
     *            the members of this run, prefixes resolved
     * @param memoKey
     *            the call's memo key ({@link #memoKey})
     * @param warn
     *            receives the WARNING text of each member present on one side only
     * @return the key
     * @throws DegenerateGroupKeyException
     *             no member is present on both sides while one is present on one side only
     */
    static SidedKey decidedSidedKey(EvaluationContext ctx, String fn, IDataTable grouped,
            List<String> groupNames, String memoKey, Consumer<String> warn)
    {
        Object memo = ctx.getAggregateMemo()
                .computeIfAbsent(
                        DatasetExpressionCache.keyOf(ctx.getTable(), "sidedKey:" + memoKey,
                                ctx.getDomainPrefix()),
                        () -> sidedKey(ctx, fn, grouped, groupNames, warn));
        SidedKey key = (SidedKey) Objects.requireNonNull(memo, "the memo never stores null");
        // PLAN-feature-finding-merge-function-partners: a recordable call site is reached when its
        // key is decided on the execution's own rows — the prepass before any row, or the read
        FunctionPartners.Execution partners = ctx.getFunctionPartners();
        if (partners != null)
        {
            partners.keyDecided(ctx, memoKey, grouped, key);
        }
        return key;
    }


    /**
     * Logs {@code warnings} — the key-drop texts {@link GroupKeyPrepass} collected — on this
     * class's logger, once, and empties the list (the {@code RuleRunner.logKeyDropWarnings} shape).
     *
     * @param warnings
     *            the WARNING texts, each naming its rule
     */
    static void logKeyDropWarnings(List<String> warnings)
    {
        for (String warning : warnings)
        {
            LOG_WARNING.accept(warning);
        }
        warnings.clear();
    }


    /**
     * Decides the {@link SidedKey} of a {@code domain=} grouped call over {@code grouped}, handing
     * {@code warn} a WARNING per member present on one side only. Metadata only: no row is read.
     *
     * @param ctx
     *            the evaluation context (the record side)
     * @param fn
     *            the function name, for the WARNING and the ERROR
     * @param grouped
     *            the {@code domain=} dataset
     * @param groupNames
     *            the members as authored, prefixes resolved
     * @param warn
     *            receives each WARNING text
     * @return the key
     * @throws DegenerateGroupKeyException
     *             no member is present on both sides while one is present on one side only
     */
    static SidedKey sidedKey(EvaluationContext ctx, String fn, IDataTable grouped,
            List<String> groupNames, Consumer<String> warn)
    {
        int n = groupNames.size();
        List<String> recordAll = new ArrayList<>(n);
        List<String> groupedAll = new ArrayList<>(n);
        List<@Nullable String> qualifiers = new ArrayList<>(n);
        for (String name : groupNames)
        {
            if (GroupSplice.Sided.isEncoded(name))
            {
                // SK-D6 (PLAN-engine-two-hop-sided-group-key): a sided member is decoded FIRST and
                // its qualifier taken from its left side — the encoded `RELSPEC.PARENT->BEREFID`
                // holds exactly one dot, so asking qualifierOf of the whole name reads RELSPEC off
                // it, and both sides (`RELSPEC.PARENT->BEREFID` / `PARENT->BEREFID`) are absent:
                // the member would key "" on both and the key silently degrade.
                String left = GroupSplice.Sided.leftOf(name);
                qualifiers.add(MatchDataset.qualifierOf(left));
                recordAll.add(left);
                groupedAll.add(GroupSplice.Sided.rightOf(name));
            }
            else
            {
                String qualifier = MatchDataset.qualifierOf(name);
                qualifiers.add(qualifier);
                recordAll.add(name);
                groupedAll.add(qualifier == null ? name : name.substring(qualifier.length() + 1));
            }
        }
        IDataTable recordTable = GroupReadTable.of(ctx, recordAll);
        DataTableMeta recordMeta = recordTable.getMetaData();
        DataTableMeta groupedMeta = grouped.getMetaData();
        String groupedName = Objects.requireNonNullElse(groupedMeta.getName(), "?");
        List<String> keptRecord = new ArrayList<>(n);
        List<String> keptGrouped = new ArrayList<>(n);
        List<@Nullable String> keptQualifiers = new ArrayList<>(n);
        List<@Nullable DataValueType> keptSourceTypes = new ArrayList<>(n);
        List<@Nullable JoinLookup> keptSourceLookups = new ArrayList<>(n);
        List<String> oneSided = new ArrayList<>(2);
        boolean anyJoins = false;
        for (int i = 0; i < n; i++)
        {
            boolean onRecord = recordMeta.getColumnIndex(recordAll.get(i)) >= 0;
            boolean onGrouped = groupedMeta.getColumnIndex(groupedAll.get(i)) >= 0;
            if (onRecord != onGrouped)
            {
                String key = KeyDropWarning.keyText(recordAll.get(i), groupedAll.get(i));
                oneSided.add(key);
                String qualifier = qualifiers.get(i);
                String carrier = !onRecord ? groupedName
                        : qualifier != null ? qualifier
                                : Objects.requireNonNullElse(recordMeta.getName(), "?");
                warn.accept("[" + Objects.requireNonNullElse(ctx.getRuleId(), "?") + "] " + fn
                        + " group=: " + KeyDropWarning.format(groupedName, key, carrier));
                continue;
            }
            anyJoins |= onRecord;
            keptRecord.add(recordAll.get(i));
            keptGrouped.add(groupedAll.get(i));
            keptQualifiers.add(qualifiers.get(i));
            keptSourceTypes.add(declaredSourceType(ctx, qualifiers.get(i), recordAll.get(i)));
            keptSourceLookups
                    .add(qualifiers.get(i) == null ? null : ctx.joins().get(qualifiers.get(i)));
        }
        if (!anyJoins && !oneSided.isEmpty())
        {
            throw new DegenerateGroupKeyException(fn, groupNames, groupedName, oneSided);
        }
        return new SidedKey(keptGrouped, recordTable, keptRecord, keptQualifiers, keptSourceTypes,
                keptSourceLookups);
    }


    /**
     * A qualified member's source column type as its entry DECLARES it
     * ({@link JoinLookup#declaredTypeOf}), or {@code null} for a bare member or a qualifier that
     * names no join (a SUPP-delivered column: the record table's own type is the declared one).
     */
    private static @Nullable DataValueType declaredSourceType(EvaluationContext ctx,
            @Nullable String qualifier, String name)
    {
        if (qualifier == null)
        {
            return null;
        }
        JoinLookup lookup = ctx.joins().get(qualifier);
        return lookup == null ? null
                : lookup.declaredTypeOf(name.substring(qualifier.length() + 1));
    }


    /**
     * {@code keep_missings=} from the bound slot (D9): the shipped default of every key-building
     * grouped evaluator is {@link GroupKeyPolicy#KEEP_MISSING_KEYS}; a boolean literal overrides
     * its disposition.
     */
    static GroupKeyPolicy readPolicy(String fn, @Nullable Expr keepMissings)
    {
        if (keepMissings == null)
        {
            return GroupKeyPolicy.KEEP_MISSING_KEYS;
        }
        if (!(keepMissings instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.BOOL)
        {
            throw new ExpressionException(
                    "`keep_missings` must be a boolean literal (true/false) on `" + fn + "`");
        }
        return GroupKeyPolicy.KEEP_MISSING_KEYS.withKeepMissings((Boolean) lit.value());
    }


    private static boolean readMissingValues(String fn, @Nullable Expr missingValues)
    {
        if (missingValues == null)
        {
            return false;
        }
        if (!(missingValues instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.STRING)
        {
            throw new ExpressionException(
                    "`missing_values` on `" + fn + "` must be `" + MISSING_VALUES_SKIP + "` or `"
                            + MISSING_VALUES_INDETERMINATE + "` (a string literal)");
        }
        String value = (String) lit.value();
        if (MISSING_VALUES_INDETERMINATE.equals(value))
        {
            return true;
        }
        if (MISSING_VALUES_SKIP.equals(value))
        {
            return false;
        }
        throw new ExpressionException("`missing_values` must be `" + MISSING_VALUES_SKIP + "` or `"
                + MISSING_VALUES_INDETERMINATE + "`, got `" + value + "`");
    }


    /**
     * DT4 (b) / T9 — {@code ties=} on {@code max_date} / {@code min_date}: a string literal of
     * {@link #TIES}, read once at load; absent ⇒ {@link #TIES_HULL}. ({@code max} declares no
     * {@code ties}, so the binder refuses it there.)
     */
    private static boolean readTies(String fn, @Nullable Expr ties)
    {
        if (ties == null)
        {
            return false;
        }
        if (!(ties instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.STRING)
        {
            throw new ExpressionException("`" + TIES_PARAMETER + "` on `" + fn + "` must be `"
                    + TIES_HULL + "` or `" + TIES_PRECISE + "` (a string literal)");
        }
        String value = (String) lit.value();
        if (!TIES.contains(value))
        {
            throw new ExpressionException("`" + TIES_PARAMETER + "` must be `" + TIES_HULL
                    + "` or `" + TIES_PRECISE + "`, got `" + value + "`");
        }
        return TIES_PRECISE.equals(value);
    }

    // -----------------------------------------------------------------------
    // The mechanism (evaluation time)
    // -----------------------------------------------------------------------

    /**
     * How a primary row derives the key it reads its group by —
     * {@link GroupKeyIdentity#identityKey} over the group names unless the grouping was formed over
     * a derived key (a {@code regex=} normalisation, {@link RecordCount}), in which case the
     * grouping supplies its own.
     */
    @FunctionalInterface
    interface RowKey
    {

        /**
         * The key of a primary row.
         *
         * @param meta
         *            the primary's metadata
         * @param primary
         *            the primary table
         * @param row
         *            the row
         * @return the key
         */
        Object of(DataTableMeta meta, IDataTable primary, int row);
    }


    /**
     * The answer of every row of the evaluated dataset, read straight by row — the
     * {@link Grouped#direct} channel of a grouping formed over that dataset itself.
     */
    @FunctionalInterface
    interface RowAnswers
    {

        /**
         * The answer of a row.
         *
         * @param row
         *            the absolute row of the evaluated dataset
         * @return its group's value, or the no-group answer; never {@code null}
         */
        IDataValue at(int row);
    }


    /**
     * The memoised per-execution grouping: one value per group key, the vector's declared type, —
     * when the grouping keys by something other than the group names' identity — the primary-side
     * key derivation, and — when the groups were formed over the evaluated dataset itself — the
     * primary row's answer read straight by row ({@code direct}: no key is derived per row, XCUT
     * PERF 3), else {@code null}.
     */
    record Grouped(Map<Object, IDataValue> byKey, DataValueType type, @Nullable RowKey keyer,
            @Nullable RowAnswers direct, boolean absentColumn, ColumnTypeGate.@Nullable Kind kind,
            BooleanSupplier blank)
    {

        /**
         * The grouping of a column target whose column — or {@code domain=} dataset — is absent: no
         * group, and a marker the broadcast reads to answer the call site's use-derived default (A1
         * of {@code PLAN-column-typed-function-absent-type}). The marker, not the kind, is what the
         * per-execution memo holds.
         */
        static final Grouped ABSENT_COLUMN = new Grouped(Map.of(), DataValueType.STRING, null, null,
                true);

        /** The {@link #direct} grouping's one {@code byKey} entry: "a group was formed". */
        private static final Object ANY_GROUP = new Object();

        private static final IDataValue ANY_GROUP_CELL = new net.cumba.datatable.values.DataValueLong(
                0L);

        /**
         * The grouping takes <b>ownership</b> of {@code byKey} (every builder hands over a map it
         * built for this grouping and never touches again), so it is wrapped, not copied — a copy
         * per execution of every block map was the second of two (W5/W6 L2).
         */
        Grouped
        {
            byKey = java.util.Collections.unmodifiableMap(byKey);
        }


        /**
         * A grouping whose answers' kind is their declared type's ({@code ColumnTypeGate.kindOf})
         * and which is never blank — every builder but a computed or column target's
         * ({@link GroupedAggregate#groupTarget}, typed-number terminal review H1 / M2).
         */
        Grouped(Map<Object, IDataValue> byKey, DataValueType type, @Nullable RowKey keyer,
                @Nullable RowAnswers direct, boolean absentColumn)
        {
            this(byKey, type, keyer, direct, absentColumn, ColumnTypeGate.kindOf(type),
                    Grouped::neverBlank);
        }


        Grouped(Map<Object, IDataValue> byKey, DataValueType type, @Nullable RowKey keyer,
                @Nullable RowAnswers direct)
        {
            this(byKey, type, keyer, direct, false);
        }


        /** The blankness of a grouping that always holds a value (a count). */
        private static boolean neverBlank()
        {
            return false;
        }


        Grouped(Map<Object, IDataValue> byKey, DataValueType type, @Nullable RowKey keyer)
        {
            this(byKey, type, keyer, null);
        }


        /**
         * A grouping over the evaluated dataset's own rows that answers BY ROW
         * ({@code PLAN-corej-memory-footprint} §2.5: {@code record_count} over its
         * {@code GroupIndex}) and keeps no key map: {@code byKey} only tells {@link #broadcast}
         * whether any group was formed (no group: one constant answer for every row).
         *
         * @param type
         *            the answers' type
         * @param anyGroup
         *            whether a group was formed
         * @param direct
         *            the answer of each row
         * @return the grouping
         */
        static Grouped direct(DataValueType type, boolean anyGroup, RowAnswers direct)
        {
            return new Grouped(anyGroup ? Map.of(ANY_GROUP, ANY_GROUP_CELL) : Map.of(), type, null,
                    direct);
        }


        /**
         * The answer of every row of the primary, by row: one slot per row, pre-filled with
         * {@code absent} and overwritten with each block's value over the block's own rows — only
         * valid when the blocks were formed over the primary table itself.
         */
        static RowAnswers perRow(int rowCount, IDataValue absent,
                List<IndexHelper.GroupBlock> blocks, IntFunction<IDataValue> valueOfBlock)
        {
            IDataValue[] answers = new IDataValue[rowCount];
            java.util.Arrays.fill(answers, absent);
            for (int b = 0; b < blocks.size(); b++)
            {
                IDataValue value = valueOfBlock.apply(b);
                IndexHelper.GroupBlock block = blocks.get(b);
                int size = block.size();
                for (int i = 0; i < size; i++)
                {
                    answers[block.row(i)] = value;
                }
            }
            return row -> row < answers.length ? answers[row] : absent;
        }
    }

    /**
     * The refusal of a second group under an earlier group's key — the free check every grouped
     * reader makes when it files its groups by key (review RB7b L4): the groups ARE the identity
     * partition ({@code GroupIndex}), so two of them never share a key, and one that did would
     * silently overwrite the first group's answer. Reaching it is an engine defect.
     *
     * @param fn
     *            the function
     * @param key
     *            the key two groups share
     * @return the exception to throw
     */
    static IllegalStateException sharedKey(String fn, Object key)
    {
        return new IllegalStateException(
                fn + ": two groups share the key " + key + " — the grouping is not the identity");
    }


    /**
     * One answer for every row, as a {@link ConstVector} (combined review of runbook W2–W8, XCUT
     * PERF 2): the constant pays no per-row carrier and is what a dataset-level hand-over reads for
     * free ({@code BindingValue.handOver}). The carrier is exactly the one a typed computed vector
     * builds per row ({@link TypedValue#typedCell}, the cell's identity kept — D85c); the payload
     * is what a dataset-level hand-over has always answered for it: a numeric cell's number,
     * otherwise the cell's resolved text ({@code null} for a missing).
     *
     * @param type
     *            the declared type
     * @param cell
     *            the answer
     * @return the constant vector
     */
    static ConstVector constantCell(DataValueType type, IDataValue cell)
    {
        return constantCell(type, cell, null);
    }


    /**
     * {@link #constantCell(DataValueType, IDataValue)} with a definite kind
     * ({@code PLAN-corej-typed-number-carriers} TN-2): a dataset-level answer read from a column
     * ({@code max}, {@code read_value}) carries the column's kind; an absent-column default carries
     * none.
     */
    static ConstVector constantCell(DataValueType type, IDataValue cell,
            ColumnTypeGate.@Nullable Kind definiteKind)
    {
        // promoted into ConstVector.ofCell (PLAN-feature-null-free-value-channel-target NV5 (2)):
        // every broadcast of a cell is built there, the former null broadcasts included
        return ConstVector.ofCell(type, cell, definiteKind);
    }


    /**
     * Groups the target table and broadcasts the per-group values to every row of the evaluated
     * dataset.
     *
     * @param run
     *            the evaluation run (its context is the primary)
     * @param fn
     *            the function name (for the EC-44 log context and the error messages)
     * @param target
     *            the target expression
     * @param dataset
     *            the {@code domain=} dataset, or {@code null} for the primary
     * @param filter
     *            the filter, or {@code null}
     * @param members
     *            the {@code group=} members (non-empty), spliced for this run ({@link #groupNames})
     * @param policy
     *            the missing-key policy
     * @param canonical
     *            the canonical call text (the memo key, plus the spliced names — {@link #memoKey})
     * @param aggregator
     *            the block aggregator
     * @param rowAggregator
     *            the block aggregator fused with the row its answer was read from — asked instead
     *            of {@code aggregator} only for a recordable call site ({@link FunctionPartners});
     *            every other call never calls it
     * @param noGroup
     *            the value of a primary row whose key has no group, by the target's type
     * @param site
     *            the authored call — an absent column target answers its use-derived default (A1) —
     *            or {@code null}, when an absent column keeps the {@code noGroup} answer
     * @return the broadcast vector
     */
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Vector broadcast(EvalRun run, String fn, Expr target, @Nullable String dataset,
            @Nullable Expr filter, List<GroupSplice.Member> members, GroupKeyPolicy policy,
            String canonical, Aggregator aggregator, RowAggregator rowAggregator,
            java.util.function.Function<DataValueType, IDataValue> noGroup,
            Expr.@Nullable Call site)
    {
        EvaluationContext ctx = run.ctx();
        List<String> groupNames = groupNames(fn, members, ctx, dataset);
        String memoKey = memoKey(canonical, members, groupNames);
        return broadcast(run, memoKey, () -> groupTarget(ctx, fn, target, dataset, filter,
                groupNames, memoKey, policy, aggregator, rowAggregator, noGroup), noGroup, site);
    }


    /**
     * The broadcast half on its own: memoises {@code grouping} for the execution under
     * {@code memoKey} and hands every row of the evaluated dataset its group's value.
     *
     * @param run
     *            the evaluation run (its context is the primary)
     * @param memoKey
     *            the memo key text — the canonical call, plus whatever the grouping depends on
     *            beyond it (D-W6-8)
     * @param grouping
     *            forms the groups (run once per execution); a grouping that is not answered by row
     *            ({@link Grouped#direct()}) supplies its {@link RowKey} (a {@code domain=} grouping
     *            its {@link SidedKey}'s)
     * @param noGroup
     *            the value of a primary row whose key has no group, by the vector's type
     * @return the broadcast vector
     */
    static Vector broadcast(EvalRun run, String memoKey,
            java.util.function.Supplier<Grouped> grouping,
            java.util.function.Function<DataValueType, IDataValue> noGroup)
    {
        return broadcast(run, memoKey, grouping, noGroup, null);
    }


    /**
     * {@link #broadcast(EvalRun, String, java.util.function.Supplier, java.util.function.Function)}
     * at a column-typed call site: a grouping that is {@link Grouped#absentColumn() absent} answers
     * the site's use-derived default ({@link ColumnTypedAbsence}, A1) instead of the no-group
     * answer.
     */
    private static Vector broadcast(EvalRun run, String memoKey,
            java.util.function.Supplier<Grouped> grouping,
            java.util.function.Function<DataValueType, IDataValue> noGroup,
            Expr.@Nullable Call site)
    {
        EvaluationContext ctx = run.ctx();
        IDataTable primary = ctx.getTable();
        Object memo = ctx.getAggregateMemo().computeIfAbsent(
                DatasetExpressionCache.keyOf(primary, memoKey, ctx.getDomainPrefix()),
                grouping::get);
        Grouped grouped = (Grouped) Objects.requireNonNull(memo, "the memo never stores null");
        IDataValue absent = noGroup.apply(grouped.type());
        Map<Object, IDataValue> byKey = grouped.byKey();
        // Under domain= the grouping decided its SidedKey before forming any group, so a
        // QK16 ERROR does not depend on whether the grouped side formed a group (review round 1
        // of PLAN-rprfdy-offset-tp-join, lane 2 L2), and it carries the record side's keyer.
        if (byKey.isEmpty())
        {
            if (grouped.absentColumn() && site != null)
            {
                // A1: the absent column's use-derived default, decided by the evaluating call's
                // site once per evaluation — after the memo, which holds no kind.
                return ColumnTypedAbsence.answer(run, site);
            }
            // One answer for every row (XCUT PERF 2): a constant, not a per-row carrier.
            return constantCell(grouped.type(), absent, grouped.kind());
        }
        RowAnswers direct = grouped.direct();
        if (direct != null)
        {
            // The groups were formed over the evaluated dataset itself: each row reads its own
            // block's answer by row, with no key derived per row (XCUT PERF 3).
            return ComputedVector.typedOfKind(run.rowCount(), grouped.type(), grouped.kind(),
                    grouped.blank(), direct::at);
        }
        DataTableMeta meta = primary.getMetaData();
        // A non-empty byKey without `direct` was formed with a keyer (groupTarget), so it is
        // never null here (CJ-2 C96).
        RowKey keyer = Objects.requireNonNull(grouped.keyer(),
                "a keyed grouping carries its keyer");
        return ComputedVector.typedOfKind(run.rowCount(), grouped.type(), grouped.kind(),
                grouped.blank(), row ->
                {
                    IDataValue v = byKey.get(keyer.of(meta, primary, row));
                    return v != null ? v : absent;
                });
    }


    @SuppressWarnings("checkstyle:ParameterNumber")
    private static Grouped groupTarget(EvaluationContext ctx, String fn, Expr target,
            @Nullable String dataset, @Nullable Expr filter, List<String> groupNames,
            String memoKey, GroupKeyPolicy policy, Aggregator aggregator,
            RowAggregator rowAggregator,
            java.util.function.Function<DataValueType, IDataValue> noGroup)
    {
        boolean foreign = dataset != null;
        IDataTable table = keyedTable(ctx, target, dataset, groupNames);
        if (table == null)
        {
            // Q17-a: an absent `domain` dataset answers the function's own no-value — every
            // primary row reads the no-group default; for a column target, the absent column's
            // use-derived default (A1), applied by the broadcast at the call site — as an absent
            // column target does (A1, as an absent dataset; keyedTable).
            return target instanceof Expr.Ref ? Grouped.ABSENT_COLUMN
                    : new Grouped(Map.of(), DataValueType.STRING, null);
        }
        DataTableMeta meta = table.getMetaData();
        IntFunction<IDataValue> cellAt;
        DataValueType type;
        // typed-number terminal review H1 / M2: the answers' kind and blankness — a column
        // target's from its column (its declared type; ECT-Q5 ⓐ, as the authored name), a
        // computed target's from its vector (its definite kind — a STRING declared because the
        // type is unknown states none — and its own blankness)
        ColumnTypeGate.Kind kind;
        BooleanSupplier blank;
        if (target instanceof Expr.Ref ref && ref.kind() != OperandKind.OPERATION_REF)
        {
            // The fast path (every corpus site): a direct column read, no compile. A $-binding
            // (W1b DT) is a computed target: evaluated below, pre-resolved — never a column
            // named `$x`.
            // never absent here: keyedTable answered null for an absent column target (A1)
            int colIdx = meta.getColumnIndex(resolvePrefix(ref.name(), ctx));
            IDataTableColumn column = table.getColumn(colIdx);
            cellAt = column::getDataValue;
            type = meta.getColumn(colIdx).getType();
            kind = ColumnTypeGate.kindOf(type);
            blank = new net.cumba.corej.core.expr.eval.ColumnVector(null, column, type)::isBlank;
        }
        else
        {
            // D14 / D119c: a computed target, evaluated over the target table on its own context
            // (the retired computed-target materialiser's shape — D76: its own type expectations
            // decide the
            // absent-column default).
            Vector v = ExprCompiler.evaluateValueExpression(target,
                    targetContext(ctx, table, foreign, List.of(target)));
            cellAt = row -> v.value(row).cell();
            type = v.declaredType();
            kind = v.definiteKind();
            blank = () -> ColumnTypeGate.isBlankVector(v);
        }
        BitSet keep = filterMask(ctx, table, filter, foreign);
        // Under domain= the key is the members both sides carry (SidedKey: REG-Q3 / QK14 / QK16);
        // without it every member is a column of the evaluated rows' one table (W3c), EC-44's.
        SidedKey sided = foreign ? decidedSidedKey(ctx, fn, table, groupNames, memoKey, LOG_WARNING)
                : null;
        IndexHelper.Grouping grouping = IndexHelper.groupByPresent(table,
                sided != null ? sided.groupedNames() : groupNames, logContext(ctx, fn), policy);
        List<IndexHelper.GroupBlock> blocks = grouping.blocks();
        IDataValue[] blockValues = new IDataValue[blocks.size()];
        // Every block writes its key with a value (never skip): a row of the block always reads its
        // own block's answer. The groups ARE the identity partition (GroupIndex), so two blocks
        // never share a key (the retired per-block key tripwire, §1.3 item 3).
        Map<Object, IDataValue> results = new java.util.LinkedHashMap<>(
                Math.max(16, blockValues.length * 2));
        // PLAN-feature-finding-merge-function-partners FP-D6: a recordable call site — a keyed
        // RECORD call evaluated on the execution's own rows — also keeps, per group key, the real
        // row its answer was read from; every other call allocates nothing and asks nothing more
        FunctionPartners.Execution partners = sided == null ? null : ctx.getFunctionPartners();
        ObjectIntIndex selected = partners != null && partners.records(ctx, memoKey, table)
                ? new ObjectIntIndex(blockValues.length)
                : null;
        for (int b = 0; b < blockValues.length; b++)
        {
            IndexHelper.GroupBlock block = blocks.get(b);
            // one pass per block either way (RV-P24a L3): a recordable site asks the fused
            // aggregator for the value and its row together, every other call the value alone
            int row = -1;
            if (selected != null)
            {
                row = recordedRow(
                        rowAggregator.aggregateRow(cellAt, block, keep, type, blockValues, b));
            }
            else
            {
                blockValues[b] = aggregator.aggregate(cellAt, block, keep, type);
            }
            Object key = block.key();
            if (results.put(key, blockValues[b]) != null)
            {
                throw sharedKey(fn, key);
            }
            if (selected != null)
            {
                selected.put(key, row < 0 ? ObjectIntIndex.ABSENT
                        : Math.toIntExact(table.getRealRowIndex(row)));
            }
        }
        if (partners != null && selected != null && sided != null)
        {
            partners.recorded(ctx, memoKey,
                    new FunctionPartners.Recording(sided.keyer(), selected));
        }
        if (sided == null)
        {
            // The groups are the evaluated dataset's own (its rows, GroupReadTable's merged
            // columns beside them): every row's answer is written straight from its block (XCUT
            // PERF 3); the key map stays for the empty-grouping test.
            return new Grouped(results, type, null,
                    Grouped.perRow(Math.toIntExact(table.getRowCount()), noGroup.apply(type),
                            blocks, b -> blockValues[b]),
                    false, kind, blank);
        }
        // GKI Q2 (owner 2026-09-27): a Char/Num key pair between the grouped table and the
        // evaluated one ERRORs the rule instead of silently matching no row. Once per evaluation,
        // never per row. A qualified member is judged against its merged column's type (C2).
        sided.requireCompatible(table);
        // Built for this grouping and handed over — Grouped wraps it, never copies (W5/W6 L2).
        return new Grouped(results, type, sided.keyer(), null, false, kind, blank);
    }


    /**
     * The structural prelude of the target grouping ({@code max}, {@code max_date},
     * {@code min_date}, {@code read_value} with {@code group=}), shared by its read
     * ({@code groupTarget}) and {@link GroupKeyPrepass}: the target table
     * ({@link #resolveTarget(EvaluationContext, String, List)}: a split family unions, an
     * un-unionable split ERRORs), or {@code null} when the call forms no group — an absent dataset
     * (Q17-a) or an absent column target (A1). A computed target has no exit.
     */
    static @Nullable IDataTable keyedTable(EvaluationContext ctx, Expr target,
            @Nullable String dataset, List<String> groupNames)
    {
        IDataTable table = resolveTarget(ctx, dataset, targetNames(target, groupNames));
        if (table != null && target instanceof Expr.Ref ref
                && ref.kind() != OperandKind.OPERATION_REF
                && table.getMetaData().getColumnIndex(resolvePrefix(ref.name(), ctx)) < 0)
        {
            return null;
        }
        return table;
    }


    /**
     * The key inputs of a {@code domain=} target grouping for {@link GroupKeyPrepass}, or
     * {@code null} when the call keys nothing ({@link #keyedTable}'s exits, or no member this run).
     */
    static @Nullable KeyInputs keyInputs(EvaluationContext ctx, String fn, Expr target,
            @Nullable String dataset, List<GroupSplice.Member> members, String canonical)
    {
        if (dataset == null || members.isEmpty())
        {
            return null;
        }
        List<String> names = groupNames(fn, members, ctx, dataset);
        IDataTable table = names.isEmpty() ? null : keyedTable(ctx, target, dataset, names);
        return table == null ? null
                : new KeyInputs(fn, table, names, memoKey(canonical, members, names));
    }


    /**
     * The key inputs of a {@code max} / {@code max_date} / {@code min_date} call
     * ({@link #keyInputs(EvaluationContext, String, Expr, String, List, String)}).
     */
    static @Nullable KeyInputs keyInputs(EvaluationContext ctx, Expr.Call call)
    {
        Spec spec = spec(call);
        return keyInputs(ctx, spec.function(), spec.target(), spec.dataset(), spec.members(),
                spec.canonical());
    }


    /**
     * The target table: the primary for no {@code domain=}, else the named dataset through
     * {@link SplitDomainResolution} (a split family unions, an un-unionable split ERRORs — the
     * {@code read_value} route), or {@code null} when the study lacks it.
     */
    static @Nullable IDataTable resolveTarget(EvaluationContext ctx, @Nullable String dataset,
            List<String> names)
    {
        return dataset == null ? GroupReadTable.of(ctx, names) : resolveTarget(ctx, dataset);
    }


    /**
     * The column names a call reads on its target table by name: the target when it is a column
     * reference, and the group names.
     */
    static List<String> targetNames(@Nullable Expr target, List<String> groupNames)
    {
        if (!(target instanceof Expr.Ref ref))
        {
            return groupNames;
        }
        List<String> out = new ArrayList<>(groupNames.size() + 1);
        out.add(ref.name());
        out.addAll(groupNames);
        return out;
    }


    /**
     * The target table: the primary for no {@code domain=} (as it is — callers that read names on
     * it take {@link #resolveTarget(EvaluationContext, String, List)}), else the named dataset.
     */
    static @Nullable IDataTable resolveTarget(EvaluationContext ctx, @Nullable String dataset)
    {
        if (dataset == null)
        {
            return ctx.getTable();
        }
        // SDF-D4 / D5: domain="--" is the evaluated dataset's own domain family (the exactly
        // named member included), never a name looked up
        return isOwnFamily(dataset)
                ? SplitDomainResolution.resolveOwnFamilyOrThrow(ctx.getDatasetResolver(),
                        ctx.getTable(), ctx.getRuleId())
                : SplitDomainResolution.resolveTableOrThrow(ctx.getDatasetResolver(),
                        datasetName(dataset, ctx), ctx.getRuleId());
    }


    /**
     * Whether a {@code domain=} literal names the evaluated dataset's own family — exactly
     * {@code "--"} ({@code PLAN-engine-gap-split-domain-family-seq} SDF-D4): the one spelling under
     * which {@code --} columns are admitted (SDF-D8). {@code domain="LB"} with {@code --SEQ} stays
     * refused: a literal names a dataset the load-time reader cannot know to be the primary's own.
     *
     * @param dataset
     *            the authored {@code domain=} literal, or {@code null}
     * @return {@code true} for {@code "--"}
     */
    public static boolean isOwnFamily(@Nullable String dataset)
    {
        return SplitDomainResolution.OWN_FAMILY_LITERAL.equals(dataset);
    }


    /**
     * The {@code domain=} dataset as it names a table of the study: a {@code --} in the literal
     * ({@code domain="SUPP--"}) resolves against the evaluated dataset exactly as
     * {@code Match_Datasets} names and the cross-dataset metadata functions resolve it
     * ({@link DatasetIdentity#resolveDatasetWildcard}: {@code SUPP--} / {@code SQAP--} is the
     * supplemental family of the evaluated dataset's domain code — {@code SUPPAE} on {@code AE},
     * {@code SUPPLB} on {@code LBCH} (the whole LB family), {@code SQAPMH} on {@code APMH}
     * ({@code PLAN-split-supp-resolution} Q6, D6, D10); on a {@code SUPPAE} primary Fix #33's
     * parent prefix, {@code SUPPAE} too). Combined review of runbook W2–W8, F-W8-2: the grouped
     * readers looked the literal {@code SUPP--} up verbatim and silently answered their
     * absent-dataset default, while {@code crossDatasetVariableMetadata} resolved it — one
     * spelling, two meanings. Serves {@code ReadValue}'s {@code domain=} as well.
     *
     * @param dataset
     *            the authored {@code domain=} dataset
     * @param ctx
     *            the evaluation context (its table is the evaluated dataset)
     * @return the dataset name to resolve
     */
    static String datasetName(String dataset, EvaluationContext ctx)
    {
        String resolved = DatasetIdentity.resolveDatasetWildcard(dataset, ctx.getTable());
        return resolved != null ? resolved : dataset;
    }


    /**
     * The {@code filter=} mask over {@code table}, or {@code null} for no filter: under
     * {@code domain=} over the target table's own context, without it over the evaluated record's
     * ({@link #targetContext}).
     */
    static @Nullable BitSet filterMask(EvaluationContext ctx, IDataTable table,
            @Nullable Expr filter, boolean foreign)
    {
        return filter == null ? null
                : NativeExprEvaluator.evaluate(filter,
                        targetContext(ctx, table, foreign, List.of(filter)));
    }


    /**
     * The context a filter or a computed target is evaluated on. Under {@code domain=} the target
     * table's own ({@link #tableContext}: no joins, no SUPP merge — its references are columns of
     * that dataset). Without it the target table is the evaluated dataset itself, and its
     * references read exactly as the Check's do (W3c, N16 and N5 per MQ8): a qualified {@code J.X}
     * through the rule's join, a bare SUPP qualifier through the merge — the evaluated table with
     * the joins, the merged view, the SUPP flag and memo of {@code ctx}, under the expression's own
     * type expectations (D76). Either way the rule's {@code $}-bindings the roots read arrive
     * PRE-RESOLVED ({@link #broadcastBindings}), never as {@code ctx}'s variables map.
     */
    static EvaluationContext targetContext(EvaluationContext ctx, IDataTable table, boolean foreign,
            List<Expr> roots)
    {
        if (foreign)
        {
            return tableContext(ctx, table, roots);
        }
        TypeExpectations expectations = TypeExpectations.of(roots);
        IDataTable primary = ctx.getTable();
        // RunFacts: a filter= / target reads the run's providers (library — whose CDASH roster
        // places the table read, DS-D14 — define, dictionaries), define presence, collected-date
        // tokens (DS-D13) and shared cache, as the Check does
        return RunFacts.from(ctx).table(primary).ruleId(ctx.getRuleId())
                .suppMerge(ctx.isSuppMerge()).mergedView(ctx.getMergedView())
                .domainName(primary.getMetaData().getName())
                // the evaluated dataset itself, so its class reads as in the Check (EG-CG-W5S-1)
                .className(ctx.getClassName()).datasetResolver(ctx.getDatasetResolver())
                // CL-OD L1: codetable=ds_domain() in a filter= reads only an id the Include names
                .scopeDomainsInclude(ctx.getScopeDomainsInclude())
                .variables(broadcastBindings(ctx, roots))
                .numericExpectedColumns(expectations.numericDefaultColumns())
                .numericExpectedDynamicSites(expectations.numericDynamicSites()).build();
    }


    /**
     * The {@code $}-bindings {@code roots} read, each resolved NOW against {@code ctx} — the rule's
     * own dataset — to its hand-over value ({@link EvaluationContext#resolveVariable}: the raw
     * dataset-level value; a missing one is a present {@code null} entry, so the reader sees a
     * missing value, not an unknown name). W1a BS3 ({@code PLAN-binding-substitutability} C16,
     * coordinator decision 2): the filter runs in the TARGET table's context, and a compiled
     * binding evaluates lazily against whatever table reads it ({@link BindingValue#handOver}), so
     * passing {@code ctx.getVariables()} through would evaluate {@code $c: distinct(FLAG)} over the
     * target — the wrong table. A per-row binding is refused at load ({@code ListOperandLevel});
     * its Vector reaching this point is a rule ERROR, never a silent row-0 read.
     *
     * @param ctx
     *            the rule's context (the primary)
     * @param roots
     *            the expressions evaluated on the derived context
     * @return the variables map of the derived context — empty when the roots read no binding
     */
    static Map<String, Object> broadcastBindings(EvaluationContext ctx, List<Expr> roots)
    {
        Map<String, Object> out = null;
        for (Expr root : roots)
        {
            out = collectBroadcastBindings(root, ctx, out);
        }
        return out == null ? Map.of() : out;
    }


    private static @Nullable Map<String, Object> collectBroadcastBindings(Expr e,
            EvaluationContext ctx, @Nullable Map<String, Object> out)
    {
        Map<String, Object> acc = out;
        switch (e)
        {
        case Expr.Ref ref ->
        {
            if (ref.kind() == OperandKind.OPERATION_REF
                    && (acc == null || !acc.containsKey(ref.name())))
            {
                Object value = ctx.resolveVariable(ref.name());
                if (value instanceof Vector)
                {
                    throw new net.cumba.corej.core.expr.RuleDefinitionException("the binding "
                            + ref.name() + " is a per-row value and cannot be read inside filter="
                            + " — a filter runs over the target dataset's rows, so a $-reference"
                            + " inside it must hold one dataset-level value");
                }
                if (acc == null)
                {
                    acc = new java.util.HashMap<>(); // a HashMap: a missing value is a null entry
                }
                acc.put(ref.name(), value);
            }
        }
        case Expr.Call call ->
        {
            for (Expr a : call.args())
            {
                acc = collectBroadcastBindings(a, ctx, acc);
            }
            for (Expr a : call.kwargs().values())
            {
                acc = collectBroadcastBindings(a, ctx, acc);
            }
        }
        case Expr.Binary binary ->
        {
            acc = collectBroadcastBindings(binary.left(), ctx, acc);
            acc = collectBroadcastBindings(binary.right(), ctx, acc);
        }
        case Expr.And and ->
        {
            for (Expr p : and.parts())
            {
                acc = collectBroadcastBindings(p, ctx, acc);
            }
        }
        case Expr.Or or ->
        {
            for (Expr p : or.parts())
            {
                acc = collectBroadcastBindings(p, ctx, acc);
            }
        }
        case Expr.Not not -> acc = collectBroadcastBindings(not.inner(), ctx, acc);
        case Expr.Lit lit ->
        {
            if (lit.kind() == Expr.LitKind.LIST && lit.value() instanceof List<?> items)
            {
                for (Object item : items)
                {
                    if (item instanceof Expr inner)
                    {
                        acc = collectBroadcastBindings(inner, ctx, acc);
                    }
                }
            }
        }
        }
        return acc;
    }


    /** The EC-44 log context of a grouping: the rule id and the function name. */
    static String logContext(EvaluationContext ctx, String fn)
    {
        return (ctx.getRuleId() != null ? ctx.getRuleId() : "?") + " " + fn;
    }


    /**
     * A context scoped to {@code table} for the filter / the computed target: its own type
     * expectations (D76), the run's resolver and rule id, no joins — right-side only, by design
     * (the {@code MatchFilter} / {@code ReadValue} shape) — and, for the {@code $}-bindings the
     * roots read, their PRE-RESOLVED values ({@link #broadcastBindings}), never the rule's
     * variables map.
     */
    static EvaluationContext tableContext(EvaluationContext ctx, IDataTable table, List<Expr> roots)
    {
        TypeExpectations expectations = TypeExpectations.of(roots);
        // suppMerge(false): the declared SUPP merge serves the PRIMARY table only
        // (PLAN-operation-replacements §2.3 / §7) — a bare name in filter= or a computed target
        // is a column of the target table, never a qualifier of that table's own SUPP-- (combined
        // review of runbook W2–W8, W2 M3).
        // RunFacts: the run's providers — the library and the define place THIS table (never the
        // outer one, DS-D14 / pack review L4) — dictionaries, tokens and shared cache
        return RunFacts.from(ctx).table(table).ruleId(ctx.getRuleId()).suppMerge(false)
                .domainName(table.getMetaData().getName()).datasetResolver(ctx.getDatasetResolver())
                // CL-OD L1: the rule's Include, so a codetable=ds_domain() read here is held to it
                .scopeDomainsInclude(ctx.getScopeDomainsInclude())
                .variables(broadcastBindings(ctx, roots))
                .numericExpectedColumns(expectations.numericDefaultColumns())
                .numericExpectedDynamicSites(expectations.numericDynamicSites()).build();
    }


    static List<String> resolvePrefixes(List<String> names, EvaluationContext ctx)
    {
        List<String> out = new ArrayList<>(names.size());
        for (String name : names)
        {
            out.add(resolvePrefix(name, ctx));
        }
        return out;
    }


    /**
     * A {@code --} still present at evaluation (the per-dataset specialisation normally resolves it
     * before the call is compiled, D77) resolves against the run's domain prefix, exactly as the
     * retired executor's {@code resolvePrefixes} did.
     */
    static String resolvePrefix(String name, EvaluationContext ctx)
    {
        String prefix = ctx.getDomainPrefix();
        return prefix != null && name.contains("--") ? name.replace("--", prefix) : name;
    }

    // -----------------------------------------------------------------------
    // The aggregators
    // -----------------------------------------------------------------------


    /**
     * {@code max}: the winning cell, ranked by its own type (see the class comment).
     *
     * @param cellAt
     *            the target cell by absolute row
     * @param rows
     *            the block's rows
     * @param keep
     *            the filter mask, or {@code null}
     * @return the block's value
     */
    static IDataValue maxOf(IntFunction<IDataValue> cellAt, IndexHelper.Rows rows,
            @Nullable BitSet keep)
    {
        MissingScan scan = new MissingScan();
        IDataValue bestNumeric = null;
        // The winning cell's number, read once (W5/W6 L3: re-reading getValue() per comparison
        // re-boxed it).
        Number bestNumber = null;
        boolean numeric = true;
        // The text ranking's candidates, filled only once a textual candidate is seen (a numeric
        // target never allocates beyond the two empty lists).
        List<IDataValue> candidates = new ArrayList<>(0);
        List<String> texts = new ArrayList<>(0);
        int rowsSize = rows.size();
        for (int i = 0; i < rowsSize; i++)
        {
            int r = rows.row(i);
            if (keep != null && !keep.get(r))
            {
                continue;
            }
            IDataValue cell = cellAt.apply(r);
            if (scan.absorb(cell))
            {
                continue;
            }
            // The numeric payload first (W5/W6 L3): a present, valid number is always a candidate
            // (its text is never blank), so it needs neither the text nor the code-point blank
            // scan that Extremes.extremeCandidate runs.
            if (numeric && cell.getValue() instanceof Number n && !cell.isMissingOrInvalid())
            {
                if (bestNumber == null || compareNumeric(n, bestNumber) > 0)
                {
                    bestNumeric = cell;
                    bestNumber = n;
                }
                continue;
            }
            String raw = Extremes.extremeCandidate(cell);
            if (raw == null)
            {
                continue; // a present blank / whitespace-only cell is no candidate (EC-51)
            }
            // A textual candidate: the block ranks as text. Candidates seen so far were numeric
            // (a computed target may mix); they join the text ranking by their own text.
            if (numeric)
            {
                numeric = false;
                if (bestNumeric != null)
                {
                    // Re-collect the numeric candidates as text, in row order, so the text
                    // ranking sees every candidate of the block.
                    // the rows before this one (ascending, so none is this row)
                    for (int j = 0; j < i; j++)
                    {
                        int again = rows.row(j);
                        if (keep != null && !keep.get(again))
                        {
                            continue;
                        }
                        IDataValue earlier = cellAt.apply(again);
                        String earlierRaw = TypedValue.missingIdentityOf(earlier) == null
                                ? Extremes.extremeCandidate(earlier)
                                : null;
                        if (earlierRaw != null)
                        {
                            candidates.add(earlier);
                            texts.add(earlierRaw);
                        }
                    }
                }
            }
            candidates.add(cell);
            texts.add(raw);
        }
        if (numeric)
        {
            return bestNumeric != null ? bestNumeric : scan.noCandidate(cellAt, rows, keep);
        }
        // A block turns textual only by admitting a textual candidate, so the text ranking holds
        // at least that one, and plain text order always answers (K3: no indeterminate arm).
        String winner = Objects.requireNonNull(Extremes.genericStringExtreme(texts, true),
                "a textual block holds the candidate that made it textual");
        return candidates.get(texts.indexOf(winner));
    }


    /**
     * {@code max_date} / {@code min_date}: the EC-46 / EC-51 date accumulator over the block's
     * candidates, in the call's {@code ties} mode; the winning cell (the answer is always one
     * candidate's own raw text, T4, so the lookup below finds it).
     */
    static IDataValue dateExtremeOf(IntFunction<IDataValue> cellAt, IndexHelper.Rows rows,
            @Nullable BitSet keep, boolean findMax, boolean missingIsIndeterminate, boolean precise)
    {
        MissingScan scan = new MissingScan();
        Extremes.DateExtreme extreme = new Extremes.DateExtreme(findMax, missingIsIndeterminate,
                precise);
        int rowsSize = rows.size();
        for (int i = 0; i < rowsSize; i++)
        {
            int r = rows.row(i);
            if (keep != null && !keep.get(r))
            {
                continue;
            }
            IDataValue cell = cellAt.apply(r);
            scan.absorb(cell);
            // A filtered-out row is not a candidate at all, so it is never "a missing candidate":
            // the disposition applies to the rows the function actually reads.
            extreme.addCell(cell);
        }
        String resolved = extreme.result();
        if (resolved == null)
        {
            return scan.noCandidate(cellAt, rows, keep);
        }
        for (int i = 0; i < rowsSize; i++)
        {
            int r = rows.row(i);
            if (keep != null && !keep.get(r))
            {
                continue;
            }
            IDataValue cell = cellAt.apply(r);
            if (resolved.equals(Extremes.extremeCandidate(cell)))
            {
                return cell;
            }
        }
        throw new IllegalStateException(
                "the date extreme " + resolved + " is none of the block's cells"); // the winner is
                                                                                   // one of the
                                                                                   // cells (CJ-2
                                                                                   // C51)
    }


    /**
     * {@code max}'s {@link RowAggregator} ({@code PLAN-feature-finding-merge-function-partners}
     * FP-D4, RV-P24a L3): {@link #maxOf}'s scan, read for read, that also keeps the row of the
     * winning cell and how many candidate rows tie with it — numerically when every candidate is a
     * present number (an equal number ties), else as text (the same candidate text ties). The value
     * it writes is {@link #maxOf}'s; a missing answer (no candidate won) names no row.
     *
     * @param cellAt
     *            the target cell by absolute row
     * @param rows
     *            the block's rows
     * @param keep
     *            the filter mask, or {@code null}
     * @param out
     *            receives the block's value at {@code at}
     * @param at
     *            the block's index
     * @return the winning row and its tie count ({@link #packRow}), or {@link #NO_ROW}
     */
    static long maxRowOf(IntFunction<IDataValue> cellAt, IndexHelper.Rows rows,
            @Nullable BitSet keep, IDataValue[] out, int at)
    {
        MissingScan scan = new MissingScan();
        IDataValue bestNumeric = null;
        Number bestNumber = null;
        int bestRow = -1;
        int ties = 0;
        boolean numeric = true;
        List<IDataValue> candidates = new ArrayList<>(0);
        List<String> texts = new ArrayList<>(0);
        // the rows of the text ranking's candidates, parallel to `candidates`
        int[] candidateRows = new int[0];
        int rowsSize = rows.size();
        for (int i = 0; i < rowsSize; i++)
        {
            int r = rows.row(i);
            if (keep != null && !keep.get(r))
            {
                continue;
            }
            IDataValue cell = cellAt.apply(r);
            if (scan.absorb(cell))
            {
                continue;
            }
            if (numeric && cell.getValue() instanceof Number n && !cell.isMissingOrInvalid())
            {
                int c = bestNumber == null ? 1 : compareNumeric(n, bestNumber);
                if (c > 0)
                {
                    bestNumeric = cell;
                    bestNumber = n;
                    bestRow = r;
                    ties = 1;
                }
                else if (c == 0)
                {
                    ties++;
                }
                continue;
            }
            String raw = Extremes.extremeCandidate(cell);
            if (raw == null)
            {
                continue;
            }
            if (numeric)
            {
                numeric = false;
                if (bestNumeric != null)
                {
                    for (int j = 0; j < i; j++)
                    {
                        int again = rows.row(j);
                        if (keep != null && !keep.get(again))
                        {
                            continue;
                        }
                        IDataValue earlier = cellAt.apply(again);
                        String earlierRaw = TypedValue.missingIdentityOf(earlier) == null
                                ? Extremes.extremeCandidate(earlier)
                                : null;
                        if (earlierRaw != null)
                        {
                            candidateRows = withRow(candidateRows, candidates.size(), again);
                            candidates.add(earlier);
                            texts.add(earlierRaw);
                        }
                    }
                }
            }
            candidateRows = withRow(candidateRows, candidates.size(), r);
            candidates.add(cell);
            texts.add(raw);
        }
        if (numeric)
        {
            if (bestNumeric == null)
            {
                out[at] = scan.noCandidate(cellAt, rows, keep);
                return NO_ROW;
            }
            out[at] = bestNumeric;
            return packRow(bestRow, ties);
        }
        String winner = Objects.requireNonNull(Extremes.genericStringExtreme(texts, true),
                "a textual block holds the candidate that made it textual");
        int won = texts.indexOf(winner);
        out[at] = candidates.get(won);
        int tied = 0;
        for (String text : texts)
        {
            if (text.equals(winner))
            {
                tied++;
            }
        }
        return packRow(candidateRows[won], tied);
    }


    /** {@code rows} with {@code row} at {@code index}, grown when full. */
    private static int[] withRow(int[] rows, int index, int row)
    {
        int[] out = index < rows.length ? rows
                : java.util.Arrays.copyOf(rows, Math.max(4, rows.length * 2));
        out[index] = row;
        return out;
    }


    /**
     * {@code max_date} / {@code min_date}'s {@link RowAggregator}
     * ({@code PLAN-feature-finding-merge-function-partners} FP-D4, RV-P24a L3):
     * {@link #dateExtremeOf}'s two passes — the accumulator, then the lookup of the winning cell —
     * where the lookup runs to the block's end to count the rows carrying the winning text (the
     * accumulator's order is total, {@code Extremes.DateExtreme} DT3, so only the same text ties).
     * The value it writes is {@link #dateExtremeOf}'s — the first such cell; a missing answer (no
     * extreme could be determined) names no row.
     *
     * @param cellAt
     *            the target cell by absolute row
     * @param rows
     *            the block's rows
     * @param keep
     *            the filter mask, or {@code null}
     * @param findMax
     *            {@code max_date}
     * @param missingIsIndeterminate
     *            {@code missing_values="indeterminate"}
     * @param precise
     *            {@code ties="precise"}
     * @param out
     *            receives the block's value at {@code at}
     * @param at
     *            the block's index
     * @return the winning row and its tie count ({@link #packRow}), or {@link #NO_ROW}
     */
    @SuppressWarnings("checkstyle:ParameterNumber")
    static long dateExtremeRowOf(IntFunction<IDataValue> cellAt, IndexHelper.Rows rows,
            @Nullable BitSet keep, boolean findMax, boolean missingIsIndeterminate, boolean precise,
            IDataValue[] out, int at)
    {
        MissingScan scan = new MissingScan();
        Extremes.DateExtreme extreme = new Extremes.DateExtreme(findMax, missingIsIndeterminate,
                precise);
        int rowsSize = rows.size();
        for (int i = 0; i < rowsSize; i++)
        {
            int r = rows.row(i);
            if (keep != null && !keep.get(r))
            {
                continue;
            }
            IDataValue cell = cellAt.apply(r);
            scan.absorb(cell);
            extreme.addCell(cell);
        }
        String resolved = extreme.result();
        if (resolved == null)
        {
            out[at] = scan.noCandidate(cellAt, rows, keep);
            return NO_ROW;
        }
        IDataValue first = null;
        int found = -1;
        int ties = 0;
        for (int i = 0; i < rowsSize; i++)
        {
            int r = rows.row(i);
            if (keep != null && !keep.get(r))
            {
                continue;
            }
            IDataValue cell = cellAt.apply(r);
            if (resolved.equals(Extremes.extremeCandidate(cell)))
            {
                if (first == null)
                {
                    first = cell;
                    found = r;
                }
                ties++;
            }
        }
        if (first == null)
        {
            throw new IllegalStateException(
                    "the date extreme " + resolved + " is none of the block's cells");
        }
        out[at] = first;
        return packRow(found, ties);
    }

    /**
     * The missing-input bookkeeping of a block (the runbook's ⚑, D85c / D86a): whether any present
     * cell was seen, and the combined identity of the missing ones.
     */
    static final class MissingScan
    {

        private boolean anyPresent;

        private boolean anyMissing;

        private @Nullable MissingValue combined;

        /**
         * Absorbs {@code cell}: a missing one into the combined identity, a present one as seen.
         *
         * @param cell
         *            a read cell
         * @return {@code true} when {@code cell} is missing (absorbed into the identity)
         */
        boolean absorb(IDataValue cell)
        {
            MissingValue missing = TypedValue.missingIdentityOf(cell);
            if (missing == null)
            {
                anyPresent = true;
                return false;
            }
            anyMissing = true;
            combined = combined == null ? missing
                    : ArithmeticSemantics.combineIdentities(combined, missing);
            return true;
        }


        /**
         * The block's answer when no candidate won: the carried identity when every read cell was
         * missing (the first cell carrying the combined identity — D85c; none when two identities
         * collapsed to {@code MIS}), else the computed missing.
         */
        IDataValue noCandidate(IntFunction<IDataValue> cellAt, IndexHelper.Rows rows,
                @Nullable BitSet keep)
        {
            if (anyPresent || !anyMissing || combined == null)
            {
                return ScalarSemantics.computedMissing();
            }
            int rowsSize = rows.size();
            for (int i = 0; i < rowsSize; i++)
            {
                int r = rows.row(i);
                if (keep != null && !keep.get(r))
                {
                    continue;
                }
                IDataValue cell = cellAt.apply(r);
                if (TypedValue.missingIdentityOf(cell) == combined)
                {
                    return cell;
                }
            }
            return ScalarSemantics.computedMissing();
        }
    }

    private static int compareNumeric(Number a, Number b)
    {
        if (a instanceof Long al && b instanceof Long bl)
        {
            return Long.compare(al, bl);
        }
        return Double.compare(normalizeZero(a.doubleValue()), normalizeZero(b.doubleValue()));
    }


    private static double normalizeZero(double d)
    {
        return d == 0.0 ? 0.0 : d;
    }
}
