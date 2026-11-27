package net.cumba.corej.core.exec;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.Builder;
import lombok.Value;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider;
import net.cumba.datatable.report.Severity;
import org.jspecify.annotations.Nullable;

// @Builder.Default's generated all-args constructor trips NullAway's init check (NullAway#917);
// Lombok's @Value still enforces the field set at build() time.
/**
 * The immutable state one rule execution against one table reads: the table itself, the rule's
 * identity and findings cap, the dataset naming used by {@code --} and wildcard names, the library
 * / define / dictionary providers, the caches shared across the execution and the merged evaluation
 * view. Built with {@code builder()}; a derived context (a filtered sub-table, another dataset) is
 * made with {@code toBuilder()}, which carries every other field over. A <b>fresh</b> context — one
 * that leaves the execution's own state behind (a {@code filter=}, a grouped aggregate, a
 * {@code Match_Datasets} Filter) — starts from {@link RunFacts}, never from a bare
 * {@code builder()}, so it carries every provider the run holds ({@code RunFactsRosterTest}
 * classifies each field).
 * <p>
 * Two members are deliberately mutable, concurrent sets that collect what the evaluation observed
 * ({@link #absentColumnFolds}, {@link #emptyColumnCollapses}); everything else is fixed at build
 * time.
 * </p>
 */
@SuppressWarnings("NullAway.Init")
@Value
@Builder(toBuilder = true)
public class EvaluationContext
{

    IDataTable table;

    /**
     * Per-rule findings cap for this execution: the maximum number of {@link Violation}s the rule
     * materialises before truncating (the true count is still tracked — see {@link ViolationSink}).
     * Defaults to {@link Integer#MAX_VALUE} (unlimited) so contexts built outside the
     * rule-execution path — partial-evaluation probes, tests — are never bounded.
     */
    @Builder.Default
    int maxErrorsPerRule = Integer.MAX_VALUE;

    /**
     * The run's record-key enrichment mode ({@code PLAN-feature-finding-review-status} RD-27): set
     * from the per-run {@code StudyValidationParams.findingKeyMode} by {@code RuleRunner}, so a
     * review run keys its findings without the JVM-global {@code corej.findingKeys} property.
     * {@code null} — every context built outside a run that names a mode — follows
     * {@link FindingKeyMode#configured()}, read per rule execution as before. Use
     * {@link #effectiveFindingKeyMode()}, never this field, to decide the mode.
     */
    @Nullable
    FindingKeyMode findingKeyMode;

    @Builder.Default
    Map<String, Object> variables = Map.of();

    @Builder.Default
    DatasetResolver datasetResolver = name -> null;

    /**
     * The CORE id (or fallback rule id) of the rule currently being evaluated. Used purely for
     * diagnostic logging — every WARN / INFO emitted from the evaluation pipeline should prefix
     * with {@code [<ruleId>]} so the user can trace the offending rule. May be {@code null} for
     * synthetic / probe contexts (e.g. partial-evaluation contexts built outside rule execution).
     */
    @Nullable
    String ruleId;

    /**
     * The rule's declared SUPP merge ({@code Rule#isSuppMergeEnabled()}, default {@code true}):
     * read by the dotted existence pivot ({@code OperatorRegistry.existsAsDottedDatasetColumn}, Fix
     * #39) so that {@code Supp_Merge: false} turns the merge off on the existence path as well as
     * on the value path (the merged view builds no SUPP part). {@code PLAN-operation-replacements}
     * §2.3.
     */
    @Builder.Default
    boolean suppMerge = true;

    /**
     * The run's shared index cache, when the caller has one ({@code RuleRunner} passes it from
     * {@code JoinCache}); the existence surfaces read each {@code SUPP<domain>}'s QNAM set once per
     * run through it ({@link SuppQualifiers}). {@code null} outside a study run: the set is then
     * derived per call.
     */
    JoinCache.@Nullable SharedIndexCache sharedIndexCache;

