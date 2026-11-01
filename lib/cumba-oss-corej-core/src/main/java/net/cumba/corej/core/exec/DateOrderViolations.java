package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.ArgumentBinder;
import net.cumba.corej.core.expr.eval.ColumnTypeGate;
import net.cumba.corej.core.expr.eval.ColumnTypeMismatchException;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionRegistry;
import net.cumba.corej.core.expr.eval.IsoDateComparison;
import net.cumba.corej.core.expr.eval.Parameter;
import net.cumba.corej.core.expr.eval.TypedValue;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.GroupKeyPolicy;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * ⭐ EL5 ({@code PLAN-engine-limits-unowned} §6b, owner EL-Q3 (a); rulings R6, R7, R8) — the group
 * predicate {@code is_increasing_by_date(key, date=COL, group=[…], filter=(…),
 * keep_missings=)}, authored under {@code not} (Q1: the positive form fails to load, as
 * {@code is_sorted_by}'s).
 *
 * <h2>Meaning</h2>
 * <p>
 * Let <i>P</i> be the rows that pass {@code filter=}, partitioned by {@code group=}. For a row
 * <i>r</i> of <i>P</i> with a present {@code key}, the predicate is <b>false</b> (so {@code not …}
 * fires) iff some other row <i>s</i> of its group with a present key has <b>(i)</b>
 * {@code key(s) > key(r)} and a date <b>certainly earlier</b> than {@code date(r)} — D71a's
 * {@code date(s) < date(r)}, {@link IsoDateComparison#fires}{@code (date(s), date(r), -1,
 * false, false)} — or <b>(ii)</b> {@code key(s) = key(r)}, whatever the dates (R6: a strict
 * increase admits no equal key in any order). Otherwise it is true, and it is true on every row
 * outside <i>P</i> (a row outside {@code filter=} neither fires nor serves as a witness). An
 * undetermined pair ({@code 2014-01} vs {@code 2014-01-10}) never fires through (i); a missing,
 * blank or unpositionable date has an unbounded hull (SPEC §5.2(4), D96c), so it takes part only
 * through (ii). A missing key takes no part at all.
 * </p>
 * <p>
 * The key order is decided per group: numeric when every present key reads as a number
 * ({@link CellOrder#isNumeric} — the {@code is_increasing} classification, {@code "9"} before
 * {@code "10"}, {@code "1"} = {@code "01"}), else text ({@link String#compareTo}, as
 * {@code is_increasing} compares text; {@code ""} is a present value and makes the group text).
 * </p>
 *
 * <h2>Cost — {@code O(n log n)} per group, primitive arrays</h2>
 * <p>
 * Per row the hull bounds are read once ({@link IsoDateComparison#readOrderBounds}: packed
 * {@code long}s and a precision tier) and the key becomes an {@code int} rank. D71a clips the two
 * hulls of a pair to the <b>finer</b> of the two operands' precision tiers, so no single per-row
 * bound reproduces it (the counter-example is in {@code DateOrderViolationsDifferentialTest}). The
 * sweep is therefore run <b>per precision tier</b> {@code k} present in the group: every pair whose
 * finer tier is {@code k} is judged at {@code k}'s clip, exactly as the oracle does — a query of
 * tier {@code k} against every witness of tier {@code <= k}, a query of a coarser tier against the
 * witnesses of tier {@code k} only. Each tier sorts the witnesses' clipped upper bounds, takes
 * running maxima of their key ranks and answers each query by one binary search for its clipped
 * lower bound: {@code O(m log m)} per tier, at most four tiers, plus one duplicate-key pass (R6
 * (ii)) over the ranks. {@code DateOrderViolationsDifferentialTest} proves the sweep equal to the
 * pairwise oracle over the {@code IsoDateCorpus} pair space and seeded random groups.
 * </p>
 */
public final class DateOrderViolations
{

    /** The function name. */
    public static final String NAME = "is_increasing_by_date";

    /** The order key's parameter name. */
    public static final String KEY_PARAMETER = "key";

    /** The chronology's parameter name. */
    public static final String DATE_PARAMETER = "date";

    private DateOrderViolations()
    {
    }

    /**
     * The call as authored, read at load.
     *
     * @param key
     *            the order key — a column reference, a per-row value expression or a
     *            {@code $}-binding (its level is judged where the rule is walked,
     *            {@code ListOperandLevel})
     * @param date
     *            the chronology's column name, as written
     * @param members
     *            the {@code group=} members; empty when ungrouped
     * @param filter
     *            the participation filter, or {@code null}
     * @param policy
     *            the missing-group-key policy ({@code keep_missings=}, default true)
     * @param keyColumns
     *            the columns the key reads by name — the key itself when it is a column, else every
     *            column reference of its expression; an absent one flags no row
     */
    public record Spec(Expr key, String date, List<GroupSplice.Member> members,
            @Nullable Expr filter, GroupKeyPolicy policy, List<String> keyColumns)
    {

        public Spec
        {
            members = List.copyOf(members);
            keyColumns = List.copyOf(keyColumns);
        }
    }

    /**
     * Reads the call at load time, refusing every shape §6b refuses (the message is the rule's load
     * error): a positional argument after the key (the date is read by keyword only), an unknown
     * keyword (the binder's "has no parameter"), a literal key (a quoted name is a string, never a
     * column), a {@code date=} that is not one column, {@code keep_missings=} without a non-empty
     * {@code group=} (checked explicitly, before the group is read), the {@code group=} shapes
     * {@code sequence}'s reader refuses (a sided member without {@code domain=}, an empty list), a
     * {@code filter=} that is not a boolean expression.
     *
     * @param c
     *            the authored call
     * @return the read
     * @throws ExpressionException
     *             when the call is malformed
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
        rejectPositionalAfterKey(c);
        List<@Nullable Expr> bound = ArgumentBinder.bind(descriptor, c);
        List<Parameter> params = descriptor.parameters();
        Expr key = readKey(GroupedAggregate.slot(bound, params, KEY_PARAMETER));
        String date = readDate(GroupedAggregate.slot(bound, params, DATE_PARAMETER));
        Expr group = GroupedAggregate.slot(bound, params, GroupedAggregate.GROUP_PARAMETER);
        Expr keepMissings = GroupedAggregate.slot(bound, params,
                GroupedAggregate.KEEP_MISSINGS_PARAMETER);
        rejectKeepMissingsWithoutGroup(keepMissings, group);
        List<GroupSplice.Member> members = GroupedAggregate.readGroup(NAME, group, null, false);
        Expr filter = GroupedAggregate.readFilter(NAME,
                GroupedAggregate.slot(bound, params, GroupedAggregate.FILTER_PARAMETER), null);
        GroupKeyPolicy policy = GroupedAggregate.readPolicy(NAME, keepMissings);
        List<String> keyColumns = new ArrayList<>();
        collectColumns(key, keyColumns);
        return new Spec(key, date, members, filter, policy, keyColumns);
    }


    /** Every column reference of {@code e} (bare, {@code --}, qualified), in reading order. */
    private static void collectColumns(Expr e, List<String> out)
    {
        switch (e)
        {
        case Expr.Ref ref ->
        {
            if ((ref.kind() == OperandKind.COLUMN || ref.kind() == OperandKind.WILDCARD_COLUMN
                    || ref.kind() == OperandKind.DOTTED_REF) && !out.contains(ref.name()))
            {
                out.add(ref.name());
            }
        }
        case Expr.Lit lit ->
        {
            if (lit.kind() == Expr.LitKind.LIST && lit.value() instanceof List<?> items)
            {
                for (Object item : items)
                {
                    if (item instanceof Expr inner)
                    {
                        collectColumns(inner, out);
                    }
                }
            }
        }
        case Expr.Call call ->
        {
            call.args().forEach(a -> collectColumns(a, out));
            call.kwargs().values().forEach(a -> collectColumns(a, out));
        }
        case Expr.Binary binary ->
        {
            collectColumns(binary.left(), out);
            collectColumns(binary.right(), out);
        }
        case Expr.And and -> and.parts().forEach(p -> collectColumns(p, out));
        case Expr.Or or -> or.parts().forEach(p -> collectColumns(p, out));
        case Expr.Not not -> collectColumns(not.inner(), out);
        }
    }


    /**
     * The loader's tailored reader ({@code RulePackageLoader.TAILORED_CALL_READERS}): the call
     * meets {@link #spec} at load on every surface.
     *
     * @param c
     *            the authored call
     * @throws ExpressionException
     *             the reader's refusal
     */
    public static void check(Expr.Call c)
    {
        spec(c);
    }


    /**
     * §6b: {@code keep_missings=} without {@code group=}, or with {@code group=[]}, is a load error
     * — with no grouping key it would have no effect. Explicit, because the shared
     * {@code ExprCompiler.rejectKeepMissingsWithoutWithin} keys on {@code within=}. The loader's
     * inline validator calls this on the authored call; {@link #spec} on the bound slots.
     *
     * @param c
     *            the authored call
     * @throws ExpressionException
     *             for a keyword {@code keep_missings=} without a non-empty {@code group=}
     */
    public static void rejectKeepMissingsWithoutGroup(Expr.Call c)
    {
        if (NAME.equals(c.name()))
        {
            rejectKeepMissingsWithoutGroup(c.kwargs().get(GroupedAggregate.KEEP_MISSINGS_PARAMETER),
                    c.kwargs().get(GroupedAggregate.GROUP_PARAMETER));
        }
    }


    private static void rejectKeepMissingsWithoutGroup(@Nullable Expr keepMissings,
            @Nullable Expr group)
    {
        boolean noGroup = group == null || (group instanceof Expr.Lit lit
                && lit.kind() == Expr.LitKind.LIST && ((List<?>) lit.value()).isEmpty());
        if (keepMissings != null && noGroup)
        {
            throw new ExpressionException("`" + GroupedAggregate.KEEP_MISSINGS_PARAMETER + "` on `"
                    + NAME + "` requires a non-empty `" + GroupedAggregate.GROUP_PARAMETER
                    + "=`; with no grouping key it would have no effect");
        }
    }


    /**
     * The key is the only positional argument: the date is read by keyword only (§6b), and so are
     * {@code group=}, {@code filter=} and {@code keep_missings=}.
     */
    private static void rejectPositionalAfterKey(Expr.Call c)
    {
        if (c.args().size() > 1)
        {
            throw new ExpressionException(NAME + " takes one positional argument, its key —"
                    + " the date is read by keyword only: write " + DATE_PARAMETER + "="
                    + ExpressionPrinter.print(c.args().get(1))
                    + (c.args().size() > 2 ? " (and group=, filter=, keep_missings= by keyword)"
                            : ""));
        }
    }


    /**
     * The key: a column (bare, {@code --}, qualified), a {@code $}-binding (its level is
     * {@code ListOperandLevel}'s — a dataset-level one is refused there), or any per-row value
     * expression ({@code MIDS ~ /^.*?([0-9]+)$/$1/}). A literal is one value for every row; a
     * quoted name is a string, never a column.
     */
    private static Expr readKey(@Nullable Expr key)
    {
        if (key == null)
        {
            throw new ExpressionException(NAME + " requires its key, the order key that must"
                    + " increase with the date");
        }
        if (key instanceof Expr.Lit lit)
        {
            if (lit.kind() == Expr.LitKind.LIST)
            {
                throw new ExpressionException("argument '" + KEY_PARAMETER + "' of '" + NAME
                        + "' takes one key, not a list — write the column or the per-row"
                        + " expression whose value must increase with the date");
            }
            throw new ExpressionException("argument '" + KEY_PARAMETER + "' of '" + NAME
                    + "' takes a column reference or a per-row expression, not the literal "
                    + ExprCompiler.literalSpelling(lit)
                    + (lit.kind() == Expr.LitKind.STRING
                            ? " — a quoted name is a string, never a column"
                            : " — a literal is one value for every row"));
        }
        if (key instanceof Expr.Ref ref && ref.kind() != OperandKind.COLUMN
                && ref.kind() != OperandKind.WILDCARD_COLUMN && ref.kind() != OperandKind.DOTTED_REF
                && ref.kind() != OperandKind.OPERATION_REF)
        {
            throw new ExpressionException("argument '" + KEY_PARAMETER + "' of '" + NAME
                    + "' takes a column reference or a per-row expression; " + ref.name()
                    + " is neither");
        }
        return key;
    }


    /**
     * The chronology: exactly one column reference — bare, {@code --}-prefixed or qualified (a
     * {@code $}-binding holding a bare column was written in place at load,
     * {@code StrictColumnSlots}); a list, a literal, an expression or any other binding is refused.
     */
    private static String readDate(@Nullable Expr date)
    {
        if (date == null)
        {
            throw new ExpressionException(NAME + " requires " + DATE_PARAMETER
                    + "=COL, the ISO 8601 character column that orders the key");
        }
        if (date instanceof Expr.Ref ref
                && (ref.kind() == OperandKind.COLUMN || ref.kind() == OperandKind.DOTTED_REF
                        || (ref.kind() == OperandKind.WILDCARD_COLUMN
                                && GroupedAggregate.isDomainPrefixWildcard(ref.name()))))
        {
            return ref.name();
        }
        String shape = switch (date)
        {
        case Expr.Lit lit when lit.kind() == Expr.LitKind.LIST -> "a list";
        case Expr.Lit lit -> "the literal " + ExprCompiler.literalSpelling(lit)
                + (lit.kind() == Expr.LitKind.STRING
                        ? " (a quoted name is a string, never a column)"
                        : "");
        case Expr.Ref ref when ref.kind() == OperandKind.OPERATION_REF -> "the binding "
                + ref.name() + ", which does not hold a bare column";
        default -> "the expression " + ExpressionPrinter.print(date);
        };
        throw new ExpressionException("argument '" + DATE_PARAMETER + "' of '" + NAME
                + "' takes one column reference, not " + shape);
    }

    // -----------------------------------------------------------------------
    // Evaluation
    // -----------------------------------------------------------------------


    /**
     * Evaluates the call for one run: the rows on which {@code is_increasing_by_date} is
     * <b>false</b> — the rows {@code not is_increasing_by_date(…)} flags.
     *
     * <p>
     * An absent {@code date=} column, or an absent column the key reads, flags no row (the EC-44
     * subject bail {@code has_next_corresponding_record} uses); an absent {@code group=} column is
     * dropped (EC-44). An all-blank {@code date=} column ({@code ColumnContent.isBlank()}) is
     * decided <b>first</b>, whatever its declared type (XLSX types an empty column Num): it takes
     * no part, so only a duplicate key (R6 (ii)) can flag. Otherwise a {@code date=} column
     * declared Num is the rule's ERROR ({@link ColumnTypeMismatchException}, R7 / {@code D35}).
     * </p>
     *
     * @param ctx
     *            the evaluation context
     * @param spec
     *            the call, read at load
     * @param rowCount
     *            the run's row count
     * @param keys
     *            the key per row of the run — evaluated only when the columns resolve
     * @param filter
     *            the {@code filter=} rows of the run, or {@code null} for none
     * @return the flagged rows
     * @throws ColumnTypeMismatchException
     *             for a {@code date=} column declared Num that is not all-blank
     */
    public static BitSet evaluate(EvaluationContext ctx, Spec spec, int rowCount,
            Supplier<@Nullable Vector> keys, @Nullable Supplier<BitSet> filter)
    {
        String date = GroupedAggregate.resolvePrefix(spec.date(), ctx);
        List<String> group = GroupedAggregate.groupNames(NAME, spec.members(), ctx, false);
        List<String> keyNames = GroupedAggregate.resolvePrefixes(spec.keyColumns(), ctx);
        List<String> read = new ArrayList<>(group.size() + keyNames.size() + 1);
        read.addAll(group);
        read.add(date);
        read.addAll(keyNames);
        IDataTable table = GroupReadTable.of(ctx, read);
        DataTableMeta meta = table.getMetaData();
        int dateIdx = meta.getColumnIndex(date);
        if (dateIdx < 0)
        {
            return new BitSet();
        }
        for (String keyName : keyNames)
        {
            if (meta.getColumnIndex(keyName) < 0)
            {
                return new BitSet();
            }
        }
        boolean datesTakePart = !table.getColumnContent(dateIdx).isBlank();
        if (datesTakePart && ColumnTypeGate
                .kindOf(meta.getColumn(dateIdx).getType()) == ColumnTypeGate.Kind.NUMERIC)
        {
            throw new ColumnTypeMismatchException("column-type mismatch: " + date
                    + " is declared Num, but " + NAME + "'s " + DATE_PARAMETER
                    + "= compares ISO 8601 dates — a number has no calendar date; a rule"
                    + " orders its key by a character date column");
        }
        Vector keyVector = keys.get();
        if (keyVector == null)
        {
            return new BitSet();
        }
        BitSet keep = filter == null ? null : filter.get();
        IndexHelper.Grouping grouping = IndexHelper.groupByPresent(table, group,
                GroupedAggregate.logContext(ctx, NAME), spec.policy());
        int capacity = 0;
        for (IndexHelper.GroupBlock block : grouping.blocks())
        {
            capacity = Math.max(capacity, block.size());
        }
        IDataTableColumn dateColumn = table.getColumn(dateIdx);
        Kernel kernel = new Kernel(capacity);
        int[] rows = new int[capacity];
        BitSet out = new BitSet(rowCount);
        for (IndexHelper.GroupBlock block : grouping.blocks())
        {
            int m = 0;
            for (int i = 0; i < block.size(); i++)
            {
                int r = block.row(i);
                if (r >= rowCount || (keep != null && !keep.get(r)))
                {
                    continue;
                }
                IDataValue cell = keyVector.value(r).cell();
                if (TypedValue.missingIdentityOf(cell) != null)
                {
                    continue;
                }
                rows[m] = r;
                kernel.setCell(m, cell);
                kernel.dates[m] = datesTakePart ? dateText(dateColumn.getDataValue(r)) : null;
                m++;
            }
            kernel.run(m);
            for (int i = 0; i < m; i++)
            {
                if (kernel.fires[i])
                {
                    out.set(rows[i]);
                }
            }
        }
        return out;
    }


    /** A date cell's text, or {@code null} for a missing / invalid cell (an unbounded hull). */
    private static @Nullable String dateText(IDataValue cell)
    {
        return cell.isMissingOrInvalid() ? null : cell.getValueAsString();
    }


    /**
     * One group's verdicts — the kernel over the group's participating rows (present key, inside
     * the filter), in any order. Package-private for {@code DateOrderViolationsTest} and the
     * differential.
     *
     * @param keys
     *            the present keys ({@link Number} or text)
     * @param dates
     *            the raw date texts, {@code null} for a missing cell
     * @return per row, whether {@code not is_increasing_by_date} flags it
     */
    static boolean[] flagGroup(Object[] keys, @Nullable String[] dates)
    {
        int m = keys.length;
        Kernel kernel = new Kernel(m);
        for (int i = 0; i < m; i++)
        {
            kernel.setKey(i, keys[i]);
        }
        System.arraycopy(dates, 0, kernel.dates, 0, m);
        kernel.run(m);
        return Arrays.copyOf(kernel.fires, m);
    }

    /**
     * The per-group scratch, sized once per evaluation to the largest group and reused, so a run
     * allocates its arrays once whatever its group count.
     */
    static final class Kernel
    {

        /** {@link #kind}: the key is the object in {@link #keys}. */
        private static final byte GENERIC = 0;

        /** {@link #kind}: the key is an integral number, exact in {@link #numbers}. */
        private static final byte INTEGRAL = 1;

        /** {@link #kind}: the key is a finite floating-point number, in {@link #numbers}. */
        private static final byte FLOATING = 2;

        /** {@code 2^53}: every {@code long} of a smaller magnitude is exact as a {@code double}. */
        private static final double EXACT_LONG_LIMIT = 0x1p53;

        /** The {@link #GENERIC} keys ({@link Number} or text); {@code null} on a numeric row. */
        private final @Nullable Object[] keys;

        /** How each row's key is held: {@link #GENERIC}, {@link #INTEGRAL}, {@link #FLOATING}. */
        private final byte[] kind;

        /**
         * The numeric rows' keys, written by {@link #setCell} / {@link #setKey} without a box; the
         * numeric ranking then holds every row's number here. Allocated with {@link #sortedNumbers}
         * on the first number, so a text-keyed run carries neither.
         */
        private double @Nullable [] numbers;

        final @Nullable String[] dates;

        final boolean[] fires;

        private final int[] rank;

        /** The sort scratch of the numeric ranking. */
        private double @Nullable [] sortedNumbers;

        /** The text keys, allocated on the first text group. */
        private String @Nullable [] texts;

        /** The sort scratch of the text ranking, allocated with {@link #texts}. */
        private String @Nullable [] sortedTexts;

        private final int[] counts;

        private final long[] lower;

        private final long[] upper;

        /** The precision tier of a row's hull, {@code -1} when it is unbounded. */
        private final byte[] tier;

        private final long[] distinct;

        private final int[] maxAll;

        private final int[] maxTop;

        Kernel(int capacity)
        {
            keys = new Object[capacity];
            kind = new byte[capacity];
            dates = new String[capacity];
            fires = new boolean[capacity];
            rank = new int[capacity];
            counts = new int[capacity];
            lower = new long[capacity];
            upper = new long[capacity];
            tier = new byte[capacity];
            distinct = new long[capacity];
            maxAll = new int[capacity];
            maxTop = new int[capacity];
        }


        /**
         * Row {@code i}'s key from its cell: a present LONG / DOUBLE cell goes straight into
         * {@link #numbers} ({@link IDataValue#getValueAsDouble()}, no box), any other cell through
         * {@link CellOrder#valueOf} into {@link #keys}. The caller has skipped a missing cell.
         */
        void setCell(int i, IDataValue cell)
        {
            DataValueType type = cell.getType();
            if (type == DataValueType.LONG || type == DataValueType.DOUBLE)
            {
                double d = cell.getValueAsDouble();
                if (setNumber(i, d, type == DataValueType.LONG))
                {
                    return;
                }
            }
            setGeneric(i, CellOrder.valueOf(cell));
        }


        /** Row {@code i}'s key from its value, a {@link Number} or text that is not missing. */
        void setKey(int i, Object key)
        {
            boolean held = false;
            if (key instanceof Long l)
            {
                held = setNumber(i, l, true);
            }
            else if (key instanceof Double d)
            {
                held = setNumber(i, d, false);
            }
            if (!held)
            {
                setGeneric(i, key);
            }
        }


        /**
         * Holds {@code d} as row {@code i}'s numeric key when the number reads back exactly — an
         * integral one below {@code 2^53} (its digits are then {@code (long) d}'s), a floating one
         * finite — and answers whether it did; otherwise the caller keeps the boxed value, so the
         * text ranking of a mixed group spells it as {@link ExprCompiler#canonicalNumberText}
         * would.
         */
        private boolean setNumber(int i, double d, boolean integral)
        {
            // strictly below 2^53: a long at or beyond it may round onto 2^53 itself
            if (integral ? Math.abs(d) < EXACT_LONG_LIMIT : Double.isFinite(d))
            {
                numbers()[i] = d;
                kind[i] = integral ? INTEGRAL : FLOATING;
                keys[i] = null;
                return true;
            }
            return false;
        }


        /** {@link #numbers}, allocated (with {@link #sortedNumbers}) on first use. */
        private double[] numbers()
        {
            double[] values = numbers;
            if (values == null)
            {
                values = new double[keys.length];
                numbers = values;
                sortedNumbers = new double[keys.length];
            }
            return values;
        }


        private void setGeneric(int i, Object key)
        {
            keys[i] = key;
            kind[i] = GENERIC;
        }


        /** The verdicts of the first {@code m} rows set by {@link #setCell} / {@link #setKey}. */
        void run(int m)
        {
            Arrays.fill(fires, 0, m, false);
            if (m < 2)
            {
                return;
            }
            int ranks = rankKeys(m);
            // R6 (ii): a key carried by two or more rows breaks a strict increase in every order
            Arrays.fill(counts, 0, ranks, 0);
            for (int i = 0; i < m; i++)
            {
                counts[rank[i]]++;
            }
            for (int i = 0; i < m; i++)
            {
                fires[i] = counts[rank[i]] > 1;
            }
            int tiersPresent = readBounds(m);
            for (int k = 0; k < IsoDateComparison.ORDER_TIERS; k++)
            {
                if ((tiersPresent & (1 << k)) != 0)
                {
                    sweep(m, k);
                }
            }
        }


        /**
         * The keys as dense ranks — numeric when every key reads as a number, else text — and the
         * number of distinct ranks. Equal keys share a rank ({@code "1"} and {@code "01"} on a
         * numeric group).
         */
        private int rankKeys(int m)
        {
            boolean numeric = true;
            for (int i = 0; i < m && numeric; i++)
            {
                numeric = kind[i] != GENERIC || CellOrder.isNumeric(keys[i]);
            }
            if (numeric)
            {
                double[] values = numbers();
                for (int i = 0; i < m; i++)
                {
                    double d = kind[i] != GENERIC ? values[i] : genericNumber(keys[i]);
                    values[i] = d == 0.0 ? 0.0 : d; // -0 = 0
                }
                double[] sorted = Objects.requireNonNull(sortedNumbers);
                System.arraycopy(values, 0, sorted, 0, m);
                Arrays.sort(sorted, 0, m);
                int d = dedupe(sorted, m);
                for (int i = 0; i < m; i++)
                {
                    rank[i] = Arrays.binarySearch(sorted, 0, d, values[i]);
                }
                return d;
            }
            String[] spelled = texts;
            String[] sorted = sortedTexts;
            if (spelled == null || sorted == null)
            {
                spelled = new String[keys.length];
                texts = spelled;
                sorted = new String[keys.length];
                sortedTexts = sorted;
            }
            for (int i = 0; i < m; i++)
            {
                spelled[i] = spell(i);
            }
            System.arraycopy(spelled, 0, sorted, 0, m);
            Arrays.sort(sorted, 0, m);
            int d = 0;
            for (int i = 0; i < m; i++)
            {
                if (d == 0 || !sorted[d - 1].equals(sorted[i]))
                {
                    sorted[d++] = sorted[i];
                }
            }
            for (int i = 0; i < m; i++)
            {
                rank[i] = Arrays.binarySearch(sorted, 0, d, spelled[i]);
            }
            return d;
        }


        /** A {@link #GENERIC} key that {@link CellOrder#isNumeric} admitted, as a number. */
        private static double genericNumber(@Nullable Object key)
        {
            return key instanceof Number n ? n.doubleValue()
                    : Double.parseDouble(String.valueOf(key));
        }


        /** Row {@code i}'s key as text — a number in its canonical spelling. */
        private String spell(int i)
        {
            return switch (kind[i])
            {
            case INTEGRAL -> Long.toString((long) numbers()[i]);
            case FLOATING -> ExprCompiler.canonicalNumberText(numbers()[i]);
            default -> keys[i] instanceof Number n ? ExprCompiler.canonicalNumberText(n)
                    : String.valueOf(keys[i]);
            };
        }


        private static int dedupe(double[] sorted, int m)
        {
            int d = 0;
            for (int i = 0; i < m; i++)
            {
                // the values are finite and -0 is folded to 0, so compare is equality here
                if (d == 0 || Double.compare(sorted[d - 1], sorted[i]) != 0)
                {
                    sorted[d++] = sorted[i];
                }
            }
            return d;
        }


        /** Reads every row's hull; answers the bit set of the precision tiers present. */
        private int readBounds(int m)
        {
            int present = 0;
            for (int i = 0; i < m; i++)
            {
                if (IsoDateComparison.readOrderBounds(dates[i], lower, upper, tier, i))
                {
                    present |= 1 << tier[i];
                }
                else
                {
                    tier[i] = -1;
                }
            }
            return present;
        }


        /**
         * R6 (i) for every pair whose finer precision tier is {@code k}, at {@code k}'s clip: a
         * query of tier {@code k} against every witness of tier {@code <= k}, a query of a coarser
         * tier against the witnesses of tier {@code k} only. The witnesses' clipped upper bounds
         * are sorted and de-duplicated, each carrying the largest key rank of its witnesses (all /
         * tier {@code k} only), then prefix maxima; a query fires when the largest rank among the
         * witnesses whose clipped upper bound is strictly below its clipped lower bound exceeds its
         * own.
         */
        private void sweep(int m, int k)
        {
            int w = 0;
            for (int i = 0; i < m; i++)
            {
                if (tier[i] >= 0 && tier[i] <= k)
                {
                    distinct[w++] = IsoDateComparison.orderKey(upper[i], k);
                }
            }
            Arrays.sort(distinct, 0, w);
            int d = 0;
            for (int j = 0; j < w; j++)
            {
                if (d == 0 || distinct[d - 1] != distinct[j])
                {
                    distinct[d++] = distinct[j];
                }
            }
            Arrays.fill(maxAll, 0, d, -1);
            Arrays.fill(maxTop, 0, d, -1);
            for (int i = 0; i < m; i++)
            {
                if (tier[i] >= 0 && tier[i] <= k)
                {
                    int at = Arrays.binarySearch(distinct, 0, d,
                            IsoDateComparison.orderKey(upper[i], k));
                    maxAll[at] = Math.max(maxAll[at], rank[i]);
                    if (tier[i] == k)
                    {
                        maxTop[at] = Math.max(maxTop[at], rank[i]);
                    }
                }
            }
            for (int j = 1; j < d; j++)
            {
                maxAll[j] = Math.max(maxAll[j], maxAll[j - 1]);
                maxTop[j] = Math.max(maxTop[j], maxTop[j - 1]);
            }
            for (int i = 0; i < m; i++)
            {
                if (fires[i] || tier[i] < 0 || tier[i] > k)
                {
                    continue;
                }
                int below = lowerBound(distinct, d, IsoDateComparison.orderKey(lower[i], k));
                if (below > 0)
                {
                    int max = tier[i] == k ? maxAll[below - 1] : maxTop[below - 1];
                    fires[i] = max > rank[i];
                }
            }
        }


        /** The number of the first {@code d} sorted values strictly below {@code value}. */
        private static int lowerBound(long[] sorted, int d, long value)
        {
            int lo = 0;
            int hi = d;
            while (lo < hi)
            {
                int mid = (lo + hi) >>> 1;
                if (sorted[mid] < value)
                {
                    lo = mid + 1;
                }
                else
                {
                    hi = mid;
                }
            }
            return lo;
        }
    }
}
