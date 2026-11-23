package net.cumba.corej.core.gen;

import java.util.List;
import java.util.Map;

import net.cumba.corej.core.model.Rule;

/**
 * The rules that apply to one dataset, as resolved by
 * {@link net.cumba.corej.core.exec.DatasetRuleResolver}, together with a report documenting what
 * was delivered and which source rules were skipped.
 */
public class GeneratedRulePackage
{

    private final List<Rule> rules;

    private final List<SkippedSourceRule> skippedSourceRules;

    private final RuleGenerationReport report;

    private final Map<String, List<String>> formerCoverage;

    /**
     * A package of the rules resolved for one dataset. Both lists are copied into unmodifiable
     * lists.
     *
     * @param rules
     *            the rules that apply to the dataset
     * @param skippedSourceRules
     *            the source rules that were not delivered, with their reasons
     * @param report
     *            the report of what was delivered (kept as given, not copied)
     */
    public GeneratedRulePackage(List<Rule> rules, List<SkippedSourceRule> skippedSourceRules,
            RuleGenerationReport report)
    {
        this(rules, skippedSourceRules, report, Map.of());
    }


    /**
     * A package of the rules resolved for one dataset, with the merged-away ids each rule's former
     * scopes admitted on it ({@code PLAN-bugfix-corej-rule-per-domain-copies} B2).
     *
     * @param rules
     *            the rules that apply to the dataset
     * @param skippedSourceRules
     *            the source rules that were not delivered, with their reasons
     * @param report
     *            the report of what was delivered (kept as given, not copied)
     * @param formerCoverage
     *            per rule id, the ids merged into it whose own {@code Scope} admits the dataset
     *            (copied)
     */
    public GeneratedRulePackage(List<Rule> rules, List<SkippedSourceRule> skippedSourceRules,
            RuleGenerationReport report, Map<String, List<String>> formerCoverage)
    {
        this.rules = List.copyOf(rules);
        this.skippedSourceRules = List.copyOf(skippedSourceRules);
        this.report = report;
        this.formerCoverage = Map.copyOf(formerCoverage);
    }


    /**
     * Per rule id, the ids the run's rule-id map merged into it whose own {@code Scope} admits this
     * dataset ({@code Rule.getFormerScopes()}); empty without a map.
     *
     * @return the coverage, unmodifiable
     */
    public Map<String, List<String>> getFormerCoverage()
    {
        return formerCoverage;
    }


    public List<Rule> getRules()
    {
        return rules;
    }


    /**
     * Static input rules that the generator considered for this dataset but rejected by scope —
     * non-matching domain, non-matching class, non-matching variables, or a template whose required
     * scope didn't match. Executability is not a rejection reason (mirrors Python; the field is
     * recorded on the validation result but does not gate execution). Each entry pairs the source
     * rule with a human-readable reason. Used by
     * {@link net.cumba.corej.core.report.LibraryValidator} to surface a {@code SKIPPED} runtime
     * entry per (rule, dataset) so the runtime report is a complete proof that every input rule was
     * considered.
     */
    public List<SkippedSourceRule> getSkippedSourceRules()
    {
        return skippedSourceRules;
    }


    public RuleGenerationReport getReport()
    {
        return report;
    }

}
