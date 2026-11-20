package net.cumba.corej.ruletest.cdt.ruletest;

import java.util.List;
import java.util.Locale;

import lombok.Builder;
import lombok.Singular;
import lombok.Value;

import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.datatable.view.OverlayDataTable;
import org.jspecify.annotations.Nullable;

/**
 * In-memory representation of an extended-CDT rule-test scenario file: the {@code #!RuleTest}
 * prelude plus one or more CDT dataset blocks.
 *
 * <p>
 * A scenario is fully self-contained — the {@link #resolver()} it yields sees exactly the datasets
 * declared in the file and nothing else (no fall-through to a shared study).
 * </p>
 */
@Value
@Builder(toBuilder = true)
public class RuleTestScenario
{

    /** Rule identifier from {@code #test}, e.g. {@code "CDISC-CG0040"}. */
    String coreId;

    /** Expected verdict: {@link Verdict#VIOLATION} or {@link Verdict#NO_VIOLATION}. */
    Verdict expect;

    /**
     * Domain prefix, e.g. {@code "AE"}. Must match the name of exactly one dataset in
     * {@link #getDatasets()} (case-insensitive).
     */
    String domain;

    /** Human-readable description from {@code #note}, or {@code null}. */
    @Nullable
    String note;

    /** Declared datasets in file order. Contains at least one entry. */
    @Singular
    List<OverlayDataTable> datasets;

    /**
     * Total number of violations the rule is expected to emit, from a {@code #expectViolationCount}
     * directive, or {@code null} when the directive is absent (verdict-only scenario). When both
     * this and {@link #expectedViolations} are present the parser enforces that they agree.
     */
    @Nullable
    Integer expectViolationCount;

    /**
     * One entry per {@code #expectViolationAt} directive line, in file order; possibly empty. Each
     * pins one location the rule must fire on. When non-empty the match is <em>exact</em>: the set
     * of fired locations must equal this set (no missing, no extra).
     */
    @Singular
    List<ExpectedViolation> expectedViolations;

    /** Source label used for error messages (filename / resource path). */
    String source;

    /**
     * Inline Library provider declared via one or more {@code #library} directives, or {@code null}
     * if the scenario doesn't use Library-dependent operations.
     */
    @Nullable
    MapBackedLibraryMetadataProvider library;

    /**
     * Declarative real-Library reference from a {@code #library-ref} directive, or {@code null}
     * when the scenario uses inline metadata / no Library at all. Mutually exclusive with
     * {@link #library} (the parser rejects scenarios that declare both).
     */
    @Nullable
    LibraryRef libraryRef;

    /**
     * The {@code #codetable} lines ({@code PLAN-corej-engine-sdtm-increment-gaps} G-350, ENG-D26),
     * in file order: the scenario-local codetable part the store-backed provider answers from
     * ({@link ScenarioCodetables#toPart}). Empty without a {@code #codetable} line; only with a
     * {@link #libraryRef}.
     */
    @Singular("codetableLine")
    List<ScenarioCodetables.Line> codetables;

    /**
     * Inline Define-XML provider declared via one or more {@code #define} / {@code #define-include}
     * directives, or {@code null} if the scenario doesn't compare against define metadata. Same
     * grammar and backing double as {@link #library}, serving the {@code define_*} operand level;
     * combines freely with any library channel so a scenario can assert each axis (data-library,
     * data-define, define-library) independently.
     */
    @Nullable
    MapBackedLibraryMetadataProvider define;

    /**
     * Relative path (resolved against the scenario file's directory) of a real Define-XML sidecar
     * declared via {@code #define-xml <file>}, or {@code null}. The scenario runner parses the
     * sidecar and wires <em>both</em> the define-metadata provider and the per-record VLM resolver
     * from it — the production Define-XML path in miniature, serving the {@code define_*} and
     * {@code define_vlm_*} accessors alike. Mutually exclusive with the synthetic {@code #define} /
     * {@code #define-include} channel (the parser rejects a blend).
     */
    @Nullable
    String defineXml;

    /**
     * Value of the {@code #dictionaries} directive, or {@code null} when the scenario does not use
     * external dictionaries. The only accepted value today is {@code "dummy"} — the checked-in
     * dummy dictionary bundle (the engine core module's {@code dictionaries}); the scenario runner
     * resolves it to a {@code RuntimeDictionaryProvider} and hands it to the engine. Without the
     * directive no provider is supplied, so a dictionary-dependent rule SKIPs — for the declared
     * ({@code $}-ref) form every shipped rule uses, via {@code RuleRunner}'s eager dictionary arm
     * ({@code Fix #268}); for an inlined call, via its injected {@code dictionary_available} gate.
     */
    @Nullable
    String dictionaries;

