package net.cumba.corej.ruletest.cdt.ruletest;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.metadata.store.MetadataProductKeys;
import net.cumba.cdisc.metadata.store.Presence;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.EngineLimits;
import net.cumba.corej.core.exec.JoinCache;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleRunner;
import net.cumba.corej.core.exec.ScopeAbsence;
import net.cumba.corej.core.exec.ScopeVariableSource;
import net.cumba.corej.core.exec.TigLegs;
import net.cumba.corej.core.exec.Violation;
import net.cumba.corej.core.gen.TokenExpander;
import net.cumba.corej.core.gen.WildcardExpander;
import net.cumba.corej.core.metadata.DefineXmlMetadataProvider;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider;
import net.cumba.datatable.merge.MergeStandard;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.view.OverlayDataTable;
import org.jspecify.annotations.Nullable;

/**
 * One rule × one {@code .cdt} scenario, judged exactly as the corpus gate judges it — the harness
 * lifted out of {@code cumba-corej-rules}' {@code AbstractRuleTestSuitesFactory} into main scope
 * ({@code PLAN-rule-authoring-api} phase 3) so the corpus factory and the rule editor run <b>one
 * implementation</b>: the factory maps the result back onto JUnit, the editor shows it.
 *
 * <h2>Three outcomes, not two</h2>
 *
 * <p>
 * The test-tree harness <em>aborted</em> through JUnit {@code Assumptions} and <em>failed</em>
 * through {@code Assertions}; here every one of those is an explicit {@link Outcome}. The mapping
 * (review H1, tabulated as the plan asked). ⚠ The detail is the old assertion's <em>message</em>,
 * not JUnit's rendering of it: no {@code ==> expected …} suffix, no {@code Assumption failed:}
 * prefix; and the three stops the old harness reached through an <em>exception</em>
 * ({@code NO_CARRIER}, {@code SIDECAR}, {@code DICTIONARIES}) were JUnit ERRORs and are
 * {@link Outcome#FAIL}s here — the verdict is the same, a red scenario (pack-2 review 8a-B L6):
 * </p>
 * <table>
 * <caption>JUnit state of the old harness → outcome of the runner</caption>
 * <tr>
 * <th>old site</th>
 * <th>condition</th>
 * <th>now</th>
 * </tr>
 * <tr>
 * <td>{@code runScenario} assertNotNull(primary)</td>
 * <td>{@code domain=} names no dataset of the file</td>
 * <td>{@link Outcome#FAIL} {@code NO_PRIMARY}</td>
 * </tr>
 * <tr>
 * <td>scope pre-gate</td>
 * <td>out of scope with any expectation but {@code expect=skipped} ({@code violation},
 * {@code noViolation}, {@code executionError}, and any future verdict)</td>
 * <td>{@link Outcome#FAIL} {@code SCOPE}; {@code expect=skipped} {@link Outcome#PASS} with
 * {@link ScopeGate#inScope()} false ({@code PLAN-scenario-scope-gate-execution-error} C1: the rule
 * never runs on the dataset, so it can neither fire nor error)</td>
 * </tr>
 * <tr>
 * <td>{@code ScenarioLibrarySupport.resolveOrSkip} assertFalse(fatal)</td>
 * <td>{@code #library-ref} and the configured store is of another format</td>
 * <td>{@link Outcome#FAIL} {@code STORE}</td>
 * </tr>
 * <tr>
 * <td>… assumeTrue(factory != null) / assumeTrue(resolved)</td>
 * <td>no store, or the store does not serve the product</td>
 * <td>{@link Outcome#ABORTED} {@code NO_STORE} / {@code PRODUCT_NOT_SERVED}</td>
 * </tr>
 * <tr>
 * <td>… requirePinnedCtPackages assertEquals(PRESENT)</td>
 * <td>a pinned {@code ct=} package the store lacks</td>
 * <td>{@link Outcome#FAIL} {@code CT_PACKAGE}</td>
 * </tr>
 * <tr>
 * <td>{@code ScenarioDeclaredScopeProvider.install} IllegalStateException</td>
 * <td>an ADaM axis declared with no carrier block</td>
 * <td>{@link Outcome#FAIL} {@code NO_CARRIER}</td>
 * </tr>
 * <tr>
 * <td>{@code parseDefineXml} UncheckedIOException (now the resolver's refusal, or the parse
 * failure)</td>
 * <td>the {@code #define-xml} sidecar cannot be read or parsed</td>
 * <td>{@link Outcome#FAIL} {@code SIDECAR}</td>
 * </tr>
 * <tr>
 * <td>{@code resolveDictionaries} UncheckedIOException</td>
 * <td>the dummy dictionary bundle cannot be loaded</td>
 * <td>{@link Outcome#FAIL} {@code DICTIONARIES}</td>
 * </tr>
 * <tr>
 * <td>{@code #library-ref} rescue in {@code judge} (until {@code PLAN-corej-engine-coverage-gaps}
 * EG-D3 an {@link Outcome#ABORTED} {@code REF_NOT_EXECUTED}, a JUnit SKIP)</td>
 * <td>{@code #library-ref}, {@code expect≠skipped}, the store served the product but the rule was
 * SKIPPED because the store could not answer what it asked ({@link SkipReason#storeUnservable()}: a
 * codelist the bound CT lacks, a degraded Library, a provider that serves no codetables); the
 * message names the request and the pin, {@code expect=skipped} with {@code #expect-skip-reason}. A
 * rule SKIPPED by its own gates ({@code PLAN-engine-limits-unowned} EL-R1), a
 * {@code codetable_terms} SKIP of arms 1–6 (review REV-A H1) and an ERRORED run
 * ({@code PLAN-scenario-scope-gate-execution-error} C6) are judged by {@code ExecutionVerdictCheck}
 * (next row); after the stops above, no engine outcome aborts a scenario (EG-C8)</td>
 * <td>{@link Outcome#FAIL} {@code VERDICT}</td>
 * </tr>
 * <tr>
 * <td>{@code #absent} in {@code judge} ({@code PLAN-feature-engine-absent-dataset-record}
 * D-AR-8)</td>
 * <td>the scope stopped the rule on the {@code domain=} dataset, and the engine's absence record
 * ({@code ScopeAbsence}, carried in {@link ScenarioEvaluation#absentRecord()}) lacks a declared
 * name, or a matched entry's reason lacks the {@code #expect-skip-reason} text, or no record was
 * computed ({@link #ABSENT_NO_RECORD}); or the scope did NOT stop the rule there
 * ({@link #ABSENT_IN_SCOPE}). The {@code domain=} dataset's scope text is never evidence; a PASS
 * carries {@link SkipReason.Kind#ABSENT} with the record's reasons</td>
 * <td>{@link Outcome#FAIL} {@code VERDICT}</td>
 * </tr>
 * <tr>
 * <td>{@code ExecutionVerdictCheck} / {@code ViolationLocationCheck} assertTrue</td>
 * <td>the verdict or a location assertion fails</td>
 * <td>{@link Outcome#FAIL} {@code VERDICT} / {@code LOCATION}</td>
 * </tr>
 * <tr>
 * <td>— (editor entry only, {@link #runText})</td>
 * <td>the scenario text does not parse, or names a sidecar the tree refuses</td>
 * <td>{@link Outcome#FAIL} {@code PARSE}</td>
 * </tr>
 * <tr>
 * <td>— (editor entries only, {@link #run} / {@link #runText})</td>
 * <td>a store, the expander or the engine throws</td>
 * <td>{@link Outcome#FAIL} {@code INTERNAL}, a generic message; the cause goes to the log</td>
 * </tr>
 * </table>
 *
 * <p>
 * ⛔ <b>Sidecars are confined</b> ({@link SidecarResolver}): {@code #define-xml} resolves through
 * {@link RunEnvironment#sidecars()} here, and {@code #library-include} / {@code #define-include},
 * which the parser resolves, are confined by {@link #runText} — the entry a host holding scenario
 * <em>text</em> uses, so the confinement is the runner's and never left to its caller (pack-2
 * review 8a-B M2). A caller that parses for itself passes the same resolver's
 * {@link SidecarResolver#includeResolver}, as the corpus factory does.
 * </p>
 *
 * <p>
 * The rule to run is the caller's: the corpus resolves the declared standard's view through its
 * family packages ({@link ScenarioRuleSelector}), the editor assembles it from the buffer. The
 * declared-standard <em>membership</em> check and the location back-fill mode stay in the factory —
 * both are about the corpus, not about running a scenario.
 * </p>
 */
public final class ScenarioRunner
{

    private static final System.Logger LOGGER = System.getLogger(ScenarioRunner.class.getName());

    /**
     * The {@code #absent} FAIL of a scenario whose {@code domain=} dataset the rule's scope admits
     * (D-AR-8, RV-EN-3). ⚠ Frozen at the plan's hand-over H-AR.
     */
    public static final String ABSENT_IN_SCOPE = "#absent needs a domain= dataset outside the rule's scope";

    /**
     * The {@code #absent} FAIL when no absence record was computed (CL-EX-4). ⚠ Frozen at H-AR.
     */
    public static final String ABSENT_NO_RECORD = "#absent: no absence record was computed";

    /**
     * Loaded once per directory: the dummy dictionary bundle a scenario names. ⚠ Never evicted, by
     * design — every production host sees exactly one bundle path per JVM, so the map never holds
     * more than one entry outside a test JVM ({@code PLAN-feature-rule-editor-extras} RX4, C4):
     * <ul>
     * <li>the corpus suites ({@code AbstractRuleTestSuitesFactory} in {@code cumba-corej-rules})
     * use one fixed {@code DUMMY_DICTIONARIES_DIR};</li>
     * <li>the rule editor's REST service ({@code cumba-corej-rule-editor-rest}) copies the bundle
     * into a fresh per-run scratch directory and runs every scenario in a child worker JVM, which
     * exits after the run.</li>
     * </ul>
     * A host that rewrites the bundle in place at runtime keeps the first load of that path until
     * it restarts (pack-2 review 8a-B L7). Eviction becomes owed only when an <em>in-process</em>
     * host runs scenarios from more than one bundle path (one entry per path would then accumulate
     * for the JVM's lifetime).
     */
    private static final ConcurrentHashMap<Path, RuntimeDictionaryProvider> DICTIONARIES = new ConcurrentHashMap<>();

