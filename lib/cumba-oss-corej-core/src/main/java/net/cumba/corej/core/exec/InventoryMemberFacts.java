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
 * is involved, so nothing would be gained). A member one of whose fact reads throws (an unreadable
 * {@code RDOMAIN} cell, which the walk at hand may never have read) records nothing either: the
 * walk reads the table as before ({@link Memo#record}). One difference is deliberate (MT-4,
 * accepted): a member answered once keeps its facts for the run, so a later reload of an evicted
 * member that would fail transiently is answered from its facts instead of propagating.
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
     * keeps the weak outer map's {@code computeIfAbsent} atomic — taken once per walk
     * ({@link #memo}); the inner map is written with {@code putIfAbsent} only, after the load
     * (class javadoc, concurrency).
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
     * Whether the memo is on (the one read of the test seam; {@link #tracks}, {@link #memo}).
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
     * @return {@code true} when the {@link Memo} of {@code inv} may serve it
     */
    static boolean tracks(DatasetResolver.WithInventory inv, String member)
    {
        return enabled() && inv.availableDatasets().contains(member);
    }


    /**
     * The memo of one run — fetched once per walk, so a walk over the whole inventory takes the
     * outer map's lock once, not once per member. Serves listed member names only: a walk over
     * {@code inv.availableDatasets()} holds them by construction, any other caller asks
     * {@link #tracks} first.
     *
     * @param inv
     *            the run's inventory resolver
     * @return the run's memo; one that records and answers nothing when the test seam turned the
     *         memo off
     */
    static Memo memo(DatasetResolver.WithInventory inv)
    {
        return new Memo(inv,
                enabled() ? MEMO.computeIfAbsent(inv, _ -> new ConcurrentHashMap<>()) : null);
    }

    /**
     * One run's facts, as a walk holds them ({@link #memo}).
     */
    static final class Memo
    {

        private final DatasetResolver.WithInventory inv;

        /** Member name as listed → facts; {@code null} when the memo is off. */
        private final @Nullable ConcurrentHashMap<String, Facts> byMember;

        private Memo(DatasetResolver.WithInventory aInv,
                @Nullable ConcurrentHashMap<String, Facts> aByMember)
        {
            inv = aInv;
            byMember = aByMember;
        }


        /**
         * The recorded facts of a listed member, without loading anything.
         *
         * @param member
         *            the member name exactly as listed
         * @return the facts, or {@code null} when the memo is off or the member is not recorded yet
         */
        @Nullable
        Facts recorded(String member)
        {
            return byMember == null ? null : byMember.get(member);
        }


        /**
         * Records the facts of a listed member the caller has just resolved successfully to
         * {@code table} ({@code inv.resolve(member)}), and returns the facts the memo holds for it
         * — the first thread's when two record at once (equal facts either way).
         *
         * <p>
         * A fact read that throws records nothing and answers {@code null}: the facts read more of
         * the table than any one walk did (each walk read one or two of them), so the caller reads
         * the table as it did before the memo — the read it made then throws where it threw then,
         * and a read it never made changes nothing (MT-4). The member stays unrecorded and is
         * loaded again by the next walk, as a member whose load throws is.
         * </p>
         *
         * @param member
         *            the member name exactly as listed
         * @param table
         *            the member's table, as {@code inv.resolve(member)} answered it
         * @return the facts, or {@code null} when the memo is off or a fact read threw (the caller
         *         then reads the table as before)
         */
        @Nullable
        Facts record(String member, IDataTable table)
        {
            if (byMember == null)
            {
                return null;
            }
            Facts facts;
            try
            {
                facts = of(table, inv);
            }
            catch (RuntimeException _)
            {
                return null; // not recorded: the caller's own read decides (javadoc)
            }
            Facts prior = byMember.putIfAbsent(member, facts);
            return prior != null ? prior : facts;
        }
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
