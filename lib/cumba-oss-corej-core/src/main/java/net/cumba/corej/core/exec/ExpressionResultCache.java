package net.cumba.corej.core.exec;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.SoftReference;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import net.cumba.corej.core.expr.eval.DatasetExpressionCache;
import org.jspecify.annotations.Nullable;

/**
 * Per-dataset, cross-rule cache of pure-expression-leaf results
 * ({@code plans/done/PLAN-dataset-expression-cache.md}). Mirrors {@link JoinCache}'s lifecycle:
 * created once per dataset validation and shared (thread-safe) across every rule executed for that
 * dataset, which under {@code ruleThreads > 1} run on parallel worker threads against the
 * <em>same</em> {@link net.cumba.datatable.IDataTable} instance.
 *
 * <p>
 * Scope is <b>strictly per-dataset</b>: a {@link DatasetExpressionCache.Key} is keyed on the table
 * instance identity, so a cache must never be shared across datasets (unlike {@code JoinCache}'s
 * cross-dataset {@code SharedIndexCache}, there is no such tier here). The stored value is a
 * {@code net.cumba.corej.core.expr.eval.Vector} or a {@link java.util.BitSet}; both are treated as
 * read-only — a {@code BitSet} consumer must clone before any in-place mutation (the {@code Not}
 * flip path). It is wired into {@code ExprCompiler}; this class is the storage + lifecycle.
 * </p>
 *
 * <p>
 * ⭐ <b>Two modes</b> ({@code PLAN-corej-memory-footprint} §2.3, sink B):
 * </p>
 * <ul>
 * <li><b>strong</b> ({@link #ExpressionResultCache()}) — the per-execution memos
 * ({@code aggregateMemo}, the binding hoist): a plain map, unchanged;</li>
 * <li><b>soft</b> ({@link #soft(long)}) — the cross-rule per-dataset cache only: every entry is
 * held through a {@link SoftReference}, so the GC can free it under heap pressure and the next
 * request recomputes it (owner, item B: <i>"a soft ref cache … the GC can still free elements that
 * then need to be re computed on the next request"</i>); a <b>byte budget</b> (MO1 (b)) evicts the
 * least recently used entries first; an entry estimated above a quarter of the budget is returned
 * <b>uncached</b>; and a computation is <b>single-flight</b> — a second thread asking for a key
 * being computed waits for it instead of computing a second copy. Safe because every entry is a
 * pure function of (table, canonical expression, domain prefix) and nothing relies on an entry's
 * identity.</li>
 * </ul>
 */
public final class ExpressionResultCache
{

    /**
     * The entries of the strong mode. {@link ConcurrentHashMap} so the parallel rule fan-out shares
     * results without external synchronisation. Values are never {@code null} (a
     * {@code computeIfAbsent} mapping that yields {@code null} stores nothing — the leaf simply
     * isn't cached).
     */
    private final ConcurrentHashMap<DatasetExpressionCache.Key, Object> entries = new ConcurrentHashMap<>();

    /** The soft mode's store; {@code null} in the strong mode. */
    private final @Nullable Soft soft;

    /** A strong cache: the per-execution memos ({@code aggregateMemo}, the binding hoist). */
    public ExpressionResultCache()
    {
        soft = null;
    }


    private ExpressionResultCache(long aMaxBytes, ToLongFunction<Object> aEstimator)
    {
        soft = new Soft(aMaxBytes, aEstimator);
    }


    /**
     * A soft, budgeted, single-flight cache — the cross-rule per-dataset cache
     * ({@code LibraryValidator}).
     *
     * @param aMaxBytes
     *            the byte budget over the live entries' estimates ({@link SizeEstimate}); an entry
     *            estimated above a quarter of it is never stored
     * @return the cache
     */
    public static ExpressionResultCache soft(long aMaxBytes)
    {
        return soft(aMaxBytes, SizeEstimate::of);
    }


    /**
     * {@link #soft(long)} with the size estimator given — package-private, for the test of an
     * estimator that throws while a second thread waits on the key (review MED-1).
     */
    static ExpressionResultCache soft(long aMaxBytes, ToLongFunction<Object> aEstimator)
    {
        if (aMaxBytes < 0)
        {
            throw new IllegalArgumentException("a negative byte budget: " + aMaxBytes);
        }
        return new ExpressionResultCache(aMaxBytes, aEstimator);
    }


