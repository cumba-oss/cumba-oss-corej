package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.cumba.corej.core.expr.eval.DatasetExpressionCache;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * The soft mode of {@link ExpressionResultCache} ({@code PLAN-corej-memory-footprint} §2.3, sink
 * B): single flight, an owner's failure never strands a waiter, a cleared reference is recomputed,
 * the budget evicts the least recently used held entry and never an in-flight one, an oversized
 * entry is returned uncached, and the byte accounting equals the live slots' bytes after any number
 * of clear-and-recompute cycles. The entries are {@link BitSet}s: their estimate is exact
 * ({@link SizeEstimate}: words × 8 + the entry overhead), so the budget arithmetic is too.
 */
class ExpressionResultCacheSoftTest
{

    private static final IDataTable TABLE = MockTable.of().col("X", "a").build();

    private static DatasetExpressionCache.Key key(String canonical)
    {
        return DatasetExpressionCache.keyOf(TABLE, canonical, null);
    }


    /** A BitSet of {@code bits} bits: estimated at {@code 64 + bits / 8} bytes. */
    private static BitSet bits(int bits)
    {
        BitSet b = new BitSet(bits);
        b.set(bits - 1);
        return b;
    }


    @Test
    void aHitReturnsTheStoredInstanceAndCountsItsBytes()
    {
        ExpressionResultCache cache = ExpressionResultCache.soft(1 << 20);
        BitSet first = bits(64);
        assertSame(first, cache.computeIfAbsent(key("a"), () -> first));
        assertSame(first, cache.computeIfAbsent(key("a"), () -> bits(64)), "a hit, no recompute");
        assertEquals(1, cache.size());
        assertEquals(SizeEstimate.of(first), cache.totalBytes());
        assertEquals(cache.heldBytes(), cache.totalBytes());
    }


    @Test
    void aNullResultIsNotStored()
    {
        ExpressionResultCache cache = ExpressionResultCache.soft(1 << 20);
        assertNull(cache.computeIfAbsent(key("a"), () -> null));
        assertEquals(0, cache.size());
        assertEquals(0, cache.totalBytes());
    }


    @Test
    void singleFlightAWaiterReceivesTheOwnersResult() throws Exception
    {
        ExpressionResultCache cache = ExpressionResultCache.soft(1 << 20);
        CountDownLatch ownerInside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger computations = new AtomicInteger();
        BitSet result = bits(64);
        Thread[] waiterThread = new Thread[1];
        try (ExecutorService pool = Executors.newFixedThreadPool(2))
        {
            Future<Object> owner = pool.submit(() -> cache.computeIfAbsent(key("a"), () ->
            {
                computations.incrementAndGet();
                ownerInside.countDown();
                await(release);
                return result;
            }));
            assertTrue(ownerInside.await(10, TimeUnit.SECONDS));
            Future<Object> waiter = pool.submit(() ->
            {
                waiterThread[0] = Thread.currentThread();
                return cache.computeIfAbsent(key("a"), () ->
                {
                    computations.incrementAndGet();
                    return bits(64);
                });
            });
            // review RB7a L5: the decisive state before the release — the waiter is parked on
            // the in-flight slot, so its answer is the owner's by single flight, never a hit
            awaitWaiting(waiterThread);
            release.countDown();
            assertSame(result, owner.get(10, TimeUnit.SECONDS));
            assertSame(result, waiter.get(10, TimeUnit.SECONDS), "one computation, one result");
            assertEquals(1, computations.get());
        }
    }


    @Test
    void anOwnerFailureMakesTheWaiterTheNextOwner() throws Exception
    {
        BitSet[] local = new BitSet[1];
        ExpressionResultCache cache = ExpressionResultCache.soft(1 << 20);
        Object waited = assertWaiterSurvives(cache, () ->
        {
            throw new IllegalStateException("the owner's supplier failed");
        }, local);
        assertSame(local[0], waited, "the owner failed: the waiter computed");
        // review RB7a L3: the waiter OWNED the recomputation, so its result is the stored entry
        assertEquals(1, cache.size());
        assertEquals(SizeEstimate.of(local[0]), cache.totalBytes());
        assertSame(local[0], cache.computeIfAbsent(key("a"), () -> bits(8)), "a hit");
    }


