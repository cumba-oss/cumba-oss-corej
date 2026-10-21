package net.cumba.corej.core.expr.eval;

import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.typed.ExprType;
import org.jspecify.annotations.Nullable;

/**
 * The <b>strict column slots</b> of the compiler-dispatched readers ({@code
 * PLAN-binding-substitutability-e6-gaps} G2, BF-C2; BF-Q1 ⓐ): the (function, parameter) pairs whose
 * operand is read as a column NAME by a strict reader — {@code ExprCompiler.strictColumnName} /
 * {@code strictColumnMembers}, every {@code groupOperandName} reader's positional name / key /
 * value / target, the set operators' fixed slots, {@code sortKeyMember}'s key — or spliced as a
 * list of names ({@code GroupSplice.SPLICE_SLOTS}). A {@code $}-binding that holds a <b>bare
 * column</b> (a {@code COLUMN}, a {@code --} wildcard column, a dotted reference — never a string,
 * a list or a call) is written in place at such a slot at load time
 * ({@code BindingInliner.inlineNameSlotBinding}), so {@code has_mixed_emptiness_within_group($x,
 * …)} with {@code $x: AETERM} is the inline {@code (AETERM, …)} to every reader (at the
 * ordered-subset name / value that is the inline column's shape refusal — a column is no list,
 * review r2 M2 — one sentence for both spellings): the compiler cannot know what {@code $x} holds
 * (plans are memoised structurally per {@code Expr}), so the move is the loader's and stage A's,
 * exactly as the name-slot move ({@link NameSlots}) is. ⛔ Not {@code Parameter.nameSlot}: that
 * would change the {@code --} specialisation of string literals and widen the name-slot roster
 * ({@code NameSlotRosterTest}).
 *
 * <p>
 * A string binding stays a string (W8 R1: a quoted name is never a column — the reader's own
 * refusal applies), a string or name-list {@code $k} at a positional key keeps W4-D3's hint
 * ({@code ExprCompiler.positionalBindingKey}), a computed binding keeps its own refusal — the move
 * admits bare column references alone.
 * </p>
 */
public final class StrictColumnSlots
{

    /** The single-name strict slots, function → parameters (the splice slots are read live). */
    private static final Map<String, Set<String>> NAME_SLOTS = Map.ofEntries(
            Map.entry("has_mixed_emptiness_within_group", Set.of("name")),
            Map.entry("has_multiple_values_for", Set.of("name", "key")),
            Map.entry("present_on_multiple_rows_within", Set.of("name")),
            Map.entry("empty_within_except_last_row", Set.of("name")),
            Map.entry("has_next_corresponding_record", Set.of("name", "value")),
            Map.entry("is_sorted_by", Set.of("target")),
            Map.entry("is_unique_relationship", Set.of("name", "value")),
            Map.entry("is_not_unique_relationship", Set.of("name", "value")),
            Map.entry("is_inconsistent_across_dataset", Set.of("name", "key")),
            Map.entry("inconsistent_enumerated_columns", Set.of("name")),
            Map.entry("has_same_values", Set.of("name")),
            Map.entry("is_unique_value", Set.of("name")),
            Map.entry("is_not_unique_value", Set.of("name")),
            Map.entry("contains_all", Set.of("source")),
            Map.entry("not_contains_all", Set.of("source")),
            Map.entry("is_ordered_subset_of", Set.of("name", "value")),
            Map.entry("is_not_ordered_subset_of", Set.of("name", "value")));

    private StrictColumnSlots()
    {
    }


    /**
     * Whether positional argument {@code position} of {@code call} is a strict column slot.
     *
     * @param call
     *            the call
     * @param position
     *            the positional index
     * @return the answer, {@code false} for an unknown function or position
     */
    public static boolean isStrictColumnSlot(Expr.Call call, int position)
    {
        Parameter p = parameterAt(call, position);
        return p != null && isStrictColumnSlot(call, p.name());
    }


    /**
     * Whether the parameter named {@code parameter} of {@code call} is a strict column slot: one of
     * {@link #NAME_SLOTS}, or a splice slot of the call ({@code GroupSplice.spliceSlots}).
     *
     * @param call
     *            the call
     * @param parameter
     *            the parameter name
     * @return the answer
     */
    public static boolean isStrictColumnSlot(Expr.Call call, String parameter)
    {
        Set<String> named = NAME_SLOTS.get(call.name());
        if (named != null && named.contains(parameter))
        {
            return true;
        }
        for (net.cumba.corej.core.exec.GroupSplice.Slot slot : net.cumba.corej.core.exec.GroupSplice
                .spliceSlots(call))
        {
            if (slot.parameter().equals(parameter))
            {
                return true;
            }
        }
        return false;
    }


    /**
     * Whether the parameter named {@code parameter} of {@code call} is declared a LIST (a bound
     * column written in its place becomes the one-member list {@code [X]}).
     *
     * @param call
     *            the call
     * @param parameter
     *            the parameter name
     * @return the answer, {@code false} for an unknown parameter
     */
    public static boolean isListSlot(Expr.Call call, String parameter)
    {
        FunctionDescriptor d = FunctionRegistry.descriptor(call.name());
        if (d == null)
        {
            return false;
        }
        for (Parameter p : d.parameters())
        {
            if (p.name().equals(parameter))
            {
                return p.type() instanceof ExprType.ListOf;
            }
        }
        return false;
    }


    /** The parameter name of positional {@code position}, or {@code null}. */
    public static @Nullable String parameterName(Expr.Call call, int position)
    {
        Parameter p = parameterAt(call, position);
        return p == null ? null : p.name();
    }


    private static @Nullable Parameter parameterAt(Expr.Call call, int position)
    {
        FunctionDescriptor d = FunctionRegistry.descriptor(call.name());
        if (d == null)
        {
            return null;
        }
        List<Parameter> params = d.parameters();
        if (position < params.size())
        {
            return params.get(position);
        }
        // a trailing collector takes every further positional
        return !params.isEmpty() && params.get(params.size() - 1).collector()
                ? params.get(params.size() - 1)
                : null;
    }
}
