package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SequencedMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import lombok.CustomLog;
import net.cumba.cdisc.metadata.store.standards.LibraryTemplates;
import net.cumba.cdisc.metadata.store.standards.SdtmObservationClasses;
import net.cumba.corej.core.expr.MetadataOperandMapping;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.BindingProgram;
import net.cumba.corej.core.expr.eval.Domain;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.MetadataAttribute;
import net.cumba.corej.core.expr.eval.MetadataExprScan;
import net.cumba.corej.core.expr.eval.MetadataNormalizer;
import net.cumba.corej.core.expr.eval.MetadataNormalizer.Normalization;
import net.cumba.corej.core.metadata.DefineMetadataListCodec;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.corej.core.model.CheckCondition;
import net.cumba.corej.core.model.CheckConditionAll;
import net.cumba.corej.core.model.CheckConditionAny;
import net.cumba.corej.core.model.CheckConditionNot;
import net.cumba.corej.core.model.LevelCheck;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.datatable.DataTableColumnMeta;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.values.GroupKeyPolicy;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;

/**
 * Executes one rule against one data table and returns its {@link RuleExecutionResult} — the
 * engine's single rule-execution entry point ({@code execute}). It builds the
 * {@link EvaluationContext} for the execution, applies the skip gates (absent or cross-standard
 * datasets, severity threshold, unavailable providers), evaluates the rule's check and collects the
 * violations up to the per-rule findings cap. The refusals {@code execute} catches become results,
 * not exceptions: an unresolvable codelist becomes a {@code SKIPPED} result; a join or group key
 * refusal (invalid joined domain, degenerate join or group key, join key type mismatch, malformed
 * sided key, a failed group splice), an ungated provider reach, an ambiguous {@code read_value}, a
 * column type mismatch, a refused merge and a read of a merge-error column become {@code ERROR}
 * results. Any other {@link RuntimeException} propagates to the caller; {@code LibraryValidator}
 * turns it into an {@code ERROR} result one level up. Stateless apart from internal caches; the
 * thread-safety contract is on {@code execute}.
 */
@CustomLog
public final class RuleRunner
{

    /**
     * EC-12: compiled column-match {@link Pattern} per {@code ${*}} Output_Variables template.
     * Keyed by the template string so the pattern is compiled once per template, not per row. (The
     * {@link WildcardForeignColumnCache} itself is keyed on the regex TEXT and flags since
     * {@code PLAN-identity-safe-join-caches}, so a recompiled pattern would hit it anyway.)
     */
    private static final ConcurrentHashMap<String, Pattern> OV_WILDCARD_PATTERNS = new ConcurrentHashMap<>();

    private static final String VARIABLE_NAME = "variable_name";

    private static final String VARIABLE_LABEL = "variable_label";

    /**
     * The library attribute naming a multi-codelist field's resolved members
     * ({@code MetadataLibraryProvider.putCodelistFamily}); reported only through
     * {@code library_variable_codelist} ({@link #putLibraryMeta}).
     */
    private static final String CODELIST_MEMBERS = "codelist_members";

    private RuleRunner()
    {
    }


    /**
     * Stamps the rule's effective severity onto a finished result, unless the execution already
     * resolved one.
     *
     * <p>
     * ⚑ Applied at the single terminal {@code execute} overload rather than at the 26
     * {@code RuleExecutionResult.builder()} sites inside this class — every public entry funnels
     * through here, so one stamp covers them all and no future builder site can forget it. In phase
     * 2 the value is simply {@code rule.effectiveSeverity()}; per-level claiming (phase 4) will set
     * {@link Violation#getLevel()} per row, which wins over this rule-level value.
     * </p>
     */
    private static RuleExecutionResult stampSeverity(Rule rule, RuleExecutionResult result)
    {
        return result.getSeverity() != null ? result
                : result.toBuilder().severity(rule.effectiveSeverity()).build();
    }


    /**
     * {@link #execute(Rule, IDataTable, DatasetResolver, String, MetadataProvider, JoinCache, MetadataProvider, int, ExpressionResultCache, RuntimeDictionaryProvider, VlmResolver, DefinePresence, Set, Set, Severity)}
     * with the Define-XML presence derived from the define provider — {@code PARSED} when one is
     * given, {@code ABSENT} otherwise. Exact for every caller that builds its provider from a
     * define it parsed itself (the scenario runner, the report tests); the study-validation path,
     * where a supplied define can fail to parse, passes the fact it knows (runbook W1b DP1a).
     */
    public static RuleExecutionResult execute(Rule rule, IDataTable table, DatasetResolver resolver,
            @Nullable String domainPrefix, @Nullable MetadataProvider libraryProvider,
            @Nullable JoinCache joinCache, @Nullable MetadataProvider defineProvider,
            int maxErrorsPerRule, @Nullable ExpressionResultCache exprCache,
            @Nullable RuntimeDictionaryProvider dictionaryProvider,
            @Nullable VlmResolver vlmResolver, Set<String> reportedDatasets,
            Set<String> crossStandardDatasets, Severity severityThreshold)
    {
        return execute(rule, table, resolver, domainPrefix, libraryProvider, joinCache,
                defineProvider, maxErrorsPerRule, exprCache, dictionaryProvider, vlmResolver,
                defineProvider != null ? DefinePresence.PARSED : DefinePresence.ABSENT,
                reportedDatasets, crossStandardDatasets, severityThreshold);
    }


    /**
     * {@link #execute(Rule, IDataTable, DatasetResolver, String, MetadataProvider, JoinCache, MetadataProvider, int, ExpressionResultCache, RuntimeDictionaryProvider, VlmResolver, DefinePresence, Set, Set, Severity, FindingKeyMode)}
     * with no run-level record-key mode: the mode follows {@link FindingKeyMode#configured()}, as
     * it did before the per-run mode existed (RD-27 of {@code PLAN-feature-finding-review-status}).
     * The {@code .cdt} harness and the tests stay on this overload unchanged.
     */
    public static RuleExecutionResult execute(Rule rule, IDataTable table, DatasetResolver resolver,
            @Nullable String domainPrefix, @Nullable MetadataProvider libraryProvider,
            @Nullable JoinCache joinCache, @Nullable MetadataProvider defineProvider,
            int maxErrorsPerRule, @Nullable ExpressionResultCache exprCache,
            @Nullable RuntimeDictionaryProvider dictionaryProvider,
            @Nullable VlmResolver vlmResolver, DefinePresence definePresence,
            Set<String> reportedDatasets, Set<String> crossStandardDatasets,
            Severity severityThreshold)
    {
        return execute(rule, table, resolver, domainPrefix, libraryProvider, joinCache,
                defineProvider, maxErrorsPerRule, exprCache, dictionaryProvider, vlmResolver,
                definePresence, reportedDatasets, crossStandardDatasets, severityThreshold, null);
    }


    /**
     * Executes a rule against a data table — the engine's one entry point for rule execution
     * ({@code LibraryValidator.executeRule} in production, the {@code .cdt} harness's
     * {@code ScenarioCapture}, and the tests through their {@code RuleRunnerCalls} shorthand). ⚑
     * Until 2026-09-25 a chain of twelve defaulting overloads led here; none had a production
     * caller and they were retired ({@code PLAN-retire-dead-multi-match-lookup} U1 / K5), so every
     * default is now spelled at the call site.
     *
     * <p>
     * <strong>Thread-safety contract:</strong> {@code rule}, {@code table}, {@code resolver},
     * {@code libraryProvider}, {@code joinCache} and the other carriers are all read-only during
     * execution and may be shared across concurrent invocations on different threads. The
     * {@link Rule} model objects (and nested {@link net.cumba.corej.core.model.CheckCondition},
     * {@link net.cumba.corej.core.model.Binding}, …) are Lombok {@code @Data} beans with setters
     * for deserialisation; do <em>not</em> mutate any field on a {@code Rule} after it has been
     * handed to {@code execute}, or thread safety is lost.
     * </p>
     *
     * <p>
     * {@code joinCache} reuses cross-dataset join structures across the rule executions against the
     * same primary table: when many rules join the same reference dataset (e.g., DM by USUBJID),
     * the join index and row map are built once and reused. {@code defineProvider} is the sponsor
     * Define-XML metadata provider — the "define" level of the three-level metadata model — carried
     * read-only on the {@link EvaluationContext} for the {@code define_*} operand family.
     * {@code maxErrorsPerRule} is the per-rule findings cap: at most that many violations are
     * materialised into the result, the true total is still reported via
     * {@link RuleExecutionResult#getViolationCount()} and surfaced as truncated when it exceeds the
     * cap ({@link Integer#MAX_VALUE} = unlimited; see {@link EngineLimits} /
     * {@link ViolationSink}). {@code exprCache} is the per-dataset {@link ExpressionResultCache}
     * ({@code plans/done/PLAN-dataset-expression-cache.md}), threaded onto the
     * {@link EvaluationContext} so pure expression leaves can be reused across the dataset's rules
     * ({@code null} disables caching, behaviour-identical to computing every lookup).
     * {@code dictionaryProvider} (T1) is the runtime
     * {@link net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider} consulted by the
     * {@code valid_external_dictionary_*} callables (the pair and hierarchy registry functions, the
     * value / code operations until W3) and the {@code dictionary_available} skip-gate.
     * {@code vlmResolver} is the per-record Define-XML value-level metadata resolver for the
     * {@code vlm_*} accessors ({@code Value Check against Define XML VLM} rule type).
     * </p>
     *
     * <p>
     * {@code reportedDatasets} names the datasets whose absence <em>this run already reports</em>
     * ({@code Fix #222}, step 3 of {@code plans/done/PLAN-absent-required-dataset-skip.md}),
     * derived mechanically by {@link AbsentDatasetSkip#reportedDatasets(java.util.Collection)} from
     * the run's own rule list (never a hard-coded table — {@code K5}). For a rule that reads such a
     * dataset while it is absent, the readings are suppressed rather than allowed to flood; when
     * that leaves the rule with nothing evaluable it reports {@link RuleExecutionStatus#SKIPPED}
     * instead of a silent pass. An empty set is behaviour-identical to the pre-{@code Fix #222}
     * engine. {@code crossStandardDatasets} names the datasets belonging to a CDISC standard this
     * run does <b>not</b> validate ({@code Fix
     * #218}, {@code plans/done/PLAN-cross-standard-absence-skip.md}) — on an ADaM-family run, the
     * companion SDTM domain catalogue. A rule whose whole Check depends on such a dataset while it
     * was <em>not supplied to the run at all</em> reports {@link RuleExecutionStatus#SKIPPED}
     * rather than the vacuous PASS it produced before. ⚠ The absence test is
     * {@code resolver.resolve(D) == null} and never a target-ness test: a co-located SDTM dataset
     * supplied as a <em>reference</em> resolves, and must keep the rule running. An empty set is
     * behaviour-identical to the pre-{@code Fix #218} engine.
     * </p>
     *
     * <p>
     * {@code severityThreshold} — Plan C &#167;3.4, ruling 4 — is the weakest rung this run
     * evaluates. A rule's declared check levels below it are not evaluated at all; a rule whose
     * <em>every</em> declared level is below it reports {@link RuleExecutionStatus#SKIPPED} with
     * that reason, never {@code EXECUTED} with zero violations — the difference between "this rule
     * had nothing to say" and "this rule was not asked".
     * </p>
     *
     * <p>
     * &#9873; It is a <b>run</b> option and nothing else: the CLI's {@code --severity-level}, the
     * REST {@code CheckRunRequest} field and the {@code .cdt} {@code #runLevel} directive all set
     * this one value, and {@code RulePackageLoader} rejects a package or rule that tries to carry
     * one.
     * </p>
     *
     * <p>
     * &#9940;&#9940; <b>The shipped corpus is NOT threshold-invariant</b> — this paragraph asserted
     * the opposite until 2026-08-26, when it was measured. The default is
     * {@link EngineLimits#DEFAULT_SEVERITY_THRESHOLD} = {@code WARNING}, and Plan C phase 5b
     * authored level-keyed rules whose weaker rung is {@code INFO}; <b>5</b> of them survive the
     * CORE-family retirement ({@code CDISC-CG0078}, {@code CDISC-CG0218}, {@code CDISC-CG0233},
     * {@code CDISC-CG0235}, {@code CDISC-SEND-0283}), and the corpus carries further ones authored
     * since ({@code DRAFT-900044}, {@code FDA-SD1037}, {@code PMDA-SD1037}). Every {@code INFO}
     * rung they declare is dropped by a default run and evaluated by an {@code Info} run. That is
     * exactly &#167;3.4's specified behaviour and the deliberate reason {@code INFO} is out of the
     * default (turning it on corpus-wide would be a finding-mover disguised as a default) &mdash;
     * but any instrument that must see every declared level has to say so: {@code FindingsSnapshot}
     * pins {@code severityThreshold = Info} for precisely this reason, and records it in its
     * banner.
     * </p>
     *
     * @param rule
     *            the rule to execute
     * @param table
     *            the data table to check
     * @param resolver
     *            resolves cross-dataset references
     * @param domainPrefix
     *            the 2-character domain prefix for {@code --} substitution (e.g., "AE"). May be
     *            {@code null} if the rule does not use prefix wildcards.
     * @param libraryProvider
     *            provides CDISC Library metadata for Library-dependent operations. When
     *            {@code null}, rules that use such operations are skipped with a warning.
     * @param joinCache
     *            optional cache for reusing join structures across rule executions. When
     *            {@code null}, join structures are built fresh for each rule.
     * @param defineProvider
     *            sponsor Define-XML metadata, or {@code null} when no define is present
     * @param maxErrorsPerRule
     *            maximum findings to materialise for this rule on this dataset
     * @param exprCache
     *            the per-dataset expression-result cache, or {@code null} to disable caching
     * @param dictionaryProvider
     *            the external-dictionary provider, or {@code null} when no dictionaries are
     *            supplied
     * @param vlmResolver
     *            the per-record value-level metadata resolver, or {@code null}
     * @param definePresence
     *            whether the run was given a Define-XML, and what became of it — the fact
     *            {@code define_available()} answers (runbook W1b DP1a)
     * @param reportedDatasets
     *            upper-cased dataset names covered by a bare presence rule in this run
     * @param crossStandardDatasets
     *            upper-cased dataset names belonging to a standard this run does not validate
     * @param severityThreshold
     *            the weakest rung to evaluate
     * @param findingKeyMode
     *            the run's record-key enrichment mode
     *            ({@code StudyValidationParams.findingKeyMode}, RD-27 of
     *            {@code PLAN-feature-finding-review-status}), or {@code null} to follow
     *            {@link FindingKeyMode#configured()} — what every caller without a run of its own
     *            passes
     * @return the execution result
     */
    public static RuleExecutionResult execute(Rule rule, IDataTable table, DatasetResolver resolver,
            @Nullable String domainPrefix, @Nullable MetadataProvider libraryProvider,
            @Nullable JoinCache joinCache, @Nullable MetadataProvider defineProvider,
            int maxErrorsPerRule, @Nullable ExpressionResultCache exprCache,
            @Nullable RuntimeDictionaryProvider dictionaryProvider,
            @Nullable VlmResolver vlmResolver, DefinePresence definePresence,
            Set<String> reportedDatasets, Set<String> crossStandardDatasets,
            Severity severityThreshold, @Nullable FindingKeyMode findingKeyMode)
    {
        return execute(rule, table, resolver, domainPrefix, libraryProvider, joinCache,
                defineProvider, maxErrorsPerRule, exprCache, dictionaryProvider, vlmResolver,
                definePresence, reportedDatasets, crossStandardDatasets, severityThreshold,
                findingKeyMode, net.cumba.corej.core.expr.eval.CollectedDateTokens.DEFAULT);
    }


    /**
     * {@link #execute(Rule, IDataTable, DatasetResolver, String, MetadataProvider, JoinCache, MetadataProvider, int, ExpressionResultCache, RuntimeDictionaryProvider, VlmResolver, DefinePresence, Set, Set, Severity, FindingKeyMode)}
     * with the run's unknown-part tokens of collected dates ({@code PLAN-corej-engine-cdash-dates-
     * scenarios} DS-D13): carried into the rule's evaluation context and into every fresh context
     * the rule's evaluation builds ({@code Match_Datasets} Filters, grouped aggregates), read by
     * the collected-date reader at evaluation. The overloads without it run the lenient defaults.
     *
     * @param collectedDateTokens
     *            the run's token sets
     * @return the result
     */
    public static RuleExecutionResult execute(Rule rule, IDataTable table, DatasetResolver resolver,
            @Nullable String domainPrefix, @Nullable MetadataProvider libraryProvider,
            @Nullable JoinCache joinCache, @Nullable MetadataProvider defineProvider,
            int maxErrorsPerRule, @Nullable ExpressionResultCache exprCache,
            @Nullable RuntimeDictionaryProvider dictionaryProvider,
            @Nullable VlmResolver vlmResolver, DefinePresence definePresence,
            Set<String> reportedDatasets, Set<String> crossStandardDatasets,
            Severity severityThreshold, @Nullable FindingKeyMode findingKeyMode,
            net.cumba.corej.core.expr.eval.CollectedDateTokens collectedDateTokens)
    {
        return execute(rule, table, resolver, domainPrefix, libraryProvider, joinCache,
                defineProvider, maxErrorsPerRule, exprCache, dictionaryProvider, vlmResolver,
                definePresence, reportedDatasets, crossStandardDatasets, severityThreshold,
                findingKeyMode, collectedDateTokens, null);
    }


    /**
     * {@link #execute(Rule, IDataTable, DatasetResolver, String, MetadataProvider, JoinCache, MetadataProvider, int, ExpressionResultCache, RuntimeDictionaryProvider, VlmResolver, DefinePresence, Set, Set, Severity, FindingKeyMode, net.cumba.corej.core.expr.eval.CollectedDateTokens)}
     * with the evaluated dataset's observation class — the class its {@code Scope.Classes} was
     * matched against ({@code ScopeClassLadder.classOf}: the define / study class, the store's
     * product walk, the curated map, the column sniffer, the {@code AP--} parent), computed once
     * per dataset by the caller that matched the scope and handed in here, never re-derived per
     * rule. {@code ds_class("DATA")} reads it, upper-cased
     * ({@code SdtmObservationClasses.normalise}: {@code Findings} → {@code FINDINGS},
     * {@code Special-Purpose} → {@code SPECIAL PURPOSE}); {@code null} — no tier placed the
     * dataset, or a caller without a scope match — reads a missing value (EG-CG-W5S-1: until
     * 2026-11-22 no caller passed it and the read was always missing). The overloads without it
     * pass {@code null}.
     *
     * @param datasetClass
     *            the evaluated dataset's class as the scope matcher resolved it, or {@code null}
     * @return the result
     */
    // One catch per ERROR reason on purpose: EngineErrorMessageContractTest counts these sites
    // and maps each to an ErrorReason classifier key, so identical bodies stay separate.
    @SuppressWarnings(
    {
            "PMD.IdenticalCatchBranches", "checkstyle:ParameterNumber"
    })
    public static RuleExecutionResult execute(Rule rule, IDataTable table, DatasetResolver resolver,
            @Nullable String domainPrefix, @Nullable MetadataProvider libraryProvider,
            @Nullable JoinCache joinCache, @Nullable MetadataProvider defineProvider,
            int maxErrorsPerRule, @Nullable ExpressionResultCache exprCache,
            @Nullable RuntimeDictionaryProvider dictionaryProvider,
            @Nullable VlmResolver vlmResolver, DefinePresence definePresence,
            Set<String> reportedDatasets, Set<String> crossStandardDatasets,
            Severity severityThreshold, @Nullable FindingKeyMode findingKeyMode,
            net.cumba.corej.core.expr.eval.CollectedDateTokens collectedDateTokens,
            @Nullable String datasetClass)
    {
        try
        {
            return stampSeverity(rule,
                    executeResolved(rule, table, resolver, domainPrefix, libraryProvider, joinCache,
                            defineProvider, maxErrorsPerRule, exprCache, dictionaryProvider,
                            vlmResolver, definePresence, reportedDatasets, crossStandardDatasets,
                            severityThreshold, findingKeyMode, collectedDateTokens,
                            SdtmObservationClasses.normalise(datasetClass)));
        }
        catch (net.cumba.corej.core.expr.eval.UnresolvableCodelistException
                | net.cumba.corej.core.expr.eval.UndeclaredRunOptionException e)
        {
            // PLAN-corej-engine-pack-l-gaps P10b (G-511, EP-Q1 (a)): a rule that needs the run's
            // declared collected-date convention (collected_date_convention) on a run that
            // declares none joins this catch — SKIPPED with the read's own reason, never a pass
            // F-corej-ct-02 (define-ct plan P1): a var_codelist_extensible("LIBRARY") read hit a
            // variable whose bound codelist is not resolvable in the loaded CT. Both old miss
            // behaviours failed open (the `== false` guard went false and the rule silently did
            // not fire), so wrong or missing terminology looked exactly like a clean run. SKIPPED
            // with the stated reason is the decided behaviour — visible, never a silent pass —
            // mirroring Python's MissingDataError → SKIPPED for codelist_extensible. The throw
            // sites sit inside per-variable evaluation (both the row-level and the
            // metadata-native paths), which is why the catch wraps the body.
            String reason = "Rule skipped — " + e.getMessage();
            LOGGER.log(System.Logger.Level.DEBUG, "[{0}] {1}",
                    rule.effectiveId() != null ? rule.effectiveId() : "?", reason);
            return stampSeverity(rule, RuleExecutionResult.builder().ruleId(rule.effectiveId())
                    .message(rule.getOutcome() != null ? rule.getOutcome().getMessage() : null)
                    .violations(List.of()).totalRows(table != null ? table.getRowCount() : 0L)
                    .status(RuleExecutionStatus.SKIPPED).statusMessage(reason).build());
        }
        catch (InvalidJoinedDomainException | DegenerateJoinKeyException
                | JoinKeyTypeMismatchException | MalformedSidedKeyException
                | DegenerateGroupKeyException | GroupSplice.GroupSpliceException e)
        {
            // ⭐ GroupSplice.GroupSpliceException joins this catch for PLAN-qualified-name-
            // uniformity-review N15 / N29: a $-list spliced into record_count's group= or an
            // is_(not_)unique_set member list that holds no list of names, a qualified name or a
            // `--` name under domain= (D-W6-7). It escaped RuleRunner as a bare
            // IllegalStateException until then. Same sentinel channel, no new ERROR site
            // (EngineErrorMessageContractTest's count is unchanged).
            // ⭐ DegenerateGroupKeyException joins this catch for QK16 (b) of
            // PLAN-join-key-one-side-absent-drop (owner 2026-10-11: "B the rule errors."): a
            // domain= grouped call whose group= key has no member left on both sides after a
            // one-side drop — the group-key twin of DegenerateJoinKeyException. It took the slot
            // of UnresolvedQualifiedKeyException (D-ABSENT, deleted: REG-Q3 / REG-Q4 drop a
            // qualified key or group member absent on one side, as a bare one).
            // ⭐ JoinKeyTypeMismatchException joins this catch for D4-R2 (owner, 2026-09-22: "a
            // rule errors out if the types do not match … I do not want a silent mismatch"). Same
            // channel, same shape; thrown from KeyGates.check, which runs before the merged view
            // is asked for the entry's part and holds BOTH sides' declared types.
            // ⭐ DegenerateJoinKeyException joins this catch for JKM R7 (owner, 2026-09-21: "if all
            // columns are absent, then the rule should fail with an error"), kept by REG-Q3
            // (2026-10-09: "no key column left ⇒ rule ERROR" — a column on one side only leaves
            // the key too). Same channel, same shape, same reason: a submission the sponsor must
            // see, never a silent skip.
            // Multi-catch
            // rather than a shared supertype — two unrelated defects that happen to report alike.
            // Fix #358 (ruling 1): a Match_Datasets name / RDOMAIN value resolved to a split
            // domain whose members cannot be unioned (e.g. a column type clash). A malformed
            // split is a submission defect the sponsor must see, so the rule reports ERROR with
            // the same "__error__" sentinel shape as a load error — never a silent skip, never a
            // coerced union. The throwing resolution sites are spread across the whole execution
            // body (the merged view build and the Check-side dotted resolvers), which is why
            // the catch wraps the body rather than any one block.
            String errorMsg = String.valueOf(e.getMessage());
            LOGGER.log(System.Logger.Level.WARNING, "[{0}] {1}",
                    rule.effectiveId() != null ? rule.effectiveId() : "?", errorMsg);
            Violation sentinel = new Violation(0, Map.of("__error__", errorMsg));
            return stampSeverity(rule, RuleExecutionResult.builder().ruleId(rule.effectiveId())
                    .message(rule.getOutcome() != null ? rule.getOutcome().getMessage() : null)
                    .violations(List.of(sentinel))
                    .totalRows(table != null ? table.getRowCount() : 0L)
                    .status(RuleExecutionStatus.ERROR).statusMessage(errorMsg).build());
        }
        catch (net.cumba.corej.core.expr.eval.UngatedProviderReachException e)
        {
            // Wave 1's D-W1-3 (vii) tripwire, ERROR site 8 (EngineErrorMessageContractTest): a
            // provider-backed function reached past a gate that should have SKIPPED the rule
            // reports ERROR, never its empty default. Its own catch, so the rules repository's
            // ViolationNormaliser can classify it by its fixed message tail rather than folding it
            // into the column-type reason (review round 1 of PLAN-function-surface-wave1, L1).
            String errorMsg = String.valueOf(e.getMessage());
            LOGGER.log(System.Logger.Level.WARNING, "[{0}] {1}",
                    rule.effectiveId() != null ? rule.effectiveId() : "?", errorMsg);
            Violation sentinel = new Violation(0, Map.of("__error__", errorMsg));
            return stampSeverity(rule, RuleExecutionResult.builder().ruleId(rule.effectiveId())
                    .message(rule.getOutcome() != null ? rule.getOutcome().getMessage() : null)
                    .violations(List.of(sentinel))
                    .totalRows(table != null ? table.getRowCount() : 0L)
                    .status(RuleExecutionStatus.ERROR).statusMessage(errorMsg).build());
        }
        catch (net.cumba.corej.core.expr.eval.ReadValueAmbiguityException e)
        {
            // Runbook W2a (PLAN-operation-replacements §2.2), ERROR site 9: read_value(…,
            // mode="ONLY") matched more than one row of its dataset — the rule asserted a single
            // row and the data says otherwise (owner D13, 2026-09-22). Its own catch, so the rules
            // repository's ViolationNormaliser classifies it by the exception's fixed message tail
            // (READ_VALUE_AMBIGUOUS) rather than folding it into another reason's catch.
            String errorMsg = String.valueOf(e.getMessage());
            LOGGER.log(System.Logger.Level.WARNING, "[{0}] {1}",
                    rule.effectiveId() != null ? rule.effectiveId() : "?", errorMsg);
            Violation sentinel = new Violation(0, Map.of("__error__", errorMsg));
            return stampSeverity(rule, RuleExecutionResult.builder().ruleId(rule.effectiveId())
                    .message(rule.getOutcome() != null ? rule.getOutcome().getMessage() : null)
                    .violations(List.of(sentinel))
                    .totalRows(table != null ? table.getRowCount() : 0L)
                    .status(RuleExecutionStatus.ERROR).statusMessage(errorMsg).build());
        }
        catch (net.cumba.corej.core.expr.eval.ColumnTypeMismatchException e)
        {
            // Phase 3 of PLAN-column-type-conformance (R4/R5/R9): the rule read a resolved column
            // against its declared type without a conversion — a Char column where a number is
            // expected (author num(X)), or a Num column where text is expected. Per-DATASET
            // execution on purpose (§10 F1): the same wildcard rule stays green on the domains
            // whose column shipped with the right type, which a Rule.loadError wiring could not
            // do. Same "__error__" sentinel channel as InvalidJoinedDomainException — visible in
            // the findings list and surfaced as DatasetExecutionSummary.RuleError, never a silent
            // per-row verdict.
            String errorMsg = String.valueOf(e.getMessage());
            LOGGER.log(System.Logger.Level.WARNING, "[{0}] {1}",
                    rule.effectiveId() != null ? rule.effectiveId() : "?", errorMsg);
            Violation sentinel = new Violation(0, Map.of("__error__", errorMsg));
            return stampSeverity(rule, RuleExecutionResult.builder().ruleId(rule.effectiveId())
                    .message(rule.getOutcome() != null ? rule.getOutcome().getMessage() : null)
                    .violations(List.of(sentinel))
                    .totalRows(table != null ? table.getRowCount() : 0L)
                    .status(RuleExecutionStatus.ERROR).statusMessage(errorMsg).build());
        }
        catch (net.cumba.datatable.merge.MergeException e)
        {
            // W3a of PLAN-merged-evaluation-table: the datatable refused the merge (a degenerate
            // or clashing key, a Cardinality violation, ...) while the merged evaluation view was
            // built - the rule's ERROR under its fixed prefix (MERGE_REFUSED_MESSAGE_PREFIX, the
            // classifier's key in the rules repository), on the same sentinel channel.
            return mergeFailure(rule, table,
                    MergedEvaluation.MERGE_REFUSED_MESSAGE_PREFIX + e.getMessage());
        }
        catch (MergeErrorReadException e)
        {
            // W3a (OD-7): a read reached a merged column carrying MERGE_ERROR that the static gate
            // did not see (a dynamic read) - the rule's ERROR, the exception's message already
            // carries the fixed prefix (MERGE_ERROR_MESSAGE_PREFIX).
            return mergeFailure(rule, table, String.valueOf(e.getMessage()));
        }
    }


    /** The ERROR result of a merged-evaluation failure (W3a), on the sentinel channel. */
    private static RuleExecutionResult mergeFailure(Rule rule, @Nullable IDataTable table,
            String errorMsg)
    {
        LOGGER.log(System.Logger.Level.WARNING, "[{0}] {1}",
                rule.effectiveId() != null ? rule.effectiveId() : "?", errorMsg);
        Violation sentinel = new Violation(0, Map.of("__error__", errorMsg));
        return stampSeverity(rule, RuleExecutionResult.builder().ruleId(rule.effectiveId())
                .message(rule.getOutcome() != null ? rule.getOutcome().getMessage() : null)
                .violations(List.of(sentinel)).totalRows(table != null ? table.getRowCount() : 0L)
                .status(RuleExecutionStatus.ERROR).statusMessage(errorMsg).build());
    }


