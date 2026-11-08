package net.cumba.corej.core.exec;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ProviderNeed;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * EG-FSC-02 ({@code PLAN-corej-engine-pack-l-gaps} P2 (2), EP-D4 (2)) — the registry function
 * {@code referenced_library_variables(name, core=[…])}: per row, the <b>bound IG's</b> variable
 * list of the dataset the row's {@code name} value names, filtered by core — the Library twin of
 * {@link ReferencedDatasetVariables} (W7 D-W7-6), which reads the study's own datasets. Built for
 * the SUPP-- sub-case of {@code CDISC-SEND} SEND11 and {@code CDISC-CG0015}: a {@code QNAM} equal
 * to a Permissible variable of the {@code RDOMAIN} parent, written
 * {@code QNAM in referenced_library_variables(RDOMAIN, core=["Perm"])}.
 *
 * <p>
 * The shape is W7's: the answer per row is a list (an untyped {@link ComputedVector} whose cell is
 * the {@code List}), computed once per <b>distinct</b> value — one library question per parent
 * domain, never per row, and every row naming that parent shares the one immutable list (no per-row
 * allocation, no boxed per-row structure; the P0.4 survey). A missing or blank value, or a domain
 * the bound IG does not hold, answers the <b>empty list</b> (W4: a list-valued function has no
 * missing), so {@code QNAM in $vars} does not fire on it. No library at all SKIPs the rule
 * (provider need LIBRARY), as does a structure-keyed (ADaM) provider, which keys its variables by
 * data structure, not by domain.
 * </p>
 *
 * <p>
 * {@code core=} is the closed core vocabulary as on {@code get_column_order_from_library} (a list
 * literal, checked at load against the package standard's own cores); absent, every variable of the
 * parent in the IG's order. The value is case-folded to the domain code, as a dataset's own domain
 * is.
 * </p>
 */
public final class ReferencedLibraryVariables
{

    /** The function name as authored. */
    public static final String NAME = "referenced_library_variables";

    /** The core filter, the vocabulary of {@code LibraryLists.CORES}. */
    public static final String CORE_PARAMETER = LibraryLists.CORE_PARAMETER;

    /** The empty answer — one instance, so a run of such rows folds to one set. */
    private static final List<Object> EMPTY = List.of();

    private ReferencedLibraryVariables()
    {
    }


    /**
     * The {@code EvalFunction} body: {@code args} holds the bound {@code name} vector and the
     * optional {@code core} list.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the bound argument vectors
     * @return the per-row variable-name list
     */
    public static Vector evaluate(EvalRun run, List<Vector> args)
    {
        MetadataProvider provider = ListFunctionSupport.library(run, NAME);
        if (provider.supportsStructureKeyedVariables())
        {
            throw net.cumba.corej.core.expr.eval.UnusableProviderAnswerException.refusal(NAME,
                    ProviderNeed.Kind.LIBRARY,
                    "the variables of a named domain are not served on a structure-keyed (ADaM)"
                            + " run");
        }
        Vector domain = args.get(0);
        Vector coreArg = args.size() > 1 ? args.get(1) : null;
        Set<String> cores = coreArg == null ? Set.of()
                : Set.copyOf(ListFunctionSupport.staticStrings(coreArg, run.rowCount()));
        int rowCount = run.rowCount();
        Map<String, List<Object>> byDomain = new HashMap<>();
        for (int row = 0; row < rowCount; row++)
        {
            String code = domainCode(domain.value(row).cell());
            if (code != null)
            {
                byDomain.computeIfAbsent(code, d -> variablesOf(provider, d, cores));
            }
        }
        Map<String, List<Object>> answers = Map.copyOf(byDomain);
        return new ComputedVector(rowCount, DataValueType.STRING, row ->
        {
            String code = domainCode(domain.value(row).cell());
            return code == null ? EMPTY : answers.getOrDefault(code, EMPTY);
        });
    }


    /** The domain code a cell names, upper-cased, or {@code null} for a missing or blank cell. */
    private static @Nullable String domainCode(IDataValue cell)
    {
        if (cell.isMissingOrInvalid())
        {
            return null;
        }
        String text = cell.getValueAsString();
        if (text == null || text.isBlank())
        {
            return null;
        }
        return text.strip().toUpperCase(Locale.ROOT);
    }


    /**
     * The bound IG's variables of {@code aDomain} of those cores, in the IG's order; every variable
     * without a core filter; the empty list when the IG does not hold the domain or a provider
     * refuses its field list (a CDASH IG's scenario-only domain).
     */
    private static List<Object> variablesOf(MetadataProvider aProvider, String aDomain,
            Set<String> aCores)
    {
        if (aProvider.libraryReadRefusal(LibraryRead.DOMAIN_FIELDS, aDomain) != null)
        {
            return EMPTY;
        }
        List<String> names = aCores.isEmpty() ? aProvider.getColumnOrder(aDomain)
                : aProvider.getColumnOrderOfCores(aDomain, aCores);
        if (names == null || names.isEmpty())
        {
            return EMPTY;
        }
        List<Object> out = List.copyOf(names);
        ListValueGuard.requireNoNullElement(out, () -> NAME + "(" + aDomain + ")");
        return out;
    }
}
