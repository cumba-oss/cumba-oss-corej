package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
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
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try
        {
            Future<Object> owner = pool.submit(() -> cache.computeIfAbsent(key("a"), () ->
            {
                computations.incrementAndGet();
                ownerInside.countDown();
                await(release);
                return result;
            }));
            assertTrue(ownerInside.await(10, TimeUnit.SECONDS));
            Future<Object> waiter = pool.submit(() -> cache.computeIfAbsent(key("a"), () ->
            {
                computations.incrementAndGet();
                return bits(64);
            }));
            // the waiter is blocked on the in-flight slot; let the owner finish
            release.countDown();
            assertSame(result, owner.get(10, TimeUnit.SECONDS));
            assertSame(result, waiter.get(10, TimeUnit.SECONDS), "one computation, one result");
            assertEquals(1, computations.get());
        }
        finally
        {
            pool.shutdownNow();
        }
    }


    @Test
    void anOwnerFailureLetsTheWaiterComputeAndLeavesNoSlot() throws Exception
    {
        BitSet[] local = new BitSet[1];
        Object waited = assertWaiterSurvives(ExpressionResultCache.soft(1 << 20), () ->
        {
            throw new IllegalStateException("the owner's supplier failed");
        }, local);
        assertSame(local[0], waited, "the owner yielded nothing: the waiter computed for itself");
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
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try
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
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (waiterThread[0].getState() != Thread.State.WAITING
                    && System.nanoTime() < deadline)
            {
                Thread.onSpinWait();
            }
            assertEquals(Thread.State.WAITING, waiterThread[0].getState(),
                    "the waiter is blocked on the owner's computation");
            release.countDown();
            java.util.concurrent.ExecutionException failed = assertThrows(
                    java.util.concurrent.ExecutionException.class,
                    () -> owner.get(10, TimeUnit.SECONDS));
            assertTrue(failed.getCause() instanceof IllegalStateException, failed::toString);
            Object waited = waiter.get(10, TimeUnit.SECONDS);
            assertEquals(cache.heldBytes(), cache.totalBytes());
            assertTrue(cache.totalBytes() == 0, "no slot is left behind, nothing is accounted");
            BitSet next = bits(8);
            assertSame(next, cache.computeIfAbsent(key("a"), () -> next),
                    "the next request computes and stores normally");
            return waited;
        }
        finally
        {
            pool.shutdownNow();
        }
    }


    @Test
    void reEntryOnTheComputingThreadComputesUncached()
    {
        ExpressionResultCache cache = ExpressionResultCache.soft(1 << 20);
        BitSet inner = bits(64);
        BitSet outer = bits(128);
        Object result = cache.computeIfAbsent(key("a"), () ->
        {
            assertSame(inner, cache.computeIfAbsent(key("a"), () -> inner),
                    "re-entry computes on the same thread instead of waiting on itself");
            return outer;
        });
        assertSame(outer, result);
        assertSame(outer, cache.computeIfAbsent(key("a"), () -> bits(8)));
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
     * cycles the accounted bytes equal the live slots' bytes (review MED-2). The GC is driven by a
     * memory-pressure allocation loop; the test asserts the accounting whatever the GC did, and the
     * recomputation only when the reference was actually cleared.
     */
    @Test
    void clearAndRecomputeCyclesKeepTheAccountingExact()
    {
        ExpressionResultCache cache = ExpressionResultCache.soft(Long.MAX_VALUE / 2);
        for (int cycle = 0; cycle < 3; cycle++)
        {
            for (int k = 0; k < 8; k++)
            {
                int n = k;
                cache.computeIfAbsent(key("k" + n), () -> bits(8 * 1024 * (n + 1)));
            }
            assertTrue(pressure() > 0);
            for (int k = 0; k < 8; k++)
            {
                int n = k;
                cache.computeIfAbsent(key("k" + n), () -> bits(8 * 1024 * (n + 1)));
            }
            assertEquals(cache.heldBytes(), cache.totalBytes(), "cycle " + cycle);
        }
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
        strong.noteStoredForm("compacted"); // a no-op
        assertTrue(strong.counters().isEmpty());
        assertNotSame(ExpressionResultCache.soft(0), ExpressionResultCache.soft(0));
    }


    /** Allocates until the soft references are likely cleared (bounded: never an OOM here). */
    private static int pressure()
    {
        List<byte[]> hog = new java.util.ArrayList<>();
        int held = 0;
        try
        {
            long free = Runtime.getRuntime().maxMemory();
            for (long allocated = 0; allocated < free * 2; allocated += 1 << 24)
            {
                hog.add(new byte[1 << 24]);
                held = hog.size();
            }
        }
        catch (OutOfMemoryError expected)
        {
            // the point: soft references are cleared before an OOM is thrown
        }
        finally
        {
            held = Math.max(held, hog.size());
            hog.clear();
        }
        return held;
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