    /**
     * The rule-execution body — everything behind the {@link InvalidJoinedDomainException} →
     * {@code ERROR} mapping of the terminal {@code execute} overload above (Fix #358).
     */
    private static RuleExecutionResult executeResolved(Rule rule, IDataTable table,
            DatasetResolver resolver, @Nullable String domainPrefix,
            @Nullable MetadataProvider libraryProvider, @Nullable JoinCache joinCache,
            @Nullable MetadataProvider defineProvider, int maxErrorsPerRule,
            @Nullable ExpressionResultCache exprCache,
            @Nullable RuntimeDictionaryProvider dictionaryProvider,
            @Nullable VlmResolver vlmResolver, DefinePresence definePresence,
            Set<String> reportedDatasets, Set<String> crossStandardDatasets,
            Severity severityThreshold, @Nullable FindingKeyMode findingKeyMode,
            net.cumba.corej.core.expr.eval.CollectedDateTokens collectedDateTokens,
            @Nullable String datasetClass)
    {
        String ruleId = rule.effectiveId();
        String message = rule.getOutcome() != null ? rule.getOutcome().getMessage() : null;

        // Fix #37: invalid-rule sentinel. RulePackageLoader walks every leaf at load-time and
        // tags malformed operand-substitution syntax / off-diagonal operators on the rule. When
        // the tag is present, return a single sentinel violation carrying the message so the
        // user-visible report surfaces the load-time problem without ever evaluating data.
        if (rule.getLoadError() != null)
        {
            Violation sentinel = new Violation(0, Map.of("__error__", rule.getLoadError()));
            return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                    .violations(List.of(sentinel))
                    .totalRows(table != null ? table.getRowCount() : 0L)
                    .status(RuleExecutionStatus.ERROR).statusMessage(rule.getLoadError()).build();
        }

        if (rule.getCheck() == null)
        {
            return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                    .violations(List.of()).totalRows(RealRows.count(table)).build();
        }

        // D77 — the bind-time specialisation stage. Everything decidable from (rule × dataset
        // metadata) is resolved HERE, in one pass under one prefix policy (D77c), before any
        // execution machinery runs: the Check tree and every level, the Precondition, the native
        // expressions, Operations, non-Child Match_Datasets, Grouping and the Output_Variables.
        // Rules arriving from DatasetRuleResolver.generate are already concrete, so this is a
        // cheap identity pass for them; rules handed in directly (the .cdt harness, suites,
        // embedders) are specialised at this boundary. Beyond this line the engine ASSERTS
        // concreteness instead of resolving — an unresolved `--` reaching the evaluator is an
        // error (ExprCompiler.resolveDomainPrefix), never a substitution (D77b).
        // requireNonNull, not a null check: specialise answers null only for a null rule (its
        // @return), and `rule` is non-null here — the engine asserts the contract instead of
        // growing a branch for a state that cannot arise.
        rule = Objects.requireNonNull(RuleSpecialiser.specialise(rule, table, domainPrefix));

        // Plan C §3.4 step 2 — the run's severity threshold. A rule whose EVERY declared level is
        // below it was not asked, so it reports SKIPPED with a stated reason rather than EXECUTED
        // with zero violations: a rule that reports PASS when it was never evaluated is a false
        // assurance, the same argument the absent-dataset and provider gates below already make.
        // Decided here, before any of the machinery, because it is a property of (rule × run)
        // alone — no dataset, no join and no Operation can change it. ⚑ Vacuous at the default
        // threshold: every level any shipped rule declares is at or above WARNING.
        SequencedMap<Severity, LevelCheck> declaredLevels = rule.effectiveCheckLevels();
        List<Severity> runnableLevels = declaredLevels.keySet().stream()
                .filter(level -> level.compareTo(severityThreshold) <= 0).toList();
        if (runnableLevels.isEmpty())
        {
            String reason = "Rule skipped — every declared check level ("
                    + declaredLevels.keySet().stream().map(Severity::getJsonValue)
                            .collect(java.util.stream.Collectors.joining(", "))
                    + ") is below the run severity threshold " + severityThreshold.getJsonValue();
            LOGGER.log(System.Logger.Level.DEBUG, "[{0}] {1}", ruleId != null ? ruleId : "?",
                    reason);
            return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                    .violations(List.of()).totalRows(RealRows.count(table))
                    .status(RuleExecutionStatus.SKIPPED).statusMessage(reason).build();
        }

        // Variable-scope gate (Scope.Variables). A rule whose Scope.Variables.Include names a
        // column absent from this dataset — or whose Exclude names one present — is not applicable
        // here: report SKIPPED naming the responsible variable, so an absent *required* column
        // surfaces as "skipped" rather than a silent no-finding. This is the runtime counterpart of
        // the generation-time filter in DatasetRuleResolver and intentionally mirrors the existing
        // metadata/precondition SKIPPED gates below. The primary (pre-merge) `table` metadata is
        // used so a foreign column pulled in by a later Match_Datasets merge cannot falsely satisfy
        // an Include; `domainPrefix` resolves a leading `--` (e.g. --OCCUR -> AEOCCUR) per dataset.
        // Fix #124: a qualified entry (DM.ARM) additionally consults the FOREIGN dataset, so the
        // rule can declare "skip me when the dataset my Match_Datasets join / Operation domain
        // depends on does not carry this variable" — today that dependency fails silently (a
        // missing join is a DEBUG no-op) and the rule evaluates against nulls. The source is built
        // only when the rule actually carries a qualified entry, so the ~883 rules with an
        // unqualified variable scope pay nothing. It is null when the resolver cannot enumerate
        // datasets (see ScopeVariableSource.of), in which case qualified entries are ignored.
        ScopeVariableSource scopeForeign = null;
        // W2a (C1 ruled (a)): also for a bare variable requirement under Supp_Merge, so a
        // required column SUPP<domain> delivers is met by the pivot (ScopeMatcher's bare arm).
        if (ScopeMatcher.hasQualifiedVariableScope(rule)
                || (rule.isSuppMergeEnabled() && rule.effectiveVariableRequirement() != null))
        {
            scopeForeign = ScopeVariableSource.of(resolver, table, rule.isSuppMergeEnabled(),
                    joinCache != null ? joinCache.getSharedIndexCache() : null);
            if (scopeForeign == null)
            {
                // ⚠ Text corrected 2026-09-10 with the SKIP policy below: the entry is no longer
                // "ignored". It cannot be DECIDED, and an All/None entry therefore skips the rule
                // a few lines down with a reason naming the resolver. The one case that still runs
                // is an `Any` leg satisfied by an unqualified sibling, which is why this stays a
                // log rather than becoming dead code.
                LOGGER.log(System.Logger.Level.DEBUG,
                        "[{0}] qualified Requirements.Variables entry cannot be decided — the"
                                + " dataset resolver cannot enumerate other datasets",
                        ruleId != null ? ruleId : "?");
            }
        }
        // EC-36: the prefix that substitutes `--` in a VARIABLE name — Python's
        // wildcard_replacement. Distinct from `domainPrefix`, which is the dataset's CDISC domain
        // code and stays the substitution for `--` in a `domain=` literal of a compiled binding
        // (Fix #59/#33, DatasetIdentity.resolveWildcard) and for the ds_domain("DATA") fact
        // (formerly the injected DOMAIN value, Fix #10). They differ only for AP datasets (APMH
        // holds MHTERM, not APMHTERM) and SUPP/SQ (--QNAM is QNAM).
        String varWildcardPrefix = DatasetIdentity.variableWildcardPrefix(table, domainPrefix);

        // EC-36 / D2' — REMOVED after the 2026-07-29 code review. The gate skipped a rule when
        // the prefix was unresolvable, but its predicate (RuleWildcardUsage) was hand-written
        // rather than derived from the resolvers, so it was wrong in BOTH directions: a `--`
        // inside a data literal ("DOSE NOT CHANGED--SEE CRF") or a dot-qualified `RELREC.**DECOD`
        // made whole rules skip and DELETED genuine findings (CDISC-CG0174, CG0601-0603), while
        // `within` / array-valued `value` / Grouping.Variables were invisible to it. Now that the
        // prefix is anchored to the caller-supplied domain code it is null only when there is no
        // domain at all — a degraded or synthetic context — where the callers already substitute
        // nothing, exactly as before EC-36. Re-introducing a skip is a separate change and needs a
        // predicate DERIVED from the resolvers; see the plan's §10.4.

        // ⭐ SKIP, not IGNORE (owner ruling 2026-09-10, disposition (b) of
        // plans/done/PLAN-qualified-requirements-cross-standard.md §8.4): when `scopeForeign` is
        // null
        // the
        // resolver cannot enumerate datasets, so a qualified entry is UNDECIDABLE — and answering
        // "satisfied" there leaves a rule whose Check-side var_exists(DS.COL) guard was hoisted
        // into
        // Requirements running with nothing in the guard's place. The reason string names the
        // resolver, never the dataset, so the report cannot be read as "the column was absent".
        // The TABLE form (PACK I E1): a typed requirement on a blank column is satisfied —
        // ECT-Q5 ⓐ, the same predicate DatasetRuleResolver.describeScopeSkip evaluates.
        String variableScopeMismatch = ScopeMatcher.describeVariablesMismatch(rule, table,
                varWildcardPrefix, scopeForeign);
        if (variableScopeMismatch != null)
        {
            return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                    .violations(List.of()).totalRows(RealRows.count(table))
                    .status(RuleExecutionStatus.SKIPPED)
                    .statusMessage("Rule skipped — " + variableScopeMismatch).build();
        }

        // Requirements.Datasets (PLAN-scope-requirements-split §4.4): a declared dataset the run
        // does not ship makes the rule unanswerable as a whole. Checked HERE — before
        // AbsentDatasetSkip.decide below — because that is the intended relationship: a declared
        // requirement says the rule cannot answer at all, which is strictly stronger than
        // "this branch cannot contribute", so the rule skips whole and never enters the
        // dependency-scoped suppression path.
        // ⚠ Order within this block: the variable requirement is judged first, so a rule failing
        // both keeps reporting the column reason it reports today. Order decides only which reason
        // a multiply-unmet rule names.
        String datasetRequirementMismatch = describeMissingRequiredDataset(rule, table, resolver);
        if (datasetRequirementMismatch != null)
        {
            return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                    .violations(List.of()).totalRows(RealRows.count(table))
                    .status(RuleExecutionStatus.SKIPPED)
                    .statusMessage("Rule skipped — " + datasetRequirementMismatch).build();
        }

        // Fix #117/#118/#119/#154: ADaM data-structure / subclass scope gates
        // (Scope.Data_Structures / Scope.Subclasses) — runtime counterpart of the generation-time
        // gate in DatasetRuleResolver, so direct-execution paths (the .cdt ruletest harness,
        // suites)
        // enforce them too. The detectors run only when the rule actually carries one of the
        // scopes. Fix #154 (decision D21-remainder) fixes the tier order as
        // 1. Define-XML declaration (def:Class / def:SubClass), if it folds to a token
        // 2. the metadata library's declaration, if the define has none
        // 3. local-only: ADSL-by-name, then column signals, then dataset name (last resort)
        // Tiers 1/2 beat tier 3 because corej.defineFirst now defaults to TRUE: reclassifying a
        // dataset by its columns HIDES a defect — a declaration that disagrees with the data is
        // itself a conformance finding, and an engine must report it rather than quietly
        // re-declare on the sponsor's behalf. -Dcorej.defineFirst=false restores columns-first.
        if (rule.getScope() != null && (rule.getScope().getDataStructures() != null
                || rule.getScope().getSubclasses() != null))
        {
            var meta = table.getMetaData();
            // Fix #179: the structure is a SET, most-specific first — [MEDICAL DEVICE BASIC DATA
            // STRUCTURE, BASIC DATA STRUCTURE] for a declared device BDS dataset. Include/Exclude
            // both match on any member, so a base-scoped rule keeps covering the specialisation.
            // ⚠ Derived through AdamStructureContext, NOT inline: the Library walks key the ADaM
            // required/expected operations by the same set, and the gate and the operation must
            // not be able to disagree about what this dataset is.
            List<String> structures = AdamStructureContext.detectAll(meta, defineProvider,
                    libraryProvider);
            String structureMismatch = ScopeMatcher.describeDataStructureMismatch(rule, structures);
            if (structureMismatch == null)
            {
                // ⚠ Same reason on the subclass axis, and since Phase 3 of
                // PLAN-metadata-product-selection it is load-bearing twice over: this very set
                // now also selects which of a token's data structures governs the published
                // variable list, so the gate's verdict and the operation's lookup are literally
                // the same derivation (AdamStructureContext.detectSubclasses).
                // EG-SCOPE-01: the structure set travels with the subclasses — a
                // Scope.Subclasses.Within qualifies the subclass lists by it.
                structureMismatch = ScopeMatcher.describeSubclassMismatch(rule, structures,
                        AdamStructureContext.detectSubclasses(meta, defineProvider, libraryProvider,
                                structures));
            }
            if (structureMismatch != null)
            {
                return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                        .violations(List.of()).totalRows(RealRows.count(table))
                        .status(RuleExecutionStatus.SKIPPED)
                        .statusMessage("Rule skipped — " + structureMismatch).build();
            }
        }

        // Fix #222 (step 3 of PLAN-absent-required-dataset-skip): an absent foreign dataset whose
        // absence THIS RUN already reports must silence its dependants rather than flood. Decided
        // here — before the joins and Operations run — because a rule that collapses entirely has
        // no reason to pay for either. `reportedDatasets` is derived from the run's rule list, so
        // the guarantee cannot silently lapse when a package changes (K5); the absence fact tested
        // is `resolver.resolve(D) == null`, which is literally what the presence rule's
        // ds_exists(D) evaluates (OperatorRegistry.existsAsDataset), so SKIP engages exactly when
        // the presence rule fires. Fix #358 (D7) widens BOTH halves: a split domain
        // (lbch/lbhe/lbur, no standalone LB) counts as present for ds_exists AND — for the
        // Match_Datasets and dotted-Check candidates, whose readers now resolve the union — for
        // the skip predicate, so the lockstep holds on split submissions too. One stated
        // exception: an Operations[].domain-only candidate keeps the exact presence test
        // (operations still resolve exact — a Fix #358 non-goal); see AbsentDatasetSkip's class
        // Javadoc.
        //
        // ⚠ Dependency-scoped, NOT rule-scoped (K5b): only the boolean leaves that READ the absent
        // dataset are suppressed. `all[ any[ local , DM.x ] , local ]` keeps its local disjunct —
        // 25 rules / 27 (rule, dataset) pairs would otherwise lose purely-local findings, 18 of
        // the pairs on DM. Only when the whole Check collapses does the rule report SKIPPED, and
        // SKIPPED (not a silent pass) is the point: a rule that reports PASS when it could not be
        // evaluated is a false assurance.
        //
        // ⚠ Fix #218 widens the COVERAGE half only: a dependency on a dataset of a standard this
        // run did not receive is a SKIP reason too, and it must be, because a package-scoped
        // precondition structurally cannot express one (no ADaM package reports DM, and per the
        // owner's invocation ruling none may). The absence half is unchanged — `resolve(D) == null`
        // — so an SDTM dataset supplied as a REFERENCE keeps the rule running.
        AbsentDatasetSkip.Decision absentSkip = AbsentDatasetSkip.decide(rule, resolver,
                reportedDatasets, crossStandardDatasets, table.getMetaData().getName(),
                domainPrefix);
        // Plan C §3.4: on a MULTI-level rule the same decision is taken per level, against that
        // level's own expression. The absence facts are a property of the run's data — identical at
        // every level — but the dependency-scoped REWRITE folds only the leaves of the tree it is
        // given, and each level has its own tree. `levelSkips` is null for a single-level rule, so
        // everything below reads `absentSkip` exactly as it did before this plan.
        Map<Severity, AbsentDatasetSkip.Decision> levelSkips = null;
        if (rule.getCheckLevelExprs() != null)
        {
            levelSkips = new LinkedHashMap<>();
            for (Severity level : runnableLevels)
            {
                levelSkips.put(level,
                        AbsentDatasetSkip.decide(rule, levelExprOf(rule, level), resolver,
                                reportedDatasets, crossStandardDatasets,
                                table.getMetaData().getName(), domainPrefix));
            }
        }
        // The RULE skips only when every runnable level collapsed: a collapsed level is
        // constant-false and can claim nothing, but a surviving level still can. For a single-level
        // rule this is `absentSkip.collapsed()` verbatim, with `absentSkip`'s own skip reason.
        AbsentDatasetSkip.Decision collapsedDecision = levelSkips == null
                ? (absentSkip.collapsed() ? absentSkip : null)
                : allLevelsCollapsed(levelSkips);
        if (collapsedDecision != null)
        {
            LOGGER.log(System.Logger.Level.DEBUG, "[{0}] {1}", ruleId != null ? ruleId : "?",
                    collapsedDecision.skipReason());
            return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                    .violations(List.of()).totalRows(RealRows.count(table))
                    .status(RuleExecutionStatus.SKIPPED)
                    .statusMessage(collapsedDecision.skipReason()).build();
        }
        if (absentSkip.applies())
        {
            LOGGER.log(System.Logger.Level.DEBUG,
                    "[{0}] readings of absent, already-reported dataset(s) {1} suppressed; "
                            + "the remaining branches still evaluate",
                    ruleId != null ? ruleId : "?", absentSkip.suppressedDatasets());
        }

        // -----------------------------------------------------------------------
        // Phase ordering (see `core-engine-update-plan.md` §2 Cluster C):
        // 2a.6–2a.7 — the merged view produces the merged, row-expanded `evalTable` (every later
        // phase uses `evalTable`, not `table`). These run
        // BEFORE Operations, mirroring Python (preprocess precedes perform_rule_operations), so an
        // Operation aggregating over the primary sees the expanded row set.
        // 2a — Execute Operations (already `--`-concrete: RuleSpecialiser resolved them at the
        // top of this method, stashing `originalName` — Fix #1 / D92a)
        // 2b — the joins are the merged view's parts (EvaluationContext.joins)
        // (2c is gone — D77: the Check tree arrives concrete from the specialisation stage)
        // 2e — Evaluate Rule.Precondition (Fix #13 — currently deferred per OQ#4)
        // 3 — Check evaluation
        // -----------------------------------------------------------------------
        IDataTable evalTable = table;

        // ⭐ The ONE Define-XML gate (PLAN-bugfix-engine-leftovers EB4, G-30; owner ruling EB-Q1
        // (c), 2026-10-24): a rule SKIPs for want of a Define by its provider NEED, and a
        // define_available() guard discharges the need — on every path alike, before any of them
        // is chosen, so the row path, the per-variable / broadcast metadata paths and the
        // per-(variable, row) path cannot answer differently, and the pre-run forecast
        // (ProviderRequirements.forecast) reads the same DefineNeed. Every surface is in it: the
        // accessor and per-record reads, the bare define_* operand, a registry function's DEFINE
        // capability (in a level or in a binding the level reads) and the Define variable
        // universe. Until EB4 each path decided alone: the row path gated the bare operand only
        // (a var_*("DEFINE") read ran against nothing), the metadata paths gated every read (a
        // guarded rule's no-Define arm never ran), with three different skip texts (EB5 (1)).
        if (defineProvider == null
                && DefineNeed.of(rule, severityThreshold).skips(false, definePresence))
        {
            return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                    .violations(List.of()).totalRows(RealRows.count(evalTable))
                    .status(RuleExecutionStatus.SKIPPED).statusMessage(DefineNeed.SKIP_MESSAGE)
                    .build();
        }

        // Operand-based not-available gate (PLAN-coreJ-cdisc-provider). A rule whose Check
        // references library_* operands needs the Library provider. Operand-only rules (no
        // library-dependent Operation) are not caught by the operation-based probe below, so
        // detect them here by scanning the Check tree and report SKIPPED when the provider is
        // absent. (The define_* half of this gate is the DefineNeed gate above since EB4.)
        // ⚑ Plan C §3.3: EVERY declared level. A define_*/library_* operand in a weaker level
        // needs its provider just as much as one in the strictest — reading getCheck() alone would
        // let the rule run with no provider and report a silent, false PASS.
        // PLAN-binding-expressions I2: a COMPILED binding is read by the Check, so a bare
        // define_* / library_* operand inside it needs its provider exactly as one in the Check —
        // it is gated here, through the Check's own walker, as a condition the Check reads.
        List<CheckCondition> operandSurfaces = new ArrayList<>(rule.checkConditions());
        if (rule.getCompiledBindings() != null)
        {
            for (net.cumba.corej.core.model.CompiledBinding binding : rule.getCompiledBindings())
            {
                operandSurfaces.add(new net.cumba.corej.core.model.CheckConditionExpression(
                        binding.expression(), binding.name()));
            }
        }
        for (CheckCondition operandCheck : operandSurfaces)
        {
            // Fix #369 — libraryAnswerable, not `== null`. A DEGRADED provider is non-null, so a
            // bare null-check let every library_* operand rule fall through and read the STUDY
            // library instead: `var_role("DEFINE") != var_role("LIBRARY")` then compares the define
            // against itself and reports SUCCESS. ⚠⚠ This surface is DISJOINT from the operation
            // surface the rest of Fix #369 gates: a rule reading a bare library_* operand need
            // carry no library-backed call at all, so no registry function can see it. (30 corpus
            // rules did when Fix #369 landed; since runbook W3 MA-r2 respelled the bare aliases
            // as accessor calls — which skip through evaluateMetadataNative — one does,
            // DRAFT-900044, re-measured at W4. The define_* gate above has none. Since W4 MA6 a
            // retired alias cannot load at all: only the three kept library_* operands — the two
            // *_values lists and library_variable_code_pair_matches — reach this gate.)
            if (!LibraryAnswerability.libraryAnswerable(libraryProvider)
                    && referencesOperandPrefix(operandCheck, "library_"))
            {
                return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                        .violations(List.of()).totalRows(RealRows.count(evalTable))
                        .status(RuleExecutionStatus.SKIPPED)
                        .statusMessage(
                                libraryProvider != null
                                        ? "Rule skipped — "
                                                + LibraryAnswerability
                                                        .unavailableCause(libraryProvider)
                                                + " for this run, and library_* operands may not be"
                                                + " answered from a non-library source"
                                        : "Rule skipped — no Library metadata "
                                                + "(rule requires library_* operands)")
                        .providerSkipCause(ProviderSkipCause.STORE_UNSERVABLE).build();
            }
        }

        // Phase 4 of PLAN-typed-expression-engine.md: the stage-B checker (spec §2) runs here —
        // once per (rule × dataset), on the SPECIALISED rule, after every declared-skip gate
        // (Scope/Requirements/providers keep precedence: "cannot run" beats "is wrong", D40) and
        // before any execution machinery. A declared-skip from the checker (D89a's filter
        // declaration) reports SKIPPED with its reason; an ARMED finding is a bind error — ERROR
        // for this (rule, dataset), per binding, naming the variable (D41), on the same
        // "__error__" sentinel channel the column-type gate uses. Every armed kind is measured at
        // ZERO over the shipped corpus runs AND the rules-repo build (D102c's two populations),
        // so this changes no production verdict; observe-only findings are logged and offered to
        // the measurement observer. The armed column-type check deliberately stays the
        // ColumnTypeGate exception path below (D15 — absorbed, not duplicated).
        // 5b-J widens the seam (D104d): the gate now also sees the run's foreign-dataset
        // inventory and which datasets the AbsentDatasetSkip decision(s) above already
        // suppressed, so the Filter (D89) and _matched_ rows of spec §9 can be decided here.
        Set<String> stageBSuppressed = new LinkedHashSet<>(absentSkip.suppressedDatasets());
        if (levelSkips != null)
        {
            for (AbsentDatasetSkip.Decision levelDecision : levelSkips.values())
            {
                stageBSuppressed.addAll(levelDecision.suppressedDatasets());
            }
        }
        // ⭐ W3d of PLAN-merged-evaluation-table (M8): the gate runs AFTER the merged evaluation
        // view is built, binding the column half against the MERGED SCHEMA (stageBGate below the
        // view build) — a supplemental qualifier and a dotted reference are columns there. The
        // view build itself raises no bind outcome of its own that the gate would have decided
        // (a Filter is evaluated with the absent-column default, MatchFilter); a merge the
        // datatable refuses is the rule's ERROR unless Stage B declares a skip (T2 L3, below).

        // Phase 2a.5–2a.7: dataset merges / row expansions run BEFORE the compiled bindings are
        // read (they are lazy — BindingValue evaluates on first read, after this block), so a
        // binding that aggregates over the primary sees the merged/expanded row set.

        // Phase 2a.5 is gone (W4 of PLAN-merged-evaluation-table, MQ1): a Child: true parent is a
        // part of the merged evaluation view below, its columns qualified with the parent domain
        // (AE.AESMIE), never merged bare into the evaluation table (ChildEntries).

        // Phases 2a.6–2b (PLAN-merged-evaluation-table): the merged evaluation view — the keyed
        // Match_Datasets parts (a chained qualified key composed in stages, W6), the Child parents
        // (W4), the forward RELREC related domains (W5, the cross product per relationship) and
        // the primary's SUPP<domain> qualifiers as columns of ONE table (§3.1). It replaced the
        // RELREC row expansion (2a.6), the key-match row expansion (2a.7), the key-join lookups
        // (2b) and the SUPP pivot (all retired in W6): its primary part is the evaluation table,
        // its parts are the context's joins, its qualifier columns the context's SUPP
        // qualifiers; built once per (dataset, merge signature) through the JoinCache (P-3).
        // ⭐ PLAN-corej-engine-pack-l-gaps T2fix3: a Match_Datasets Filter's Library call carries
        // the loader's library_available() Precondition gate as the Check's does, but the Filter
        // is evaluated while the view below is built, before the Precondition — so the gate is
        // decided HERE for such a rule, before any row: its verdict cannot depend on whether a
        // row reaches the Filter's call, and its wording is the Precondition's own
        // (libraryGateSkip). A rule without a Filter Library call keeps every gate in its place.
        RuleExecutionResult filterGate = filterLibraryGateSkip(rule, libraryProvider, ruleId,
                message, evalTable);
        if (filterGate != null)
        {
            return filterGate;
        }
        MergedEvaluation.Built mergedView;
        // REG-Q3's key-drop WARNINGs wait for Stage B: a rule its declared skip stops never ran,
        // so it reports no key it "ignored" (T2 review, lane 1 L6)
        List<String> keyDropWarnings = new ArrayList<>(0);
        // the run's facts, ONE list for the rule's context and every fresh context derived from
        // it (a Match_Datasets Filter here, a filter= / grouped aggregate / group-key prepass
        // later through RunFacts.from)
        RunFacts runFacts = new RunFacts(libraryProvider, defineProvider, vlmResolver,
                definePresence, dictionaryProvider, collectedDateTokens,
                joinCache != null ? joinCache.getSharedIndexCache() : null);
        try
        {
            mergedView = MergedEvaluation.buildWithFacts(rule, evalTable, table, resolver,
                    joinCache, ruleId, domainPrefix, keyDropWarnings, runFacts);
        }
        catch (net.cumba.datatable.merge.MergeException | JoinKeyTypeMismatchException
                | DegenerateJoinKeyException | MalformedSidedKeyException e)
        {
            // T2 L3 (D40, "cannot run beats is wrong"): the gate below runs after the view build,
            // so a merge the datatable refuses (a Cardinality violation, a degenerate key) would
            // pre-empt Stage B's DECLARED skip — reachable: a Match_Datasets Filter column the
            // partner lacks, declared in an Any leg the upstream Requirements gate sees satisfied
            // by a present sibling, on an entry whose Cardinality the data violates
            // (MatchFilterExecutionTest.aDeclaredStageBSkipBeatsAMergeRefusal). Stage B's skips
            // read the run's inventory, not the merged schema, so they are decided here without
            // one; only a SKIPPED answer is taken (a bind finding decided without the merged
            // schema is not trusted) — otherwise the refusal stands as the rule's ERROR.
            // ⭐ The four KeyGates refusals join this catch (PLAN-merge-followups item 4, D40
            // probe): KeyGates.check runs inside the same view build, but its exceptions are the
            // engine's own unchecked ones, not the datatable's MergeException, so a D4 key-type
            // mismatch (or a degenerate, unresolved or malformed key) escaped to the outer catch
            // and pre-empted the declared skip — measured
            // (MatchFilterExecutionTest.aDeclaredStageBSkipBeatsAKeyGatesRefusal). Same
            // precedence, same rethrow: without a declared skip the refusal is still the rule's
            // ERROR through the outer catch — no new ERROR site.
            RuleExecutionResult declaredSkip = stageBGate(rule, table, varWildcardPrefix != null,
                    ruleId, message, foreignInventory(resolver, ruleId), stageBSuppressed, null);
            if (declaredSkip != null && declaredSkip.getStatus() == RuleExecutionStatus.SKIPPED)
            {
                return declaredSkip;
            }
            logKeyDropWarnings(keyDropWarnings);
            throw e;
        }
        catch (net.cumba.corej.core.expr.eval.UnusableProviderAnswerException unusable)
        {
            // B5 review MED-2 (coordinator ruling, parity with the same call in a Check — the
            // eager binding arm below): a Match_Datasets Filter whose Library / Define / dictionary
            // call has no usable data skips the rule, visibly, with the same wording; it used to
            // escape the per-rule catch as an exception. CJ-2 C59: a SKIP, so the rule never ran
            // and reports no key it "ignored" — no key-drop WARNING, as for Stage B's skip
            return unusableProviderSkip(unusable, libraryProvider, ruleId, message, table);
        }
        catch (RuntimeException e)
        {
            // any other refusal of the view build (an InvalidJoinedDomainException of a later
            // entry's split domain, …) is the rule's ERROR through the outer catch; the WARNINGs
            // collected before it are still logged (T2 confirmation look, LOW-2)
            logKeyDropWarnings(keyDropWarnings);
            throw e;
        }
        RuleExecutionResult stageBOutcome = stageBGate(rule, table, varWildcardPrefix != null,
                ruleId, message, foreignInventory(resolver, ruleId), stageBSuppressed,
                mergedView != null ? mergedView.view().getMetaData() : null);
        if (stageBOutcome != null)
        {
            if (stageBOutcome.getStatus() != RuleExecutionStatus.SKIPPED)
            {
                logKeyDropWarnings(keyDropWarnings);
            }
            return stageBOutcome;
        }
        // CJ-2 C59: the WARNINGs also wait for every later skip arm (the hierarchy, the
        // no-provider and the eager unusable-provider SKIPs): logged once the rule evaluates or
        // ends in an ERROR, never for a rule a skip stopped
        try
        {
            if (mergedView != null)
            {
                evalTable = mergedView.table();
                // OD-7 / MET #15: a rule that references a merged column the data cannot supply
                // (a MERGE_ERROR on the column) ERRORs; every other rule on the dataset runs.
                RuleExecutionResult flagged = mergeErrorGate(rule, mergedView, ruleId, message,
                        table);
                if (flagged != null)
                {
                    logKeyDropWarnings(keyDropWarnings);
                    return flagged;
                }
            }

            // ⭐ Wave 0 (PLAN-binding-expressions R10): every binding sits in the variables map, in
            // authored order (Rule.bindingOrder), as a BindingValue — evaluated lazily in the
            // reading
            // context, never before it is read (D-W0-3). The no-provider arms read ProviderNeeds
            // over
            // the bindings' calls' capabilities. (Until runbook W8 an operation binding sat beside
            // it
            // as a memoised supplier over the executor; the operation kind is gone with the
            // carrier.)
            Map<String, Object> variables = Map.of();
            CapabilityGaps capabilityGaps = dictionaryCapabilitySkip(rule, ruleId, message,
                    evalTable, dictionaryProvider, runnableLevels, declaredLevels);
            if (capabilityGaps.wholeRuleSkip() != null)
            {
                return capabilityGaps.wholeRuleSkip();
            }
            List<net.cumba.corej.core.model.CompiledBinding> compiledBindings = rule.bindingOrder();
            if (!compiledBindings.isEmpty())
            {
                RuleExecutionResult noProvider = noProviderSkip(ProviderNeeds.ofBindings(rule),
                        ruleId, message, evalTable, libraryProvider, dictionaryProvider);
                if (noProvider != null)
                {
                    return noProvider;
                }
                Map<String, Object> lazyVars = new LinkedHashMap<>();
                // The bindings' static types ride along as the finding's type source for a binding
                // that answers no value (PLAN-output-variable-null-key-provenance H3,
                // BindingValue.reportedHandOver).
                Map<String, net.cumba.corej.core.expr.typed.ExprType> bindingTypes = rule
                        .staticBindingTypes();
                // P3 review MED-1: and whether a binding's value is the type of a column it reads —
                // the type source of a binding stage A leaves unknown (read_value, max, …).
                Set<String> columnTyped = net.cumba.corej.core.expr.typed.StageAChecker
                        .columnTypedBindings(compiledBindings);
                Map<String, Expr> bindingExpressions = new HashMap<>();
                compiledBindings.forEach(b -> bindingExpressions.put(b.name(), b.expression()));
                for (net.cumba.corej.core.model.CompiledBinding compiled : compiledBindings)
                {
                    net.cumba.corej.core.expr.typed.ExprType staticType = bindingTypes
                            .get(compiled.name());
                    if (staticType == null
                            || staticType == net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN)
                    {
                        // runbook W2 E5: a lifted call over a $ value keeps the scalar function's
                        // declared result as its type source (StageAChecker.liftedTypeSource) — the
                        // one the load gate accepted it on
                        net.cumba.corej.core.expr.typed.ExprType lifted = net.cumba.corej.core.expr.typed.StageAChecker
                                .liftedTypeSource(compiled.expression(), bindingExpressions::get,
                                        bindingExpressions.size());
                        if (lifted != null)
                        {
                            staticType = lifted;
                        }
                    }
                    lazyVars.put(compiled.name(), new BindingValue(compiled, staticType,
                            columnTyped.contains(compiled.name())));
                }
                variables = lazyVars;
            }

            // (Phase 2a2 — the Dataset-Metadata-Check variable injection of dataset_name /
            // dataset_label / record_count / dataset_domain / define_dataset_* / library_dataset_*
            // /
            // DOMAIN — is gone: phase 6 of PLAN-leaf-scope-domain-inference.md. Every bareword
            // canonicalises to its ds_* accessor for every rule, the output-value projection reads
            // the
            // same accessors (ExprCompiler.datasetScopeOperandValue), and no binding ever read
            // the injected entries. Measured 2026-08-22: no shipped rule reads any of those names
            // as a
            // context variable, and the SD0004 DOMAIN-column shape evaluates identically with and
            // without the injection.)

            // Phase 2c is gone (D77): the Check tree — every level of it — was resolved by the
            // specialisation stage at the top of this method, under the same EC-36 policy this site
            // used to apply per execution. The tree read here is already concrete.
            CheckCondition check = rule.getCheck();

            net.cumba.corej.core.expr.typed.TypeExpectations expectations = typeExpectations(rule);
            // PLAN-feature-finding-merge-function-partners FP-D6 / FP-D7: the partners the rule
            // reads through a keyed cross-dataset function — null for every rule without such a
            // call (no cost); the merged view's parts precede them when they are the finding's
            // merge (stampMerge's test, decided once here so every level's sink counts alike)
            MergedEvaluation.Built viewForPartners = mergedView;
            Rule ruleForPartners = rule;
            FunctionPartners.Execution functionPartners = FunctionPartners.forExecution(rule,
                    evalTable,
                    () -> viewForPartners != null && (viewForPartners.mergesDeclaredParts()
                            || readsSuppQualifier(ruleForPartners, viewForPartners))
                                    ? viewForPartners
                                    : null,
                    joinCache != null ? joinCache.mergeStandard()
                            : net.cumba.datatable.merge.MergeStandard.UNKNOWN,
                    domainPrefix);
            // RunFacts: the run's providers (library, define + VLM, dictionaries), define
            // presence, collected-date tokens (DS-D13) and shared index cache
            EvaluationContext ctx = runFacts.builder().table(evalTable).variables(variables)
                    .numericExpectedColumns(expectations.numericDefaultColumns())
                    .numericExpectedDynamicSites(expectations.numericDynamicSites()).ruleId(ruleId)
                    .datasetResolver(resolver).domainPrefix(domainPrefix)
                    .variableWildcardPrefix(varWildcardPrefix).suppMerge(rule.isSuppMergeEnabled())
                    .domainName(evalTable.getMetaData().getName())
                    // EG-CG-W5S-1: the class Scope.Classes was matched against, read by
                    // ds_class("DATA"); every derived context (toBuilder) keeps it
                    .className(datasetClass).evaluationDomain(rule.getEvaluationDomain())
                    // OD-Q3 (a), RV-OD1 L1: codetable=ds_domain() reads only an id the Include
                    // names
                    .scopeDomainsInclude(CodetableTerms.scopeDomainsInclude(rule))
                    .maxErrorsPerRule(maxErrorsPerRule)
                    // RD-27: the run's record-key mode; null follows FindingKeyMode.configured()
                    .findingKeyMode(findingKeyMode).exprCache(exprCache)
                    .checkExprOverride(absentSkip.effectiveCheckExpr())
                    .severityThreshold(severityThreshold)
                    // PLAN-stopped-rule-engine-fixes SR6 (a): the Check's own keyword forms of the
                    // operand-backed calls, so the projection reports what the Check counted
                    .operandForms(rule.operandForms())
                    // PLAN-identity-safe-join-caches D4: the run's wildcard column cache, so every
                    // rule
                    // of a validation run shares it; without a run cache the context's own default
                    // is
                    // used (per-execute scope, still cached).
                    .wildcardColumns(runWildcardColumns(joinCache)).mergedView(mergedView)
                    .functionPartners(functionPartners).build();
            try
            {
                // The rule's joins and its context are built BEFORE the eager "answered but
                // unusable"
                // arms force anything, so every binding has the context it evaluates in.
                if (!compiledBindings.isEmpty())
                {
                    RuleExecutionResult unusable = eagerCompiledBindingSkip(compiledBindings, ctx,
                            ruleId, message, libraryProvider);
                    if (unusable != null)
                    {
                        return unusable;
                    }
                }
                // PLAN-corej-engine-pack-l-gaps T2 E-L1: the run-level reads (the declared
                // collected-date convention, the bound CT's PK parameter terminology) decide their
                // SKIP here, before any row, wherever they stand — a binding, the Precondition,
                // the Check of every level the run asks, a Match_Datasets Filter (T2fix2) — so the
                // verdict never depends on whether an earlier `and` part left a row. An undeclared
                // convention propagates to execute()'s terminal catch, as the read's own throw
                // does.
                RuleExecutionResult runLevel = runLevelSkip(rule, runnableLevels, ctx, ruleId,
                        message, libraryProvider);
                if (runLevel != null)
                {
                    return runLevel;
                }
                // ⭐ `null` for every single-level rule — the entire shipped corpus — so
                // executeAgainst
                // takes the same branch, with the same arguments, that it took before this plan.
                List<CheckLevelPlan> levels = levelSkips == null ? null
                        : buildLevelPlans(rule, runnableLevels, declaredLevels, levelSkips,
                                capabilityGaps.levelGaps(), check, ctx);
                RuleExecutionResult evaluated;
                try
                {
                    evaluated = stampMerge(rule, mergedView, functionPartners,
                            executeAgainst(rule, ruleId, message, check, ctx, levels));
                }
                catch (net.cumba.corej.core.expr.eval.UnusableProviderAnswerException unusable)
                {
                    // PLAN-corej-engine-sdtm-increment-gaps G-415 (ENG-D31): a per-record library
                    // call inline in the Check carries no available(<call>) gate (that gate reads
                    // row 0, and a row's MissingValue is an answer); it decides "the library
                    // cannot serve" itself, before any row is read, and the rule is SKIPPED with
                    // the provider's wording here — as the eager binding arm above skips it
                    return unusableProviderSkip(unusable, libraryProvider, ruleId, message,
                            ctx.getTable());
                }
                // CJ-2 C59: the drops are logged once the outcome is known, and only for a rule
                // that did not SKIP — a skip raised DURING evaluation (an unusable inline Library
                // answer above, an unresolvable codelist, a SKIPPED result) logs none
                // (PF-cumba-corej round 3, RV-PF2 LOW-1: they were logged before evaluation)
                if (evaluated.getStatus() != RuleExecutionStatus.SKIPPED)
                {
                    logKeyDropWarnings(keyDropWarnings);
                }
                return evaluated;
            }
            finally
            {
                // EC-43: exactly one aggregated INFO line per (rule, dataset), whatever the outcome
                // (finding, SKIPPED, or a propagating evaluation error). See logAbsentColumnFolds.
                logAbsentColumnFolds(ruleId, evalTable, ctx);
            }
        }
        catch (net.cumba.corej.core.expr.eval.UnresolvableCodelistException
                | net.cumba.corej.core.expr.eval.UndeclaredRunOptionException skip)
        {
            // CJ-2 C59: execute() turns these into the rule's SKIP — a rule a skip stopped logs no
            // key-drop WARNING (PF-cumba-corej round 2: it did, an undeclared
            // collected_date_convention's run-level SKIP logged "key column … is ignored")
            throw skip;
        }
        catch (RuntimeException e)
        {
            logKeyDropWarnings(keyDropWarnings);
            throw e;
        }
    }


    /**
     * The no-provider SKIP arms ({@code Fix #36} library, {@code KDICT-F1} / {@code Fix #268}
     * dictionary; the T2-residual define arm is the {@link DefineNeed} gate at the top of
     * {@code execute} since EB4): a rule whose <b>bindings</b> need a provider the run does not
     * have reports {@code SKIPPED} before any supplier fires. Read through {@link ProviderNeeds},
     * which sees a compiled binding's provider-capable calls alike
     * ({@code PLAN-binding-expressions} R10); for an operation-only rule it answers exactly what
     * the three per-operation loops it replaced answered, with the same messages in the same order.
     *
     * <p>
     * The dictionary arm (KDICT-F1 / Fix #268): an external-dictionary operation can only answer
     * when a dictionary of its {@code external_dictionary_type} is loaded, and with none loaded the
     * rule would otherwise EXECUTE and silently false-PASS. One required type per dictionary
     * binding, ANDed (the injected inline gate emits one term per distinct type); availability is
     * the TYPE test, not merely a non-null provider; {@code dictionary_available} is excluded
     * because it IS the gate (its arm is total). An operation with no (or blank)
     * {@code external_dictionary_type} is a load error (D13 item 3) and never reaches here. D13
     * item 2 — the SKIP names the state ("not installed", "installed but unusable", "no/absent
     * version selected"), not just the type.
     * </p>
     *
     * @return the SKIPPED result, or {@code null} when every needed provider is present
     */
    private static @Nullable RuleExecutionResult noProviderSkip(ProviderNeeds needs,
            @Nullable String ruleId, @Nullable String message, IDataTable evalTable,
            @Nullable MetadataProvider libraryProvider,
            @Nullable RuntimeDictionaryProvider dictionaryProvider)
    {
        if (libraryProvider == null && needs.library())
        {
            return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                    .violations(List.of()).totalRows(RealRows.count(evalTable))
                    .status(RuleExecutionStatus.SKIPPED)
                    .statusMessage("Rule skipped — no Library access")
                    .providerSkipCause(ProviderSkipCause.STORE_UNSERVABLE).build();
        }
        // (T2-residual's define-set operation arm — define_variable_names / define_key_variables
        // in a binding — is the DefineNeed gate at the top of execute since EB4: the binding's
        // DEFINE capability is read there under its use site's define_available() guard, with the
        // one skip text, so it is never re-asked here.)
        Set<String> unavailableDictionaryTypes = new LinkedHashSet<>();
        for (String dictionaryType : needs.dictionaryTypes())
        {
            if (dictionaryProvider == null || !dictionaryProvider.isAvailable(dictionaryType))
            {
                unavailableDictionaryTypes.add(dictionaryType);
            }
        }
        if (unavailableDictionaryTypes.isEmpty())
        {
            return null;
        }
        StringBuilder skipReason = new StringBuilder("Rule skipped — ");
        for (String type : unavailableDictionaryTypes)
        {
            if (skipReason.length() > "Rule skipped — ".length())
            {
                skipReason.append("; ");
            }
            skipReason.append("external dictionary ").append(type).append(' ')
                    .append(dictionaryProvider == null
                            ? RuntimeDictionaryProvider.notInstalledDetail()
                            : dictionaryProvider.unavailabilityDetail(type));
        }
        // Names no surface: the dictionary functions are registry functions since wave 1, and
        // W3 ports the value / code / decode callables the same way.
        // generated/findings-snapshot.tsv
        // carries the status, not this text (measured 0 rows, review round 1 lane 2; re-measured
        // 0 for either wording, review round 2). The closing clause agrees in number with the
        // clauses before it (review round 2, L-5).
        skipReason.append(unavailableDictionaryTypes.size() == 1
                ? " (the rule needs this external dictionary)"
                : " (the rule needs these external dictionaries)");
        return RuleExecutionResult.builder().ruleId(ruleId).message(message).violations(List.of())
                .totalRows(RealRows.count(evalTable)).status(RuleExecutionStatus.SKIPPED)
                .statusMessage(skipReason.toString()).build();
    }


    /**
     * Runbook W4 DI2 ({@code PLAN-engine-gap-dict-unsupported} Q3, coordinator W4-D11): the eager
     * <b>capability</b> arm. A {@code valid_external_dictionary_hierarchy} call reads its
     * dictionary at the level its child column names ({@code ProviderNeeds.HierarchyRead}); a
     * LOADED dictionary whose house file cannot answer there — converted before DI1 (no
     * {@code hierarchy_by_level}), or a child level the file lacks (LLT / LLTCD on a MedDRA file
     * installed before house format 3) — SKIPs the rule with the reason before any row is read, in
     * a binding or inline in a Check level alike (the inline gate
     * {@code dictionary_available(type)} is per type only). The file stays loaded, so the other
     * dictionary rules on it still answer. A dictionary that is NOT loaded is left to the
     * unavailability arms ({@link #noProviderSkip}, the inline gate), which answer first and name
     * that state; with no provider at all every dictionary rule SKIPs there, so nothing is walked.
     *
     * <p>
     * {@code PLAN-meddra-code-term-pairs} (review MED-7): the same arm gates a
     * {@code valid_external_dictionary_code_term_pair} call on a level-scoped type
     * ({@code ProviderNeeds.PairRead}): a LOADED MedDRA file that cannot answer the pair at its
     * code column's level ({@code answersPairAt}: house format 1, no {@code decodes.PTCD}) SKIPs
     * the rule with {@code pairGapDetail}'s reason, binding, inline and per level alike.
     * </p>
     *
     * <p>
     * PACK I E4 (PI-C13): judged per <b>runnable</b> level. A gap read only by one level of a
     * multi-level rule skips that level ({@link CheckLevelPlan#skipReason}); every runnable level
     * gapped, or a gap in a binding, is the whole-rule SKIP with the union reason, as before.
     * </p>
     *
     * @return the disposition: a whole-rule SKIP, per-level reasons, or {@link CapabilityGaps#NONE}
     */
    private static CapabilityGaps dictionaryCapabilitySkip(Rule rule, @Nullable String ruleId,
            @Nullable String message, IDataTable evalTable,
            @Nullable RuntimeDictionaryProvider dictionaryProvider, List<Severity> runnableLevels,
            SequencedMap<Severity, LevelCheck> declaredLevels)
    {
        if (dictionaryProvider == null)
        {
            return CapabilityGaps.NONE;
        }
        ProviderNeeds bindingNeeds = ProviderNeeds.ofBindings(rule);
        ProviderNeeds needs = bindingNeeds;
        for (CheckCondition level : rule.checkConditions())
        {
            needs = needs.union(ProviderNeeds.ofCondition(level));
        }
        if (needs.hierarchyReads().isEmpty() && needs.pairReads().isEmpty())
        {
            return CapabilityGaps.NONE;
        }
        String unionReason = capabilityGapReason(needs, dictionaryProvider);
        if (unionReason == null)
        {
            return CapabilityGaps.NONE;
        }
        // PACK I E4 (PI-C13): the gap is judged per RUNNABLE level. A binding is read by any
        // level, so a gap in the bindings keeps the whole-rule SKIP with the union reason (named
        // gap: a binding read only by a weaker level); a level below the run threshold is not
        // asked. Precedent: executeLevels, where a level's SKIP is silent while another level
        // evaluates and becomes the rule's reason when none does.
        if (capabilityGapReason(bindingNeeds, dictionaryProvider) != null)
        {
            return CapabilityGaps.wholeRule(ruleId, message, evalTable, unionReason);
        }
        Map<Severity, String> levelGaps = new LinkedHashMap<>();
        for (Severity level : runnableLevels)
        {
            String reason = capabilityGapReason(
                    ProviderNeeds.ofCondition(levelOf(declaredLevels, level).condition()),
                    dictionaryProvider);
            if (reason != null)
            {
                levelGaps.put(level, reason);
            }
        }
        if (levelGaps.isEmpty())
        {
            return CapabilityGaps.NONE;
        }
        if (levelGaps.size() == runnableLevels.size())
        {
            return CapabilityGaps.wholeRule(ruleId, message, evalTable, unionReason);
        }
        return new CapabilityGaps(null, Map.copyOf(levelGaps));
    }

