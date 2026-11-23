package net.cumba.corej.core.run;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.corej.core.exec.ScopeMatcher;
import net.cumba.corej.core.exec.StudyRuleClassifier;
import net.cumba.corej.core.model.Rule;
import org.jspecify.annotations.Nullable;

/**
 * One rule per {@code Core.Id} per run ({@code PLAN-bugfix-corej-rule-per-domain-copies} MD-22).
 *
 * <p>
 * A run that selects two packages carrying one id — a combined SENDIG 3.1.1 + DART run loads 306
 * CDISC, 354 FDA and 9 COREJ ids from both packages (measured 2026-11-23) — used to run every such
 * id twice: each finding reported twice, the second copy a separate review identity (its occurrence
 * ordinal 2), each rule listed twice in the rules report and every skip twice. The per-version
 * {@code Scope} of a merged rule (3.11) would extend that to the merged survivors.
 * </p>
 *
 * <p>
 * The variants of one id, compared as the packages WRITE them (their raw JSON, read again only for
 * the packages that share an id):
 * </p>
 * <ul>
 * <li><b>identical</b> — the id runs once, as the first package's rule;</li>
 * <li><b>different in {@code Scope} only</b>, with the same use case and the same study-level
 * standing — the id runs once, its scope the union of the variants: the first package's rule
 * carries the others ({@code Rule.getScopeVariants()}) and a dataset its own scope does not admit
 * runs the first variant whose scope does ({@code DatasetRuleResolver});</li>
 * <li><b>different otherwise</b> (a sponsor file re-defining a corpus id), or <b>loaded
 * differently</b> (one variant carries a load error the other does not) — every variant runs, as
 * before, and a WARNING names the id: one id with two Checks cannot be one rule.</li>
 * </ul>
 */
final class OneRulePerId
{

    private static final System.Logger LOGGER = System.getLogger(OneRulePerId.class.getName());

    private static final ObjectMapper TREE_READER = new ObjectMapper();

    private static final String SCOPE = "Scope";

    private OneRulePerId()
    {
    }

    /** One loaded rule: the package it came from and its key there. */
    record Loaded(Path file, String key, Rule rule)
    {
    }

