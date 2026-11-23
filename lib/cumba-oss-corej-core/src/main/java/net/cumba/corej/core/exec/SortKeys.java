package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntBinaryOperator;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import org.jspecify.annotations.Nullable;

/**
 * Runbook W1b RO / SK (owner O16 / O17, 2026-10-08) — the ONE sort-key reader behind every
 * {@code by=}: {@code is_sorted_by(by=)}, {@code sequence(by=)} and, as a single ascending key,
 * {@code is_last_in_group}, {@code has_next_corresponding_record} and
 * {@code empty_within_except_last_row} (their {@code ordering=} renamed in place, O17; the old
 * spelling a load error with the hint "write by=" since runbook W4 OR2).
 *
 * <p>
 * A sort-key list is {@code [asc(COL), desc(COL), COL, ...]} — or the one bare operand, read as the
 * one-member list (C5): {@code asc(X)} / {@code desc(X)} are descriptors (not callables —
 * {@code CompilerDispatchedCalls}), a <b>bare column means {@code asc}</b> (the SQL default, O16
 * #3), and a descriptor's column — or a bare member — is a {@link GroupSplice.Member}: a written
 * name, or a {@code $} / computed member spliced once per run ({@code asc($c)} with a dataset-level
 * name, {@code by=$keys} with a name list, each key ascending — O16 #2 / #3), judged at load for
 * its level by the splice roster ({@code GroupSplice.SPLICE_SLOTS}: stage A's G3 arm and the
 * loader's {@code ListOperandLevel.spliceRefusals} unwrap the descriptor). A descriptor's
 * {@code nulls="first"} / {@code nulls="last"} is read into the key ({@link Nulls}); since runbook
 * W4 SB3 any other {@code nulls=} value (a case variant, another string, a non-literal) and any
 * other descriptor keyword is a load error — before it parsed and was silently ignored. A quoted
 * name is a string, never a column (R1).
 * </p>
 *
 * <p>
 * The four readers that SORT their rows order by {@link CellOrder}: {@code is_sorted_by} and
 * {@code sequence} over their keys, {@code desc} reversing a key's cell order, a blank or missing
 * key cell placed by the key's {@code nulls=} — first unless {@code nulls="last"}, under
 * {@code desc} too ({@link #sortRowsPlacingNulls}; runbook W2 SB1, W2-D3 for {@code is_sorted_by},
 * the W2 fold's R5 PC-1 for {@code sequence}, O16: "nulls= and direction honoured" in both); and
 * {@code has_next_corresponding_record} / {@code empty_within_except_last_row} over their one
 * ascending key, blanks first ({@link #sortRowsByColumn}; {@code PLAN-by-key-numeric-order}, owner
 * BK1 — before, they compared the key cells' text whatever the column's type, so {@code 10} sorted
 * between {@code 1} and {@code 2}). {@code is_last_in_group} reads its key as a maximum by the
 * column's type ({@code GroupedPredicates}, D-W1-2a), not a sort.
 * </p>
 */
public final class SortKeys
{

    /** The parameter name, as every reader declares it (O17). */
    public static final String PARAMETER = "by";

    /**
     * The pre-O17 spelling of the three single-key readers, retired in runbook W4 OR2: written, it
     * is the load error {@link #rejectRetiredOrdering} with the hint "write by=".
     */
    public static final String RETIRED_PARAMETER = "ordering";

    /** The two sort-key descriptors. */
    private static final List<String> DESCRIPTORS = List.of("asc", "desc");

    /** A descriptor's placement keyword ({@code asc(X, nulls="last")}). */
    public static final String NULLS_PARAMETER = "nulls";

    /** The run length below which {@link #stableSort} sorts by insertion. */
    private static final int INSERTION_THRESHOLD = 16;

    private SortKeys()
    {
    }

    /**
     * Where a sort key's blank and missing cells go ({@code nulls=} on its descriptor) —
     * independent of the direction (W2-D3).
     */
    public enum Nulls
    {
        /** Before every value — the placement when {@code nulls=} is omitted. */
        FIRST,
        /** After every value. */
        LAST
    }


    /**
     * One sort key as authored: its column member, its direction and its {@code nulls=} placement.
     *
     * @param member
     *            the column — a written name, or a spliced member
     * @param descending
     *            {@code true} for {@code desc(...)}
     * @param nulls
     *            the written {@code nulls=} placement; absent when omitted
     * @param numeric
     *            {@code true} for a {@code num(COL)} key ({@code PLAN-feature-engine-language} EL1)
     */
    public record Key(GroupSplice.Member member, boolean descending, @Nullable Nulls nulls,
            boolean numeric)
    {

        /**
         * A key that orders by the column's cells as they are (no {@code num()}).
         *
         * @param member
         *            the column — a written name, or a spliced member
         * @param descending
         *            {@code true} for {@code desc(...)}
         * @param nulls
         *            the written {@code nulls=} placement; absent when omitted
         */
        public Key(GroupSplice.Member member, boolean descending, @Nullable Nulls nulls)
        {
            this(member, descending, nulls, false);
        }
    }


