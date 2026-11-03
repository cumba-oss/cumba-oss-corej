package net.cumba.corej.core.metadata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.logging.Level;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.StoredDataStructure;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.StoredVariableSet;
import net.cumba.cdisc.metadata.store.standards.StandardsMetadata;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.datatable.testkit.LoggerCapture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What {@link StoreMetadataProviderFactory#forAdam} announces (Pack CJ-2 W4): a declared product
 * the store cannot serve is an INFO naming the missing key (the run degrades), and a requested ADaM
 * CT package the store lacks is a WARNING naming the package (an empty one is substituted). The
 * store is written by {@link MetadataStoreWriter} directly — our own format, no seed source.
 */
class StoreMetadataProviderFactoryLogTest
{

    private static final String IG10 = "standards/adam/adamig-1-0";

    @TempDir
    private Path temp;

    private StoreMetadataProviderFactory factory() throws IOException
    {
        StoredVariable usubjid = StoredVariable.builder().name("USUBJID")
                .label("Unique Subject Identifier").ordinal("1").core("Req").simpleDatatype("Char")
                .build();
        StoredProduct ig = StoredProduct.builder().key(IG10).name("ADaMIG v1.0").version("1.0")
                .dataStructures(List.of(new StoredDataStructure("ADSL", "ADSL", "1",
                        "SUBJECT LEVEL ANALYSIS DATASET", null,
                        List.of(new StoredVariableSet("Identifier", "Identifier Variables", "1",
                                List.of(usubjid), null)),
                        null)))
                .build();
        Path file = temp.resolve("store.zip");
        new MetadataStoreWriter().addProduct(ig).publishedCtPackages(List.of())
                .productCatalogue(List.of(IG10)).write(file);
        return StoreMetadataProviderFactory.open(file);
    }


    @Test
    void aDeclaredProductTheStoreLacksDegradesTheRunWithAnInfoNamingIt() throws IOException
    {
        StoreMetadataProviderFactory factory = factory();
        try (LoggerCapture log = LoggerCapture.attach(StandardsMetadata.class.getName()))
        {
            assertEquals(Optional.empty(), factory.forAdam("adamig", "7-7",
                    List.of("standards/adam/adamig-7-7"), List.of(), List.of()));
            assertEquals(1, log.records().size(), log.messages().toString());
            assertEquals(Level.INFO, log.records().get(0).getLevel());
            assertEquals(List.of("metadata store has no product for key standards/adam/adamig-7-7"),
                    List.of(log.parametersOf(0)));
        }
    }


    @Test
    void aRequestedCtPackageTheStoreLacksIsAWarningNamingIt() throws IOException
    {
        StoreMetadataProviderFactory factory = factory();
        try (LoggerCapture log = LoggerCapture.attach(StandardsMetadata.class.getName()))
        {
            Optional<MetadataProvider> provider = factory.forAdam("adamig", "1-0", List.of(IG10),
                    List.of("adamct-2000-01-01"), List.of());
            assertTrue(provider.isPresent(), "a missing CT package is substituted, not fatal");
            assertEquals(1, log.records().size(), log.messages().toString());
            assertEquals(Level.WARNING, log.records().get(0).getLevel());
            assertEquals(List.of("adamct-2000-01-01"), List.of(log.parametersOf(0)));
        }
    }
}
