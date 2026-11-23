package net.cumba.corej.core.report;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.cumba.corej.core.exec.OutputEntryKind;
import net.cumba.corej.core.exec.RecordKeyResolver;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.Violation;
import net.cumba.corej.core.exec.ViolationPartners;
import net.cumba.corej.core.model.Executability;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.help.CDT;
import net.cumba.datatable.report.FindingKind;
import net.cumba.datatable.report.FindingLocations;
import net.cumba.datatable.report.FindingMerge;
import net.cumba.datatable.report.FindingScope;
import net.cumba.datatable.report.PartnerRowSlab;
import net.cumba.datatable.report.RowFindingSlab;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.report.SkippedRuleEntry;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationFindingLocation;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.report.ValidationReportMember;
import org.jspecify.annotations.Nullable;

/**
 * Aggregates the output of multiple {@link RuleExecutionResult}s into a {@link ValidationReport}.
 *
 * <p>
 * Rule violations become {@link ValidationFinding}s with {@link FindingKind#RULE_VIOLATION}; engine
 * errors become {@link FindingKind#ENGINE_ERROR}. (⚑ Library-level warnings, kind
 * {@link FindingKind#LIBRARY_WARNING} on a synthetic empty-domain member, were a channel nothing in
 * the product fed; it was retired with PLAN-retire-dead-multi-match-lookup U11, C23.) All
 * engine-generated findings use {@link #SOURCE}. Skipped rule executions never become findings —
 * they accumulate as {@link SkippedRuleEntry}s on the built report (one entry per rule × dataset,
 * in insertion order).
 * </p>
 *
 * <p>
 * Instances are NOT thread-safe.
 * </p>
 */
public final class ValidationReportBuilder
{

    /** Stable source id for all engine-generated findings. */
    public static final String SOURCE = "cumba.core";

    /**
     * Synthetic rule id for the finding emitted when a requested dataset cannot be opened as a
     * table (corrupt / unreadable / wrong format). Such failures are recorded as a real ERROR
     * finding on the affected domain rather than aborting the run.
     */
    public static final String DATASET_LOAD_ERROR_RULE_ID = "CUMBA-DATASET-LOAD";

    /**
     * Synthetic rule id for the finding emitted when the Define-XML supplied to the run cannot be
     * parsed (runbook W2 DP1b, {@code PLAN-engine-gap-define-presence} Q2: "a define that fails to
     * parse should result in a reported error ... at study level"). One per run, under the
     * {@code STUDY} pseudo-domain, beside the report's {@code Define_Metadata_Basis} line — an
     * engine error, never a rule.
     */
    public static final String DEFINE_PARSE_ERROR_RULE_ID = "CUMBA-DEFINE-PARSE";

    private static final String VARIABLE_NAME = "variable_name";

    private static final String USUBJID = "USUBJID";

    /**
     * The canonical report key for the row's sequence value. Note this is <em>not</em> a real
     * column name — the data set's column is {@code <DOMAIN>SEQ} — which is exactly why D5 keeps it
     * out of the finding's location.
     */
    private static final String SEQ = "SEQ";

    private final Map<String, MemberAccumulator> members = new LinkedHashMap<>();

    /**
     * Skipped (rule × dataset) entries in insertion order. Fed from three sources: execution-time
     * SKIPPED {@link RuleExecutionResult}s via {@link #add}, generation-time scope skips via
     * {@link #skippedRule}, and the absent scoped datasets via {@link #absentScopedDataset}. Never
     * findings — surfaced as the report's own skipped-rules section.
     */
    private final List<SkippedRuleEntry> skippedRules = new ArrayList<>();

    /**
     * CORE ids of the rules' <em>non-skipped</em> executions, <b>one entry per (rule × dataset)
     * execution</b>, in execution order — a multiset, not a set.
     *
     * <p>
     * A clean execution produces no finding and therefore leaves no other trace on the report, so
     * without this record a consumer cannot tell <em>"skipped on every dataset"</em> from <em>"ran
     * and found nothing"</em>. Recording the executed side (rather than inferring it from the
     * absence of findings) is what keeps a <em>partially</em> skipped rule out of the skipped
     * bucket: it really did run somewhere.
     * </p>
     *
     * <p>
     * ⭐ Duplicates are kept <b>on purpose</b> (D65 of {@code PLAN-typed-expression-engine.md}):
     * {@code Rules_Report}'s per-rule <em>executed</em> count is the number of occurrences here
     * minus the rule's engine-error findings. This deliberately reverses the pre-D65 dedup —
     * {@code ValidationReport.getExecutedCoreIds()} is a {@link List} and every consumer that wants
     * the old set semantics wraps it in one ({@code ReportAssembler} does).
     * </p>
     */
    private final List<String> executedCoreIds = new ArrayList<>();

