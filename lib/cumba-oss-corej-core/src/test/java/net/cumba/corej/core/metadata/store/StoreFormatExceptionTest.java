package net.cumba.corej.core.metadata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * {@link StoreFormatException}'s neutral message: only a store of a STRICTLY newer format is
 * "written by a newer build" — the same boundary as
 * {@link StoreFormatException#writtenByNewerBuild()}; any other mismatch, the equal-version edge
 * included, reads as the re-seed wording (Pack CJ-2 W4).
 */
class StoreFormatExceptionTest
{

    private static final Path STORE = Path.of("store.zip");

    @Test
    void onlyAStrictlyNewerFormatIsANewerBuildsStore()
    {
        assertEquals(
                "metadata store store.zip is format 6; this build reads format 5; it was"
                        + " written by a newer build",
                new StoreFormatException(STORE, 6, 5).describe());
        assertTrue(new StoreFormatException(STORE, 6, 5).writtenByNewerBuild());

        StoreFormatException same = new StoreFormatException(STORE, 5, 5);
        assertEquals("metadata store store.zip is format 5; this build reads format 5; the store"
                + " must be re-seeded", same.describe());
        assertEquals(same.describe(), same.getMessage());
        assertFalse(same.writtenByNewerBuild());

        assertEquals("metadata store store.zip is format 4; this build reads format 5; the store"
                + " must be re-seeded", new StoreFormatException(STORE, 4, 5).describe());
    }
}
