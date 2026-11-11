package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import net.cumba.cdisc.metadata.store.MetadataStoreFixtures;
import net.cumba.cdisc.metadata.store.StoredDataStructure;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.StoredVariableSet;
import net.cumba.cdisc.metadata.store.standards.DatasetClassLadder;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-engine-tig-standard-runs} X-40 — the dataset-class ladder of a TIG provider decides
 * by its leg's family ({@code TigLegs.familyOf}), not by the standard name {@code tig}: on the ADaM
 * leg a dataset with no structure indicators reaches the {@code ADAM OTHER} tier, exactly as on an
 * ADaMIG provider. Before P2 the ladder's family was {@code DatasetClassLadder.familyOf("tig")} =
 * {@code null}, so the tier ({@code "adam".equals(family)}) could never fire for TIG.
 */
class MetadataLibraryProviderTigLegFamilyTest
{

    private static final String TIG_ADAM = "standards/tig/1-0/adam";

    @TempDir
    Path dir;

    private StoreMetadataProviderFactory factory() throws IOException
    {
        StoredVariable usubjid = StoredVariable.builder().name("USUBJID").ordinal("1").core("Req")
                .simpleDatatype("Char").build();
        StoredProduct tigAdam = StoredProduct
                .builder().key(TIG_ADAM).name(
                        "ADaM for TIG v1.0")
                .version("1-0")
                .dataStructures(List.of(new StoredDataStructure("ADSL",
                        "Subject-Level Analysis Dataset", "1", "SUBJECT LEVEL ANALYSIS DATASET",
                        null, List.of(new StoredVariableSet("Identifier", "Identifier", "1",
                                List.of(usubjid), null)),
                        null)))
                .build();
        Path file = dir.resolve("store.zip");
        MetadataStoreFixtures.populatedWriter().addProduct(tigAdam).write(file);
        return StoreMetadataProviderFactory.open(file);
    }


    @Test
    void theAdamLegReachesTheAdamOtherTier_asAnAdamigProviderDoes() throws IOException
    {
        StoreMetadataProviderFactory factory = factory();
        MetadataProvider tig = factory
                .forAdam("tig", "1-0/adam", List.of(TIG_ADAM), List.of(), List.of()).orElseThrow();
        MetadataProvider adamig = factory.forAdam("adamig", "1-3",
                List.of(MetadataStoreFixtures.ADAM_KEY), List.of(), List.of()).orElseThrow();
        // a dataset carrying no ADaM structure indicator (no USUBJID / PARAMCD / …)
        Set<String> columns = Set.of("STUDYID", "XVAL");

        assertEquals(DatasetClassLadder.CLASS_ADAM_OTHER,
                adamig.getDatasetClass("ADXX", "ADXX", columns), "the ADaMIG reference answer");
        assertEquals(DatasetClassLadder.CLASS_ADAM_OTHER,
                tig.getDatasetClass("ADXX", "ADXX", columns),
                "the TIG ADaM leg reads as the adam family (red before P2: null family)");
    }


    @Test
    void aTigProviderWithoutALegHasNoFamily_failClosed() throws IOException
    {
        // the bare run version 1-0 names no leg: no family, so no ADAM OTHER guess
        MetadataProvider bare = factory()
                .forAdam("tig", "1-0", List.of(TIG_ADAM), List.of(), List.of()).orElseThrow();
        assertNull(bare.getDatasetClass("ADXX", "ADXX", Set.of("STUDYID", "XVAL")));
    }
}
