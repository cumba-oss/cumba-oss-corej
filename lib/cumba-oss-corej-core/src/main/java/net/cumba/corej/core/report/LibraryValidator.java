package net.cumba.corej.core.report;

import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import lombok.CustomLog;
import net.cumba.corej.core.exec.AbsentDatasetSkip;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.DatasetRuleResolver;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunner;
import net.cumba.corej.core.exec.ScopeAbsence;
import net.cumba.corej.core.exec.ScopeMatcher;
import net.cumba.corej.core.exec.StudyRuleClassifier;
import net.cumba.corej.core.gen.GeneratedRuleInfo;
import net.cumba.corej.core.gen.GeneratedRulePackage;
import net.cumba.corej.core.gen.RuleCategory;
import net.cumba.corej.core.gen.SkippedSourceRule;
import net.cumba.corej.core.metadata.ScopeClassLadder;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.corej.core.model.Executability;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.corej.core.run.DatasetExecutionSummary;
import net.cumba.corej.core.run.StudyValidationParams;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.report.ValidationReportMember;
import org.jspecify.annotations.Nullable;

/**
 * Orchestrator that runs the rule engine over the datasets of a single library and produces a
 * {@link ValidationReport}.
 *
 * <p>
 * Each library is scoped to exactly one CDISC standard (SDTM or ADaM). When validating a library
 * that needs cross-reference access to another library (e.g. ADaM checks that join with SDTM.DM),
 * the other library's datasets are added as <em>references</em> — visible to the
 * {@link DatasetResolver} but never iterated as validation targets themselves.
 * </p>
 *
 * <h2>Usage</h2>
 *
 * <pre>{@code
 *
 * ValidationReport report = LibraryValidator.builder().provider(sdtmProvider)
 *         .rules(sdtmRulePackage).targetDataset("DM", "dm.xpt", dmTable)
 *         .targetDataset("AE", "ae.xpt", aeTable).referenceDataset("DM", dmTable) // for ADaM
 *                                                                                 // cross-ref (not
 *                                                                                 // used here)
 *         .validate();
 * }</pre>
 *
 * <p>
 * The validator is a pure orchestrator — it does not fetch data, talk to any manager, or know about
 * file formats. The caller is responsible for loading datasets and passing them in.
 * </p>
 *
 * <p>
 * {@link #validate()} is synchronous from the caller's perspective but internally validates
 * datasets in parallel using virtual threads. The report preserves the original dataset insertion
 * order regardless of which dataset finishes first.
 * </p>
 */
@CustomLog
public final class LibraryValidator
{

    private static final String PARAM_DOMAIN = "domain";

    private static final String PARAM_TABLE_SUPPLIER = "tableSupplier";

    /**
     * Synthetic dataset/domain label carried by the single representative finding of a
     * {@code Sensitivity=Study} rule after the per-dataset results are collapsed. Mirrors the
     * Python reference engine's {@code dataset="STUDY"} / {@code {"study": [...]}} relabel — a
     * study rule yields exactly one finding for the whole study rather than one per dataset.
     */
    private static final String STUDY_DATASET = "STUDY";

    /**
     * Kill-switch for the per-dataset expression-result cache
     * ({@code plans/done/PLAN-dataset-expression-cache.md}). When
     * {@code -Dcorej.exprCache.disabled=true} the per-dataset cache is not created ({@code null} is
     * threaded through, which is behaviour-identical to the pre-cache engine) — a production safety
     * valve and the A/B toggle for the Phase-3 benchmark.
     */
    private static final boolean EXPR_CACHE_DISABLED = Boolean
            .getBoolean("corej.exprCache.disabled");

    /**
     * System property naming the per-dataset expression cache's byte budget
     * ({@code PLAN-corej-memory-footprint} §2.3, owner MO1 (b)); see {@link #exprCacheMaxBytes}.
     */
    static final String EXPR_CACHE_MAX_BYTES_PROPERTY = "corej.exprCache.maxBytes";

    /**
     * The per-dataset expression cache's byte budget: {@code -Dcorej.exprCache.maxBytes} when set
     * to a non-negative number, else an eighth of the heap ({@link Runtime#maxMemory()} / 8). The
     * cache holds its entries softly within it (the GC may clear any of them first), evicts the
     * least recently used beyond it, and never stores an entry estimated above a quarter of it.
     *
     * @param aProperty
     *            the property's value, or {@code null} when unset
     * @return the budget in bytes
     * @throws IllegalArgumentException
     *             when the property is set but not a non-negative whole number — a typo must not
     *             silently size the cache
     */
    static long exprCacheMaxBytes(@Nullable String aProperty)
    {
        if (aProperty == null || aProperty.isBlank())
        {
            return Runtime.getRuntime().maxMemory() / 8;
        }
        long value;
        try
        {
            value = Long.parseLong(aProperty.trim());
        }
        catch (NumberFormatException e)
        {
            throw new IllegalArgumentException(EXPR_CACHE_MAX_BYTES_PROPERTY
                    + " must be a non-negative number of bytes, got '" + aProperty + "'", e);
        }
        if (value < 0)
        {
            throw new IllegalArgumentException(EXPR_CACHE_MAX_BYTES_PROPERTY
                    + " must be a non-negative number of bytes, got '" + aProperty + "'");
        }
        return value;
    }

    /**
     * System property name of the study-anchor kill-switch; see {@link #studyAnchorPassEnabled}.
     */
    private static final String STUDY_ANCHOR_PASS_PROPERTY = "corej.studyAnchorPass";

    /**
     * Whether the study-anchor pass is enabled. Default <b>on</b>: an anchor-eligible
     * {@code Sensitivity: Study} rule (see {@link StudyRuleClassifier}) runs once against a
     * synthetic study anchor instead of once per dataset. Setting
     * {@code -Dcorej.studyAnchorPass=false} routes every study rule back through the per-dataset
     * path and the cross-dataset collapse, which produces the same verdicts — a production safety
     * valve, and the A/B toggle the equivalence test drives.
     *
     * <p>
     * Read per {@link #validate()} rather than cached in a {@code static final}: a latched constant
     * cannot be flipped once the class is loaded, which would make the safety valve useless to an
     * operator diagnosing a live run — and would silently reduce the equivalence test to comparing
     * the anchor path against itself.
     * </p>
     *
     * @return {@code true} unless the property is explicitly set to {@code false}
     */
    private static boolean studyAnchorPassEnabled()
    {
        return !"false".equalsIgnoreCase(System.getProperty(STUDY_ANCHOR_PASS_PROPERTY));
    }

    /**
     * Callback fired after every individual rule execution. Carries enough context to write a
     * per-(dataset, rule) runtime line to a profiling file.
     *
     * <p>
     * In parallel-dataset mode the callback may be invoked concurrently from any virtual thread;
     * implementations must be thread-safe.
     */
    @FunctionalInterface
    public interface RuntimeListener
    {

        /**
         * Fired after every rule execution — including one whose execution threw and was turned
         * into an {@code ERROR} result — and, with a zero {@code elapsedMillis} and a
         * {@code SKIPPED} status, for every input rule a dataset's scope filter dropped before it
         * ran. The entry carries no skip reason.
         *
         * @param entry
         *            the runtime record of that rule on that dataset
         */
        void onRuleExecuted(RuntimeEntry entry);


        /**
         * Fired right after {@link #onRuleExecuted} for the same execution, with the engine-level
         * result itself — its findings as the engine produced them, before the report model reads
         * them. For instruments that judge every finding of a study run
         * ({@code PLAN-output-variable-null-key-provenance} T2 MED-3: the corpus's finding-map null
         * guard over {@code testdata/study}). Same threading contract as {@link #onRuleExecuted};
         * the listener must not retain or mutate the result.
         *
         * @param entry
         *            the runtime record {@link #onRuleExecuted} received
         * @param result
         *            the rule's result on that dataset
         */
        default void onRuleResult(RuntimeEntry entry, RuleExecutionResult result)
        {
            // no-op
        }
    }


    /**
     * Callback fired once per target dataset as it finishes validating, from inside
     * {@link #validate()}. In parallel-dataset mode (the default) it is invoked concurrently from
     * worker threads in completion order; in {@link Builder#sequential(boolean) sequential} mode it
     * is invoked on the calling thread, once per dataset in the validator's iteration order. Either
     * way {@code processed} is a strict 1..N completion count. Implementations must be thread-safe.
     */
    @FunctionalInterface
    public interface DatasetListener
    {

        /**
         * Called when one target dataset has finished validating.
         *
         * @param processed
         *            1-based count of datasets finished so far (completion order)
         * @param total
         *            total number of target datasets
         * @param domain
         *            the dataset / domain that just finished
         * @param datasetFindings
         *            violating-row count for this dataset (its contribution to the report's final
         *            finding count)
         */
        void onDatasetCompleted(int processed, int total, String domain, int datasetFindings);
    }


    /**
     * One per-rule runtime record. {@code coreId} is the rule's stable identity
     * ({@link Rule#effectiveId()}) — the CDISC CORE identifier for corpus rules, and for a wildcard
     * expansion the expanded id ({@code CG0001-AGE}), so each expansion still gets its own row.
     *
     * <p>
     * {@code elapsedMillis} measures the rule's individual wall time. With
     * {@link Builder#ruleThreads(int) ruleThreads &gt; 1} rules within a dataset run concurrently
     * and the sum of {@code elapsedMillis} across an entire run can exceed the validator's wall
     * time. Use the validator's own elapsed time when you need exact wall-clock totals.
     *
     * <p>
     * ⭐ Every <em>executed</em> rule's value is its own measured cost; a rule skipped before it
     * ever ran — a {@code SkippedSourceRule}, emitted a few hundred lines below — reports a
     * hard-coded {@code 0}, which means "never ran" and not "instantaneous". Do not average over
     * these rows without excluding the {@code SKIPPED} ones. ⚑ For a cohort-executed rule the value
     * used to be an approximation as well — the cohort's wall time divided by its member count —
     * and that is gone with the cohort runner ({@code PLAN-retire-cohort-runner.md}).
     * </p>
     */
    public record RuntimeEntry(String domain, @Nullable String fileName, long rowCount,
            int columnCount, @Nullable String coreId, long elapsedMillis,
            RuleExecutionStatus status, int violationCount)
    {
    }

    private final MetadataProvider provider;

    /**
     * Sponsor Define-XML metadata (the "define" level), or {@code null} when no define is present.
     */
    private final @Nullable MetadataProvider defineProvider;

    /**
     * Per-record Define-XML value-level metadata resolver (VLM), or {@code null} when no Define-XML
     * value-level metadata is present. Carried onto the
     * {@link net.cumba.corej.core.exec.EvaluationContext} for the {@code vlm_*} accessors
     * ({@code Value Check against Define XML VLM} rule type).
     */
    private final @Nullable VlmResolver vlmResolver;

    /** Runbook W1b DP1a: the Define-XML presence fact behind {@code define_available()}. */
    private final net.cumba.corej.core.exec.DefinePresence definePresence;

    /**
     * Runbook W2 DP1b: the message of the run's one study-level {@code CUMBA-DEFINE-PARSE} ERROR,
     * or {@code null} when the run has no unparseable Define-XML.
     */
    private final @Nullable String defineParseError;

    /**
     * T1 — runtime external-dictionary provider, or {@code null} when no dictionaries are supplied
     * (dictionary rules then SKIP).
     */
    private final @Nullable RuntimeDictionaryProvider dictionaryProvider;

    private final List<Rule> rules;

    /**
     * The target datasets in <b>insertion order</b> ({@code PLAN-corej-memory-footprint} §2.2, sink
     * E): read only in order, never looked up by name, so a {@code List}. The builder's
     * {@code LinkedHashMap} stays the de-duplication (re-registering a domain replaces it in
     * place). Until 2026-10 this was a {@code Map.copyOf}, whose iteration order is randomised per
     * JVM: the dataset run order, the report's member order and the study representative varied
     * from run to run.
     */
    private final List<Dataset> targetDatasets;

    private final Map<String, Supplier<IDataTable>> referenceDatasets;

    private final boolean sequential;

    private final int ruleThreads;

    /**
     * The run's expression-cache budget when the builder supplied one (a test's seam), else null.
     */
    private final net.cumba.corej.core.exec.ExpressionResultCache.@Nullable Budget exprCacheBudget;

    private final @Nullable RuntimeListener runtimeListener;

    private final @Nullable DatasetListener datasetListener;