    /**
     * Merges one rule execution on one dataset into the report. A {@code SKIPPED} result becomes a
     * {@link SkippedRuleEntry} carrying the runner's status message and nothing else. Every other
     * result is recorded as an execution of the rule's CORE id (when it has one); an executed
     * result that still carries a status message (a skipped level) also adds a skipped-rule entry.
     * An {@code ERROR} result adds one {@link FindingKind#ENGINE_ERROR} finding; violations become
     * {@link FindingKind#RULE_VIOLATION} findings, or — when the report model refuses them with a
     * {@link RuntimeException} — one engine-error finding naming the defect, so the rest of the
     * report survives. A clean pass adds no finding. Findings land on the member keyed by the
     * upper-cased {@code aDomain}; the first non-null file name given for a member is kept.
     *
     * @param aDomain
     *            the dataset (table / domain name) the rule ran on
     * @param aFileName
     *            the dataset's source file name, or {@code null}
     * @param aRule
     *            the executed rule
     * @param aResult
     *            its result on that dataset
     * @return this builder
     * @throws NullPointerException
     *             when {@code aDomain}, {@code aRule} or {@code aResult} is {@code null}
     */
    public ValidationReportBuilder add(String aDomain, @Nullable String aFileName, Rule aRule,
            RuleExecutionResult aResult)
    {
        Objects.requireNonNull(aDomain, "domain");
        Objects.requireNonNull(aRule, "rule");
        Objects.requireNonNull(aResult, "result");

        if (aResult.isSkipped())
        {
            // Execution-time skip — record the (rule × dataset) pair with the runner's full
            // status message (e.g. "Rule skipped — no Library access") instead of dropping it.
            skippedRules.add(SkippedRuleEntry.builder().coreId(coreIdOf(aRule)).dataset(aDomain)
                    .reason(aResult.getStatusMessage()).build());
            return this;
        }
        if (!aResult.isError() && aResult.getStatusMessage() != null)
        {
            // PACK I review fold M1 (E4): an EXECUTED multi-level rule whose level was skipped
            // (RuleRunner.executeLevels) says so in its status message; the report keeps that
            // visible as a Skipped_Rules row — the one per-(rule × dataset) reason channel it
            // has — while the pair is recorded as an execution below. Rules_Report's status is
            // the executed set's (ReportAssembler.buildSkippedEverywhereCoreIds), so the row
            // never reads as "never ran"; the per-rule skipped count does count the skipped
            // level, as it counts every other skipped check.
            skippedRules.add(SkippedRuleEntry.builder().coreId(coreIdOf(aRule)).dataset(aDomain)
                    .reason(aResult.getStatusMessage()).build());
        }
        // Everything below this point is a real execution — error, violations, or a clean pass.
        // Recorded here, once, rather than before each of the three returns that follow.
        String executedCoreId = coreIdOf(aRule);
        if (executedCoreId != null)
        {
            executedCoreIds.add(executedCoreId);
        }
        if (aResult.isError())
        {
            accumulatorFor(aDomain, aFileName)
                    .add(buildEngineErrorFinding(aDomain, aRule, aResult));
            return this;
        }
        if (!aResult.hasViolations())
        {
            return this;
        }
        MemberAccumulator acc = accumulatorFor(aDomain, aFileName);
        List<ValidationFinding> findings;
        try
        {
            findings = buildRuleFindings(aDomain, aRule, aResult);
        }
        catch (RuntimeException e)
        {
            // P2 review MED-1: the report model refuses a null cell / a missing key value (5b S7
            // / S8 / S9) by throwing — a producer defect. The report build runs OUTSIDE every
            // per-rule containment (LibraryValidator.executeRule catches per rule; the merge into
            // this builder does not), so an uncaught throw here lost the whole run's report.
            // Loud, but scoped: this rule × dataset reports one ENGINE_ERROR finding naming the
            // defect, and every other rule's findings survive. Any RuntimeException, not only the
            // IllegalStateException of those refusals (confirmation look LOW-2): the slab's
            // IllegalArgumentException and Math.toIntExact's ArithmeticException on a row index
            // past int range would otherwise escape the same way. The findings are computed in
            // full before any is added, so a throw leaves none of this rule's findings behind.
            acc.add(buildEngineErrorFinding(aDomain, aRule,
                    "Report model defect — the rule's findings could not be reported: "
                            + e.getMessage()));
            return this;
        }
        for (ValidationFinding f : findings)
        {
            acc.add(f);
        }
        return this;
    }


    /**
     * Records a dataset-scoped ERROR finding for a requested target that could not be opened as a
     * table. Attached to the dataset's own domain (not the library-level domain) so it surfaces in
     * the per-domain findings and finding count; the run continues with the remaining datasets.
     */
    public ValidationReportBuilder datasetLoadError(String aDomain, @Nullable String aFileName,
            String aMessage)
    {
        return engineError(aDomain, aFileName, DATASET_LOAD_ERROR_RULE_ID, aMessage);
    }


    /**
     * Records the run's one study-level ERROR finding for a supplied Define-XML that could not be
     * parsed ({@link #DEFINE_PARSE_ERROR_RULE_ID}): the {@link #datasetLoadError} shape — an
     * {@link FindingKind#ENGINE_ERROR}, {@link Severity#ERROR}, no rows — under the given
     * pseudo-domain ({@code STUDY}) with no file name. {@link FindingScope} has no study value, so
     * the scope is {@link FindingScope#DATASET} with {@code dataset = STUDY}, as a collapsed
     * study-level rule finding reads.
     *
     * @param aDomain
     *            the pseudo-domain to record it under ({@code STUDY})
     * @param aMessage
     *            what failed — the run's define metadata basis text
     * @return this builder
     */
    public ValidationReportBuilder defineParseError(String aDomain, String aMessage)
    {
        return engineError(aDomain, null, DEFINE_PARSE_ERROR_RULE_ID, aMessage);
    }


    private ValidationReportBuilder engineError(String aDomain, @Nullable String aFileName,
            String aRuleId, String aMessage)
    {
        Objects.requireNonNull(aDomain, "domain");
        Objects.requireNonNull(aMessage, "message");
        accumulatorFor(aDomain, aFileName).add(ValidationFinding
                .builder().source(SOURCE).ruleId(aRuleId).kind(FindingKind.ENGINE_ERROR)
                .severity(Severity.ERROR).scope(FindingScope.DATASET).message(aMessage)
                .variableNames(List.of()).location(ValidationFindingLocation.builder()
                        .dataset(aDomain).variableNames(List.of()).build())
                .rows(RowFindingSlab.EMPTY).build());
        return this;
    }


    /**
     * Records a generation-time skip: a rule whose scope did not match the dataset and that was
     * therefore filtered out before execution. The reason is the scope describer's text verbatim
     * (e.g. {@code "domain EX not in Scope.Domains.Include [AE, CM]"}). One entry per (rule ×
     * dataset) pair — skipping is a per-dataset verdict. (The third channel,
     * {@link #absentScopedDataset}, names a dataset the study lacks rather than one the rule was
     * skipped on.)
     *
     * @param aDomain
     *            the dataset (table / domain name) the rule was skipped on
     * @param aFileName
     *            the dataset's source file name, accepted for symmetry with
     *            {@link #add(String, String, Rule, RuleExecutionResult)}; skipped entries carry no
     *            file name today
     * @param aRule
     *            the skipped rule
     * @param aReason
     *            the failing scope criterion
     * @return this builder
     */
    public ValidationReportBuilder skippedRule(String aDomain, @Nullable String aFileName,
            Rule aRule, String aReason)
    {
        Objects.requireNonNull(aDomain, "domain");
        Objects.requireNonNull(aRule, "rule");
        Objects.requireNonNull(aReason, "reason");
        skippedRules.add(SkippedRuleEntry.builder().coreId(coreIdOf(aRule)).dataset(aDomain)
                .reason(aReason).build());
        return this;
    }


