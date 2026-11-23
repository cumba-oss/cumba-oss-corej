package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.MetadataStoreFixtures;
import net.cumba.cdisc.metadata.store.ReferenceListFixtures;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredReferenceLists;
import net.cumba.corej.core.exec.CdashModel;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.ReferenceTermsAnswer;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.datatable.study.CdiscLibraryMetadataLibrary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The provider half of {@code reference_terms} ({@code PLAN-feature-store-iso3166-countries}
 * ISO-D7, ISO-T7): {@link MetadataLibraryProvider#withReferenceLists} serves the store's known
 * lists, every unservable state answers its own reason, a later {@code with…} keeps the lists, the
 * real {@link StoreMetadataProviderFactory} binds {@code store.referenceLists()}, and the two
 * production decorators forward over a REAL provider (not a tagged fake).
 */
class MetadataLibraryProviderReferenceListsTest
{

    private static final String ISO = StoredReferenceLists.ISO3166_1_ALPHA3;

    private static final StoredCtPackage CT = new StoredCtPackage("sdtmct-2026-03-27", List.of());

    @TempDir
    Path temp;

    @Test
    void aSeededStoreServesItsKnownListAndOnlyThat()
    {
        StoredReferenceLists lists = StoredReferenceLists
                .seeded(List.of(ReferenceListFixtures.entry(ISO, "CAN", "USA"),
                        ReferenceListFixtures.entry("XX-NUMERIC", "004")));
        MetadataLibraryProvider p = bare().withReferenceLists(lists);
        assertEquals(ReferenceTermsAnswer.served(List.of("CAN", "USA")), p.getReferenceTerms(ISO));
        assertEquals(
                ReferenceTermsAnswer.unservable("the metadata store holds no reference list"
                        + " XX-NUMERIC; re-seed the metadata store with this build"),
                p.getReferenceTerms("XX-NUMERIC"),
                "an unknown list is kept by the store, never served");
    }


    @Test
    void everyUnservableStateAnswersItsReason()
    {
        assertEquals(ReferenceTermsAnswer.NO_STORE, bare().getReferenceTerms(ISO),
                "a provider not built over a store");
        assertEquals(
                ReferenceTermsAnswer.unservable("the metadata store holds no reference list"
                        + " ISO3166-1-ALPHA3; re-seed the metadata store with this build"),
                bare().withReferenceLists(StoredReferenceLists.notSeeded()).getReferenceTerms(ISO));
        assertEquals(
                ReferenceTermsAnswer.unservable("the metadata store's reference lists were written"
                        + " by a newer build (revision 3): upgrade this tool"),
                bare().withReferenceLists(StoredReferenceLists.fromNewerReader(3))
                        .getReferenceTerms(ISO));
    }


    @Test
    void aLaterWithKeepsTheLists()
    {
        MetadataLibraryProvider p = bare().withReferenceLists(ReferenceListFixtures.iso("USA"))
                .withCodetables(net.cumba.cdisc.metadata.store.StoredCodetables.notSeeded(),
                        CT.id())
                .withCdashModel(CdashModel.NONE);
        assertEquals(ReferenceTermsAnswer.served(List.of("USA")), p.getReferenceTerms(ISO));
    }


    @Test
    void theFactoryBindsTheStoresListsAtEverySite() throws IOException
    {
        Path file = temp.resolve("store.zip");
        MetadataStoreFixtures.populatedWriter()
                .referenceLists(ReferenceListFixtures.iso("CAN", "MEX", "USA")).write(file);
        try (MetadataStore store = MetadataStore.open(file))
        {
            StoreMetadataProviderFactory factory = new StoreMetadataProviderFactory(store);
            MetadataProvider sdtm = factory
                    .forSdtm("sdtmig", "3-4", List.of(MetadataStoreFixtures.PKG_SDTM_1))
                    .orElseThrow();
            assertEquals(ReferenceTermsAnswer.served(List.of("CAN", "MEX", "USA")),
                    sdtm.getReferenceTerms(ISO));
        }
    }


    @Test
    void theProductionDecoratorsForwardOverARealProvider()
    {
        MetadataLibraryProvider base = bare().withReferenceLists(ReferenceListFixtures.iso("USA"));
        ReferenceTermsAnswer expected = ReferenceTermsAnswer.served(List.of("USA"));
        assertEquals(expected,
                new DefineXmlMetadataProvider(emptyDefine(), base).getReferenceTerms(ISO));
        assertEquals(ReferenceTermsAnswer.NO_STORE,
                new DefineXmlMetadataProvider(emptyDefine(), null).getReferenceTerms(ISO),
                "a Define-XML alone carries no reference list");
        assertEquals(expected, new CompanionDomainsProvider(base, bare()).getReferenceTerms(ISO),
                "the base's lists, not the companion's (which has none)");
    }


    private static net.cumba.corej.core.gen.DefineXMLProvider emptyDefine()
    {
        return new net.cumba.corej.core.gen.DefineXMLProvider()
        {

            @Override
            public java.util.Map<String, String> getDatasetMetadata(String aDataset)
            {
                return java.util.Map.of();
            }


            @Override
            public List<java.util.Map<String, String>> getVariables(String aDataset)
            {
                return List.of();
            }


            @Override
            public List<java.util.Map<String, String>> getCodelistTerms(String aCodelistOid)
            {
                return List.of();
            }


            @Override
            public List<String> getDatasetNames()
            {
                return List.of();
            }


            @Override
            public List<String> getKeyVariables(String aDataset)
            {
                return List.of();
            }
        };
    }


    private static MetadataLibraryProvider bare()
    {
        StoredProduct ig = StoredProduct.builder().key("standards/sdtmig/3-4").name("SDTMIG")
                .version("3-4").build();
        CdiscLibraryMetadataLibrary library = CdiscLibraryMetadataLibrary.fromStoredSdtm("sdtmig",
                "3-4", ig, List.of(CT), List.of());
        return MetadataLibraryProvider.forStoredSdtm(library, ig, null, "sdtmig", "3-4", CT.id(),
                CT, null);
    }
}
