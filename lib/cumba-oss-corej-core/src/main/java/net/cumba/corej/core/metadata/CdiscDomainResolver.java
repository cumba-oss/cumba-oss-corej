package net.cumba.corej.core.metadata;

import java.util.Locale;
import java.util.function.Function;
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
 * column on row 0 when present (never for a data set the SDTM Model names, which has no
 * {@code DOMAIN} variable — {@code DomainOfHead#namedByTheModel}). When the column is absent (e.g.
 * a domain that doesn't carry {@code DOMAIN}, or a zero-row dataset), it falls back to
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

    /**
     * {@code PLAN-corej-engine-cdash-metadata} P5 (E-7, CE-Q3 (a), CE-D14 (ii)): the key of the
     * table-level custom metadata entry ({@code DataTableMeta#getMetaData(String)}) that carries a
     * data set's <b>declared</b> CDISC domain — a declaration source of the same kind as the
     * Define-XML's, set once by the run that loads the data set ({@link DeclaredDomainTable}): the
     * run's alias (the dataset → domain alias map,
     * {@code StudyValidationParams#datasetDomainAliases}), or the Define-XML's declaration of a
     * member without a usable {@code DOMAIN} cell
     * ({@code PLAN-bugfix-define-declared-domain-reads}, P70: set where it differs from the alias
     * or the name, so the one-argument {@link #cdiscDomainOf(IDataTable)} answers what the
     * two-argument read over the run's Define answers). The data set carries its own identity, so
     * every domain reader sees it without a resolver, a static or a thread-local. Precedence: the
     * row-0 {@code DOMAIN} cell, then the Define's declaration, then the alias, then the name.
     */
    public static final String DECLARED_DOMAIN_KEY = "corej.declaredDomain";

    private CdiscDomainResolver()
    {
    }


    /**
     * The domain {@code aTable} declares for itself ({@link #DECLARED_DOMAIN_KEY}), upper-cased, or
     * {@code null} when it declares none. ⚠ Like the Define's declaration it is <b>never</b> read
     * for a supplemental or relationship data set (an {@code RDOMAIN} column, or a data set the
     * SDTM Model names — {@code SUPP…} / {@code SQ…}, RELREC, RELSUB, RELSPEC, RELREF, POOLDEF,
     * APRELSUB, {@code DomainOfHead#namedByTheModel}): such a data set is no member of a domain.
     *
     * @param aTable
     *            the data set, or {@code null}
     * @return the declared domain, or {@code null}
     */
    public static @Nullable String declaredDomainOf(@Nullable IDataTable aTable)
    {
        if (aTable == null
                || !(aTable.getMetaData()
                        .getMetaData(DECLARED_DOMAIN_KEY) instanceof String declared)
                || declared.isBlank())
        {
            return null;
        }
        if (DomainOfHead.namedByTheModel(aTable.getMetaData().getName())
                || aTable.getMetaData().getColumnIndex("RDOMAIN") >= 0)
        {
            return null;
        }
        return declared.strip().toUpperCase(Locale.ROOT);
    }


    /**
     * Returns the CDISC domain code for the given dataset.
     *
     * <p>
     * Resolution order:
     * </p>
     * <ol>
     * <li>Value of the {@code DOMAIN} column on row 0 (when the column exists and the row count is
     * &gt; 0 and the value is non-missing/non-empty) — never for a data set the SDTM Model names
     * ({@code DomainOfHead#namedByTheModel}: {@code SUPP…}, {@code SQ…}, RELREC, RELSUB, RELSPEC,
     * RELREF, POOLDEF, APRELSUB — no {@code DOMAIN} variable at any SDTM version, so the cell is an
     * extra variable; {@code PLAN-engine-gap-model-column-order-supp-relrec} MCO-D3).</li>
     * <li>The data set's own declared domain ({@link #declaredDomainOf}: the run's alias, or the
     * Define-XML's declaration of a member without a usable {@code DOMAIN} cell, which the run sets
     * in the same slot — P5 / E-7, P70).</li>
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
     * <li>the {@code DOMAIN} cell on row 0, as before (never for a Model-named data set,
     * MCO-D3);</li>
     * <li>when the member has no such cell (zero rows, no or a blank {@code DOMAIN} column) and the
     * resolver's Define declares the member
     * ({@link DatasetResolver.WithInventory#declaredDomainOf}), the declared {@code Domain} — a
     * zero-row {@code FACE} with {@code Domain="FA"} is part of {@code FA};</li>
     * <li>else the data set's own declared domain ({@link #declaredDomainOf}: the run's dataset →
     * domain alias, {@code PLAN-corej-engine-cdash-metadata} P5, CE-Q3 (a)) — the Define's
     * declaration wins over it;</li>
     * <li>else the name, as before ({@link SplitDatasets#unsplitName}) — no Define, no declaration:
     * the member stays what its name says, never a guessed prefix (the "else (a)" half of the
     * ruling; {@code SplitDomainResolution}'s class contract).</li>
     * </ol>
     *
     * <p>
     * ⚠ The declaration is <b>never</b> read for a supplemental or relationship dataset (one with
     * an {@code RDOMAIN} column, or a data set the SDTM Model names — {@code SUPP…} / {@code SQ…},
     * RELREC, RELSUB, RELSPEC, RELREF, POOLDEF, APRELSUB, {@code DomainOfHead#namedByTheModel}):
     * Define-XML 2.1 requires a supplemental dataset's {@code Domain} to be the PARENT's
     * ({@code SUPPFA} → {@code FA}), so reading it would make the supplemental dataset a member of
     * its parent domain, and a relationship data set is no member of a domain.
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
        Function<String, @Nullable String> define = aResolver instanceof DatasetResolver.WithInventory inventory
                ? inventory::declaredDomainOf
                : null;
        // P5 (E-7): the data set's own declared domain (the run's alias) answers below the DOMAIN
        // cell and the Define — the shared reader's declaration slot, so its supplemental /
        // relationship exclusion holds for the alias exactly as for the Define
        String declared = declaredDomainOf(aTable);
        if (declared == null)
        {
            return DomainOfHead.of(aTable, define);
        }
        if (define == null)
        {
            return DomainOfHead.of(aTable, _ -> declared);
        }
        return DomainOfHead.of(aTable, member ->
        {
            String byDefine = define.apply(member);
            return byDefine != null && !byDefine.isBlank() ? byDefine : declared;
        });
    }

}
