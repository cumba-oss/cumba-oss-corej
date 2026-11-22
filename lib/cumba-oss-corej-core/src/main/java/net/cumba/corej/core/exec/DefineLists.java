package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ProviderNeed;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.CdiscDomainResolver;

/**
 * The sponsor-Define-XML-backed dataset-level list functions — the three of runbook wave 4
 * ({@code PLAN-list-functions} §2.2) and {@code define_no_data_dataset_names()}
 * ({@code PLAN-engine-gap-define-has-no-data}): what the Define declares — dataset names, a
 * domain's variable names, a domain's key variables, the datasets marked as without data — read
 * through the run's define provider ({@code DefineXmlMetadataProvider} /
 * {@code OdmDefineXMLProvider}). {@code RuleRunner} SKIPs a rule binding one of these before any
 * row is read when no Define-XML is supplied (the descriptor's {@code DEFINE} capability);
 * {@link ListFunctionSupport#define} is the second layer.
 */
public final class DefineLists
{

    /** {@code define_variable_names()}. */
    public static final String DEFINE_VARIABLE_NAMES = "define_variable_names";

    /** {@code define_dataset_names()}. */
    public static final String DEFINE_DATASET_NAMES = "define_dataset_names";

    /** {@code define_key_variables()}. */
    public static final String DEFINE_KEY_VARIABLES = "define_key_variables";

    /** {@code define_no_data_dataset_names()}. */
    public static final String DEFINE_NO_DATA_DATASET_NAMES = "define_no_data_dataset_names";

    private DefineLists()
    {
    }


    /**
     * {@code define_variable_names()} — the variable names the Define declares for the current
     * domain (its {@code ItemGroupDef}'s {@code ItemRef}s resolved to {@code ItemDef} names).
     * Diffed against the data's variables (FDA-SD0054); an empty declaration is an empty list.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            no arguments
     * @return the broadcast list
     */
    public static Vector defineVariableNames(EvalRun run, List<Vector> args)
    {
        MetadataProvider define = ListFunctionSupport.define(run, DEFINE_VARIABLE_NAMES);
        return ListFunctionSupport.broadcast(DEFINE_VARIABLE_NAMES,
                define.getColumnOrder(declaredName(run, define)));
    }


    /**
     * {@code define_dataset_names()} — every dataset the Define declares for the study (the
     * {@code MetaDataVersion}'s {@code ItemGroupDef} names), upper-cased (FU-2, so the set compares
     * of SD0061 / SD1063 are case-invariant). Not domain-scoped.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            no arguments
     * @return the broadcast list
     */
    public static Vector defineDatasetNames(EvalRun run, List<Vector> args)
    {
        MetadataProvider define = ListFunctionSupport.define(run, DEFINE_DATASET_NAMES);
        return ListFunctionSupport.broadcast(DEFINE_DATASET_NAMES,
                upperCaseAll(define.getDatasetNames()));
    }


    /**
     * {@code define_no_data_dataset_names()} — the datasets the Define declares as planned but
     * without data: the names of the {@code ItemGroupDef}s carrying {@code def:HasNoData="Yes"}
     * (Define-XML 2.1 §5.3.11), upper-cased like {@code define_dataset_names()} so that
     * {@code minus(define_dataset_names(), subtract=define_no_data_dataset_names())} is the set of
     * datasets the Define says carry data. Not domain-scoped, version-independent. A bound Define
     * without such a definition answers the empty list (a real answer, register NNL); no Define
     * SKIPs the rule (the DEFINE need). ⚑ The mark is read from the parsed ODM only: on the
     * degraded path (the Define-XML could not be parsed, the datatable define conversion stands
     * alone) this answers the empty list, as {@code define_dataset_names()} does there (HND-D13).
     *
     * @param run
     *            the evaluation run
     * @param args
     *            no arguments
     * @return the broadcast list
     */
    public static Vector defineNoDataDatasetNames(EvalRun run, List<Vector> args)
    {
        MetadataProvider define = ListFunctionSupport.define(run, DEFINE_NO_DATA_DATASET_NAMES);
        return ListFunctionSupport.broadcast(DEFINE_NO_DATA_DATASET_NAMES,
                upperCaseAll(define.getNoDataDatasetNames()));
    }


