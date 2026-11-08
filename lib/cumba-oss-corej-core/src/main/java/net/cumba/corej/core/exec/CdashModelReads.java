package net.cumba.corej.core.exec;

import java.util.List;
import java.util.Set;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ProviderNeed;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.datatable.IDataTable;

/**
 * G-513 ({@code PLAN-corej-engine-pack-l-gaps} P3, EP-D1 / EP-D2) — the CDASH Model reads of a
 * CDASHIG run, named for the CDASH Model and kept apart from the SDTM model walks (which keep their
 * by-design SKIP on a CDASH run):
 * <ul>
 * <li>{@code cdash_model_roots(class=…)} — the root variables of one Model class, the two-dash
 * placeholder removed ({@code --ORRES} → {@code ORRES}): {@code COREJ-CDASH-2202} / {@code 4511}
 * (the Findings roots), {@code 4027} and {@code 1824} (a field built on a Model root);</li>
 * <li>{@code cdash_model_timing_fields()} — the Model's Timing class with the dataset's domain code
 * in place of the dashes ({@code --STDAT} → {@code AESTDAT}, {@code VISDAT} kept):
 * {@code COREJ-CDASH-4035} / {@code 4036} (a general-observation-class dataset carries a timing
 * field).</li>
 * </ul>
 *
 * <p>
 * Both are dataset-level aggregates answered from the Model the bound IG's {@code modelHref} names
 * ({@link CdashModel}). Every run that binds no such Model — not a CDASHIG run, or a store without
 * that Model — SKIPs them visibly, as does an empty answer (a class with no root): a {@code not in}
 * over an empty list would fire on every field.
 * </p>
 */
public final class CdashModelReads
{

    /** {@code cdash_model_roots(class=)}. */
    public static final String ROOTS = "cdash_model_roots";

    /** {@code cdash_model_timing_fields()}. */
    public static final String TIMING_FIELDS = "cdash_model_timing_fields";

    /** The {@code class} parameter of {@link #ROOTS}. */
    public static final String CLASS_PARAMETER = "class";

    /** The Timing class of the CDASH Model. */
    static final String TIMING_CLASS = "Timing";

    /**
     * The {@code class} vocabulary: the classes of the CDASH Model 1.0–1.3 products as the store
     * holds them.
     */
    public static final Set<String> CLASSES = Set.of("Interventions", "Events", "Findings",
            "Findings About", "Identifiers", "Timing", "Special-Purpose",
            "Associated Persons - Identifiers");

    private CdashModelReads()
    {
    }


    /**
     * {@code cdash_model_roots(class=)}.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the bound {@code class} (a literal of {@link #CLASSES})
     * @return the broadcast list, never empty
     */
    public static Vector roots(EvalRun run, List<Vector> args)
    {
        CdashModel model = model(run, ROOTS);
        // a literal of CLASSES (the load-time vocabulary): read through the carrier
        net.cumba.corej.core.expr.eval.TypedValue carried = Minus.operandValue(args.get(0),
                run.rowCount());
        net.cumba.datatable.values.IDataValue cell = carried == null ? null : carried.cell();
        String klass = cell == null || cell.isMissingOrInvalid() ? null : cell.getValueAsString();
        List<String> roots = klass == null ? List.of() : model.roots(klass);
        if (roots.isEmpty())
        {
            throw net.cumba.corej.core.expr.eval.UnusableProviderAnswerException.refusal(ROOTS,
                    ProviderNeed.Kind.LIBRARY,
                    "the class " + klass + " of " + model.name() + " has no root variable");
        }
        return ListFunctionSupport.broadcast(ROOTS, roots);
    }


    /**
     * {@code cdash_model_timing_fields()}.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            no arguments
     * @return the broadcast list, never empty
     */
    public static Vector timingFields(EvalRun run, List<Vector> args)
    {
        CdashModel model = model(run, TIMING_FIELDS);
        IDataTable table = run.ctx().getTable();
        String domain = CdiscDomainResolver.cdiscDomainOf(table);
        if (domain == null || domain.isBlank())
        {
            throw net.cumba.corej.core.expr.eval.UnusableProviderAnswerException.refusal(
                    TIMING_FIELDS, ProviderNeed.Kind.LIBRARY,
                    "the domain of " + table.getMetaData().getName() + " is not known");
        }
        List<String> fields = model.fieldsFor(TIMING_CLASS, domain);
        if (fields.isEmpty())
        {
            throw net.cumba.corej.core.expr.eval.UnusableProviderAnswerException.refusal(
                    TIMING_FIELDS, ProviderNeed.Kind.LIBRARY,
                    model.name() + " has no timing field");
        }
        return ListFunctionSupport.broadcast(TIMING_FIELDS, fields);
    }


    /** The bound Model, or the visible SKIP naming why none is bound. */
    private static CdashModel model(EvalRun run, String function)
    {
        MetadataProvider provider = ListFunctionSupport.library(run, function);
        CdashModel model = java.util.Objects.requireNonNullElse(provider.cdashModel(),
                CdashModel.NONE);
        if (!model.isBound())
        {
            throw net.cumba.corej.core.expr.eval.UnusableProviderAnswerException.refusal(function,
                    ProviderNeed.Kind.LIBRARY, String.valueOf(model.unavailableReason()));
        }
        return model;
    }
}
