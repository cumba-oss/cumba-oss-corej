package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import net.cumba.cdisc.metadata.store.CodetableRole;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ProviderNeed;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * {@code codetable_terms(codetable=<id>, key=<col> | [<col>, …], role="result" | "unit")} — per
 * record, the terms a CDISC codetable pairs with the record's key tuple
 * ({@code PLAN-corej-engine-sdtm-increment-gaps} G-350, ENG-D16–D19, D23). Built for the test-code
 * → result-codelist rows (TU, RS, SC, RP, DD):
 * {@code $t = codetable_terms(codetable="ONCOLOGY", key=TUTESTCD)};
 * {@code count($t) > 0 and not empty(TUORRES) and TUORRES not in $t}.
 *
 * <ul>
 * <li>The provider is asked <b>once</b> per (rule, dataset)
 * ({@link MetadataProvider#getCodetableTerms}), for the sheet of the run's domain code (a split
 * {@code TUAB} with {@code DOMAIN = TU} reads the TU sheet; the dataset's name only when the
 * context carries no code); each row looks its tuple up in the immutable answer.</li>
 * <li>A row with a missing key value answers the empty list; a key column absent from the dataset
 * is a constant MissingValue (never-null doctrine), so every row answers empty.</li>
 * <li>{@link CodetableAnswer.Unservable} — and no provider at all (arm 0) — SKIPs the rule with the
 * arm's reason, decided before any row is read, so an empty dataset SKIPs too. The SKIP's cause
 * (review REV-A H1) is {@code STORE_UNSERVABLE} only when no codetable provider is wired (arm 0,
 * {@link CodetableAnswer.Unservable#providerNotWired()}); arms 1–6 and a dataset naming no domain
 * are {@code INPUT_UNRESOLVED}, so a {@code #library-ref} scenario that forgot its
 * {@code #codetable} line fails instead of aborting.</li>
 * </ul>
 *
 * <p>
 * Compiled by its own arm ({@code ExprCompiler}), which reads the key column NAMES statically; the
 * registry entry is compiler-dispatched ({@code CompilerDispatchedCalls}), per row (never an
 * aggregate, never a list function of {@code ListFunctionSupport}).
 * </p>
 */
public final class CodetableTerms
{

    /** The function name as authored. */
    public static final String NAME = "codetable_terms";

    /** The codetable id parameter. */
    public static final String CODETABLE_PARAMETER = "codetable";

    /** The key column(s) parameter. */
    public static final String KEY_PARAMETER = "key";

    /** The role parameter. */
    public static final String ROLE_PARAMETER = "role";

    /** The {@code role=} default. */
    public static final String ROLE_RESULT = "result";

    /** The {@code role=} spelling of the unit codelists (ENG-D18). */
    public static final String ROLE_UNIT = "unit";

    /** The closed {@code role=} vocabulary (ENG-D18). */
    public static final Set<String> ROLES = Set.of(ROLE_RESULT, ROLE_UNIT);

    /** The answer of a row with no key tuple: the shared empty list. */
    private static final List<String> NO_TERMS = List.of();

    private CodetableTerms()
    {
    }


    /**
     * The role a {@code role=} spelling names.
     *
     * @param aSpelling
     *            {@code result} or {@code unit}
     * @return the store role
     */
    public static CodetableRole roleOf(String aSpelling)
    {
        return ROLE_UNIT.equals(aSpelling) ? CodetableRole.UNIT : CodetableRole.RESULT;
    }


    /**
     * {@code PLAN-feature-corej-own-domain-in-cross-dataset-filters} OD-Q3 (a): the codetable id
     * {@code codetable=ds_domain()} names — the evaluated dataset's domain as {@code ds_domain()}
     * answers it ({@link DatasetIdentity#scopeBase}: a split {@code SCAB} with {@code DOMAIN = SC}
     * is {@code SC}), upper-cased as the scope matches it.
     *
     * <p>
     * The loader admits the spelling only under a finite {@code Scope.Domains.Include} of
     * {@code CodetableIds.KNOWN} ids, but that does not make every id the run reads one of them
     * (review RV-OD1 L1): the scope admits a dataset by its MEMBER NAME, or a split by its base,
     * while the id is the domain the dataset declares — an {@code SC}-named dataset whose
     * {@code DOMAIN} says {@code AE} names no codetable, one whose {@code DOMAIN} says {@code RP}
     * would read the RP codetable under an {@code [SC]} scope. So the id must be in the rule's
     * Include ({@link EvaluationContext#getScopeDomainsInclude}, set by the runner) as well as in
     * the closed list; otherwise the rule SKIPs with the reason
     * ({@link ProviderSkipCause#INPUT_UNRESOLVED}), never a provider call for a codetable the scope
     * did not name. A context without the Include (an embedder's, no rule) is held to the closed
     * list only.
     * </p>
     *
     * @param run
     *            the evaluation run
     * @return the codetable id, a member of {@code CodetableIds.KNOWN} and of the rule's Include
     */
    public static String ownDomainId(EvalRun run)
    {
        String domain = DatasetIdentity
                .scopeBase(run.ctx().getTable(), run.ctx().getDatasetResolver())
                .toUpperCase(Locale.ROOT);
        if (!net.cumba.cdisc.metadata.store.seed.codetable.CodetableIds.KNOWN.contains(domain))
        {
            throw new UnusableProviderAnswerException(NAME, ProviderNeed.Kind.LIBRARY,
                    "codetable=ds_domain(): the evaluated dataset's domain \"" + domain
                            + "\" names no codetable",
                    ProviderSkipCause.INPUT_UNRESOLVED);
        }
        Set<String> include = run.ctx().getScopeDomainsInclude();
        if (include != null && !include.contains(domain))
        {
            throw new UnusableProviderAnswerException(NAME, ProviderNeed.Kind.LIBRARY,
                    "codetable=ds_domain(): the dataset "
                            + run.ctx().getTable().getMetaData().getName()
                            + " declares the domain \"" + domain
                            + "\", which the rule's Scope.Domains.Include "
                            + new java.util.TreeSet<>(include)
                            + " does not name - the scope admitted the dataset by its name",
                    ProviderSkipCause.INPUT_UNRESOLVED);
        }
        return domain;
    }


    /**
     * The rule's {@code Scope.Domains.Include}, upper-cased, for {@link #ownDomainId}; {@code null}
     * when the rule names none.
     *
     * @param aRule
     *            the rule
     * @return the set, or {@code null}
     */
    public static @Nullable Set<String> scopeDomainsInclude(net.cumba.corej.core.model.Rule aRule)
    {
        net.cumba.corej.core.model.Scope scope = aRule.getScope();
        if (scope == null || scope.getDomains() == null || scope.getDomains().getInclude() == null)
        {
            return null;
        }
        Set<String> out = new java.util.HashSet<>();
        for (String entry : scope.getDomains().getInclude())
        {
            if (entry != null)
            {
                out.add(entry.toUpperCase(Locale.ROOT));
            }
        }
        return Set.copyOf(out);
    }


    /**
     * Evaluates the call over the run.
     *
     * @param run
     *            the evaluation run
     * @param aCodetable
     *            the codetable id (a member of {@code CodetableIds.KNOWN}, checked at load)
     * @param aKeys
     *            the key column names, domain-resolved, in the rule's order
     * @param aRole
     *            the requested role
     * @return one list of terms per row, possibly empty, never a MissingValue
     */
    public static Vector evaluate(EvalRun run, String aCodetable, List<String> aKeys,
            CodetableRole aRole)
    {
        MetadataProvider provider = ListFunctionSupport.library(run, NAME);
        // PLAN-bugfix-split-member-row-identity T2: the sheet is keyed by the run's domain code
        // (a split TUAB is TU, SDTMIG 3.4 §4.1.7), the dataset's name only when a synthetic
        // context names no code
        String code = run.ctx().getDomainPrefix();
        String domain = Objects
                .requireNonNullElse(
                        code != null && !code.isEmpty() ? code : run.ctx().getDomainName(), "")
                .toUpperCase(Locale.ROOT);
        if (domain.isEmpty())
        {
            throw new UnusableProviderAnswerException(NAME, ProviderNeed.Kind.LIBRARY,
                    "the dataset under evaluation names no domain",
                    ProviderSkipCause.INPUT_UNRESOLVED);
        }
        CodetableAnswer answer = provider.getCodetableTerms(aCodetable, domain, aKeys, aRole);
        CodetableAnswer.Pairings pairings = switch (answer)
        {
        case CodetableAnswer.Pairings p -> p;
        // review REV-A H1: only a provider that serves no codetables is the store's; arms 1–6
        // follow from the part and the CT the run was given (a scenario's own lines)
        case CodetableAnswer.Unservable u -> throw new UnusableProviderAnswerException(NAME,
                ProviderNeed.Kind.LIBRARY, u.reason(),
                u.providerNotWired() ? ProviderSkipCause.STORE_UNSERVABLE
                        : ProviderSkipCause.INPUT_UNRESOLVED);
        };
        IDataTable table = run.ctx().getTable();
        DataTableMeta meta = table.getMetaData();
        List<IDataTableColumn> columns = new ArrayList<>(aKeys.size());
        for (String key : aKeys)
        {
            int idx = meta.getColumnIndex(key);
            if (idx < 0)
            {
                // an absent key column is a constant MissingValue: no tuple, every row empty
                return new ComputedVector(run.rowCount(), DataValueType.STRING, _ -> NO_TERMS);
            }
            columns.add(table.getColumn(idx));
        }
        return new ComputedVector(run.rowCount(), DataValueType.STRING,
                row -> termsAt(pairings, columns, row));
    }


    /** The row's terms: the answer's own immutable list, never a per-row copy. */
    private static List<String> termsAt(CodetableAnswer.Pairings aPairings,
            List<IDataTableColumn> aColumns, int aRow)
    {
        List<String> tuple = new ArrayList<>(aColumns.size());
        for (IDataTableColumn column : aColumns)
        {
            IDataValue cell = column.getDataValue(aRow);
            if (cell.isMissingOrInvalid())
            {
                return NO_TERMS;
            }
            String text = Objects.requireNonNullElse(cell.getValueAsString(), "");
            if (text.isEmpty())
            {
                return NO_TERMS;
            }
            tuple.add(text);
        }
        return aPairings.termsOf(tuple);
    }
}