    /**
     * The dictionary-capability disposition (hierarchy and pair reads) of one (rule × dataset)
     * execution: a whole-rule SKIP, or the per-level reasons {@link #buildLevelPlans} hands to
     * {@link CheckLevelPlan#skipReason} (empty when every runnable level can be answered).
     */
    private record CapabilityGaps(@Nullable RuleExecutionResult wholeRuleSkip,
            Map<Severity, String> levelGaps)
    {

        static final CapabilityGaps NONE = new CapabilityGaps(null, Map.of());

        static CapabilityGaps wholeRule(@Nullable String ruleId, @Nullable String message,
                IDataTable evalTable, String reason)
        {
            return new CapabilityGaps(
                    RuleExecutionResult.builder().ruleId(ruleId).message(message)
                            .violations(List.of()).totalRows(RealRows.count(evalTable))
                            .status(RuleExecutionStatus.SKIPPED).statusMessage(reason).build(),
                    Map.of());
        }
    }

    /**
     * The reason {@code needs}' hierarchy and pair reads cannot be answered, or {@code null} when
     * every read can be ({@code answersHierarchyAt}, {@code answersPairAt}), when there is none, or
     * when a needed dictionary type is not loaded at all (left to the unavailability arms, which
     * answer first and name that state). One wording for the whole rule and for a level (PACK I
     * E4).
     */
    private static @Nullable String capabilityGapReason(ProviderNeeds needs,
            RuntimeDictionaryProvider dictionaryProvider)
    {
        if (needs.hierarchyReads().isEmpty() && needs.pairReads().isEmpty())
        {
            return null;
        }
        for (String type : needs.dictionaryTypes())
        {
            if (!dictionaryProvider.isAvailable(type))
            {
                return null;
            }
        }
        StringBuilder skipReason = new StringBuilder("Rule skipped \u2014 ");
        Set<String> types = new LinkedHashSet<>();
        for (ProviderNeeds.HierarchyRead read : needs.hierarchyReads())
        {
            if (dictionaryProvider.answersHierarchyAt(read.type(), read.childLevel()))
            {
                continue;
            }
            if (!types.isEmpty())
            {
                skipReason.append("; ");
            }
            types.add(read.type().toLowerCase(java.util.Locale.ROOT));
            skipReason.append("external dictionary ").append(read.type())
                    .append(" cannot answer the ").append(read.childLevel()).append(" \u2192 ")
                    .append(read.parentLevel() == null ? "?" : read.parentLevel())
                    .append(" hierarchy: ")
                    .append(dictionaryProvider.hierarchyGapDetail(read.type(), read.childLevel()));
        }
        for (ProviderNeeds.PairRead read : needs.pairReads())
        {
            if (dictionaryProvider.answersPairAt(read.type(), read.codeLevel()))
            {
                continue;
            }
            if (!types.isEmpty())
            {
                skipReason.append("; ");
            }
            types.add(read.type().toLowerCase(java.util.Locale.ROOT));
            skipReason.append("external dictionary ").append(read.type())
                    .append(" cannot answer the ").append(read.codeLevel()).append(" \u2194 ")
                    .append(read.termLevel() == null ? "?" : read.termLevel())
                    .append(" code\u2194term pair: ")
                    .append(dictionaryProvider.pairGapDetail(read.type(), read.codeLevel()));
        }
        if (types.isEmpty())
        {
            return null;
        }
        skipReason.append(types.size() == 1 ? " (the rule needs this external dictionary)"
                : " (the rule needs these external dictionaries)");
        return skipReason.toString();
    }


    /**
     * ⭐ The compiled-binding half of the eager "answered but unusable" arm
     * ({@code PLAN-binding-expressions} R10 / §5.2 (c)): every compiled binding that needs a
     * provider ({@link ProviderNeeds#ofExpr}) and no variable cursor is forced here, before the
     * Check runs; a capability-carrying function (or a provider-dependent inline operation) with no
     * usable data raises {@link net.cumba.corej.core.expr.eval.UnusableProviderAnswerException},
     * and the rule reports {@code SKIPPED} with the operation arm's message, naming the function.
     * Without it {@code CDISC-CG0288}'s {@code not empty($VALID_TERM_CODES)} would read an empty
     * answer as {@code false} and the rule would PASS. The forced value is memoised on the binding
     * for this context, so the Check reuses it rather than asking the provider twice.
     *
     * @return the SKIPPED result, or {@code null} when every forced binding answered
     */
    private static @Nullable RuleExecutionResult eagerCompiledBindingSkip(
            List<net.cumba.corej.core.model.CompiledBinding> compiledBindings,
            EvaluationContext ctx, @Nullable String ruleId, @Nullable String message,
            @Nullable MetadataProvider libraryProvider)
    {
        for (net.cumba.corej.core.model.CompiledBinding compiled : compiledBindings)
        {
            ProviderNeeds needs = ProviderNeeds.ofExpr(compiled.expression());
            // EB4: with no Define provider a rule reaching this point passed the DefineNeed gate,
            // so every Define read it holds sits behind a false define_available() guard — the
            // Check never evaluates it, and forcing it here would SKIP the guarded rule after all
            if ((compiled.domain() != null && compiled.domain().varCursor()) || needs.isEmpty()
                    || (needs.define() && ctx.getDefineProvider() == null)
                    || !(ctx.getVariables().get(compiled.name()) instanceof BindingValue value))
            {
                continue;
            }
            try
            {
                value.vector(EvalRun.fullRange(ctx));
            }
            catch (net.cumba.corej.core.expr.eval.UnusableProviderAnswerException unusable)
            {
                return unusableProviderSkip(unusable, libraryProvider, ruleId, message,
                        ctx.getTable());
            }
        }
        return null;
    }


    /**
     * T2 E-L1: {@link RunLevelReads#decide} with a provider refusal turned into the SKIP the read
     * itself would have raised ({@link #unusableProviderSkip}).
     *
     * @return the SKIPPED result, or {@code null} when every run-level read is answerable
     */
    private static @Nullable RuleExecutionResult runLevelSkip(Rule rule,
            List<Severity> runnableLevels, EvaluationContext ctx, @Nullable String ruleId,
            @Nullable String message, @Nullable MetadataProvider libraryProvider)
    {
        try
        {
            RunLevelReads.decide(rule, runnableLevels, ctx);
            return null;
        }
        catch (net.cumba.corej.core.expr.eval.UnusableProviderAnswerException unusable)
        {
            return unusableProviderSkip(unusable, libraryProvider, ruleId, message, ctx.getTable());
        }
    }


    /**
     * The SKIP reason of an "answered but unusable" Library read ({@link #unusableProviderSkip}). A
     * per-call refusal names its own reason first, also on a run whose Library is unavailable:
     * there the refusal is about an answer the run still gave (the
     * {@code corej.degradedDefineFallback} answer), so the run's cause rides along after it instead
     * of standing alone ({@code PLAN-bugfix-finding-keys-null-role} terminal review L2: a role-less
     * key candidate read "no metadata store is configured" alone). Any other read of an unavailable
     * Library names the run's own cause, as every fallback SKIP does.
     */
    private static String libraryStatusMessage(
            net.cumba.corej.core.expr.eval.UnusableProviderAnswerException unusable,
            @Nullable MetadataProvider libraryProvider)
    {
        boolean unavailable = libraryProvider != null && libraryProvider.isLibraryUnavailable();
        if (unusable.isRefusal())
        {
            // C-8b (PLAN-corej-engine-cdash-metadata): a per-call refusal names its reason
            return unavailable ? "Rule skipped — " + unusable.getMessage() + "; "
                    + LibraryAnswerability.unavailableCause(libraryProvider) + " for this run"
                    : "Rule skipped — " + unusable.getMessage();
        }
        if (unavailable)
        {
            // CE-D1 (PLAN-corej-engine-cdash-metadata): the provider's own cause, if named
            return "Rule skipped — " + LibraryAnswerability.unavailableCause(libraryProvider)
                    + " for this run, and " + unusable.function()
                    + " may not be answered from a non-library source";
        }
        // G-350 (ENG-D23): a codetable SKIP names its arm's reason — what to re-seed; so does a
        // reference-list SKIP (PLAN-feature-store-iso3166-countries ISO-D8: re-seed / upgrade)
        return CodetableTerms.NAME.equals(unusable.function())
                || LibraryLists.REFERENCE_TERMS.equals(unusable.function())
                        ? "Rule skipped — " + unusable.getMessage()
                        : "Rule skipped — library returned no data for " + unusable.function();
    }


    /**
     * The SKIPPED result of an "answered but unusable" provider read, worded per provider kind —
     * shared by the eager binding arm ({@link #eagerCompiledBindingSkip}) and the
     * {@code Match_Datasets} Filter (B5 review MED-2), so a Library call skips the rule with one
     * wording wherever it stands.
     */
    private static RuleExecutionResult unusableProviderSkip(
            net.cumba.corej.core.expr.eval.UnusableProviderAnswerException unusable,
            @Nullable MetadataProvider libraryProvider, @Nullable String ruleId,
            @Nullable String message, IDataTable table)
    {
        String statusMessage = switch (unusable.kind())
        {
        case LIBRARY -> libraryStatusMessage(unusable, libraryProvider);
        // PLAN-corej-engine-pack-l-gaps P4 (EG-FSC-01): a Define read's per-call refusal names its
        // reason (ds_is_nonstandard on a Define-XML 2.0), as a Library refusal does
        case DEFINE -> unusable.isRefusal() ? "Rule skipped — " + unusable.getMessage()
                : "Rule skipped — Define-XML returned no data for " + unusable.function();
        case DICTIONARY -> "Rule skipped — the external dictionary returned no data for "
                + unusable.function();
        };
        // review B MED-2: the Library's own cause rides along; a Library that could not be
        // consulted is the store's whatever the function said
        @Nullable
        ProviderSkipCause cause = null;
        if (unusable.kind() == net.cumba.corej.core.expr.eval.ProviderNeed.Kind.LIBRARY)
        {
            cause = libraryProvider != null && libraryProvider.isLibraryUnavailable()
                    ? ProviderSkipCause.STORE_UNSERVABLE
                    : unusable.skipCause();
        }
        return RuleExecutionResult.builder().ruleId(ruleId).message(message).violations(List.of())
                .totalRows(RealRows.count(table)).status(RuleExecutionStatus.SKIPPED)
                .statusMessage(statusMessage).providerSkipCause(cause).build();
    }


    /**
     * {@code PLAN-corej-engine-cdash-metadata} X-1: the SKIP of a FALSE Precondition whose
     * conjunction carries the {@code library_available()} gate (the loader injects it for every
     * inline Library call) on a run whose Library cannot be asked
     * ({@link LibraryAnswerability#libraryAnswerable} is {@code false}). That gate term is then
     * false whatever the rest says, and the fold stops there, before any {@code available(<call>)}
     * term is reached — so the SKIP names the provider's cause, worded as the same call's SKIP in a
     * binding ({@link #unusableProviderSkip}, {@link #noProviderSkip}), instead of "precondition
     * not met". The cause wins over an authored Precondition term, as it does on the binding route,
     * whose eager arm runs before the Precondition.
     *
     * @return the SKIPPED result, or {@code null} when the Precondition carries no Library gate or
     *         the Library can be asked
     */
    private static @Nullable RuleExecutionResult libraryGateSkip(Expr aPrecondition,
            @Nullable MetadataProvider libraryProvider, @Nullable String ruleId,
            @Nullable String message, IDataTable evalTable)
    {
        return libraryGateSkip(aPrecondition, libraryProvider, ruleId, message, evalTable,
                "its Library reads");
    }


    /**
     * {@link #libraryGateSkip(Expr, MetadataProvider, String, String, IDataTable)} naming
     * {@code aUngatedFunction} when no {@code available(<call>)} term of the Precondition names a
     * Library function — a per-record call's, or a {@code Match_Datasets} Filter's (T2fix3), which
     * carry the provider-absent term only.
     */
    private static @Nullable RuleExecutionResult libraryGateSkip(Expr aPrecondition,
            @Nullable MetadataProvider libraryProvider, @Nullable String ruleId,
            @Nullable String message, IDataTable evalTable, String aUngatedFunction)
    {
        if (LibraryAnswerability.libraryAnswerable(libraryProvider))
        {
            return null;
        }
        List<Expr> terms = new ArrayList<>();
        conjuncts(aPrecondition, terms);
        if (terms.stream().noneMatch(t -> t instanceof Expr.Call c && LIBRARY_GATE.equals(c.name())
                && c.args().isEmpty()))
        {
            return null;
        }
        String statusMessage;
        if (libraryProvider == null)
        {
            statusMessage = "Rule skipped — no Library access";
        }
        else
        {
            String function = terms.stream()
                    .filter(t -> t instanceof Expr.Call c && AVAILABLE_GATE.equals(c.name())
                            && c.args().size() == 1 && c.args().get(0) instanceof Expr.Call gated
                            && ProviderNeeds.ofCall(gated).library())
                    .map(t -> ((Expr.Call) ((Expr.Call) t).args().get(0)).name()).findFirst()
                    .orElse(aUngatedFunction);
            statusMessage = "Rule skipped — "
                    + LibraryAnswerability.unavailableCause(libraryProvider) + " for this run, and "
                    + function + " may not be answered from a non-library source";
        }
        return RuleExecutionResult.builder().ruleId(ruleId).message(message).violations(List.of())
                .totalRows(RealRows.count(evalTable)).status(RuleExecutionStatus.SKIPPED)
                .statusMessage(statusMessage).providerSkipCause(ProviderSkipCause.STORE_UNSERVABLE)
                .build();
    }


    /**
     * {@code PLAN-corej-engine-pack-l-gaps} T2fix3: the Precondition's {@code library_available()}
     * gate, decided before the merged view is built for a rule whose {@code Match_Datasets} Filter
     * calls a Library function. The loader injects that term for a Filter's call as for a Check's
     * ({@code RulePackageLoader.injectInlineOperationGates}); the Filter, though, is evaluated
     * while the view is built ({@code MatchFilter.mask}), before {@link #executeAgainst} folds the
     * Precondition, and its {@code and} short-circuits — so on a run whose Library cannot be asked
     * the rule read EXECUTED when no row reached the call and SKIPPED when one did. A FALSE gate
     * term makes the whole Precondition FALSE, so deciding it here gives the rule exactly the
     * result the fold would, one wording whether or not a row reaches the call; the SKIP names the
     * Filter's first Library function when no Check term names one.
     *
     * @return the SKIPPED result, or {@code null} when the Library can be asked, no Filter calls a
     *         Library function, or the Precondition carries no Library gate
     */
    private static @Nullable RuleExecutionResult filterLibraryGateSkip(Rule rule,
            @Nullable MetadataProvider libraryProvider, @Nullable String ruleId,
            @Nullable String message, IDataTable evalTable)
    {
        Expr precondition = rule.getPreconditionExpr();
        if (precondition == null || LibraryAnswerability.libraryAnswerable(libraryProvider)
                || rule.getMatchDatasets() == null)
        {
            return null;
        }
        for (net.cumba.corej.core.model.MatchDataset match : rule.getMatchDatasets())
        {
            Expr filter = match.filterExpr();
            String function = filter != null ? ProviderNeeds.firstLibraryCall(filter) : null;
            if (function != null)
            {
                return libraryGateSkip(precondition, libraryProvider, ruleId, message, evalTable,
                        function);
            }
        }
        return null;
    }

    /** The §9.C Library gate the loader injects for an inline Library call. */
    private static final String LIBRARY_GATE = "library_available";

    /** The §9.C availability gate the loader injects for an inline provider call. */
    private static final String AVAILABLE_GATE = "available";

    /** The terms of {@code anExpr}'s top-level conjunction, nested {@code and}s flattened. */
    private static void conjuncts(Expr anExpr, List<Expr> aOut)
    {
        if (anExpr instanceof Expr.And and)
        {
            and.parts().forEach(part -> conjuncts(part, aOut));
        }
        else
        {
            aOut.add(anExpr);
        }
    }


    /**
     * The Check-evaluation tail of {@link #execute}: everything from the built
     * {@link EvaluationContext} onwards. Split out so the caller can drain the context's EC-43
     * absent-column record in a {@code finally} — every path out of this method is the end of one
     * (rule, dataset) execution.
     */
    private static RuleExecutionResult executeAgainst(Rule rule, @Nullable String ruleId,
            @Nullable String message, CheckCondition check, EvaluationContext initialCtx,
            @Nullable List<CheckLevelPlan> levels)
    {
        EvaluationContext ctx = initialCtx;
        IDataTable evalTable = ctx.getTable();

        // Phase 2e: Precondition guard (Fix #13). When present, evaluate against dataset-level
        // context; false means skip the rule entirely. Scalar $-variables and the dataset-level
        // accessors (ds_name, record_count(), ds_domain) are all available at this point; the
        // injected DOMAIN of Fix #10 is not (deleted, leaf-scope phase 6 — see Phase 2a2 below).
        // All currently-shipping rules leave Precondition null → no-op.
        // P6b + guard-residual D3: native precondition evaluation. The loader raises a
        // fold-equivalent (broadcast-verdict) Precondition to a transient preconditionExpr; the
        // tri-state BroadcastFold decides the skip: FALSE ⇒ skip; TRUE ⇒ continue; UNKNOWN (a
        // runtime per-row / VariableMetadataResult $-ref the fold short-circuits around but
        // cannot decide) ⇒ continue with the main Check — mirroring Python's approach of always
        // attempting the check. A null preconditionExpr means the loader classified the
        // precondition as non-broadcast (row-level): the retired legacy fold could never decide
        // those either ("not fully resolvable ⇒ continue"), so continuing with the main Check
        // preserves the exact pre-retirement (and Python) semantics.
        if (rule.getPrecondition() != null && rule.getPreconditionExpr() != null)
        {
            net.cumba.corej.core.expr.eval.BroadcastFold.Verdict pre = net.cumba.corej.core.expr.eval.BroadcastFold
                    .fold(rule.getPreconditionExpr(), ctx, false);
            // Phase 5 (typed-expression plan): compare the static level against the runtime fold
            // verdict. Observation only — the runtime verdict decides, exactly as before.
            LevelInstrument.onFold(rule, ctx, rule.getPreconditionExpr(), "precondition", pre);
            if (pre == net.cumba.corej.core.expr.eval.BroadcastFold.Verdict.FALSE)
            {
                RuleExecutionResult libraryGate = libraryGateSkip(rule.getPreconditionExpr(),
                        ctx.getLibraryProvider(), ruleId, message, evalTable);
                if (libraryGate != null)
                {
                    return libraryGate;
                }
                return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                        .violations(List.of()).totalRows(RealRows.count(evalTable))
                        .status(RuleExecutionStatus.SKIPPED)
                        .statusMessage("Rule skipped — precondition not met").build();
            }
        }

        // ⭐ PLAN-structural-group-key-check (REG-Q4 QK16 (b) + QK19 (b)): the group key of every
        // domain= grouped call the rule can still evaluate is decided HERE, before any row and on
        // every path (SG-1 (b)) — after the Precondition and every provider SKIP (SG-8: a declared
        // skip beats a structural refusal, D40), before the routing. Key only: no binding, target
        // or filter runs (SG-2). The one-side WARNINGs are logged once, on GroupedAggregate's
        // logger, also when a degenerate key ends the rule in an ERROR.
        List<String> groupKeyWarnings = new ArrayList<>(0);
        try
        {
            GroupKeyPrepass.check(GroupKeyPrepass.sites(rule, ctx, levels), ctx, groupKeyWarnings);
        }
        finally
        {
            GroupedAggregate.logKeyDropWarnings(groupKeyWarnings);
        }

        // Phase 5 (SPEC §8): derive the effective granularity of this (rule, dataset) — the
        // declared Sensitivity as the maximum, the bind-time level as the derivation (D39b-REV).
        // Still observation-only HERE. The D39 fold itself landed in phase 7 (D111): the
        // absent-column leaf folds inside BroadcastFold (bindColumnLevel), so the all-absent
        // check reports one dataset-level finding without this observation routing anything.
        Expr granularityExpr = checkExprOf(rule, ctx);
        if (granularityExpr != null)
        {
            LevelInstrument.onEffectiveGranularity(rule, ctx, granularityExpr);
        }

        // Group sensitivity is orthogonal — handle separately.
        // Grouping.Variables is the single driver (plan §2.4, Q5): load gate 3b makes the two
        // fields agree by construction — Group without grouping variables, or grouping variables
        // under any other Sensitivity, is now a load error — so testing Sensitivity as well would
        // only restate what the gate already guarantees, and would silently ignore the grouping on
        // a rule whose Sensitivity was derived rather than authored.
        List<String> ruleGrouping = rule.effectiveGroupingVariables();
        boolean grouped = ruleGrouping != null && !ruleGrouping.isEmpty();

        // ⭐ Plan C §3.4 — the SINGLE-LEVEL path is not "a loop that happens to run once": it is
        // literally the pre-Plan-C call, with the pre-Plan-C arguments, on a context carrying no
        // level plan. Every shipped rule takes it.
        if (levels == null)
        {
            if (grouped)
            {
                return executeGrouped(rule, ruleId, message, check, ctx);
            }
            return executeUnified(rule, ruleId, message, check, ctx);
        }
        // Both the Precondition gate above and the grouping routing decision have now been made
        // ONCE, before any level — §3.4: they are properties of the rule, not of a level.
        return executeLevels(rule, ruleId, message, ctx, levels, grouped);
    }


    /**
     * The multi-level evaluation of Plan C &#167;3.4 — an <b>outer loop</b> over the rule's
     * declared levels, strictest first, around the unchanged single-level chain.
     *
     * <p>
     * <b>Why a loop here rather than per-level threading inside the three entry points.</b>
     * {@code executeUnified} / {@code evaluateVariableValueNative} / {@code executeGrouped} are hot
     * and deeply woven — they were shared with {@code CohortRunner} too, before its retirement
     * ({@code PLAN-retire-cohort-runner.md}); threading a level through them would make the
     * single-level path a special case of new code. Looping here makes the single-level path
     * <em>provably</em> the old code (see {@link #executeAgainst}) and each level's evaluation
     * exactly what a one-level rule with that Check would have produced.
     * </p>
     *
     * <p>
     * <b>First claim wins, per finding unit</b> (&#167;3.4 step 4): a unit a stricter level already
     * claimed is not re-reported by a weaker one, and the surviving {@link Violation} is stamped
     * with the claiming level. The unit key is {@link FindingUnit}.
     * </p>
     *
     * <p>
     * &#9940;&#9940; <b>First claim is CROSS-level only — it never deduplicates within one
     * level.</b> The claimed set consulted while a level runs holds the units of the levels
     * <em>already finished</em>; this level's own units join it only once the level completes.
     * Within one level the de-duplication is the emit sites' ({@code PLAN-merged-evaluation-table}
     * §3.8, MET #22, W3e): on a table whose rows repeat a primary record, two expanded rows that
     * report the same thing — equal unit, {@code values} and the identities of the merged cells —
     * are ONE finding, claimed by {@link ViolationSink#claim} at the site, the first occurrence
     * kept; findings that differ (a different related record's value printed) stay N findings on
     * one primary row. So a level's violations are distinct findings by construction, and this loop
     * must not collapse them a second time.
     * </p>
     *
     * <p>
     * <b>The unit on an expanded table</b> (P-5): the producing site stamps today's unit plus the
     * merged-cell part of the finding's §3.8 identity ({@link Violation.Unit.Row#onMerged},
     * {@link FindingIdentity.Key#cells()}) — a weaker level's finding that prints a <em>different
     * related record</em> of a primary row a stricter level claimed is a different finding and
     * survives; one that prints the same thing is the same unit and is claimed, whichever merged
     * row each level fired on first (T2 review MED-1: the claiming merged row made the count depend
     * on the related records' order, and widening a weaker level lowered it). Never the level,
     * never the whole {@code values} map (grouped anchors differ per level, see
     * {@link FindingUnit}).
     * </p>
     *
     * <p>
     * <b>The findings cap is per RULE, not per level</b> ({@link ViolationSink}): each level
     * materialises at most the cap, the levels are merged, and the merged list is capped once. When
     * no level truncated — every case that matters — {@code totalViolationCount} is exactly the
     * merged size; when a level did truncate, first-claim can only be applied to the part it
     * materialised, so the count is that level's true total minus the duplicates actually seen,
     * i.e. an upper bound. Stated rather than hidden.
     * </p>
     *
     * <p>
     * <b>Status.</b> An evaluation ERROR at any level is the rule's ERROR (it is a defect, not a
     * verdict). A level that SKIPs — a provider it needs is absent, or a hierarchy gap of its own
     * ({@link CheckLevelPlan#skipReason}) — contributes nothing; the rule reports SKIPPED only when
     * no level evaluated at all, naming the first reason. When another level did evaluate, the
     * EXECUTED result's status message names every skipped level and its reason, and the skip is
     * logged (PACK I review fold M1: a skipped level left no trace — swapped levels reported
     * EXECUTED with zero findings, the same false assurance the threshold gate argues against).
     * </p>
     */
    private static RuleExecutionResult executeLevels(Rule rule, @Nullable String ruleId,
            @Nullable String message, EvaluationContext ctx, List<CheckLevelPlan> levels,
            boolean grouped)
    {
        List<Violation> merged = new ArrayList<>();
        // PLAN-feature-finding-merge-view FMV-D15: this loop drops, merges and caps a level's
        // violations, so the partner rows are re-aligned here, row by surviving violation
        LevelPartners mergedPartners = new LevelPartners();
        Set<FindingUnit> claimed = new LinkedHashSet<>();
        long total = 0;
        long totalRows = RealRows.count(ctx.getTable());
        RecordKeyResolver.KeySource keySource = RecordKeyResolver.KeySource.NONE;
        // The levels that could not be evaluated, with their reasons, in ladder order: the rule's
        // SKIPPED reason when none evaluated, the EXECUTED result's status message otherwise
        // (review fold M1 of PACK I E4 — a skipped level leaves a trace either way).
        SequencedMap<Severity, @Nullable String> skippedLevels = new LinkedHashMap<>();
        int evaluated = 0;
        // PLAN-present-empty-column-fold: the merged result carries Message_Folded when every
        // level that contributed a finding folded or collapsed (its own result says so: a level's
        // result message is Message_Folded iff the fold or the collapse produced it, Q6 / P4);
        // the report resolves the message per finding anyway (ValidationReportBuilder.messageOf,
        // keyed on the DATASET_FOLDED unit). A rule without the key never folds, so nothing to
        // merge under.
        String foldedMessage = rule.getOutcome() == null ? null
                : rule.getOutcome().getMessageFolded();
        boolean allContributorsFolded = foldedMessage != null;
        boolean anyContributor = false;

        for (CheckLevelPlan level : levels)
        {
            if (level.collapsed())
            {
                // Fix #222 folded this level's whole Check to false: it can claim nothing, so
                // evaluating it would be a guaranteed-empty pass over the dataset.
                continue;
            }
            if (level.skipReason() != null)
            {
                // PACK I E4: this level alone reads a hierarchy its dictionary cannot answer —
                // treated exactly like a level whose result is SKIPPED (below): named on the
                // EXECUTED result while another level evaluates, the rule's reason when none does.
                skippedLevels.putIfAbsent(level.level(), level.skipReason());
                continue;
            }
            EvaluationContext levelCtx = ctx.toBuilder().checkExprOverride(level.expr())
                    .levelPlan(level).build();
            RuleExecutionResult result = grouped
                    ? executeGrouped(rule, ruleId, message, level.condition(), levelCtx)
                    : executeUnified(rule, ruleId, message, level.condition(), levelCtx);
            // ⚑ Read through isError()/isSkipped(), never `getStatus() == RuleExecutionStatus.
            // ERROR`: the rulespec suite's ExpectedErrorsTest counts the lines of this file that
            // name that constant, as its census of the engine's ERROR-PRODUCING sites. This loop
            // produces no new ERROR — it propagates a level's — and must not inflate that census.
            if (result.isError())
            {
                return result;
            }
            if (result.isSkipped())
            {
                skippedLevels.putIfAbsent(level.level(), result.getStatusMessage());
                continue;
            }
            evaluated++;
            totalRows = Math.max(totalRows, result.getTotalRows());
            if (!result.getViolations().isEmpty())
            {
                anyContributor = true;
                if (!Objects.equals(result.getMessage(), foldedMessage))
                {
                    allContributorsFolded = false;
                }
            }
            if (keySource == RecordKeyResolver.KeySource.NONE)
            {
                keySource = result.getKeySource();
            }
            long dropped = 0;
            // ⛔⛔ First-claim is a CROSS-level rule and NOTHING ELSE. The set consulted below is
            // the set of units claimed by the levels ALREADY DONE; this level's own units are
            // accumulated into `claimedHere` and folded in only once the level completes. A
            // level's own violations are distinct findings by construction — the emit sites
            // already collapsed equal findings of an expanded table (§3.8, W3e), and the ones left
            // carry distinct units (an expanded row's unit names its identity's merged cells, P-5,
            // T2 MED-1 — theCrossLevelUnitIsTheFindingIdentityNotTheClaimingRow). Pinned by
            // RuleCheckLevelsExecutionTest's oneLevelReportsEachDistinctFindingOnce,
            // aWeakerRungStillDoesNotReReportAStricterRungsUnit,
            // expandedJoinRowsAreOneFindingAtTheClaimingRungAndTheWeakerRungAddsNone and
            // aWeakerRungKeepsAFindingOnADifferentRelatedRecord.
            List<FindingUnit> claimedHere = new ArrayList<>();
            ViolationPartners levelPartners = result.getPartnerRows();
            List<Violation> levelViolations = result.getViolations();
            for (int i = 0; i < levelViolations.size(); i++)
            {
                Violation v = levelViolations.get(i);
                FindingUnit unit = FindingUnit.of(v);
                if (claimed.contains(unit))
                {
                    dropped++;
                    continue;
                }
                claimedHere.add(unit);
                mergedPartners.add(merged.size(), levelPartners, i);
                // The surviving violation is the level's own, re-stamped with the claiming level
                // and NOTHING else changed: withLevel copies every sibling field. Until
                // PLAN-finding-values-record-level-only (§7 M3) this rebuilt with the 7-arg
                // constructor and silently dropped groupKey (no shipped multi-level rule groups,
                // so no finding moved — measured: 4 multi-level rules, none with a Grouping).
                merged.add(v.withLevel(level.level()));
            }
            claimed.addAll(claimedHere);
            // `dropped` counts only what a STRICTER level had already claimed, so the arithmetic
            // still subtracts exactly the cross-level re-reports and never a within-level pair.
            total += Math.max(0, result.getViolationCount() - dropped);
        }

        if (evaluated == 0)
        {
            String skipReason = skippedLevels.values().stream().filter(Objects::nonNull).findFirst()
                    .orElse(null);
            return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                    .violations(List.of()).totalRows(totalRows).status(RuleExecutionStatus.SKIPPED)
                    .statusMessage(skipReason != null ? skipReason
                            : "Rule skipped — no declared check level could be evaluated on this "
                                    + "dataset")
                    .build();
        }
        // Math.max mirrors ViolationSink's defence: a raw negative cap would make subList throw.
        int cap = Math.max(0, ctx.getMaxErrorsPerRule());
        List<Violation> capped = merged.size() <= cap ? merged : merged.subList(0, cap);
        String mergedMessage = anyContributor && allContributorsFolded ? foldedMessage : message;
        String levelSkips = skippedLevels.isEmpty() ? null : describeSkippedLevels(skippedLevels);
        if (levelSkips != null)
        {
            LOGGER.log(System.Logger.Level.INFO, "[{0}] {1}", ruleId != null ? ruleId : "?",
                    levelSkips);
        }
        return RuleExecutionResult.builder().ruleId(ruleId).message(mergedMessage)
                .violations(List.copyOf(capped)).partnerRows(mergedPartners.build(capped.size()))
                .totalViolationCount(Math.max(total, merged.size())).totalRows(totalRows)
                .keySource(keySource).statusMessage(levelSkips).build();
    }

    /**
     * The partner rows of {@link #executeLevels}'s merged violation list, kept aligned with it
     * ({@code PLAN-feature-finding-merge-view} FMV-D15): each surviving violation's entries are
     * copied from its level's {@link ViolationPartners}, a level that recorded none (a dataset
     * verdict, a Group finding) contributes fillers, and nothing is allocated until some level
     * carries partner rows — every rule without a merge.
     */
    private static final class LevelPartners
    {

        private int @Nullable [] rows;

        private int partCount;

        /**
         * Records the entries of the violation about to join the merged list at {@code position}.
         *
         * @param position
         *            the merged list's size before the violation is added
         * @param level
         *            the level's partner rows, or {@code null}
         * @param violation
         *            the violation's index in the level's own list
         */
        void add(int position, @Nullable ViolationPartners level, int violation)
        {
            int[] slab = rows;
            if (slab == null)
            {
                if (level == null)
                {
                    return;
                }
                // the first level with partner rows: the earlier levels' violations had none
                partCount = level.partCount();
                slab = new int[Math.max(16, position + 1) * partCount];
                for (int i = 0; i < position; i++)
                {
                    ViolationPartners.fill(slab, i * partCount, partCount);
                }
            }
            else if (level != null && level.partCount() != partCount)
            {
                throw new IllegalStateException("the levels of one rule share one merged view: "
                        + partCount + " parts so far, now " + level.partCount());
            }
            int at = position * partCount;
            if (at + partCount > slab.length)
            {
                slab = java.util.Arrays.copyOf(slab, Math.max(at + partCount, slab.length * 2));
            }
            rows = slab;
            if (level == null)
            {
                ViolationPartners.fill(slab, at, partCount);
            }
            else
            {
                level.copyTo(violation, slab, at);
            }
        }


        /** The partner rows of the first {@code size} merged violations, or {@code null}. */
        @Nullable
        ViolationPartners build(int size)
        {
            int[] slab = rows;
            return slab == null ? null
                    : new ViolationPartners(partCount,
                            java.util.Arrays.copyOf(slab, size * partCount));
        }
    }

    /**
     * The EXECUTED result's status message when a declared level could not be evaluated while
     * another did (PACK I review fold M1 of E4): one clause per skipped level, in ladder order,
     * each naming the level and its reason without the reason's own {@code "Rule skipped — "} lead
     * — e.g. {@code "Rule executed; check level WARNING skipped — external dictionary meddra
     * cannot answer the HLT → SOC hierarchy: …"}. The report keeps it as a {@code Skipped_Rules}
     * row of the executed pair ({@code ValidationReportBuilder.add}).
     */
    private static String describeSkippedLevels(SequencedMap<Severity, @Nullable String> skipped)
    {
        StringBuilder sb = new StringBuilder("Rule executed");
        for (Map.Entry<Severity, @Nullable String> e : skipped.entrySet())
        {
            String reason = e.getValue() == null ? "no reason given" : e.getValue();
            if (reason.startsWith(SKIP_LEAD))
            {
                reason = reason.substring(SKIP_LEAD.length());
            }
            // name(): the level as the Check declares it ("ERROR", "WARNING"), not the JSON value
            sb.append("; check level ").append(e.getKey().name()).append(" skipped — ")
                    .append(reason);
        }
        return sb.toString();
    }

    /** The lead every whole-rule skip reason carries; a skipped level's clause drops it. */
    private static final String SKIP_LEAD = "Rule skipped — ";

    /**
     * The <b>finding unit</b> first-claim is keyed on (Plan C &#167;3.4 step 4): the
     * {@linkplain Violation.Unit unit discriminator} the <em>producing</em> site stamped on the
     * violation (every in-level producer stamps one).
     *
     * <p>
     * &#9733; <b>Why the stamp, not the tuple.</b> The tuple is the finding as materialised, and
     * three producing paths materialise the <em>same</em> unit differently — or different units
     * identically:
     * </p>
     * <ul>
     * <li><b>Grouped rules</b> ({@code executeGrouped}) anchor a failing group at <em>the running
     * level's</em> first flagged row. Two levels flagging different rows of one group would give
     * two keys — the same group reported twice, once per level. The stamp is the group's resolved
     * key tuple, which every level of one rule shares (the {@code Grouping} block is
     * rule-level).</li>
     * <li><b>Dataset verdicts</b> ({@code datasetBroadcastResult}, the collapsed {@code {}} branch)
     * emit {@code (0, values)} with no row identity, while the row path emits the real row with
     * {@code usubjid}/{@code seq} — colliding with a genuine row-0 finding on a
     * {@code USUBJID}-less domain and double-reporting elsewhere. The stamps are disjoint types
     * ({@code Dataset} vs {@code Row}), so neither can happen.</li>
     * <li><b>Per-variable paths</b> ({@code buildVariableViolation},
     * {@code addVariableRowViolations}) carry the column identity in {@code values} only when the
     * author projects {@code variable_name}; excluded, two columns firing on one row collapse to
     * one key and a finding is silently lost. The stamp is (column, row) regardless of the
     * projection.</li>
     * </ul>
     *
     * <p>
     * Every in-level producer stamps its violations (the row, grouped, dataset and per-variable
     * sites), so an unstamped violation here is an engine defect and fails loudly — the former
     * tuple fallback had no reachable producer (CJ-2 C61).
     * </p>
     */
    private record FindingUnit(Violation.Unit unit)
    {

        static FindingUnit of(Violation v)
        {
            Violation.Unit stamped = Objects.requireNonNull(v.getUnit(),
                    "an in-level violation carries its finding-unit stamp");
            // The dataset unit's `folded` flag away: a fold and a plain dataset verdict of one rule
            // are the same unit for the first claim (Violation.Unit.DATASET_FOLDED), the flag only
            // picks the message.
            return new FindingUnit(
                    stamped instanceof Violation.Unit.Dataset ? Violation.Unit.DATASET : stamped);
        }
    }

    /**
     * The finding-unit stamp for <em>this</em> execution: {@code unit}'s value on a per-level
     * execution, {@code null} on the single-level path.
     *
     * <p>
     * The stamp is consulted only by {@link #executeLevels}' first-claim, and the single-level path
     * — which never reaches that loop — must stay <em>provably</em> the pre-Plan-C code, so its
     * violations are left bit-identical (no stamp) rather than carrying a field nothing reads.
     * </p>
     */
    private static Violation.@Nullable Unit stamp(EvaluationContext ctx,
            java.util.function.Supplier<Violation.Unit> unit)
    {
        return ctx.getLevelPlan() == null ? null : unit.get();
    }


    /**
     * The compiled expression of one declared check level; only ever called on a rule that declared
     * a level map ({@link Rule#getCheckLevelExprs()} non-null — a one-entry map included).
     */
    private static Expr levelExprOf(Rule rule, Severity level)
    {
        return Objects.requireNonNull(
                Objects.requireNonNull(rule.getCheckLevelExprs(), "multi-level rule").get(level),
                "compiled expression for level " + level);
    }