    /**
     * {@code define_key_variables()} — the Define's key variables of the current domain, ordered by
     * {@code KeySequence}. A dataset the Define <b>declares</b> (by {@code Name} or {@code Domain},
     * {@link MetadataProvider#declaresDataset}) without a {@code KeySequence} answers the <b>empty
     * list</b>: an empty declaration is a fact, and a list value is a real value (register NNL).
     * The rule that reads the list declares its exception — {@code PMDA-SD1152} guards
     * {@code not empty($define_key_variables) and …} so its {@code is_unique_set} never groups on
     * the constant anchor alone (the M4 hazard, {@code PLAN-list-functions} review); {@code GMK §4}
     * point 2: the exception lives in the rule, not in the function. The rule SKIPs
     * ({@code ListFunctionSupport.unusable}, the DEFINE arm) only when no Define is bound or the
     * Define does not declare the dataset — there is nothing to answer, not an empty answer. Until
     * {@code PLAN-corej-engine-gaps-send} G-204 (2026-10-24) the empty key set SKIPped too, which
     * kept {@code define_key_variables()} from stating "declared, keyless" at all.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            no arguments
     * @return the broadcast list — empty for a declared dataset without key variables
     */
    public static Vector defineKeyVariables(EvalRun run, List<Vector> args)
    {
        MetadataProvider define = ListFunctionSupport.define(run, DEFINE_KEY_VARIABLES);
        String domain = declaredName(run, define);
        List<String> keys = define.getKeyVariables(domain);
        if (keys == null || keys.isEmpty())
        {
            if (define.declaresDataset(domain))
            {
                return ListFunctionSupport.broadcast(DEFINE_KEY_VARIABLES, List.of());
            }
            throw ListFunctionSupport.unusable(DEFINE_KEY_VARIABLES, ProviderNeed.Kind.DEFINE,
                    "the Define-XML declares no key variables for " + domain);
        }
        return ListFunctionSupport.broadcast(DEFINE_KEY_VARIABLES, keys);
    }


    /**
     * The name the Define is asked about for the dataset under evaluation (J-a fold R4 LOW): the
     * dataset's <b>own name</b> when the Define declares it ({@code QSMM}, a split dataset with its
     * own {@code ItemGroupDef}), else its CDISC domain ({@code QS}; an {@code LBCH} whose only
     * declaration is {@code Domain="LB"}, G-204 review M1). Asking by the domain alone handed every
     * split dataset the first {@code ItemGroupDef} of its domain — QSMM read QSCG's key variables.
     */
    private static String declaredName(EvalRun run, MetadataProvider define)
    {
        String domain = CdiscDomainResolver.cdiscDomainOf(run.ctx().getTable());
        String name = run.ctx().getTable().getMetaData().getName();
        if (name != null && !name.isBlank())
        {
            String own = name.trim().toUpperCase(Locale.ROOT);
            if (!own.equals(domain) && define.declaresDataset(own))
            {
                return own;
            }
        }
        return domain;
    }


    /**
     * Upper-cases every element ({@code Locale.ROOT}), preserving order. ⚠ A {@code null} element
     * is not a value and is not folded: it is handed on so that the {@link ListValueGuard} at the
     * broadcast — the birth site of the list — reports it naming the function (NNL §1), rather than
     * an anonymous {@code NullPointerException} here. The producers are null-free
     * ({@code OdmDefineXMLProvider.getDatasetNames} skips a nameless {@code ItemGroupDef}).
     */
    static List<String> upperCaseAll(Collection<String> names)
    {
        List<String> out = new ArrayList<>(names.size());
        for (String n : names)
        {
            out.add(n == null ? null : n.toUpperCase(Locale.ROOT));
        }
        return out;
    }

}
