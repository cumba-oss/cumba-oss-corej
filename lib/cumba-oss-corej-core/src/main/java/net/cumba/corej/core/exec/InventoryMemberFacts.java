package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.datatable.DataTableColumnMeta;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.help.CDT;
import org.jspecify.annotations.Nullable;

/**
 * {@code PLAN-oss-corej-cli-memory-thrash} MT-3: the per-run memo of the few facts the engine's
 * <b>inventory walks</b> read from each inventory member — so a walk that asks a question about the
 * whole study (which members belong to domain X, how many carry {@code --LNKID}, which domains
 * exist) loads only the members it <em>returns</em>, not every member again.
 *
 * <p>
 * <b>Why.</b> Each walk used to resolve <em>every</em> inventory member, i.e. load its full table,
 * to read one {@code DOMAIN} cell and the column metadata. The run holds a loaded table only
 * through a {@code SoftReference}: when the study fits in the heap every walk after the first is
 * free, when it does not every walk re-reads the evicted tables from disk (the OSS CLI on sdtm-big
 * at {@code -Xmx4g}: 187 GB read for 8.9 GB of data, the reload churn being what its full GCs
 * collected). The facts are what those walks need; they are a few kilobytes per member and are held
 * strongly for the run, like {@code StudyValidationService}'s metadata snapshot.
 * </p>
 *
 * <p>
 * <b>Scope.</b> Outer key: the {@link DatasetResolver.WithInventory} instance, held weakly (the
 * {@code SplitDomainResolution} memo's shape — a run's facts die with its resolver). Inner key: the
 * member name <b>exactly as {@link DatasetResolver.WithInventory#availableDatasets()} lists it</b>
 * — never upper-cased, so a case-exact inventory's {@code lbch} and {@code LBCH} stay two members.
 * A name the listing does not carry exactly (a rule-authored {@code ae} for the member {@code AE})
 * is never recorded or looked up ({@link #tracks}): its caller takes the path it took before the
 * memo.
 * </p>
 *
 * <p>
 * <b>Behaviour is unchanged by construction (MT-4).</b> Every fact is a deterministic function of
 * the member table (immutable for the run; a reload yields the same data) and of run constants (the
 * resolver's Define declarations, the table's own declared domain). A member is recorded only after
 * a <em>successful, non-{@code null}</em> resolve: a resolve that throws records nothing and is
 * retried on every walk (each walk keeps its own failure handling — tolerated or propagated, as
 * before), and a resolve that answers {@code null} records nothing either and is re-asked (no load
 * is involved, so nothing would be gained).
 * </p>
 *
 * <p>
 * <b>Concurrency.</b> Rule threads share a run's resolver. The load always runs <em>outside</em>
 * the memo (never inside a {@code computeIfAbsent}); the facts go in with {@code putIfAbsent}, so
 * two threads may load one member once each — as before — and record equal facts.
 * </p>
 *
 * <p>
 * <b>Retention.</b> Facts only — strings, the member's {@link DataTableColumnMeta}s (index, name,
 * label, length, native type, type, display format, a small key / value table) and a flag. Never a
 * table, a column or a buffer.
 * </p>
 */
final class InventoryMemberFacts
{

