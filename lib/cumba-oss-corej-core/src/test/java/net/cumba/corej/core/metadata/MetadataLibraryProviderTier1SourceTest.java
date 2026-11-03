package net.cumba.corej.core.metadata;

import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import net.cumba.cdisc.metadata.store.standards.Answer;
import net.cumba.cdisc.metadata.store.standards.Provenance;
import net.cumba.cdisc.metadata.store.standards.Provenance.Source;
import net.cumba.cdisc.metadata.store.standards.Provenance.Tier;
import net.cumba.cdisc.metadata.store.standards.StoreStandardsView;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * The class ladder's tier-1 provenance as {@link MetadataLibraryProvider} tags it (review R1 L1):
 * {@code STORE} when the library declaring the class is the store's IG view
 * ({@link MetadataLibraryProvider#overStore}), {@code DECLARED} on the Define-XML / study paths.
 * The class itself is the same on every path, and so is what {@code getDatasetClass} answers.
 */
class MetadataLibraryProviderTier1SourceTest
{

    private static IMetadataLibrary library()
    {
        return lib("ig")
                .table(table("AE").className("EVENTS")
                        .column(column("AETERM", 0, DataValueType.STRING).build()).build())
                .table(table("XX").column(column("DOMAIN", 0, DataValueType.STRING).build())
                        .column(column("XXTERM", 1, DataValueType.STRING).build()).build())
                .build();
    }


    private static StoreStandardsView view()
    {
        return new StoreStandardsView("sdtmig", "3-4", null, null, List.of(), null, null, null);
    }


    @Test
    void overTheStoresIgViewTierOneIsTheStore()
    {
        MetadataLibraryProvider provider = MetadataLibraryProvider.overStore(library(), view());
        assertEquals(Answer.of("EVENTS", Provenance.of(Tier.STUDY_LIBRARY, Source.STORE)),
                provider.datasetClassAnswer("AE", "AE", null));
        assertEquals("EVENTS", provider.getDatasetClass("AE", "AE", null));
    }


    @Test
    void onTheDefineAndStudyPathsTierOneIsDeclared()
    {
        Answer<?> declared = Answer.of("EVENTS",
                Provenance.of(Tier.STUDY_LIBRARY, Source.DECLARED));
        assertEquals(declared,
                MetadataLibraryProvider.forDefine(library()).datasetClassAnswer("AE", "AE", null));
        assertEquals(declared,
                new MetadataLibraryProvider(library()).datasetClassAnswer("AE", "AE", Set.of()));
        assertEquals(declared,
                MetadataLibraryProvider.degraded(library(), new IllegalStateException("probe"))
                        .datasetClassAnswer("AE", "AE", null));
    }


    /**
     * The sniffer reads the dataset's own columns when supplied, else the library table's — built
     * only once the earlier tiers missed.
     */
    @Test
    void theSnifferReadsTheSuppliedColumnsElseTheLibraryTables()
    {
        MetadataLibraryProvider provider = MetadataLibraryProvider.forDefine(library());
        assertEquals(Answer.of("EVENTS", Provenance.of(Tier.SNIFFED, Source.HEAD)),
                provider.datasetClassAnswer("XX", "XX", null), "the library table's columns");
        assertEquals(Answer.of("EVENTS", Provenance.of(Tier.SNIFFED, Source.HEAD)),
                provider.datasetClassAnswer("YY", "YY", Set.of("DOMAIN", "YYTERM")),
                "the supplied columns of a member the library lacks");
        assertEquals(Answer.none(), provider.datasetClassAnswer("XX", "XX", Set.of("XXFOO")),
                "supplied columns win over the library table's");
        assertEquals(Answer.none(), provider.datasetClassAnswer(null, "ZZ", Set.of()));
    }
}