    /**
     * The merged {@code Fix #222} decision when <b>every</b> runnable level collapsed, else
     * {@code null}.
     *
     * <p>
     * The reason names the union of the responsible datasets across the levels, so a reader is told
     * everything that contributed rather than whichever level happened to be first.
     * </p>
     */
    private static AbsentDatasetSkip.@Nullable Decision allLevelsCollapsed(
            Map<Severity, AbsentDatasetSkip.Decision> levelSkips)
    {
        if (levelSkips.isEmpty())
        {
            return null;
        }
        Set<String> suppressed = new LinkedHashSet<>();
        Set<String> unsupplied = new LinkedHashSet<>();
        for (AbsentDatasetSkip.Decision decision : levelSkips.values())
        {
            if (!decision.collapsed())
            {
                return null;
            }
            suppressed.addAll(decision.suppressedDatasets());
            unsupplied.addAll(decision.unsuppliedDatasets());
        }
        return new AbsentDatasetSkip.Decision(null, List.copyOf(suppressed),
                List.copyOf(unsupplied), true);
    }


    /**
     * Builds one {@link CheckLevelPlan} per runnable level (Plan C &#167;3.4) — the per-level facts
     * {@link #executeLevels} and the entry points read in place of the rule's own fields.
     *
     * <p>
     * Two things are computed <b>once, across the levels</b>, and shared by all of them:
     * </p>
     * <ul>
     * <li>the projected {@code Output_Variables} — &#167;3.3 makes {@code Outcome.Output_Variables}
     * a property of the rule, so a finding must carry the same columns whichever level claims
     * it;</li>
     * <li>the evaluation domain — the join over the levels' <em>effective</em> expressions, so the
     * cursor shape (and therefore the finding unit) does not change between levels of one rule. The
     * join is taken over the post-suppression expressions for the same reason {@link #domainOf}
     * re-infers on a {@code Fix #222} override: a folded leaf can take a cursor with it.</li>
     * </ul>
     */
    private static List<CheckLevelPlan> buildLevelPlans(Rule rule, List<Severity> runnable,
            SequencedMap<Severity, LevelCheck> declared,
            Map<Severity, AbsentDatasetSkip.Decision> skips, Map<Severity, String> capabilityGaps,
            CheckCondition strictestResolved, EvaluationContext ctx)
    {
        Severity strictest = declared.firstEntry().getKey();
        Map<Severity, CheckCondition> conditions = new LinkedHashMap<>();
        Map<Severity, Expr> effective = new LinkedHashMap<>();
        for (Severity level : runnable)
        {
            // D77: every level's condition was resolved by the specialisation stage, so the
            // declared tree IS the concrete tree; the strictest entry reuses the caller's
            // reference for identity with the main-path Check.
            CheckCondition condition = level == strictest ? strictestResolved
                    : levelOf(declared, level).condition();
            conditions.put(level, condition);
            AbsentDatasetSkip.Decision decision = decisionOf(skips, level);
            Expr override = decision.effectiveCheckExpr();
            effective.put(level, override != null ? override : levelExprOf(rule, level));
        }

        List<String> outputVars = rule.effectiveOutputVariablesOrAuthored();
        if (outputVars.isEmpty())
        {
            outputVars = inferredOutputVariables(rule, conditions.values(),
                    ctx.getTable().getMetaData());
        }

        Domain domain = null;
        for (Expr levelExpr : effective.values())
        {
            Domain levelDomain = net.cumba.corej.core.expr.eval.DomainScan.infer(levelExpr,
                    net.cumba.corej.core.expr.eval.BindingDomains.forRule(rule));
            domain = domain == null ? levelDomain : domain.join(levelDomain);
        }

        List<CheckLevelPlan> plans = new ArrayList<>(runnable.size());
        for (Severity level : runnable)
        {
            plans.add(new CheckLevelPlan(level,
                    Objects.requireNonNull(conditions.get(level), "resolved condition"),
                    Objects.requireNonNull(effective.get(level), "effective expression"),
                    decisionOf(skips, level).collapsed(),
                    Objects.requireNonNull(domain, "at least one runnable level"), outputVars,
                    capabilityGaps.get(level)));
        }
        return plans;
    }


    /** The declared level, which {@code runnable} guarantees is present. */
    private static LevelCheck levelOf(SequencedMap<Severity, LevelCheck> aDeclared, Severity aLevel)
    {
        return Objects.requireNonNull(aDeclared.get(aLevel), "declared level " + aLevel);
    }


    /** The level's {@code Fix #222} decision, which {@code runnable} guarantees is present. */
    private static AbsentDatasetSkip.Decision decisionOf(
            Map<Severity, AbsentDatasetSkip.Decision> aSkips, Severity aLevel)
    {
        return Objects.requireNonNull(aSkips.get(aLevel), "absent-dataset decision for " + aLevel);
    }

    // ---- Unified three-level execution ----


    /**
     * The Check expression to evaluate for <em>this</em> (rule, dataset) execution: the context's
     * {@code checkExprOverride} when {@code Fix #222} suppressed a reading of an absent,
     * already-reported foreign dataset, else the rule's own compiled {@code checkExpr}.
     *
     * <p>
     * Every {@code checkExpr} read on the execution path goes through this accessor — reading
     * {@link Rule#getCheckExpr()} directly would evaluate the unsuppressed tree and re-introduce
     * the flood the fix removes. The override lives on the context, not the rule, because a Rule
     * instance is shared across datasets and across the parallel dataset fan-out.
     * </p>
     */
    static @Nullable Expr checkExprOf(Rule rule, EvaluationContext ctx)
    {
        Expr override = ctx.getCheckExprOverride();
        return override != null ? override : rule.getCheckExpr();
    }


    /**
     * The {@code Output_Variables} this execution projects: the level plan's shared list on a
     * multi-level rule — &#167;3.3 makes {@code Outcome.Output_Variables} a property of the rule,
     * so a finding carries the same columns whichever level claimed it — else the per-execution
     * projection off {@code check}.
     */
    private static List<String> outputVariablesOf(Rule rule, CheckCondition check,
            EvaluationContext ctx)
    {
        CheckLevelPlan plan = ctx.getLevelPlan();
        return plan != null ? plan.outputVariables()
                : projectedOutputVariables(rule, check, ctx.getTable().getMetaData());
    }


    /**
     * The evaluation domain of the Check <em>this</em> execution evaluates: the rule's cached
     * {@link Rule#getEvaluationDomain()} for its own {@code checkExpr}, re-inferred for a
     * {@code Fix #222} override (the suppressed tree may have lost a cursor with its folded leaf).
     */
    private static Domain domainOf(Rule rule, EvaluationContext ctx, Expr checkExpr)
    {
        CheckLevelPlan plan = ctx.getLevelPlan();
        if (plan != null)
        {
            // Plan C §3.3 step 2: every level of one rule evaluates over the SAME cursor shape —
            // the join, computed once in buildLevelPlans — so first-claim compares like with like
            // instead of a row against a cell.
            return plan.domain();
        }
        Domain cached = rule.getEvaluationDomain();
        if (cached != null && checkExpr == rule.getCheckExpr())
        {
            return cached;
        }
        return net.cumba.corej.core.expr.eval.DomainScan.infer(checkExpr,
                net.cumba.corej.core.expr.eval.BindingDomains.forRule(rule));
    }


    /**
     * Row-level native evaluation (the legacy {@code CheckEvaluator} is retired): the compiled
     * {@code checkExpr} — guaranteed non-null by {@code executeUnified}'s no-native-form gate —
     * evaluates over the run's row range. P3c: the gate no longer keys on row-basedness — for a
     * non-row-based rule the caller collapses the bits to ONE violation via {@code nextSetBit(0)}.
     * P7 (decision 2 — NO FALLBACK): a native evaluation error propagates; the upstream contract
     * (LibraryValidator / StudyValidationService catch RuntimeException) converts it into a rule
     * ERROR result — surfacing the native bug instead of masking it.
     */
    private static BitSet evaluateRowLevel(Rule rule, EvaluationContext evalCtx)
    {
        return net.cumba.corej.core.expr.eval.NativeExprEvaluator.evaluate(Objects.requireNonNull(
                checkExprOf(rule, evalCtx), "checkExpr (guarded by executeUnified)"), evalCtx);
    }


    private static RuleExecutionResult executeUnified(Rule rule, @Nullable String ruleId,
            @Nullable String message, CheckCondition check, EvaluationContext ctx)
    {
        List<String> outputVars = outputVariablesOf(rule, check, ctx);
        ViolationSink violations = new ViolationSink(ctx.getMaxErrorsPerRule());
        DataTableMeta meta = ctx.getTable().getMetaData();

        // Guard-residual D2/D2b — the general native dataset-level fold, the native sibling of
        // the legacy Step-1 partialEvaluateDataset fold-to-constant return below. The tri-state
        // BroadcastFold evaluates dataset-constant leaves (presence facts, dataset facts,
        // runtime-scalar $-comparisons, and — since D111 — leaves dataset-level by ABSENCE) and
        // short-circuits with exact Kleene logic (one dataset-level violation on TRUE, none on
        // FALSE), even around a runtime per-row / VariableMetadataResult $-ref it cannot
        // evaluate (UNKNOWN). On UNKNOWN the regular dispatch continues: the row / per-variable
        // native paths evaluate the same full checkExpr (per-row binding resolution
        // included).
        //
        // ⭐⭐ THE FOLD IS UNCONDITIONAL (owner, 2026-09-16, phase 7). It used to be gated on
        // whether the LEGACY engine could also have seen this Check — first by reading the
        // authored tree's shape (`!(authored instanceof CheckConditionExpression)`), then, when
        // phase 7 made that true of every rule at once, by a load-time flag computed with
        // ExprLowering. Both spellings asked the same question — "would the retired engine have
        // folded this?" — and the owner ruled that question out of the engine along with the
        // representation behind it: no pre-expression, leaf-based engine code remains, so there is
        // nothing left for a carve-out to be faithful to. Every rule with a compiled expression
        // now folds, and the fold's own tri-state Kleene logic decides — which is the boundary
        // that was always doing the real work.
        //
        // ⭐⭐ THE ABSENT-COLUMN ARM IS OPT-IN (owner, 2026-10-05, PLAN-message-folded-corpus-
        // alignment Q6: "I would expect the absent fold does not fire anymore if no
        // Message_Folded is available. Like the all empty fold."). A rule declaring
        // Outcome.Message_Folded folds in full (D111's absent arm included); every other rule
        // folds ABSENT-BLIND (P4): a leaf over an absent column answers UNKNOWN, dataset-constant
        // leaves still decide, and the per-row path below reads the absent column as its type
        // default (EC-43/D76) — one finding per firing record, as the present-but-empty collapse
        // already behaves. Of an opted-in rule's TRUE, P4's discriminator says what decided it:
        // TRUE under the full fold but not under the absent-blind one ⇒ the absence did ⇒ the
        // finding is a FOLD (Unit.DATASET_FOLDED, Message_Folded); TRUE under both ⇒ a
        // dataset-constant leaf did ⇒ a plain dataset verdict (Unit.DATASET, Message). There is
        // no `Message_Folded ?? Message` fallback any more: the message is the unit's.
        //
        // ⚠ Fold in FULL first, for every rule (PACK 4 review MED-1): a FALSE the full fold
        // decides is FALSE on every row of the per-row path too (the same absent-column constants,
        // D111 / EC-43 — P4 equivalence), so an unkeyed rule over an absent column answers "no
        // findings" without a row scan; only a TRUE asks the absent-blind fold what decided it.
        // The instrument sees the full verdict (its FOLD_DECLINED class is about the full fold).
        if (checkExprOf(rule, ctx) != null)
        {
            Expr foldExpr = Objects.requireNonNull(checkExprOf(rule, ctx));
            String messageFolded = rule.getOutcome() == null ? null
                    : rule.getOutcome().getMessageFolded();
            // PLAN-feature-engine-language EL2: the full fold has BOTH data arms on — the absent
            // arm (D111) and the single-value arm (a present SINGLE_VALUE column decides its leaf
            // once, PECF D11); the Keep_Row_Findings columns never single-value-decide (D9)
            Set<String> keepRowFindings = net.cumba.corej.core.expr.eval.EmptyColumnCollapse
                    .resolveKeepRowFindings(rule.getOutcome(), ctx);
            net.cumba.corej.core.expr.eval.BroadcastFold.Verdict full = net.cumba.corej.core.expr.eval.BroadcastFold
                    .fold(foldExpr, ctx, false, false, keepRowFindings);
            // The fold without the single-value arm: what decided a decided Check. The arm only
            // adds decisions (Kleene is monotone in information, and BroadcastFold.foldLeaf decides
            // the absent arm with the arm OFF before it consults the arm, so a call the arm
            // declines keeps the absent arm's decision — the L-Q6 question), so an absent-only
            // decision is the full one; only a full decision the absent-only fold leaves UNKNOWN
            // is the arm's, and a full UNKNOWN is UNKNOWN absent-only too.
            net.cumba.corej.core.expr.eval.BroadcastFold.Verdict absentOnly = full == net.cumba.corej.core.expr.eval.BroadcastFold.Verdict.UNKNOWN
                    ? full
                    : net.cumba.corej.core.expr.eval.BroadcastFold.fold(foldExpr, ctx, false,
                            false);
            // Phase 5 (typed-expression plan): compare the static level against the runtime fold
            // verdict. Observation only — the runtime verdict decides, exactly as before; the
            // disagreement classes are the phase's finding (see LevelInstrument). The instrument
            // compares the static level with the fold it models (no single-value arm — a data-time
            // decision); a single-value decision is observed on its own line (EL2, row 16).
            LevelInstrument.onFold(rule, ctx, foldExpr, "check", absentOnly);
            if (full != absentOnly)
            {
                LevelInstrument.onSingleValueFold(ctx, full);
            }
            if (full == net.cumba.corej.core.expr.eval.BroadcastFold.Verdict.FALSE)
            {
                if (absentOnly != net.cumba.corej.core.expr.eval.BroadcastFold.Verdict.FALSE
                        && net.cumba.corej.core.expr.eval.NativeExprEvaluator.isSupported(foldExpr))
                {
                    // engine-language terminal review A L4: the single-value arm decided FALSE from
                    // ONE conjunct, but the row path would still have raised the column-type ERROR
                    // of another (AESEQ == "1" over a Num AESEQ beside DOMAIN == "XX") — the Check
                    // runs once over a broadcast row, so the gate keeps that ERROR (a mismatch
                    // throws to the execute catch); otherwise the FALSE stands
                    net.cumba.corej.core.expr.eval.NativeExprEvaluator.evaluateBroadcast(foldExpr,
                            ctx);
                }
                return datasetBroadcastResult(ruleId, message, outputVars, ctx, false, false);
            }
            // EL2-Q2 (a) / EL2-P4 / EL2-Q3 (a): a TRUE only the single-value arm decided is
            // reported by the machinery that already owns it — the row path below, where an
            // opted-in Check an emptiness trigger decided collapses to ONE dataset finding under
            // Message_Folded (the present-but-empty collapse, MFCA Q6 — the same one finding, its
            // own log and instrument line) and every other Check, a single-valued guard alone or
            // a 1-row table, reports per row under Message. Reporting it here instead would only
            // duplicate the collapse's decision (taken by precedent: EmptyColumnCollapse stays
            // unchanged, row 17 cut). The arm's own gain is the FALSE above, for every rule.
            if (full == net.cumba.corej.core.expr.eval.BroadcastFold.Verdict.TRUE
                    && absentOnly == net.cumba.corej.core.expr.eval.BroadcastFold.Verdict.TRUE)
            {
                boolean datasetConstant = net.cumba.corej.core.expr.eval.BroadcastFold.fold(
                        foldExpr, ctx, false,
                        true) == net.cumba.corej.core.expr.eval.BroadcastFold.Verdict.TRUE;
                if (datasetConstant)
                {
                    return datasetBroadcastResult(ruleId, message, outputVars, ctx, true, false);
                }
                // Owner refinement 2026-10-07: the absence folds only when EVERY polarity-live
                // empty-family leaf of the Check is decided (its column absent or blank on every
                // record) — `empty(A) or empty(B)` with B absent and A varying is TRUE on every
                // record, but A's leaf still varies, so the rule stays per row (one finding per
                // record, under Message); the collapse below applies the same test.
                if (messageFolded != null && net.cumba.corej.core.expr.eval.EmptyColumnCollapse
                        .everyLiveLeafDecided(foldExpr, ctx, keepRowFindings))
                {
                    return datasetBroadcastResult(ruleId, messageFolded, outputVars, ctx, true,
                            true);
                }
                // absent-decided without the key, or a live leaf still varying: the per-row path
                // below (Q6, the 2026-10-07 refinement)
            }
        }

        // Leaf-scope dispatch (PLAN-leaf-scope-domain-inference.md §3.2, phase 4; formalised as
        // BindingScope in phase 6 of PLAN-typed-expression-engine.md, D8/D41a/D74a): the rule's
        // evaluation domain — the join of its Check leaves' cursor demands, cached at load — picks
        // the native loop. {VAR,ROW} ⇒ per-(variable, row); {VAR} ⇒ per variable; {} ⇒ one
        // broadcast verdict; {ROW} ⇒ the row path below. The retired Rule_Type gates
        // (isVariableValueCheckType / isMetadataCheckType) and the D4/S4 runtime-kind re-routing
        // were all restatements of exactly this: value() is the cell cursor, a var_* accessor /
        // varname() / the variable_name anchor / a VariableMetadataResult $-ref is the variable
        // cursor, a column / dotted / per-row binding read is the row cursor (DomainScan, with
        // BindingDomains mirroring BroadcastFold's runtime instanceof tests). This is the SOLE
        // dispatch; BindingScope.of holds the derivation, and its ROW_PATH case falls through to
        // the row evaluation below.
        Expr checkExpr = checkExprOf(rule, ctx);
        Domain domain = checkExpr == null ? null : domainOf(rule, ctx, checkExpr);
        if (checkExpr != null && domain != null)
        {
            switch (BindingScope.of(domain, checkExpr))
            {
            case PER_VARIABLE_ROW ->
            {
                return evaluateVariableValueNative(rule, ruleId, message, outputVars, ctx, meta);
            }
            case PER_VARIABLE ->
            {
                return evaluateMetadataNative(rule, ruleId, message, outputVars, ctx, meta, true);
            }
            case BROADCAST_METADATA ->
            {
                return evaluateMetadataNative(rule, ruleId, message, outputVars, ctx, meta, false);
            }
            case ROW_PATH ->
            {
                // fall through to the row evaluation below
            }
            }
        }

        // === Step 1: Dataset-level partial evaluation ===
        // The legacy Step-1/Step-3/Step-4 cascade (partialEvaluateDataset fold, per-variable
        // partialEvaluateVariable loop, CheckEvaluator row residue) is retired: the native
        // routing gates above cover every bundled rule (NativeCorpusFullCoverageTest, 0-legacy
        // static + dynamic). Since PACK I E6 a Check the compiler refuses is a LOAD error (the
        // sentinel at the top of this method), on a loaded rule and on every expanded copy alike,
        // so a rule reaching this point without a compiled checkExpr is one that never went
        // through RulePackageLoader.installNativeExpr: a hand-built rule, or a wildcard template
        // run directly instead of through its per-dataset expansion. Reported as a per-rule ERROR
        // rather than silently evaluated on a removed engine.
        if (checkExprOf(rule, ctx) == null)
        {
            return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                    .violations(List.of()).totalRows(RealRows.count(ctx.getTable()))
                    .status(RuleExecutionStatus.ERROR)
                    .statusMessage("Rule error — the Check has no native expression form; the "
                            + "legacy evaluator has been retired")
                    .build();
        }

        // === No variable cursor — straight to row evaluation ===
        // {ROW} per row, {} collapsed. Row-basedness decides per-row findings vs the collapse; it
        // stays keyed on Sensitivity, conjoined with the row cursor — proved equivalent to the
        // retired `RuleType.isValueBased()` conjunct on all 3 797 shipped ids (phase 0, Q9/Q14).
        boolean rowBased = rule.getSensitivity() == Sensitivity.RECORD
                && (domain == null || domain.rowCursor());

        // Zero-row datasets (Fix #349 / EC-89, PLAN-zero-row-routing-rekey.md, owner rulings Q1 /
        // Q5 / 6c-1): a rule still executing here must READ A ROW to decide — every rule that can
        // decide correctly without one (metadata, Define, library-level) has already returned
        // upstream: BroadcastFold's datasetBroadcastResult (where every "no records" twin and all
        // 29 pinned zero-row firers return), the leaf-scope {VAR,ROW} / {VAR} / pure-metadata
        // dispatch, and executeGrouped. So on an empty dataset the rule has nothing to check and
        // falls through to the real 0-row table: evaluateRowLevel yields no bits and both
        // branches below add nothing — EXECUTED with zero findings, never SKIPPED (SKIPPED means
        // "a provider or dataset was absent" and the rulespec status channel reads it that way).
        //
        // The synthetic 1-row ZERO-COLUMN table that used to be substituted here for a
        // non-row-based rule is retired. Measured (GROUNDING-zero-row-rekey-2026-08-23): 23
        // shipped rules reached it and 13 of them — all DOMAIN-column rules — reported a SPURIOUS
        // violation, because on a table with no columns DOMAIN folds absent (EC-43 / R14) and both
        // len(DOMAIN) != n and prefix(dataset_name, n) != DOMAIN become true. The key is the row
        // count alone: "row-reading" is a structural property of having got here, not a fact to
        // re-derive from the domain or an enumerated id set.

        // The row path: the rule's retained native Expr evaluates over the run's row range. The
        // native evaluator is the ONLY backend — the legacy CheckEvaluator is retired — and there
        // is NO runtime fallback (P7, decision 2): a native error propagates and surfaces as the
        // rule's ERROR result.
        BitSet violationBits = evaluateRowLevel(rule, ctx);

        // PLAN-present-empty-column-fold §4.3 — the present-but-empty COLLAPSE, a reporting step
        // on the row path, opt-in via Outcome.Message_Folded (D6): when an empty-family leaf of
        // this Check reads a present column whose content makes the leaf row-constant
        // (EmptyColumnCollapse's truth table; Keep_Row_Findings columns excepted, D9), the
        // per-row result above IS the evaluation of D5's residual on every row, and the rule's
        // verdict is a dataset fact: one DATASET-unit finding iff some row fired, none otherwise.
        // Never on 0 rows (C5); a trigger is a polarity-live empty-family leaf's column, blank on
        // every record OR absent (owner 2026-10-07 — a collapse happens only on a column whose
        // emptiness decides the rule), never a dotted / SUPP-qualifier argument (R5). A rule
        // without the key never collapses.
        String foldedMessage = rule.getOutcome() == null ? null
                : rule.getOutcome().getMessageFolded();
        if (rowBased && foldedMessage != null && ctx.rowCount() > 0)
        {
            Set<String> folded = net.cumba.corej.core.expr.eval.EmptyColumnCollapse.foldableColumns(
                    Objects.requireNonNull(checkExprOf(rule, ctx)), ctx,
                    net.cumba.corej.core.expr.eval.EmptyColumnCollapse
                            .resolveKeepRowFindings(rule.getOutcome(), ctx));
            if (!folded.isEmpty())
            {
                folded.forEach(ctx::noteEmptyColumnCollapse);
                LevelInstrument.onCollapse(rule, ctx, folded);
                return collapsedResult(ruleId, foldedMessage, outputVars, ctx, violationBits);
            }
        }

        // EC-40: resolved once for the dataset, reused for every violating row (D8). Only the
        // row-based branch has per-row identity to key, and only a rule that actually fires needs
        // a key at all — resolving eagerly would pay a Define lookup (and, in FULL mode, a whole
        // library variable walk) plus an INFO line for every rule x dataset that reports nothing.
        RecordKeyResolver.RowKeySpec keySpec = rowBased && !violationBits.isEmpty()
                ? keySpecFor(ctx)
                : RecordKeyResolver.RowKeySpec.NONE;

        if (rowBased)
        {
            // Per-row findings: count every violating row (cardinality) but materialise at most the
            // cap, so a high-cardinality rule cannot exhaust the heap (see ViolationSink).
            int card = violationBits.cardinality();
            int visited = 0;
            // §3.8 (MET #22, P-18): on a table whose rows repeat a primary record, a finding equal
            // to one already stored is the same finding — claimed by identity before anything else
            // is built (the values included: the identity decides them, LOW-1), dropped
            // uncounted; null (nothing claimed) on every other table.
            FindingIdentity identity = RealRows.ofRepeating(ctx.getTable()) == null ? null
                    : FindingIdentity.of(ctx, outputVars);
            for (int r = violationBits.nextSetBit(0); r >= 0
                    && violations.wantsMore(); r = violationBits.nextSetBit(r + 1))
            {
                visited++;
                // each set row is visited once: a walk past the cardinality revisits a row and
                // would never end on a table whose identity drops the repeats
                if (visited > card)
                {
                    throw new IllegalStateException(
                            "[" + ruleId + "] the violation walk revisited row " + r);
                }
                long realRow = ctx.getTable().getRealRowIndex(r);
                FindingIdentity.Key key = identity == null ? null
                        : identity.at(ctx.getTable(), r, realRow, null);
                if (key != null && !violations.claim(key))
                {
                    continue;
                }
                Map<String, String> values = extractOutputValues(ctx.getTable(), ctx, outputVars,
                        r);
                RowIdentity ri = readRowIdentity(ctx.getTable(), ctx.getVariableWildcardPrefix(),
                        ctx.getDomainName(), r);
                // P-5 (MED-1): the cross-level unit carries the identity's merged cells, never r
                List<Object> merged = key == null ? null : key.cells();
                // A RECORD-level site (Unit.Row): the raw columns' cells are the finding's values
                // and nothing is listed by name (V1; the shared empty list, no per-row allocation).
                storeRecordLevel(violations, ctx, r,
                        new Violation(realRow, values, ri.usubjid(), ri.seq(),
                                RecordKeyResolver.readRowKeys(ctx.getTable(), keySpec, r), null,
                                stamp(ctx, () -> new Violation.Unit.Row(realRow).onMerged(merged)),
                                null, List.of()));
            }
            // P-6: past the cap the unvisited rows are counted as they are — an upper bound on an
            // expanded table (duplicates included), exact below the cap.
            violations.recordSkipped(card - visited);
        }
        else
        {
            // Dataset-level: single violation if any row fires
            int r = violationBits.nextSetBit(0);
            if (r >= 0)
            {
                // V5 (PLAN-finding-values-record-level-only): a Dataset / Study rule evaluated row
                // by row reports ONE finding at its first firing row — the row index stays (M2,
                // rulings 2/9: the firing row is still named) but the finding is not about that
                // row, so its raw columns are listed by name without a value.
                NameOnlyProjection projected = extractNameOnlyOutputValues(ctx.getTable(), ctx,
                        outputVars, r);
                // r is a real row of the real table: on a 0-row dataset the BitSet is empty and
                // this branch is never entered (Fix #349 retired the synthetic 1-row table).
                // The stamp is the DATASET unit, not the anchor row: this branch is a collapsed
                // {} verdict, and another level of the same rule may reach the same verdict via
                // datasetBroadcastResult or anchor at a different first firing row.
                // D-ROW0 (FOLD-CORE second fold): a {} Check reads no row — every row fires alike
                // (the CDISC-CG0016 $-only shape whose library-bound bindings the fold pre-pass
                // could not decide) — so the anchor names no record: Violation.NO_ROW. A {ROW}
                // Check's first firing row is an offending record and stays named (M2, rulings
                // 2/9); the projection reads row r's frame either way.
                long anchor = domain != null && domain.isBroadcast() ? Violation.NO_ROW
                        : ctx.getTable().getRealRowIndex(r);
                violations.add(new Violation(anchor, projected.values(), null, null, Map.of(), null,
                        stamp(ctx, () -> Violation.Unit.DATASET), null, projected.namedColumns()));
            }
        }

        return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                .violations(violations.stored()).partnerRows(violations.partners())
                .totalViolationCount(violations.total()).totalRows(RealRows.count(ctx.getTable()))
                .keySource(keySpec.source()).build();
    }


    /**
     * Stores a <b>record-level</b> finding ({@code PLAN-feature-finding-merge-view} FMV-D5,
     * FMV-D15): on an execution over a merged view the sink reads the partner record of every part
     * for the finding's evaluation row; every other execution stores as before and allocates
     * nothing. Only the two record-level sites call it — the row path ({@link Violation.Unit.Row})
     * and the per-(variable, row) path ({@link Violation.Unit.Column} with a row); a dataset
     * verdict, a collapsed finding, a finding about a variable and a Group finding name no partner
     * record.
     *
     * @param violations
     *            the execution's sink
     * @param ctx
     *            the context the finding's row was evaluated in
     * @param evalRow
     *            the finding's row on {@code ctx}'s table
     * @param violation
     *            the finding
     */
    private static void storeRecordLevel(ViolationSink violations, EvaluationContext ctx,
            long evalRow, Violation violation)
    {
        FunctionPartners.Execution partners = ctx.getFunctionPartners();
        if (partners != null)
        {
            // PLAN-feature-finding-merge-function-partners: the merged view's parts (when they are
            // the merge) and the function stage's, one fixed part count for the execution
            if (partners.table() == ctx.getTable())
            {
                violations.store(violation, partners, evalRow);
            }
            else
            {
                violations.store(violation);
            }
            return;
        }
        MergedEvaluation.Built view = ctx.getMergedView();
        // a row of the view's own evaluation table is the merged view's row (MergedEvaluation)
        if (view != null && view.table() == ctx.getTable())
        {
            violations.store(violation, view, evalRow);
        }
        else
        {
            violations.store(violation);
        }
    }


    /**
     * Stamps the merge an execution was evaluated on onto its result
     * ({@code PLAN-feature-finding-merge-view} FMV-D1, FMV-R6): every finding of a rule that ran on
     * a merged evaluation view carries the view's descriptor. Applied at the one place the
     * evaluated result leaves {@code execute}, so no result-building site can forget it; a result
     * without a finding, a SKIPPED and an ERROR result carry none.
     *
     * <p>
     * ⚑ A view of the primary's <b>supplemental qualifiers alone</b> is built for every rule on a
     * dataset that has a {@code SUPP--} ({@code Supp_Merge} defaults to on). Such a view is the
     * rule's merge only when the rule names one of its qualifiers — the static reads
     * {@link #mergeErrorGate} judges by ({@link #referencedNames}); a rule that never reads one was
     * not evaluated on merged data, and its findings stay as they were (their report stays
     * {@code Report_Version "2.0"}, FMV-R11).
     * </p>
     *
     * @param rule
     *            the executed rule
     * @param view
     *            the execution's merged view, or {@code null}
     * @param result
     *            the execution's result
     * @return the result, carrying the merge when it has one
     */
    static RuleExecutionResult stampMerge(Rule rule, MergedEvaluation.@Nullable Built view,
            RuleExecutionResult result)
    {
        return stampMerge(rule, view, null, result);
    }


    /**
     * {@link #stampMerge(Rule, MergedEvaluation.Built, RuleExecutionResult)} with the execution's
     * function partners ({@code PLAN-feature-finding-merge-function-partners} FP-D7): when the rule
     * reads a partner through a keyed cross-dataset function, the finding's merge is the view's
     * stages — when they are its merge, by the same test — followed by one stage of the function
     * parts the execution reached, and the partner rows are reduced to those parts; a rule without
     * {@code Match_Datasets} gets a merge of the function stage alone.
     *
     * @param rule
     *            the executed rule
     * @param view
     *            the execution's merged view, or {@code null}
     * @param partners
     *            the execution's function partners, or {@code null} (then exactly the view's rule)
     * @param result
     *            the execution's result
     * @return the result, carrying the merge when it has one
     */
    static RuleExecutionResult stampMerge(Rule rule, MergedEvaluation.@Nullable Built view,
            FunctionPartners.@Nullable Execution partners, RuleExecutionResult result)
    {
        if (partners != null)
        {
            net.cumba.datatable.report.FindingMerge merge = result.isError() || result.isSkipped()
                    || result.getViolations().isEmpty() ? null : partners.merge();
            if (merge == null)
            {
                return result.getPartnerRows() == null ? result
                        : result.toBuilder().partnerRows(null).build();
            }
            return result.toBuilder().merge(merge)
                    .partnerRows(partners.compact(result.getPartnerRows())).build();
        }
        net.cumba.datatable.report.FindingMerge merge = view == null ? null : view.findingMerge();
        if (view == null || merge == null || result.isError() || result.isSkipped()
                || result.getViolations().isEmpty()
                || (!view.mergesDeclaredParts() && !readsSuppQualifier(rule, view)))
        {
            // no merge to name: the partner rows (none is recorded on a qualifier-only view)
            // never travel without their descriptor
            return result.getPartnerRows() == null ? result
                    : result.toBuilder().partnerRows(null).build();
        }
        return result.toBuilder().merge(merge).build();
    }


    /**
     * Whether the rule statically names a supplemental qualifier the view serves as a bare name of
     * the record ({@link MergedEvaluation.Built#servesQualifier}).
     */
    private static boolean readsSuppQualifier(Rule rule, MergedEvaluation.Built view)
    {
        if (view.suppQnams().isEmpty())
        {
            return false;
        }
        Set<String> referenced = referencedNames(rule);
        for (String qnam : view.suppQnams())
        {
            if (referenced.contains(qnam.toUpperCase(java.util.Locale.ROOT))
                    && view.servesQualifier(qnam))
            {
                return true;
            }
        }
        return false;
    }


    /**
     * Logs the {@code REG-Q3} key-drop WARNINGs {@link MergedEvaluation#build} collected for an
     * execution no skip stopped (it evaluates, or ends in an ERROR), then empties the list, so a
     * later call — an ERROR raised after the rule began to evaluate — logs nothing twice.
     *
     * @param warnings
     *            the WARNING texts, each naming its rule
     */
    private static void logKeyDropWarnings(List<String> warnings)
    {
        for (String warning : warnings)
        {
            LOGGER.log(System.Logger.Level.WARNING, warning);
        }
        warnings.clear();
    }


    /**
     * The stage-B bind gate (phase 4 of {@code PLAN-typed-expression-engine.md}): runs the
     * {@link net.cumba.corej.core.expr.typed.StageBChecker} on the specialised (rule × dataset) and
     * maps its outcome — a declared skip (D89a) to {@code SKIPPED} with the reason, an armed
     * finding to a bind {@code ERROR} per (rule, dataset) with the per-binding messages naming each
     * variable (D41), on the same {@code "__error__"} sentinel channel the column-type gate uses.
     * Returns {@code null} when execution should proceed. Every armed kind is measured at zero over
     * the shipped corpus runs and the rules-repo build (D102c's two populations), so in production
     * this gate is live machinery with an empty population; the armed column-type check
     * deliberately stays the {@code ColumnTypeGate} exception path (D15 — absorbed, not
     * duplicated).
     *
     * <p>
     * Since phase 5b-J (D104d) the gate also carries the run's foreign-dataset inventory (answered
     * through the very {@link SplitDomainResolution} the join build uses, so stage B and the join
     * hold one idea of "resolvable") and the datasets {@code AbsentDatasetSkip} already suppressed
     * for this execution — the inputs the {@code Filter} (D89) and {@code _matched_} rows of spec
     * §9 need.
     * </p>
     */
    static @Nullable RuleExecutionResult stageBGate(Rule rule, IDataTable table,
            boolean concreteContract, @Nullable String ruleId, @Nullable String message,
            net.cumba.corej.core.expr.typed.@Nullable ForeignDatasetInventory foreignInventory,
            Set<String> suppressedDatasets)
    {
        return stageBGate(rule, table, concreteContract, ruleId, message, foreignInventory,
                suppressedDatasets, null);
    }


    /**
     * {@link #stageBGate(Rule, IDataTable, boolean, String, String, ForeignDatasetInventory, Set)}
     * binding against the merged schema ({@code schema}, the view's metadata; W3d, M8).
     */
    static @Nullable RuleExecutionResult stageBGate(Rule rule, IDataTable table,
            boolean concreteContract, @Nullable String ruleId, @Nullable String message,
            net.cumba.corej.core.expr.typed.@Nullable ForeignDatasetInventory foreignInventory,
            Set<String> suppressedDatasets, @Nullable DataTableMeta schema)
    {
        return mapStageBReport(
                net.cumba.corej.core.expr.typed.StageBChecker.runAndApply(rule, table,
                        concreteContract, foreignInventory, suppressedDatasets, schema),
                table, ruleId, message);
    }


    /**
     * The production {@link net.cumba.corej.core.expr.typed.ForeignDatasetInventory}: a foreign
     * dataset's column names via {@link SplitDomainResolution#resolveTableOrThrow} — exact name
     * first, else the split-domain union — with an un-unionable split reported as unresolvable (the
     * join build would throw on it later anyway; stage B naming it earlier only moves the same
     * error forward).
     */
    private static net.cumba.corej.core.expr.typed.ForeignDatasetInventory foreignInventory(
            DatasetResolver resolver, @Nullable String ruleId)
    {
        return datasetName ->
        {
            IDataTable foreign;
            try
            {
                foreign = SplitDomainResolution.resolveTableOrThrow(resolver, datasetName, ruleId);
            }
            catch (RuntimeException ex)
            {
                return null;
            }
            if (foreign == null)
            {
                return null;
            }
            DataTableMeta meta = foreign.getMetaData();
            Set<String> columns = new LinkedHashSet<>();
            for (int i = 0; i < meta.getColumnCount(); i++)
            {
                columns.add(meta.getColumn(i).getName());
            }
            return columns;
        };
    }


    /**
     * The outcome mapping of {@code stageBGate}: a declared skip (D89a) becomes {@code SKIPPED}
     * with the joined reasons, an armed finding a bind {@code ERROR}, otherwise {@code null}. The
     * {@code SKIPPED} branch is live in production — {@code StageBChecker} declares a skip when a
     * {@code _matched_} flag's joined dataset is unavailable, or a {@code Match_Datasets}
     * {@code Filter} column is absent, and the rule declares it in {@code Requirements}. Separated
     * from {@code stageBGate} so the mapping can be tested on a synthetic report
     * ({@code RuleRunnerStageBGateTest}).
     */
    static @Nullable RuleExecutionResult mapStageBReport(
            net.cumba.corej.core.expr.typed.StageBReport stageB, IDataTable table,
            @Nullable String ruleId, @Nullable String message)
    {
        if (!stageB.skips().isEmpty())
        {
            String reason = String.join("; ", stageB.skips());
            LOGGER.log(System.Logger.Level.DEBUG, "[{0}] {1}", ruleId != null ? ruleId : "?",
                    reason);
            return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                    .violations(List.of()).totalRows(RealRows.count(table))
                    .status(RuleExecutionStatus.SKIPPED).statusMessage(reason).build();
        }
        if (!stageB.armedFindings().isEmpty())
        {
            String errorMsg = "stage B: " + String.join("; ",
                    stageB.armedFindings().stream().map(Object::toString).toList());
            LOGGER.log(System.Logger.Level.WARNING, "[{0}] {1}", ruleId != null ? ruleId : "?",
                    errorMsg);
            Violation sentinel = new Violation(0, Map.of("__error__", errorMsg));
            return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                    .violations(List.of(sentinel)).totalRows(RealRows.count(table))
                    .status(RuleExecutionStatus.ERROR).statusMessage(errorMsg).build();
        }
        return null;
    }


