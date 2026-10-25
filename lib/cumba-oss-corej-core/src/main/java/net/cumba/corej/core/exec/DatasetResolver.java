package net.cumba.corej.core.exec;

import java.util.Set;

import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;

/**
 * Resolves domain names to data tables for cross-domain operation lookup. Returns {@code null} if
 * the domain is not available.
 */
@FunctionalInterface
public interface DatasetResolver
{

    /**
     * Looks up the data table of a domain.
     *
     * @param domainName
     *            the domain (dataset) name to resolve
     * @return the table, or {@code null} when the domain is not available
     */
    @Nullable
    IDataTable resolve(String domainName);

    /**
     * Extended resolver that can also enumerate all available datasets. Required for Domain
     * Presence Check rules and Operations like {@code dataset_names} / {@code study_domains}.
     */
    interface WithInventory extends DatasetResolver
    {

        /**
         * Returns the names of all available datasets in the submission.
         */
        Set<String> availableDatasets();


        /**
         * {@code PLAN-bugfix-engine-leftovers} EB2 (ruling EB-Q2 (c), 2026-10-24): the domain the
         * run's attached Define-XML declares for the inventory member {@code memberName} — its
         * {@code ItemGroupDef/@Domain} ({@link MetadataProvider#getDeclaredDatasetDomain}) — or
         * {@code null} when no Define is attached or it does not declare the member. Read by
         * {@code CdiscDomainResolver.cdiscDomainOf(IDataTable, DatasetResolver)} for a member whose
         * own {@code DOMAIN} cell cannot say (zero rows, no or a blank {@code DOMAIN} column).
         *
         * <p>
         * ⚠⚠ <b>A decorator must delegate this method</b> ({@code OverridingResolver} does): the
         * default means "no Define attached", and a wrapper inheriting it silently turns a zero-row
         * split member back into an absent domain.
         * </p>
         *
         * @param memberName
         *            the inventory member's name, as the inventory lists it
         * @return the declared domain, or {@code null}
         */
        default @Nullable String declaredDomainOf(String memberName)
        {
            return null;
        }


        /**
         * EB2: {@code inventory} with the domains {@code define} declares for its members
         * ({@link #declaredDomainOf}) — the one wiring of the Define arm, shared by the production
         * resolver ({@code LibraryValidator}) and the {@code .cdt} harness. A {@code null} define
         * returns {@code inventory} itself (nothing is declared). The wrapper forwards
         * {@code resolve} and {@code availableDatasets}; the derived views
         * ({@link #availableDomains}, {@link #tablesForDomain}) are this interface's defaults, so
         * they read the declared domains too — wrap only an inventory that does not override them
         * (neither the production nor the harness resolver does).
         *
         * @param inventory
         *            the resolver to wrap
         * @param define
         *            the run's Define-XML provider, or {@code null}
         * @return the resolver answering {@link #declaredDomainOf} from {@code define}
         */
        static WithInventory withDeclaredDomains(WithInventory inventory,
                @Nullable MetadataProvider define)
        {
            if (define == null)
            {
                return inventory;
            }
            return new WithInventory()
            {

                @Override
                public @Nullable IDataTable resolve(String domainName)
                {
                    return inventory.resolve(domainName);
                }


                @Override
                public Set<String> availableDatasets()
                {
                    return inventory.availableDatasets();
                }


                @Override
                public @Nullable String declaredDomainOf(String memberName)
                {
                    return define.getDeclaredDatasetDomain(memberName);
                }
            };
        }


        /**
         * J7: the data-driven SDTM <em>domains</em> across all datasets — the {@code DOMAIN} cell
         * (via {@link DatasetIdentity#domainOfDataset}), not the member names. So split members
         * ({@code lbch}/{@code lbhe}/{@code lbur}) collapse to their domain ({@code LB}), and
         * {@code study_domains()} matches an {@code RDOMAIN} value. A dataset with no domain
         * (SUPP/SQ/RELREC) contributes {@code ""} (Python includes the empty domain). Default so
         * the ~13 implementers need no edit. The values are the cells as written — distinct by
         * exact spelling, so {@code lb} and {@code LB} are two entries here;
         * {@code study_domains()} upper-cases and de-duplicates them itself
         * ({@code InventoryLists.studyDomains}, runbook W2 SD), its only consumer.
         *
         * @return the distinct data-driven domains, as written
         */
        default Set<String> availableDomains()
        {
            Set<String> domains = new java.util.LinkedHashSet<>();
            boolean anyNoDomain = false;
            for (String name : availableDatasets())
            {
                String domain = DatasetIdentity.domainOfDataset(name, this);
                if (domain != null && !domain.isEmpty())
                {
                    domains.add(domain);
                }
                else
                {
                    anyNoDomain = true;
                }
            }
            if (anyNoDomain)
            {
                domains.add("");
            }
            return domains;
        }


        /**
         * J7: every available table whose data-driven domain equals {@code domain}
         * (case-insensitive) — unions split members so a {@code $rdomain_variables} lookup over
         * {@code LB} sees the columns of all of {@code lbch}/{@code lbhe}/{@code lbur}.
         *
         * @param domain
         *            the data-driven domain to collect tables for
         * @return the matching tables (empty when none)
         */
        default java.util.Collection<IDataTable> tablesForDomain(String domain)
        {
            java.util.List<IDataTable> tables = new java.util.ArrayList<>();
            for (String name : availableDatasets())
            {
                IDataTable table = resolve(name);
                if (table != null
                        && domain.equalsIgnoreCase(net.cumba.corej.core.metadata.CdiscDomainResolver
                                .cdiscDomainOf(table, this)))
                {
                    tables.add(table);
                }
            }
            return tables;
        }

    }

}
