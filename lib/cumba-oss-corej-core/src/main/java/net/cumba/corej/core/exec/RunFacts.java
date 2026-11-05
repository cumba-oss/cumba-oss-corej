package net.cumba.corej.core.exec;

import net.cumba.corej.core.expr.eval.CollectedDateTokens;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider;
import org.jspecify.annotations.Nullable;

/**
 * The run's facts a <b>fresh</b> {@link EvaluationContext} reads beside its own table — the one
 * list every fresh builder copies, so a provider added to the context cannot be dropped by one of
 * them. A fresh context is built with {@code EvaluationContext.builder()} rather than
 * {@code toBuilder()} because it deliberately leaves the evaluated execution's own state behind
 * (its variables, merged view, caches, Check override): a {@code Match_Datasets} Filter
 * ({@link MatchFilter#mask}), a {@code filter=} or computed target of an aggregate
 * ({@code GroupedAggregate.targetContext} / {@code tableContext}) and the nested group-key prepass
 * ({@code GroupKeyPrepass}). What it must not leave behind is what the <em>run</em> knows.
 *
 * <p>
 * Before this carrier each builder listed the providers itself, and each forgot one in turn: the
 * CDISC Library (E9c plant B), the define ({@code PLAN-corej-engine-cdash-scenarios} pack review
 * L4) and the external dictionaries (the same plan's ride-along: a
 * {@code valid_external_dictionary_*} call in a {@code filter=} reached its no-provider tripwire
 * and the rule reported ERROR; {@code dictionary_available(...)} there answered {@code false}, a
 * silent no-fire). {@code RunFactsRosterTest} classifies every field of {@link EvaluationContext}
 * as a run fact or not and proves {@link #from} copies each run fact, so the next field cannot be
 * forgotten silently.
 * </p>
 *
 * @param library
 *            the run's CDISC Library provider, or {@code null}
 * @param define
 *            the run's Define-XML provider, or {@code null}
 * @param vlm
 *            the run's value-level metadata resolver, or {@code null}
 * @param definePresence
 *            whether the run was given a define
 * @param dictionary
 *            the run's external-dictionary provider, or {@code null}
 * @param collectedDateTokens
 *            the run's unknown-part tokens of collected dates (DS-D13)
 * @param sharedIndexCache
 *            the run's shared index cache, or {@code null} (pack review M3: a fresh context's
 *            library read places its table once per run)
 */
record RunFacts(@Nullable MetadataProvider library, @Nullable MetadataProvider define,
        @Nullable VlmResolver vlm, DefinePresence definePresence,
        @Nullable RuntimeDictionaryProvider dictionary, CollectedDateTokens collectedDateTokens,
        JoinCache.@Nullable SharedIndexCache sharedIndexCache)
{

    /**
     * The facts of a run that names only a library (and the default tokens): no define, no
     * dictionary, no shared cache.
     *
     * @param library
     *            the run's CDISC Library provider, or {@code null}
     * @return the facts
     */
    static RunFacts ofLibrary(@Nullable MetadataProvider library)
    {
        return new RunFacts(library, null, null, DefinePresence.ABSENT, null,
                CollectedDateTokens.DEFAULT, null);
    }


    /**
     * The run facts {@code ctx} carries.
     *
     * @param ctx
     *            the execution's context
     * @return its run facts
     */
    static RunFacts of(EvaluationContext ctx)
    {
        return new RunFacts(ctx.getLibraryProvider(), ctx.getDefineProvider(), ctx.getVlmResolver(),
                ctx.getDefinePresence(), ctx.getDictionaryProvider(), ctx.getCollectedDateTokens(),
                ctx.getSharedIndexCache());
    }


    /**
     * A fresh builder carrying the run facts of {@code ctx} and nothing of its execution.
     *
     * @param ctx
     *            the execution's context
     * @return the builder; the caller sets the table and its own per-site fields
     */
    static EvaluationContext.EvaluationContextBuilder from(EvaluationContext ctx)
    {
        return of(ctx).builder();
    }


    /**
     * A fresh builder carrying these facts.
     *
     * @return the builder; the caller sets the table and its own per-site fields
     */
    EvaluationContext.EvaluationContextBuilder builder()
    {
        return EvaluationContext.builder().libraryProvider(library).defineProvider(define)
                .vlmResolver(vlm).definePresence(definePresence).dictionaryProvider(dictionary)
                .collectedDateTokens(collectedDateTokens).sharedIndexCache(sharedIndexCache);
    }
}
