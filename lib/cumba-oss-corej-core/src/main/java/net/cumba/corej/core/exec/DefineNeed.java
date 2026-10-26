package net.cumba.corej.core.exec;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.expr.CheckToExpr;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.convert.BindingInliner;
import net.cumba.corej.core.expr.eval.MetadataExprScan;
import net.cumba.corej.core.model.CheckCondition;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.LevelCheck;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.VariableUniverse;
import net.cumba.datatable.report.Severity;
import org.jspecify.annotations.Nullable;

/**
 * ⭐ <b>The one decision whether a rule can run without a Define-XML</b>
 * ({@code PLAN-bugfix-engine-leftovers} EB4, G-30; owner ruling EB-Q1 (c), 2026-10-24): a rule
 * SKIPs for want of a Define by its provider <b>need</b>, and a {@code define_available()} guard
 * discharges the need — on every execution path alike (the row path, the per-variable and broadcast
 * metadata paths, the per-(variable, row) path), and in the pre-run forecast
 * ({@link ProviderRequirements#forecast}), which reads this same decision.
 *
 * <p>
 * <b>Why.</b> Until EB4 the decision was taken per execution path: the row path gated only a bare
 * {@code define_*} operand, so a per-record rule reading {@code var_*("DEFINE")} ran with no Define
 * and read nothing; the metadata paths gated every Define read, so they SKIPPED a rule whose reads
 * sit behind {@code define_available()} — its no-Define arm never ran; and the forecast logged
 * every reader as skipped, rows included. Catalog rulings {@code Q1} (e) / {@code Q21} (c) define
 * what a guarded rule means: with no Define it checks its no-Define arm
 * ({@code CDISC-CG0387}..{@code CG0396}: the {Y, N} default at an unverifiable WARNING level).
 * </p>
 *
 * <h2>What a Define read is</h2>
 * <p>
 * Every surface a rule can read the Define on, with one vocabulary per surface: a metadata accessor
 * at the DEFINE level, a per-record Define accessor, a bare {@code define_*} operand
 * ({@link MetadataExprScan#readsDefineItself}), a registry function with the DEFINE capability
 * ({@link ProviderNeeds#ofCall}: {@code define_variable_names()}, …), each in any check level and
 * in any binding the levels read; and the {@code Define} variable universe (the ItemDefs ARE the
 * rows — no guard can discharge it).
 * </p>
 *
 * <h2>What discharges it</h2>
 * <p>
 * A read is <b>guarded</b> when the run constant {@code define_available()} decides, before the
 * read is evaluated, that its value cannot matter: it stands in an {@code and} AFTER a
 * {@code define_available()} part, or in an {@code or} AFTER a {@code not define_available()} part,
 * on its path from the level's root (through {@code not}, comparisons and call arguments, whatever
 * the polarity — a false guard empties the conjunction and a true negated one fills the
 * disjunction, so the evaluator stops before the read: {@code ExprCompiler.compileAnd} /
 * {@code compileOr}). A binding is read where the level references it, under that reference's
 * guard; a binding no level references counts as an unguarded read (it is forced on its own).
 * </p>
 *
 * <p>
 * ⚠ <b>Order is part of the guard.</b> {@code var_has_codelist("X", "DEFINE") == true and
 * define_available()} reads the Define BEFORE the guard: it is unguarded and the rule SKIPs without
 * a Define. The guard is a short-circuit, so the runtime is what decides "before", and this
 * decision mirrors it exactly — which is what keeps the forecast equal to the run. Write the guard
 * first, as every shipped carrier does.
 * </p>
 *
 * <h2>When the rule SKIPs</h2>
 * <p>
 * Only without a Define provider ({@link #skips}): when some read is unguarded; and, when a
 * Define-XML was supplied but no provider could be built from it
 * ({@link DefinePresence#UNPARSEABLE} with no fallback), for ANY read — {@code define_available()}
 * is then {@code true}, so the guarded reads would run against nothing.
 * </p>
 *
 * @param reads
 *            whether the rule reads the Define-XML at all
 * @param unguarded
 *            whether some read is not discharged by a {@code define_available()} guard
 */
public record DefineNeed(boolean reads, boolean unguarded)
{

    /** The reason text of the no-Define SKIP — one text on every path (EB5 (1)). */
    public static final String SKIP_REASON = "no Define-XML metadata available";