    /**
     * The scenario's <b>run severity threshold</b> from a {@code #runLevel} directive, or
     * {@code null} when the scenario declares none — in which case it runs at the engine default,
     * {@code Warning} (Plan C &#167;3.4, ruling 4).
     *
     * <p>
     * The weakest check level the scenario evaluates: a rule's declared levels below it are not
     * evaluated at all, and a rule whose every declared level is below it reports {@code SKIPPED}
     * with a stated reason rather than passing silently. The {@code .cdt} face of the CLI's
     * {@code --severity-level} and the REST {@code CheckRunRequest.severityThreshold}.
     * </p>
     */
    net.cumba.datatable.report.@Nullable Severity runLevel;

    /**
     * The run's {@code CT Packages} field for a <b>run-level</b> CT-selection scenario, from a
     * {@code #ct-packages} directive (define-ct plan P6), or {@code null} when the directive is
     * absent — which means a BLANK field (§4.4 rows 1–3), not "unspecified". Ignored by the
     * rule-level corpus runner; consumed by the run-level scenario runner
     * ({@code CtSelectionScenarioTest}), which passes it as the run's
     * {@code controlledTerminologyPackages}.
     */
    @Nullable
    List<String> ctPackages;

    /**
     * The CT packages the run's metadata store holds, from a {@code #ct-available} directive — the
     * §4.4 availability axis. Empty for {@code #ct-available none} (a store holding no CT package
     * at all); {@code null} when the directive is absent, in which case the run-level runner seeds
     * every package the scenario references (field and declaration alike), so only a scenario that
     * pins availability exercises the missing-package rows.
     */
    @Nullable
    List<String> ctAvailable;

    /**
     * Expected run-abort message substring from {@code #expect-abort} (§4.4 rows 3 and 5), or
     * {@code null} when the run must complete. When present the {@code #test} verdict is not
     * evaluated — the run aborts before any rule executes — and the parser therefore requires it to
     * be spelled {@code expect=skipped}, the honest reading of "this rule did not run".
     */
    @Nullable
    String expectAbort;

    /**
     * Expected substring of the run-level {@code CT_Declaration_Mismatch} note (§4.2) from
     * {@code #expect-ct-mismatch}; {@code null} asserts the completed run carries NO note. Not
     * meaningful together with {@code #expect-abort} (an aborted run has no report) — the parser
     * rejects the combination.
     */
    @Nullable
    String expectCtMismatch;

    /**
     * The metadata product a <b>run-level</b> CT-selection scenario runs on, from a
     * {@code #run-product} directive (PLAN-ct-packages-default-and-ts-source C11) — e.g.
     * {@code sendig/3-1-1}, {@code adam/adamig-1-3}, {@code tig/1-0/sdtm}, canonical (no
     * {@code standards/} prefix, lower-case); {@code null} when absent, which means
     * {@code sdtmig/3-4}. The run-level runner ({@code CtSelectionScenarioTest}) takes the run's
     * metadata product, its rule package and its store product from it, so the run's standard — and
     * with it the CT roots it consumes and the Trial Summary family it reads — follows the
     * scenario. Ignored by the rule-level corpus runner.
     */
    @Nullable
    String runProduct;

    /**
     * The run's use case, from a {@code #use-case <CODE>} directive
     * ({@code PLAN-engine-tig-standard-runs} TX-D9) — the {@code .cdt} face of the CLI's
     * {@code -uc} / {@code --use-case}, the REST request's {@code useCase} and the data browser's
     * TIG Use Case field. A rule whose {@code Scope.Use_Case} names only other codes is out of the
     * run's scope, judged FIRST as production judges it
     * ({@code ScopeMatcher.describeUseCaseMismatch} in
     * {@code DatasetRuleResolver.describeScopeSkip}), so {@code #expect-skip-reason} pins the
     * Use_Case reason. {@code null} when the directive is absent: the run names no use case and
     * every rule applies, as before the directive existed.
     */
    @Nullable
    String useCase;

