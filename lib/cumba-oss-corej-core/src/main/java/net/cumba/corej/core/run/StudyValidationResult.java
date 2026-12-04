package net.cumba.corej.core.run;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.report.ReportAssembler;
import net.cumba.corej.core.report.ReportSections;
import net.cumba.datatable.report.ValidationReport;

/**
 * Outcome of a {@link StudyValidationService} run, carrying everything a caller needs to render
 * output (write a JSON file, serialize to a string, inspect findings, …) without re-running any
 * engine work.
 *
 * <p>
 * The {@link #conformance()} block already has the standard / version / substandard / use-case /
 * CT-version / define-version / engine-version / issue-limit / runtime fields populated — the issue
 * limit being the per-(rule × dataset) findings cap the run actually applied.
 * </p>
 *
 * <h2>This record does not serialise (Fix #224)</h2>
 *
 * <p>
 * It used to carry seven conveniences — {@code reportWriter()}, {@code xlsxReportWriter(Integer)},
 * {@code writeReportTo}, {@code writeReportV2To}, {@code writeXlsxReportTo}, {@code toJsonString()}
 * and {@code toJsonV2String()} — which put JSON and Excel serialisation in the engine's
 * {@code run/} package and, through it, Apache POI on the engine's classpath. They are
 * <b>deleted</b>. What remains is {@link #sections()}: the neutral, format-agnostic report model. A
 * caller picks a format by name through {@link net.cumba.corej.core.report.ReportManager}, which
 * routes to whatever writer module the deployment ships:
 * </p>
 *
 * <pre>{@code
 * ReportManager manager = ServiceReportManager.getInstance();
 * ReportFormat json = manager.findReportFormat("json");
 * manager.writeReport(result.sections(), Path.of("report.json"), json, Map.of());
 * }</pre>
 *
 * @param report
 *            the assembled {@link ValidationReport}
 * @param conformance
 *            the conformance metadata block, ready to hand to {@link ReportAssembler#conformance}
 * @param datasets
 *            the per-dataset metadata for the {@code Dataset_Details} section
 * @param rules
 *            the rules actually used for validation (post-filter)
 * @param findingCount
 *            total finding rows across all datasets (the value the CLI logs)
 * @param totalRuntimeSeconds
 *            wall-clock duration of the run in seconds
 * @param executionSummaries
 *            per-domain execution stats (rules executed of total, findings, errors) for the per-run
 *            execution log; not written to the JSON validation report
 * @param generatedRules
 *            the synthetic generated (expanded) rules that actually ran, keyed by their expanded
 *            CORE id (e.g. {@code CG0001-AGE}); additive metadata for the run-scoped
 *            rule-definition view, not written to the JSON validation report
 * @param bundledCoreIds
 *            CORE ids of SDTM {@code --}-prefix expansions; the report writer rolls their
 *            per-domain rows up into a single {@code Issue_Summary} row (Python parity). Empty when
 *            no such expansion ran
 * @param selectionWarnings
 *            the run's rule selection warnings, each exactly as logged: at most one line per
 *            include / exclude list, naming the ids that are not in the selected packages and
 *            select nothing ({@code PLAN-bugfix-corej-rule-per-domain-copies} MD-8). A caller that
 *            shows a run's notes beside its report shows these (the data browser's run notes, owner
 *            2026-11-24 MD8-UI); not written to the JSON validation report. Empty when every named
 *            id selected something
 * @param ruleHashes
 *            each loaded rule's content hash ({@code net.cumba.corej.core.RuleContentHash}, over
 *            the package entry it was loaded from), keyed by CORE id: the {@code rule_hash} of the
 *            report's {@code Rules_Report} rows ({@code PLAN-feature-rule-view-source-docs}
 *            RSD-C17). An id whose loaded entries differ (a sponsor redefinition, per-package
 *            {@code Scope} variants) has none, so its row records no {@code rule_hash}, as for a
 *            report of an older engine or a foreign report. Empty for a result built outside a run
 */