    /**
     * Decorator applied to every async task before it is submitted to a parallel executor, on the
     * submitting thread. Lets a caller re-establish thread-bound context on the worker thread that
     * runs the task. Defaults to {@link UnaryOperator#identity()} (no-op).
     */
    private final UnaryOperator<Runnable> taskDecorator;

    /** Resolved per-rule findings cap passed to every rule execution; MAX_VALUE means unlimited. */
    private final int maxErrorsPerRule;

    /**
     * The run's record-key enrichment mode passed to every rule execution (RD-27 of
     * {@code PLAN-feature-finding-review-status}); {@code null} follows
     * {@link net.cumba.corej.core.exec.FindingKeyMode#configured()} per execution, as before.
     * Deliberately not resolved here: the configured mode stays a live knob.
     */
    private final net.cumba.corej.core.exec.@Nullable FindingKeyMode findingKeyMode;

    /**
     * The run's unknown-part tokens of collected dates, passed to every rule execution
     * ({@code PLAN-corej-engine-cdash-dates-scenarios} DS-D13). Never {@code null}.
     */
    private final net.cumba.corej.core.expr.eval.CollectedDateTokens collectedDateTokens;

    /**
     * Resolved run <b>severity threshold</b> (Plan C §3.4) passed to every rule execution — the
     * weakest check level this run evaluates. Never {@code null}; the engine default is
     * {@code Warning}.
     */
    private final net.cumba.datatable.report.Severity severityThreshold;

    /** Per-domain execution stats captured by the most recent {@link #validate()} (log-only). */
    private volatile List<DatasetExecutionSummary> executionSummaries = List.of();

    /**
     * Generated (expanded) rules that ran, keyed by their expanded CORE id (e.g.
     * {@code CG0001-AGE}). Additive accumulator surfaced via {@link #getGeneratedRules()};
     * thread-safe map because dataset validation may fan out across threads.
     */
    private final Map<String, Rule> generatedRules = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * CORE ids of rules produced by SDTM {@code --}-prefix expansion (one per domain, all sharing
     * their base rule's bare CORE id). The report writer bundles exactly these across datasets into
     * a single {@code Issue_Summary} row — Python parity. Thread-safe: populated as datasets fan
     * out.
     */
    private final Set<String> sdtmPrefixExpandedIds = java.util.concurrent.ConcurrentHashMap
            .newKeySet();

    /**
     * {@code Fix #222} — the datasets whose absence <b>this run already reports</b>, derived once
     * from the run's own rule list by {@link AbsentDatasetSkip#reportedDatasets(Collection)}: a
     * rule whose entire Check is a bare dataset-presence test covers that dataset.
     *
     * <p>
     * Derived from the <em>effective</em> rule list rather than from the package file, which is the
     * honest reading of the plan's precondition (<i>"the run already reports D's absence"</i>) and
     * strictly safer: a run may select several family packages, and an include/exclude filter can
     * drop the presence rule from a run that still executes its dependants. For the default
     * single-family unfiltered run the two readings coincide exactly. Empty ⇒ the engine behaves
     * exactly as it did before the fix.
     * </p>
     *
     * <p>
     * "Effective" includes the run's use case: a presence rule whose {@code Scope.Use_Case} names
     * only other use cases is reported {@code SKIPPED} and reports no absence, so it covers nothing
     * here ({@code PLAN-use-case-scope-filter}, review M1).
     * </p>
     */
    private final Set<String> presenceReportedDatasets;

    /**
     * {@code Fix #218} — the datasets belonging to a CDISC standard this run does <b>not</b>
     * validate ({@code plans/done/PLAN-cross-standard-absence-skip.md}). Supplied by the run layer
     * ({@code StudyValidationService}) because it is a property of the <em>invocation</em>, not of
     * the rule package: {@link #presenceReportedDatasets} is package-scoped and structurally cannot
     * express a cross-standard dependency — no ADaM package reports {@code DM}, and per the owner's
     * invocation ruling none may. Empty ⇒ the engine behaves exactly as it did before the fix.
     */
    private final Set<String> crossStandardDatasets;

    /**
     * The standard the merged evaluation views read every {@code SUPP--} and {@code RELREC} dataset
     * under (T2 fold, H1): the run layer maps its derived run standard
     * ({@code StudyValidationService}, R5) through
     * {@link net.cumba.datatable.merge.MergeStandard#ofStandardName}; {@code UNKNOWN} (the default)
     * infers SEND from a {@code POOLID} column, which misreads a SEND study without one and an SDTM
     * study carrying a blank one.
     */
    private final net.cumba.datatable.merge.MergeStandard mergeStandard;

    /**
     * The run's use case (owner ruling X1, {@code PLAN-use-case-scope-filter}); {@code null} when
     * none was given. A rule whose {@code Scope.Use_Case} names only other use cases is kept out of
     * the study-anchor pass and reported {@code SKIPPED} on every dataset by the per-dataset
     * generator.
     */
    private final @Nullable String useCase;

    private LibraryValidator(Builder aBuilder)
    {
        provider = aBuilder.provider;
        defineProvider = aBuilder.defineProvider;
        vlmResolver = aBuilder.vlmResolver;
        definePresence = aBuilder.definePresence;
        defineParseError = aBuilder.defineParseError;
        dictionaryProvider = aBuilder.dictionaryProvider;
        rules = List.copyOf(aBuilder.rules);
        targetDatasets = List.copyOf(aBuilder.targetDatasets.values());
        // insertion order too: buildResolver appends the references to the inventory in this
        // order (§2.2; Map.copyOf randomised it per JVM — found by
        // LibraryValidatorDatasetOrderTest)
        referenceDatasets = java.util.Collections
                .unmodifiableMap(new LinkedHashMap<>(aBuilder.referenceDatasets));
        sequential = aBuilder.sequential;
        ruleThreads = aBuilder.ruleThreads;
        exprCacheBudget = aBuilder.exprCacheBudget;
        runtimeListener = aBuilder.runtimeListener;
        datasetListener = aBuilder.datasetListener;
        taskDecorator = aBuilder.taskDecorator;
        maxErrorsPerRule = net.cumba.corej.core.exec.EngineLimits
                .resolve(aBuilder.maxErrorsPerRule);
        findingKeyMode = aBuilder.findingKeyMode;
        collectedDateTokens = aBuilder.collectedDateTokens;
        severityThreshold = net.cumba.corej.core.exec.EngineLimits
                .resolveSeverityThreshold(aBuilder.severityThreshold);
        useCase = aBuilder.useCase;
        // Derived from the EFFECTIVE rule list (see the field javadoc): a presence rule the run's
        // use case excludes never runs, so it reports nothing and must not silence its dependants
        // (PLAN-use-case-scope-filter review M1). ScopeMatcher.rulesInUseCase keeps load-error
        // rules too, but that clause has no effect here: barePresenceDataset answers null for a
        // load-error rule, so it never covers a dataset either way.
        presenceReportedDatasets = AbsentDatasetSkip
                .reportedDatasets(ScopeMatcher.rulesInUseCase(rules, useCase));
        crossStandardDatasets = aBuilder.crossStandardDatasets;
        mergeStandard = aBuilder.mergeStandard;
        if (!presenceReportedDatasets.isEmpty())
        {
            LOGGER.log(Level.DEBUG,
                    "Fix #222: this run reports the absence of {0} — its dependants are silenced "
                            + "(SKIPPED) rather than flooded when one of them is missing.",
                    presenceReportedDatasets);
        }
        if (!crossStandardDatasets.isEmpty())
        {
            LOGGER.log(Level.DEBUG,
                    "Fix #218: {0} cross-standard dataset name(s) known to this run; a rule whose "
                            + "whole Check depends on one that was not supplied reports SKIPPED "
                            + "rather than a vacuous PASS.",
                    crossStandardDatasets.size());
        }
    }


    /**
     * The resolved per-(rule × dataset) findings cap this run applies — the caller's override, else
     * {@code -Dcorej.maxErrorsPerRule}, else {@code MAX_ERRORS_PER_RULE}, else the engine default;
     * {@link Integer#MAX_VALUE} = unlimited. Read by {@code StudyValidationService} so the report's
     * {@code Issue_Limit_Per_Rule} names the cap that was applied, not a re-resolution of a live
     * setting that may have moved since (PLAN-report-conformance-fields D1).
     */
    public int getMaxErrorsPerRule()
    {
        return maxErrorsPerRule;
    }

    // ------------------------------------------------------------------
    // Execution
    // ------------------------------------------------------------------


    /**
     * Runs rule generation and execution against every target dataset and builds a
     * {@link ValidationReport}.
     * <p>
     * Datasets are validated in parallel using virtual threads by default. When the builder is
     * configured with {@link Builder#sequential(boolean)}, datasets are validated one after the
     * other on the calling thread instead — useful for profiling and for callers that want to
     * orchestrate parallelism at the rule level. Either way, the report preserves the original
     * dataset insertion order.
     */
    public ValidationReport validate()
    {
        ValidationReportBuilder reportBuilder = new ValidationReportBuilder();

        // Build a DatasetResolver spanning target + reference datasets.
        // This is read-only and safe for concurrent access.
        DatasetResolver resolver = buildResolver();

        // EL7-ADS: a conditional presence rule covers its dataset on this run iff it fires here —
        // the run's coverage as the rules execute, handed down to every execution (review A L2: it
        // was instance state, written per validate(), so two runs of one validator shared it)
        Set<String> reported = withConditionalReporters(resolver);

        // Shared join index cache — when datasets run in parallel, this lets
        // them reuse joined-side indexes (e.g., DM USUBJID index built once
        // and shared across dataset threads). Thread-safe via ConcurrentHashMap.
        // In sequential mode it still serves as a single per-run cache.
        net.cumba.corej.core.exec.JoinCache.SharedIndexCache sharedIndex = new net.cumba.corej.core.exec.JoinCache.SharedIndexCache();

        // The run's ONE expression-cache budget (review RB7a L9): parsed once here and shared by
        // every dataset's soft cache — the datasets run in parallel, and a per-dataset budget let
        // N of them hold N times it.
        net.cumba.corej.core.exec.ExpressionResultCache.Budget budget = exprCacheBudget != null
                ? exprCacheBudget
                : new net.cumba.corej.core.exec.ExpressionResultCache.Budget(EXPR_CACHE_DISABLED ? 0
                        : exprCacheMaxBytes(System.getProperty(EXPR_CACHE_MAX_BYTES_PROPERTY)));

        // Study-anchor pass: rules whose finding belongs to the study rather than to any dataset
        // are executed ONCE, outside the per-dataset loop, and excluded from per-dataset
        // generation so they never run N times only to be collapsed back to one. Rules that are
        // study-sensitivity but NOT anchor-eligible (their Check reads the dataset under
        // evaluation) stay on the per-dataset path and are collapsed below, so this is a fast
        // path and never a correctness gate.
        List<Rule> anchorRules = anchorEligibleRules();
        List<StudyRuleResult> anchorResults = runStudyAnchorPass(anchorRules, resolver, reported);
        List<Rule> perDatasetRules = rulesExcluding(anchorRules);

        List<Dataset> orderedTargets = new ArrayList<>(targetDatasets);
        List<DatasetResult> datasetResults = new ArrayList<>(orderedTargets.size());

        // Live per-dataset progress: a thread-safe completion counter so the parallel path can
        // report "N done so far" in completion order (the report itself is still assembled in
        // insertion order below, so report content and ordering are unaffected).
        int total = orderedTargets.size();
        java.util.concurrent.atomic.AtomicInteger completed = new java.util.concurrent.atomic.AtomicInteger();

        if (sequential)
        {
            for (Dataset ds : orderedTargets)
            {
                DatasetResult result = validateDataset(ds, resolver, sharedIndex, perDatasetRules,
                        budget, reported);
                datasetResults.add(result);
                fireDatasetCompleted(completed.incrementAndGet(), total, ds.domain(),
                        findingsOf(result));
            }
        }
        else
        {
            // Fan out — one virtual thread per target dataset. Virtual threads
            // are lightweight and ideal for I/O-mixed workloads; the JVM
            // schedules them across available carriers automatically.
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor())
            {
                List<CompletableFuture<DatasetResult>> futures = orderedTargets.stream()
                        .map(ds -> submit(executor, () ->
                        {
                            DatasetResult r = validateDataset(ds, resolver, sharedIndex,
                                    perDatasetRules, budget, reported);
                            // Fire on the worker thread, in completion order, before the result
                            // is joined and merged below.
                            fireDatasetCompleted(completed.incrementAndGet(), total, ds.domain(),
                                    findingsOf(r));
                            return r;
                        })).toList();

                // Join all futures (preserving insertion order). The merge happens single-threaded
                // below, after the study-sensitivity collapse — no synchronization needed.
                datasetResults.addAll(joinAll(futures));
            }
        }

        // Study-sensitivity collapse (mirrors the Python reference engine's
        // _collapse_to_study_result): a Sensitivity=Study rule executes per dataset (so
        // dataset-scoped operands resolve) but yields exactly ONE representative finding for the
        // study. Collapse across datasets BEFORE the per-dataset merge so only the collapsed,
        // "STUDY"-labelled result lands in the report. Must run after every dataset result is
        // collected — it is inherently cross-dataset.
        List<StudyRuleResult> studyResults = new ArrayList<>(anchorResults);
        studyResults.addAll(collapseStudyResults(datasetResults));

        // Merge each dataset's (now study-rule-free) results into the report, then append the
        // collapsed study results labelled with the synthetic "STUDY" dataset/domain.
        for (DatasetResult result : datasetResults)
        {
            result.mergeInto(reportBuilder);
        }
        for (StudyRuleResult sr : studyResults)
        {
            // No file name: a study-level finding belongs to the study, not to whichever dataset
            // happened to be the representative. The report writers fall back to the domain when
            // the file name is absent, so the finding reads dataset=STUDY / domain=STUDY — which
            // is also what the Python reference engine emits (dataset='STUDY'). Passing
            // sr.fileName() here surfaced an arbitrary "ae.json" against a STUDY domain.
            reportBuilder.add(STUDY_DATASET, null, sr.rule(), sr.result());
        }
        // PLAN-feature-engine-absent-dataset-record D-AR-5 / D-AR-7: after the dataset and study
        // rows, one row per dataset a rule's Scope.Domains.Include names explicitly and the study
        // lacks — rules in run order, names in Include order. The load-error and use-case filters
        // live inside ScopeAbsence.of, the one function the scenario harness's #absent reads too.
        for (Rule rule : rules)
        {
            // MD-22: a rule loaded with a Scope per package names the union of its variants'
            // datasets — each absent one once, under the first variant naming it
            Set<String> named = new java.util.HashSet<>();
            for (Rule variant : withScopeVariants(rule))
            {
                for (ScopeAbsence.Entry e : ScopeAbsence.of(variant, resolver, useCase))
                {
                    if (named.add(e.dataset()))
                    {
                        reportBuilder.absentScopedDataset(e.dataset(), rule, e.reason());
                    }
                }
            }
        }
        // Runbook W2 DP1b (PLAN-engine-gap-define-presence Q2): a supplied Define-XML that could
        // not be parsed is ONE study-level ERROR — countable and severity-graded, beside the
        // Define_Metadata_Basis line that says why the define rules SKIPPED
        if (defineParseError != null)
        {
            reportBuilder.defineParseError(STUDY_DATASET, defineParseError);
        }

        ValidationReport report = reportBuilder.build();
        executionSummaries = buildExecutionSummaries(datasetResults, studyResults, report);
        return report;
    }