    /**
     * One sort key resolved for a run: the column name (prefix resolved by the caller), its
     * direction and its {@code nulls=} placement.
     *
     * @param column
     *            the column name
     * @param descending
     *            {@code true} for {@code desc(...)}
     * @param nulls
     *            the written {@code nulls=} placement; absent when omitted
     * @param numeric
     *            {@code true} for a {@code num(COL)} key: ordered by the converted value
     *            ({@code PLAN-feature-engine-language} EL1)
     */
    public record ResolvedKey(String column, boolean descending, @Nullable Nulls nulls,
            boolean numeric)
    {

        /**
         * A key that orders by the column's cells as they are.
         *
         * @param column
         *            the column name
         * @param descending
         *            {@code true} for {@code desc(...)}
         * @param nulls
         *            the written {@code nulls=} placement; absent when omitted
         */
        public ResolvedKey(String column, boolean descending, @Nullable Nulls nulls)
        {
            this(column, descending, nulls, false);
        }


        /**
         * A key with no written {@code nulls=}.
         *
         * @param column
         *            the column name
         * @param descending
         *            {@code true} for {@code desc(...)}
         */
        public ResolvedKey(String column, boolean descending)
        {
            this(column, descending, null, false);
        }


        /**
         * Whether this key's blank and missing cells go last ({@code nulls="last"}); first when
         * omitted, whatever the direction.
         *
         * @return {@code true} for {@code nulls="last"}
         */
        public boolean nullsLast()
        {
            return nulls == Nulls.LAST;
        }
    }

    /**
     * Whether {@code e} is a sort-key descriptor call ({@code asc(X)} / {@code desc(X)}, one
     * positional).
     *
     * @param e
     *            an expression
     * @return {@code true} for a descriptor
     */
    public static boolean isDescriptor(@Nullable Expr e)
    {
        return e instanceof Expr.Call c && DESCRIPTORS.contains(c.name()) && c.args().size() == 1;
    }


    /**
     * The column operand a sort-key member names: a descriptor's one argument, else the member
     * itself — what the splice seams judge for its level.
     *
     * @param member
     *            an authored member
     * @return the column operand
     */
    public static Expr column(Expr member)
    {
        return member instanceof Expr.Call c && isDescriptor(c) ? c.args().get(0) : member;
    }

    /**
     * The conversion a {@code num(COL)} sort key writes ({@code PLAN-feature-engine-language} EL1).
     */
    public static final String NUMERIC_KEY = "num";

    /**
     * Whether {@code e} is a {@code num(...)} call — a numeric sort key in a {@code by=} slot
     * (EL1), well-formed or not ({@link #numericKeyColumn} judges its argument). The caller strips
     * a descriptor first ({@link #column}).
     *
     * @param e
     *            a key operand
     * @return {@code true} for a {@code num(...)} call
     */
    public static boolean isNumericKey(@Nullable Expr e)
    {
        return e instanceof Expr.Call c && NUMERIC_KEY.equals(c.name());
    }


    /**
     * The one written column a {@code num(COL)} key wraps ({@code PLAN-feature-engine-language}
     * EL1-P1: a bare column, a {@code --X} domain prefix or a {@code DS.X} dotted name — the kinds
     * {@link #read} admits for a plain key), or the load refusal.
     *
     * @param fn
     *            the function, for the message
     * @param member
     *            the member as authored (for the message)
     * @param numCall
     *            the {@code num(...)} call
     * @return the column reference
     * @throws ExpressionException
     *             for {@code num($c)}, {@code num(upper(X))}, {@code num("X")}, {@code num(X, Y)},
     *             a keyword, or {@code num(asc(X))}
     */
    public static Expr.Ref numericKeyColumn(String fn, Expr member, Expr.Call numCall)
    {
        if (numCall.args().size() == 1 && numCall.kwargs().isEmpty()
                && isDescriptor(numCall.args().get(0)))
        {
            throw new ExpressionException(fn + " sort key " + ExpressionPrinter.print(member)
                    + " wraps a descriptor in num() — write "
                    + ((Expr.Call) numCall.args().get(0)).name() + "(num(COL))");
        }
        if (numCall.args().size() != 1 || !numCall.kwargs().isEmpty()
                || !(numCall.args().get(0) instanceof Expr.Ref ref) || !isWrittenColumn(ref))
        {
            throw new ExpressionException(fn + " sort key " + ExpressionPrinter.print(member)
                    + " takes one written column — write num(COL)");
        }
        return ref;
    }