    /**
     * The dataset's CDISC domain code (e.g. {@code "AE"}, {@code "SUPPDM"}, {@code "APMH"}), used
     * to substitute {@code --} in an Operation's {@code domain:} — a <em>dataset-name</em> wildcard
     * (Fix #59, Fix #33). <b>Not</b> the variable-name replacement: see
     * {@link #variableWildcardPrefix} and EC-36.
     */
    @Nullable
    String domainPrefix;

    /**
     * The prefix that substitutes {@code --} in a <em>variable name</em>, from
     * {@code DatasetIdentity.variableWildcardPrefix} — Python's {@code wildcard_replacement}.
     * Differs from {@link #domainPrefix} only for AP datasets (the 2-character parent suffix,
     * because {@code APMH} holds {@code MHTERM}) and SUPP/SQ datasets ({@code ""}, because
     * {@code --QNAM} is {@code QNAM}).
     * <p>
     * Derived from the caller-supplied domain code, so for every dataset outside those two families
     * it simply equals {@link #domainPrefix}. {@code null} only when there is no domain code at all
     * (a degraded or synthetic context); callers then substitute nothing.
     * </p>
     */
    @Nullable
    String variableWildcardPrefix;

    /** The domain name (e.g., "AE", "SUPPDM") of the table being evaluated. */
    @Nullable
    String domainName;

    /**
     * The evaluated dataset's observation class (e.g., "EVENTS", "SPECIAL PURPOSE"), upper-cased —
     * the class its {@code Scope.Classes} was matched against, handed to {@code RuleRunner.execute}
     * by the caller that matched the scope ({@code LibraryValidator}, the {@code .cdt} harness) and
     * read by {@code ds_class("DATA")}. {@code null} when no tier placed the dataset, and on a
     * fresh context over another table (a {@code domain=} filter, a {@code Match_Datasets} Filter,
     * the group-key prepass): that table's class is not computed here, so the read is missing
     * there. A {@code filter=} over the evaluated dataset itself keeps it
     * ({@code GroupedAggregate.targetContext}).
     */
    @Nullable
    String className;

    /**
     * Optional CDISC Library metadata provider for Library-dependent Operations. May be
     * {@code null} if Library access is not available.
     */
    @Nullable
    MetadataProvider libraryProvider;

    /**
     * Optional per-dataset cross-rule expression-result cache
     * ({@code plans/done/PLAN-dataset-expression-cache.md}). Created once per dataset and shared
     * (thread-safe) across the dataset's rule executions; {@code null} disables caching (tests /
     * embedding / partial-evaluation probes). Mirrors {@link #libraryProvider}: a plain
     * {@code @Nullable} field, no {@code @Builder.Default}.
     */
    @Nullable
    ExpressionResultCache exprCache;

    /**
     * The rule's own keyword-bearing form of each operand-backed accessor call, by operand name
     * ({@code Rule#operandForms}, {@code PLAN-stopped-rule-engine-fixes} SR6 (a)): the finding
     * projection ({@code RuleRunner#operandVector}) evaluates
     * {@code max_value_length(variable_name,
     * unit="bytes")} for {@code variable_max_size} where the Check wrote it, so the reported length
     * is in the Check's unit; an operand absent here keeps its plain form. Installed once where the
     * rule's context is built and copied by {@code toBuilder} into every derived context; empty for
     * contexts built outside rule execution.
     */
    @Builder.Default
    Map<String, net.cumba.corej.core.expr.ast.Expr> operandForms = Map.of();

    /**
     * Column sets of {@code ${*}} wildcards per (table instance, regex) — see
     * {@link WildcardForeignColumnCache} ({@code PLAN-identity-safe-join-caches} D4). ⭐ Never
     * {@code null}, deliberately unlike {@link #exprCache}: a context built without one gets its
     * own, so a construction site that does not pass the run's instance still caches (over its own
     * lifetime) instead of silently regex-matching every column on every row. {@link RuleRunner}
     * passes the run's instance from {@link JoinCache.SharedIndexCache}; {@code toBuilder} copies
     * it into every derived context.
     */
    @Builder.Default
    WildcardForeignColumnCache wildcardColumns = new WildcardForeignColumnCache();

