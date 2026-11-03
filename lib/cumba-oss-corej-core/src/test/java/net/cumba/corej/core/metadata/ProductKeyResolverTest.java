package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.cumba.cdisc.metadata.store.MetadataProductCatalogue;
import net.cumba.corej.core.metadata.ProductKeyResolver.Result;
import org.junit.jupiter.api.Test;

/**
 * Phase 1a of {@code plans/done/PLAN-metadata-product-selection.md} — {@code --metadata-products}
 * token resolution by <b>unique-suffix match</b> against the cache's standard keys. Never a
 * dash-split heuristic and never a family table: an ambiguous or absent token errors instead of
 * guessing.
 */
class ProductKeyResolverTest
{

    /** A realistic key set covering all three published shapes (§2.5 of the plan). */
    private static final Set<String> KEYS = new LinkedHashSet<>(List.of(//
            "standards/sdtmig/3-4", //
            "standards/sdtmig/3-3", //
            "standards/adam/adamig-1-3", //
            "standards/adam/adam-occds-1-1", //
            "standards/tig/1-0/sdtm", //
            "standards/tig/1-0/adam"));

    private static String resolved(String token, Set<String> keys)
    {
        Result r = ProductKeyResolver.resolve(token, keys);
        assertInstanceOf(Result.Resolved.class, r, () -> token + " -> " + r);
        return ((Result.Resolved) r).cacheKey();
    }


    @Test
    void fullKeyResolvesVerbatim()
    {
        assertEquals("standards/adam/adamig-1-3", resolved("adam/adamig-1-3", KEYS));
        assertEquals("standards/tig/1-0/sdtm", resolved("tig/1-0/sdtm", KEYS));
    }


    @Test
    void standardsPrefixIsTolerated()
    {
        assertEquals("standards/adam/adamig-1-3", resolved("standards/adam/adamig-1-3", KEYS));
    }


    @Test
    void bareProductIdResolvesWhenUnique()
    {
        assertEquals("standards/adam/adamig-1-3", resolved("adamig-1-3", KEYS));
        assertEquals("standards/adam/adam-occds-1-1", resolved("adam-occds-1-1", KEYS));
        assertEquals("standards/sdtmig/3-4", resolved("sdtmig/3-4", KEYS));
    }


    @Test
    void dottedVersionIsDashNormalised()
    {
        assertEquals("standards/adam/adamig-1-3", resolved("adamig-1.3", KEYS));
    }


    @Test
    void caseAndWhitespaceAreNormalised()
    {
        assertEquals("standards/adam/adamig-1-3", resolved("  ADAMIG-1-3 ", KEYS));
    }


    @Test
    void ambiguousSuffixIsAnErrorListingTheMatches()
    {
        // Two keys end in /x-1-0 — a bare "x-1-0" must not guess between them.
        Set<String> keys = new LinkedHashSet<>(
                List.of("standards/adam/x-1-0", "standards/sendig/x-1-0"));
        Result r = ProductKeyResolver.resolve("x-1-0", keys);
        Result.Ambiguous a = assertInstanceOf(Result.Ambiguous.class, r);
        assertEquals(List.of("standards/adam/x-1-0", "standards/sendig/x-1-0"), a.matches());
    }


    @Test
    void absentTokenListsCandidates()
    {
        Result r = ProductKeyResolver.resolve("adamig-9-9", KEYS);
        Result.NotFound nf = assertInstanceOf(Result.NotFound.class, r);
        assertEquals("adamig-9-9", nf.token());
        assertTrue(nf.candidates().contains("standards/adam/adamig-1-3"),
                () -> "candidates should include the near-miss: " + nf.candidates());
    }


    @Test
    void emptyKeySetAcceptsFullFormOnly()
    {
        // No cache configured: full-key form passes verbatim, a bare suffix is refused.
        assertEquals("standards/adam/adamig-1-3", resolved("adam/adamig-1-3", Set.of()));
        Result bare = ProductKeyResolver.resolve("adamig-1-3", Set.of());
        assertInstanceOf(Result.NotFound.class, bare);
    }


    /**
     * CJ-2 W7 (lane F): the full-key test is "contains a {@code /}" (class javadoc), wherever the
     * slash stands — a leading one included: with no catalogue the token is taken verbatim, and it
     * is no short form.
     */
    @Test
    void aSlashInFirstPositionMakesAFullKeyToo()
    {
        assertEquals("standards//adamig-1-3", resolved("/adamig-1-3", Set.of()));
        assertFalse(ProductKeyResolver.isShortForm("/adamig-1-3"));
    }


