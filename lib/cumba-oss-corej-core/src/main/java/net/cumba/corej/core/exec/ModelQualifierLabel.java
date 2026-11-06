package net.cumba.corej.core.exec;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ProviderNeed;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;

/**
 * {@code model_qualifier_label(<name>)} — the label of the SDTM model's Events or Interventions
 * qualifier {@code --<name>} for the run's bound IG, read per row
 * ({@code PLAN-corej-engine-sdtm-increment-gaps} G-400, ENG-D7 / ENG-D8). Built for
 * {@code FA:R-FA-013}: an FA record whose {@code FATESTCD} borrows a qualifier carries that
 * qualifier's label as {@code FATEST},
 * {@code not empty(model_qualifier_label(FATESTCD)) and FATEST != model_qualifier_label(FATESTCD)}.
 * Its reverse is {@link ModelQualifierName} ({@code PLAN-engine-model-qualifier-fragment} G-414).
 *
 * <p>
 * The arms (never {@code null}, memory {@code never-null-value-doctrine}):
 * </p>
 * <ul>
 * <li>a missing argument answers that missing, its own cell (D36);</li>
 * <li>a name that is no qualifier the FA domain may borrow — or whose two class roots carry
 * different labels ({@code DECOD}, {@code LOC}, {@code MODIFY}), or a Topic variable ({@code TERM},
 * {@code TRT}: no qualifier, {@code PLAN-engine-model-qualifier-fragment} FQ-D16) — answers the
 * computed missing {@code MIS}: no finding, the claim cannot be decided against one label;</li>
 * <li>no provider, a Library that could not be consulted, a standard the store does not serve, or
 * no model product bound ({@link QualifierLabel.Unservable}) SKIPs the rule
 * ({@link ListFunctionSupport#unusable}), so an unservable answer never reads as "no finding" —
 * decided up front, before any row is read, so an empty FA dataset SKIPs too (review (ii) L1); a
 * CDASH run SKIPs with its own reason, the per-call refusal {@link LibraryRead#MODEL} (the CDASH IG
 * binds no SDTM model, FQ-D6).</li>
 * </ul>
 *
 * <p>
 * Pure and thread-safe: every answer is computed before the vector is returned, one per distinct
 * fragment, and the producer reads an immutable map.
 * </p>
 */
public final class ModelQualifierLabel
{

    /** The function name as authored. */
    public static final String NAME = "model_qualifier_label";

    /**
     * The one parameter: the qualifier's name, without its {@code --} prefix
     * ({@code PLAN-engine-model-qualifier-fragment} FQ-D15).
     */
    public static final String NAME_PARAMETER = "name";

    private ModelQualifierLabel()
    {
    }


    /**
     * The {@code EvalFunction} body.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the bound name vector
     * @return one STRING value per row: the label, or a MissingValue
     */
    public static Vector evaluate(EvalRun run, List<Vector> args)
    {
        // FQ-D6: a CDASH provider binds no SDTM model — a SKIP with its reason (C-8b)
        MetadataProvider provider = ListFunctionSupport.library(run, NAME, LibraryRead.MODEL,
                CdiscDomainResolver.cdiscDomainOf(run.ctx().getTable()));
        // review (ii) L1: whether the model is served at all is decided before any row is read,
        // so an FA dataset without a single test code SKIPs as loudly as a populated one
        if (provider.getModelQualifierLabel("") instanceof QualifierLabel.Unservable)
        {
            throw unservable();
        }
        Vector fragment = args.get(0);
        int rowCount = run.rowCount();
        Map<String, String> labels = new HashMap<>();
        for (int r = 0; r < rowCount; r++)
        {
            IDataValue cell = fragment.value(r).cell();
            if (cell.isMissingOrInvalid())
            {
                continue;
            }
            String text = Objects.requireNonNullElse(cell.getValueAsString(), "");
            if (text.isEmpty() || labels.containsKey(text))
            {
                continue;
            }
            QualifierLabel answer = provider.getModelQualifierLabel(text);
            switch (answer)
            {
            case QualifierLabel.Label label -> labels.put(text, label.text());
            case QualifierLabel.NotAQualifier _ -> labels.put(text, "");
            case QualifierLabel.Unservable _ -> throw unservable();
            }
        }
        Map<String, String> answers = Map.copyOf(labels);
        return new ComputedVector(rowCount, DataValueType.STRING, row ->
        {
            IDataValue cell = fragment.value(row).cell();
            if (cell.isMissingOrInvalid())
            {
                return cell;
            }
            String label = answers
                    .getOrDefault(Objects.requireNonNullElse(cell.getValueAsString(), ""), "");
            return label.isEmpty() ? ScalarSemantics.computedMissing() : label;
        });
    }


    private static net.cumba.corej.core.expr.eval.UnusableProviderAnswerException unservable()
    {
        return ListFunctionSupport.unusable(NAME, ProviderNeed.Kind.LIBRARY,
                "no SDTM model qualifier label can be served for the bound standard");
    }
}
