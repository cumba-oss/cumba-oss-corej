package net.cumba.corej.core.exec;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;

/**
 * ⭐ {@code PLAN-structural-group-key-check} ({@code REG-Q4} QK16 (b) + QK19 (b)): the group key of
 * every {@code domain=} grouped call a rule can still evaluate is decided <b>before any row is
 * judged</b>, from the datasets' columns alone — so a study whose {@code domain=} dataset shares no
 * member of the key with the evaluated rows ERRORs the rule whatever its record values are, the way
 * a degenerate join key does ({@code KeyGates}, {@code REG-Q3}).
 *
 * <p>
 * Until this pass the {@link DegenerateGroupKeyException} was raised only when the call was
 * <i>read</i>: bindings are lazy (D-W0-3) and an {@code and} stops on an empty mask (E2), so the
 * same study errored or answered <i>no findings</i> depending on unrelated cell values
 * ({@code FDA-SD1032} on an IE without {@code USUBJID} errored only when some subject was a screen
 * failure).
 * </p>
 *
 * <h2>What it does, and what it does not</h2>
 * <ul>
 * <li><b>Sites</b> (SG-3): every grouped call over another dataset in the <i>effective</i> Check
 * ({@code Fix #222}'s suppression applied — a branch that cannot contribute a finding is no site),
 * in each runnable level, in the Outcome's {@code $}-outputs, in every binding those reach
 * (transitively), and in every binding nothing references at all.</li>
 * <li><b>Key only</b> (SG-2): per site, the call family's own structural prelude
 * ({@code keyInputs}: the {@code domain=} dataset as the call resolves it — a split family unions,
 * an un-unionable split raises {@code InvalidJoinedDomainException}; the family's early exits,
 * SG-4) and {@link GroupedAggregate#decidedSidedKey}. The binding, its target and its filter are
 * never evaluated (D-W0-3 holds for the value); the one binding that runs is a {@code $}-spliced
 * member's name list (SG-7).</li>
 * <li><b>Memo and WARNING</b> (SG-2): the decided key is the call's own memo entry, so the read
 * finds it and logs nothing; the one-side WARNINGs go to the caller's list, which the runner logs
 * once on {@code GroupedAggregate}'s logger.</li>
 * <li><b>Nested sites</b>: a call inside another grouped call over another dataset is read on that
 * call's target table; it is decided only when the outer {@code domain=} dataset is present, before
 * the outer key (the read's order), and stores no memo entry and no WARNING — the read, if any,
 * decides and logs as before. A nested call with a {@code $}-spliced member is left to its read
 * (its splice would need the outer call's pre-resolved bindings).</li>
 * </ul>
 */
final class GroupKeyPrepass
{

    /**
     * The seven grouped functions that take both a {@code domain} and a {@code group} parameter —
     * the family dispatch of {@link #keyInputs}. {@code GroupKeyPrepassTest} asserts it equal to
     * the registry's descriptors with both parameters.
     */
    static final List<String> FAMILIES = List.of(GroupedAggregate.MAX, GroupedAggregate.MAX_DATE,
            GroupedAggregate.MIN_DATE, ReadValue.NAME, Distinct.NAME, Sequence.NAME,
            RecordCount.NAME);

    private GroupKeyPrepass()
    {
    }

    /**
     * One grouped call over another dataset whose key the pass decides.
     *
     * @param fn
     *            the function name (one of {@link #FAMILIES})
     * @param call
     *            the authored call
     * @param outer
     *            the grouped call over another dataset whose arguments hold it, or {@code null}
     */
    record GroupKeySite(String fn, Expr.Call call, Expr.@Nullable Call outer)
    {
    }