    /**
     * {@code PLAN-binding-expressions} review round 2 (LOW-1): the results of <b>aggregate</b>
     * registry calls ({@code FunctionDescriptor.aggregate()}, e.g. {@code get_codelist_attributes})
     * for ONE (rule × dataset) execution, keyed by (table identity, canonical call). An aggregate
     * folds the whole table (see {@link EvalRun#wholeTable()}), so the injected availability gate,
     * the Check and every per-variable context read one value instead of re-running the provider. ⭐
     * Never {@code null} and never shared across executions: a context built with {@code builder()}
     * gets its own, {@code toBuilder} carries it into every derived context.
     */
    @Builder.Default
    ExpressionResultCache aggregateMemo = new ExpressionResultCache();

    /**
     * Phase 6 of {@code PLAN-typed-expression-engine.md} — the <b>binding-hoist memo</b>: a
     * per-execution store for the results of binding-invariant pure subtrees, armed by
     * {@code RuleRunner} around a variable-cursor binding loop (D8/D92e) and shared by every
     * per-binding context the loop builds ({@code toBuilder} carries the reference). Where the
     * cross-rule {@link #exprCache} must decline a VAR-cursor domain — its key has no notion of the
     * loop, and its lifetime spans rules with different join states — this memo's lifetime is
     * exactly one (rule × dataset) execution, so a statically pure subtree (which by construction
     * reads no cursor) evaluates once for the first binding and is reused by the rest. {@code null}
     * everywhere else — every non-loop evaluation is byte-identical to phase 5b.
     */
    @Nullable
    ExpressionResultCache bindingHoist;

    /**
     * Optional sponsor Define-XML metadata provider — the "define" level of the three-level
     * metadata model (data / define / library). May be {@code null} when no Define-XML is present.
     * Carried here for the {@code define_*} operand family; consumed by the metadata-check
     * evaluation path.
     */
    @Nullable
    MetadataProvider defineProvider;

    /**
     * Optional per-record Define-XML value-level metadata resolver — the "VLM" surface consumed by
     * the {@code vlm_*(varname())} accessors ({@code Value Check against Define XML VLM} rule
     * type). For a given (domain, variable, record) it selects the applicable value-level
     * {@code ItemDef} by evaluating the linked {@code WhereClauseDef} predicate against the row.
     * Built alongside {@link #defineProvider} from the same parsed Define-XML; {@code null} when no
     * Define-XML is present (VLM rules then SKIP via the
     * {@link net.cumba.corej.core.expr.eval.MetadataLevel#DEFINE} provider gate, exactly like
     * {@code defineProvider == null}).
     */
    @Nullable
    VlmResolver vlmResolver;

    /**
     * Whether the run was given a Define-XML, and what became of it ({@link DefinePresence}) — the
     * fact {@code define_available()} answers ({@code PLAN-engine-gap-define-presence} §4, runbook
     * W1b DP1a). Set by {@code StudyValidationService} through the validator and the runner; a
     * context built without it reads {@link DefinePresence#ABSENT}. Deliberately a separate fact
     * from {@link #defineProvider}: a supplied define that failed to parse leaves the provider on
     * the datatable fallback or {@code null}, yet it was supplied (owner Q2).
     */
    @Builder.Default
    DefinePresence definePresence = DefinePresence.ABSENT;

    /**
     * T1 — the runtime external-dictionary provider (MedDRA / WHODrug / LOINC / UNII / SNOMED /
     * NEOPLASM value-maps), consulted by the {@code valid_external_dictionary_*} operations and the
     * {@code dictionary_available} skip-gate. {@code null} when no dictionaries are supplied —
     * every dictionary-dependent rule then SKIPs, never false-passing: a declared ({@code $}-ref)
     * operation through {@link RuleRunner}'s eager dictionary arm ({@code Fix #268}), an inlined
     * one through the {@code dictionary_available(<type>)} precondition the loader's
     * {@code RulePackageLoader.injectInlineOperationGates} injects for it. The same holds for a
     * provider that is present but does not hold the rule's own {@code external_dictionary_type}.
     */
    @Nullable
    RuntimeDictionaryProvider dictionaryProvider;