    /**
     * Submits {@code work} to {@code raw}, decorated on the SUBMITTING thread. The returned future
     * completes with the work's result or failure, or — when the decorated runnable returns without
     * having run the work (a decorator that breaks its contract) — with {@link TaskNeverRun}, so a
     * join fails naming the cause instead of waiting forever for a result that cannot arrive.
     */
    private <T> CompletableFuture<T> submit(ExecutorService raw, Supplier<T> work)
    {
        CompletableFuture<T> future = new CompletableFuture<>();
        Runnable decoratedTask = taskDecorator.apply(() ->
        {
            try
            {
                future.complete(work.get());
            }
            catch (Throwable t)
            {
                future.completeExceptionally(t);
            }
        });
        raw.execute(() ->
        {
            try
            {
                decoratedTask.run();
            }
            finally
            {
                future.completeExceptionally(new TaskNeverRun());
            }
        });
        return future;
    }


    /**
     * The results in submission order; the first failure in that order is rethrown as {@code join}
     * does, except a {@link TaskNeverRun}, which is rethrown as itself.
     */
    private static <T> List<T> joinAll(List<CompletableFuture<T>> futures)
    {
        List<T> results = new ArrayList<>(futures.size());
        for (CompletableFuture<T> future : futures)
        {
            try
            {
                results.add(future.join());
            }
            catch (java.util.concurrent.CompletionException e)
            {
                if (e.getCause() instanceof TaskNeverRun neverRun)
                {
                    neverRun.addSuppressed(e);
                    throw neverRun;
                }
                throw e;
            }
        }
        return results;
    }

    /** A decorated task returned without running the work it was given. */
    private static final class TaskNeverRun extends IllegalStateException
    {

        private static final long serialVersionUID = 1L;

        TaskNeverRun()
        {
            super("A validation task was never run: the task decorator must run the task it is "
                    + "given before its runnable returns");
        }
    }

    private void fireDatasetCompleted(int processed, int total, String domain, int datasetFindings)
    {
        if (datasetListener != null)
        {
            datasetListener.onDatasetCompleted(processed, total, domain, datasetFindings);
        }
    }


    /**
     * This dataset's contribution to the progress finding count: the number of violating rows
     * across its rule results, using the <em>true</em> per-rule total
     * ({@link RuleExecutionResult#getViolationCount()}). Each {@code Violation} is one row. In the
     * common (uncapped) case this equals the dataset's portion of {@code countFindings}, and a
     * running sum across completed datasets converges to the report total. When a rule's findings
     * were capped (per-rule findings cap — see {@link net.cumba.corej.core.exec.EngineLimits}),
     * this still reports the true violation count, so it can exceed the number of finding rows
     * actually materialised into the report for that rule; the difference is surfaced by the
     * "findings capped" log line and {@link RuleExecutionResult#isTruncated()}.
     */
    private static int findingsOf(DatasetResult result)
    {
        int n = 0;
        for (DatasetResult.RuleResultEntry e : result.ruleResults)
        {
            n += e.result().getViolationCount();
        }
        return n;
    }


    /**
     * The rule set for the per-dataset loop: everything except the rules the anchor pass already
     * executed. Identity-based so a caller supplying two equal-but-distinct rule objects keeps
     * both, matching how the rest of the validator treats the list.
     *
     * @param anchorRules
     *            rules already executed by the study-anchor pass
     * @return the rules still to be generated and run per dataset
     */
    private List<Rule> rulesExcluding(List<Rule> anchorRules)
    {
        if (anchorRules.isEmpty())
        {
            return rules;
        }
        Set<Rule> excluded = java.util.Collections
                .newSetFromMap(new IdentityHashMap<>(anchorRules.size()));
        excluded.addAll(anchorRules);
        List<Rule> remaining = new ArrayList<>(rules.size() - anchorRules.size());
        for (Rule r : rules)
        {
            if (!excluded.contains(r))
            {
                remaining.add(r);
            }
        }
        return remaining;
    }


    /**
     * The study rules that may be executed once against the study anchor rather than once per
     * dataset. Empty when the anchor pass is disabled via {@code -Dcorej.studyAnchorPass=false}.
     *
     * <p>
     * A rule carrying a {@code loadError} is deliberately excluded: it must surface its ERROR
     * sentinel through the normal path rather than be quietly evaluated here.
     * </p>
     *
     * <p>
     * So is a rule outside the run's use case (owner ruling X1). It falls through to the
     * per-dataset path, where {@code DatasetRuleResolver.describeScopeSkip} reports it
     * {@code SKIPPED} with its reason on every dataset — the same report shape as every other scope
     * axis. Without this clause an anchor rule would bypass the use-case filter entirely, because
     * the anchor pass never reaches the per-dataset scope gate.
     * </p>
     */
    private List<Rule> anchorEligibleRules()
    {
        if (!studyAnchorPassEnabled())
        {
            return List.of();
        }
        List<Rule> eligible = new ArrayList<>();
        for (Rule rule : rules)
        {
            if (rule != null && rule.getLoadError() == null
                    && StudyRuleClassifier.isAnchorEligible(rule)
                    // outside the run's use case → per-dataset path, where it is reported SKIPPED
                    && ScopeMatcher.matchesUseCase(rule, useCase))
            {
                eligible.add(rule);
            }
        }
        return eligible;
    }


    /**
     * Executes each anchor-eligible study rule exactly once against a synthetic one-row anchor
     * table standing in for the study.
     *
     * <p>
     * The anchor carries no columns — by construction these rules read nothing about the dataset
     * under evaluation — but the real {@link DatasetResolver} is passed through, so
     * {@code ds_exists} and friends see the true study inventory. Because the pass sits outside the
     * per-dataset loop it also fires when the study contains no analysable datasets at all, which
     * is precisely when "the DM dataset is missing" most needs saying.
     * </p>
     *
     * @param anchorRules
     *            the rules classified as anchor-eligible
     * @param resolver
     *            resolver spanning the study's target + reference datasets
     * @return one result per rule, ready to be reported under the {@code STUDY} pseudo-domain
     */
    private List<StudyRuleResult> runStudyAnchorPass(List<Rule> anchorRules,
            DatasetResolver resolver, Set<String> reported)
    {
        if (anchorRules.isEmpty())
        {
            return List.of();
        }
        IDataTable anchor = net.cumba.datatable.view.OverlayDataTable.empty(STUDY_DATASET,
                "Study-level check", 1);
        List<StudyRuleResult> executed = new ArrayList<>(anchorRules.size());
        for (Rule rule : anchorRules)
        {
            // domainPrefix is null: `--` substitution is a per-dataset notion and an anchor-
            // eligible rule carries no wildcard column by construction.
            // datasetClass is null too: the anchor stands in for the study, no dataset with a class
            RuleExecutionResult result = executeRule(rule, anchor, resolver, null, null, null, null,
                    STUDY_DATASET, null, reported);
            executed.add(new StudyRuleResult(rule, result));
        }
        // Supplying two rule packages that both carry a Core.Id (e.g. two SDTMIG versions of one
        // family) puts two distinct Rule objects with the same identity in the list, and the
        // study fact must still be reported once. Reduce with EXACTLY the collapse's rule —
        // group by effectiveId(), prefer the first non-skipped result — so the anchor path and
        // the per-dataset path cannot disagree on which duplicate represents the group. Picking a
        // different representative here (e.g. simply the first) would let a skipped copy mask a
        // firing one, losing a finding the fallback path reports.
        List<StudyRuleResult> out = pickRepresentatives(executed);
        LOGGER.log(Level.DEBUG,
                "Study-anchor pass executed {0} rule(s) once for the study, reported {1}.",
                executed.size(), out.size());
        return out;
    }


    /**
     * Study-sensitivity collapse — mirrors the Python reference engine's
     * {@code _collapse_to_study_result} ({@code rules_engine.py}). For every {@code Sensitivity=
     * Study} rule, gathers its per-dataset results across all datasets, removes them from the
     * per-dataset result lists, and returns one representative result per rule: the first
     * <em>non-skipped</em> result, or — when every dataset skipped it — the first result. The
     * caller re-adds each representative under the synthetic {@link #STUDY_DATASET} domain, so a
     * study rule produces exactly one finding for the whole study, carrying the representative's
     * messages / violations unchanged.
     *
     * <p>
     * Datasets keep their execution (insertion) order, so "first" is deterministic and matches
     * Python's iteration order over the per-dataset result dict. Rules are grouped by
     * {@link Rule#effectiveId()} — the {@code Core.Id} for file-loaded rules, the synthetic
     * {@code id} for generated ones. A rule carrying neither is left untouched (defensive: it
     * cannot be grouped, so it keeps its per-dataset results rather than silently collapsing with
     * unrelated rules).
     * </p>
     */
    private static List<StudyRuleResult> collapseStudyResults(List<DatasetResult> datasetResults)
    {
        Map<String, List<StudyRuleResult>> byRuleId = new LinkedHashMap<>();
        for (DatasetResult ds : datasetResults)
        {
            for (DatasetResult.RuleResultEntry e : ds.ruleResults)
            {
                String ruleId = studyRuleId(e.rule());
                if (ruleId != null)
                {
                    byRuleId.computeIfAbsent(ruleId, _ -> new ArrayList<>())
                            .add(new StudyRuleResult(e.rule(), e.result()));
                }
            }
            // Drop the study-rule entries from this dataset — they are re-emitted once, collapsed.
            ds.ruleResults.removeIf(e -> studyRuleId(e.rule()) != null);
        }
        List<StudyRuleResult> collapsed = new ArrayList<>(byRuleId.size());
        for (List<StudyRuleResult> candidates : byRuleId.values())
        {
            collapsed.add(representativeOf(candidates));
        }
        return collapsed;
    }


