package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * {@link IdentityWeakCache#getOrBuild}: a MISS sweeps the entries of tables the collector cleared,
 * so the values built for a collected table become unreachable at the next miss — not only at the
 * next {@code valueCount}, which sweeps on its own.
 */
class IdentityWeakCacheSweepTest
{

    /** The table and the value built for it, both reachable from the cache alone afterwards. */
    private record Probes(WeakReference<IDataTable> table, WeakReference<Object> value)
    {
    }

    private static Probes populate(IdentityWeakCache<String, Object> aCache)
    {
        IDataTable t = RealTables.of("AE").str("USUBJID", "P1").build();
        try
        {
            Object value = aCache.getOrBuild(t, "k", _ -> new Object());
            return new Probes(new WeakReference<>(t), new WeakReference<>(value));
        }
        finally
        {
            Reference.reachabilityFence(t);
        }
    }


    @Test
    // GC is the subject: the test waits for the collector to clear the weak references
    @SuppressWarnings("PMD.DoNotCallGarbageCollectionExplicitly")
    void aMissSweepsACollectedTablesEntries() throws InterruptedException
    {
        IdentityWeakCache<String, Object> cache = new IdentityWeakCache<>();
        Probes probes = populate(cache);
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (probes.table().get() != null && System.nanoTime() < deadline)
        {
            System.gc();
            Thread.sleep(10);
        }
        assertNull(probes.table().get(), "premise: nothing but the cache refers to the table");
        IDataTable other = RealTables.of("DM").str("USUBJID", "P1").build();
        try
        {
            Object built = cache.getOrBuild(other, "k", _ -> "dm");
            assertEquals("dm", built);
            // bounded well inside a mutation run's timeout: once swept, one collection clears it
            for (int i = 0; i < 50 && probes.value().get() != null; i++)
            {
                System.gc();
                Thread.sleep(10);
            }
            assertNull(probes.value().get(), "the miss dropped the collected table's values");
        }
        finally
        {
            Reference.reachabilityFence(other);
        }
    }
}
