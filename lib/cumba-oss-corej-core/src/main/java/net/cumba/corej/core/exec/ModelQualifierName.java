package net.cumba.corej.core.exec;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ProviderNeed;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;

/**
 * {@code model_qualifier_name(<label>)} — the reverse of {@link ModelQualifierLabel}: the name
 * (without {@code --}) of the SDTM model's Events or Interventions qualifier whose label the value
 * is, for the run's bound IG, read per row ({@code PLAN-engine-model-qualifier-fragment} G-414).
 * Built for the converse arm of {@code FA:R-FA-013} — SDTMIG 6.4.3: "the name of the variable
 * should be used as the value of FATESTCD" — an FA record whose {@code FATEST} is a qualifier's
 * label carries that qualifier's name as {@code FATESTCD},
 * {@code not empty(model_qualifier_name(FATEST)) and FATESTCD != model_qualifier_name(FATEST)}.
 *
 * <p>
 * The arms (never {@code null}, memory {@code never-null-value-doctrine}):
 * </p>
 * <ul>
 * <li>a missing argument answers that missing, its own cell (D36);</li>
 * <li>a label that exactly one qualifier the FA domain may borrow carries answers that qualifier's
 * name — so a two-class name ({@code DECOD}, {@code LOC}, {@code MODIFY}) answers for <b>each</b>
 * of its class labels, although {@code model_qualifier_label} of that name is a MissingValue
 * (FQ-D3): {@code model_qualifier_label(model_qualifier_name(L)) == L} holds for every label but
 * those;</li>
 * <li>{@code ""}, a value that is no such label (compared exactly, FQ-D4), the label of a Topic
 * variable ({@code Reported Term}, {@code Name of Treatment}: no qualifier, FQ-D16), or a label
 * that two or more qualifiers carry answers the computed missing {@code MIS}: no finding;</li>
 * <li>no provider, a Library that could not be consulted, a standard the store does not serve, or
 * no model product bound ({@link QualifierName.Unservable}) SKIPs the rule
 * ({@link ListFunctionSupport#unusable}) — decided before any row is read, so an empty FA dataset
 * SKIPs too; a CDASH run SKIPs with its own reason, the per-call refusal {@link LibraryRead#MODEL}
 * (FQ-D6).</li>
 * </ul>
 *
 * <p>
 * Pure and thread-safe: every answer is computed before the vector is returned, one provider call
 * per distinct label, and the producer reads an immutable map.
 * </p>
 */
public final class ModelQualifierName
{

    /** The function name as authored. */
    public static final String NAME = "model_qualifier_name";

    /** The one parameter: the label whose qualifier is asked for. */
    public static final String LABEL_PARAMETER = "label";

    private ModelQualifierName()
    {
    }


    /**
     * The {@code EvalFunction} body.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the bound label vector
     * @return one STRING value per row: the name, or a MissingValue
     */
    public static Vector evaluate(EvalRun run, List<Vector> args)
    {
        // FQ-D6: a CDASH provider binds no SDTM model — a SKIP with its reason (C-8b)
        MetadataProvider provider = ListFunctionSupport.library(run, NAME, LibraryRead.MODEL,
                CdiscDomainResolver.cdiscDomainOf(run.ctx().getTable()));
        // whether the model is served at all is decided before any row is read, so an FA dataset
        // without a single test is SKIPPED as loudly as a populated one (G-400 review (ii) L1)
        if (provider.getModelQualifierName("") instanceof QualifierName.Unservable)
        {
            throw unservable();
        }
        Vector label = args.get(0);
        int rowCount = run.rowCount();
        Map<String, String> names = new HashMap<>();
        for (int r = 0; r < rowCount; r++)
        {
            IDataValue cell = label.value(r).cell();
            if (cell.isMissingOrInvalid())
            {
                continue;
            }
            String text = Objects.requireNonNullElse(cell.getValueAsString(), "");
            if (text.isEmpty() || names.containsKey(text))
            {
                continue;
            }
            QualifierName answer = provider.getModelQualifierName(text);
            switch (answer)
            {
            case QualifierName.Name name -> names.put(text, name.name());
            case QualifierName.NotAQualifierLabel _ -> names.put(text, "");
            case QualifierName.Unservable _ -> throw unservable();
            }
        }
        Map<String, String> answers = Map.copyOf(names);
        return new ComputedVector(rowCount, DataValueType.STRING, row ->
        {
            IDataValue cell = label.value(row).cell();
            if (cell.isMissingOrInvalid())
            {
                return cell;
            }
            String name = answers
                    .getOrDefault(Objects.requireNonNullElse(cell.getValueAsString(), ""), "");
            return name.isEmpty() ? ScalarSemantics.computedMissing() : name;
        });
    }


    private static UnusableProviderAnswerException unservable()
    {
        return ListFunctionSupport.unusable(NAME, ProviderNeed.Kind.LIBRARY,
                "no SDTM model qualifier name can be served for the bound standard");
    }
}