    /**
     * Records the third skip channel: a dataset the rule's {@code Scope.Domains.Include} names
     * explicitly and the study does not hold — one {@code net.cumba.corej.core.exec.ScopeAbsence}
     * entry ({@code PLAN-feature-engine-absent-dataset-record} D-AR-7). The row has the existing
     * {@code {core_id, dataset, reason}} shape; its {@code dataset} is the <em>absent</em> one,
     * which no {@code Dataset_Details} row names. It counts in the rule's {@code Rules_Report}
     * {@code skipped} like every other row (D-AR-6).
     *
     * @param aDataset
     *            the absent dataset
     * @param aRule
     *            the rule whose scope names it
     * @param aReason
     *            the record's reason ({@code ScopeAbsence.REASON_FORMAT})
     * @return this builder
     */
    public ValidationReportBuilder absentScopedDataset(String aDataset, Rule aRule, String aReason)
    {
        Objects.requireNonNull(aDataset, "dataset");
        Objects.requireNonNull(aRule, "rule");
        Objects.requireNonNull(aReason, "reason");
        skippedRules.add(SkippedRuleEntry.builder().coreId(coreIdOf(aRule)).dataset(aDataset)
                .reason(aReason).build());
        return this;
    }


    /**
     * Builds the report from everything added so far: one member per domain that received a
     * finding, in first-finding order, plus the skipped-rule entries and the executed CORE ids in
     * insertion order. The returned report holds copies; the builder may keep accumulating.
     *
     * @return the report, never {@code null}
     */
    public ValidationReport build()
    {
        List<ValidationReportMember> out = new ArrayList<>(members.size());
        for (MemberAccumulator acc : members.values())
        {
            out.add(ValidationReportMember.builder().domain(acc.domain).fileName(acc.fileName)
                    .findings(List.copyOf(acc.findings)).build());
        }
        return ValidationReport.builder().members(Collections.unmodifiableList(out))
                .skippedRules(List.copyOf(skippedRules))
                .executedCoreIds(List.copyOf(executedCoreIds)).build();
    }

    // ------------------------------------------------------------------
    // Finding construction
    // ------------------------------------------------------------------