    /**
     * EC-43 visibility: emit <b>exactly one</b> aggregated INFO line naming the rule, the dataset
     * and every column this execution folded to all-missing because the dataset does not carry it.
     * Absence is legitimate — the operator computes its own polarity over the folded column, which
     * is the house contract — so this is INFO, never WARNING, mirroring the fork's
     * {@code logger.info} in {@code dataframe_operators._absent_target_as_missing} and Fix #133's
     * dropped-group-column log.
     *
     * <p>
     * <b>The bound is one line per (rule, dataset), never per evaluation or per row.</b> That is
     * why the record lives on the {@link EvaluationContext} and is drained here rather than being
     * logged where the fold happens: {@code NativeExprEvaluator} caches one compiled program per
     * {@code Expr} in a <em>static</em> map shared across datasets and threads, so a latch in the
     * plan's closure would log the first dataset only <em>and</em> race, while no latch at all
     * would log once per (dataset × rule × leaf × row-batch). Every context this execution derives
     * — the per-column projections and the Domain-Presence rebuild — shares this one record, so a
     * rule that folds the same column at ten leaves still logs once.
     * </p>
     */
    private static void logAbsentColumnFolds(@Nullable String ruleId, IDataTable evalTable,
            EvaluationContext ctx)
    {
        if (!LOGGER.isLoggable(System.Logger.Level.INFO))
        {
            return;
        }
        Set<String> collapsed = ctx.getEmptyColumnCollapses();
        if (!collapsed.isEmpty())
        {
            // The same channel, the second reason (PLAN-present-empty-column-fold row 21): the
            // column is PRESENT but blank on every row, and the rule opted in.
            List<String> columns = new ArrayList<>(collapsed);
            Collections.sort(columns);
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] column(s) {1} present but empty on every row of dataset {2} — the"
                            + " rule''s row findings collapsed to one dataset finding"
                            + " (Outcome.Message_Folded)",
                    ruleId != null ? ruleId : "?", columns, evalTable.getMetaData().getName());
        }
        Set<String> folded = ctx.getAbsentColumnFolds();
        if (folded.isEmpty())
        {
            return;
        }
        // Sorted so the line is stable across runs — the fold record is a concurrent set whose
        // iteration order is neither insertion nor deterministic.
        List<String> columns = new ArrayList<>(folded);
        Collections.sort(columns);
        // Q6 (PLAN-message-folded-corpus-alignment): the fold record names the absent columns
        // the evaluation READ — folded to one dataset finding where the rule declares
        // Outcome.Message_Folded and the absence decided its Check, read per record as the
        // type-derived default otherwise (the absent-blind fold notes nothing, so a rule without
        // the key lists only the columns its row path touched).
        LOGGER.log(System.Logger.Level.INFO,
                "[{0}] column(s) {1} absent from dataset {2} — read as the type-derived default"
                        + " (EC-43/D76: all-\"\", or all-missing where numeric-expected):"
                        + " folded to one dataset finding under Outcome.Message_Folded where the"
                        + " rule declares it and the absence decided the Check, evaluated per"
                        + " record otherwise (Q6); a leaf that must not fire there needs a guard",
                ruleId != null ? ruleId : "?", columns, evalTable.getMetaData().getName());
    }


    /**
     * D76 — this rule's own type expectations (the columns, and the column-typed call sites, whose
     * absent-column default is <b>numeric</b>), computed by the ONE factory stage B reads too
     * ({@code TypeExpectations.forRule}: the specialised roots of
     * {@code StageBChecker.expressionRoots} and the rule's binding map), so the checker's report of
     * the default and the engine's application of it cannot disagree. A rule with no native form
     * yields the empty set, which is the "no expectation ⇒ char" disposition (D76a).
     */
    private static net.cumba.corej.core.expr.typed.TypeExpectations typeExpectations(Rule rule)
    {
        // ⭐ Computed ONCE per execution and read for both sets (the named columns and the
        // numeric-expected column-typed call sites — colref since PLAN-dynamic-column-functions
        // §2.3, read_value / max / row_max since PLAN-column-typed-function-absent-type A1, each
        // also through a $-reference, A2). An empty root list walks nothing, so both sets are empty
        // — the "no expectation ⇒ char" default. Never in a cache key, never read per row.
        return net.cumba.corej.core.expr.typed.TypeExpectations.forRule(rule);
    }


    /**
     * The first {@code Requirements.Datasets} entry this run does not ship, as a skip reason, or
     * {@code null} when every declared dataset is present.
     *
     * <p>
     * ⭐ <b>The predicate is per entry, not per axis</b>, and it is derived rather than authored:
     * {@link AbsentDatasetSkip#resolvesExactOnly} decides whether this rule reaches that name only
     * through a surface that still resolves by exact name. Everything else uses the <b>widened</b>
     * presence fact {@code SplitDomainResolution.isPresentAsDomain} — the same fact
     * {@code ds_exists} and {@code AbsentDatasetSkip} have tested since {@code Fix #358} (D7), so
     * moving a {@code ds_exists("D")} guard into a declaration is predicate-identical by
     * construction.
     * </p>
     *
     * <p>
     * ⚠⚠ Two things this must NOT do, each of which converts a skip into something else:
     * </p>
     * <ul>
     * <li>it must not inherit {@code SplitDomainResolution.resolveTableOrThrow}'s
     * {@code InvalidJoinedDomainException} — that would turn an unmet requirement into a rule
     * ERROR. The {@code DomainResolution} disposition is therefore stated explicitly: {@code Table}
     * ⇒ met, {@code Absent} ⇒ unmet, {@code Invalid} (split parts exist but cannot be unioned) ⇒
     * <b>met</b>, because the data ships and only the union fails;</li>
     * <li>it must not gate on the widened fact where the rule's own reader resolves exact — that
     * un-skips the rule into the {@code W34-C1} flood. See {@code resolvesExactOnly}.</li>
     * </ul>
     *
     * <p>
     * Entries accept the {@code --} wildcard, resolved against the primary exactly as a
     * {@code domain=} literal of a compiled binding is
     * ({@link DatasetIdentity#resolveDatasetWildcard}): {@code SUPP--} / {@code SQAP--} is the
     * supplemental family of the primary's domain code ({@code SUPPLB} on {@code LBCH},
     * {@code SQAPMH} on {@code APMH} — {@code PLAN-split-supp-resolution} Q6, D6, D10). A
     * {@code SUPP<domain>} / {@code SQAP<xx>} family name is present when any member ships —
     * {@code SUPPAE1} + {@code SUPPAE2} for {@code SUPPAE} — the same widened fact
     * {@code ds_exists} answers.
     * </p>
     */
    private static @Nullable String describeMissingRequiredDataset(Rule rule, IDataTable table,
            DatasetResolver resolver)
    {
        net.cumba.corej.core.model.Requirements requirements = rule.getRequirements();
        if (requirements == null || requirements.getDatasets() == null)
        {
            return null;
        }
        for (String entry : requirements.getDatasets())
        {
            if (entry == null || entry.isBlank())
            {
                continue;
            }
            // resolveDatasetWildcard returns its argument unchanged when there is no `--` to
            // substitute and when the primary's name cannot supply a prefix, so it is null only
            // for a null argument — which the guard above has already excluded. The fallback
            // keeps that contract local rather than assumed.
            String resolved = DatasetIdentity.resolveDatasetWildcard(entry, table);
            String name = resolved != null ? resolved : entry;
            boolean present = AbsentDatasetSkip.resolvesExactOnly(rule,
                    name.toUpperCase(java.util.Locale.ROOT)) ? resolver.resolve(name) != null
                            : SplitDomainResolution.isPresentAsDomain(resolver, name);
            if (!present)
            {
                return "Requirements.Datasets dataset " + name + " not available";
            }
        }
        return null;
    }


    /**
     * Whether any leaf in the {@code Check} tree references a builtin operand with the given prefix
     * ({@code "define_"} / {@code "library_"}), on either the name or value side (a leaf such as
     * {@code define_variable_role != library_variable_role} references both). Drives the
     * operand-based not-available skip gate.
     *
     * <p>
     * Package-private rather than private so {@link ProviderRequirements} can read the
     * <em>same</em> predicate for surface 2 of the {@code Requirements.Library} / {@code .Define}
     * derivation ({@code plans/done/PLAN-scope-requirements-split.md} &#167;4.5). Copying it there
     * would give the runtime arm and the declared-vs-derived gate two chances to disagree, which is
     * exactly what gate R5 exists to prevent.
     * </p>
     */
    static boolean referencesOperandPrefix(CheckCondition check, String prefix)
    {
        return switch (check)
        {
        case CheckConditionAll all -> all.getConditions().stream()
                .anyMatch(c -> referencesOperandPrefix(c, prefix));
        case CheckConditionAny any -> any.getConditions().stream()
                .anyMatch(c -> referencesOperandPrefix(c, prefix));
        case CheckConditionNot not -> referencesOperandPrefix(not.getCondition(), prefix);
        // ⭐ Phase 7d (D121): with the operator-leaf model retired, the whole corpus reaches this
        // walker as CheckConditionExpression — and until this arm existed the walker answered
        // FALSE for every expression Check, which silently disarmed the operand gate above for
        // every shipped rule (vacuous since phase 7a took the lowering off the load path; the
        // StudyValidationService SkipForecast never masked it — it only LOGS, EB4 review MED-1).
        // ⚠ Deliberately BARE REFERENCES ONLY, exactly the retired leaf gate's surface: an
        // accessor CALL (var_role("LIBRARY") …) is the metadata-broadcast path's own LIBRARY gate
        // ({@code evaluateMetadataNative} via MetadataExprScan). The define_* half is read by
        // DefineNeed (EB4), which walks calls and bare operands alike under the
        // define_available() guard; this walker keeps serving the library_* operand gate and
        // gate R5's derivation.
        case net.cumba.corej.core.model.CheckConditionExpression expression -> exprReferencesPrefix(
                expression.expr(), prefix);
        // ⭐ NO `default` ARM (terminal review L5, 2026-09-17). CheckCondition is sealed and
        // CheckConditionConstant is gone, so the four arms above ARE the type: a FIFTH
        // implementor now fails to compile here instead of silently answering false — which is
        // exactly how this walker's expression gap went unnoticed until phase 7d (D122b #5).
        // (Round 3: this sentence said "the four arms above ARE the type: a sixth ...", which
        // contradicts itself inside one sentence, and the wording was copied to three other
        // walkers before anyone read it twice.)
        };
    }


    /** The expression twin of the retired leaf scan: a bare {@code Expr.Ref} with the prefix. */
    private static boolean exprReferencesPrefix(Expr expr, String prefix)
    {
        return switch (expr)
        {
        case Expr.Ref ref -> ref.name().startsWith(prefix);
        case Expr.And and -> and.parts().stream()
                .anyMatch(part -> exprReferencesPrefix(part, prefix));
        case Expr.Or or -> or.parts().stream().anyMatch(part -> exprReferencesPrefix(part, prefix));
        case Expr.Not not -> exprReferencesPrefix(not.inner(), prefix);
        case Expr.Binary binary -> exprReferencesPrefix(binary.left(), prefix)
                || exprReferencesPrefix(binary.right(), prefix);
        case Expr.Call call -> call.args().stream()
                .anyMatch(arg -> exprReferencesPrefix(arg, prefix))
                || call.kwargs().values().stream()
                        .anyMatch(value -> exprReferencesPrefix(value, prefix));
        case Expr.Lit lit -> lit.kind() == Expr.LitKind.LIST && listElements(lit).stream()
                .anyMatch(element -> exprReferencesPrefix(element, prefix));
        };
    }


    private static List<Expr> listElements(Expr.Lit lit)
    {
        List<Expr> out = new ArrayList<>();
        for (Object element : (List<?>) lit.value())
        {
            if (element instanceof Expr child)
            {
                out.add(child);
            }
        }
        return out;
    }


    /**
     * Native evaluation of a metadata-check rule whose {@code checkExpr} uses the {@code var_*} /
     * {@code ds_*} accessors. A variable-scope rule is evaluated once per column (with
     * {@code variable_name} bound to that column) and yields one finding per failing variable; a
     * dataset-scope rule is evaluated once. Both use
     * {@link net.cumba.corej.core.expr.eval.NativeExprEvaluator#evaluateBroadcast} so the verdict
     * is row-count-independent. A required-but-absent LIBRARY provider yields SKIPPED (D7); the
     * absent DEFINE provider is the {@link DefineNeed} gate's, decided before the path is chosen.
     */
    private static RuleExecutionResult evaluateMetadataNative(Rule rule, @Nullable String ruleId,
            @Nullable String message, List<String> outputVars, EvaluationContext ctx,
            DataTableMeta meta, boolean perVariable)
    {
        Expr checkExpr = Objects.requireNonNull(checkExprOf(rule, ctx));
        // PLAN-binding-expressions I2: a var_*("LIBRARY") / define_* read inside a COMPILED binding
        // the Check reads requests its provider exactly as one in the Check does.
        // The same inlined form feeds labelTemplateStem below: a label_template(..., stem=) read
        // inside a binding selects the judged stem exactly as one in the Check does.
        Expr inlinedCheck = Objects.requireNonNull(
                net.cumba.corej.core.expr.convert.BindingInliner.inline(checkExpr, rule));
        var needed = MetadataExprScan.providerLevelsUsed(inlinedCheck);
        // (No DEFINE arm here since EB4: the DefineNeed gate at the top of execute decided it for
        // every path — the Define universe, which iterates the ItemDefs, included. A rule that
        // reaches this point without a Define provider reads the Define only behind a false
        // define_available() guard, so its no-Define arm runs; until EB4 this arm SKIPPED it.)
        // Fix #369 — libraryAnswerable, not `== null`: a degraded provider is non-null and would
        // otherwise serve var_*("LIBRARY") / ds_*("LIBRARY") from the STUDY library. See the
        // library_* operand gate above for why this surface needs its own check.
        if (needed.contains(net.cumba.corej.core.expr.eval.MetadataLevel.LIBRARY)
                && !LibraryAnswerability.libraryAnswerable(ctx.getLibraryProvider()))
        {
            return metadataSkipped(ruleId, message, ctx,
                    ctx.getLibraryProvider() != null
                            ? LibraryAnswerability.unavailableCause(ctx.getLibraryProvider())
                                    + " for this run, and LIBRARY-level metadata may not be"
                                    + " answered from a non-library source"
                            : "no Library metadata available");
        }

        List<Violation> violations = new ArrayList<>();
        // Phase 6 (D8/D41/D41b): the per-binding ledger of the variable-cursor loop — one visited
        // tick per iterated variable, one outcome per firing one. Attached only on the
        // per-variable branch; the broadcast branch's single dataset binding is carried by the
        // result itself.
        BindingLedger.Builder bindings = new BindingLedger.Builder();
        if (perVariable)
        {
            // §3.3: finding enrichment with the library / define variable metadata is keyed on
            // what the expression READS (providerLevelsUsed), not on a rule-type family. A
            // provider the Check never reads contributes nothing to the finding.
            MetadataProvider libProvider = needed.contains(
                    net.cumba.corej.core.expr.eval.MetadataLevel.LIBRARY) ? ctx.getLibraryProvider()
                            : null;
            MetadataProvider defProvider = needed.contains(
                    net.cumba.corej.core.expr.eval.MetadataLevel.DEFINE) ? ctx.getDefineProvider()
                            : null;
            boolean isMetadataCheck = true;
            String domainName = ctx.getDomainName();
            int colCount = meta.getColumnCount();
            // DATASET-sensitivity collapse: Python's COREActions.generate_targeted_error_object
            // emits exactly ONE error for a Sensitivity.DATASET rule — `errors_df.iloc[0]`, the
            // FIRST failing row of the per-variable metadata frame (frame is in dataset column
            // order). The per-variable loop here mirrors that frame, so for DATASET sensitivity we
            // stop after the first firing column. RECORD-sensitivity rules keep emitting one
            // finding per failing variable (Python's _generate_errors_by_target_presence).
            boolean datasetSensitivity = rule.getSensitivity() == Sensitivity.DATASET;
            Set<String> excludedOutputVars = rule.excludedOutputVariablesOrAuthored();
            // D1 of PLAN-define-item-metadata-parity-929-1081: a
            // DEFINE_ITEM_METADATA_CHECK_AGAINST_LIBRARY rule's row universe is the define.xml
            // ItemDefs (Python's DefineVariablesWithLibraryMetadataDatasetBuilder drives rows from
            // get_define_xml_variables_metadata, left-joined to library on name). Iterate the
            // define
            // provider's variables in ItemDef order rather than the dataset's columns: a
            // define-declared variable absent from the data is still checked, and a data column
            // absent from the define is not. Every other metadata-check family keeps iterating the
            // dataset columns (their Python builders drive rows from the data-variable frame).
            if (rule.getVariableUniverse() == net.cumba.corej.core.model.VariableUniverse.DEFINE
                    && ctx.getDefineProvider() != null && domainName != null)
            {
                MetadataProvider universe = ctx.getDefineProvider();
                for (Map<String, String> defVar : universe.getDomainVariables(domainName))
                {
                    String varName = defVar.get("name");
                    if (varName == null)
                    {
                        continue;
                    }
                    bindings.visited();
                    Map<String, Object> perColVars = projectVariablesForColumn(ctx, varName);
                    EvaluationContext colCtx = ctx.toBuilder().variables(perColVars).build();
                    if (net.cumba.corej.core.expr.eval.NativeExprEvaluator
                            .evaluateBroadcast(checkExpr, colCtx))
                    {
                        bindings.note(BindingOutcome.fired(varName, 1));
                        violations.add(buildDefineVariableViolation(varName, outputVars,
                                libProvider, defProvider, domainName, perColVars, ctx,
                                excludedOutputVars));
                        if (datasetSensitivity)
                        {
                            break;
                        }
                    }
                }
            }
            else
            {
                // ⭐ R11 / Plan 2 Phase 6 — the carry-over operands must reach the EVALUATION
                // context, not merely the finding. The verdict below is decided from colCtx, and
                // buildVariableMetadata runs only AFTER a check has already fired (it builds the
                // finding), so an operand populated only there can never influence the verdict.
                // Gated on the expression actually naming one: the candidate lookup costs a
                // library round-trip per column, and no other metadata rule reads them.
                boolean carryOver = isMetadataCheck && referencesCarryOverOperand(checkExpr);
                String judgedStem = MetadataExprScan.labelTemplateStem(inlinedCheck);
                for (int c = 0; c < colCount; c++)
                {
                    DataTableColumnMeta colMeta = meta.getColumn(c);
                    bindings.visited();
                    Map<String, Object> perColVars = projectVariablesForColumn(ctx,
                            colMeta.getName());
                    if (carryOver && libProvider != null && domainName != null)
                    {
                        // NV11 (owner 2026-11-02): with the run's library in hand the carry-over
                        // operands EXIST for every variable — the empty list when it has no
                        // candidate (the library defines it, or no companion publishes it), a
                        // real value the rule judges as such, never an absent operand
                        for (String operand : CARRY_OVER_OPERANDS)
                        {
                            perColVars.put(operand, List.of());
                        }
                        putCarryOverIfUndefined(perColVars, libProvider, ctx.getDefineProvider(),
                                ctx.getTable(), ctx.getDatasetResolver(), domainName,
                                colMeta.getName());
                    }
                    EvaluationContext colCtx = ctx.toBuilder().variables(perColVars).build();
                    if (net.cumba.corej.core.expr.eval.NativeExprEvaluator
                            .evaluateBroadcast(checkExpr, colCtx))
                    {
                        bindings.note(BindingOutcome.fired(colMeta.getName(), 1));
                        Map<String, Object> varMeta = buildVariableMetadata(colMeta,
                                isMetadataCheck, libProvider, defProvider, domainName,
                                ctx.getTable(), ctx.getDatasetResolver());
                        reportJudgedStemTemplate(varMeta, judgedStem);
                        violations.add(buildVariableViolation(colMeta, varMeta, outputVars,
                                isMetadataCheck, libProvider, defProvider, domainName, perColVars,
                                ctx, excludedOutputVars, judgedStem));
                        if (datasetSensitivity)
                        {
                            break;
                        }
                    }
                }
            }
        }
        else if (net.cumba.corej.core.expr.eval.NativeExprEvaluator.evaluateBroadcast(checkExpr,
                ctx))
        {
            // A dataset verdict (V1): raw columns by name, the finding's own values printed.
            // D-ROW0 (U2-28): the verdict names no row (Violation.NO_ROW); the projection still
            // reads row 0's frame for the bindings and dataset facts it prints (review L4)
            NameOnlyProjection projected = extractNameOnlyOutputValues(ctx.getTable(), ctx,
                    outputVars, 0);
            violations.add(new Violation(Violation.NO_ROW, projected.values(), null, null, Map.of(),
                    null, stamp(ctx, () -> Violation.Unit.DATASET), null,
                    projected.namedColumns()));
        }
        return RuleExecutionResult.builder().ruleId(ruleId).message(message).violations(violations)
                .totalRows(RealRows.count(ctx.getTable()))
                .bindings(perVariable ? bindings.build() : null).build();
    }


    /**
     * {@code PLAN-present-empty-column-fold} §4.3 (D4 = like 5c): the collapse's one dataset-level
     * finding — anchored at the first firing row (the anchor the non-row-based collapse uses), the
     * DATASET unit (so a level-keyed rule's first claim per unit keeps the strictest level's), the
     * name-only projection ({@link #extractNameOnlyOutputValues}: raw columns by name, no row
     * values; no record key is resolved), under {@code Message_Folded}. No firing row ⇒ no finding.
     */
    private static RuleExecutionResult collapsedResult(@Nullable String ruleId,
            String foldedMessage, List<String> outputVars, EvaluationContext ctx,
            BitSet violationBits)
    {
        List<Violation> violations = new ArrayList<>();
        int r = violationBits.nextSetBit(0);
        if (r >= 0)
        {
            NameOnlyProjection projected = extractNameOnlyOutputValues(ctx.getTable(), ctx,
                    outputVars, r);
            violations.add(new Violation(ctx.getTable().getRealRowIndex(r), projected.values(),
                    null, null, Map.of(), null, stamp(ctx, () -> Violation.Unit.DATASET_FOLDED),
                    null, projected.namedColumns()));
        }
        return RuleExecutionResult.builder().ruleId(ruleId).message(foldedMessage)
                .violations(violations).totalViolationCount(violations.size())
                .totalRows(RealRows.count(ctx.getTable())).build();
    }


    /**
     * P3a (generalising Epic B5) + guard-residual D2/D2b — the dataset-level result of a native
     * {@code BroadcastFold} decision. The verdict was computed by the tri-state fold (which
     * evaluates exactly the leaves the legacy {@code partialEvaluateDataset} fold evaluates,
     * natively — presence facts via {@code OperatorRegistry.exists}, dataset facts, runtime-scalar
     * {@code $}-comparisons, the missing-column fold mirror — and short-circuits with the same
     * Kleene collapse). A true verdict emits exactly ONE dataset-level violation whose projection
     * is the <b>name-only</b> one ({@link #extractNameOnlyOutputValues}, V1 of
     * {@code PLAN-finding-values-record-level-only}): the verdict is about the dataset, so a raw
     * column is listed by name and row 0's cell — which belonged to an arbitrary record — is no
     * longer printed; bindings, dataset facts and metadata keep their values. ⚠ This is the
     * producing site that decides, not the rule's Sensitivity: a Record rule whose Check the
     * missing-column fold decided here is a dataset verdict too (§7 M1). {@code folded} says the
     * absence decided it (Q6 / P4): the unit is then {@link Violation.Unit#DATASET_FOLDED} and
     * {@code message} is the rule's {@code Message_Folded}; otherwise the plain
     * {@link Violation.Unit#DATASET} under {@code Message}.
     */
    private static RuleExecutionResult datasetBroadcastResult(@Nullable String ruleId,
            @Nullable String message, List<String> outputVars, EvaluationContext ctx,
            boolean verdict, boolean folded)
    {
        List<Violation> violations = new ArrayList<>();
        if (verdict)
        {
            // D-ROW0 (U2-28): no row (Violation.NO_ROW) — a Record rule the missing-column fold
            // decided here is a dataset verdict too; the projection reads row 0 (review L4)
            NameOnlyProjection projected = extractNameOnlyOutputValues(ctx.getTable(), ctx,
                    outputVars, 0);
            violations.add(new Violation(Violation.NO_ROW, projected.values(), null, null, Map.of(),
                    null,
                    stamp(ctx,
                            () -> folded ? Violation.Unit.DATASET_FOLDED : Violation.Unit.DATASET),
                    null, projected.namedColumns()));
        }
        return RuleExecutionResult.builder().ruleId(ruleId).message(message).violations(violations)
                .totalRows(RealRows.count(ctx.getTable())).build();
    }


    /**
     * The per-column variable view for the native per-variable paths (P4): a copy of the context
     * variables with every {@link VariableMetadataResult} entry projected to its value FOR the
     * current column ({@code vmr.getForVariable(colName)}) and the {@code variable_name} cursor set
     * — a VAR-only compiled binding hands over its value first so the projection sees the
     * materialised map; every other compiled binding stays the {@link BindingValue}.
     *
     * <p>
     * ⭐ <b>A binding that reads the variable cursor is handed over AGAINST THE COLUMN</b> (combined
     * review of runbook W2–W8, W3+W4b H1 / F-W4b-1). {@code $adsl_label: var_label("DATA",
     * dataset="ADSL")} reads {@code variable_name}; handed over against the outer context (no
     * cursor) it answered {@code null} for every column and a Check such as
     * {@code not empty($adsl_label) and …} passed silently. Every binding whose derived domain
     * carries the VAR cursor is therefore evaluated in a context that carries the column's
     * {@code variable_name} — the per-variable MAP builder
     * ({@code cross_dataset_variable_metadata}) included: it cannot read the cursor (a load error,
     * owner ruling 2026-11-16), so its one value is the same for every column and is projected
     * below; its literal-argument call is memoised per dataset
     * ({@code ExprCompiler.aggregatePlan}), so the per-column hand-over does not rebuild it.
     * </p>
     *
     * <p>
     * ⛔ <b>Only VAR-only bindings are handed over</b> — the bindings that read the VAR cursor and
     * the per-variable map builder (round 2 H1; confirmation look L-a). A binding whose derived
     * domain carries the ROW cursor is copied into the view as the {@link BindingValue} itself: its
     * hand-over is a per-row Vector, which the compiler reads only through the binding
     * ({@code ExprCompiler.boundVector}) — stored as a plain value it read as one constant, the
     * Vector's text, and {@code $flag == "Y"} beside {@code var_type("DATA")} never fired. A
     * dataset-level binding is kept as the binding for the same reason: the compiler's membership
     * plan reads it through the binding (the constant's carrier, the cell's text), and its raw
     * payload folded a numeric cell as {@code "42.0"} where the row path matched {@code "42"}.
     * </p>
     */
    private static Map<String, Object> projectVariablesForColumn(EvaluationContext ctx,
            String colName)
    {
        Map<String, Object> variables = ctx.getVariables();
        Map<String, Object> perColVars = LinkedHashMap.newLinkedHashMap(variables.size() + 1);
        EvaluationContext cursorCtx = null;
        for (Map.Entry<String, Object> ve : variables.entrySet())
        {
            Object entryVal = ve.getValue();
            if (entryVal instanceof BindingValue compiled)
            {
                Domain bindingDomain = compiled.binding().domain();
                if (bindingDomain != null && bindingDomain.isBroadcast())
                {
                    // A DATASET-LEVEL binding stays the binding too (combined review of runbook
                    // W2–W8, confirmation look L-a): handed over, it was its raw payload — a
                    // numeric read_value as Double 42.0 — and the membership reader folded that
                    // as "42.0" where the row path reads the binding itself
                    // (the constant's carrier, the cell's text "42"). Its value is a property of
                    // the table (BindingValue's memo), so keeping it costs nothing per column; the
                    // report paths unwrap it (buildVariableViolation,
                    // buildDefineVariableViolation).
                    perColVars.put(ve.getKey(), compiled);
                    continue;
                }
                if (bindingDomain != null && bindingDomain.rowCursor())
                {
                    // ⛔ A binding that reads the ROW cursor stays the binding (combined review of
                    // runbook W2–W8, round 2 H1): its hand-over is a Vector, and a Vector stored
                    // as a plain value is no compiled binding to the compiler — it read as ONE
                    // constant, the Vector's toString, on every row. Kept as the binding, the
                    // compiler evaluates it in the column's context (its variables carry the
                    // column's variable_name, so a ROW+VAR binding reads the column too) and every
                    // other reader goes through resolveVariable's hand-over, as on the row path.
                    perColVars.put(ve.getKey(), compiled);
                    continue;
                }
                // A VAR-only binding hands over its value for this column, against the column's
                // cursor, exactly as resolveVariable does. The per-variable map builder takes the
                // same path: it cannot read the cursor (a map call beside a cursor read is a load
                // error, owner ruling 2026-11-16), so the cursor changes nothing in its answer —
                // the whole map, projected below. Its rebuild is avoided only through the
                // per-dataset memo of ExprCompiler.aggregatePlan, which memoises a call whose
                // arguments are literals or plain / dotted columns: the old outer-context arm is
                // dead for literal / plain-column arguments (the shipped map function takes string
                // literals only); a dataset-level binding argument ($d) or a nested call would
                // rebuild the map per column.
                if (cursorCtx == null)
                {
                    Map<String, Object> cursorVars = new LinkedHashMap<>(variables);
                    cursorVars.put(VARIABLE_NAME, colName);
                    cursorCtx = ctx.toBuilder().variables(cursorVars).build();
                }
                entryVal = compiled.handOver(cursorCtx);
            }
            if (entryVal instanceof VariableMetadataResult vmr)
            {
                perColVars.put(ve.getKey(), vmr.getForVariable(colName));
            }
            else
            {
                perColVars.put(ve.getKey(), entryVal);
            }
        }
        perColVars.put(VARIABLE_NAME, colName);
        return perColVars;
    }


    /**
     * Phase 6 hoisting ({@code PLAN-typed-expression-engine.md}, D8/D92e): arms the binding-hoist
     * memo on the context a variable-cursor binding loop will iterate with, so the maximal
     * <b>pure</b> subtrees of the Check ({@code DatasetExpressionCache.isPure} — table-column reads
     * only, no cursor by construction) evaluate once for the loop instead of once per binding.
     * Soundness rests on the loop's per-binding contexts differing ONLY in the variable-cursor
     * entries, which a pure subtree cannot read — with two cheap guards for the pathological
     * shadowing cases, declining the memo (never wrongly keeping it):
     * <ol>
     * <li>a dataset column literally named {@code variable_name} would be shadowed by the injected
     * cursor key and read differently per binding;</li>
     * <li>a context-variable key without the {@code $} prefix could collide with a column name —
     * the shipped corpus has none (1 013 of 1 013 operation ids carry {@code $}), so the guard is a
     * belt, not a path.</li>
     * </ol>
     */
    static EvaluationContext armBindingHoist(EvaluationContext ctx)
    {
        if (ctx.getTable().getMetaData().getColumnIndex(VARIABLE_NAME) >= 0)
        {
            return ctx;
        }
        for (String key : ctx.getVariables().keySet())
        {
            if (key == null || !key.startsWith("$"))
            {
                return ctx;
            }
        }
        return ctx.toBuilder().bindingHoist(new ExpressionResultCache()).build();
    }


    /**
     * The SKIPPED result of the metadata paths' library gate: no Library, or one that could not be
     * consulted — the store's cause (review B MED-2), as on every other library gate.
     */
    private static RuleExecutionResult metadataSkipped(@Nullable String ruleId,
            @Nullable String message, EvaluationContext ctx, String reason)
    {
        return RuleExecutionResult.builder().ruleId(ruleId).message(message).violations(List.of())
                .totalRows(RealRows.count(ctx.getTable())).status(RuleExecutionStatus.SKIPPED)
                .statusMessage("Rule skipped — " + reason)
                .providerSkipCause(ProviderSkipCause.STORE_UNSERVABLE).build();
    }


    /**
     * The study variable's data type ({@code Char} / {@code Num}) from the column's post-load
     * {@link net.cumba.datatable.values.DataValueType} — the authoritative type, never inferred
     * from {@code nativeType} (a passive source-format record).
     */
    private static @Nullable String declaredDataType(DataTableColumnMeta colMeta)
    {
        net.cumba.datatable.values.DataValueType type = colMeta.getType();
        if (type == null)
        {
            return null;
        }
        return type == net.cumba.datatable.values.DataValueType.STRING ? "Char" : "Num";
    }


    /**
     * <b>R11 / Phase 6</b> — publishes the companion's carry-over candidates for one variable name
     * as {@code library_variable_label_values} and {@code library_variable_data_type_values}, and
     * the same labels as published (right-trimmed only, deduplicated on the exact string) as
     * {@code library_variable_published_label_values} - the operand of an exact label comparison
     * (owner ruling 2026-11-28: label comparisons are exact).
     *
     * <p>
     * ⛔⛔ <b>A "candidate" is a distinct {@code (label, simpleDatatype)} PAIR, never an
     * occurrence.</b> This is the single decision that makes the rule usable: counted per
     * occurrence, the high-multiplicity names ({@code STUDYID}, {@code DOMAIN}, {@code USUBJID})
     * appear in dozens of domains apiece, so the INFO lane would fire on essentially every ADaM
     * dataset. Deduped on the pair, only a handful of names in the entire product have more than
     * one.
     * </p>
     *
     * <p>
     * ⚠⚠ <b>Review finding R-20 — the exact figures this comment used to quote were measured
     * against the WRONG POPULATION and have been removed rather than patched.</b> They came from
     * reading {@code variables_metadata.pkl} directly, while the shipped path goes through
     * {@code getVariableMetadata}, whose Algorithm-B fallback merges the SDTM Model's
     * general-observation variables into every domain. Re-measured through
     * {@code getPublishedVariablesByName} on a real {@code sdtmig/3-4} provider: <b>72</b> domains
     * (not 63), {@code USUBJID} in <b>56</b> (not 55), and <b>four</b> names with more than one
     * pair — {@code IETESTCD}, {@code NHOID}, {@code SREL}, {@code TAETORD} — not two. The DECISION
     * is unaffected (a handful, not dozens); the numbers were not. Quote a figure here only if you
     * measured it through the accessor this method actually calls.
     * </p>
     *
     * <p>
     * ⛔ <b>Whitespace is normalised before dedup and before comparison.</b> Measured: 55 of 56
     * ADaM↔SDTM name collisions agree exactly, and the single failure is {@code CMTRT} —
     * {@code 'Reported Name of Drug, Med, or Therapy '} against {@code '…Therapy'}, differing only
     * by a trailing space. Without this, CDISC's own published metadata raises a false ERROR.
     * </p>
     *
     * <p>
     * ⚑ An empty result publishes NOTHING here; the per-column evaluation seeds both operands with
     * the empty list first ({@code NV11}: the operand exists, it holds no candidate), so the rule
     * judges the empty list and takes its not-applicable row. That is the common case by a wide
     * margin: only 10 of 332 {@code adamig-1-3} variables have any SDTM counterpart at all.
     * </p>
     *
     * @param varMeta
     *            the per-variable metadata map being built
     * @param libProvider
     *            the run's library provider (a companion-wrapped one answers; others return empty)
     * @param variableName
     *            the dataset variable's name
     */
    static void putCarryOverCandidates(Map<String, Object> varMeta, MetadataProvider libProvider,
            String variableName)
    {
        List<MetadataProvider.PublishedVariable> published = libProvider
                .getPublishedVariablesByName(variableName);
        if (published.isEmpty())
        {
            return;
        }
        java.util.SequencedSet<String> pairs = new LinkedHashSet<>();
        java.util.SequencedSet<String> labels = new LinkedHashSet<>();
        java.util.SequencedSet<String> types = new LinkedHashSet<>();
        // Owner ruling 2026-11-28 (label comparisons are exact): the published labels as written,
        // right-trimmed as loaded data is, deduplicated on the exact string - taken before the
        // folded pair dedup below, which drops a case-only variant
        java.util.SequencedSet<String> publishedLabels = new LinkedHashSet<>();
        for (MetadataProvider.PublishedVariable pv : published)
        {
            String exact = pv.label() == null ? "" : pv.label().stripTrailing();
            if (!exact.isBlank())
            {
                publishedLabels.add(exact);
            }
            String label = normaliseLabel(pv.label());
            // ⚠ The TYPE is NOT case-folded. `Char` / `Num` are canonical CDISC tokens with no
            // case variants in the published data, and folding them to `CHAR` / `NUM` would break
            // any comparison against the canonical spelling that var_data_type("DATA") yields —
            // a new trap in exchange for nothing. Case folding is a LABEL problem (R-4).
            String type = normaliseSpace(pv.dataType());
            if (!pairs.add(label + "\u0000" + type))
            {
                continue;
            }
            if (!label.isEmpty())
            {
                labels.add(label);
            }
            if (!type.isEmpty())
            {
                types.add(type);
            }
        }
        if (!labels.isEmpty())
        {
            varMeta.put("library_variable_label_values", List.copyOf(labels));
        }
        if (!publishedLabels.isEmpty())
        {
            varMeta.put("library_variable_published_label_values", List.copyOf(publishedLabels));
        }
        if (!types.isEmpty())
        {
            varMeta.put("library_variable_data_type_values", List.copyOf(types));
        }
    }

    /**
     * The bare operands {@link #putCarryOverCandidates} publishes. They are plain
     * {@link Expr.Ref}s, not {@code var_*} accessor calls, so they resolve at evaluation time
     * through {@code EvaluationContext.resolveVariable} — which is why they have to be in the
     * per-column variable map before the verdict is taken.
     */
    static final Set<String> CARRY_OVER_OPERANDS = Set.of("library_variable_label_values",
            "library_variable_published_label_values", "library_variable_data_type_values");

    /**
     * <b>R11 / Plan 2 Phase 6</b> — publishes the carry-over candidates for {@code variableName}
     * into {@code target} <em>only when the run's own library does not govern its label</em>
     * ({@link #carryOverApplies}). That gate is the "carried over" discriminator: a variable the
     * ADaM standard itself defines is not a carry-over, and its own definition governs.
     *
     * <p>
     * ⚠ This mirrors {@link #buildVariableMetadata}, which publishes the same operands onto the
     * FINDING so {@code Output_Variables} can report them. The two must stay in step — they share
     * {@link #carryOverApplies}: the evaluation copy decides the verdict, the finding copy decides
     * what the report shows.
     * </p>
     */
    static void putCarryOverIfUndefined(Map<String, Object> target, MetadataProvider libProvider,
            @Nullable IDataTable libraryTable, DatasetResolver libraryResolver, String domainName,
            String variableName)
    {
        putCarryOverIfUndefined(target, libProvider, null, libraryTable, libraryResolver,
                domainName, variableName);
    }


    /**
     * As above, with the run's DEFINE provider for the structure-keyed tier of the library read
     * ({@code PLAN-library-template-label-resolution}: an ADSL variable copied into a BDS dataset
     * now resolves through its ADSL row, so it is no carry-over candidate any more — D9).
     */
    static void putCarryOverIfUndefined(Map<String, Object> target, MetadataProvider libProvider,
            @Nullable MetadataProvider defineProvider, @Nullable IDataTable libraryTable,
            DatasetResolver libraryResolver, String domainName, String variableName)
    {
        Map<String, String> libMeta = ExprCompiler.libraryVariableMetadata(libProvider,
                defineProvider, libraryTable, libraryResolver, domainName, variableName);
        if (carryOverApplies(libMeta))
        {
            putCarryOverCandidates(target, libProvider, variableName);
        }
    }


    /**
     * {@code PLAN-engine-gap-occds-domain-templates} OT-D14 — the one predicate of BOTH carry-over
     * gates (the verdict's {@link #putCarryOverIfUndefined}, the finding copy's
     * {@link #buildVariableMetadata}): the SDTM carry-over lane runs when the run's own library
     * read is empty — the variable is carried over — <b>or</b> answered only by a {@code --}
     * template ({@code name} starts with {@link LibraryTemplates#DOMAIN_TEMPLATE_PREFIX}). Such a
     * hit (the store's domain-template tier, ADaMIG-OCCDS 1.0 / 1.1 and the TIG's OCCDS leg) serves
     * no label: the IG's {@code --} labels are generic, and the IG says to replace them "with the
     * actual 2-letter domain code and label from the SDTM" (ADaMIG-OCCDS 1.1 §3) — so the label is
     * judged against the SDTM, as for a carried-over variable. No other tier answers a {@code --}
     * name (the store keeps {@code --} entries out of its literal and index-template tiers), so a
     * literal or index-template hit keeps both gates shut: its own definition governs. Keeping the
     * gate on "empty" alone would let the richer read disarm {@code COREJ-ADAM-0071}.
     *
     * @param aLibraryRead
     *            the library read of the variable, or {@code null}
     * @return whether the carry-over candidates are published
     */
    static boolean carryOverApplies(@Nullable Map<String, String> aLibraryRead)
    {
        if (aLibraryRead == null || aLibraryRead.isEmpty())
        {
            return true;
        }
        String name = aLibraryRead.get("name");
        return name != null && name.startsWith(LibraryTemplates.DOMAIN_TEMPLATE_PREFIX);
    }


    /**
     * Whether {@code e} names one of {@link #CARRY_OVER_OPERANDS} anywhere in its tree. Used to
     * keep the per-column candidate lookup off every other metadata rule's hot path.
     */
    static boolean referencesCarryOverOperand(Expr e)
    {
        return switch (e)
        {
        case Expr.Ref r -> CARRY_OVER_OPERANDS.contains(r.name());
        case Expr.Binary b -> referencesCarryOverOperand(b.left())
                || referencesCarryOverOperand(b.right());
        case Expr.And a -> a.parts().stream().anyMatch(RuleRunner::referencesCarryOverOperand);
        case Expr.Or o -> o.parts().stream().anyMatch(RuleRunner::referencesCarryOverOperand);
        case Expr.Not n -> referencesCarryOverOperand(n.inner());
        case Expr.Call c -> c.args().stream().anyMatch(RuleRunner::referencesCarryOverOperand)
                || c.kwargs().values().stream().anyMatch(RuleRunner::referencesCarryOverOperand);
        // A list literal holds Exprs, so `x in [library_variable_label_values]` is reachable in
        // principle; every other literal kind holds a scalar and has no nested reference.
        case Expr.Lit lit -> lit.kind() == Expr.LitKind.LIST && ((List<?>) lit.value()).stream()
                .anyMatch(m -> m instanceof Expr member && referencesCarryOverOperand(member));
        };
    }


    /**
     * The candidate-identity normalisation: trim, collapse internal runs of whitespace, and
     * upper-case. {@code null} becomes empty.
     *
     * <p>
     * ⛔⛔ <b>Review finding R-4 — CASE was missing, and CDISC's own metadata needs it.</b> Measured
     * through the shipped {@code getPublishedVariablesByName} on a real {@code sdtmig/3-4}
     * provider: {@code TAETORD} publishes <i>"Planned Order of Element Within Arm"</i> and
     * <i>"…within Arm"</i>, and {@code NHOID} publishes both <i>"Non-Host"</i> and
     * <i>"Non-host"</i>. Without case folding those are two "distinct" candidates from one logical
     * label, and an ADaM copy differing only in case takes the ERROR lane — a false positive on
     * CDISC's own published data. The trailing-space case ({@code CMTRT}) was fixed and the case
     * case was not; the data demonstrably has both.
     * </p>
     *
     * <p>
     * ⚠⚠ <b>This must stay EXACTLY the normalisation an authored rule can express</b>, or the
     * comparison is asymmetric and false-positives again (R-12). Today that is
     * {@code upper(normalize_space(x))} — the {@code normalize_space} builtin exists precisely so
     * this method has an expressible twin. Change one side and you must change the other.
     * </p>
     */
    private static String normaliseLabel(@Nullable String value)
    {
        return normaliseSpace(value).toUpperCase(java.util.Locale.ROOT);
    }


    /** Trims and collapses internal runs of whitespace; {@code null} becomes empty. */
    private static String normaliseSpace(@Nullable String value)
    {
        return value == null ? "" : value.strip().replaceAll("\\s+", " ");
    }


    /**
     * Builds the per-variable metadata map for variable-level partial evaluation.
     */
    static Map<String, Object> buildVariableMetadata(DataTableColumnMeta colMeta,
            boolean isMetadataCheck, @Nullable MetadataProvider libProvider,
            @Nullable MetadataProvider defProvider, @Nullable String domainName,
            @Nullable IDataTable libraryTable, DatasetResolver libraryResolver)
    {
        // PLAN-output-variable-null-key-provenance §2.1: an attribute the column does not carry is
        // its typed default, never null ("" for a char attribute, MissingValue.MIS for a numeric
        // one — OutputEntryKind). This map feeds the FINDING only (it is built after the verdict),
        // so the defaults change what is reported, never what is judged.
        Map<String, Object> varMeta = new LinkedHashMap<>();
        varMeta.put(VARIABLE_NAME, colMeta.getName());
        varMeta.put(VARIABLE_LABEL, reportedMeta(VARIABLE_LABEL, colMeta.getLabel()));
        varMeta.put("variable_data_type",
                reportedMeta("variable_data_type", declaredDataType(colMeta)));
        // T2 MED-1: an unspecified length (<= 0) is no value — the Check reads it as missing
        // (var_length answers missing for it, VariableMetadataResult.extractMetadataField), so the
        // finding prints the numeric default, never "0".
        varMeta.put("variable_length",
                colMeta.getLength() > 0 ? colMeta.getLength() : MissingValue.MIS);
        varMeta.put("variable_format", reportedMeta("variable_format", colMeta.getDisplayFormat()));

        // For metadata-check rules, inject the CDISC Library metadata (the "library" level),
        // keyed library_variable_*.
        if (isMetadataCheck && libProvider != null && domainName != null)
        {
            // Fix #373 — LIBRARY-level reads are DOMAIN-keyed; domainName is the MEMBER name, so a
            // split member resolved to nothing. The DEFINE block below deliberately keeps
            // domainName: a Define-XML declares one ItemGroupDef per dataset FILE.
            Map<String, String> libMeta = ExprCompiler.libraryVariableMetadata(libProvider,
                    defProvider, libraryTable, libraryResolver, domainName, colMeta.getName());
            if (libMeta != null && !libMeta.isEmpty())
            {
                // PACK I E3 (PI-C9): a list attribute reports in the canonical sorted form on the
                // LIBRARY half too — the provider encodes it with the same codec as the define
                // half (MetadataLibraryProvider.columnToMap), so one rendering serves both; the
                // raw JSON used to leak into the report here
                putLibraryMeta(varMeta, libMeta, false);
                String simpleDatatype = libMeta.get("simpleDatatype");
                if (simpleDatatype != null)
                {
                    varMeta.put("library_variable_data_type", simpleDatatype);
                }
            }
            if (carryOverApplies(libMeta))
            {
                // ⭐ R11 — the SDTM carry-over lane, behind the SAME predicate as the verdict's
                // putCarryOverIfUndefined (carryOverApplies): the run's own library has no
                // definition for this variable — the carried-over case, an ADaM dataset holding a
                // variable ADaM itself does not define — or only a "--" template, whose generic
                // label the IG says to replace with the SDTM's (OT-D14). The companion product is
                // then asked by NAME rather than by domain (an ADaM dataset's domain is ADAE/ADSL,
                // never an SDTM domain, so a domain-keyed lookup would find nothing).
                putCarryOverCandidates(varMeta, libProvider, colMeta.getName());
            }
        }
        // …and the sponsor Define-XML metadata (the "define" level), keyed define_variable_*.
        if (isMetadataCheck && defProvider != null && domainName != null)
        {
            Map<String, String> dfMeta = defProvider.getVariableMetadata(domainName,
                    colMeta.getName());
            if (dfMeta != null && !dfMeta.isEmpty())
            {
                for (Map.Entry<String, String> e : dfMeta.entrySet())
                {
                    String key = "define_variable_" + e.getKey();
                    // C14 on BOTH data-universe paths (VLM review MED-1): a list attribute reports
                    // in the canonical sorted form — the column-level finding and the
                    // per-(variable, row) one (addVariableRowViolations; FDA/PMDA-SD0037) read
                    // it from here. A null provider value stays the entry's default, never a
                    // rendered "[.]" (ENGINE FOLD LOW-1). Report-only: this map is built after
                    // the verdict.
                    varMeta.put(key, reportedMeta(key, formatListOutput(e.getKey(), e.getValue())));
                }
                String simpleDatatype = dfMeta.get("simpleDatatype");
                if (simpleDatatype != null)
                {
                    // EC-2 (Q-6b): normalize the raw Define vocab (e.g. "integer") to the
                    // canonical Num/Char class so the legacy kill-switch lane compares like the
                    // native default lane, which already normalizes both operands. Idempotent for
                    // the datatable fallback (Num/Char pass through unchanged).
                    varMeta.put("define_variable_data_type",
                            MetadataNormalizer.normalize(Normalization.TYPE, simpleDatatype));
                }
            }
        }
        return varMeta;
    }

    /** The finding's library label template, as {@code label_template(…, "LIBRARY")} reads it. */
    private static final String LIBRARY_LABEL_TEMPLATE = "library_variable_"
            + LibraryTemplates.LABEL_TEMPLATE_KEY;

    /**
     * {@code PLAN-library-template-label-resolution} R2-3 — a finding shows the template its rule
     * judged. A Check that selects one stem ({@link MetadataExprScan#labelTemplateStem}:
     * {@code label_template("LIBRARY", stem="*DT")}) judged the column against that stem's
     * template, which the provider serves under {@link LibraryTemplates#stemKey} and
     * {@link #buildVariableMetadata} copies with the {@code library_variable_} prefix like every
     * library key; so {@code library_variable_label_template} reports it — {@code {Date}} for
     * {@code RANDSDT} under the {@code *DT} rule, where the column's own template (its longest
     * stem, {@code *SDT}) is {@code {Start Date}} — and no value when the column carries no such
     * key. Any other Check keeps the column's own template.
     */
    private static void reportJudgedStemTemplate(Map<String, Object> varMeta,
            @Nullable String judgedStem)
    {
        if (judgedStem != null)
        {
            Object judged = varMeta.get("library_variable_" + LibraryTemplates.stemKey(judgedStem));
            varMeta.put(LIBRARY_LABEL_TEMPLATE, judged != null ? judged
                    : OutputEntryKind.of(LIBRARY_LABEL_TEMPLATE).defaultValue());
        }
    }


    /**
     * Builds a violation for a variable-level finding. With no Output_Variables the default
     * projection reports the column's library keys — never the per-stem templates
     * ({@link LibraryTemplates#STEM_TEMPLATE_KEY_PREFIX}, provider-internal operands), and
     * {@code library_variable_label_template} as the judged stem's template when the Check selects
     * one ({@link #reportJudgedStemTemplate}, R2-3), exactly as an Output_Variables request reads
     * it.
     */
    private static Violation buildVariableViolation(DataTableColumnMeta colMeta,
            Map<String, Object> varMeta, List<String> outputVars, boolean isMetadataCheck,
            @Nullable MetadataProvider libProvider, @Nullable MetadataProvider defProvider,
            @Nullable String domainName, Map<String, Object> contextVariables,
            EvaluationContext ctx, Set<String> excludedOutputVars, @Nullable String judgedStem)
    {
        // A variable-metadata violation is about a column, not a data row
        // (PLAN-corej-engine-sdtm-increment-gaps D-ROW0, review REV-A M3): it carries
        // Violation.NO_ROW whatever the rule's sensitivity. It used to carry row 0 (DATASET) or the
        // column index (RECORD) — the report printed "row 1" / "row <col+1>", and a column index
        // is NOT out of the data-row range on any dataset with more rows than columns. The column
        // name keeps the finding unit distinct (column names are unique in a table).
        long violationRow = Violation.NO_ROW;
        Map<String, String> values = new LinkedHashMap<>();
        values.put(VARIABLE_NAME, colMeta.getName());
        if (colMeta.getLabel() != null)
        {
            values.put(VARIABLE_LABEL, colMeta.getLabel());
        }
        // Include library + define metadata in output for diagnostic purposes. (The synthesized
        // *_variable_data_type alias is operand-side only — see buildVariableMetadata — so it is
        // not
        // re-derived here; an Output_Variables request for it is still served from varMeta below.)
        if (isMetadataCheck && libProvider != null && domainName != null)
        {
            // Fix #373 — same domain-keyed resolution as buildVariableMetadata. This is the
            // Output_Variables PROJECTION: CDISC-CG0010 reports library_variable_role, so leaving
            // it member-keyed would ship a rule that FIRES with an empty reported cell.
            Map<String, String> libMeta = ExprCompiler.libraryVariableMetadata(libProvider,
                    defProvider, ctx.getTable(), ctx.getDatasetResolver(), domainName,
                    colMeta.getName());
            if (libMeta != null)
            {
                // PACK I E3: the library list attributes in the canonical sorted form; never the
                // per-stem templates
                putLibraryMeta(values, libMeta, true);
                if (judgedStem != null)
                {
                    String judged = libMeta.get(LibraryTemplates.stemKey(judgedStem));
                    if (judged != null)
                    {
                        values.put(LIBRARY_LABEL_TEMPLATE, judged);
                    }
                    else
                    {
                        values.remove(LIBRARY_LABEL_TEMPLATE);
                    }
                }
            }
        }
        if (isMetadataCheck && defProvider != null && domainName != null)
        {
            Map<String, String> dfMeta = defProvider.getVariableMetadata(domainName,
                    colMeta.getName());
            if (dfMeta != null)
            {
                for (Map.Entry<String, String> e : dfMeta.entrySet())
                {
                    String key = "define_variable_" + e.getKey();
                    // C14 on the DATA universe too (VLM review MED-1): a list attribute reports
                    // in the canonical sorted form, as buildDefineVariableViolation renders it
                    values.put(key, reportedMeta(key, formatListOutput(e.getKey(), e.getValue())));
                }
            }
        }
        // Filter to Output_Variables if specified
        if (outputVars != null && !outputVars.isEmpty())
        {
            Map<String, String> filtered = new LinkedHashMap<>();
            List<String> named = new ArrayList<>();
            // P1 review L-2: the same entry resolution as the row / dataset projections — a
            // `--` entry, a ${*} wildcard and a pattern entry name the columns they resolve to.
            for (String ov : resolveOutputEntries(outputVars, ctx))
            {
                if (varMeta.containsKey(ov))
                {
                    // A define or library list attribute is already in the canonical sorted form
                    // (C14, VLM review MED-1; PACK I E3 for the library half):
                    // buildVariableMetadata renders it for both data-universe paths
                    Object val = varMeta.get(ov);
                    filtered.put(ov,
                            val != null ? val.toString() : OutputEntryKind.of(ov).defaultValue());
                }
                else if (ov.startsWith("$") && contextVariables != null
                        && contextVariables.containsKey(ov))
                {
                    putReportedBinding(filtered, named, ov, contextVariables.get(ov),
                            colMeta.getName(), ctx);
                }
                else
                {
                    putResolvedOrDefault(filtered, ov, values, colMeta.getName(), contextVariables,
                            ctx, -1, named);
                }
            }
            return new Violation(violationRow, filtered, null, null, Map.of(), null,
                    stamp(ctx, () -> new Violation.Unit.Column(colMeta.getName(), violationRow)),
                    null, namedColumns(named));
        }
        // No Output_Variables left to project (none authored, or every entry excluded): the
        // metadata default still honours the author's exclusions (E-2). The default projection
        // carries no raw column, so nothing is listed by name.
        values.keySet().removeAll(excludedOutputVars);
        return new Violation(violationRow, values, null, null, Map.of(), null,
                stamp(ctx, () -> new Violation.Unit.Column(colMeta.getName(), violationRow)), null,
                List.of());
    }


    /**
     * The immutable name-only list of a finding: the shared empty constant when nothing is listed,
     * else each name ONCE in first-listed order (P1 review L-1) — two entries resolving to one
     * column ({@code --TERM} and {@code AETERM}, a pattern overlapping a literal) are one column of
     * the finding, as they are one key of the values map.
     */
    private static List<String> namedColumns(List<String> named)
    {
        if (named.isEmpty())
        {
            return List.of();
        }
        return named.size() == 1 ? List.copyOf(named) : List.copyOf(new LinkedHashSet<>(named));
    }


    /**
     * Copies one library metadata map into a finding's map as {@code library_variable_*} keys
     * ({@code reportedMeta} of {@code formatListOutput}: PACK I E3, the list attributes in the
     * canonical sorted form). The one rule of every copy site — {@link #buildVariableMetadata}, the
     * Output_Variables projection ({@link #buildVariableViolation}, which alone skips the per-stem
     * templates: {@code aSkipStemTemplates}) and {@link #buildDefineVariableViolation}
     * (PLAN-bugfix-ct-finding-multi-codelist-names, RV-Q28-Q29 MED-1). On a field bound to several
     * codelists the reported {@code library_variable_codelist} names every member it was judged
     * against, joined {@code ", "} in member order ({@code AESEV, SEVRS}; MCN-Q1 (a), MCN-Q3 (a)),
     * where the operand {@code var_codelist} stays the first (MC-D7); the provider's
     * {@code codelist_members} itself is no vocabulary name and never reported as a key. Named gap
     * (T2 LOW-1): a rule whose Check reads no LIBRARY metadata projects an authored
     * {@code library_variable_codelist} through the operand ({@code var_codelist}), so it names the
     * first member only; no shipped rule has that shape (every one reading it reads LIBRARY).
     */
    private static void putLibraryMeta(Map<String, ? super String> aOut,
            Map<String, String> aLibMeta, boolean aSkipStemTemplates)
    {
        for (Map.Entry<String, String> e : aLibMeta.entrySet())
        {
            String attribute = e.getKey();
            if (CODELIST_MEMBERS.equals(attribute) || (aSkipStemTemplates
                    && attribute.startsWith(LibraryTemplates.STEM_TEMPLATE_KEY_PREFIX)))
            {
                continue;
            }
            String key = "library_variable_" + attribute;
            aOut.put(key, reportedMeta(key, formatListOutput(attribute, e.getValue())));
        }
        String members = aLibMeta.get(CODELIST_MEMBERS);
        if (members != null)
        {
            aOut.put("library_variable_codelist",
                    String.join(", ", DefineMetadataListCodec.decode(members)));
        }
    }


    /**
     * A metadata attribute's reported value: the value, or — for none — the attribute's typed
     * default ({@code PLAN-output-variable-null-key-provenance} §2.1 case 3, type source
     * {@link OutputEntryKind}). Never {@code null}.
     */
    private static String reportedMeta(String key, @Nullable String value)
    {
        return value != null ? value : OutputEntryKind.of(key).defaultValue();
    }


    /**
     * A {@code $} entry of a <b>column-level</b> finding ({@link #buildVariableViolation},
     * {@link #buildDefineVariableViolation}) — a finding with no row. A <b>per-row binding</b> (one
     * whose derived domain carries the ROW cursor; the per-column view keeps it as the binding,
     * {@link #projectVariablesForColumn}) is listed by name in {@code named}, never valued: its
     * value at any row belongs to an arbitrary record, exactly as on a dataset verdict (owner Q-C,
     * 2026-10-05: <i>"agree, name only"</i>; {@code PLAN-finding-values-record-level-only}). It
     * reaches this path although the Check of a {@code {VAR}} rule reads no row cursor, because
     * {@code Output_Variables} take no part in the domain inference ({@code DomainScan} reads the
     * Check): a {@code {VAR}} rule may report a binding its Check never reads. Before this the
     * finding printed the binding's {@code Vector} itself — an engine object's {@code toString}.
     * Every other binding — dataset-scope, VAR-only, a per-variable map — keeps its value
     * ({@link #reportedBinding}).
     */
    private static void putReportedBinding(Map<String, String> out, List<String> named, String ov,
            @Nullable Object projected, String variableName, EvaluationContext ctx)
    {
        if (projected instanceof BindingValue compiled)
        {
            Domain domain = compiled.binding().domain();
            if (domain != null && domain.rowCursor())
            {
                named.add(ov);
                return;
            }
        }
        out.put(ov, reportedBinding(ov, projected, variableName, ctx));
    }


    /**
     * The reported value of a {@code $} entry on a per-variable path, from the per-column variable
     * view ({@link #projectVariablesForColumn}, which already projected a per-variable map
     * ({@link VariableMetadataResult}) to THIS variable's value, W4b, D-W4b-12): a dataset-level
     * binding kept as the binding hands over its report form
     * ({@link BindingValue#reportedHandOver}); a VAR-only binding the view already handed over
     * against the column reports its value, or — for a missing — the binding's typed default, read
     * the same way ({@link #bindingDefaultForColumn}). Never {@code null}. A per-row binding never
     * reaches here ({@link #putReportedBinding} lists it by name, Q-C).
     *
     * @throws IllegalStateException
     *             when the entry hands over a per-row {@code Vector} — a column-level finding has
     *             no row to read it at, and printing the vector would print an engine object — or
     *             an unprojected per-variable map
     */
    private static String reportedBinding(String ov, @Nullable Object projected,
            String variableName, EvaluationContext ctx)
    {
        Object val = projected;
        if (val instanceof BindingValue compiled)
        {
            val = compiled.reportedHandOver(ctx);
        }
        if (val instanceof net.cumba.corej.core.expr.eval.Vector)
        {
            throw new IllegalStateException(ov + " hands over a per-row value on a column-level"
                    + " finding, which has no row — a per-row binding is listed by name there"
                    + " (owner Q-C, PLAN-finding-values-record-level-only)");
        }
        if (val instanceof VariableMetadataResult)
        {
            // projectVariablesForColumn projects every per-variable map to THIS variable's value
            // before it gets here (CJ-2 C61: the former map arm had no reachable producer)
            throw new IllegalStateException(ov + " reached the column-level report unprojected");
        }
        if (val == null)
        {
            return bindingDefaultForColumn(ov, variableName, ctx);
        }
        // §2.1 (sink A): a dataset-level collection binding renders once per execution
        return projected instanceof BindingValue compiled
                ? compiled.reportedText(ctx, RuleRunner::scalarToString)
                : scalarToString(val);
    }


    /**
     * The typed default of a VAR-only binding that answered no value for {@code variableName}: the
     * binding is re-read in a cursor context for the column — exactly as
     * {@link #projectVariablesForColumn} handed it over — through
     * {@link BindingValue#reportedHandOver}, which spells a missing by the binding's evaluated
     * type.
     *
     * @throws IllegalStateException
     *             when {@code ov} is not a compiled binding of the rule — then the finding has no
     *             type source for its default, and inventing one is not this method's to do
     */
    private static String bindingDefaultForColumn(String ov, String variableName,
            EvaluationContext ctx)
    {
        Object outer = ctx.getVariables().get(ov);
        if (!(outer instanceof BindingValue compiled))
        {
            throw new IllegalStateException(ov + " resolved to no value and is not a compiled"
                    + " binding of the rule — the finding has no type source for its default"
                    + " (PLAN-output-variable-null-key-provenance §2.1)");
        }
        Map<String, Object> cursorVars = new LinkedHashMap<>(ctx.getVariables());
        cursorVars.put(VARIABLE_NAME, variableName);
        Object v = compiled.reportedHandOver(ctx.toBuilder().variables(cursorVars).build());
        if (v instanceof VariableMetadataResult vmr)
        {
            Object s = vmr.getForVariable(variableName);
            return s != null ? scalarToString(s) : vmr.defaultValue();
        }
        return scalarToString(v);
    }


    /**
     * The {@code else} arm of the per-variable projections — an entry that is neither in the
     * variable map nor a {@code $} the view carries — under the one policy of
     * {@code PLAN-output-variable-null-key-provenance} §2.1, authored and derived alike:
     * <ol>
     * <li>the dataset-scope virtuals resolve from the context ({@code record_count},
     * {@code dataset_*} / {@code library_dataset_*} / {@code define_dataset_*}, the same sources as
     * the {@code ds_*} accessors — EC-37 phase 3), a resolvable one with no value as its typed
     * default;</li>
     * <li>the default projection's own values ({@code library_variable_*} /
     * {@code define_variable_*} the providers answered);</li>
     * <li><b>M3</b> — a builtin operand the map does not carry ({@code variable_size},
     * {@code variable_max_size}, {@code define_vlm_*}, {@code variable_value_length}, the
     * {@code *_matches} facts, a {@code library_variable_*} / {@code define_variable_*} attribute
     * the Check never read) is <em>projected</em>, not defaulted: its accessor form is evaluated in
     * the column's context at the finding's row ({@link #evaluateOperandAtRow}) — the value the
     * Check reads, a missing one as its typed default;</li>
     * <li>by kind ({@link OutputEntryKind}): {@code variable_name} is the variable; a metadata
     * attribute with no accessor form carries its typed default; a {@code $} naming no binding of
     * the rule is unresolvable and omitted, like an unknown column; a raw column name the dataset
     * lacks is <b>omitted</b> (§2.1 case 1); a raw column the dataset carries is <b>listed by
     * name</b> in {@code named} ({@code PLAN-finding-values-record-level-only} V1 / V8 (b)): a
     * column-level finding has no row to read a cell from, and the no-null ruling (§2.1,
     * <i>"nothing can be null"</i>) admits no {@code null} key for it — until that plan the entry
     * was omitted (5b's hand-over list, now retired). {@code variable_value} on a column-level
     * finding is omitted: it names the variable the finding already names.</li>
     * </ol>
     */
    private static void putResolvedOrDefault(Map<String, String> out, String ov,
            Map<String, String> defaults, String variableName, Map<String, Object> contextVariables,
            EvaluationContext ctx, long row, List<String> named)
    {
        if ("record_count".equals(ov))
        {
            // OD-6: the primary records the execution evaluates, each once (RealRows).
            out.put(ov, Long.toString(RealRows.count(ctx.getTable())));
            return;
        }
        String resolved = ExprCompiler.datasetScopeOperandValue(ctx, ov);
        if (resolved != null)
        {
            out.put(ov, resolved);
            return;
        }
        if (ExprCompiler.isDatasetScopeOperand(ov))
        {
            out.put(ov, OutputEntryKind.of(ov).defaultValue());
            return;
        }
        String known = defaults.get(ov);
        if (known != null)
        {
            out.put(ov, known);
            return;
        }
        OutputEntryKind kind = OutputEntryKind.of(ov);
        if (kind == OutputEntryKind.NAME)
        {
            out.put(ov, variableName);
            return;
        }
        if (kind == OutputEntryKind.COLUMN)
        {
            // A column entry on a finding with no row: a present column is listed by name without
            // a value (V8 (b)); an absent one is omitted (§2.1 case 1) — never a null key.
            if (!VARIABLE_VALUE.equals(ov) && columnPresent(ctx, ov))
            {
                named.add(ov);
            }
            return;
        }
        if (kind == OutputEntryKind.BINDING)
        {
            // A $ naming no binding of the rule: unresolvable, omitted like an unknown column.
            return;
        }
        Map<String, Object> vars = contextVariables != null ? contextVariables : ctx.getVariables();
        String projected = evaluateOperandAtRow(ov, ctx.toBuilder().variables(vars).build(), row);
        out.put(ov, projected != null ? projected : kind.defaultValue());
    }

    /**
     * The accessor-form programs of {@link #operandVector}, compiled once per FORM — keyed by the
     * evaluated {@link Expr} (records with value equality), not by the operand name, because a
     * rule's own keyword form ({@code max_value_length(variable_name, unit="bytes")}) and the plain
     * form of the same operand are different programs (SR6 (a)).
     */
    private static final Map<Expr, BindingProgram> OPERAND_PROGRAMS = new ConcurrentHashMap<>();

    /**
     * M3 of {@code PLAN-output-variable-null-key-provenance}: a builtin operand's value for the
     * finding, read as the Check reads it — {@link #operandVector} read at {@code row}
     * ({@link #operandCell}). {@code null} when the operand has no accessor form.
     */
    private static @Nullable String evaluateOperandAtRow(String ov, EvaluationContext colCtx,
            long row)
    {
        net.cumba.corej.core.expr.eval.Vector v = operandVector(ov, colCtx);
        return v == null ? null : operandCell(ov, v, row, colCtx.rowCount());
    }


    /**
     * The Vector of a builtin operand's accessor form
     * ({@link MetadataOperandMapping#forwardOperand}: {@code variable_size} →
     * {@code var_length(variable_name, "DATA")}, {@code variable_max_size} →
     * {@code max_value_length(variable_name)}, {@code define_vlm_length} →
     * {@code vlm_length(variable_name)}, …) evaluated over the column's context — once; a caller
     * with several findings in one column reads every row from the same Vector (T2 MED-2:
     * {@link OperandColumnReads}). {@code null} when the operand has no accessor form.
     *
     * <p>
     * Fix #369's gate is honoured here, for every path that projects an operand: a
     * {@code library_variable_*} fact is never read from a degraded or absent library for the
     * report either — the Check did not read it, or the rule would have been SKIPPED before any
     * finding — so it answers the missing Vector (the typed default) without evaluating anything.
     * </p>
     */
    private static net.cumba.corej.core.expr.eval.@Nullable Vector operandVector(String ov,
            EvaluationContext colCtx)
    {
        // SR6 (a): the rule's own keyword form of this operand's call wins over the plain form,
        // so a Check that counted bytes reports bytes (PLAN-stopped-rule-engine-fixes §4.4)
        Expr form = colCtx.getOperandForms().get(ov);
        Expr forward = form != null ? form : MetadataOperandMapping.forwardOperand(ov);
        if (forward == null)
        {
            return null;
        }
        if (ov.startsWith("library_variable_")
                && !LibraryAnswerability.libraryAnswerable(colCtx.getLibraryProvider()))
        {
            return net.cumba.corej.core.expr.eval.ConstVector.computedMissing();
        }
        BindingProgram program = OPERAND_PROGRAMS.computeIfAbsent(forward,
                net.cumba.corej.core.expr.eval.NativeExprEvaluator::bindingProgram);
        return program.evaluate(EvalRun.fullRange(colCtx));
    }


    /**
     * One finding's reading of an operand's Vector: a per-record fact at the finding's row; with no
     * row (a column-level finding, {@code row < 0}) a row-varying fact has no cell and reports the
     * typed default; a missing answer is the operand's typed default by its <em>static</em> type
     * ({@link OutputEntryKind} — the accessor's missing carries no attribute type of its own).
     */
    private static String operandCell(String ov, net.cumba.corej.core.expr.eval.Vector v, long row,
            int rowCount)
    {
        net.cumba.corej.core.expr.eval.TypedValue cell;
        if (v instanceof net.cumba.corej.core.expr.eval.ConstVector constant)
        {
            cell = constant.typed();
        }
        else if (row >= 0 && row < rowCount)
        {
            cell = v.value((int) row);
        }
        else
        {
            return OutputEntryKind.of(ov).defaultValue();
        }
        if (cell.isMissing())
        {
            return OutputEntryKind.of(ov).defaultValue();
        }
        Object payload = cell.present();
        if (payload instanceof java.util.Collection<?> c)
        {
            return renderCollection(c);
        }
        return payload instanceof Number || payload instanceof Boolean ? scalarToString(payload)
                : reportedValue(cell.cell());
    }

    /**
     * The M3 operand reads of ONE column on the per-(variable, row) path (T2 MED-2): each operand's
     * accessor form is evaluated once for the column ({@link #operandVector}) and every finding of
     * the column reads its row from that Vector — instead of re-running the whole program per
     * finding (a {@code library_variable_code_pair_matches} rebuilt its codelist maps each time).
     * One instance per {@code addVariableRowViolations} call; not thread-safe.
     */
    static final class OperandColumnReads
    {

        private final EvaluationContext colCtx;

        private final Map<String, net.cumba.corej.core.expr.eval.@Nullable Vector> vectors = new HashMap<>();

        OperandColumnReads(EvaluationContext aColCtx)
        {
            colCtx = aColCtx;
        }


        /** {@link #evaluateOperandAtRow}, from the column's one Vector per operand. */
        @Nullable
        String at(String ov, long row)
        {
            net.cumba.corej.core.expr.eval.Vector v;
            if (vectors.containsKey(ov))
            {
                v = vectors.get(ov);
            }
            else
            {
                v = operandVector(ov, colCtx);
                vectors.put(ov, v);
            }
            return v == null ? null : operandCell(ov, v, row, colCtx.rowCount());
        }
    }

    /** {@link OutputEntryKind#VARIABLE_VALUE}. */
    private static final String VARIABLE_VALUE = OutputEntryKind.VARIABLE_VALUE;

    /**
     * The provider keys of the list-valued define / library attributes
     * ({@link MetadataAttribute#isList()}), derived once so a new list accessor cannot be missed by
     * {@link #formatListOutput} ({@code PLAN-vlm-origin-value-accessor} C14 — the roster was three
     * literals kept by hand).
     */
    private static final Set<String> LIST_METADATA_KEYS = listMetadataKeys();

    private static Set<String> listMetadataKeys()
    {
        Set<String> keys = new LinkedHashSet<>();
        for (MetadataAttribute attribute : MetadataAttribute.values())
        {
            if (attribute.isList())
            {
                keys.add(attribute.providerKey());
            }
        }
        return Set.copyOf(keys);
    }


    /**
     * Formats a define- or library-variable attribute value for the violation output. A list-valued
     * attribute ({@link #LIST_METADATA_KEYS}: {@code codelist_coded_codes},
     * {@code vlm_origin_types}, …) is carried JSON-encoded through the provider channel — the
     * library provider with the same {@code DefineMetadataListCodec} as the define provider (PACK I
     * E3, PI-C9) — emit it instead in the canonical {@code [a, b, c]} form — sorted, no inner
     * quotes — matching the Python reference engine's list stringification (see
     * {@code engine_adapter._engine_value_to_str}, which mirrors {@code java.util.List.toString()}
     * and sorts). Scalar values pass through.
     */
    private static @Nullable String formatListOutput(String key, @Nullable String value)
    {
        if (value == null || !LIST_METADATA_KEYS.contains(key))
        {
            return value;
        }
        return DefineMetadataListCodec.reported(value);
    }


    /**
     * Builds a violation for a define-ItemDef-level finding (D1 path). Unlike
     * {@link #buildVariableViolation}, the finding is keyed on a define variable that need not
     * exist as a dataset column, so the output is sourced from the define provider (the
     * {@code define_variable_*} fields) left-joined to the library provider (the
     * {@code library_variable_*} fields), plus the {@code $}-operation results from the rule
     * context — mirroring Python's merged define-with-library frame.
     */
    private static Violation buildDefineVariableViolation(String varName, List<String> outputVars,
            @Nullable MetadataProvider libProvider, @Nullable MetadataProvider defProvider,
            @Nullable String domainName, Map<String, Object> contextVariables,
            EvaluationContext ctx, Set<String> excludedOutputVars)
    {
        // Same as buildVariableViolation (D-ROW0, review REV-A M3): a finding about a Define
        // ItemDef names no data row — Violation.NO_ROW, never row 0 or the ItemDef index.
        long violationRow = Violation.NO_ROW;
        Map<String, String> values = new LinkedHashMap<>();
        values.put(VARIABLE_NAME, varName);
        if (defProvider != null && domainName != null)
        {
            Map<String, String> dfMeta = defProvider.getVariableMetadata(domainName, varName);
            if (dfMeta != null)
            {
                for (Map.Entry<String, String> e : dfMeta.entrySet())
                {
                    String key = "define_variable_" + e.getKey();
                    values.put(key, reportedMeta(key, formatListOutput(e.getKey(), e.getValue())));
                }
                String label = dfMeta.get("label");
                if (label != null)
                {
                    values.put(VARIABLE_LABEL, label);
                }
            }
        }
        if (libProvider != null && domainName != null)
        {
            // Fix #373 — LIBRARY half only; the DEFINE block above keeps the member name.
            Map<String, String> libMeta = ExprCompiler.libraryVariableMetadata(libProvider,
                    ctx.getDefineProvider(), ctx.getTable(), ctx.getDatasetResolver(), domainName,
                    varName);
            if (libMeta != null)
            {
                // PACK I E3: the library list attributes in the canonical sorted form
                putLibraryMeta(values, libMeta, false);
            }
        }
        if (outputVars == null || outputVars.isEmpty())
        {
            values.keySet().removeAll(excludedOutputVars); // E-2, as in buildVariableViolation
            return new Violation(violationRow, values, null, null, Map.of(), null,
                    stamp(ctx, () -> new Violation.Unit.Column(varName, violationRow)), null,
                    List.of());
        }
        Map<String, String> filtered = new LinkedHashMap<>();
        List<String> named = new ArrayList<>();
        // P1 review L-2: the same entry resolution as the row / dataset projections — a
        // `--` entry, a ${*} wildcard and a pattern entry name the columns they resolve to.
        for (String ov : resolveOutputEntries(outputVars, ctx))
        {
            if (ov.startsWith("$") && contextVariables != null && contextVariables.containsKey(ov))
            {
                putReportedBinding(filtered, named, ov, contextVariables.get(ov), varName, ctx);
            }
            else
            {
                // The one policy of buildVariableViolation's else arm (§2.1; M3 reads a builtin
                // operand's accessor form against the define variable's column, present or not).
                putResolvedOrDefault(filtered, ov, values, varName, contextVariables, ctx, -1,
                        named);
            }
        }
        return new Violation(violationRow, filtered, null, null, Map.of(), null,
                stamp(ctx, () -> new Violation.Unit.Column(varName, violationRow)), null,
                namedColumns(named));
    }


    /**
     * Appends one per-(variable, row) violation for every set bit in {@code rowBits}, resolving the
     * output projection exactly as the legacy per-variable cascade's row block does. Shared by the
     * legacy cascade ({@code executeUnified} Step 4) and the native {@code value()} path
     * ({@link #evaluateVariableValueNative}) so the two produce byte-identical findings (row index
     * + output values incl. {@code variable_name} / {@code variable_label} /
     * {@code variable_value}).
     */
    private static void addVariableRowViolations(ViolationSink violations, BitSet rowBits,
            DataTableColumnMeta colMeta, int colIdx, Map<String, Object> varMeta,
            List<String> outputVars, EvaluationContext ctx, EvaluationContext bindingCtx,
            Set<String> excludedOutputVars)
    {
        // r comes from rowBits, derived from evaluating the real table's rows, so the loop is
        // skipped (no findings) when the dataset has 0 rows; the empty-dataset case is handled by
        // the dataset-level branch in executeUnified, not here. Count every set bit but materialise
        // at most the per-rule cap, shared across this rule's variables (see ViolationSink).
        int card = rowBits.cardinality();
        int visited = 0;
        OperandColumnReads operandReads = new OperandColumnReads(ctx);
        // §3.8 (MET #22, P-18): the per-(column, row) site de-duplicates like the row path — on a
        // table whose rows repeat a primary record only.
        FindingIdentity identity = RealRows.ofRepeating(ctx.getTable()) == null ? null
                : FindingIdentity.of(ctx, outputVars);
        for (int r = rowBits.nextSetBit(0); r >= 0
                && violations.wantsMore(); r = rowBits.nextSetBit(r + 1))
        {
            visited++;
            // The stamp carries the (column, row) pair even when the author's Output_Variables
            // exclude variable_name — without it, two columns firing on one row materialise the
            // same values map and first-claim would collapse them into one unit. The identity is
            // claimed before the values are projected (LOW-1: a duplicate costs no projection;
            // the cursor's column is a primary column, so the real row decides its cell).
            long realRow = ctx.getTable().getRealRowIndex(r);
            FindingIdentity.Key key = identity == null ? null
                    : identity.at(ctx.getTable(), r, realRow, colMeta.getName());
            if (key != null && !violations.claim(key))
            {
                continue;
            }
            Map<String, String> values = new LinkedHashMap<>();
            if (!outputVars.isEmpty())
            {
                // Resolve output variables, handling variable-level contextual names
                for (String ov : outputVars)
                {
                    if (VARIABLE_NAME.equals(ov))
                    {
                        values.put(ov, colMeta.getName());
                    }
                    else if (VARIABLE_LABEL.equals(ov))
                    {
                        values.put(ov, reportedMeta(VARIABLE_LABEL, colMeta.getLabel()));
                    }
                    else if (VARIABLE_VALUE.equals(ov))
                    {
                        // Resolve actual cell value for this variable at this row
                        if (colIdx >= 0)
                        {
                            IDataValue dv = ctx.getTable().getColumn(colIdx).getDataValue(r);
                            values.put(ov, reportedValue(dv));
                        }
                    }
                    else if (varMeta.containsKey(ov))
                    {
                        Object val = varMeta.get(ov);
                        values.put(ov, val != null ? val.toString()
                                : OutputEntryKind.of(ov).defaultValue());
                    }
                    else if (ov.startsWith("$") && ctx.getVariables().containsKey(ov)
                            && ctx.getVariables().get(ov) == null)
                    {
                        // A VAR-only binding the per-column view handed over as a missing: its
                        // typed default, read against the column (§2.1; the outer context still
                        // carries the compiled binding).
                        values.put(ov, bindingDefaultForColumn(ov, colMeta.getName(), bindingCtx));
                    }
                    else if (OutputEntryKind.isVariableMetadata(ov))
                    {
                        // A metadata attribute the map does not carry: projected through its
                        // accessor form at this row (M3), else its typed default (§2.1 case 3).
                        String projected = operandReads.at(ov, r);
                        values.put(ov, projected != null ? projected
                                : OutputEntryKind.of(ov).defaultValue());
                    }
                    else
                    {
                        // Delegate to standard row-level resolution
                        Map<String, String> rowVal = extractOutputValues(ctx.getTable(), ctx,
                                List.of(ov), r);
                        values.putAll(rowVal);
                    }
                }
            }
            else
            {
                // No Output_Variables specified — include variable metadata + cell value
                values.put(VARIABLE_NAME, colMeta.getName());
                if (colMeta.getLabel() != null)
                {
                    values.put(VARIABLE_LABEL, colMeta.getLabel());
                }
                if (colIdx >= 0)
                {
                    // One rendering with the Output_Variables arm above: a missing cell is
                    // reported as its marker, not omitted (NF §9c; plan review round 1, R1).
                    IDataValue dv = ctx.getTable().getColumn(colIdx).getDataValue(r);
                    values.put("variable_value", reportedValue(dv));
                }
                values.keySet().removeAll(excludedOutputVars); // E-2, as in buildVariableViolation
            }
            // P-5 (MED-1): the cross-level unit carries the identity's merged cells, never r
            List<Object> merged = key == null ? null : key.cells();
            // A RECORD-level site (a (column, row) unit WITH a row): cells are values, nothing is
            // listed by name (V1 — the shared empty list, no per-row allocation).
            storeRecordLevel(violations, ctx, r,
                    new Violation(realRow, values, null, null, Map.of(), null,
                            stamp(ctx, () -> new Violation.Unit.Column(colMeta.getName(), realRow)
                                    .onMerged(merged)),
                            null, List.of()));
        }
        // P-6: an upper bound past the cap on an expanded table (see the row path).
        violations.recordSkipped(card - visited);
    }


    /**
     * Native per-(variable, row) evaluation of a {@code value()}-using metadata / value-check rule
     * — the native sibling of the legacy per-variable cascade (Step 3/4 of {@code executeUnified}).
     * For each column it sets the "current variable" cursor ({@code variable_name} → the column
     * name) into a per-column {@link EvaluationContext}, evaluates the rule's {@code checkExpr}
     * row-level via {@link net.cumba.corej.core.expr.eval.NativeExprEvaluator}, and appends the
     * per-row findings through {@link #addVariableRowViolations} so the output matches the legacy
     * cascade byte-for-byte. {@code varname()} / metadata operands resolve as broadcast-constant
     * per column (a guard that fails for a variable yields an all-false BitSet ⇒ no findings for
     * it); {@code value()} resolves to that column's cells. A required-but-absent LIBRARY provider
     * yields SKIPPED, matching {@link #evaluateMetadataNative} (the DEFINE one is the
     * {@link DefineNeed} gate's).
     */
    private static RuleExecutionResult evaluateVariableValueNative(Rule rule,
            @Nullable String ruleId, @Nullable String message, List<String> outputVars,
            EvaluationContext ctx, DataTableMeta meta)
    {
        Expr checkExpr = Objects.requireNonNull(checkExprOf(rule, ctx));
        // PLAN-binding-expressions I2: a var_*("LIBRARY") / define_* read inside a COMPILED binding
        // the Check reads requests its provider exactly as one in the Check does.
        // The same inlined form feeds labelTemplateStem below: a label_template(..., stem=) read
        // inside a binding selects the judged stem exactly as one in the Check does.
        Expr inlinedCheck = Objects.requireNonNull(
                net.cumba.corej.core.expr.convert.BindingInliner.inline(checkExpr, rule));
        var needed = MetadataExprScan.providerLevelsUsed(inlinedCheck);
        // (No DEFINE arm here since EB4 — the DefineNeed gate at the top of execute decided it.)
        // Fix #369 — libraryAnswerable, not `== null`: a degraded provider is non-null and would
        // otherwise serve var_*("LIBRARY") / ds_*("LIBRARY") from the STUDY library. See the
        // library_* operand gate above for why this surface needs its own check.
        if (needed.contains(net.cumba.corej.core.expr.eval.MetadataLevel.LIBRARY)
                && !LibraryAnswerability.libraryAnswerable(ctx.getLibraryProvider()))
        {
            return metadataSkipped(ruleId, message, ctx,
                    ctx.getLibraryProvider() != null
                            ? LibraryAnswerability.unavailableCause(ctx.getLibraryProvider())
                                    + " for this run, and LIBRARY-level metadata may not be"
                                    + " answered from a non-library source"
                            : "no Library metadata available");
        }

        // §3.3: enrichment keyed on what the expression reads, never on a rule-type family.
        boolean isMetadataCheck = true;
        MetadataProvider libProvider = needed.contains(
                net.cumba.corej.core.expr.eval.MetadataLevel.LIBRARY) ? ctx.getLibraryProvider()
                        : null;
        MetadataProvider defProvider = needed.contains(
                net.cumba.corej.core.expr.eval.MetadataLevel.DEFINE) ? ctx.getDefineProvider()
                        : null;
        String domainName = ctx.getDomainName();
        ViolationSink violations = new ViolationSink(ctx.getMaxErrorsPerRule());
        Set<String> excludedOutputVars = rule.excludedOutputVariablesOrAuthored();
        boolean datasetSensitivity = rule.getSensitivity() == Sensitivity.DATASET;
        int colCount = meta.getColumnCount();
        // Phase 6 (D8/D41/D41b): the per-binding ledger — a binding is a variable here too; its
        // per-row verdicts are the violations it contributes.
        BindingLedger.Builder bindings = new BindingLedger.Builder();
        // Phase 6 hoisting (D92e): arm the binding-hoist memo for the loop, so a pure
        // (cursor-free) subtree — `TRTEMFL != "Y"` beside a `value()` read, the AD0647 family —
        // evaluates over the rows ONCE instead of once per column. The per-binding contexts below
        // inherit the armed memo through toBuilder.
        EvaluationContext loopCtx = armBindingHoist(ctx);
        String judgedStem = MetadataExprScan.labelTemplateStem(inlinedCheck);
        for (int c = 0; c < colCount; c++)
        {
            DataTableColumnMeta colMeta = meta.getColumn(c);
            bindings.visited();
            // Every binding is projected per column, whatever position its $-ref sits in
            // (combined review of runbook W2–W8, W3+W4b M1): the retired legacy path projected a
            // VariableMetadataResult only when every ref sat in guard position, and a VMR on a
            // comparison's right-hand side compared against the whole map — firing on every
            // (variable, row). The per-column view is what the Check reads AND what the finding
            // reports (colCtx below is handed to addVariableRowViolations, M2).
            Map<String, Object> perColVars = projectVariablesForColumn(ctx, colMeta.getName());
            EvaluationContext colCtx = loopCtx.toBuilder().variables(perColVars).build();
            BitSet rowBits = net.cumba.corej.core.expr.eval.NativeExprEvaluator.evaluate(checkExpr,
                    colCtx);
            if (rowBits.isEmpty())
            {
                continue;
            }
            // §3.3 (owner ruling 5, 2026-08-13): Dataset sensitivity collapses the {VAR,ROW}
            // domain uniformly to its FIRST firing point — one (variable, row) — like every other
            // domain. Corpus-empty combination, defined rather than preserved.
            if (datasetSensitivity)
            {
                BitSet first = new BitSet();
                first.set(rowBits.nextSetBit(0));
                rowBits = first;
            }
            Map<String, Object> varMeta = buildVariableMetadata(colMeta, isMetadataCheck,
                    libProvider, defProvider, domainName, ctx.getTable(), ctx.getDatasetResolver());
            reportJudgedStemTemplate(varMeta, judgedStem);
            int colIdx = meta.getColumnIndex(colMeta.getName());
            bindings.note(BindingOutcome.fired(colMeta.getName(), rowBits.cardinality()));
            addVariableRowViolations(violations, rowBits, colMeta, colIdx, varMeta, outputVars,
                    colCtx, ctx, excludedOutputVars);
            if (datasetSensitivity)
            {
                break;
            }
        }
        return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                .violations(violations.stored()).partnerRows(violations.partners())
                .totalViolationCount(violations.total()).totalRows(RealRows.count(ctx.getTable()))
                .bindings(bindings.build()).build();
    }


    /**
     * Executes a rule with Group sensitivity. Iterates unique groups defined by Grouping.Variables,
     * evaluates the Check once per group using aggregated $-variables, and produces one violation
     * per failing group.
     */
    private static RuleExecutionResult executeGrouped(Rule rule, @Nullable String ruleId,
            @Nullable String message, CheckCondition check, EvaluationContext ctx)
    {
        // Caller (execute) only routes GROUP-sensitivity rules with non-null, non-empty
        // groupingVariables here. The names are already concrete: RuleSpecialiser (D77) resolved
        // their `--` wildcard (e.g. --TESTCD -> LBTESTCD) against the VARIABLE prefix at bind
        // time, under the same prefix the evaluation context carries (EC-36), so the grouping
        // index and the Check cannot disagree. The runner's own re-substitution
        // (resolveGroupingPrefixes) only ever re-resolved concrete names and was removed (runbook
        // unit CL; FINDINGS-engine-fixture-retirement F4).
        List<String> groupVars = Objects.requireNonNull(rule.effectiveGroupingVariables(),
                "grouping variables");
        GroupKeyPolicy groupingPolicy = GroupKeyPolicy.DROP_MISSING_KEYS
                .withDeclared(rule.groupingKeepMissings());
        IDataTable table = ctx.getTable();
        long rowCount = table.getRowCount();

        ViolationSink violations = new ViolationSink(ctx.getMaxErrorsPerRule());
        List<String> outputVars = outputVariablesOf(rule, check, ctx);

        // EC-44 at rule level (register value-semantics §9; rule-guide functions.md "an absent
        // group column is dropped from the key"): a grouping column absent from this dataset
        // cannot differentiate any row from any other, so it partitions nothing and is dropped
        // rather than letting createIndex return null on the full list — which would zero out
        // the rule whenever a single permissible grouping variable (e.g. --SCAT) is absent. When
        // no grouping column survives, the whole dataset is one group. (Until 2026-09-30 this
        // comment justified the drop by Python parity, retired 2026-09-17; the behaviour is
        // EC-44's — PLAN-rprfdy-offset-tp-join F1.) A QUALIFIED member (DM.RPATHCD, C3) is a key
        // column of the same one table and is dropped the same way when absent (REG-Q4 QK4,
        // owner 2026-10-09: a qualified name behaves like a bare one — it used to ERROR,
        // D-ABSENT, on its own path, which also visited the blocks in first-appearance order).
        //
        // ⭐ N16 (PLAN-merged-evaluation-table W3c): the key is read on the rule's ONE evaluation
        // table — a bare member the primary lacks that its SUPP-- delivers (CDISC-CG0536's DSSCAT
        // held in SUPPDS) is a key column like any other, exactly as the Check reads it; until
        // W3c it was dropped as absent and two records differing only in it were one group.
        // keyTable IS the evaluated table whenever every member is its own column or absent.
        IDataTable keyTable = GroupReadTable.of(ctx, groupVars);
        DataTableMeta keyMeta = keyTable.getMetaData();
        List<String> presentGroupVars = new ArrayList<>(groupVars.size());
        for (String g : groupVars)
        {
            if (g != null && keyMeta.getColumnIndex(g) >= 0)
            {
                presentGroupVars.add(g);
            }
        }

        // The Check is loop-invariant (same table + context for every block; the per-block verdict
        // is any-row-fires, anchored at the block's first flagged row), so evaluate it once on the
        // native
        // backend (B3 — group-sensitivity is native; the legacy evaluator is retired). A missing
        // checkExpr can only be a rule that bypassed installNativeExpr — a hand-built rule or an
        // unexpanded template; a refused Check is a load error since PACK I E6.
        if (checkExprOf(rule, ctx) == null)
        {
            return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                    .violations(List.of()).totalRows(RealRows.count(ctx.getTable()))
                    .status(RuleExecutionStatus.ERROR)
                    .statusMessage("Rule error — the Check has no native expression form; the "
                            + "legacy evaluator has been retired")
                    .build();
        }
        BitSet result = evaluateRowLevel(rule, ctx);
        // EC-40: resolved once for the dataset, reused by every group's anchored violation (D8),
        // and only when some row actually fired (see executeUnified for why).
        RecordKeyResolver.RowKeySpec keySpec = result.isEmpty() ? RecordKeyResolver.RowKeySpec.NONE
                : keySpecFor(ctx);

        // D94c (Review 2): a group finding's plain-column output values are computed OVER THE
        // BLOCK's flagged rows, degenerating to the single value when constant — never by reading
        // the anchor row as such. Rendered output is identical while the value is constant (the
        // 20 NO-CHANGE rules); a non-constant set renders as the distinct set (phase 5b's report
        // shape, D58) and is recorded here as the GROUP-VALUE population.
        Set<String> nonConstantOutputs = new LinkedHashSet<>();

        if (presentGroupVars.isEmpty())
        {
            // No grouping column present: the entire dataset is a single group. A group must
            // never swallow a flagged row (a minority-flagging operator like
            // is_inconsistent_across_dataset marks only the outlier rows, which are rarely
            // first): the group fires when ANY row's verdict fires, anchored at the first
            // flagged row.
            int flagged = result.nextSetBit(0);
            if (rowCount > 0 && flagged >= 0)
            {
                storeGroupedViolation(table, ctx, outputVars, flagged, violations, keySpec,
                        groupUnitOf(ctx, table, null, flagged), Map.of(),
                        () -> result.stream().asLongStream().iterator(), nonConstantOutputs);
            }
            if (!nonConstantOutputs.isEmpty())
            {
                LevelInstrument.onGroupOutputs(ctx, nonConstantOutputs);
            }
            return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                    .violations(violations.stored()).totalViolationCount(violations.total())
                    .totalRows(RealRows.count(table)).keySource(keySpec.source()).build();
        }

        // presentGroupVars holds only columns keyTable carries (CJ-2 C61)
        int[] keyColIndices = Objects.requireNonNull(
                IndexHelper.resolveColumnIndices(keyMeta, presentGroupVars),
                "a present grouping column resolves on the key table");
        // PLAN-corej-memory-footprint §2.5: the rule-level grouping is the engine's one identity
        // grouping too. Its shipped default discards a group whose key carries a genuine missing
        // marker (a row with a blank key component joins no group); an authored
        // `Grouping.keep_missings: true` keeps it.
        net.cumba.corej.core.exec.group.GroupIndex index = IndexHelper.index(keyTable,
                keyColIndices, null, groupingPolicy, ruleId);
        for (int g = 0; g < index.groupCount(); g++)
        {
            // The group fires when ANY of its rows' verdicts fire — not just the group's first
            // (representative) row. A minority-flagging operator marks only the outlier rows of an
            // inconsistent group; under representative-row collection a group whose majority comes
            // first reported nothing, making the outcome depend on physical record order. Anchor
            // the single group-level violation at the first flagged row (an actually-offending
            // record). The group's rows are rows of keyTable, which are the evaluated table's rows
            // one for one (GroupReadTable): the key cells are read there, the finding on `table`.
            int size = index.size(g);
            for (int i = 0; i < size; i++)
            {
                int row = index.rowAt(g, i);
                if (result.get(row))
                {
                    int group = g;
                    storeGroupedViolation(table, ctx, outputVars, row, violations, keySpec,
                            groupUnitOf(ctx, keyTable, keyColIndices, row),
                            groupKeyOf(keyTable, presentGroupVars, keyColIndices, row),
                            () -> groupFlaggedIterator(index, group, result), nonConstantOutputs);
                    break;
                }
            }
        }

        if (!nonConstantOutputs.isEmpty())
        {
            LevelInstrument.onGroupOutputs(ctx, nonConstantOutputs);
        }
        return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                .violations(violations.stored()).totalViolationCount(violations.total())
                .totalRows(RealRows.count(table)).keySource(keySpec.source()).build();
    }


    /**
     * Records one Group-sensitivity violation anchored at {@code row} (the first flagged row of a
     * failing group), or a skipped-count when the per-rule error cap is reached. Shared by
     * {@link #executeGrouped}'s per-block path and its all-rows single-group fallback.
     *
     * <p>
     * {@code unit} is the group's identity as resolved by the <em>caller</em> (which knows the
     * block), or {@code null} on the single-level path — never derived from the anchor row here:
     * the anchor is the running level's first flagged row, so two levels flagging different rows of
     * one group would key the same group twice.
     * </p>
     *
     * <p>
     * D94c: the output values are {@linkplain #extractGroupOutputValues computed over the block's
     * flagged rows}, not read off the anchor row — {@code flagged} supplies those rows (the anchor
     * among them), {@code nonConstant} collects the variables whose value-set did not degenerate.
     * </p>
     */
    private static void storeGroupedViolation(IDataTable table, EvaluationContext ctx,
            List<String> outputVars, long row, ViolationSink violations,
            RecordKeyResolver.RowKeySpec keySpec, Violation.@Nullable Unit unit,
            Map<String, String> groupKey, FlaggedRows flagged, Set<String> nonConstant)
    {
        if (violations.wantsMore())
        {
            Map<String, String> values = extractGroupOutputValues(table, ctx, outputVars, row,
                    flagged, nonConstant);
            RowIdentity ri = readRowIdentity(table, ctx.getVariableWildcardPrefix(),
                    ctx.getDomainName(), row);
            // Q-A (owner 2026-10-05): a Group finding keeps D94c's distinct sets as its values and
            // lists nothing by name; the anchor row's identity (usubjid / seq / keys) rides along
            // for v1 and is what a group-keyed surface drops (Violation.isGroupFinding).
            violations.store(new Violation(table.getRealRowIndex(row), values, ri.usubjid(),
                    ri.seq(), RecordKeyResolver.readRowKeys(table, keySpec, row), null, unit,
                    groupKey, List.of()));
        }
        else
        {
            violations.recordSkipped(1);
        }
    }


    /**
     * D29 — the grouping key of the block containing {@code row}, as an ordered
     * {@code grouping variable -> block value} map (a missing key cell reports its marker through
     * {@link #reportedValue}; the key columns are constant across a block, so any row of the block
     * yields the block's key). Empty when no grouping column is present and the whole dataset is
     * one group. Stamped on every grouped violation — unlike {@link #groupUnitOf}, which stamps
     * only on the per-level path — because the report keys a group finding by its group variables
     * on the shipped single-level path too (D66a).
     */
    private static Map<String, String> groupKeyOf(IDataTable table, List<String> groupVars,
            int @Nullable [] keyColIndices, long row)
    {
        if (keyColIndices == null || keyColIndices.length == 0)
        {
            return Map.of();
        }
        Map<String, String> key = LinkedHashMap.newLinkedHashMap(keyColIndices.length);
        for (int i = 0; i < keyColIndices.length; i++)
        {
            IDataValue dv = table.getColumn(keyColIndices[i]).getDataValue(row);
            // Rendered for the report's key slab (its only consumer), so one rendering: a missing
            // component prints its marker (reportedValue), not null.
            key.put(groupVars.get(i), reportedValue(dv));
        }
        return key;
    }

    /** The flagged rows of one grouping block, iterable more than once (one pass per column). */
    @FunctionalInterface
    private interface FlaggedRows
    {

        java.util.PrimitiveIterator.OfLong iterator();

    }

    /**
     * The flagged rows of group {@code g} of {@code index}, ascending — the rows of a group finding
     * ({@code PLAN-corej-memory-footprint} §2.5: read straight off the index's rows, no view).
     */
    private static java.util.PrimitiveIterator.OfLong groupFlaggedIterator(
            net.cumba.corej.core.exec.group.GroupIndex index, int g, BitSet result)
    {
        int size = index.size(g);
        return new java.util.PrimitiveIterator.OfLong()
        {

            private int i;

            private long next = -1;

            @Override
            public boolean hasNext()
            {
                while (next < 0 && i < size)
                {
                    int row = index.rowAt(g, i++);
                    if (result.get(row))
                    {
                        next = row;
                    }
                }
                return next >= 0;
            }


            @Override
            public long nextLong()
            {
                if (!hasNext())
                {
                    throw new java.util.NoSuchElementException();
                }
                long row = next;
                next = -1;
                return row;
            }
        };
    }


    /**
     * D94c (Review 2) — the group-finding output projection, computed <b>over the block</b>: for
     * every projected {@code Output_Variables} entry that is a plain primary-table column, the
     * value is the block's flagged rows' <b>distinct set</b>, which <i>"degenerates to the single
     * value when the variable is in fact constant"</i> (D94b) — never a plain read of the anchor
     * row. The rendered output is identical to the anchor read while the value is constant across
     * the violating rows, which D94a measures true of the 20 NO-CHANGE rules; a NON-constant set
     * renders as the distinct set itself (<b>phase 5b's report shape</b>, D58 — {@code "[a, b]"},
     * the same {@code scalarToString} form a $-operation's collection result uses) and the variable
     * is recorded in {@code nonConstant} — the GROUP-VALUE population, observed by
     * {@link LevelInstrument#onGroupOutputs}.
     *
     * <p>
     * Deliberately untouched, with their anchor-row semantics: {@code $}-operation references
     * (group-constant or wider for every corpus output — D94 (iii)) and the dataset-scope virtuals
     * ({@code record_count}, {@code ds_*} facts), which are row-independent anyway. ⛔ REMOVED
     * 2026-09-21: the unqualified joined fallback (per-row join reads). ⭐ A dotted joined entry
     * takes the distinct set like a primary column since QNU N18 (D72), read through the join.
     * </p>
     */
    private static Map<String, String> extractGroupOutputValues(IDataTable table,
            EvaluationContext ctx, List<String> outputVars, long anchorRow, FlaggedRows flagged,
            Set<String> nonConstant)
    {
        Map<String, String> values = extractOutputValues(table, ctx, outputVars, anchorRow);
        DataTableMeta meta = table.getMetaData();
        for (Map.Entry<String, String> entry : values.entrySet())
        {
            String name = entry.getKey();
            // Mirror extractOutputValues' resolution order: names it resolved as $-refs or
            // dataset-scope virtuals never read a column here either.
            if (name.startsWith("$") || "record_count".equals(name)
                    || ExprCompiler.datasetScopeOperandValue(ctx, name) != null)
            {
                continue;
            }
            java.util.function.LongFunction<IDataValue> cellAt;
            int dot = name.indexOf('.');
            if (dot > 0)
            {
                // ⭐ QNU N18 (D72): a dotted joined entry is a column of the augmented primary like
                // any other, so a group finding reports ITS distinct set over the flagged rows
                // too, read through the join exactly as extractOutputValues reads the anchor row —
                // it used to keep the anchor row's value while the bare entry got D94c's set.
                // A dotted entry no join serves (the Fix #18 identifier) is left as it is.
                JoinLookup lookup = ctx.joins().get(name.substring(0, dot));
                String joinedColumn = name.substring(dot + 1);
                if (lookup == null || !lookup.hasColumn(table, anchorRow, joinedColumn))
                {
                    continue;
                }
                // a view part answers for every row (W6 retired the row-dependent lookups)
                cellAt = row -> lookup.lookupValue(table, row, joinedColumn, false);
            }
            else
            {
                int col = meta.getColumnIndex(name);
                // A bare name the primary does not carry may be a supplemental qualifier
                // delivered by the declared SUPP merge (the view's SUPP part) — the Check read it
                // that way, so the group finding reports its distinct set that way too (combined
                // review of runbook W2–W8, W2 L3: it used to keep the anchor row's value).
                IDataTableColumn column = col >= 0 ? table.getColumn(col) : ctx.suppQualifier(name);
                if (column == null)
                {
                    continue;
                }
                cellAt = column::getDataValue;
            }
            // First-seen (block) order — stable and matching the data. The keys of this
            // LinkedHashMap are the distinct set D94b's Shape A describes, deduplicated on VALUE
            // IDENTITY (a missing as its MissingMember, a present value as its text), and each maps
            // to its report rendering: a missing and a present "." are two values even though both
            // print "." (review round 2, L2 — D11 / D34 #5-2).
            Map<Object, String> distinctByIdentity = new LinkedHashMap<>();
            for (java.util.PrimitiveIterator.OfLong it = flagged.iterator(); it.hasNext();)
            {
                long row = it.nextLong();
                IDataValue dv = cellAt.apply(row);
                MissingValue missing = net.cumba.corej.core.expr.eval.TypedValue
                        .missingIdentityOf(dv);
                distinctByIdentity.putIfAbsent(missing != null
                        ? new net.cumba.corej.core.expr.eval.Primitives.MissingMember(missing)
                        : dv.getValueAsString(), reportedValue(dv));
            }
            List<String> distinct = new ArrayList<>(distinctByIdentity.values());
            if (distinct.size() > 1)
            {
                // D58 / phase 5b: the distinct-set report shape. A group finding carries only
                // group-constant values, and for a genuinely varying variable the group-constant
                // value IS the distinct set over the violating rows — rendered exactly like a
                // $-operation's collection result ("[a, b]", scalarToString), so one finding
                // renders multi-valued facts one way. Strictly more informative than the anchor
                // value it replaces, which was an arbitrary representative (D94b, D106f(ii)).
                nonConstant.add(name);
                entry.setValue(scalarToString(distinct));
            }
            else if (!distinct.isEmpty())
            {
                entry.setValue(distinct.get(0));
            }
        }
        return values;
    }


    /**
     * The {@linkplain Violation.Unit.Group group unit} of the block containing {@code row}: the
     * resolved grouping-key tuple, read from the flagged row itself (the key columns are constant
     * across a block, so any row of the block yields the block's key). Empty when no grouping
     * column is present — the whole dataset is then one group. {@code null} on the single-level
     * path, like every other stamp.
     */
    private static Violation.@Nullable Unit groupUnitOf(EvaluationContext ctx, IDataTable table,
            int @Nullable [] keyColIndices, long row)
    {
        if (ctx.getLevelPlan() == null)
        {
            return null;
        }
        if (keyColIndices == null || keyColIndices.length == 0)
        {
            return new Violation.Unit.Group(List.of());
        }
        List<Object> key = new ArrayList<>(keyColIndices.length);
        for (int c : keyColIndices)
        {
            IDataValue dv = table.getColumn(c).getDataValue(row);
            // ⭐ An IDENTITY (the first-claim stamp): a missing component is its MissingMember,
            // so MIS and MIS_A stamp two units exactly as the grouping forms two blocks (D11),
            // and neither can collide with a present "." or "". A present component is its KeyPart
            // identity (PLAN-grouping-key-identity, family U) -- the identity the grouping itself
            // partitions by -- so two groups whose values merely RENDER alike (4.9999999999994
            // and 5.0) stamp two units, and a weaker level's finding on one is not dropped as a
            // re-report of the other.
            MissingValue missing = net.cumba.corej.core.expr.eval.TypedValue.missingIdentityOf(dv);
            key.add(missing != null
                    ? new net.cumba.corej.core.expr.eval.Primitives.MissingMember(missing)
                    : GroupKeyPolicy.KEEP_MISSING_KEYS.keyIdentity(dv));
        }
        // Group's compact constructor takes the defensive unmodifiable copy.
        return new Violation.Unit.Group(key);
    }


    /**
     * OD-7 / MET #15 ({@code PLAN-merged-evaluation-table} W3a): a rule whose referenced names
     * include a merged column carrying a {@code MERGE_ERROR} — a supplemental qualifier two rows
     * qualify for one record, a subject- and a record-level row for one subject, an {@code IDVAR}
     * the primary lacks (§3.5.3 cases 2, 3, 5, 6, 9-overlap) — is the rule's ERROR, quoting the
     * flag; a rule that does not reference the column runs normally. The names are the rule's
     * static reads: every level's Check, the compiled bindings, {@code Output_Variables} and the
     * grouping variables. A dynamic read ({@code colref}) of a flagged column errors at read time
     * ({@link MergeErrorReadException}).
     */
    private static @Nullable RuleExecutionResult mergeErrorGate(Rule rule,
            MergedEvaluation.Built view, @Nullable String ruleId, @Nullable String message,
            IDataTable table)
    {
        if (view.flagged().isEmpty())
        {
            return null;
        }
        Set<String> referenced = referencedNames(rule);
        Map.Entry<String, String> read = null;
        for (Map.Entry<String, String> flag : view.flagged().entrySet())
        {
            if (read == null
                    && referenced.contains(flag.getKey().toUpperCase(java.util.Locale.ROOT)))
            {
                read = flag;
            }
        }
        if (read == null)
        {
            return null;
        }
        String errorMsg = MergedEvaluation.flagMessage(read.getKey(), read.getValue());
        LOGGER.log(System.Logger.Level.WARNING, "[{0}] {1}", ruleId != null ? ruleId : "?",
                errorMsg);
        Violation sentinel = new Violation(0, Map.of("__error__", errorMsg));
        return RuleExecutionResult.builder().ruleId(ruleId).message(message)
                .violations(List.of(sentinel)).totalRows(RealRows.count(table))
                .status(RuleExecutionStatus.ERROR).statusMessage(errorMsg).build();
    }


    /**
     * The column names a rule reads statically, upper-cased: the {@code COLUMN} and
     * {@code DOTTED_REF} operands of every level's Check and of every compiled binding, its
     * {@code Output_Variables} and its grouping variables.
     */
    static Set<String> referencedNames(Rule rule)
    {
        Set<String> out = new java.util.HashSet<>();
        for (CheckCondition condition : rule.checkConditions())
        {
            collectNames(net.cumba.corej.core.expr.CheckToExpr.toExpr(condition), out);
        }
        for (net.cumba.corej.core.model.CompiledBinding binding : rule.bindingOrder())
        {
            collectNames(binding.expression(), out);
        }
        if (rule.getOutcome() != null && rule.getOutcome().getOutputVariables() != null)
        {
            for (String name : rule.getOutcome().getOutputVariables())
            {
                out.add(name.toUpperCase(java.util.Locale.ROOT));
            }
        }
        if (rule.getGrouping() != null && rule.getGrouping().getVariables() != null)
        {
            for (String name : rule.getGrouping().getVariables())
            {
                out.add(name.toUpperCase(java.util.Locale.ROOT));
            }
        }
        return out;
    }


    private static void collectNames(Expr expr, Set<String> out)
    {
        switch (expr)
        {
        case Expr.Lit lit ->
        {
            if (lit.value() instanceof List<?> elements)
            {
                for (Object element : elements)
                {
                    if (element instanceof Expr nested)
                    {
                        collectNames(nested, out);
                    }
                }
            }
            else if (lit.value() instanceof Expr.SidedKey key)
            {
                // a sided group= member's left side is a static read of this row's table — a
                // qualified J.X a merged column (PLAN-engine-two-hop-sided-group-key E7)
                collectNames(key.left(), out);
            }
        }
        case Expr.Ref ref ->
        {
            if (ref.kind() == net.cumba.corej.core.expr.OperandKind.COLUMN
                    || ref.kind() == net.cumba.corej.core.expr.OperandKind.DOTTED_REF)
            {
                out.add(ref.name().toUpperCase(java.util.Locale.ROOT));
            }
        }
        case Expr.Not not -> collectNames(not.inner(), out);
        case Expr.And and -> and.parts().forEach(p -> collectNames(p, out));
        case Expr.Or or -> or.parts().forEach(p -> collectNames(p, out));
        case Expr.Binary binary ->
        {
            collectNames(binary.left(), out);
            collectNames(binary.right(), out);
        }
        case Expr.Call call ->
        {
            call.args().forEach(arg -> collectNames(arg, out));
            call.kwargs().values().forEach(arg -> collectNames(arg, out));
        }
        }
    }


    /**
     * Fix #15: infers Output_Variables from Check leaves when {@code Outcome.Output_Variables} is
     * absent or empty. Mirrors Python's {@code RuleProcessor._extract_targets_from_conditions}
     * (cdisc_rules_engine/utilities/rule_processor.py:707) — walks the condition tree and, per
     * leaf, contributes the leaf's target column with three Python-parity rules:
     * <ol>
     * <li><b>{@code not_exists} leaves contribute nothing</b> — you do not report a value for a
     * column asserted absent.</li>
     * <li>Every other leaf contributes its target column ({@code name}); this is Python's
     * {@code value.target} (the variable the operator checks), which equals the CORE leaf
     * name.</li>
     * <li>{@code additional_columns_empty} / {@code additional_columns_not_empty} expand to every
     * dataset column matching {@code ^<name>\d+$} (e.g. {@code TSVAL1, TSVAL2, …}).</li>
     * </ol>
     * <p>
     * Preserves first-encounter order, deduplicates. {@code $}-prefixed references are collected
     * here; the projection ({@link #inferredOutputVariables}) then drops every binding the
     * load-time derivation does not derive (confirmation look MED-1), so a binding reaches the
     * {@code $}-branch of {@link #extractOutputValues} only when the load gate has judged it;
     * leaves with a null name (e.g. {@code get_dataset} operators) contribute nothing.
     */
    static java.util.SequencedSet<String> collectCheckLeafColumns(CheckCondition check,
            DataTableMeta meta)
    {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        collectCheckLeafColumnsRecursive(check, meta, out);
        return out;
    }


    /**
     * The output-variable list every projection path must use for {@code rule}: the effective
     * (authored + derived) list, or — when that list is empty — the {@code Fix #15} inference from
     * {@code check}'s leaves minus every name the author excluded and every binding the derivation
     * does not derive ({@link #inferredOutputVariables}).
     *
     * <p>
     * EC-37 keeps the inference alive for the legacy {@code additional_columns_*} shape, whose
     * numeric-suffix expansion needs table metadata and is therefore never derived at load time.
     * E-2 is the second half: the inference must not re-project what the author excluded — a list
     * that is empty <em>because</em> of {@code !X} entries stays without X ("absent on every
     * projection path"), so a fully-excluded rule projects the inference minus the exclusions, not
     * the raw inference and not nothing.
     *
     * <p>
     * ⚠ This is the ONE place the pair is computed. It was duplicated across
     * {@link #executeUnified} and the grouped path, and the retired {@code CohortRunner} carried
     * neither half — so a fully-excluded rule projected {@code {}} on the cohort path and the
     * exclusion-filtered inference on the per-rule path, breaking that runner's byte-identity
     * contract (found by the {@code Fix #354} review, 2026-08-23). Keeping the single site is what
     * made the divergence impossible rather than merely fixed. {@code check} must be the
     * <em>resolved</em> check — post {@code --}-prefix substitution — or the inferred names are the
     * unresolved wildcards.
     */
    static List<String> projectedOutputVariables(Rule rule, CheckCondition check,
            DataTableMeta meta)
    {
        List<String> outputVars = rule.effectiveOutputVariablesOrAuthored();
        if (!outputVars.isEmpty())
        {
            return outputVars;
        }
        return inferredOutputVariables(rule, List.of(check), meta);
    }


    /**
     * The {@code Fix #15} inference over {@code checks} (every level's condition on a multi-level
     * rule, the one condition otherwise), minus the author's exclusions and minus every binding the
     * load-time derivation does not derive ({@link OutputVariableDeriver#underivedBindingIds}). The
     * one inference both projection sites ({@link #projectedOutputVariables} and the level-plan
     * builder) read.
     *
     * <p>
     * ⭐ {@code PLAN-output-variable-null-key-provenance} confirmation look MED-1, decision (b): a
     * leaf's subject slot may be a {@code $}-reference, and the walk adds it. A binding the deriver
     * never derives — a bulk result such as {@code $c: extract_metadata("Compression")} read only
     * in the Check, or one read only under negated existence (D3) — was therefore projected here,
     * past the load gate that judges the effective list
     * ({@code RulePackageLoader.validateReportedBindingTypes}), and an untyped one ERRORed the rule
     * at run time on a reader that did not publish the key. Subtracting the deriver's own decision
     * makes the two projections agree: since D4a derives every other binding, and a derived,
     * unexcluded binding makes the effective list non-empty (so this inference never runs), the
     * inference now projects <b>no</b> binding at all, and every binding any path projects is one
     * the load gate has judged.
     * </p>
     */
    private static List<String> inferredOutputVariables(Rule rule,
            java.util.Collection<CheckCondition> checks, DataTableMeta meta)
    {
        java.util.SequencedSet<String> inferred = new LinkedHashSet<>();
        for (CheckCondition check : checks)
        {
            inferred.addAll(collectCheckLeafColumns(check, meta));
        }
        inferred.removeAll(rule.excludedOutputVariablesOrAuthored());
        if (!inferred.isEmpty() && !rule.bindingOrder().isEmpty())
        {
            inferred.removeAll(OutputVariableDeriver.underivedBindingIds(rule));
        }
        return List.copyOf(inferred);
    }


    private static void collectCheckLeafColumnsRecursive(CheckCondition check, DataTableMeta meta,
            java.util.SequencedSet<String> out)
    {
        switch (check)
        {
        case CheckConditionAll all ->
        {
            for (var c : all.getConditions())
            {
                collectCheckLeafColumnsRecursive(c, meta, out);
            }
        }
        case CheckConditionAny any ->
        {
            for (var c : any.getConditions())
            {
                collectCheckLeafColumnsRecursive(c, meta, out);
            }
        }
        case CheckConditionNot not -> collectCheckLeafColumnsRecursive(not.getCondition(), meta,
                out);
        case net.cumba.corej.core.model.CheckConditionExpression expression -> collectExprLeafTargets(
                expression.expr(), meta, out);
        // No `default`: CheckCondition is sealed and these four arms are the whole type (L5).
        }
    }


    /**
     * The Fix #15 per-leaf projection rule read off an {@link Expr} instead of the retired
     * {@code CheckConditionLeaf} — phase 7 of {@code PLAN-typed-expression-engine}.
     *
     * <p>
     * ⚠⚠ <b>Why this exists at all.</b> Before phase 7 an expression Check was lowered to the v1
     * leaf AST at load, so this Fix #15 fallback walked leaves for every rule. Taking the lowering
     * off the load path left {@code CheckConditionExpression} in the {@code default} arm, where it
     * contributes <b>nothing</b> — and the inference silently returns an empty list rather than
     * failing. It was caught by the <em>vacuity control</em> inside
     * {@code OutputVariableExclusionProjectionTest}, not by its assertion: the assertion (an
     * excluded name must not be re-projected) keeps passing when there is nothing to project.
     * </p>
     *
     * <p>
     * ⚑ It was <b>already</b> true of the 68 corpus expressions that never lowered, so this repairs
     * a latent gap rather than only one the phase opened. Measured zero movement on the shipped
     * corpus either way — the load-time {@link OutputVariableDeriver} derivation has been
     * {@code Expr}-based for every rule all along, and this fallback fires only where that
     * derivation leaves the effective list empty.
     * </p>
     *
     * <p>
     * The selection rule is the leaf walker's, transcribed: the <b>left</b> operand of a comparison
     * and a predicate call's <b>first</b> argument are the leaf's {@code name} slot; the existence
     * predicates whose name is not a projectable column — {@code ds_exists}, and {@code var_exists}
     * under {@code not} — are skipped; and {@code additional_columns_*} keeps its numeric-suffix
     * expansion against the table metadata, which is the whole reason EC-37 left this inference at
     * runtime.
     * </p>
     */
    private static void collectExprLeafTargets(@Nullable Expr expr, DataTableMeta meta,
            java.util.SequencedSet<String> out)
    {
        switch (expr)
        {
        case null ->
        {
            // no expression surface
        }
        case Expr.And and ->
        {
            for (var part : and.parts())
            {
                collectExprLeafTargets(part, meta, out);
            }
        }
        case Expr.Or or ->
        {
            for (var part : or.parts())
            {
                collectExprLeafTargets(part, meta, out);
            }
        }
        case Expr.Not not when not.inner() instanceof Expr.Call c
                && "var_exists".equals(c.name()) ->
        {
            // the negated presence fact names a column the rule asserts ABSENT — not projectable,
            // as the retired var_not_exists spelling was skipped (PLAN-language-retirements F8)
        }
        case Expr.Not not -> collectExprLeafTargets(not.inner(), meta, out);
        case Expr.Binary binary -> addExprTarget(binary.left(), meta, null, out);
        case Expr.Call call ->
        {
            if (!call.args().isEmpty())
            {
                addExprTarget(call.args().get(0), meta, call.name(), out);
            }
        }
        default ->
        { // Lit / bare Ref at the root — no leaf target to project
        }
        }
    }


    /**
     * Contributes one operand's column name under {@link #collectExprLeafTargets}' rules.
     *
     * @param operand
     *            the leaf's {@code name}-slot operand
     * @param meta
     *            the table metadata, for the {@code additional_columns_*} suffix expansion
     * @param operator
     *            the predicate call's name, or {@code null} for a comparison
     * @param out
     *            the accumulating projection
     */
    private static void addExprTarget(Expr operand, DataTableMeta meta, @Nullable String operator,
            java.util.SequencedSet<String> out)
    {
        if ("ds_exists".equals(operator))
        {
            return;
        }
        // The target may sit under a conversion or affix wrapper (date(X), num(X), len(X)); the
        // leaf form carried the bare name, so unwrap to the same place.
        Expr inner = operand;
        while (inner instanceof Expr.Call wrapper && wrapper.args().size() == 1
                && wrapper.kwargs().isEmpty())
        {
            inner = wrapper.args().get(0);
        }
        if (!(inner instanceof Expr.Ref ref))
        {
            return;
        }
        String name = ref.name();
        if (name == null || name.isEmpty())
        {
            return;
        }
        if (("additional_columns_empty".equals(operator)
                || "additional_columns_not_empty".equals(operator)) && meta != null)
        {
            // A column-name match: case-insensitive on every surface (owner ruling 2026-09-28,
            // PLAN-case-insensitive-templates, register entry CIT §1).
            Pattern pat = Pattern.compile("^" + Pattern.quote(name) + "\\d+$",
                    Pattern.CASE_INSENSITIVE);
            for (int i = 0; i < meta.getColumnCount(); i++)
            {
                String col = meta.getColumn(i).getName();
                if (pat.matcher(col).matches())
                {
                    out.add(col);
                }
            }
            return;
        }
        out.add(name);
    }


    /**
     * Fix #17: pre-resolves {@code --} wildcards in output-variable names against the primary
     * domain's prefix. Mirrors Python's {@code _extract_targets_from_output_variables} →
     * {@code _replace_variable_wildcards}. When no domain prefix is available (e.g. Domain Presence
     * Check rules), wildcards are left literal and the downstream column lookup falls through as
     * before.
     *
     * <p>
     * ⚠ This is the raw-entry shape {@code Fix #356} fixed at the three <em>generation</em> sites
     * ({@code DatasetRuleResolver#specialiseStaticRules}, {@code TokenExpander},
     * {@code WildcardExpander}) — and it is deliberately NOT routed through
     * {@link net.cumba.corej.core.model.OutputVariableToken#mapName}, because an
     * {@code OutputVariableToken} can never reach here. Every list that arrives is a
     * {@link #projectedOutputVariables} result (:1051, :2065), i.e. either
     * {@code Rule#effectiveOutputVariablesOrAuthored} — the derived list, whose authored half went
     * through {@code OutputVariableToken.includes} and whose exclusions were subtracted, or the
     * kill-switch fallback's {@code applyExclusions} — or the Fix #15 inference over Check leaf
     * column names, also exclusion-filtered. Marker-bearing entries are gone before resolution,
     * never after it. Re-verify this if a caller ever hands {@code extractOutputValues} a raw
     * {@code Outcome.getOutputVariables()}.
     * </p>
     */
    private static List<String> resolveOutputVarWildcards(List<String> outputVars,
            @Nullable String domainPrefix, @Nullable String datasetPrefix)
    {
        // EC-36: an EMPTY prefix is legitimate (SUPP/SQ: --QNAM -> QNAM), so only a null prefix
        // means "nothing to resolve against".
        if (outputVars == null || outputVars.isEmpty() || domainPrefix == null)
        {
            return outputVars;
        }
        boolean needsResolve = false;
        for (String name : outputVars)
        {
            if (name != null && name.contains("--"))
            {
                needsResolve = true;
                break;
            }
        }
        if (!needsResolve)
        {
            return outputVars;
        }
        List<String> resolved = new ArrayList<>(outputVars.size());
        for (String name : outputVars)
        {
            resolved.add(resolveOutputVarName(name, domainPrefix, datasetPrefix));
        }
        return resolved;
    }


    /**
     * EC-36: an {@code Output_Variables} entry splits the same way a Check value does — the dataset
     * half of a dot-qualified entry keeps the CDISC domain code
     * ({@link DatasetIdentity#resolveDatasetHalf}: {@code SUPP--} / {@code SQAP--} is the
     * supplemental family of that code, {@code SQAPMH.QVAL} on {@code APMH} —
     * {@code PLAN-split-supp-resolution} D10), the column half takes the variable prefix. Without
     * the split the identical string resolved to one dataset in the Check and {@code SUPPMH.QVAL}
     * in the finding, so a violation named a different dataset than the one that was actually read.
     */
    private static @Nullable String resolveOutputVarName(@Nullable String name,
            @Nullable String variablePrefix, @Nullable String datasetPrefix)
    {
        if (name == null || !name.contains("--") || variablePrefix == null)
        {
            return name;
        }
        String dsPrefix = datasetPrefix != null ? datasetPrefix : variablePrefix;
        int dot = name.indexOf('.');
        if (dot < 0)
        {
            return name.replace("--", variablePrefix);
        }
        return DatasetIdentity.resolveDatasetHalf(name.substring(0, dot), dsPrefix) + "."
                + name.substring(dot + 1).replace("--", variablePrefix);
    }


    /**
     * The run's wildcard column cache when a shared index cache exists, otherwise a fresh one
     * scoped to this execution ({@code PLAN-identity-safe-join-caches} D4).
     */
    private static WildcardForeignColumnCache runWildcardColumns(@Nullable JoinCache joinCache)
    {
        JoinCache.SharedIndexCache shared = joinCache != null ? joinCache.getSharedIndexCache()
                : null;
        return shared != null ? shared.wildcardColumns() : new WildcardForeignColumnCache();
    }


    /**
     * EC-12 (Option A): expands any {@code ${*}} wildcard Output_Variables entry to one concrete
     * {@code <foreign>.<column>} entry per matching foreign-dataset column. The expansion is
     * row-invariant (the foreign table's column set is fixed for the run), so the resulting
     * concrete entries then resolve through the existing dot-branch of
     * {@link #extractOutputValues}, and finding-combination folds all of them into a single
     * combined finding.
     *
     * <p>
     * Only driver-free wildcards are expanded here. A wildcard that also carries a {@code ${VAR}}
     * driver — or a scalar driver template — is passed through verbatim, which is a defensive no-op
     * for a loaded rule: since {@code PLAN-bugfix-engine-define} OV (BD1 (a), T13) an authored
     * driver entry is a load error and the derivation never derives one, so no driver-bearing entry
     * reaches this pass (there is no scalar path to resolve it per row — the projection dropped
     * such an entry silently, BACKLOG F2). Entries with no placeholder pass through unchanged. When
     * the foreign dataset is not joined/resolvable the wildcard entry is dropped (the
     * unresolved-Output_Variables policy). The common case (no wildcard entry at all) returns the
     * input list without allocating.
     * </p>
     */
    private static List<String> expandOutputVarWildcards(List<String> outputVars,
            EvaluationContext ctx)
    {
        boolean anyWildcard = false;
        for (String v : outputVars)
        {
            if (v != null && OperandSubstitutor.hasPlaceholder(v))
            {
                anyWildcard = true;
                break;
            }
        }
        if (!anyWildcard)
        {
            return outputVars;
        }
        List<String> expanded = new ArrayList<>(outputVars.size());
        for (String v : outputVars)
        {
            if (v == null || !OperandSubstitutor.hasPlaceholder(v))
            {
                expanded.add(v);
                continue;
            }
            OperandSubstitutor.ParsedOperand parsed = OperandSubstitutor.parse(v);
            // Driver-free ${*} wildcard only; a driver-bearing entry is unreachable for a loaded
            // rule (refused at load / never derived, PLAN-bugfix-engine-define OV) and is passed
            // through unchanged as a defensive no-op.
            if (!(parsed instanceof OperandSubstitutor.Wildcard w) || w.hasDrivers())
            {
                expanded.add(v);
                continue;
            }
            String foreign = w.foreignDataset();
            // Fix #358: a foreign wildcard over a split domain expands against the union's
            // column set instead of nothing.
            IDataTable ft = foreign != null
                    ? SplitDomainResolution.resolveTableOrThrow(ctx.getDatasetResolver(), foreign,
                            ctx.getRuleId())
                    : ctx.getTable();
            if (ft == null)
            {
                continue; // no joined dataset -> omit (unresolved-OV policy)
            }
            // Row-independent: driver-free wildcard, null ctx accepted by toColumnPattern.
            Pattern p = OV_WILDCARD_PATTERNS.computeIfAbsent(v,
                    _ -> OperandSubstitutor.toColumnPattern(w, null, 0L));
            DataTableMeta fm = ft.getMetaData();
            for (int c : ctx.getWildcardColumns().matchingColumns(ft, p))
            {
                String col = fm.getColumn(c).getName();
                expanded.add(foreign != null ? foreign + '.' + col : col);
            }
        }
        return expanded;
    }


    /**
     * The text a finding reports for a cell: a present value verbatim ({@code ""} included), a
     * missing value its MARKER — {@code "."} for {@code MIS}, {@code ".A"} for {@code MIS_A}, ….
     *
     * <p>
     * ⭐⭐ Owner, 2026-09-25 ({@code PLAN-member-set-identity-hardening} §7 Q1), on a missing joined
     * output: <i>"print the marker. Accepted that this might look like a literal."</i> ⇒ the report
     * says what the data says, and "the variable is there and blank" ({@code ""}) no longer prints
     * like "the variable is there and missing" — the distinction {@code D34 #1}/{@code #3} keep
     * everywhere else. Every release before printed {@code ""} for both.
     * </p>
     *
     * <p>
     * ⭐ <b>One rendering for joined AND primary cells — ruled by precedent, not a second
     * decision.</b> {@code D72}: <i>"A merged column behaves in EVERY respect like a primary
     * column"</i>; {@code NF §9c}: <i>"Wherever they are used they should behave identically."</i>
     * A report is a use, so every site that renders a cell into a finding goes through here: the
     * joined and primary output columns, {@code variable_value} (both arms), the group finding's
     * distinct set and grouping key, the row identity ({@code USUBJID} / {@code SEQ}) and the EC-40
     * record key ({@code RecordKeyResolver.readRowKeys}). Where a value is an IDENTITY (the
     * group-unit stamp, composite membership keys, {@code not contains_all} members) a missing is a
     * {@code Primitives.MissingMember} object instead — equal only to the same marker, and
     * rendering as that same marker if it is ever printed (a {@code $}-tuple set in
     * {@code Output_Variables} prints {@code [W1, .]}).
     * </p>
     *
     * <p>
     * ⚠ {@code TypedValue.missingIdentityOf}, and the IDENTITY's own rendering — never
     * {@code getValueAsString()}: a NaN-carrying {@code DataValueDouble} is a missing whose
     * {@code getValueAsString()} is {@code "NaN"} (terminal review MED-2 of
     * {@code PLAN-joined-value-accessor}), and the canonical predicate hands back its marker. It is
     * exactly as wide as the {@code isMissingOrInvalid()} test it replaces: that predicate is where
     * {@code missingIdentityOf} derives a missing from, so no cell reported {@code ""} before is
     * reported as a present text now.
     * </p>
     */
    static String reportedValue(IDataValue dv)
    {
        MissingValue identity = net.cumba.corej.core.expr.eval.TypedValue.missingIdentityOf(dv);
        return identity != null ? identity.toString() : dv.getValueAsString();
    }

    /**
     * A <b>non-record</b> finding's projection ({@code PLAN-finding-values-record-level-only} V1 /
     * V8 (b)): the entries that carry a value, and the raw columns listed by name without one.
     *
     * @param values
     *            the valued entries in effective order — dataset-scope bindings, dataset facts,
     *            metadata; never a raw column's cell, never a per-row binding's value (Q-C)
     * @param namedColumns
     *            the raw columns the dataset carries and the per-row bindings (Q-C), in effective
     *            order, each once; {@code List.of()} when none
     */
    record NameOnlyProjection(Map<String, String> values, List<String> namedColumns)
    {
    }

    /**
     * The <b>record-level</b> projection: every raw column of {@code outputVars} the dataset
     * carries reports its cell at {@code row} — the finding is about that row (V1). Callers are the
     * record-level producing sites only: the row path ({@link Violation.Unit.Row}), the
     * per-(variable, row) path ({@link #addVariableRowViolations}) and the Group anchor read
     * {@link #extractGroupOutputValues} replaces by D94c's distinct sets. A dataset verdict, a
     * Dataset {@code {ROW}} rule's first firing row and a Study rule use
     * {@link #extractNameOnlyOutputValues} instead — the producing site passes the kind, never the
     * rule's Sensitivity (§7 M1).
     */
    static Map<String, String> extractOutputValues(IDataTable table, EvaluationContext ctx,
            List<String> outputVars, long row)
    {
        return projectOutputValues(table, ctx, outputVars, row, null);
    }


    /**
     * The <b>non-record</b> projection (V1, V5): the same resolution as
     * {@link #extractOutputValues} — the same wildcard / pattern expansion, the same omission of an
     * absent column, the same values for dataset-scope bindings and dataset facts — except that a
     * raw column the dataset carries (bare, {@code --}-resolved, SUPP-delivered, dotted joined) is
     * <em>listed by name</em> instead of reporting the cell at {@code row}, which belongs to an
     * arbitrary record of a finding that is about the dataset; a <b>per-row binding</b> (a
     * {@code Vector}, e.g. {@code $end: AEENDTC}) is listed by name for the same reason (owner Q-C,
     * 2026-10-05: <i>"agree, name only"</i>), while a dataset-scope binding keeps its value (V2).
     * On an empty primary both are listed the same way (QNU N20's {@code ""} is gone — V6: "no
     * value" is a state, not a value). A Fix #18 dotted identifier no join serves names no column
     * the finding can see, so it is omitted as absent (P1 review L-4). Each name is listed once
     * (L-1).
     */
    static NameOnlyProjection extractNameOnlyOutputValues(IDataTable table, EvaluationContext ctx,
            List<String> outputVars, long row)
    {
        List<String> named = new ArrayList<>();
        Map<String, String> values = projectOutputValues(table, ctx, outputVars, row, named);
        return new NameOnlyProjection(values, namedColumns(named));
    }


    /**
     * The one projection body behind {@link #extractOutputValues} ({@code named == null}: a raw
     * column reports its cell at {@code row}) and {@link #extractNameOnlyOutputValues}
     * ({@code named != null}: a raw column the dataset carries is appended to {@code named}).
     */
    private static Map<String, String> projectOutputValues(IDataTable table, EvaluationContext ctx,
            List<String> outputVars, long row, @Nullable List<String> named)
    {
        if (outputVars == null || outputVars.isEmpty())
        {
            return new LinkedHashMap<>();
        }
        outputVars = resolveOutputEntries(outputVars, ctx);
        DataTableMeta meta = table.getMetaData();
        Map<String, String> values = new LinkedHashMap<>();
        for (String varName : outputVars)
        {
            // A $-binding's reported value
            if (varName.startsWith("$"))
            {
                if (!ctx.getVariables().containsKey(varName))
                {
                    // Names no binding of the rule: unresolvable, omitted like an unknown column
                    // (PLAN-output-variable-null-key-provenance §2.1 — it printed an untyped "").
                    continue;
                }
                Object raw = ctx.getVariables().get(varName);
                // §2.1: the REPORT form of a binding — handOver, with a missing spelled by the
                // binding's own type ("" / MIS) instead of null (BindingValue.reportedHandOver).
                Object val = raw instanceof BindingValue compiled ? compiled.reportedHandOver(ctx)
                        : raw;
                if (val == null)
                {
                    throw new IllegalStateException(varName + " is bound to a null value — the"
                            + " finding has no type source for its default"
                            + " (PLAN-output-variable-null-key-provenance §2.1)");
                }
                if (val instanceof net.cumba.corej.core.expr.eval.Vector && named != null)
                {
                    // Owner Q-C (2026-10-05, "agree, name only"): a PER-ROW binding on a
                    // non-record finding is a raw record value through the binding channel — its
                    // value at `row` (row 0 of a dataset verdict, a {ROW} dataset rule's first
                    // firing row) belongs to an arbitrary record, exactly like a raw column's
                    // cell (V1). So it is listed by name, never valued; on an empty primary too.
                    // A dataset-scope binding is not a Vector here (reportedHandOver hands over
                    // its raw value) and keeps printing below — the finding's own value (V2).
                    named.add(varName);
                    continue;
                }
                if (val instanceof net.cumba.corej.core.expr.eval.Vector perRow)
                {
                    // Wave 0 (PLAN-binding-expressions §5.2): a per-row COMPILED binding reports
                    // its value AT THE FINDING'S ROW. A collection renders like an operation's
                    // list; a scalar cell renders like any other cell (reportedValue: a missing
                    // prints its marker, never ""). A dataset-level compiled binding is not a
                    // Vector here — reportedHandOver hands over its raw value, which takes the
                    // arm below and renders exactly as the operation it replaces.
                    // Only a record-level projection reaches here (the name-only one listed the
                    // binding above, Q-C), and every record-level site reads a real row — so the
                    // empty-table typed default this arm carried (5b §6.2 M4) has no caller left;
                    // a row beyond the table is a programming error, as for a raw column.
                    requireRow(table, row, varName);
                    net.cumba.corej.core.expr.eval.TypedValue cell = perRow.value((int) row);
                    values.put(varName,
                            cell.missing() == null
                                    && cell.present() instanceof java.util.Collection<?> c
                                            ? renderCollection(c)
                                            : reportedValue(cell.cell()));
                }
                else
                {
                    // PLAN-corej-memory-footprint §2.1 (sink A): a dataset-level collection binding
                    // is rendered once per execution and every finding shares the String.
                    values.put(varName,
                            raw instanceof BindingValue compiled
                                    ? compiled.reportedText(ctx, RuleRunner::scalarToString)
                                    : scalarToString(val));
                }
                continue;
            }
            // EC-37 Phase 3 — dataset-scope virtual variables resolve from the evaluation
            // context, mirroring the ds_* accessor sources exactly (same readMetadata path), so
            // the reported value equals the evaluated one. record_count is the builtin row
            // count. Resolved BEFORE the column lookup because the compiled Check reads the
            // builtin regardless of a like-named column.
            if ("record_count".equals(varName))
            {
                // OD-6 (PLAN-merged-evaluation-table W3e): the primary records evaluated, each
                // once — an expanded row is not a record of its own (RealRows).
                values.put(varName, Long.toString(RealRows.count(table)));
                continue;
            }
            String datasetFact = ExprCompiler.datasetScopeOperandValue(ctx, varName);
            if (datasetFact != null)
            {
                values.put(varName, datasetFact);
                continue;
            }
            if (ExprCompiler.isDatasetScopeOperand(varName))
            {
                // A dataset-scope virtual that resolves to nothing carries its typed default
                // (§2.1 case 3) — it was omitted before PLAN-output-variable-null-key-provenance.
                values.put(varName, OutputEntryKind.of(varName).defaultValue());
                continue;
            }
            // Handle dot-qualified references (e.g., DM.DTHDTC)
            int dotIdx = varName.indexOf('.');
            if (dotIdx > 0)
            {
                String dsName = varName.substring(0, dotIdx);
                String colName = varName.substring(dotIdx + 1);
                JoinLookup lookup = ctx.joins().get(dsName);
                if (lookup != null)
                {
                    // ⭐⭐ §2c (PLAN-joined-value-accessor; owner 2026-09-21): "if the variable is
                    // available it might be empty or might not be empty, that's why empty is a
                    // valuable information. if it's not present, there is no need to mention the
                    // default value."
                    //
                    // ⇒ ask the two questions SEPARATELY, in that order: does the column EXIST, and
                    // then what is its value. The behaviour is unchanged; what changes is that it
                    // no
                    // longer rides on a raw `null` doing double duty as "absent column" and "no
                    // value".
                    //
                    // ⛔ The justification is replaced, not just reworded. This read "Python omits a
                    // dot-qualified joined output variable whose target column does not exist in
                    // the
                    // merged frame" — and Python parity is RETIRED: it is provenance, never
                    // authority. The reason now is the owner's: an empty value is INFORMATION about
                    // a
                    // variable that is there, while a manufactured default for an absent column is
                    // noise.
                    if (!lookup.hasColumn(table, row, colName))
                    {
                        continue;
                    }
                    if (named != null)
                    {
                        // A non-record finding: the joined column is there, so it is listed by
                        // name (V1 / V8 (b)); its cell at `row` is no fact about the finding.
                        named.add(varName);
                        continue;
                    }
                    requireRow(table, row, varName);
                    // The column exists, so it HAS a value to report — and the typed channel always
                    // gives one (D72: "" for character, a MissingValue for numeric), so no null can
                    // reach this line any more.
                    IDataValue dv = lookup.lookupValue(table, row, colName, false);
                    // ⭐⭐ A MISSING value prints its MARKER — owner, 2026-09-25
                    // (PLAN-member-set-identity-hardening §7 Q1): "print the marker. Accepted that
                    // this might look like a literal." Until then every release printed "" here, a
                    // preservation rather than a decision (PLAN-joined-value-accessor §7 Q5). The
                    // rendering is reportedValue's, shared with the primary column (D72).
                    values.put(varName, reportedValue(dv));
                    continue;
                }
                // Fix #18 — a rule evaluated per variable with no row cursor (the {VAR}
                // domain, the former Variable Metadata Check) has no per-row context; the
                // violation reports on the variable identifier itself. Same handling for the
                // filter form <DOMAIN>.<KEY>=<VALUE> (e.g., SUPPAE.QNAM=AETRTEM in
                // CDISC-AD0640): the leaf identifier is its own "value". A {} rule keeps the
                // pre-leaf-scope behaviour (no such output) — CDISC-CG0107's rulespec pins it.
                // The running level's domain when a level plan is present (each rung's plan
                // carries the levels' join), else the rule-level context domain — reading the
                // context alone on a per-level execution would consult the rule's own cached
                // domain instead of the plan the rung actually evaluated under.
                Domain evalDomain = ctx.getLevelPlan() != null ? ctx.getLevelPlan().domain()
                        : ctx.getEvaluationDomain();
                // §7 M7 + P1 review L-4: on a non-record finding the name-only list holds only
                // columns the dataset CARRIES (NK §1 case 1: an absent one is in neither
                // channel). A dotted identifier reaching this arm has no join lookup — the arm
                // above took every joined one — so no column of that name is visible to the
                // finding (columnPresent's own definition for a dotted name): it is absent, and
                // omitted. The record-level arm keeps the name-as-value spelling (unreachable in
                // practice: a {VAR} rule has no row cursor).
                if (Domain.VARIABLE.equals(evalDomain) && named == null)
                {
                    values.put(varName, varName);
                }
                continue;
            }
            // Standard column lookup
            int colIdx = meta.getColumnIndex(varName);
            if (colIdx >= 0)
            {
                if (named != null)
                {
                    // A non-record finding lists the column by name (V1 / V8 (b)); on an empty
                    // primary too — QNU N20 printed "" here, and "no value" is a state, not a
                    // value (V6).
                    named.add(varName);
                    continue;
                }
                requireRow(table, row, varName);
                IDataValue dv = table.getColumn(colIdx).getDataValue(row);
                values.put(varName, reportedValue(dv));
                // ⚠ No `continue` here any more, and Error Prone is what noticed: with the join
                // fallback below removed there is nothing left to skip, so the statement became
                // [RedundantControlFlow]. Left as a note because the removal is what made it so.
            }
            else
            {
                // W2a (C1 ruled (a)): a SUPP-delivered qualifier reports the record's value —
                // the same pivot the Check read it through; on a non-record finding it is a raw
                // column like any other and is listed by name.
                IDataTableColumn qualifier = ctx.suppQualifier(varName);
                if (qualifier != null)
                {
                    if (named != null)
                    {
                        named.add(varName);
                    }
                    else
                    {
                        requireRow(table, row, varName);
                        values.put(varName, reportedValue(qualifier.getDataValue(row)));
                    }
                }
            }
            // ⭐⭐ UVC unqualified + the UNIFORMITY ruling (owner, 2026-09-21). A join fallback for
            // an unqualified Output_Variables entry stood here -- "try joined datasets for
            // unqualified names (e.g. RFSTDTC which lives in DM but is referenced without the DM.
            // prefix)". ⛔ It is the SAME defect as the evaluator's, in the one place a user SEES:
            // the evaluator resolved the bare name as a primary-absent column and the violation row
            // then printed the JOINED dataset's value for it. Found by the plan's own review; the
            // ruling's site list and the plan's first draft both missed it.
            // ⇒ An unqualified Output_Variables entry the primary lacks is simply unresolved, and
            // falls through to the omission the paragraph below describes.
            // Unresolved Output_Variables are intentionally omitted from the values map.
            // Historical rationale (the Python lane and its parity adapter were removed in
            // wave 33): Python's actions.py:272 emitted "Not in dataset" into
            // ValidationErrorEntity.value; the adapter (engine_adapter.py:639) stripped it, so
            // the canonical contract was fixed as "post-strip Python" output and is kept.
            // Sentinel emission, when the report needs it, is the JsonReportWriter's concern,
            // not the engine's.
        }
        return values;
    }


    /**
     * The entry resolution every projection shares — the row and dataset projections
     * ({@link #projectOutputValues}) and, since P1 review L-2, the column-level per-variable paths
     * ({@link #buildVariableViolation}, {@link #buildDefineVariableViolation}): {@code --} resolved
     * against the variable prefix (EC-36: the AP suffix, {@code ""} for SUPP), driver-free
     * {@code ${*}} wildcards expanded (EC-12), then the pattern entries (template, glob,
     * {@code DS./regex/}) expanded to the existing matching columns through {@code find_vars}'
     * matcher ({@code PLAN-dynamic-column-functions} §2.6, owner Q6 (a); the {@code ${*}} step is
     * unchanged, Q8). Each step returns its input list when it has nothing to do.
     */
    static List<String> resolveOutputEntries(List<String> outputVars, EvaluationContext ctx)
    {
        // EC-36: Output_Variables are variable names -> variable prefix (AP suffix / "" for SUPP),
        // so the reported column matches the one the Check actually read.
        List<String> resolved = resolveOutputVarWildcards(outputVars,
                ctx.getVariableWildcardPrefix() != null ? ctx.getVariableWildcardPrefix()
                        : ctx.getDomainPrefix(),
                ctx.getDomainPrefix());
        resolved = expandOutputVarWildcards(resolved, ctx);
        return FindVars.expandOutputVariables(resolved, ctx);
    }


    /**
     * The record-level projection reads a cell, so it must have a row: every record-level site
     * iterates real rows of the table (the row path's bits, the per-(variable, row) bits, a group's
     * flagged rows), so a row beyond the table is a programming error, never a data state — a
     * dataset-level finding on an empty primary takes the name-only projection.
     */
    private static void requireRow(IDataTable table, long row, String varName)
    {
        if (row < 0 || row >= table.getRowCount())
        {
            throw new IllegalStateException("record-level projection of " + varName + " at row "
                    + row + " of a " + table.getRowCount() + "-row table — a finding with no row"
                    + " takes the name-only projection (PLAN-finding-values-record-level-only V1)");
        }
    }


    /**
     * Whether the dataset carries raw column {@code name} as the projection resolves it: a bare
     * name as a primary column or a SUPP-delivered qualifier
     * ({@link EvaluationContext#suppQualifier}), a dotted name as a column of its joined part — the
     * part knows its column set, whatever the row count ({@code PLAN-merged-evaluation-table} W3b;
     * W6 retired the row-0 probe the row-dependent lookups needed). Used by the column-level
     * per-variable paths, which have no row to read.
     */
    private static boolean columnPresent(EvaluationContext ctx, String name)
    {
        IDataTable table = ctx.getTable();
        int dot = name.indexOf('.');
        if (dot > 0)
        {
            JoinLookup lookup = ctx.joins().get(name.substring(0, dot));
            return lookup != null && !lookup.lacksColumnOnEveryRow(name.substring(dot + 1));
        }
        return table.getMetaData().getColumnIndex(name) >= 0 || ctx.suppQualifier(name) != null;
    }


    /**
     * Reads the row's {@code USUBJID} and sequence so callers can attach them as the
     * {@link Violation#getUsubjid()} / {@link Violation#getSeq()} identity fields, mirroring
     * Python's {@code ValidationErrorEntity.USUBJID}/{@code SEQ} top-level fields (Python
     * {@code actions.py:283-302}).
     *
     * <p>
     * Callers restrict invocation to row-iterating paths (record-level / grouped) — dataset- and
     * variable-metadata-level violations have no per-row identity and pass
     * {@link RowIdentity#NONE}. The two fields are gated independently (mirroring Python's separate
     * {@code USUBJID} / {@code _sequence_exists} checks): each is populated when its column is
     * present and left {@code null} otherwise. Returns {@link RowIdentity#NONE} only when neither
     * column is present on the dataset. A present column's value is rendered through
     * {@link #reportedValue}, so a missing identity cell prints its marker.
     * </p>
     *
     * <p>
     * The sequence column is {@link RecordKeyResolver#sequenceColumn}'s, the one definition the
     * EC-40 key's subtract reads too: the run's {@code --SEQ} first ({@code QSSEQ} on a split
     * {@code QSCG}, {@code MHSEQ} on {@code APMH} — never {@code <table name>SEQ}, which those data
     * sets do not carry; {@code PLAN-bugfix-split-member-row-identity} SRI-D1), then
     * {@code <table name>SEQ}, then the EC-37 D5b ADaM {@code ASEQ} (a Java-only divergence from
     * Python, whose {@code _sequence_exists} only knows {@code <domain>SEQ}).
     * </p>
     *
     * @param table
     *            the evaluated table
     * @param aVariablePrefix
     *            the run's variable prefix ({@code EvaluationContext.getVariableWildcardPrefix()}),
     *            or {@code null}
     * @param aDatasetName
     *            the table's name ({@code EvaluationContext.getDomainName()}), or {@code null}
     * @param row
     *            the row
     * @return the row's identity
     */
    static RowIdentity readRowIdentity(IDataTable table, @Nullable String aVariablePrefix,
            @Nullable String aDatasetName, long row)
    {
        if (table == null || row < 0)
        {
            return RowIdentity.NONE;
        }
        DataTableMeta meta = table.getMetaData();
        int usubjidCol = meta.getColumnIndex("USUBJID");
        String seqName = RecordKeyResolver.sequenceColumn(meta, aVariablePrefix, aDatasetName);
        int seqCol = seqName != null ? meta.getColumnIndex(seqName) : -1;
        if (usubjidCol < 0 && seqCol < 0)
        {
            return RowIdentity.NONE; // neither identity column present
        }
        String usubjid = null;
        if (usubjidCol >= 0)
        {
            IDataValue uVal = table.getColumn(usubjidCol).getDataValue(row);
            usubjid = reportedValue(uVal);
        }
        String seq = null;
        if (seqCol >= 0)
        {
            IDataValue sVal = table.getColumn(seqCol).getDataValue(row);
            seq = reportedValue(sVal);
        }
        return new RowIdentity(usubjid, seq);
    }

    /** Identity pair for a violating row. {@link #NONE} represents "neither field applicable". */
    record RowIdentity(@Nullable String usubjid, @Nullable String seq)
    {

        static final RowIdentity NONE = new RowIdentity(null, null);
    }

    /**
     * Resolves the dataset's EC-40 record key <b>once per rule × dataset</b>.
     *
     * <p>
     * Hoisting matters: {@link RecordKeyResolver.RowKeySpec} carries pre-resolved column indices,
     * so calling this per violating row would repeat both the provider lookups and a
     * {@code getColumnIndex} scan per key column on every row. Callers must invoke it outside their
     * violation loop and pass the spec in.
     * </p>
     *
     * @param aCtx
     *            the evaluation context, supplying the table, the run's variable prefix, the
     *            table's name and the providers.
     * @return the resolved spec; {@link RecordKeyResolver.RowKeySpec#NONE} under the default
     *         {@code corej.findingKeys=off} or when nothing resolves.
     */
    static RecordKeyResolver.RowKeySpec keySpecFor(EvaluationContext aCtx)
    {
        return RecordKeyResolver.resolve(aCtx.getTable(), aCtx.getVariableWildcardPrefix(),
                aCtx.getDomainName(), aCtx.effectiveFindingKeyMode(), aCtx.getDefineProvider(),
                aCtx.getLibraryProvider(), aCtx.getDatasetResolver(), aCtx.getRuleId());
    }


    /**
     * Safely render a binding's handed-over $-variable value as a short String suitable for a
     * finding's output column.
     *
     * <p>
     * Guards against catastrophic memory usage for values that are {@link java.util.Collection}s or
     * {@link java.util.Map}s. Rendering a multi-million-element collection via
     * {@link Object#toString()} would eagerly concatenate every element — easily exceeding the
     * heap. We cap the rendered size and append an ellipsis plus the element count instead.
     * </p>
     *
     * <p>
     * {@code null} → empty string (matches the prior call sites).
     * </p>
     *
     * <p>
     * ⚑ No array arm (removed by {@code PLAN-no-null-list-elements} review round 1, LOW-2): no
     * operation result or variable value is an array, so the arm was dead; it assumed its elements
     * non-null although the {@code ListValueGuard} scans only a {@code Collection}, and it cast any
     * array to {@code Object[]}, which throws {@code ClassCastException} on a primitive one. ⚠ An
     * array is not a list value, and since review round 2 (LOW) it fails loud with an
     * {@link IllegalStateException} instead of rendering through the {@code toString} fallback as
     * the opaque {@code "[Ljava.lang.Object;@…"} — an array reaching a finding is a producer
     * defect, never a value to report.
     * </p>
     */
    private static String scalarToString(@Nullable Object aValue)
    {
        if (aValue == null)
        {
            return "";
        }
        if (aValue.getClass().isArray())
        {
            throw new IllegalStateException("an array is not a list value (NNL §1)");
        }
        if (aValue instanceof Number n)
        {
            // EC-39 (Fix #129): render a numeric operation result the way coreJ renders a numeric
            // CELL. `DataValueDouble.getValueAsString()` trims a whole double to "3", and
            // `extractOutputValues` reports plain columns through exactly that path — so without
            // this, the same column reported "10" as a cell but "10.0" as a `max`, which is
            // incoherent inside one finding.
            //
            // Deliberately NOT keyed on the source column's declared type. coreJ stores numerics
            // as DOUBLE by design — `XptTableProvider` because SAS has a single 8-byte float type,
            // `DsjTableProvider` (J2) because an integer-DECLARED Dataset-JSON column may hold a
            // decimal in non-conformant data and must not be truncated — so a type-keyed rule
            // would leave both of those rendering "10.0" while every cell around them renders
            // "10", and would additionally diverge whenever pandas upcasts int64 to float64 on a
            // single missing value.
            return ExprCompiler.canonicalNumberText(n);
        }
        if (aValue instanceof CharSequence || aValue instanceof Boolean)
        {
            return aValue.toString();
        }
        if (aValue instanceof java.util.Collection<?> c)
        {
            return renderCollection(c);
        }
        if (aValue instanceof Map<?, ?> m)
        {
            return renderCollection(m.entrySet());
        }
        // Fallback for opaque types — bound the length defensively.
        String s = aValue.toString();
        return s.length() > 1024 ? s.substring(0, 1024) + "…" : s;
    }

    // Every collection rendered into a finding VALUE (a list Output_Variables entry such as
    // $allowed_variables or a subject list, the D58 distinct set of a group finding, a per-row
    // collection binding) prints at most this many elements, then ", … (n more)" — owner ruling
    // MO3 (b), 2026-10-21 (PLAN-corej-memory-footprint §1.2: "I would even cap at 20 elements
    // max."). A finding is read by a person: a whole CT package's codes (CDISC-CG0288) or a whole
    // study's subject list in every finding is noise in the report, and on a big study it was the
    // largest single heap sink (sink A). Only the rendered TEXT is cut: verdicts and the
    // de-duplication identity never read it (FindingIdentity keys the collection itself).
    private static final int MAX_COLLECTION_RENDER_ELEMENTS = 20;

    private static String renderCollection(java.util.Collection<?> aCollection)
    {
        int size = aCollection.size();
        if (size == 0)
        {
            return "[]";
        }
        StringBuilder sb = new StringBuilder();
        sb.append('[');
        int i = 0;
        for (Object element : ListValueGuard.elements(aCollection))
        {
            if (i == MAX_COLLECTION_RENDER_ELEMENTS)
            {
                sb.append(", … (").append(size - i).append(" more)");
                break;
            }
            if (i > 0)
            {
                sb.append(", ");
            }
            // An element is never null (register NNL §1): the list passed the ListValueGuard at
            // its birth site. A blank member is a member (VS2: distinct keeps it) and is shown
            // as one — "" — never as nothing, so [""] does not print as the empty list []
            // (review RB4 M1; the MissingMember marker's doctrine, memory string-identity-tokens).
            String rendered = element.toString();
            if (rendered.isEmpty())
            {
                rendered = "\"\"";
            }
            else if (rendered.length() > 64)
            {
                rendered = rendered.substring(0, 64) + "…";
            }
            sb.append(rendered);
            i++;
        }
        sb.append(']');
        return sb.toString();
    }

}
