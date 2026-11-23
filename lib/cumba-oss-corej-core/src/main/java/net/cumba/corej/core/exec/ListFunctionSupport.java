package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ProviderNeed;
import net.cumba.corej.core.expr.eval.TypedValue;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;

/**
 * ⭐ The shared shape of the dataset-level <b>list</b> functions (runbook wave 4,
 * {@code PLAN-list-functions} §2.2, D-W4-1): the mechanics every ported list callable needs and
 * none owns — the provider conditions, the broadcast, the static-argument reads. Each callable
 * keeps its <b>own</b> empty / unusable arm in its own class ({@link LibraryLists},
 * {@link DefineLists}, {@link InventoryLists}, {@link Minus}, {@link ParentModelColumnOrder}); this
 * class deliberately carries no per-callable semantics, so that it cannot flatten them (skeleton
 * hazard 1). Wave 7's {@code distinct} inherits the same mechanics.
 *
 * <p>
 * A list answer is born here, at {@link #broadcast}, through {@code ConstVector.of} — the
 * {@link ListValueGuard} site of register {@code NNL §1} — so no consumer ever meets a {@code null}
 * element. It is <b>one</b> {@code List} broadcast to every row (W0's list shape, option 2), which
 * is why every function using it is declared an aggregate
 * ({@code FunctionDescriptor.aggregating()}, D-W4-10).
 * </p>
 */
public final class ListFunctionSupport
{

    private static final System.Logger LOGGER = System
            .getLogger(ListFunctionSupport.class.getName());

    /** The dataset-level list functions ported by wave 4, by their authored names. */
    public static final Set<String> FUNCTION_NAMES = Set.of(LibraryLists.REQUIRED_VARIABLES,
            LibraryLists.EXPECTED_VARIABLES, LibraryLists.GET_COLUMN_ORDER_FROM_LIBRARY,
            LibraryLists.GET_MODEL_COLUMN_ORDER, LibraryLists.GET_PERMITTED_COLUMN_ORDER,
            LibraryLists.VARIABLE_NAMES, LibraryLists.STANDARD_DOMAINS,
            LibraryLists.GET_DATASET_FILTERED_VARIABLES, LibraryLists.NATURAL_KEY_VARIABLES,
            LibraryLists.GET_MODEL_FILTERED_VARIABLES, LibraryLists.VALID_CODELIST_DATES,
            LibraryLists.CODELIST_TERMS, LibraryLists.CT_CLASS_TERMS, LibraryLists.REFERENCE_TERMS,
            ParentModelColumnOrder.NAME, DefineLists.DEFINE_VARIABLE_NAMES,
            DefineLists.DEFINE_DATASET_NAMES, DefineLists.DEFINE_KEY_VARIABLES,
            DefineLists.DEFINE_NO_DATA_DATASET_NAMES, InventoryLists.GET_COLUMN_ORDER_FROM_DATASET,
            InventoryLists.DATASET_NAMES, InventoryLists.STUDY_DOMAINS,
            InventoryLists.SPLIT_SIBLING_LENGTH_MISMATCH, InventoryLists.DUPLICATE_LABEL_VARIABLES,
            Minus.NAME, Union.NAME, CdashModelReads.ROOTS, CdashModelReads.TIMING_FIELDS,
            PkNormalization.UNIT_TERMS, CollectedDateConvention.NAME);

    private ListFunctionSupport()
    {
    }