    private ScenarioRunner()
    {
    }

    // ---- results --------------------------------------------------------------------------

    /** How a run ended. */
    public enum Outcome
    {
        /** The scenario's declaration holds (or the scope gate kept the rule from running). */
        PASS,
        /** The scenario's declaration does not hold, or the scenario cannot be run as written. */
        FAIL,
        /**
         * The scenario cannot be judged here: no store, or the store does not serve the product —
         * stops before the rule runs. A rule the store served but could not answer FAILs since
         * {@code PLAN-corej-engine-coverage-gaps} EG-D3.
         */
        ABORTED
    }


    /**
     * The scope pre-gate's verdict.
     *
     * @param inScope
     *            whether the primary dataset is in the rule's scope
     * @param mismatch
     *            the failing axis, or {@code null}
     */
    public record ScopeGate(boolean inScope, @Nullable String mismatch)
    {

        /** In scope. */
        public static final ScopeGate IN = new ScopeGate(true, null);
    }


    /**
     * The engine's outcome on a scenario, every expansion folded.
     *
     * @param violated
     *            at least one violation
     * @param executed
     *            the rule ran — neither SKIPPED nor ERROR
     * @param errored
     *            it did not run <em>because it failed</em>. Kept apart from {@code executed}
     *            because {@code expect=skipped} asserts a <b>deliberate</b> non-execution: an ERROR
     *            must fail such a scenario, not satisfy it, or a rule broken into unconditional
     *            ERROR would keep every skip fixture green (review F1)
     * @param violations
     *            every violation, across expansions
     * @param totalCount
     *            the engine's violation count (may exceed the list when truncated)
     * @param truncated
     *            whether the engine capped the list — always {@code false} from the scenario
     *            runner, which runs uncapped; a caller handing in a capped
     *            {@code RuleExecutionResult} can see {@code true}
     * @param notExecutedReason
     *            {@code status + ": " + statusMessage} when the rule did not execute, else
     *            {@code null}
     * @param providerSkipCause
     *            the provider skip cause when the rule did not execute, else {@code null}
     * @param sequenceColumn
     *            the column the run read its findings' sequence from ({@link #sequenceColumnOf}, on
     *            the declared resolver, {@code #define-xml} included) — the key every {@code SEQ}
     *            location pin names ({@code PLAN-bugfix-split-member-row-identity} SRI-D12);
     *            {@link ViolationLocationCheck.SequenceColumn#NONE} for an outcome built from raw
     *            results
     */
    public record EvalOutcome(boolean violated, boolean executed, boolean errored,
            List<Violation> violations, long totalCount, boolean truncated,
            @Nullable String notExecutedReason,
            net.cumba.corej.core.exec.@Nullable ProviderSkipCause providerSkipCause,
            ViolationLocationCheck.SequenceColumn sequenceColumn)
    {

        public EvalOutcome
        {
            violations = List.copyOf(violations);
            java.util.Objects.requireNonNull(sequenceColumn, "sequenceColumn");
        }


        /**
         * An outcome without a known sequence column (built from raw results; it pins no
         * {@code SEQ}).
         *
         * @param violated
         *            whether the rule fired
         * @param executed
         *            whether it ran
         * @param errored
         *            whether it errored
         * @param violations
         *            its violations
         * @param totalCount
         *            the violation count
         * @param truncated
         *            whether the violations were capped
         * @param notExecutedReason
         *            why it did not run, or {@code null}
         * @param providerSkipCause
         *            the provider skip cause, or {@code null}
         */
        public EvalOutcome(boolean violated, boolean executed, boolean errored,
                List<Violation> violations, long totalCount, boolean truncated,
                @Nullable String notExecutedReason,
                net.cumba.corej.core.exec.@Nullable ProviderSkipCause providerSkipCause)
        {
            this(violated, executed, errored, violations, totalCount, truncated, notExecutedReason,
                    providerSkipCause, ViolationLocationCheck.SequenceColumn.NONE);
        }


        /**
         * An outcome without a provider skip cause.
         *
         * @param violated
         *            whether the rule fired
         * @param executed
         *            whether it ran
         * @param errored
         *            whether it errored
         * @param violations
         *            its violations
         * @param totalCount
         *            the violation count
         * @param truncated
         *            whether the violations were capped
         * @param notExecutedReason
         *            why it did not run, or {@code null}
         */
        public EvalOutcome(boolean violated, boolean executed, boolean errored,
                List<Violation> violations, long totalCount, boolean truncated,
                @Nullable String notExecutedReason)
        {
            this(violated, executed, errored, violations, totalCount, truncated, notExecutedReason,
                    null, ViolationLocationCheck.SequenceColumn.NONE);
        }
    }


    /**
     * Why a rule did not execute, with a kind an editor can switch on.
     *
     * @param kind
     *            the kind
     * @param text
     *            the engine's (or the gate's) own words
     * @param providerSkipCause
     *            the engine's provider skip cause ({@code RuleExecutionResult}), or {@code null}
     */
    public record SkipReason(Kind kind, String text,
            net.cumba.corej.core.exec.@Nullable ProviderSkipCause providerSkipCause)
    {

        /** The kinds, derived from the engine's status messages and the scope gate. */
        public enum Kind
        {
            /** The scope pre-gate kept the rule from running. */
            SCOPE,
            /**
             * An {@code #absent} scenario passed on the engine's absence record
             * ({@code ScopeAbsence}): the text is the matched record entries' reasons, never the
             * {@code domain=} dataset's scope text.
             */
            ABSENT,
            /** {@code Requirements.Variables} / {@code Requirements.Datasets} not met. */
            REQUIREMENTS,
            /** No CDISC Library metadata, or the Library could not be consulted. */
            LIBRARY_UNAVAILABLE,
            /** No Define-XML metadata. */
            DEFINE_UNAVAILABLE,
            /** No external dictionary. */
            DICTIONARY_UNAVAILABLE,
            /** A provider answered no data for what the rule asked. */
            NO_DATA,
            /** Every declared check level is below the run threshold, or none evaluable. */
            LEVEL,
            /** The precondition was not met. */
            PRECONDITION,
            /** A wildcard or token template matched no column / dataset. */
            EXPANSION,
            /** The rule errored. */
            ERROR,
            /** Any other engine skip. */
            OTHER
        }

        static SkipReason of(Kind aKind, String aText)
        {
            return new SkipReason(aKind, aText, null);
        }


        /** Classify an engine status text ({@code "SKIPPED: Rule skipped — …"}), no cause. */
        static SkipReason classify(String aText, boolean aErrored)
        {
            return classify(aText, aErrored, null);
        }


        /**
         * Classify an engine status text, carrying the engine's provider skip cause.
         *
         * @param aText
         *            the engine's status text
         * @param aErrored
         *            whether the run errored
         * @param aCause
         *            {@code RuleExecutionResult.getProviderSkipCause()}, or {@code null}
         * @return the reason
         */
        static SkipReason classify(String aText, boolean aErrored,
                net.cumba.corej.core.exec.@Nullable ProviderSkipCause aCause)
        {
            String t = aText.toLowerCase(Locale.ROOT);
            Kind kind;
            if (aErrored || t.startsWith("error"))
            {
                kind = Kind.ERROR;
            }
            else if (t.contains("no library access") || t.contains("cdisc library could not be"))
            {
                kind = Kind.LIBRARY_UNAVAILABLE;
            }
            else if (t.contains("no define-xml metadata"))
            {
                kind = Kind.DEFINE_UNAVAILABLE;
            }
            else if (t.contains("external dictionar") && !t.contains("returned no data"))
            {
                kind = Kind.DICTIONARY_UNAVAILABLE;
            }
            else if (t.contains("returned no data"))
            {
                kind = Kind.NO_DATA;
            }
            else if (t.contains("severity threshold") || t.contains("no declared check level"))
            {
                kind = Kind.LEVEL;
            }
            else if (t.contains("precondition not met"))
            {
                kind = Kind.PRECONDITION;
            }
            else if (t.contains("requirements") || t.contains("required variable")
                    || t.contains("required dataset") || t.contains("variables."))
            {
                kind = Kind.REQUIREMENTS;
            }
            else if (t.contains("no column") || t.contains("not among the loaded datasets")
                    || t.contains("expansion"))
            {
                kind = Kind.EXPANSION;
            }
            else
            {
                kind = Kind.OTHER;
            }
            return new SkipReason(kind, aText, aCause);
        }


        /**
         * Whether this skip says the CDISC Library — for a {@code #library-ref} scenario, the
         * metadata store — could not serve what the rule asked: the engine's
         * {@code ProviderSkipCause.STORE_UNSERVABLE} (no Library access, a Library that could not
         * be consulted, no Library metadata, a store that answered nothing for a resolved
         * question). Every other skip is the rule's own answer on data the store served, and is
         * judged ({@code PLAN-engine-limits-unowned} EL-R1) — its {@code Requirements}, its
         * precondition, its levels, an expansion, Define-XML or a dictionary, and (review B MED-2
         * of the engine-language terminal review) a Library read whose INPUT resolved nothing to
         * ask ({@code INPUT_UNRESOLVED}: a {@code TSVCDVER}-less fixture), which the status words
         * ("library returned no data") used to pass off as the store's, and (review REV-A H1) a
         * {@code codetable_terms} SKIP of arms 1–6, which follows from the scenario's own
         * {@code #codetable} lines and {@code ct=}. Decided on the engine's structured cause, never
         * on the status text.
         *
         * @return {@code true} for the unservable case, which fails an unpinned
         *         {@code #library-ref} scenario naming the request (EG-D3)
         */
        public boolean storeUnservable()
        {
            return kind != Kind.ERROR
                    && providerSkipCause == net.cumba.corej.core.exec.ProviderSkipCause.STORE_UNSERVABLE;
        }
    }