    /** The full status message of the no-Define SKIP. */
    public static final String SKIP_MESSAGE = "Rule skipped — " + SKIP_REASON;

    private static final DefineNeed NONE = new DefineNeed(false, false);

    private static final String GUARD = "define_available";

    /**
     * The need of {@code rule} on a run that asks every level ({@link #of(Rule, Severity)} at
     * {@link Severity#NOTICE}).
     *
     * @param rule
     *            the rule (loaded or specialised)
     * @return the need; {@code reads == false} for a rule that never reads the Define
     */
    public static DefineNeed of(Rule rule)
    {
        return of(rule, Severity.NOTICE);
    }


    /**
     * The need of {@code rule} on a run of severity threshold {@code threshold}: every check level
     * the run asks — PACK I E4 / PI-C13, per RUNNABLE level (review RB2 L2: a level below the
     * threshold is not evaluated, so its Define read must not SKIP the rule) — read through the
     * bindings it references; the bindings no runnable level references, and those an
     * {@code Output_Variables} entry reports (review RB2 L6: the projection evaluates them whatever
     * the Check's guard), as unguarded reads; the engine-written {@code Precondition} and every
     * {@code Match_Datasets} {@code Filter} (review RB2 L1: both are evaluated before the Check, on
     * every path), each under its own guard; and the variable universe.
     *
     * @param rule
     *            the rule (loaded or specialised)
     * @param threshold
     *            the run's severity threshold
     * @return the need; {@code reads == false} for a rule that never reads the Define
     */
    public static DefineNeed of(Rule rule, Severity threshold)
    {
        if (rule.getVariableUniverse() == VariableUniverse.DEFINE)
        {
            return new DefineNeed(true, true);
        }
        Walk walk = new Walk(BindingInliner.compiledExpressions(rule));
        for (Map.Entry<Severity, LevelCheck> level : rule.effectiveCheckLevels().entrySet())
        {
            if (level.getKey().compareTo(threshold) <= 0)
            {
                walkCondition(walk, level.getValue().condition());
            }
        }
        CheckCondition precondition = rule.getPrecondition();
        if (precondition != null)
        {
            walkCondition(walk, precondition);
        }
        if (rule.getMatchDatasets() != null)
        {
            for (MatchDataset match : rule.getMatchDatasets())
            {
                Expr filter = match.filterExpr();
                if (filter != null)
                {
                    walk.visit(filter, false);
                }
            }
        }
        for (Map.Entry<String, Expr> binding : walk.bindings.entrySet())
        {
            if (!walk.reached.contains(binding.getKey()))
            {
                walk.visit(binding.getValue(), false);
            }
        }
        List<String> outputs = rule.getOutcome() != null ? rule.getOutcome().getOutputVariables()
                : null;
        for (String entry : outputs != null ? outputs : List.<String> of())
        {
            Expr body = entry != null ? walk.bindings.get(entry) : null;
            if (body != null)
            {
                walk.visit(body, false);
            }
        }
        return walk.reads ? new DefineNeed(true, walk.unguarded) : NONE;
    }


    /** One condition's reads: its expression, or a typed tree's bare operand gate, unguarded. */
    private static void walkCondition(Walk walk, CheckCondition condition)
    {
        Expr expr = expressionOf(condition);
        if (expr != null)
        {
            walk.visit(expr, false);
        }
        else if (RuleRunner.referencesOperandPrefix(condition, "define_"))
        {
            // a typed tree with no expression surface: its bare operand gate, unguarded
            walk.read(false);
        }
    }


    /**
     * The need of one expression with no bindings — the unit the guard analysis works on.
     *
     * @param expr
     *            the expression
     * @return the need
     */
    public static DefineNeed ofExpr(Expr expr)
    {
        Walk walk = new Walk(Map.of());
        walk.visit(expr, false);
        return walk.reads ? new DefineNeed(true, walk.unguarded) : NONE;
    }


