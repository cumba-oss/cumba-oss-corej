package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.concurrent.atomic.AtomicInteger;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.impl.merge.KeyMatchIndex;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W6 (NC-METHOD): {@link JoinCache.SharedIndexCache#getOrBuildPointerIndex} — the pointer
 * index {@code referenced_record_count} shares across a run is built once per (table, key shape)
 * and handed back, never {@code null}; another shape is another index.
 */
class JoinCachePointerIndexTest
{

    @Test
    void aPointerIndexIsBuiltOncePerTableAndShape()
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1", "S2").str("AESEQ", "1", "2")
                .build();
        JoinCache.SharedIndexCache cache = new JoinCache.SharedIndexCache();
        AtomicInteger builds = new AtomicInteger();
        java.util.function.Function<IDataTable, KeyMatchIndex> build = t ->
        {
            builds.incrementAndGet();
            return ReferencedRecordCount.index(t, 1, false, new int[]
            {
                    0
            }, 16);
        };
        KeyMatchIndex first = cache.getOrBuildPointerIndex(ae, "shape-a", build);
        assertNotNull(first);
        assertSame(first, cache.getOrBuildPointerIndex(ae, "shape-a", build));
        assertEquals(1, builds.get(), "built once for the run");
        KeyMatchIndex other = cache.getOrBuildPointerIndex(ae, "shape-b", build);
        assertNotNull(other);
        assertNotSame(first, other);
        assertEquals(2, builds.get());
    }
}