    /**
     * Build one or more {@link ValidationFinding}s from the violations of a single rule execution.
     * <p>
     * Violations are grouped by their <em>collapsed</em> schema — the column list obtained after
     * applying the {@code variable_name} + partner collapse. Record-level rules typically produce a
     * single group (all violations share the same column). Variable-metadata rules that report on
     * different columns produce one finding per column, so each column's slab has a dense
     * single-column schema rather than a sparse union of every violating column.
     * </p>
     */
    private static List<ValidationFinding> buildRuleFindings(String aDomain, Rule aRule,
            RuleExecutionResult aResult)
    {
        List<Violation> violations = aResult.getViolations();
        if (violations.isEmpty())
        {
            return List.of();
        }

        // Group violations by their collapsed schema — preserve insertion order. Each violation's
        // values map is augmented with USUBJID / SEQ from the Violation's identity fields (Python's
        // ValidationErrorEntity.USUBJID/SEQ live next to `value`, not in it; the engine carries
        // them
        // the same way). The augmentation lets JsonReportWriter and the UI keep reading USUBJID/SEQ
        // from the slab values map exactly as before.
        Map<GroupKey, List<Violation>> byKey = new LinkedHashMap<>();
        // PLAN-feature-finding-merge-view FMV-D1 / FMV-R4: the merge the execution was evaluated
        // on rides on every finding of it; the partner rows are aligned with the execution's
        // violation list, so each group remembers its violations' positions in that list — only
        // when there are partner rows at all (no merge: nothing is allocated)
        FindingMerge merge = aResult.getMerge();
        ViolationPartners partners = merge == null ? null : aResult.getPartnerRows();
        if (merge != null && partners != null)
        {
            int parts = merge.getParts().size();
            if (partners.size() != violations.size() || partners.partCount() != parts)
            {
                throw new IllegalStateException("rule " + coreIdOf(aRule) + " on " + aDomain + ": "
                        + partners + " is not aligned with " + violations.size()
                        + " violations of a " + parts + "-part merge");
            }
        }
        Map<GroupKey, Positions> positionsByKey = partners == null ? Map.of()
                : new java.util.HashMap<>();
        int position = 0;
        for (Violation v : violations)
        {
            Collapse collapse = collapse(withIdentity(v));
            // ⛔ Plan C §3.4: the CLAIMING LEVEL is part of the key. Before per-level Checks a
            // group could only hold one level, so grouping on the collapsed schema alone was
            // enough and `severityOf` could read the group's first violation as representative.
            // A multi-level rule breaks that: an ERROR row and an INFO row of the same rule share
            // a schema, and one finding cannot be both. Keying on the level splits them into two
            // findings — which is also what a reader wants, since the message (§3.6) is resolved
            // per level too. ⚑ Every violation of a single-level rule carries a null level, so the
            // partition — and therefore every shipped finding — is byte-identical.
            // The NAME-ONLY list is part of the key as well (PLAN-finding-values-record-level-only
            // §7 M3): two per-variable findings about different variables with no partner value
            // share an empty schema and differ only in the column they list.
            GroupKey key = new GroupKey(List.copyOf(collapse.names()), v.getLevel(),
                    namedColumnsOf(collapse, v));
            byKey.computeIfAbsent(key, _ -> new ArrayList<>()).add(v);
            if (partners != null)
            {
                positionsByKey.computeIfAbsent(key, _ -> new Positions()).add(position);
            }
            position++;
        }

        FindingScope scope = scopeOf(aRule);
        String executability = executabilityOf(aRule);
        String coreId = coreIdOf(aRule);
        List<ValidationFinding> out = new ArrayList<>(byKey.size());
        for (Map.Entry<GroupKey, List<Violation>> e : byKey.entrySet())
        {
            List<String> names = e.getKey().names();
            List<String> named = e.getKey().named();
            int vc = names.size();
            List<Violation> group = e.getValue();

            RowFindingSlab.Builder slabBuilder = RowFindingSlab.builder(vc);
            // FMV-D5: partner rows only where every occurrence of the finding is a record-level
            // one (a dataset verdict, a collapsed or a Group finding of the same execution holds
            // fillers); added in the row slab's own loop, so the two builders sort alike
            Positions positions = partners == null ? null : positionsByKey.get(e.getKey());
            PartnerRowSlab.Builder partnerBuilder = partners != null && positions != null
                    && positions.allRecorded(partners)
                            ? PartnerRowSlab.builder(partners.partCount())
                            : null;
            for (int i = 0; i < group.size(); i++)
            {
                Violation v = group.get(i);
                String[] values = rowValues(withIdentity(v), names, coreId, v);
                int row = Math.toIntExact(v.getRow());
                slabBuilder.addRow(row, values);
                if (partnerBuilder != null && partners != null && positions != null)
                {
                    partners.addTo(partnerBuilder, row, positions.at(i));
                }
            }

            // The finding's key channel. D29 (phase 5b): a Group-sensitivity finding is LOCATED
            // BY ITS GROUP VARIABLES — the grouping key stamped on the violation wins over the
            // EC-40 record key, which describes the anchor row (a per-level accident) rather
            // than the group the finding is about. The group key is kept in full (no all-empty
            // drop — the key IS the finding's identity), with key source GROUP — also when it is
            // EMPTY (the data set carries no grouping column and is one group): the finding is
            // still a group finding and never takes the anchor row's EC-40 key (owner Q-A,
            // 2026-10-05; ValidationFindingLocation.GROUP_KEY_SOURCE). Non-grouped findings keep
            // the EC-40 path unchanged.
            // D-ROW0 (ENG2 relay): a finding none of whose violations names a row is a verdict
            // about the whole dataset (the absent-column fold of a Record rule included), so it
            // is DATASET-scoped whatever the rule's evaluation domain — a RECORD finding without
            // a row is in neither MemberFindingReport's row index nor its none-row list
            FindingScope findingScope = scope == FindingScope.RECORD && hasNoRow(group)
                    ? FindingScope.DATASET
                    : scope;
            boolean groupFinding = isGroupFinding(group);
            // RD-29 (owner 2026-11-03: "each string value is deduplicated (where it makes
            // sense)"): the key channel's names and values go through the app-global weak pool,
            // so a keyed run held in a manager shares one instance per distinct name and value,
            // as the v2 reader's intern window does for a report read back
            List<String> keyNames = internAll(groupFinding ? groupKeyNamesOf(group)
                    : withoutAllEmptyColumns(keyNamesOf(group), group));
            RowFindingSlab keySlab = RowFindingSlab.EMPTY;
            if (!keyNames.isEmpty())
            {
                RowFindingSlab.Builder keyBuilder = RowFindingSlab.builder(keyNames.size());
                for (Violation v : group)
                {
                    String[] keyValues = new String[keyNames.size()];
                    Map<String, String> vKeys = groupFinding ? v.getGroupKey() : v.getKeys();
                    for (int i = 0; i < keyNames.size(); i++)
                    {
                        String keyValue = vKeys == null ? null : vKeys.get(keyNames.get(i));
                        if (keyValue == null)
                        {
                            // 5b's S8: every violation of one finding comes from one rule x
                            // dataset and so from one key spec (a missing key CELL carries its
                            // marker, RuleRunner.reportedValue), so a key COLUMN the row's key
                            // map lacks is a producer defect, never a storage state. Measured
                            // 2026-10-05 over testdata/study: 0 such cells.
                            throw new IllegalStateException("rule " + coreId + " on " + aDomain
                                    + ", row " + v.getRowNumber() + ": the record key column "
                                    + keyNames.get(i) + " has no value in the row's key map "
                                    + vKeys + " — the report model stores no null (5b S8)");
                        }
                        keyValues[i] = Objects.requireNonNull(CDT.intern(keyValue));
                    }
                    keyBuilder.addRow(Math.toIntExact(v.getRow()), keyValues);
                }
                keySlab = keyBuilder.build();
            }

            // Location columns: the engine's collapsed `names` are already real columns, so just
            // drop any non-column tokens ($scalars, dataset-qualified refs). No name marker — the
            // variable_name collapse already resolved the targeted column into `names`. A null
            // scope is intentional: it tells columnsFor to keep the real variable columns.
            // The name-only columns are flagged too: the column a non-record finding lists by
            // name IS what the finding is about, so it is what the UI highlights
            // (PLAN-finding-values-record-level-only P2 — P1's interim dropped them).
            //
            // D5/D17: the identity entries withIdentity() injected are excluded here. They are
            // "which row" facts, not "what is wrong" facts, and one of them ("SEQ") is not even a
            // real column of the data set — it is the canonical report key, while the actual
            // column is <DOMAIN>SEQ. Leaving them in put a non-existent column into a field
            // documented as real-columns-only. Entries a rule genuinely declared in its own
            // Output_Variables are kept (see declaredNames).
            // PLAN-name-only-followups F3: the location names DATA COLUMNS only, so an
            // Output_Variables entry of the engine's metadata vocabulary
            // (OutputEntryKind.isMetadataOrVirtual: variable_*, define_variable_*, record_count,
            // …) is dropped too. Those entries stay reported columns (`names`, the values) — only
            // the highlight loses them. The engine filters them itself because FindingLocations
            // recognises token SHAPES only and cannot see this vocabulary (the datatable sits
            // below the engine). Only ENTRY tokens are classified: a column a finding names — the
            // name-only columns and the slot the variable_name collapse resolved — is a real
            // column whatever it is called (a provider may keep a lower-case dataset_src).
            // Name-only first: the collapsed variable used to be hoisted to the front of the
            // schema, so the finding's subject stays the first highlighted column.
            List<String> flaggedCandidates = new ArrayList<>(names.size() + named.size());
            flaggedCandidates.addAll(named);
            flaggedCandidates.addAll(withoutMetadataEntries(names, hoistedColumnOf(group)));
            List<String> flagged = withoutInjectedIdentity(flaggedCandidates,
                    declaredNames(aRule, group));
            ValidationFindingLocation location = ValidationFindingLocation.builder()
                    .dataset(aDomain)
                    .variableNames(
                            FindingLocations.columnsFor(findingScope, flagged, List.of(), Set.of()))
                    .keyVariableNames(keyNames)
                    .keySource(groupFinding ? ValidationFindingLocation.GROUP_KEY_SOURCE
                            : keySourceOf(aResult, keyNames))
                    .build();

            out.add(ValidationFinding.builder().source(SOURCE).ruleId(coreId)
                    .kind(FindingKind.RULE_VIOLATION)
                    .severity(severityOf(e.getKey().level(), aResult, aRule))
                    .executability(executability).scope(findingScope)
                    .message(messageOf(aRule, e.getKey().level(), aResult, group))
                    .variableNames(names).namedColumns(named).location(location)
                    .rows(slabBuilder.build()).keyRows(keySlab).merge(merge)
                    .partnerRows(partnerBuilder == null ? null : partnerBuilder.build()).build());
        }
        return out;
    }