public record StudyValidationResult(ValidationReport report,
        ReportAssembler.Conformance conformance, List<ReportAssembler.DatasetInfo> datasets,
        List<Rule> rules, int findingCount, double totalRuntimeSeconds,
        List<DatasetExecutionSummary> executionSummaries, Map<String, Rule> generatedRules,
        Set<String> bundledCoreIds, List<String> selectionWarnings, Map<String, String> ruleHashes)
{

    public StudyValidationResult
    {
        Objects.requireNonNull(report, "report");
        Objects.requireNonNull(conformance, "conformance");
        datasets = List.copyOf(datasets);
        rules = List.copyOf(rules);
        executionSummaries = executionSummaries == null ? List.of()
                : List.copyOf(executionSummaries);
        generatedRules = generatedRules == null ? Map.of() : Map.copyOf(generatedRules);
        bundledCoreIds = bundledCoreIds == null ? Set.of() : Set.copyOf(bundledCoreIds);
        selectionWarnings = selectionWarnings == null ? List.of() : List.copyOf(selectionWarnings);
        ruleHashes = ruleHashes == null ? Map.of() : Map.copyOf(ruleHashes);
    }


    /**
     * A result without rule content hashes: a result built outside a run.
     *
     * @param report
     *            see the record
     * @param conformance
     *            see the record
     * @param datasets
     *            see the record
     * @param rules
     *            see the record
     * @param findingCount
     *            see the record
     * @param totalRuntimeSeconds
     *            see the record
     * @param executionSummaries
     *            see the record
     * @param generatedRules
     *            see the record
     * @param bundledCoreIds
     *            see the record
     * @param selectionWarnings
     *            see the record
     */
    public StudyValidationResult(ValidationReport report, ReportAssembler.Conformance conformance,
            List<ReportAssembler.DatasetInfo> datasets, List<Rule> rules, int findingCount,
            double totalRuntimeSeconds, List<DatasetExecutionSummary> executionSummaries,
            Map<String, Rule> generatedRules, Set<String> bundledCoreIds,
            List<String> selectionWarnings)
    {
        this(report, conformance, datasets, rules, findingCount, totalRuntimeSeconds,
                executionSummaries, generatedRules, bundledCoreIds, selectionWarnings, Map.of());
    }


    /**
     * A result without selection warnings: a run whose named rule ids all selected something, or a
     * result built outside a run.
     *
     * @param report
     *            see the record
     * @param conformance
     *            see the record
     * @param datasets
     *            see the record
     * @param rules
     *            see the record
     * @param findingCount
     *            see the record
     * @param totalRuntimeSeconds
     *            see the record
     * @param executionSummaries
     *            see the record
     * @param generatedRules
     *            see the record
     * @param bundledCoreIds
     *            see the record
     */
    public StudyValidationResult(ValidationReport report, ReportAssembler.Conformance conformance,
            List<ReportAssembler.DatasetInfo> datasets, List<Rule> rules, int findingCount,
            double totalRuntimeSeconds, List<DatasetExecutionSummary> executionSummaries,
            Map<String, Rule> generatedRules, Set<String> bundledCoreIds)
    {
        this(report, conformance, datasets, rules, findingCount, totalRuntimeSeconds,
                executionSummaries, generatedRules, bundledCoreIds, List.of(), Map.of());
    }


    /**
     * Assembles this result into the neutral {@link ReportSections} every report writer consumes —
     * the one rendering entry point on this record ({@link #rulesReport()} is the summary-only
     * one).
     *
     * @return the assembled sections, carrying both the v1 sections and the v2 combined findings
     */
    public ReportSections sections()
    {
        return assembler().sections();
    }


    /**
     * The {@code Rules_Report} rows alone — the summary-only entry point
     * ({@code PLAN-report-v2-rule-metadata} §2.2): exactly {@code sections().rulesReport()}, from
     * the same wiring (the per-rule runtimes summed across datasets, the conformance), without
     * assembling the combined findings or the issue details. Use it when only the per-rule status
     * and metadata are needed; see {@link ReportAssembler#rulesReport()}.
     *
     * @return the v2 {@code Rules_Report} rows, never {@code null}
     */
    public List<Map<String, Object>> rulesReport()
    {
        return assembler().rulesReport();
    }


    /** The assembler wired with everything this result carries — shared by both entry points. */
    private ReportAssembler assembler()
    {
        return new ReportAssembler().report(report).conformance(conformance).datasets(datasets)
                .rules(rules).ruleHashes(ruleHashes).ruleRuntimesMillis(ruleRuntimesByCoreId())
                .datasetRuntimesMillis(datasetRuntimesByKey()).bundledCoreIds(bundledCoreIds)
                // RV-15 / RD-6: the per-rule re-check facts (executed / capped data sets)
                .executionSummaries(executionSummaries);
    }


    /** Per-rule runtime in ms summed across datasets, keyed by CORE id (skips unmeasured rules). */
    private Map<String, Long> ruleRuntimesByCoreId()
    {
        Map<String, Long> out = new LinkedHashMap<>();
        for (DatasetExecutionSummary s : executionSummaries)
        {
            for (DatasetExecutionSummary.RuleExecution e : s.ruleExecutions())
            {
                if (e.coreId() != null && e.runtimeMillis() >= 0)
                {
                    out.merge(e.coreId(), e.runtimeMillis(), Long::sum);
                }
            }
        }
        return out;
    }


    /**
     * Per-dataset wall-clock runtime in ms, keyed by {@link ReportAssembler#datasetRuntimeKey}.
     */
    private Map<String, Long> datasetRuntimesByKey()
    {
        Map<String, Long> out = new LinkedHashMap<>();
        for (DatasetExecutionSummary s : executionSummaries)
        {
            out.put(ReportAssembler.datasetRuntimeKey(s.fileName(), s.domain()), s.runtimeMillis());
        }
        return out;
    }

}