    /**
     * Everything that happened before the verdict: the scope gate, the engine's outcome (when the
     * rule ran or was skipped by the engine), the raw results, or the reason nothing could run.
     *
     * @param scopeGate
     *            the pre-gate's verdict
     * @param outcome
     *            the folded engine outcome, or {@code null} when the gate kept the rule from
     *            running or the run stopped before execution
     * @param results
     *            the engine's results, one per concrete rule
     * @param stop
     *            why the run stopped before execution ({@code FAIL} or {@code ABORTED}), or
     *            {@code null}
     * @param absentRecord
     *            the engine's absence record for the rule ({@code ScopeAbsence.of} on the
     *            scenario's resolver and use case), computed only for an {@code #absent} scenario
     *            the scope stopped; {@code null} otherwise
     */
    public record ScenarioEvaluation(ScopeGate scopeGate, @Nullable EvalOutcome outcome,
            List<RuleExecutionResult> results, @Nullable Stop stop,
            @Nullable List<ScopeAbsence.Entry> absentRecord)
    {

        public ScenarioEvaluation
        {
            results = List.copyOf(results);
            absentRecord = absentRecord == null ? null : List.copyOf(absentRecord);
        }


        /**
         * An evaluation without an absence record — every scenario but an out-of-scope
         * {@code #absent} one.
         *
         * @param scopeGate
         *            the pre-gate's verdict
         * @param outcome
         *            the folded engine outcome, or {@code null}
         * @param results
         *            the engine's results
         * @param stop
         *            the stop before execution, or {@code null}
         */
        public ScenarioEvaluation(ScopeGate scopeGate, @Nullable EvalOutcome outcome,
                List<RuleExecutionResult> results, @Nullable Stop stop)
        {
            this(scopeGate, outcome, results, stop, null);
        }
    }


    /**
     * A stop before execution.
     *
     * @param outcome
     *            {@link Outcome#FAIL} or {@link Outcome#ABORTED}
     * @param code
     *            the mapping table's code
     * @param detail
     *            the message
     */
    public record Stop(Outcome outcome, String code, String detail)
    {
    }


    /**
     * The judged run.
     *
     * @param outcome
     *            how it ended
     * @param code
     *            {@code OK}, or the mapping table's code of the failure / abort
     * @param detail
     *            the old assertion's message (see the class javadoc: without JUnit's decoration)
     * @param scopeGate
     *            the pre-gate
     * @param evaluation
     *            the engine outcome, or {@code null} before execution
     * @param results
     *            the engine's results
     * @param skip
     *            why the rule did not execute, or {@code null} when it did
     * @param verdict
     *            the execution-state check's result, or {@code null} when not reached
     * @param locations
     *            the location check's result, or {@code null} when not reached
     */
    public record ScenarioRunResult(Outcome outcome, String code, String detail,
            ScopeGate scopeGate, @Nullable EvalOutcome evaluation,
            List<RuleExecutionResult> results, @Nullable SkipReason skip,
            ExecutionVerdictCheck.@Nullable Result verdict,
            ViolationLocationCheck.@Nullable Result locations)
    {

        public ScenarioRunResult
        {
            results = List.copyOf(results);
        }


        /** True for {@link Outcome#PASS}. */
        public boolean passed()
        {
            return outcome == Outcome.PASS;
        }
    }

    // ---- the run ----------------------------------------------------------------------------

    /**
     * Run and judge: {@link #evaluate} then {@link #judge}. Never throws for what the run raises —
     * a store, the expander or the engine failing is a {@link Outcome#FAIL} {@code INTERNAL} with a
     * generic message, the cause logged (the editor host's contract; pack-2 review 8a-B L7).
     *
     * @param aRule
     *            the rule to run (the scenario's declared view)
     * @param aScenario
     *            the parsed scenario
     * @param aScenarioFile
     *            the scenario's file, the base its sidecars are relative to; {@code null} for a
     *            scenario that names none
     * @param aEnvironment
     *            the host's store, dictionaries and sidecar resolver
     * @param aObserver
     *            sees every execution, or {@code null}
     * @return the judged run
     */
    public static ScenarioRunResult run(Rule aRule, RuleTestScenario aScenario,
            @Nullable Path aScenarioFile, RunEnvironment aEnvironment,
            @Nullable ExecutionObserver aObserver)
    {
        try
        {
            return runUnguarded(aRule, aScenario, aScenarioFile, aEnvironment, aObserver);
        }
        catch (RuntimeException e)
        {
            return internal(aScenario.getCoreId(), e);
        }
    }


    /**
     * Parse and run a scenario held as <em>text</em> — the editor's entry: its
     * {@code #library-include} / {@code #define-include} sidecars resolve through the environment's
     * confined {@link SidecarResolver} (no resolver: an include is a parse error), and so does its
     * {@code #define-xml}. A scenario that does not parse is a {@link Outcome#FAIL} {@code PARSE};
     * messages name the scenario relative to the sidecar tree, never by an absolute path.
     *
     * @param aRule
     *            the rule to run
     * @param aCdtText
     *            the scenario's {@code .cdt} text
     * @param aScenarioFile
     *            the file the scenario is (or would be saved as) — the base its sidecars are
     *            relative to; its directory must exist inside the sidecar tree
     * @param aEnvironment
     *            the host's store, dictionaries and sidecar resolver
     * @param aObserver
     *            sees every execution, or {@code null}
     * @return the judged run
     */
    public static ScenarioRunResult runText(Rule aRule, String aCdtText, Path aScenarioFile,
            RunEnvironment aEnvironment, @Nullable ExecutionObserver aObserver)
    {
        SidecarResolver sidecars = aEnvironment.sidecars();
        String label = sidecars == null ? String.valueOf(aScenarioFile.getFileName())
                : sidecars.label(aScenarioFile);
        RuleTestScenario scenario;
        try
        {
            scenario = RuleTestCdt.parse(aCdtText, label,
                    sidecars == null ? null : sidecars.includeResolver(aScenarioFile));
        }
        catch (RuleTestCdtException e)
        {
            return stopped(new Stop(Outcome.FAIL, "PARSE", String.valueOf(e.getMessage())),
                    ScopeGate.IN);
        }
        catch (RuntimeException e)
        {
            return internal(label, e);
        }
        return run(aRule, scenario, aScenarioFile, aEnvironment, aObserver);
    }


    /** A FAIL {@code INTERNAL}: a generic message for the reader, the cause for the log. */
    private static ScenarioRunResult internal(String aWhat, RuntimeException aCause)
    {
        LOGGER.log(System.Logger.Level.WARNING, "scenario " + aWhat + " could not be run", aCause);
        return stopped(new Stop(Outcome.FAIL, "INTERNAL",
                "the scenario " + aWhat + " could not be run: an internal error ("
                        + aCause.getClass().getSimpleName() + ") — the host's log has the cause"),
                ScopeGate.IN);
    }


    private static ScenarioRunResult runUnguarded(Rule aRule, RuleTestScenario aScenario,
            @Nullable Path aScenarioFile, RunEnvironment aEnvironment,
            @Nullable ExecutionObserver aObserver)
    {
        OverlayDataTable primary = aScenario.primaryTable();
        if (primary == null)
        {
            return stopped(new Stop(Outcome.FAIL, "NO_PRIMARY",
                    "Scenario " + aScenario.getCoreId() + " declares domain="
                            + aScenario.getDomain()
                            + " but no such dataset is present in the file"),
                    ScopeGate.IN);
        }
        ScenarioEvaluation evaluation = evaluate(aRule, aScenario, primary, aScenarioFile,
                aEnvironment, aObserver);
        return judge(aScenario, evaluation, primary);
    }


