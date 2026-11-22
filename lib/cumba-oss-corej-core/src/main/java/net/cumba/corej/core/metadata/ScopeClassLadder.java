package net.cumba.corej.core.metadata;

import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import lombok.CustomLog;
import net.cumba.cdisc.metadata.store.standards.AssociatedPersons;
import net.cumba.cdisc.metadata.store.standards.DomainClassMap;
import net.cumba.cdisc.metadata.store.standards.HeadFacts;
import net.cumba.corej.core.exec.DatasetIdentity;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.SplitDomainResolution;
import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;

/**
 * The ONE answer to "which observation class is this loaded dataset in?" — the class a rule's
 * {@code Scope.Classes} is matched against, and ({@code PLAN-custom-domain-model-walk} S1) the
 * class the SDTM variable walks walk for a domain the run's IG does not define. One implementation,
 * so the two cannot disagree: {@code LibraryValidator} and {@link MetadataLibraryProvider} both
 * call {@link #classOf}.
 *
 * <p>
 * Fix #60: the provider's full ladder
 * ({@link MetadataProvider#getDatasetClass(String, String, Set)} — Define-XML / study class,
 * product reverse-walk, curated {@link DomainClassMap}, the Fix #41 custom-domain sniffer) over the
 * dataset's own columns. The member name keys tier 1; the CDISC domain code keys tiers 2/3 — needed
 * for split datasets like {@code LBHE} where the member name and the CDISC code differ. The actual
 * columns let the tier-3 sniffer classify datasets the metadata library does not carry (e.g.
 * {@code SUPP--}), mirroring Python's {@code handle_custom_domains} on the loaded dataset.
 * </p>
 *
 * <p>
 * When the ladder resolves nothing and the dataset is an Associated Persons domain ({@code AP--}
 * carrying an {@code APID} column), the class is inherited from the parent domain (e.g.
 * {@code APLB} → the {@code LB} dataset's class), mirroring Python's
 * {@code _get_associated_persons_inherit_class}. Unlike Python — which raises on a missing parent
 * or a nested AP reference — a parent that is not in the study, or a split one whose members cannot
 * be unioned, is classified by its <b>code</b> ({@code G-610}, PLAN-corej-engine-coverage-gaps
 * EG-D1 / EG-C2, 2026-11-14; SDTMIG-AP 1.0 §2.1 parallels an AP domain with its general-class
 * domain as a matter of the standard, not of what was submitted): one head keyed by the parent code
 * over the AP dataset's own columns, so the provider's code-keyed tiers (the IG view, the product
 * walk, the curated map: {@code MH} → EVENTS) answer for a standard parent, and the sniffer over
 * the AP columns with the parent code as prefix ({@code XXTERM} → EVENTS) for a sponsor one. Only
 * when that head places nothing either does the class stay {@code null} (class-scoped rules
 * SKIPPED, the walks {@code []}); nothing here aborts the dataset.
 * </p>
 *
 * <p>
 * Moved here from {@code LibraryValidator.classNameFor} verbatim by
 * {@code PLAN-custom-domain-model-walk} (review round 1, LOW-2): the walk had re-derived the AP
 * case from the stripped prefix instead, and so placed an {@code AP--} dataset whose parent is
 * absent in a class the scope matcher refused it.
 * </p>
 */
@CustomLog
public final class ScopeClassLadder
{

    private ScopeClassLadder()
    {
    }


    /**
     * The dataset's observation class, or {@code null} when no tier and no AP inheritance (from the
     * parent dataset, or from the parent's code when the dataset is absent or cannot be unioned)
     * places it.
     *
     * @param aProvider
     *            the provider whose {@link MetadataProvider#getDatasetClass(String, String, Set)}
     *            ladder is consulted
     * @param aMemberName
     *            the dataset's member (file) name — keys tier 1
     * @param aCdiscDomain
     *            the dataset's CDISC domain code ({@link CdiscDomainResolver#cdiscDomainOf}) — keys
     *            tiers 2 and 3
     * @param aTable
     *            the loaded dataset, whose columns the sniffer reads
     * @param aResolver
     *            resolves an {@code AP--} dataset's parent domain
     */
    public static @Nullable String classOf(MetadataProvider aProvider, @Nullable String aMemberName,
            String aCdiscDomain, IDataTable aTable, DatasetResolver aResolver)
    {
        return classOf(aProvider::getDatasetClass, aMemberName, aCdiscDomain, aTable, aResolver);
    }

    /**
     * One head's class from a provider's ladder:
     * {@link MetadataProvider#getDatasetClass(String, String, Set)}'s shape, so a caller without a
     * provider (the {@code .cdt} harness with no library slot) runs the same AP-- inheritance over
     * a ladder of its own.
     */
    @FunctionalInterface
    public interface HeadLadder
    {