    /**
     * The study's collected-date convention the scenario's run declares, from a
     * {@code #collected-dates} directive ({@code PLAN-corej-engine-pack-l-gaps} P10b, G-511, EP-Q1
     * (a)) — the {@code .cdt} face of the CLI's {@code --date-month-names} / {@code --date-layout}
     * / {@code --date-unknown-token}, the REST request's {@code collectedDates} and the data
     * browser's coreJ check fields; all set the same {@code CollectedDateTokens}. {@code null} when
     * the directive is absent: the run declares none, as any run that declares nothing, and reads
     * the house convention ({@code CollectedDateTokens.DEFAULT}). So every scenario that says
     * nothing is an undeclared run, and this directive cannot move one silently.
     */
    net.cumba.corej.core.expr.eval.@Nullable CollectedDateTokens collectedDates;

    /**
     * Expected substring of the engine's own error message from {@code #expect-execution-error}, or
     * {@code null} when the scenario asserts only <em>that</em> the rule errored. Meaningful only
     * with {@link Verdict#EXECUTION_ERROR}; the parser rejects it on any other verdict.
     *
     * <p>
     * Matched with a case-sensitive {@link String#contains}: an error message is a sentence the
     * engine is free to reword at the edges, so pinning it whole would make every message
     * improvement a corpus-wide edit, while pinning nothing would let an unrelated failure (an NPE,
     * a missing dataset) satisfy a scenario written to prove a <em>type mismatch</em> errors. A
     * substring is the smallest thing that tells those two apart.
     * </p>
     */
    @Nullable
    String expectErrorMessage;

    /**
     * Expected substring of the engine's own reason for not running the rule, from
     * {@code #expect-skip-reason} (review REV-A M2), or {@code null} when the scenario asserts only
     * <em>that</em> the rule was skipped. Meaningful only with {@link Verdict#SKIPPED} and not with
     * {@code #expect-abort} (an aborted run reaches no rule); the parser rejects it otherwise.
     * Matched with a case-sensitive {@link String#contains} against the status the scenario runner
     * reports ({@code "SKIPPED: Rule skipped — …"}), or the scope gate's mismatch when the rule was
     * out of scope — so a skip contract pins WHICH gate fired (e.g. the codetable arm), not only
     * that one did.
     */
    @Nullable
    String expectSkipReason;

    /**
     * The datasets the scenario declares <b>absent and reported</b>, from a
     * {@code #reported-absent DS [DS ...]} directive — upper-cased, in file order; empty when the
     * directive is absent. The rule-level runner passes them to the engine as the run's
     * {@code reportedDatasets} ({@code Fix #222}): in production that set is derived from the run's
     * rule list ({@code AbsentDatasetSkip.reportedDatasets} — a rule whose whole Check is a bare
     * {@code not ds_exists("D")} reports D's absence), and a rule reading a listed dataset that is
     * not supplied is silenced ({@code SKIPPED}, or its reading branch dropped) instead of
     * flooding. A scenario runs one rule, so it states the presence rule's coverage here instead —
     * and it may state only a coverage a run has: every listed name must be one a bare presence
     * rule of the rule's package reports. The harness cannot see the package, so the host checks
     * that with {@link ReportedAbsentCoverage} (the corpus factories over the scenario's family
     * package, the rule editor over the packages the authored rule's {@code Standards} name). The
     * parser rejects a name the scenario supplies — exactly, or as a split domain or supplemental
     * family ({@code ds_exists} is true for it, so the engine never treats it as absent): the
     * directive says the dataset is absent. Ignored by the run-level CT-selection runner, which
     * derives the coverage from its rule package as production does.
     */
    @Singular("reportedAbsentDataset")
    List<String> reportedAbsent;

    /**
     * The datasets the scenario asserts the rule's scope names and the study lacks, from an
     * {@code #absent DS [DS ...]} directive ({@code PLAN-feature-engine-absent-dataset-record}
     * D-AR-8) — upper-cased, in file order; empty when the directive is absent. The scenario is
     * judged on the engine's own record ({@code net.cumba.corej.core.exec.ScopeAbsence}), never on
     * the {@code domain=} dataset's scope text: it passes only when every name has a record entry
     * whose reason contains the {@code #expect-skip-reason} text. The parser requires
     * {@code expect=skipped} with {@code #expect-skip-reason} and rejects a name the file holds as
     * a dataset block.
     */
    @Singular("absentDataset")
    List<String> absentDatasets;