    /**
     * Everything between resolving the rule and judging the verdict: the scope pre-gate, the
     * metadata axes and the execution itself — for the rule handed in, which need not be the one
     * the corpus packages resolve (the respelling differential runs a base text and a respelled
     * text through this very method).
     *
     * @param aRule
     *            the rule
     * @param aScenario
     *            the scenario
     * @param aPrimary
     *            its primary dataset
     * @param aScenarioFile
     *            its file, or {@code null}
     * @param aEnvironment
     *            the environment
     * @param aObserver
     *            the observer, or {@code null}
     * @return the evaluation
     */
    public static ScenarioEvaluation evaluate(Rule aRule, RuleTestScenario aScenario,
            OverlayDataTable aPrimary, @Nullable Path aScenarioFile, RunEnvironment aEnvironment,
            @Nullable ExecutionObserver aObserver)
    {
        // Production enforces the Domains/Classes scope axes upstream of RuleRunner
        // (DatasetRuleResolver -> ScopeMatcher), so mirror that gate here: an out-of-scope primary
        // dataset means the rule never runs (a non-execution); only expect=skipped passes — see
        // below. The class axis is judged on the class production's ladder gives the dataset
        // (ScenarioDeclaredScopeProvider.datasetClass: the declared class=, else the ladder over
        // the library slot), so the library is resolved FIRST; its stop is honoured only for an
        // in-scope primary, below, exactly where it was before.
        // TX-D9 / X-43: the scenario's #use-case is judged first, as production judges it
        // PLAN-bugfix-split-member-row-identity SRI-D6: the define axis comes FIRST — one parse
        // (a #define-xml sidecar: the production wiring, define provider + VLM resolver from the
        // same parsed model; else the synthetic map-backed #define double) feeds the scope gate,
        // the out-of-scope absence record and the run. A sidecar that cannot be read is a SIDECAR
        // stop before any scope verdict, as production cannot proceed on an unreadable Define.
        DefineAxis define = defineAxis(aScenario, aScenarioFile, aEnvironment);
        if (define.stop() != null)
        {
            return new ScenarioEvaluation(ScopeGate.IN, null, List.of(), define.stop());
        }
        // SRI-D5: the scope gate, the class ladder and the Scope.Scenarios axis judge the member
        // on the resolver the run reads - the Define's declared domains included (EB2, one
        // wiring, as LibraryValidator.buildResolver) - so a DOMAIN-less FACE its sidecar declares
        // FA is scoped FA, exactly as DatasetRuleResolver scopes it
        // PLAN-bugfix-define-declared-domain-reads (P70, DDR-D8): every scenario table whose
        // one-argument domain read differs from this two-argument one is read through a view that
        // declares the Define's domain (production's DomainAliases slot), so the evaluated rule's
        // library and model reads answer what the scope answers; the parsed scenario is never
        // mutated, and the run gets the very view object the resolver resolves for the primary
        DeclaredViews views = declaredViews(aScenario, define.provider());
        OverlayDataTable primary = views.viewOf(aScenario, aPrimary);
        DatasetResolver.WithInventory resolver = DatasetResolver.WithInventory
                .withDeclaredDomains(views.resolver(), define.provider());
        // Inline provider for normal scenarios; a real CDISC-Library provider for #library-ref
        // scenarios (aborts when no Library is configured).
        LibraryResolution libraryResolution = resolveLibrary(aScenario, aEnvironment.store(),
                aEnvironment.companions());
        String scopeMismatch = ScenarioScopeGate
                .describeScopeMismatch(
                        aRule, aScenario.getUseCase(), primary, ScenarioDeclaredScopeProvider
                                .datasetClass(primary, libraryResolution.provider(), resolver),
                        resolver);
        if (scopeMismatch != null)
        {
            // Review F2: an out-of-scope primary is a NON-EXECUTION, exactly like a
            // Requirements.Variables skip — in production DatasetRuleResolver never even emits
            // the rule for this dataset. It must therefore be declared, not silently accepted: an
            // `expect=noViolation` scenario here passes while exercising nothing, which is the
            // same rot the verdict switch exists to prevent. `expect=skipped` is the honest
            // contract.
            // PLAN-scenario-scope-gate-execution-error C1: the guard is inverted — every
            // expectation but `skipped` fails here, so expect=executionError (the rule cannot
            // error on data it is never given) and any future verdict cannot pass silently.
            ScopeGate gate = new ScopeGate(false, scopeMismatch);
            if (aScenario.getExpect() != RuleTestScenario.Verdict.SKIPPED)
            {
                return new ScenarioEvaluation(gate, null, List.of(),
                        new Stop(Outcome.FAIL, "SCOPE", scopeFailure(aScenario, scopeMismatch)));
            }
            return outOfScope(aRule, aScenario, gate, resolver);
        }

        if (libraryResolution.stop() != null)
        {
            return new ScenarioEvaluation(ScopeGate.IN, null, List.of(), libraryResolution.stop());
        }
        MetadataProvider library = libraryResolution.provider();
        // C-7 (PLAN-corej-engine-cdash-scenarios): the Scope.Scenarios axis, which needs the
        // scenario's library roster — judged as the five axes above are (only expect=skipped
        // passes an out-of-scenario primary)
        String scenarioMismatch;
        try
        {
            scenarioMismatch = ScenarioScopeGate.describeScenarioMismatch(aRule, primary, library,
                    resolver);
        }
        catch (ScenarioScopeGate.UndeclarableScenarioException e)
        {
            // pack review M2: production aborts the run on an unknown declared scenario (DS-D5),
            // so no verdict — expect=skipped included — passes it
            return new ScenarioEvaluation(ScopeGate.IN, null, List.of(),
                    new Stop(Outcome.FAIL, "SCENARIO", String.valueOf(e.getMessage())));
        }
        if (scenarioMismatch != null)
        {
            ScopeGate gate = new ScopeGate(false, scenarioMismatch);
            if (aScenario.getExpect() != RuleTestScenario.Verdict.SKIPPED)
            {
                return new ScenarioEvaluation(gate, null, List.of(),
                        new Stop(Outcome.FAIL, "SCOPE", scopeFailure(aScenario, scenarioMismatch)));
            }
            return outOfScope(aRule, aScenario, gate, resolver);
        }

        // the define axis, parsed once above (SRI-D6)
        MetadataProvider defineProvider = define.provider();
        VlmResolver vlm = define.vlm();

        // Declared ADaM scope axis (structure= / subclass=). RuleRunner re-applies the
        // Data_Structures / Subclasses gates at execution time and reads the DECLARED tier from
        // `defineProvider != null ? defineProvider : libraryProvider` — it knows nothing about the
        // two table-metadata keys CdtLoader stores. Route the declaration into whichever of those
        // two slots RuleRunner will consult, so the pre-gate above and the engine see the same
        // declared value. A scenario that declares an axis with neither block is refused here (a
        // decorator over an empty slot would switch that level's availability self-skips off) —
        // see ScenarioDeclaredScopeProvider for the full argument.
        ScenarioDeclaredScopeProvider.Slots slots;
        try
        {
            slots = ScenarioDeclaredScopeProvider.install(primary, library, defineProvider,
                    aScenario.getSource(), ScenarioScopeGate.readsDeclaredAdamTier(aRule));
        }
        catch (ScenarioDeclaredScopeProvider.MissingCarrierException e)
        {
            return new ScenarioEvaluation(ScopeGate.IN, null, List.of(),
                    new Stop(Outcome.FAIL, "NO_CARRIER", String.valueOf(e.getMessage())));
        }
        library = slots.library();
        defineProvider = slots.define();

        RuntimeDictionaryProvider dictionaries;
        try
        {
            dictionaries = resolveDictionaries(aScenario, aEnvironment.dictionariesDir());
        }
        catch (UncheckedIOException | IllegalStateException e)
        {
            return new ScenarioEvaluation(ScopeGate.IN, null, List.of(),
                    new Stop(Outcome.FAIL, "DICTIONARIES", String.valueOf(e.getMessage())));
        }

        List<RuleExecutionResult> results = new ArrayList<>();
        // PLAN-bugfix-engine-leftovers EB2 (EB-Q2 (c)): the scenario's Define declares the domain
        // of a zero-row / DOMAIN-less member exactly as the production resolver does
        // (LibraryValidator.buildResolver) — one wiring, DatasetResolver.WithInventory: the
        // resolver built ahead of the scope gate (SRI-D5); the declared-scope slots installed
        // since delegate getDeclaredDatasetDomain, so the declaration read is the same
        // PLAN-engine-gap-split-domain-family-seq SDF-D1 (FW-P1-1): the engine is handed the
        // dataset's CDISC domain code exactly as the product computes it (LibraryValidator's
        // cdiscDomainOf on the declared resolver), never the file name - on a split QSCG with
        // DOMAIN = QS, --SEQ is QSSEQ (SDTMIG Splitting Domains rule 2)
        EvalOutcome outcome = evaluate(aRule, primary, resolver, engineDomainOf(primary, resolver),
                library, defineProvider, dictionaries, vlm, aScenario.getRunLevel(),
                Set.copyOf(aScenario.getReportedAbsent()), aObserver, results,
                collectedDates(aScenario));
        return new ScenarioEvaluation(ScopeGate.IN, outcome, results, null);
    }


    /**
     * The domain code the engine is handed for {@code aPrimary}: the product's exact call
     * ({@code LibraryValidator.validateDataset}: {@code CdiscDomainResolver.cdiscDomainOf(table,
     * resolver)}, the row-0 {@code DOMAIN} cell, else the Define's or the data set's declaration,
     * else the unsplit name) on the scenario's resolver after
     * {@link DatasetResolver.WithInventory#withDeclaredDomains} - so a split member ({@code QSCG}
     * with {@code DOMAIN = QS}) resolves {@code --SEQ} to {@code QSSEQ} as a study run does, not to
     * {@code QSCGSEQ} by its file name ({@code PLAN-engine-gap-split-domain-family-seq} SDF-D1,
     * FW-P1-1; SDTMIG <i>Splitting Domains</i> rule 2: <i>"All variables that require a domain
     * prefix ... must use the value of DOMAIN as the prefix value"</i>). Report-side text keeps
     * {@code RuleTestScenario.getDomain()}, the file's name.
     *
     * @param aPrimary
     *            the scenario's primary dataset
     * @param aResolver
     *            the scenario's resolver, with the Define's declared domains when it has one
     * @return the CDISC domain code, never {@code null}
     */
    public static String engineDomainOf(OverlayDataTable aPrimary,
            DatasetResolver.WithInventory aResolver)
    {
        return net.cumba.corej.core.metadata.CdiscDomainResolver.cdiscDomainOf(aPrimary, aResolver);
    }


    /**
     * {@link #engineDomainOf(OverlayDataTable, DatasetResolver.WithInventory)} for a parsed
     * scenario outside a run (the location back-fill, the corpus-side replays): its primary on its
     * resolver with its inline {@code #define}'s declared domains. A {@code #define-xml} sidecar is
     * not read here (it needs the scenario's file and sidecar tree; the run's own path reads it). A
     * scenario without a primary keeps its file name.
     *
     * @param aScenario
     *            the parsed scenario
     * @return the CDISC domain code the engine is handed for its primary
     */
    public static String engineDomainOf(RuleTestScenario aScenario)
    {
        OverlayDataTable primary = aScenario.primaryTable();
        return primary == null ? aScenario.getDomain()
                : engineDomainOf(primary, DatasetResolver.WithInventory
                        .withDeclaredDomains(aScenario.resolver(), aScenario.getDefine()));
    }


    /**
     * The evaluation of an out-of-scope primary with {@code expect=skipped}: the rule is never run
     * (production never emits it for this dataset). An {@code #absent} scenario additionally
     * carries the engine's absence record ({@code PLAN-feature-engine-absent-dataset-record}
     * D-AR-8), computed by the one function production's report reads, {@link ScopeAbsence#of}, on
     * the scenario's resolver with its Define's declared domains — as
     * {@code LibraryValidator.buildResolver} wires them, so a zero-row or {@code DOMAIN}-less split
     * member counts the same in both (CL-EX-5) — and the scenario's use case. A {@code #define-xml}
     * sidecar is parsed here as the in-scope path parses it, and a sidecar that cannot be read is
     * the same {@code SIDECAR} stop.
     */
    private static ScenarioEvaluation outOfScope(Rule aRule, RuleTestScenario aScenario,
            ScopeGate aGate, DatasetResolver.WithInventory aDeclaredResolver)
    {
        if (aScenario.getAbsentDatasets().isEmpty())
        {
            return new ScenarioEvaluation(aGate, null, List.of(), null);
        }
        return new ScenarioEvaluation(aGate, null, List.of(), null,
                ScopeAbsence.of(aRule, aDeclaredResolver, aScenario.getUseCase()));
    }

    /**
     * The scenario's define axis: the parsed {@code #define-xml} sidecar (define provider + VLM
     * resolver from one parsed model), else the inline {@code #define} double, else none — or the
     * {@code SIDECAR} stop when the sidecar cannot be read.
     *
     * @param provider
     *            the define provider, or {@code null}
     * @param vlm
     *            the VLM resolver of a parsed sidecar, or {@code null}
     * @param stop
     *            the {@code SIDECAR} stop, or {@code null}
     */
    private record DefineAxis(@Nullable MetadataProvider provider, @Nullable VlmResolver vlm,
            @Nullable Stop stop)
    {
    }