    @Test
    void blankTokenIsNotFound()
    {
        assertInstanceOf(Result.NotFound.class, ProductKeyResolver.resolve("  ", KEYS));
    }


    @Test
    void resolveAllPreservesOrderAndDeduplicates()
    {
        List<String> out = ProductKeyResolver.resolveAll(
                List.of("adam-occds-1-1", "adamig-1.3", "adam/adam-occds-1-1"),
                MetadataProductCatalogue.of(KEYS));
        assertEquals(List.of("standards/adam/adam-occds-1-1", "standards/adam/adamig-1-3"), out);
    }


    @Test
    void resolveAllReportsEveryFailureAtOnce()
    {
        Set<String> keys = new LinkedHashSet<>(
                List.of("standards/adam/x-1-0", "standards/sendig/x-1-0"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ProductKeyResolver.resolveAll(List.of("nope-1", "x-1-0", "nope-2"),
                        MetadataProductCatalogue.of(keys)));
        // All three bad tokens are named in the single message.
        assertTrue(e.getMessage().contains("nope-1"), e.getMessage());
        assertTrue(e.getMessage().contains("x-1-0"), e.getMessage());
        assertTrue(e.getMessage().contains("nope-2"), e.getMessage());
    }


    @Test
    void resolveAllWithNoCacheNamesTheMissingStoreReason()
    {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ProductKeyResolver.resolveAll(List.of("adamig-1-3"),
                        MetadataProductCatalogue.of(Set.of())));
        assertTrue(e.getMessage().contains("no unified metadata store"), e.getMessage());
    }


    @Test
    void resolveAllConfiguredWithNoTokensIsEmpty()
    {
        assertEquals(List.of(), ProductKeyResolver.resolveAllConfigured(List.of()));
        assertEquals(List.of(), ProductKeyResolver.resolveAllConfigured(List.of(), "x.zip"));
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
                    ProductKeyResolver.resolveAllConfigured(List.of("adamig-1-3", "3-4")));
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
            assertEquals(List.of("standards/sdtmig/3-4"),
                    ProductKeyResolver.resolveAllConfigured(List.of("3-4"), explicit.toString()));
            assertEquals(List.of("standards/sdtmig/3-4"), ProductKeyResolver
                    .resolveAllConfigured(List.of("sdtmig/3-4"), explicit.toString()));
            // The ambient store alone (old format ⇒ empty catalogue): a short token cannot
            // resolve, which is the trap M-MP closes for callers that have an explicit store.
            assertThrows(IllegalArgumentException.class,
                    () -> ProductKeyResolver.resolveAllConfigured(List.of("3-4")));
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

    // ------------------------------------------------------------------
    // Phase 7b — source-agnostic catalogue resolution
    // ------------------------------------------------------------------


    @Test
    void anEmptyCatalogueAcceptsFullFormOnly()
    {
        // No source available at all: full-form tokens pass verbatim, bare suffixes error with
        // the no-catalogue reason.
        MetadataProductCatalogue none = MetadataProductCatalogue.of(Set.of());
        assertEquals(List.of("standards/adam/adamig-1-3"),
                ProductKeyResolver.resolveAll(List.of("adam/adamig-1-3"), none));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ProductKeyResolver.resolveAll(List.of("adamig-1-3"), none));
        assertTrue(e.getMessage().contains("no product catalogue"), e.getMessage());
    }


    @Test
    void aStoreCatalogueResolvesABareToken()
    {
        MetadataProductCatalogue store = MetadataProductCatalogue.of(KEYS);
        assertEquals(List.of("standards/adam/adamig-1-3"),
                ProductKeyResolver.resolveAll(List.of("adamig-1-3"), store));
    }


    @Test
    void aTigTokenAgainstAStoreWithoutTigFailsWithTheSeedingReason()
    {
        // TIG enters the store only via pickle seeding; a store seeded from the API alone lacks
        // it. The failure must state that reason, not present a mysterious not-found.
        MetadataProductCatalogue apiSeeded = MetadataProductCatalogue
                .of(Set.of("standards/sdtmig/3-4"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ProductKeyResolver.resolveAll(List.of("tig/1-0/adam"), apiSeeded));
        assertTrue(e.getMessage().contains("TIG"), e.getMessage());
        assertTrue(e.getMessage().contains("pickle"), e.getMessage());
    }
}