    /**
     * The dataset whose name equals {@code getDomain()} (case-insensitive).
     *
     * @return the primary table, or {@code null} if the domain does not match any declared dataset
     *         (the parser should already reject that case at load time).
     */
    public @Nullable OverlayDataTable primaryTable()
    {
        if (domain == null)
        {
            return null;
        }
        for (OverlayDataTable t : datasets)
        {
            String name = t.getMetaData().getName();
            if (name != null && name.equalsIgnoreCase(domain))
            {
                return t;
            }
        }
        return null;
    }


    /**
     * Resolver built from {@code getDatasets()}, keyed by dataset name (uppercase). Unrelated
     * domain references resolve to {@code null}; the inventory reports exactly the declared dataset
     * names.
     */
    public DatasetResolver.WithInventory resolver()
    {
        return ScenarioResolver.of(datasets);
    }

    /**
     * The contract a scenario declares on its {@code #test} directive.
     * <p>
     * {@link #VIOLATION} and {@link #NO_VIOLATION} both assert that the rule <b>ran</b>;
     * {@link #SKIPPED} asserts that it deliberately did not, and {@link #EXECUTION_ERROR} that it
     * tried and failed. Without those last two states a rule that never executed reports zero
     * violations and is indistinguishable from one that ran and found nothing — so an
     * {@code expect=noViolation} scenario passes whether or not it tests anything. That is how a
     * fixture rots: tighten a rule's scope, or strip the column its scope needs, and the scenario
     * keeps passing while exercising nothing.
     * </p>
     */
    public enum Verdict
    {

        VIOLATION,
        NO_VIOLATION,

        /**
         * The rule is expected <b>not to execute</b> on this scenario — the deliberate
         * absent-optional-variable test: a rule gated by {@code Requirements.Variables.All} on a
         * dataset that does not carry the variable must skip, and the scenario exists to prove it.
         * Previously such scenarios had to borrow {@code noViolation}, which asserted nothing.
         */
        SKIPPED,

        /**
         * The rule is expected to <b>fail</b> on this scenario — it was selected, it started, and
         * the engine reported {@code RuleExecutionStatus.ERROR} (ruling R7: a rule that can error
         * needs a scenario proving it errors).
         *
         * <p>
         * ⛔ <b>Not to be confused with {@code severity=ERROR} / {@code #runLevel ERROR}</b>, which
         * are a check <em>severity level</em> ({@code Reject}/{@code Error}/{@code Warning}/
         * {@code Info}) — the level a violation fires <em>at</em>. {@code #expectViolationAt
         * severity=ERROR} asserts the rule <b>fired</b>; this verdict asserts it <b>could not
         * run</b>. The token is deliberately the longer {@code executionError} rather than
         * {@code error} so the two cannot be reached for by mistake: a scenario spelled
         * {@code expect=error} sitting one line from {@code severity=ERROR} would be the
         * silent-disarming-guard shape — the author writes what they mean and asserts something
         * else, greenly.
         * </p>
         *
         * <p>
         * Like {@link #SKIPPED}, this exists because an errored rule reports zero violations (bar
         * the {@code __error__} sentinel) and would otherwise have to borrow {@code noViolation},
         * which asserts nothing about the failure it was written to pin.
         * </p>
         */
        EXECUTION_ERROR;

        /**
         * Parse a verdict token as written on a {@code #test} directive. Case-insensitive. Accepts
         * {@code violation}, {@code noViolation}/{@code no_violation}, {@code skipped} and
         * {@code executionError}/{@code execution_error}.
         */
        static @Nullable Verdict parse(@Nullable String aToken)
        {
            if (aToken == null)
            {
                return null;
            }
            String t = aToken.toLowerCase(Locale.ROOT);
            return switch (t)
            {
            case "violation" -> VIOLATION;
            case "noviolation", "no_violation" -> NO_VIOLATION;
            case "skipped" -> SKIPPED;
            case "executionerror", "execution_error" -> EXECUTION_ERROR;
            default -> null;
            };
        }


        /** The token {@link #parse} accepts for this verdict — the round-trip inverse. */
        public String token()
        {
            return switch (this)
            {
            case VIOLATION -> "violation";
            case NO_VIOLATION -> "noViolation";
            case SKIPPED -> "skipped";
            case EXECUTION_ERROR -> "executionError";
            };
        }
    }
}