    /**
     * Groups results by {@link Rule#effectiveId()} and keeps one representative per group, using
     * the same rule as the collapse. Results carrying no identity cannot be grouped and are all
     * kept. Input order is preserved.
     */
    private static List<StudyRuleResult> pickRepresentatives(List<StudyRuleResult> results)
    {
        Map<String, List<StudyRuleResult>> byRuleId = new LinkedHashMap<>();
        List<StudyRuleResult> unidentified = new ArrayList<>();
        for (StudyRuleResult r : results)
        {
            String id = r.rule().effectiveId();
            if (id == null)
            {
                unidentified.add(r);
            }
            else
            {
                byRuleId.computeIfAbsent(id, _ -> new ArrayList<>()).add(r);
            }
        }
        if (byRuleId.size() + unidentified.size() == results.size())
        {
            // No duplicates — keep the caller's order exactly.
            return results;
        }
        List<StudyRuleResult> out = new ArrayList<>(byRuleId.size() + unidentified.size());
        for (List<StudyRuleResult> candidates : byRuleId.values())
        {
            out.add(representativeOf(candidates));
        }
        out.addAll(unidentified);
        return out;
    }


    /**
     * The representative of a study rule's results: the first <em>non-skipped</em> result, or the
     * first result when every one was skipped. Shared by the study-anchor pass and the
     * cross-dataset collapse so the two paths always agree.
     */
    private static StudyRuleResult representativeOf(List<StudyRuleResult> candidates)
    {
        for (StudyRuleResult c : candidates)
        {
            if (!c.result().isSkipped())
            {
                return c;
            }
        }
        return candidates.get(0);
    }


    /**
     * The cross-dataset-stable grouping id for a {@code Sensitivity=Study} rule, or {@code null}
     * when the rule is not study-sensitivity (or carries no id and therefore cannot be grouped).
     */
    private static @Nullable String studyRuleId(Rule rule)
    {
        return rule.getSensitivity() == Sensitivity.STUDY ? rule.effectiveId() : null;
    }

    /**
     * One study rule's representative result. Deliberately carries no source file: the finding is
     * reported against the synthetic {@link #STUDY_DATASET} domain with no file name, so the
     * dataset that happened to produce the representative never leaks into the report.
     */
    private record StudyRuleResult(Rule rule, RuleExecutionResult result)
    {
    }

    /**
     * Per-domain execution stats from the most recent {@link #validate()} (empty before it runs).
     */
    public List<DatasetExecutionSummary> getExecutionSummaries()
    {
        // Defensive copy; the stored value is already immutable so this is effectively free.
        return List.copyOf(executionSummaries);
    }


    /**
     * Generated (expanded) rules that ran, keyed by their expanded CORE id (e.g.
     * {@code CG0001-AGE}). Empty before {@link #validate()} runs or when no rules were generated.
     * Defensive copy.
     */
    public Map<String, Rule> getGeneratedRules()
    {
        return new LinkedHashMap<>(generatedRules);
    }


    /**
     * CORE ids of SDTM {@code --}-prefix expansions seen during the most recent
     * {@link #validate()}. The report writer bundles exactly these ids across datasets in
     * {@code Issue_Summary}. Empty before {@code validate()} runs or when no {@code --} rule was
     * expanded. Defensive copy.
     */
    public Set<String> getSdtmPrefixExpandedIds()
    {
        return Set.copyOf(sdtmPrefixExpandedIds);
    }


    /**
     * Assembles the per-domain {@link DatasetExecutionSummary} list from the validated dataset
     * results and the built report: {@code rulesExecuted} counts non-skipped, non-error rule
     * outcomes; errors collect ERROR-status rules plus any dataset load failure; {@code rulesTotal}
     * is the run's selected rule count; findings are read back from the report's per-domain member.
     *
     * <p>
     * {@code Sensitivity=Study} rules were collapsed out of the per-dataset {@code ruleResults} (so
     * they appear on no dataset row); a single synthetic {@code STUDY} summary row is appended so
     * each study rule is still accounted for exactly once — mirroring the Python reference engine,
     * which retains the collapsed result under the {@code "study"} key in its rules-execution
     * report.
     * </p>
     */
    private List<DatasetExecutionSummary> buildExecutionSummaries(List<DatasetResult> results,
            List<StudyRuleResult> studyResults, ValidationReport report)
    {
        int total = rules.size();
        List<DatasetExecutionSummary> out = new ArrayList<>(results.size() + 1);
        for (DatasetResult r : results)
        {
            int executed = 0;
            List<DatasetExecutionSummary.RuleError> errors = new ArrayList<>();
            List<DatasetExecutionSummary.RuleExecution> ruleExecutions = new ArrayList<>();
            for (DatasetResult.RuleResultEntry e : r.ruleResults)
            {
                RuleExecutionResult res = e.result();
                String status = res.isSkipped() ? "SKIPPED" : res.isError() ? "ERROR" : "EXECUTED";
                // why the rule was not executed, or which level of an EXECUTED rule was skipped
                // (PACK I review fold M1 of E4); null for a plain execution
                String reason = res.getStatusMessage();
                // RV-15 / RD-6: whether the findings cap cut this rule x data set, so a consumer
                // never reads a finding the cap withheld as fixed (logIfTruncated still logs it)
                ruleExecutions.add(new DatasetExecutionSummary.RuleExecution(coreIdOf(e.rule()),
                        e.rule().effectiveId(), status, res.getViolationCount(),
                        res.getRuntimeMillis(), expandedVariableOf(e.rule()), reason,
                        e.rule().getDescription(), executabilityOf(e.rule()), res.isTruncated()));
                if (expandedVariableOf(e.rule()) != null)
                {
                    // A generated (expanded) rule that actually ran — keep the synthetic instance
                    // so
                    // it can be surfaced as the "expanded" rule definition. First write wins.
                    generatedRules.putIfAbsent(coreIdOf(e.rule()), e.rule());
                }
                if (res.isSkipped())
                {
                    continue;
                }
                if (res.isError())
                {
                    errors.add(new DatasetExecutionSummary.RuleError(coreIdOf(e.rule()),
                            res.getStatusMessage()));
                }
                else
                {
                    executed++;
                }
            }
            // Source rules dropped before generation because their scope did not match this dataset
            // (domain / class / variables) are surfaced as SKIPPED outcomes, so every selected rule
            // is accounted for per domain.
            for (SkippedSourceRule s : r.skippedSourceRules)
            {
                ruleExecutions.add(new DatasetExecutionSummary.RuleExecution(coreIdOf(s.rule()),
                        s.rule().effectiveId(), "SKIPPED", 0, -1, expandedVariableOf(s.rule()),
                        s.reason(), s.rule().getDescription(), executabilityOf(s.rule()), false));
            }
            for (String loadError : r.loadErrors)
            {
                errors.add(new DatasetExecutionSummary.RuleError(
                        ValidationReportBuilder.DATASET_LOAD_ERROR_RULE_ID, loadError));
            }
            out.add(new DatasetExecutionSummary(r.domain, r.fileName, executed, total,
                    findingsCountFor(report, r.domain, r.fileName), r.runtimeMillis, errors,
                    ruleExecutions, r.formerCoverage));
        }
        appendStudySummary(out, studyResults, total, report);
        return List.copyOf(out);
    }


    /**
     * Appends the single synthetic {@code STUDY} {@link DatasetExecutionSummary} carrying one
     * {@link DatasetExecutionSummary.RuleExecution} per collapsed study rule, so a
     * {@code Sensitivity=Study} rule — collapsed out of every dataset's {@code ruleResults} — is
     * still accounted for exactly once in the execution log. A define.xml that did not parse (W2
     * DP1b, {@code CUMBA-DEFINE-PARSE}) is accounted for on the same row, as a load error is on its
     * dataset's row. No row is appended when there are no study rules <em>and</em> no define parse
     * error.
     */
    private void appendStudySummary(List<DatasetExecutionSummary> out,
            List<StudyRuleResult> studyResults, int total, ValidationReport report)
    {
        if (studyResults.isEmpty() && defineParseError == null)
        {
            return;
        }
        int executed = 0;
        long runtimeMillis = 0L;
        List<DatasetExecutionSummary.RuleError> errors = new ArrayList<>();
        if (defineParseError != null)
        {
            // W2 DP1b: accounted for on the STUDY row, as a load error is on its dataset's row
            errors.add(new DatasetExecutionSummary.RuleError(
                    ValidationReportBuilder.DEFINE_PARSE_ERROR_RULE_ID, defineParseError));
        }
        List<DatasetExecutionSummary.RuleExecution> ruleExecutions = new ArrayList<>();
        for (StudyRuleResult sr : studyResults)
        {
            Rule rule = sr.rule();
            RuleExecutionResult res = sr.result();
            String status = res.isSkipped() ? "SKIPPED" : res.isError() ? "ERROR" : "EXECUTED";
            // why the rule was not executed, or which level of an EXECUTED rule was skipped
            // (PACK I review fold M1 of E4); null for a plain execution
            String reason = res.getStatusMessage();
            runtimeMillis += Math.max(0L, res.getRuntimeMillis());
            ruleExecutions.add(new DatasetExecutionSummary.RuleExecution(coreIdOf(rule),
                    rule.effectiveId(), status, res.getViolationCount(), res.getRuntimeMillis(),
                    expandedVariableOf(rule), reason, rule.getDescription(), executabilityOf(rule),
                    res.isTruncated()));
            if (res.isSkipped())
            {
                continue;
            }
            if (res.isError())
            {
                errors.add(new DatasetExecutionSummary.RuleError(coreIdOf(rule),
                        res.getStatusMessage()));
            }
            else
            {
                executed++;
            }
        }
        // A synthetic study-level row: not tied to a source file. Its runtime is the sum of the
        // collapsed rules' own execution times — a real, non-negative number, so the `-1`
        // "not measured" sentinel never reaches the runtime CSV for a row that did execute.
        // Findings are the collapsed STUDY-labelled members produced by validate().
        out.add(new DatasetExecutionSummary(STUDY_DATASET, null, executed, total,
                studyFindingsCount(report), runtimeMillis, errors, ruleExecutions));
    }


    /**
     * Total findings across every {@code STUDY}-labelled report member (collapsed study findings).
     */
    private static int studyFindingsCount(ValidationReport report)
    {
        int count = 0;
        for (ValidationReportMember m : report.getMembers())
        {
            if (STUDY_DATASET.equalsIgnoreCase(m.getDomain()))
            {
                count += m.getFindingsCount();
            }
        }
        return count;
    }


    /**
     * The variable a generated (expanded) rule was produced for: the segment after the last
     * {@code -} of the expanded CORE id (e.g. {@code CG0001-AGE} → {@code AGE}). Returns
     * {@code null} for non-generated rules — plain CORE ids (e.g. {@code CDISC-AD0001}) also
     * contain hyphens, so the split is only meaningful when the rule carries the
     * {@code "Generated"} status marker. CDISC variable names are hyphen-free, so the last-hyphen
     * split is unambiguous.
     */
    private static @Nullable String expandedVariableOf(Rule rule)
    {
        RuleCore core = rule.getCore();
        if (core == null || !"Generated".equals(core.getStatus()) || core.getId() == null)
        {
            return null;
        }
        String id = core.getId();
        int dash = id.lastIndexOf('-');
        return dash >= 0 && dash < id.length() - 1 ? id.substring(dash + 1) : null;
    }


    private static int findingsCountFor(ValidationReport report, String domain,
            @Nullable String fileName)
    {
        // the one caller passes a DatasetResult domain, which Builder.targetDataset
        // requireNonNull's (CJ-2 C126: the null arm and the over-wide @Nullable are gone)
        int count = 0;
        for (ValidationReportMember m : report.getMembers())
        {
            boolean sameDomain = domain.equalsIgnoreCase(m.getDomain());
            boolean sameFile = Objects.equals(fileName, m.getFileName());
            if (sameDomain && sameFile)
            {
                count += m.getFindingsCount();
            }
        }
        return count;
    }