    /**
     * The evaluation domain of the rule being evaluated ({@code Rule.evaluationDomain}) — what the
     * Check varies over. Read by the output-value projection: a domain with no row cursor has no
     * per-row context, so a dotted output variable reports its own identifier.
     */
    net.cumba.corej.core.expr.eval.@Nullable Domain evaluationDomain;

    /**
     * The rule's {@code Scope.Domains.Include}, upper-cased — read by
     * {@code codetable_terms(codetable=ds_domain())} ({@link CodetableTerms#ownDomainId}, review
     * RV-OD1 L1): the scope admits a dataset by its member name or a split's base, while the id is
     * the dataset's declared domain, so the id is read only when the Include names it. Set by the
     * runner for the rule's own context and kept by every derived one; copied per site into the
     * grouped readers' fresh contexts ({@code GroupedAggregate.targetContext} /
     * {@code tableContext}: {@code filter=} and computed targets of {@code record_count},
     * {@code distinct}, {@code sequence}, {@code read_value}, review CL-OD L1). {@code null} on the
     * other fresh contexts — a {@code Match_Datasets} Filter refuses the spelling at load, and the
     * group-key prepass reads keys, not codetables — and for an embedder that builds a context
     * without a rule.
     */
    @Nullable
    Set<String> scopeDomainsInclude;

    /**
     * {@code Fix #222} (step 3 of {@code plans/done/PLAN-absent-required-dataset-skip.md}) — the
     * dependency-scoped rewrite of the rule's Check for <em>this</em> (rule, dataset) execution,
     * with every boolean leaf that reads an absent-and-already-reported foreign dataset folded to
     * {@code false}. Non-null only when {@link AbsentDatasetSkip#decide} actually suppressed
     * something and the rule did not collapse entirely (a collapse returns {@code SKIPPED} before a
     * context is ever built).
     *
     * <p>
     * It lives on the <em>context</em> rather than on the {@link net.cumba.corej.core.model.Rule}
     * because a Rule instance is shared across datasets and across the parallel dataset fan-out:
     * which datasets are absent is a property of the run's data, not of the rule, and mutating the
     * rule would race. Every {@code checkExpr} read in {@code RuleRunner} goes through
     * {@code RuleRunner.checkExprOf(rule, ctx)}, which prefers this override.
     * </p>
     */
    net.cumba.corej.core.expr.ast.@Nullable Expr checkExprOverride;

    /**
     * The run's <b>severity threshold</b> (Plan C &#167;3.4, ruling 4): the weakest rung this run
     * evaluates. A rule's declared levels below it are not evaluated at all, and a rule whose every
     * declared level is below it reports {@code SKIPPED} with that reason — never {@code EXECUTED}
     * with zero violations.
     *
     * <p>
     * <b>Default {@link Severity#WARNING}</b>, so a default run evaluates {@code REJECT},
     * {@code ERROR} and {@code WARNING} and excludes {@code INFO}. {@code INFO} is the "a reviewer
     * should look at this" rung; turning it on corpus-wide by default would be a finding-mover
     * disguised as a default.
     * </p>
     *
     * <p>
     * &#9873; It is a <b>run</b> option and nothing else — the CLI's {@code --severity-level}, the
     * REST {@code CheckRunRequest} field and the {@code .cdt} {@code #runLevel} directive all set
     * this one value. No rule package and no rule may carry one ({@code RulePackageLoader} rejects
     * both), because a rule declares which levels <em>exist</em>, never which levels <em>run</em>.
     * </p>
     */
    @Builder.Default
    Severity severityThreshold = EngineLimits.DEFAULT_SEVERITY_THRESHOLD;

