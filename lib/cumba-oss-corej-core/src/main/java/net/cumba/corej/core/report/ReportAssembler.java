package net.cumba.corej.core.report;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.exec.CodetableAnswer;
import net.cumba.corej.core.exec.CodetableTerms;
import net.cumba.corej.core.exec.FindVars;
import net.cumba.corej.core.exec.RelrecEntries;
import net.cumba.corej.core.exec.TigLegs;
import net.cumba.corej.core.model.Authority;
import net.cumba.corej.core.model.AuthorityStandard;
import net.cumba.corej.core.model.Reference;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleIdentifier;
import net.cumba.corej.core.run.DatasetExecutionSummary;
import net.cumba.datatable.merge.MergeStandard;
import net.cumba.datatable.report.FindingMerge;
import net.cumba.datatable.report.PartnerRowSlab;
import net.cumba.datatable.report.RowFindingSlab;
import net.cumba.datatable.report.SkippedRuleEntry;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationFindingLocation;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.report.ValidationReportMember;
import org.jspecify.annotations.Nullable;

/**
 * Assembles a {@link ValidationReport} into {@link ReportSections} — the neutral, map-based shape
 * every report writer consumes. <b>This class produces no bytes and knows no format.</b>
 *
 * <p>
 * It is the engine half of what used to be {@code JsonReportWriter}: the sections it builds carry
 * the exact field names, ordering and sorting of the Python CORE engine's report
 * ({@code cdisc_rules_engine.services.reporting.json_report.JsonReport}), so a writer that
 * serialises them verbatim reproduces that output. The parity rules below therefore live here, with
 * the assembly, rather than in any one writer.
 * </p>
 *
 * <h2>Section structure</h2>
 *
 * <pre>{@code
 * {
 *   "Conformance_Details": { ... metadata as flat key/value map ... },
 *   "Dataset_Details":     [ { filename, label, path, modification_date, size_kb, length, domain, columns }, ... ],
 *   "Issue_Summary":       [ { dataset, core_id, message, issues, domain }, ... ]   sorted by (dataset, core_id),
 *   "Issue_Details":       [ { core_id, message, executability, dataset,
 *                              USUBJID, row, SEQ, variables, values, domain }, ... ]   sorted by (core_id, dataset),
 *   "Rules_Report":        [ { core_id, version, cdisc_rule_id, fda_rule_id,
 *                              message, status }, ... ]   sorted by core_id,
 *   "Skipped_Rules":       [ { core_id, dataset, reason }, ... ]   insertion order
 * }
 * }</pre>
 *
 * <h2>Python parity notes</h2>
 * <ul>
 * <li>Section keys use the Python {@code _get_property_name} convention (spaces and dashes replaced
 * with underscores).</li>
 * <li>{@code Issue_Limit_Per_Sheet} is always emitted as JSON {@code null} (placeholder), matching
 * the Python output.</li>
 * <li>{@code variables} is the rule's output variables minus {@code USUBJID} and {@code SEQ}, which
 * the Python format pulls out as separate per-error fields.</li>
 * <li>Status strings in {@code Rules_Report} are upper-cased underscore-separated forms of the
 * Python {@code ExecutionStatus} enum: {@code SUCCESS}, {@code SKIPPED}, {@code EXECUTION_ERROR},
 * {@code ISSUE_REPORTED}. {@code SKIPPED} is reported only for a rule that was skipped on at least
 * one dataset and executed on <em>none</em> — a rule skipped on some datasets and executed on
 * others reports {@code SUCCESS}, with its per-dataset skips still listed in {@code Skipped_Rules}
 * (see {@link #buildSkippedEverywhereCoreIds()}).</li>
 * <li><b>Additive Java extension</b> (not present in the Python output): a {@code domain} field on
 * {@code Dataset_Details} / {@code Issue_Summary} / {@code Issue_Details}, and a {@code columns}
 * field on {@code Dataset_Details}. These disambiguate the datasets of a multi-dataset file (Excel
 * sheets, multi-member XPT) that share a {@code filename} / {@code dataset} label. All pre-existing
 * fields are unchanged, so the Python output remains a subset.</li>
 * <li><b>Additive Java extension</b>: the {@code Skipped_Rules} section lists every skipped (rule ×
 * dataset) pair with its human-readable reason — the failing scope criterion for generation-time
 * skips (including the run's use case, e.g. {@code "use case NONCLIN not in Scope.Use_Case
 * [INDH]"}), the runner's status message for execution-time skips, and — the third channel
 * ({@code PLAN-feature-engine-absent-dataset-record}) — one row per dataset a rule's
 * {@code Scope.Domains.Include} names explicitly and the study lacks, whose {@code dataset} is the
 * absent one ({@code "dataset EX is not in the study; Scope.Domains.Include [EX] names it"},
 * {@code net.cumba.corej.core.exec.ScopeAbsence}).</li>
 * <li><b>Name-only columns</b> ({@code PLAN-finding-values-record-level-only}, owner 2026-10-04 /
 * Q-A, Q-B 2026-10-05): a raw column's value prints only on a record-level finding; every other
 * finding lists the column by name. v2 carries that list as the additive finding-level
 * {@link #FIELD_COLUMNS} (present only when non-empty) and blanks a Group finding's anchor
 * {@code USUBJID} / {@code SEQ} unless the column is a group variable; the frozen v1 appends the
 * names to {@code variables} with its {@code "null"} token and keeps the anchors.</li>
 * </ul>
 *
 * <h2>Usage</h2>
 *
 * <pre>{@code
 *
 * ReportSections sections = new ReportAssembler().report(validationReport)
 *         .conformance(Conformance.builder().standard("SDTMIG").version("3.4")
 *                 .ctVersion("sdtmct-2024-09-27").defineXmlVersion("2.1").totalRuntimeSeconds(42.5)
 *                 .coreEngineVersion("0.5.0.0").build())
 *         .datasets(List.of(new DatasetInfo("ae.xpt", "Adverse Events", "/study/sdtm",
 *                 "2026-04-01", 1234.5, 9876L, "AE", 12)))
 *         .rules(allRules).sections();
 * }</pre>
 */
// Staged builder: `report` / `conformance` are set via the fluent report()/conformance() methods
// before sections(); NullAway's init check can't follow that staged-assignment pattern.
@SuppressWarnings("NullAway.Init")
public final class ReportAssembler
{

    private static final String STATUS_SUCCESS = "SUCCESS";

    private static final String STATUS_SKIPPED = "SKIPPED";

    private static final String STATUS_EXECUTION_ERROR = "EXECUTION_ERROR";

    private static final String STATUS_ISSUE_REPORTED = "ISSUE_REPORTED";

    private static final String FIELD_CORE_ID = "core_id";

    /** {@link DatasetExecutionSummary.RuleExecution#status()} of a rule x data set that ran. */
    private static final String STATUS_EXECUTED = "EXECUTED";

    private static final DateTimeFormatter REPORT_TS = DateTimeFormatter
            .ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private ValidationReport report;

    private Conformance conformance;

    private List<DatasetInfo> datasets = List.of();

    private Collection<Rule> rules = List.of();

    /** {@link #ruleByCoreId}'s memo; reset whenever {@link #rules} is set. */
    private @Nullable Map<String, Rule> rulesByCoreId;

    /**
     * CORE ids of SDTM {@code --}-prefix expansions. Findings whose {@code core_id} is in this set
     * are bundled across datasets into a single {@code Issue_Summary} row (keyed by core id +
     * message); all other ids keep their per-dataset rows. Empty ⇒ no roll-up.
     */
    private Set<String> bundledCoreIds = Set.of();

    /** Per-rule execution runtime in ms, summed across datasets, keyed by CORE id. */
    private Map<String, Long> ruleRuntimesMillis = Map.of();

    /** Per-rule content hash ({@code RuleContentHash}), keyed by CORE id; empty = none known. */
    private Map<String, String> ruleHashes = Map.of();

    /** Per-dataset wall-clock runtime in ms, keyed by {@link #datasetRuntimeKey}. */
    private Map<String, Long> datasetRuntimesMillis = Map.of();

    /**
     * The run's per-data-set execution summaries, or {@code null} when the caller supplied none —
     * then {@code Rules_Report} omits the re-check keys (unknown), never writes {@code []}.
     */
    private @Nullable List<DatasetExecutionSummary> executionSummaries;

    /**
     * Sets the validation report whose findings, executions and skips the sections are built from.
     * When none is set, every findings-driven section comes out empty.
     */
    public ReportAssembler report(ValidationReport aReport)
    {
        report = aReport;
        return this;
    }


    /**
     * Sets the run-level metadata for {@code Conformance_Details}. When none is set, an empty
     * {@link Conformance} is used (a generated {@code Report_Generation} timestamp, the fixed keys
     * only).
     */
    public ReportAssembler conformance(Conformance aConformance)
    {
        conformance = aConformance;
        return this;
    }


    /**
     * Sets the per-dataset metadata, emitted in the given order as the {@code Dataset_Details}
     * rows. A {@code null} argument is treated as empty.
     */
    public ReportAssembler datasets(List<DatasetInfo> aDatasets)
    {
        datasets = aDatasets != null ? aDatasets : List.of();
        return this;
    }


    /**
     * Sets the rules of the run: {@code Rules_Report} emits one row per supplied rule with a CORE
     * id, plus one per finding id seen only in the report, all sorted by {@code core_id}; the
     * rules' declared metadata fills those rows and the findings' output variables. A {@code null}
     * argument is treated as empty.
     */
    public ReportAssembler rules(Collection<Rule> aRules)
    {
        rules = aRules != null ? aRules : List.of();
        rulesByCoreId = null;
        return this;
    }


    /**
     * CORE ids of SDTM {@code --}-prefix expansions whose per-domain {@code Issue_Summary} rows are
     * rolled up into one row (Python parity). A {@code null} argument is treated as empty.
     */
    public ReportAssembler bundledCoreIds(Set<String> aBundledCoreIds)
    {
        bundledCoreIds = aBundledCoreIds != null ? aBundledCoreIds : Set.of();
        return this;
    }


    /**
     * The content hash of each rule of the run ({@code net.cumba.corej.core.RuleContentHash}, over
     * the package entry it was loaded from), keyed by CORE id. Surfaced as {@code rule_hash} in
     * {@code Rules_Report} (v2 only) for a row whose rule has one; a row without an entry carries
     * no key ({@code PLAN-feature-rule-view-source-docs} RSD-C17). A {@code null} argument is
     * treated as empty.
     *
     * @param aRuleHashes
     *            CORE id → hash.
     * @return this assembler.
     */
    public ReportAssembler ruleHashes(@Nullable Map<String, String> aRuleHashes)
    {
        ruleHashes = aRuleHashes != null ? aRuleHashes : Map.of();
        return this;
    }


    /**
     * Per-rule execution runtime in milliseconds (summed across the datasets a rule ran on), keyed
     * by CORE id. Surfaced as {@code runtime_ms} in {@code Rules_Report}; a missing entry yields
     * {@code -1} ("not measured").
     */
    public ReportAssembler ruleRuntimesMillis(Map<String, Long> aRuntimes)
    {
        ruleRuntimesMillis = aRuntimes != null ? aRuntimes : Map.of();
        return this;
    }


    /**
     * Per-dataset wall-clock runtime in milliseconds, keyed by {@link #datasetRuntimeKey}. Surfaced
     * as {@code runtime_ms} in {@code Dataset_Details}; a missing entry yields {@code -1}.
     */
    public ReportAssembler datasetRuntimesMillis(Map<String, Long> aRuntimes)
    {
        datasetRuntimesMillis = aRuntimes != null ? aRuntimes : Map.of();
        return this;
    }


    /**
     * The run's per-data-set execution summaries
     * ({@code StudyValidationResult.executionSummaries}), the source of the v2-only
     * {@code Rules_Report} re-check keys {@code executed_datasets} / {@code capped_datasets}
     * ({@code PLAN-feature-finding-review-status} RV-15 / RD-6), keyed by
     * {@link DatasetExecutionSummary.RuleExecution#coreId()} as the per-rule runtimes are. Without
     * this input (the {@code .cdt} harness, a hand-built assembler) both keys are omitted: absent
     * means unknown, while {@code []} would claim the rule executed nowhere.
     */
    public ReportAssembler executionSummaries(@Nullable List<DatasetExecutionSummary> aSummaries)
    {
        executionSummaries = aSummaries != null ? List.copyOf(aSummaries) : null;
        return this;
    }