    private static DefineAxis defineAxis(RuleTestScenario aScenario, @Nullable Path aScenarioFile,
            RunEnvironment aEnvironment)
    {
        if (aScenario.getDefineXml() == null)
        {
            return new DefineAxis(aScenario.getDefine(), null, null);
        }
        try
        {
            OdmDefineXMLProvider parsed = parseDefineXml(aScenarioFile, aScenario.getDefineXml(),
                    aEnvironment.sidecars());
            return new DefineAxis(new DefineXmlMetadataProvider(parsed, null),
                    VlmResolver.from(parsed.metaDataVersion()), null);
        }
        catch (IOException | UncheckedIOException e)
        {
            return new DefineAxis(null, null, new Stop(Outcome.FAIL, "SIDECAR",
                    e.getMessage() == null ? e.toString() : e.getMessage()));
        }
    }


    /**
     * The resolver {@link #evaluate} judges and runs a scenario on: its own resolver with the
     * domains its Define declares — the parsed {@code #define-xml} sidecar when
     * {@code aScenarioFile} is given, else the inline {@code #define} (as
     * {@link #engineDomainOf(RuleTestScenario)} documents it) —
     * {@code PLAN-bugfix-split-member-row-identity} SRI-D7, so a corpus-side reader of the scope
     * gate judges exactly what the runner judges.
     *
     * @param aScenario
     *            the scenario
     * @param aScenarioFile
     *            its file, or {@code null} (no sidecar is read)
     * @param aEnvironment
     *            the run environment (its sidecar tree)
     * @return the declared resolver
     * @throws UncheckedIOException
     *             when the scenario's {@code #define-xml} sidecar cannot be read
     */
    public static DatasetResolver.WithInventory declaredResolver(RuleTestScenario aScenario,
            @Nullable Path aScenarioFile, RunEnvironment aEnvironment)
    {
        MetadataProvider define = aScenario.getDefine();
        if (aScenarioFile != null && aScenario.getDefineXml() != null)
        {
            DefineAxis axis = defineAxis(aScenario, aScenarioFile, aEnvironment);
            if (axis.stop() != null)
            {
                throw new UncheckedIOException(new IOException(axis.stop().detail()));
            }
            define = axis.provider();
        }
        // P70 (DDR-D8): over the declared views, as evaluate reads them
        return DatasetResolver.WithInventory
                .withDeclaredDomains(declaredViews(aScenario, define).resolver(), define);
    }

    /**
     * {@code PLAN-bugfix-define-declared-domain-reads} (P70, DDR-D8): a scenario's tables as one
     * evaluation reads them — each parsed table, or, where its one-argument domain read
     * ({@code CdiscDomainResolver.cdiscDomainOf(table)}) differs from the two-argument read over
     * the scenario's Define ({@code cdiscDomainOf(table, resolver)}: a member without a usable
     * {@code DOMAIN} cell that the Define declares), a view over it declaring the Define's domain
     * ({@code CdiscDomainResolver.DECLARED_DOMAIN_KEY}) — the slot the study run sets in
     * {@code StudyValidationService.DomainAliases}. The parsed tables are never mutated (the rule
     * editor and the replays reuse them); without a Define the parsed tables are returned as they
     * are.
     *
     * @param tables
     *            the tables, in the scenario's order, parsed or viewed
     * @param resolver
     *            the scenario's resolver over them
     * @param define
     *            the Define provider the views declare from, or {@code null}
     */
    record DeclaredViews(List<OverlayDataTable> tables, DatasetResolver.WithInventory resolver,
            @Nullable MetadataProvider define)
    {

        /**
         * The table the run evaluates for {@code aPrimary}: the very object {@link #resolver}
         * resolves when {@code aPrimary} is one of the scenario's parsed tables (core compares the
         * evaluated table by identity), else {@code aPrimary}'s own view.
         *
         * @param aScenario
         *            the scenario these views were built from
         * @param aPrimary
         *            the primary handed in
         * @return the primary as the run reads it
         */
        OverlayDataTable viewOf(RuleTestScenario aScenario, OverlayDataTable aPrimary)
        {
            List<OverlayDataTable> parsed = aScenario.getDatasets();
            for (int i = 0; i < parsed.size(); i++)
            {
                if (parsed.get(i) == aPrimary)
                {
                    return tables.get(i);
                }
            }
            return define == null ? aPrimary
                    : declaredView(aPrimary,
                            DatasetResolver.WithInventory.withDeclaredDomains(resolver, define));
        }
    }

    /**
     * {@link DeclaredViews} of {@code aScenario} under {@code aDefine}.
     *
     * @param aScenario
     *            the scenario
     * @param aDefine
     *            its Define provider (the sidecar's or the inline double), or {@code null}
     * @return the views
     */
    static DeclaredViews declaredViews(RuleTestScenario aScenario,
            @Nullable MetadataProvider aDefine)
    {
        if (aDefine == null)
        {
            return new DeclaredViews(aScenario.getDatasets(), aScenario.resolver(), null);
        }
        DatasetResolver.WithInventory declaring = DatasetResolver.WithInventory
                .withDeclaredDomains(aScenario.resolver(), aDefine);
        List<OverlayDataTable> tables = new ArrayList<>();
        for (OverlayDataTable t : aScenario.getDatasets())
        {
            tables.add(declaredView(t, declaring));
        }
        return new DeclaredViews(List.copyOf(tables), ScenarioResolver.of(tables), aDefine);
    }


    /** {@code aTable}, or its view declaring the two-argument domain where the reads differ. */
    private static OverlayDataTable declaredView(OverlayDataTable aTable,
            DatasetResolver.WithInventory aDeclaring)
    {
        String placed = net.cumba.corej.core.metadata.CdiscDomainResolver.cdiscDomainOf(aTable,
                aDeclaring);
        if (placed.isBlank() || placed.equalsIgnoreCase(
                net.cumba.corej.core.metadata.CdiscDomainResolver.cdiscDomainOf(aTable)))
        {
            return aTable;
        }
        OverlayDataTable view = new OverlayDataTable(aTable);
        view.setTableMetaData(net.cumba.corej.core.metadata.CdiscDomainResolver.DECLARED_DOMAIN_KEY,
                placed.strip().toUpperCase(Locale.ROOT));
        return view;
    }


    /**
     * The column a run on {@code aPrimary} reads its findings' sequence from — the engine's own
     * definition ({@code RecordKeyResolver.sequenceColumn}) under the variable prefix the engine
     * derives from {@code aEngineDomain} — so a {@code SEQ} location pin names the column the
     * finding's {@code SEQ} came from ({@code PLAN-bugfix-split-member-row-identity} SRI-D12).
     *
     * @param aPrimary
     *            the primary dataset
     * @param aEngineDomain
     *            the domain code the engine is handed ({@link #engineDomainOf})
     * @return the sequence column, {@link ViolationLocationCheck.SequenceColumn#NONE} when it has
     *         none
     */
    public static ViolationLocationCheck.SequenceColumn sequenceColumnOf(OverlayDataTable aPrimary,
            @Nullable String aEngineDomain)
    {
        String column = net.cumba.corej.core.exec.RecordKeyResolver.sequenceColumn(
                aPrimary.getMetaData(), net.cumba.corej.core.exec.DatasetIdentity
                        .variableWildcardPrefix(aPrimary, aEngineDomain),
                aPrimary.getMetaData().getName());
        return column == null ? ViolationLocationCheck.SequenceColumn.NONE
                : new ViolationLocationCheck.SequenceColumn(column);
    }


    /** The {@code SCOPE} failure text for an out-of-scope primary, per declared verdict. */
    private static String scopeFailure(RuleTestScenario aScenario, String aScopeMismatch)
    {
        return switch (aScenario.getExpect())
        {
        case VIOLATION -> aScenario.getCoreId()
                + " expected a violation but the primary dataset is outside the rule's scope: "
                + aScopeMismatch;
        case NO_VIOLATION -> aScenario.getCoreId()
                + " declares expect=noViolation but the rule never runs on this dataset: "
                + aScopeMismatch + " — the scenario is not exercising the rule; declare"
                + " 'expect=skipped', which is what being out of scope means.";
        case EXECUTION_ERROR -> aScenario.getCoreId()
                + " declares expect=executionError but the rule never runs on this dataset: "
                + aScopeMismatch + " — the rule cannot error on data it is never given; declare"
                + " 'expect=skipped', or give the fixture a primary dataset the rule's scope"
                + " admits.";
        default -> aScenario.getCoreId() + " declares expect=" + aScenario.getExpect().token()
                + " but the rule never runs on this dataset: " + aScopeMismatch
                + " — declare 'expect=skipped', which is what being out of scope means.";
        };
    }