    /**
     * Returns the cached result for {@code key}, computing and storing it on first request. A
     * {@code compute} that yields {@code null} is <b>not</b> cached (and {@code null} is returned)
     * — so an unresolvable leaf never poisons the map.
     *
     * <p>
     * <b>Deliberately non-locking</b> (plan unified-callable-surface §3.2 review): the supplier
     * runs <em>outside</em> any map lock — get, compute, then {@code putIfAbsent} — because
     * suppliers nest (a cached boolean subtree evaluates its cached value subtrees), and running a
     * nesting supplier inside {@code ConcurrentHashMap.computeIfAbsent} is a forbidden recursive
     * update. In the strong mode, two threads may compute the same pure expression concurrently;
     * both results are identical (pure inputs), the first store wins, and every caller sees the
     * winning entry — duplicated work, never divergent results. The {@code putIfAbsent} store is
     * also the safe-publication point for lazily-built results materialised before caching. The
     * soft mode is single-flight instead ({@link Soft#computeIfAbsent}).
     * </p>
     *
     * @param key
     *            the cache key (table identity + canonical expression + domain prefix)
     * @param compute
     *            computes the result on a miss; in the strong mode it may run more than once across
     *            threads
     * @return the cached or freshly-computed result (a {@code Vector} or {@code BitSet}), or
     *         {@code null} when {@code compute} yielded {@code null}
     */
    public @Nullable Object computeIfAbsent(DatasetExpressionCache.Key key,
            Supplier<@Nullable Object> compute)
    {
        Soft s = soft;
        if (s != null)
        {
            return s.computeIfAbsent(key, compute);
        }
        Object present = entries.get(key);
        if (present != null)
        {
            return present;
        }
        Object computed = compute.get();
        if (computed == null)
        {
            return null;
        }
        Object raced = entries.putIfAbsent(key, computed);
        return raced != null ? raced : computed;
    }


    /** The number of distinct cached leaves — for the per-dataset peak-size sanity log (§6 Q5). */
    public int size()
    {
        Soft s = soft;
        return s != null ? s.size() : entries.size();
    }


    /** Whether this is the soft, budgeted cross-rule cache ({@link #soft(long)}). */
    public boolean isSoft()
    {
        return soft != null;
    }


    /**
     * The soft mode's accounted bytes: the sum of the live entries' estimates. {@code 0} in the
     * strong mode.
     */
    public long totalBytes()
    {
        Soft s = soft;
        return s != null ? s.total.get() : 0;
    }


    /**
     * The soft mode's live entries' estimates, summed from the slots themselves — what
     * {@link #totalBytes()} must equal at every quiet point (the byte-accounting rule). {@code 0}
     * in the strong mode.
     */
    long heldBytes()
    {
        Soft s = soft;
        if (s == null)
        {
            return 0;
        }
        long sum = 0;
        for (Slot slot : s.slots.values())
        {
            if (slot instanceof Held h)
            {
                sum += h.bytes();
            }
        }
        return sum;
    }


    /**
     * Counts one stored vector by the form it was stored in ({@code PLAN-corej-memory-footprint}
     * §4, the compaction counter): {@code "compacted"}, or the reason it kept the materialised
     * fallback form. A no-op in the strong mode.
     *
     * @param aForm
     *            the form, or the fallback reason
     */
    public void noteStoredForm(String aForm)
    {
        Soft s = soft;
        if (s != null)
        {
            s.forms.computeIfAbsent(aForm, _ -> new AtomicLong()).incrementAndGet();
        }
    }


    /**
     * The soft mode's counters for the per-dataset FINE log: the stored forms
     * ({@link #noteStoredForm}), the entries evicted by the budget, the entries the GC cleared, the
     * results returned uncached for their size, and the accounted bytes. Empty in the strong mode.
     *
     * @return a sorted snapshot
     */
    public Map<String, Long> counters()
    {
        Map<String, Long> out = new TreeMap<>();
        Soft s = soft;
        if (s != null)
        {
            s.forms.forEach((k, v) -> out.put("stored." + k, v.get()));
            out.put("evicted.budget", s.evicted.get());
            out.put("cleared.gc", s.cleared.get());
            out.put("uncached.oversize", s.oversize.get());
            out.put("bytes", s.total.get());
            out.put("entries", (long) s.size());
        }
        return out;
    }

    // -----------------------------------------------------------------------
    // the soft mode
    // -----------------------------------------------------------------------

    /** A slot of the soft store: a computation in flight, or a held result. */
    private sealed interface Slot permits InFlight, Held
    {
    }


    /** A computation in flight: its owner thread, and the future its waiters join. */
    private record InFlight(Thread owner, CompletableFuture<@Nullable Object> done) implements Slot
    {
    }


    /** A held result: its soft reference, its estimated bytes and its last-use tick. */
    private record Held(Ref ref, long bytes, long tick) implements Slot
    {
    }


    /** The soft reference of one entry, carrying its key so a cleared one is expunged by key. */
    private static final class Ref extends SoftReference<Object>
    {

        private final DatasetExpressionCache.Key key;

        Ref(Object aValue, DatasetExpressionCache.Key aKey, ReferenceQueue<Object> aQueue)
        {
            super(aValue, aQueue);
            key = aKey;
        }
    }


    /**
     * The soft store ({@code PLAN-corej-memory-footprint} §2.3).
     *
     * <p>
     * ⭐ <b>Byte accounting — one rule on every path</b> (review MED-2): bytes are <b>added</b> only
     * when {@code replace(key, mine, held)} publishes a {@link Held}; they are <b>subtracted</b>
     * only when a <b>conditional</b> removal succeeds on a {@code Held} whose {@code ref} is the
     * one observed or dequeued — by the reader that finds a cleared reference, by {@link #expunge},
     * and by the budget eviction. Eviction never touches an {@link InFlight}; a touch replaces a
     * {@code Held} with the same {@code ref} and {@code bytes}.
     * </p>
     */
    private static final class Soft
    {