    private static @Nullable String coreIdOf(Rule rule)
    {
        return rule.effectiveId();
    }


    /**
     * The rule's declared executability in title-case display form (e.g.
     * {@code "Fully Executable"}), or {@code null} when the rule (or its executability) is absent.
     * Uses the {@code @JsonValue} title-case form, not the lower-cased Python report form.
     */
    private static @Nullable String executabilityOf(Rule rule)
    {
        Executability e = rule != null ? rule.getExecutability() : null;
        return e != null ? e.getJsonValue() : null;
    }


    /**
     * {@code PLAN-feature-engine-language} EL7-ADS: the run's coverage — the bare presence rules'
     * datasets ({@link #presenceReportedDatasets}) plus each dataset a conditional presence rule
     * ({@link AbsentDatasetSkip#conditionalPresenceDataset}) of the run's use case reports here:
     * the rule is executed once, where the run's own passes execute it ({@link #reporterRun}: the
     * first matching TARGET dataset of its scope, or the study anchor when the anchor pass runs
     * it), and covers its dataset iff it fires — the absence is then reported by it, so its
     * dependants' skip is justified; otherwise they are not skipped. A rule the run's passes never
     * execute (no target dataset of its scope, review A MED-2) covers nothing.
     */
    private Set<String> withConditionalReporters(DatasetResolver resolver)
    {
        Set<String> covered = new java.util.TreeSet<>(presenceReportedDatasets);
        for (Rule rule : ScopeMatcher.rulesInUseCase(rules, useCase))
        {
            String dataset = AbsentDatasetSkip.conditionalPresenceDataset(rule);
            if (dataset == null || covered.contains(dataset))
            {
                continue;
            }
            ReporterRun run = reporterRun(rule, resolver);
            if (run == null)
            {
                continue;
            }
            // straight to the runner, not executeRule: this decides coverage, it is no execution
            // of the run — no runtime listener may see it (the rule runs again in its own pass,
            // where its finding is reported); a failure only withholds the coverage
            RuleExecutionResult result;
            try
            {
                result = RuleRunner.execute(run.rule(), run.table(), resolver, run.domainPrefix(),
                        provider, null, defineProvider, maxErrorsPerRule, null, dictionaryProvider,
                        vlmResolver, definePresence, presenceReportedDatasets,
                        crossStandardDatasets, severityThreshold, findingKeyMode,
                        collectedDateTokens, run.datasetClass());
            }
            catch (RuntimeException e)
            {
                LOGGER.log(Level.DEBUG, "EL7-ADS: {0} could not decide its coverage: {1}",
                        rule.effectiveId(), e.toString());
                continue;
            }
            if (result.getStatus() == RuleExecutionStatus.EXECUTED
                    && !result.getViolations().isEmpty())
            {
                covered.add(dataset);
                LOGGER.log(Level.DEBUG,
                        "EL7-ADS: {0} reports the absence of {1} on this run — its dependants are"
                                + " silenced (SKIPPED) rather than flooded",
                        rule.effectiveId(), dataset);
            }
        }
        return covered.size() == presenceReportedDatasets.size() ? presenceReportedDatasets
                : Set.copyOf(covered);
    }

    /**
     * Where a conditional presence rule's coverage run executes ({@link #reporterRun}), with the
     * dataset class its scope was matched against (read by {@code ds_class("DATA")}).
     */
    private record ReporterRun(Rule rule, IDataTable table, @Nullable String domainPrefix,
            @Nullable String datasetClass)
    {
    }

    /** The rule and its scope variants ({@code Rule.getScopeVariants()}), in load order. */
    private static List<Rule> withScopeVariants(Rule aRule)
    {
        if (aRule.getScopeVariants().isEmpty())
        {
            return List.of(aRule);
        }
        List<Rule> all = new ArrayList<>(1 + aRule.getScopeVariants().size());
        all.add(aRule);
        all.addAll(aRule.getScopeVariants());
        return all;
    }


    /**
     * Whether the rule's domain scope admits the member name, or — for a rule the run loaded with a
     * {@code Scope} per package ({@code Rule.getScopeVariants()}, MD-22) — any variant's does: the
     * generator runs the variant whose scope admits the dataset, so the coverage must try it too.
     */
    private static boolean domainAdmitsAnyVariant(Rule aRule, String aMember)
    {
        if (ScopeMatcher.describeDomainMismatch(aRule, aMember, null) == null)
        {
            return true;
        }
        for (Rule variant : aRule.getScopeVariants())
        {
            if (ScopeMatcher.describeDomainMismatch(variant, aMember, null) == null)
            {
                return true;
            }
        }
        return false;
    }


    /**
     * Where the run's OWN passes execute a conditional presence rule, or {@code null} when they do
     * not execute it at all (engine-language terminal review A MED-2): the coverage decision must
     * judge the rule where it reports, or the dependants of its dataset are SKIPPED citing a
     * finding that never exists — {@code CDISC-CG0407} ({@code Include: [TA]}, every SDTMIG
     * package) on a {@code --dataset AE} run with TA as a reference dataset fired in the coverage
     * run, while the main pass, over the TARGET datasets only, never ran it.
     * <ul>
     * <li>A rule the anchor pass runs ({@link #anchorEligibleRules}: anchor eligible, the pass on)
     * runs on the study anchor, with that pass's {@code null} domain prefix (L6: it used to pass
     * {@code "STUDY"}).</li>
     * <li>Every other rule runs on the first TARGET dataset, in the main pass's order, that the
     * main pass runs it on: the dataset's member name passes the main pass's own domain matcher
     * ({@link ScopeMatcher#describeDomainMismatch}: {@code ALL} and {@code NONE} exactly as there,
     * globs, {@code /regex/}, {@code --} tokens), and the main pass's generator
     * ({@link DatasetRuleResolver}: domain, class, use case, the rule's other scope facets) hands
     * that pass the rule — which then runs as the rule the generator made (its expansion), under
     * the domain prefix that pass uses (L6: the ALL test used to be its own, case-blind and
     * untrimmed beside the matcher's exact sentinel). A split member whose name alone misses the
     * scope ({@code LBHE} under {@code Include: [LB]}) is not tried: the coverage is withheld and
     * the dependants judge the absence themselves, never skipped without a finding.</li>
     * </ul>
     */
    private @Nullable ReporterRun reporterRun(Rule rule, DatasetResolver resolver)
    {
        if (studyAnchorPassEnabled() && StudyRuleClassifier.isAnchorEligible(rule))
        {
            return new ReporterRun(rule, net.cumba.datatable.view.OverlayDataTable
                    .empty(STUDY_DATASET, "Study-level check", 1), null, null);
        }
        for (Dataset target : targetDatasets)
        {
            if (!domainAdmitsAnyVariant(rule, target.domain()))
            {
                continue;
            }
            IDataTable table = resolver.resolve(target.domain());
            if (table == null)
            {
                continue;
            }
            String cdiscDomain = net.cumba.corej.core.metadata.CdiscDomainResolver
                    .cdiscDomainOf(table, resolver);
            DatasetRuleResolver generator = new DatasetRuleResolver(provider);
            generator.setStaticRules(List.of(rule));
            generator.setDatasetResolver(resolver);
            generator.setDomainName(cdiscDomain);
            generator.setUseCase(useCase);
            String className = classNameFor(table.getMetaData().getName(), cdiscDomain, table,
                    resolver);
            if (className != null)
            {
                generator.setClassName(className);
            }
            List<Rule> generated;
            try
            {
                generated = generator.generate(table).getRules();
            }
            catch (RuntimeException e)
            {
                // the main pass records a generation failure as a load error and runs nothing
                LOGGER.log(Level.DEBUG, "EL7-ADS: {0} could not be generated for {1}: {2}",
                        rule.effectiveId(), target.domain(), e.toString());
                continue;
            }
            if (!generated.isEmpty())
            {
                return new ReporterRun(generated.get(0), table, cdiscDomain, className);
            }
        }
        return null;
    }