    /**
     * The sites of one (rule, dataset) execution (SG-3).
     *
     * @param rule
     *            the rule, specialised for the dataset
     * @param ctx
     *            the execution's context (its Check override is the effective Check)
     * @param levels
     *            the level plans of a multi-level rule, or {@code null}
     * @return the sites, in walk order, without duplicates; empty for a rule without a grouped call
     *         over another dataset
     */
    static List<GroupKeySite> sites(Rule rule, EvaluationContext ctx,
            @Nullable List<CheckLevelPlan> levels)
    {
        if (rule.groupKeyCalls().isEmpty())
        {
            return List.of();
        }
        List<Expr> roots = new ArrayList<>(2);
        if (levels == null)
        {
            Expr check = RuleRunner.checkExprOf(rule, ctx);
            if (check != null)
            {
                roots.add(check);
            }
        }
        else
        {
            for (CheckLevelPlan level : levels)
            {
                if (!level.collapsed() && level.skipReason() == null)
                {
                    roots.add(level.expr());
                }
            }
        }
        List<CompiledBinding> bindings = rule.bindingOrder();
        Set<String> read = new LinkedHashSet<>();
        Outcome outcome = rule.getOutcome();
        if (outcome != null && outcome.getOutputVariables() != null)
        {
            for (String output : outcome.getOutputVariables())
            {
                if (rule.compiledBinding(output) != null)
                {
                    read.add(output);
                }
            }
        }
        // a binding nothing references at all — not the authored Check, a level, the
        // Precondition, the Outcome, nor another binding — is a site whether or not it is read
        Set<String> referenced = new HashSet<>(read);
        List<Expr> authored = new ArrayList<>(roots);
        if (rule.getCheckExpr() != null)
        {
            authored.add(rule.getCheckExpr());
        }
        if (rule.getCheckLevelExprs() != null)
        {
            authored.addAll(rule.getCheckLevelExprs().values());
        }
        if (rule.getPreconditionExpr() != null)
        {
            authored.add(rule.getPreconditionExpr());
        }
        for (Expr e : authored)
        {
            bindingRefs(e, referenced);
        }
        for (CompiledBinding binding : bindings)
        {
            bindingRefs(binding.expression(), referenced);
        }
        for (CompiledBinding binding : bindings)
        {
            if (!referenced.contains(binding.name()))
            {
                read.add(binding.name());
            }
        }
        for (Expr root : roots)
        {
            bindingRefs(root, read);
        }
        // the bindings reachable from the roots, transitively
        Deque<String> pending = new ArrayDeque<>(read);
        while (!pending.isEmpty())
        {
            CompiledBinding binding = rule.compiledBinding(pending.pop());
            if (binding == null)
            {
                continue;
            }
            Set<String> next = new LinkedHashSet<>();
            bindingRefs(binding.expression(), next);
            for (String name : next)
            {
                if (read.add(name))
                {
                    pending.add(name);
                }
            }
        }
        Set<GroupKeySite> out = new LinkedHashSet<>();
        for (Expr root : roots)
        {
            collect(root, null, out);
        }
        for (CompiledBinding binding : bindings)
        {
            if (read.contains(binding.name()))
            {
                collect(binding.expression(), null, out);
            }
        }
        return List.copyOf(out);
    }


    /**
     * Decides the key of every site (SG-4 precedence: the family's own exits first), throwing the
     * rule's ERROR on the first degenerate one.
     *
     * @param sites
     *            the sites ({@link #sites})
     * @param ctx
     *            the execution's context
     * @param warnings
     *            receives the one-side WARNING texts of the top-level sites
     * @throws DegenerateGroupKeyException
     *             a site's key has no member on both sides after a one-side drop
     */
    static void check(List<GroupKeySite> sites, EvaluationContext ctx, List<String> warnings)
    {
        for (GroupKeySite site : sites)
        {
            Expr.Call outer = site.outer();
            if (outer == null)
            {
                GroupedAggregate.KeyInputs in = keyInputs(ctx, site.fn(), site.call());
                if (in != null)
                {
                    GroupedAggregate.decidedSidedKey(ctx, in.fn(), in.grouped(), in.groupNames(),
                            in.memoKey(), warnings::add);
                }
                continue;
            }
            // nested: gated by the outer call's absent-dataset exit, read on its target table
            IDataTable outerTable = GroupedAggregate.resolveTarget(ctx, datasetOf(outer));
            if (outerTable == null || spliced(site.call()))
            {
                continue;
            }
            EvaluationContext inner = EvaluationContext.builder().table(outerTable)
                    .ruleId(ctx.getRuleId()).suppMerge(false)
                    .collectedDateTokens(ctx.getCollectedDateTokens())
                    .libraryProvider(ctx.getLibraryProvider())
                    // pack review L4 / M3: the run's define and shared cache, as the Check's
                    .defineProvider(ctx.getDefineProvider()).vlmResolver(ctx.getVlmResolver())
                    .definePresence(ctx.getDefinePresence())
                    .sharedIndexCache(ctx.getSharedIndexCache())
                    .domainName(outerTable.getMetaData().getName())
                    .datasetResolver(ctx.getDatasetResolver()).build();
            GroupedAggregate.KeyInputs in = keyInputs(inner, site.fn(), site.call());
            if (in != null)
            {
                GroupedAggregate.sidedKey(inner, in.fn(), in.grouped(), in.groupNames(), _ ->
                {
                    // the read logs the nested WARNING, on the outer target's own memo
                });
            }
        }
    }


