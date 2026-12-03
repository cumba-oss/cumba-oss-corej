package net.cumba.corej.core.report;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The validation-report sheets in a neutral, map-based shape shared by every report writer — and
 * the <b>only</b> engine type a writer module needs, which is what lets the writers live outside
 * the engine at all ({@link ReportWriter}). Holding the sections as plain {@link Map}/{@link List}
 * structures (rather than the engine's {@code ValidationReport} model) lets both the CLI path
 * (which builds them from a live {@link ReportAssembler}) and the REST path (which only has the
 * persisted JSON document) feed the same writers, so the Excel and JSON outputs never drift apart.
 *
 * <p>
 * Field shapes mirror the Python / Java JSON report exactly:
 * </p>
 * <ul>
 * <li>{@code conformanceDetails} — flat {@code Conformance_Details} map (underscore keys → values,
 * e.g. {@code "Standard" → "SDTMIG"}).</li>
 * <li>{@code datasetDetails} — {@code Dataset_Details} rows
 * ({@code filename, label, path, modification_date, size_kb, length}).</li>
 * <li>{@code issueSummary} — {@code Issue_Summary} rows
 * ({@code dataset, core_id, message, issues}).</li>
 * <li>{@code issueDetails} — {@code Issue_Details} rows ({@code core_id, message, executability,
 * dataset, USUBJID, row, SEQ, variables, values}); {@code variables}/{@code values} are
 * {@code List<String>}.</li>
 * <li>{@code rulesReport} — {@code Rules_Report} rows ({@code core_id, version, cdisc_rule_id,
 * fda_rule_id, message, status, runtime_ms}, plus the v2-only D65 counts
 * {@code executed, skipped, errored} — see {@link #RULES_EXECUTED_COUNT} — and, on a rule with a
 * forward RELREC entry, the v2-only {@code relrec_key} — see {@link #RELREC_KEY}).</li>
 * <li>{@code skippedRules} — {@code Skipped_Rules} rows ({@code core_id, dataset, reason}); a Java
 * extension without a Python counterpart.</li>
 * <li>{@code combinedFindings} — the v2 {@code Findings} rows
 * ({@code core_id, message, executability, dataset, domain, location, variables, [columns], rows});
 * the one section with no v1 counterpart, and empty for a v1-only report. {@code columns} is the
 * additive, finding-level list of the raw columns the finding lists <em>by name without a
 * value</em>, present only when non-empty ({@code PLAN-finding-values-record-level-only}, owner Q-B
 * 2026-10-05) — so a record finding's object is byte-identical to a pre-P2 one.</li>
 * </ul>
 *
 * @param conformanceDetails
 *            the {@code Conformance_Details} key/value map
 * @param datasetDetails
 *            the {@code Dataset_Details} rows
 * @param issueSummary
 *            the {@code Issue_Summary} rows
 * @param issueDetails
 *            the {@code Issue_Details} rows
 * @param rulesReport
 *            the {@code Rules_Report} rows
 * @param skippedRules
 *            the {@code Skipped_Rules} rows
 * @param combinedFindings
 *            the v2 {@code Findings} rows; empty when the source carried no v2 section
 */
public record ReportSections(Map<String, @Nullable Object> conformanceDetails,
        List<Map<String, Object>> datasetDetails, List<Map<String, Object>> issueSummary,
        List<Map<String, Object>> issueDetails, List<Map<String, Object>> rulesReport,
        List<Map<String, Object>> skippedRules, List<Map<String, Object>> combinedFindings)
{

    /** JSON section keys, in the Python sheet order. */
    static final String CONFORMANCE_DETAILS = "Conformance_Details";

    static final String DATASET_DETAILS = "Dataset_Details";

    static final String ISSUE_SUMMARY = "Issue_Summary";

    static final String ISSUE_DETAILS = "Issue_Details";

    static final String RULES_REPORT = "Rules_Report";

    static final String SKIPPED_RULES = "Skipped_Rules";

    /** The v2-only section key; absent from a v1 document. */
    static final String FINDINGS = "Findings";

    /**
     * The v2 discriminator key; its values are {@code "2.0"}, {@code "2.1"}, {@code "2.2"} and
     * {@code "2.3"}.
     */
    static final String REPORT_VERSION = "Report_Version";

    private static final String REPORT_VERSION_2 = "2.0";

    /**
     * The {@link #REPORT_VERSION} of a document some finding of which carries the merge it was
     * evaluated on ({@code PLAN-feature-finding-merge-view} FMV-R11): a reader of {@code "2.0"}
     * refuses the two fields, so only a document that holds them says {@code "2.1"}.
     */
    private static final String REPORT_VERSION_2_1 = "2.1";

    /**
     * The {@link #REPORT_VERSION} of a document some finding of which carries a function partner's
     * merge part ({@code PLAN-feature-finding-merge-function-partners} FP-D8, the FMV-R11 shape): a
     * reader of {@code "2.1"} refuses its five fields, so only a document that holds them says
     * {@code "2.2"}.
     */
    private static final String REPORT_VERSION_2_2 = "2.2";

    /**
     * The {@link #REPORT_VERSION} of a document some finding of which carries a merge read under
     * SENDIG 3.0 ({@code standard} {@code SEND_3_0}, EG-CG-W5R-1, RV-RELREC MED-2, the FMV-R11 /
     * FP-D8 shape): a released reader of {@code "2.2"} or older refuses the enum value, so only a
     * document that holds one says {@code "2.3"} — and that reader then refuses it by its version,
     * cleanly. It may carry every 2.2 field.
     */
    private static final String REPORT_VERSION_2_3 = "2.3";

    /** The merge {@code standard} value only a {@code "2.3"} document may carry. */
    private static final String SEND_3_0_STANDARD = "SEND_3_0";

    /**
     * The fields only a function partner's merge part carries — what makes a document {@code "2.2"}
     * ({@code FindingMergePart#carriesFunctionFields()}, read off the document).
     */
    private static final Set<String> FUNCTION_PART_FIELDS = Set.of("function", "filtered",
            "selects", "target", "via");

    /**
     * ⭐ <b>v2-only</b> key carrying the run's effective numeric-comparison tolerance (decision
     * <b>D13</b> of {@code PLAN-joined-column-typing}).
     *
     * <p>
     * Same study + same corpus + a different tolerance = different verdicts, so a finding that
     * cannot be reproduced from its own report is a traceability defect in an engine whose output
     * is evidence.
     * </p>
     *
     * <p>
     * ⛔ It is <b>v2-only by owner ruling, 2026-09-15</b>. {@code Conformance_Details} is otherwise
     * shared between the two documents, and v1 is a FROZEN published consumer schema (owner ruling
     * 2026-08-11, recorded at {@code ReportAssembler}'s {@code Issue_Limit_Per_Sheet}). A v1
     * document must not gain this key by any route — including the round trip through
     * {@link #fromExportDocument}, which is why {@link #toExportDocument} strips it.
     * </p>
     */
    static final String NUMERIC_TOLERANCE_DIGITS = "Numeric_Tolerance_Digits";

    /**
     * ⭐ <b>v2-only</b> {@code Rules_Report} row keys carrying the D65 execution counts — how often
     * the rule <b>executed</b> successfully, was <b>skipped</b>, and <b>errored</b>, each per (rule
     * × dataset).
     *
     * <p>
     * ⛔ v2-only for the same reason as {@link #NUMERIC_TOLERANCE_DIGITS}: v1 is a FROZEN published
     * consumer schema (owner ruling 2026-08-11), and D57 rules that per-binding / per-execution
     * detail lands in v2 or a new section, <b>never by widening v1</b>. The assembler puts the keys
     * into the shared {@code rulesReport} rows; {@link #toExportDocument} strips them so no v1
     * document — freshly assembled or round-tripped through {@link #fromExportDocument} — ever
     * carries them.
     * </p>
     */
    static final String RULES_EXECUTED_COUNT = "executed";

    /** See {@link #RULES_EXECUTED_COUNT}. */
    static final String RULES_SKIPPED_COUNT = "skipped";

    /** See {@link #RULES_EXECUTED_COUNT}. */
    static final String RULES_ERRORED_COUNT = "errored";

    /**
     * ⭐ <b>v2-only</b> {@code Rules_Report} row key stating the RELREC key a rule's forward
     * {@code RELREC} merge paired the related records on ({@code PLAN-merged-evaluation-table}
     * OD-9, "stated in the report's rule metadata"; {@code PLAN-merge-followups} FU-4 (a)): under
     * SDTM {@code STUDYID, USUBJID, RELID}, under SEND {@code STUDYID, RELID}, and when the run's
     * standard selects neither the inference the merge applied, spelled out. Present <b>only</b> on
     * the rows of rules with a forward RELREC entry (the keyless {@code Name: RELREC} entry): a
     * {@code Child} or keyed RELREC entry declares its own keys and states nothing.
     *
     * <p>
     * ⛔ v2-only for the same reason as {@link #RULES_EXECUTED_COUNT} (owner, FU-4: "v2 only"):
     * {@link #toExportDocument} strips it with the counts.
     * </p>
     */
    static final String RELREC_KEY = "relrec_key";

    /**
     * ⭐ <b>v2-only</b> {@code Rules_Report} row key carrying the rule's PMDA ids
     * ({@code ReportAssembler.collectRuleIds(rule, "PMDA")}: sorted, comma-separated, {@code ""}
     * when there are none) — {@code PLAN-report-v2-rule-metadata} RM2. Absent on an orphan row (a
     * finding of a rule the run did not supply, RM7).
     *
     * <p>
     * ⛔ v2-only for the same reason as {@link #RULES_EXECUTED_COUNT}: {@link #toExportDocument}
     * strips it with the counts.
     * </p>
     */
    static final String PMDA_RULE_ID = "pmda_rule_id";

    /**
     * ⭐ <b>v2-only</b> {@code Rules_Report} row key carrying the rule's <b>declared</b> severity —
     * {@code Rule.effectiveSeverity()} spelled by {@code Severity.getJsonValue()} ({@code Error},
     * {@code Warning}, {@code Reject} …), never the level of its findings
     * ({@code PLAN-report-v2-rule-metadata} RM3). Absent on an orphan row (RM7).
     *
     * <p>
     * ⛔ v2-only for the same reason as {@link #RULES_EXECUTED_COUNT}: {@link #toExportDocument}
     * strips it with the counts.
     * </p>
     */
    static final String RULE_SEVERITY = "severity";

    /**
     * ⭐ <b>v2-only</b> {@code Rules_Report} row key: the sorted names of the data sets on which the
     * rule's execution status was {@code EXECUTED} in this run (the
     * {@code DatasetExecutionSummary.domain} form — the member name, {@code STUDY} for a
     * study-sensitivity rule — which is the findings' {@code location.dataset} form)
     * ({@code PLAN-feature-finding-review-status} RV-15 / RD-6: a finding missing from a later run
     * reads as fixed only where the rule re-checked its data set). <b>Omitted</b>, never
     * {@code []}, when the assembler had no execution summaries (the {@code .cdt} harness) and on
     * an orphan row: absent means <em>unknown</em>, {@code []} means <em>executed nowhere</em>.
     *
     * <p>
     * ⛔ v2-only for the same reason as {@link #RULES_EXECUTED_COUNT}: {@link #toExportDocument}
     * strips it with the counts.
     * </p>
     */
    static final String RULES_EXECUTED_DATASETS = "executed_datasets";

    /**
     * ⭐ <b>v2-only</b> {@code Rules_Report} row key: the subset of {@link #RULES_EXECUTED_DATASETS}
     * on which the per-rule findings cap cut the rule's findings
     * ({@code DatasetExecutionSummary.RuleExecution.truncated}), sorted. Present and absent exactly
     * with {@link #RULES_EXECUTED_DATASETS}.
     *
     * <p>
     * ⛔ v2-only for the same reason as {@link #RULES_EXECUTED_COUNT}: {@link #toExportDocument}
     * strips it with the counts.
     * </p>
     */
    static final String RULES_CAPPED_DATASETS = "capped_datasets";

    /**
     * ⭐ <b>v2-only</b> {@code Rules_Report} row key
     * ({@code PLAN-bugfix-corej-rule-per-domain-copies} B2, owner ruling R4): the ids the run's
     * rule-id map merged into this rule, in id order, each an object {@code {"id", "class",
     * "datasets"}} — the removed id, its map class ({@code UNION}, {@code GENERALISED}, …) and the
     * sorted names of this run's data sets the removed rule's own {@code Scope} covered (the
     * {@link #RULES_EXECUTED_DATASETS} name form, decided by the same scope matcher as the rule's
     * own scope). A review rating written under a removed id follows its finding to this rule on
     * exactly those data sets. <b>Omitted</b> on a rule nothing was merged into, on an orphan row,
     * and — like the re-check facts — without execution summaries.
     *
     * <p>
     * ⛔ v2-only for the same reason as {@link #RULES_EXECUTED_COUNT}: {@link #toExportDocument}
     * strips it with the counts.
     * </p>
     */
    static final String RULES_FORMER_RULE_IDS = "former_rule_ids";

    /**
     * ⭐ <b>v2-only</b> {@code Conformance_Details} keys: the provenance of the rule corpus the
     * run's packages came from, as their {@code packages.json} records it
     * ({@code PLAN-feature-rule-view-source-docs} RSD-C17) — the corpus commit, the corpus version,
     * and {@code true} when the corpus was built from a working tree with uncommitted changes
     * (absent otherwise). Present only when the manifest records them.
     *
     * <p>
     * ⛔ v2-only for the same reason as {@link #NUMERIC_TOLERANCE_DIGITS}: v1 is a FROZEN published
     * consumer schema (owner ruling 2026-08-11), and a key every report of the internal corpus
     * would carry is a widening of it. {@link #toExportDocument} strips them.
     * </p>
     */
    public static final String RULES_CORPUS_COMMIT = "Rules_Corpus_Commit";

    /** See {@link #RULES_CORPUS_COMMIT}. */
    public static final String RULES_CORPUS_VERSION = "Rules_Corpus_Version";

    /** See {@link #RULES_CORPUS_COMMIT}. */
    public static final String RULES_CORPUS_DIRTY = "Rules_Corpus_Dirty";

    /**
     * ⭐ <b>v2-only</b> {@code Rules_Report} row key: the content hash of the package entry the rule
     * was loaded from ({@code net.cumba.corej.core.RuleContentHash},
     * {@code PLAN-feature-rule-view-source-docs} RSD-C17), so a reader can tell the rule as run
     * from another rule of the same id whatever corpus commit either names. Absent on a row whose
     * hash the run did not record.
     *
     * <p>
     * ⛔ v2-only for the same reason as {@link #RULES_EXECUTED_COUNT}: {@link #toExportDocument}
     * strips it.
     * </p>
     */
    public static final String RULE_HASH = "rule_hash";

    /** The v2-only {@code Conformance_Details} keys, stripped from the frozen v1 projection. */
    private static final List<String> V2_ONLY_CONFORMANCE_KEYS = List.of(NUMERIC_TOLERANCE_DIGITS,
            RULES_CORPUS_COMMIT, RULES_CORPUS_VERSION, RULES_CORPUS_DIRTY);

    /**
     * Projects these sections into the <b>v1</b> export document: the nested {@link LinkedHashMap}
     * whose key order <em>is</em> the published v1 schema
     * ({@code Conformance_Details, Dataset_Details, Issue_Summary, Issue_Details, Rules_Report,
     * Skipped_Rules}).
     *
     * <p>
     * This is the exact inverse of {@link #fromExportDocument}, and it lives here — beside its
     * inverse, in the engine — rather than in the JSON writer module on purpose: the document is
     * plain {@code Map}/{@code List} assembly with no serialisation library in sight, and it is the
     * shape the frozen v1 schema is specified in. A writer module owns only <em>document →
     * bytes</em>. It also keeps a report recovered from storage round-tripping through the same
     * code path as a freshly assembled one.
     * </p>
     *
     * @return the v1 export document
     */
    public Map<String, Object> toExportDocument()
    {
        Map<String, Object> root = new LinkedHashMap<>();
        // ⛔ v1 is FROZEN. Strip the v2-only tolerance key rather than assuming it is absent: a
        // document read back through fromExportDocument carries whatever its source had, so a v2
        // report re-projected to v1 would otherwise smuggle the key into the frozen schema.
        root.put(CONFORMANCE_DETAILS, withoutV2OnlyConformanceKeys(conformanceDetails()));
        root.put(DATASET_DETAILS, datasetDetails());
        root.put(ISSUE_SUMMARY, issueSummary());
        root.put(ISSUE_DETAILS, issueDetails());
        root.put(RULES_REPORT, withoutV2OnlyRuleKeys(rulesReport()));
        root.put(SKIPPED_RULES, skippedRules());
        return root;
    }


    /**
     * Projects these sections into the <b>v2</b> combined-finding export document: the flat
     * {@code Issue_Details} is replaced by the combined {@code Findings} array and a
     * {@code Report_Version} discriminator leads the document — {@code "2.3"} when a finding's
     * merge was read under SENDIG 3.0 ({@code standard} {@code SEND_3_0}), {@code "2.2"} when a
     * finding's merge carries a function partner's part
     * ({@code PLAN-feature-finding-merge-function-partners} FP-D8), {@code "2.1"} when a finding
     * carries the merge it was evaluated on, else {@code "2.0"}
     * ({@code PLAN-feature-finding-merge-view} FMV-R11: a report without a merge finding stays
     * readable by every released reader, one without a function part by every reader of 2.1). The
     * shared metadata sections come from the same assembly as v1.
     *
     * <p>
     * ⚠ {@code Conformance_Details} is the <b>one</b> section that is not byte-identical to v1: it
     * keeps {@link #NUMERIC_TOLERANCE_DIGITS} (D13) and the corpus provenance
     * ({@link #RULES_CORPUS_COMMIT}, RSD-C17), which {@link #toExportDocument} strips. Every other
     * shared section still is.
     * </p>
     *
     * <p>
     * ⚑ The key is put into the sections by {@code ReportAssembler}, <b>not</b> read from a static
     * here (review finding F7). Reading the live setting during projection made the output depend
     * on the JVM, which broke {@code JsonReportGoldenTest}'s deliberately environment-free fixture
     * — it has "no timestamp, no runtime and no environment in it" precisely so the comparison is a
     * real byte comparison. A document carries its own tolerance; the projection only routes it.
     * </p>
     *
     * @return the v2 export document
     */
    public Map<String, Object> toCombinedExportDocument()
    {
        Map<String, Object> root = new LinkedHashMap<>();
        List<Map<String, Object>> findings = combinedFindings();
        root.put(REPORT_VERSION, carriesSend30Merge(findings) ? REPORT_VERSION_2_3
                : carriesFunctionParts(findings) ? REPORT_VERSION_2_2
                        : carriesMergeFields(findings) ? REPORT_VERSION_2_1 : REPORT_VERSION_2);
        root.put(CONFORMANCE_DETAILS, conformanceDetails());
        root.put(DATASET_DETAILS, datasetDetails());
        root.put(ISSUE_SUMMARY, issueSummary());
        root.put(FINDINGS, combinedFindings());
        root.put(RULES_REPORT, rulesReport());
        root.put(SKIPPED_RULES, skippedRules());
        return root;
    }


    /**
     * Whether a finding carries the merge it was evaluated on, or a row of one its partner records
     * ({@code PLAN-feature-finding-merge-view} FMV-R5) — read off the document itself, so a
     * document recovered through {@link #fromExportDocument} answers as the freshly assembled one
     * did. The writer puts partner rows only under a merge; both are asked so a document from
     * elsewhere cannot carry a 2.1 field under a 2.0 header.
     */
    private static boolean carriesMergeFields(List<Map<String, Object>> findings)
    {
        for (Map<String, Object> finding : findings)
        {
            if (finding.containsKey(ReportAssembler.FIELD_MERGE))
            {
                return true;
            }
            if (finding.get("rows") instanceof List<?> rows)
            {
                for (Object row : rows)
                {
                    if (row instanceof Map<?, ?> cells
                            && cells.containsKey(ReportAssembler.FIELD_PARTNERS))
                    {
                        return true;
                    }
                }
            }
        }
        return false;
    }


    /**
     * Whether a finding's merge carries a function partner's part
     * ({@code PLAN-feature-finding-merge-function-partners} FP-D8) — a part with any of
     * {@link #FUNCTION_PART_FIELDS} — read off the document's merge trees, so a recovered document
     * answers as the fresh one did.
     */
    private static boolean carriesFunctionParts(List<Map<String, Object>> findings)
    {
        for (Map<String, Object> finding : findings)
        {
            if (finding.get(ReportAssembler.FIELD_MERGE) instanceof Map<?, ?> merge
                    && merge.get("stages") instanceof List<?> stages)
            {
                for (Object stage : stages)
                {
                    if (stage instanceof List<?> parts)
                    {
                        for (Object part : parts)
                        {
                            if (part instanceof Map<?, ?> fields
                                    && !Collections.disjoint(fields.keySet(), FUNCTION_PART_FIELDS))
                            {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }


    /**
     * Whether a finding's merge was read under SENDIG 3.0 — its {@code standard} is
     * {@code SEND_3_0} (EG-CG-W5R-1, RV-RELREC MED-2) — read off the document, so a recovered
     * document answers as the fresh one did.
     */
    private static boolean carriesSend30Merge(List<Map<String, Object>> findings)
    {
        for (Map<String, Object> finding : findings)
        {
            if (finding.get(ReportAssembler.FIELD_MERGE) instanceof Map<?, ?> merge
                    && SEND_3_0_STANDARD.equals(String.valueOf(merge.get("standard"))))
            {
                return true;
            }
        }
        return false;
    }


    /**
     * {@code details} without the v2-only keys ({@link #V2_ONLY_CONFORMANCE_KEYS}: the tolerance
     * key and the corpus provenance), for the frozen v1 projection.
     */
    private static Map<String, @Nullable Object> withoutV2OnlyConformanceKeys(
            Map<String, @Nullable Object> details)
    {
        if (V2_ONLY_CONFORMANCE_KEYS.stream().noneMatch(details::containsKey))
        {
            return details;
        }
        Map<String, @Nullable Object> m = new LinkedHashMap<>(details);
        m.keySet().removeAll(V2_ONLY_CONFORMANCE_KEYS);
        return m;
    }

    /**
     * The v2-only {@code Rules_Report} row keys: the D65 counts, the RELREC key, the PMDA ids, the
     * declared severity and the re-check facts (executed / capped data sets).
     */
    private static final List<String> V2_ONLY_RULE_KEYS = List.of(RULES_EXECUTED_COUNT,
            RULES_SKIPPED_COUNT, RULES_ERRORED_COUNT, RELREC_KEY, PMDA_RULE_ID, RULE_SEVERITY,
            RULES_EXECUTED_DATASETS, RULES_CAPPED_DATASETS, RULES_FORMER_RULE_IDS, RULE_HASH);

    /**
     * {@code rows} without the v2-only keys — the D65 execution counts, the RELREC key
     * ({@link #RELREC_KEY}), the PMDA ids ({@link #PMDA_RULE_ID}), the declared severity
     * ({@link #RULE_SEVERITY}) and the re-check facts ({@link #RULES_EXECUTED_DATASETS},
     * {@link #RULES_CAPPED_DATASETS}) — for the frozen v1 projection. Stripped rather than assumed
     * absent, for the same round-trip reason as {@link #withoutV2OnlyConformanceKeys}: a document
     * read back through {@link #fromExportDocument} carries whatever its source had.
     */
    private static List<Map<String, Object>> withoutV2OnlyRuleKeys(List<Map<String, Object>> rows)
    {
        if (rows.stream().noneMatch(ReportSections::carriesV2OnlyRuleKey))
        {
            return rows;
        }
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows)
        {
            Map<String, Object> m = new LinkedHashMap<>(row);
            m.keySet().removeAll(V2_ONLY_RULE_KEYS);
            out.add(m);
        }
        return out;
    }


    private static boolean carriesV2OnlyRuleKey(Map<String, Object> row)
    {
        return V2_ONLY_RULE_KEYS.stream().anyMatch(row::containsKey);
    }


    /**
     * Builds a {@link ReportSections} from an assembled export document — the same nested
     * {@code Map<String,Object>} that {@link #toExportDocument()} produces (and that the REST layer
     * recovers by parsing the persisted report JSON). Missing or wrongly-typed sections degrade to
     * empty collections rather than throwing, so a partial document still renders.
     *
     * @param document
     *            the export document keyed by section name ({@code Conformance_Details}, …)
     * @return the recovered sections
     */
    public static ReportSections fromExportDocument(@Nullable Map<String, Object> document)
    {
        Map<String, Object> doc = document != null ? document : Map.of();
        return new ReportSections(asMap(doc.get(CONFORMANCE_DETAILS)),
                asRows(doc.get(DATASET_DETAILS)), asRows(doc.get(ISSUE_SUMMARY)),
                asRows(doc.get(ISSUE_DETAILS)), asRows(doc.get(RULES_REPORT)),
                asRows(doc.get(SKIPPED_RULES)), asRows(doc.get(FINDINGS)));
    }


    private static Map<String, @Nullable Object> asMap(@Nullable Object value)
    {
        if (value instanceof Map<?, ?> m)
        {
            Map<String, @Nullable Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet())
            {
                out.put(String.valueOf(e.getKey()), e.getValue());
            }
            return out;
        }
        return new LinkedHashMap<>();
    }


    private static List<Map<String, Object>> asRows(@Nullable Object value)
    {
        List<Map<String, Object>> out = new ArrayList<>();
        if (value instanceof List<?> list)
        {
            for (Object element : list)
            {
                if (element instanceof Map<?, ?>)
                {
                    out.add(asMap(element));
                }
            }
        }
        return out;
    }
}