    /**
     * The positions of one finding's violations in the execution's violation list — the index
     * {@link ViolationPartners} is aligned with ({@code PLAN-feature-finding-merge-view} FMV-D15);
     * a growing {@code int} array, no boxing.
     */
    private static final class Positions
    {

        private int[] values = new int[8];

        private int size;

        void add(int aPosition)
        {
            if (size == values.length)
            {
                values = java.util.Arrays.copyOf(values, size * 2);
            }
            values[size++] = aPosition;
        }


        int at(int aIndex)
        {
            return values[aIndex];
        }


        /** Whether every violation of the finding is a record-level occurrence. */
        boolean allRecorded(ViolationPartners aPartners)
        {
            for (int i = 0; i < size; i++)
            {
                if (!aPartners.isRecorded(values[i]))
                {
                    return false;
                }
            }
            return true;
        }
    }


    /**
     * The grouping key of a {@code RULE_VIOLATION} finding: the collapsed column schema, <b>the
     * claiming level</b> (Plan C §3.4) and the columns listed by name without a value
     * ({@code PLAN-finding-values-record-level-only} §7 M3).
     *
     * @param names
     *            the collapsed schema — the column list after the {@code variable_name} + partner
     *            collapse
     * @param level
     *            the level that claimed these rows, or {@code null} when the producing site
     *            resolved none (every single-level rule)
     * @param named
     *            the finding's name-only columns, in effective order
     */
    private record GroupKey(List<String> names, @Nullable Severity level, List<String> named)
    {

    }

    /**
     * The columns a violation's finding lists by name without a value, in order: the variable a
     * partner-less {@code variable_name} collapse names (5b's S7 — the finding's subject, with no
     * value of its own), then the engine's own list ({@link Violation#getNamedColumns()}). A name
     * the collapsed schema values wins over the list: a column cannot be valued and name-only at
     * once, and a value is the stronger statement.
     */
    private static List<String> namedColumnsOf(Collapse aCollapse, Violation aViolation)
    {
        List<String> engineNamed = aViolation.getNamedColumns();
        if (aCollapse.nameOnlyColumn() == null && engineNamed.isEmpty())
        {
            return List.of();
        }
        LinkedHashSet<String> named = new LinkedHashSet<>();
        if (aCollapse.nameOnlyColumn() != null)
        {
            named.add(aCollapse.nameOnlyColumn());
        }
        named.addAll(engineNamed);
        named.removeAll(aCollapse.names());
        return List.copyOf(named);
    }


    /**
     * Whether the group's violations are a Group-sensitivity finding — the engine stamped a group
     * key on them ({@link Violation#isGroupFinding()}; every violation of one rule × dataset
     * execution stamps one or none).
     */
    private static boolean isGroupFinding(List<Violation> aGroup)
    {
        for (Violation v : aGroup)
        {
            if (v.isGroupFinding())
            {
                return true;
            }
        }
        return false;
    }


    /**
     * The grouping variables of a Group finding — the key names of the first stamped group key.
     * Empty when the data set carries no grouping column (the whole data set is one group).
     */
    private static List<String> groupKeyNamesOf(List<Violation> aGroup)
    {
        for (Violation v : aGroup)
        {
            Map<String, String> key = v.getGroupKey();
            if (key != null)
            {
                return List.copyOf(key.keySet());
            }
        }
        return List.of();
    }


    /**
     * The message a {@code RULE_VIOLATION} finding reports (Plan C §3.6, ruling 6): the <b>claiming
     * level's</b> {@code Message} when that level declares one, else the rule's
     * {@code Outcome.Message} as carried on the execution result.
     *
     * <p>
     * ⚑ Resolved <b>here, at report time</b>, and never by copying the rule's message into every
     * level at load: copying it would put the same string in the {@code rules/} package once per
     * level and make {@code Outcome.Message} unchangeable without editing every level.
     * </p>
     *
     * <p>
     * The {@code getCheckLevels() != null} guard keeps the whole resolution off the shipped path —
     * a rule with no level map cannot declare a per-level message, so there is nothing to look up.
     * </p>
     */
    private static @Nullable String messageOf(Rule aRule, @Nullable Severity aLevel,
            RuleExecutionResult aResult, List<Violation> aGroup)
    {
        // PLAN-bugfix-corej-rule-per-domain-copies MD-12: the message of a COREJ rule names what
        // the specialised Check read on this dataset (MessageTokens), whichever declaration it
        // comes from; a publisher rule's message stays its sheet row's (MD-1, RV-P51T2a MED-1)
        return MessageTokens.resolve(aRule, declaredMessageOf(aRule, aLevel, aResult, aGroup));
    }


    /** The message as the rule declares it for this finding — {@link #messageOf}'s source. */
    private static @Nullable String declaredMessageOf(Rule aRule, @Nullable Severity aLevel,
            RuleExecutionResult aResult, List<Violation> aGroup)
    {
        // PLAN-present-empty-column-fold D7, narrowed by PLAN-message-folded-corpus-alignment Q6 /
        // P4: a rule declaring Outcome.Message_Folded reports a FOLDED finding under it — the
        // absent-column fold's or the collapse's dataset unit (Violation.Unit.DATASET_FOLDED). A
        // plain DATASET unit of the same rule is a dataset-constant verdict and keeps Message.
        // Before the level's own Message, which is a per-row message (§4.3 per-path table,
        // executeLevels).
        String folded = aRule.getOutcome() == null ? null : aRule.getOutcome().getMessageFolded();
        if (folded != null && !aGroup.isEmpty()
                && aGroup.getFirst().getUnit() instanceof Violation.Unit.Dataset unit
                && unit.folded())
        {
            return folded;
        }
        if (aLevel != null && aRule.getCheckLevels() != null)
        {
            net.cumba.corej.core.model.LevelCheck level = aRule.getCheckLevels().get(aLevel);
            if (level != null && level.message() != null)
            {
                return level.message();
            }
        }
        return aResult.getMessage();
    }


