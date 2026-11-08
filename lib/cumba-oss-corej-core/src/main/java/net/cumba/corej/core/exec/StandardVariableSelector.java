package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;

/**
 * Shared resolution of a dataset's <em>standard</em> (CDISC Library) variables, filtered by an
 * attribute predicate and intersected with the columns the dataset actually carries.
 *
 * <p>
 * Three callers need exactly this walk and differ only in the predicate:
 * </p>
 * <ul>
 * <li>{@code get_dataset_filtered_variables} — filter on a {@code key_name = key_value} attribute
 * pair supplied by the rule;</li>
 * <li>{@code natural_key_variables} — filter on {@link #NATURAL_KEY_ROLES} membership;</li>
 * <li>{@link RecordKeyResolver}'s {@code NATURAL} key tier — the same role filter, used to build a
 * finding's record key rather than a rule operand.</li>
 * </ul>
 *
 * <p>
 * The source is the class-aware algorithm-B resolver
 * ({@link MetadataProvider#getStandardVariablesDetailed}, IG-base + Model-merge), with the legacy
 * {@link MetadataProvider#getDomainVariables} fallback for degraded providers that have no product
 * access. The two paths differ in one respect that this class normalises away: the resolver
 * pre-substitutes {@code --}, the legacy path does not, so the legacy names get the EC-36
 * variable-wildcard prefix applied here. Output is therefore identical regardless of source.
 * </p>
 */
final class StandardVariableSelector
{

    /**
     * The SDTM {@code role} values that form a Findings natural key. Comparisons are case-sensitive
     * against the exact CDISC Library casing. Deliberately excludes {@code Identifier} and
     * {@code Topic} — {@code USUBJID} / {@code --TESTCD} are added explicitly by the consumer (the
     * rule, for {@code natural_key_variables}; {@link RecordKeyResolver} for the key tier).
     */
    static final Set<String> NATURAL_KEY_ROLES = Set.of("Timing", "Record Qualifier",
            "Variable Qualifier", "Result Qualifier", "Synonym Qualifier", "Grouping Qualifier");

    private StandardVariableSelector()
    {
    }


    /**
     * Whether a variable's attribute map carries a natural-key-forming {@code role}. Used as a
     * method reference where a {@link Predicate} is required.
     *
     * <p>
     * A row without a {@code role} — every ADaM row the store serves
     * ({@code LibraryVariableAttributes}), and any Define-XML {@code ItemRef} without the optional
     * {@code Role} — is not a natural-key role, nor is a blank one. ⚠ The {@code null} test is
     * load-bearing: {@link #NATURAL_KEY_ROLES} is a {@code Set.of}, whose {@code contains(null)}
     * throws ({@code PLAN-bugfix-finding-keys-null-role} FK-2).
     * </p>
     *
     * @param aVarRow
     *            the variable's attribute map.
     * @return {@code true} when the {@code role} is in {@link #NATURAL_KEY_ROLES}.
     */
    static boolean isNaturalKeyRole(Map<String, String> aVarRow)
    {
        String role = aVarRow.get("role");
        return role != null && NATURAL_KEY_ROLES.contains(role);
    }


    /**
     * The dataset columns, in library order, whose resolved variable row carries no {@code role}
     * ({@code null} or blank) — the rows a role filter cannot classify. Only a row naming a column
     * the dataset carries counts: a role-less row for an absent variable could never enter the
     * selection anyway.
     *
     * <p>
     * Meant for a {@code sourceInspector} of
     * {@link #select(MetadataProvider, IDataTable, DatasetResolver, Predicate, Consumer)}, which
     * sees the rows before the source is known. The {@code --} wildcard is therefore substituted
     * whenever present: the class-aware resolver pre-substitutes it, so only legacy-path rows still
     * carry it, and those are exactly the rows {@code select} substitutes.
     * </p>
     *
     * @param aRows
     *            the resolved variable rows
     * @param aTable
     *            the dataset
     * @return the dataset's own spelling of each role-less column; empty when every candidate has a
     *         role
     */
    static List<String> rolelessDatasetColumns(List<Map<String, String>> aRows, IDataTable aTable)
    {
        String prefix = Objects.requireNonNullElse(DatasetIdentity.variableWildcardPrefix(aTable,
                DatasetIdentity.domainPrefix(aTable)), "");
        net.cumba.datatable.DataTableMeta meta = aTable.getMetaData();
        List<String> out = new ArrayList<>();
        for (Map<String, String> varRow : aRows)
        {
            String role = varRow.get("role");
            String name = varRow.get("name");
            if ((role != null && !role.isBlank()) || name == null)
            {
                continue;
            }
            int idx = meta.getColumnIndex(name.contains("--") ? name.replace("--", prefix) : name);
            if (idx >= 0)
            {
                out.add(meta.getColumn(idx).getName());
            }
        }
        return out;
    }


