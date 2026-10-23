package net.cumba.corej.core.metadata.store.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * {@link StoreSeedOptions#withFetchedAt} — the stamp every seeding client (CLI, REST, rule editor,
 * the data browser's seed service) sets before a run — replaces only the timestamp (CJ-2 W6 lane V,
 * NC-METHOD: live API called only from other repositories).
 */
class StoreSeedOptionsTest
{

    @Test
    void withFetchedAtReplacesOnlyTheTimestamp()
    {
        Path target = Path.of("store.zip");
        StoreSeedOptions stamped = StoreSeedOptions.of(target).withRefresh(true)
                .withFetchedAt("2026-10-23T12:00:00Z");

        assertEquals("2026-10-23T12:00:00Z", stamped.fetchedAt());
        assertEquals(target, stamped.target());
        assertTrue(stamped.refresh());
        assertNull(stamped.provenanceOverride());
        assertEquals("", StoreSeedOptions.of(target).fetchedAt(), "the unstamped default");
    }
}
