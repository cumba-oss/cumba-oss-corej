package net.cumba.corej.core.exec;

import java.util.List;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.ArgumentBinder;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionRegistry;
import net.cumba.corej.core.expr.eval.UndeclaredRunOptionException;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.model.CheckCondition;
import net.cumba.corej.core.model.CheckConditionAll;
import net.cumba.corej.core.model.CheckConditionAny;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.CheckConditionNot;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.Rule;
import org.jspecify.annotations.Nullable;

/**
 * ⭐ The <b>run-level needs</b> of a rule ({@code PLAN-corej-engine-pack-l-gaps} T2 E-L1): the reads
 * whose SKIP depends on the run alone — never on a row — decided before any row is read, so the
 * verdict does not depend on the data.
 *
 * <p>
 * Without this a read placed behind an {@code and} part that leaves no row was never evaluated (the
 * candidate-mask short-circuit, {@code ExprCompiler.compileAnd}), and the rule read "EXECUTED, 0
 * findings" on such data while the same rule SKIPped on data that reached the read. The eager
 * binding arm ({@code RuleRunner.eagerCompiledBindingSkip}) only forces bindings with a provider
 * need, and the loader's injected {@code available(<call>)} gate skips a per-record Library call
 * (G-415), so two reads fell through:
 * </p>
 * <ul>
 * <li>{@code collected_date_convention(part)} — needs no provider, only the run's declared
 * convention; an undeclared part SKIPs ({@link UndeclaredRunOptionException}), wherever the read
 * stands (a binding or inline);</li>
 * <li>{@code pk_normalization(<code>)} — a per-record Library call; its run-level arm (the bound CT
 * holds no {@code PKPARMCD} / {@code PKPARM}) SKIPs ({@link UnusableProviderAnswerException}). Its
 * per-code arms (a term in no class, or two) stay per record: they name a code the data holds, so
 * they are decided when that code is read. A run whose Library cannot be asked is left to the
 * existing gates ({@code library_available()}, the binding arm), which word that SKIP.</li>
 * </ul>
 * <p>
 * {@code pk_unit_terms} needs nothing here: it is a dataset-level Library list, decided before any
 * row by the eager binding arm (a binding) or the loader's {@code available(<call>)} Precondition
 * gate (inline). Pure: nothing is memoised, nothing is read from the table.
 * </p>
 */
final class RunLevelReads
{

    private RunLevelReads()
    {
    }


    /**
     * Decides every run-level read of {@code rule} — its bindings, its Check tree and its
     * Precondition — against {@code ctx}'s run, before any row is read.
     *
     * @param rule
     *            the rule
     * @param ctx
     *            the rule's evaluation context (the run's providers and collected-date convention)
     * @throws UndeclaredRunOptionException
     *             when a {@code collected_date_convention} part is undeclared
     * @throws UnusableProviderAnswerException
     *             when a {@code pk_normalization} call's bound CT holds no PK parameter terminology
     */
    static void decide(Rule rule, EvaluationContext ctx)
    {
        for (CompiledBinding compiled : rule.bindingOrder())
        {
            walk(compiled.expression(), ctx);
        }
        walk(rule.getCheck(), ctx);
        walk(rule.getPrecondition(), ctx);
    }


    private static void walk(@Nullable CheckCondition condition, EvaluationContext ctx)
    {
        if (condition == null)
        {
            return;
        }
        switch (condition)
        {
        case CheckConditionExpression expression -> walk(expression.expr(), ctx);
        case CheckConditionAll all -> walkAll(all.getConditions(), ctx);
        case CheckConditionAny any -> walkAll(any.getConditions(), ctx);
        case CheckConditionNot not -> walk(not.getCondition(), ctx);
        }
    }


    private static void walkAll(@Nullable List<CheckCondition> conditions, EvaluationContext ctx)
    {
        if (conditions != null)
        {
            conditions.forEach(c -> walk(c, ctx));
        }
    }


    private static void walk(@Nullable Expr expr, EvaluationContext ctx)
    {
        switch (expr)
        {
        case null ->
        {
            // an absent expression holds no read
        }
        case Expr.And a -> a.parts().forEach(p -> walk(p, ctx));
        case Expr.Or o -> o.parts().forEach(p -> walk(p, ctx));
        case Expr.Not n -> walk(n.inner(), ctx);
        case Expr.Binary b ->
        {
            walk(b.left(), ctx);
            walk(b.right(), ctx);
        }
        case Expr.Call c ->
        {
            decideCall(c, ctx);
            c.args().forEach(a -> walk(a, ctx));
            c.kwargs().values().forEach(a -> walk(a, ctx));
        }
        case Expr.Lit lit ->
        {
            if (lit.kind() == Expr.LitKind.LIST)
            {
                @SuppressWarnings("unchecked")
                List<Expr> items = (List<Expr>) lit.value();
                items.forEach(item -> walk(item, ctx));
            }
        }
        case Expr.Ref _ ->
        {
            // a $-reference is its binding's, walked on its own declaration
        }
        }
    }


    private static void decideCall(Expr.Call call, EvaluationContext ctx)
    {
        if (CollectedDateConvention.NAME.equals(call.name()))
        {
            String part = staticPart(call);
            if (part != null)
            {
                CollectedDateConvention.requireDeclared(ctx.getCollectedDateTokens(), part);
            }
        }
        else if (PkNormalization.NAME.equals(call.name()))
        {
            MetadataProvider provider = ctx.getLibraryProvider();
            if (provider != null && LibraryAnswerability.libraryAnswerable(provider))
            {
                PkNormalization.requireParameterTerminology(provider);
            }
        }
    }


    /**
     * The {@code part} literal of a {@code collected_date_convention} call, or {@code null} when
     * the call does not bind (the compiler's own load error) — the loader holds it to a literal of
     * {@link CollectedDateConvention#PARTS}.
     */
    private static @Nullable String staticPart(Expr.Call call)
    {
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(call.name());
        if (descriptor == null)
        {
            return null;
        }
        List<@Nullable Expr> bound;
        try
        {
            bound = ArgumentBinder.bind(descriptor, call);
        }
        catch (ExpressionException _)
        {
            return null;
        }
        return !bound.isEmpty() && bound.get(0) instanceof Expr.Lit lit
                && lit.kind() == Expr.LitKind.STRING ? (String) lit.value() : null;
    }
}