    /**
     * Returns the dataset's standard variables matching {@code filter}, in library iteration order,
     * intersected with the dataset's actual columns.
     *
     * @param provider
     *            the Library metadata provider; must be non-null (callers handle the
     *            absent-provider case themselves, because they differ on whether it means SKIP or
     *            degrade).
     * @param table
     *            the dataset whose variables are resolved.
     * @param resolver
     *            cross-domain resolver, passed through to the provider.
     * @param filter
     *            attribute-map predicate; a variable is kept only when it passes.
     * @return the matching column names present on the dataset (matched ignoring letter case, each
     *         in the dataset's own spelling); empty when the provider yields no variables for it.
     */
    static List<String> select(MetadataProvider provider, IDataTable table,
            DatasetResolver resolver, Predicate<Map<String, String>> filter)
    {
        return select(provider, table, resolver, filter, null);
    }


    /**
     * As {@link #select(MetadataProvider, IDataTable, DatasetResolver, Predicate)}, but hands the
     * resolved variable rows to {@code sourceInspector} before filtering them.
     *
     * <p>
     * The inspector exists for the {@code key_name} servability check
     * ({@code LibraryLists.requireServedKeyName}, CDW-F1): whether the level serves the declared
     * key is a property of these rows, and only this method knows which of the two sources (the
     * class-aware resolver or the legacy per-domain fallback) actually answered. It is invoked
     * once, after the source is known to be non-empty, and must not mutate the rows. It may throw
     * an {@code UnusableProviderAnswerException} to SKIP the rule; the exception propagates
     * unchanged.
     * </p>
     *
     * @param sourceInspector
     *            observer of the resolved rows, or {@code null} for none
     */
    static List<String> select(MetadataProvider provider, IDataTable table,
            DatasetResolver resolver, Predicate<Map<String, String>> filter,
            @Nullable Consumer<List<Map<String, String>>> sourceInspector)
    {
        List<Map<String, String>> source = provider.getStandardVariablesDetailed(table, resolver);
        boolean fromResolver = source != null;
        if (!fromResolver)
        {
            // Fix #59: the legacy fallback path uses the CDISC domain code (not the file/member
            // name) so split datasets like LBHE — DOMAIN=LB still resolve their LB metadata.
            source = provider.getDomainVariables(CdiscDomainResolver.cdiscDomainOf(table));
        }
        if (source == null || source.isEmpty())
        {
            return List.of();
        }
        if (sourceInspector != null)
        {
            sourceInspector.accept(source);
        }
        // EC-36: variable names -> variable prefix; "" for SUPP, AP suffix for AP.
        String prefix = Objects.requireNonNullElse(
                DatasetIdentity.variableWildcardPrefix(table, DatasetIdentity.domainPrefix(table)),
                "");
        net.cumba.datatable.DataTableMeta meta = table.getMetaData();
        List<String> out = new ArrayList<>();
        for (Map<String, String> varRow : source)
        {
            if (!filter.test(varRow))
            {
                continue;
            }
            String name = varRow.get("name");
            if (name == null)
            {
                continue;
            }
            // The resolver pre-substitutes `--`. The legacy fallback path does not, so
            // substitute here to preserve identical output regardless of source.
            String resolved = (!fromResolver && name.contains("--")) ? name.replace("--", prefix)
                    : name;
            // A column-name lookup, so ignoring letter case (owner ruling 2026-09-28, register
            // CIT §1), and the name selected is the dataset's OWN spelling — the one every later
            // read of it resolves (RecordKeyResolver.present does the same).
            int idx = meta.getColumnIndex(resolved);
            if (idx >= 0)
            {
                out.add(meta.getColumn(idx).getName());
            }
        }
        return out;
    }

}
