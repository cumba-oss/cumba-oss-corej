package net.cumba.corej.core.metadata;

import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.study.DomainOfHead;
import net.cumba.datatable.study.SplitDatasets;
import org.jspecify.annotations.Nullable;

/**
 * Fix #59 — single canonical helper for "what is the CDISC domain code of this dataset?"
 *
 * <p>
 * The Java engine has two distinct concepts that get confused under
 * {@code IDataTable.getMetaData().getName()}:
 * </p>
 *
 * <ul>
 * <li><b>CDISC domain code</b> — value of the {@code DOMAIN} column on row 0 (e.g. {@code LB}).
 * Authoritative for class lookup in the SDTM Model, Library-API queries, the Fix #41 custom- domain
 * sniffer's {@code <domain>TERM}-style topic checks, scope matching against
 * {@code Scope.Domains.Include}, and {@code --} wildcard substitution.</li>
 * <li><b>Library member name</b> — the physical file/member identifier (e.g. {@code LBHE},
 * {@code LBCH}, {@code LBUR}, {@code LB1}/{@code LB2}, or just {@code LB} for non-split data).
 * Authoritative for the rule's {@code dataset_name} field, runtime listener events, and report
 * rows.</li>
 * </ul>
 *
 * <p>
 * {@link #cdiscDomainOf(IDataTable)} resolves the first concept by reading the {@code DOMAIN}
 * column on row 0 when present. When the column is absent (e.g. a domain that doesn't carry
 * {@code DOMAIN}, or a zero-row dataset), it falls back to
 * {@link SplitDatasets#unsplitName(String)} on the member name — which handles digit-suffix splits
 * ({@code LB1} → {@code LB}) and SUPP/AP letter-suffix splits ({@code SUPPLBHM} → {@code SUPPLBH}).
 * For LBHE-style splits that {@code SplitDatasets} doesn't recognise the member name is returned
 * unchanged; in that case the {@code DOMAIN} column is the only reliable source.
 * </p>
 *
 * <p>
 * This class is the public-API replacement for the legacy package-private
 * {@code DatasetIdentity.domainPrefix(IDataTable)}. The legacy helper is retained as a forwarder
 * for the per-row substitution sites ({@code DatasetIdentity}) that already use it; new call sites
 * should consume {@link #cdiscDomainOf(IDataTable)} directly.
 * </p>
 *
 * <p>
 * Stateless and thread-safe.
 * </p>
 */
public final class CdiscDomainResolver
{

    private CdiscDomainResolver()
    {
    }


    /**
     * Returns the CDISC domain code for the given dataset.
     *
     * <p>
     * Resolution order:
     * </p>
     * <ol>
     * <li>Value of the {@code DOMAIN} column on row 0 (when the column exists and the row count is
     * &gt; 0 and the value is non-missing/non-empty).</li>
     * <li>{@link SplitDatasets#unsplitName(String)} of the member name — handles digit- and SUPP/AP
     * letter-suffix splits.</li>
     * <li>Raw member name as a final fallback.</li>
     * </ol>
     *
     * @param aTable
     *            the dataset; may be {@code null} (returns empty string).
     * @return the CDISC domain code, or {@code ""} when nothing can be resolved.
     */
    public static String cdiscDomainOf(IDataTable aTable)
    {
        return cdiscDomainOf(aTable, null);
    }


    /**
     * {@link #cdiscDomainOf(IDataTable)} for an inventory member, with the run's Define-XML between
     * the {@code DOMAIN} cell and the name ({@code PLAN-bugfix-engine-leftovers} EB2, ruling EB-Q2
     * (c), 2026-10-24):
     * <ol>
     * <li>the {@code DOMAIN} cell on row 0, as before;</li>
     * <li>when the member has no such cell (zero rows, no or a blank {@code DOMAIN} column) and the
     * resolver's Define declares the member
     * ({@link DatasetResolver.WithInventory#declaredDomainOf}), the declared {@code Domain} — a
     * zero-row {@code FACE} with {@code Domain="FA"} is part of {@code FA};</li>
     * <li>else the name, as before ({@link SplitDatasets#unsplitName}) — no Define, no declaration:
     * the member stays what its name says, never a guessed prefix (the "else (a)" half of the
     * ruling; {@code SplitDomainResolution}'s class contract).</li>
     * </ol>
     *
     * <p>
     * ⚠ The declaration is <b>never</b> read for a supplemental or relationship dataset (one with
     * an {@code RDOMAIN} column, or named {@code SUPP…} / {@code SQ…}): Define-XML 2.1 requires its
     * {@code Domain} to be the PARENT's ({@code SUPPFA} → {@code FA}), so reading it would make the
     * supplemental dataset a member of its parent domain.
     * </p>
     *
     * @param aTable
     *            the dataset; may be {@code null} (returns empty string)
     * @param aResolver
     *            the run's resolver, or {@code null} — only a {@link DatasetResolver.WithInventory}
     *            can declare a domain
     * @return the CDISC domain code, or {@code ""} when nothing can be resolved
     */
    public static String cdiscDomainOf(@Nullable IDataTable aTable,
            @Nullable DatasetResolver aResolver)
    {
        // The body is the shared study reader (PLAN-metadata-store-split D6): the run's inventory
        // enters it reduced to its declaration lookup, so nothing engine-internal is exported.
        if (aResolver instanceof DatasetResolver.WithInventory inventory)
        {
            return DomainOfHead.of(aTable, inventory::declaredDomainOf);
        }
        return DomainOfHead.of(aTable, null);
    }

}
