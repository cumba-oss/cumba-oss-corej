package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Optional;
import net.cumba.cdisc.library.api.client.CdiscLibraryClient;
import net.cumba.web.api.cache.ApiCache;
import net.cumba.web.api.cache.GzipFileApiCache;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Tests for {@link CoreLibraryAccess} and {@link CoreLibraryAccessImpl}. Uses Mockito to drive the
 * wrapped {@link CdiscLibraryClient} via the visible-for-testing
 * {@link CoreLibraryAccessImpl#forTesting(CdiscLibraryClient)} factory.
 *
 * <p>
 * Some tests skip when the {@code CDISC_API_KEY} environment variable is set on the developer's
 * machine: the env var bypasses the sysprop, which would defeat the "no key configured → empty"
 * assertion. In CI the env is unset and the tests run.
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class CoreLibraryAccessTest
{

    private static final String SP_KEY = CdiscLibraryClient.SP_CDISC_API_KEY;

    private String savedSysprop;

    @BeforeEach
    void saveSysprop()
    {
        savedSysprop = System.getProperty(SP_KEY);
        System.clearProperty(SP_KEY);
    }


    @AfterEach
    void restoreSysprop()
    {
        if (savedSysprop != null)
        {
            System.setProperty(SP_KEY, savedSysprop);
        }
        else
        {
            System.clearProperty(SP_KEY);
        }
    }

    // --------------------------------------------------------------------
    // openIfConfigured / open
    // --------------------------------------------------------------------


    @Test
    void openIfConfigured_returnsEmptyWhenNoKey()
    {
        Assumptions.assumeTrue(
                System.getenv(CdiscLibraryClient.ENV_CDISC_API_KEY) == null
                        || System.getenv(CdiscLibraryClient.ENV_CDISC_API_KEY).isBlank(),
                "Test requires CDISC_API_KEY env var to be unset");
        // Sysprop already cleared in @BeforeEach.
        assertEquals(Optional.empty(), CoreLibraryAccess.openIfConfigured());
    }


    @Test
    void openIfConfigured_returnsPresentWhenSyspropSet()
    {
        System.setProperty(SP_KEY, "test-key-abc");
        Optional<CoreLibraryAccess> access = CoreLibraryAccess.openIfConfigured();
        assertTrue(access.isPresent());
    }


    @Test
    void open_nullBaseUrlFallsBackToDefault()
    {
        CoreLibraryAccess access = CoreLibraryAccess.open("k", null, null);
        // baseUrl() is the AbstractApiClient instance accessor and strips trailing slash.
        String expected = CdiscLibraryClient.DEFAULT_BASE_URL.endsWith("/")
                ? CdiscLibraryClient.DEFAULT_BASE_URL.substring(0,
                        CdiscLibraryClient.DEFAULT_BASE_URL.length() - 1)
                : CdiscLibraryClient.DEFAULT_BASE_URL;
        assertEquals(expected, ((CoreLibraryAccessImpl) access).client().baseUrl());
    }


    @Test
    void open_explicitBaseUrlIsKept()
    {
        CoreLibraryAccess access = CoreLibraryAccess.open("k", "https://example.test/api/", null);
        // baseUrl() strips trailing slash.
        assertEquals("https://example.test/api",
                ((CoreLibraryAccessImpl) access).client().baseUrl());
    }


    /**
     * A null or blank key opens anonymous access (the {@code "dummy"} key): the client builder
     * refuses both a null and a blank key, so without the substitution neither would open. An
     * explicit cache directory keeps the test off the developer's configured cache.
     */
    @Test
    void open_nullOrBlankKeyOpensAnonymousAccess(@TempDir Path cacheDir)
    {
        CoreLibraryAccess anonymous = CoreLibraryAccess.open(null, "https://example.test/api",
                cacheDir);
        assertEquals("https://example.test/api",
                ((CoreLibraryAccessImpl) anonymous).client().baseUrl());
        CoreLibraryAccess blank = CoreLibraryAccess.open("   ", "https://example.test/api",
                cacheDir);
        assertEquals("https://example.test/api",
                ((CoreLibraryAccessImpl) blank).client().baseUrl());
    }


    @Test
    void open_explicitCacheDirIsAccepted(@TempDir Path cacheDir)
    {
        assertNotNull(CoreLibraryAccess.open("k", null, cacheDir));
    }


    /**
     * {@code resolveCache}: with no cache directory the client gets the configured default cache
     * ({@link CdiscLibraryClient#getCache()}, here pointed at a temp directory through its system
     * property) — a gzip file cache over that directory, not the no-op cache an absent cache leaves
     * the builder with. Nothing is fetched: the probe entry is written and read back.
     */
    @Test
    void open_nullCacheDirUsesTheConfiguredDefaultCache(@TempDir Path cacheDir) throws IOException
    {
        Assumptions.assumeTrue(
                System.getenv(CdiscLibraryClient.ENV_CDISC_API_CACHE) == null
                        || System.getenv(CdiscLibraryClient.ENV_CDISC_API_CACHE).isBlank(),
                "Test requires CDISC_API_CACHE env var to be unset");
        String saved = System.getProperty(CdiscLibraryClient.SP_CDISC_API_CACHE);
        System.setProperty(CdiscLibraryClient.SP_CDISC_API_CACHE, cacheDir.toString());
        try
        {
            CoreLibraryAccess access = CoreLibraryAccess.open("k", null, null);
            ApiCache cache = ((CoreLibraryAccessImpl) access).client().cache();
            assertInstanceOf(GzipFileApiCache.class, cache);
            byte[] probe = "probe".getBytes(StandardCharsets.UTF_8);
            cache.write("probe/entry", probe);
            assertArrayEquals(probe,
                    new GzipFileApiCache(cacheDir, ".json").read("probe/entry").orElseThrow(),
                    "the default cache must live in the configured directory");
        }
        finally
        {
            if (saved != null)
            {
                System.setProperty(CdiscLibraryClient.SP_CDISC_API_CACHE, saved);
            }
            else
            {
                System.clearProperty(CdiscLibraryClient.SP_CDISC_API_CACHE);
            }
        }
    }

    // --------------------------------------------------------------------
    // forTesting + client()
    // --------------------------------------------------------------------


    @Test
    void forTesting_wrapsMockAndExposesItViaClient()
    {
        CdiscLibraryClient mockClient = mock(CdiscLibraryClient.class);
        CoreLibraryAccess access = CoreLibraryAccessImpl.forTesting(mockClient);
        assertSame(mockClient, ((CoreLibraryAccessImpl) access).client());
    }
}