    /**
     * The verdict half: the scenario's declared execution state and its optional location
     * assertions, judged against an evaluation.
     *
     * @param aScenario
     *            the scenario
     * @param aEvaluation
     *            the evaluation
     * @param aPrimary
     *            the primary dataset (the location check reads it)
     * @return the judged run
     */
    public static ScenarioRunResult judge(RuleTestScenario aScenario,
            ScenarioEvaluation aEvaluation, OverlayDataTable aPrimary)
    {
        if (aEvaluation.stop() != null)
        {
            return stopped(aEvaluation.stop(), aEvaluation.scopeGate());
        }
        EvalOutcome outcome = aEvaluation.outcome();
        if (outcome == null && !aScenario.getAbsentDatasets().isEmpty())
        {
            return judgeAbsent(aScenario, aEvaluation);
        }
        if (outcome == null)
        {
            // out of scope with expect=skipped, the only expectation the gate accepts (C1):
            // passes without running — unless #expect-skip-reason pins another gate (REV-A M2)
            ExecutionVerdictCheck.Result reason = ExecutionVerdictCheck.skipReason(aScenario,
                    aEvaluation.scopeGate().mismatch());
            if (!reason.pass())
            {
                return new ScenarioRunResult(Outcome.FAIL, "VERDICT", reason.detail(),
                        aEvaluation.scopeGate(), null, List.of(),
                        SkipReason.of(SkipReason.Kind.SCOPE,
                                String.valueOf(aEvaluation.scopeGate().mismatch())),
                        reason, null);
            }
            return new ScenarioRunResult(Outcome.PASS, "OK",
                    "out of scope: " + aEvaluation.scopeGate().mismatch(), aEvaluation.scopeGate(),
                    null, List.of(), SkipReason.of(SkipReason.Kind.SCOPE,
                            String.valueOf(aEvaluation.scopeGate().mismatch())),
                    null, null);
        }
        SkipReason skip = outcome.executed() ? null
                : SkipReason.classify(String.valueOf(outcome.notExecutedReason()),
                        outcome.errored(), outcome.providerSkipCause());
        if (!aScenario.getAbsentDatasets().isEmpty())
        {
            // D-AR-8 / RV-EN-3: the scope did not stop the rule on the domain= dataset, so it ran
            // (or was skipped by its own gates) there — no absence record was taken, and an
            // expect=skipped would state a falsehood about that dataset. Never judged on whatever
            // the run's own skip text happens to contain (C10d).
            ExecutionVerdictCheck.Result inScope = new ExecutionVerdictCheck.Result(false,
                    aScenario.getCoreId() + ": " + ABSENT_IN_SCOPE + " — " + aScenario.getDomain()
                            + " is in the rule's scope, so the rule was not stopped there;"
                            + " give the scenario a domain= dataset the rule's scope excludes.");
            return new ScenarioRunResult(Outcome.FAIL, "VERDICT", inScope.detail(),
                    aEvaluation.scopeGate(), outcome, aEvaluation.results(), skip, inScope, null);
        }

        // #library-ref only: the store served the product (NO_STORE / PRODUCT_NOT_SERVED stopped
        // before judge) but not what the rule asked — SkipReason.storeUnservable(), the engine's
        // STORE_UNSERVABLE cause. PLAN-corej-engine-coverage-gaps EG-D3: that is a FAIL of the
        // verdict, naming the request and the pin. Until EG-D3 it ABORTED (REF_NOT_EXECUTED), a
        // JUnit SKIP: an unpinned scenario whose rule the store cannot serve passed CI while
        // exercising nothing (a silent-disarming path). Earlier narrowings kept: review F6 — a
        // scenario that DECLARES expect=skipped is asserted below, the skip being its contract;
        // PLAN-scenario-scope-gate-execution-error C6 — an ERRORED run is not unservable (its kind
        // is ERROR) and is judged below; PLAN-engine-limits-unowned EL-R1 — a rule SKIPPED by its
        // own Requirements, precondition, levels, an expansion or an input that resolved nothing
        // ran on data the store served, and ExecutionVerdictCheck below fails it naming the gate.
        if (aScenario.getExpect() != RuleTestScenario.Verdict.SKIPPED
                && aScenario.getLibraryRef() != null && skip != null && skip.storeUnservable())
        {
            ExecutionVerdictCheck.Result unserved = new ExecutionVerdictCheck.Result(false,
                    storeUnservableFailure(aScenario, aScenario.getLibraryRef(), skip));
            return new ScenarioRunResult(Outcome.FAIL, "VERDICT", unserved.detail(),
                    aEvaluation.scopeGate(), outcome, aEvaluation.results(), skip, unserved, null);
        }

        // Assert the observed EXECUTION STATE against the declared one before judging violations.
        // A SKIPPED / ERROR rule reports zero violations, so without this an `expect=noViolation`
        // scenario passes whether or not it exercised the rule at all — which is how a fixture
        // rots: tighten a rule's scope, or trim away the column that scope needs, and the scenario
        // keeps passing while testing nothing. `expect=skipped` is the positive form.
        // ⚠ notExecutedReason is `status + ": " + statusMessage`, so the engine's own status word
        // rides along in the detail. Deliberate: in a failure message that word is the first
        // thing the reader needs.
        ExecutionVerdictCheck.Result verdict = ExecutionVerdictCheck.verify(aScenario,
                new ExecutionVerdictCheck.Outcome(outcome.executed(), outcome.errored(),
                        outcome.violated(), outcome.totalCount(), outcome.notExecutedReason()));
        if (!verdict.pass())
        {
            return new ScenarioRunResult(Outcome.FAIL, "VERDICT", verdict.detail(),
                    aEvaluation.scopeGate(), outcome, aEvaluation.results(), skip, verdict, null);
        }

        // Optional location assertions (#expectViolationCount / #expectViolationAt); a no-op for
        // verdict-only scenarios. Violations are aggregated across wildcard expansions.
        ViolationLocationCheck.Result loc = ViolationLocationCheck.verify(aScenario,
                outcome.violations(), outcome.totalCount(), outcome.truncated(), aPrimary);
        if (!loc.pass())
        {
            return new ScenarioRunResult(Outcome.FAIL, "LOCATION", loc.detail(),
                    aEvaluation.scopeGate(), outcome, aEvaluation.results(), skip, verdict, loc);
        }
        return new ScenarioRunResult(Outcome.PASS, "OK", verdict.detail(), aEvaluation.scopeGate(),
                outcome, aEvaluation.results(), skip, verdict, loc);
    }


    /**
     * The {@code #absent} verdict ({@code PLAN-feature-engine-absent-dataset-record} D-AR-8,
     * EG-C5): judged on the engine's absence record alone, never on the {@code domain=} dataset's
     * scope text. PASS iff every {@code #absent} name has a record entry and the
     * {@code #expect-skip-reason} text occurs in each such entry's reason (the substring match of
     * {@link ExecutionVerdictCheck#skipReason}); the PASS carries {@link SkipReason.Kind#ABSENT}
     * with the matched reasons. A missing record (a stop path that computed none) is a FAIL, never
     * a PASS on the mismatch text.
     */
    private static ScenarioRunResult judgeAbsent(RuleTestScenario aScenario,
            ScenarioEvaluation aEvaluation)
    {
        ScopeGate gate = aEvaluation.scopeGate();
        SkipReason scopeSkip = SkipReason.of(SkipReason.Kind.SCOPE,
                String.valueOf(gate.mismatch()));
        List<ScopeAbsence.Entry> record = aEvaluation.absentRecord();
        if (record == null)
        {
            return absentFailure(aScenario.getCoreId() + ": " + ABSENT_NO_RECORD, gate, scopeSkip);
        }
        List<String> reasons = new ArrayList<>();
        for (String name : aScenario.getAbsentDatasets())
        {
            ScopeAbsence.Entry entry = null;
            for (ScopeAbsence.Entry e : record)
            {
                if (e.dataset().equalsIgnoreCase(name))
                {
                    entry = e;
                    break;
                }
            }
            if (entry == null)
            {
                return absentFailure(
                        aScenario.getCoreId() + ": #absent " + name + ": no record names " + name
                                + "; the record holds: " + recordDatasets(record),
                        gate, scopeSkip);
            }
            ExecutionVerdictCheck.Result reason = ExecutionVerdictCheck.skipReason(aScenario,
                    entry.reason());
            if (!reason.pass())
            {
                return new ScenarioRunResult(Outcome.FAIL, "VERDICT", reason.detail(), gate, null,
                        List.of(), scopeSkip, reason, null);
            }
            reasons.add(entry.reason());
        }
        String text = String.join("; ", reasons);
        return new ScenarioRunResult(Outcome.PASS, "OK", text, gate, null, List.of(),
                SkipReason.of(SkipReason.Kind.ABSENT, text), null, null);
    }


    private static ScenarioRunResult absentFailure(String aDetail, ScopeGate aGate,
            SkipReason aSkip)
    {
        ExecutionVerdictCheck.Result failed = new ExecutionVerdictCheck.Result(false, aDetail);
        return new ScenarioRunResult(Outcome.FAIL, "VERDICT", aDetail, aGate, null, List.of(),
                aSkip, failed, null);
    }


    /** The record's datasets for a failure message, or {@code nothing}. */
    private static String recordDatasets(List<ScopeAbsence.Entry> aRecord)
    {
        if (aRecord.isEmpty())
        {
            return "nothing";
        }
        List<String> names = new ArrayList<>(aRecord.size());
        for (ScopeAbsence.Entry e : aRecord)
        {
            names.add(e.dataset());
        }
        return String.join(", ", names);
    }


    /**
     * The {@code VERDICT} failure of a {@code #library-ref} scenario whose rule was skipped with
     * the engine's {@code STORE_UNSERVABLE} cause (EG-D3): what the scenario declared, the product
     * the store does serve, the engine's words for the request left without an answer, and the pin
     * — {@code expect=skipped} with an {@code #expect-skip-reason} the engine's reason contains.
     * Worded neutrally: the cause also covers a request the scenario's own {@code ct=} or
     * {@code product=} leave unanswered, not only a store that lacks the content (member review
     * RV-O22-M-A LOW-4); the model walks' data-driven skips (no parent dataset, a dataset no class
     * places) carry {@code INPUT_UNRESOLVED} and are judged instead.
     */
    private static String storeUnservableFailure(RuleTestScenario aScenario, LibraryRef aRef,
            SkipReason aSkip)
    {
        String request = aSkip.text();
        String pin = request;
        for (String prefix : List.of("SKIPPED: ", "Rule skipped — "))
        {
            if (pin.startsWith(prefix))
            {
                pin = pin.substring(prefix.length());
            }
        }
        return aScenario.getCoreId() + " declares expect=" + aScenario.getExpect().token()
                + " but the rule never executed: a library request was answered with nothing"
                + " usable while the metadata store serves " + aRef.getStandard() + " "
                + aRef.effectiveVersion()
                + (aRef.getCtPackages().isEmpty() ? ""
                        : " (ct=" + String.join(",", aRef.getCtPackages()) + ")")
                + ": " + request
                + " — the scenario is not exercising the rule. If the skip is right (the store"
                + " lacks what was asked, or the scenario's data leaves the request without an"
                + " answer), pin it: declare 'expect=skipped' with #expect-skip-reason \"" + pin
                + "\"; otherwise give the scenario a #library-ref (ct=, product=) or data under"
                + " which the request is answered.";
    }