    /** The family dispatch: each family's own structural prelude. */
    private static GroupedAggregate.@Nullable KeyInputs keyInputs(EvaluationContext ctx, String fn,
            Expr.Call call)
    {
        return switch (fn)
        {
        case GroupedAggregate.MAX, GroupedAggregate.MAX_DATE, GroupedAggregate.MIN_DATE -> GroupedAggregate
                .keyInputs(ctx, call);
        case ReadValue.NAME -> ReadValue.keyInputs(ctx, call);
        case Distinct.NAME -> Distinct.keyInputs(ctx, call);
        case Sequence.NAME -> Sequence.keyInputs(ctx, call);
        case RecordCount.NAME -> RecordCount.keyInputs(ctx, call);
        default -> throw new IllegalStateException("not a grouped family: " + fn);
        };
    }


    /** The authored {@code domain=} literal of a site call (its family's reader validated it). */
    private static @Nullable String datasetOf(Expr.Call call)
    {
        return call.kwargs().get(GroupedAggregate.DOMAIN_PARAMETER) instanceof Expr.Lit lit
                && lit.value() instanceof String s ? s : null;
    }


    /** Whether a call's {@code group=} list splices a {@code $}-reference. */
    private static boolean spliced(Expr.Call call)
    {
        Set<String> refs = new HashSet<>();
        Expr group = call.kwargs().get(GroupedAggregate.GROUP_PARAMETER);
        if (group != null)
        {
            bindingRefs(group, refs);
        }
        return !refs.isEmpty();
    }


    private static boolean isSite(Expr.Call call)
    {
        return FAMILIES.contains(call.name())
                && call.kwargs().containsKey(GroupedAggregate.DOMAIN_PARAMETER)
                && call.kwargs().containsKey(GroupedAggregate.GROUP_PARAMETER);
    }


    /** Collects the sites of {@code e}; {@code outer} is the nearest enclosing site call. */
    private static void collect(Expr e, Expr.@Nullable Call outer, Set<GroupKeySite> out)
    {
        for (Expr child : children(e))
        {
            Expr.Call enclosing = outer;
            if (e instanceof Expr.Call call && isSite(call))
            {
                enclosing = call;
            }
            collect(child, enclosing, out);
        }
        if (e instanceof Expr.Call call && isSite(call))
        {
            out.add(new GroupKeySite(call.name(), call, outer));
        }
    }


    /** Adds the {@code $}-names {@code e} reads. */
    private static void bindingRefs(Expr e, Set<String> out)
    {
        if (e instanceof Expr.Ref ref && ref.kind() == OperandKind.OPERATION_REF)
        {
            out.add(ref.name());
        }
        for (Expr child : children(e))
        {
            bindingRefs(child, out);
        }
    }


    private static List<Expr> children(Expr e)
    {
        return switch (e)
        {
        case Expr.Call call ->
        {
            List<Expr> out = new ArrayList<>(call.args().size() + call.kwargs().size());
            out.addAll(call.args());
            out.addAll(call.kwargs().values());
            yield out;
        }
        case Expr.Binary b -> List.of(b.left(), b.right());
        case Expr.And and -> and.parts();
        case Expr.Or or -> or.parts();
        case Expr.Not not -> List.of(not.inner());
        case Expr.Lit lit ->
        {
            if (!(lit.value() instanceof List<?> items))
            {
                yield List.of();
            }
            List<Expr> out = new ArrayList<>(items.size());
            for (Object item : items)
            {
                if (item instanceof Expr x)
                {
                    out.add(x);
                }
            }
            yield out;
        }
        case Expr.Ref _ -> List.of();
        };
    }
}