    /**
     * Whether {@code e} is a sort-key LIST ({@code PLAN-feature-engine-language} EL4, O16 #1): a
     * list literal every member of which is a written column, a descriptor of one or a
     * {@code num(COL)} key, with at least one descriptor or {@code num} member — the binding
     * {@code $order: [asc(USUBJID), desc(VISITNUM, nulls="last"), asc(num(VISITNUMC))]}. A list of
     * bare columns only stays the shipped name list.
     *
     * @param e
     *            an expression (a binding's)
     * @return {@code true} for a sort-key list
     */
    public static boolean isSortKeyList(@Nullable Expr e)
    {
        if (!(e instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.LIST
                || !(lit.value() instanceof List<?> items) || items.isEmpty())
        {
            return false;
        }
        boolean keyed = false;
        for (Object item : items)
        {
            if (!(item instanceof Expr member))
            {
                return false;
            }
            Expr column = column(member);
            boolean numeric = isNumericKey(column);
            keyed |= isDescriptor(member) || numeric;
            Expr written = numeric && column instanceof Expr.Call num && num.args().size() == 1
                    ? num.args().get(0)
                    : column;
            if (!(written instanceof Expr.Ref ref) || !isWrittenColumn(ref))
            {
                return false;
            }
        }
        return keyed;
    }


    /**
     * The load refusal of a sort-key-list binding read outside a {@code by=} slot (EL4).
     *
     * @param name
     *            the binding's name
     * @return the message
     */
    public static String sortKeyListOutsideBy(String name)
    {
        return "`" + name + "` is a sort-key list: legal only in a " + PARAMETER + "= slot";
    }


    /**
     * A written column a sort key may name: bare, a dotless {@code --X} prefix, or {@code DS.X}.
     */
    private static boolean isWrittenColumn(Expr.Ref ref)
    {
        return ref.kind() == OperandKind.COLUMN
                || (ref.kind() == OperandKind.WILDCARD_COLUMN
                        && GroupedAggregate.isDomainPrefixWildcard(ref.name()))
                || ref.kind() == OperandKind.DOTTED_REF;
    }


    /**
     * Whether {@code parameter} is a sort-key slot — {@code by=} — the only slot a descriptor may
     * stand in.
     *
     * @param parameter
     *            the parameter name
     * @return {@code true} for a sort-key slot
     */
    public static boolean isSortKeyParameter(String parameter)
    {
        return PARAMETER.equals(parameter);
    }


    /**
     * The load refusal of a sort-key descriptor written outside a sort-key slot (runbook W1b fold,
     * R5 A-L4) — one sentence for stage A and the loader's seam pass: {@code within=asc($w)} used
     * to load (the seams judged the member it wraps) and then ERROR at run time.
     *
     * @param fn
     *            the function
     * @param parameter
     *            the slot it is written in
     * @param where
     *            where it is written (the loader's binding name), or {@code null}
     * @param descriptor
     *            the descriptor as authored
     * @return the message
     */
    public static String descriptorOutsideSortKey(String fn, String parameter,
            @Nullable String where, Expr descriptor)
    {
        return "argument '" + parameter + "' of '" + fn + "'"
                + (where == null ? "" : " in " + where) + " takes column names, not the sort-key"
                + " descriptor " + ExpressionPrinter.print(descriptor)
                + " — asc() / desc() order a " + PARAMETER + "= list only; write the column bare";
    }


    /**
     * The authored members of a {@code by=} argument: the list literal's items, or the one bare
     * operand (a descriptor, a column, a {@code $} or computed expression — C5).
     *
     * @param by
     *            the argument
     * @return the members
     */
    public static List<Expr> members(Expr by)
    {
        if (by instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
        {
            @SuppressWarnings("unchecked")
            List<Expr> items = (List<Expr>) lit.value();
            return items;
        }
        return List.of(by);
    }


    /**
     * Reads a {@code by=} argument at load.
     *
     * @param fn
     *            the function, for the messages
     * @param by
     *            the argument, or {@code null} when absent
     * @return the keys, empty when absent
     * @throws ExpressionException
     *             for a member that is neither a column, a descriptor of one nor a spliceable
     *             member, or a quoted name (R1)
     */
    public static List<Key> read(String fn, @Nullable Expr by)
    {
        if (by == null)
        {
            return List.of();
        }
        List<Key> out = new ArrayList<>();
        for (Expr member : members(by))
        {
            boolean descending = member instanceof Expr.Call c && isDescriptor(c)
                    && "desc".equals(c.name());
            Nulls nulls = nullsOf(fn, member);
            Expr column = column(member);
            if (isDescriptor(column))
            {
                // SPEC §sort keys: a key is asc(COL) / desc(COL) / a bare column — a descriptor
                // wraps a column (or num(COL)), never another descriptor (PF-cumba-corej round 3:
                // asc(asc(X)) read the inner descriptor as a computed name member, at both slot
                // forms; only the list form with a num() inside was refused, by stage A)
                throw new ExpressionException(fn + " sort key " + ExpressionPrinter.print(member)
                        + " must be a column, num(COL), asc(COL) or desc(COL)");
            }
            if (column instanceof Expr.Call numCall && isNumericKey(numCall))
            {
                // EL1: num(COL) — read before the computed-member reading (a num() is not a name
                // yielded once per run, it orders by the column's converted cells)
                Expr.Ref ref = numericKeyColumn(fn, member, numCall);
                out.add(new Key(new GroupSplice.Name(ref.name()), descending, nulls, true));
                continue;
            }
            GroupSplice.Member spliced = GroupSplice.spliced(column);
            if (spliced != null)
            {
                out.add(new Key(spliced, descending, nulls));
                continue;
            }
            if (column instanceof Expr.Lit lit)
            {
                String bare = member instanceof Expr.Call c && isDescriptor(c)
                        ? c.name() + "(" + lit.value() + ")"
                        : String.valueOf(lit.value());
                throw new ExpressionException(fn + " sort key " + ExpressionPrinter.print(member)
                        + " takes a column reference, not a string literal — write " + bare
                        + "; a quoted name is a string, never a column");
            }
            // R5 A-L1: a wildcard key is the dotless `--X` domain prefix the pre-SK readers took
            // (GroupedAggregate.isDomainPrefixWildcard); `DM.--SEQ` / `SUPP--.QVAL` order nothing
            if (!(column instanceof Expr.Ref ref) || !isWrittenColumn(ref))
            {
                throw new ExpressionException(fn + " sort key " + ExpressionPrinter.print(member)
                        + " must be a column, num(COL), asc(COL) or desc(COL)");
            }
            out.add(new Key(new GroupSplice.Name(ref.name()), descending, nulls));
        }
        if (out.isEmpty())
        {
            throw new ExpressionException(fn + " " + PARAMETER + "=[] names no sort key");
        }
        return List.copyOf(out);
    }


    /**
     * The {@code nulls=} placement a descriptor writes: {@code "first"} / {@code "last"}, or
     * {@code null} when omitted (or {@code member} is no descriptor). Runbook W4 SB3
     * ({@code PLAN-is-sorted-by-direction} N2, coordinator W4-D12): only the two lower-case string
     * literals are a placement — a case variant ({@code "Last"} is refused, not folded), another
     * string or a non-literal is a load error, and so is a descriptor keyword other than
     * {@code nulls=} ({@code asc(X, null="last")}); before SB3 each parsed and silently kept the
     * default placement.
     *
     * @throws ExpressionException
     *             for an unknown descriptor keyword or {@code nulls=} value
     */
    private static @Nullable Nulls nullsOf(String fn, Expr member)
    {
        if (!(member instanceof Expr.Call c) || !isDescriptor(c))
        {
            return null;
        }
        for (String keyword : c.kwargs().keySet())
        {
            if (!NULLS_PARAMETER.equals(keyword))
            {
                throw new ExpressionException(fn + " sort key " + ExpressionPrinter.print(member)
                        + ": a sort-key descriptor takes only " + NULLS_PARAMETER + "=, not "
                        + keyword + "=");
            }
        }
        Expr written = c.kwargs().get(NULLS_PARAMETER);
        if (written == null)
        {
            return null;
        }
        Object value = written instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING
                ? lit.value()
                : null;
        if ("first".equals(value))
        {
            return Nulls.FIRST;
        }
        if ("last".equals(value))
        {
            return Nulls.LAST;
        }
        throw new ExpressionException(fn + " sort key " + ExpressionPrinter.print(member) + ": "
                + NULLS_PARAMETER + "= takes \"first\" or \"last\" (lower case), not "
                + ExpressionPrinter.print(written));
    }


    /**
     * O17's pure rename for the three single-key readers: {@code by=} holding exactly one ascending
     * key ({@code by=AESEQ}, {@code by=[asc(AESEQ)]}, {@code by=$one}); more keys, {@code desc} or
     * a {@code nulls=} placement is the load error <i>"not supported for &lt;f&gt;"</i> — no new
     * behaviour (W4 SB3 / O17).
     *
     * @param fn
     *            the function
     * @param by
     *            the {@code by=} argument, or {@code null}
     * @return the one key (its member, and whether it is a {@code num(COL)} key — EL1)
     * @throws ExpressionException
     *             when it is absent, or the key is not one ascending column
     */
    public static Key single(String fn, @Nullable Expr by)
    {
        if (by == null)
        {
            throw new ExpressionException(
                    fn + " requires " + PARAMETER + "=, the column that orders the group");
        }
        List<Key> keys = read(fn, by);
        if (keys.size() != 1 || keys.get(0).descending() || keys.get(0).nulls() != null)
        {
            throw new ExpressionException("more than one sort key, desc or " + NULLS_PARAMETER
                    + "= is not supported for " + fn + ": write " + PARAMETER + "=COL or "
                    + PARAMETER + "=[asc(COL)] (" + ExpressionPrinter.print(by) + ")");
        }
        return keys.get(0);
    }


    /**
     * Runbook W4 OR2 (owner O17, coordinator W4-D2): the retired {@code ordering=} keyword of the
     * three single-key readers, read from the WRITTEN keywords — the load error names the rename
     * ("write by="), where the binder would only say the parameter does not exist. The loader's
     * seam pass ({@link #checkSingleKeyCall}) runs it before stage A on every path; the compiler's
     * arms run it too, for a call compiled outside the seam.
     *
     * @param call
     *            the authored call
     * @throws ExpressionException
     *             when {@code call} writes {@code ordering=}
     */
    public static void rejectRetiredOrdering(Expr.Call call)
    {
        Expr ordering = call.kwargs().get(RETIRED_PARAMETER);
        if (ordering != null)
        {
            throw new ExpressionException(call.name() + ": " + RETIRED_PARAMETER
                    + "= is retired \u2014 write " + PARAMETER + "="
                    + ExpressionPrinter.print(ordering) + " (the same one ascending key)");
        }
    }

    /**
     * The single-key readers that take {@code by=} by KEYWORD only: the two whose compiler arm
     * reads it from the keywords ({@code ExprCompiler.orderingMember}), and — since
     * {@code PLAN-language-retirements} P5 (owner 2026-10-24), one rule for all three —
     * {@code is_last_in_group}, whose arm reads its bound slot, so its retired positional key is
     * refused with the same text.
     */
    private static final java.util.Set<String> KEYWORD_ONLY_READERS = java.util.Set.of(
            "empty_within_except_last_row", "has_next_corresponding_record", "is_last_in_group");

    /** The three single-key readers (O17: exactly one ascending key, a pure rename). */
    private static final List<String> SINGLE_KEY_READERS = List.of("empty_within_except_last_row",
            "has_next_corresponding_record", "is_last_in_group");

    /** The reader whose several keys are refused positionally (T2 fold, review L2-L3). */
    private static final String IS_SORTED_BY = "is_sorted_by";

    /**
     * The sort-key descriptor surface for the language listing ({@code RuleLanguage}'s
     * {@code sort-keys:} section, T2 fold review L4-LOW-1): the descriptors and their keyword, a
     * bare column's direction, the {@code nulls=} vocabulary, the readers that take {@code by=} by
     * keyword only and the single-key readers - derived from this class's own rosters.
     *
     * @return the lines, in a fixed order
     */
    public static List<String> surfaceLines()
    {
        List<String> descriptors = new ArrayList<>();
        for (String d : DESCRIPTORS)
        {
            descriptors.add(d + "(column, " + NULLS_PARAMETER + "=?)");
        }
        List<String> nulls = new ArrayList<>();
        for (Nulls n : Nulls.values())
        {
            nulls.add(n.name().toLowerCase(java.util.Locale.ROOT));
        }
        java.util.Set<String> keywordOnly = new java.util.TreeSet<>(KEYWORD_ONLY_READERS);
        keywordOnly.add(IS_SORTED_BY);
        return List.of("descriptors: " + String.join(",", descriptors),
                "bare-column: " + DESCRIPTORS.get(0),
                "numeric-key: " + NUMERIC_KEY + "(column) (one written column; bare or in a"
                        + " descriptor)",
                NULLS_PARAMETER + ": " + String.join(",", nulls)
                        + " (static string literal; default "
                        + Nulls.FIRST.name().toLowerCase(java.util.Locale.ROOT) + ")",
                "keyword-only: " + String.join(",", keywordOnly),
                "single-key: " + String.join(",", SINGLE_KEY_READERS) + " (one ascending key)");
    }


    /**
     * The load-time seam of the three single-key readers ({@code RulePackageLoader}'s tailored
     * readers, O17): a retired {@code ordering=} refused first ({@link #rejectRetiredOrdering}),
     * then the call bound against its descriptor and its {@code by=} judged by {@link #single} — so
     * {@code desc}, two keys, {@code nulls=} or no key are load errors on the inline Check surface
     * as on a binding. A POSITIONAL key of any of the three is refused naming the keyword (W4 fold,
     * R5 P1-M1, for the two whose arms read {@code by=} by keyword — it bound here and was then
     * lost there; {@code PLAN-language-retirements} P5 for {@code is_last_in_group}).
     *
     * @param call
     *            the authored call
     * @throws ExpressionException
     *             the reader's refusal
     */
    public static void checkSingleKeyCall(Expr.Call call)
    {
        rejectRetiredOrdering(call);
        // W4 review LOW-1 (PACK H fold), G-401 / UG-1: a partition slot (within=, or
        // empty_within_except_last_row's group) is one column or a composite list; an empty list is
        // refused at load on every path
        net.cumba.corej.core.expr.eval.ExprCompiler.rejectEmptyPartition(call);
        Expr by = boundBy(call);
        if (by != null && KEYWORD_ONLY_READERS.contains(call.name())
                && !call.kwargs().containsKey(PARAMETER))
        {
            throw new ExpressionException(
                    call.name() + " takes its sort key by keyword \u2014 write " + PARAMETER + "="
                            + ExpressionPrinter.print(by));
        }
        single(call.name(), by);
    }


    /**
     * Runbook W4 SB3: the load-time seam of {@code is_sorted_by} ({@code RulePackageLoader}'s
     * tailored readers) — its {@code by=} read by {@link #read}, so an unknown {@code nulls=} value
     * or descriptor keyword is the rule's load error on every path; a POSITIONAL key is refused
     * naming the keyword (T2 fold, review L2-L3: the compiler reads {@code by=} by keyword only).
     * (The compiler's own refusal only degrades an inline Check.)
     *
     * @param call
     *            the authored call
     * @throws ExpressionException
     *             the reader's refusal
     */
    public static void checkSortKeyCall(Expr.Call call)
    {
        // W4 review LOW-1 (PACK H fold), UG-1: the empty-within= refusal reaches an inline Check
        // only through this seam (the compiler's refusal would only degrade it) — after the
        // keep_missings refusal, in the compiler arm's order, so `within=[], keep_missings=`
        // keeps naming keep_missings (KeepMissingsWithinLoadTest)
        net.cumba.corej.core.expr.eval.ExprCompiler.rejectKeepMissingsWithoutWithin(call);
        net.cumba.corej.core.expr.eval.ExprCompiler.rejectEmptyPartition(call);
        Expr by = boundBy(call);
        if (by != null && !call.kwargs().containsKey(PARAMETER))
        {
            // T2 fold (review L2-L3, like the W4 fold's P1-M1): the compiler arm reads by= from
            // the keywords only (ExprCompiler.compileTargetIsNotSortedBy), so a positional key
            // bound here and was lost there - the rule degraded
            throw new ExpressionException(
                    call.name() + " takes its sort keys by keyword \u2014 write " + PARAMETER + "="
                            + ExpressionPrinter.print(by));
        }
        read(call.name(), by);
    }


    /** The {@code by=} slot of {@code call} bound against its descriptor, or {@code null}. */
    private static @Nullable Expr boundBy(Expr.Call call)
    {
        net.cumba.corej.core.expr.eval.FunctionDescriptor descriptor = net.cumba.corej.core.expr.eval.FunctionRegistry
                .descriptor(call.name());
        if (descriptor == null)
        {
            return null;
        }
        List<@Nullable Expr> bound = net.cumba.corej.core.expr.eval.ArgumentBinder.bind(descriptor,
                call);
        List<net.cumba.corej.core.expr.eval.Parameter> params = descriptor.parameters();
        for (int i = 0; i < params.size() && i < bound.size(); i++)
        {
            if (PARAMETER.equals(params.get(i).name()))
            {
                return bound.get(i);
            }
        }
        return null;
    }


    /**
     * The keys of a run: every spliced member resolved to the column names it holds (each name one
     * key, the member's direction), a written name as authored. Prefixes are the caller's
     * ({@code resolveDomainPrefix}).
     *
     * @param fn
     *            the function, for the messages
     * @param keys
     *            the keys as authored
     * @param ctx
     *            the evaluation context
     * @param foreign
     *            whether the call names {@code domain=} ({@link GroupSplice#splice})
     * @return the resolved keys
     */
    public static List<ResolvedKey> resolve(String fn, List<Key> keys, EvaluationContext ctx,
            boolean foreign)
    {
        return resolve(fn, keys, ctx, foreign, false);
    }


    /**
     * {@link #resolve(String, List, EvaluationContext, boolean)} for a call that names its
     * {@code domain=} literal: a foreign call unless it is {@code "--"}, the evaluated dataset's
     * own family, where a spliced bare {@code --} key is admitted as in {@code group=}
     * ({@code PLAN-engine-gap-split-domain-family-seq} SDF-D8, RV-P57T2 LOW-1).
     *
     * @param fn
     *            the function, for the messages
     * @param keys
     *            the keys as authored
     * @param ctx
     *            the evaluation context
     * @param dataset
     *            the call's {@code domain=} literal, {@code null} without one
     * @return the resolved keys
     */
    public static List<ResolvedKey> resolve(String fn, List<Key> keys, EvaluationContext ctx,
            @Nullable String dataset)
    {
        return resolve(fn, keys, ctx, dataset != null, GroupedAggregate.isOwnFamily(dataset));
    }


    private static List<ResolvedKey> resolve(String fn, List<Key> keys, EvaluationContext ctx,
            boolean foreign, boolean ownFamily)
    {
        List<ResolvedKey> out = new ArrayList<>(keys.size());
        for (Key key : keys)
        {
            if (key.member() instanceof GroupSplice.Name name)
            {
                out.add(new ResolvedKey(name.name(), key.descending(), key.nulls(), key.numeric()));
                continue;
            }
            for (String column : GroupSplice.splice(fn, PARAMETER + "= sort key",
                    List.of(key.member()), ctx, foreign, ownFamily,
                    "a sort key is a column of the ordered table, written bare"))
            {
                out.add(new ResolvedKey(column, key.descending(), key.nulls(), key.numeric()));
            }
        }
        return List.copyOf(out);
    }


    /**
     * The column names of resolved keys, in order.
     *
     * @param keys
     *            resolved keys
     * @return the names
     */
    public static List<String> columns(List<ResolvedKey> keys)
    {
        List<String> out = new ArrayList<>(keys.size());
        for (ResolvedKey key : keys)
        {
            out.add(key.column());
        }
        return out;
    }


    /**
     * The rows of {@code table} in the order of {@code keys} — {@link CellOrder} per key, each key
     * classified over its cells in these rows (owner O22), {@code desc} reversing it, an absent key
     * column ordering nothing (EC-44), ties kept in the order given (a stable sort: file order) —
     * with the blank and missing cells of each key placed by its {@code nulls=}: first unless
     * {@code nulls="last"}, whatever the key's direction (W2-D3), two of them tied (file order).
     * The order of {@code is_sorted_by} (runbook W2 SB1 / SB2) and of {@code sequence} (W2 fold, R5
     * PC-1). ⭐ Each key is decorated ONCE ({@link CellOrder#key}) and an {@code int[]} of positions
     * is merge-sorted over the decorated arrays, so no comparison re-reads a cell (R5 A-M2).
     *
     * @param table
     *            the table whose rows are ordered
     * @param keys
     *            the resolved keys
     * @param rows
     *            the row indices to order (not modified)
     * @return the row indices in key order
     */
    public static int[] sortRowsPlacingNulls(IDataTable table, List<ResolvedKey> keys, int[] rows)
    {
        return sort(table, keys, rows);
    }


    /**
     * The rows in the order of ONE ascending key read straight from {@code column} — the order of
     * {@code has_next_corresponding_record} and {@code empty_within_except_last_row}
     * ({@code PLAN-by-key-numeric-order}, owner BK1: {@link CellOrder}, the order
     * {@link #sortRowsPlacingNulls} gives {@code is_sorted_by} and {@code sequence}): the key
     * classified over its cells in these rows, a numeric key by value, any other ISO part by part
     * with the UTC offset applied first, then text; the blank and missing cells first, tied; ties
     * kept in the order given (a stable sort: file order). The single-key readers take no
     * {@code desc} and no {@code nulls=} ({@link #single}, O17), so the key is ascending with its
     * blanks first — where the retired text comparison put a blank or missing cell (as {@code ""}).
     *
     * @param column
     *            the key's column
     * @param rows
     *            the row indices to order (not modified)
     * @return the row indices in key order
     */
    public static int[] sortRowsByColumn(IDataTableColumn column, int[] rows)
    {
        return sortRowsByColumn(column, false, rows);
    }


    /**
     * {@link #sortRowsByColumn(IDataTableColumn, int[])} with a {@code num(COL)} key
     * ({@code PLAN-feature-engine-language} EL1): {@code numeric} orders by the converted cells
     * ({@link CellOrder#numericKey}), an unconvertible cell with the missings (first), an
     * equal-number tie by the cell's own text.
     *
     * @param column
     *            the key's column
     * @param numeric
     *            {@code true} for a {@code num(COL)} key
     * @param rows
     *            the row indices to order (not modified)
     * @return the row indices in key order
     */
    public static int[] sortRowsByColumn(IDataTableColumn column, boolean numeric, int[] rows)
    {
        CellOrder.Key key = numeric ? CellOrder.numericKey(column, rows)
                : CellOrder.key(column, rows);
        return sortDecorated(List.of(key), new boolean[1], new boolean[1], rows);
    }


    private static int[] sort(IDataTable table, List<ResolvedKey> keys, int[] rows)
    {
        DataTableMeta meta = table.getMetaData();
        List<CellOrder.Key> decorated = new ArrayList<>(keys.size());
        List<ResolvedKey> present = new ArrayList<>(keys.size());
        for (ResolvedKey key : keys)
        {
            int idx = meta.getColumnIndex(key.column());
            if (idx >= 0)
            {
                // O24: one packed long per row, read straight from the column (a tie re-reads
                // the cell's text) - no list of values, no retained string copy
                IDataTableColumn column = table.getColumn(idx);
                decorated.add(key.numeric() ? CellOrder.numericKey(column, rows)
                        : CellOrder.key(column, rows));
                present.add(key);
            }
        }
        int width = decorated.size();
        boolean[] reversed = new boolean[width];
        boolean[] nullsLast = new boolean[width];
        for (int k = 0; k < width; k++)
        {
            reversed[k] = present.get(k).descending();
            nullsLast[k] = present.get(k).nullsLast();
        }
        return sortDecorated(decorated, reversed, nullsLast, rows);
    }


    /**
     * The one sort over decorated keys ({@link #sortRowsPlacingNulls}, {@link #sortRowsByColumn}):
     * an {@code int[]} of positions merge-sorted over the keys' decorated arrays, each key's blank
     * and missing cells placed by {@code nullsLast[k]} whatever its direction (W2-D3), {@code desc}
     * swapping the operands; with no key the rows keep the order given.
     */
    private static int[] sortDecorated(List<CellOrder.Key> decorated, boolean[] reversed,
            boolean[] nullsLast, int[] rows)
    {
        int n = rows.length;
        int[] positions = new int[n];
        for (int i = 0; i < n; i++)
        {
            positions[i] = i;
        }
        if (!decorated.isEmpty())
        {
            int width = decorated.size();
            CellOrder.Key[] byKey = decorated.toArray(CellOrder.Key[]::new);
            stableSort(positions, (a, b) ->
            {
                for (int k = 0; k < width; k++)
                {
                    boolean na = byKey[k].blankOrMissing(a);
                    boolean nb = byKey[k].blankOrMissing(b);
                    if (na || nb)
                    {
                        if (na && nb)
                        {
                            continue;
                        }
                        // the placement is the key's, never the direction's (W2-D3)
                        return na == nullsLast[k] ? 1 : -1;
                    }
                    // desc reverses the cell order by swapping the operands (never by negation)
                    int c = reversed[k] ? byKey[k].compare(b, a) : byKey[k].compare(a, b);
                    if (c != 0)
                    {
                        return c;
                    }
                }
                return 0;
            });
        }
        int[] out = new int[n];
        for (int i = 0; i < n; i++)
        {
            out[i] = rows[positions[i]];
        }
        return out;
    }


    /** A stable merge sort of {@code a} under {@code order} (insertion sort below 16 elements). */
    static void stableSort(int[] a, IntBinaryOperator order)
    {
        if (a.length > 1)
        {
            mergeSort(a, new int[a.length], 0, a.length, order);
        }
    }


    private static void mergeSort(int[] a, int[] scratch, int from, int to, IntBinaryOperator order)
    {
        if (to - from <= INSERTION_THRESHOLD)
        {
            for (int i = from + 1; i < to; i++)
            {
                int value = a[i];
                int j = i;
                // > 0, never >= 0: an equal element stays before the one inserted (stable)
                while (j > from && order.applyAsInt(a[j - 1], value) > 0)
                {
                    j--;
                }
                if (j < i)
                {
                    System.arraycopy(a, j, a, j + 1, i - j);
                    a[j] = value;
                }
            }
            return;
        }
        int middle = (from + to) >>> 1;
        mergeSort(a, scratch, from, middle, order);
        mergeSort(a, scratch, middle, to, order);
        if (order.applyAsInt(a[middle - 1], a[middle]) <= 0)
        {
            return; // already in order
        }
        System.arraycopy(a, from, scratch, from, to - from);
        int left = from;
        int right = middle;
        for (int k = from; k < to; k++)
        {
            // <= keeps the left (earlier) element first on a tie: stable
            if (right >= to
                    || (left < middle && order.applyAsInt(scratch[left], scratch[right]) <= 0))
            {
                a[k] = scratch[left++];
            }
            else
            {
                a[k] = scratch[right++];
            }
        }
    }
}