    /**
     * The rung currently being evaluated, for a <b>multi-level</b> rule only — {@code null} for
     * every single-level rule, i.e. the entire shipped corpus, whose execution reads the rule's own
     * fields exactly as it did before per-level Checks existed.
     *
     * <p>
     * It lives on the context, not the rule, for the same reason {@link #checkExprOverride} does: a
     * {@link net.cumba.corej.core.model.Rule} instance is shared across datasets and across the
     * parallel dataset fan-out, so which rung is running is a property of <em>this</em> execution.
     * </p>
     */
    @Nullable
    CheckLevelPlan levelPlan;

    /**
     * The merged evaluation view of this execution ({@code PLAN-merged-evaluation-table},
     * {@link MergedEvaluation}), or {@code null} when nothing is merged. Its
     * {@link MergedEvaluation.Built#table()} is {@link #table}; it is the execution's one source of
     * joined parts ({@link #joins}) and supplemental qualifiers ({@link #suppQualifier}).
     * {@code toBuilder} carries it into every derived context; a derived context over another table
     * (a {@code Filter} sub-context) reads no qualifier from it, because its table is not the
     * view's.
     */
    MergedEvaluation.@Nullable Built mergedView;

    /**
     * The function partners of this execution ({@code PLAN-feature-finding-merge-function-partners}
     * FP-D6, FP-D7, {@link FunctionPartners}): the rule's keyed cross-dataset calls whose group key
     * is decided, and whose partner row is selected, on {@link #table} — or {@code null} for every
     * rule without such a call, which then records nothing new. {@code toBuilder} carries it into
     * every derived context; a derived context over another table (a nested call's, a filter's)
     * records nothing through it, because its table is not the execution's.
     */
    FunctionPartners.@Nullable Execution functionPartners;

    /**
     * The record-key mode of this execution: the run's own {@code findingKeyMode} when the run
     * named one, else {@link FindingKeyMode#configured()} (the property / environment chain), read
     * at this call as before (RD-27).
     *
     * @return the mode to resolve record keys with, never {@code null}
     */
    public FindingKeyMode effectiveFindingKeyMode()
    {
        FindingKeyMode mode = findingKeyMode;
        return mode != null ? mode : FindingKeyMode.configured();
    }


    /**
     * The number of rows of {@link #table}.
     *
     * @return the row count
     * @throws ArithmeticException
     *             when the table has more rows than an {@code int} holds
     */
    public int rowCount()
    {
        return Math.toIntExact(table.getRowCount());
    }


    /**
     * The joined parts of this execution — the merged view's keyed, {@code Child} and RELREC parts
     * by the entry's authored name ({@link MergedEvaluation.Built#lookups}), matched ignoring
     * letter case ({@code PLAN-merged-evaluation-table} W3d, P-19 / MET #6) — or an empty map when
     * nothing is merged. The one join map: every reader of a qualified name (the compiler's dotted
     * plans, the output projection, the group readers, the level calculus) asks it, and nothing
     * else holds a join ({@code PLAN-merged-evaluation-table} W6 retired the context's own map).
     *
     * @return the lookups by qualifier, never {@code null}
     */
    public Map<String, JoinLookup> joins()
    {
        MergedEvaluation.Built view = mergedView;
        return view == null ? Map.of() : view.lookups();
    }


    /**
     * The supplemental qualifier column of a bare name on this context's table — the merged view's
     * SUPP column ({@link MergedEvaluation.Built#suppColumn}: the type default where no row
     * qualifies the record) — or {@code null}: no view, the context's table is not the view's (a
     * sub-context over another table reads that table's own columns only), the primary carries the
     * name itself, or no SUPP part delivers it. The declared SUPP merge as a pivot by reference
     * ({@code Supp_Merge}, owner P-Q1 / C1 (a)): a qualifier is readable per record and visible to
     * existence, but never a variable of the parent dataset — the table's column set stays the
     * file's.
     *
     * @param name
     *            the bare column name
     * @return the column, or {@code null}
     * @throws MergeErrorReadException
     *             when the column carries a {@code MERGE_ERROR} (OD-7)
     */
    public net.cumba.datatable.@Nullable IDataTableColumn suppQualifier(String name)
    {
        MergedEvaluation.Built view = mergedView;
        return view != null && table == view.table() ? view.suppColumn(name) : null;
    }


