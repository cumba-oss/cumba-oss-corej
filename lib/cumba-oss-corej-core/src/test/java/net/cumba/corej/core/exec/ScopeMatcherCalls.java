package net.cumba.corej.core.exec;

import java.util.List;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.study.SplitDatasets;
import org.jspecify.annotations.Nullable;

/**
 * Test shorthand for {@link ScopeMatcher}: the boolean {@code matches*} forms and the defaulting
 * {@code describe*} overloads the tests call, forwarding to the production {@code describe*} entry
 * points with the defaults the removed overloads used to supply.
 *
 * <p>
 * ⭐ {@code PLAN-retire-dead-multi-match-lookup} U1 (A5–A9) removed them from {@code src/main}:
 * production calls only the reason-bearing full forms ({@code describeDomainMismatch} with the
 * data-derived unsplit name, {@code describeClassMismatch}, the 4-argument
 * {@code describeVariablesMismatch}, the set-valued {@code describeDataStructureMismatch} /
 * {@code describeSubclassMismatch}). The boolean API and the table-less / single-token /
 * qualified-blind conveniences had test callers only.
 * </p>
 *
 * <p>
 * ⚠ {@link #matchesDomain} / the 2-argument {@link #describeDomainMismatch} are the
 * <b>table-less</b> reading: the split base is derived from the name by
 * {@link SplitDatasets#unsplitName}, which is what those overloads did. It does not always agree
 * with the data-driven base production computes (see the production javadoc); a test that needs the
 * data-driven verdict passes the unsplit name itself.
 * </p>
 *
 * <p>
 * ⛔ Pure forwarders only — see {@link RuleRunnerCalls}.
 * </p>
 */
public final class ScopeMatcherCalls
{

    private ScopeMatcherCalls()
    {
    }


    /**
     * Whether {@code rule}'s domain scope admits {@code domainName}, read table-less (see
     * {@link #describeDomainMismatch(Rule, String)}).
     */
    public static boolean matchesDomain(Rule rule, String domainName)
    {
        return describeDomainMismatch(rule, domainName) == null;
    }


    /** Table-less: the split base is the name-derived {@link SplitDatasets#unsplitName}. */
    public static @Nullable String describeDomainMismatch(Rule rule, String domainName)
    {
        return describeDomainMismatch(rule, domainName,
                domainName == null ? null : SplitDatasets.unsplitName(domainName));
    }


    /**
     * {@link ScopeMatcher#describeDomainMismatch} with an explicit {@code unsplitName}, passed
     * through; {@code null} when the domain scope matches, otherwise the mismatch description.
     */
    public static @Nullable String describeDomainMismatch(Rule rule, String domainName,
            @Nullable String unsplitName)
    {
        return ScopeMatcher.describeDomainMismatch(rule, domainName, unsplitName);
    }


    /**
     * Whether {@code rule}'s class scope admits {@code className}: {@code true} iff
     * {@link ScopeMatcher#describeClassMismatch} reports no mismatch.
     */
    public static boolean matchesClass(Rule rule, @Nullable String className)
    {
        return ScopeMatcher.describeClassMismatch(rule, className) == null;
    }


    /**
     * Whether {@code rule}'s variable scope is met by {@code meta}, with no domain prefix (see
     * {@link #describeVariablesMismatch(Rule, DataTableMeta, String, ScopeVariableSource)}).
     */
    public static boolean matchesVariables(Rule rule, DataTableMeta meta)
    {
        return describeVariablesMismatch(rule, meta, null) == null;
    }


    /**
     * Whether {@code rule}'s variable scope is met by {@code meta} under {@code domainPrefix}, with
     * no foreign-metadata source (see
     * {@link #describeVariablesMismatch(Rule, DataTableMeta, String, ScopeVariableSource)}).
     */
    public static boolean matchesVariables(Rule rule, DataTableMeta meta,
            @Nullable String domainPrefix)
    {
        return describeVariablesMismatch(rule, meta, domainPrefix) == null;
    }


    /** The meta-only variable-scope check with no domain prefix and no foreign-metadata source. */
    public static @Nullable String describeVariablesMismatch(Rule rule, DataTableMeta meta)
    {
        return describeVariablesMismatch(rule, meta, null);
    }


