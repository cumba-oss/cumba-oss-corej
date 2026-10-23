package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import net.cumba.corej.core.metadata.store.CorruptStores;
import net.cumba.corej.core.metadata.store.MetadataStoreWriter;
import net.cumba.corej.core.metadata.store.StoreFormatException;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.datatable.testkit.LoggerCapture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Cache P4 — the product catalogue is the unified metadata store's declarable catalogue and nothing
 * else. These tests pin the three dispositions (configured, unconfigured, unreadable) and the
 * deliberate <b>absence of memoisation</b>: the pre-P4 catalogue was memoised process-wide with no
 * invalidation (plan §8), so a re-seeded store was invisible until a JVM restart. A test that
 * re-seeds between two {@code configured()} calls and sees the new content is the guard against
 * that wart returning.
 */
class MetadataProductCatalogueTest
{

    @AfterEach
    void clearStoreProperty()
    {
        System.clearProperty(StoreMetadataProviderFactory.STORE_PROPERTY);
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
        System.setProperty(StoreMetadataProviderFactory.STORE_PROPERTY, store.toString());

        MetadataProductCatalogue c = MetadataProductCatalogue.configured();

        assertEquals(Set.of("standards/sdtmig/3-4", "standards/adam/adamig-1-3"), c.keys());
    }


    @Test
    void aReseededStoreIsPickedUpWithoutARestart(@TempDir Path aTemp) throws IOException
    {
        // ⛔ Plan §8: the pre-P4 catalogue memoised per resolved configuration, so a store
        // re-seeded after first resolution was not re-read until JVM restart. P4 dropped the
        // memoisation with the union; this is the pin that keeps it dropped.
        Path store = writeStore(aTemp.resolve("store.zip"), List.of("standards/sdtmig/3-4"));
        System.setProperty(StoreMetadataProviderFactory.STORE_PROPERTY, store.toString());
        assertEquals(Set.of("standards/sdtmig/3-4"), MetadataProductCatalogue.configured().keys());

        writeStore(store, List.of("standards/sdtmig/3-4", "standards/tig/1-0/adam"));

        assertEquals(Set.of("standards/sdtmig/3-4", "standards/tig/1-0/adam"),
                MetadataProductCatalogue.configured().keys(),
                "a re-seeded store must be re-read on the next resolution");
    }


    @Test
    void noConfiguredStoreYieldsAnEmptyCatalogue()
    {
        // STORE_PROPERTY cleared by the fixture; CDISC_METADATA_STORE is not set in test runs.
        MetadataProductCatalogue c = MetadataProductCatalogue.configured();
        assertEquals(Set.of(), c.keys());
    }


    /** Engine L4: an old-format store yields an empty catalogue that NAMES its cause. */
    @Test
    void anOldFormatStoreContributesNothingButNamesTheFormatProblem(@TempDir Path aTemp)
        throws IOException
    {
        Path old = aTemp.resolve("format-v2.zip");
        try (java.io.InputStream in = getClass()
                .getResourceAsStream("/metadata/store/format-v2.zip"))
        {
            org.junit.jupiter.api.Assertions.assertNotNull(in);
            Files.copy(in, old);
        }
        System.setProperty(StoreMetadataProviderFactory.STORE_PROPERTY, old.toString());

        MetadataProductCatalogue c;
        try (LoggerCapture log = LoggerCapture.attach(MetadataProductCatalogue.class.getName()))
        {
            c = MetadataProductCatalogue.configured();
            StoreFormatException problem = c.storeFormatProblem();
            org.junit.jupiter.api.Assertions.assertNotNull(problem,
                    "the catalogue must say WHY it is empty over an old-format store");
            // the WARNING names the store and both versions, and an OLDER store no direction
            assertFormatWarning(log, old, 2, problem.knownVersion(), "");
        }

        assertEquals(Set.of(), c.keys());
        assertEquals(2, c.storeFormatProblem().foundVersion());
    }


    /** Pack CJ-2 W4: a NEWER store's WARNING names the direction, an older one's does not. */
    @Test
    void aNewerFormatStoreWarnsThatANewerBuildWroteIt(@TempDir Path aTemp) throws IOException
    {
        Path store = writeStore(aTemp.resolve("store.zip"), List.of("standards/sdtmig/3-4"));
        CorruptStores.relabelFormatVersion(store, 99);
        System.setProperty(StoreMetadataProviderFactory.STORE_PROPERTY, store.toString());

        try (LoggerCapture log = LoggerCapture.attach(MetadataProductCatalogue.class.getName()))
        {
            MetadataProductCatalogue c = MetadataProductCatalogue.configured();
            StoreFormatException problem = c.storeFormatProblem();
            org.junit.jupiter.api.Assertions.assertNotNull(problem);
            assertEquals(Set.of(), c.keys());
            assertFormatWarning(log, store, 99, problem.knownVersion(),
                    " (written by a newer build)");
        }
    }


    private static void assertFormatWarning(LoggerCapture aLog, Path aStore, int aFound, int aKnown,
            String aDirection)
    {
        assertEquals(1, aLog.records().size(), aLog.messages().toString());
        LogRecord warning = aLog.records().get(0);
        assertEquals(Level.WARNING, warning.getLevel());
        assertEquals(List.of(aStore, aFound, aKnown, aDirection), List.of(aLog.parametersOf(0)));
    }


    @Test
    void anUnreadableStoreContributesNothing(@TempDir Path aTemp) throws IOException
    {
        Path garbage = aTemp.resolve("store.zip");
        Files.writeString(garbage, "this is not a zip");
        System.setProperty(StoreMetadataProviderFactory.STORE_PROPERTY, garbage.toString());

        MetadataProductCatalogue c;
        try (LoggerCapture log = LoggerCapture.attach(MetadataProductCatalogue.class.getName()))
        {
            c = MetadataProductCatalogue.configured();
            // the WARNING names the store and the cause
            assertEquals(1, log.records().size(), log.messages().toString());
            assertEquals(Level.WARNING, log.records().get(0).getLevel());
            Object[] parameters = log.parametersOf(0);
            assertEquals(garbage, parameters[0]);
            assertTrue(String.valueOf(parameters[1]).contains("Exception"),
                    String.valueOf(parameters[1]));
        }

        assertEquals(Set.of(), c.keys(), "an unreadable store must degrade to an empty catalogue");
        org.junit.jupiter.api.Assertions.assertNull(c.storeFormatProblem(),
                "not a format problem - a garbage file");
    }


    @Test
    void ofExposesKeys()
    {
        MetadataProductCatalogue c = MetadataProductCatalogue.of(Set.of("standards/sdtmig/3-4"));
        assertEquals(Set.of("standards/sdtmig/3-4"), c.keys());
    }

}