    /** Stable key for the per-dataset runtime map: {@code filename} + NUL + {@code domain}. */
    public static String datasetRuntimeKey(@Nullable String filename, @Nullable String domain)
    {
        return (filename != null ? filename : "") + '\0' + (domain != null ? domain : "");
    }


    /**
     * Assembles every report section into the neutral, map-based {@link ReportSections} shape that
     * both the JSON and the XLSX writer consume. <b>This is the assembler's whole output</b> — a
     * writer never sees the {@link ValidationReport} model.
     *
     * <p>
     * {@code Issue_Details} rows are projected from the {@link IssueDetail} records into ordered
     * maps carrying the same field names <em>and</em> order the JSON document uses
     * ({@code core_id, message, executability, dataset, USUBJID, row, SEQ, variables, values,
     * domain}), so a writer can serialise the row map directly and reproduce the historical output
     * byte for byte.
     * </p>
     *
     * <p>
     * ⚠ Two of those pieces were <b>missing</b> from the sections before the writers were split
     * out, and building the JSON document from sections without them would have silently dropped
     * data: the trailing {@code domain} field of each {@code Issue_Details} row (an additive Java
     * extension, present on the record but not on the projected map), and the v2 {@code Findings}
     * array, which had no representation here at all.
     * </p>
     *
     * @return every section of the report, never {@code null}
     */
    public ReportSections sections()
    {
        return new ReportSections(buildConformanceDetails(), buildDatasetDetails(),
                buildIssueSummary(), issueDetailRows(buildIssueDetails()), rulesReport(),
                buildSkippedRules(), buildCombinedFindings());
    }


