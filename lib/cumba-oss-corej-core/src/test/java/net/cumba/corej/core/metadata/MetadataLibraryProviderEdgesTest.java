package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.CdashPlacement;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * {@link MetadataLibraryProvider} edges its tests leave open: the ADaM-only accessors answer
 * {@code null} (SKIP) without an ADaM product, and a placed read of a provider with no CDASH IG is
 * the unplaced read.
 */
class MetadataLibraryProviderEdgesTest
{

    private static IMetadataLibrary library()
    {
        return TestMetadataFixtures.lib("study").meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4")
                .table(TestMetadataFixtures.table("AE").label("Adverse Events").className("Events")
                        .column(TestMetadataFixtures.column("STUDYID", 0, DataValueType.STRING)
                                .label("Study Identifier").core("Req").role("Identifier").build())
                        .build())
                .build();
    }


    /**
     * Without an ADaM product the structure-keyed Expected list is {@code null}: the read SKIPs.
     */
    @Test
    void theStructureKeyedExpectedListIsNullWithoutAnAdamProduct()
    {
        assertNull(new MetadataLibraryProvider(library())
                .getExpectedVariablesForStructure("SUBJECT LEVEL ANALYSIS DATASET", List.of()));
    }


    /** DS-D14: with no CDASH IG nothing is placed, so the placed read IS the unplaced read. */
    @Test
    void aPlacedVariableReadWithoutACdashIgIsTheUnplacedRead()
    {
        MetadataLibraryProvider provider = new MetadataLibraryProvider(library());
        Map<String, String> unplaced = provider.getVariableMetadata("AE", "STUDYID");
        assertFalse(unplaced.isEmpty(), "premise: the library answers");
        assertEquals(unplaced,
                provider.getVariableMetadata("AE", "STUDYID", CdashPlacement.undeclared("AE")));
    }
}
