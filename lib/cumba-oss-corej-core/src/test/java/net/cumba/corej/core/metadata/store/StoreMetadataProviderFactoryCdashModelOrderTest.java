package net.cumba.corej.core.metadata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredDomain;
import net.cumba.cdisc.metadata.store.StoredField;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.corej.core.exec.CdashModel;
import net.cumba.corej.core.exec.MetadataProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * G-513 (EP-D1): the CDASH Model a CDASH run binds lists each class's fields in the Model's ORDINAL
 * order, whatever order the store keeps them in — an ordinal is read stripped, and a field without
 * one or with an unparsable one sorts last, in stored order. Also the factory's product gate
 * ({@link StoreMetadataProviderFactory#servesProduct}).
 */
class StoreMetadataProviderFactoryCdashModelOrderTest
{

    private static final String SDTMCT = "sdtmct-2023-06-30";

    @TempDir
    Path tempDir;

    private static StoredField field(String aName, String aOrdinal)
    {
        return StoredField.builder().name(aName).label(aName).ordinal(aOrdinal).core("HR")
                .simpleDatatype("Char").build();
    }


    private Path store() throws IOException
    {
        StoredDomain ae = new StoredDomain("AE", "Adverse Events", "1", null,
                List.of(field("STUDYID", "1"), field("AETERM", "2")));
        StoredProduct ig = StoredProduct
                .builder().key("standards/cdashig/2-3").name("CDASHIG v2.3").version("2-3")
                .modelHref("/mdr/cdash/1-3").classes(List.of(new StoredClass("Events", "Events",
                        "2", List.of(), List.of(), null, List.of(ae), List.of(), List.of())))
                .build();
        // stored out of ordinal order: 3, 1, none, unparsable, " 2 " (spaced)
        List<StoredField> events = List.of(field("--DECOD", "3"), field("--YN", "1"),
                field("--NOORD", null), field("--BADORD", "x"), field("--TERM", " 2 "));
        StoredProduct model = StoredProduct.builder().key("models/cdash/1-3")
                .name("CDASH Model v1.3").version("1-3").classes(List.of(new StoredClass("Events",
                        "Events", "1", List.of(), List.of(), null, List.of(), List.of(), events)))
                .build();
        Path file = tempDir.resolve("store.zip");
        new MetadataStoreWriter().addProduct(ig).addProduct(model)
                .addCtPackage(new StoredCtPackage(SDTMCT, List.of()))
                .publishedCtPackages(List.of(SDTMCT))
                .productCatalogue(List.of("standards/cdashig/2-3", "models/cdash/1-3")).write(file);
        return file;
    }


    @Test
    void theModelsFieldsAreInOrdinalOrderUnorderedOnesLast() throws IOException
    {
        StoreMetadataProviderFactory factory = StoreMetadataProviderFactory.open(store());
        MetadataProvider cdash = factory.forCdash("cdashig", "2-3", List.of(), List.of(SDTMCT))
                .orElseThrow();
        CdashModel model = cdash.cdashModel();
        assertTrue(model.isBound(), String.valueOf(model.unavailableReason()));
        assertEquals(List.of("YN", "TERM", "DECOD", "NOORD", "BADORD"), model.roots("Events"));
    }


    @Test
    void theFactoryServesExactlyTheProductsItHolds() throws IOException
    {
        StoreMetadataProviderFactory factory = StoreMetadataProviderFactory.open(store());
        assertTrue(factory.servesProduct("standards/cdashig/2-3"));
        assertFalse(factory.servesProduct("standards/sdtmig/3-4"));
    }
}