    /**
     * Review RB7a L3: after an owner's failure ONE waiter becomes the next owner and the others
     * wait on it — two waiters, one recomputation, one result — instead of every waiter recomputing
     * uncached in parallel (ruleThreads copies after an OOM).
     */
    @Test
    void afterAnOwnerFailureTheWaitersShareOneRecomputation() throws Exception
    {
        ExpressionResultCache cache = ExpressionResultCache.soft(1 << 20);
        CountDownLatch ownerInside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger recomputations = new AtomicInteger();
        Thread[] first = new Thread[1];
        Thread[] second = new Thread[1];
        try (ExecutorService pool = Executors.newFixedThreadPool(3))
        {
            Future<Object> owner = pool.submit(() -> cache.computeIfAbsent(key("a"), () ->
            {
                ownerInside.countDown();
                await(release);
                throw new IllegalStateException("the owner failed");
            }));
            assertTrue(ownerInside.await(10, TimeUnit.SECONDS));
            List<Future<Object>> waited = new java.util.ArrayList<>();
            for (Thread[] holder : List.of(first, second))
            {
                waited.add(pool.submit(() ->
                {
                    holder[0] = Thread.currentThread();
                    return cache.computeIfAbsent(key("a"), () ->
                    {
                        recomputations.incrementAndGet();
                        return bits(64);
                    });
                }));
            }
            awaitWaiting(first);
            awaitWaiting(second);
            release.countDown();
            assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> owner.get(10, TimeUnit.SECONDS));
            Object one = waited.get(0).get(10, TimeUnit.SECONDS);
            Object other = waited.get(1).get(10, TimeUnit.SECONDS);
            assertEquals(1, recomputations.get(), "one waiter recomputed, the other waited on it");
            assertSame(one, other, "both waiters read the one recomputation");
        }
    }


    /**
     * Review RB7a L3: a computation that yields {@code null} (an unresolvable leaf) yields it for
     * the waiter too — the waiter does not compute it again.
     */
    @Test
    void aNullResultIsTheWaitersAnswerToo() throws Exception
    {
        ExpressionResultCache cache = ExpressionResultCache.soft(1 << 20);
        CountDownLatch ownerInside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger waiterComputations = new AtomicInteger();
        Thread[] waiter = new Thread[1];
        try (ExecutorService pool = Executors.newFixedThreadPool(2))
        {
            Future<Object> owner = pool.submit(() -> cache.computeIfAbsent(key("a"), () ->
            {
                ownerInside.countDown();
                await(release);
                return null;
            }));
            assertTrue(ownerInside.await(10, TimeUnit.SECONDS));
            Future<Object> waited = pool.submit(() ->
            {
                waiter[0] = Thread.currentThread();
                return cache.computeIfAbsent(key("a"), () ->
                {
                    waiterComputations.incrementAndGet();
                    return bits(64);
                });
            });
            awaitWaiting(waiter);
            release.countDown();
            assertNull(owner.get(10, TimeUnit.SECONDS));
            assertNull(waited.get(10, TimeUnit.SECONDS), "the owner's null is the waiter's too");
            assertEquals(0, waiterComputations.get());
            assertEquals(0, cache.size());
        }
    }


    /** Spins until {@code thread[0]} is parked (bounded), then asserts it. */
    private static void awaitWaiting(Thread[] thread)
    {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while ((thread[0] == null || thread[0].getState() != Thread.State.WAITING)
                && System.nanoTime() < deadline)
        {
            Thread.onSpinWait();
        }
        assertEquals(Thread.State.WAITING, thread[0].getState(),
                "the waiter is blocked on the owner's computation");
    }


    /**
     * Review MED-1: the size estimator throwing after the supplier returned — as an OOM in the
     * allocations after the computation would — must not strand the waiter either: the in-flight
     * slot is removed and completed in {@code finally}.
     */
    @Test
    void anEstimatorFailureLetsTheWaiterComputeAndLeavesNoSlot() throws Exception
    {
        AtomicInteger estimates = new AtomicInteger();
        ExpressionResultCache cache = ExpressionResultCache.soft(1 << 20, v ->
        {
            if (estimates.incrementAndGet() == 1)
            {
                throw new IllegalStateException("the estimator failed");
            }
            return SizeEstimate.of(v);
        });
        BitSet owners = bits(64);
        Object waited = assertWaiterSurvives(cache, () -> owners, new BitSet[1]);
        assertSame(owners, waited, "the owner's computation completed: the waiter shares it");
        assertEquals(0, cache.totalBytes(), "no slot is left behind, nothing is accounted");
        BitSet next = bits(8);
        assertSame(next, cache.computeIfAbsent(key("a"), () -> next),
                "the next request computes and stores normally");
    }


    /**
     * The owner (a pool thread) enters the supplier and holds until a waiter is blocked on the key,
     * then {@code aOwnerResult} runs (and throws, or yields a value the estimator then refuses):
     * the owner's call fails, the waiter computes for itself, and nothing is left in the cache.
     */
    private static Object assertWaiterSurvives(ExpressionResultCache cache,
            java.util.function.Supplier<Object> aOwnerResult, BitSet[] aLocal)
        throws Exception
    {
        CountDownLatch ownerInside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BitSet local = bits(64);
        aLocal[0] = local;
        Thread[] waiterThread = new Thread[1];
        CountDownLatch waiterStarted = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2))
        {
            Future<Object> owner = pool.submit(() -> cache.computeIfAbsent(key("a"), () ->
            {
                ownerInside.countDown();
                await(release);
                return aOwnerResult.get();
            }));
            assertTrue(ownerInside.await(10, TimeUnit.SECONDS));
            Future<Object> waiter = pool.submit(() ->
            {
                waiterThread[0] = Thread.currentThread();
                waiterStarted.countDown();
                return cache.computeIfAbsent(key("a"), () -> local);
            });
            assertTrue(waiterStarted.await(10, TimeUnit.SECONDS));
            // the decisive state, never a sleep: the waiter is parked on the in-flight slot (the
            // only wait on this path is the future's join)
            awaitWaiting(waiterThread);
            release.countDown();
            java.util.concurrent.ExecutionException failed = assertThrows(
                    java.util.concurrent.ExecutionException.class,
                    () -> owner.get(10, TimeUnit.SECONDS));
            assertTrue(failed.getCause() instanceof IllegalStateException, failed::toString);
            Object waited = waiter.get(10, TimeUnit.SECONDS);
            assertEquals(cache.heldBytes(), cache.totalBytes());
            return waited;
        }
    }


    /**
     * Bounded: a re-entry that waited on its own in-flight slot would never return.
     */
    @Test
    void reEntryOnTheComputingThreadComputesUncached()
    {
        ExpressionResultCache cache = ExpressionResultCache.soft(1 << 20);
        BitSet inner = bits(64);
        BitSet outer = bits(128);
        Object result = assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> cache.computeIfAbsent(key("a"), () ->
                {
                    assertSame(inner, cache.computeIfAbsent(key("a"), () -> inner),
                            "re-entry computes on the same thread instead of waiting on itself");
                    return outer;
                }));
        assertSame(outer, result);
        assertSame(outer, cache.computeIfAbsent(key("a"), () -> bits(8)));
    }


    /**
     * A reference the GC cleared AND queued is dropped by the next request for ANY key — its bytes
     * leave the accounting and it counts as cleared — while a cleared reference that is not queued
     * stays until its own key is read.
     */
    @Test
    void aQueuedClearedReferenceIsExpungedByTheNextRequest()
    {
        ExpressionResultCache cache = ExpressionResultCache.soft(1 << 20);
        BitSet a = bits(64);
        BitSet b = bits(128);
        cache.computeIfAbsent(key("a"), () -> a);
        assertEquals(1, cache.clearReferences(true));
        cache.computeIfAbsent(key("b"), () -> b);
        assertEquals(1, cache.size(), "a was expunged");
        assertEquals(SizeEstimate.of(b), cache.totalBytes());
        assertEquals(1L, cache.counters().get("cleared.gc"));

        assertEquals(1, cache.clearReferences(false));
        cache.computeIfAbsent(key("c"), () -> bits(64));
        assertEquals(2, cache.size(), "b's unqueued cleared reference waits for its reader");
        assertEquals(1L, cache.counters().get("cleared.gc"));
    }


    /** A queued cleared entry estimated at 0 bytes is still expunged and counted as cleared. */
    @Test
    void aZeroByteClearedEntryIsCountedWhenExpunged()
    {
        ExpressionResultCache cache = ExpressionResultCache.soft(1 << 20, _ -> 0L);
        cache.computeIfAbsent(key("a"), () -> bits(64));
        assertEquals(1, cache.clearReferences(true));
        cache.computeIfAbsent(key("b"), () -> bits(64));
        assertEquals(1L, cache.counters().get("cleared.gc"));
        assertEquals(1, cache.size());
    }


    /**
     * The GC queues a reference some time after clearing it: when the key's reader has already
     * dropped the cleared entry and stored a recomputation, the late-queued reference must not drop
     * the NEW entry (the queue is drained by the next request, of any key).
     */
    @Test
    void aLateQueuedReferenceLeavesTheRecomputedEntry() throws ReflectiveOperationException
    {
        ExpressionResultCache cache = ExpressionResultCache.soft(1 << 20);
        cache.computeIfAbsent(key("a"), () -> bits(64));
        Reference<?> first = heldReference(cache, key("a"));
        assertEquals(1, cache.clearReferences(false));
        BitSet second = bits(128);
        assertSame(second, cache.computeIfAbsent(key("a"), () -> second), "recomputed");
        assertTrue(first.enqueue(), "the GC's late queueing of the first reference");
        cache.computeIfAbsent(key("b"), () -> bits(64));
        assertEquals(2, cache.size(), "the recomputed a survived the expunge");
        assertSame(second, cache.computeIfAbsent(key("a"), () -> bits(8)), "and is a hit");
        assertEquals(cache.heldBytes(), cache.totalBytes());
        assertEquals(1L, cache.counters().get("cleared.gc"), "only the reader's drop");
    }


    /** The soft reference of {@code aKey}'s held entry (the GC's handle, not the cache's API). */
    private static Reference<?> heldReference(ExpressionResultCache aCache,
            DatasetExpressionCache.Key aKey)
        throws ReflectiveOperationException
    {
        Field softField = ExpressionResultCache.class.getDeclaredField("soft");
        softField.setAccessible(true);
        Object soft = softField.get(aCache);
        Field slotsField = soft.getClass().getDeclaredField("slots");
        slotsField.setAccessible(true);
        Object held = ((Map<?, ?>) slotsField.get(soft)).get(aKey);
        Method ref = held.getClass().getDeclaredMethod("ref");
        ref.setAccessible(true);
        return (Reference<?>) ref.invoke(held);
    }


    /** A budget filled EXACTLY is not over it: nothing is evicted. */
    @Test
    void aBudgetFilledExactlyEvictsNothing()
    {
        ExpressionResultCache cache = ExpressionResultCache.soft(400, _ -> 100L);
        for (String k : List.of("a", "b", "c", "d"))
        {
            cache.computeIfAbsent(key(k), () -> bits(64));
        }
        assertEquals(4, cache.size());
        assertEquals(400, cache.totalBytes());
        assertEquals(0L, cache.counters().get("evicted.budget"));
    }


    /**
     * The soft cache's store limit is a quarter of its budget, its budget is the one given, it is
     * soft, and it reports the forms built under {@code built.<form>}.
     */
    @Test
    void theSoftCacheReportsItsLimitBudgetAndForms()
    {
        ExpressionResultCache.Budget budget = new ExpressionResultCache.Budget(1000);
        assertEquals(1000, budget.maxBytes());
        ExpressionResultCache cache = ExpressionResultCache.soft(budget);
        assertTrue(cache.isSoft());
        assertFalse(new ExpressionResultCache().isSoft());
        assertEquals(250, cache.storeLimit());
        assertEquals(Long.MAX_VALUE, new ExpressionResultCache().storeLimit());
        cache.noteBuiltForm("compacted");
        cache.noteBuiltForm("compacted");
        cache.noteBuiltForm("wide");
        assertEquals(2L, cache.counters().get("built.compacted"));
        assertEquals(1L, cache.counters().get("built.wide"));
    }


    @Test
    void theBudgetEvictsTheLeastRecentlyUsedEntry()
    {
        long each = SizeEstimate.of(bits(8 * 1024)); // 64 + 1024 bytes
        ExpressionResultCache cache = ExpressionResultCache.soft(each * 5);
        cache.computeIfAbsent(key("a"), () -> bits(8 * 1024));
        cache.computeIfAbsent(key("b"), () -> bits(8 * 1024));
        cache.computeIfAbsent(key("c"), () -> bits(8 * 1024));
        cache.computeIfAbsent(key("d"), () -> bits(8 * 1024));
        cache.computeIfAbsent(key("e"), () -> bits(8 * 1024));
        // touch a, so b is now the least recently used
        BitSet a = (BitSet) cache.computeIfAbsent(key("a"), () -> bits(8));
        assertEquals(8 * 1024, a.size(), "a is a hit, not a recomputation");
        cache.computeIfAbsent(key("f"), () -> bits(8 * 1024));
        assertEquals(5, cache.size());
        assertEquals(each * 5, cache.totalBytes());
        AtomicInteger recomputed = new AtomicInteger();
        cache.computeIfAbsent(key("b"), () ->
        {
            recomputed.incrementAndGet();
            return bits(8 * 1024);
        });
        assertEquals(1, recomputed.get(), "b was the evicted entry");
        assertEquals(cache.heldBytes(), cache.totalBytes());
        assertEquals(2L, cache.counters().get("evicted.budget"));
    }


    @Test
    void theBudgetNeverEvictsAnInFlightComputation()
    {
        long each = SizeEstimate.of(bits(8 * 1024));
        // a quarter of the budget is exactly one entry, so every entry is storable
        ExpressionResultCache cache = ExpressionResultCache.soft(each * 4);
        Object outer = cache.computeIfAbsent(key("outer"), () ->
        {
            // while "outer" is in flight, five stores overrun the budget: only held entries go
            for (String k : List.of("v", "w", "x", "y", "z"))
            {
                cache.computeIfAbsent(key(k), () -> bits(8 * 1024));
            }
            assertEquals(1L, cache.counters().get("evicted.budget"), "the fifth store evicted");
            return bits(8 * 1024);
        });
        assertSame(outer, cache.computeIfAbsent(key("outer"), () -> bits(8)),
                "the in-flight entry survived the evictions and was published");
        assertEquals(2L, cache.counters().get("evicted.budget"));
        assertTrue(cache.totalBytes() <= each * 4);
        assertEquals(cache.heldBytes(), cache.totalBytes());
    }


    @Test
    void anOversizedEntryIsReturnedUncached()
    {
        BitSet big = bits(8 * 4096); // 64 + 4096 bytes
        ExpressionResultCache cache = ExpressionResultCache.soft(SizeEstimate.of(big) * 4 - 1);
        assertSame(big, cache.computeIfAbsent(key("big"), () -> big));
        assertEquals(0, cache.size(), "over a quarter of the budget: not stored");
        assertEquals(0, cache.totalBytes());
        assertEquals(1L, cache.counters().get("uncached.oversize"));
        BitSet small = bits(64);
        assertSame(small, cache.computeIfAbsent(key("small"), () -> small));
        assertEquals(1, cache.size());
    }


    @Test
    void aZeroBudgetStoresNothingAndRecomputesEveryRequest()
    {
        ExpressionResultCache cache = ExpressionResultCache.soft(0);
        AtomicInteger computations = new AtomicInteger();
        for (int i = 0; i < 3; i++)
        {
            cache.computeIfAbsent(key("a"), () ->
            {
                computations.incrementAndGet();
                return bits(64);
            });
        }
        assertEquals(3, computations.get());
        assertEquals(0, cache.size());
    }


    /**
     * A cleared soft reference is recomputed on the next request, and after N clear-and-recompute
     * cycles the accounted bytes equal the live slots' bytes (review MED-2). The GC's clearing is
     * driven deterministically (review RB7a L4: the test used to fill the heap to an OOM three
     * times in a shared fork): every other cycle queues the cleared references — the GC's own path,
     * which the next request's expunge drops — and the cycles between leave them for the reader of
     * each key to find cleared.
     */
    @Test
    void clearAndRecomputeCyclesKeepTheAccountingExact()
    {
        ExpressionResultCache cache = ExpressionResultCache.soft(Long.MAX_VALUE / 2);
        AtomicInteger computations = new AtomicInteger();
        for (int cycle = 0; cycle < 4; cycle++)
        {
            for (int k = 0; k < 8; k++)
            {
                int n = k;
                cache.computeIfAbsent(key("k" + n), () ->
                {
                    computations.incrementAndGet();
                    return bits(8 * 1024 * (n + 1));
                });
            }
            assertEquals(8, cache.clearReferences(cycle % 2 == 0));
            for (int k = 0; k < 8; k++)
            {
                int n = k;
                cache.computeIfAbsent(key("k" + n), () ->
                {
                    computations.incrementAndGet();
                    return bits(8 * 1024 * (n + 1));
                });
            }
            assertEquals(cache.heldBytes(), cache.totalBytes(), "cycle " + cycle);
            assertEquals(8, cache.size(), "cycle " + cycle);
        }
        // the first cycle computes 16 (8 stored, 8 recomputed after the clear); each later cycle's
        // first pass hits the 8 the previous cycle stored, its second pass recomputes them
        assertEquals(40, computations.get());
        assertEquals(32L, cache.counters().get("cleared.gc"),
                "every cleared reference was dropped, by the expunge or by its reader");
    }


    /**
     * Review RB7a L9: the caches of one run draw on ONE budget — a store over it evicts the storing
     * cache's own least recently used entries, and a cache returns its bytes when its dataset is
     * done.
     */
    @Test
    void theCachesOfARunShareOneBudget()
    {
        long each = SizeEstimate.of(bits(8 * 1024));
        ExpressionResultCache.Budget budget = new ExpressionResultCache.Budget(each * 4);
        ExpressionResultCache first = ExpressionResultCache.soft(budget);
        ExpressionResultCache second = ExpressionResultCache.soft(budget);
        for (String k : List.of("a", "b", "c"))
        {
            first.computeIfAbsent(key(k), () -> bits(8 * 1024));
        }
        second.computeIfAbsent(key("x"), () -> bits(8 * 1024));
        assertEquals(each * 4, budget.totalBytes(), "four entries over two caches fill it");
        second.computeIfAbsent(key("y"), () -> bits(8 * 1024));
        assertEquals(1, budget.evictions(), "the storing cache evicted its own oldest entry");
        assertEquals(1, second.size());
        assertEquals(3, first.size(), "the other dataset's entries are its own to evict");
        first.release();
        assertEquals(0, first.size());
        assertEquals(each, budget.totalBytes(), "the done dataset's bytes left the budget");
        assertEquals(second.totalBytes(), budget.totalBytes());
    }


    @Test
    void aNegativeBudgetIsRefused()
    {
        assertThrows(IllegalArgumentException.class, () -> ExpressionResultCache.soft(-1));
    }


    @Test
    void theStrongModeIsUnchanged()
    {
        ExpressionResultCache strong = new ExpressionResultCache();
        BitSet first = bits(64);
        assertSame(first, strong.computeIfAbsent(key("a"), () -> first));
        assertSame(first, strong.computeIfAbsent(key("a"), () -> bits(64)));
        assertEquals(1, strong.size());
        assertEquals(0, strong.totalBytes(), "the strong mode accounts nothing");
        assertTrue(strong.counters().isEmpty());
        strong.noteBuiltForm("compacted"); // a no-op
        assertTrue(strong.counters().isEmpty());
        assertNotSame(ExpressionResultCache.soft(0), ExpressionResultCache.soft(0));
    }


    private static void await(CountDownLatch aLatch)
    {
        try
        {
            if (!aLatch.await(10, TimeUnit.SECONDS))
            {
                throw new IllegalStateException("latch not released");
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

}
