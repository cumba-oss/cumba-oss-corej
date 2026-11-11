package net.cumba.corej.core.exec;

import java.util.List;

import lombok.Builder;
import lombok.Value;
import net.cumba.datatable.report.FindingMerge;
import net.cumba.datatable.report.Severity;
import org.jspecify.annotations.Nullable;

// @Builder.Default's generated all-args constructor trips NullAway's init check (NullAway#917);
// Lombok's @Value still enforces the field set at build() time.
/**
 * The result of executing one rule against one dataset: its status ({@code EXECUTED},
 * {@code SKIPPED} or {@code ERROR} with a status message), the materialised violations — capped by
 * the per-rule findings limit, with {@link #totalViolationCount} keeping the true count — and the
 * per-execution properties that belong to the rule × dataset rather than to one row (effective
 * severity, record-key source, runtime, binding ledger). Immutable; built with {@code builder()}.
 */
@SuppressWarnings("NullAway.Init")
@Value
@Builder(toBuilder = true)
public class RuleExecutionResult
{

    @Nullable
    String ruleId;

    @Nullable
    String message;

    List<Violation> violations;

    long totalRows;

    /** Execution status. Defaults to {@link RuleExecutionStatus#EXECUTED}. */
    @Builder.Default
    RuleExecutionStatus status = RuleExecutionStatus.EXECUTED;

    /** Additional detail when status is SKIPPED or ERROR. */
    @Nullable
    String statusMessage;

    /**
     * Why a SKIPPED result's provider read could not answer ({@link ProviderSkipCause}), or
     * {@code null} for every other result — set by the engine where it decides the skip, never
     * derived from {@link #statusMessage}'s words (engine-language terminal review B MED-2).
     */
    @Nullable
    ProviderSkipCause providerSkipCause;

    /**
     * True violation count, which may exceed {@link #violations} size when the per-rule findings
     * cap truncated the materialised list (see {@link ViolationSink} / {@link EngineLimits}). The
     * default {@code -1} means "no cap applied — use {@code violations.size()}", so the many
     * builder sites that do not set it stay correct.
     */
    @Builder.Default
    long totalViolationCount = -1;

    /**
     * Wall-clock execution time in milliseconds for this rule against one dataset, as measured by
     * the orchestrator — always this rule's own cost. Default {@code -1} means "not measured" (e.g.
     * a rule skipped before execution); {@code 0} is a legitimately fast rule.
     *
     * <p>
     * ⚑ It used to be apportioned evenly across a cohort's members
     * ({@code cohortWallMs / cohortSize}); the cohort runner is retired
     * ({@code PLAN-retire-cohort-runner.md}), so no value is an approximation any more.
     * </p>
     */
    @Builder.Default
    long runtimeMillis = -1;

    /**
     * EC-40 — which tier produced the record key carried on this execution's {@link Violation}s. A
     * property of the rule × dataset (one {@code RowKeySpec} is resolved per execution), not of an
     * individual row, which is why it lives here rather than on each violation.
     * {@link RecordKeyResolver.KeySource#NONE} whenever no key was resolved — including under the
     * default {@code corej.findingKeys=off}.
     */
    @Builder.Default
    RecordKeyResolver.KeySource keySource = RecordKeyResolver.KeySource.NONE;

    /**
     * The rule's <b>effective</b> severity for this execution — the authored {@code Severity}, or
     * {@link Severity#ERROR} when the rule omits the field.
     *
     * <p>
     * A property of the rule × dataset execution, not of an individual row, which is why it sits
     * here. An individual row may still be claimed by a <em>stricter</em> level once per-level
     * Checks land (phase 4); that per-row value rides on {@link Violation#getLevel()} and wins over
     * this one. {@code null} means "not resolved" and the reader falls back to {@code ERROR}.
     * </p>
     */
    @Builder.Default
    @Nullable
    Severity severity = null;

    /**
     * Phase 6 ({@code PLAN-typed-expression-engine.md}, D8/D41/D41b) — the per-binding record of a
     * variable-cursor execution: bindings iterated, plus one {@link BindingOutcome} per noteworthy
     * binding. {@code null} on every non-variable-cursor path (broadcast, row, grouped, skips and
     * errors), where the per-(rule, dataset) result is itself the binding carrier. Never rendered
     * into JSON report v1 (D57 — frozen).
     */
    @Nullable
    BindingLedger bindings;

    /**
     * The merge this execution was evaluated on ({@code PLAN-feature-finding-merge-view} FMV-D1) —
     * the merged evaluation view's descriptor, which every finding of the execution carries — or
     * {@code null}: nothing was merged, or the view held only supplemental qualifiers the rule
     * never names. Stamped once, where {@code RuleRunner} hands the execution's result out.
     */
    @Nullable
    FindingMerge merge;

    /**
     * The partner record of each part of {@link #merge} per materialised violation, aligned with
     * {@link #violations} (FMV-R4, FMV-D15), or {@code null}: no merge, no part whose partner is
     * recorded, or no record-level finding. Never set without {@link #merge}.
     */
    @Nullable
    ViolationPartners partnerRows;

    /**
     * The true number of violations: {@link #totalViolationCount} when a cap was applied, else the
     * size of the materialised list (0 when there is none), saturated at {@link Integer#MAX_VALUE}.
     *
     * @return the violation count
     */
    public int getViolationCount()
    {
        if (totalViolationCount >= 0)
        {
            return (int) Math.min(totalViolationCount, Integer.MAX_VALUE);
        }
        return violations != null ? violations.size() : 0;
    }


    /**
     * {@code true} when the materialised {@link #violations} list was capped below the true total.
     */
    public boolean isTruncated()
    {
        return totalViolationCount > (violations != null ? violations.size() : 0);
    }


    /**
     * Whether the execution found at least one violation ({@link #getViolationCount()} above 0).
     *
     * @return {@code true} when there is a violation
     */
    public boolean hasViolations()
    {
        return getViolationCount() > 0;
    }


    /**
     * Whether the rule was skipped for this dataset ({@link RuleExecutionStatus#SKIPPED}).
     *
     * @return {@code true} when skipped
     */
    public boolean isSkipped()
    {
        return status == RuleExecutionStatus.SKIPPED;
    }


    /**
     * Whether the rule failed to execute for this dataset ({@link RuleExecutionStatus#ERROR}).
     *
     * @return {@code true} on an execution error
     */
    public boolean isError()
    {
        return status == RuleExecutionStatus.ERROR;
    }

}