    /**
     * The merged schema's metadata of a supplemental qualifier
     * ({@code PLAN-merged-evaluation-table} W3d, MET #7 / §3.9: the QLABEL as the label, QVAL's
     * type), or {@code null} when {@code name} is no qualifier of this context's table
     * ({@link #suppQualifier}).
     *
     * @param name
     *            the bare column name
     * @return the column metadata, or {@code null}
     * @throws MergeErrorReadException
     *             when the column carries a {@code MERGE_ERROR} (OD-7)
     */
    public net.cumba.datatable.@Nullable DataTableColumnMeta suppQualifierMeta(String name)
    {
        MergedEvaluation.Built view = mergedView;
        return suppQualifier(name) == null || view == null ? null : view.suppColumnMeta(name);
    }

    /**
     * EC-43: the columns this evaluation folded to all-missing because they are absent from the
     * dataset. Accumulated by {@code ExprCompiler.nameRefPlan} and drained by
     * {@code RuleRunner.logAbsentColumnFolds}, which emits <b>one</b> aggregated INFO line per
     * (rule, dataset) — never per evaluation or per row.
     *
     * <p>
     * It lives on the <em>context</em> rather than in the compiled plan for a load-bearing reason:
     * {@code NativeExprEvaluator} caches one {@code ExprProgram} per {@code Expr} in a static map
     * shared across datasets and across the rule fan-out, so a latch captured in the plan's closure
     * would log the first dataset only <em>and</em> race. A context is per (rule, dataset), which
     * is exactly the granularity the log wants. The set is concurrent because the rule fan-out may
     * evaluate rows on several threads against one context.
     * </p>
     */
    @Builder.Default
    Set<String> absentColumnFolds = ConcurrentHashMap.newKeySet();

    /**
     * The present-but-empty columns whose {@code empty}-family leaves collapsed this rule's row
     * findings to one dataset finding ({@code EmptyColumnCollapse}, opt-in via
     * {@code Outcome.Message_Folded}) — the fold-note channel's second reason, logged beside
     * {@link #absentColumnFolds} by {@code RuleRunner.logAbsentColumnFolds}. Shared across derived
     * contexts like the absent record.
     */
    @Builder.Default
    Set<String> emptyColumnCollapses = ConcurrentHashMap.newKeySet();

    /**
     * D76 — the column names this rule's own expression <b>numeric-expects</b>
     * ({@code TypeExpectations.numericDefaultColumns()}, computed over the specialised rule's
     * expression roots by {@code RuleRunner} when it builds the context). Read by the
     * value-position absent-column fold ({@code ExprCompiler.valueRefPlan}): an absent column named
     * here defaults to all-{@code MissingValue.MIS} (D34 #4) and therefore takes the D34 #5 total
     * order; every other absent column defaults to all-{@code ""} (D34 #3 — D76's "otherwise char"
     * absorbs character-expected, ISO-text and no-expectation alike).
     *
     * <p>
     * Defaults to the empty set, so a context built outside rule execution (probes, operation
     * filters, tests) applies the char default throughout — the same "no expectation ⇒ char"
     * disposition D76a rules.
     * </p>
     */
    @Builder.Default
    Set<String> numericExpectedColumns = Set.of();