        private final long maxBytes;

        private final ToLongFunction<Object> estimator;

        private final ConcurrentHashMap<DatasetExpressionCache.Key, Slot> slots = new ConcurrentHashMap<>();

        private final ReferenceQueue<Object> queue = new ReferenceQueue<>();

        private final AtomicLong total = new AtomicLong();

        private final AtomicLong ticks = new AtomicLong();

        private final AtomicLong evicted = new AtomicLong();

        private final AtomicLong cleared = new AtomicLong();

        private final AtomicLong oversize = new AtomicLong();

        private final ConcurrentHashMap<String, AtomicLong> forms = new ConcurrentHashMap<>();

        Soft(long aMaxBytes, ToLongFunction<Object> aEstimator)
        {
            maxBytes = aMaxBytes;
            estimator = aEstimator;
        }


        int size()
        {
            int n = 0;
            for (Slot s : slots.values())
            {
                if (s instanceof Held)
                {
                    n++;
                }
            }
            return n;
        }


        @Nullable
        Object computeIfAbsent(DatasetExpressionCache.Key key, Supplier<@Nullable Object> compute)
        {
            expunge();
            for (;;)
            {
                Slot s = slots.get(key);
                if (s instanceof Held h)
                {
                    Object v = h.ref().get();
                    if (v != null)
                    {
                        // the touch: same ref, same bytes, a newer tick (a lost race is harmless)
                        slots.replace(key, h,
                                new Held(h.ref(), h.bytes(), ticks.incrementAndGet()));
                        return v;
                    }
                    if (slots.remove(key, h))
                    {
                        total.addAndGet(-h.bytes());
                        cleared.incrementAndGet();
                    }
                    continue;
                }
                if (s instanceof InFlight f)
                {
                    if (f.owner() == Thread.currentThread())
                    {
                        // re-entry on the computing thread: compute uncached (never wait on itself)
                        return compute.get();
                    }
                    Object v = f.done().join();
                    // the owner failed (or yielded nothing): compute locally, uncached
                    return v != null ? v : compute.get();
                }
                InFlight mine = new InFlight(Thread.currentThread(), new CompletableFuture<>());
                if (slots.putIfAbsent(key, mine) != null)
                {
                    continue;
                }
                Object v = null;
                boolean published = false;
                try
                {
                    v = compute.get();
                    if (v != null)
                    {
                        long bytes = estimator.applyAsLong(v);
                        if (bytes <= maxBytes / 4)
                        {
                            Held held = new Held(new Ref(v, key, queue), bytes,
                                    ticks.incrementAndGet());
                            if (slots.replace(key, mine, held))
                            {
                                total.addAndGet(bytes);
                                published = true;
                            }
                        }
                        else
                        {
                            // an oversized entry would evict every other entry on every store,
                            // then itself (review MED-3): returned uncached
                            oversize.incrementAndGet();
                        }
                    }
                }
                finally
                {
                    // ANY throw — the supplier's, the estimator's, an OOM in the allocations above
                    // (review MED-1) — leaves no InFlight behind, and the waiters never block
                    // forever: a failed computation completes them with null (each computes
                    // locally); a completed one hands them the result, stored or not.
                    if (!published)
                    {
                        slots.remove(key, mine);
                    }
                    mine.done().complete(v);
                }
                if (published)
                {
                    evictOverBudget();
                }
                return v;
            }
        }


        /** Drops the slots whose reference the GC cleared (cheap: polls the queue). */
        private void expunge()
        {
            for (Reference<?> r = queue.poll(); r != null; r = queue.poll())
            {
                Ref ref = (Ref) r;
                long[] removed =
                {
                        -1
                };
                slots.computeIfPresent(ref.key, (_, slot) ->
                {
                    if (slot instanceof Held h && h.ref() == ref)
                    {
                        removed[0] = h.bytes();
                        return null;
                    }
                    return slot;
                });
                if (removed[0] >= 0)
                {
                    total.addAndGet(-removed[0]);
                    cleared.incrementAndGet();
                }
            }
        }


        /**
         * Evicts the least recently used held entries while the accounted bytes exceed the budget.
         */
        private void evictOverBudget()
        {
            while (total.get() > maxBytes)
            {
                DatasetExpressionCache.Key oldestKey = null;
                Held oldest = null;
                for (Map.Entry<DatasetExpressionCache.Key, Slot> e : slots.entrySet())
                {
                    if (e.getValue() instanceof Held h
                            && (oldest == null || h.tick() < oldest.tick()))
                    {
                        oldest = h;
                        oldestKey = e.getKey();
                    }
                }
                if (oldest == null)
                {
                    return; // nothing held (a concurrent eviction got there first)
                }
                if (slots.remove(oldestKey, oldest))
                {
                    total.addAndGet(-oldest.bytes());
                    evicted.incrementAndGet();
                    oldest.ref().clear();
                }
            }
        }
    }

}
