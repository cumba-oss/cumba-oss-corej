package net.cumba.corej.core.metadata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import net.cumba.cdisc.metadata.store.MetadataStoreFixtures;
import net.cumba.corej.core.metadata.CdiscLibraryMetadataLibrary;
import net.cumba.corej.core.metadata.MetadataKeys;
import org.junit.jupiter.api.Test;

/**
 * A stored codelist's synonyms become its {@link MetadataKeys#CODELIST_SYNONYMS} meta value; a
 * codelist that publishes none carries none (CJ-2 W6 lane V, NULL row of
 * {@code CdiscLibraryMetadataLibrary.buildCodelist}).
 *
 * <p>
 * ⚠ {@code StoreCodelistSynonymsTest} asserts the same meta value, but on a library built in its
 * static initialiser — run once, before Pitest swaps a mutant in, so a mutated
 * {@code buildCodelist} is never executed by it. This test builds the library in the test method.
 * </p>
 */
class StoreCodelistSynonymsMetaTest
{

    @Test
    void theCodelistsOwnSynonymsAreItsMetaValueAndAbsentWhenUnpublished()
    {
        CdiscLibraryMetadataLibrary library = CdiscLibraryMetadataLibrary.fromStoredSdtm("sdtmig",
                "3-4", MetadataStoreFixtures.igProduct(),
                List.of(MetadataStoreFixtures.sdtmPackage1(), MetadataStoreFixtures.qsftPackage()),
                List.of());

        assertEquals(Optional.of(List.of("Yes No")), library.getCodelist("NY").orElseThrow()
                .getMetaValue(MetadataKeys.CODELIST_SYNONYMS));
        assertEquals(Optional.empty(), library.getCodelist("YESONLY").orElseThrow()
                .getMetaValue(MetadataKeys.CODELIST_SYNONYMS), "YESONLY publishes no synonyms");
    }
}