    /**
     * The facts a walk reads from one member.
     *
     * @param cdiscDomain
     *            {@code CdiscDomainResolver.cdiscDomainOf(table, inv)} — the two-argument read,
     *            with the resolver's Define declarations (the member walk, {@code domainOfDataset})
     * @param wildcardPrefix
     *            {@code DatasetIdentity.variableWildcardPrefix(table, domainPrefix(table))} — from
     *            the <b>one-argument</b> {@code cdiscDomainOf(table)}, no Define: the prefix
     *            {@code DatasetIdentity.resolveTemplate} substitutes for {@code --}; {@code null}
     *            kept
     * @param unsplitName
     *            {@code DatasetIdentity.unsplitNameFromData(table)}
     * @param suppFamilyKey
     *            {@code DatasetIdentity.suppFamilyKey(table)}, {@code null} kept
     * @param columns
     *            the member's column metadata as written, in column order
     * @param columnNameCaseSensitive
     *            the member meta's {@code isColumnNameCaseSensitive()} — column presence is decided
     *            the way {@code DataTableMeta.getColumnIndex} decides it for that flag
     */
    record Facts(String cdiscDomain, @Nullable String wildcardPrefix, String unsplitName,
            @Nullable String suppFamilyKey, List<DataTableColumnMeta> columns,
            boolean columnNameCaseSensitive)
    {

        /**
         * Unmodifiable copy of the column list.
         */
        Facts
        {
            columns = List.copyOf(columns);
        }


        /**
         * Whether the member has a column named {@code name}, decided exactly as
         * {@code DataTableMeta.getColumnIndex(name) >= 0} decides it on the member's meta: exact
         * spelling on a case-sensitive meta, {@code CDT.equalsIgnoreCase} otherwise.
         *
         * @param name
         *            the column name, or {@code null} (never present)
         * @return whether the column is present
         */
        boolean hasColumn(@Nullable String name)
        {
            if (name == null)
            {
                return false;
            }
            for (DataTableColumnMeta column : columns)
            {
                if (columnNameCaseSensitive ? Objects.equals(name, column.getName())
                        : CDT.equalsIgnoreCase(name, column.getName()))
                {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Test seam ({@code InventoryMemberFactsOracleTest}): {@code true} turns the memo off — it is
     * neither read nor written, and every walk takes the code path it took before the memo. Reset
     * by the test after each case (Pitest reuses worker JVMs). Never set by production code.
     */
    private static volatile boolean disabled;

    /**
     * Weak resolver identity → member name as listed → facts. {@code Collections.synchronizedMap}
     * keeps the weak outer map's {@code computeIfAbsent} atomic; the inner map is written with
     * {@code putIfAbsent} only, after the load (class javadoc, concurrency).
     */
    private static final Map<DatasetResolver.WithInventory, ConcurrentHashMap<String, Facts>> MEMO = Collections
            .synchronizedMap(new WeakHashMap<>());

    private InventoryMemberFacts()
    {
    }


    /**
     * Test seam: turns the memo off ({@code true}) or on.
     *
     * @param aDisabled
     *            {@code true} for the code paths before the memo
     */
    static void disabledForTests(boolean aDisabled)
    {
        disabled = aDisabled;
    }


    /**
     * Whether the memo is on (the one read of the test seam). A walk over
     * {@code inv.availableDatasets()} asks this instead of {@link #tracks}: its names are listed by
     * construction.
     *
     * @return {@code true} unless the test seam turned the memo off
     */
    static boolean enabled()
    {
        return !disabled;
    }


    /**
     * Whether {@code member} is kept in the memo: the memo is on and the inventory lists the name
     * exactly as written.
     *
     * @param inv
     *            the run's inventory resolver
     * @param member
     *            the name as the caller holds it
     * @return {@code true} when {@link #recorded} / {@link #record} / {@link #facts} serve it
     */
    static boolean tracks(DatasetResolver.WithInventory inv, String member)
    {
        return enabled() && inv.availableDatasets().contains(member);
    }


    /**
     * The recorded facts of a listed member, without loading anything.
     *
     * @param inv
     *            the run's inventory resolver
     * @param member
     *            the member name exactly as listed
     * @return the facts, or {@code null} when the memo is off or the member is not recorded yet
     */
    static @Nullable Facts recorded(DatasetResolver.WithInventory inv, String member)
    {
        if (!enabled())
        {
            return null;
        }
        Map<String, Facts> byMember = MEMO.get(inv);
        return byMember == null ? null : byMember.get(member);
    }


    /**
     * Records the facts of a listed member the caller has just resolved successfully to
     * {@code table} ({@code inv.resolve(member)}), and returns the facts the memo holds for it —
     * the first thread's when two record at once (equal facts either way).
     *
     * @param inv
     *            the run's inventory resolver
     * @param member
     *            the member name exactly as listed
     * @param table
     *            the member's table, as {@code inv.resolve(member)} answered it
     * @return the facts, or {@code null} when the memo is off (the caller then reads the table as
     *         before)
     */
    static @Nullable Facts record(DatasetResolver.WithInventory inv, String member,
            IDataTable table)
    {
        if (!enabled())
        {
            return null;
        }
        Facts facts = of(table, inv);
        Facts prior = MEMO.computeIfAbsent(inv, _ -> new ConcurrentHashMap<>()).putIfAbsent(member,
                facts);
        return prior != null ? prior : facts;
    }


    /**
     * The facts of a tracked member ({@link #tracks}): the recorded ones, else the member is
     * resolved and recorded. A resolve that throws propagates (nothing recorded); one that answers
     * {@code null} answers {@code null} (nothing recorded, re-asked next time).
     *
     * @param inv
     *            the run's inventory resolver
     * @param member
     *            the member name exactly as listed
     * @return the facts, or {@code null} when the member resolves to {@code null} or the memo is
     *         off
     */
    static @Nullable Facts facts(DatasetResolver.WithInventory inv, String member)
    {
        Facts known = recorded(inv, member);
        if (known != null || !enabled())
        {
            return known;
        }
        IDataTable table = inv.resolve(member);
        return table == null ? null : record(inv, member, table);
    }


    /**
     * The facts of {@code table}, a member of {@code inv} — the functions each walk applied to the
     * loaded table before the memo.
     *
     * @param table
     *            the member's table
     * @param inv
     *            the run's inventory resolver (its Define declarations)
     * @return the facts
     */
    static Facts of(IDataTable table, DatasetResolver.WithInventory inv)
    {
        DataTableMeta meta = table.getMetaData();
        return new Facts(CdiscDomainResolver.cdiscDomainOf(table, inv),
                DatasetIdentity.variableWildcardPrefix(table, DatasetIdentity.domainPrefix(table)),
                DatasetIdentity.unsplitNameFromData(table), DatasetIdentity.suppFamilyKey(table),
                columnsOf(meta), meta.isColumnNameCaseSensitive());
    }


    /**
     * The column metadata of {@code meta} in column order — what the walks read through
     * {@code meta.getColumn(i)} for {@code i < meta.getColumnCount()}.
     *
     * @param meta
     *            the table meta
     * @return the columns, in order
     */
    static List<DataTableColumnMeta> columnsOf(DataTableMeta meta)
    {
        int n = meta.getColumnCount();
        List<DataTableColumnMeta> columns = new ArrayList<>(n);
        for (int i = 0; i < n; i++)
        {
            columns.add(meta.getColumn(i));
        }
        return columns;
    }

}