    /**
     * The calls of {@code expr} that stand in a guarded position — every Define read among them is
     * discharged by {@code define_available()} ({@code RulePackageLoader}'s inline availability
     * gate reads it: a guarded inline DEFINE call is gated
     * {@code not define_available() or available(<call>)}, so its gate, too, lets the no-Define arm
     * run). Compared by identity: the nodes of {@code expr} itself.
     *
     * @param expr
     *            the expression
     * @return the guarded call nodes, an identity set
     */
    public static Set<Expr.Call> guardedCalls(Expr expr)
    {
        Walk walk = new Walk(Map.of());
        walk.visit(expr, false);
        return walk.guardedCalls;
    }


    /**
     * Whether the rule SKIPs for want of a Define-XML.
     *
     * @param defineProviderPresent
     *            whether the run has a Define provider
     * @param presence
     *            whether a Define-XML was supplied ({@code define_available()}'s fact)
     * @return {@code true} when the rule cannot run without the missing Define
     */
    public boolean skips(boolean defineProviderPresent, DefinePresence presence)
    {
        if (defineProviderPresent || !reads)
        {
            return false;
        }
        return unguarded || presence != DefinePresence.ABSENT;
    }


    private static @Nullable Expr expressionOf(CheckCondition level)
    {
        if (level instanceof CheckConditionExpression expression)
        {
            return expression.expr();
        }
        try
        {
            return CheckToExpr.toExpr(level);
        }
        catch (ExpressionException _)
        {
            return null;
        }
    }


    /** The guard: the bare run constant {@code define_available()}. */
    private static boolean isGuard(Expr e)
    {
        return e instanceof Expr.Call c && GUARD.equals(c.name()) && c.args().isEmpty()
                && c.kwargs().isEmpty();
    }


    /** The negated guard {@code not define_available()}. */
    private static boolean isNegatedGuard(Expr e)
    {
        return e instanceof Expr.Not n && isGuard(n.inner());
    }

    /** The walk's accumulator: one rule's (or expression's) reads, bindings reached. */
    private static final class Walk
    {

        private final Map<String, Expr> bindings;

        private final Set<String> reached = new HashSet<>();

        private final Set<String> expanding = new HashSet<>();

        private final Set<Expr.Call> guardedCalls = java.util.Collections
                .newSetFromMap(new java.util.IdentityHashMap<>());

        private boolean reads;

        private boolean unguarded;

        Walk(Map<String, Expr> aBindings)
        {
            bindings = aBindings;
        }


        void read(boolean guarded)
        {
            reads = true;
            unguarded |= !guarded;
        }


        void visit(Expr e, boolean guarded)
        {
            switch (e)
            {
            case Expr.And and ->
            {
                boolean g = guarded;
                for (Expr part : and.parts())
                {
                    visit(part, g);
                    g |= isGuard(part);
                }
            }
            case Expr.Or or ->
            {
                boolean g = guarded;
                for (Expr part : or.parts())
                {
                    visit(part, g);
                    g |= isNegatedGuard(part);
                }
            }
            case Expr.Not not -> visit(not.inner(), guarded);
            case Expr.Binary binary ->
            {
                visit(binary.left(), guarded);
                visit(binary.right(), guarded);
            }
            case Expr.Call call ->
            {
                if (guarded)
                {
                    guardedCalls.add(call);
                }
                if (MetadataExprScan.readsDefineItself(call) || ProviderNeeds.ofCall(call).define())
                {
                    read(guarded);
                }
                call.args().forEach(arg -> visit(arg, guarded));
                call.kwargs().values().forEach(arg -> visit(arg, guarded));
            }
            case Expr.Ref ref -> visitRef(ref, guarded);
            case Expr.Lit lit ->
            {
                if (lit.kind() == Expr.LitKind.LIST && lit.value() instanceof List<?> items)
                {
                    for (Object item : items)
                    {
                        if (item instanceof Expr inner)
                        {
                            visit(inner, guarded);
                        }
                    }
                }
            }
            }
        }


        private void visitRef(Expr.Ref ref, boolean guarded)
        {
            Expr body = ref.kind() == OperandKind.OPERATION_REF ? bindings.get(ref.name()) : null;
            if (body != null)
            {
                reached.add(ref.name());
                // a cycle is a stage-A load error; the guard keeps a hand-built one finite
                if (expanding.add(ref.name()))
                {
                    visit(body, guarded);
                    expanding.remove(ref.name());
                }
                return;
            }
            if (MetadataExprScan.readsDefineItself(ref))
            {
                read(guarded);
            }
        }
    }
}