    /**
     * The meta-only variable-scope check under {@code domainPrefix} with no foreign-metadata
     * source, so every qualified entry is a mismatch (see
     * {@link #describeVariablesMismatch(Rule, DataTableMeta, String, ScopeVariableSource)}).
     */
    public static @Nullable String describeVariablesMismatch(Rule rule, DataTableMeta meta,
            @Nullable String domainPrefix)
    {
        return describeVariablesMismatch(rule, meta, domainPrefix, null);
    }


    /**
     * The production entry point, passed through. ⚠ With {@code foreign == null} every qualified
     * entry is undecidable and therefore a mismatch (the former 4-argument overload's
     * {@code IGNORE} reading — undecidable counts as satisfied — was retired with the
     * {@code QualifiedEntryPolicy} enum, K6, 2026-09-25).
     */
    public static @Nullable String describeVariablesMismatch(Rule rule, DataTableMeta meta,
            @Nullable String domainPrefix, @Nullable ScopeVariableSource foreign)
    {
        return ScopeMatcher.describeVariablesMismatch(rule, meta, domainPrefix, foreign);
    }


    /**
     * The TABLE form production calls since PACK I E1 — the one that can see a blank column (ECT-Q5
     * ⓐ extended to the scope gate, PI-C4). The meta-only forms above answer "never blank".
     */
    public static @Nullable String describeVariablesMismatch(Rule rule, IDataTable table,
            @Nullable String domainPrefix, @Nullable ScopeVariableSource foreign)
    {
        return ScopeMatcher.describeVariablesMismatch(rule, table, domainPrefix, foreign);
    }


    /**
     * Whether {@code rule}'s data-structure scope admits the single {@code detectedStructure}
     * ({@code null} = none detected); see {@link #describeDataStructureMismatch(Rule, String)}.
     */
    public static boolean matchesDataStructure(Rule rule, @Nullable String detectedStructure)
    {
        return describeDataStructureMismatch(rule, detectedStructure) == null;
    }


    /**
     * Whether {@code rule}'s data-structure scope admits the detected structure set: {@code true}
     * iff {@link #describeDataStructureMismatch(Rule, List)} reports no mismatch.
     */
    public static boolean matchesDataStructure(Rule rule, List<String> detectedStructures)
    {
        return describeDataStructureMismatch(rule, detectedStructures) == null;
    }


    /** Single token: a one-element set (no structure hierarchy applied); {@code null} = none. */
    public static @Nullable String describeDataStructureMismatch(Rule rule,
            @Nullable String detectedStructure)
    {
        return describeDataStructureMismatch(rule,
                detectedStructure == null ? List.of() : List.of(detectedStructure));
    }


    /**
     * {@link ScopeMatcher#describeDataStructureMismatch} over the detected structure set, passed
     * through; {@code null} when matching, otherwise the mismatch description.
     */
    public static @Nullable String describeDataStructureMismatch(Rule rule,
            List<String> detectedStructures)
    {
        return ScopeMatcher.describeDataStructureMismatch(rule, detectedStructures);
    }

    /**
     * The structure set a subclass-axis test passes when its rule carries no
     * {@code Scope.Subclasses.Within}: such a rule reads no structure (EG-SCOPE-01), so the set is
     * deliberately undetermined. A test of a {@code Within} rule passes the dataset's real set.
     */
    public static final List<String> UNREAD_STRUCTURES = List.of();

    /**
     * Single token: a one-element set; {@code null} = no subclass detected. The structure set is
     * explicit (EG-SCOPE-01): no overload drops it, so no call can skip a {@code Within}.
     */
    public static @Nullable String describeSubclassMismatch(Rule rule,
            List<String> detectedStructures, @Nullable String detectedSubclass)
    {
        return describeSubclassMismatch(rule, detectedStructures,
                detectedSubclass == null ? List.of() : List.of(detectedSubclass));
    }


    /**
     * {@link ScopeMatcher#describeSubclassMismatch} over the detected structure and subclass sets,
     * passed through; {@code null} when matching, otherwise the mismatch description.
     */
    public static @Nullable String describeSubclassMismatch(Rule rule,
            List<String> detectedStructures, List<String> detectedSubclasses)
    {
        return ScopeMatcher.describeSubclassMismatch(rule, detectedStructures, detectedSubclasses);
    }
}