        /**
         * The class of one head, or {@code null} when no tier places it.
         *
         * @param aMemberName
         *            the head's member name, or {@code null}
         * @param aCdiscDomain
         *            the head's CDISC domain code
         * @param aColumns
         *            the head's column names
         * @return the class, or {@code null}
         */
        @Nullable
        String classOf(@Nullable String aMemberName, String aCdiscDomain, Set<String> aColumns);
    }

    /**
     * {@link #classOf(MetadataProvider, String, String, IDataTable, DatasetResolver)} over a ladder
     * given as a function — the one body, so the {@code .cdt} harness's class (EG-CG-W5S-1, review
     * MED-1) and production's cannot drift apart on the AP-- inheritance.
     *
     * @param aLadder
     *            answers one head's class
     * @param aMemberName
     *            the dataset's member (file) name — keys tier 1
     * @param aCdiscDomain
     *            the dataset's CDISC domain code — keys tiers 2 and 3
     * @param aTable
     *            the loaded dataset, whose columns the sniffer reads
     * @param aResolver
     *            resolves an {@code AP--} dataset's parent domain
     * @return the class, or {@code null}
     */
    public static @Nullable String classOf(HeadLadder aLadder, @Nullable String aMemberName,
            String aCdiscDomain, IDataTable aTable, DatasetResolver aResolver)
    {
        // The provider's own ladder first; then the AP-- inherit (Python
        // _get_associated_persons_inherit_class), the store API's AssociatedPersons step: an
        // Associated Persons domain carries an APID column and inherits its class from the parent
        // domain named by its AP suffix (APLB -> LB), only after the custom-domain sniff failed,
        // single-level. The DOMAIN column must be present (Python derives ap_suffix from the DOMAIN
        // value), which also makes aCdiscDomain here the DOMAIN value, so substring(2) is the true
        // suffix. APID / DOMAIN are matched as the table matches its column names (CIT §1).
        //
        // Sibling predicate: DatasetIdentity.apSuffixOf (EC-36) computes the same Python
        // ap_suffix for `--` variable-name resolution. The two are deliberately NOT shared: this
        // one gates on the DOMAIN *column* and reads the already-resolved aCdiscDomain, while
        // apSuffixOf gates on a non-empty row-0 DOMAIN *value*. Unifying them would change which
        // class an AP dataset inherits — a Scope.Classes-wide blast radius unrelated to EC-36.
        // If either is edited, re-check the other.
        //
        // Each head's column set is read from its table ONCE and serves both the head's predicate
        // facts and the ladder's sniffer (review R2 LOW-2): at most two heads, the dataset's and
        // its AP parent's (or the parent code's, which reuses the dataset's own set).
        Set<String> columns = DatasetIdentity.datasetColumnNames(aTable);
        HeadFacts named = new HeadFacts(aCdiscDomain, aMemberName, new ArrayList<>(columns),
                aTable.getMetaData().isColumnNameCaseSensitive());
        IdentityHashMap<HeadFacts, Set<String>> columnsOf = new IdentityHashMap<>(2);
        columnsOf.put(named, columns);
        Function<HeadFacts, @Nullable String> ladder = h -> aLadder.classOf(h.memberName(),
                Objects.requireNonNull(h.cdiscDomain()), Objects.requireNonNull(columnsOf.get(h)));
        return AssociatedPersons.inheritClass(named, ladder, parentDomain ->
        {
            // runbook W2 AP (W2-D4): the parent resolves as every dataset name does — ignoring
            // case, and a split parent (LB1 + LB2) as its union — and an un-unionable split
            // answers null, never a throw that would abort the dataset
            IDataTable parent = SplitDomainResolution.resolveTableOrNull(aResolver, parentDomain,
                    null);
            if (parent == null)
            {
                // G-610 (EG-D1, EG-C2): absent and un-unionable alike, the parent is classified by
                // its code — one head keyed by the code (member name and CDISC domain) over the AP
                // dataset's own columns. The ladder runs the code-keyed tiers before the sniffer,
                // so one head serves a standard parent (MH -> EVENTS) and a sponsor one (XXTERM ->
                // EVENTS). Built here, not in AssociatedPersons.inheritClass: the ladder looks a
                // head up in this identity map, so the head must be one this caller put there.
                LOGGER.log(Level.DEBUG,
                        "AP dataset {0}: parent domain {1} not in study (or a split that cannot be"
                                + " unioned); classifying by the parent''s code",
                        aMemberName, parentDomain);
                HeadFacts codeHead = new HeadFacts(parentDomain, parentDomain, named.columns(),
                        named.caseSensitiveColumns());
                columnsOf.put(codeHead, columns);
                return codeHead;
            }
            Set<String> parentColumns = DatasetIdentity.datasetColumnNames(parent);
            HeadFacts parentHead = new HeadFacts(CdiscDomainResolver.cdiscDomainOf(parent),
                    parent.getMetaData().getName(), new ArrayList<>(parentColumns),
                    parent.getMetaData().isColumnNameCaseSensitive());
            columnsOf.put(parentHead, parentColumns);
            return parentHead;
        }).value().orElse(null);
    }

}