    /**
     * The severity a {@code RULE_VIOLATION} finding reports at — <b>read</b>, never decided here.
     *
     * <p>
     * ⚠⚠ This method must stay a pure read. The level is decided in {@code RuleRunner} and carried
     * out on the execution result, because the {@code .cdt} scenario checker
     * {@code ViolationLocationCheck} is handed a {@code RuleExecutionResult} and never sees a
     * {@code ValidationFinding} — a severity invented here would be invisible to every scenario.
     * </p>
     *
     * <p>
     * Precedence: the claiming level carried on the row, then the severity carried on the
     * execution, then <b>the rule's own effective severity</b>. The claiming level is part of the
     * finding's {@link GroupKey}, so every row of the group carries it by construction.
     * </p>
     *
     * <p>
     * ⚠⚠ <b>The rule is the authoritative fallback, not {@code ERROR}.</b> Reading the execution
     * result alone made the reported level depend on which execution path produced it — and a path
     * that builds its result from scratch instead of stamping it silently reported {@code ERROR}
     * for a rule authored {@code Warning}. Measured on {@code testdata/study}: <b>15 rules / 944
     * finding rows</b> came out an ERROR they were not. The rule is in scope here, its
     * {@code Severity} is the authored fact, and reading it makes the report correct no matter how
     * the result was built.
     * </p>
     *
     * <p>
     * ⚑ <b>Plan C phase 4 closed the "first is representative" hazard at its source:</b> the level
     * is part of the grouping key, so a group can no longer span two levels and there is no "rest
     * of the group" left to mislabel.
     * </p>
     */
    private static Severity severityOf(@Nullable Severity aLevel, RuleExecutionResult aResult,
            Rule aRule)
    {
        if (aLevel != null)
        {
            return aLevel;
        }
        if (aResult.getSeverity() != null)
        {
            return aResult.getSeverity();
        }
        return aRule.effectiveSeverity();
    }


    /**
     * The record-key schema for a violation group — the first non-empty key's names.
     *
     * <p>
     * Every violation in a group comes from the same rule × dataset and therefore the same
     * {@code RowKeySpec}, so the names are identical across the group and the first non-empty key
     * map names them. A group that mixes key-carrying and key-less violations is a producer defect:
     * the key slab refuses the key-less row ({@code IllegalStateException}, 5b S8), which
     * {@link #add} reports as one {@code ENGINE_ERROR} finding for the rule × dataset (P2 review
     * MED-1).
     * </p>
     */
    private static List<String> keyNamesOf(List<Violation> aGroup)
    {
        for (Violation v : aGroup)
        {
            Map<String, String> keys = v.getKeys();
            if (keys != null && !keys.isEmpty())
            {
                return List.copyOf(keys.keySet());
            }
        }
        return List.of();
    }


    /**
     * RD-29 of {@code PLAN-feature-finding-review-status}: the names canonicalised through the
     * app-global weak pool ({@link CDT#intern}), so every finding of a keyed run shares one
     * instance per key-variable name. An empty list is returned as is.
     */
    private static List<String> internAll(List<String> aNames)
    {
        if (aNames.isEmpty())
        {
            return aNames;
        }
        List<String> out = new ArrayList<>(aNames.size());
        for (String name : aNames)
        {
            out.add(Objects.requireNonNull(CDT.intern(name)));
        }
        return out;
    }


    /**
     * D7 — drops key columns that are unpopulated (missing, empty, or absent) for <em>every</em>
     * row of the finding ({@link RecordKeyResolver#isUnpopulated}).
     *
     * <p>
     * The always-append sponsor identifiers ({@code --SPID}, {@code --REFID}) are Permissible and
     * routinely declared-but-unpopulated, so without this a wide, entirely blank key would be
     * emitted on every row. Dropping is per finding, not per dataset: a column blank across this
     * finding's rows but populated elsewhere is still keyed on the finding that can use it.
     * </p>
     */
    private static List<String> withoutAllEmptyColumns(List<String> aKeyNames,
            List<Violation> aGroup)
    {
        if (aKeyNames.isEmpty())
        {
            return aKeyNames;
        }
        List<String> out = new ArrayList<>(aKeyNames.size());
        for (String name : aKeyNames)
        {
            for (Violation v : aGroup)
            {
                // Decided on the RAW cell (missing OR empty = unpopulated), never on the rendered
                // text, which prints a missing's marker (review round 2, M2).
                if (!RecordKeyResolver.isUnpopulated(v.getKeys(), name))
                {
                    out.add(name);
                    break;
                }
            }
        }
        return out;
    }


    /**
     * The key source label for a finding, or {@code null} when no key was resolved. The engine
     * resolves one tier per rule × dataset, so it is carried on the execution result rather than
     * repeated on every violation.
     */
    private static @Nullable String keySourceOf(RuleExecutionResult aResult, List<String> aKeyNames)
    {
        if (aKeyNames.isEmpty() || aResult.getKeySource() == null
                || aResult.getKeySource() == RecordKeyResolver.KeySource.NONE)
        {
            return null;
        }
        return aResult.getKeySource().name();
    }


    /**
     * Every variable name the rule itself projected into any violation's {@code values} — i.e. the
     * names that came from the rule's {@code Output_Variables} rather than from identity
     * augmentation.
     *
     * <p>
     * The union across the whole group is deliberate. EC-37's omit-don't-null contract means an
     * unresolved {@code Output_Variable} is absent from <em>some</em> rows' values, so sampling a
     * single violation could misclassify a genuinely declared {@code USUBJID} as injected and
     * wrongly strip it from the location.
     * </p>
     */
    private static Set<String> declaredNames(Rule aRule, List<Violation> aGroup)
    {
        Set<String> declared = new LinkedHashSet<>();
        // The rule's own declaration is authoritative and survives even when the variable did not
        // resolve on any row: EC-37 omits unresolved entries from `values`, so a rule declaring
        // USUBJID on a data set where it cannot be projected would otherwise look like injected
        // identity and be stripped from the location.
        List<String> authored = aRule.effectiveOutputVariablesOrAuthored();
        if (authored != null)
        {
            declared.addAll(authored);
        }
        for (Violation v : aGroup)
        {
            Map<String, String> values = v.getValues();
            if (values != null)
            {
                declared.addAll(values.keySet());
            }
        }
        return declared;
    }


