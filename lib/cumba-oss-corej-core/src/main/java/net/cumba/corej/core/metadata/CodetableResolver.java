package net.cumba.corej.core.metadata;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.cdisc.metadata.store.CodetableEdition;
import net.cumba.cdisc.metadata.store.CodetablePairing;
import net.cumba.cdisc.metadata.store.CodetableRole;
import net.cumba.cdisc.metadata.store.CodetableSheet;
import net.cumba.cdisc.metadata.store.StoredCodetables;
import net.cumba.corej.core.exec.CodetableAnswer;
import net.cumba.datatable.metadata.ICodeList;
import net.cumba.datatable.metadata.ICodelistEntry;
import org.jspecify.annotations.Nullable;

/**
 * The store-backed half of {@code codetable_terms} ({@code PLAN-corej-engine-sdtm-increment-gaps}
 * G-350, U2-23): the seeded codetables of the bound store, the run's CT precedence head and the
 * bound CT's codelists answer one {@link CodetableAnswer} per (codetable, domain, key set, role),
 * built once and held immutable (thread-safe: the memo is a {@link ConcurrentHashMap} of immutable
 * values).
 *
 * <p>
 * The SKIP arms of ENG-D23, in order (arm 0, no provider, is the function's):
 * </p>
 * <ol>
 * <li>NOT_SEEDED — {@link CodetableAnswer#NOT_SEEDED};</li>
 * <li>OUTDATED — {@link CodetableAnswer#OUTDATED};</li>
 * <li>no edition of the codetable;</li>
 * <li>no SDTM CT package bound, or no edition dated on or before the precedence head's date (ENG-Q4
 * (a), the edition in force);</li>
 * <li>no sheet of the edition in force keys the domain by the rule's {@code key=} set;</li>
 * <li>a codelist a pairing of the requested role names is absent from the bound CT.</li>
 * </ol>
 * <p>
 * Then per key tuple (ENG-D16): the union, order-preserving and de-duplicated, of the listed terms
 * and every term of each whole-codelist pairing as the bound CT holds it, over the pairings of the
 * requested role. A tuple with any UNCLASSIFIED pairing, or with any pairing of the requested role
 * whose codelist is extensible in the bound CT, answers empty as a whole (review L1); a tuple with
 * only other-role pairings answers empty.
 * </p>
 */
final class CodetableResolver
{

    private static final String NOT_SEEDED = CodetableAnswer.NOT_SEEDED;

    private static final String OUTDATED = CodetableAnswer.OUTDATED;

    private static final String NO_EDITION = CodetableAnswer.NO_EDITION;

