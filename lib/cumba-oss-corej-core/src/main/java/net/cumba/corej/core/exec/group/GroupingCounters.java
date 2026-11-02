package net.cumba.corej.core.exec.group;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Pattern;
import net.cumba.datatable.IColumnReader;
import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;

/**
 * The grouping instrument ({@code PLAN-corej-memory-footprint-followups} unit 5a, the archived
 * plan's §2.5 "Instrument"): per dataset, how many {@link GroupIndex} builds ran, how many of them
 * repeated an identical earlier build (same table, key columns, {@code regex=} folds and policy)
 * and what those repeats cost, and how the key columns were read — the direct, union and slow
 * readers, the cells read the slow way, and the regex-folded columns.
 *
 * <p>
 * <b>Off unless bound.</b> {@code LibraryValidator} creates one instance per dataset only when its
 * logger is at {@code FINE} ({@code DEBUG}), binds it to the thread of each rule execution
 * ({@link #bind}) and logs {@link #summary()} once the dataset is done; every recording method
 * first reads the bound instance and returns at once when there is none (one {@code ThreadLocal}
 * read per index build, never per cell). The counters are thread-safe, so rule threads of one
 * dataset share one instance.
 * </p>
 *
 * <p>
 * A table is keyed by its identity hash, class and row count, never by a reference: the counters
 * live as long as the dataset's validation and must not pin the merged views and value tables the
 * rules build on the way.
 * </p>
 */
public final class GroupingCounters
{

    private static final ThreadLocal<@Nullable GroupingCounters> CURRENT = new ThreadLocal<>();

    /** One build key: what makes two builds identical. */
    private record BuildKey(int tableIdentity, String tableClass, long rows, List<Integer> columns,
            List<String> folds, String policy)
    {
    }


    /** The builds of one key. */
    private static final class Builds
    {

        private final LongAdder count = new LongAdder();

        private final LongAdder nanos = new LongAdder();
    }

    private final ConcurrentHashMap<BuildKey, Builds> builds = new ConcurrentHashMap<>();

    private final LongAdder direct = new LongAdder();

    private final LongAdder union = new LongAdder();

    private final LongAdder slow = new LongAdder();

    private final LongAdder slowCells = new LongAdder();

    private final LongAdder folded = new LongAdder();

    /** The instance bound to this thread, or {@code null} when the instrument is off. */
    static @Nullable GroupingCounters current()
    {
        return CURRENT.get();
    }


    /**
     * Binds {@code counters} to the calling thread until the returned scope is closed (which
     * restores the previous binding); {@code null} binds nothing.
     *
     * @param counters
     *            the dataset's counters, or {@code null} when the instrument is off
     * @return the scope to close
     */
    public static Scope bind(@Nullable GroupingCounters counters)
    {
        if (counters == null)
        {
            return Scope.NONE;
        }
        GroupingCounters previous = CURRENT.get();
        CURRENT.set(counters);
        return () ->
        {
            if (previous == null)
            {
                CURRENT.remove();
            }
            else
            {
                CURRENT.set(previous);
            }
        };
    }

    /** A binding of {@link #bind}; closing it restores the previous one. */
    @FunctionalInterface
    public interface Scope extends AutoCloseable
    {

        /** The scope of a {@code null} binding: closing it does nothing. */
        Scope NONE = () ->
        {
        };

        @Override
        void close();
    }

    /** Counts one key column's reader ({@code KeyColumns.of}). */
    static void column(IColumnReader.Kind kind, boolean isFolded, int rows)
    {
        GroupingCounters c = CURRENT.get();
        if (c == null)
        {
            return;
        }
        switch (kind)
        {
        case DIRECT -> c.direct.increment();
        case UNION -> c.union.increment();
        case SLOW ->
        {
            c.slow.increment();
            c.slowCells.add(rows);
        }
        }
        if (isFolded)
        {
            c.folded.increment();
        }
    }


    /**
     * The start of an index build: {@link System#nanoTime()} when the instrument is on for the
     * calling thread, {@code 0} when it is off (then {@link #built} records nothing).
     *
     * @return the start time, or {@code 0}
     */
    public static long start()
    {
        return CURRENT.get() == null ? 0 : Math.max(1, System.nanoTime());
    }


    /**
     * Records one index build that began at {@code start} ({@link #start}): its key and its time.
     *
     * @param start
     *            what {@link #start} answered; {@code 0} records nothing
     * @param table
     *            the partitioned table
     * @param columns
     *            its key column indices
     * @param patterns
     *            the {@code regex=} fold per column, or {@code null}
     * @param policy
     *            the policy (or call site) that decides which rows join a group
     */
    public static void built(long start, IDataTable table, int[] columns,
            @Nullable Pattern @Nullable [] patterns, String policy)
    {
        GroupingCounters c = CURRENT.get();
        if (start == 0 || c == null)
        {
            return;
        }
        long nanos = System.nanoTime() - start;
        List<Integer> cols = new ArrayList<>(columns.length);
        List<String> folds = new ArrayList<>(columns.length);
        for (int i = 0; i < columns.length; i++)
        {
            cols.add(columns[i]);
            Pattern p = patterns == null ? null : patterns[i];
            folds.add(p == null ? "" : p.pattern());
        }
        BuildKey key = new BuildKey(System.identityHashCode(table), table.getClass().getName(),
                table.getRowCount(), List.copyOf(cols), List.copyOf(folds), policy);
        Builds b = c.builds.computeIfAbsent(key, _ -> new Builds());
        b.count.increment();
        b.nanos.add(nanos);
    }


    /** The number of index builds recorded. */
    public long builds()
    {
        long n = 0;
        for (Builds b : builds.values())
        {
            n += b.count.sum();
        }
        return n;
    }


    /** The number of builds that repeated an identical earlier one. */
    public long repeats()
    {
        long n = 0;
        for (Builds b : builds.values())
        {
            n += b.count.sum() - 1;
        }
        return n;
    }


    /**
     * The time the repeated builds took: per key, its mean build time times its repeats.
     *
     * @return nanoseconds
     */
    public long repeatNanos()
    {
        long ns = 0;
        for (Builds b : builds.values())
        {
            long count = b.count.sum();
            if (count > 1)
            {
                ns += b.nanos.sum() / count * (count - 1);
            }
        }
        return ns;
    }


    /** The time all builds took, in nanoseconds. */
    public long buildNanos()
    {
        long ns = 0;
        for (Builds b : builds.values())
        {
            ns += b.nanos.sum();
        }
        return ns;
    }


    /** The number of cells the slow reader served (rows of every slow key column). */
    public long slowCells()
    {
        return slowCells.sum();
    }


    /** The one-line summary {@code LibraryValidator} logs per dataset. */
    public String summary()
    {
        return builds() + " index build(s) over " + builds.size() + " distinct key(s), " + repeats()
                + " repeated (" + repeatNanos() / 1_000_000 + " ms of " + buildNanos() / 1_000_000
                + " ms); key columns direct " + direct.sum() + " / union " + union.sum()
                + " / slow " + slow.sum() + " (" + slowCells() + " slow cells) / regex-folded "
                + folded.sum();
    }

}