    private static ScenarioRunResult stopped(Stop aStop, ScopeGate aGate)
    {
        return new ScenarioRunResult(aStop.outcome(), aStop.code(), aStop.detail(), aGate, null,
                List.of(), null, null, null);
    }

    // ---- the library axis -------------------------------------------------------------------

    /**
     * The library provider a scenario runs with, or why the run must stop.
     *
     * @param provider
     *            the inline provider (possibly {@code null}), or the store-backed one
     * @param stop
     *            the stop, or {@code null}
     */
    public record LibraryResolution(@Nullable MetadataProvider provider, @Nullable Stop stop)
    {
    }

    /**
     * Resolve the {@link MetadataProvider} for a scenario, with the host's packaging-declared
     * companion products wrapped into an ADaM ref's provider
     * ({@link ScenarioLibraryResolver#resolve(LibraryRef, StoreMetadataProviderFactory, CompanionProducts)},
     * {@code PLAN-corej-engine-followups-0e} D11).
     *
     * <ul>
     * <li>Non-ref scenario → the inline provider (possibly {@code null}); unchanged behaviour.</li>
     * <li>{@code #library-ref} scenario → a real provider over our unified metadata store. The run
     * is <em>aborted</em> when there is no store, the store is unreadable, or it does not serve the
     * referenced product. It <b>fails</b> when the configured store is of another format version,
     * and when the ref pins a {@code ct=} package the store does not hold — the resolver would
     * substitute an empty package and a scenario could pass against no terms at all. The product is
     * checked <em>before</em> the pinned CT, so a store that lacks the product aborts rather than
     * fails (README-CDT, skip gate 1; LAC review round 2, L-4).</li>
     * </ul>
     *
     * @param aScenario
     *            the scenario
     * @param aStore
     *            the host's store availability
     * @param aCompanions
     *            the host's companion products, or {@code null}
     * @return the resolution
     */
    public static LibraryResolution resolveLibrary(RuleTestScenario aScenario,
            RunEnvironment.StoreAvailability aStore, @Nullable CompanionProducts aCompanions)
    {
        LibraryRef ref = aScenario.getLibraryRef();
        if (ref == null)
        {
            return new LibraryResolution(aScenario.getLibrary(), null);
        }
        StoreMetadataProviderFactory storeFactory = aStore.factory();
        // G-350 (ENG-D26): a scenario's #codetable lines replace the store's codetable part
        StoreMetadataProviderFactory factory = storeFactory == null
                || aScenario.getCodetables().isEmpty() ? storeFactory
                        : storeFactory.withCodetables(
                                ScenarioCodetables.toPart(aScenario.getCodetables()));
        if (aStore.fatal())
        {
            return new LibraryResolution(null, new Stop(Outcome.FAIL, "STORE",
                    aStore.unavailableReason() + " — failing " + aScenario.getCoreId()));
        }
        if (factory == null)
        {
            return new LibraryResolution(null, new Stop(Outcome.ABORTED, "NO_STORE",
                    aStore.unavailableReason() + " — skipping " + aScenario.getCoreId()));
        }
        if (!ref.getProducts().isEmpty())
        {
            // PLAN-feature-cdt-multi-product-library-ref T3: the primary first (when both are
            // unserved the stop names the root cause), then every extra in order — an unserved
            // extra would otherwise empty forAdam and the stop below would name the primary
            if (!factory.servesProduct(
                    MetadataProductKeys.standardsKey(ref.getStandard(), ref.effectiveVersion())))
            {
                return new LibraryResolution(null, primaryNotServed(aScenario, ref, aStore));
            }
            for (String product : ref.getProducts())
            {
                if (!factory.servesProduct("standards/" + product))
                {
                    return new LibraryResolution(null, new Stop(Outcome.ABORTED,
                            "PRODUCT_NOT_SERVED",
                            aStore.origin() + " does not serve declared product " + product
                                    + " (product= of the scenario's #library-ref) — skipping "
                                    + aScenario.getCoreId()));
                }
            }
        }
        Optional<MetadataProvider> resolved = ScenarioLibraryResolver.resolve(ref, factory,
                aCompanions);
        if (resolved.isEmpty())
        {
            return new LibraryResolution(null, primaryNotServed(aScenario, ref, aStore));
        }
        for (String id : ref.getCtPackages())
        {
            Presence presence = factory.presence(id);
            if (presence != Presence.PRESENT)
            {
                return new LibraryResolution(null, new Stop(Outcome.FAIL, "CT_PACKAGE",
                        aScenario.getCoreId() + " pins ct=" + id + " but " + aStore.origin()
                                + " answers " + presence + " for it — the rule would run against"
                                + " an empty package and could pass vacuously. Re-seed the store"
                                + " or re-pin the scenario."));
            }
        }
        return new LibraryResolution(resolved.get(), null);
    }


    /** The stop for a {@code #library-ref} whose primary product the store does not serve. */
    private static Stop primaryNotServed(RuleTestScenario aScenario, LibraryRef aRef,
            RunEnvironment.StoreAvailability aStore)
    {
        return new Stop(Outcome.ABORTED, "PRODUCT_NOT_SERVED",
                aStore.origin() + " does not serve " + aRef.getStandard() + " "
                        + aRef.effectiveVersion() + " (product not in the store) — skipping "
                        + aScenario.getCoreId());
    }

    // ---- execution ----------------------------------------------------------------------------


    /**
     * Evaluates a rule against the scenario's primary dataset. {@code wildcards} template rules are
     * expanded against the present columns ({@link WildcardExpander}) and every concrete expansion
     * is executed; results aggregate across expansions.
     *
     * @param aRule
     *            the rule
     * @param aPrimary
     *            the primary dataset
     * @param aResolver
     *            the scenario's dataset resolver
     * @param aDomain
     *            the dataset's CDISC domain code as the product computes it
     *            ({@link #engineDomainOf}, LibraryValidator), not the file name: the {@code --}
     *            prefix and the wildcard expansion read it
     * @param aLibrary
     *            the library provider, or {@code null}
     * @param aDefine
     *            the define provider, or {@code null}
     * @param aDictionaries
     *            the dictionary provider, or {@code null}
     * @param aVlm
     *            the VLM resolver, or {@code null}
     * @param aRunLevel
     *            the scenario's {@code #runLevel}, or {@code null} for the engine default
     * @param aReportedDatasets
     *            the scenario's {@code #reported-absent} datasets (upper case), the run's
     *            presence-rule coverage as RuleRunner takes it; empty when it declares none
     * @param aObserver
     *            the observer, or {@code null}
     * @param aResults
     *            receives every engine result
     * @return the folded outcome
     */
    public static EvalOutcome evaluate(Rule aRule, OverlayDataTable aPrimary,
            DatasetResolver.WithInventory aResolver, String aDomain,
            @Nullable MetadataProvider aLibrary, @Nullable MetadataProvider aDefine,
            @Nullable RuntimeDictionaryProvider aDictionaries, @Nullable VlmResolver aVlm,
            @Nullable Severity aRunLevel, Set<String> aReportedDatasets,
            @Nullable ExecutionObserver aObserver, List<RuleExecutionResult> aResults)
    {
        return evaluate(aRule, aPrimary, aResolver, aDomain, aLibrary, aDefine, aDictionaries, aVlm,
                aRunLevel, aReportedDatasets, aObserver, aResults,
                net.cumba.corej.core.expr.eval.CollectedDateTokens.DEFAULT);
    }