    private static final Pattern CT_DATE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})$");

    private final StoredCodetables codetables;

    private final @Nullable String headCtPackageId;

    private final Function<String, Optional<ICodeList>> codelists;

    private final Map<List<Object>, CodetableAnswer> answers = new ConcurrentHashMap<>();

    /**
     * @param aCodetables
     *            the bound store's part (or a scenario's)
     * @param aHeadCtPackageId
     *            the CT selection's precedence head, {@code null} when no CT is bound
     * @param aCodelists
     *            the bound CT's codelist lookup by NCI C-code
     */
    CodetableResolver(StoredCodetables aCodetables, @Nullable String aHeadCtPackageId,
            Function<String, Optional<ICodeList>> aCodelists)
    {
        codetables = Objects.requireNonNull(aCodetables, "codetables");
        headCtPackageId = aHeadCtPackageId;
        codelists = Objects.requireNonNull(aCodelists, "codelists");
    }


    /** See {@code MetadataProvider.getCodetableTerms}. */
    CodetableAnswer answer(String aCodetable, String aDomain, List<String> aKeys,
            CodetableRole aRole)
    {
        return answers.computeIfAbsent(List.of(aCodetable, aDomain, List.copyOf(aKeys), aRole),
                _ -> compute(aCodetable, aDomain, aKeys, aRole));
    }


    private CodetableAnswer compute(String aCodetable, String aDomain, List<String> aKeys,
            CodetableRole aRole)
    {
        if (!(codetables instanceof StoredCodetables.Seeded seeded))
        {
            // UG-4 (UG-D2): a part a newer build's reader wrote is named as such, never "not
            // seeded" (re-seeding would not help this build; the seed paths leave it alone)
            java.util.OptionalInt newer = codetables.newerReaderRevision();
            return new CodetableAnswer.Unservable(newer.isPresent() ? CodetableAnswer.NEWER_READER
                    + newer.getAsInt() + " > "
                    + net.cumba.cdisc.metadata.store.seed.codetable.CodetableFolderReader.REVISION
                    + "), which this build cannot read" : NOT_SEEDED);
        }
        if (seeded.state() == net.cumba.cdisc.metadata.store.CodetableState.OUTDATED)
        {
            return new CodetableAnswer.Unservable(OUTDATED);
        }
        List<CodetableEdition> editions = seeded.editionsOf(aCodetable);
        if (editions.isEmpty())
        {
            return new CodetableAnswer.Unservable(NO_EDITION + aCodetable);
        }
        if (headCtPackageId == null)
        {
            return new CodetableAnswer.Unservable(
                    "no SDTM CT package is bound, so no edition of codetable " + aCodetable
                            + " is in force (seeded: " + spelled(editions) + ")");
        }
        String ctDate = ctDate(headCtPackageId);
        if (ctDate == null)
        {
            // review REV-A L2: a bound head whose id carries no trailing date is named, not
            // reported as no CT at all
            return new CodetableAnswer.Unservable("the bound CT package " + headCtPackageId
                    + " carries no yyyy-MM-dd date, so no edition of codetable " + aCodetable
                    + " is in force (seeded: " + spelled(editions) + ")");
        }
        CodetableEdition inForce = null;
        for (CodetableEdition edition : editions)
        {
            if (edition.edition().compareTo(ctDate) <= 0)
            {
                inForce = edition; // oldest first: the last one on or before the CT wins
            }
        }
        if (inForce == null)
        {
            return new CodetableAnswer.Unservable(
                    "no edition of codetable " + aCodetable + " is dated on or before the bound CT "
                            + headCtPackageId + " (seeded: " + spelled(editions) + ")");
        }
        String spelled = aCodetable + "@" + inForce.edition();
        Set<String> keySet = Set.copyOf(aKeys);
        Map<List<String>, List<CodetablePairing>> byTuple = new LinkedHashMap<>();
        boolean keyed = false;
        for (CodetableSheet sheet : inForce.sheets())
        {
            if (!sheet.domain().equals(aDomain) || sheet.keyVariables().size() != aKeys.size()
                    || !Set.copyOf(sheet.keyVariables()).equals(keySet))
            {
                continue;
            }
            keyed = true;
            int[] order = new int[aKeys.size()];
            for (int i = 0; i < order.length; i++)
            {
                order[i] = sheet.keyVariables().indexOf(aKeys.get(i));
            }
            for (CodetablePairing pairing : sheet.pairings())
            {
                List<String> tuple = new ArrayList<>(order.length);
                for (int index : order)
                {
                    tuple.add(pairing.keyValues().get(index));
                }
                byTuple.computeIfAbsent(List.copyOf(tuple), _ -> new ArrayList<>()).add(pairing);
            }
        }
        if (!keyed)
        {
            return new CodetableAnswer.Unservable("codetable " + spelled
                    + " has no sheet keying domain " + aDomain + " by " + aKeys);
        }
        // arm 6 before any answer: every codelist a pairing of the requested role names is in the
        // bound CT
        Map<String, ICodeList> bound = new LinkedHashMap<>();
        for (List<CodetablePairing> pairings : byTuple.values())
        {
            for (CodetablePairing pairing : pairings)
            {
                if (pairing.role() != aRole || bound.containsKey(pairing.codelistConceptId()))
                {
                    continue;
                }
                Optional<ICodeList> codelist = codelists.apply(pairing.codelistConceptId());
                if (codelist.isEmpty())
                {
                    return new CodetableAnswer.Unservable(
                            "codelist " + named(pairing) + " paired by codetable " + spelled
                                    + " is not in the bound CT " + headCtPackageId);
                }
                bound.put(pairing.codelistConceptId(), codelist.get());
            }
        }
        Map<List<String>, List<String>> terms = new LinkedHashMap<>();
        for (Map.Entry<List<String>, List<CodetablePairing>> e : byTuple.entrySet())
        {
            List<String> answered = termsOf(e.getValue(), aRole, bound);
            if (!answered.isEmpty())
            {
                terms.put(e.getKey(), answered);
            }
        }
        return new CodetableAnswer.Pairings(terms);
    }


    /**
     * A pairing's codelist as a reason names it (PLAN-feature-codelist-names-not-ccodes CN-C1):
     * {@code SEX (C66731)} when the pairing carries the submission value, else the C-code alone.
     */
    private static String named(CodetablePairing aPairing)
    {
        String sv = aPairing.codelistSubmissionValue();
        return sv != null && !sv.isBlank() ? sv + " (" + aPairing.codelistConceptId() + ")"
                : aPairing.codelistConceptId();
    }


    /** One tuple's terms, or empty when any pairing makes the tuple undecidable (ENG-D16). */
    private static List<String> termsOf(List<CodetablePairing> aPairings, CodetableRole aRole,
            Map<String, ICodeList> aBound)
    {
        Set<String> out = new LinkedHashSet<>();
        for (CodetablePairing pairing : aPairings)
        {
            if (pairing.role() == CodetableRole.UNCLASSIFIED)
            {
                return List.of();
            }
            if (pairing.role() != aRole)
            {
                continue;
            }
            ICodeList codelist = Objects.requireNonNull(aBound.get(pairing.codelistConceptId()));
            Boolean extensible = codelist.isExtensible();
            if (extensible == null || extensible)
            {
                // contract (c) + review L1: a value may belong to the dropped codelist
                return List.of();
            }
            if (pairing.wholeCodelist())
            {
                for (ICodelistEntry entry : codelist.getEntries())
                {
                    if (entry.getCodeValue() != null)
                    {
                        out.add(entry.getCodeValue());
                    }
                }
            }
            else if (pairing.termSubmissionValue() != null)
            {
                out.add(pairing.termSubmissionValue());
            }
        }
        return List.copyOf(out);
    }


    private static @Nullable String ctDate(String aPackageId)
    {
        Matcher m = CT_DATE.matcher(aPackageId);
        return m.find() ? m.group(1) : null;
    }


    private static String spelled(List<CodetableEdition> aEditions)
    {
        Set<String> seen = new HashSet<>();
        List<String> out = new ArrayList<>();
        for (CodetableEdition e : aEditions)
        {
            String s = e.id() + "@" + e.edition();
            if (seen.add(s))
            {
                out.add(s);
            }
        }
        return String.join(", ", out);
    }
}