    /** Package-private for {@code LibraryValidatorDatasetOrderTest} (the inventory order, §2.2). */
    DatasetResolver buildResolver()
    {
        Map<String, Supplier<IDataTable>> mutable = new LinkedHashMap<>();
        // Target datasets take precedence — they represent the study under test.
        for (Dataset d : targetDatasets)
        {
            Supplier<IDataTable> raw = d.tableSupplier;
            mutable.put(d.domain.toUpperCase(java.util.Locale.ROOT), raw);
        }
        // Reference datasets fill in for cross-reference checks.
        for (Map.Entry<String, Supplier<IDataTable>> e : referenceDatasets.entrySet())
        {
            Supplier<IDataTable> raw = e.getValue();
            mutable.putIfAbsent(e.getKey().toUpperCase(java.util.Locale.ROOT), raw);
        }
        // Freeze the lookup map before publishing it to the resolver: it is never written after
        // this line, and the resolver reaches the rule threads through the executor's submission
        // (a happens-before edge), so concurrent reads never observe partial state; the suppliers
        // it forwards to are documented to memoise (DatasetEntry, CdiscValidate.memoised — both
        // thread-safe). ⚠ An unmodifiable VIEW, not Map.copyOf: the inventory
        // (availableDatasets()) is iterated in order by dataset_names(), the broadcast lists and
        // availableDomains(), and Map.copyOf randomises that order per JVM
        // (PLAN-corej-memory-footprint §2.2, review M5) — this keeps insertion order.
        Map<String, Supplier<IDataTable>> lookup = java.util.Collections.unmodifiableMap(mutable);
        Set<String> inventory = lookup.keySet();
        // PLAN-bugfix-engine-leftovers EB2 (EB-Q2 (c)): the attached Define declares the domain of
        // a zero-row / DOMAIN-less split member (DatasetResolver.WithInventory.declaredDomainOf)
        return DatasetResolver.WithInventory.withDeclaredDomains(new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String name)
            {
                if (name == null)
                {
                    return null;
                }
                Supplier<IDataTable> s = lookup.get(name.toUpperCase(java.util.Locale.ROOT));
                return s != null ? s.get() : null;
            }


            @Override
            public Set<String> availableDatasets()
            {
                return inventory;
            }
        }, defineProvider);
    }


    /**
     * Validates a single dataset — generates rules, executes them, and collects results into a
     * thread-local {@link DatasetResult}. No shared mutable state is touched, making this safe for
     * concurrent invocation.
     *
     * @param aDataset
     *            the dataset to validate
     * @param aResolver
     *            the dataset resolver
     * @param aSharedIndex
     *            shared join index cache for cross-dataset index reuse (thread-safe)
     */
    private DatasetResult validateDataset(Dataset aDataset, DatasetResolver aResolver,
            net.cumba.corej.core.exec.JoinCache.SharedIndexCache aSharedIndex,
            List<Rule> aDatasetRules,
            net.cumba.corej.core.exec.ExpressionResultCache.Budget aBudget, Set<String> aReported)
    {
        long startDs = System.currentTimeMillis();
        String domain = aDataset.domain;
        String fileName = aDataset.fileName;

        DatasetResult dsResult = new DatasetResult(domain, fileName);

        // First access on this dataset's per-thread context — triggers the lazy load if the
        // caller registered the dataset via the Supplier overload. Subsequent accesses to the
        // same supplier (e.g. from rules that reference the dataset domain via the resolver)
        // hit the supplier's memoised cache cheaply.
        // If the supplier throws (e.g. the source file was deleted or is corrupt), record a
        // dataset-level warning and skip — the rest of the run still proceeds. Mirrors the
        // existing rule-generation-failure handling below.
        IDataTable table;
        try
        {
            // tableSupplier is Supplier<IDataTable> (non-null element under @NullMarked), so its
            // get() is non-null. Capture the invariant explicitly for NullAway.
            table = Objects.requireNonNull(aDataset.tableSupplier.get(),
                    "tableSupplier produced a non-null table");
        }
        catch (RuntimeException e)
        {
            dsResult.addLoadError(
                    "Dataset '" + domain + "' could not be opened as a table: " + e.getMessage());
            dsResult.runtimeMillis = System.currentTimeMillis() - startDs;
            return dsResult;
        }

        // Fix #59: extract the CDISC domain code from the loaded table (DOMAIN-column-first
        // with unsplit-name fallback). The caller-supplied {@code aDataset.domain} is the
        // library member name (e.g. {@code LBHE}); the CDISC code (e.g. {@code LB}) is what
        // class lookups, rule scope matching, and `--` substitution need. The member name
        // stays authoritative for the report-side {@code DatasetResult.domain} and runtime
        // listener events constructed below.
        // EB2 / review RB2 L4: with the run's resolver, so a member that names no domain itself
        // (no / a blank DOMAIN column, zero rows) runs under the domain its Define declares — the
        // presence readers (ds_exists, joins, study_domains) already read that declaration, and
        // presence and execution scope must agree
        String cdiscDomain = net.cumba.corej.core.metadata.CdiscDomainResolver.cdiscDomainOf(table,
                aResolver);
        String memberName = table.getMetaData().getName();

        // Fix #60: resolve the class via the 3-tier resolver (Define-XML / product reverse-walk /
        // custom-domain sniffer). The previous metadata-only path missed product and sniffer
        // fallbacks, so QS / LB-style datasets without explicit className metadata had every
        // class-scoped rule skipped under the strict-on-null behaviour from Fix #41.
        // EG-CG-W5S-1: computed ONCE per dataset — the generator matches Scope.Classes against it
        // and every rule execution below hands it to RuleRunner, where ds_class("DATA") reads it.
        String className = classNameFor(memberName, cdiscDomain, table, aResolver);

        // Created fresh per dataset — no shared state.
        // ⚑ There is no category set to pass any more. "No rule may fire unless it is in a package
        // the user selected" (Fix #366) used to be enforced here, by handing the generator only the
        // two non-generator categories; since PLAN-remove-rule-generator.md deleted the in-Java
        // generators it is enforced structurally — no code path can mint a rule at all.
        DatasetRuleResolver generator = new DatasetRuleResolver(provider);
        generator.setStaticRules(aDatasetRules);
        generator.setDatasetResolver(aResolver);
        generator.setDomainName(cdiscDomain);
        generator.setUseCase(useCase);
        if (className != null)
        {
            generator.setClassName(className);
        }

        GeneratedRulePackage pkg;
        try
        {
            pkg = generator.generate(table);
        }
        catch (RuntimeException e)
        {
            // If rule generation itself fails, no rules can run against this dataset. Record it
            // on the same per-dataset error channel as the table-open failure above, so the
            // dataset carries a visible ERROR finding and a non-empty errors list in its
            // DatasetExecutionSummary — never a clean "0 findings, 0 errors" row for a dataset
            // on which nothing executed.
            dsResult.addLoadError("Rule generation failed for " + domain + ": " + e.getMessage());
            dsResult.runtimeMillis = System.currentTimeMillis() - startDs;
            return dsResult;
        }
        // Record source rules that did not match this dataset's scope (domain / class / variables)
        // so they appear as SKIPPED outcomes for the dataset rather than vanishing.
        dsResult.skippedSourceRules.addAll(pkg.getSkippedSourceRules());
        dsResult.formerCoverage.putAll(pkg.getFormerCoverage());

        // Track the bare CORE ids of SDTM `--`-prefix expansions so the report writer can bundle
        // their per-domain rows back into one Issue_Summary row (the marker used to be the
        // GEN-EXP-<domain>- prefix; the id is now bare, so the category is the signal instead).
        for (GeneratedRuleInfo info : pkg.getReport().getGeneratedRules())
        {
            if (info.category() == RuleCategory.SDTM_PREFIX_EXPANSION && info.ruleId() != null)
            {
                sdtmPrefixExpandedIds.add(info.ruleId());
            }
        }

        // Fix #59 completion: the execution-time `--` substitution prefix must be the CDISC domain
        // code (the dataset-name prefix DatasetIdentity.resolveWildcard and RuleSpecialiser
        // apply, and EvaluationContext's domain prefix), NOT the member name truncated to two
        // characters. The old `prefixOf(domain)` returned "SU" for a SUPP dataset like "SUPPLB", so
        // an operation with `domain: "SUPP--"` was rewritten to "SUPPSU" (the SUPP-aware branch of
        // DatasetIdentity.resolveWildcard only fires for a prefix starting with "SUPP"/"SQAP" of
        // length > 4). resolve("SUPPSU") then missed and the operation result was absent.
        // cdiscDomain ("SUPPLB" here) feeds the SUPP-aware branch correctly, yielding "SUPPLB".
        String domainPrefix = cdiscDomain;

        // Per-dataset join cache — the merged evaluation views, one per merge signature, shared by
        // the rules of this dataset (e.g., all rules joining DM by [STUDYID, USUBJID] read one
        // view and its row maps).
        net.cumba.corej.core.exec.JoinCache joinCache = new net.cumba.corej.core.exec.JoinCache(
                aSharedIndex, mergeStandard);

        // Per-dataset expression-result cache — reuses pure leaf results across the rules of this
        // dataset (PLAN-dataset-expression-cache.md). Strictly per-dataset (keyed on table
        // instance identity); never shared across datasets. Null when disabled via the
        // kill-switch, which is behaviour-identical to the pre-cache engine.
        // PLAN-corej-memory-footprint §2.3 (sink B): soft, budgeted and single-flight — the GC may
        // clear any entry under heap pressure and the next request recomputes it.
        net.cumba.corej.core.exec.@Nullable ExpressionResultCache exprCache = EXPR_CACHE_DISABLED
                ? null
                : net.cumba.corej.core.exec.ExpressionResultCache.soft(aBudget);
        // PLAN-corej-memory-footprint-followups unit 5a: the grouping instrument, on at FINE only
        net.cumba.corej.core.exec.group.@Nullable GroupingCounters grouping = LOGGER.isLoggable(
                Level.DEBUG) ? new net.cumba.corej.core.exec.group.GroupingCounters() : null;

        List<Rule> generatedRules = pkg.getRules();

        // One execution per rule, in the package's own order, so the sequence drained into
        // dsResult matches generatedRules iteration order — keeping report parity.
        //
        // ⚑ The cohort runner that used to sit here is retired (PLAN-retire-cohort-runner.md). It
        // evaluated same-shape rules in one shared row pass, which it achieved by re-implementing
        // the engine's per-row equality predicate by hand; measurement showed that replica was
        // never reached, and that no cohort of two or more members formed on a real study at all
        // (7 419 rule executions, 7 419 singleton groups). Its two demotion predicates went with
        // it — Fix #222's absent-dataset suppression and Plan C §3.4's severity threshold existed
        // only to keep a rule OUT of the shared pass, and RuleRunner.execute, now the only path a
        // rule can take, owns both decisions itself.
        if (ruleThreads <= 1 || generatedRules.size() < 2)
        {
            // Sequential path — zero fan-out.
            try (var _ = net.cumba.corej.core.exec.group.GroupingCounters.bind(grouping))
            {
                for (Rule rule : generatedRules)
                {
                    RuleExecutionResult result = executeRule(rule, table, aResolver, domainPrefix,
                            className, joinCache, exprCache, domain, fileName, aReported);
                    dsResult.addRuleResult(rule, result);
                }
            }
        }
        else
        {
            // Parallel path — one task per rule (the rule is the unit of work).
            RuleExecutionResult[] slots = executeRulesInParallel(generatedRules,
                    new RuleRunCtx(table, aResolver, domainPrefix, className, joinCache, exprCache,
                            domain, fileName, grouping, aReported));
            for (int i = 0; i < generatedRules.size(); i++)
            {
                dsResult.addRuleResult(generatedRules.get(i), slots[i]);
            }
        }

        if (exprCache != null)
        {
            LOGGER.log(Level.DEBUG,
                    "Dataset {0}: expression cache held {1} distinct pure leaf result(s); {2}.",
                    domain, exprCache.size(), exprCache.counters());
            // the dataset is done: its entries leave the run's budget
            exprCache.release();
        }
        if (grouping != null)
        {
            LOGGER.log(Level.DEBUG, "Dataset {0}: grouping {1}.", domain, grouping.summary());
        }

        // Fire the runtime listener for every input rule that the generator filtered out by
        // scope. The runtime report becomes a complete audit: one entry per (input rule × dataset)
        // tuple, executed or otherwise.
        //
        // ⚠ Corrected 2026-09-10: the sentence here used to claim "statusMessage carries the skip
        // reason for diagnostics". RuntimeEntry HAS no statusMessage — it never did — so a reader
        // chasing a SKIPPED entry's reason through this listener finds nothing. The reason is not
        // lost: it travels on the per-dataset channel as DatasetExecutionSummary.RuleExecution's
        // `reason` (built from SkippedSourceRule.reason() a few hundred lines above), which is what
        // the report actually renders. Only this diagnostics hook is reason-less, and widening the
        // record is a public-API change that is not this plan's to make.
        if (runtimeListener != null && !pkg.getSkippedSourceRules().isEmpty())
        {
            for (SkippedSourceRule skipped : pkg.getSkippedSourceRules())
            {
                Rule rule = skipped.rule();
                runtimeListener.onRuleExecuted(new RuntimeEntry(domain, fileName,
                        table.getRowCount(), table.getColumnCount(), rule.effectiveId(), 0L,
                        RuleExecutionStatus.SKIPPED, 0));
            }
        }

        long endDs = System.currentTimeMillis();
        long rtDs = endDs - startDs;
        dsResult.runtimeMillis = rtDs;
        LOGGER.log(Level.DEBUG, "Validated data set {0} in {1}ms.", aDataset.domain, rtDs);
        return dsResult;
    }


    /**
     * Runs one rule against the primary table, returning its {@link RuleExecutionResult} and firing
     * the {@link RuntimeListener}. Pure of any shared writable state besides the (thread-safe)
     * listener — safe to call from any worker thread.
     */
    private RuleExecutionResult executeRule(Rule rule, IDataTable table, DatasetResolver resolver,
            @Nullable String domainPrefix, @Nullable String datasetClass,
            net.cumba.corej.core.exec.@Nullable JoinCache joinCache,
            net.cumba.corej.core.exec.@Nullable ExpressionResultCache exprCache, String domain,
            @Nullable String fileName, Set<String> reported)
    {
        LOGGER.log(Level.DEBUG, "Will execute rule {0} on {1}", rule.effectiveId(),
                table.getMetaData().getName());
        long start = System.currentTimeMillis();
        RuleExecutionResult result;
        try
        {
            result = RuleRunner.execute(rule, table, resolver, domainPrefix, provider, joinCache,
                    defineProvider, maxErrorsPerRule, exprCache, dictionaryProvider, vlmResolver,
                    definePresence, reported, crossStandardDatasets, severityThreshold,
                    findingKeyMode, collectedDateTokens, datasetClass);
        }
        catch (RuntimeException e)
        {
            String coreId = rule.effectiveId();
            String datasetName = table.getMetaData().getName();
            // Surface the failure (with its stack trace) to anything listening on the engine
            // logger — the REST live-log capture renders the trace. The synthetic ERROR result
            // below still carries the one-line message into the structured report. The
            // log(Level, String, Throwable) overload does no MessageFormat substitution, so the
            // message is built by concatenation.
            LOGGER.log(Level.ERROR, "Rule " + coreId + " failed on dataset " + datasetName + ": "
                    + e.getClass().getSimpleName() + ": " + e.getMessage(), e);
            // Unexpected exception — convert to a synthetic ERROR result so the finding still
            // makes it into the report.
            result = RuleExecutionResult.builder().ruleId(rule.effectiveId()).message("")
                    .violations(List.of()).totalRows(table.getRowCount())
                    .status(RuleExecutionStatus.ERROR)
                    .statusMessage(e.getClass().getSimpleName() + ": " + e.getMessage()).build();
        }
        long rt = System.currentTimeMillis() - start;
        result = result.toBuilder().runtimeMillis(rt).build();
        LOGGER.log(Level.DEBUG, "Executed rule {0} on {1} in {2}ms.", rule.effectiveId(),
                table.getMetaData().getName(), rt);
        logIfTruncated(rule, table.getMetaData().getName(), result);
        if (runtimeListener != null)
        {
            RuntimeEntry entry = new RuntimeEntry(domain, fileName, table.getRowCount(),
                    table.getColumnCount(), rule.effectiveId(), rt, result.getStatus(),
                    result.getViolationCount());
            runtimeListener.onRuleExecuted(entry);
            runtimeListener.onRuleResult(entry, result);
        }
        return result;
    }


    /**
     * Emits an INFO line when a rule's findings were capped below the true total (the per-rule
     * findings cap — see {@link net.cumba.corej.core.exec.EngineLimits}). Mirrors the Python
     * engine's "error limit reached" diagnostic so a truncated report is never silently partial.
     */
    private static void logIfTruncated(Rule rule, @Nullable String datasetName,
            RuleExecutionResult result)
    {
        if (result.isTruncated())
        {
            String coreId = rule.effectiveId();
            LOGGER.log(Level.INFO, "Rule {0}: findings capped at {1} of {2} on dataset {3} "
                    + "(raise corej.maxErrorsPerRule / MAX_ERRORS_PER_RULE, 0 = unlimited).",
                    coreId, result.getViolations().size(), result.getViolationCount(), datasetName);
        }
    }

    /**
     * Per-dataset runtime context threaded through rule execution. Bundles the fields that stay
     * constant for every rule within one dataset's validation pass (the dataset class among them,
     * computed once for the scope match); saves passing them one-by-one through the parallel path.
     */
    private record RuleRunCtx(IDataTable table, DatasetResolver resolver, String domainPrefix,
            @Nullable String datasetClass, net.cumba.corej.core.exec.JoinCache joinCache,
            net.cumba.corej.core.exec.@Nullable ExpressionResultCache exprCache, String domain,
            @Nullable String fileName,
            net.cumba.corej.core.exec.group.@Nullable GroupingCounters grouping,
            Set<String> reported)
    {
    }

    /**
     * Fans rule execution out across a fixed-size pool of platform threads, returning per-rule
     * results in submission order. The rule is the unit of work.
     * <p>
     * Platform (not virtual) threads: rule evaluation is CPU-bound (HashLookup probes against
     * in-heap data with no blocking I/O), so cache locality from a small fixed carrier set
     * outperforms virtual threads' scheduler hop. The pool is created and closed per dataset so
     * threads don't accumulate across the run.
     * <p>
     * ⚑ Fan-out is unchanged by the cohort runner's retirement: the grouper already returned a
     * length-1 group for every ineligible rule, so this pool was always fed mostly singletons. What
     * the retirement removed is co-iteration within a same-shape family, never parallelism
     * ({@code PLAN-retire-cohort-runner.md} §2).
     */
    private RuleExecutionResult[] executeRulesInParallel(List<Rule> generatedRules, RuleRunCtx ctx)
    {
        int n = Math.clamp(generatedRules.size(), 1, ruleThreads);
        RuleExecutionResult[] slots = new RuleExecutionResult[generatedRules.size()];

        // Build a rule -> slot index map once so each result lands in the right place.
        IdentityHashMap<Rule, Integer> slotByRule = new IdentityHashMap<>(generatedRules.size());
        for (int i = 0; i < generatedRules.size(); i++)
        {
            slotByRule.put(generatedRules.get(i), i);
        }

        try (ExecutorService pool = Executors.newFixedThreadPool(n,
                Thread.ofPlatform().name("cdisc-rule-" + ctx.domain()).daemon(true).factory()))
        {
            List<CompletableFuture<Boolean>> futures = new ArrayList<>(generatedRules.size());
            for (Rule rule : generatedRules)
            {
                final Rule finalRule = rule;
                futures.add(submit(pool, () ->
                {
                    runRuleIntoSlot(finalRule, ctx, slots, slotByRule);
                    return Boolean.TRUE;
                }));
            }
            joinAll(futures);
        }
        return slots;
    }


    /**
     * Worker body called from {@link #executeRulesInParallel}: executes one rule and stores its
     * result in the rule's assigned slot. Distinct rules write to disjoint slot indices, so the
     * slot array stays race-free.
     */
    private void runRuleIntoSlot(Rule rule, RuleRunCtx ctx, RuleExecutionResult[] slots,
            Map<Rule, Integer> slotByRule)
    {
        try (var _ = net.cumba.corej.core.exec.group.GroupingCounters.bind(ctx.grouping()))
        {
            slots[Objects.requireNonNull(slotByRule.get(rule))] = executeRule(rule, ctx.table(),
                    ctx.resolver(), ctx.domainPrefix(), ctx.datasetClass(), ctx.joinCache(),
                    ctx.exprCache(), ctx.domain(), ctx.fileName(), ctx.reported());
        }
    }


    /**
     * Fix #60: the dataset's observation class — {@link ScopeClassLadder#classOf}, the one ladder
     * the SDTM variable walks share ({@code PLAN-custom-domain-model-walk} S1), including the
     * {@code AP--} inheritance from the parent domain.
     */
    private @Nullable String classNameFor(@Nullable String aMemberName, String aCdiscDomain,
            IDataTable aTable, DatasetResolver aResolver)
    {
        return ScopeClassLadder.classOf(provider, aMemberName, aCdiscDomain, aTable, aResolver);
    }

    // ------------------------------------------------------------------
    // Builder
    // ------------------------------------------------------------------


    /**
     * Starts a fresh {@link Builder}. Only {@link Builder#provider(MetadataProvider)} is required;
     * every other setting has a default.
     *
     * @return a new, empty builder
     */
    public static Builder builder()
    {
        return new Builder();
    }

    // The staged builder leaves the required `provider` unset until build()/provider() is called —
    // a standard builder pattern NullAway's init check can't follow.
    /**
     * Fluent configuration of a {@link LibraryValidator} run: the metadata providers, the rules,
     * the target and reference datasets, and the execution settings. {@link #build()} requires a
     * {@link #provider(MetadataProvider) provider} and throws {@link NullPointerException} without
     * one; {@link #validate()} builds and runs in one step.
     */
    @SuppressWarnings("NullAway.Init")
    public static final class Builder
    {

        private MetadataProvider provider;

        private @Nullable MetadataProvider defineProvider;

        private @Nullable VlmResolver vlmResolver;

        private net.cumba.corej.core.exec.DefinePresence definePresence = net.cumba.corej.core.exec.DefinePresence.ABSENT;

        private @Nullable String defineParseError;

        private @Nullable RuntimeDictionaryProvider dictionaryProvider;

        private final List<Rule> rules = new ArrayList<>();

        private final Map<String, Dataset> targetDatasets = new LinkedHashMap<>();

        private final Map<String, Supplier<IDataTable>> referenceDatasets = new LinkedHashMap<>();

        private Set<String> crossStandardDatasets = Set.of();

        private net.cumba.datatable.merge.MergeStandard mergeStandard = net.cumba.datatable.merge.MergeStandard.UNKNOWN;

        private @Nullable String useCase;

        private boolean sequential;

        private int ruleThreads = 1;

        private net.cumba.corej.core.exec.ExpressionResultCache.@Nullable Budget exprCacheBudget;

        private @Nullable RuntimeListener runtimeListener;

        private @Nullable DatasetListener datasetListener;

        private UnaryOperator<Runnable> taskDecorator = UnaryOperator.identity();

        /**
         * Per-run findings-cap override; {@code null} uses the global {@code EngineLimits} config.
         */
        private @Nullable Integer maxErrorsPerRule;

        /** Per-run record-key mode; {@code null} follows {@code FindingKeyMode.configured()}. */
        private net.cumba.corej.core.exec.@Nullable FindingKeyMode findingKeyMode;

        /** Per-run unknown-part tokens of collected dates (DS-D13). */
        private net.cumba.corej.core.expr.eval.CollectedDateTokens collectedDateTokens = net.cumba.corej.core.expr.eval.CollectedDateTokens.DEFAULT;

        /** Per-run severity threshold; {@code null} uses the engine default ({@code Warning}). */
        private net.cumba.datatable.report.@Nullable Severity severityThreshold;

        private Builder()
        {
        }


        /** The metadata provider that the rule engine should consult. */
        public Builder provider(MetadataProvider aProvider)
        {
            provider = aProvider;
            return this;
        }


        /**
         * The sponsor Define-XML metadata provider (the "define" level), or {@code null} when no
         * Define-XML is present. Carried for the {@code define_*} operand family.
         */
        public Builder defineProvider(@Nullable MetadataProvider aDefineProvider)
        {
            defineProvider = aDefineProvider;
            return this;
        }


        /**
         * The per-record Define-XML value-level metadata resolver (VLM), or {@code null} when no
         * Define-XML value-level metadata is present. Carried for the {@code vlm_*} accessors.
         */
        public Builder vlmResolver(@Nullable VlmResolver aVlmResolver)
        {
            vlmResolver = aVlmResolver;
            return this;
        }


        /**
         * Runbook W1b DP1a: whether the run was given a Define-XML, and what became of it — the
         * fact {@code define_available()} answers. Defaults to {@code ABSENT}.
         */
        public Builder definePresence(net.cumba.corej.core.exec.DefinePresence aDefinePresence)
        {
            definePresence = aDefinePresence;
            return this;
        }


        /**
         * Runbook W2 DP1b ({@code PLAN-engine-gap-define-presence} Q2): the message of the run's
         * one study-level {@code CUMBA-DEFINE-PARSE} ERROR — given by the caller exactly on the
         * {@code UNPARSEABLE} arm of {@link #definePresence}, with the define metadata basis text —
         * or {@code null} (the default) for none.
         */
        public Builder defineParseError(@Nullable String aMessage)
        {
            defineParseError = aMessage;
            return this;
        }


        /**
         * T1 — the runtime external-dictionary provider (MedDRA / WHODrug / … value-maps), or
         * {@code null} when no dictionaries are supplied (dictionary rules then SKIP).
         */
        public Builder dictionaryProvider(@Nullable RuntimeDictionaryProvider aDictionaryProvider)
        {
            dictionaryProvider = aDictionaryProvider;
            return this;
        }


        /**
         * The rule package to run. Either this or {@link #rules(Collection)} must be called.
         */
        public Builder rules(RulePackage aPackage)
        {
            Objects.requireNonNull(aPackage, "rule package");
            rules.clear();
            Map<String, Rule> pkgRules = aPackage.getRules();
            if (pkgRules != null)
            {
                rules.addAll(pkgRules.values());
            }
            return this;
        }


        /** Explicit list of rules to run (alternative to {@link #rules(RulePackage)}). */
        public Builder rules(Collection<Rule> aRules)
        {
            Objects.requireNonNull(aRules, "rules");
            rules.clear();
            rules.addAll(aRules);
            return this;
        }


        /**
         * The standard the merged evaluation views read every {@code SUPP--} and {@code RELREC}
         * dataset under (T2 fold, H1) — the run's standard, mapped by
         * {@link net.cumba.datatable.merge.MergeStandard#ofStandardName}. Default {@code UNKNOWN}:
         * SEND is inferred from a {@code POOLID} column.
         *
         * @param aStandard
         *            the merge standard, never null
         * @return this builder
         */
        public Builder mergeStandard(net.cumba.datatable.merge.MergeStandard aStandard)
        {
            mergeStandard = Objects.requireNonNull(aStandard, "mergeStandard");
            return this;
        }


        /**
         * {@code Fix #218} — the run's <b>cross-standard coverage</b>: the dataset names belonging
         * to a CDISC standard this run does <b>not</b> validate
         * ({@code plans/done/PLAN-cross-standard-absence-skip.md}).
         *
         * <p>
         * On an ADaM-family run this is the companion SDTM domain catalogue, so a rule whose whole
         * Check depends on a <em>cross-standard</em> dataset that was not supplied to the run
         * reports {@code SKIPPED} instead of a vacuous PASS. Empty (the default) is
         * behaviour-identical to the pre-{@code Fix #218} engine, which is why every caller that
         * does not set it is unaffected.
         * </p>
         *
         * @param aDatasets
         *            dataset names; upper-cased and copied defensively
         * @return this builder
         */
        public Builder crossStandardDatasets(Collection<String> aDatasets)
        {
            Objects.requireNonNull(aDatasets, "crossStandardDatasets");
            Set<String> out = new LinkedHashSet<>();
            for (String name : aDatasets)
            {
                if (name != null && !name.isBlank())
                {
                    out.add(name.trim().toUpperCase(java.util.Locale.ROOT));
                }
            }
            crossStandardDatasets = Set.copyOf(out);
            return this;
        }


        /**
         * The run's use case (owner ruling X1, {@code PLAN-use-case-scope-filter}): a rule whose
         * {@code Scope.Use_Case} names only other use cases is not executed and is reported
         * {@code SKIPPED} per (rule × dataset) with the reason, exactly like a rule outside its
         * {@code Scope.Classes}. {@code null} or blank (the default) filters nothing.
         *
         * @param aUseCase
         *            the use-case code, e.g. {@code "INDH"}; normalised as every client boundary
         *            normalises it ({@link StudyValidationParams#normalizeUseCase}: stripped,
         *            upper-cased, blank read as none — runbook W2 fold, R5 A-note), so a direct
         *            caller's {@code "indh"} runs, skips and reports as {@code INDH}
         * @return this builder
         */
        public Builder useCase(@Nullable String aUseCase)
        {
            useCase = StudyValidationParams.normalizeUseCase(aUseCase);
            return this;
        }


        /**
         * Registers a dataset to validate. Targets are both iterated for rule execution and exposed
         * to the {@link DatasetResolver}.
         *
         * @param aDomain
         *            the dataset / domain name, e.g. {@code "DM"}
         * @param aFileName
         *            the source file name (used as <code>fileName</code> in the report)
         * @param aTable
         *            the loaded data table
         */
        public Builder targetDataset(String aDomain, @Nullable String aFileName, IDataTable aTable)
        {
            Objects.requireNonNull(aTable, "table");
            return targetDataset(aDomain, aFileName, () -> aTable);
        }


        /**
         * Registers a dataset to validate via a {@link Supplier}, deferring the resolution of the
         * {@link IDataTable} until the validator's per-dataset thread starts work. The supplier is
         * expected to memoise so repeated calls (e.g. via the {@link DatasetResolver}) return the
         * same instance cheaply.
         */
        public Builder targetDataset(String aDomain, @Nullable String aFileName,
                Supplier<IDataTable> aTableSupplier)
        {
            Objects.requireNonNull(aDomain, PARAM_DOMAIN);
            Objects.requireNonNull(aTableSupplier, PARAM_TABLE_SUPPLIER);
            targetDatasets.put(aDomain.toUpperCase(java.util.Locale.ROOT),
                    new Dataset(aDomain, aFileName, aTableSupplier));
            return this;
        }


        /**
         * Registers a reference dataset. References are visible to the {@link DatasetResolver} so
         * cross-dataset rules can look them up, but are <em>not</em> themselves iterated for
         * validation.
         */
        public Builder referenceDataset(String aDomain, IDataTable aTable)
        {
            Objects.requireNonNull(aTable, "table");
            return referenceDataset(aDomain, () -> aTable);
        }


        /**
         * Registers a reference dataset via a {@link Supplier}. The supplier is consulted only when
         * a rule actually resolves the domain — references that no rule consults are never loaded.
         */
        public Builder referenceDataset(String aDomain, Supplier<IDataTable> aTableSupplier)
        {
            Objects.requireNonNull(aDomain, PARAM_DOMAIN);
            Objects.requireNonNull(aTableSupplier, PARAM_TABLE_SUPPLIER);
            referenceDatasets.put(aDomain.toUpperCase(java.util.Locale.ROOT), aTableSupplier);
            return this;
        }


        /**
         * When {@code true}, datasets are validated one after the other on the calling thread
         * instead of in parallel virtual threads. Defaults to {@code false} (parallel).
         * <p>
         * Set this when profiling per-rule runtime, or when the caller intends to parallelise at a
         * different granularity (e.g. across rules within a single dataset).
         */
        public Builder sequential(boolean aSequential)
        {
            sequential = aSequential;
            return this;
        }


        /**
         * Per-run override of the per-rule findings cap. {@code null} (the default) uses the global
         * {@code corej.maxErrorsPerRule} / {@code MAX_ERRORS_PER_RULE} configuration; a value
         * {@code <= 0} means unlimited.
         *
         * @param aMaxErrorsPerRule
         *            the per-rule cap, or {@code null} to follow the global configuration
         * @return this builder
         */
        public Builder maxErrorsPerRule(@Nullable Integer aMaxErrorsPerRule)
        {
            maxErrorsPerRule = aMaxErrorsPerRule;
            return this;
        }


        /**
         * Per-run record-key enrichment mode (RD-27 of {@code PLAN-feature-finding-review-status}).
         * {@code null} (the default) follows the global {@code corej.findingKeys} /
         * {@code COREJ_FINDING_KEYS} configuration, read per rule execution; a mode given here wins
         * over it for this run only.
         *
         * @param aFindingKeyMode
         *            the run's mode, or {@code null} to follow the global configuration
         * @return this builder
         */
        public Builder findingKeyMode(
                net.cumba.corej.core.exec.@Nullable FindingKeyMode aFindingKeyMode)
        {
            findingKeyMode = aFindingKeyMode;
            return this;
        }


        /**
         * The run's unknown-part tokens of collected dates ({@code PLAN-corej-engine-cdash-dates-
         * scenarios} DS-D13); {@code null} restores the lenient defaults.
         *
         * @param aTokens
         *            the token sets, or {@code null}
         * @return this builder
         */
        public Builder collectedDateTokens(
                net.cumba.corej.core.expr.eval.@Nullable CollectedDateTokens aTokens)
        {
            collectedDateTokens = aTokens != null ? aTokens
                    : net.cumba.corej.core.expr.eval.CollectedDateTokens.DEFAULT;
            return this;
        }


        /**
         * The run's <b>severity threshold</b> (Plan C §3.4, ruling 4) — the weakest check level to
         * evaluate. Declared levels below it are not evaluated; a rule whose every declared level
         * is below it reports {@code SKIPPED} with that reason.
         *
         * @param aSeverityThreshold
         *            the weakest rung to evaluate, or {@code null} for the engine default
         *            ({@code Warning})
         * @return this builder
         */
        public Builder severityThreshold(
                net.cumba.datatable.report.@Nullable Severity aSeverityThreshold)
        {
            severityThreshold = aSeverityThreshold;
            return this;
        }


        /**
         * The run's expression-cache budget, instead of one sized from
         * {@code -Dcorej.exprCache.maxBytes} — package-private, the seam a test reads the budget's
         * evictions through (review RB7a M1).
         *
         * @param aBudget
         *            the budget
         * @return this builder
         */
        Builder exprCacheBudget(net.cumba.corej.core.exec.ExpressionResultCache.Budget aBudget)
        {
            exprCacheBudget = aBudget;
            return this;
        }


        /**
         * Sets the number of platform threads used to evaluate rules within a single dataset.
         * Defaults to {@code 1} (rules evaluated on the calling thread, byte-identical to the
         * pre-Phase-2 behaviour).
         * <p>
         * Values above {@link Runtime#availableProcessors()} are clamped down with a debug-level
         * log message — running more rule threads than CPU carriers wastes context-switch overhead
         * for a CPU-bound workload.
         * <p>
         * Throws {@link IllegalArgumentException} for {@code n < 1}.
         *
         * @param n
         *            number of rule worker threads; must be {@code >= 1}
         */
        public Builder ruleThreads(int n)
        {
            if (n < 1)
            {
                throw new IllegalArgumentException(
                        "ruleThreads must be >= 1 (got " + n + "); use 1 to disable fan-out");
            }
            int max = Runtime.getRuntime().availableProcessors();
            if (n > max)
            {
                LOGGER.log(Level.DEBUG, "ruleThreads={0} clamped to availableProcessors={1}", n,
                        max);
                n = max;
            }
            ruleThreads = n;
            return this;
        }


        /**
         * Registers a callback that fires after each individual rule execution, with timing and
         * outcome details. Useful for producing a runtime profile alongside the validation report.
         * <p>
         * The listener may be invoked from any worker thread — the implementation must be
         * thread-safe. Specifically: virtual threads in parallel-dataset mode (the default), or
         * platform threads when {@link #ruleThreads(int) ruleThreads &gt; 1}.
         */
        public Builder runtimeListener(@Nullable RuntimeListener aListener)
        {
            runtimeListener = aListener;
            return this;
        }


        /**
         * Registers a callback that fires once per target dataset as it finishes validating, live
         * from inside {@link #validate()}.
         * <p>
         * In parallel-dataset mode (the default) the listener is invoked concurrently from worker
         * threads in completion order; in {@link #sequential(boolean) sequential} mode it is
         * invoked on the calling thread in the validator's dataset iteration order. Implementations
         * must be thread-safe.
         */
        public Builder datasetListener(@Nullable DatasetListener aListener)
        {
            datasetListener = aListener;
            return this;
        }


        /**
         * Registers a decorator applied to every async task before it is submitted to a parallel
         * executor, on the submitting thread. Lets a caller re-establish thread-bound context (e.g.
         * a log-capture sink) on the worker thread that ultimately runs the task — robust against
         * thread pooling, reuse, and virtual-vs-platform threads. Defaults to
         * {@link UnaryOperator#identity()} (no-op). Must not be {@code null}.
         * <p>
         * The returned runnable must run the task it was given, synchronously, before it returns
         * (wrapping it, never handing it to another executor): a task not run by then fails the
         * validation with an {@link IllegalStateException}.
         */
        public Builder taskDecorator(UnaryOperator<Runnable> aDecorator)
        {
            taskDecorator = Objects.requireNonNull(aDecorator, "taskDecorator");
            return this;
        }


        /**
         * Builds the validator and runs {@link LibraryValidator#validate()}.
         */
        public ValidationReport validate()
        {
            return build().validate();
        }


        /** Builds the validator without running it. */
        public LibraryValidator build()
        {
            Objects.requireNonNull(provider, "provider");
            // An empty static rule list is still accepted — but since Fix #366 nothing is
            // merged in behind the caller's back, so it means zero rules run and, because
            // report members are findings-driven, zero report members.
            return new LibraryValidator(this);
        }
    }

    // ------------------------------------------------------------------
    // Per-dataset result (single-threaded; coordinator-only writer)
    // ------------------------------------------------------------------


    /**
     * Collects rule execution results and warnings for a single dataset. Always written from one
     * thread:
     * <ul>
     * <li>Sequential rule loop — written from the per-dataset coordinator thread directly.</li>
     * <li>Parallel rule fan-out — written from the coordinator thread <em>after</em> all rule tasks
     * have joined, draining a per-rule slot array in submission order. This preserves the
     * rule-iteration order required for byte-for-byte report parity.</li>
     * </ul>
     * No internal synchronisation required.
     */
    private static final class DatasetResult
    {

        final String domain;

        final @Nullable String fileName;

        final List<String> loadErrors = new ArrayList<>();

        final List<RuleResultEntry> ruleResults = new ArrayList<>();

        final List<SkippedSourceRule> skippedSourceRules = new ArrayList<>();

        /** P51 B2: per rule id, the merged-away ids whose own Scope admitted this dataset. */
        final Map<String, List<String>> formerCoverage = new LinkedHashMap<>();

        /** Wall-clock validation time for this dataset in ms; {@code -1} until set. */
        long runtimeMillis = -1;

        DatasetResult(String aDomain, @Nullable String aFileName)
        {
            domain = aDomain;
            fileName = aFileName;
        }


        void addLoadError(String aMessage)
        {
            loadErrors.add(aMessage);
        }


        void addRuleResult(Rule aRule, RuleExecutionResult aResult)
        {
            ruleResults.add(new RuleResultEntry(aRule, aResult));
        }


        /** Replays this dataset's results into the given report builder. */
        void mergeInto(ValidationReportBuilder aBuilder)
        {
            for (String e : loadErrors)
            {
                aBuilder.datasetLoadError(domain, fileName, e);
            }
            for (RuleResultEntry e : ruleResults)
            {
                aBuilder.add(domain, fileName, e.rule, e.result);
            }
            // Generation-time scope skips never reach add() (the generator filters those rules
            // out before execution) — forward them with their reasons so both skip sources land
            // in the report's skipped-rules section. Ordering matches buildExecutionSummaries:
            // after this dataset's rule results.
            for (SkippedSourceRule s : skippedSourceRules)
            {
                aBuilder.skippedRule(domain, fileName, s.rule(), s.reason());
            }
        }

        private record RuleResultEntry(Rule rule, RuleExecutionResult result)
        {
        }
    }

    // ------------------------------------------------------------------
    // Dataset descriptor
    // ------------------------------------------------------------------


    /**
     * Immutable descriptor for a dataset passed to the validator. The {@code tableSupplier} is
     * consulted lazily inside the validator's per-dataset virtual thread; suppliers are expected to
     * memoise the resolved {@link IDataTable} so that repeated lookups via the
     * {@link DatasetResolver} share a single instance.
     */
    public record Dataset(String domain, @Nullable String fileName,
            Supplier<IDataTable> tableSupplier)
    {

        public Dataset
        {
            Objects.requireNonNull(domain, PARAM_DOMAIN);
            Objects.requireNonNull(tableSupplier, PARAM_TABLE_SUPPLIER);
        }
    }

}