    /**
     * The run's rules with one rule per id.
     *
     * @param aLoaded
     *            every loaded rule, in load order
     * @return the rules, in first-load order
     * @throws IOException
     *             if a package sharing an id cannot be read again
     */
    static List<Rule> collapse(List<Loaded> aLoaded) throws IOException
    {
        Map<String, List<Loaded>> byId = new LinkedHashMap<>();
        List<Object> order = new ArrayList<>(aLoaded.size());
        for (Loaded l : aLoaded)
        {
            String id = l.rule().effectiveId();
            if (id == null)
            {
                order.add(l);
                continue;
            }
            List<Loaded> group = byId.get(id);
            if (group == null)
            {
                group = new ArrayList<>(1);
                byId.put(id, group);
                order.add(id);
            }
            group.add(l);
        }
        if (order.size() == aLoaded.size())
        {
            return aLoaded.stream().map(Loaded::rule).toList();
        }
        Map<Path, JsonNode> trees = new HashMap<>();
        List<Rule> out = new ArrayList<>(order.size());
        int identical = 0;
        int scopeVariants = 0;
        List<String> different = new ArrayList<>();
        for (Object o : order)
        {
            if (o instanceof Loaded l)
            {
                out.add(l.rule());
                continue;
            }
            List<Loaded> group = Objects.requireNonNull(byId.get((String) o));
            if (group.size() == 1)
            {
                out.add(group.getFirst().rule());
                continue;
            }
            switch (kindOf(group, trees))
            {
            case IDENTICAL ->
            {
                identical++;
                out.add(group.getFirst().rule());
            }
            case SCOPE_ONLY ->
            {
                scopeVariants++;
                Rule primary = group.getFirst().rule();
                primary.setScopeVariants(
                        group.subList(1, group.size()).stream().map(Loaded::rule).toList());
                out.add(primary);
            }
            case DIFFERENT ->
            {
                different.add((String) o);
                group.forEach(l -> out.add(l.rule()));
            }
            }
        }
        if (identical + scopeVariants > 0)
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "{0} rule id(s) are carried by more than one selected package; each runs once"
                            + " ({1} identical, {2} with a scope per package, run over the union"
                            + " of their scopes)",
                    identical + scopeVariants, identical, scopeVariants);
        }
        if (!different.isEmpty())
        {
            LOGGER.log(System.Logger.Level.WARNING,
                    "{0} rule id(s) are carried by more than one selected package with different"
                            + " content beyond Scope; every variant runs and may report the same"
                            + " finding twice: {1}",
                    different.size(), String.join(", ", different));
        }
        return out;
    }

    /** How the variants of one id differ. */
    private enum Kind
    {
        IDENTICAL, SCOPE_ONLY, DIFFERENT
    }

    private static Kind kindOf(List<Loaded> aGroup, Map<Path, JsonNode> aTrees) throws IOException
    {
        JsonNode first = rawRule(aGroup.getFirst(), aTrees);
        boolean scopeDiffers = false;
        String firstError = aGroup.getFirst().rule().getLoadError();
        for (Loaded other : aGroup.subList(1, aGroup.size()))
        {
            // RV-P51T2a LOW-3: raw-identical variants can load differently by package (the
            // loader judges library reads against the package's PRIMARY standard); collapsed, a
            // first variant carrying the error would pass it through and the clean one never run
            if (!Objects.equals(firstError, other.rule().getLoadError()))
            {
                return Kind.DIFFERENT;
            }
            JsonNode raw = rawRule(other, aTrees);
            if (Objects.equals(first, raw))
            {
                continue;
            }
            if (!Objects.equals(withoutScope(first), withoutScope(raw))
                    || !sameStanding(aGroup.getFirst().rule(), other.rule()))
            {
                return Kind.DIFFERENT;
            }
            scopeDiffers = true;
        }
        return scopeDiffers ? Kind.SCOPE_ONLY : Kind.IDENTICAL;
    }


    /**
     * Whether two variants are treated alike by the readers of a rule's scope that see the rule
     * ONCE per run, not per dataset: the use-case filter and the study-anchor classification. A
     * union of scopes cannot be carried by one rule where these differ.
     *
     * <p>
     * The anchor classification ({@code StudyRuleClassifier.isAnchorEligible}) is decided by the
     * unrestricted-scope term: its other inputs, {@code Sensitivity} and the Check, are outside
     * {@code Scope} and so equal here, and a {@code Study} variant whose scope is restricted is a
     * load error, which {@link #kindOf} already treats as different (RV-P51T2a LOW-1: the separate
     * anchor term could never decide; memory <i>unreachable mutants — dead → delete</i>).
     * </p>
     */
    private static boolean sameStanding(Rule aOne, Rule aOther)
    {
        return Objects.equals(useCaseOf(aOne), useCaseOf(aOther))
                && StudyRuleClassifier.hasUnrestrictedScope(aOne) == StudyRuleClassifier
                        .hasUnrestrictedScope(aOther)
                && ScopeMatcher.hasScenarioScope(aOne) == ScopeMatcher.hasScenarioScope(aOther);
    }


    private static @Nullable String useCaseOf(Rule aRule)
    {
        return aRule.getScope() == null ? null : aRule.getScope().getUseCase();
    }


    private static @Nullable JsonNode withoutScope(@Nullable JsonNode aRule)
    {
        if (!(aRule instanceof ObjectNode object))
        {
            return aRule;
        }
        ObjectNode copy = object.deepCopy();
        copy.remove(SCOPE);
        return copy;
    }


    private static @Nullable JsonNode rawRule(Loaded aLoaded, Map<Path, JsonNode> aTrees)
        throws IOException
    {
        JsonNode tree = aTrees.get(aLoaded.file());
        if (tree == null)
        {
            tree = TREE_READER.readTree(aLoaded.file().toFile());
            aTrees.put(aLoaded.file(), tree);
        }
        JsonNode rules = tree.get("rules");
        return rules == null ? null : rules.get(aLoaded.key());
    }
}
