package net.cumba.corej.core.metadata.store.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.cumba.corej.core.metadata.pickle.LocalPickleSource;
import net.cumba.corej.core.metadata.store.MetadataStore;
import net.cumba.corej.core.metadata.store.StoreProvenance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A pickle seed from a local directory over the miniature corpus (CJ-2 W6 lane V, NULL rows of
 * {@code PickleStoreSeeder.seed} and {@code SeedRun.report}): a source without provenance is
 * recorded under its directory, and the errata entries whose product the source does not hold are
 * reported as unreached.
 */
class PickleSeedReportReachTest
{

    @TempDir
    private Path temp;

    @Test
    void aLocalSourceIsRecordedUnderItsDirectoryAndUnreachedErrataAreReported() throws IOException
    {
        Path pickleDir = Files.createDirectories(temp.resolve("pickles"));
        SeedFixtures.writePickleDir(pickleDir);
        Path target = temp.resolve("store").resolve("metadata-cache.zip");

        StoreSeedReport report = new PickleStoreSeeder(new LocalPickleSource(pickleDir))
                .seed(StoreSeedOptions.of(target).withFetchedAt("2026-10-23T00:00:00Z"));

        try (MetadataStore store = MetadataStore.open(target))
        {
            List<StoreProvenance> pickle = store.manifest().provenance().stream()
                    .filter(p -> PickleStoreSeeder.PROVENANCE_SOURCE.equals(p.source())).toList();
            assertEquals(List.of(new StoreProvenance(PickleStoreSeeder.PROVENANCE_SOURCE,
                    pickleDir.toString(), "2026-10-23T00:00:00Z")), pickle);
        }
        List<String> unreached = report.errataUnreached();
        assertFalse(unreached.isEmpty(),
                "the miniature source holds few of the register's products");
        assertTrue(unreached.stream().allMatch(u -> u.endsWith(" not in this source")),
                unreached.toString());
    }
}
