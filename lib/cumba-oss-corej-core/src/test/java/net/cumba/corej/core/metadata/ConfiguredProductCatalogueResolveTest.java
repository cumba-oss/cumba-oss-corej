package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.cdisc.metadata.store.standards.ProductKeyResolver;
import org.junit.jupiter.api.Test;

/**
 * Phase 1a of {@code plans/done/PLAN-metadata-product-selection.md} — {@code --metadata-products}
 * token resolution by <b>unique-suffix match</b> against the cache's standard keys. Never a
 * dash-split heuristic and never a family table: an ambiguous or absent token errors instead of
 * guessing.
 */
class ConfiguredProductCatalogueResolveTest
{

    @Test
    void resolveAllConfiguredWithNoTokensIsEmpty()
    {
        assertEquals(List.of(), ConfiguredProductCatalogue.resolveAllConfigured(List.of()));
        assertEquals(List.of(),
                ConfiguredProductCatalogue.resolveAllConfigured(List.of(), "x.zip"));
    }


    /**
     * CJ-2 W5 (RETVAL): the one-argument form resolves against the AMBIENT store's catalogue and
     * answers every resolved key, in token order.
     */
    @Test
    void resolveAllConfiguredResolvesAgainstTheAmbientStore(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path aTmp)
        throws java.io.IOException
    {
        java.nio.file.Path ambient = aTmp.resolve("ambient.zip");
        new net.cumba.cdisc.metadata.store.MetadataStoreWriter().publishedCtPackages(List.of())
                .productCatalogue(List.of("standards/sdtmig/3-4", "standards/adam/adamig-1-3"))
                .write(ambient);
        String property = net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_PROPERTY;
        String saved = System.getProperty(property);
        System.setProperty(property, ambient.toString());
        try
        {
            assertEquals(List.of("standards/adam/adamig-1-3", "standards/sdtmig/3-4"),
                    ConfiguredProductCatalogue.resolveAllConfigured(List.of("adamig-1-3", "3-4")));
        }
        finally
        {
            if (saved == null)
            {
                System.clearProperty(property);
            }
            else
            {
                System.setProperty(property, saved);
            }
        }
    }


    /**
     * Review round 2 (M-MP): the run's EXPLICIT store outranks the ambient configuration for token
     * resolution exactly as it does for the run — an ambient old-format store must not veto a token
     * the explicit store resolves, and a short-form token resolves against the explicit store's
     * catalogue.
     */
    @Test
    void anExplicitStoreOutranksTheAmbientOneForResolution(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path aTmp)
        throws java.io.IOException
    {
        java.nio.file.Path ambient = aTmp.resolve("ambient-old.zip");
        new net.cumba.cdisc.metadata.store.MetadataStoreWriter().publishedCtPackages(List.of())
                .productCatalogue(List.of("standards/adam/adamig-1-3")).write(ambient);
        net.cumba.cdisc.metadata.store.CorruptStores.relabelFormatVersion(ambient, 1);
        java.nio.file.Path explicit = aTmp.resolve("explicit.zip");
        new net.cumba.cdisc.metadata.store.MetadataStoreWriter().publishedCtPackages(List.of())
                .productCatalogue(List.of("standards/sdtmig/3-4")).write(explicit);
        String saved = System.getProperty(
                net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_PROPERTY);
        System.setProperty(
                net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_PROPERTY,
                ambient.toString());
        try
        {
            assertEquals(List.of("standards/sdtmig/3-4"), ConfiguredProductCatalogue
                    .resolveAllConfigured(List.of("3-4"), explicit.toString()));
            assertEquals(List.of("standards/sdtmig/3-4"), ConfiguredProductCatalogue
                    .resolveAllConfigured(List.of("sdtmig/3-4"), explicit.toString()));
            // The ambient store alone (old format ⇒ empty catalogue): a short token cannot
            // resolve, which is the trap M-MP closes for callers that have an explicit store.
            assertThrows(IllegalArgumentException.class,
                    () -> ConfiguredProductCatalogue.resolveAllConfigured(List.of("3-4")));
        }
        finally
        {
            if (saved == null)
            {
                System.clearProperty(
                        net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_PROPERTY);
            }
            else
            {
                System.setProperty(
                        net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_PROPERTY,
                        saved);
            }
        }
        assertTrue(ProductKeyResolver.isShortForm("adamig-1-3"));
        assertFalse(ProductKeyResolver.isShortForm("adam/adamig-1-3"));
        assertFalse(ProductKeyResolver.isShortForm("standards/adam/adamig-1-3"));
    }
}
