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


    private ExpressionResultCache(Budget aBudget, ToLongFunction<Object> aEstimator)
    {
        soft = new Soft(aBudget, aEstimator);
    }

    /**
     * The byte budget of a run's soft caches (review RB7a L9): ONE pool for every dataset a
     * validation run checks — the datasets are validated in parallel, each with its own cache, and
     * a per-dataset budget let N parallel datasets hold N times the budget. Each cache accounts its
     * entries' estimates here as well as on its own; a store over the pool evicts the storing
     * cache's least recently used entries (an entry of another dataset is that cache's to evict on
     * its next store), and a cache {@link ExpressionResultCache#release releases} its bytes when
     * its dataset is done.
     */
    public static final class Budget
    {

        private final long maxBytes;

        private final AtomicLong total = new AtomicLong();

        private final AtomicLong evicted = new AtomicLong();

        /**
         * A budget of {@code aMaxBytes}.
         *
         * @param aMaxBytes
         *            the bytes the live entries of every cache drawing on it may be estimated at;
         *            an entry estimated above a quarter of it is never stored
         * @throws IllegalArgumentException
         *             for a negative budget
         */
        public Budget(long aMaxBytes)
        {
            if (aMaxBytes < 0)
            {
                throw new IllegalArgumentException("a negative byte budget: " + aMaxBytes);
            }
            maxBytes = aMaxBytes;
        }


        /** The budget in bytes. */
        public long maxBytes()
        {
            return maxBytes;
        }


        /** The bytes the caches drawing on this budget hold, summed. */
        public long totalBytes()
        {
            return total.get();
        }


        /** The entries the budget evicted, over every cache drawing on it. */
        public long evictions()
        {
            return evicted.get();
        }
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
     * A soft cache drawing on a run's shared {@link Budget} — the per-dataset cache of
     * {@code LibraryValidator}.
     *
     * @param aBudget
     *            the run's budget
     * @return the cache
     */
    public static ExpressionResultCache soft(Budget aBudget)
    {
        return new ExpressionResultCache(aBudget, SizeEstimate::of);
    }


    /**
     * {@link #soft(long)} with the size estimator given — package-private, for the test of an
     * estimator that throws while a second thread waits on the key (review MED-1).
     */
    static ExpressionResultCache soft(long aMaxBytes, ToLongFunction<Object> aEstimator)
    {
        return new ExpressionResultCache(new Budget(aMaxBytes), aEstimator);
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


    /**
     * The largest size estimate ({@link SizeEstimate}) the cache stores — a quarter of the soft
     * budget, unbounded in the strong mode. A computation whose result would be estimated above it
     * may skip building its store form (review RB7a L2).
     *
     * @return the limit in bytes
     */
    public long storeLimit()
    {
        Soft s = soft;
        return s != null ? s.storeLimit() : Long.MAX_VALUE;
    }


    /**
     * Drops every held entry and returns its bytes to the run's {@link Budget} — called when the
     * dataset the cache serves is done (review RB7a L9). A no-op in the strong mode.
     */
    public void release()
    {
        Soft s = soft;
        if (s != null)
        {
            s.releaseAll();
        }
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
     * Counts one store form BUILT, by its form ({@code PLAN-corej-memory-footprint} §4, the
     * compaction counter): {@code "compacted"}, or the reason it kept the materialised fallback
     * form. Counted where the form is built — in the computation — so it counts what was built,
     * stored or not (an oversized result, a re-entry's or a waiter's recomputation builds one too;
     * review RB7a L7): the counter is {@code built.<form>}, the stored entries are {@code entries}.
     * A no-op in the strong mode.
     *
     * @param aForm
     *            the form, or the fallback reason
     */
    public void noteBuiltForm(String aForm)
    {
        Soft s = soft;
        if (s != null)
        {
            s.forms.computeIfAbsent(aForm, _ -> new AtomicLong()).incrementAndGet();
        }
    }


    /**
     * The soft mode's counters for the per-dataset FINE log: the store forms built
     * ({@link #noteBuiltForm}), the entries evicted by the budget, the entries the GC cleared, the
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
            s.forms.forEach((k, v) -> out.put("built." + k, v.get()));
            out.put("evicted.budget", s.evicted.get());
            out.put("cleared.gc", s.cleared.get());
            out.put("uncached.oversize", s.oversize.get());
            out.put("bytes", s.total.get());
            out.put("entries", (long) s.size());
        }
        return out;
    }


    /**
     * Clears every held entry's soft reference as the GC would under heap pressure — the
     * deterministic stand-in for a collection (review RB7a L4: the accounting test used to fill the
     * heap to an OOM three times in a shared fork). With {@code aEnqueue} the cleared reference is
     * queued as well, as the GC queues it, for {@link Soft#expunge} to drop; without, it is left
     * for the next reader of the key to find cleared. Package-private: the soft-cache test's seam.
     *
     * @param aEnqueue
     *            whether to queue the cleared references
     * @return the references cleared
     */
    int clearReferences(boolean aEnqueue)
    {
        Soft s = soft;
        if (s == null)
        {
            return 0;
        }
        int n = 0;
        for (Slot slot : s.slots.values())
        {
            if (slot instanceof Held h && h.ref().get() != null)
            {
                h.ref().clear();
                if (aEnqueue)
                {
                    h.ref().enqueue();
                }
                n++;
            }
        }
        return n;
    }

    // -----------------------------------------------------------------------
    // the soft mode
    // -----------------------------------------------------------------------

    /**
     * What an owner hands its waiters instead of a result it cannot share — it failed, or its
     * result was too big to store: each waiter competes to own the key again.
     */
    private static final Object RECOMPUTE = new Object();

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

        private final Budget budget;

        private final ToLongFunction<Object> estimator;

        private final ConcurrentHashMap<DatasetExpressionCache.Key, Slot> slots = new ConcurrentHashMap<>();

        private final ReferenceQueue<Object> queue = new ReferenceQueue<>();

        private final AtomicLong total = new AtomicLong();

        private final AtomicLong ticks = new AtomicLong();

        private final AtomicLong evicted = new AtomicLong();

        private final AtomicLong cleared = new AtomicLong();

        private final AtomicLong oversize = new AtomicLong();

        private final ConcurrentHashMap<String, AtomicLong> forms = new ConcurrentHashMap<>();

        Soft(Budget aBudget, ToLongFunction<Object> aEstimator)
        {
            budget = aBudget;
            estimator = aEstimator;
        }


        /** The largest estimate this cache stores: a quarter of the budget. */
        long storeLimit()
        {
            return budget.maxBytes / 4;
        }


        /** Accounts a published entry's bytes, here and on the budget. */
        private void account(long bytes)
        {
            total.addAndGet(bytes);
            budget.total.addAndGet(bytes);
        }


        /** Releases a removed entry's bytes, here and on the budget. */
        private void release(long bytes)
        {
            total.addAndGet(-bytes);
            budget.total.addAndGet(-bytes);
        }


        /**
         * Drops every held entry and returns its bytes to the budget — the dataset is done. An
         * in-flight computation is left to its owner (none exists once the dataset's rules have
         * returned).
         */
        void releaseAll()
        {
            for (Map.Entry<DatasetExpressionCache.Key, Slot> e : slots.entrySet())
            {
                if (e.getValue() instanceof Held h && slots.remove(e.getKey(), h))
                {
                    release(h.bytes());
                    h.ref().clear();
                }
            }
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
            InFlight mine = null;
            while (mine == null)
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
                        release(h.bytes());
                        cleared.incrementAndGet();
                    }
                }
                else if (s instanceof InFlight f)
                {
                    if (f.owner() == Thread.currentThread())
                    {
                        // re-entry on the computing thread: compute uncached (never wait on itself)
                        return compute.get();
                    }
                    Object v = f.done().join();
                    if (v != RECOMPUTE)
                    {
                        // the owner's result, stored or not — null included: a computation that
                        // yields nothing yields nothing for the waiter too (review RB7a L3)
                        return v;
                    }
                    // the owner failed, or its result is too big to share: the slot is gone, so
                    // the loop makes ONE waiter the next owner and the others wait on it again —
                    // never ruleThreads parallel recomputations after an OOM (review RB7a L3)
                }
                else
                {
                    InFlight candidate = new InFlight(Thread.currentThread(),
                            new CompletableFuture<>());
                    if (slots.putIfAbsent(key, candidate) == null)
                    {
                        mine = candidate;
                    }
                }
            }
            return own(key, mine, compute);
        }


        /**
         * The owner's computation of {@code key}: computes, publishes a result within a quarter of
         * the budget, and completes its waiters with the result — or with {@link #RECOMPUTE} when
         * the computation threw (each waiter then competes to own it again) or yielded a result too
         * big to share (the store form of an oversized vector is the lazy vector itself, which is
         * confined to the computing thread — review RB7a L2).
         */
        private @Nullable Object own(DatasetExpressionCache.Key key, InFlight mine,
                Supplier<@Nullable Object> compute)
        {
            Object v = null;
            Object handOver = RECOMPUTE;
            boolean published = false;
            try
            {
                v = compute.get();
                handOver = v;
                if (v != null)
                {
                    long bytes = estimator.applyAsLong(v);
                    if (bytes <= storeLimit())
                    {
                        Held held = new Held(new Ref(v, key, queue), bytes,
                                ticks.incrementAndGet());
                        if (slots.replace(key, mine, held))
                        {
                            account(bytes);
                            published = true;
                        }
                    }
                    else
                    {
                        // an oversized entry would evict every other entry on every store,
                        // then itself (review MED-3): returned uncached, to its owner only
                        oversize.incrementAndGet();
                        handOver = RECOMPUTE;
                    }
                }
            }
            finally
            {
                // ANY throw — the supplier's, the estimator's, an OOM in the allocations above
                // (review MED-1) — leaves no InFlight behind, and the waiters never block
                // forever: a failed computation completes them with RECOMPUTE; a completed one
                // hands them the result (stored, or too small to matter).
                if (!published)
                {
                    slots.remove(key, mine);
                }
                mine.done().complete(handOver);
            }
            if (published)
            {
                evictOverBudget();
            }
            return v;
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
                    release(removed[0]);
                    cleared.incrementAndGet();
                }
            }
        }


        /**
         * Evicts the least recently used held entries while the accounted bytes exceed the budget.
         */
        private void evictOverBudget()
        {
            while (budget.total.get() > budget.maxBytes)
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
                    release(oldest.bytes());
                    evicted.incrementAndGet();
                    budget.evicted.incrementAndGet();
                    oldest.ref().clear();
                }
            }
        }
    }

}