    private static List<Map<String, Object>> issueDetailRows(List<IssueDetail> details)
    {
        List<Map<String, Object>> out = new ArrayList<>(details.size());
        for (IssueDetail d : details)
        {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put(FIELD_CORE_ID, d.coreId());
            m.put("message", d.message());
            m.put("executability", d.executability());
            m.put("dataset", d.dataset());
            m.put("USUBJID", d.usubjid());
            m.put("row", d.row());
            m.put("SEQ", d.seq());
            m.put("variables", d.variables());
            m.put("values", d.values());
            // ⚠ Additive Java extension, and the field whose absence would make a
            // sections -> JSON-document mapping lossy. XLSX ignores it (DETAIL_COLUMNS does not
            // name it); the JSON row map must carry it, last, exactly as the record does.
            m.put("domain", d.domain());
            out.add(m);
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Section builders
    // ------------------------------------------------------------------


    private Map<String, @Nullable Object> buildConformanceDetails()
    {
        Map<String, @Nullable Object> m = new LinkedHashMap<>();
        Conformance c = conformance != null ? conformance : Conformance.builder().build();

        putIfNotNull(m, "Report_Generation", c.reportGeneration != null ? c.reportGeneration
                : LocalDateTime.now(ZoneOffset.UTC).withNano(0).format(REPORT_TS));
        if (c.totalRuntimeSeconds != null)
        {
            m.put("Total_Runtime",
                    String.format(Locale.ROOT, "%.2f seconds", c.totalRuntimeSeconds));
        }
        putIfNotNull(m, "CORE_Engine_Version", c.coreEngineVersion);
        // PLAN-feature-rule-view-source-docs RSD-C17: the corpus the run's packages came from, as
        // their packages.json records it - present only when it does (a corpus generated before
        // the key, the OSS release), so such a report is unchanged. ⛔ v2-only: the frozen v1
        // projection strips them (ReportSections.V2_ONLY_CONFORMANCE_KEYS).
        putIfNotNull(m, ReportSections.RULES_CORPUS_COMMIT, c.rulesCorpusCommit);
        putIfNotNull(m, ReportSections.RULES_CORPUS_VERSION, c.rulesCorpusVersion);
        if (c.rulesCorpusDirty)
        {
            m.put(ReportSections.RULES_CORPUS_DIRTY, true);
        }
        // D13: the run's effective numeric-comparison tolerance, so a finding can be reproduced
        // from its own report -- same study + same corpus + a different tolerance = different
        // verdicts. ⚑ Emitted HERE, with the other run-level facts, rather than in the v2
        // projection: a projection that reads a live setting makes its output depend on the JVM
        // (review F7). ReportSections.toExportDocument strips it again for the FROZEN v1 schema.
        m.put(ReportSections.NUMERIC_TOLERANCE_DIGITS,
                net.cumba.corej.core.exec.ScalarSemantics.toleranceDigits());
        // PLAN-report-conformance-fields D2/D3: the engine's findings cap is applied per rule
        // EXECUTION, i.e. per (rule × dataset) (LibraryValidator#executeRule; EngineLimits), so
        // any finite cap IS a per-dataset cap and the engine has no cumulative mode —
        // Issue_Limit_Per_Dataset is derived from the cap, never set independently. null means
        // "not stated" (assembler unit tests only: the product builder always states it);
        // Integer.MAX_VALUE or <= 0 means unlimited. Both render "None", the template default.
        Integer cap = c.issueLimitPerRule;
        String limitPerRule = "None";
        String limitPerDataset = "None";
        if (cap != null && cap > 0 && cap != Integer.MAX_VALUE)
        {
            limitPerRule = Integer.toString(cap);
            limitPerDataset = "True";
        }
        m.put("Issue_Limit_Per_Rule", limitPerRule);
        m.put("Issue_Limit_Per_Dataset", limitPerDataset);
        // Python emits this as a placeholder null.
        // v1 is FROZEN (owner ruling, 2026-08-11). Issue_Limit_Per_Sheet is always null here by
        // decision, not by oversight, even though XlsxReportWriter substitutes a real limit into
        // the same section map: v1 is a published consumer schema and changing it silently is the
        // failure mode. The fix belongs in v2. Nothing acts on v1.
        m.put("Issue_Limit_Per_Sheet", null);

        putIfNotNull(m, "Standard",
                c.standard != null ? c.standard.toUpperCase(Locale.ROOT) : null);
        putIfNotNull(m, "Sub_Standard", c.subStandard);
        if (c.version != null)
        {
            m.put("Version", "V" + c.version.replace("-", "."));
        }
        putIfNotNull(m, "TIG_Use_Case", c.tigUseCase);
        m.put("CT_Version", c.ctVersion != null ? c.ctVersion : "");
        // Define-ct plan §4.2 — present ONLY when the Define-XML's declared CT set diverges from
        // what the run used, so no healthy report gains a key (the Library_Metadata_Basis /
        // Dictionary_Basis precedent). A property of the run, never a finding on the data.
        putIfNotNull(m, "CT_Declaration_Mismatch", c.ctDeclarationMismatch);
        putIfNotNull(m, "Define_XML_Version", c.defineXmlVersion);
        // Fix #369 — present ONLY on a run whose CDISC Library could not be consulted, so no
        // healthy report gains a key and the frozen v1 shape is unchanged for every existing
        // consumer. It exists because the alternative is the defect this fix closes: the log told
        // the truth about a degraded library while the report — the artefact anyone actually reads
        // — said nothing at all. With the Define-XML opt-in engaged it is also the record that the
        // basis was the sponsor's declaration rather than the standard's.
        putIfNotNull(m, "Library_Metadata_Basis", c.libraryMetadataBasis);
        // D13 item 1 — same contract as Library_Metadata_Basis, one input over: present ONLY on
        // a run in which some dictionary rule could not be answered, naming what loaded, what did
        // not and why, and the answerable count. Unlike its precedent it also reaches the XLSX
        // (Conformance Details row 21) and the REST projection — the report is the artefact
        // anyone actually reads, and under D12 the degraded state is the default.
        putIfNotNull(m, "Dictionary_Basis", c.dictionaryBasis);
        // F-corej-L2-07 — the third member of the basis family (Fix #369 / D13): present ONLY on
        // a run whose Define-XML could not be parsed directly, naming what the define metadata
        // degraded to. A run whose Define-XML parsed cleanly (or that has none) gains no key.
        putIfNotNull(m, "Define_Metadata_Basis", c.defineMetadataBasis);

        putIfNotNull(m, "UNII_Version", c.uniiVersion);
        putIfNotNull(m, "Med_RT_Version", c.medRtVersion);
        putIfNotNull(m, "MedDRA_Version", c.meddraVersion);
        putIfNotNull(m, "WHODRUG_Version", c.whodrugVersion);
        putIfNotNull(m, "SNOMED_Version", c.snomedVersion);
        putIfNotNull(m, "LOINC_Version", c.loincVersion);
        // Seven dictionary types, seven fields — neoplasm had none (§2.5).
        putIfNotNull(m, "Neoplasm_Version", c.neoplasmVersion);
        // G-355 (ENG-D29): the eighth user-supplied dictionary, HGNC gene symbols
        putIfNotNull(m, "HGNC_Version", c.hgncVersion);
        // G-350 V3: the store's codetable state, once, when at least one rule SKIPped for it
        // (ENG-D23 arms 1-3); the per-rule SKIPPED reasons stay
        putIfNotNull(m, "Codetables", codetableState());

        return m;
    }


    private List<Map<String, Object>> buildDatasetDetails()
    {
        List<Map<String, Object>> out = new ArrayList<>(datasets.size());
        for (DatasetInfo d : datasets)
        {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("filename", d.filename());
            m.put("label", d.label());
            m.put("path", d.path());
            m.put("modification_date", d.modificationDate());
            m.put("size_kb", d.sizeKb() != null ? d.sizeKb() : 0.0);
            m.put("length", d.length());
            m.put("domain", d.domain());
            m.put("columns", d.columns());
            // Per-dataset wall-clock runtime in ms (-1 when not measured / pre-feature).
            m.put("runtime_ms", datasetRuntimesMillis
                    .getOrDefault(datasetRuntimeKey(d.filename(), d.domain()), -1L));
            out.add(m);
        }
        return out;
    }


    private List<Map<String, Object>> buildIssueSummary()
    {
        List<Map<String, Object>> out = new ArrayList<>();
        if (report == null)
        {
            return out;
        }
        // Two-pass roll-up for Python parity. Findings whose core_id is an SDTM `--`-prefix
        // expansion (in bundledCoreIds — one per domain, all sharing the base rule's bare CORE id,
        // e.g. `CDISC-CG0088`) collapse into one summary row keyed by (core_id, message), with the
        // per-domain dataset names joined alphabetically into a single comma-separated string.
        // Every other id keeps its per-dataset rows. Issue_Details and Rules_Report are unaffected.
        // ⚑ The example id departs from plans/findings/CENSUS-core-rule-disposition.tsv on
        // purpose. This comment used to name `CORE-000767`, which the census maps to
        // `CDISC-CG0603` — but CG0603 was a `**`-wildcard rule
        // (`not empty(RELREC.**DECOD) and FAOBJ != RELREC.**DECOD`, respelled per related domain
        // since W5 of PLAN-merged-evaluation-table), not a `--`-prefix expansion,
        // so it cannot illustrate the bundling described here. `CDISC-CG0088`
        // (`not var_exists("--PRESP") and var_exists("--OCCUR")`) is a real `--`-prefix rule and
        // does illustrate it.
        Map<List<String>, BundleAccumulator> grouped = new LinkedHashMap<>();
        for (ValidationReportMember member : report.getMembers())
        {
            String domain = member.getDomain();
            if (domain == null || domain.isEmpty())
            {
                continue;
            }
            String datasetLabel = datasetLabelFor(member);
            for (ValidationFinding finding : member.getFindings())
            {
                if (isEngineError(finding))
                {
                    continue;
                }
                int rowCount = finding.getRowCount();
                if (rowCount <= 0)
                {
                    continue;
                }
                String originalCoreId = finding.getRuleId();
                boolean bundleAcrossDatasets = originalCoreId != null
                        && bundledCoreIds.contains(originalCoreId);
                // RV-P51T2a MED-2: a bundled expansion groups under the message its rule DECLARES
                // — MD-12 resolves a COREJ rule's tokens per dataset, which would split the one
                // row per (core_id, message) into a row per dataset
                String message = bundleAcrossDatasets && originalCoreId != null
                        ? declaredMessageOf(originalCoreId, finding.getMessage())
                        : finding.getMessage();
                // SDTM `--` expansions (Python parity): bundle by (core_id, message) across
                // datasets. Every other id (ordinary CORE/CDISC-AD rules, synthetic GEN-*, wildcard
                // expansions) includes the dataset in the key so its per-dataset rows survive.
                String coreIdKey = originalCoreId != null ? originalCoreId : "";
                String datasetLabelKey = datasetLabel != null ? datasetLabel : "";
                String messageKey = message != null ? message : "";
                List<String> key = bundleAcrossDatasets ? List.of(coreIdKey, messageKey)
                        : List.of(coreIdKey, datasetLabelKey, messageKey);
                BundleAccumulator acc = grouped.computeIfAbsent(key,
                        _ -> new BundleAccumulator(originalCoreId, message));
                acc.addDataset(datasetLabel);
                acc.addDomain(domain);
                acc.addIssues(rowCount);
            }
        }
        for (BundleAccumulator acc : grouped.values())
        {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("dataset", acc.joinedDatasets());
            row.put(FIELD_CORE_ID, acc.coreId);
            row.put("message", acc.message);
            row.put("issues", acc.issues);
            row.put("domain", acc.joinedDomains());
            out.add(row);
        }
        out.sort(Comparator.<Map<String, Object>, String> comparing(r -> nullSafe(r, "dataset"))
                .thenComparing(r -> nullSafe(r, FIELD_CORE_ID)));
        return out;
    }


    /**
     * The declared message a bundled finding's reported message comes from
     * ({@code PLAN-bugfix-corej-rule-per-domain-copies} MD-12, RV-P51T2a MED-2): for a rule whose
     * message tokens resolve ({@link MessageTokens#resolvesTokens}), the first of its declared
     * messages — {@code Outcome.Message}, {@code Outcome.Message_Folded}, each level's
     * {@code Message} — that is the reported text or resolves to it
     * ({@link MessageTokens#resolvesTo}); otherwise, and for a text no declaration explains, the
     * reported message itself.
     */
    private @Nullable String declaredMessageOf(String aCoreId, @Nullable String aMessage)
    {
        if (aMessage == null || !MessageTokens.resolvesTokens(aCoreId))
        {
            return aMessage;
        }
        Rule rule = ruleByCoreId().get(aCoreId);
        if (rule == null)
        {
            return aMessage;
        }
        List<String> declared = new ArrayList<>(3);
        if (rule.getOutcome() != null)
        {
            addIfPresent(declared, rule.getOutcome().getMessage());
            addIfPresent(declared, rule.getOutcome().getMessageFolded());
        }
        if (rule.getCheckLevels() != null)
        {
            rule.getCheckLevels().values().forEach(l -> addIfPresent(declared, l.message()));
        }
        if (declared.contains(aMessage))
        {
            return aMessage;
        }
        for (String template : declared)
        {
            if (MessageTokens.resolvesTo(template, aMessage))
            {
                return template;
            }
        }
        return aMessage;
    }


    private static void addIfPresent(List<String> aTo, @Nullable String aMessage)
    {
        if (aMessage != null)
        {
            aTo.add(aMessage);
        }
    }

    /** Mutable accumulator for one bundled {@code Issue_Summary} row. */
    private static final class BundleAccumulator
    {

        private final @Nullable String coreId;

        private final @Nullable String message;

        // TreeSet keeps the dataset names sorted alphabetically with no further work.
        private final TreeSet<String> datasets = new TreeSet<>();

        // Domains contributing to this bundled row, sorted to match the joined-datasets ordering.
        private final TreeSet<String> domains = new TreeSet<>();

        private int issues;

        BundleAccumulator(@Nullable String aCoreId, @Nullable String aMessage)
        {
            coreId = aCoreId;
            message = aMessage;
        }


        void addDataset(String label)
        {
            if (label != null && !label.isEmpty())
            {
                datasets.add(label);
            }
        }


        void addDomain(String domain)
        {
            if (domain != null && !domain.isEmpty())
            {
                domains.add(domain);
            }
        }


        void addIssues(int n)
        {
            issues += n;
        }


        String joinedDatasets()
        {
            return String.join(", ", datasets);
        }


        String joinedDomains()
        {
            return String.join(", ", domains);
        }
    }

    /**
     * Builds the v1 {@code Issue_Details} rows — one row per finding row, sorted by
     * {@code (core_id, dataset)}. Findings that carry no rows contribute nothing.
     *
     * <p>
     * <b>v1 is FROZEN (owner ruling, 2026-08-11).</b> Zero-row findings are omitted from
     * {@code Issue_Details} <em>by decision, not by oversight</em> — v1 is a published consumer
     * schema and changing it silently is the failure mode. The fix belongs in <b>v2</b>, whose
     * {@code Findings} array ({@link #buildCombinedFindings()}) already keeps dataset-scoped
     * zero-row findings as virtual findings with an empty {@code rows[]}. Nothing acts on v1.
     * </p>
     *
     * @return the {@code Issue_Details} records, never {@code null}
     */
    private List<IssueDetail> buildIssueDetails()
    {
        List<IssueDetail> out = new ArrayList<>();
        if (report == null)
        {
            return out;
        }
        for (ValidationReportMember member : report.getMembers())
        {
            String domain = member.getDomain();
            if (domain == null || domain.isEmpty())
            {
                continue;
            }
            String datasetLabel = datasetLabelFor(member);
            for (ValidationFinding finding : member.getFindings())
            {
                boolean engineError = isEngineError(finding);
                // v1 has no name-only state: the columns the finding lists by name go into
                // `variables` and print the frozen format's "null" token in `values` (owner
                // Q-B, 2026-10-05 — V6 waived for v1 only), at the rule's authored positions
                // (P2 review LOW-1) — see v1OutputVariables.
                List<String> outputVars = v1OutputVariables(finding);
                RowFindingSlab slab = finding.getRows();
                List<String> names = finding.getVariableNames();
                if (slab.rowCount() == 0)
                {
                    // v1 is FROZEN (owner ruling, 2026-08-11): zero-row findings are dropped from
                    // Issue_Details by decision, not by oversight. v1 is a published consumer
                    // schema; the fix belongs in v2, where buildCombinedFindings keeps them.
                    continue;
                }
                String rawMessage = finding.getMessage();
                String message = engineError && rawMessage == null ? "" : rawMessage;
                for (int p = 0, rc = slab.rowCount(); p < rc; p++)
                {
                    RowCells c = extractRow(slab, p, names, domain, outputVars, true);
                    out.add(new IssueDetail(finding.getRuleId(), message,
                            finding.getExecutability(), datasetLabel, c.usubjid(),
                            c.row() > 0 ? c.row() : "", c.seq(), outputVars, c.values(), domain));
                }
            }
        }
        out.sort(Comparator.comparing((IssueDetail d) -> nullSafe(d.coreId()))
                .thenComparing(d -> nullSafe(d.dataset())));
        return out;
    }

    /** Per-row projection shared by v1 {@code Issue_Details} and v2 {@code Findings} rows. */
    private record RowCells(int row, String usubjid, String seq, List<String> values)
    {
    }

    /**
     * Projects one slab row into the per-row cells ({@code row}, {@code USUBJID}, {@code SEQ},
     * positional {@code values}) shared by the v1 {@code Issue_Details} record and the v2
     * {@code Findings} rows. Reuses v1's exact USUBJID/SEQ/values semantics so both outputs agree.
     *
     * @param padEmpty
     *            whether an empty value list becomes {@code ["null"]} (Python parity, the frozen v1
     *            shape); v2 passes {@code false} when the finding lists name-only columns, where a
     *            padding token beside a {@code columns} list would read as a value of the first
     *            listed column — a record finding never lists one, so its rows stay byte-identical
     */
    private static RowCells extractRow(RowFindingSlab slab, int p, List<String> names,
            String domain, List<String> outputVars, boolean padEmpty)
    {
        Map<String, @Nullable String> values = slab.rowValues(p, names);
        String usubjid = values.getOrDefault("USUBJID", "");
        if (usubjid == null)
        {
            usubjid = "";
        }
        String seq = values.getOrDefault("SEQ", "");
        if (seq == null)
        {
            seq = "";
        }
        if (seq.isEmpty())
        {
            String v = values.get(domain.toUpperCase(Locale.ROOT) + "SEQ");
            seq = v != null ? v : "";
        }
        List<String> rowValues = new ArrayList<>(outputVars.size());
        for (String v : outputVars)
        {
            rowValues.add(processValue(values.get(v)));
        }
        if (rowValues.isEmpty() && padEmpty)
        {
            rowValues = List.of("null");
        }
        int row = slab.rowIndexAt(p) >= 0 ? slab.rowIndexAt(p) + 1 : 0;
        return new RowCells(row, usubjid, seq, rowValues);
    }


    /**
     * Builds the v2 {@code Findings} array — one object per {@link ValidationFinding}, carrying its
     * never-null {@code location} plus its multiple rows. Unlike v1 {@code Issue_Details} (which
     * drops zero-row findings for Python parity), v2 keeps dataset-scoped zero-row findings (engine
     * / dataset-load errors) as <em>virtual findings</em> with an empty {@code rows[]}; only global
     * / library-level findings (empty domain) are excluded by the domain guard. Sorted by
     * {@code (core_id, dataset)}.
     */
    private List<Map<String, Object>> buildCombinedFindings()
    {
        List<Map<String, Object>> out = new ArrayList<>();
        if (report == null)
        {
            return out;
        }
        // one JSON tree per descriptor INSTANCE: the findings of every rule that ran on one
        // cached view share the view's descriptor, so it is converted once
        IdentityHashMap<FindingMerge, Map<String, Object>> mergeTrees = new IdentityHashMap<>();
        for (ValidationReportMember member : report.getMembers())
        {
            String domain = member.getDomain();
            if (domain == null || domain.isEmpty())
            {
                continue;
            }
            String datasetLabel = datasetLabelFor(member);
            for (ValidationFinding finding : member.getFindings())
            {
                out.add(buildCombinedFinding(finding, domain, datasetLabel, mergeTrees));
            }
        }
        out.sort(Comparator.<Map<String, Object>, String> comparing(m -> nullSafe(m, FIELD_CORE_ID))
                .thenComparing(m -> nullSafe(m, "dataset")));
        return out;
    }


    private Map<String, Object> buildCombinedFinding(ValidationFinding finding, String domain,
            String datasetLabel, IdentityHashMap<FindingMerge, Map<String, Object>> mergeTrees)
    {
        RowFindingSlab slab = finding.getRows();
        List<String> names = finding.getVariableNames();
        List<String> outputVars = valuedOutputVariables(finding);
        List<String> namedColumns = finding.getNamedColumns();

        ValidationFindingLocation loc = finding.getLocation();
        List<String> keyVars = loc.getKeyVariableNames();
        // Owner Q-A (2026-10-05): a Group finding is located by its group variables; the anchor
        // row's USUBJID / SEQ describe the block's first flagged row, not the group, so v2 prints
        // them only when the column is one of the group variables — the one test the report table
        // and the data browser share (ValidationFindingLocation.isHiddenAnchorIdentity). v1 keeps
        // them (frozen, D66).
        boolean hideUsubjid = loc.isHiddenAnchorIdentity("USUBJID");
        boolean hideSeq = loc.isHiddenAnchorIdentity("SEQ");
        // PLAN-bugfix-engine-define GK (T3): the key channel is written when the key list is
        // non-empty OR the location is group-keyed — a Group finding on a dataset with no grouping
        // column has an EMPTY group key (the model keeps GROUP + [] on purpose, owner Q-A
        // 2026-10-05) and was the one lossy step: v2 dropped the channel, so the import was not
        // group-keyed and the hidden anchor read as lost cells. A non-group finding with no key
        // stays byte-identical (no key field at all).
        boolean keyed = !keyVars.isEmpty() || loc.isGroupKeyed();

        // the partner rows travel only with their merge, aligned 1:1 with the row slab
        FindingMerge merge = finding.getMerge();
        PartnerRowSlab partnerRows = merge == null ? null : finding.getPartnerRows();
        if (merge != null && partnerRows != null)
        {
            int parts = merge.getParts().size();
            if (partnerRows.occurrenceCount() != slab.rowCount()
                    || partnerRows.partCount() != parts)
            {
                throw new IllegalStateException("finding " + finding.getRuleId() + " on " + domain
                        + ": " + partnerRows + " is not aligned with " + slab.rowCount()
                        + " rows of a " + parts + "-part merge");
            }
        }

        List<Map<String, Object>> rows = new ArrayList<>(slab.rowCount());
        for (int p = 0, rc = slab.rowCount(); p < rc; p++)
        {
            RowCells c = extractRow(slab, p, names, domain, outputVars, namedColumns.isEmpty());
            Map<String, Object> rowMap = new LinkedHashMap<>();
            rowMap.put("row", c.row() > 0 ? c.row() : "");
            rowMap.put("USUBJID", hideUsubjid ? "" : c.usubjid());
            rowMap.put("SEQ", hideSeq ? "" : c.seq());
            // EC-40: the record key, omitted entirely when none resolved so the default
            // corej.findingKeys=off leaves this object byte-identical to a pre-EC-40 build.
            // D29/D66a (phase 5b): a Group-sensitivity finding always resolves a key — its
            // GROUP VARIABLES (keySource GROUP) — so v2 keys a group finding by the group
            // variables while v1, which never reads this channel, keeps anchoring at the
            // block's first flagged row (D66's deliberate v1 trait).
            if (keyed)
            {
                rowMap.put("keys", finding.getRowKeys(p)); // {} for an empty group key
            }
            rowMap.put("values", c.values());
            // PLAN-feature-finding-merge-view FMV-R4 / FMV-R5: the partner record of each part of
            // the finding's merge on this occurrence — positional with the merge's parts (a keyed
            // partner and its own SUPP part share a qualifier, so no object keyed by it), the
            // partner's 1-based real row or "" where none is recorded. Only on a row that names a
            // record, only when the finding holds partner rows: every other row object stays
            // byte-identical (the EC-40 `keys` precedent).
            if (partnerRows != null && c.row() > 0)
            {
                List<Object> rowPartners = new ArrayList<>(partnerRows.partCount());
                for (int part = 0; part < partnerRows.partCount(); part++)
                {
                    int partnerRow = partnerRows.rowAt(p, part);
                    rowPartners.add(partnerRow == PartnerRowSlab.NONE ? "" : partnerRow + 1);
                }
                rowMap.put(FIELD_PARTNERS, rowPartners);
            }
            rows.add(rowMap);
        }

        Map<String, Object> locMap = new LinkedHashMap<>();
        locMap.put("dataset", loc.getDataset());
        locMap.put("variables", loc.getVariableNames());
        if (keyed)
        {
            locMap.put("keyVariables", keyVars);
            locMap.put("keySource", loc.getKeySource());
        }

        boolean engineError = isEngineError(finding);
        String rawMessage = finding.getMessage();
        Map<String, Object> f = new LinkedHashMap<>();
        f.put(FIELD_CORE_ID, finding.getRuleId());
        f.put("message", engineError && rawMessage == null ? "" : rawMessage);
        f.put("executability", finding.getExecutability());
        f.put("dataset", datasetLabel);
        f.put("domain", domain);
        f.put("location", locMap);
        f.put("variables", outputVars);
        // PLAN-finding-values-record-level-only (owner Q-B, 2026-10-05): the raw columns the
        // finding lists BY NAME WITHOUT A VALUE — a dataset verdict's `RANDFL` beside its
        // `$RANDFL_Y_COUNT`, a per-variable finding's subject with no partner value. Additive and
        // finding-level (constant across the rows, so never repeated per row), emitted only when
        // non-empty: a record finding lists nothing and its object stays byte-identical (the EC-40
        // `keys` precedent). Never rendered into `values` — that array stays positional with
        // `variables`, and "name, no value" is a state of its own (V6).
        if (!namedColumns.isEmpty())
        {
            f.put(FIELD_COLUMNS, namedColumns);
        }
        // PLAN-feature-finding-merge-view FMV-R5: the merge the finding was evaluated on — the
        // descriptor's own JSON form, which the importer reads back into the same FindingMerge.
        // Additive and finding-level, emitted only for a finding of a merge: every other finding
        // object stays byte-identical, and a report without one stays Report_Version "2.0"
        // (FMV-R11, ReportSections.toCombinedExportDocument).
        if (merge != null)
        {
            f.put(FIELD_MERGE, mergeTrees.computeIfAbsent(merge, ReportAssembler::mergeTree));
        }
        f.put("rows", rows);
        return f;
    }

    /**
     * The v2 finding-level field carrying the merge the finding was evaluated on; see
     * {@link #buildCombinedFinding}. Its presence on any finding makes the document
     * {@code Report_Version "2.1"}.
     */
    public static final String FIELD_MERGE = "merge";

    /**
     * The v2 row-level field carrying the partner record of each part of the finding's
     * {@link #FIELD_MERGE}; see {@link #buildCombinedFinding}.
     */
    public static final String FIELD_PARTNERS = "partners";

    /** Renders a {@link FindingMerge} into the plain map / list tree the export document holds. */
    private static final com.fasterxml.jackson.databind.ObjectMapper MERGE_MAPPER = new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * A descriptor as the export document carries it: its JSON form as an unmodifiable tree of
     * maps, lists and scalars — the same shape a document parsed back from its bytes has, so a
     * fresh document and a recovered one compare equal.
     */
    private static Map<String, Object> mergeTree(FindingMerge merge)
    {
        Map<String, Object> tree = MERGE_MAPPER.convertValue(merge,
                new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String, Object>>()
                {
                });
        return java.util.Collections.unmodifiableMap(tree);
    }

    /**
     * The v2 finding-level field carrying the name-only columns; see {@link #buildCombinedFinding}.
     */
    public static final String FIELD_COLUMNS = "columns";

    /**
     * Builds the {@code Rules_Report} rows alone — the <b>summary-only</b> entry point
     * ({@code PLAN-report-v2-rule-metadata} §2.2, RM8): exactly the rows {@link #sections()}
     * carries, in the same {@code List<Map<String, Object>>} shape the writers consume, without
     * assembling the combined findings or the issue details (O(findings) memory).
     *
     * <p>
     * Inputs: the {@link #rules(Collection) rules}, the {@link #report(ValidationReport) report}
     * (one walk over the members' findings for the per-rule status, plus its executed ids and
     * skipped rules), the {@link #ruleRuntimesMillis(Map) rule runtimes} and the
     * {@link #conformance(Conformance) conformance} (for {@code relrec_key}). Extra memory is
     * O(rules). A row's keys are the v2 ones; the frozen v1 projection strips the v2-only keys in
     * {@link ReportSections#toExportDocument()}.
     * </p>
     *
     * <p>
     * A run result should call {@code StudyValidationResult.rulesReport()}, which wires this
     * assembler exactly as its {@code sections()} does.
     * </p>
     *
     * @return one row per supplied rule with a CORE id, plus one per orphan finding id, sorted by
     *         {@code core_id}; never {@code null}
     */
    public List<Map<String, Object>> rulesReport()
    {
        List<Map<String, Object>> out = new ArrayList<>();

        // Build per-rule status from the report. Rules referenced by the report but absent from
        // the supplied rule list are still emitted; rules supplied but never seen in the report
        // are reported as SUCCESS.
        Map<String, RuleStatus> statusByCoreId = buildStatusByCoreId();
        // Rules that were skipped somewhere and executed nowhere — the only ones that may report
        // SKIPPED. Findings always win, so this is consulted only when the rule produced none.
        Set<String> skippedEverywhere = buildSkippedEverywhereCoreIds();
        // D65: the three per-rule execution counts (executed / skipped / errored).
        Map<String, Integer> executionTotals = buildExecutionTotals();
        Map<String, Integer> skippedCounts = buildSkippedCounts();
        // RV-15 / RD-6: per rule, the data sets it executed on and the ones its cap cut; null when
        // the assembler has no execution summaries (unknown — the keys are then omitted)
        Map<String, RecheckFacts> recheck = buildRecheckFacts();

        // Emit one row per supplied rule. Status falls back to SUCCESS for rules that produced
        // no findings and were not skipped everywhere.
        Set<String> seen = new LinkedHashSet<>();
        for (Rule rule : rules)
        {
            String coreId = coreIdOf(rule);
            if (coreId == null)
            {
                continue;
            }
            seen.add(coreId);
            RuleStatus rs = statusByCoreId.get(coreId);
            String status = rs != null ? rs.status()
                    : skippedEverywhere.contains(coreId) ? STATUS_SKIPPED : STATUS_SUCCESS;
            // Rules with findings carry the message from the violation/error; rules with no
            // findings (SUCCESS) fall back to the rule's declared Outcome.Message so the report
            // tells consumers what the rule was checking — Python parity.
            String message = rs != null ? rs.message() : declaredMessageOf(rule);
            out.add(rulesReportRow(coreId, rule, status, message,
                    ruleRuntimesMillis.getOrDefault(coreId, -1L),
                    executionCounts(coreId, statusByCoreId, executionTotals, skippedCounts),
                    recheck == null ? null : recheck.getOrDefault(coreId, RecheckFacts.NONE)));
        }
        // Emit any orphan findings (in report, not in rules list).
        for (Map.Entry<String, RuleStatus> e : statusByCoreId.entrySet())
        {
            if (!seen.contains(e.getKey()))
            {
                // an orphan row (no rule) omits the re-check keys, as it omits relrec_key
                out.add(rulesReportRow(e.getKey(), null, e.getValue().status(),
                        e.getValue().message(), ruleRuntimesMillis.getOrDefault(e.getKey(), -1L),
                        executionCounts(e.getKey(), statusByCoreId, executionTotals, skippedCounts),
                        null));
            }
        }

        out.sort(Comparator.comparing(r -> nullSafe(r, FIELD_CORE_ID)));
        return out;
    }

    /**
     * D65 — one rule's three execution counts for {@code Rules_Report}: how often it
     * <b>executed</b> successfully (violations or a clean pass), was <b>skipped</b>, and
     * <b>errored</b>, each counted per (rule × dataset).
     */
    private record ExecutionCounts(int executed, int skipped, int errored)
    {
    }

    /**
     * Derives one rule's {@link ExecutionCounts} from the report (D65).
     *
     * <ul>
     * <li><b>errored</b> — the rule's {@code ENGINE_ERROR} findings, one per errored (rule ×
     * dataset) execution ({@code ValidationReportBuilder} emits exactly one per errored result). A
     * load-parked rule errors once per dataset it targeted, which is exactly SPEC §9's "counts as
     * {@code errored} once per targeted dataset".</li>
     * <li><b>executed</b> — occurrences in the report's executed multiset (one entry per
     * non-skipped execution, errored ones included) minus the errored count; clamped at zero for
     * error findings with no matching execution record (the synthetic dataset-load id).</li>
     * <li><b>skipped</b> — the rule's {@code Skipped_Rules} entries, all three channels
     * (execution-time skips, generation-time skips, and the absent scoped datasets of
     * {@code ScopeAbsence}). A rule whose only rows are absent-dataset rows and that executed
     * nowhere is therefore {@code SKIPPED}, never a false {@code SUCCESS} (D-AR-6).</li>
     * </ul>
     */
    private ExecutionCounts executionCounts(String coreId, Map<String, RuleStatus> statusByCoreId,
            Map<String, Integer> executionTotals, Map<String, Integer> skippedCounts)
    {
        RuleStatus rs = statusByCoreId.get(coreId);
        int errored = rs != null ? rs.erroredCount() : 0;
        int executed = Math.max(0, executionTotals.getOrDefault(coreId, 0) - errored);
        return new ExecutionCounts(executed, skippedCounts.getOrDefault(coreId, 0), errored);
    }

    /**
     * One rule's re-check facts for {@code Rules_Report} (RV-15 / RD-6): the sorted data sets its
     * execution status was {@code EXECUTED} on, and the sorted subset its findings cap cut.
     */
    private static final class RecheckFacts
    {

        /** A supplied rule with no execution row anywhere: it executed on no data set. */
        static final RecheckFacts NONE = new RecheckFacts();

        /** The data sets the rule's execution status was {@code EXECUTED} on, sorted. */
        final TreeSet<String> executed = new TreeSet<>();

        /** The subset of {@link #executed} its findings cap cut, sorted. */
        final TreeSet<String> capped = new TreeSet<>();

        /**
         * Per id merged into the rule, the data sets its own {@code Scope} covered, sorted (P51
         * B2).
         */
        final Map<String, TreeSet<String>> formers = new LinkedHashMap<>();
    }

    /**
     * Per CORE id, the data sets each rule executed on and the ones its cap truncated, from the
     * {@link #executionSummaries(List) execution summaries}; {@code null} when none were supplied.
     */
    private @Nullable Map<String, RecheckFacts> buildRecheckFacts()
    {
        List<DatasetExecutionSummary> summaries = executionSummaries;
        if (summaries == null)
        {
            return null;
        }
        Map<String, RecheckFacts> out = new LinkedHashMap<>();
        for (DatasetExecutionSummary s : summaries)
        {
            for (Map.Entry<String, List<String>> c : s.formerCoverage().entrySet())
            {
                RecheckFacts f = out.computeIfAbsent(c.getKey(), _ -> new RecheckFacts());
                for (String former : c.getValue())
                {
                    f.formers.computeIfAbsent(former, _ -> new TreeSet<>()).add(s.domain());
                }
            }
            for (DatasetExecutionSummary.RuleExecution e : s.ruleExecutions())
            {
                if (e.coreId() == null || !STATUS_EXECUTED.equals(e.status()))
                {
                    continue;
                }
                RecheckFacts f = out.computeIfAbsent(e.coreId(), _ -> new RecheckFacts());
                f.executed.add(s.domain());
                if (e.truncated())
                {
                    f.capped.add(s.domain());
                }
            }
        }
        return out;
    }


    /** Executions per CORE id — occurrences in the report's executed multiset (D65). */
    private Map<String, Integer> buildExecutionTotals()
    {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (report == null)
        {
            return out;
        }
        for (String coreId : report.getExecutedCoreIds())
        {
            if (coreId != null)
            {
                out.merge(coreId, 1, Integer::sum);
            }
        }
        return out;
    }


    /**
     * {@code PLAN-corej-engine-sdtm-increment-gaps} G-350 V3: the distinct store-state reasons
     * (ENG-D23 arms 1, 2 and 3) among the skipped rules, joined in first-seen order — or
     * {@code null} when no rule took one of those arms, so a run that needs no codetable gains no
     * header key.
     *
     * <p>
     * Review REV-A L4: read off the reason text, anchored — a clause counts only where it follows
     * the function's own lead ({@code codetable_terms: }, as {@code RuleRunner} writes a codetable
     * SKIP, whole-rule or per level) and begins with an arm's constant, and arm 3's codetable id is
     * read as one token, so a multi-level message's later clauses never leak into the header. A
     * structural marker was not taken: the only channel from a run to this header is
     * {@code SkippedRuleEntry}'s reason string (cumba-datatable, shared with the OSS twin and the
     * report formats), so a marker would be a cross-repo change of that report entry.
     * </p>
     */
    private @Nullable String codetableState()
    {
        if (report == null)
        {
            return null;
        }
        Set<String> states = new LinkedHashSet<>();
        for (SkippedRuleEntry e : report.getSkippedRules())
        {
            String reason = e.getReason();
            if (reason != null)
            {
                collectCodetableStates(reason, states);
            }
        }
        return states.isEmpty() ? null : String.join("; ", states);
    }


    /**
     * The arm 1–3 states of one skip reason, each after a {@code codetable_terms: } lead, and
     * UG-4's newer-build reason up to its closing {@code ")"} (both revisions).
     */
    private static void collectCodetableStates(String aReason, Set<String> aStates)
    {
        String lead = CodetableTerms.NAME + ": ";
        for (int at = aReason.indexOf(lead); at >= 0; at = aReason.indexOf(lead, at + 1))
        {
            int from = at + lead.length();
            if (aReason.startsWith(CodetableAnswer.NOT_SEEDED, from))
            {
                aStates.add(CodetableAnswer.NOT_SEEDED);
            }
            else if (aReason.startsWith(CodetableAnswer.OUTDATED, from))
            {
                aStates.add(CodetableAnswer.OUTDATED);
            }
            else if (aReason.startsWith(CodetableAnswer.NEWER_READER, from))
            {
                // PLAN-engine-corpus-unowned-gaps UG-4 (F4-6): "… (reader revision n > m)"
                int close = aReason.indexOf(')', from + CodetableAnswer.NEWER_READER.length());
                if (close > 0)
                {
                    aStates.add(aReason.substring(from, close + 1));
                }
            }
            else if (aReason.startsWith(CodetableAnswer.NO_EDITION, from))
            {
                int idFrom = from + CodetableAnswer.NO_EDITION.length();
                int idTo = idFrom;
                while (idTo < aReason.length() && Character.isLetterOrDigit(aReason.charAt(idTo)))
                {
                    idTo++;
                }
                if (idTo > idFrom)
                {
                    aStates.add(CodetableAnswer.NO_EDITION + aReason.substring(idFrom, idTo));
                }
            }
        }
    }


    /** Skip entries per CORE id — both skip channels count, per (rule × dataset) pair (D65). */
    private Map<String, Integer> buildSkippedCounts()
    {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (report == null)
        {
            return out;
        }
        for (SkippedRuleEntry e : report.getSkippedRules())
        {
            if (e.getCoreId() != null)
            {
                out.merge(e.getCoreId(), 1, Integer::sum);
            }
        }
        return out;
    }


    /**
     * Builds the {@code Skipped_Rules} section: one row per skipped (rule × dataset) pair, in the
     * report's insertion order. {@code reason} carries the runner's full status message for
     * execution-time skips (e.g. {@code "Rule skipped — no Library access"}) and the scope
     * describer's text verbatim for generation-time skips (e.g. {@code "domain EX not in
     * Scope.Domains.Include [AE, CM]"}, or the run-level {@code "use case NONCLIN not in
     * Scope.Use_Case [INDH]"}, one row per target dataset), and the absent-dataset record's text
     * for the third channel ({@code ScopeAbsence}: one row per dataset a rule's
     * {@code Scope.Domains.Include} names explicitly and the study lacks, after the dataset and
     * study rows; its {@code dataset} names no {@code Dataset_Details} row).
     */
    private List<Map<String, Object>> buildSkippedRules()
    {
        List<Map<String, Object>> out = new ArrayList<>();
        if (report == null)
        {
            return out;
        }
        for (SkippedRuleEntry e : report.getSkippedRules())
        {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put(FIELD_CORE_ID, e.getCoreId());
            m.put("dataset", e.getDataset());
            m.put("reason", e.getReason());
            out.add(m);
        }
        return out;
    }


    /**
     * The CORE ids that may report {@code SKIPPED} in {@code Rules_Report}: those carrying at least
     * one {@code Skipped_Rules} entry and <b>no</b> recorded execution anywhere in the run.
     *
     * <p>
     * Skipping is a per-(rule × dataset) verdict, so a skip entry on its own says nothing about the
     * rule as a whole. The report's executed set — every rule that reached the runner and was not
     * skipped, whether or not it produced a finding — is what separates the two cases:
     * </p>
     * <ul>
     * <li><b>skipped everywhere</b> ⇒ {@code SKIPPED}: the rule genuinely never ran, and reporting
     * {@code SUCCESS} would be a false assurance ("checked, no problem" where the truth is "could
     * not check");</li>
     * <li><b>skipped on some datasets, executed on others</b> ⇒ {@code SUCCESS}: the rule
     * <em>did</em> run and found nothing. Rolling that up to {@code SKIPPED} would hide a real
     * execution, and no information is lost — every {@code (core_id, dataset, reason)} triple stays
     * in {@code Skipped_Rules}.</li>
     * </ul>
     *
     * <p>
     * All three skip channels feed this: execution-time skips (a rule the runner declined to
     * evaluate), generation-time skips (a rule whose scope did not match the dataset, filtered out
     * before execution) and the absent scoped datasets ({@code ScopeAbsence}: a dataset the rule's
     * scope names and the study lacks). They are indistinguishable here by design — a rule skipped
     * only through the second or third channel never ran either. The third is what turns a rule of
     * a run without a target dataset for it from a false {@code SUCCESS} into {@code SKIPPED}.
     * </p>
     */
    private Set<String> buildSkippedEverywhereCoreIds()
    {
        if (report == null)
        {
            return Set.of();
        }
        List<SkippedRuleEntry> skipped = report.getSkippedRules();
        if (skipped.isEmpty())
        {
            return Set.of();
        }
        Set<String> executed = new LinkedHashSet<>(report.getExecutedCoreIds());
        Set<String> out = new LinkedHashSet<>();
        for (SkippedRuleEntry e : skipped)
        {
            String coreId = e.getCoreId();
            if (coreId != null && !executed.contains(coreId))
            {
                out.add(coreId);
            }
        }
        return out;
    }


    /**
     * Walks the validation report and collects per-rule status keyed by core id. Engine errors win
     * over issue-reported when the same rule is seen multiple times.
     */
    private Map<String, RuleStatus> buildStatusByCoreId()
    {
        Map<String, RuleStatus> statusByCoreId = new LinkedHashMap<>();
        if (report == null)
        {
            return statusByCoreId;
        }
        for (ValidationReportMember member : report.getMembers())
        {
            String domain = member.getDomain();
            if (domain == null || domain.isEmpty())
            {
                continue;
            }
            for (ValidationFinding finding : member.getFindings())
            {
                mergeFindingStatus(statusByCoreId, finding);
            }
        }
        return statusByCoreId;
    }


    private void mergeFindingStatus(Map<String, RuleStatus> statusByCoreId,
            ValidationFinding finding)
    {
        String coreId = finding.getRuleId();
        if (coreId == null)
        {
            return;
        }
        RuleStatus status = statusByCoreId.computeIfAbsent(coreId, _ -> new RuleStatus());
        if (isEngineError(finding))
        {
            // Engine error wins over issue reported — and per-binding / per-dataset error
            // messages ACCUMULATE rather than overwrite (D65a / SPEC §9): a cursor rule may
            // error for variable C on one dataset and for variable D on another, and D41 rules
            // "the report must say WHICH variable errored" — an overwrite kept only the last.
            status.recordError(finding.getMessage());
        }
        else
        {
            status.recordIssue(finding.getMessage());
        }
    }


    private Map<String, Object> rulesReportRow(@Nullable String coreId, @Nullable Rule rule,
            String status, @Nullable String message, long runtimeMs, ExecutionCounts counts,
            @Nullable RecheckFacts recheck)
    {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(FIELD_CORE_ID, coreId);
        // RV-7 (owner 2026-11-03, "yes agreed" — v1 and v2): the rule's own Core.Version, so a
        // consumer can tell a changed rule (ruling 2: rule id + version is immutable). It was the
        // constant "1", wrong for every rule at a higher version. The key is unchanged, so the
        // frozen v1 SHAPE is untouched; only the value became true.
        m.put("version", ruleVersionOf(rule));
        // RSD-C17: the content hash of the entry the rule was loaded from, so a reader can tell the
        // rule as run from another rule of the same id. ⛔ v2-only; absent when not known (an
        // orphan row, a run that supplied no hashes), never null.
        String ruleHash = rule != null && coreId != null ? ruleHashes.get(coreId) : null;
        if (ruleHash != null)
        {
            m.put(ReportSections.RULE_HASH, ruleHash);
        }
        m.put("cdisc_rule_id", collectRuleIds(rule, "CDISC"));
        m.put("fda_rule_id", collectRuleIds(rule, "FDA"));
        // PLAN-report-v2-rule-metadata (RM2/RM3/RM7): the PMDA ids and the rule's DECLARED
        // severity — never its findings' levels (a multi-level rule reports WARNING / INFO
        // findings under a declared Error). ⛔ v2-only like the counts: stripped by
        // ReportSections.toExportDocument. An orphan row (no rule) omits both, as relrec_key.
        if (rule != null)
        {
            m.put(ReportSections.PMDA_RULE_ID, collectRuleIds(rule, "PMDA"));
        }
        m.put("message", message);
        m.put("status", status);
        if (rule != null)
        {
            m.put(ReportSections.RULE_SEVERITY, rule.effectiveSeverity().getJsonValue());
        }
        // Summed per-rule runtime in ms across the datasets this rule ran on (-1 = not measured).
        m.put("runtime_ms", runtimeMs);
        // D65: the three per-rule execution counts, per (rule × dataset). ⛔ v2-only — v1 is
        // FROZEN (owner ruling 2026-08-11), so ReportSections.toExportDocument strips these
        // three keys again, exactly as it strips Numeric_Tolerance_Digits.
        m.put(ReportSections.RULES_EXECUTED_COUNT, counts.executed());
        m.put(ReportSections.RULES_SKIPPED_COUNT, counts.skipped());
        m.put(ReportSections.RULES_ERRORED_COUNT, counts.errored());
        // OD-9 / FU-4 (a): a rule with a forward RELREC entry states the key its RELREC merge
        // paired on. ⛔ v2-only like the counts (owner: "v2 only"); stripped by the same
        // projection. Absent — not null — on every other row, so a non-RELREC row is unchanged.
        if (rule != null && RelrecEntries.spec(rule.getMatchDatasets()) != null)
        {
            m.put(ReportSections.RELREC_KEY, relrecKeyOf(mergeStandard()));
        }
        // RV-15 / RD-6: the re-check facts. ⛔ v2-only like the counts. Omitted (not []) without
        // execution summaries and on an orphan row: absent = unknown, [] = executed nowhere.
        if (recheck != null)
        {
            m.put(ReportSections.RULES_EXECUTED_DATASETS, List.copyOf(recheck.executed));
            m.put(ReportSections.RULES_CAPPED_DATASETS, List.copyOf(recheck.capped));
            // P51 B2: the ids merged into this rule and the data sets each one's own Scope
            // covered. ⛔ v2-only like the counts; absent on a rule nothing was merged into
            if (rule != null && !rule.getFormerScopes().isEmpty())
            {
                List<Map<String, Object>> formers = new ArrayList<>();
                for (net.cumba.corej.core.model.FormerScope f : rule.getFormerScopes())
                {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", f.id());
                    row.put("class", f.mapClass());
                    TreeSet<String> covered = recheck.formers.get(f.id());
                    row.put("datasets", covered == null ? List.of() : List.copyOf(covered));
                    formers.add(row);
                }
                m.put(ReportSections.RULES_FORMER_RULE_IDS, formers);
            }
        }
        return m;
    }


    /**
     * The {@code Rules_Report} {@code version} of a row (RV-7): the rule's declared
     * {@code Core.Version}; {@code "1"} when the rule declares none (the corpus default, and what
     * the row said before); {@code ""} on an orphan row, whose rule the run did not supply.
     */
    private static String ruleVersionOf(@Nullable Rule rule)
    {
        if (rule == null)
        {
            return "";
        }
        net.cumba.corej.core.model.RuleCore core = rule.getCore();
        String version = core != null ? core.getVersion() : null;
        return version == null || version.isBlank() ? "1" : version.strip();
    }


    /**
     * The standard the run's RELREC merges read their relationships under — the conformance's
     * {@code Standard} (the run standard's name, {@code StudyValidationService}'s
     * {@code runStandard.standard()}) through {@link MergeStandard#ofStandardName}; for a
     * {@code tig} conformance the family of its {@code Sub_Standard} leg
     * ({@link TigLegs#familyOfLeg}, {@code PLAN-engine-tig-standard-runs} X-39); for any other run
     * the conformance's {@code Version} too ({@link TigLegs#mergeStandardOf}: SENDIG 3.0 is
     * {@link MergeStandard#SEND_3_0}, EG-CG-W5R-1). That is exactly
     * {@code StudyValidationService.mergeStandardOf} on the same strings: the merge and the report
     * cannot disagree. {@link MergeStandard#UNKNOWN} with no conformance.
     */
    private MergeStandard mergeStandard()
    {
        if (conformance == null)
        {
            return MergeStandard.ofStandardName(null);
        }
        return TigLegs.mergeStandardOf(conformance.standard, conformance.version,
                conformance.subStandard);
    }


    /**
     * The RELREC key a forward {@code RELREC} merge pairs the related records on under
     * {@code aStandard}, as {@code Rules_Report} states it (OD-9): SDTMIG 3.4 sec. 8.2's
     * {@code (STUDYID, USUBJID, RELID)}, SENDIG 3.1.1 sec. 8.2's {@code (STUDYID, RELID)}, SENDIG
     * 3.0 sec. 8.3's {@code (STUDYID, RELID)} with two subject rows related only within one
     * {@code USUBJID} (EG-CG-W5R-1), and under {@link MergeStandard#UNKNOWN} the inference the
     * merge applied, spelled out — the assembler never sees the data, so it states the rule, not
     * its outcome.
     *
     * @param aStandard
     *            the run's merge standard
     * @return the key statement
     */
    static String relrecKeyOf(MergeStandard aStandard)
    {
        return switch (aStandard)
        {
        case SDTM -> "STUDYID, USUBJID, RELID";
        case SEND -> "STUDYID, RELID";
        case SEND_3_0 -> "STUDYID, RELID; subject rows relate within one USUBJID,"
                + " pool rows within one POOLID";
        case UNKNOWN -> "inferred from the data: STUDYID, RELID when RELREC carries POOLID,"
                + " else STUDYID, USUBJID, RELID";
        };
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------


    /**
     * Resolves the {@code dataset} string emitted into {@code Issue_Summary} /
     * {@code Issue_Details}. Prefers the source file name (e.g. {@code "ae.xpt"}) for parity with
     * the Python report; falls back to the upper-cased domain when the member carries no file name
     * (library-level findings, synthesised members).
     */
    private static String datasetLabelFor(ValidationReportMember member)
    {
        String fileName = member.getFileName();
        if (fileName != null && !fileName.isEmpty())
        {
            return fileName;
        }
        return member.getDomain();
    }


    /**
     * The finding's variables that carry a value — its schema without the stable row-identity
     * columns. Positional with every row's {@code values}; what v2 prints as {@code variables}.
     */
    private static List<String> valuedOutputVariables(ValidationFinding finding)
    {
        // Schema is on the finding itself now; exclude the stable row-identity columns.
        Set<String> out = new LinkedHashSet<>();
        for (String name : finding.getVariableNames())
        {
            if ("USUBJID".equalsIgnoreCase(name) || "SEQ".equalsIgnoreCase(name))
            {
                continue;
            }
            out.add(name);
        }
        return new ArrayList<>(out);
    }


    /**
     * v1's {@code variables}: the valued variables and the columns the finding lists by name
     * without a value. The frozen format has no name-only state, so {@link #extractRow} prints its
     * sanctioned {@code "null"} token for them (owner Q-B, 2026-10-05).
     *
     * <p>
     * <b>Shape-stable</b> (P2 review LOW-1; coordinator decision, under Q-B's "v1 frozen, the name
     * kept with its token"): a non-record finding's {@code variables} read in the order the last
     * release printed — the rule's {@code Output_Variables} order — so the name-only names are
     * interleaved at the position of the authored / effective entry that names them
     * ({@link FindVars#entryNames}: the name itself, a {@code --} entry, a template / glob), not
     * appended after the valued ones. Each list keeps its own order; a name no entry names stays
     * behind its predecessor in its own list, and a leading one behind every valued name. The
     * finding model carries the two lists separately, so the order comes from the supplied
     * {@link #rules} (by CORE id); without the rule the names are appended (the pre-LOW-1 form).
     * And the identity columns v1 strips from the valued ones ({@code USUBJID}, {@code SEQ}) are
     * stripped from the named ones too — v1 never printed {@code USUBJID} in {@code variables}, so
     * it never prints it with {@code "null"} either. A record finding lists nothing by name: its
     * {@code variables} are unchanged.
     * </p>
     */
    private List<String> v1OutputVariables(ValidationFinding finding)
    {
        List<String> valued = valuedOutputVariables(finding);
        List<String> named = new ArrayList<>(finding.getNamedColumns().size());
        for (String name : finding.getNamedColumns())
        {
            if (!isV1Identity(name) && !valued.contains(name) && !named.contains(name))
            {
                named.add(name);
            }
        }
        if (named.isEmpty())
        {
            return valued;
        }
        Rule rule = finding.getRuleId() != null ? ruleByCoreId().get(finding.getRuleId()) : null;
        List<String> effective = rule != null ? rule.effectiveOutputVariablesOrAuthored() : null;
        if (effective == null || effective.isEmpty())
        {
            List<String> out = new ArrayList<>(valued);
            out.addAll(named);
            return out;
        }
        return interleaveByEntryOrder(valued, named, effective);
    }


    /** The identity columns v1 prints in their own fields, never in {@code variables}. */
    private static boolean isV1Identity(String name)
    {
        return "USUBJID".equalsIgnoreCase(name) || "SEQ".equalsIgnoreCase(name);
    }


    /**
     * Merges two lists, each in its own order, by the position of the first {@code effective} entry
     * naming each element ({@link FindVars#entryNames}). An element no entry names takes its
     * predecessor's position in its own list (a leading one of {@code first}: before everything; a
     * leading one of {@code second}: after everything); on equal positions {@code first} wins.
     */
    static List<String> interleaveByEntryOrder(List<String> first, List<String> second,
            List<String> effective)
    {
        int[] firstRank = carriedRanks(first, effective, -1);
        int[] secondRank = carriedRanks(second, effective, Integer.MAX_VALUE);
        List<String> out = new ArrayList<>(first.size() + second.size());
        int i = 0;
        int j = 0;
        while (i < first.size() || j < second.size())
        {
            boolean takeFirst = j >= second.size()
                    || (i < first.size() && firstRank[i] <= secondRank[j]);
            out.add(takeFirst ? first.get(i++) : second.get(j++));
        }
        return out;
    }


    private static int[] carriedRanks(List<String> names, List<String> effective, int leading)
    {
        int[] ranks = new int[names.size()];
        int carried = leading;
        for (int k = 0; k < names.size(); k++)
        {
            int rank = rankOf(names.get(k), effective);
            carried = rank >= 0 ? rank : carried;
            ranks[k] = carried;
        }
        return ranks;
    }


    private static int rankOf(String name, List<String> effective)
    {
        for (int k = 0; k < effective.size(); k++)
        {
            if (FindVars.entryNames(effective.get(k), name))
            {
                return k;
            }
        }
        return -1;
    }


    /** The supplied rules by CORE id (the first of a duplicated id), built on first use. */
    private Map<String, Rule> ruleByCoreId()
    {
        if (rulesByCoreId == null)
        {
            Map<String, Rule> m = new java.util.HashMap<>();
            for (Rule r : rules)
            {
                String id = coreIdOf(r);
                if (id != null)
                {
                    m.putIfAbsent(id, r);
                }
            }
            rulesByCoreId = m;
        }
        return rulesByCoreId;
    }


    /**
     * Mirrors Python {@code BaseReportData.process_values}: nulls and blanks become the literal
     * string {@code "null"}, otherwise the trimmed value is kept.
     *
     * <p>
     * Right-trim only: leading whitespace is intentional data and must be preserved in the report
     * (a rule that flags text variables with leading spaces reports the offending value — without
     * preserving them, every flagged value would render with the leading whitespace stripped and
     * the finding would be useless to investigate). Trailing whitespace is fixed-width padding from
     * the source format and is safe to strip for report-display purposes.
     * </p>
     *
     * <p>
     * ⭐ <b>The {@code "null"} token is the sanctioned v1 spelling</b> (owner, 2026-10-05,
     * {@code PLAN-output-variable-null-key-provenance} Q-new: <i>"#2: yes"</i>). v1
     * {@code Issue_Details} is a frozen external format whose positional value array cannot omit an
     * entry, so every value-less cell — {@code null} (an entry the finding omits: an absent column,
     * the deferred present-column state), {@code ""} (a char typed default) and NaN — prints
     * {@code "null"}, and that is kept: a null-key change must not alter this rendering. ⚠ This
     * method is shared by v1 and v2 ({@link #extractRow}). A column a finding lists <em>by name
     * without a value</em> never reaches it on v2 — such a column is not in {@code variables} but
     * in the finding-level {@link #FIELD_COLUMNS} — and reaches it on v1 only through
     * {@link #v1OutputVariables}, where the {@code "null"} token IS the sanctioned v1 rendering
     * (owner Q-B, 2026-10-05; V6 waived for v1 only). The XLSX {@code Issue Details} sheet is fed
     * from the v2 {@code Findings} since the same ruling.
     * </p>
     */
    private static String processValue(@Nullable String value)
    {
        if (value == null)
        {
            return "null";
        }
        String trimmed = value.stripTrailing();
        if (trimmed.isEmpty() || trimmed.equalsIgnoreCase("nan"))
        {
            return "null";
        }
        return trimmed;
    }


    private static boolean isEngineError(ValidationFinding finding)
    {
        return finding.getKind() == net.cumba.datatable.report.FindingKind.ENGINE_ERROR;
    }


    private static @Nullable String coreIdOf(Rule rule)
    {
        return rule == null ? null : rule.effectiveId();
    }


    /**
     * Returns the rule's declared {@code Outcome.Message}, or {@code null} when the rule has no
     * outcome / no message. Used as the {@code Rules_Report.message} fallback for SUCCESS rows so
     * the report carries the rule's intent text on every row, matching Python's behaviour.
     */
    private static @Nullable String declaredMessageOf(Rule rule)
    {
        if (rule == null || rule.getOutcome() == null)
        {
            return null;
        }
        return rule.getOutcome().getMessage();
    }


    /**
     * Joins the published rule ids for the given organization, sorted and comma-separated. Mirrors
     * {@code RuleValidationResult._get_rule_ids}.
     *
     * <p>
     * This is the oracle for the {@code cdisc_rule_id} / {@code fda_rule_id} columns of the xlsx
     * Rules Report, of the JSON report's {@code Rules_Report}, and of {@code GET
     * /api/checks/{id}/rules}, and for the v2-only {@code pmda_rule_id} column of the first two
     * ({@code PLAN-report-v2-rule-metadata}). It is <b>public rather than private</b> so
     * {@code ReleasedRuleIdColumnsTest} (in {@code corej-rules}, which owns the corpus) can assert
     * that a released package and its authored source produce identical columns — the whole
     * justification for the §10 strip of {@code plans/done/PLAN-rules-corpus-build-integration.md}.
     * Computing the columns a second way in the test would have guarded the copy, not the code.
     * </p>
     *
     * @param rule
     *            the rule, or {@code null}
     * @param organization
     *            the publishing organization, e.g. {@code "CDISC"}, {@code "FDA"} or {@code "PMDA"}
     * @return the ids, comma-separated and sorted; empty when there are none
     */
    public static String collectRuleIds(@Nullable Rule rule, String organization)
    {
        if (rule == null)
        {
            return "";
        }
        List<Authority> authorities = rule.getAuthorities();
        if (authorities == null)
        {
            return "";
        }
        Set<String> ids = new TreeSet<>();
        for (Authority authority : authorities)
        {
            if (!organization.equals(authority.getOrganization()))
            {
                continue;
            }
            collectRuleIdsFromAuthority(authority, ids);
        }
        return String.join(", ", ids);
    }


    /**
     * ⛔⛔ <b>Both authority shapes, and neither may be assumed absent.</b> A released package
     * carries the flat {@code Rule_Ids} and no {@code Standards} at all
     * ({@code ReleaseShapeTrimmer}); the authored source, the retired CDISC-Library ingestion path
     * ({@code LibraryRuleMapper}, cache P4) and the rule editor carry the nested tree and no
     * {@code Rule_Ids}. This method used to {@code return} on a null {@code Standards}, which
     * silently blanked both report columns for every released rule — no exception, no log, because
     * an unbound {@code Rule_Ids} key is swallowed by {@code Rule}'s {@code @JsonAnySetter} and
     * {@code FAIL_ON_UNKNOWN_PROPERTIES} is off.
     */
    private static void collectRuleIdsFromAuthority(Authority authority, Set<String> ids)
    {
        List<String> flat = authority.getRuleIds();
        if (flat != null)
        {
            for (String id : flat)
            {
                if (id != null)
                {
                    ids.add(id);
                }
            }
        }
        if (authority.getStandards() == null)
        {
            return;
        }
        for (AuthorityStandard standard : authority.getStandards())
        {
            if (standard.getReferences() == null)
            {
                continue;
            }
            for (Reference reference : standard.getReferences())
            {
                RuleIdentifier ri = reference.getRuleIdentifier();
                if (ri != null && ri.getId() != null)
                {
                    ids.add(ri.getId());
                }
            }
        }
    }


    private static void putIfNotNull(Map<String, @Nullable Object> m, String key,
            @Nullable Object value)
    {
        if (value != null)
        {
            m.put(key, value);
        }
    }


    private static String nullSafe(Map<String, Object> m, String key)
    {
        Object v = m.get(key);
        return v != null ? v.toString() : "";
    }


    private static String nullSafe(@Nullable String s)
    {
        return s != null ? s : "";
    }

    // ------------------------------------------------------------------
    // Value types
    // ------------------------------------------------------------------

    /**
     * Conformance metadata describing the validation run. All fields are optional; null values are
     * omitted from the output (except {@code Issue_Limit_Per_Sheet} which is always emitted as
     * null, {@code CT_Version} which defaults to {@code ""}, and the two issue-limit keys, which
     * render {@code "None"} when no finite cap is stated).
     *
     * <p>
     * {@link Builder#issueLimitPerRule(Integer)} is the per-(rule × dataset) findings cap the run
     * applied ({@code LibraryValidator#getMaxErrorsPerRule()}); {@code Issue_Limit_Per_Dataset} is
     * derived from it ({@code "True"} for any finite cap), because the engine's cap is always per
     * dataset and a setter that could contradict that would be one more way for the header to lie.
     * </p>
     */
    public static final class Conformance
    {

        private final @Nullable String reportGeneration;

        private final @Nullable Double totalRuntimeSeconds;

        private final @Nullable String coreEngineVersion;

        private final @Nullable Integer issueLimitPerRule;

        private final @Nullable String standard;

        private final @Nullable String subStandard;

        private final @Nullable String version;

        private final @Nullable String tigUseCase;

        private final @Nullable String ctVersion;

        private final @Nullable String ctDeclarationMismatch;

        private final @Nullable String defineXmlVersion;

        private final @Nullable String libraryMetadataBasis;

        private final @Nullable String uniiVersion;

        private final @Nullable String medRtVersion;

        private final @Nullable String meddraVersion;

        private final @Nullable String whodrugVersion;

        private final @Nullable String snomedVersion;

        private final @Nullable String loincVersion;

        private final @Nullable String neoplasmVersion;

        private final @Nullable String hgncVersion;

        private final @Nullable String dictionaryBasis;

        private final @Nullable String defineMetadataBasis;

        private final @Nullable String rulesCorpusCommit;

        private final @Nullable String rulesCorpusVersion;

        private final boolean rulesCorpusDirty;

        private Conformance(Builder b)
        {
            reportGeneration = b.reportGeneration;
            totalRuntimeSeconds = b.totalRuntimeSeconds;
            coreEngineVersion = b.coreEngineVersion;
            issueLimitPerRule = b.issueLimitPerRule;
            standard = b.standard;
            subStandard = b.subStandard;
            version = b.version;
            tigUseCase = b.tigUseCase;
            ctVersion = b.ctVersion;
            ctDeclarationMismatch = b.ctDeclarationMismatch;
            defineXmlVersion = b.defineXmlVersion;
            libraryMetadataBasis = b.libraryMetadataBasis;
            uniiVersion = b.uniiVersion;
            medRtVersion = b.medRtVersion;
            meddraVersion = b.meddraVersion;
            whodrugVersion = b.whodrugVersion;
            snomedVersion = b.snomedVersion;
            loincVersion = b.loincVersion;
            neoplasmVersion = b.neoplasmVersion;
            hgncVersion = b.hgncVersion;
            dictionaryBasis = b.dictionaryBasis;
            defineMetadataBasis = b.defineMetadataBasis;
            rulesCorpusCommit = b.rulesCorpusCommit;
            rulesCorpusVersion = b.rulesCorpusVersion;
            rulesCorpusDirty = b.rulesCorpusDirty;
        }


        /**
         * D13 item 1 — the run-level dictionary degradation line, or {@code null} on a run whose
         * every dictionary rule could be answered. Exposed so the CLI (Phase 6b) can print the same
         * line to stderr that the report carries as {@code Dictionary_Basis}.
         */
        public @Nullable String dictionaryBasis()
        {
            return dictionaryBasis;
        }


        /**
         * Define-ct plan §4.2 — the run-level CT declaration mismatch note, or {@code null} (the
         * normal case) when the Define-XML declares no CT packages or declaration and selection
         * agree. Exposed so the CLI can print the same line to stderr that the report carries as
         * {@code CT_Declaration_Mismatch}, exactly like {@link #dictionaryBasis()}. The other
         * surfaces do not read it here: the XLSX writer and the REST projection read the section
         * map by key (PLAN-report-conformance-fields R2/R4).
         */
        public @Nullable String ctDeclarationMismatch()
        {
            return ctDeclarationMismatch;
        }


        /** Starts an empty {@link Builder}; every field is optional. */
        public static Builder builder()
        {
            return new Builder();
        }

        /**
         * Fluent builder of a {@link Conformance}. Every setter is optional and the last call wins;
         * an unset field is omitted from {@code Conformance_Details} except where
         * {@link Conformance} documents a fixed rendering.
         */
        public static final class Builder
        {

            private @Nullable String reportGeneration;

            private @Nullable Double totalRuntimeSeconds;

            private @Nullable String coreEngineVersion;

            private @Nullable Integer issueLimitPerRule;

            private @Nullable String standard;

            private @Nullable String subStandard;

            private @Nullable String version;

            private @Nullable String tigUseCase;

            private @Nullable String ctVersion;

            private @Nullable String ctDeclarationMismatch;

            private @Nullable String defineXmlVersion;

            private @Nullable String libraryMetadataBasis;

            private @Nullable String uniiVersion;

            private @Nullable String medRtVersion;

            private @Nullable String meddraVersion;

            private @Nullable String whodrugVersion;

            private @Nullable String snomedVersion;

            private @Nullable String loincVersion;

            private @Nullable String neoplasmVersion;

            private @Nullable String hgncVersion;

            private @Nullable String dictionaryBasis;

            private @Nullable String defineMetadataBasis;

            private @Nullable String rulesCorpusCommit;

            private @Nullable String rulesCorpusVersion;

            private boolean rulesCorpusDirty;

            /**
             * The {@code Report_Generation} timestamp text, emitted verbatim; when {@code null},
             * the assembler stamps the current UTC time as {@code yyyy-MM-dd'T'HH:mm:ss}.
             */
            public Builder reportGeneration(@Nullable String s)
            {
                reportGeneration = s;
                return this;
            }


            /**
             * The run's total wall time in seconds, emitted as {@code Total_Runtime} with two
             * decimals and a {@code " seconds"} suffix; when never set, the key is omitted.
             */
            public Builder totalRuntimeSeconds(double s)
            {
                totalRuntimeSeconds = s;
                return this;
            }


            /**
             * The engine version, emitted as {@code CORE_Engine_Version}; omitted when
             * {@code null}.
             */
            public Builder coreEngineVersion(@Nullable String s)
            {
                coreEngineVersion = s;
                return this;
            }


            /**
             * The per-(rule × dataset) findings cap the run applied. {@code null} = not stated;
             * {@link Integer#MAX_VALUE} or {@code <= 0} = unlimited. A finite value renders as its
             * decimal text with {@code Issue_Limit_Per_Dataset = "True"}; anything else renders
             * both keys as {@code "None"}.
             */
            public Builder issueLimitPerRule(@Nullable Integer aCap)
            {
                issueLimitPerRule = aCap;
                return this;
            }


            /**
             * The validated standard, emitted upper-cased as {@code Standard}; omitted when
             * {@code null}.
             */
            public Builder standard(@Nullable String s)
            {
                standard = s;
                return this;
            }


            /** The sub-standard, emitted as {@code Sub_Standard}; omitted when {@code null}. */
            public Builder subStandard(@Nullable String s)
            {
                subStandard = s;
                return this;
            }


            /**
             * The standard version, emitted as {@code Version} with a {@code V} prefix and every
             * {@code -} replaced by {@code .} (e.g. {@code 3-4} renders {@code V3.4}); omitted when
             * {@code null}.
             */
            public Builder version(@Nullable String s)
            {
                version = s;
                return this;
            }


            /** The TIG use case, emitted as {@code TIG_Use_Case}; omitted when {@code null}. */
            public Builder tigUseCase(@Nullable String s)
            {
                tigUseCase = s;
                return this;
            }


            /**
             * The controlled-terminology version, emitted as {@code CT_Version}; {@code null}
             * renders as {@code ""} (the key is always present).
             */
            public Builder ctVersion(@Nullable String s)
            {
                ctVersion = s;
                return this;
            }


            /**
             * Define-ct plan §4.2 — the run-level CT declaration mismatch note ("define declares X;
             * run used Y"), or {@code null} (the normal case) when the define declares no CT
             * packages or declaration and selection agree.
             */
            public Builder ctDeclarationMismatch(@Nullable String s)
            {
                ctDeclarationMismatch = s;
                return this;
            }


            /**
             * The Define-XML version, emitted as {@code Define_XML_Version}; omitted when
             * {@code null}.
             */
            public Builder defineXmlVersion(@Nullable String s)
            {
                defineXmlVersion = s;
                return this;
            }


            /**
             * Fix #369 — what stood in for the CDISC Library on a degraded run, or {@code null}
             * (the normal case) when the Library itself answered.
             */
            public Builder libraryMetadataBasis(@Nullable String s)
            {
                libraryMetadataBasis = s;
                return this;
            }


            /**
             * The UNII dictionary version, emitted as {@code UNII_Version}; omitted when
             * {@code null}.
             */
            public Builder uniiVersion(@Nullable String s)
            {
                uniiVersion = s;
                return this;
            }


            /**
             * The MED-RT dictionary version, emitted as {@code Med_RT_Version}; omitted when
             * {@code null}.
             */
            public Builder medRtVersion(@Nullable String s)
            {
                medRtVersion = s;
                return this;
            }


            /**
             * The MedDRA dictionary version, emitted as {@code MedDRA_Version}; omitted when
             * {@code null}.
             */
            public Builder meddraVersion(@Nullable String s)
            {
                meddraVersion = s;
                return this;
            }


            /**
             * The WHODrug dictionary version, emitted as {@code WHODRUG_Version}; omitted when
             * {@code null}.
             */
            public Builder whodrugVersion(@Nullable String s)
            {
                whodrugVersion = s;
                return this;
            }


            /**
             * The SNOMED dictionary version, emitted as {@code SNOMED_Version}; omitted when
             * {@code null}.
             */
            public Builder snomedVersion(@Nullable String s)
            {
                snomedVersion = s;
                return this;
            }


            /**
             * The LOINC dictionary version, emitted as {@code LOINC_Version}; omitted when
             * {@code null}.
             */
            public Builder loincVersion(@Nullable String s)
            {
                loincVersion = s;
                return this;
            }


            /**
             * The neoplasm dictionary version, emitted as {@code Neoplasm_Version}; omitted when
             * {@code null}.
             */
            public Builder neoplasmVersion(@Nullable String s)
            {
                neoplasmVersion = s;
                return this;
            }


            /**
             * The HGNC dictionary version ({@code PLAN-corej-engine-sdtm-increment-gaps} G-355,
             * ENG-D29: the newest {@code date_modified} of the supplied file), emitted as
             * {@code HGNC_Version}; omitted when {@code null}.
             */
            public Builder hgncVersion(@Nullable String s)
            {
                hgncVersion = s;
                return this;
            }


            /**
             * D13 item 1 — the run-level dictionary degradation line, emitted as
             * {@code Dictionary_Basis}, or {@code null} (the normal case, no key) when every
             * dictionary rule could be answered. Also read back through
             * {@link Conformance#dictionaryBasis()}.
             */
            public Builder dictionaryBasis(@Nullable String s)
            {
                dictionaryBasis = s;
                return this;
            }


            /**
             * F-corej-L2-07 — what the define metadata degraded to on a run whose Define-XML could
             * not be parsed directly, emitted as {@code Define_Metadata_Basis}, or {@code null}
             * (the normal case, no key) when the Define-XML parsed cleanly or there is none.
             */
            public Builder defineMetadataBasis(@Nullable String s)
            {
                defineMetadataBasis = s;
                return this;
            }


            /**
             * The provenance of the rule corpus the run's packages came from, as their
             * {@code packages.json} records it ({@code PLAN-feature-rule-view-source-docs}
             * RSD-C17): emitted as {@code Rules_Corpus_Commit}, {@code Rules_Corpus_Version} and,
             * only when the corpus was built from a working tree with uncommitted changes,
             * {@code Rules_Corpus_Dirty}. {@code null} (the default) emits none of them.
             *
             * @param aCorpus
             *            the manifest's provenance, or {@code null}.
             * @return this builder.
             */
            public Builder rulesCorpus(
                    net.cumba.corej.core.RulePackageManifest.@Nullable Corpus aCorpus)
            {
                rulesCorpusCommit = aCorpus == null ? null : aCorpus.commit();
                rulesCorpusVersion = aCorpus == null ? null : aCorpus.version();
                // an unknown tree state (null) is not dirty: the key is written only when true
                rulesCorpusDirty = aCorpus != null && Boolean.TRUE.equals(aCorpus.dirty());
                return this;
            }


            /**
             * Builds the immutable {@link Conformance} from the values set so far; never
             * {@code null}.
             */
            public Conformance build()
            {
                return new Conformance(this);
            }
        }
    }


    /**
     * Per-dataset metadata for the {@code Dataset_Details} section.
     *
     * @param filename
     *            file name (e.g. {@code "ae.xpt"})
     * @param label
     *            human-readable dataset label
     * @param path
     *            parent directory of the dataset file
     * @param modificationDate
     *            ISO timestamp of the file modification date
     * @param sizeKb
     *            file size in kilobytes ({@code bytes / 1000})
     * @param length
     *            number of records in the dataset
     * @param domain
     *            the dataset / domain name (e.g. {@code "AE"}); distinguishes the datasets of a
     *            multi-dataset file (Excel sheets, multi-member XPT) that share a {@code filename}
     * @param columns
     *            number of columns (variables) in the dataset, or {@code null} when unknown
     */
    public record DatasetInfo(@Nullable String filename, @Nullable String label,
            @Nullable String path, @Nullable String modificationDate, Double sizeKb, Long length,
            String domain, Integer columns)
    {

        /*
         * The requireNonNull that used to live here contradicted the component's own @Nullable
         * declaration, and SpotBugs 4.10 caught it (NP_PARAMETER_MUST_BE_NONNULL_BUT_MARKED_AS_
         * NULLABLE). It was not merely a documentation mismatch: the only production caller is
         * StudyValidationService.buildDatasetInfos, which passes DatasetEntry.fileName() -- itself
         * @Nullable, and genuinely null for a dataset with no URI or an empty URI path
         * (fileNameOf returns null there), i.e. any table not backed by a file. So the guard
         * turned a non-file-backed study into a NullPointerException at report assembly.
         *
         * Removed rather than pushed onto the caller: this is a Jackson DTO whose filename is
         * serialised into the report document and dereferenced by nobody, and every sibling
         * component is already @Nullable for the same "unknown" reason.
         *
         * NullAway cannot see this class of defect -- passing a @Nullable value to a @Nullable
         * parameter is legal, and requireNonNull on a nullable value is legal defensive code.
         * It took the SpotBugs bump to surface it.
         *
         * ⚠ This is an availability-for-visibility swap, not a pure NPE removal. Downstream
         * consumers were checked and all are null-tolerant, but one of them CHANGES BEHAVIOUR:
         * DatasetGroupAssembler (corej-rest) does `if (filename == null) continue;`, so a
         * non-file-backed dataset is now silently OMITTED from the REST grouped view where it
         * previously crashed report assembly outright. That is the better failure mode, but it
         * is a behaviour change and should not surprise anyone reading this later.
         */
    }


    /**
     * One row of the {@code Issue_Details} section. Public for Jackson — the field order matches
     * the Python output, with an additive trailing {@code domain} (the dataset/domain name, which
     * disambiguates findings of a multi-dataset file that share the filename {@code dataset}
     * label).
     */
    public record IssueDetail(@Nullable String coreId, @Nullable String message,
            @Nullable String executability, String dataset, String usubjid, Object row, String seq,
            List<String> variables, List<String> values, String domain)
    {

        @Override
        @com.fasterxml.jackson.annotation.JsonProperty(FIELD_CORE_ID)
        public @Nullable String coreId()
        {
            return coreId;
        }


        @Override
        @com.fasterxml.jackson.annotation.JsonProperty("message")
        public @Nullable String message()
        {
            return message;
        }


        @Override
        @com.fasterxml.jackson.annotation.JsonProperty("executability")
        public @Nullable String executability()
        {
            return executability;
        }


        @Override
        @com.fasterxml.jackson.annotation.JsonProperty("dataset")
        public String dataset()
        {
            return dataset;
        }


        @Override
        @com.fasterxml.jackson.annotation.JsonProperty("USUBJID")
        public String usubjid()
        {
            return usubjid;
        }


        @Override
        @com.fasterxml.jackson.annotation.JsonProperty("row")
        public Object row()
        {
            return row;
        }


        @Override
        @com.fasterxml.jackson.annotation.JsonProperty("SEQ")
        public String seq()
        {
            return seq;
        }


        @Override
        @com.fasterxml.jackson.annotation.JsonProperty("variables")
        public List<String> variables()
        {
            return variables;
        }


        @Override
        @com.fasterxml.jackson.annotation.JsonProperty("values")
        public List<String> values()
        {
            return values;
        }


        @Override
        @com.fasterxml.jackson.annotation.JsonProperty("domain")
        public String domain()
        {
            return domain;
        }
    }


    /**
     * Per-rule status accumulator for {@code Rules_Report}. Engine errors win over issue-reported
     * for the {@code status}; engine-error messages <b>accumulate</b> (D65a / SPEC §9 —
     * "per-binding messages accumulate rather than overwrite"), distinct and in first-seen order,
     * joined with {@code "; "} — so three datasets erroring on different variables name all three,
     * while the common case (one message, or the same message on every dataset) renders
     * byte-identically to the pre-D65a output.
     */
    private static final class RuleStatus
    {

        private final Set<String> errorMessages = new LinkedHashSet<>();

        private @Nullable String issueMessage;

        private boolean issueSeen;

        private int erroredCount;

        void recordError(@Nullable String message)
        {
            erroredCount++;
            if (message != null)
            {
                errorMessages.add(message);
            }
        }


        void recordIssue(@Nullable String message)
        {
            // First issue message wins, matching the pre-D65a behaviour for violations.
            if (!issueSeen)
            {
                issueMessage = message;
                issueSeen = true;
            }
        }


        String status()
        {
            return erroredCount > 0 ? STATUS_EXECUTION_ERROR : STATUS_ISSUE_REPORTED;
        }


        /** The number of {@code ENGINE_ERROR} findings merged — the D65 {@code errored} count. */
        int erroredCount()
        {
            return erroredCount;
        }


        @Nullable
        String message()
        {
            if (erroredCount == 0)
            {
                return issueMessage;
            }
            if (errorMessages.isEmpty())
            {
                return null;
            }
            return String.join("; ", errorMessages);
        }
    }
}