    /**
     * {@link #evaluate(Rule, OverlayDataTable, DatasetResolver.WithInventory, String, MetadataProvider, MetadataProvider, RuntimeDictionaryProvider, VlmResolver, Severity, Set, ExecutionObserver, List)}
     * on a run that declares {@code aCollectedDates} — the scenario's {@code #collected-dates}
     * ({@code PLAN-corej-engine-pack-l-gaps} P10b, G-511), handed to the engine exactly as a
     * production run hands it ({@code StudyValidationParams}).
     *
     * @param aRule
     *            the rule
     * @param aPrimary
     *            the primary dataset
     * @param aResolver
     *            the scenario's dataset resolver
     * @param aDomain
     *            the dataset's CDISC domain code as the product computes it
     *            ({@link #engineDomainOf}, LibraryValidator), not the file name: the {@code --}
     *            prefix and the wildcard expansion read it
     * @param aLibrary
     *            the library provider, or {@code null}
     * @param aDefine
     *            the define provider, or {@code null}
     * @param aDictionaries
     *            the dictionary provider, or {@code null}
     * @param aVlm
     *            the VLM resolver, or {@code null}
     * @param aRunLevel
     *            the scenario's {@code #runLevel}, or {@code null} for the engine default
     * @param aReportedDatasets
     *            the scenario's {@code #reported-absent} datasets (upper case)
     * @param aObserver
     *            the observer, or {@code null}
     * @param aResults
     *            receives every engine result
     * @param aCollectedDates
     *            the run's collected-date convention ({@code CollectedDateTokens.DEFAULT} when the
     *            scenario declares none)
     * @return the folded outcome
     */
    public static EvalOutcome evaluate(Rule aRule, OverlayDataTable aPrimary,
            DatasetResolver.WithInventory aResolver, String aDomain,
            @Nullable MetadataProvider aLibrary, @Nullable MetadataProvider aDefine,
            @Nullable RuntimeDictionaryProvider aDictionaries, @Nullable VlmResolver aVlm,
            @Nullable Severity aRunLevel, Set<String> aReportedDatasets,
            @Nullable ExecutionObserver aObserver, List<RuleExecutionResult> aResults,
            net.cumba.corej.core.expr.eval.CollectedDateTokens aCollectedDates)
    {
        // nativeEval=true runs the native expression engine — the engine production uses
        // (StudyValidationParams / LibraryValidator both default nativeEval=true; the legacy
        // engine has been removed). Mirrors AbstractSdtmRuleTest.execute.
        // Fix #147: the three-arg entry point, so a declared-token `Expansion:` template expands
        // here exactly as it does in DatasetRuleResolver. With the two-arg form an
        // Expansion-bearing rule falls through as NotApplicable and the scenario silently executes
        // the TEMPLATE — testing a column literally named '&VAR&', which no fixture can have.
        TokenExpander.Context expansionContext = new TokenExpander.Context(
                ScopeVariableSource.of(aResolver, aPrimary), aLibrary, aDomain);
        // SRI-D12 (CL-P64 LOW-1): computed once, for both executing yields, so neither can drop
        // the column the run read
        ViolationLocationCheck.SequenceColumn sequenceColumn = sequenceColumnOf(aPrimary, aDomain);
        return switch (WildcardExpander.tryExpand(aRule, aPrimary.getMetaData(), expansionContext))
        {
        case WildcardExpander.ExpansionResult.NotApplicable _ ->
        {
            RuleExecutionResult r = execute(aRule, aPrimary, aResolver, aDomain, aLibrary, aDefine,
                    aDictionaries, aVlm, aRunLevel, aReportedDatasets, aObserver, aCollectedDates);
            aResults.add(r);
            // R5 (owner 2026-10-22): an errored run's error carrier (`__error__`) is no violation
            // and is not counted — the run is reported as errored
            List<Violation> v = r.isError() || r.getViolations() == null ? List.of()
                    : r.getViolations();
            boolean ran = !(r.isSkipped() || r.isError());
            yield new EvalOutcome(!r.isError() && r.hasViolations(), ran, r.isError(), v,
                    r.isError() ? 0 : r.getViolationCount(), !r.isError() && r.isTruncated(),
                    ran ? null : r.getStatus() + ": " + r.getStatusMessage(),
                    ran ? null : r.getProviderSkipCause(), sequenceColumn);
        }
        // No matching column: the rule does not apply to this fixture, so nothing was exercised.
        // Reported as not-executed so an expect=noViolation scenario cannot pass vacuously when
        // its fixture lost every wildcard-matching column — declare expect=skipped if the
        // non-applicability IS the contract under test (same discipline as the scope gate).
        // Fix #147 — carry the expander's own reason through. A declared-token template states
        // exactly why it could not bind ("dataset 'ADSL' is not among the loaded datasets"),
        // and that sentence is the whole point of the mechanism: never a silent zero-expansion.
        case WildcardExpander.ExpansionResult.NoMatch(String reason) -> new EvalOutcome(false,
                false, false, List.of(), 0, false, "SKIPPED: " + reason);
        // A partially dropped expansion (a token surviving substitution, a join key the fixture
        // lacks) is the resolver's audit concern; the scenario runner executes what survived.
        case WildcardExpander.ExpansionResult.Expanded(List<Rule> concrete, _) ->
        {
            boolean violated = false;
            boolean executed = false;
            boolean errored = false;
            String notExecuted = null;
            net.cumba.corej.core.exec.ProviderSkipCause notExecutedCause = null;
            List<Violation> all = new ArrayList<>();
            long total = 0;
            boolean truncated = false;
            for (Rule r : concrete)
            {
                RuleExecutionResult res = execute(r, aPrimary, aResolver, aDomain, aLibrary,
                        aDefine, aDictionaries, aVlm, aRunLevel, aReportedDatasets, aObserver,
                        aCollectedDates);
                aResults.add(res);
                if (!(res.isSkipped() || res.isError()))
                {
                    executed = true;
                }
                else
                {
                    // Any errored expansion taints the set: expect=skipped must not be satisfied
                    // by a rule that is broken for some tuples (review F1).
                    errored |= res.isError();
                    if (notExecuted == null)
                    {
                        // First non-executing expansion explains the set when NONE executes.
                        notExecuted = res.getStatus() + ": " + res.getStatusMessage();
                        notExecutedCause = res.getProviderSkipCause();
                    }
                }
                if (res.isError())
                {
                    // R5 (owner 2026-10-22): an errored expansion's error carrier is no violation
                    // of the set, nor counted in its total — a set whose every expansion errored
                    // is not violated, it is reported as errored
                    continue;
                }
                if (res.hasViolations())
                {
                    violated = true;
                }
                if (res.getViolations() != null)
                {
                    all.addAll(res.getViolations());
                }
                total += res.getViolationCount();
                truncated |= res.isTruncated();
            }
            yield new EvalOutcome(violated, executed, errored, all, total, truncated,
                    executed ? null : notExecuted, executed ? null : notExecutedCause,
                    sequenceColumn);
        }
        };
    }


    private static RuleExecutionResult execute(Rule aRule, OverlayDataTable aPrimary,
            DatasetResolver.WithInventory aResolver, String aDomain,
            @Nullable MetadataProvider aLibrary, @Nullable MetadataProvider aDefine,
            @Nullable RuntimeDictionaryProvider aDictionaries, @Nullable VlmResolver aVlm,
            @Nullable Severity aRunLevel, Set<String> aReportedDatasets,
            @Nullable ExecutionObserver aObserver,
            net.cumba.corej.core.expr.eval.CollectedDateTokens aCollectedDates)
    {
        // Plan C §3.4: the scenario's `#runLevel`, or the engine default (Warning) when it
        // declares none — so every scenario in this suite that says nothing is a
        // default-threshold baseline, exactly as it was before per-level Checks existed.
        // The scenario's `#library standard=` (or `#library-ref`) is the run standard its SUPP--
        // and RELREC merges are read under (PLAN-merged-evaluation-table T2 fold, H1): a
        // throwaway per-execution JoinCache carries it, exactly as LibraryValidator's per-dataset
        // cache carries the derived run standard. An undeclared library ("test") stays UNKNOWN,
        // the POOLID inference.
        // PLAN-engine-tig-standard-runs X-39: a TIG provider reads as its leg's family (its
        // version carries the leg), exactly as StudyValidationService.mergeStandardOf; any other
        // library by name and version (TigLegs.mergeStandardOf): a SENDIG 3.0 library is
        // SEND_3_0, whose RELREC relates subject rows only within one USUBJID (EG-CG-W5R-1)
        JoinCache joinCache = new JoinCache(null,
                aLibrary != null ? TigLegs.mergeStandardOf(aLibrary.getStandard(),
                        aLibrary.getVersion(), TigLegs.legOf(aLibrary.getVersion()))
                        : MergeStandard.UNKNOWN);
        // J-a fold R3 LOW: the cross-standard dataset names come from the resolved provider,
        // exactly as StudyValidationService derives them for a production run (Fix #218) — a
        // companion-wrapped ADaM scenario then SKIPs a rule whose whole Check depends on an SDTM
        // dataset it did not supply, rather than passing it; without a companion the set is empty,
        // as it was. Integer.MAX_VALUE: the scenario runner runs uncapped on purpose, so
        // EvalOutcome.truncated is always false from this runner — the field and
        // ViolationLocationCheck's truncation refusal serve callers that hand in a capped
        // RuleExecutionResult (DC-cj-2, kept by precedent CL-Q1)
        // PLAN-corej-engine-pack-l-gaps P10b (G-511): the scenario's #collected-dates reaches the
        // engine through the same parameter a production run's StudyValidationParams fills; the
        // define presence is the one the shorter overload derived
        RuleExecutionResult result = RuleRunner.execute(aRule, aPrimary, aResolver, aDomain,
                aLibrary, joinCache, aDefine, Integer.MAX_VALUE, null, aDictionaries, aVlm,
                aDefine != null ? net.cumba.corej.core.exec.DefinePresence.PARSED
                        : net.cumba.corej.core.exec.DefinePresence.ABSENT,
                aReportedDatasets,
                net.cumba.corej.core.run.StudyValidationService.crossStandardDatasets(aLibrary),
                EngineLimits.resolveSeverityThreshold(aRunLevel), null, aCollectedDates,
                ScenarioDeclaredScopeProvider.datasetClass(aPrimary, aLibrary, aResolver));
        if (aObserver != null)
        {
            // PLAN-output-variable-null-key-provenance §2.1: the corpus's finding-map null guard
            // judges every scenario execution here, and counts it.
            aObserver.afterExecution(
                    "scenario " + aDomain + " / " + aPrimary.getMetaData().getName(), aRule,
                    result);
        }
        return result;
    }


    /** The scenario's declared collected-date convention, or the house one (P10b). */
    private static net.cumba.corej.core.expr.eval.CollectedDateTokens collectedDates(
            RuleTestScenario aScenario)
    {
        net.cumba.corej.core.expr.eval.CollectedDateTokens declared = aScenario.getCollectedDates();
        return declared != null ? declared
                : net.cumba.corej.core.expr.eval.CollectedDateTokens.DEFAULT;
    }

    // ---- sidecars and dictionaries -------------------------------------------------------


    /**
     * Parse a {@code #define-xml} sidecar, resolved against the scenario file's directory. A
     * refusal of the resolver passes through in its own words (why, tree-relative); a sidecar that
     * resolves but does not parse is named by its payload, never by an absolute path (pack-2 review
     * 8a-B L5).
     */
    private static OdmDefineXMLProvider parseDefineXml(@Nullable Path aScenarioFile,
            String aRelative, @Nullable SidecarResolver aSidecars)
        throws IOException
    {
        if (aScenarioFile == null || aSidecars == null)
        {
            throw new IOException("#define-xml " + aRelative
                    + " cannot be resolved: the scenario has no file or no sidecar tree");
        }
        InputStream opened = aSidecars.open(aScenarioFile, aRelative);
        try (InputStream in = opened)
        {
            return new OdmDefineXMLProvider(new DefineXmlParser().parse(in));
        }
        catch (IOException | RuntimeException e)
        {
            throw new IOException("could not parse #define-xml sidecar " + aRelative + ": "
                    + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), e);
        }
    }


    private static @Nullable RuntimeDictionaryProvider resolveDictionaries(
            RuleTestScenario aScenario, @Nullable Path aDictionariesDir)
    {
        if (aScenario.getDictionaries() == null)
        {
            return null;
        }
        // Parser guarantees the only accepted value is "dummy".
        if (aDictionariesDir == null)
        {
            throw new IllegalStateException("the scenario names #dictionaries "
                    + aScenario.getDictionaries() + " but this run has no dictionary bundle");
        }
        return DICTIONARIES.computeIfAbsent(aDictionariesDir, dir ->
        {
            try
            {
                return RuntimeDictionaryProvider.loadDirectory(dir);
            }
            catch (IOException e)
            {
                throw new UncheckedIOException(
                        "could not load the dummy dictionaries from " + dir.getFileName(), e);
            }
        });
    }

}