    /**
     * Drops the identity keys {@link #withIdentity} injects, unless the rule declared them itself.
     */
    private static List<String> withoutInjectedIdentity(List<String> aNames, Set<String> aDeclared)
    {
        List<String> out = new ArrayList<>(aNames.size());
        for (String name : aNames)
        {
            boolean injectedIdentity = (USUBJID.equalsIgnoreCase(name)
                    || SEQ.equalsIgnoreCase(name)) && !aDeclared.contains(name);
            if (!injectedIdentity)
            {
                out.add(name);
            }
        }
        return out;
    }


    /**
     * Drops the {@code Output_Variables} entries of the engine's metadata vocabulary from a
     * finding's collapsed schema before it becomes the location ({@code PLAN-name-only-followups}
     * F3): an entry for which {@link OutputEntryKind#isMetadataOrVirtual} holds names a metadata
     * attribute or a dataset virtual, never a column of the data set. The same predicate
     * {@link OutputEntryKind#of} uses to read such an entry as metadata, so the location and the
     * value read cannot disagree — the one difference, {@code variable_value}, names the column
     * cursor and is no column either. Case-sensitive, as the value read is: an upper-case
     * {@code DATASET_NAME} is a column.
     *
     * <p>
     * The predicate classifies <em>entries</em>, never a column a finding names: the
     * {@code variable_name} collapse's resolved slot ({@code aHoisted}) is kept whatever it is
     * called, and the name-only columns never reach this filter.
     * </p>
     *
     * @param aNames
     *            the collapsed schema
     * @param aHoisted
     *            the column the {@code variable_name} collapse hoisted into the schema, or
     *            {@code null}
     */
    private static List<String> withoutMetadataEntries(List<String> aNames,
            @Nullable String aHoisted)
    {
        List<String> out = new ArrayList<>(aNames.size());
        for (String name : aNames)
        {
            if (name.equals(aHoisted) || !OutputEntryKind.isMetadataOrVirtual(name))
            {
                out.add(name);
            }
        }
        return out;
    }


    /**
     * The column the {@code variable_name} collapse hoisted into a finding's schema — the
     * {@code variable_name} value when a {@link #VARIABLE_NAME_PARTNERS partner} carries its value
     * ({@link #collapse}'s condition) — or {@code null}. Every violation of one finding shares the
     * collapsed schema, so the first one decides (O(1), not a pass over the rows).
     */
    private static @Nullable String hoistedColumnOf(List<Violation> aGroup)
    {
        @Nullable
        Map<String, String> values = aGroup.isEmpty() ? null : aGroup.getFirst().getValues();
        if (values == null)
        {
            return null;
        }
        String varName = values.get(VARIABLE_NAME);
        return varName != null && !varName.isBlank() && partnerKeyOf(values) != null ? varName
                : null;
    }


    private static ValidationFinding buildEngineErrorFinding(String aDomain, Rule aRule,
            RuleExecutionResult aResult)
    {
        String message = aResult.getStatusMessage();
        if (message == null || message.isEmpty())
        {
            message = "Rule engine error";
        }
        return buildEngineErrorFinding(aDomain, aRule, message);
    }


    /** The dataset-scoped {@code ENGINE_ERROR} finding of one rule × dataset, with its message. */
    private static ValidationFinding buildEngineErrorFinding(String aDomain, Rule aRule,
            String message)
    {
        return ValidationFinding.builder().source(SOURCE).ruleId(coreIdOf(aRule))
                .kind(FindingKind.ENGINE_ERROR).severity(Severity.ERROR)
                .executability(executabilityOf(aRule)).scope(FindingScope.DATASET).message(message)
                .variableNames(List.of()).location(ValidationFindingLocation.builder()
                        .dataset(aDomain).variableNames(List.of()).build())
                .rows(RowFindingSlab.EMPTY).build();
    }


    /**
     * Render the rule's declared {@link Executability} as the lower-cased Python form (e.g.
     * {@code "fully executable"}). Returns {@code null} when the rule does not declare one — the
     * Python report emits {@code null} for those rows too.
     */
    private static @Nullable String executabilityOf(Rule aRule)
    {
        Executability e = aRule.getExecutability();
        return e != null ? e.getPythonValue() : null;
    }

    /**
     * Partner keys for the {@code variable_name} collapse, in priority order (most specific wins).
     * When a violation's value map contains {@code variable_name} plus one of these keys, the two
     * are collapsed into a single schema entry named after the variable name's value (the actual
     * column in the data table); the partner's value becomes the row value for that slot. This is
     * what makes rules targeting a specific variable flag the correct table column in the UI.
     *
     * <p>
     * Covers both the record-level partner {@code variable_value} (cell-level findings) and the
     * five variable-level metadata attributes ({@code variable_name}, {@code variable_label},
     * {@code variable_data_type}, {@code variable_length}, {@code variable_format}).
     * </p>
     */
    private static final List<String> VARIABLE_NAME_PARTNERS = List.of("variable_value",
            "variable_label", "variable_data_type", "variable_length", "variable_format");

    /**
     * The {@code variable_name} + partner collapse of one violation's value map.
     *
     * @param names
     *            the collapsed schema: the targeted column (the {@code variable_name} value) when a
     *            partner carries its value, then every other key as-is
     * @param nameOnlyColumn
     *            the targeted column when the finding carries <b>no</b> partner value — the
     *            finding's subject, listed by name without a value ({@code namedColumns}; 5b's S7,
     *            which used to be a {@code null} slab cell) — or {@code null}
     */
    private record Collapse(Set<String> names, @Nullable String nameOnlyColumn)
    {
    }

    /**
     * Collapses a violation's value map into its schema, applying the variable_name/partner
     * collapse.
     *
     * <p>
     * When {@code variable_name} is present and one of {@link #VARIABLE_NAME_PARTNERS} is too, the
     * two become one schema entry named after the variable (the actual column), whose row value is
     * the partner's. With no partner the variable is the finding's <em>name-only</em> column
     * ({@link Collapse#nameOnlyColumn()}) and enters no schema slot: a slot with nothing to put in
     * it was 5b's S7 {@code null} cell. All other keys are added as-is.
     * </p>
     */
    private static Collapse collapse(Map<String, String> aValues)
    {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        if (aValues == null || aValues.isEmpty())
        {
            return new Collapse(names, null);
        }
        String varName = aValues.get(VARIABLE_NAME);
        boolean hasName = aValues.containsKey(VARIABLE_NAME) && varName != null
                && !varName.isBlank();
        String partnerKey = hasName ? partnerKeyOf(aValues) : null;
        if (hasName && partnerKey != null)
        {
            // The variable's value is hoisted into the schema so the UI flags the correct
            // column; the partner's value rides on that slot.
            names.add(varName);
        }
        for (Map.Entry<String, String> e : aValues.entrySet())
        {
            String key = e.getKey();
            if (hasName && VARIABLE_NAME.equals(key))
            {
                continue; // represented by varName (a schema slot, or the name-only column)
            }
            if (hasName && partnerKey != null && partnerKey.equals(key))
            {
                continue; // partner value is carried on the varName slot
            }
            names.add(key);
        }
        // A variable that is ALSO a plain key of the map (variable_name = DOMAIN beside a DOMAIN
        // entry) has a value of its own and is not name-only.
        String nameOnly = hasName && partnerKey == null && !names.contains(varName) ? varName
                : null;
        return new Collapse(names, nameOnly);
    }


