package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import net.cumba.cdisc.metadata.store.MetadataProductCatalogue;
import net.cumba.cdisc.metadata.store.MetadataStoreLocation;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The engine's resolution step over the store's catalogue (PLAN-metadata-store-split D4): the
 * {@code configured()} / {@code configuredFrom} cases of the former engine
 * {@code MetadataProductCatalogueTest}. The catalogue's own dispositions (an old-format, a newer,
 * an unreadable store) are pinned beside {@link MetadataProductCatalogue#open(Path)} in
 * {@code cumba-cdisc-metadata-store}.
 */
class ConfiguredProductCatalogueTest
{

    @AfterEach
    void clearStoreProperty()
    {
        System.clearProperty(MetadataStoreLocation.STORE_PROPERTY);
    }


    private static Path writeStore(Path aTarget, List<String> aCatalogue) throws IOException
    {
        new MetadataStoreWriter().productCatalogue(aCatalogue).publishedCtPackages(List.of())
                .write(aTarget);
        return aTarget;
    }


    @Test
    void theConfiguredCatalogueReadsTheStore(@TempDir Path aTemp) throws IOException
    {
        Path store = writeStore(aTemp.resolve("store.zip"),
                List.of("standards/sdtmig/3-4", "standards/adam/adamig-1-3"));
        System.setProperty(MetadataStoreLocation.STORE_PROPERTY, store.toString());

        MetadataProductCatalogue c = ConfiguredProductCatalogue.configured();

        assertEquals(Set.of("standards/sdtmig/3-4", "standards/adam/adamig-1-3"), c.keys());
    }


    @Test
    void aReseededStoreIsPickedUpWithoutARestart(@TempDir Path aTemp) throws IOException
    {
        // ⛔ Plan §8 of the cache unification: the pre-P4 catalogue memoised per resolved
        // configuration, so a store re-seeded after first resolution was not re-read until JVM
        // restart. This is the pin that keeps the memoisation dropped.
        Path store = writeStore(aTemp.resolve("store.zip"), List.of("standards/sdtmig/3-4"));
        System.setProperty(MetadataStoreLocation.STORE_PROPERTY, store.toString());
        assertEquals(Set.of("standards/sdtmig/3-4"),
                ConfiguredProductCatalogue.configured().keys());

        writeStore(store, List.of("standards/sdtmig/3-4", "standards/tig/1-0/adam"));

        assertEquals(Set.of("standards/sdtmig/3-4", "standards/tig/1-0/adam"),
                ConfiguredProductCatalogue.configured().keys(),
                "a re-seeded store must be re-read on the next resolution");
    }


    @Test
    void noConfiguredStoreYieldsAnEmptyCatalogue()
    {
        // STORE_PROPERTY cleared by the fixture; CDISC_METADATA_STORE is not set in test runs.
        assertEquals(Set.of(), ConfiguredProductCatalogue.configured().keys());
    }


    @Test
    void anExplicitStoreOutranksTheAmbientOne(@TempDir Path aTemp) throws IOException
    {
        Path ambient = writeStore(aTemp.resolve("ambient.zip"), List.of("standards/sdtmig/3-4"));
        Path explicit = writeStore(aTemp.resolve("explicit.zip"),
                List.of("standards/sendig/3-1-1"));
        System.setProperty(MetadataStoreLocation.STORE_PROPERTY, ambient.toString());

        assertEquals(Set.of("standards/sendig/3-1-1"),
                ConfiguredProductCatalogue.configuredFrom(explicit.toString()).keys());
        assertEquals(Set.of("standards/sdtmig/3-4"),
                ConfiguredProductCatalogue.configuredFrom("  ").keys(),
                "a blank explicit store resolves the ambient one");
    }
}
