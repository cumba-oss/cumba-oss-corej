package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.corej.core.model.DomainScope;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.Scope;
import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;

/**
 * The engine's positive record that a rule's scope names a dataset the study does not hold
 * ({@code PLAN-feature-engine-absent-dataset-record}, EG-C5 branch (i), catalog O-1105).
 *
 * <p>
 * Without it, a rule scoped to {@code Include: [EX]} on a study without EX reads <em>"domain DM not
 * in Scope.Domains.Include [EX]"</em> once per present dataset and nothing names EX. This function
 * answers one entry per dataset the rule's {@code Scope.Domains.Include} names <b>explicitly</b>
 * that the study lacks; {@code LibraryValidator} writes each as a {@code Skipped_Rules} row (the
 * existing three-key shape) and the scenario harness's {@code #absent} judges on the same entries.
 * One function, two readers: every filter lives here, so production and the harness can never
 * disagree on what the record holds (D-AR-7).
 * </p>
 *
 * <ul>
 * <li><b>Which names</b> (D-AR-2): explicit dataset names only
 * ({@link ScopeMatcher#isExplicitDomainName}); {@code ALL}, {@code NONE}, a strict {@code --}
 * token, a glob or {@code /…/} pattern and the {@code Classes} / {@code Data_Structures} /
 * {@code Subclasses} axes name no dataset, so there is nothing to record (gap AR-G1). A list
 * holding {@code ALL} restricts nothing and records nothing. A name the rule's own {@code Exclude}
 * matches is not recorded. {@code Requirements.Datasets} absence is <em>not</em> here: the runner
 * already names it as the skip reason on the in-scope primary (F4).</li>
 * <li><b>Absent</b> (D-AR-3): the scope matcher's own presence legs — the name, or a split member
 * whose data-derived domain is the name — which is {@link SplitDomainResolution#isPresentAsDomain}.
 * ⚠ Never {@code AbsentDatasetSkip}'s {@code resolvesExactOnly} narrowing: that is a fact about a
 * Check that reads the dataset by exact name, not about scope, and with it a rule
 * {@code Include [QS]} on a study with {@code QS1} + {@code QS2} would run on both <em>and</em> be
 * told QS is not in the study (F5). Reference datasets resolve, so they count as present.</li>
 * <li><b>Presence without a load</b> (RV-T2b P23 fold, HIGH-1 / MED-1): the record runs after the
 * per-dataset loop, outside its per-dataset fault handling, so it must neither load what the run
 * never needed nor let a load failure escape. A name the inventory lists
 * ({@link DatasetResolver.WithInventory#availableDatasets}, in the spellings
 * {@link SplitDomainResolution#byName} tries) is present <em>without</em> loading it — in a
 * filtered run the unselected members are references loaded only if needed. Only a name the
 * inventory does not list is resolved: a two-character name by a member walk that loads each member
 * at most once per run, in which a member that cannot be read counts as <em>present</em> (its
 * domain is unknown, so the record cannot claim the name is absent; its load failure is the
 * per-dataset warning's); any other name through the scope's presence legs, where a load failure
 * also counts as present. The answer is memoised per resolver and name.</li>
 * <li><b>Which rules</b> (D-AR-4): a rule with a load error answers nothing (it keeps its ERROR,
 * and its {@code Scope} may hold a pattern the matchers must never re-compile); a rule the run's
 * use case excludes answers nothing (it keeps exactly its use-case rows, one per target
 * dataset).</li>
 * </ul>
 */
public final class ScopeAbsence
{

    /**
     * The reason of one record entry: the absent dataset, then the {@code Include} list as
     * {@code ScopeMatcher.describeDomainMismatch} prints it. ⚠ Frozen at the plan's hand-over H-AR:
     * scenarios pin it through {@code #expect-skip-reason} (a substring match).
     */
    public static final String REASON_FORMAT = "dataset %s is not in the study; Scope.Domains.Include %s names it";

    /**
     * Per-resolver memo of the presence answer for a name the inventory does not list: weak
     * resolver identity (a run's resolver dies with its run), upper-cased name → present. A member
     * that cannot be read is re-read by its supplier on every call (a failure is not memoised), so
     * without this a corrupt member would be read once per rule naming an absent dataset.
     */
    private static final Map<DatasetResolver, ConcurrentHashMap<String, Boolean>> UNLISTED = Collections
            .synchronizedMap(new WeakHashMap<>());

    private ScopeAbsence()
    {
    }

    /**
     * One record entry.
     *
     * @param dataset
     *            the absent dataset, as the {@code Include} entry spells it
     * @param reason
     *            {@link #REASON_FORMAT} filled in
     */
    public record Entry(String dataset, String reason)
    {

        public Entry
        {
            Objects.requireNonNull(dataset, "dataset");
            Objects.requireNonNull(reason, "reason");
        }
    }