    /**
     * The run's CDISC Library provider, or the unusable signal — conditions 1 and 2 of the retired
     * the retired executor's {@code evalLibrary} / {@code degradedSkip} (Fix #369): no provider, or
     * a provider whose Library could not be consulted and is not answerable from a Define-XML
     * fallback. Condition 3 (opted in, define present, the arm got nothing) is per callable:
     * {@link #degradedAnswer}.
     *
     * @param run
     *            the evaluation run
     * @param function
     *            the calling function, named in the signal
     * @return the provider
     * @throws UnusableProviderAnswerException
     *             when the rule must SKIP
     */
    static MetadataProvider library(EvalRun run, String function)
    {
        MetadataProvider provider = run.ctx().getLibraryProvider();
        if (provider == null)
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] Library provider not available for {1} — rule will be skipped",
                    ruleId(run), function);
            throw unusable(function, ProviderNeed.Kind.LIBRARY, "no CDISC Library provider");
        }
        if (provider.isLibraryUnavailable() && !LibraryAnswerability.libraryAnswerable(provider))
        {
            // CE-D1 (PLAN-corej-engine-cdash-metadata): the provider's own cause — a standard the
            // store never serves says so — else the generic clause (quote-escaped: it is pattern
            // text, so the record keeps its [rule, function] parameters)
            String cause = LibraryAnswerability.unavailableCause(provider);
            LOGGER.log(System.Logger.Level.INFO,
                    LibraryAnswerability.defineFallbackPreference()
                            ? "[{0}] {1}: define fallback requested but the study metadata is not"
                                    + " Define-XML backed — rule will be skipped"
                            : "[{0}] {1}: " + cause.replace("'", "''")
                                    + " — rule will be skipped rather than answered from a"
                                    + " non-library source",
                    ruleId(run), function);
            throw unusable(function, ProviderNeed.Kind.LIBRARY, cause);
        }
        return provider;
    }


    /**
     * {@link #library(EvalRun, String)} for a read the provider may refuse <b>per call</b>
     * ({@code PLAN-corej-engine-cdash-metadata} C-8b): after the provider-wide conditions, the
     * provider's own {@link MetadataProvider#libraryReadRefusal} for {@code read} on {@code domain}
     * — a refused read SKIPs the rule with that reason, so it never reaches the rule as an empty
     * list, while every other read of the same provider still answers.
     *
     * @param run
     *            the evaluation run
     * @param function
     *            the calling function, named in the signal
     * @param read
     *            the read the function is about to make
     * @param domain
     *            the dataset's CDISC domain code
     * @return the provider
     * @throws UnusableProviderAnswerException
     *             when the rule must SKIP
     */
    static MetadataProvider library(EvalRun run, String function, LibraryRead read, String domain)
    {
        MetadataProvider provider = library(run, function);
        return refuseOrAnswer(run, function, provider, read, domain,
                placementOf(run.ctx(), run.ctx().getTable(), domain, provider));
    }


    /**
     * {@code PLAN-corej-engine-cdash-scenarios} DS-D14 — the dataset's CDASHIG scenario placement
     * for a library read: {@code aTable}'s own (its declaration, else its columns) against the
     * provider's roster — a pure function of the table the read is about, so a context over another
     * dataset (a {@code Match_Datasets} filter, an aggregate's target) places that dataset. A
     * provider binding no CDASH IG places nothing, without scanning the columns.
     *
     * @param aTable
     *            the dataset the read is about
     * @param aDomain
     *            its CDISC domain code
     * @param aProvider
     *            the library provider
     * @return the placement
     */
    public static CdashPlacement placementOf(IDataTable aTable, String aDomain,
            MetadataProvider aProvider)
    {
        return placementOf(null, aTable, aDomain, aProvider);
    }


    /**
     * {@link #placementOf(IDataTable, String, MetadataProvider)} memoised in the run's shared index
     * cache ({@code PLAN-corej-engine-cdash-scenarios} pack review M3): a placement is judged from
     * the table's columns once per table, domain and roster per run, not on every library read (a
     * per-column rule on a wide horizontal export read it once per column). A context without the
     * run's cache (a probe, a hand-built context) judges it afresh — the same answer.
     *
     * @param aCtx
     *            the evaluation context whose run cache memoises the placement, or {@code null}
     * @param aTable
     *            the dataset the read is about
     * @param aDomain
     *            its CDISC domain code
     * @param aProvider
     *            the library provider
     * @return the placement
     */
    public static CdashPlacement placementOf(@Nullable EvaluationContext aCtx, IDataTable aTable,
            String aDomain, MetadataProvider aProvider)
    {
        // a hand-built provider (a proxy that answers null for every unknown method) binds none
        CdashScenarioRoster roster = java.util.Objects
                .requireNonNullElse(aProvider.cdashScenarioRoster(), CdashScenarioRoster.NONE);
        if (!roster.isBound())
        {
            return CdashPlacement.undeclared(aDomain);
        }
        JoinCache.SharedIndexCache cache = aCtx == null ? null : aCtx.getSharedIndexCache();
        return cache == null ? CdashPlacement.of(aTable, aDomain, roster)
                : cache.getOrBuildPlacement(aTable, aDomain.strip().toUpperCase(Locale.ROOT),
                        roster);
    }


    /**
     * {@link #library(EvalRun, String, LibraryRead, String)} with the placement in hand (DS-D14):
     * the provider has already passed the provider-wide conditions.
     */
    static MetadataProvider refuseOrAnswer(EvalRun run, String function, MetadataProvider provider,
            LibraryRead read, String domain, CdashPlacement placement)
    {
        String refusal = provider.libraryReadRefusal(read, domain, placement);
        if (refusal != null)
        {
            LOGGER.log(System.Logger.Level.INFO, "[{0}] {1}: {2} — rule will be skipped",
                    ruleId(run), function, refusal);
            throw UnusableProviderAnswerException.refusal(function, ProviderNeed.Kind.LIBRARY,
                    refusal);
        }
        return provider;
    }


    /**
     * Condition 3 of Fix #369 for the arms whose <em>empty</em> answer is a legitimate pass on a
     * working Library: under the degraded Define-XML opt-in an empty answer means "the define could
     * not answer this arm" and must SKIP (the retired {@code degradedAnswerOrSkip}).
     *
     * @param provider
     *            the provider that answered
     * @param run
     *            the evaluation run
     * @param function
     *            the calling function
     * @param answer
     *            the arm's answer
     * @return {@code answer}, unchanged
     * @throws UnusableProviderAnswerException
     *             when the provider is degraded and the answer is empty
     */
    static List<String> degradedAnswer(MetadataProvider provider, EvalRun run, String function,
            List<String> answer)
    {
        if (provider.isLibraryUnavailable() && answer.isEmpty())
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] {1}: define fallback engaged but the Define-XML could not answer this"
                            + " function — rule will be skipped",
                    ruleId(run), function);
            throw unusable(function, ProviderNeed.Kind.LIBRARY,
                    "the Define-XML fallback could not answer");
        }
        return answer;
    }


    /**
     * The run's sponsor Define-XML provider, or the unusable signal. {@code RuleRunner}'s
     * no-provider arm SKIPs the rule before any binding is forced (the descriptor's {@code DEFINE}
     * capability); this is the second layer, as W0's exemplar carries it.
     *
     * @param run
     *            the evaluation run
     * @param function
     *            the calling function
     * @return the provider
     * @throws UnusableProviderAnswerException
     *             when no Define-XML is supplied
     */
    static MetadataProvider define(EvalRun run, String function)
    {
        MetadataProvider provider = run.ctx().getDefineProvider();
        if (provider == null)
        {
            throw unusable(function, ProviderNeed.Kind.DEFINE, "no Define-XML provider");
        }
        return provider;
    }


    /**
     * The run's dataset inventory. ⛔ A resolver that cannot enumerate the study is a wiring defect,
     * not a data condition, so it is <b>loud</b> (D-W4-5, D-W1-3 (vii)): the retired operations
     * answered {@code []} here, silently — the FDA-SD1078 shape.
     *
     * @param run
     *            the evaluation run
     * @param function
     *            the calling function
     * @return the inventory
     * @throws IllegalStateException
     *             when the run's resolver is not a {@link DatasetResolver.WithInventory}
     */
    static DatasetResolver.WithInventory inventory(EvalRun run, String function)
    {
        DatasetResolver resolver = run.ctx().getDatasetResolver();
        if (resolver instanceof DatasetResolver.WithInventory inventory)
        {
            return inventory;
        }
        throw new IllegalStateException(function + " needs a dataset inventory"
                + " (DatasetResolver.WithInventory) to enumerate the study, but the run's resolver"
                + " cannot — it answered nothing rather than an empty list");
    }


    /**
     * One list, broadcast to every row (W0's list shape, option 2), guarded against a {@code null}
     * element (NNL §1) and unmodifiable. Not {@code List.copyOf}: it throws a bare
     * {@code NullPointerException} naming nothing, before the guard that names the function.
     *
     * @param function
     *            the producing function, named by the guard
     * @param values
     *            the list
     * @return the broadcast vector
     */
    static Vector broadcast(String function, Collection<?> values)
    {
        return ConstVector.of(Collections.unmodifiableList(new ArrayList<>(values)),
                () -> function + "()");
    }


    /**
     * A dataset-level list argument — a list literal of string literals (the compile seam
     * {@code ExprCompiler.rejectNonLiteralListArguments} holds a literal to that) or, since W1a
     * BS1, any dataset-level list expression, bound or inline
     * ({@code PLAN-binding-substitutability} C11; a per-row one is the level finding, so row 0 IS
     * the value) — as its texts. An absent optional argument is the empty list. The value is read
     * through {@link Minus#operandValue} (W1a fold, R5 review A-L3): a constant's member value,
     * else row 0 — never row 0 of a zero-row table, which reads as absent.
     *
     * @param arg
     *            the bound argument, or {@code null} when absent
     * @param rowCount
     *            the run's row count
     * @return the texts
     */
    static List<String> staticStrings(@Nullable Vector arg, int rowCount)
    {
        TypedValue carried = Minus.operandValue(arg, rowCount);
        if (carried == null || carried.missing() != null)
        {
            // absent, a zero-row table or a missing value: no texts
            return List.of();
        }
        Object value = carried.present();
        if (value instanceof Collection<?> items)
        {
            List<String> out = new ArrayList<>(items.size());
            for (Object item : ListValueGuard.elements(items))
            {
                out.add(item.toString());
            }
            return out;
        }
        return List.of(value.toString());
    }


    /**
     * {@link #staticStrings(Vector, int)} for a parameter BS1 widened to computed values
     * ({@code ListOperandLevel.PER_CALL_PARAMETERS}: {@code codelists}, {@code ct_package_types}):
     * a computed value that is not a list — reachable only where stage A does not type the call (a
     * direct evaluation) — is the rule's ERROR (D35 "written wrong", W1a fold, R5 review A-L4), as
     * {@code union} refuses a scalar operand, never a silent singleton.
     *
     * @param arg
     *            the bound argument, or {@code null} when absent
     * @param rowCount
     *            the run's row count
     * @param function
     *            the function, for the message
     * @param parameter
     *            the parameter, for the message
     * @return the texts
     * @throws RuleDefinitionException
     *             for a present value that is not a list
     */
    static List<String> staticStrings(@Nullable Vector arg, int rowCount, String function,
            String parameter)
    {
        TypedValue carried = Minus.operandValue(arg, rowCount);
        if (carried != null && carried.missing() == null
                && !(carried.present() instanceof Collection<?>))
        {
            throw new RuleDefinitionException("argument '" + parameter + "' of '" + function
                    + "' takes a list of strings, not the value " + carried.present());
        }
        return staticStrings(arg, rowCount);
    }


    /**
     * A dataset-level string argument (a string literal, or since W1a BS1 any dataset-level string
     * expression where the parameter is widened — {@code ListOperandLevel.PER_CALL_PARAMETERS}; a
     * per-row one is the level finding, so row 0 IS the value) as its text, or {@code null} when
     * the optional argument is absent or its value is missing. Read through
     * {@link Minus#operandValue}, as {@link #staticStrings(Vector, int)} is.
     *
     * @param arg
     *            the bound argument, or {@code null}
     * @param rowCount
     *            the run's row count
     * @return the text, or {@code null}
     */
    static @Nullable String staticString(@Nullable Vector arg, int rowCount)
    {
        TypedValue carried = Minus.operandValue(arg, rowCount);
        if (carried == null || carried.missing() != null)
        {
            // absent, a zero-row table or a missing value: no text (the documented null)
            return null;
        }
        return carried.present().toString();
    }


    /**
     * {@link #staticString(Vector, int)} for a parameter BS1 widened to computed values
     * ({@code extract_metadata} / {@code variable_count} {@code name}, the Library walks'
     * {@code key_value}): a computed value that is not a string — {@code extract_metadata(name=1 +
     * 1)} where stage A does not type the call — is the rule's ERROR (R5 review A-L4), never the
     * silent text {@code "2.0"}.
     *
     * @param arg
     *            the bound argument, or {@code null}
     * @param rowCount
     *            the run's row count
     * @param function
     *            the function, for the message
     * @param parameter
     *            the parameter, for the message
     * @return the text, or {@code null}
     * @throws RuleDefinitionException
     *             for a present value that is not a string
     */
    static @Nullable String staticString(@Nullable Vector arg, int rowCount, String function,
            String parameter)
    {
        TypedValue carried = Minus.operandValue(arg, rowCount);
        if (carried == null || carried.missing() != null)
        {
            // absent, a zero-row table or a missing value: no text (the documented null)
            return null;
        }
        Object value = carried.present();
        // a computed number renders as its text ("2"), so the vector's declared type decides
        DataValueType type = java.util.Objects.requireNonNull(arg).declaredType();
        if (!(value instanceof String text) || type == DataValueType.LONG
                || type == DataValueType.DOUBLE || type == DataValueType.BOOLEAN)
        {
            throw new RuleDefinitionException(
                    "argument '" + parameter + "' of '" + function + "' takes a string, not the "
                            + type.name().toLowerCase(Locale.ROOT) + " value " + value);
        }
        return text;
    }


    /**
     * The signal {@code RuleRunner} turns into {@code SKIPPED}, naming the function and the
     * provider kind.
     *
     * @param function
     *            the function
     * @param kind
     *            the provider kind
     * @param detail
     *            what was unusable
     * @return the exception to throw
     */
    static UnusableProviderAnswerException unusable(String function, ProviderNeed.Kind kind,
            String detail)
    {
        return new UnusableProviderAnswerException(function, kind, detail);
    }


    /** The rule id for a log line, {@code ?} when the run carries none. */
    static String ruleId(EvalRun run)
    {
        String id = run.ctx().getRuleId();
        return id != null ? id : "?";
    }

}