    /** The first {@link #VARIABLE_NAME_PARTNERS partner} the value map carries, or null. */
    private static @Nullable String partnerKeyOf(Map<String, String> aValues)
    {
        for (String candidate : VARIABLE_NAME_PARTNERS)
        {
            if (aValues.containsKey(candidate))
            {
                return candidate;
            }
        }
        return null;
    }


    /**
     * Returns {@code aViolation.getValues()} augmented with {@code USUBJID}/{@code SEQ} from the
     * violation's identity fields when those keys aren't already present. Returns the original map
     * when no augmentation is needed (no identity, or both keys already populated by the rule's
     * Output_Variables).
     */
    private static Map<String, String> withIdentity(Violation aViolation)
    {
        String usubjid = aViolation.getUsubjid();
        String seq = aViolation.getSeq();
        Map<String, String> values = aViolation.getValues();
        if (usubjid == null && seq == null)
        {
            return values != null ? values : Map.of();
        }
        if (values == null)
        {
            Map<String, String> m = new LinkedHashMap<>();
            if (usubjid != null)
            {
                m.put(USUBJID, usubjid);
            }
            if (seq != null)
            {
                m.put(SEQ, seq);
            }
            return m;
        }
        boolean haveUsubjid = values.containsKey(USUBJID);
        boolean haveSeq = values.containsKey(SEQ);
        if ((haveUsubjid || usubjid == null) && (haveSeq || seq == null))
        {
            return values;
        }
        Map<String, String> m = new LinkedHashMap<>(values);
        if (usubjid != null && !haveUsubjid)
        {
            m.put(USUBJID, usubjid);
        }
        if (seq != null && !haveSeq)
        {
            m.put(SEQ, seq);
        }
        return m;
    }


    /**
     * Project a violation's value map onto the given name schema, applying the variable_name
     * collapse. Every slot is filled: the schema is the collapse of this very map, so a slot
     * nothing fills is a defect of the collapse, not a storage state — the report model stores no
     * {@code null} (5b's S7 / S9; {@code PLAN-finding-values-record-level-only} V6).
     */
    private static String[] rowValues(Map<String, String> aValues, List<String> aNames,
            @Nullable String aCoreId, Violation aViolation)
    {
        String[] out = new String[aNames.size()];
        if (aNames.isEmpty())
        {
            return out;
        }
        Map<String, String> values = aValues == null ? Map.of() : aValues;
        String varName = values.get(VARIABLE_NAME);
        boolean hasName = values.containsKey(VARIABLE_NAME) && varName != null
                && !varName.isBlank();
        String partnerKey = hasName ? partnerKeyOf(values) : null;
        for (int i = 0; i < aNames.size(); i++)
        {
            String name = aNames.get(i);
            String value;
            if (hasName && partnerKey != null && name.equals(varName))
            {
                value = values.get(partnerKey); // the partner's value rides on the varName slot
            }
            else
            {
                value = values.get(name);
            }
            if (value == null)
            {
                throw new IllegalStateException("rule " + aCoreId + ", row "
                        + aViolation.getRowNumber() + ": no value for the schema column " + name
                        + " in " + values + " — the report model stores no null (5b S7 / S9)");
            }
            out[i] = value;
        }
        return out;
    }


    private static @Nullable String coreIdOf(Rule aRule)
    {
        return aRule.effectiveId();
    }


    /** Whether no violation of {@code aGroup} names a row ({@code Violation.NO_ROW}, D-ROW0). */
    private static boolean hasNoRow(List<Violation> aGroup)
    {
        for (Violation v : aGroup)
        {
            if (v.getRow() >= 0)
            {
                return false;
            }
        }
        return true;
    }


    /**
     * §3.3 of {@code PLAN-leaf-scope-domain-inference.md} (owner rulings 2 and 9): the
     * {@code FindingScope} is a pure projection of the rule's evaluation domain — {@code {}} ⇒
     * {@code DATASET} (one verdict per dataset; a {@code $}-only rule included), {@code {VAR}} ⇒
     * {@code VARIABLE}, any row-bearing domain ⇒ {@code RECORD}. {@code null} when the rule never
     * compiled natively (no domain) so the finding's own shape decides.
     */
    private static @Nullable FindingScope scopeOf(Rule aRule)
    {
        net.cumba.corej.core.expr.eval.Domain domain = aRule.getEvaluationDomain();
        if (domain == null)
        {
            return null;
        }
        if (domain.rowCursor())
        {
            return FindingScope.RECORD;
        }
        return domain.varCursor() ? FindingScope.VARIABLE : FindingScope.DATASET;
    }

    // ------------------------------------------------------------------
    // Accumulator
    // ------------------------------------------------------------------


    private MemberAccumulator accumulatorFor(String aDomain, @Nullable String aFileName)
    {
        String key = aDomain.toUpperCase(Locale.ROOT);
        MemberAccumulator acc = members.get(key);
        if (acc == null)
        {
            acc = new MemberAccumulator(aDomain, aFileName);
            members.put(key, acc);
        }
        else if (acc.fileName == null && aFileName != null)
        {
            acc.fileName = aFileName;
        }
        return acc;
    }

    private static final class MemberAccumulator
    {

        final String domain;

        @Nullable
        String fileName;

        final List<ValidationFinding> findings = new ArrayList<>();

        MemberAccumulator(String aDomain, @Nullable String aFileName)
        {
            domain = aDomain;
            fileName = aFileName;
        }


        void add(ValidationFinding aFinding)
        {
            findings.add(aFinding);
        }
    }

}