    /**
     * The record for one rule of a run: one entry per explicit {@code Scope.Domains.Include} name
     * the study does not hold, in {@code Include} order, each name once.
     *
     * @param aRule
     *            the rule
     * @param aResolver
     *            the run's resolver (target and reference datasets, with the Define's declared
     *            domains where the run has one)
     * @param aUseCase
     *            the run's use case, or {@code null} when none was given
     * @return the entries; empty for a load-error rule, a rule the use case excludes, and a rule
     *         whose scope names no absent dataset
     */
    public static List<Entry> of(Rule aRule, DatasetResolver aResolver, @Nullable String aUseCase)
    {
        Objects.requireNonNull(aRule, "rule");
        Objects.requireNonNull(aResolver, "resolver");
        if (aRule.getLoadError() != null || !ScopeMatcher.matchesUseCase(aRule, aUseCase))
        {
            return List.of();
        }
        Scope scope = aRule.getScope();
        DomainScope domains = scope == null ? null : scope.getDomains();
        if (domains == null)
        {
            return List.of();
        }
        List<String> include = domains.getInclude();
        if (include == null || include.isEmpty() || ScopeMatcher.includesAll(include))
        {
            return List.of();
        }
        List<String> exclude = domains.getExclude();
        List<Entry> out = new ArrayList<>(0);
        Set<String> seen = new LinkedHashSet<>();
        for (String name : include)
        {
            if (name == null || !ScopeMatcher.isExplicitDomainName(name)
                    || !seen.add(name.toUpperCase(Locale.ROOT)))
            {
                continue;
            }
            if (exclude != null && !exclude.isEmpty()
                    && ScopeMatcher.firstMatchingDomainEntry(exclude, name) != null)
            {
                continue;
            }
            if (!isPresent(aResolver, name))
            {
                out.add(new Entry(name, String.format(Locale.ROOT, REASON_FORMAT, name, include)));
            }
        }
        return out.isEmpty() ? List.of() : List.copyOf(out);
    }


    /**
     * Whether {@code name} is in the study (class Javadoc, "Absent" and "Presence without a load").
     *
     * @param aResolver
     *            the run's resolver
     * @param name
     *            an explicit dataset name of the rule's {@code Include}
     * @return {@code false} only when the study certainly does not hold the name
     */
    private static boolean isPresent(DatasetResolver aResolver, String name)
    {
        if (!(aResolver instanceof DatasetResolver.WithInventory inv))
        {
            return presentOrUnreadable(aResolver, name);
        }
        // a listed name is present without a load; only an unlisted one is resolved, memoised
        return isListed(inv, name) || UNLISTED.computeIfAbsent(inv, _ -> new ConcurrentHashMap<>())
                .computeIfAbsent(name.toUpperCase(Locale.ROOT),
                        _ -> name.length() == 2 ? hasMemberOfDomain(inv, name)
                                : presentOrUnreadable(inv, name));
    }


    /** Whether the inventory lists {@code name} as written, upper- or lower-cased — no load. */
    private static boolean isListed(DatasetResolver.WithInventory inv, String name)
    {
        Set<String> listed = inv.availableDatasets();
        return listed.contains(name) || listed.contains(name.toUpperCase(Locale.ROOT))
                || listed.contains(name.toLowerCase(Locale.ROOT));
    }


    /**
     * The scope's presence legs ({@link SplitDomainResolution#isPresentAsDomain}: the name, a
     * supplemental family), a load failure counting as present.
     */
    private static boolean presentOrUnreadable(DatasetResolver aResolver, String name)
    {
        try
        {
            return SplitDomainResolution.isPresentAsDomain(aResolver, name);
        }
        catch (RuntimeException _)
        {
            return true; // unreadable: the record cannot claim the name is absent
        }
    }


    /**
     * The split leg for a two-character name the inventory does not list: some member whose
     * data-derived domain is {@code domain}, as {@code SplitDomainResolution}'s member walk decides
     * it, reading first the domains the run already recorded and loading a member only when its
     * domain is still unknown (each member at most once per run: the facts memo). Unlike that walk,
     * a member that cannot be read counts as a member here — the walk serves a positive claim of
     * absence, which an unreadable member makes unknowable.
     */
    private static boolean hasMemberOfDomain(DatasetResolver.WithInventory inv, String domain)
    {
        InventoryMemberFacts.Memo memo = InventoryMemberFacts.memo(inv);
        List<String> unknown = new ArrayList<>(0);
        for (String member : inv.availableDatasets())
        {
            InventoryMemberFacts.Facts known = memo.recorded(member);
            if (known == null)
            {
                unknown.add(member);
            }
            else if (domain.equalsIgnoreCase(known.cdiscDomain()))
            {
                return true;
            }
        }
        for (String member : unknown)
        {
            try
            {
                IDataTable table = inv.resolve(member);
                if (table == null)
                {
                    continue;
                }
                InventoryMemberFacts.Facts facts = memo.record(member, table);
                String memberDomain = facts != null ? facts.cdiscDomain()
                        : CdiscDomainResolver.cdiscDomainOf(table, inv);
                if (domain.equalsIgnoreCase(memberDomain))
                {
                    return true;
                }
            }
            catch (RuntimeException _)
            {
                return true; // unreadable: its domain is unknown, so the name is not claimed absent
            }
        }
        return false;
    }
}