    /**
     * ⭐ {@code PLAN-dynamic-column-functions} §2.3 step 2 (owner Q14 (b)) — the <b>column-typed
     * call sites</b> this rule's expression places in a <b>numeric-expected</b> position
     * ({@code TypeExpectations.numericDynamicSites()}): {@code colref(…)}, and since
     * {@code PLAN-column-typed-function-absent-type} A1 / A2 {@code read_value(…)}, {@code max(…)}
     * over a column, {@code row_max(…)} and (the plan's fold, A5) {@code value()}, each also
     * through the uses of a binding it is the root of; two {@code read_value} / {@code max} sites
     * over one static {@code (dataset, column)} share one kind (fold LOW-3). Carried beside
     * {@link #numericExpectedColumns} and computed by the same builders from the same
     * {@code TypeExpectations} walk. A site's plan reads it <b>once per evaluation</b> — never at
     * compile time (compiled plans are shared across rules), never per row, never in a cache key —
     * and an absent column (or dataset) read by such a site answers {@code MissingValue.MIS}, the
     * default the column would get if it were read directly at that position
     * ({@code ColumnTypedAbsence}).
     *
     * <p>
     * Defaults to the empty set: no expectation ⇒ char (D76a), as for
     * {@link #numericExpectedColumns}. Derived contexts inherit it through {@code toBuilder}.
     * </p>
     */
    @Builder.Default
    Set<net.cumba.corej.core.expr.ast.Expr.Call> numericExpectedDynamicSites = Set.of();

    /**
     * ⭐ The run's unknown-part tokens of collected dates ({@code PLAN-corej-engine-cdash-dates-
     * scenarios} DS-D13): read by the collected-date reader ({@code date(x, format=…)}, the date
     * predicates' {@code format=}, {@code date_from_parts}) from the run's context <b>at
     * evaluation</b> — never compiled into a plan, which the JVM-wide cache shares across runs, and
     * never held in a static. Derived contexts inherit it through {@code toBuilder}; every
     * <b>fresh</b> builder a run makes ({@code MatchFilter}, {@code GroupedAggregate}'s target and
     * table contexts, {@code GroupKeyPrepass}) copies it as one of the run's facts
     * ({@link RunFacts}), so a {@code filter=}, a grouped aggregate and a {@code Match_Datasets}
     * Filter read the run's sets. Defaults to the lenient house convention
     * ({@code CollectedDateTokens.DEFAULT}, DS-Q1 (a)).
     */
    @Builder.Default
    net.cumba.corej.core.expr.eval.CollectedDateTokens collectedDateTokens = net.cumba.corej.core.expr.eval.CollectedDateTokens.DEFAULT;

    /**
     * Lombok's builder, declared here only so that the type exists for tools that read the sources
     * without Lombok (the javadoc gate): {@link RunFacts} hands it out. Lombok generates its body.
     */
    public static class EvaluationContextBuilder
    {
    }

    /** Records that {@code column} was absent and evaluated as all-missing (EC-43). */
    public void noteAbsentColumnFold(String column)
    {
        getAbsentColumnFolds().add(column);
    }


    /** Records that {@code column} was present but blank on every row and collapsed the rule. */
    public void noteEmptyColumnCollapse(String column)
    {
        getEmptyColumnCollapses().add(column);
    }


    /**
     * Resolves a single variable by id, answering a compiled binding's {@link BindingValue#handOver
     * hand-over form} (a binding is evaluated lazily, on first read). Use this method for
     * single-key reads; enumeration loops should keep using {@code getVariables()} directly and
     * unwrap per entry only when the entry's type is actually examined, otherwise iterating the map
     * evaluates every binding prematurely.
     */
    public @Nullable Object resolveVariable(@Nullable String id)
    {
        // A null id names no variable. The guard is load-bearing: `variables` defaults to
        // Map.of(), and immutable maps throw NullPointerException on a null key instead of
        // returning null like a HashMap. Callers legitimately pass null (an unresolved cursor
        // has no name), so probing with null must be a miss, not a crash.
        if (id == null)
        {
            return null;
        }
        Object raw = getVariables().get(id);
        if (raw instanceof BindingValue compiled)
        {
            // Wave 0 (PLAN-binding-expressions §5.0): a compiled binding answers its HAND-OVER
            // form — the raw dataset-level value, or the Vector of a per-row binding — so every
            // reader outside the compiler keeps the raw-value vocabulary.
            return compiled.handOver(this);
        }
        return raw;
    }

}
